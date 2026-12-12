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
    @Nullable private String savingPlaceId;
    private int addingOrdinal = -1;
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
        boolean fromShare = model.importFromShare();
        binding.importForm.setVisibility(fromShare ? View.GONE : View.VISIBLE);
        if (fromShare) ((ViewGroup.MarginLayoutParams) binding.importResultTitle.getLayoutParams()).topMargin = 0;
        binding.importLinkInput.setText(model.importLink());
        binding.importLinkInput.addTextChangedListener(linkWatcher);
        binding.importLinkInput.setOnEditorActionListener((v, action, event) -> { if (action == EditorInfo.IME_ACTION_GO) { model.submitImport(); return true; } return false; });
        binding.importSubmit.setOnClickListener(ignored -> model.submitImport());
        adapter = new CandidateAdapter(this::openCandidate, this::saveCandidate);
        binding.importCandidates.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.importCandidates.setAdapter(adapter);
        binding.importTripInput.setOnItemClickListener((parent, item, position, id) -> { if (position < openTrips.size()) model.select(openTrips.get(position).tripId()); });
        model.list().observe(getViewLifecycleOwner(), this::renderTrips);
        model.detail().observe(getViewLifecycleOwner(), ignored -> renderSelectedTrip());
        model.placeImport().observe(getViewLifecycleOwner(), this::render);
        model.placeSave().observe(getViewLifecycleOwner(), this::renderSave);
        model.addPlace().observe(getViewLifecycleOwner(), this::renderAdd);
        TripViewModel.ListState trips = model.list().getValue();
        if (trips == null || trips.kind() == TripViewModel.ListKind.IDLE) model.loadTrips();
        model.resumeImport();
    }

    private void renderTrips(TripViewModel.ListState state) {
        List<AuthApiClient.Trip> open = new ArrayList<>();
        for (AuthApiClient.Trip trip : state.trips()) if (!"PAST".equals(trip.status())) open.add(trip);
        openTrips = open;
        if (model.selectedTripId() == null) for (AuthApiClient.Trip trip : open) if ("ONGOING".equals(trip.status())) { model.select(trip.tripId()); break; }
        List<String> names = new ArrayList<>();
        for (AuthApiClient.Trip trip : open) names.add(trip.name() == null ? getString(R.string.trip_title_missing) : trip.name());
        binding.importTripInput.setAdapter(new ArrayAdapter<>(requireContext(), android.R.layout.simple_list_item_1, names));
        renderSelectedTrip();
    }

    private void renderSelectedTrip() {
        if (binding == null) return;
        TripViewModel.DetailState detail = model.detail().getValue();
        boolean selected = tripReady();
        binding.importTripInput.setText(selected ? detail.trip().name() : "", false);
        if (selected) binding.importTripLayout.setError(null);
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
            case CONTENT -> "";
            case FAILED -> getString(failure(state.job().failureCode()));
            case IDLE -> "";
        };
        boolean content = state.kind() == TripViewModel.ImportKind.CONTENT;
        binding.importStatus.setText(status);
        binding.importStatus.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
        binding.importResultTitle.setVisibility(content ? View.VISIBLE : View.GONE);
        if (content) binding.importResultTitle.setText(getString(R.string.place_import_result_title, state.job().candidates().size()));
        binding.importTripLayout.setVisibility(content ? View.VISIBLE : View.GONE);
        adapter.submit(content ? state.job().candidates() : List.of());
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

    /** A matched candidate is saved directly; an unmatched one with a name is first added as a new place, then saved. */
    private void saveCandidate(AuthApiClient.ImportCandidate candidate) {
        if (candidate.place() == null && candidate.name() == null) { openCandidate(candidate); return; }
        if (!tripReady()) { binding.importTripLayout.setError(getString(R.string.place_import_pick_trip)); return; }
        binding.importTripLayout.setError(null);
        if (candidate.place() == null) {
            addingOrdinal = candidate.ordinal();
            adapter.setAdding(addingOrdinal);
            model.addImportedPlace(addingOrdinal);
            return;
        }
        savingPlaceId = candidate.place().placeId();
        model.saveImportedPlace(savingPlaceId);
    }

    private void renderAdd(TripViewModel.AddPlaceState state) {
        if (addingOrdinal < 0 || state.ordinal() != addingOrdinal || state.kind() == TripViewModel.AddPlaceKind.ADDING
                || state.kind() == TripViewModel.AddPlaceKind.IDLE) return;
        addingOrdinal = -1;
        adapter.setAdding(-1);
        if (state.kind() == TripViewModel.AddPlaceKind.ADDED) {
            TripViewModel.ImportState current = model.placeImport().getValue();
            if (current != null && current.job() != null)
                for (AuthApiClient.ImportCandidate candidate : current.job().candidates())
                    if (candidate.ordinal() == state.ordinal() && candidate.place() != null) { saveCandidate(candidate); return; }
            return;
        }
        int message = state.kind() == TripViewModel.AddPlaceKind.NOT_LOCATED ? R.string.place_import_add_not_located : R.string.place_import_add_error;
        com.google.android.material.snackbar.Snackbar.make(binding.getRoot(), message, com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show();
    }

    private boolean tripReady() {
        TripViewModel.DetailState detail = model.detail().getValue();
        return model.selectedTripId() != null && detail != null && detail.trip() != null && model.selectedTripId().equals(detail.trip().tripId());
    }

    private void renderSave(TripViewModel.PlaceSaveState state) {
        if (savingPlaceId == null || state.kind() == TripViewModel.PlaceSaveKind.IDLE) return;
        if (state.kind() == TripViewModel.PlaceSaveKind.SAVING) { adapter.setSaving(savingPlaceId); return; }
        boolean saved = state.kind() == TripViewModel.PlaceSaveKind.CREATED || state.kind() == TripViewModel.PlaceSaveKind.ALREADY_EXISTS;
        adapter.finishSaving(saved ? savingPlaceId : null);
        savingPlaceId = null;
        int message = switch (state.kind()) {
            case CREATED -> R.string.place_save_created; case ALREADY_EXISTS -> R.string.place_save_exists; case VERSION_CONFLICT -> R.string.place_save_conflict;
            case TRIP_ENDED -> R.string.place_save_trip_ended; case TRIP_INACCESSIBLE -> R.string.place_save_trip_inaccessible;
            case AUTH_ENDED -> R.string.place_search_auth_ended; default -> R.string.place_save_error; };
        com.google.android.material.snackbar.Snackbar.make(binding.getRoot(), message, com.google.android.material.snackbar.Snackbar.LENGTH_SHORT).show();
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
        private final Opened opened, saved; private List<AuthApiClient.ImportCandidate> items = List.of();
        private final java.util.Set<String> savedPlaceIds = new java.util.HashSet<>(); @Nullable private String savingPlaceId; private int addingOrdinal = -1;
        void setAdding(int ordinal) { addingOrdinal = ordinal; notifyDataSetChanged(); }
        CandidateAdapter(Opened opened, Opened saved) { this.opened = opened; this.saved = saved; }
        void submit(List<AuthApiClient.ImportCandidate> next) { items = List.copyOf(next); notifyDataSetChanged(); }
        void setSaving(String placeId) { savingPlaceId = placeId; notifyDataSetChanged(); }
        void finishSaving(@Nullable String savedPlaceId) { if (savedPlaceId != null) savedPlaceIds.add(savedPlaceId); savingPlaceId = null; notifyDataSetChanged(); }
        @NonNull @Override public CandidateHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) { return new CandidateHolder(ItemImportCandidateBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false)); }
        @Override public void onBindViewHolder(@NonNull CandidateHolder holder, int position) {
            AuthApiClient.ImportCandidate candidate = items.get(position);
            String placeId = candidate.place() == null ? null : candidate.place().placeId();
            holder.bind(candidate, opened, saved, placeId != null && savedPlaceIds.contains(placeId),
                placeId != null && placeId.equals(savingPlaceId) || candidate.ordinal() == addingOrdinal);
        }
        @Override public int getItemCount() { return items.size(); }
    }

    private static final class CandidateHolder extends RecyclerView.ViewHolder {
        private final ItemImportCandidateBinding binding;
        CandidateHolder(ItemImportCandidateBinding binding) { super(binding.getRoot()); this.binding = binding; }
        void bind(AuthApiClient.ImportCandidate candidate, Opened opened, Opened save, boolean saved, boolean saving) {
            android.content.Context context = binding.getRoot().getContext();
            int badgeColor = androidx.core.content.ContextCompat.getColor(context, switch (candidate.matchStatus()) {
                case "MATCHED" -> R.color.schedule_day_teal; case "AMBIGUOUS" -> R.color.schedule_day_ochre; default -> R.color.stog_on_surface_variant; });
            binding.importCandidateBadge.setText(switch (candidate.matchStatus()) {
                case "MATCHED" -> R.string.place_import_matched; case "AMBIGUOUS" -> R.string.place_import_ambiguous; default -> R.string.place_import_unmatched; });
            android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
            pill.setCornerRadius(context.getResources().getDimension(R.dimen.import_badge_padding) * 2);
            pill.setColor(androidx.core.graphics.ColorUtils.blendARGB(com.google.android.material.color.MaterialColors.getColor(binding.getRoot(), com.google.android.material.R.attr.colorSurface), badgeColor, 0.16f));
            binding.importCandidateBadge.setBackground(pill);
            binding.importCandidateBadge.setTextColor(badgeColor);
            AuthApiClient.Place place = candidate.place();
            String name = place != null ? place.name() : candidate.name();
            binding.importCandidateName.setText(name == null ? context.getString(R.string.place_import_unnamed) : name);
            String meta = place == null ? candidate.address()
                : place.category() == null ? place.regionLabel() : place.regionLabel() == null ? place.category() : context.getString(R.string.place_import_place_line, place.category(), place.regionLabel());
            binding.importCandidateAddress.setText(meta);
            binding.importCandidateAddress.setVisibility(meta == null ? View.GONE : View.VISIBLE);
            if (place == null) { binding.importCandidateImage.setTag(null); binding.importCandidateImage.setVisibility(View.GONE); }
            else PlaceImageLoader.bind(binding.importCandidateImage, place.imageUrl(), 256);
            binding.getRoot().setOnClickListener(ignored -> opened.open(candidate));
            boolean searchOnly = place == null && candidate.name() == null;
            binding.importCandidateAction.setText(searchOnly ? R.string.place_import_search : place == null ? R.string.place_import_add
                : saved ? R.string.place_import_saved : R.string.place_import_save);
            binding.importCandidateAction.setEnabled(searchOnly || !saved && !saving);
            binding.importCandidateAction.setOnClickListener(ignored -> (searchOnly ? opened : save).open(candidate));
        }
    }
}
