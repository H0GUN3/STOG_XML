package com.stog.app;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.stog.app.auth.AuthApiClient;
import com.stog.app.databinding.FragmentHomeBinding;
import com.stog.app.databinding.ItemTripBinding;
import com.stog.app.databinding.ViewHomeStatBinding;
import com.stog.app.trip.TripCard;
import com.stog.app.trip.TripViewModel;
import com.stog.app.trip.StogMap;
import com.stog.app.record.RecordViewModel;
import com.stog.app.databinding.SheetCellRecordsBinding;
import com.stog.app.databinding.ItemCellRecordBinding;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.mapbox.geojson.Point;
import com.mapbox.maps.MapView;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.List;

/** Real signed-in landing state backed by the same authenticated trip list as My Trips. */
public final class HomeFragment extends Fragment {
    private static final int MAX_TRIP_CARDS = 3;

    private static final double KOREA_SOUTH = 33.0, KOREA_WEST = 124.5, KOREA_NORTH = 38.7, KOREA_EAST = 131.0;
    private static final int MAX_MAP_PHOTOS = 30;

    private FragmentHomeBinding binding;
    private TripViewModel model;
    private RecordViewModel records;
    private MapView myMap;
    private BottomSheetDialog cellSheet;
    private int photoGeneration;
    private int cardGeneration;

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentHomeBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        model = new ViewModelProvider(requireParentFragment()).get(TripViewModel.class);
        bindStat(binding.homeStatTrips, R.drawable.ahome_trip_fill, R.string.home_stat_trips);
        bindStat(binding.homeStatCells, R.drawable.ahome_cell_fill, R.string.home_stat_cells);
        bindStat(binding.homeStatRegions, R.drawable.ahome_pin_fill, R.string.home_stat_regions);
        binding.homeStatRegions.homeStatValue.setText(getString(R.string.home_stat_count, 0));
        records = new ViewModelProvider(requireActivity()).get(RecordViewModel.class);
        records.cellCount().observe(getViewLifecycleOwner(), count -> binding.homeStatCells.homeStatValue.setText(getString(R.string.home_stat_count, count == null ? 0 : count.intValue())));
        records.cells().observe(getViewLifecycleOwner(), this::renderCells);
        records.cellRecords().observe(getViewLifecycleOwner(), this::renderCellSheet);
        records.loadSummary();
        records.loadCells(KOREA_SOUTH, KOREA_WEST, KOREA_NORTH, KOREA_EAST);
        binding.homeCreateAction.setOnClickListener(ignored -> ((MainFragment) requireParentFragment()).openTripCreate());
        binding.homeRetryAction.setOnClickListener(ignored -> model.loadTrips());
        model.list().observe(getViewLifecycleOwner(), this::render);
        model.displayName().observe(getViewLifecycleOwner(), name -> binding.homeGreeting.setText(
                name == null ? getString(R.string.home_greeting) : getString(R.string.home_greeting_named, name)));
        model.loadDisplayName();
        if (model.list().getValue() == null || model.list().getValue().kind() == TripViewModel.ListKind.IDLE
                || model.list().getValue().kind() == TripViewModel.ListKind.LOADING) model.loadTrips();
    }

    private void renderCells(List<RecordViewModel.Cell> cells) {
        if (binding == null) return;
        binding.homeMyMapEmpty.setVisibility(cells.isEmpty() ? View.VISIBLE : View.GONE);
        if (myMap == null) myMap = StogMap.attach(binding.homeMyMap);
        if (myMap == null) { binding.homeMyMap.setVisibility(View.GONE); return; }
        if (cells.isEmpty()) { StogMap.center(myMap, 36.3, 127.8, 5.5); return; }
        List<StogMap.CellShape> shapes = new ArrayList<>();
        for (RecordViewModel.Cell cell : cells) shapes.add(new StogMap.CellShape(cell.cellId(), cell.ring()));
        StogMap.showCells(myMap, shapes, cellId -> records.openCell(cellId));
        List<Point> centres = new ArrayList<>();
        for (RecordViewModel.Cell cell : cells) centres.add(centre(cell.ring()));
        StogMap.fit(myMap, centres);
        StogMap.clearCellPhotos(myMap);
        int generation = ++photoGeneration;
        int size = getResources().getDimensionPixelSize(R.dimen.cell_photo_size);
        for (int index = 0; index < cells.size() && index < MAX_MAP_PHOTOS; index++) {
            RecordViewModel.Cell cell = cells.get(index);
            if (cell.latestRecordId() == null) continue;
            Point centre = centre(cell.ring());
            records.api().recordImage(cell.latestRecordId(), true, result -> {
                if (binding == null || myMap == null || generation != photoGeneration || result.bitmap() == null) return;
                StogMap.showCellPhoto(myMap, centre, android.graphics.Bitmap.createScaledBitmap(result.bitmap(), size, size, true));
            });
        }
    }

    private static Point centre(List<Point> ring) {
        double latitude = 0, longitude = 0; int corners = ring.size() - 1;
        for (int index = 0; index < corners; index++) { latitude += ring.get(index).latitude(); longitude += ring.get(index).longitude(); }
        return Point.fromLngLat(longitude / corners, latitude / corners);
    }

    private void renderCellSheet(RecordViewModel.CellRecords cell) {
        if (cell == null) { if (cellSheet != null) cellSheet.dismiss(); return; }
        if (cellSheet == null) {
            cellSheet = new BottomSheetDialog(requireContext());
            cellSheet.setContentView(SheetCellRecordsBinding.inflate(getLayoutInflater()).getRoot());
            cellSheet.setOnDismissListener(ignored -> { cellSheet = null; records.closeCell(); });
            AppWindowBars.show(cellSheet);
        }
        LinearLayout entries = cellSheet.findViewById(R.id.cell_sheet_entries);
        android.widget.TextView status = cellSheet.findViewById(R.id.cell_sheet_status);
        if (entries == null || status == null) return;
        entries.removeAllViews();
        if (cell.entries() == null) { status.setText(R.string.record_locating); return; }
        status.setText(cell.entries().isEmpty() ? getString(R.string.record_cell_visit_only) : "");
        for (RecordViewModel.Entry entry : cell.entries()) {
            ItemCellRecordBinding row = ItemCellRecordBinding.inflate(getLayoutInflater(), entries, false);
            row.cellRecordMemo.setText(entry.memo() == null ? "" : entry.memo());
            row.cellRecordMeta.setText(getString(entry.isPublic() ? R.string.record_cell_public : R.string.record_cell_private) + " · " + localTime(entry.capturedAt()));
            records.api().recordImage(entry.recordId(), true, result -> { if (result.bitmap() != null) row.cellRecordPhoto.setImageBitmap(result.bitmap()); });
            entries.addView(row.getRoot());
        }
    }

    private static String localTime(String instant) {
        try { return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(java.time.Instant.parse(instant).atZone(java.time.ZoneId.systemDefault())); }
        catch (java.time.format.DateTimeParseException invalid) { return ""; }
    }

    private void bindStat(ViewHomeStatBinding stat, int icon, int label) {
        stat.homeStatIcon.setImageResource(icon);
        stat.homeStatLabel.setText(label);
    }

    private void render(TripViewModel.ListState state) {
        boolean loading = state.kind() == TripViewModel.ListKind.LOADING || state.kind() == TripViewModel.ListKind.IDLE;
        boolean content = state.kind() == TripViewModel.ListKind.CONTENT && !state.trips().isEmpty();
        boolean empty = state.kind() == TripViewModel.ListKind.EMPTY;
        boolean error = state.kind() == TripViewModel.ListKind.ERROR || state.kind() == TripViewModel.ListKind.AUTH_ENDED;
        List<AuthApiClient.Trip> active = activeTrips(state.trips());
        boolean noActive = empty || (content && active.isEmpty());
        binding.homeProgress.setVisibility(loading ? View.VISIBLE : View.GONE);
        binding.homeStatTrips.homeStatValue.setText(content || empty
                ? getString(state.nextCursor() == null ? R.string.home_stat_count : R.string.home_stat_count_more, state.trips().size())
                : getString(R.string.home_stat_unknown));
        binding.homeTripSection.setVisibility(content && !active.isEmpty() ? View.VISIBLE : View.GONE);
        binding.homeEmptyGroup.setVisibility(noActive ? View.VISIBLE : View.GONE);
        binding.homeEmptyTitle.setText(empty ? R.string.home_empty_title : R.string.home_no_active_title);
        binding.homeEmptyBody.setText(empty ? R.string.home_empty_body : R.string.home_no_active_body);
        binding.homeCreateAction.setContentDescription(getString(empty ? R.string.home_create_action : R.string.home_create_next_action));
        binding.homeErrorGroup.setVisibility(error ? View.VISIBLE : View.GONE);
        binding.homeTripCards.removeAllViews();
        cardGeneration++;
        if (content) for (AuthApiClient.Trip trip : active) addTripCard(trip);
    }

    private List<AuthApiClient.Trip> activeTrips(List<AuthApiClient.Trip> trips) {
        List<AuthApiClient.Trip> active = new ArrayList<>();
        for (AuthApiClient.Trip trip : trips) {
            if (active.size() == MAX_TRIP_CARDS) break;
            if (!"PAST".equals(trip.status())) active.add(trip);
        }
        return active;
    }

    private void addTripCard(AuthApiClient.Trip trip) {
        ItemTripBinding card = ItemTripBinding.inflate(getLayoutInflater(), binding.homeTripCards, true);
        ViewGroup.LayoutParams photo = card.tripRowPhoto.getLayoutParams();
        photo.height = getResources().getDimensionPixelSize(R.dimen.home_trip_preview_height);
        card.tripRowPhoto.setLayoutParams(photo);
        int generation = cardGeneration;
        TripCard.bind(card, trip, (cover, callback) -> model.loadCoverImage(cover, true, result -> {
            if (binding == null || generation != cardGeneration) {
                if (result.bitmap() != null) result.bitmap().recycle();
                return;
            }
            callback.completed(result);
        }));
        card.tripRow.setOnClickListener(ignored -> {
            model.select(trip.tripId());
            ((MainFragment) requireParentFragment()).openSelectedTrip();
        });
    }

    @Override public void onDestroyView() {
        binding.homeCreateAction.setOnClickListener(null);
        binding.homeRetryAction.setOnClickListener(null);
        binding.homeTripCards.removeAllViews();
        photoGeneration++;
        if (cellSheet != null) { cellSheet.setOnDismissListener(null); cellSheet.dismiss(); cellSheet = null; }
        binding.homeMyMap.removeAllViews(); myMap = null;
        binding = null;
        super.onDestroyView();
    }
}
