package com.stog.app;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.stog.app.auth.AuthApiClient;
import com.stog.app.databinding.FragmentBlockedUsersBinding;
import com.stog.app.databinding.ItemBlockedUserBinding;
import com.stog.app.social.Social;
import com.stog.app.social.SocialViewModel;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** F-07: the users I blocked, each with an unblock button, reached from the user tab's more sheet. */
public final class BlockedUsersFragment extends Fragment {
    private FragmentBlockedUsersBinding binding;
    private SocialViewModel social;
    private BlockedAdapter adapter;

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentBlockedUsersBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        social = new ViewModelProvider(requireActivity()).get(SocialViewModel.class);
        adapter = new BlockedAdapter(social.api(), this::unblock);
        binding.blockedUsersList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.blockedUsersList.setAdapter(adapter);
        binding.blockedUsersRetry.setOnClickListener(ignored -> social.loadBlocked());
        social.blocked().observe(getViewLifecycleOwner(), this::render);
        social.loadBlocked();
    }

    private void render(SocialViewModel.BlockedState state) {
        binding.blockedUsersProgress.setVisibility(state.kind() == SocialViewModel.Kind.LOADING ? View.VISIBLE : View.GONE);
        binding.blockedUsersRetry.setVisibility(state.kind() == SocialViewModel.Kind.ERROR ? View.VISIBLE : View.GONE);
        adapter.submit(state.users());
        binding.blockedUsersStatus.setText(switch (state.kind()) {
            case LOADING -> state.users().isEmpty() ? getString(R.string.blocked_users_loading) : "";
            case CONTENT -> state.users().isEmpty() ? getString(R.string.blocked_users_empty) : "";
            case ERROR -> getString(R.string.blocked_users_error);
            case AUTH_ENDED -> getString(R.string.trips_auth_ended);
        });
        binding.blockedUsersStatus.setVisibility(binding.blockedUsersStatus.length() == 0 ? View.GONE : View.VISIBLE);
    }

    /** A successful unblock removes the row through the view model; a failure re-enables its button. */
    private void unblock(Social.User user) {
        android.content.Context app = requireContext().getApplicationContext();
        adapter.setPending(user.userId(), true);
        social.setBlocked(user.userId(), false, done -> {
            if (done) return;
            Toast.makeText(app, R.string.user_block_failed, Toast.LENGTH_SHORT).show();
            if (binding != null) adapter.setPending(user.userId(), false);
        });
    }

    @Override public void onDestroyView() {
        binding.blockedUsersRetry.setOnClickListener(null);
        binding.blockedUsersList.setAdapter(null);
        binding = null;
        super.onDestroyView();
    }

    private static final class BlockedAdapter extends RecyclerView.Adapter<BlockedHolder> {
        private final AuthApiClient api;
        private final Consumer<Social.User> unblock;
        private final Set<String> pending = new HashSet<>();
        private List<Social.User> users = List.of();

        BlockedAdapter(AuthApiClient api, Consumer<Social.User> unblock) { this.api = api; this.unblock = unblock; setHasStableIds(true); }

        void submit(List<Social.User> next) {
            List<Social.User> old = users;
            users = next;
            pending.retainAll(next.stream().map(Social.User::userId).collect(java.util.stream.Collectors.toSet()));
            androidx.recyclerview.widget.DiffUtil.calculateDiff(new androidx.recyclerview.widget.DiffUtil.Callback() {
                @Override public int getOldListSize() { return old.size(); }
                @Override public int getNewListSize() { return next.size(); }
                @Override public boolean areItemsTheSame(int a, int b) { return old.get(a).userId().equals(next.get(b).userId()); }
                @Override public boolean areContentsTheSame(int a, int b) { return old.get(a).equals(next.get(b)); }
            }).dispatchUpdatesTo(this);
        }

        void setPending(String userId, boolean waiting) {
            if (waiting) pending.add(userId); else pending.remove(userId);
            for (int index = 0; index < users.size(); index++) if (users.get(index).userId().equals(userId)) notifyItemChanged(index);
        }

        @NonNull @Override public BlockedHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new BlockedHolder(ItemBlockedUserBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override public void onBindViewHolder(@NonNull BlockedHolder holder, int position) {
            Social.User user = users.get(position);
            ItemBlockedUserBinding view = holder.binding;
            PostAdapter.bindAvatar(api, view.blockedUserAvatar, user);
            view.blockedUserName.setText(user.displayName());
            view.blockedUserUnblock.setContentDescription(view.getRoot().getContext().getString(R.string.blocked_users_unblock_description, user.displayName()));
            view.blockedUserUnblock.setEnabled(!pending.contains(user.userId()));
            view.blockedUserUnblock.setOnClickListener(ignored -> unblock.accept(user));
        }

        @Override public int getItemCount() { return users.size(); }

        @Override public long getItemId(int position) {
            java.util.UUID id = java.util.UUID.fromString(users.get(position).userId());
            return id.getMostSignificantBits() ^ id.getLeastSignificantBits();
        }
    }

    private static final class BlockedHolder extends RecyclerView.ViewHolder {
        final ItemBlockedUserBinding binding;
        BlockedHolder(ItemBlockedUserBinding binding) { super(binding.getRoot()); this.binding = binding; }
    }
}
