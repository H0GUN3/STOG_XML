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

/** General post from gallery pictures (up to ten) with a caption. */
public final class PostComposeFragment extends Fragment {
    private FragmentPostComposeBinding binding;
    private SocialViewModel social;
    private final ActivityResultLauncher<PickVisualMediaRequest> picker = registerForActivityResult(
        new ActivityResultContracts.PickMultipleVisualMedia(SocialViewModel.MAX_POST_IMAGES), this::picked);

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentPostComposeBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        social = new ViewModelProvider(requireActivity()).get(SocialViewModel.class);
        if (state == null) social.startPost();
        DraftAdapter drafts = new DraftAdapter();
        binding.composeImages.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        binding.composeImages.setAdapter(drafts);
        binding.composePick.setOnClickListener(ignored -> picker.launch(new PickVisualMediaRequest.Builder()
            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build()));
        binding.composeSubmit.setOnClickListener(ignored -> social.submitPost(String.valueOf(binding.composeCaption.getText())));
        social.draft().observe(getViewLifecycleOwner(), images -> { drafts.submit(images); render(); });
        social.postSave().observe(getViewLifecycleOwner(), save -> {
            render();
            if (save == SocialViewModel.SaveKind.SAVED) { social.startPost(); getParentFragmentManager().popBackStack(); }
        });
    }

    private void picked(List<Uri> images) { if (!images.isEmpty()) social.addDraftImages(images); }

    private void render() {
        if (binding == null) return;
        SocialViewModel.SaveKind save = social.postSave().getValue();
        int count = social.draft().getValue().size();
        boolean saving = save == SocialViewModel.SaveKind.SAVING;
        binding.composeProgress.setVisibility(saving ? View.VISIBLE : View.GONE);
        binding.composeSubmit.setEnabled(!saving && count > 0);
        binding.composePick.setEnabled(!saving && count < SocialViewModel.MAX_POST_IMAGES);
        binding.composeStatus.setText(save == SocialViewModel.SaveKind.FAILED ? getString(R.string.post_submit_failed)
            : getString(R.string.post_image_count, count, SocialViewModel.MAX_POST_IMAGES));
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
}
