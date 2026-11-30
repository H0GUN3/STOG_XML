package com.stog.app.trip;

import android.app.Application;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.stog.app.StogApplication;
import com.stog.app.auth.AuthApiClient;
import com.stog.app.social.ImageInput;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The shared photo album of one trip: members list, add, save and (their own) delete photos. */
public final class TripPhotosViewModel extends AndroidViewModel {
    public static final int MAX_PICK = 20;

    public enum Kind { LOADING, CONTENT, EMPTY, ERROR, AUTH_ENDED }
    public enum Notice { NONE, UPLOAD_FAILED, LIMIT, SAVED, SAVE_FAILED, DELETE_FAILED }
    public record Photo(String photoId, String uploaderName, boolean mine, String createdAt) {}
    public record State(Kind kind, List<Photo> photos, int uploading, Notice notice) {}

    private final AuthApiClient api;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final MutableLiveData<State> state = new MutableLiveData<>(new State(Kind.LOADING, List.of(), 0, Notice.NONE));
    @Nullable private String tripId;
    private int loadGeneration;

    public TripPhotosViewModel(@NonNull Application application) {
        super(application);
        api = StogApplication.api(application);
    }

    public LiveData<State> state() { return state; }

    public void open(String trip) {
        if (trip.equals(tripId) && current().kind() != Kind.ERROR) return;
        tripId = trip;
        load();
    }

    public void load() {
        String trip = tripId;
        if (trip == null) return;
        int generation = ++loadGeneration;
        State now = current();
        if (now.photos().isEmpty()) state.setValue(new State(Kind.LOADING, List.of(), now.uploading(), Notice.NONE));
        api.json("GET", "/api/trips/" + trip + "/photos", null, result -> {
            if (generation != loadGeneration || !trip.equals(tripId)) return;
            State latest = current();
            if (result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED) { state.setValue(new State(Kind.AUTH_ENDED, List.of(), 0, Notice.NONE)); return; }
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) { state.setValue(new State(latest.photos().isEmpty() ? Kind.ERROR : Kind.CONTENT, latest.photos(), latest.uploading(), latest.notice())); return; }
            List<Photo> photos = new ArrayList<>();
            try {
                JSONArray items = result.body().getJSONArray("items");
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.getJSONObject(i);
                    photos.add(new Photo(item.getString("photo_id"), item.optString("uploader_name", ""), item.optBoolean("mine"), item.optString("created_at", "")));
                }
            } catch (JSONException malformed) { state.setValue(new State(Kind.ERROR, List.of(), latest.uploading(), latest.notice())); return; }
            state.setValue(new State(photos.isEmpty() ? Kind.EMPTY : Kind.CONTENT, List.copyOf(photos), latest.uploading(), latest.notice()));
        });
    }

    public void upload(List<Uri> picked) {
        String trip = tripId;
        if (trip == null || picked.isEmpty()) return;
        List<Uri> queue = new ArrayList<>(picked.subList(0, Math.min(MAX_PICK, picked.size())));
        State now = current();
        state.setValue(new State(now.kind(), now.photos(), now.uploading() + queue.size(), Notice.NONE));
        uploadNext(trip, queue);
    }

    private void uploadNext(String trip, List<Uri> queue) {
        if (queue.isEmpty()) { load(); return; }
        Uri uri = queue.remove(0);
        ContentResolver resolver = getApplication().getContentResolver();
        File directory = new File(getApplication().getCacheDir(), "trip-photos");
        worker.execute(() -> {
            File jpeg;
            try { jpeg = ImageInput.jpegForUpload(resolver, uri, directory); }
            catch (IOException | RuntimeException unreadable) { jpeg = null; }
            File file = jpeg;
            android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
            main.post(() -> {
                if (file == null) { finishOne(Notice.UPLOAD_FAILED); uploadNext(trip, queue); return; }
                JSONObject body = new JSONObject();
                try { body.put("request_id", UUID.randomUUID().toString()); } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
                api.upload("POST", "/api/trips/" + trip + "/photos", List.of(file), "image", "photo", body, result -> {
                    file.delete();
                    Notice notice = result.outcome() == AuthApiClient.JsonOutcome.SUCCESS ? Notice.NONE
                        : "TRIP_PHOTO_LIMIT".equals(result.errorCode()) ? Notice.LIMIT : Notice.UPLOAD_FAILED;
                    finishOne(notice);
                    if (notice == Notice.LIMIT) { State now = current(); state.setValue(new State(now.kind(), now.photos(), 0, notice)); load(); return; }
                    uploadNext(trip, queue);
                });
            });
        });
    }

    private void finishOne(Notice notice) {
        State now = current();
        state.setValue(new State(now.kind(), now.photos(), Math.max(0, now.uploading() - 1), notice == Notice.NONE ? now.notice() : notice));
    }

    public void delete(Photo photo) {
        String trip = tripId;
        if (trip == null || !photo.mine()) return;
        api.json("DELETE", "/api/trips/" + trip + "/photos/" + photo.photoId(), null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.NO_CONTENT && result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) notice(Notice.DELETE_FAILED);
            load();
        });
    }

    /** Downloads the photo and writes it to the device gallery (Pictures/STOG). Below Android 10 the caller holds storage permission. */
    public void save(Photo photo) {
        String trip = tripId;
        if (trip == null) return;
        api.tripPhotoBytes(trip, photo.photoId(), bytes -> {
            if (bytes == null) { notice(Notice.SAVE_FAILED); return; }
            worker.execute(() -> {
                boolean saved = write(bytes, "STOG_" + photo.photoId() + ".jpg");
                new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> notice(saved ? Notice.SAVED : Notice.SAVE_FAILED));
            });
        });
    }

    private boolean write(byte[] bytes, String name) {
        ContentResolver resolver = getApplication().getContentResolver();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/STOG");
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri target = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
            if (target == null) return false;
            try (OutputStream output = resolver.openOutputStream(target)) {
                if (output == null) throw new IOException("Gallery unavailable");
                output.write(bytes);
            } catch (IOException failure) { resolver.delete(target, null, null); return false; }
            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(target, values, null, null);
            return true;
        }
        File directory = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "STOG");
        if (!directory.isDirectory() && !directory.mkdirs()) return false;
        File target = new File(directory, name);
        try (FileOutputStream output = new FileOutputStream(target)) { output.write(bytes); }
        catch (IOException failure) { target.delete(); return false; }
        android.media.MediaScannerConnection.scanFile(getApplication(), new String[] {target.getAbsolutePath()}, new String[] {"image/jpeg"}, null);
        return true;
    }

    public void consumeNotice() {
        State now = current();
        if (now.notice() != Notice.NONE) state.setValue(new State(now.kind(), now.photos(), now.uploading(), Notice.NONE));
    }

    private void notice(Notice notice) {
        State now = current();
        state.setValue(new State(now.kind(), now.photos(), now.uploading(), notice));
    }

    private State current() { State value = state.getValue(); return value == null ? new State(Kind.LOADING, List.of(), 0, Notice.NONE) : value; }

    @Override protected void onCleared() { worker.shutdownNow(); super.onCleared(); }
}
