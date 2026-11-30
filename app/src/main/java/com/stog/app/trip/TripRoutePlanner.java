package com.stog.app.trip;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import com.mapbox.geojson.Point;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Route order and route lines for one schedule day. A leg shorter than {@link #WALK_LIMIT_M} in straight distance is walked,
 * a longer one driven. Ordering keeps the first stop and searches the rest exactly (Held-Karp) over a duration matrix that
 * mixes the walking and driving Mapbox matrices by that rule, so a day is limited to {@link #MAX_STOPS} stops.
 */
final class TripRoutePlanner {
    static final int MAX_STOPS = 12;
    static final double WALK_LIMIT_M = 1500;
    private static final int TIMEOUT_MILLIS = 10_000;
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    /** Used when Mapbox finds no road or path (such as across the sea): straight distance at these speeds, in m/s. */
    private static final double WALK_SPEED = 1.3, DRIVE_SPEED = 16.7;
    private static final int CACHE_SIZE = 64;

    record Stop(String tripItemId, double latitude, double longitude) {}
    record Plan(List<String> order, double currentSeconds, double plannedSeconds, double plannedWalkSeconds, double plannedDriveSeconds) {}
    record Line(List<Point> points, boolean walking) {}
    interface PlanCallback { void completed(@Nullable Plan plan); }
    interface LinesCallback { void completed(List<Line> lines); }

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Map<String, List<Line>> LINES = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, List<Line>> eldest) { return size() > CACHE_SIZE; }
    };

    private TripRoutePlanner() {}

    static boolean walking(Stop from, Stop to) { return meters(from, to) < WALK_LIMIT_M; }

    static void plan(Context context, List<Stop> stops, PlanCallback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        String token = token(context);
        if (token == null || stops.size() < 3 || stops.size() > MAX_STOPS) { main.post(() -> callback.completed(null)); return; }
        WORKER.execute(() -> {
            Plan plan;
            try {
                double[][] walk = matrix(stops, token, "walking"), drive = matrix(stops, token, "driving");
                int n = stops.size();
                double[][] cost = new double[n][n];
                boolean[][] walked = new boolean[n][n];
                for (int from = 0; from < n; from++) for (int to = 0; to < n; to++) {
                    walked[from][to] = walking(stops.get(from), stops.get(to));
                    double value = walked[from][to] ? walk[from][to] : drive[from][to];
                    cost[from][to] = Double.isNaN(value) ? meters(stops.get(from), stops.get(to)) / (walked[from][to] ? WALK_SPEED : DRIVE_SPEED) : value;
                }
                plan = solve(stops, cost, walked);
            } catch (IOException | JSONException failure) { plan = null; }
            Plan delivered = plan;
            main.post(() -> callback.completed(delivered));
        });
    }

    /** Lines along roads and paths for stops in visiting order; consecutive legs of one mode share a request, and results are cached. */
    static void lines(Context context, List<Stop> ordered, LinesCallback callback) {
        Handler main = new Handler(Looper.getMainLooper());
        String token = token(context);
        if (token == null || ordered.size() < 2) { main.post(() -> callback.completed(List.of())); return; }
        String key = key(ordered);
        synchronized (LINES) { List<Line> cached = LINES.get(key); if (cached != null) { main.post(() -> callback.completed(cached)); return; } }
        WORKER.execute(() -> {
            List<Line> lines = new ArrayList<>();
            boolean complete = true;
            int start = 0;
            while (start < ordered.size() - 1) {
                boolean walk = walking(ordered.get(start), ordered.get(start + 1));
                int end = start + 1;
                while (end < ordered.size() - 1 && walking(ordered.get(end), ordered.get(end + 1)) == walk) end++;
                List<Stop> run = ordered.subList(start, end + 1);
                List<Point> points;
                try { points = route(run, token, walk ? "walking" : "driving"); }
                catch (IOException | JSONException failure) { points = null; complete = false; }
                if (points == null) { points = new ArrayList<>(); for (Stop stop : run) points.add(Point.fromLngLat(stop.longitude(), stop.latitude())); }
                lines.add(new Line(points, walk));
                start = end;
            }
            List<Line> result = List.copyOf(lines);
            if (complete) synchronized (LINES) { LINES.put(key, result); }
            main.post(() -> callback.completed(result));
        });
    }

    @Nullable private static String token(Context context) {
        int id = context.getResources().getIdentifier("mapbox_access_token", "string", context.getPackageName());
        return id == 0 ? null : context.getString(id);
    }

    private static String coordinates(List<Stop> stops) {
        StringBuilder coordinates = new StringBuilder();
        for (Stop stop : stops) {
            if (coordinates.length() > 0) coordinates.append(';');
            coordinates.append(String.format(Locale.US, "%.6f,%.6f", stop.longitude(), stop.latitude()));
        }
        return coordinates.toString();
    }

    private static String key(List<Stop> stops) { return coordinates(stops); }

    /** Durations in seconds; NaN where Mapbox has no route between the pair. */
    private static double[][] matrix(List<Stop> stops, String token, String profile) throws IOException, JSONException {
        JSONObject body = get("https://api.mapbox.com/directions-matrix/v1/mapbox/" + profile + "/" + coordinates(stops) + "?annotations=duration&access_token=" + token);
        if (!"Ok".equals(body.optString("code"))) throw new IOException("Matrix not available");
        JSONArray rows = body.getJSONArray("durations");
        double[][] durations = new double[stops.size()][stops.size()];
        for (int from = 0; from < stops.size(); from++) {
            JSONArray row = rows.getJSONArray(from);
            for (int to = 0; to < stops.size(); to++) durations[from][to] = row.isNull(to) ? Double.NaN : row.getDouble(to);
        }
        return durations;
    }

    /** The route shape through the stops, or null when Mapbox finds no route (the caller then joins them straight). */
    @Nullable private static List<Point> route(List<Stop> stops, String token, String profile) throws IOException, JSONException {
        JSONObject body = get("https://api.mapbox.com/directions/v5/mapbox/" + profile + "/" + coordinates(stops)
            + "?geometries=geojson&overview=full&access_token=" + token);
        if ("NoRoute".equals(body.optString("code")) || "NoSegment".equals(body.optString("code"))) return null;
        if (!"Ok".equals(body.optString("code"))) throw new IOException("Directions not available");
        JSONArray coordinates = body.getJSONArray("routes").getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates");
        List<Point> points = new ArrayList<>();
        for (int index = 0; index < coordinates.length(); index++) {
            JSONArray point = coordinates.getJSONArray(index);
            points.add(Point.fromLngLat(point.getDouble(0), point.getDouble(1)));
        }
        return points;
    }

    private static JSONObject get(String url) throws IOException, JSONException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(TIMEOUT_MILLIS); connection.setReadTimeout(TIMEOUT_MILLIS); connection.setInstanceFollowRedirects(false);
            int status = connection.getResponseCode();
            InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (stream == null) throw new IOException("Empty response");
            JSONObject body;
            try (InputStream input = stream) { body = new JSONObject(read(input)); }
            if (status != HttpURLConnection.HTTP_OK && !body.has("code")) throw new IOException("Request failed");
            return body;
        } finally { connection.disconnect(); }
    }

    private static String read(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int count; (count = input.read(buffer)) != -1; ) {
            output.write(buffer, 0, count);
            if (output.size() > MAX_RESPONSE_BYTES) throw new IOException("Response too large");
        }
        return output.toString("UTF-8");
    }

    private static double meters(Stop from, Stop to) {
        double lat1 = Math.toRadians(from.latitude()), lat2 = Math.toRadians(to.latitude());
        double dLat = lat2 - lat1, dLng = Math.toRadians(to.longitude() - from.longitude());
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(lat1) * Math.cos(lat2) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 6_371_000 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    /** Held-Karp over subsets of stops 1..n-1 for an open path starting at stop 0. */
    static Plan solve(List<Stop> stops, double[][] cost, boolean[][] walked) {
        int n = stops.size(), rest = n - 1, full = (1 << rest) - 1;
        double[][] best = new double[1 << rest][rest];
        int[][] previous = new int[1 << rest][rest];
        for (double[] row : best) java.util.Arrays.fill(row, Double.MAX_VALUE);
        for (int last = 0; last < rest; last++) { best[1 << last][last] = cost[0][last + 1]; previous[1 << last][last] = -1; }
        for (int mask = 1; mask <= full; mask++) for (int last = 0; last < rest; last++) {
            if ((mask & (1 << last)) == 0 || best[mask][last] == Double.MAX_VALUE) continue;
            for (int next = 0; next < rest; next++) {
                if ((mask & (1 << next)) != 0) continue;
                int grown = mask | (1 << next);
                double value = best[mask][last] + cost[last + 1][next + 1];
                if (value < best[grown][next]) { best[grown][next] = value; previous[grown][next] = last; }
            }
        }
        int end = 0;
        for (int last = 1; last < rest; last++) if (best[full][last] < best[full][end]) end = last;
        List<Integer> path = new ArrayList<>();
        for (int mask = full, at = end; at >= 0; ) { path.add(0, at + 1); int before = previous[mask][at]; mask &= ~(1 << at); at = before; }
        path.add(0, 0);
        double current = 0, walk = 0, drive = 0;
        for (int index = 1; index < n; index++) current += cost[index - 1][index];
        for (int index = 1; index < n; index++) {
            int from = path.get(index - 1), to = path.get(index);
            if (walked[from][to]) walk += cost[from][to]; else drive += cost[from][to];
        }
        List<String> order = new ArrayList<>();
        for (int index : path) order.add(stops.get(index).tripItemId());
        return new Plan(order, current, best[full][end], walk, drive);
    }
}
