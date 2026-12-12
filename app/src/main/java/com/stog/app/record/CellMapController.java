package com.stog.app.record;

import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.mapbox.geojson.Point;
import com.mapbox.maps.MapView;
import com.stog.app.R;
import com.stog.app.databinding.ItemCellRecordBinding;
import com.stog.app.databinding.SheetCellRecordsBinding;
import com.stog.app.trip.StogMap;

import java.util.ArrayList;
import java.util.List;

/**
 * My CELL map shared by Home and the Map tab: hexagons, hexagon-filling latest photos and the per-cell record sheet.
 * It holds views of one fragment view lifecycle only; the owner calls {@link #release()} from onDestroyView.
 */
public final class CellMapController {
    private static final double KOREA_SOUTH = 33.0, KOREA_WEST = 124.5, KOREA_NORTH = 38.7, KOREA_EAST = 131.0;
    private static final int MAX_MAP_PHOTOS = 30;

    private final Fragment owner;
    private final RecordViewModel records;
    private final int bottomInsetPx;
    @Nullable private final StogMap.BlankTap blankTap;
    private FrameLayout container;
    private View empty;
    private MapView map;
    private BottomSheetDialog sheet;
    private int photoGeneration;

    public CellMapController(Fragment owner, RecordViewModel records, FrameLayout container, View empty, int bottomInsetPx) {
        this(owner, records, container, empty, bottomInsetPx, null);
    }

    public CellMapController(Fragment owner, RecordViewModel records, FrameLayout container, View empty, int bottomInsetPx,
            @Nullable StogMap.BlankTap blankTap) {
        this.owner = owner;
        this.records = records;
        this.container = container;
        this.empty = empty;
        this.bottomInsetPx = bottomInsetPx;
        this.blankTap = blankTap;
        records.cells().observe(owner.getViewLifecycleOwner(), this::render);
        records.cellRecords().observe(owner.getViewLifecycleOwner(), this::renderSheet);
        records.loadCells(KOREA_SOUTH, KOREA_WEST, KOREA_NORTH, KOREA_EAST);
    }

    private void render(List<RecordViewModel.Cell> cells) {
        if (container == null) return;
        empty.setVisibility(cells.isEmpty() ? View.VISIBLE : View.GONE);
        if (map == null) {
            map = StogMap.attach(container);
            if (map != null && bottomInsetPx > 0) StogMap.insetOrnaments(map, bottomInsetPx);
        }
        if (map == null) { container.setVisibility(View.GONE); return; }
        List<StogMap.CellShape> shapes = new ArrayList<>();
        List<Point> centres = new ArrayList<>();
        for (RecordViewModel.Cell cell : cells) {
            shapes.add(new StogMap.CellShape(cell.cellId(), cell.ring(), cell.region(), cell.province(), cell.latestRecordId() != null));
            centres.add(StogMap.centroid(cell.ring()));
        }
        StogMap.showCells(map, shapes, records::openCell, blankTap, blankTap == null);
        StogMap.clearCellPhotos(map);
        int generation = ++photoGeneration;
        if (cells.isEmpty()) { StogMap.center(map, 36.3, 127.8, 5.5); return; }
        StogMap.fit(map, centres, blankTap != null);
        // A group shows its three newest pictured cells, so each 시군구's three newest load first.
        List<RecordViewModel.Cell> pictured = new ArrayList<>(), rest = new ArrayList<>();
        java.util.Map<String, Integer> perRegion = new java.util.HashMap<>();
        for (RecordViewModel.Cell cell : cells) {
            if (cell.latestRecordId() == null) continue;
            String region = cell.region() == null ? cell.cellId() : cell.province() + "/" + cell.region();
            (perRegion.merge(region, 1, Integer::sum) <= 3 ? pictured : rest).add(cell);
        }
        pictured.addAll(rest);
        if (pictured.size() > MAX_MAP_PHOTOS) pictured.subList(MAX_MAP_PHOTOS, pictured.size()).clear();
        List<String> recordIds = new ArrayList<>();
        for (RecordViewModel.Cell cell : pictured) recordIds.add(cell.latestRecordId());
        if (recordIds.isEmpty()) return;
        records.api().recordPreviews(recordIds, previews -> {
            for (RecordViewModel.Cell cell : pictured) {
                android.graphics.Bitmap preview = previews.get(cell.latestRecordId());
                if (map == null || generation != photoGeneration) { if (preview != null) preview.recycle(); continue; }
                if (preview != null) { StogMap.showCellPhoto(map, cell.cellId(), cell.ring(), preview); continue; }
                records.api().recordImage(cell.latestRecordId(), true, result -> {
                    if (map == null || generation != photoGeneration || result.bitmap() == null) return;
                    StogMap.showCellPhoto(map, cell.cellId(), cell.ring(), result.bitmap());
                });
            }
        });
    }

    private void renderSheet(@Nullable RecordViewModel.CellRecords cell) {
        if (container == null) return;
        if (cell == null) { if (sheet != null) sheet.dismiss(); return; }
        if (sheet == null) {
            sheet = new BottomSheetDialog(owner.requireContext());
            sheet.setContentView(SheetCellRecordsBinding.inflate(owner.getLayoutInflater()).getRoot());
            sheet.setOnDismissListener(ignored -> { sheet = null; records.closeCell(); });
            sheet.show();
        }
        LinearLayout entries = sheet.findViewById(R.id.cell_sheet_entries);
        TextView status = sheet.findViewById(R.id.cell_sheet_status);
        if (entries == null || status == null) return;
        entries.removeAllViews();
        if (cell.entries() == null) { status.setText(R.string.record_locating); return; }
        status.setText(cell.entries().isEmpty() ? owner.getString(R.string.record_cell_visit_only) : "");
        for (RecordViewModel.Entry entry : cell.entries()) {
            ItemCellRecordBinding row = ItemCellRecordBinding.inflate(owner.getLayoutInflater(), entries, false);
            row.cellRecordMemo.setText(entry.memo() == null ? "" : entry.memo());
            row.cellRecordMeta.setText(owner.getString(entry.isPublic() ? R.string.record_cell_public : R.string.record_cell_private) + " · " + localTime(owner.getString(R.string.record_time_pattern), entry.capturedAt()));
            records.api().recordImage(entry.recordId(), true, result -> { if (result.bitmap() != null) row.cellRecordPhoto.setImageBitmap(result.bitmap()); });
            entries.addView(row.getRoot());
        }
    }

    private static String localTime(String pattern, String instant) {
        try { return java.time.format.DateTimeFormatter.ofPattern(pattern).format(java.time.Instant.parse(instant).atZone(java.time.ZoneId.systemDefault())); }
        catch (java.time.format.DateTimeParseException invalid) { return ""; }
    }

    public void release() {
        photoGeneration++;
        if (map != null) StogMap.clearCellTaps(map);
        if (sheet != null) { sheet.setOnDismissListener(null); sheet.dismiss(); sheet = null; }
        if (container != null) container.removeAllViews();
        map = null;
        container = null;
        empty = null;
    }
}
