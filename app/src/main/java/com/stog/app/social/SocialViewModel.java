package com.stog.app.social;

import android.app.Application;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.stog.app.StogApplication;
import com.stog.app.auth.AuthApiClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Activity-scoped state for the discover feed, profiles, comments, the post composer and notifications. */
public final class SocialViewModel extends AndroidViewModel {
    public enum Kind { LOADING, CONTENT, ERROR, AUTH_ENDED }
    public enum SaveKind { IDLE, SAVING, SAVED, FAILED }
    public record FeedState(Kind kind, List<Social.Post> posts, @Nullable String nextCursor) {}
    public record ProfileState(Kind kind, @Nullable Social.Profile profile) {}
    public record CommentsState(String postId, Kind kind, List<Social.Comment> comments) {}
    public record NoticesState(Kind kind, List<Social.Notice> notices) {}
    /** {@code source} is the device picture it came from, so the in-app gallery can show and undo the selection. */
    public record DraftImage(File file, Bitmap preview, Uri source) {}
    public record GalleryState(Kind kind, List<Uri> images) {}
    /** My public records of one trip that a trip post can show; private ones are only counted. */
    public record TripRecordsState(String tripId, Kind kind, List<String> recordIds, int privateCount) {}

    public static final int MAX_GALLERY_IMAGES = 600;
    public static final String FEED = "feed", LIKED = "liked", ME = "me", MY_PRIVATE = "private";
    public static final int MAX_POST_IMAGES = 10;
    private static final int PAGE = 20;
    /** The largest page the server accepts (`limit` 1 to 30). */
    private static final int MAX_PAGE = 30;

    private final AuthApiClient api;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService imageWork = Executors.newSingleThreadExecutor();
    private final Map<String, MutableLiveData<FeedState>> feeds = new HashMap<>();
    private final Map<String, MutableLiveData<ProfileState>> profiles = new HashMap<>();
    private final MutableLiveData<CommentsState> comments = new MutableLiveData<>(null);
    private final MutableLiveData<NoticesState> notices = new MutableLiveData<>(new NoticesState(Kind.LOADING, List.of()));
    private final MutableLiveData<Long> unread = new MutableLiveData<>(0L);
    private final MutableLiveData<SaveKind> postSave = new MutableLiveData<>(SaveKind.IDLE);
    private final MutableLiveData<SaveKind> profileSave = new MutableLiveData<>(SaveKind.IDLE);
    private final MutableLiveData<List<DraftImage>> draft = new MutableLiveData<>(List.of());
    private final MutableLiveData<GalleryState> gallery = new MutableLiveData<>(new GalleryState(Kind.LOADING, List.of()));
    private final java.util.Set<Uri> addingImages = new java.util.HashSet<>();
    private final MutableLiveData<TripRecordsState> tripRecords = new MutableLiveData<>(null);
    private final MutableLiveData<List<String>> pickedRecords = new MutableLiveData<>(List.of());
    private String postRequestId;
    private String commentRequestId;

    public SocialViewModel(@NonNull Application application) {
        super(application);
        api = StogApplication.api(application);
    }

    public AuthApiClient api() { return api; }
    public static String userFeed(String userId) { return "user:" + userId; }
    public static String singlePost(String postId) { return "post:" + postId; }


    public LiveData<FeedState> feed(String key) { return feedData(key); }

    private MutableLiveData<FeedState> feedData(String key) {
        return feeds.computeIfAbsent(key, ignored -> new MutableLiveData<>(new FeedState(Kind.LOADING, List.of(), null)));
    }

