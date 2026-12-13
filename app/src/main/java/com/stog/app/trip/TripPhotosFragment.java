package com.stog.app.trip;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.stog.app.AppWindowBars;
import com.stog.app.R;
import com.stog.app.StogApplication;
import com.stog.app.auth.AuthApiClient;
import com.stog.app.databinding.FragmentTripPhotosBinding;

import java.util.List;

public final class TripPhotosFragment extends Fragment {
    private static final String ARG_TRIP_ID = "trip_id";

    private FragmentTripPhotosBinding binding;
    private TripPhotosViewModel model;
    private PhotoAdapter adapter;
    @Nullable private AlertDialog viewer;
    @Nullable private TripPhotosViewModel.Photo pendingSave;

    private final ActivityResultLauncher<PickVisualMediaRequest> picker = registerForActivityResult(
        new ActivityResultContracts.PickMultipleVisualMedia(TripPhotosViewModel.MAX_PICK), picked -> { if (!picked.isEmpty()) model.upload(picked); });
    private final ActivityResultLauncher<String> storagePermission = registerForActivityResult(
        new ActivityResultContracts.RequestPermission(), granted -> {
            TripPhotosViewModel.Photo photo = pendingSave; pendingSave = null;
            if (photo == null) return;
            if (granted) model.save(photo); else toast(R.string.trip_photo_save_failed);
        });

