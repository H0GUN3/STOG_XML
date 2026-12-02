package com.stog.app;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.stog.app.databinding.FragmentNotificationsBinding;
import com.stog.app.databinding.ItemNotificationBinding;
import com.stog.app.social.Social;
import com.stog.app.social.SocialViewModel;

import java.util.List;

/** In-app notifications: likes and comments on my posts and members joining my trips. Opening the screen marks them read. */
public final class NotificationsFragment extends Fragment {
    private FragmentNotificationsBinding binding;
    private SocialViewModel social;

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentNotificationsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        social = new ViewModelProvider(requireActivity()).get(SocialViewModel.class);
        NoticeAdapter adapter = new NoticeAdapter();
        binding.notificationsList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.notificationsList.setAdapter(adapter);
        social.notices().observe(getViewLifecycleOwner(), notices -> {
            adapter.submit(notices.notices());
            boolean empty = notices.notices().isEmpty() && notices.kind() == SocialViewModel.Kind.CONTENT;
            binding.notificationsStatus.setVisibility(notices.notices().isEmpty() && !empty ? View.VISIBLE : View.GONE);
            if (empty) EmptyState.show(binding.notificationsEmptyState, R.drawable.ashell_bell, R.string.notifications_empty, R.string.notifications_empty_body);
            else EmptyState.hide(binding.notificationsEmptyState);
            binding.notificationsStatus.setText(switch (notices.kind()) {
                case LOADING -> getString(R.string.notifications_loading);
                case ERROR, AUTH_ENDED -> getString(R.string.notifications_error);
                case CONTENT -> getString(R.string.notifications_empty);
            });
        });
        social.loadNotices();
    }

    private void open(Social.Notice notice) {
        MainFragment main = (MainFragment) requireParentFragment();
        if ("PLACE_IMPORTED".equals(notice.type()) && notice.importJobId() != null) main.openImportJob(notice.importJobId());
        else if ("TRIP_MEMBER_JOINED".equals(notice.type()) && notice.tripId() != null) main.openTrip(notice.tripId());
        else if ("USER_FOLLOWED".equals(notice.type())) main.openProfile(notice.actor().userId());
        else if (notice.postId() != null) main.openPostList(SocialViewModel.singlePost(notice.postId()), null);
    }

    private String text(Social.Notice notice) {
        String actor = notice.actor().displayName();
        return switch (notice.type()) {
            case "POST_LIKED" -> getString(R.string.notification_post_liked, actor);
            case "POST_COMMENTED" -> getString(R.string.notification_post_commented, actor, notice.commentPreview() == null ? "" : notice.commentPreview());
            case "USER_FOLLOWED" -> getString(R.string.notification_user_followed, actor);
            case "TRIP_MEMBER_JOINED" -> getString(R.string.notification_trip_joined, actor, notice.tripName() == null ? "" : notice.tripName());
            case "PLACE_IMPORTED" -> !"DONE".equals(notice.importStatus()) ? getString(R.string.notification_place_import_failed)
                : notice.importCount() == 0 ? getString(R.string.notification_place_import_empty)
                : getString(R.string.notification_place_imported, notice.importCount());
            default -> actor;
        };
    }

    @Override public void onDestroyView() {
        binding.notificationsList.setAdapter(null);
        binding = null;
        super.onDestroyView();
    }

    private final class NoticeAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private List<Social.Notice> notices = List.of();

        void submit(List<Social.Notice> next) { notices = next; notifyDataSetChanged(); }

        @Override public int getItemCount() { return notices.size(); }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new RecyclerView.ViewHolder(ItemNotificationBinding.inflate(getLayoutInflater(), parent, false).getRoot()) { };
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            Social.Notice notice = notices.get(position);
            ItemNotificationBinding row = ItemNotificationBinding.bind(holder.itemView);
            PostAdapter.bindAvatar(social.api(), row.notificationAvatar, notice.actor());
            row.notificationText.setText(text(notice));
            row.notificationDate.setText(Social.localDate(row.getRoot().getContext(), notice.createdAt()));
            row.notificationUnread.setVisibility(notice.read() ? View.INVISIBLE : View.VISIBLE);
            row.getRoot().setOnClickListener(ignored -> open(notice));
        }
    }
}
