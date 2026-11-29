package com.stog.app.trip;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.stog.app.R;
import com.stog.app.auth.AuthApiClient;
import com.stog.app.databinding.FragmentPlaceImportBinding;
import com.stog.app.databinding.ItemImportCandidateBinding;

import java.util.ArrayList;
import java.util.List;

public final class PlaceImportFragment extends Fragment {
    private FragmentPlaceImportBinding binding;
    private TripViewModel model;
    private CandidateAdapter adapter;
    private List<AuthApiClient.Trip> openTrips = List.of();
    private final TextWatcher linkWatcher = new TextWatcher() {
        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
        @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
        @Override public void afterTextChanged(Editable s) { if (model != null) model.updateImportLink(s.toString()); }
    };

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentPlaceImportBinding.inflate(inflater, container, false); return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        model = new ViewModelProvider(requireParentFragment()).get(TripViewModel.class);
        binding.importLinkInput.setText(model.importLink());
        binding.importLinkInput.addTextChangedListener(linkWatcher);
        binding.importLinkInput.setOnEditorActionListener((v, action, event) -> { if (action == EditorInfo.IME_ACTION_GO) { model.submitImport(); return true; } return false; });
        binding.importSubmit.setOnClickListener(ignored -> model.submitImport());
        adapter = new CandidateAdapter(this::openCandidate);
        binding.importCandidates.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.importCandidates.setAdapter(adapter);
        binding.importTripInput.setOnItemClickListener((parent, item, position, id) -> { if (position < openTrips.size()) model.select(openTrips.get(position).tripId()); });
        model.list().observe(getViewLifecycleOwner(), this::renderTrips);
        model.detail().observe(getViewLifecycleOwner(), ignored -> renderSelectedTrip());
        model.placeImport().observe(getViewLifecycleOwner(), this::render);
        TripViewModel.ListState trips = model.list().getValue();
        if (trips == null || trips.kind() == TripViewModel.ListKind.IDLE) model.loadTrips();
        model.resumeImport();
    }

    private void renderTrips(TripViewModel.ListState state) {
        List<AuthApiClient.Trip> open = new ArrayList<>();
        for (AuthApiClient.Trip trip : state.trips()) if (!"PAST".equals(trip.status())) open.add(trip);
        openTrips = open;
        List<String> names = new ArrayList<>();
        for (AuthApiClient.Trip trip : open) names.add(trip.name() == null ? getString(R.string.trip_title_missing) : trip.name());
        binding.importTripInput.setAdapter(new ArrayAdapter<>(requireContext(), android.R.layout.simple_list_item_1, names));
        renderSelectedTrip();
    }

    private void renderSelectedTrip() {
        if (binding == null) return;
        TripViewModel.DetailState detail = model.detail().getValue();
        boolean selected = model.selectedTripId() != null && detail != null && detail.trip() != null;
        binding.importTripInput.setText(selected ? detail.trip().name() : "", false);
        binding.importTripLayout.setHelperText(selected ? null : getString(R.string.place_import_no_trip));
    }

    private void render(TripViewModel.ImportState state) {
        boolean working = state.kind() == TripViewModel.ImportKind.SUBMITTING || state.kind() == TripViewModel.ImportKind.WORKING;
        binding.importProgress.setVisibility(working ? View.VISIBLE : View.GONE);
        binding.importSubmit.setEnabled(!working);
        String status = switch (state.kind()) {
            case SUBMITTING, WORKING -> getString(R.string.place_import_working);
            case INVALID_LINK -> getString(R.string.place_import_invalid);
            case BUSY -> getString(R.string.place_import_busy);
            case RETRYABLE_ERROR -> getString(R.string.place_import_retry);
            case AUTH_ENDED -> getString(R.string.place_search_auth_ended);
            case EMPTY -> getString(R.string.place_import_empty);
            case CONTENT -> getString(R.string.place_import_found, state.job().candidates().size());
            case FAILED -> getString(failure(state.job().failureCode()));
            case IDLE -> "";
        };
        binding.importStatus.setText(status);
        adapter.submit(state.kind() == TripViewModel.ImportKind.CONTENT ? state.job().candidates() : List.of());
    }

    private static int failure(String code) {
        if ("LOGIN_REQUIRED".equals(code)) return R.string.place_import_login_required;
        if ("POST_NOT_FOUND".equals(code)) return R.string.place_import_post_missing;
        return R.string.place_import_retry;
    }

    private void openCandidate(AuthApiClient.ImportCandidate candidate) {
        if (candidate.place() != null) { model.selectPlace(candidate.place().placeId()); open(new PlaceDetailFragment()); return; }
        model.searchImportedName(candidate.name() == null ? candidate.address() : candidate.name());
        open(new PlaceSearchFragment());
    }

    private void open(Fragment fragment) {
        requireParentFragment().getChildFragmentManager().beginTransaction().replace(R.id.trip_product_container, fragment).addToBackStack(null).commit();
    }

    @Override public void onDestroyView() {
        binding.importLinkInput.removeTextChangedListener(linkWatcher); binding.importLinkInput.setOnEditorActionListener(null);
        binding.importSubmit.setOnClickListener(null); binding.importTripInput.setOnItemClickListener(null); binding.importCandidates.setAdapter(null);
        adapter = null; binding = null; super.onDestroyView();
    }

    private interface Opened { void open(AuthApiClient.ImportCandidate candidate); }

    private static final class CandidateAdapter extends RecyclerView.Adapter<CandidateHolder> {
        private final Opened opened; private List<AuthApiClient.ImportCandidate> items = List.of();
        CandidateAdapter(Opened opened) { this.opened = opened; }
        void submit(List<AuthApiClient.ImportCandidate> next) { items = List.copyOf(next); notifyDataSetChanged(); }
        @NonNull @Override public CandidateHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) { return new CandidateHolder(ItemImportCandidateBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false)); }
        @Override public void onBindViewHolder(@NonNull CandidateHolder holder, int position) { holder.bind(items.get(position), opened); }
        @Override public int getItemCount() { return items.size(); }
    }

    private static final class CandidateHolder extends RecyclerView.ViewHolder {
        private final ItemImportCandidateBinding binding;
        CandidateHolder(ItemImportCandidateBinding binding) { super(binding.getRoot()); this.binding = binding; }
        void bind(AuthApiClient.ImportCandidate candidate, Opened opened) {
            android.content.Context context = binding.getRoot().getContext();
            binding.importCandidateBadge.setText(switch (candidate.matchStatus()) {
                case "MATCHED" -> R.string.place_import_matched; case "AMBIGUOUS" -> R.string.place_import_ambiguous; default -> R.string.place_import_unmatched; });
            binding.importCandidateName.setText(candidate.name() == null ? context.getString(R.string.place_import_unnamed) : candidate.name());
            binding.importCandidateAddress.setText(candidate.address());
            AuthApiClient.Place place = candidate.place();
            binding.importCandidatePlaceRow.setVisibility(place == null ? View.GONE : View.VISIBLE);
            if (place != null) {
                String detail = place.address() == null ? place.regionLabel() : place.address();
                binding.importCandidatePlace.setText(context.getString(R.string.place_import_place_line, place.name(), detail == null ? "" : detail));
                PlaceImageLoader.bind(binding.importCandidateImage, place.imageUrl(), 256);
            }
            binding.importCandidateAction.setText(place == null ? R.string.place_import_search : R.string.place_import_open);
            binding.importCandidateAction.setOnClickListener(ignored -> opened.open(candidate));
        }
    }
}
