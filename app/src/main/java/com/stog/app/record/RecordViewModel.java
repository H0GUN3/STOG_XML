package com.stog.app.record;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.mapbox.geojson.Point;
import com.stog.app.StogApplication;
import com.stog.app.auth.AuthApiClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class RecordViewModel extends AndroidViewModel {
    public record Draft(File photo, double latitude, double longitude, Double accuracyM, String capturedAt) {}
    public enum SaveKind { IDLE, SAVING, SAVED, TOO_COARSE, FAILED, AUTH_ENDED }
    public record SaveState(SaveKind kind, boolean newCell, long cellCount, boolean posted) {}
    private final MutableLiveData<Long> regionCount = new MutableLiveData<>(null);
    public record Cell(String cellId, List<Point> ring, String latestRecordId, long recordCount, String region, String province) {}
    public record Entry(String recordId, String memo, boolean isPublic, String capturedAt) {}
    public record CellRecords(String cellId, List<Entry> entries) {}
    public enum SessionKind { UNKNOWN, NONE, ACTIVE, PAUSED, ERROR }
    public record SessionState(SessionKind kind, String sessionId, String tripId) {}

    private final AuthApiClient api;
    private final RecordSessionStore store;
    private final MutableLiveData<Long> cellCount = new MutableLiveData<>(null);
    private final MutableLiveData<SaveState> save = new MutableLiveData<>(new SaveState(SaveKind.IDLE, false, 0, false));
    private final MutableLiveData<List<Cell>> cells = new MutableLiveData<>(List.of());
    private final MutableLiveData<CellRecords> cellRecords = new MutableLiveData<>(null);
    private final MutableLiveData<SessionState> session = new MutableLiveData<>(new SessionState(SessionKind.UNKNOWN, null, null));
    private Draft draft;
    private String saveRequestId;

    public RecordViewModel(@NonNull Application application) {
        super(application);
        api = StogApplication.api(application);
        store = new RecordSessionStore(application);
    }

    public LiveData<Long> cellCount() { return cellCount; }
    public LiveData<Long> regionCount() { return regionCount; }
    public LiveData<SaveState> save() { return save; }
    public LiveData<List<Cell>> cells() { return cells; }
    public LiveData<CellRecords> cellRecords() { return cellRecords; }
    public LiveData<SessionState> session() { return session; }
    public Draft draft() { return draft; }
    public AuthApiClient api() { return api; }

    public void loadSummary() {
        api.json("GET", "/api/records/summary", null, result -> {
            if (result.outcome() == AuthApiClient.JsonOutcome.SUCCESS) { cellCount.setValue(result.body().optLong("cell_count")); regionCount.setValue(result.body().optLong("region_count")); }
        });
    }

    public void captured(Draft next) {
        if (draft != null && draft.photo() != null && !draft.photo().equals(next.photo())) draft.photo().delete();
        draft = next; saveRequestId = UUID.randomUUID().toString(); save.setValue(new SaveState(SaveKind.IDLE, false, 0, false));
    }

    /** Saves the draft record; a public record can also become a single-photo "daily" discover post once it is stored. */
    public void saveDraft(String memo, boolean isPublic, String tripId, boolean shareToDiscover) {
        if (draft == null || save.getValue() != null && save.getValue().kind() == SaveKind.SAVING) return;
        JSONObject record;
        try {
            record = new JSONObject().put("request_id", saveRequestId).put("latitude", draft.latitude()).put("longitude", draft.longitude())
                .put("captured_at", draft.capturedAt()).put("visibility", isPublic ? "PUBLIC" : "PRIVATE");
            if (draft.accuracyM() != null) record.put("accuracy_m", draft.accuracyM());
            if (memo != null && !memo.isBlank()) record.put("memo", memo.strip());
            if (tripId != null) record.put("trip_id", tripId);
        } catch (JSONException exception) { save.setValue(new SaveState(SaveKind.FAILED, false, 0, false)); return; }
        save.setValue(new SaveState(SaveKind.SAVING, false, 0, false));
        api.uploadRecord(draft.photo(), "image/jpeg", record, result -> {
            switch (result.outcome()) {
                case SUCCESS -> {
                    long count = result.body().optLong("cell_count");
                    if (draft != null) { draft.photo().delete(); draft = null; }
                    cellCount.setValue(count);
                    boolean newCell = result.body().optBoolean("cell_activated");
                    String recordId = result.body().optString("record_id", null);
                    if (!isPublic || !shareToDiscover || recordId == null) { save.setValue(new SaveState(SaveKind.SAVED, newCell, count, false)); return; }
                    shareDaily(recordId, memo, posted -> save.setValue(new SaveState(SaveKind.SAVED, newCell, count, posted)));
                }
                case AUTH_ENDED -> save.setValue(new SaveState(SaveKind.AUTH_ENDED, false, 0, false));
                case REJECTED -> save.setValue(new SaveState("LOCATION_TOO_COARSE".equals(result.errorCode()) ? SaveKind.TOO_COARSE : SaveKind.FAILED, false, 0, false));
                default -> save.setValue(new SaveState(SaveKind.FAILED, false, 0, false));
            }
        });
    }

    private void shareDaily(String recordId, String caption, java.util.function.Consumer<Boolean> done) {
        JSONObject post;
        try {
            post = new JSONObject().put("request_id", UUID.randomUUID().toString()).put("kind", "DAILY")
                .put("caption", caption == null ? "" : caption.strip()).put("record_ids", new JSONArray().put(recordId));
        } catch (JSONException invalid) { done.accept(false); return; }
        api.upload("POST", "/api/posts", List.of(), "images", "post", post, result -> done.accept(result.outcome() == AuthApiClient.JsonOutcome.SUCCESS));
    }

    public void loadCells(double south, double west, double north, double east) {
        String path = String.format(Locale.ROOT, "/api/records/cells?south=%.5f&west=%.5f&north=%.5f&east=%.5f", south, west, north, east);
        api.json("GET", path, null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) return;
            List<Cell> parsed = new ArrayList<>();
            JSONArray array = result.body().optJSONArray("cells");
            for (int index = 0; array != null && index < array.length(); index++) {
                JSONObject cell = array.optJSONObject(index);
                JSONArray boundary = cell.optJSONArray("boundary");
                List<Point> ring = new ArrayList<>();
                for (int corner = 0; boundary != null && corner < boundary.length(); corner++) {
                    JSONArray point = boundary.optJSONArray(corner);
                    ring.add(Point.fromLngLat(point.optDouble(0), point.optDouble(1)));
                }
                if (ring.size() < 3) continue;
                ring.add(ring.get(0));
                parsed.add(new Cell(cell.optString("cell_id"), ring, cell.isNull("latest_record_id") ? null : cell.optString("latest_record_id"), cell.optLong("record_count"),
                    cell.isNull("region") ? null : cell.optString("region", null), cell.isNull("province") ? null : cell.optString("province", null)));
            }
            cells.setValue(parsed);
        });
    }

    public void openCell(String cellId) {
        cellRecords.setValue(new CellRecords(cellId, null));
        api.json("GET", "/api/records/cells/" + cellId, null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) { cellRecords.setValue(new CellRecords(cellId, List.of())); return; }
            List<Entry> entries = new ArrayList<>();
            JSONArray array = result.body().optJSONArray("records");
            for (int index = 0; array != null && index < array.length(); index++) {
                JSONObject entry = array.optJSONObject(index);
                entries.add(new Entry(entry.optString("record_id"), entry.isNull("memo") ? null : entry.optString("memo"), "PUBLIC".equals(entry.optString("visibility")),
                    entry.optString("captured_at")));
            }
            cellRecords.setValue(new CellRecords(cellId, entries));
        });
    }

    public void closeCell() { cellRecords.setValue(null); }

    public void loadSession() {
        api.json("GET", "/api/record-sessions/open", null, result -> {
            switch (result.outcome()) {
                case SUCCESS -> applySession(result.body());
                case NO_CONTENT -> { store.clear(); RecordLocationService.stop(getApplication()); session.setValue(new SessionState(SessionKind.NONE, null, null)); }
                default -> session.setValue(new SessionState(SessionKind.ERROR, null, null));
            }
        });
    }

    public void startSession(String tripId) {
        try { sessionCommand("POST", "/api/record-sessions", new JSONObject().put("trip_id", tripId).put("request_id", UUID.randomUUID().toString())); }
        catch (JSONException exception) { session.setValue(new SessionState(SessionKind.ERROR, null, null)); }
    }
    public void pauseSession() { changeSession("pause"); }
    public void resumeSession() { changeSession("resume"); }
    public void endSession() { changeSession("end"); }

    private void changeSession(String action) {
        SessionState current = session.getValue();
        if (current == null || current.sessionId() == null) return;
        sessionCommand("POST", "/api/record-sessions/" + current.sessionId() + "/" + action, null);
    }

    private void sessionCommand(String method, String path, JSONObject body) {
        api.json(method, path, body, result -> {
            if (result.outcome() == AuthApiClient.JsonOutcome.SUCCESS) applySession(result.body());
            else session.setValue(new SessionState(SessionKind.ERROR, current(SessionState::sessionId), current(SessionState::tripId)));
        });
    }

    private void applySession(JSONObject body) {
        String id = body.optString("session_id"), trip = body.optString("trip_id"), status = body.optString("status");
        switch (status) {
            case "ACTIVE" -> { store.save(id, trip, status); RecordLocationService.start(getApplication()); session.setValue(new SessionState(SessionKind.ACTIVE, id, trip)); }
            case "PAUSED" -> { store.save(id, trip, status); RecordLocationService.stop(getApplication()); session.setValue(new SessionState(SessionKind.PAUSED, id, trip)); }
            default -> { store.clear(); RecordLocationService.stop(getApplication()); RecordUploadWorker.enqueue(getApplication()); session.setValue(new SessionState(SessionKind.NONE, null, null)); loadSummary(); }
        }
    }

    private String current(java.util.function.Function<SessionState, String> field) {
        SessionState state = session.getValue();
        return state == null ? null : field.apply(state);
    }

    @Override protected void onCleared() {
        if (draft != null && draft.photo() != null && save.getValue() != null && save.getValue().kind() != SaveKind.SAVING) draft.photo().delete();
        super.onCleared();
    }
}
