package com.stog.app.trip;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.mapbox.geojson.Point;
import com.mapbox.maps.CameraOptions;
import com.mapbox.maps.MapView;
import com.mapbox.maps.MapboxMap;
import com.mapbox.maps.Style;
import com.mapbox.maps.extension.localization.StyleInterfaceExtensionKt;
import com.mapbox.maps.extension.style.layers.properties.generated.TextAnchor;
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
import com.mapbox.maps.plugin.scalebar.ScaleBarUtils;
import com.stog.app.R;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Mapbox map inside a view-owned container; returns no map when the ignored local token resource is absent. */
public final class StogMap {
    private static final double PLACE_ZOOM = 14.0;
    private static final double TILE_SIZE = 512.0;

    record MapPlace(String placeId, String name, Point point) {}
    interface PlaceTap { void open(String placeId); }
    public record CellShape(String cellId, List<Point> ring) {}
    public interface CellTap { void open(String cellId); }
    private record Managers(CircleAnnotationManager markers, PointAnnotationManager labels) {}

    private StogMap() {}

    public static boolean available(Context context) {
        return context.getResources().getIdentifier("mapbox_access_token", "string", context.getPackageName()) != 0;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Nullable
    public static MapView attach(FrameLayout container) {
        container.removeAllViews();
        if (!available(container.getContext())) return null;
        MapView map = new MapView(container.getContext());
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

    private static void drawPlaces(MapView map, List<MapPlace> places, @Nullable PlaceTap tap) {
        AnnotationPlugin annotations = AnnotationsUtils.getAnnotations(map);
        if (map.getTag() instanceof Managers previous) { annotations.removeAnnotationManager(previous.markers()); annotations.removeAnnotationManager(previous.labels()); }
        CircleAnnotationManager markers = CircleAnnotationManagerKt.createCircleAnnotationManager(annotations, new AnnotationConfig());
        PointAnnotationManager labels = PointAnnotationManagerKt.createPointAnnotationManager(annotations, new AnnotationConfig());
        map.setTag(new Managers(markers, labels));
        labels.setTextAllowOverlap(false); labels.setTextIgnorePlacement(false);
        Context context = map.getContext();
        int fill = ContextCompat.getColor(context, R.color.map_marker), stroke = ContextCompat.getColor(context, R.color.map_marker_stroke);
        int text = ContextCompat.getColor(context, R.color.map_label), halo = ContextCompat.getColor(context, R.color.map_marker_stroke);
        Map<String, String> placeByMarker = new HashMap<>();
        for (MapPlace place : places) {
            CircleAnnotation marker = markers.create(new CircleAnnotationOptions().withPoint(place.point()).withCircleRadius(9.0)
                .withCircleColor(fill).withCircleStrokeColor(stroke).withCircleStrokeWidth(2.0));
            placeByMarker.put(marker.getId(), place.placeId());
            if (place.name() != null) labels.create(new PointAnnotationOptions().withPoint(place.point()).withTextField(place.name())
                .withTextSize(13.0).withTextAnchor(TextAnchor.TOP).withTextOffset(List.of(0.0, 1.0)).withTextColor(text)
                .withTextHaloColor(halo).withTextHaloWidth(3.0));
        }
        if (tap != null) markers.addClickListener(marker -> {
            String placeId = placeByMarker.get(marker.getId());
            if (placeId != null) tap.open(placeId);
            return placeId != null;
        });
        fit(map, places.stream().map(MapPlace::point).toList());
    }

    /** My CELLs as filled hexagons; tapping a hexagon reports its cell id. Annotation managers are kept per map so a redraw replaces them. */
    public static void showCells(MapView map, List<CellShape> shapes, CellTap tap) {
        mapboxMap(map).getStyle(style -> {
            AnnotationPlugin annotations = AnnotationsUtils.getAnnotations(map);
            if (map.getTag(R.id.map_cell_manager) instanceof PolygonAnnotationManager previous) annotations.removeAnnotationManager(previous);
            PolygonAnnotationManager polygons = PolygonAnnotationManagerKt.createPolygonAnnotationManager(annotations, new AnnotationConfig());
            map.setTag(R.id.map_cell_manager, polygons);
            if (map.getTag(R.id.map_cell_outline) instanceof PolylineAnnotationManager previousOutline) annotations.removeAnnotationManager(previousOutline);
            PolylineAnnotationManager outlines = PolylineAnnotationManagerKt.createPolylineAnnotationManager(annotations, new AnnotationConfig());
            map.setTag(R.id.map_cell_outline, outlines);
            int fill = ContextCompat.getColor(map.getContext(), R.color.map_cell_fill), line = ContextCompat.getColor(map.getContext(), R.color.map_marker);
            Map<String, String> cellByShape = new HashMap<>();
            for (CellShape shape : shapes) {
                PolygonAnnotation polygon = polygons.create(new PolygonAnnotationOptions().withPoints(List.of(shape.ring())).withFillColor(fill).withFillOpacity(0.45).withFillOutlineColor(line));
                cellByShape.put(polygon.getId(), shape.cellId());
                outlines.create(new PolylineAnnotationOptions().withPoints(shape.ring()).withLineColor(line).withLineWidth(2.5));
            }
            polygons.addClickListener(polygon -> { String id = cellByShape.get(polygon.getId()); if (id != null) tap.open(id); return id != null; });
        });
    }

    /** Adds one latest-photo thumbnail at a cell centre; managers are kept per map so a redraw replaces them. */
    public static void showCellPhoto(MapView map, Point center, android.graphics.Bitmap photo) {
        mapboxMap(map).getStyle(style -> {
            AnnotationPlugin annotations = AnnotationsUtils.getAnnotations(map);
            PointAnnotationManager photos;
            if (map.getTag(R.id.map_photo_manager) instanceof PointAnnotationManager existing) photos = existing;
            else { photos = PointAnnotationManagerKt.createPointAnnotationManager(annotations, new AnnotationConfig()); map.setTag(R.id.map_photo_manager, photos); }
            photos.create(new PointAnnotationOptions().withPoint(center).withIconImage(roundIcon(photo, ContextCompat.getColor(map.getContext(), R.color.map_marker_stroke))));
        });
    }

    /** Circular ARGB_8888 badge with a light ring so the photo sits inside the hexagon instead of covering it. */
    private static android.graphics.Bitmap roundIcon(android.graphics.Bitmap photo, int ringColor) {
        int size = Math.min(photo.getWidth(), photo.getHeight());
        android.graphics.Bitmap output = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(output);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        float radius = size / 2f, ring = Math.max(2f, size / 14f);
        paint.setColor(ringColor);
        canvas.drawCircle(radius, radius, radius, paint);
        paint.setShader(new android.graphics.BitmapShader(photo, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP));
        android.graphics.Matrix shift = new android.graphics.Matrix();
        shift.setTranslate(-(photo.getWidth() - size) / 2f, -(photo.getHeight() - size) / 2f);
        paint.getShader().setLocalMatrix(shift);
        canvas.drawCircle(radius, radius, radius - ring, paint);
        return output;
    }

    public static void clearCellPhotos(MapView map) {
        if (map.getTag(R.id.map_photo_manager) instanceof PointAnnotationManager existing) existing.deleteAll();
    }

    public static void center(MapView map, double latitude, double longitude, double zoom) {
        mapboxMap(map).setCamera(new CameraOptions.Builder().center(Point.fromLngLat(longitude, latitude)).zoom(zoom).build());
    }

    /** One point centres at street zoom; several are fitted once the view has a size. */
    public static void fit(MapView map, List<Point> points) {
        if (points.isEmpty()) return;
        if (points.size() == 1) {
            mapboxMap(map).setCamera(new CameraOptions.Builder().center(points.get(0)).zoom(PLACE_ZOOM).build());
            return;
        }
        if (map.getWidth() == 0 || map.getHeight() == 0) {
            map.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View view, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    if (r - l == 0 || b - t == 0) return;
                    view.removeOnLayoutChangeListener(this); fitBounds(map, points);
                }
            });
            return;
        }
        fitBounds(map, points);
    }

    private static MapboxMap mapboxMap(MapView map) { return map.getMapboxMap(); }

    private static void fitBounds(MapView map, List<Point> points) {
        double west = 180, east = -180, south = 90, north = -90;
        for (Point point : points) { west = Math.min(west, point.longitude()); east = Math.max(east, point.longitude()); south = Math.min(south, point.latitude()); north = Math.max(north, point.latitude()); }
        float density = map.getResources().getDisplayMetrics().density;
        double padding = map.getResources().getDimension(R.dimen.map_bounds_padding) / density;
        double width = Math.max(1, map.getWidth() / density - 2 * padding), height = Math.max(1, map.getHeight() / density - 2 * padding);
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
