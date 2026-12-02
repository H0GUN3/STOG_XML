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
    private static final String CELL_BADGE_SOURCE = "stog-cell-badges", CELL_BADGE_LAYER = "stog-cell-badge", CELL_CLUSTER_LAYER = "stog-cell-cluster";
    private static final String CELL_BADGE_IMAGE_PREFIX = "stog-cell-badge-", CELL_CLUSTER_IMAGE = "stog-cell-cluster-badge";
    private static final String CELL_ID = "cell_id", BADGE_IMAGE = "badge", POINT_COUNT = "point_count";
    /** Below this zoom a res-10 hexagon is a few pixels wide, so fixed-size badges stand in for it; from here the real hexagons take over. */
    private static final double CELL_BADGE_MAX_ZOOM = 14.0;
    /** Badges closer than this many screen pixels merge into one counted badge; clustering stops one level before real hexagons appear. */
    private static final long CELL_CLUSTER_RADIUS = 36L, CELL_CLUSTER_MAX_ZOOM = 13L;
    private static final int CELL_PHOTO_WIDTH_PX = 256;

    /** A schedule place carries its day and that day's color; places of one day are joined by a line in visiting order. */
    record MapPlace(String placeId, String name, Point point, @Nullable Integer color, @Nullable Integer day, @Nullable Integer order) {
        MapPlace(String placeId, String name, Point point) { this(placeId, name, point, null, null, null); }
    }
    interface PlaceTap { void open(String placeId); }
    public record CellShape(String cellId, List<Point> ring) {}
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
        fit(map, places.stream().map(MapPlace::point).toList());
    }

    /**
     * My CELLs as filled hexagons; tapping a hexagon reports its cell id. Annotation managers are kept per map so a redraw replaces them.
     * A res-10 hexagon vanishes at city zoom, so below {@link #CELL_BADGE_MAX_ZOOM} each cell is also a fixed-screen-size hexagon badge,
     * and nearby badges merge into one badge showing their count. The outline layer has a fixed id so cell photos can be placed under it.
     */
    public static void showCells(MapView map, List<CellShape> shapes, CellTap tap, @Nullable BlankTap blankTap) {
        CellTaps taps = new CellTaps(new HashMap<>(), tap, blankTap);
        map.setTag(R.id.map_cell_tap, taps);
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
            List<Feature> badges = new ArrayList<>();
            int fill = ContextCompat.getColor(map.getContext(), R.color.map_cell_fill), line = ContextCompat.getColor(map.getContext(), R.color.map_cell_line);
            for (CellShape shape : shapes) {
                PolygonAnnotation polygon = polygons.create(new PolygonAnnotationOptions().withPoints(List.of(shape.ring())).withFillColor(fill).withFillOpacity(0.3).withFillOutlineColor(line));
                taps.cells().put(polygon.getId(), shape.cellId());
                // A light halo under the brand line keeps the edge readable on both photos and map tiles; round joins soften the corners.
                outlines.create(new PolylineAnnotationOptions().withPoints(shape.ring()).withLineColor(dotStroke).withLineWidth(6.0)
                    .withLineJoin(LineJoin.ROUND).withLineOpacity(0.9).withLineSortKey(0.0));
                outlines.create(new PolylineAnnotationOptions().withPoints(shape.ring()).withLineColor(line).withLineWidth(3.0)
                    .withLineJoin(LineJoin.ROUND).withLineSortKey(1.0));
                Feature badge = Feature.fromGeometry(centroid(shape.ring()));
                badge.addStringProperty(CELL_ID, shape.cellId());
                badge.addStringProperty(BADGE_IMAGE, CELL_BADGE_IMAGE_PREFIX + shape.cellId());
                badges.add(badge);
                style.addImage(CELL_BADGE_IMAGE_PREFIX + shape.cellId(), cellBadge(map.getContext(), null, null));
            }
            showBadges(map, style, FeatureCollection.fromFeatures(badges));
            listenCellTaps(map);
        });
    }

    private static void showBadges(MapView map, Style style, FeatureCollection badges) {
        for (String layer : List.of(CELL_CLUSTER_LAYER, CELL_BADGE_LAYER)) if (style.styleLayerExists(layer)) style.removeStyleLayer(layer);
        if (style.styleSourceExists(CELL_BADGE_SOURCE)) style.removeStyleSource(CELL_BADGE_SOURCE);
        SourceUtils.addSource(style, new GeoJsonSource.Builder(CELL_BADGE_SOURCE).featureCollection(badges)
            .cluster(true).clusterRadius(CELL_CLUSTER_RADIUS).clusterMaxZoom(CELL_CLUSTER_MAX_ZOOM).build());
        style.addImage(CELL_CLUSTER_IMAGE, cellBadge(map.getContext(), null, ContextCompat.getColor(map.getContext(), R.color.map_cell_line)));
        // Above this zoom the cell's own photo hexagon is large enough; a badge on top of it would draw the cell twice.
        LayerUtils.addLayer(style, new SymbolLayer(CELL_BADGE_LAYER, CELL_BADGE_SOURCE).filter(Expression.not(Expression.has(POINT_COUNT)))
            .iconImage(Expression.get(BADGE_IMAGE)).iconAllowOverlap(true).iconIgnorePlacement(true).maxZoom(CELL_BADGE_MAX_ZOOM));
        LayerUtils.addLayer(style, new SymbolLayer(CELL_CLUSTER_LAYER, CELL_BADGE_SOURCE).filter(Expression.has(POINT_COUNT))
            .iconImage(CELL_CLUSTER_IMAGE).iconAllowOverlap(true).iconIgnorePlacement(true)
            .textField(Expression.get("point_count_abbreviated")).textSize(12.0).textAllowOverlap(true).textIgnorePlacement(true)
            .textColor(ContextCompat.getColor(map.getContext(), R.color.map_marker_stroke)).maxZoom(CELL_BADGE_MAX_ZOOM));
    }

    /** One rendered hit test decides between badge, cluster, polygon and blank space. */
    private static void listenCellTaps(MapView map) {
        if (map.getTag(R.id.map_cell_badge_click) != null) return;
        OnMapClickListener listener = point -> {
            if (!(map.getTag(R.id.map_cell_tap) instanceof CellTaps taps)) return true;
            MapboxMap mapbox = mapboxMap(map);
            com.mapbox.maps.CameraState camera = mapbox.getCameraState();
            ScreenCoordinate finger = mapbox.pixelForCoordinate(point);
            mapbox.queryRenderedFeatures(new RenderedQueryGeometry(finger),
                new RenderedQueryOptions(Arrays.asList(CELL_BADGE_LAYER, CELL_CLUSTER_LAYER, CELL_FILL_LAYER), null), result -> map.post(() -> {
                    if (map.getTag(R.id.map_cell_tap) != taps || !map.isAttachedToWindow()
                            || !camera.equals(mapbox.getCameraState())) return;
                    List<QueriedRenderedFeature> hits = result.getValue();
                    if (hits == null) return; // A failed query is not blank map space.
                    // Badges take precedence even where they cover a polygon.
                    for (QueriedRenderedFeature hit : hits) {
                        Feature feature = hit.getQueriedFeature().getFeature();
                        if (openCellBadge(mapbox, taps, feature)) return;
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
                        new RenderedQueryOptions(Arrays.asList(CELL_BADGE_LAYER, CELL_CLUSTER_LAYER, CELL_FILL_LAYER), null), nearby -> map.post(() -> {
                            if (map.getTag(R.id.map_cell_tap) != taps || !map.isAttachedToWindow()
                                    || !camera.equals(mapbox.getCameraState())) return;
                            List<QueriedRenderedFeature> candidates = nearby.getValue();
                            if (candidates == null) return;
                            Feature nearest = null;
                            double distance = Double.MAX_VALUE;
                            boolean symbol = false;
                            for (QueriedRenderedFeature candidate : candidates) {
                                Feature feature = candidate.getQueriedFeature().getFeature();
                                boolean badge = feature.geometry() instanceof Point
                                        && (feature.hasProperty(CELL_ID) || feature.hasProperty(POINT_COUNT));
                                Point centre;
                                if (badge) centre = (Point) feature.geometry();
                                else if (feature.geometry() instanceof Polygon polygon && feature.hasProperty(PolygonAnnotation.ID_KEY)
                                        && taps.cells().containsKey(feature.getStringProperty(PolygonAnnotation.ID_KEY)))
                                    centre = centroid(polygon.coordinates().get(0));
                                else continue;
                                ScreenCoordinate pixel = mapbox.pixelForCoordinate(centre);
                                double dx = pixel.getX() - finger.getX(), dy = pixel.getY() - finger.getY();
                                if (Math.abs(dx) > half || Math.abs(dy) > half) continue;
                                double squared = dx * dx + dy * dy;
                                if ((!symbol && badge) || (symbol == badge && squared < distance)) {
                                    nearest = feature; distance = squared; symbol = badge;
                                }
                            }
                            if (nearest != null) {
                                if (!openCellBadge(mapbox, taps, nearest))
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

    private static boolean openCellBadge(MapboxMap mapbox, CellTaps taps, Feature feature) {
        if (feature.hasProperty(POINT_COUNT) && feature.geometry() instanceof Point centre) {
            mapbox.setCamera(new CameraOptions.Builder().center(centre).zoom(mapbox.getCameraState().getZoom() + 2).build());
            return true;
        }
        if (feature.hasProperty(CELL_ID)) {
            taps.cell().open(feature.getStringProperty(CELL_ID));
            return true;
        }
        return false;
    }

    /** Invalidates in-flight style/query callbacks before the owning fragment view is removed. */
    public static void clearCellTaps(MapView map) {
        map.setTag(R.id.map_cell_tap, null);
        if (map.getTag(R.id.map_cell_badge_click) instanceof OnMapClickListener listener)
            GesturesUtils.getGestures(map).removeOnMapClickListener(listener);
        map.setTag(R.id.map_cell_badge_click, null);
    }

    /**
     * Fixed-size pointy-top hexagon badge: a light rim, a dark ring, then the photo (or a light face when there is none).
     * A non-null face colour paints a solid face instead, used for counted badges.
     */
    private static android.graphics.Bitmap cellBadge(Context context, @Nullable android.graphics.Bitmap photo, @Nullable Integer face) {
        float density = context.getResources().getDisplayMetrics().density;
        int size = context.getResources().getDimensionPixelSize(R.dimen.cell_badge_size);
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
        if (face != null) { paint.setColor(face); canvas.drawPath(inner, paint); return output; }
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
            style.addImage(CELL_BADGE_IMAGE_PREFIX + cellId, cellBadge(map.getContext(), photo, null));
        });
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
            mapboxMap(map).setCamera(new CameraOptions.Builder().center(points.get(0)).zoom(PLACE_ZOOM).build());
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
        mapboxMap(map).setCamera(new CameraOptions.Builder().center(Point.fromLngLat((west + east) / 2, centerLat))
            .zoom(Math.min(zoom, PLACE_ZOOM)).build());
    }

    private static double mercatorX(double longitude) { return (longitude + 180) / 360; }
    private static double mercatorY(double latitude) {
        double radians = Math.toRadians(latitude);
        return (1 - Math.log(Math.tan(radians) + 1 / Math.cos(radians)) / Math.PI) / 2;
    }
    private static double log2(double value) { return Math.log(value) / Math.log(2); }
}
