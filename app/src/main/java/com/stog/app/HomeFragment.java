package com.stog.app;

import android.animation.Animator;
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
import com.stog.app.trip.TripDetailFragment;
import com.stog.app.trip.TripViewModel;
import com.stog.app.record.CellMapController;
import com.stog.app.record.RecordViewModel;

import java.util.ArrayList;
import java.util.List;

/** Real signed-in landing state backed by the same authenticated trip list as My Trips. */
public final class HomeFragment extends Fragment {
    private static final int MAX_TRIP_CARDS = 3;

    private FragmentHomeBinding binding;
    private TripViewModel model;
    private CellMapController myMap;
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
        RecordViewModel records = new ViewModelProvider(requireActivity()).get(RecordViewModel.class);
        records.cellCount().observe(getViewLifecycleOwner(), count -> binding.homeStatCells.homeStatValue.setText(getString(R.string.home_stat_count, count == null ? 0 : count.intValue())));
        records.regionCount().observe(getViewLifecycleOwner(), count -> binding.homeStatRegions.homeStatValue.setText(getString(R.string.home_stat_count, count == null ? 0 : count.intValue())));
        records.loadSummary();
        myMap = new CellMapController(this, records, binding.homeMyMap, binding.homeMyMapEmpty, 0,
                () -> ((MainFragment) requireParentFragment()).openMyMap());
        binding.homeMyMapOpen.setOnClickListener(ignored -> ((MainFragment) requireParentFragment()).openMyMap());
        binding.homeCreateAction.setOnClickListener(ignored -> ((MainFragment) requireParentFragment()).openTripCreate());
        binding.homeImportEntry.setOnClickListener(ignored -> ((MainFragment) requireParentFragment()).openPlaceImport());
        binding.homeRetryAction.setOnClickListener(ignored -> model.loadTrips());
        model.list().observe(getViewLifecycleOwner(), this::render);
        model.displayName().observe(getViewLifecycleOwner(), name -> binding.homeGreeting.setText(
                name == null ? getString(R.string.home_greeting) : getString(R.string.home_greeting_named, name)));
        model.loadDisplayName();
        if (model.list().getValue() == null || model.list().getValue().kind() == TripViewModel.ListKind.IDLE
                || model.list().getValue().kind() == TripViewModel.ListKind.LOADING) model.loadTrips();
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

    @Override public Animator onCreateAnimator(int transit, boolean enter, int nextAnim) {
        return TripDetailFragment.cardAnimator(this, enter, nextAnim);
    }

    @Override public void onDestroyView() {
        binding.homeCreateAction.setOnClickListener(null);
        binding.homeImportEntry.setOnClickListener(null);
        binding.homeRetryAction.setOnClickListener(null);
        binding.homeTripCards.removeAllViews();
        myMap.release(); myMap = null;
        binding = null;
        super.onDestroyView();
    }
}
