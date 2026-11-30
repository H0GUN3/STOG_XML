package com.stog.app.trip;

import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.mapbox.geojson.Point;
import com.mapbox.maps.MapView;
import com.stog.app.R;
import com.stog.app.databinding.ItemTripRowBinding;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * The selected trip's map on a whole screen, drawn like the trip detail map and kept current with the schedule. A bottom
 * sheet lists the schedule by day; tapping a day fits its stops, tapping a stop zooms to it. A chip hides basket places
 * when they crowd the schedule markers; the chip keeps its own checked state across recreation.
 */
public final class TripMapFragment extends Fragment {
    private TripViewModel model;
    private TripScheduleViewModel schedule;
    private TripMapContent content;
    @Nullable private MapView map;
    @Nullable private LinearLayout days;
    @Nullable private com.google.android.material.chip.Chip basketChip;

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        return inflater.inflate(R.layout.fragment_trip_map, container, false);
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        model = new ViewModelProvider(requireParentFragment()).get(TripViewModel.class);
        schedule = new ViewModelProvider(requireParentFragment()).get(TripScheduleViewModel.class);
        content = new TripMapContent(requireContext());
        map = StogMap.attach((FrameLayout) view.findViewById(R.id.trip_map_full));
        days = view.findViewById(R.id.trip_map_days);
        basketChip = view.findViewById(R.id.trip_map_basket_toggle);
        basketChip.setOnCheckedChangeListener((chip, checked) -> render());
        model.detail().observe(getViewLifecycleOwner(), ignored -> render());
        schedule.state().observe(getViewLifecycleOwner(), ignored -> render());
    }

    private void render() {
        TripScheduleViewModel.State planned = schedule.state().getValue();
        if (map != null) content.show(map, content.places(model, planned, basketChip == null || basketChip.isChecked()), model, planned, placeId -> {
            model.selectPlace(placeId);
            requireParentFragment().getChildFragmentManager().beginTransaction().replace(R.id.trip_product_container, new PlaceDetailFragment()).addToBackStack(null).commit();
        });
        renderSheet(planned);
    }

    private void renderSheet(@Nullable TripScheduleViewModel.State planned) {
        if (days == null) return;
        days.removeAllViews();
        List<LocalDate> tripDays = TripMapContent.tripDays(model);
        List<TripScheduleViewModel.Item> all = planned == null ? List.of() : planned.items();
        for (int index = 0; index < tripDays.size(); index++) {
            String date = tripDays.get(index).toString();
            List<TripScheduleViewModel.Item> items = new ArrayList<>();
            for (TripScheduleViewModel.Item item : all) if (date.equals(item.date())) items.add(item);
            if (items.isEmpty()) continue;
            int color = TripMapContent.dayColor(requireContext(), index);
            View header = getLayoutInflater().inflate(R.layout.adetail_day, days, false);
            ((TextView) header.findViewById(R.id.adetail_day_title)).setText(TripMapContent.dayLabel(requireContext(), index, tripDays.get(index)));
            TripMapContent.markDay(header, color, days.getChildCount() > 0);
            List<Point> points = new ArrayList<>();
            for (TripScheduleViewModel.Item item : items) if (item.latitude() != null && item.longitude() != null) points.add(Point.fromLngLat(item.longitude(), item.latitude()));
            if (!points.isEmpty()) header.setOnClickListener(ignored -> { if (map != null) StogMap.fit(map, points); });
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

    @Override public void onDestroyView() {
        content.cancel();
        map = null;
        days = null;
        basketChip = null;
        super.onDestroyView();
    }
}
