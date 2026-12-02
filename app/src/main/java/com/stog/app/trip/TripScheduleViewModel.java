package com.stog.app.trip;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.stog.app.StogApplication;
import com.stog.app.auth.AuthApiClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class TripScheduleViewModel extends AndroidViewModel {
    public enum Kind { IDLE, LOADING, CONTENT, ERROR }
    public enum Notice { NONE, CONFLICT, FAILED, ALREADY_IN_BASKET, TRIP_ENDED }
    public record Item(String tripItemId, String placeId, String date, long sortOrder, String name, Double latitude, Double longitude) {}
    public record State(Kind kind, long planVersion, List<Item> items, boolean busy, Notice notice) {}

    private final AuthApiClient api;
    private final MutableLiveData<State> state = new MutableLiveData<>(new State(Kind.IDLE, -1, List.of(), false, Notice.NONE));
    private String tripId;
    private long loadGeneration;

    public TripScheduleViewModel(@NonNull Application application) {
        super(application);
        api = StogApplication.api(application);
    }

    public LiveData<State> state() { return state; }
    public AuthApiClient api() { return api; }

    public void load(String trip) {
        if (!trip.equals(tripId)) state.setValue(new State(Kind.LOADING, -1, List.of(), false, Notice.NONE));
        tripId = trip;
        long generation = ++loadGeneration;
        api.json("GET", "/api/trips/" + trip + "/schedule", null, result -> {
            if (generation != loadGeneration) return;
            State current = state.getValue();
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) {
                state.setValue(new State(current.items().isEmpty() ? Kind.ERROR : current.kind(), current.planVersion(), current.items(), false, current.notice()));
                return;
            }
            state.setValue(new State(Kind.CONTENT, result.body().optLong("plan_version", -1), parse(result.body().optJSONArray("items")), false, current.notice()));
        });
    }

    /** date null returns the item to the basket; position is 1-based within the day, null appends. */
    public void place(String tripItemId, String date, Integer position, long expectedVersion, Runnable changed) {
        JSONObject body;
        try {
            body = new JSONObject().put("schedule_date", date == null ? JSONObject.NULL : date).put("expected_plan_version", expectedVersion)
                .put("request_id", UUID.randomUUID().toString());
            if (position != null) body.put("position", position);
        } catch (JSONException impossible) { return; }
        send("PUT", "/api/trips/" + tripId + "/trip-items/" + tripItemId + "/placement", body, changed);
    }

    /** Puts one day's items in exactly this order in a single plan change. */
    public void orderDay(String date, List<String> tripItemIds, long expectedVersion, Runnable changed) {
        JSONObject body;
        try {
            body = new JSONObject().put("trip_item_ids", new JSONArray(tripItemIds)).put("expected_plan_version", expectedVersion)
                .put("request_id", UUID.randomUUID().toString());
        } catch (JSONException impossible) { return; }
        send("PUT", "/api/trips/" + tripId + "/schedule/days/" + date + "/order", body, changed);
    }

    /** Deletes the item from the trip, whether it waits in the basket or sits in the schedule. */
    public void remove(String tripItemId, long expectedVersion, Runnable changed) {
        JSONObject body;
        try { body = new JSONObject().put("expected_plan_version", expectedVersion).put("request_id", UUID.randomUUID().toString()); }
        catch (JSONException impossible) { return; }
        send("DELETE", "/api/trips/" + tripId + "/trip-items/" + tripItemId, body, changed);
    }

    public void clearNotice() {
        State current = state.getValue();
        if (current.notice() != Notice.NONE) state.setValue(new State(current.kind(), current.planVersion(), current.items(), current.busy(), Notice.NONE));
    }

    private void send(String method, String path, JSONObject body, Runnable changed) {
        State current = state.getValue();
        if (tripId == null || current.busy()) return;
        state.setValue(new State(current.kind(), current.planVersion(), current.items(), true, Notice.NONE));
        api.json(method, path, body, result -> {
            State now = state.getValue();
            Notice notice = switch (result.outcome()) {
                case SUCCESS -> Notice.NONE;
                case REJECTED -> "PLAN_VERSION_CONFLICT".equals(result.errorCode()) || "SCHEDULE_DAY_CHANGED".equals(result.errorCode()) ? Notice.CONFLICT
                    : "ALREADY_IN_BASKET".equals(result.errorCode()) ? Notice.ALREADY_IN_BASKET
                    : "TRIP_NOT_ELIGIBLE".equals(result.errorCode()) ? Notice.TRIP_ENDED : Notice.FAILED;
                default -> Notice.FAILED;
            };
            state.setValue(new State(now.kind(), now.planVersion(), now.items(), false, notice));
            load(tripId);
            changed.run();
        });
    }

    private static List<Item> parse(JSONArray array) {
        List<Item> items = new ArrayList<>();
        for (int index = 0; array != null && index < array.length(); index++) {
            JSONObject item = array.optJSONObject(index);
            JSONObject place = item.optJSONObject("place");
            items.add(new Item(item.optString("trip_item_id"), item.optString("place_id"), item.optString("schedule_date"), item.optLong("sort_order"),
                place == null ? null : place.optString("name"),
                place == null || place.isNull("latitude") ? null : place.optDouble("latitude"),
                place == null || place.isNull("longitude") ? null : place.optDouble("longitude")));
        }
        return items;
    }
}
