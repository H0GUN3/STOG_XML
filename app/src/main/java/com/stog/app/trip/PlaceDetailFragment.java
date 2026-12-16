package com.stog.app.trip;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.mapbox.geojson.Point;
import com.mapbox.maps.MapView;
import com.stog.app.R;
import com.stog.app.auth.AuthApiClient;
import com.stog.app.databinding.FragmentPlaceDetailBinding;

import java.util.ArrayList;
import java.util.List;

import com.google.android.material.color.MaterialColors;
import com.stog.app.databinding.ItemPlaceFieldBinding;

public final class PlaceDetailFragment extends Fragment {
    private FragmentPlaceDetailBinding binding;
    private TripViewModel model;
    private MapView map;

    /** Set when a save starts here, so the resulting CREATED moves to that trip's basket exactly once; kept across recreation. */
    private boolean leaveOnCreated;
    private static final String LEAVE_ON_CREATED = "leave_on_created";
    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) { binding = FragmentPlaceDetailBinding.inflate(inflater, container, false); return binding.getRoot(); }
    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        model = new ViewModelProvider(requireParentFragment()).get(TripViewModel.class);
        if (state != null) leaveOnCreated = state.getBoolean(LEAVE_ON_CREATED);
        binding.placeDetailRetry.setOnClickListener(ignored -> model.loadPlaceDetail()); binding.placeSaveAction.setOnClickListener(ignored -> onSave());
        model.placeDetail().observe(getViewLifecycleOwner(), this::renderDetail); model.placeSave().observe(getViewLifecycleOwner(), this::renderSave); model.detail().observe(getViewLifecycleOwner(), ignored -> updateSaveEnabled());
        TripViewModel.PlaceDetailState current = model.placeDetail().getValue(); if (current == null || current.kind() == TripViewModel.PlaceDetailKind.IDLE) model.loadPlaceDetail();
    }
    private void renderDetail(TripViewModel.PlaceDetailState state) {
        boolean loading = state.kind() == TripViewModel.PlaceDetailKind.LOADING; binding.placeDetailProgress.setVisibility(loading ? View.VISIBLE : View.GONE);
        binding.placeDetailRetry.setVisibility(state.kind() == TripViewModel.PlaceDetailKind.NOT_FOUND || state.kind() == TripViewModel.PlaceDetailKind.RETRYABLE_ERROR ? View.VISIBLE : View.GONE);
        binding.placeSaveAction.setVisibility(state.kind() == TripViewModel.PlaceDetailKind.CONTENT ? View.VISIBLE : View.GONE);
        String imageUrl = state.place() == null ? null : state.place().imageUrl();
        binding.placeDetailVisual.setVisibility(state.place() == null ? View.GONE : View.VISIBLE);
        binding.placeDetailInfo.setVisibility(state.place() == null ? View.GONE : View.VISIBLE);
        PlaceImageLoader.bind(binding.placeDetailImage, imageUrl, 1024); binding.placeImagePlaceholder.setVisibility(imageUrl == null ? View.VISIBLE : View.GONE);
        renderImageSource(state.place());
        if (state.place() == null) { binding.placeDetailName.setText(switch (state.kind()) { case LOADING -> R.string.place_detail_loading; case NOT_FOUND -> R.string.place_detail_not_found; case AUTH_ENDED -> R.string.place_search_auth_ended; default -> R.string.place_detail_error; }); binding.placeDetailDescription.setText(""); binding.placeCoordinateStatus.setText(""); binding.placeDetailMap.setVisibility(View.GONE); return; }
        AuthApiClient.Place place = state.place();
        binding.placeDetailName.setText(place.name());
        field(binding.placeFieldCategory, R.string.place_field_category, fallback(place.category(), R.string.place_category_missing));
        field(binding.placeFieldRegion, R.string.place_field_region, fallback(place.regionLabel(), R.string.place_region_missing));
        field(binding.placeFieldRoad, R.string.place_field_road, place.roadAddress());
        boolean repeated = place.roadAddress() != null && place.address() != null && place.roadAddress().contains(place.address());
        field(binding.placeFieldAddress, place.roadAddress() == null ? R.string.place_field_address_only : R.string.place_field_address, place.roadAddress() == null ? fallback(place.address(), R.string.place_address_missing) : repeated ? null : place.address());
        binding.placeDetailDescription.setVisibility(place.description() == null ? View.GONE : View.VISIBLE); binding.placeDetailDescription.setText(place.description() == null ? "" : place.description());
        renderTourInfo(place.info());
        boolean located = place.latitude() != null && place.longitude() != null;
        binding.placeCoordinateStatus.setVisibility(located ? View.GONE : View.VISIBLE); if (!located) binding.placeCoordinateStatus.setText(R.string.place_coordinates_missing); renderMap(place); updateSaveEnabled();
    }
    private void renderMap(AuthApiClient.Place place) {
        if (place.latitude() == null || place.longitude() == null) { binding.placeDetailMap.setVisibility(View.GONE); return; }
        if (map == null) map = StogMap.attach(binding.placeDetailMap);
        if (map == null) { binding.placeDetailMap.setVisibility(View.GONE); return; }
        binding.placeDetailMap.setVisibility(View.VISIBLE);
        StogMap.showPlaces(map, List.of(new StogMap.MapPlace(place.placeId(), place.name(), Point.fromLngLat(place.longitude(), place.latitude()))), null);
    }
    private void renderImageSource(@Nullable AuthApiClient.Place place) {
        boolean web = place != null && place.imageUrl() != null && place.imageUrl().endsWith("/web-photo");
        binding.placeImageSource.setVisibility(web ? View.VISIBLE : View.GONE);
        binding.placeImageSource.setOnClickListener(null);
        if (!web) return;
        binding.placeImageSource.setText(place.imageSource() == null ? getString(R.string.place_image_web_source_unknown) : getString(R.string.place_image_web_source, place.imageSource()));
        if (place.imageLink() == null) return;
        Uri link = Uri.parse(place.imageLink());
        binding.placeImageSource.setOnClickListener(ignored -> { try { startActivity(new Intent(Intent.ACTION_VIEW, link)); } catch (ActivityNotFoundException ignoredMissing) { } });
    }
    private void renderTourInfo(@Nullable AuthApiClient.PlaceInfo info) {
        binding.placeTourInfo.setVisibility(info == null ? View.GONE : View.VISIBLE);
        binding.placeOverviewToggle.setOnClickListener(null); binding.placeFieldHomepage.getRoot().setOnClickListener(null); binding.placeFieldHomepage.fieldValue.setOnClickListener(null);
        if (info == null) return;
        int collapsed = getResources().getInteger(R.integer.place_overview_lines);
        binding.placeOverview.setVisibility(info.overview() == null ? View.GONE : View.VISIBLE);
        binding.placeOverviewTitle.setVisibility(info.overview() == null ? View.GONE : View.VISIBLE);
        binding.placeOverview.setText(info.overview() == null ? null : paragraphs(info.overview()));
        binding.placeOverview.setMaxLines(collapsed);
        binding.placeOverviewToggle.setVisibility(View.GONE); binding.placeOverviewToggle.setText(R.string.place_overview_more);
        if (info.overview() != null) binding.placeOverview.post(() -> {
            if (binding == null || binding.placeOverview.getLayout() == null) return;
            boolean cut = binding.placeOverview.getLayout().getEllipsisCount(binding.placeOverview.getLineCount() - 1) > 0;
            binding.placeOverviewToggle.setVisibility(cut ? View.VISIBLE : View.GONE);
        });
        binding.placeOverviewToggle.setOnClickListener(ignored -> {
            boolean expand = binding.placeOverview.getMaxLines() != Integer.MAX_VALUE;
            binding.placeOverview.setMaxLines(expand ? Integer.MAX_VALUE : collapsed);
            binding.placeOverviewToggle.setText(expand ? R.string.place_overview_less : R.string.place_overview_more);
        });
        field(binding.placeFieldPeriod, R.string.place_field_period, info.period());
        field(binding.placeFieldHours, R.string.place_field_hours, info.hours());
        field(binding.placeFieldClosed, R.string.place_field_closed, info.closed());
        field(binding.placeFieldFee, R.string.place_field_fee, info.fee());
        field(binding.placeFieldContact, R.string.place_field_contact, info.contact());
        field(binding.placeFieldHomepage, R.string.place_field_homepage, info.homepage());
        binding.placeFieldHomepage.fieldValue.setTextIsSelectable(false);
        binding.placeFieldHomepage.fieldValue.setTextColor(MaterialColors.getColor(binding.placeFieldHomepage.fieldValue, androidx.appcompat.R.attr.colorPrimary));
        if (info.homepage() == null) return;
        Uri link = Uri.parse(info.homepage());
        View.OnClickListener open = ignored -> { try { startActivity(new Intent(Intent.ACTION_VIEW, link)); } catch (ActivityNotFoundException ignoredMissing) { } };
        binding.placeFieldHomepage.getRoot().setOnClickListener(open); binding.placeFieldHomepage.fieldValue.setOnClickListener(open);
    }
    /** TourAPI descriptions often come as one unbroken block; break it into paragraphs of two sentences for reading. */
    static String paragraphs(String text) {
        if (text.indexOf('\n') >= 0) return text;
        StringBuilder out = new StringBuilder(text.length() + 16); int sentences = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i); out.append(c);
            boolean end = c == '.' && i > 0 && (text.charAt(i - 1) == '\ub2e4' || text.charAt(i - 1) == '\uc694') && i + 1 < text.length() && text.charAt(i + 1) == ' ';
            if (end && ++sentences % 2 == 0) { out.append("\n\n"); i++; }
        }
        return out.toString();
    }
    private void field(ItemPlaceFieldBinding row, int label, @Nullable String value) {
        row.getRoot().setVisibility(value == null ? View.GONE : View.VISIBLE);
        row.fieldLabel.setText(label); row.fieldValue.setText(value);
    }
    private void onSave() {
        if (!model.placePicksTrip()) { leaveOnCreated = true; model.saveSelectedPlace(); return; }
        TripViewModel.ListState trips = model.list().getValue();
        if (trips == null || trips.kind() == TripViewModel.ListKind.IDLE || trips.kind() == TripViewModel.ListKind.LOADING) { model.loadTrips(); binding.placeSaveStatus.setText(R.string.place_save_trips_loading); return; }
        List<AuthApiClient.Trip> open = new ArrayList<>();
        for (AuthApiClient.Trip trip : trips.trips()) if (!"PAST".equals(trip.status())) open.add(trip);
        if (open.isEmpty()) { binding.placeSaveStatus.setText(R.string.place_save_no_trips); return; }
        CharSequence[] names = new CharSequence[open.size()];
        for (int i = 0; i < open.size(); i++) names[i] = open.get(i).name() == null ? getString(R.string.trip_title_missing) : open.get(i).name();
        int[] icons = new int[names.length];
        java.util.Arrays.fill(icons, R.drawable.ic_trips_24);
        com.stog.app.ListSheet.show(this, R.string.place_save_pick_trip, names, icons, which -> { leaveOnCreated = true; model.saveSelectedPlaceTo(open.get(which).tripId()); });
    }
    @Override public void onSaveInstanceState(@NonNull Bundle out) { super.onSaveInstanceState(out); out.putBoolean(LEAVE_ON_CREATED, leaveOnCreated); }
    private String fallback(String value, int resource) { return value == null ? getString(resource) : value; }
    private void renderSave(TripViewModel.PlaceSaveState state) {
        boolean saving = state.kind() == TripViewModel.PlaceSaveKind.SAVING;
        TripViewModel.DetailState trip = model.detail().getValue();
        if (state.kind() == TripViewModel.PlaceSaveKind.CREATED && leaveOnCreated && model.selectedTripId() != null && requireParentFragment() instanceof com.stog.app.MainFragment main) {
            // Only the save started here moves on; the stored CREATED state seen again on return must not reopen the basket.
            leaveOnCreated = false;
            String done = trip != null && trip.trip() != null && trip.trip().name() != null ? getString(R.string.place_save_created_in, trip.trip().name()) : getString(R.string.place_save_created);
            android.widget.Toast.makeText(requireContext().getApplicationContext(), done, android.widget.Toast.LENGTH_SHORT).show();
            main.openTripBasket(model.selectedTripId());
            return;
        }
        if (state.kind() != TripViewModel.PlaceSaveKind.SAVING && state.kind() != TripViewModel.PlaceSaveKind.IDLE) leaveOnCreated = false;
        if (state.kind() == TripViewModel.PlaceSaveKind.CREATED && trip != null && trip.trip() != null && trip.trip().name() != null) { binding.placeSaveStatus.setText(getString(R.string.place_save_created_in, trip.trip().name())); updateSaveEnabled(); return; }
        int message = switch (state.kind()) { case SAVING -> R.string.place_save_saving; case CREATED -> R.string.place_save_created; case ALREADY_EXISTS -> R.string.place_save_exists; case VERSION_CONFLICT -> R.string.place_save_conflict; case TRIP_ENDED -> R.string.place_save_trip_ended; case TRIP_INACCESSIBLE -> R.string.place_save_trip_inaccessible; case RETRYABLE_ERROR -> R.string.place_save_error; case AUTH_ENDED -> R.string.place_search_auth_ended; default -> 0; };
        binding.placeSaveStatus.setText(message == 0 ? "" : getString(message)); updateSaveEnabled();
    }
    private void updateSaveEnabled() { if (binding == null) return; TripViewModel.PlaceSaveState save = model.placeSave().getValue(); TripViewModel.DetailState trip = model.detail().getValue(); boolean saving = save != null && save.kind() == TripViewModel.PlaceSaveKind.SAVING; binding.placeSaveAction.setEnabled(!saving && (model.placePicksTrip() || trip != null && trip.kind() == TripViewModel.DetailKind.CONTENT && trip.trip() != null)); }
    @Override public void onDestroyView() { binding.placeDetailMap.removeAllViews(); map = null; binding.placeDetailRetry.setOnClickListener(null); binding.placeSaveAction.setOnClickListener(null); binding.placeImageSource.setOnClickListener(null); binding.placeOverviewToggle.setOnClickListener(null); binding.placeFieldHomepage.getRoot().setOnClickListener(null); binding.placeFieldHomepage.fieldValue.setOnClickListener(null); binding = null; super.onDestroyView(); }
}
