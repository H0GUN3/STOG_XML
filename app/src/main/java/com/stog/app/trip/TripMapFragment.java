package com.stog.app.trip;

import android.Manifest;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.mapbox.geojson.Point;
import com.mapbox.maps.MapView;
import com.mapbox.maps.plugin.locationcomponent.LocationComponentPlugin;
import com.mapbox.maps.plugin.locationcomponent.LocationComponentUtils;
import com.mapbox.maps.plugin.locationcomponent.OnIndicatorPositionChangedListener;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.stog.app.R;
import com.stog.app.databinding.ItemTripRowBinding;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The selected trip's map on a whole screen, drawn like the trip detail map and kept current with the schedule. A bottom
 * sheet lists the schedule by day; tapping a stop zooms to it. A chip row picks what the map shows: everything, one day's stops
 * and route, or the basket; tapping a day in the sheet picks that day's chip. The choice survives recreation. The "my location" button shows
 * the user's position as a plain dot (no heading) and centers on it; location permission is asked only when it is pressed.
 */
public final class TripMapFragment extends Fragment {
    private TripViewModel model;
    private TripScheduleViewModel schedule;
    private TripMapContent content;
    @Nullable private MapView map;
    @Nullable private LinearLayout days;
    private static final int ALL = -1, BASKET = -2;
    private static final String FILTER = "trip_map_filter";
    @Nullable private ChipGroup filters;
    /** {@link #ALL}, {@link #BASKET}, or the index of the trip day shown. */
    private int filter = ALL;
    private List<Integer> filterKeys = List.of();
    private final java.util.Map<Integer, View> dayHeaders = new java.util.HashMap<>();
    @Nullable private Point myPosition;
    private boolean centerOnNextPosition;
    private final OnIndicatorPositionChangedListener positionListener = point -> {
        myPosition = point;
        if (centerOnNextPosition && map != null) { centerOnNextPosition = false; StogMap.around(map, point); }
    };
    private final ActivityResultLauncher<String[]> locationPermission = registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), granted -> {
        if (locationGranted()) showMyLocation(true);
        else if (getContext() != null) Toast.makeText(getContext(), R.string.trip_map_location_denied, Toast.LENGTH_SHORT).show();
    });

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        return inflater.inflate(R.layout.fragment_trip_map, container, false);
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        model = new ViewModelProvider(requireParentFragment()).get(TripViewModel.class);
        schedule = new ViewModelProvider(requireParentFragment()).get(TripScheduleViewModel.class);
        content = new TripMapContent(requireContext());
        map = StogMap.attach((FrameLayout) view.findViewById(R.id.trip_map_full));
        if (map != null) StogMap.reserve(map, getResources().getDimensionPixelSize(R.dimen.trip_map_controls_top),
            getResources().getDimensionPixelSize(R.dimen.trip_map_sheet_peek) + getResources().getDimensionPixelSize(R.dimen.trip_map_controls_bottom));
        days = view.findViewById(R.id.trip_map_days);
        filters = view.findViewById(R.id.trip_map_filters);
        if (state != null) filter = state.getInt(FILTER, ALL);
        filters.setOnCheckedStateChangeListener((group, checked) -> {
            if (checked.isEmpty()) return;
            int picked = (int) group.findViewById(checked.get(0)).getTag();
            if (picked != filter) { filter = picked; renderMap(); scrollSheetTo(picked); }
        });
        view.findViewById(R.id.trip_map_my_location).setOnClickListener(ignored -> {
            if (locationGranted()) showMyLocation(true);
            else locationPermission.launch(new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION});
        });
        if (locationGranted()) showMyLocation(false);
        model.detail().observe(getViewLifecycleOwner(), ignored -> render());
        schedule.state().observe(getViewLifecycleOwner(), ignored -> render());
    }

    @Override public void onSaveInstanceState(@NonNull Bundle state) { super.onSaveInstanceState(state); state.putInt(FILTER, filter); }

    private void render() {
        TripScheduleViewModel.State planned = schedule.state().getValue();
        renderFilters(planned);
        renderMap();
        renderSheet(planned);
    }

    /** One chip per day that has stops, plus the basket when it has places; rebuilt only when that set changes. */
    private void renderFilters(@Nullable TripScheduleViewModel.State planned) {
        if (filters == null) return;
        List<LocalDate> tripDays = TripMapContent.tripDays(model);
        List<Integer> keys = new ArrayList<>(List.of(ALL));
        for (int index = 0; index < tripDays.size(); index++) if (!dayItems(planned, index).isEmpty()) keys.add(index);
        if (!content.places(model, null, true).isEmpty()) keys.add(BASKET);
        if (!keys.contains(filter)) filter = ALL;
        if (!keys.equals(filterKeys)) {
            filterKeys = keys;
            filters.removeAllViews();
            for (int key : keys) {
                Chip chip = (Chip) getLayoutInflater().inflate(R.layout.item_trip_map_filter, filters, false);
                chip.setId(View.generateViewId());
                chip.setTag(key);
                chip.setText(key == ALL ? getString(R.string.trip_map_filter_all) : key == BASKET ? getString(R.string.trip_map_filter_basket) : getString(R.string.trip_map_filter_day, key + 1));
                if (key >= 0) {
                    int color = TripMapContent.dayColor(requireContext(), key);
                    android.graphics.drawable.GradientDrawable dot = new android.graphics.drawable.GradientDrawable();
                    dot.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                    dot.setColor(color);
                    chip.setChipIcon(dot);
                    chip.setChipIconVisible(true);
                    // A picked day wears a pale wash of its own color with text in that color, matching its markers and route.
                    int[][] states = {{android.R.attr.state_checked}, {}};
                    int surface = com.google.android.material.color.MaterialColors.getColor(chip, com.google.android.material.R.attr.colorSurface);
                    chip.setChipBackgroundColor(new ColorStateList(states, new int[] {androidx.core.graphics.ColorUtils.blendARGB(surface, color, 0.24f), surface}));
                    chip.setTextColor(new ColorStateList(states, new int[] {color, ContextCompat.getColor(requireContext(), R.color.stog_on_surface)}));
                }
                filters.addView(chip);
            }
        }
        for (int i = 0; i < filters.getChildCount(); i++) {
            Chip chip = (Chip) filters.getChildAt(i);
            if ((int) chip.getTag() == filter && !chip.isChecked()) chip.setChecked(true);
        }
    }

    private void renderMap() {
        if (map == null) return;
        TripScheduleViewModel.State planned = schedule.state().getValue();
        TripScheduleViewModel.State shown = filter == BASKET || planned == null ? null : filter == ALL ? planned
            : new TripScheduleViewModel.State(planned.kind(), planned.planVersion(), dayItems(planned, filter), planned.busy(), planned.notice());
        content.show(map, content.places(model, shown, filter == ALL || filter == BASKET), model, shown, placeId -> {
            model.selectPlace(placeId);
            requireParentFragment().getChildFragmentManager().beginTransaction().replace(R.id.trip_product_container, new PlaceDetailFragment()).addToBackStack(null).commit();
        });
    }

    private List<TripScheduleViewModel.Item> dayItems(@Nullable TripScheduleViewModel.State planned, int index) {
        List<LocalDate> tripDays = TripMapContent.tripDays(model);
        List<TripScheduleViewModel.Item> items = new ArrayList<>();
        if (planned == null || index < 0 || index >= tripDays.size()) return items;
        String date = tripDays.get(index).toString();
        for (TripScheduleViewModel.Item item : planned.items()) if (date.equals(item.date())) items.add(item);
        return items;
    }

    private void scrollSheetTo(int index) {
        View header = dayHeaders.get(index);
        if (header == null || days == null) return;
        ((androidx.core.widget.NestedScrollView) days.getParent()).smoothScrollTo(0, header.getTop());
    }

    private void pickDay(int index) {
        if (filters == null) return;
        for (int i = 0; i < filters.getChildCount(); i++) {
            Chip chip = (Chip) filters.getChildAt(i);
            if ((int) chip.getTag() == index) { chip.setChecked(true); filters.post(() -> { if (filters != null) ((android.widget.HorizontalScrollView) filters.getParent()).smoothScrollTo(chip.getLeft(), 0); }); }
        }
    }

    private void renderSheet(@Nullable TripScheduleViewModel.State planned) {
        if (days == null) return;
        days.removeAllViews();
        dayHeaders.clear();
        List<LocalDate> tripDays = TripMapContent.tripDays(model);
        for (int index = 0; index < tripDays.size(); index++) {
            List<TripScheduleViewModel.Item> items = dayItems(planned, index);
            if (items.isEmpty()) continue;
            int day = index;
            int color = TripMapContent.dayColor(requireContext(), index);
            View header = getLayoutInflater().inflate(R.layout.adetail_day, days, false);
            ((TextView) header.findViewById(R.id.adetail_day_title)).setText(TripMapContent.dayLabel(requireContext(), index, tripDays.get(index)));
            TripMapContent.markDay(header, color, days.getChildCount() > 0);
            header.setOnClickListener(ignored -> pickDay(day));
            dayHeaders.put(day, header);
            days.addView(header);
            for (int position = 0; position < items.size(); position++) {
                TripScheduleViewModel.Item item = items.get(position);
                ItemTripRowBinding row = ItemTripRowBinding.inflate(getLayoutInflater(), days, false);
                String name = item.name() == null ? getString(R.string.trip_basket_item) : item.name();
                row.adetailTimeline.setVisibility(View.VISIBLE);
                row.adetailNumber.setText(String.valueOf(position + 1));
                row.adetailNumber.setBackgroundTintList(ColorStateList.valueOf(color));
                row.adetailLineUp.setBackgroundColor(color);
                row.adetailLineDown.setBackgroundColor(color);
                row.adetailLineUp.setVisibility(position > 0 ? View.VISIBLE : View.INVISIBLE);
                row.adetailLineDown.setVisibility(position + 1 < items.size() ? View.VISIBLE : View.INVISIBLE);
                row.tripRowName.setText(name);
                row.tripRowAction.setVisibility(View.GONE);
                row.tripRowDelete.setVisibility(View.GONE);
                if (item.latitude() != null && item.longitude() != null) {
                    Point point = Point.fromLngLat(item.longitude(), item.latitude());
                    android.util.TypedValue ripple = new android.util.TypedValue();
                    requireContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
                    row.getRoot().setBackgroundResource(ripple.resourceId);
                    row.getRoot().setContentDescription(getString(R.string.trip_map_focus, position + 1, name));
                    row.getRoot().setOnClickListener(ignored -> { if (map != null) StogMap.focus(map, point); });
                }
                days.addView(row.getRoot());
            }
        }
    }

    private boolean locationGranted() {
        return ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Turns on the position dot; with {@code center}, moves to the user now or as soon as the first position arrives. */
    private void showMyLocation(boolean center) {
        if (map == null) return;
        LocationComponentPlugin location = LocationComponentUtils.getLocationComponent(map);
        if (!location.getEnabled()) {
            location.setLocationPuck(LocationComponentUtils.createDefault2DPuck(false));
            location.setPuckBearingEnabled(false);
            location.setEnabled(true);
            location.addOnIndicatorPositionChangedListener(positionListener);
        }
        if (!center) return;
        if (myPosition != null) { StogMap.around(map, myPosition); return; }
        centerOnNextPosition = true;
        Toast.makeText(requireContext(), R.string.trip_map_location_waiting, Toast.LENGTH_SHORT).show();
    }

    @Override public void onDestroyView() {
        if (map != null) LocationComponentUtils.getLocationComponent(map).removeOnIndicatorPositionChangedListener(positionListener);
        centerOnNextPosition = false; myPosition = null;
        content.cancel();
        map = null;
        days = null;
        filters = null; filterKeys = List.of(); dayHeaders.clear();
        super.onDestroyView();
    }
}
