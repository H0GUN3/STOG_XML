package com.stog.app.trip;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.mapbox.geojson.Feature;
import com.mapbox.geojson.FeatureCollection;
import com.mapbox.geojson.Point;
import com.mapbox.geojson.Polygon;
import com.mapbox.maps.CameraOptions;
import com.mapbox.maps.EdgeInsets;
import com.mapbox.maps.ExtensionUtils;
import com.mapbox.maps.ImageContent;
import com.mapbox.maps.ImageStretches;
import com.mapbox.maps.MapView;
import com.mapbox.maps.MapboxMap;
import com.mapbox.maps.QueriedRenderedFeature;
import com.mapbox.maps.RenderedQueryGeometry;
import com.mapbox.maps.RenderedQueryOptions;
import com.mapbox.maps.ScreenBox;
import com.mapbox.maps.ScreenCoordinate;
import com.mapbox.maps.Style;
import com.mapbox.maps.extension.localization.StyleInterfaceExtensionKt;
import com.mapbox.maps.extension.style.expressions.generated.Expression;
import com.mapbox.maps.extension.style.layers.LayerUtils;
import com.mapbox.maps.extension.style.layers.generated.RasterLayer;
import com.mapbox.maps.extension.style.layers.generated.SymbolLayer;
import com.mapbox.maps.extension.style.layers.properties.generated.IconTextFit;
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin;
import com.mapbox.maps.extension.style.layers.properties.generated.TextAnchor;
import com.mapbox.maps.extension.style.sources.ImageSourceExtKt;
import com.mapbox.maps.extension.style.sources.SourceUtils;
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource;
import com.mapbox.maps.extension.style.sources.generated.ImageSource;
import com.mapbox.maps.plugin.annotation.AnnotationConfig;
import com.mapbox.maps.plugin.annotation.AnnotationPlugin;
import com.mapbox.maps.plugin.annotation.AnnotationsUtils;
import com.mapbox.maps.plugin.annotation.generated.CircleAnnotation;
import com.mapbox.maps.plugin.annotation.generated.CircleAnnotationManager;
import com.mapbox.maps.plugin.annotation.generated.CircleAnnotationManagerKt;
import com.mapbox.maps.plugin.annotation.generated.CircleAnnotationOptions;
import com.mapbox.maps.plugin.annotation.generated.PointAnnotationManager;
import com.mapbox.maps.plugin.annotation.generated.PointAnnotationManagerKt;
import com.mapbox.maps.plugin.annotation.generated.PointAnnotationOptions;
import com.mapbox.maps.plugin.annotation.generated.PolygonAnnotation;
import com.mapbox.maps.plugin.annotation.generated.PolylineAnnotationManager;
import com.mapbox.maps.plugin.annotation.generated.PolylineAnnotationManagerKt;
import com.mapbox.maps.plugin.annotation.generated.PolylineAnnotationOptions;
import com.mapbox.maps.plugin.annotation.generated.PolygonAnnotationManager;
import com.mapbox.maps.plugin.annotation.generated.PolygonAnnotationManagerKt;
import com.mapbox.maps.plugin.annotation.generated.PolygonAnnotationOptions;
import com.mapbox.maps.plugin.attribution.AttributionUtils;
import com.mapbox.maps.plugin.gestures.GesturesUtils;
import com.mapbox.maps.plugin.gestures.OnMapClickListener;
import com.mapbox.maps.plugin.logo.LogoUtils;
import com.mapbox.maps.plugin.scalebar.ScaleBarUtils;
import com.stog.app.R;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Mapbox map inside a view-owned container; returns no map when the ignored local token resource is absent. */
public final class StogMap {
    private static final double PLACE_ZOOM = 14.0;
    private static final double TILE_SIZE = 512.0;
    private static final String CELL_FILL_LAYER = "stog-cell-fill", CELL_OUTLINE_LAYER = "stog-cell-outline", CELL_PHOTO_PREFIX = "stog-cell-photo-";
    private static final String CELL_GROUP_SOURCE = "stog-cell-groups", CELL_GROUP_LAYER = "stog-cell-group-", CELL_GROUP_NAME_LAYER = "stog-cell-group-name-",
        GROUP_IMAGE_PREFIX = "stog-cell-group-", NAME_PILL = "stog-name-pill";
    private static final String CELL_ID = "cell_id", GROUP_ZOOM = "zoom", GROUP_COUNT = "count", GROUP_IMAGE = "image", GROUP_PHOTOS_KEY = "photos", GROUP_SIZE = "size", GROUP_NAME = "name";
    private static final String[] GROUP_BOUNDS = {"west", "east", "south", "north"};
    /**
     * Below this zoom a res-10 hexagon is under ~17dp wide, so fixed-size markers stand in for it; from here the real hexagons, which tile
     * without overlapping, take over.
     */
    private static final int CELL_BADGE_MAX_ZOOM = 13;
    /** Groups are worked out every half zoom, so a map between two steps over-merges by at most √2 in distance. */
    private static final double GROUP_ZOOM_STEP = 0.5;
    private static final int GROUP_STEPS = (int) (CELL_BADGE_MAX_ZOOM / GROUP_ZOOM_STEP);
    /** A tapped single cell zooms to where its hexagon is about 60dp wide. */
    private static final double CELL_FOCUS_ZOOM = 15.0;
    /** Names help only while the map shows whole cities; from here the base map names the streets. */
    private static final int CELL_NAME_MAX_ZOOM = 11;
    /** Below this zoom a group spanning several 시도 of one country is named after the country. */
    private static final int CELL_COUNTRY_NAME_MAX_ZOOM = 5;
    /** A group marker shows at most this many of its newest photos. */
    private static final int GROUP_PHOTOS = 3;
    /**
     * Groups closer than this (in dp, per axis) merge. The largest group marker is 52dp, so markers never touch; a named group also
     * leaves room for its name pill underneath and a name wider than the marker.
     */
    private static final double GROUP_SPACING_DP = 58, NAMED_GROUP_WIDTH_DP = 66, NAMED_GROUP_HEIGHT_DP = 84;
    /**
     * Zoomed out, a full-size marker covers the whole country it stands for, so markers shrink to half size by this zoom and grow back
     * to full size by {@link #MARKER_FULL_ZOOM}. Grouping keeps the full-size spacing, so shrunk markers never touch either.
     */
    private static final double MARKER_SMALL_ZOOM = 3, MARKER_FULL_ZOOM = 7, MARKER_SMALL_SCALE = 0.5;
    private static final java.util.concurrent.ExecutorService GROUPING = java.util.concurrent.Executors.newSingleThreadExecutor();
    /** The home card is a summary: it never zooms in past city level, so the cells of one city read as one counted badge. */
    private static final double HOME_MAX_ZOOM = 11.0;
    private static final int CELL_PHOTO_WIDTH_PX = 256;