    public void loadFeed(String key, boolean more) {
        MutableLiveData<FeedState> data = feedData(key);
        FeedState current = data.getValue();
        if (more && (current == null || current.nextCursor() == null)) return;
        if (key.startsWith("post:")) { loadSinglePost(data, key.substring("post:".length())); return; }
        String base = FEED.equals(key) ? "/api/posts" : LIKED.equals(key) ? "/api/me/liked-posts" : MY_PRIVATE.equals(key) ? "/api/me/private-posts"
            : "/api/users/" + key.substring("user:".length()) + "/posts";
        String path = base + "?limit=" + PAGE + (more ? "&cursor=" + Uri.encode(current.nextCursor()) : "");
        if (!more) data.setValue(new FeedState(Kind.LOADING, current == null ? List.of() : current.posts(), null));
        api.json("GET", path, null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) {
                data.setValue(new FeedState(result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED ? Kind.AUTH_ENDED : Kind.ERROR,
                    more && current != null ? current.posts() : List.of(), more && current != null ? current.nextCursor() : null));
                return;
            }
            try {
                List<Social.Post> posts = new ArrayList<>(more && current != null ? current.posts() : List.of());
                JSONArray array = result.body().getJSONArray("posts");
                for (int index = 0; index < array.length(); index++) posts.add(Social.post(array.getJSONObject(index)));
                data.setValue(new FeedState(Kind.CONTENT, posts, result.body().isNull("next_cursor") ? null : result.body().optString("next_cursor", null)));
            } catch (JSONException invalid) { data.setValue(new FeedState(Kind.ERROR, List.of(), null)); }
        });
    }

    private void loadSinglePost(MutableLiveData<FeedState> data, String postId) {
        api.json("GET", "/api/posts/" + postId, null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) { data.setValue(new FeedState(result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED ? Kind.AUTH_ENDED : Kind.ERROR, List.of(), null)); return; }
            try { data.setValue(new FeedState(Kind.CONTENT, List.of(Social.post(result.body())), null)); }
            catch (JSONException invalid) { data.setValue(new FeedState(Kind.ERROR, List.of(), null)); }
        });
    }

    /** Optimistic like toggle mirrored into every loaded feed; the server's counts replace the guess, a failure restores the post. */
    public void toggleLike(Social.Post post) {
        boolean liking = !post.likedByMe();
        replacePost(post.withLike(Math.max(0, post.likeCount() + (liking ? 1 : -1)), liking));
        api.json(liking ? "PUT" : "DELETE", "/api/posts/" + post.postId() + "/like", null, result -> {
            if (result.outcome() == AuthApiClient.JsonOutcome.SUCCESS) {
                replacePost(post.withLike(result.body().optLong("like_count"), result.body().optBoolean("liked_by_me")));
                if (!liking) dropFromFeed(LIKED, post.postId()); else loadFeedIfLoaded(LIKED);
            } else replacePost(post);
        });
    }

    public void deletePost(String postId) {
        api.json("DELETE", "/api/posts/" + postId, null, result -> {
            if (result.outcome() == AuthApiClient.JsonOutcome.NO_CONTENT || result.outcome() == AuthApiClient.JsonOutcome.SUCCESS) {
                for (String key : feeds.keySet()) dropFromFeed(key, postId);
                reloadProfile(ME);
            }
        });
    }

    /** Author only; the server's post replaces the one in every loaded list. */
    public void editPost(String postId, String caption, java.util.function.Consumer<Boolean> done) {
        JSONObject body;
        try { body = new JSONObject().put("caption", caption.strip()); } catch (JSONException impossible) { return; }
        api.json("PATCH", "/api/posts/" + postId, body, result -> {
            boolean saved = result.outcome() == AuthApiClient.JsonOutcome.SUCCESS;
            if (saved) try { replacePost(Social.post(result.body())); } catch (JSONException invalid) { saved = false; }
            done.accept(saved);
        });
    }

    /** A reported post disappears from the reporter's lists, as the server now hides it. */
    public void reportPost(String postId, String reason, java.util.function.Consumer<Boolean> done) {
        JSONObject body;
        try { body = new JSONObject().put("reason", reason); } catch (JSONException impossible) { return; }
        api.json("POST", "/api/posts/" + postId + "/reports", body, result -> {
            boolean sent = result.outcome() == AuthApiClient.JsonOutcome.NO_CONTENT || result.outcome() == AuthApiClient.JsonOutcome.SUCCESS;
            if (sent) for (String key : feeds.keySet()) dropFromFeed(key, postId);
            done.accept(sent);
        });
    }

    /** Blocking hides the user's posts everywhere and ends follows both ways; unblocking reloads their profile. */
    public void setBlocked(String userId, boolean block, java.util.function.Consumer<Boolean> done) {
        api.json(block ? "PUT" : "DELETE", "/api/users/" + userId + "/block", null, result -> {
            boolean changed = result.outcome() == AuthApiClient.JsonOutcome.NO_CONTENT || result.outcome() == AuthApiClient.JsonOutcome.SUCCESS;
            if (changed) {
                if (block) dropAuthor(userId);
                reloadProfile(userId);
                reloadProfile(ME);
                loadFeedIfLoaded(userFeed(userId));
            }
            done.accept(changed);
        });
    }

    public void setFollowing(String userId, boolean follow) {
        MutableLiveData<ProfileState> data = profileData(userId);
        api.json(follow ? "PUT" : "DELETE", "/api/users/" + userId + "/follow", null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) return;
            ProfileState current = data.getValue();
            if (current != null && current.profile() != null)
                data.setValue(new ProfileState(current.kind(), current.profile().withFollow(result.body().optBoolean("following"), result.body().optLong("follower_count"))));
            reloadProfile(ME);
        });
    }

    private void dropAuthor(String userId) {
        for (MutableLiveData<FeedState> data : feeds.values()) {
            FeedState state = data.getValue();
            if (state == null) continue;
            List<Social.Post> posts = new ArrayList<>(state.posts());
            if (posts.removeIf(post -> post.author().userId().equals(userId))) data.setValue(new FeedState(state.kind(), posts, state.nextCursor()));
        }
    }

    private void replacePost(Social.Post post) {
        for (MutableLiveData<FeedState> data : feeds.values()) {
            FeedState state = data.getValue();
            if (state == null) continue;
            List<Social.Post> posts = new ArrayList<>(state.posts());
            boolean changed = false;
            for (int index = 0; index < posts.size(); index++) if (posts.get(index).postId().equals(post.postId())) { posts.set(index, post); changed = true; }
            if (changed) data.setValue(new FeedState(state.kind(), posts, state.nextCursor()));
        }
    }

    private void dropFromFeed(String key, String postId) {
        MutableLiveData<FeedState> data = feeds.get(key);
        FeedState state = data == null ? null : data.getValue();
        if (state == null) return;
        List<Social.Post> posts = new ArrayList<>(state.posts());
        if (posts.removeIf(post -> post.postId().equals(postId))) data.setValue(new FeedState(state.kind(), posts, state.nextCursor()));
    }

    private void loadFeedIfLoaded(String key) { if (feeds.containsKey(key)) loadFeed(key, false); }


    public LiveData<ProfileState> profile(String key) { return profileData(key); }

    private MutableLiveData<ProfileState> profileData(String key) {
        return profiles.computeIfAbsent(key, ignored -> new MutableLiveData<>(new ProfileState(Kind.LOADING, null)));
    }

    public void reloadProfile(String key) {
        MutableLiveData<ProfileState> data = profileData(key);
        api.json("GET", ME.equals(key) ? "/api/me/profile" : "/api/users/" + key + "/profile", null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) {
                ProfileState previous = data.getValue();
                data.setValue(new ProfileState(result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED ? Kind.AUTH_ENDED : Kind.ERROR, previous == null ? null : previous.profile()));
                return;
            }
            try { data.setValue(new ProfileState(Kind.CONTENT, Social.profile(result.body()))); }
            catch (JSONException invalid) { data.setValue(new ProfileState(Kind.ERROR, null)); }
        });
    }

    public LiveData<SaveKind> profileSave() { return profileSave; }
    public void resetProfileSave() { profileSave.setValue(SaveKind.IDLE); }

    /** An empty real name or bio removes it. */
    public void updateProfile(String displayName, String realName, String bio) {
        if (profileSave.getValue() == SaveKind.SAVING) return;
        JSONObject body;
        try { body = new JSONObject().put("display_name", displayName).put("real_name", realName).put("bio", bio); } catch (JSONException invalid) { profileSave.setValue(SaveKind.FAILED); return; }
        profileSave.setValue(SaveKind.SAVING);
        api.json("PATCH", "/api/me/profile", body, this::profileSaved);
    }

    public void setProfileImage(Uri image) {
        if (profileSave.getValue() == SaveKind.SAVING) return;
        profileSave.setValue(SaveKind.SAVING);
        File directory = new File(getApplication().getCacheDir(), "social");
        imageWork.execute(() -> {
            try {
                File file = ImageInput.jpegForUpload(getApplication().getContentResolver(), image, directory);
                main.post(() -> api.upload("PUT", "/api/me/profile-image", List.of(file), "image", null, null, result -> { file.delete(); profileSaved(result); }));
            } catch (IOException failure) { main.post(() -> profileSave.setValue(SaveKind.FAILED)); }
        });
    }

    public void removeProfileImage() {
        profileSave.setValue(SaveKind.SAVING);
        api.json("DELETE", "/api/me/profile-image", null, this::profileSaved);
    }

    private void profileSaved(AuthApiClient.JsonResult result) {
        if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) { profileSave.setValue(SaveKind.FAILED); return; }
        try { profileData(ME).setValue(new ProfileState(Kind.CONTENT, Social.profile(result.body()))); profileSave.setValue(SaveKind.SAVED); }
        catch (JSONException invalid) { profileSave.setValue(SaveKind.FAILED); }
    }


    public LiveData<CommentsState> comments() { return comments; }

    public void openComments(String postId) {
        commentRequestId = UUID.randomUUID().toString();
        comments.setValue(new CommentsState(postId, Kind.LOADING, List.of()));
        loadComments(postId);
    }

    public void closeComments() { comments.setValue(null); }

    private void loadComments(String postId) {
        api.json("GET", "/api/posts/" + postId + "/comments?limit=" + MAX_PAGE, null, result -> {
            CommentsState open = comments.getValue();
            if (open == null || !open.postId().equals(postId)) return;
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) { comments.setValue(new CommentsState(postId, Kind.ERROR, open.comments())); return; }
            try {
                List<Social.Comment> list = new ArrayList<>();
                JSONArray array = result.body().getJSONArray("comments");
                for (int index = 0; index < array.length(); index++) list.add(Social.comment(array.getJSONObject(index)));
                comments.setValue(new CommentsState(postId, Kind.CONTENT, list));
                updateCommentCount(postId, list.size());
            } catch (JSONException invalid) { comments.setValue(new CommentsState(postId, Kind.ERROR, List.of())); }
        });
    }

    public void addComment(String body) {
        CommentsState open = comments.getValue();
        if (open == null || body.isBlank()) return;
        JSONObject request;
        try { request = new JSONObject().put("request_id", commentRequestId).put("body", body.strip()); } catch (JSONException invalid) { return; }
        api.json("POST", "/api/posts/" + open.postId() + "/comments", request, result -> {
            if (result.outcome() == AuthApiClient.JsonOutcome.SUCCESS) commentRequestId = UUID.randomUUID().toString();
            loadComments(open.postId());
        });
    }

    public void deleteComment(String commentId) {
        CommentsState open = comments.getValue();
        if (open == null) return;
        api.json("DELETE", "/api/posts/" + open.postId() + "/comments/" + commentId, null, result -> loadComments(open.postId()));
    }

    private void updateCommentCount(String postId, int count) {
        for (MutableLiveData<FeedState> data : feeds.values()) {
            FeedState state = data.getValue();
            if (state == null) continue;
            for (Social.Post post : state.posts()) if (post.postId().equals(postId) && post.commentCount() != count) { replacePost(post.withComments(count)); return; }
        }
    }


    public LiveData<List<DraftImage>> draft() { return draft; }
    public LiveData<SaveKind> postSave() { return postSave; }

    public void addDraftImages(List<Uri> images) {
        File directory = new File(getApplication().getCacheDir(), "social");
        List<DraftImage> current = new ArrayList<>(draft.getValue());
        imageWork.execute(() -> {
            List<DraftImage> added = new ArrayList<>();
            for (Uri image : images) {
                if (current.size() + added.size() >= MAX_POST_IMAGES) break;
                try {
                    File file = ImageInput.jpegForUpload(getApplication().getContentResolver(), image, directory);
                    Bitmap preview = AuthApiClient.decodeBounded(java.nio.file.Files.readAllBytes(file.toPath()), 512);
                    if (preview != null) added.add(new DraftImage(file, preview, image)); else file.delete();
                } catch (IOException skipped) { /* An unreadable selection is left out of the draft; the others still attach. */ }
            }
            main.post(() -> {
                addingImages.removeAll(images);
                List<DraftImage> next = new ArrayList<>(draft.getValue());
                for (DraftImage image : added) if (next.size() < MAX_POST_IMAGES) next.add(image); else image.file().delete();
                draft.setValue(next);
            });
        });
    }

    public LiveData<GalleryState> gallery() { return gallery; }

    /** Newest device pictures first; the caller has already been granted read access. */
    public void loadGallery() {
        gallery.setValue(new GalleryState(Kind.LOADING, List.of()));
        imageWork.execute(() -> {
            List<Uri> images = new ArrayList<>();
            Uri collection = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            try (android.database.Cursor cursor = getApplication().getContentResolver().query(collection,
                    new String[] {android.provider.MediaStore.Images.Media._ID}, null, null,
                    android.provider.MediaStore.Images.Media.DATE_ADDED + " DESC")) {
                while (cursor != null && cursor.moveToNext() && images.size() < MAX_GALLERY_IMAGES)
                    images.add(android.content.ContentUris.withAppendedId(collection, cursor.getLong(0)));
                main.post(() -> gallery.setValue(new GalleryState(Kind.CONTENT, images)));
            } catch (SecurityException denied) {
                main.post(() -> gallery.setValue(new GalleryState(Kind.ERROR, List.of())));
            }
        });
    }

    /** Selecting a device picture adds it to the draft; selecting it again removes it. */
    public void toggleGalleryImage(Uri image) {
        List<DraftImage> current = draft.getValue();
        for (int index = 0; index < current.size(); index++) if (image.equals(current.get(index).source())) { removeDraftImage(index); return; }
        if (addingImages.contains(image) || current.size() + addingImages.size() >= MAX_POST_IMAGES) return;
        addingImages.add(image);
        addDraftImages(List.of(image));
    }

    public void removeDraftImage(int index) {
        List<DraftImage> next = new ArrayList<>(draft.getValue());
        if (index < 0 || index >= next.size()) return;
        DraftImage removed = next.remove(index);
        removed.file().delete();
        draft.setValue(next);
    }

    public void startPost() { if (postRequestId == null) postRequestId = UUID.randomUUID().toString(); postSave.setValue(SaveKind.IDLE); }

    public LiveData<TripRecordsState> tripRecords() { return tripRecords; }
    public LiveData<List<String>> pickedRecords() { return pickedRecords; }

    /** Loads my records of the trip; opening another trip's composer starts a fresh selection, a late answer for another trip is ignored. */
    public void loadTripRecords(String tripId) {
        TripRecordsState previous = tripRecords.getValue();
        if (previous == null || !tripId.equals(previous.tripId())) pickedRecords.setValue(List.of());
        tripRecords.setValue(new TripRecordsState(tripId, Kind.LOADING, List.of(), 0));
        api.json("GET", "/api/records?trip_id=" + Uri.encode(tripId), null, result -> {
            TripRecordsState current = tripRecords.getValue();
            if (current == null || !tripId.equals(current.tripId())) return;
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) {
                tripRecords.setValue(new TripRecordsState(tripId, result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED ? Kind.AUTH_ENDED : Kind.ERROR, List.of(), 0));
                return;
            }
            List<String> visible = new ArrayList<>();
            int hidden = 0;
            JSONArray array = result.body().optJSONArray("records");
            for (int index = 0; array != null && index < array.length(); index++) {
                JSONObject record = array.optJSONObject(index);
                if (record == null) continue;
                if ("PUBLIC".equals(record.optString("visibility"))) visible.add(record.optString("record_id")); else hidden++;
            }
            List<String> kept = new ArrayList<>(pickedRecords.getValue());
            kept.retainAll(visible);
            pickedRecords.setValue(kept);
            tripRecords.setValue(new TripRecordsState(tripId, Kind.CONTENT, visible, hidden));
        });
    }

    public void toggleRecord(String recordId) {
        List<String> next = new ArrayList<>(pickedRecords.getValue());
        if (!next.remove(recordId)) { if (next.size() >= MAX_POST_IMAGES) return; next.add(recordId); }
        pickedRecords.setValue(next);
    }

    public void submitPost(String caption, boolean onlyMe) {
        List<DraftImage> images = draft.getValue();
        if (images.isEmpty() || postSave.getValue() == SaveKind.SAVING) return;
        List<File> files = new ArrayList<>();
        for (DraftImage image : images) files.add(image.file());
        sendPost("GENERAL", caption, null, files, onlyMe);
    }

    public void submitTripPost(String caption, boolean onlyMe) {
        List<String> records = pickedRecords.getValue();
        if (records.isEmpty() || postSave.getValue() == SaveKind.SAVING) return;
        sendPost("TRIP", caption, records, List.of(), onlyMe);
    }

    private void sendPost(String kind, String caption, @Nullable List<String> recordIds, List<File> files, boolean onlyMe) {
        JSONObject post;
        try {
            post = new JSONObject().put("request_id", postRequestId).put("kind", kind).put("caption", caption.strip())
                .put("visibility", onlyMe ? "PRIVATE" : "PUBLIC");
            if (recordIds != null) post.put("record_ids", new JSONArray(recordIds));
        } catch (JSONException invalid) { postSave.setValue(SaveKind.FAILED); return; }
        postSave.setValue(SaveKind.SAVING);
        api.upload("POST", "/api/posts", files, "images", "post", post, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) { postSave.setValue(SaveKind.FAILED); return; }
            clearDraft();
            pickedRecords.setValue(List.of());
            postRequestId = null;
            postSave.setValue(SaveKind.SAVED);
            loadFeed(FEED, false);
            loadFeed(MY_PRIVATE, false);
            reloadProfile(ME);
        });
    }

    public void clearDraft() {
        for (DraftImage image : draft.getValue()) { image.file().delete(); if (!image.preview().isRecycled()) image.preview().recycle(); }
        draft.setValue(List.of());
    }


    public LiveData<NoticesState> notices() { return notices; }
    public LiveData<Long> unread() { return unread; }

    public void refreshUnread() {
        api.json("GET", "/api/notifications/unread-count", null, result -> {
            if (result.outcome() == AuthApiClient.JsonOutcome.SUCCESS) unread.setValue(result.body().optLong("unread_count"));
        });
    }

    /** Loads the latest notifications, then marks them read on the server; the list keeps showing which ones were new. */
    public void loadNotices() {
        notices.setValue(new NoticesState(Kind.LOADING, notices.getValue() == null ? List.of() : notices.getValue().notices()));
        api.json("GET", "/api/notifications?limit=" + MAX_PAGE, null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) {
                notices.setValue(new NoticesState(result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED ? Kind.AUTH_ENDED : Kind.ERROR, List.of()));
                return;
            }
            try {
                List<Social.Notice> list = new ArrayList<>();
                JSONArray array = result.body().getJSONArray("notifications");
                for (int index = 0; index < array.length(); index++) list.add(Social.notice(array.getJSONObject(index)));
                notices.setValue(new NoticesState(Kind.CONTENT, list));
                if (result.body().optLong("unread_count") > 0) api.json("POST", "/api/notifications/read", null, read -> {
                    if (read.outcome() == AuthApiClient.JsonOutcome.SUCCESS) unread.setValue(0L);
                });
            } catch (JSONException invalid) { notices.setValue(new NoticesState(Kind.ERROR, List.of())); }
        });
    }

    @Override protected void onCleared() {
        clearDraft();
        imageWork.shutdownNow();
        super.onCleared();
    }
}
