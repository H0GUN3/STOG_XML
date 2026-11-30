package com.stog.app;

import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.stog.app.databinding.FragmentPostComposeBinding;
import com.stog.app.databinding.ItemDraftImageBinding;
import com.stog.app.social.SocialViewModel;

import java.util.List;

/** General post from gallery pictures (up to ten), or, opened for a trip, a trip post from my public records of that trip. */
public final class PostComposeFragment extends Fragment {
    private static final String ARG_TRIP_ID = "trip_id";
    private FragmentPostComposeBinding binding;
    private SocialViewModel social;
    private final ActivityResultLauncher<PickVisualMediaRequest> picker = registerForActivityResult(
        new ActivityResultContracts.PickMultipleVisualMedia(SocialViewModel.MAX_POST_IMAGES), this::picked);

    public static PostComposeFragment forTrip(String tripId) {
        Bundle arguments = new Bundle();
        arguments.putString(ARG_TRIP_ID, tripId);
        PostComposeFragment fragment = new PostComposeFragment();
        fragment.setArguments(arguments);
        return fragment;
    }

    boolean forTrip() { return tripId() != null; }

    @Nullable private String tripId() { return getArguments() == null ? null : getArguments().getString(ARG_TRIP_ID); }

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentPostComposeBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        social = new ViewModelProvider(requireActivity()).get(SocialViewModel.class);
        if (state == null) social.startPost();
        binding.composeImages.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        String tripId = tripId();
        if (tripId != null) bindTrip(tripId, state == null); else bindGallery();
        social.postSave().observe(getViewLifecycleOwner(), save -> {
            render();
            if (save == SocialViewModel.SaveKind.SAVED) { social.startPost(); getParentFragmentManager().popBackStack(); }
        });
    }

    private void bindGallery() {
        DraftAdapter drafts = new DraftAdapter();
        binding.composeImages.setAdapter(drafts);
        binding.composePick.setOnClickListener(ignored -> picker.launch(new PickVisualMediaRequest.Builder()
            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build()));
        binding.composeSubmit.setOnClickListener(ignored -> social.submitPost(String.valueOf(binding.composeCaption.getText())));
        social.draft().observe(getViewLifecycleOwner(), images -> { drafts.submit(images); render(); });
    }

    private void bindTrip(String tripId, boolean fresh) {
        RecordAdapter records = new RecordAdapter();
        binding.composeImages.setAdapter(records);
        binding.composePick.setText(R.string.trips_retry);
        binding.composePick.setIcon(null);
        binding.composePick.setOnClickListener(ignored -> social.loadTripRecords(tripId));
        binding.composeSubmit.setOnClickListener(ignored -> social.submitTripPost(String.valueOf(binding.composeCaption.getText())));
        SocialViewModel.TripRecordsState loaded = social.tripRecords().getValue();
        if (fresh || loaded == null || !tripId.equals(loaded.tripId())) social.loadTripRecords(tripId);
        social.tripRecords().observe(getViewLifecycleOwner(), state -> {
            records.submit(state == null ? List.of() : state.recordIds(), social.pickedRecords().getValue());
            render();
        });
        social.pickedRecords().observe(getViewLifecycleOwner(), picked -> {
            SocialViewModel.TripRecordsState state = social.tripRecords().getValue();
            records.submit(state == null ? List.of() : state.recordIds(), picked);
            render();
        });
    }

    private void picked(List<Uri> images) { if (!images.isEmpty()) social.addDraftImages(images); }

    private void render() {
        if (binding == null) return;
        SocialViewModel.SaveKind save = social.postSave().getValue();
        boolean saving = save == SocialViewModel.SaveKind.SAVING;
        binding.composeProgress.setVisibility(saving ? View.VISIBLE : View.GONE);
        if (forTrip()) { renderTrip(save, saving); return; }
        int count = social.draft().getValue().size();
        binding.composeSubmit.setEnabled(!saving && count > 0);
        binding.composePick.setEnabled(!saving && count < SocialViewModel.MAX_POST_IMAGES);
        binding.composeStatus.setText(save == SocialViewModel.SaveKind.FAILED ? getString(R.string.post_submit_failed)
            : getString(R.string.post_image_count, count, SocialViewModel.MAX_POST_IMAGES));
    }

    private void renderTrip(SocialViewModel.SaveKind save, boolean saving) {
        SocialViewModel.TripRecordsState state = social.tripRecords().getValue();
        SocialViewModel.Kind kind = state == null ? SocialViewModel.Kind.LOADING : state.kind();
        int picked = social.pickedRecords().getValue().size();
        boolean failed = kind == SocialViewModel.Kind.ERROR || kind == SocialViewModel.Kind.AUTH_ENDED;
        binding.composePick.setVisibility(kind == SocialViewModel.Kind.ERROR ? View.VISIBLE : View.GONE);
        binding.composeImages.setVisibility(kind == SocialViewModel.Kind.CONTENT && !state.recordIds().isEmpty() ? View.VISIBLE : View.GONE);
        binding.composeSubmit.setEnabled(!saving && picked > 0);
        String status;
        if (save == SocialViewModel.SaveKind.FAILED) status = getString(R.string.post_submit_failed);
        else if (kind == SocialViewModel.Kind.LOADING) status = getString(R.string.post_trip_records_loading);
        else if (failed) status = getString(R.string.post_trip_records_error);
        else if (state.recordIds().isEmpty()) status = getString(R.string.post_trip_records_empty);
        else status = getString(R.string.post_trip_picked, picked, SocialViewModel.MAX_POST_IMAGES);
        if (kind == SocialViewModel.Kind.CONTENT && state.privateCount() > 0) status += "\n" + getString(R.string.post_trip_private_note, state.privateCount());
        binding.composeStatus.setText(status);
    }

    @Override public void onDestroyView() {
        binding.composeImages.setAdapter(null);
        binding = null;
        super.onDestroyView();
    }

    private final class DraftAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private List<SocialViewModel.DraftImage> images = List.of();

        void submit(List<SocialViewModel.DraftImage> next) { images = next; notifyDataSetChanged(); }

        @Override public int getItemCount() { return images.size(); }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new RecyclerView.ViewHolder(ItemDraftImageBinding.inflate(getLayoutInflater(), parent, false).getRoot()) { };
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ItemDraftImageBinding view = ItemDraftImageBinding.bind(holder.itemView);
            view.draftImage.setImageBitmap(images.get(position).preview());
            view.draftRemove.setOnClickListener(ignored -> social.removeDraftImage(holder.getBindingAdapterPosition()));
        }
    }

    private final class RecordAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final float UNPICKED_ALPHA = 0.4f;
        private List<String> recordIds = List.of();
        private List<String> picked = List.of();

        RecordAdapter() { setHasStableIds(true); }

        void submit(List<String> nextRecords, List<String> nextPicked) { recordIds = nextRecords; picked = nextPicked; notifyDataSetChanged(); }

        @Override public long getItemId(int position) { return recordIds.get(position).hashCode(); }
        @Override public int getItemCount() { return recordIds.size(); }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            ItemDraftImageBinding view = ItemDraftImageBinding.inflate(getLayoutInflater(), parent, false);
            view.draftRemove.setVisibility(View.GONE);
            return new RecyclerView.ViewHolder(view.getRoot()) { };
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ItemDraftImageBinding view = ItemDraftImageBinding.bind(holder.itemView);
            String recordId = recordIds.get(position);
            int order = picked.indexOf(recordId);
            view.draftImage.setAlpha(order >= 0 ? 1f : UNPICKED_ALPHA);
            holder.itemView.setSelected(order >= 0);
            holder.itemView.setContentDescription(order >= 0 ? getString(R.string.post_trip_record_picked, order + 1) : getString(R.string.post_trip_record_unpicked));
            holder.itemView.setOnClickListener(ignored -> social.toggleRecord(recordId));
            if (!recordId.equals(view.draftImage.getTag())) {
                view.draftImage.setTag(recordId);
                view.draftImage.setImageDrawable(null);
                social.api().recordImage(recordId, true, result -> {
                    if (result.bitmap() != null && recordId.equals(view.draftImage.getTag())) view.draftImage.setImageBitmap(result.bitmap());
                });
            }
        }
    }
}