    /** A schedule place carries its day and that day's color; places of one day are joined by a line in visiting order. */
    record MapPlace(String placeId, String name, Point point, @Nullable Integer color, @Nullable Integer day, @Nullable Integer order) {
        MapPlace(String placeId, String name, Point point) { this(placeId, name, point, null, null, null); }
    }
    interface PlaceTap { void open(String placeId); }
    /** {@code pictured} cells have a photo that can stand for their group; region is the 시군구 name and province the short 시도 name. */
    public record CellShape(String cellId, List<Point> ring, @Nullable String region, @Nullable String province, boolean pictured) {}
    private record GroupImage(List<String> photos, int count) {}
    public interface CellTap { void open(String cellId); }
    public interface BlankTap { boolean open(); }
    private record CellTaps(Map<String, String> cells, CellTap cell, @Nullable BlankTap blank) {}
    private record Managers(PolylineAnnotationManager lines, PolylineAnnotationManager walkLines, CircleAnnotationManager markers,
        PointAnnotationManager numbers, PointAnnotationManager labels) {}
    /** A drawn route piece in one day's color; walked pieces are dashed. */
    record RouteLine(List<Point> points, int color, boolean walking) {}

    private StogMap() {}

    public static boolean available(Context context) {
        return context.getResources().getIdentifier("mapbox_access_token", "string", context.getPackageName()) != 0;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Nullable
    public static MapView attach(FrameLayout container) {
        container.removeAllViews();
        if (!available(container.getContext())) return null;
        // A TextureView draws inside the view tree, so the card's rounded outline clips the map; the default SurfaceView ignores it
        // and its square corners cover the card's top edge.
        android.content.Context context = container.getContext();
        MapView map = new MapView(context, new com.mapbox.maps.MapInitOptions(context, com.mapbox.maps.MapInitOptions.Companion.getDefaultMapOptions(context),
            com.mapbox.maps.MapInitOptions.Companion.getDefaultPluginList(), null, true));
        ScaleBarUtils.getScaleBar(map).setEnabled(false);
        map.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) view.getParent().requestDisallowInterceptTouchEvent(true);
            else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) view.getParent().requestDisallowInterceptTouchEvent(false);
            return false;
        });
        mapboxMap(map).loadStyle(Style.MAPBOX_STREETS, style -> StyleInterfaceExtensionKt.localizeLabels(style, Locale.KOREAN));
        container.addView(map, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        return map;
    }

    static void showPlaces(MapView map, List<MapPlace> places, @Nullable PlaceTap tap) {
        if (places.isEmpty()) return;
        mapboxMap(map).getStyle(style -> drawPlaces(map, places, tap));
    }

    /** Replaces the straight day lines drawn by {@link #showPlaces} with route lines; ignored until the places are drawn. */
    static void showRoutes(MapView map, List<RouteLine> routes) {
        mapboxMap(map).getStyle(style -> {
            if (!(map.getTag() instanceof Managers managers)) return;
            managers.lines().deleteAll(); managers.walkLines().deleteAll();
            for (RouteLine route : routes) if (route.points().size() > 1)
                (route.walking() ? managers.walkLines() : managers.lines()).create(new PolylineAnnotationOptions().withPoints(route.points())
                    .withLineColor(route.color()).withLineWidth(4.0).withLineOpacity(0.85));
        });
    }

    /** One unnamed, untappable marker at street zoom, such as where a post photo was taken. */
    public static void showPoint(MapView map, double latitude, double longitude) {
        showPlaces(map, List.of(new MapPlace(null, null, Point.fromLngLat(longitude, latitude))), null);
    }

    private static void drawPlaces(MapView map, List<MapPlace> places, @Nullable PlaceTap tap) {
        AnnotationPlugin annotations = AnnotationsUtils.getAnnotations(map);
        if (map.getTag() instanceof Managers previous) {
            annotations.removeAnnotationManager(previous.lines()); annotations.removeAnnotationManager(previous.walkLines());
            annotations.removeAnnotationManager(previous.markers()); annotations.removeAnnotationManager(previous.numbers()); annotations.removeAnnotationManager(previous.labels());
        }
        PolylineAnnotationManager lines = PolylineAnnotationManagerKt.createPolylineAnnotationManager(annotations, new AnnotationConfig());
        PolylineAnnotationManager walkLines = PolylineAnnotationManagerKt.createPolylineAnnotationManager(annotations, new AnnotationConfig());
        walkLines.setLineDasharray(List.of(1.5, 1.5));
        CircleAnnotationManager markers = CircleAnnotationManagerKt.createCircleAnnotationManager(annotations, new AnnotationConfig());
        // Names go in below the numbers: the topmost symbol layer is placed first, so a number is never hidden by a name.
        PointAnnotationManager labels = PointAnnotationManagerKt.createPointAnnotationManager(annotations, new AnnotationConfig());
        PointAnnotationManager numbers = PointAnnotationManagerKt.createPointAnnotationManager(annotations, new AnnotationConfig());
        numbers.setTextAllowOverlap(false); numbers.setTextIgnorePlacement(false);
        map.setTag(new Managers(lines, walkLines, markers, numbers, labels));
        Map<Integer, List<Point>> dayPoints = new java.util.LinkedHashMap<>();
        Map<Integer, Integer> dayColors = new HashMap<>();
        for (MapPlace place : places) if (place.day() != null && place.color() != null) {
            dayPoints.computeIfAbsent(place.day(), day -> new ArrayList<>()).add(place.point());
            dayColors.put(place.day(), place.color());
        }
        for (Map.Entry<Integer, List<Point>> day : dayPoints.entrySet()) if (day.getValue().size() > 1)
            lines.create(new PolylineAnnotationOptions().withPoints(day.getValue()).withLineColor(dayColors.get(day.getKey())).withLineWidth(3.0).withLineOpacity(0.8));
        labels.setTextAllowOverlap(false); labels.setTextIgnorePlacement(false);
        Context context = map.getContext();
        int fill = ContextCompat.getColor(context, R.color.map_marker), stroke = ContextCompat.getColor(context, R.color.map_marker_stroke);
        int text = ContextCompat.getColor(context, R.color.map_label), halo = ContextCompat.getColor(context, R.color.map_marker_stroke);
        Map<String, String> placeByMarker = new HashMap<>();
        for (MapPlace place : places) {
            // Where markers overlap, the earlier day (then the earlier stop) sits on top and keeps its number and name; basket places sit
            // under every schedule place. A circle with the higher sort key is drawn above; a symbol with the lower one is placed first,
            // and a later number or name that would collide with it is hidden instead of printed over it.
            double rank = place.day() == null ? 1_000_000 : place.day() * 1000.0 + (place.order() == null ? 0 : place.order());
            CircleAnnotation marker = markers.create(new CircleAnnotationOptions().withPoint(place.point()).withCircleRadius(place.order() == null ? 9.0 : 11.0)
                .withCircleColor(place.color() == null ? fill : place.color()).withCircleStrokeColor(stroke).withCircleStrokeWidth(2.0).withCircleSortKey(-rank));
            if (place.order() != null) numbers.create(new PointAnnotationOptions().withPoint(place.point()).withTextField(String.valueOf(place.order()))
                .withTextSize(12.0).withTextAnchor(TextAnchor.CENTER).withTextColor(stroke).withSymbolSortKey(rank));
            placeByMarker.put(marker.getId(), place.placeId());
            if (place.name() != null) labels.create(new PointAnnotationOptions().withPoint(place.point()).withTextField(place.name())
                .withTextSize(13.0).withTextAnchor(TextAnchor.TOP).withTextOffset(List.of(0.0, 1.0)).withTextColor(text)
                .withTextHaloColor(halo).withTextHaloWidth(3.0).withSymbolSortKey(rank));
        }
        if (tap != null) markers.addClickListener(marker -> {
            String placeId = placeByMarker.get(marker.getId());
            if (placeId != null) tap.open(placeId);
            return placeId != null;
        });
        fit(map, places.stream().map(MapPlace::point).collect(java.util.stream.Collectors.toList()));
    }

    /**
     * My CELLs as filled hexagons; tapping a hexagon reports its cell id. Annotation managers are kept per map so a redraw replaces them.
     * A res-10 hexagon vanishes at city zoom, so below {@link #CELL_BADGE_MAX_ZOOM} the cells are shown as fixed-size markers instead,
     * grouped once per zoom step off the main thread ({@link #groupsAt}). {@code named} puts a 시군구, 시도 or country name under a
     * group; the small home card leaves names out. The outline layer has a fixed id so cell photos can be placed under it.
     */
    public static void showCells(MapView map, List<CellShape> shapes, CellTap tap, @Nullable BlankTap blankTap, boolean named) {
        CellTaps taps = new CellTaps(new HashMap<>(), tap, blankTap);
        map.setTag(R.id.map_cell_tap, taps);
        String country = map.getContext().getString(R.string.map_country_korea);
        float density = map.getResources().getDisplayMetrics().density;
        double[] sizes = new double[3];
        for (int tier = 0; tier < sizes.length; tier++) sizes[tier] = map.getResources().getDimension(groupSize(new int[] {1, 2, 10}[tier])) / density;
        mapboxMap(map).getStyle(style -> {
            if (map.getTag(R.id.map_cell_tap) != taps) return;
            AnnotationPlugin annotations = AnnotationsUtils.getAnnotations(map);
            if (map.getTag(R.id.map_cell_manager) instanceof PolygonAnnotationManager previous) annotations.removeAnnotationManager(previous);
            PolygonAnnotationManager polygons = PolygonAnnotationManagerKt.createPolygonAnnotationManager(annotations, new AnnotationConfig(null, CELL_FILL_LAYER, CELL_FILL_LAYER));
            map.setTag(R.id.map_cell_manager, polygons);
            if (map.getTag(R.id.map_cell_outline) instanceof PolylineAnnotationManager previousOutline) annotations.removeAnnotationManager(previousOutline);
            PolylineAnnotationManager outlines = PolylineAnnotationManagerKt.createPolylineAnnotationManager(annotations, new AnnotationConfig(null, CELL_OUTLINE_LAYER, CELL_OUTLINE_LAYER));
            map.setTag(R.id.map_cell_outline, outlines);
            int dotStroke = ContextCompat.getColor(map.getContext(), R.color.map_marker_stroke);
            int fill = ContextCompat.getColor(map.getContext(), R.color.map_cell_fill), line = ContextCompat.getColor(map.getContext(), R.color.map_cell_line);
            for (CellShape shape : shapes) {
                PolygonAnnotation polygon = polygons.create(new PolygonAnnotationOptions().withPoints(List.of(shape.ring())).withFillColor(fill).withFillOpacity(0.3).withFillOutlineColor(line));
                taps.cells().put(polygon.getId(), shape.cellId());
                // A light halo under the brand line keeps the edge readable on both photos and map tiles; round joins soften the corners.
                outlines.create(new PolylineAnnotationOptions().withPoints(shape.ring()).withLineColor(dotStroke).withLineWidth(6.0)
                    .withLineJoin(LineJoin.ROUND).withLineOpacity(0.9).withLineSortKey(0.0));
                outlines.create(new PolylineAnnotationOptions().withPoints(shape.ring()).withLineColor(line).withLineWidth(3.0)
                    .withLineJoin(LineJoin.ROUND).withLineSortKey(1.0));
            }
            simplifyBaseMap(style);
            removeGroups(map, style);
            listenCellTaps(map);
            GROUPING.execute(() -> {
                List<Feature> groups = groupFeatures(shapes, country, named, sizes);
                map.post(() -> mapboxMap(map).getStyle(current -> {
                    if (map.getTag(R.id.map_cell_tap) == taps) showGroups(map, current, groups, named);
                }));
            });
        });
    }

    /**
     * CELL maps only: the base map steps back so the cells and groups stand out. Roads and shields appear from city zoom, minor place
     * names and POIs give way to the group names, and region borders fade. 시도 and major city names stay at every zoom, so a zoomed-out
     * map still says where each group is.
     */
    private static void simplifyBaseMap(Style style) {
        for (com.mapbox.maps.StyleObjectInfo layer : style.getStyleLayers()) {
            String id = layer.getId();
            if (id.startsWith("road-") || id.startsWith("bridge-") || id.startsWith("tunnel-"))
                style.setStyleLayerProperty(id, "minzoom", com.mapbox.bindgen.Value.valueOf(9.0));
            if (id.equals("country-label") || id.equals("settlement-minor-label") || id.equals("settlement-subdivision-label") || id.equals("poi-label")
                    || id.endsWith("-shield") || id.equals("road-label") || id.equals("road-number-shield"))
                style.setStyleLayerProperty(id, "visibility", com.mapbox.bindgen.Value.valueOf("none"));
            if (id.startsWith("admin-1-boundary")) style.setStyleLayerProperty(id, "line-opacity", com.mapbox.bindgen.Value.valueOf(0.25));
        }
    }

    /**
     * One point per group and zoom step, carrying its zoom, cell count, marker size (dp, from {@code sizes} for 1, 2-9 and 10+ cells), up to
     * {@link #GROUP_PHOTOS} newest pictured cells, marker image, bounds, the single cell's id and, when
     * {@code named}, a name. Names are given largest group first and once per zoom, so a 시군구 split into parts is named on its biggest part.
     */
    private static List<Feature> groupFeatures(List<CellShape> shapes, String country, boolean named, double[] sizes) {
        int count = shapes.size();
        double[] xs = new double[count], ys = new double[count], lngs = new double[count], lats = new double[count];
        String[][] keys = new String[4][count];
        for (int index = 0; index < count; index++) {
            CellShape shape = shapes.get(index);
            Point centre = centroid(shape.ring());
            lngs[index] = centre.longitude(); lats[index] = centre.latitude();
            xs[index] = mercatorX(lngs[index]); ys[index] = mercatorY(lats[index]);
            // Region names repeat across 시도 (고성 is in 강원 and 경남), so a 시군구 key carries its 시도. A missing key never merges.
            keys[0][index] = shape.region() == null ? "#" + index : shape.province() + "/" + shape.region();
            keys[1][index] = shape.province() == null ? "#" + index : shape.province();
            keys[2][index] = korean(shape) ? country : "#" + index;
            keys[3][index] = "";
        }
        List<Feature> features = new ArrayList<>();
        for (int step = 0; step < GROUP_STEPS; step++) {
            double zoom = step * GROUP_ZOOM_STEP;
            boolean naming = named && zoom < CELL_NAME_MAX_ZOOM;
            List<List<Integer>> groups = groupsAt(xs, ys, keys, zoom, naming ? NAMED_GROUP_WIDTH_DP : GROUP_SPACING_DP,
                naming ? NAMED_GROUP_HEIGHT_DP : GROUP_SPACING_DP);
            groups.sort((first, second) -> second.size() - first.size());
            java.util.Set<String> names = new java.util.HashSet<>();
            for (List<Integer> group : groups) {
                double x = 0, y = 0, west = 180, east = -180, south = 90, north = -90;
                for (int member : group) {
                    x += xs[member]; y += ys[member];
                    west = Math.min(west, lngs[member]); east = Math.max(east, lngs[member]);
                    south = Math.min(south, lats[member]); north = Math.max(north, lats[member]);
                }
                List<String> photos = new ArrayList<>();
                for (int member : group) if (shapes.get(member).pictured() && photos.size() < GROUP_PHOTOS) photos.add(shapes.get(member).cellId());
                if (photos.isEmpty()) photos.add(shapes.get(group.get(0)).cellId());
                x /= group.size(); y /= group.size();
                Feature feature = Feature.fromGeometry(Point.fromLngLat(x * 360 - 180, Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2 * y))))));
                feature.addNumberProperty(GROUP_ZOOM, zoom);
                feature.addNumberProperty(GROUP_COUNT, group.size());
                int tier = group.size() == 1 ? 0 : group.size() < 10 ? 1 : 2;
                feature.addNumberProperty(GROUP_SIZE, sizes[tier]);
                feature.addStringProperty(GROUP_PHOTOS_KEY, String.join(",", photos));
                feature.addStringProperty(GROUP_IMAGE, GROUP_IMAGE_PREFIX + tier + "-" + String.join("_", photos));
                double[] bounds = {west, east, south, north};
                for (int side = 0; side < GROUP_BOUNDS.length; side++) feature.addNumberProperty(GROUP_BOUNDS[side], bounds[side]);
                if (group.size() == 1) feature.addStringProperty(CELL_ID, shapes.get(group.get(0)).cellId());
                String name = naming ? groupName(group, shapes, country, zoom) : null;
                if (name != null && names.add(name)) feature.addStringProperty(GROUP_NAME, name);
                features.add(feature);
            }
        }
        return features;
    }

    /** Regions come only from the Korean place catalog, so a cell with a 시군구 or 시도 is a cell in Korea. */
    private static boolean korean(CellShape shape) { return shape.region() != null || shape.province() != null; }

    /** The 시군구 all cells share, else their 시도, else at country zoom their country; a group spanning 시도 elsewhere stays unnamed. */
    @Nullable
    private static String groupName(List<Integer> group, List<CellShape> shapes, String country, double zoom) {
        CellShape first = shapes.get(group.get(0));
        boolean region = first.region() != null, province = first.province() != null, korean = true;
        for (int member : group) {
            CellShape shape = shapes.get(member);
            region &= java.util.Objects.equals(first.region(), shape.region()) && java.util.Objects.equals(first.province(), shape.province());
            province &= java.util.Objects.equals(first.province(), shape.province());
            korean &= korean(shape);
        }
        if (region) return first.region();
        if (province) return first.province();
        return korean && zoom < CELL_COUNTRY_NAME_MAX_ZOOM ? country : null;
    }

    /**
     * Groups of cell indexes for one zoom step. Two groups merge only when their markers would overlap there and they share the
     * 시군구, then the 시도, then the country, then anything. A group sits at the mean of its cells, so merging repeats until no two groups
     * with the same key overlap. Screen distances only grow with zoom, so the groups of a zoom never overlap anywhere up to the next step.
     */
    private static List<List<Integer>> groupsAt(double[] xs, double[] ys, String[][] keys, double zoom, double widthDp, double heightDp) {
        double scale = TILE_SIZE * Math.pow(2, zoom);
        List<List<Integer>> groups = new ArrayList<>();
        for (int index = 0; index < xs.length; index++) { List<Integer> single = new ArrayList<>(); single.add(index); groups.add(single); }
        for (String[] key : keys) {
            while (true) {
                int size = groups.size();
                double[] gx = new double[size], gy = new double[size];
                int[] root = new int[size];
                for (int group = 0; group < size; group++) {
                    for (int member : groups.get(group)) { gx[group] += xs[member]; gy[group] += ys[member]; }
                    gx[group] /= groups.get(group).size(); gy[group] /= groups.get(group).size();
                    root[group] = group;
                }
                boolean merged = false;
                for (int a = 0; a < size; a++) for (int b = a + 1; b < size; b++) {
                    if (Math.abs(gx[a] - gx[b]) * scale >= widthDp || Math.abs(gy[a] - gy[b]) * scale >= heightDp) continue;
                    if (!key[groups.get(a).get(0)].equals(key[groups.get(b).get(0)])) continue;
                    int rootA = find(root, a), rootB = find(root, b);
                    if (rootA != rootB) { root[Math.max(rootA, rootB)] = Math.min(rootA, rootB); merged = true; }
                }
                if (!merged) break;
                Map<Integer, List<Integer>> joined = new java.util.LinkedHashMap<>();
                for (int group = 0; group < size; group++) joined.computeIfAbsent(find(root, group), ignored -> new ArrayList<>()).addAll(groups.get(group));
                groups = new ArrayList<>(joined.values());
                // Members stay in server order (newest cell first), so a group's photo is its newest pictured cell.
                for (List<Integer> group : groups) java.util.Collections.sort(group);
            }
        }
        return groups;
    }

    private static int find(int[] root, int index) {
        while (root[index] != index) { root[index] = root[root[index]]; index = root[index]; }
        return index;
    }

    private static List<String> groupLayers() {
        List<String> layers = new ArrayList<>();
        for (int step = 0; step < GROUP_STEPS; step++) { layers.add(CELL_GROUP_LAYER + step); layers.add(CELL_GROUP_NAME_LAYER + step); }
        return layers;
    }

    private static void removeGroups(MapView map, Style style) {
        for (String layer : groupLayers()) if (style.styleLayerExists(layer)) style.removeStyleLayer(layer);
        if (style.styleSourceExists(CELL_GROUP_SOURCE)) style.removeStyleSource(CELL_GROUP_SOURCE);
        Map<String, GroupImage> images = groupImages(map);
        for (String image : images.keySet()) if (style.hasStyleImage(image)) style.removeStyleImage(image);
        images.clear();
    }

    /** One layer per zoom step shows that step's groups; a name layer of the same zoom reads the same points, so a name never strays from its group. */
    private static void showGroups(MapView map, Style style, List<Feature> groups, boolean named) {
        removeGroups(map, style);
        Context context = map.getContext();
        Map<String, GroupImage> images = groupImages(map);
        for (Feature group : groups) {
            String id = group.getStringProperty(GROUP_IMAGE);
            if (images.containsKey(id)) continue;
            GroupImage image = new GroupImage(List.of(group.getStringProperty(GROUP_PHOTOS_KEY).split(",")), group.getNumberProperty(GROUP_COUNT).intValue());
            images.put(id, image);
            style.addImage(id, groupBadge(context, photosOf(map, image), image.count()));
        }
        SourceUtils.addSource(style, new GeoJsonSource.Builder(CELL_GROUP_SOURCE).featureCollection(FeatureCollection.fromFeatures(groups)).build());
        if (named) addNamePill(context, style);
        for (int step = 0; step < GROUP_STEPS; step++) {
            double zoom = step * GROUP_ZOOM_STEP;
            Expression level = Expression.eq(Expression.get(GROUP_ZOOM), Expression.literal(zoom));
            double scale = markerScale(zoom);
            // Above this zoom range the cell's own photo hexagon takes over; a marker on top of it would draw the cell twice.
            LayerUtils.addLayer(style, new SymbolLayer(CELL_GROUP_LAYER + step, CELL_GROUP_SOURCE).filter(level)
                // Markers always draw but still claim their space, so a base-map place name that would sit under one is dropped.
                .iconImage(Expression.get(GROUP_IMAGE)).iconSize(scale).iconAllowOverlap(true).iconIgnorePlacement(false)
                .symbolSortKey(Expression.get(GROUP_COUNT)).minZoom(zoom).maxZoom(zoom + GROUP_ZOOM_STEP));
            if (named && zoom < CELL_NAME_MAX_ZOOM) addNameLayer(context, style, CELL_GROUP_NAME_LAYER + step, level, scale).minZoom(zoom).maxZoom(zoom + GROUP_ZOOM_STEP);
        }
    }

    /** One rendered hit test decides between group marker or name, polygon and blank space. */
    private static void listenCellTaps(MapView map) {
        if (map.getTag(R.id.map_cell_badge_click) != null) return;
        List<String> tappable = new ArrayList<>(groupLayers());
        tappable.add(CELL_FILL_LAYER);
        OnMapClickListener listener = point -> {
            if (!(map.getTag(R.id.map_cell_tap) instanceof CellTaps taps)) return true;
            MapboxMap mapbox = mapboxMap(map);
            com.mapbox.maps.CameraState camera = mapbox.getCameraState();
            ScreenCoordinate finger = mapbox.pixelForCoordinate(point);
            mapbox.queryRenderedFeatures(new RenderedQueryGeometry(finger),
                new RenderedQueryOptions(tappable, null), result -> map.post(() -> {
                    if (map.getTag(R.id.map_cell_tap) != taps || !map.isAttachedToWindow()
                            || !camera.equals(mapbox.getCameraState())) return;
                    List<QueriedRenderedFeature> hits = result.getValue();
                    if (hits == null) return; // A failed query is not blank map space.
                    // Markers take precedence even where they cover a polygon.
                    for (QueriedRenderedFeature hit : hits) {
                        Feature feature = hit.getQueriedFeature().getFeature();
                        if (openGroup(map, mapbox, feature)) return;
                    }
                    for (QueriedRenderedFeature hit : hits) {
                        Feature feature = hit.getQueriedFeature().getFeature();
                        if (!feature.hasProperty(PolygonAnnotation.ID_KEY)) continue;
                        String id = taps.cells().get(feature.getStringProperty(PolygonAnnotation.ID_KEY));
                        if (id != null) { taps.cell().open(id); return; }
                    }
                    if (!hits.isEmpty() || taps.blank() == null) return;
                    double half = map.getResources().getDimension(R.dimen.home_cell_touch_target) / 2.0;
                    ScreenBox target = new ScreenBox(new ScreenCoordinate(finger.getX() - half, finger.getY() - half),
                            new ScreenCoordinate(finger.getX() + half, finger.getY() + half));
                    mapbox.queryRenderedFeatures(new RenderedQueryGeometry(target),
                        new RenderedQueryOptions(tappable, null), nearby -> map.post(() -> {
                            if (map.getTag(R.id.map_cell_tap) != taps || !map.isAttachedToWindow()
                                    || !camera.equals(mapbox.getCameraState())) return;
                            List<QueriedRenderedFeature> candidates = nearby.getValue();
                            if (candidates == null) return;
                            Feature nearest = null;
                            double distance = Double.MAX_VALUE;
                            boolean symbol = false;
                            for (QueriedRenderedFeature candidate : candidates) {
                                Feature feature = candidate.getQueriedFeature().getFeature();
                                boolean marker = feature.geometry() instanceof Point && feature.hasProperty(GROUP_COUNT);
                                Point centre;
                                if (marker) centre = (Point) feature.geometry();
                                else if (feature.geometry() instanceof Polygon polygon && feature.hasProperty(PolygonAnnotation.ID_KEY)
                                        && taps.cells().containsKey(feature.getStringProperty(PolygonAnnotation.ID_KEY)))
                                    centre = centroid(polygon.coordinates().get(0));
                                else continue;
                                ScreenCoordinate pixel = mapbox.pixelForCoordinate(centre);
                                double dx = pixel.getX() - finger.getX(), dy = pixel.getY() - finger.getY();
                                if (Math.abs(dx) > half || Math.abs(dy) > half) continue;
                                double squared = dx * dx + dy * dy;
                                if ((!symbol && marker) || (symbol == marker && squared < distance)) {
                                    nearest = feature; distance = squared; symbol = marker;
                                }
                            }
                            if (nearest != null) {
                                if (!openGroup(map, mapbox, nearest))
                                    taps.cell().open(taps.cells().get(nearest.getStringProperty(PolygonAnnotation.ID_KEY)));
                                return;
                            }
                            // A rejected navigation leaves the home map ready for the next eligible tap.
                            if (taps.blank().open()) map.setTag(R.id.map_cell_tap, null);
                        }));
                }));
            return true;
        };
        map.setTag(R.id.map_cell_badge_click, listener);
        GesturesUtils.getGestures(map).addOnMapClickListener(listener);
    }

    /** A group's name in a white pill just under its marker; names never collide because groups are spaced to leave room for them. */
    private static double markerScale(double zoom) {
        double t = Math.max(0, Math.min(1, (zoom - MARKER_SMALL_ZOOM) / (MARKER_FULL_ZOOM - MARKER_SMALL_ZOOM)));
        return MARKER_SMALL_SCALE + t * (1 - MARKER_SMALL_SCALE);
    }

    /** The name pill sits just under its marker, drawn at {@code scale} of its full size. */
    private static SymbolLayer addNameLayer(Context context, Style style, String layerId, Expression level, double scale) {
        float density = context.getResources().getDisplayMetrics().density;
        double textSize = context.getResources().getDimension(R.dimen.cell_region_text) / density;
        SymbolLayer layer = new SymbolLayer(layerId, CELL_GROUP_SOURCE)
            .filter(Expression.all(level, Expression.has(GROUP_NAME)))
            .textField(Expression.get(GROUP_NAME)).textSize(textSize).textColor(ContextCompat.getColor(context, R.color.map_cell_line))
            .textVariableAnchor(List.of("top"))
            .textRadialOffset(Expression.division(Expression.sum(Expression.division(Expression.get(GROUP_SIZE), Expression.literal(2.0 / scale)),
                Expression.literal(2.0)), Expression.literal(textSize)))
            .textAllowOverlap(true).textIgnorePlacement(true).iconAllowOverlap(true).iconIgnorePlacement(true)
            .iconImage(NAME_PILL).iconTextFit(IconTextFit.WIDTH);
        LayerUtils.addLayer(style, layer);
        return layer;
    }

    /** One pill for every name: only its straight middle stretches to the name's width, so the round ends keep their shape. */
    private static void addNamePill(Context context, Style style) {
        float density = context.getResources().getDisplayMetrics().density;
        float stroke = density;
        int height = Math.round(context.getResources().getDimension(R.dimen.cell_region_text) * 1.2f + 6 * density), width = height + Math.round(4 * density);
        float radius = height / 2f;
        android.graphics.Bitmap pill = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(pill);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        android.graphics.RectF box = new android.graphics.RectF(stroke / 2, stroke / 2, width - stroke / 2, height - stroke / 2);
        paint.setColor(ContextCompat.getColor(context, R.color.map_marker_stroke));
        canvas.drawRoundRect(box, radius, radius, paint);
        paint.setStyle(android.graphics.Paint.Style.STROKE);
        paint.setStrokeWidth(stroke);
        paint.setColor(ContextCompat.getColor(context, R.color.map_cell_line));
        canvas.drawRoundRect(box, radius, radius, paint);
        style.addStyleImage(NAME_PILL, density, ExtensionUtils.toMapboxImage(pill), false, List.of(new ImageStretches(radius, width - radius)), List.of(),
            new ImageContent(radius, 0, width - radius, height));
    }

    /** A single cell zooms in until its own hexagon shows; a group zooms to fit its cells, at least one zoom in so it starts to split. */
    private static boolean openGroup(MapView map, MapboxMap mapbox, Feature feature) {
        if (!feature.hasProperty(GROUP_COUNT) || !(feature.geometry() instanceof Point centre)) return false;
        Point target = centre;
        double zoom = CELL_FOCUS_ZOOM;
        if (feature.getNumberProperty(GROUP_COUNT).intValue() > 1) {
            double[] box = new double[GROUP_BOUNDS.length];
            for (int side = 0; side < box.length; side++) box[side] = feature.getNumberProperty(GROUP_BOUNDS[side]).doubleValue();
            CameraOptions fitted = fitCamera(map, List.of(Point.fromLngLat(box[0], box[2]), Point.fromLngLat(box[1], box[3])), false);
            zoom = Math.max(fitted.getZoom() == null ? 0 : fitted.getZoom(), feature.getNumberProperty(GROUP_ZOOM).doubleValue() + 1);
            if (fitted.getCenter() != null) target = fitted.getCenter();
        }
        com.mapbox.maps.plugin.animation.CameraAnimationsUtils.easeTo(mapbox, new CameraOptions.Builder().center(target).zoom(zoom).build(),
            new com.mapbox.maps.plugin.animation.MapAnimationOptions.Builder().duration(450L).build(), null);
        return true;
    }

    /** Invalidates in-flight style/query callbacks before the owning fragment view is removed. */
    public static void clearCellTaps(MapView map) {
        map.setTag(R.id.map_cell_tap, null);
        if (map.getTag(R.id.map_cell_badge_click) instanceof OnMapClickListener listener)
            GesturesUtils.getGestures(map).removeOnMapClickListener(listener);
        map.setTag(R.id.map_cell_badge_click, null);
    }

    /**
     * A group marker. One cell is a plain photo badge; several cells split the hexagon into two halves or, like a cube, three rhombi, each
     * showing one of the group's newest photos. The hexagon grows with the cell count (1, 2-9, 10+) instead of printing a number.
     */
    private static android.graphics.Bitmap groupBadge(Context context, List<android.graphics.Bitmap> photos, int count) {
        int size = context.getResources().getDimensionPixelSize(groupSize(count));
        if (count == 1) return cellBadge(context, photos.get(0), size);
        float density = context.getResources().getDisplayMetrics().density;
        android.graphics.Bitmap output = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(output);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.FILTER_BITMAP_FLAG);
        float centre = size / 2f, radius = size / 2f, inner = radius - 4 * density;
        int light = ContextCompat.getColor(context, R.color.map_marker_stroke), dark = ContextCompat.getColor(context, R.color.map_cell_line);
        paint.setColor(light);
        canvas.drawPath(hexagon(centre, radius), paint);
        paint.setColor(dark);
        canvas.drawPath(hexagon(centre, radius - 2 * density), paint);
        android.graphics.PointF[] corner = new android.graphics.PointF[6];
        for (int index = 0; index < 6; index++) {
            double angle = Math.toRadians(60 * index - 90);
            corner[index] = new android.graphics.PointF(centre + (float) (inner * Math.cos(angle)), centre + (float) (inner * Math.sin(angle)));
        }
        android.graphics.PointF middle = new android.graphics.PointF(centre, centre);
        // Corners run clockwise from the top: halves split top to bottom; rhombi meet in the middle at the top and both lower corners.
        android.graphics.PointF[][] pieces = Math.min(count, GROUP_PHOTOS) == 2
            ? new android.graphics.PointF[][] {{corner[0], corner[5], corner[4], corner[3]}, {corner[0], corner[1], corner[2], corner[3]}}
            : new android.graphics.PointF[][] {{middle, corner[4], corner[5], corner[0]}, {middle, corner[0], corner[1], corner[2]}, {middle, corner[2], corner[3], corner[4]}};
        for (int index = 0; index < pieces.length; index++) {
            android.graphics.Path piece = new android.graphics.Path();
            piece.moveTo(pieces[index][0].x, pieces[index][0].y);
            for (int point = 1; point < pieces[index].length; point++) piece.lineTo(pieces[index][point].x, pieces[index][point].y);
            piece.close();
            android.graphics.Bitmap photo = index < photos.size() ? photos.get(index) : null;
            paint.setShader(null);
            paint.setColor(light);
            if (photo != null) {
                android.graphics.RectF box = new android.graphics.RectF();
                piece.computeBounds(box, true);
                float scale = Math.max(box.width() / photo.getWidth(), box.height() / photo.getHeight());
                android.graphics.Matrix cover = new android.graphics.Matrix();
                cover.setScale(scale, scale);
                cover.postTranslate(box.centerX() - photo.getWidth() * scale / 2f, box.centerY() - photo.getHeight() * scale / 2f);
                android.graphics.BitmapShader shader = new android.graphics.BitmapShader(photo, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
                shader.setLocalMatrix(cover);
                paint.setShader(shader);
            }
            canvas.drawPath(piece, paint);
        }
        paint.setShader(null);
        paint.setColor(light);
        paint.setStyle(android.graphics.Paint.Style.STROKE);
        paint.setStrokeWidth(1.5f * density);
        if (pieces.length == 2) canvas.drawLine(corner[0].x, corner[0].y, corner[3].x, corner[3].y, paint);
        else for (int index : new int[] {0, 2, 4}) canvas.drawLine(centre, centre, corner[index].x, corner[index].y, paint);
        return output;
    }

    private static int groupSize(int count) {
        return count == 1 ? R.dimen.cell_badge_size : count < 10 ? R.dimen.cell_cluster_badge_size : R.dimen.cell_group_large_size;
    }

    /** Pointy-top hexagon badge of {@code size} pixels: a light rim, a dark ring, then the photo (or a light face when there is none). */
    private static android.graphics.Bitmap cellBadge(Context context, @Nullable android.graphics.Bitmap photo, int size) {
        float density = context.getResources().getDisplayMetrics().density;
        android.graphics.Bitmap output = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(output);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.FILTER_BITMAP_FLAG);
        float centre = size / 2f, radius = size / 2f;
        int light = ContextCompat.getColor(context, R.color.map_marker_stroke), dark = ContextCompat.getColor(context, R.color.map_cell_line);
        paint.setColor(light);
        canvas.drawPath(hexagon(centre, radius), paint);
        paint.setColor(dark);
        canvas.drawPath(hexagon(centre, radius - 2 * density), paint);
        android.graphics.Path inner = hexagon(centre, radius - 4 * density);
        if (photo == null) { paint.setColor(light); canvas.drawPath(inner, paint); return output; }
        float scale = Math.max(size / (float) photo.getWidth(), size / (float) photo.getHeight());
        android.graphics.Matrix cover = new android.graphics.Matrix();
        cover.setScale(scale, scale);
        cover.postTranslate((size - photo.getWidth() * scale) / 2f, (size - photo.getHeight() * scale) / 2f);
        android.graphics.BitmapShader shader = new android.graphics.BitmapShader(photo, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
        shader.setLocalMatrix(cover);
        paint.setShader(shader);
        canvas.drawPath(inner, paint);
        return output;
    }

    private static android.graphics.Path hexagon(float centre, float radius) {
        android.graphics.Path path = new android.graphics.Path();
        for (int corner = 0; corner < 6; corner++) {
            double angle = Math.toRadians(60 * corner - 90);
            float x = centre + (float) (radius * Math.cos(angle)), y = centre + (float) (radius * Math.sin(angle));
            if (corner == 0) path.moveTo(x, y); else path.lineTo(x, y);
        }
        path.close();
        return path;
    }

    /**
     * Fills one cell's hexagon with its latest photo. The photo is clipped to the hexagon in a bitmap that spans the ring's bounding box and
     * is placed as a georeferenced image, so it scales with the map and stays inside the outline at every zoom.
     */
    public static void showCellPhoto(MapView map, String cellId, List<Point> ring, android.graphics.Bitmap photo) {
        mapboxMap(map).getStyle(style -> {
            double west = Double.MAX_VALUE, east = -Double.MAX_VALUE, south = Double.MAX_VALUE, north = -Double.MAX_VALUE;
            for (Point point : ring) {
                west = Math.min(west, point.longitude()); east = Math.max(east, point.longitude());
                south = Math.min(south, point.latitude()); north = Math.max(north, point.latitude());
            }
            String id = CELL_PHOTO_PREFIX + cellId;
            removeCellPhoto(style, id);
            ImageSource source = new ImageSource.Builder(id).coordinates(List.of(
                List.of(west, north), List.of(east, north), List.of(east, south), List.of(west, south))).build();
            SourceUtils.addSource(style, source);
            ImageSourceExtKt.updateImage(source, hexagonPhoto(ring, photo, west, south, east, north));
            LayerUtils.addLayerBelow(style, new RasterLayer(id, id).rasterFadeDuration(0.0), CELL_OUTLINE_LAYER);
            cellPhotos(map).add(id);
            cellPhotoBitmaps(map).put(cellId, photo);
            for (Map.Entry<String, GroupImage> image : groupImages(map).entrySet())
                if (image.getValue().photos().contains(cellId)) style.addImage(image.getKey(), groupBadge(map.getContext(), photosOf(map, image.getValue()), image.getValue().count()));
        });
    }

    /** A group's loaded photos in its order; a photo not loaded yet is null and leaves its piece blank. */
    private static List<android.graphics.Bitmap> photosOf(MapView map, GroupImage image) {
        List<android.graphics.Bitmap> photos = new ArrayList<>();
        for (String cellId : image.photos()) photos.add(cellPhotoBitmaps(map).get(cellId));
        return photos;
    }

    /** Each loaded cell photo by cell id, so a group drawn later still gets its photo. */
    @SuppressWarnings("unchecked")
    private static Map<String, android.graphics.Bitmap> cellPhotoBitmaps(MapView map) {
        if (map.getTag(R.id.map_cell_photo_bitmaps) instanceof Map<?, ?> existing) return (Map<String, android.graphics.Bitmap>) existing;
        Map<String, android.graphics.Bitmap> created = new HashMap<>();
        map.setTag(R.id.map_cell_photo_bitmaps, created);
        return created;
    }

    /** The group marker images in the style, so a photo that arrives later repaints the groups showing it. */
    @SuppressWarnings("unchecked")
    private static Map<String, GroupImage> groupImages(MapView map) {
        if (map.getTag(R.id.map_cell_group_images) instanceof Map<?, ?> existing) return (Map<String, GroupImage>) existing;
        Map<String, GroupImage> created = new HashMap<>();
        map.setTag(R.id.map_cell_group_images, created);
        return created;
    }

    /** The photo centre-cropped to the ring's bounding box and masked to the hexagon; y uses Web Mercator so it matches the map projection. */
    private static android.graphics.Bitmap hexagonPhoto(List<Point> ring, android.graphics.Bitmap photo, double west, double south, double east, double north) {
        double x0 = mercatorX(west), spanX = mercatorX(east) - x0, y0 = mercatorY(north), spanY = mercatorY(south) - y0;
        int width = CELL_PHOTO_WIDTH_PX, height = Math.max(1, (int) Math.round(width * spanY / spanX));
        android.graphics.Path hexagon = new android.graphics.Path();
        for (int index = 0; index < ring.size(); index++) {
            float x = (float) ((mercatorX(ring.get(index).longitude()) - x0) / spanX * width);
            float y = (float) ((mercatorY(ring.get(index).latitude()) - y0) / spanY * height);
            if (index == 0) hexagon.moveTo(x, y); else hexagon.lineTo(x, y);
        }
        hexagon.close();
        float scale = Math.max(width / (float) photo.getWidth(), height / (float) photo.getHeight());
        android.graphics.Matrix cover = new android.graphics.Matrix();
        cover.setScale(scale, scale);
        cover.postTranslate((width - photo.getWidth() * scale) / 2f, (height - photo.getHeight() * scale) / 2f);
        android.graphics.BitmapShader shader = new android.graphics.BitmapShader(photo, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
        shader.setLocalMatrix(cover);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.FILTER_BITMAP_FLAG);
        paint.setShader(shader);
        android.graphics.Bitmap output = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888);
        new android.graphics.Canvas(output).drawPath(hexagon, paint);
        return output;
    }

    @SuppressWarnings("unchecked")
    private static List<String> cellPhotos(MapView map) {
        if (map.getTag(R.id.map_cell_photos) instanceof List<?> existing) return (List<String>) existing;
        List<String> created = new ArrayList<>();
        map.setTag(R.id.map_cell_photos, created);
        return created;
    }

    private static void removeCellPhoto(Style style, String id) {
        if (style.styleLayerExists(id)) style.removeStyleLayer(id);
        if (style.styleSourceExists(id)) style.removeStyleSource(id);
    }

    /** Keeps the Mapbox logo and attribution visible above a bar that floats over the bottom of the map. */
    public static void insetOrnaments(MapView map, int bottomPx) {
        LogoUtils.getLogo(map).setMarginBottom(bottomPx);
        AttributionUtils.getAttribution(map).setMarginBottom(bottomPx);
    }

    /** Vertex average of a hexagon ring, ignoring the closing point that repeats the first vertex. */
    public static Point centroid(List<Point> ring) {
        int count = ring.size() > 1 && ring.get(0).equals(ring.get(ring.size() - 1)) ? ring.size() - 1 : ring.size();
        double lng = 0, lat = 0;
        for (int i = 0; i < count; i++) { lng += ring.get(i).longitude(); lat += ring.get(i).latitude(); }
        return Point.fromLngLat(lng / count, lat / count);
    }

    public static void clearCellPhotos(MapView map) {
        cellPhotoBitmaps(map).clear();
        List<String> photos = cellPhotos(map);
        if (photos.isEmpty()) return;
        List<String> removed = new ArrayList<>(photos);
        photos.clear();
        mapboxMap(map).getStyle(style -> { for (String id : removed) removeCellPhoto(style, id); });
    }

    public static void center(MapView map, double latitude, double longitude, double zoom) {
        mapboxMap(map).setCamera(new CameraOptions.Builder().center(Point.fromLngLat(longitude, latitude)).zoom(zoom).build());
    }

    /** One point centres at street zoom; several are fitted once the view has a size. */
    public static void fit(MapView map, List<Point> points) {
        fit(map, points, false);
    }

    /** Centers one place at street zoom, as when a stop is picked from the schedule list. */
    /** Centers on a point at neighborhood zoom, wide enough to see nearby stops, as for the user's own position. */
    static void around(MapView map, Point point) {
        mapboxMap(map).setCamera(new CameraOptions.Builder().center(point).zoom(PLACE_ZOOM).build());
    }

    static void focus(MapView map, Point point) {
        mapboxMap(map).setCamera(new CameraOptions.Builder().center(point).zoom(PLACE_ZOOM + 2).build());
    }

    public static void fit(MapView map, List<Point> points, boolean home) {
        if (points.isEmpty()) return;
        if (points.size() == 1) {
            mapboxMap(map).setCamera(new CameraOptions.Builder().center(points.get(0)).zoom(home ? HOME_MAX_ZOOM : PLACE_ZOOM).build());
            return;
        }
        if (map.getWidth() == 0 || map.getHeight() == 0) {
            map.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View view, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    if (r - l == 0 || b - t == 0) return;
                    view.removeOnLayoutChangeListener(this); fitBounds(map, points, home);
                }
            });
            return;
        }
        fitBounds(map, points, home);
    }

    private static MapboxMap mapboxMap(MapView map) { return map.getMapboxMap(); }

    /** Keeps the top and bottom edges of the map, covered by controls or a sheet, out of fitting and centering. */
    static void reserve(MapView map, int top, int bottom) {
        mapboxMap(map).setCamera(new CameraOptions.Builder().padding(new EdgeInsets(top, 0, bottom, 0)).build());
    }

    private static void fitBounds(MapView map, List<Point> points, boolean home) {
        mapboxMap(map).setCamera(fitCamera(map, points, home));
    }

    private static CameraOptions fitCamera(MapView map, List<Point> points, boolean home) {
        double west = 180, east = -180, south = 90, north = -90;
        EdgeInsets reserved = mapboxMap(map).getCameraState().getPadding();
        for (Point point : points) { west = Math.min(west, point.longitude()); east = Math.max(east, point.longitude()); south = Math.min(south, point.latitude()); north = Math.max(north, point.latitude()); }
        float density = map.getResources().getDisplayMetrics().density;
        double padding = map.getResources().getDimension(R.dimen.map_bounds_padding) / density;
        double vertical = home ? map.getResources().getDimension(R.dimen.home_map_vertical_padding) / density : padding;
        double width = Math.max(1, (map.getWidth() - reserved.getLeft() - reserved.getRight()) / density - 2 * padding);
        double height = Math.max(1, (map.getHeight() - reserved.getTop() - reserved.getBottom()) / density - 2 * vertical);
        double x0 = mercatorX(west), x1 = mercatorX(east), y0 = mercatorY(north), y1 = mercatorY(south);
        double zoom = Math.min(log2(width / (Math.max(x1 - x0, 1e-9) * TILE_SIZE)), log2(height / (Math.max(y1 - y0, 1e-9) * TILE_SIZE)));
        double centerLat = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - (y0 + y1)))));
        return new CameraOptions.Builder().center(Point.fromLngLat((west + east) / 2, centerLat)).zoom(Math.min(zoom, home ? HOME_MAX_ZOOM : PLACE_ZOOM)).build();
    }

    private static double mercatorX(double longitude) { return (longitude + 180) / 360; }
    private static double mercatorY(double latitude) {
        double radians = Math.toRadians(latitude);
        return (1 - Math.log(Math.tan(radians) + 1 / Math.cos(radians)) / Math.PI) / 2;
    }
    private static double log2(double value) { return Math.log(value) / Math.log(2); }
}
