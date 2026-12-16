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

import com.stog.app.databinding.FragmentProfileEditBinding;
import com.stog.app.social.Social;
import com.stog.app.social.SocialViewModel;

/** Edits my display name, bio and profile image. */
public final class ProfileEditFragment extends Fragment {
    private static final String WELCOME = "welcome";

    /** Opened once after a social sign-up: the same screen with a line saying the names came from the provider. */
    static ProfileEditFragment welcome() {
        ProfileEditFragment fragment = new ProfileEditFragment();
        Bundle args = new Bundle();
        args.putBoolean(WELCOME, true);
        fragment.setArguments(args);
        return fragment;
    }

    private FragmentProfileEditBinding binding;
    private SocialViewModel social;
    private boolean filled;
    /** Set by the save button: only that save closes the screen, a photo change alone keeps the user here. */
    private boolean leaveOnSaved;
    private static final String LEAVE_ON_SAVED = "leave_on_saved";
    private final ActivityResultLauncher<PickVisualMediaRequest> picker = registerForActivityResult(
        new ActivityResultContracts.PickVisualMedia(), this::picked);

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentProfileEditBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        filled = state != null;
        social = new ViewModelProvider(requireActivity()).get(SocialViewModel.class);
        // A recreated screen keeps the save in flight and whether it should close the screen when done.
        if (state == null) social.resetProfileSave(); else leaveOnSaved = state.getBoolean(LEAVE_ON_SAVED);
        binding.editWelcome.setVisibility(getArguments() != null && getArguments().getBoolean(WELCOME) ? View.VISIBLE : View.GONE);
        binding.editChangeImage.setOnClickListener(ignored -> picker.launch(new PickVisualMediaRequest.Builder()
            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build()));
        binding.editRemoveImage.setOnClickListener(ignored -> social.removeProfileImage());
        binding.editSave.setOnClickListener(ignored -> {
            String name = String.valueOf(binding.editName.getText()).strip();
            if (name.isEmpty()) { binding.editStatus.setText(R.string.profile_name_required); return; }
            leaveOnSaved = true;
            social.updateProfile(name, String.valueOf(binding.editRealName.getText()).strip(), String.valueOf(binding.editBio.getText()).strip());
        });
        social.profile(SocialViewModel.ME).observe(getViewLifecycleOwner(), profileState -> {
            Social.Profile profile = profileState.profile();
            if (profile == null) return;
            if (!filled) { filled = true; binding.editName.setText(profile.displayName()); binding.editRealName.setText(profile.realName()); binding.editBio.setText(profile.bio()); }
            binding.editRemoveImage.setVisibility(profile.hasProfileImage() ? View.VISIBLE : View.GONE);
            PostAdapter.bindAvatar(social.api(), binding.editAvatar, new Social.User(profile.userId(), profile.displayName(), profile.hasProfileImage()));
        });
        social.profileSave().observe(getViewLifecycleOwner(), save -> {
            boolean saving = save == SocialViewModel.SaveKind.SAVING;
            binding.editSave.setEnabled(!saving);
            binding.editChangeImage.setEnabled(!saving);
            binding.editStatus.setText(switch (save) {
                case SAVING -> getString(R.string.profile_saving);
                case SAVED -> getString(R.string.profile_saved);
                case FAILED -> getString(R.string.profile_save_failed);
                case IDLE -> "";
            });
            if (save == SocialViewModel.SaveKind.FAILED) leaveOnSaved = false;
            if (save == SocialViewModel.SaveKind.SAVED && leaveOnSaved) {
                leaveOnSaved = false;
                android.widget.Toast.makeText(requireContext().getApplicationContext(), R.string.profile_saved, android.widget.Toast.LENGTH_SHORT).show();
                getParentFragmentManager().popBackStack();
            }
        });
        social.reloadProfile(SocialViewModel.ME);
    }

    @Override public void onSaveInstanceState(@NonNull Bundle out) { super.onSaveInstanceState(out); out.putBoolean(LEAVE_ON_SAVED, leaveOnSaved); }

    private void picked(@Nullable Uri image) { if (image != null) social.setProfileImage(image); }

    @Override public void onDestroyView() { binding = null; super.onDestroyView(); }
}
