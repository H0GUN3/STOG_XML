package com.stog.app.trip;

import android.content.Context;

import androidx.annotation.Nullable;

import com.mapbox.geojson.Point;
import com.mapbox.maps.MapView;
import com.stog.app.R;
import com.stog.app.auth.AuthApiClient;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** What a trip map shows: schedule places numbered and colored per day with route lines, plus basket places. Shared by the detail and full-screen maps. */
final class TripMapContent {
    private final Context context;
    private int routeGeneration;

    TripMapContent(Context context) { this.context = context.getApplicationContext(); }

    static List<LocalDate> tripDays(TripViewModel model) {
        TripViewModel.DetailState state = model.detail().getValue();
        List<LocalDate> days = new ArrayList<>();
        if (state == null || state.trip() == null) return days;
        try {
            LocalDate start = LocalDate.parse(state.trip().startDate()), end = LocalDate.parse(state.trip().endDate());
            for (LocalDate day = start; !day.isAfter(end) && days.size() < 60; day = day.plusDays(1)) days.add(day);
        } catch (DateTimeParseException ignored) { }
        return days;
    }

    /** Each trip day keeps one color, cycling through the palette, shared by its header stripe, number circles, connectors, markers and lines. */
    static int dayColor(Context context, int index) {
        android.content.res.TypedArray palette = context.getResources().obtainTypedArray(R.array.schedule_day_colors);
        try { return palette.getColor(index % palette.length(), 0); } finally { palette.recycle(); }
    }

    static String dayLabel(Context context, int index, LocalDate day) {
        return context.getString(R.string.schedule_day, index + 1, day.format(java.time.format.DateTimeFormatter.ofPattern("M월 d일 (E)", java.util.Locale.KOREAN)));
    }

    /** A day header (adetail_day) gets its day color as a stripe on the start edge; later days get extra space above. */
    static void markDay(android.view.View header, int color, boolean spaced) {
        android.graphics.drawable.LayerDrawable background = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[] {
            header.getBackground(), new android.graphics.drawable.ColorDrawable(color)});
        background.setLayerGravity(1, android.view.Gravity.START | android.view.Gravity.FILL_VERTICAL);
        background.setLayerWidth(1, header.getResources().getDimensionPixelSize(R.dimen.schedule_day_stripe));
        header.setBackground(background);
        if (spaced) ((android.view.ViewGroup.MarginLayoutParams) header.getLayoutParams()).topMargin = header.getResources().getDimensionPixelSize(R.dimen.space_large);
    }

    List<StogMap.MapPlace> places(TripViewModel model, @Nullable TripScheduleViewModel.State planned, boolean withBasket) {
        TripViewModel.DetailState detail = model.detail().getValue();
        List<AuthApiClient.BasketItem> basket = detail == null || detail.basket() == null ? List.of() : detail.basket().items();
        List<LocalDate> days = tripDays(model);
        List<StogMap.MapPlace> places = new ArrayList<>();
        Map<String, Integer> positions = new HashMap<>();
        if (planned != null) for (TripScheduleViewModel.Item item : planned.items()) {
            int position = positions.merge(item.date(), 1, Integer::sum);
            if (item.latitude() == null || item.longitude() == null) continue;
            int day = days.indexOf(LocalDate.parse(item.date())) + 1;
            places.add(new StogMap.MapPlace(item.placeId(), context.getString(R.string.schedule_map_label, day, item.name()), Point.fromLngLat(item.longitude(), item.latitude()),
                day > 0 ? dayColor(context, day - 1) : null, day > 0 ? day : null, day > 0 ? position : null));
        }
        if (withBasket) for (AuthApiClient.BasketItem item : basket) if (item.latitude() != null && item.longitude() != null)
            places.add(new StogMap.MapPlace(item.placeId(), item.placeName(), Point.fromLngLat(item.longitude(), item.latitude())));
        return places;
    }

    /** Draws the places, then swaps each day's straight line for road and path lines as they arrive; a newer render discards older answers. */
    void show(MapView map, List<StogMap.MapPlace> places, TripViewModel model, @Nullable TripScheduleViewModel.State planned, StogMap.PlaceTap tap) {
        StogMap.showPlaces(map, places, tap);
        int generation = ++routeGeneration;
        if (planned == null) return;
        List<LocalDate> days = tripDays(model);
        TreeMap<Integer, List<TripRoutePlanner.Stop>> byDay = new TreeMap<>();
        for (TripScheduleViewModel.Item item : planned.items()) if (item.latitude() != null && item.longitude() != null) {
            int day = days.indexOf(LocalDate.parse(item.date()));
            if (day >= 0) byDay.computeIfAbsent(day, ignored -> new ArrayList<>()).add(new TripRoutePlanner.Stop(item.tripItemId(), item.latitude(), item.longitude()));
        }
        Map<Integer, List<StogMap.RouteLine>> drawn = new TreeMap<>();
        for (Map.Entry<Integer, List<TripRoutePlanner.Stop>> day : byDay.entrySet()) {
            if (day.getValue().size() < 2) continue;
            int color = dayColor(context, day.getKey());
            List<Point> straight = new ArrayList<>();
            for (TripRoutePlanner.Stop stop : day.getValue()) straight.add(Point.fromLngLat(stop.longitude(), stop.latitude()));
            drawn.put(day.getKey(), List.of(new StogMap.RouteLine(straight, color, false)));
            TripRoutePlanner.lines(context, day.getValue(), lines -> {
                if (generation != routeGeneration || lines.isEmpty()) return;
                List<StogMap.RouteLine> routed = new ArrayList<>();
                for (TripRoutePlanner.Line line : lines) routed.add(new StogMap.RouteLine(line.points(), color, line.walking()));
                drawn.put(day.getKey(), routed);
                List<StogMap.RouteLine> all = new ArrayList<>();
                for (List<StogMap.RouteLine> each : drawn.values()) all.addAll(each);
                StogMap.showRoutes(map, all);
            });
        }
    }

    /** Ignores route answers still in flight, for when the map view goes away. */
    void cancel() { routeGeneration++; }
}
