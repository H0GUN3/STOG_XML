package com.stog.app.record;

import android.content.Context;
import android.content.SharedPreferences;

/** The open record session and the next sample number survive process death so a restarted service keeps numbering. */
public final class RecordSessionStore {
    public record Snapshot(String sessionId, String tripId, String status) {}
    private static final String NAME = "record_session";
    private final SharedPreferences preferences;

    public RecordSessionStore(Context context) { preferences = context.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE); }

    public synchronized Snapshot snapshot() {
        String id = preferences.getString("session_id", null);
        return id == null ? null : new Snapshot(id, preferences.getString("trip_id", null), preferences.getString("status", "ACTIVE"));
    }

    public synchronized void save(String sessionId, String tripId, String status) {
        boolean sameSession = sessionId.equals(preferences.getString("session_id", null));
        SharedPreferences.Editor editor = preferences.edit().putString("session_id", sessionId).putString("trip_id", tripId).putString("status", status);
        if (!sameSession) editor.putInt("next_seq", 0);
        editor.apply();
    }

    public synchronized void clear() { preferences.edit().clear().apply(); }

    public synchronized int nextSeq() {
        int seq = preferences.getInt("next_seq", 0);
        preferences.edit().putInt("next_seq", seq + 1).apply();
        return seq;
    }
}