    public static TripPhotosFragment of(String tripId) {
        TripPhotosFragment fragment = new TripPhotosFragment();
        Bundle arguments = new Bundle(); arguments.putString(ARG_TRIP_ID, tripId); fragment.setArguments(arguments);
        return fragment;
    }

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentTripPhotosBinding.inflate(inflater, container, false); return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        model = new ViewModelProvider(this).get(TripPhotosViewModel.class);
        adapter = new PhotoAdapter(StogApplication.api(requireContext()), requireArguments().getString(ARG_TRIP_ID), this::show);
        binding.tripPhotosGrid.setLayoutManager(new GridLayoutManager(requireContext(), getResources().getInteger(R.integer.photo_grid_columns)));
        binding.tripPhotosGrid.setAdapter(adapter);
        binding.tripPhotosAdd.setOnClickListener(ignored -> picker.launch(new PickVisualMediaRequest.Builder()
            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build()));
        binding.tripPhotosRetry.setOnClickListener(ignored -> model.load());
        model.state().observe(getViewLifecycleOwner(), this::render);
        model.open(requireArguments().getString(ARG_TRIP_ID));
    }

    private void render(TripPhotosViewModel.State state) {
        boolean busy = state.kind() == TripPhotosViewModel.Kind.LOADING || state.uploading() > 0;
        binding.tripPhotosProgress.setVisibility(busy ? View.VISIBLE : View.GONE);
        binding.tripPhotosRetry.setVisibility(state.kind() == TripPhotosViewModel.Kind.ERROR ? View.VISIBLE : View.GONE);
        binding.tripPhotosAdd.setEnabled(state.kind() != TripPhotosViewModel.Kind.AUTH_ENDED);
        adapter.submit(state.photos());
        String status = state.uploading() > 0 ? getString(R.string.trip_photos_uploading, state.uploading()) : switch (state.kind()) {
            case LOADING -> getString(R.string.trip_photos_loading);
            case EMPTY -> "";
            case ERROR -> getString(R.string.trips_error);
            case AUTH_ENDED -> getString(R.string.trips_auth_ended);
            case CONTENT -> getString(R.string.trip_photos_count, state.photos().size());
        };
        binding.tripPhotosStatus.setText(status);
        binding.tripPhotosStatus.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
        boolean empty = state.kind() == TripPhotosViewModel.Kind.EMPTY && state.uploading() == 0;
        // The empty state carries its own upload button, so the top one would only repeat it.
        binding.tripPhotosAdd.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (empty) {
            com.stog.app.EmptyState.show(binding.tripPhotosEmpty, R.drawable.ic_camera_24, R.string.trip_photos_empty,
                    R.string.trip_photos_empty_body, R.string.trip_photos_empty_action, ignored -> binding.tripPhotosAdd.performClick());
        } else {
            com.stog.app.EmptyState.hide(binding.tripPhotosEmpty);
        }
        int notice = switch (state.notice()) {
            case UPLOAD_FAILED -> R.string.trip_photos_upload_failed;
            case LIMIT -> R.string.trip_photos_limit;
            case SAVED -> R.string.trip_photo_saved;
            case SAVE_FAILED -> R.string.trip_photo_save_failed;
            case DELETE_FAILED -> R.string.trip_photo_delete_failed;
            case NONE -> 0;
        };
        if (notice != 0) { toast(notice); model.consumeNotice(); }
    }

    private void show(TripPhotosViewModel.Photo photo) {
        View content = getLayoutInflater().inflate(R.layout.dialog_trip_photo, null, false);
        ImageView image = content.findViewById(R.id.trip_photo_full);
        ((TextView) content.findViewById(R.id.trip_photo_meta)).setText(getString(R.string.trip_photo_meta, photo.uploaderName(), day(photo.createdAt())));
        StogApplication.api(requireContext()).tripPhoto(requireArguments().getString(ARG_TRIP_ID), photo.photoId(), false, result -> {
            if (result.outcome() == AuthApiClient.CoverImageOutcome.CONTENT) image.setImageBitmap(result.bitmap());
        });
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(requireContext()).setView(content)
            .setPositiveButton(R.string.trip_photo_save, (dialog, which) -> save(photo))
            .setNegativeButton(R.string.trip_confirm_cancel, null);
        if (photo.mine()) builder.setNeutralButton(R.string.trip_photo_delete, (dialog, which) -> confirmDelete(photo));
        viewer = builder.create();
        AppWindowBars.show(viewer);
    }

    private void confirmDelete(TripPhotosViewModel.Photo photo) {
        AppWindowBars.show(new MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.trip_photo_delete_title)
            .setNegativeButton(R.string.trip_confirm_cancel, null).setPositiveButton(R.string.trip_photo_delete, (dialog, which) -> model.delete(photo)).create());
    }

    private void save(TripPhotosViewModel.Photo photo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingSave = photo;
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            return;
        }
        model.save(photo);
    }

    private static String day(String createdAt) {
        try {
            return java.time.OffsetDateTime.parse(createdAt).atZoneSameInstant(java.time.ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy년 M월 d일", java.util.Locale.KOREAN));
        } catch (RuntimeException malformed) { return ""; }
    }

    private void toast(int text) { Toast.makeText(requireContext(), text, Toast.LENGTH_SHORT).show(); }

    @Override public void onDestroyView() {
        if (viewer != null) viewer.dismiss();
        viewer = null;
        binding.tripPhotosAdd.setOnClickListener(null); binding.tripPhotosRetry.setOnClickListener(null); binding.tripPhotosGrid.setAdapter(null);
        adapter = null; binding = null; super.onDestroyView();
    }

    private static final class PhotoAdapter extends RecyclerView.Adapter<PhotoHolder> {
        private final AuthApiClient api; private final String tripId; private final Open open;
        private List<TripPhotosViewModel.Photo> items = List.of();
        PhotoAdapter(AuthApiClient api, String tripId, Open open) { this.api = api; this.tripId = tripId; this.open = open; setHasStableIds(true); }
        void submit(List<TripPhotosViewModel.Photo> next) {
            if (next.equals(items)) return;
            items = List.copyOf(next); notifyDataSetChanged();
        }
        @NonNull @Override public PhotoHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            ImageView view = (ImageView) LayoutInflater.from(parent.getContext()).inflate(R.layout.item_trip_photo, parent, false);
            int gap = parent.getResources().getDimensionPixelSize(R.dimen.trip_photo_gap);
            view.getLayoutParams().height = parent.getWidth() / parent.getResources().getInteger(R.integer.photo_grid_columns) - 2 * gap;
            return new PhotoHolder(view);
        }
        @Override public void onBindViewHolder(@NonNull PhotoHolder holder, int position) {
            TripPhotosViewModel.Photo photo = items.get(position);
            ImageView image = (ImageView) holder.itemView;
            image.setImageDrawable(null);
            image.setTag(photo.photoId());
            image.setContentDescription(image.getContext().getString(R.string.trip_photo_item, photo.uploaderName()));
            image.setOnClickListener(view -> open.open(photo));
            api.tripPhoto(tripId, photo.photoId(), true, result -> {
                if (photo.photoId().equals(image.getTag()) && result.outcome() == AuthApiClient.CoverImageOutcome.CONTENT) image.setImageBitmap(result.bitmap());
            });
        }
        @Override public int getItemCount() { return items.size(); }
        @Override public long getItemId(int position) { java.util.UUID id = java.util.UUID.fromString(items.get(position).photoId()); return id.getMostSignificantBits() ^ id.getLeastSignificantBits(); }
    }
    private static final class PhotoHolder extends RecyclerView.ViewHolder { PhotoHolder(View view) { super(view); } }
    private interface Open { void open(TripPhotosViewModel.Photo photo); }
}
