package com.stog.app;

import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.view.ViewCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.snackbar.Snackbar;
import com.stog.app.databinding.FragmentNotificationsBinding;
import com.stog.app.databinding.ItemNotificationBinding;
import com.stog.app.databinding.ItemNotificationHeaderBinding;
import com.stog.app.databinding.ItemNotificationMoreBinding;
import com.stog.app.social.Social;
import com.stog.app.social.SocialViewModel;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * In-app notifications grouped by day: likes and comments on my posts and members joining my trips. Opening the screen marks them
 * read; sliding a row left uncovers its delete button; older notifications load only through the more button at the end.
 */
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
            adapter.submit(notices);
            boolean empty = notices.notices().isEmpty() && notices.kind() == SocialViewModel.Kind.CONTENT && notices.nextCursor() == null;
            binding.notificationsStatus.setVisibility(notices.notices().isEmpty() && notices.kind() != SocialViewModel.Kind.CONTENT ? View.VISIBLE : View.GONE);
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

    private void delete(Social.Notice notice) { social.deleteNotice(notice, () -> failed(R.string.notifications_delete_failed)); }

    /** The server request failed and the list is already restored. Runs after the view may be gone. */
    private void failed(int message) {
        if (binding != null) Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_SHORT).show();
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

    @Nullable private static ZonedDateTime local(Social.Notice notice) {
        try { return Instant.parse(notice.createdAt()).atZone(ZoneId.systemDefault()); }
        catch (DateTimeParseException invalid) { return null; }
    }

    private String dayLabel(@Nullable LocalDate day) {
        if (day == null) return "";
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        if (day.equals(today)) return getString(R.string.notifications_today);
        if (day.equals(today.minusDays(1))) return getString(R.string.notifications_yesterday);
        int pattern = day.getYear() == today.getYear() ? R.string.notifications_day_pattern : R.string.date_pattern;
        return DateTimeFormatter.ofPattern(getString(pattern)).format(day);
    }

    @Override public void onDestroyView() {
        binding.notificationsList.setAdapter(null);
        binding = null;
        super.onDestroyView();
    }

    private static final int HEADER = 0, NOTICE = 1, MORE = 2;

    /** Rows are day headers, notifications, and a final more button while older notifications remain. */
    private final class NoticeAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final List<Object> rows = new ArrayList<>();
        private boolean hasMore, loadingMore;
        /** The one notification whose delete button is uncovered, if any. */
        @Nullable private String openId;

        void submit(SocialViewModel.NoticesState state) {
            rows.clear();
            LocalDate previous = null;
            boolean first = true;
            for (Social.Notice notice : state.notices()) {
                ZonedDateTime at = local(notice);
                LocalDate day = at == null ? null : at.toLocalDate();
                if (first || !Objects.equals(day, previous)) rows.add(dayLabel(day));
                rows.add(notice);
                previous = day;
                first = false;
            }
            hasMore = state.nextCursor() != null;
            loadingMore = state.loadingMore();
            if (openId != null && state.notices().stream().noneMatch(notice -> notice.noticeId().equals(openId))) openId = null;
            notifyDataSetChanged();
        }

        @Override public int getItemCount() { return rows.size() + (hasMore ? 1 : 0); }

        @Override public int getItemViewType(int position) {
            if (position == rows.size()) return MORE;
            return rows.get(position) instanceof String ? HEADER : NOTICE;
        }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            View view = switch (type) {
                case HEADER -> ItemNotificationHeaderBinding.inflate(getLayoutInflater(), parent, false).getRoot();
                case MORE -> ItemNotificationMoreBinding.inflate(getLayoutInflater(), parent, false).getRoot();
                default -> ItemNotificationBinding.inflate(getLayoutInflater(), parent, false).getRoot();
            };
            return new RecyclerView.ViewHolder(view) { };
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            switch (getItemViewType(position)) {
                case HEADER -> ItemNotificationHeaderBinding.bind(holder.itemView).notificationHeader.setText((String) rows.get(position));
                case MORE -> {
                    ItemNotificationMoreBinding more = ItemNotificationMoreBinding.bind(holder.itemView);
                    more.notificationMore.setEnabled(!loadingMore);
                    more.notificationMore.setText(loadingMore ? R.string.notifications_more_loading : R.string.notifications_more);
                    more.notificationMore.setOnClickListener(ignored -> social.loadMoreNotices(() -> failed(R.string.notifications_more_failed)));
                }
                default -> bindNotice(ItemNotificationBinding.bind(holder.itemView), (Social.Notice) rows.get(position));
            }
        }

        /** A shared-link result is the app talking, not a person: a link mark on the same hexagon instead of the user's own photo. */
        private void bindImportBadge(ImageView avatar) {
            avatar.setTag(R.id.avatar_user, null);
            avatar.setClipToOutline(false);
            avatar.setBackgroundResource(R.drawable.profile_badge);
            avatar.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            int padding = getResources().getDimensionPixelSize(R.dimen.avatar_padding);
            avatar.setPadding(padding, padding, padding, padding);
            avatar.setImageResource(R.drawable.ic_link_24);
            avatar.setImageTintList(ColorStateList.valueOf(MaterialColors.getColor(avatar, com.google.android.material.R.attr.colorSurface)));
        }

        private void bindNotice(ItemNotificationBinding row, Social.Notice notice) {
            if ("PLACE_IMPORTED".equals(notice.type())) bindImportBadge(row.notificationAvatar);
            else {
                row.notificationAvatar.setImageTintList(null);
                PostAdapter.bindAvatar(social.api(), row.notificationAvatar, notice.actor());
            }
            row.notificationText.setText(text(notice));
            ZonedDateTime at = local(notice);
            row.notificationDate.setText(at == null ? "" : DateTimeFormatter.ofPattern(getString(R.string.notifications_time_pattern)).format(at));
            row.notificationUnread.setVisibility(notice.read() ? View.INVISIBLE : View.VISIBLE);
            int width = getResources().getDimensionPixelSize(R.dimen.notification_delete_width);
            row.notificationFront.animate().cancel();
            row.notificationFront.setTranslationX(notice.noticeId().equals(openId) ? -width : 0);
            row.notificationFront.setOnClickListener(ignored -> open(notice));
            row.notificationFront.setOnTouchListener(new Reveal(notice, row.notificationFront, width));
            row.notificationDelete.setOnClickListener(ignored -> { openId = null; delete(notice); });
            // Sliding is not reachable with a screen reader, so the row also offers delete as an accessibility action.
            Object previous = row.notificationFront.getTag(R.id.notification_delete_action);
            if (previous != null) ViewCompat.removeAccessibilityAction(row.notificationFront, (Integer) previous);
            row.notificationFront.setTag(R.id.notification_delete_action, ViewCompat.addAccessibilityAction(row.notificationFront,
                getString(R.string.notifications_delete), (view, arguments) -> { delete(notice); return true; }));
        }

        /** Marks {@code id} as the open row and closes the row that was open before it. */
        void setOpen(@Nullable String id) {
            String before = openId;
            openId = id;
            if (before == null || before.equals(id)) return;
            for (int position = 0; position < rows.size(); position++)
                if (rows.get(position) instanceof Social.Notice notice && notice.noticeId().equals(before)) notifyItemChanged(position);
        }

        /**
         * Slides the front of a row sideways to uncover the delete button. A tap on a row opens it unless some row is uncovered, in
         * which case the tap only closes that row. Vertical drags are left to the list.
         */
        private final class Reveal implements View.OnTouchListener {
            private final Social.Notice notice;
            private final View front;
            private final int width;
            private final int slop;
            private float downX, downY, startX;
            private boolean dragging;

            Reveal(Social.Notice notice, View front, int width) {
                this.notice = notice;
                this.front = front;
                this.width = width;
                slop = ViewConfiguration.get(front.getContext()).getScaledTouchSlop();
            }

            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        downX = event.getRawX();
                        downY = event.getRawY();
                        startX = front.getTranslationX();
                        dragging = false;
                        front.drawableHotspotChanged(event.getX(), event.getY());
                        front.setPressed(true);
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                        if (!dragging && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) {
                            dragging = true;
                            front.setPressed(false);
                            front.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        if (dragging) front.setTranslationX(Math.max(-width, Math.min(0, startX + dx)));
                    }
                    case MotionEvent.ACTION_UP -> {
                        front.setPressed(false);
                        if (dragging) settle(front.getTranslationX() < -width / 2f);
                        else if (openId != null) { boolean mine = notice.noticeId().equals(openId); setOpen(null); if (mine) settle(false); }
                        else front.performClick();
                    }
                    case MotionEvent.ACTION_CANCEL -> {
                        front.setPressed(false);
                        settle(notice.noticeId().equals(openId));
                    }
                    default -> { }
                }
                return true;
            }

            private void settle(boolean open) {
                setOpen(open ? notice.noticeId() : notice.noticeId().equals(openId) ? null : openId);
                front.animate().translationX(open ? -width : 0).setDuration(150).start();
            }
        }
    }
}
