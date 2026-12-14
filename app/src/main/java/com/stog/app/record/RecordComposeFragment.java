package com.stog.app.record;

import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.stog.app.R;
import com.stog.app.auth.AuthApiClient;
import com.stog.app.databinding.FragmentRecordComposeBinding;
import com.stog.app.trip.TripViewModel;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class RecordComposeFragment extends Fragment {
    private FragmentRecordComposeBinding binding;
    private RecordViewModel model;
    private TripViewModel trips;
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentRecordComposeBinding.inflate(inflater, container, false); return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        model = new ViewModelProvider(requireActivity()).get(RecordViewModel.class);
        trips = new ViewModelProvider(requireParentFragment()).get(TripViewModel.class);
        RecordViewModel.Draft draft = model.draft();
        if (draft != null) showPreview(draft);
        TripViewModel.DetailState trip = trips.detail().getValue();
        boolean hasTrip = trips.selectedTripId() != null && trip != null && trip.trip() != null && !"PAST".equals(trip.trip().status());
        binding.composeLinkTrip.setVisibility(hasTrip ? View.VISIBLE : View.GONE);
        if (hasTrip) { binding.composeLinkTrip.setText(getString(R.string.record_link_trip, trip.trip().name())); binding.composeLinkTrip.setChecked(true); }
        binding.composeSave.setOnClickListener(ignored -> model.saveDraft(String.valueOf(binding.composeMemo.getText()), binding.composePublic.isChecked(),
            binding.composeLinkTrip.getVisibility() == View.VISIBLE && binding.composeLinkTrip.isChecked() ? trips.selectedTripId() : null,
            binding.composeShare.isChecked()));
        binding.composePublic.setOnCheckedChangeListener((button, checked) -> binding.composeShare.setVisibility(checked ? View.VISIBLE : View.GONE));
        binding.composeShare.setVisibility(binding.composePublic.isChecked() ? View.VISIBLE : View.GONE);
        model.save().observe(getViewLifecycleOwner(), this::render);
    }

    private void showPreview(RecordViewModel.Draft draft) {
        java.io.File photo = draft.photo();
        View root = binding.getRoot();
        decoder.execute(() -> {
            Bitmap bitmap;
            try { bitmap = AuthApiClient.decodeBounded(java.nio.file.Files.readAllBytes(photo.toPath()), 1024); }
            catch (java.io.IOException failure) { bitmap = null; }
            Bitmap shown = bitmap;
            root.post(() -> { if (binding != null && shown != null) binding.composePhoto.setImageBitmap(shown); });
        });
    }

    private void render(RecordViewModel.SaveState state) {
        boolean saving = state.kind() == RecordViewModel.SaveKind.SAVING;
        binding.composeProgress.setVisibility(saving ? View.VISIBLE : View.GONE);
        binding.composeSave.setEnabled(!saving && model.draft() != null);
        binding.composeStatus.setText(switch (state.kind()) {
            case SAVING -> getString(R.string.record_saving);
            case SAVED -> getString(state.newCell() ? R.string.record_saved_new_cell : R.string.record_saved_same_cell, (int) state.cellCount())
                + (state.posted() ? getString(R.string.record_posted_suffix) : "");
            case TOO_COARSE -> getString(R.string.record_too_coarse);
            case FAILED -> getString(R.string.record_save_failed);
            case AUTH_ENDED -> getString(R.string.place_search_auth_ended);
            case IDLE -> "";
        });
    }

    @Override public void onDestroyView() { binding.composeSave.setOnClickListener(null); binding.composePublic.setOnCheckedChangeListener(null); binding = null; super.onDestroyView(); }
    @Override public void onDestroy() { decoder.shutdown(); super.onDestroy(); }
}
