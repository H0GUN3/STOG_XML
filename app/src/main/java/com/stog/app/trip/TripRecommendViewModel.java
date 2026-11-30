package com.stog.app.trip;

import android.app.Application;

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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * One AI recommendation chat for a trip. The conversation lives only here (lost when the screen closes); each request sends the
 * last few turns so a follow-up like "더 조용한 곳" is understood. Places come from the server's catalog check, never from free text.
 */
public final class TripRecommendViewModel extends AndroidViewModel {
    private static final int HISTORY_TURNS = 6;

    public enum Notice { NONE, FAILED, LIMIT, NO_PLACES, UNAVAILABLE, AUTH_ENDED }
    public record Place(String placeId, String name, @Nullable String category, @Nullable String regionLabel, @Nullable String imageUrl,
        @Nullable Integer distanceMeters, String reason) {}
    public record Entry(boolean mine, String text, List<Place> places) {}
    public record State(List<Entry> entries, boolean waiting, Notice notice, Set<String> saved, @Nullable String saving) {}

    private final AuthApiClient api;
    private final MutableLiveData<State> state = new MutableLiveData<>(new State(List.of(), false, Notice.NONE, Set.of(), null));
    private int generation;

    public TripRecommendViewModel(@NonNull Application application) {
        super(application);
        api = StogApplication.api(application);
    }

    public LiveData<State> state() { return state; }

    public void send(String tripId, String message) {
        State now = current();
        String text = message.strip();
        if (text.isEmpty() || now.waiting()) return;
        JSONObject body = new JSONObject();
        try {
            body.put("message", text);
            JSONArray history = new JSONArray();
            List<Entry> entries = now.entries();
            for (Entry entry : entries.subList(Math.max(0, entries.size() - HISTORY_TURNS), entries.size()))
                history.put(new JSONObject().put("role", entry.mine() ? "user" : "assistant").put("content", summary(entry)));
            body.put("history", history);
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
        List<Entry> entries = new ArrayList<>(now.entries());
        entries.add(new Entry(true, text, List.of()));
        state.setValue(new State(List.copyOf(entries), true, Notice.NONE, now.saved(), now.saving()));
        int request = ++generation;
        api.recommendPlaces(tripId, body, result -> {
            if (request != generation) return;
            State latest = current();
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) {
                state.setValue(new State(latest.entries(), false, notice(result), latest.saved(), latest.saving()));
                return;
            }
            try {
                JSONObject answer = result.body();
                List<Place> places = new ArrayList<>();
                JSONArray items = answer.getJSONArray("places");
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.getJSONObject(i);
                    places.add(new Place(item.getString("place_id"), item.getString("name"), text(item, "category"), text(item, "region_label"),
                        text(item, "image_url"), item.has("distance_m") ? item.getInt("distance_m") : null, item.optString("reason", "")));
                }
                List<Entry> updated = new ArrayList<>(latest.entries());
                updated.add(new Entry(false, answer.optString("reply", ""), List.copyOf(places)));
                state.setValue(new State(List.copyOf(updated), false, Notice.NONE, latest.saved(), latest.saving()));
            } catch (JSONException malformed) {
                state.setValue(new State(latest.entries(), false, Notice.FAILED, latest.saved(), latest.saving()));
            }
        });
    }

    /** The basket save runs through the trip screen's usual save; this only remembers which card is waiting for it. */
    public void saving(@Nullable String placeId) {
        State now = current();
        state.setValue(new State(now.entries(), now.waiting(), now.notice(), now.saved(), placeId));
    }

    public void saved(String placeId) {
        State now = current();
        Set<String> saved = new HashSet<>(now.saved());
        saved.add(placeId);
        state.setValue(new State(now.entries(), now.waiting(), now.notice(), Set.copyOf(saved), null));
    }

    public void clearNotice() {
        State now = current();
        if (now.notice() != Notice.NONE) state.setValue(new State(now.entries(), now.waiting(), Notice.NONE, now.saved(), now.saving()));
    }

    private static String summary(Entry entry) {
        if (entry.mine() || entry.places().isEmpty()) return entry.text().isEmpty() ? "-" : entry.text();
        StringBuilder text = new StringBuilder(entry.text()).append(" 추천: ");
        for (int i = 0; i < entry.places().size(); i++) text.append(i == 0 ? "" : ", ").append(entry.places().get(i).name());
        return text.length() > 600 ? text.substring(0, 600) : text.toString();
    }

    private static Notice notice(AuthApiClient.JsonResult result) {
        if (result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED) return Notice.AUTH_ENDED;
        String code = result.errorCode();
        if ("AI_DAILY_LIMIT".equals(code)) return Notice.LIMIT;
        if ("TRIP_HAS_NO_PLACES".equals(code)) return Notice.NO_PLACES;
        if ("AI_UNAVAILABLE".equals(code)) return Notice.UNAVAILABLE;
        return Notice.FAILED;
    }

    @Nullable private static String text(JSONObject json, String key) { return json.isNull(key) ? null : json.optString(key, null); }

    private State current() { State value = state.getValue(); return value == null ? new State(List.of(), false, Notice.NONE, Set.of(), null) : value; }
}
