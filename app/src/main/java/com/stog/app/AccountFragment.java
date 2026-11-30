package com.stog.app;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.stog.app.auth.AuthApiClient;
import com.stog.app.databinding.FragmentAccountBinding;
import com.stog.app.databinding.SheetAccountMoreBinding;
import com.stog.app.social.Social;
import com.stog.app.social.SocialViewModel;

import java.util.List;

/** A user's profile (mine when no user id is given): avatar, name, bio, counts and a three-column grid of their posts. */
public final class AccountFragment extends Fragment {
    private static final int COLUMNS = 3;
    private static final float INACTIVE_TAB = 0.4f;
    private static final String USER = "user";
    private static final String PRIVATE_TAB = "private_tab";
    private FragmentAccountBinding binding;
    private SocialViewModel social;
    @Nullable private BottomSheetDialog moreSheet;
    @Nullable private String gridFeed;
    private long gridPostCount = -1;
    private boolean privateTab;

    /** The shown profile's nickname for the top bar, or null until it has loaded. */
    @androidx.annotation.Nullable String nickname() {
        if (social == null) return null;
        SocialViewModel.ProfileState state = social.profile(profileKey()).getValue();
        return state == null || state.profile() == null || state.profile().displayName().isEmpty() ? null : state.profile().displayName();
    }

    static AccountFragment forUser(String userId) {
        AccountFragment fragment = new AccountFragment();
        Bundle arguments = new Bundle();
        arguments.putString(USER, userId);
        fragment.setArguments(arguments);
        return fragment;
    }

    private String profileKey() {
        String user = getArguments() == null ? null : getArguments().getString(USER);
        return user == null ? SocialViewModel.ME : user;
    }

    boolean isMine() { return SocialViewModel.ME.equals(profileKey()); }

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentAccountBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        social = new ViewModelProvider(requireActivity()).get(SocialViewModel.class);
        privateTab = state != null && state.getBoolean(PRIVATE_TAB);
        ProfileAdapter adapter = new ProfileAdapter(social.api(), post -> {
            String feed = shownFeed();
            if (feed != null) ((MainFragment) requireParentFragment()).openPostList(feed, post.postId());
        }, shown -> {
            if (shown.isBlocked()) setBlocked(shown, false);
            else social.setFollowing(shown.userId(), !shown.isFollowing());
        }, value -> privateTab = value);
        adapter.select(privateTab);
        GridLayoutManager layout = new GridLayoutManager(requireContext(), COLUMNS);
        layout.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override public int getSpanSize(int position) { return adapter.getItemViewType(position) == ProfileAdapter.PHOTO ? 1 : COLUMNS; }
        });
        binding.accountContent.setLayoutManager(layout);
        binding.accountContent.setAdapter(adapter);
        binding.accountContent.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView list, int dx, int dy) {
                String feed = shownFeed();
                if (dy > 0 && feed != null && layout.findLastVisibleItemPosition() >= adapter.getItemCount() - COLUMNS) social.loadFeed(feed, true);
            }
        });
        social.profile(profileKey()).observe(getViewLifecycleOwner(), profileState -> {
            adapter.setProfile(profileState.profile());
            if (getParentFragment() instanceof MainFragment main) main.refreshToolbar();
            Social.Profile shown = profileState.profile();
            if (shown == null) return;
            if (gridFeed == null) {
                gridFeed = SocialViewModel.userFeed(shown.userId());
                social.feed(gridFeed).observe(getViewLifecycleOwner(), feed -> adapter.setFeed(false, feed));
                if (shown.isMe()) {
                    social.feed(SocialViewModel.MY_PRIVATE).observe(getViewLifecycleOwner(), feed -> adapter.setFeed(true, feed));
                    social.loadFeed(SocialViewModel.MY_PRIVATE, false);
                }
            }
            if (shown.postCount() != gridPostCount) {
                gridPostCount = shown.postCount();
                social.loadFeed(gridFeed, false);
            }
        });
        social.reloadProfile(profileKey());
    }

    @Nullable private String shownFeed() { return privateTab ? SocialViewModel.MY_PRIVATE : gridFeed; }

    @Override public void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(PRIVATE_TAB, privateTab);
    }

    void showMoreSheet() {
        if (!isMine()) {
            SocialViewModel.ProfileState state = social.profile(profileKey()).getValue();
            Social.Profile shown = state == null ? null : state.profile();
            if (shown == null) return;
            String[] items = {getString(shown.isBlocked() ? R.string.user_unblock : R.string.user_block)};
            AppWindowBars.show(new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setItems(items, (dialog, which) -> setBlocked(shown, !shown.isBlocked())).create());
            return;
        }
        SheetAccountMoreBinding sheet = SheetAccountMoreBinding.inflate(getLayoutInflater());
        BottomSheetDialog dialog = new BottomSheetDialog(requireContext());
        dialog.setContentView(sheet.getRoot());
        sheet.sheetEditProfile.setOnClickListener(ignored -> {
            dialog.dismiss();
            ((MainFragment) requireParentFragment()).openProfileEdit();
        });
        sheet.sheetLiked.setOnClickListener(ignored -> {
            dialog.dismiss();
            ((MainFragment) requireParentFragment()).openPostList(SocialViewModel.LIKED, null);
        });
        sheet.sheetLogout.setOnClickListener(ignored -> {
            dialog.dismiss();
            ((MainFragment) requireParentFragment()).logout();
        });
        moreSheet = dialog;
        AppWindowBars.show(dialog);
    }

    @Override public void onDestroyView() {
        if (moreSheet != null) moreSheet.dismiss();
        moreSheet = null;
        gridFeed = null;
        gridPostCount = -1;
        binding.accountContent.setAdapter(null);
        binding = null;
        super.onDestroyView();
    }

    private void setBlocked(Social.Profile shown, boolean block) {
        Runnable change = () -> social.setBlocked(shown.userId(), block, done -> android.widget.Toast.makeText(requireContext().getApplicationContext(),
            done ? (block ? R.string.user_block_done : R.string.user_unblock_done) : R.string.user_block_failed, android.widget.Toast.LENGTH_SHORT).show());
        if (!block) { change.run(); return; }
        AppWindowBars.show(new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.user_block_title, shown.displayName())).setMessage(R.string.user_block_body)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.user_block, (dialog, which) -> change.run()).create());
    }

    private interface GridTap { void open(Social.Post post); }
    /** Follow or unfollow; on a blocked profile the same button lifts the block. */
    private interface FollowTap { void tap(Social.Profile shown); }

    private interface TabTap { void select(boolean privateTab); }

    private static final class ProfileAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final int HEADER = 0;
        static final int PHOTO = 1;
        private static final int EMPTY = 2;
        private final AuthApiClient api;
        private final GridTap tap;
        private final FollowTap follow;
        private final TabTap tabTap;
        @Nullable private Social.Profile profile;
        @Nullable private SocialViewModel.FeedState publicFeed;
        @Nullable private SocialViewModel.FeedState privateFeed;
        private boolean privateTab;

        ProfileAdapter(AuthApiClient api, GridTap tap, FollowTap follow, TabTap tabTap) { this.api = api; this.tap = tap; this.follow = follow; this.tabTap = tabTap; }

        void setProfile(@Nullable Social.Profile value) {
            profile = value;
            if (privateTab && value != null && !value.isMe()) select(false);
            else notifyItemChanged(0);
        }
        void setFeed(boolean isPrivate, SocialViewModel.FeedState feed) {
            if (isPrivate) privateFeed = feed; else publicFeed = feed;
            notifyDataSetChanged();
        }
        void select(boolean value) { privateTab = value; tabTap.select(value); notifyDataSetChanged(); }

        @Nullable private SocialViewModel.FeedState shown() { return privateTab ? privateFeed : publicFeed; }
        private List<Social.Post> posts() { SocialViewModel.FeedState feed = shown(); return feed == null ? List.of() : feed.posts(); }
        private boolean empty() { SocialViewModel.FeedState feed = shown(); return feed != null && feed.kind() == SocialViewModel.Kind.CONTENT && feed.posts().isEmpty(); }

        @Override public int getItemViewType(int position) { return position == 0 ? HEADER : empty() ? EMPTY : PHOTO; }
        @Override public int getItemCount() { return 1 + (empty() ? 1 : posts().size()); }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            View view = inflater.inflate(type == HEADER ? R.layout.item_profile_header : type == EMPTY ? R.layout.item_profile_empty : R.layout.item_profile_photo, parent, false);
            if (type == PHOTO) view.getLayoutParams().height = parent.getMeasuredWidth() / COLUMNS;
            return new RecyclerView.ViewHolder(view) { };
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            View view = holder.itemView;
            if (position == 0) {
                Social.Profile shown = profile;
                ((TextView) view.findViewById(R.id.profile_name)).setText(shown == null ? "" : shown.realName().isEmpty() ? shown.displayName() : shown.realName());
                TextView bio = view.findViewById(R.id.profile_bio);
                bio.setText(shown == null ? "" : shown.bio());
                bio.setVisibility(shown == null || shown.bio().isEmpty() ? View.GONE : View.VISIBLE);
                ((TextView) view.findViewById(R.id.profile_post_count)).setText(String.valueOf(shown == null ? 0 : shown.postCount()));
                ((TextView) view.findViewById(R.id.profile_follower_count)).setText(String.valueOf(shown == null ? 0 : shown.followerCount()));
                ((TextView) view.findViewById(R.id.profile_following_count)).setText(String.valueOf(shown == null ? 0 : shown.followingCount()));
                boolean other = shown != null && !shown.isMe();
                view.findViewById(R.id.profile_blocked_notice).setVisibility(other && shown.isBlocked() ? View.VISIBLE : View.GONE);
                TextView followButton = view.findViewById(R.id.profile_follow);
                followButton.setVisibility(other ? View.VISIBLE : View.GONE);
                if (other) {
                    followButton.setText(shown.isBlocked() ? R.string.user_unblock : shown.isFollowing() ? R.string.profile_unfollow : R.string.profile_follow);
                    followButton.setOnClickListener(ignored -> follow.tap(shown));
                }
                bindStat(view.findViewById(R.id.profile_stat_trips), R.drawable.ahome_trip_fill, R.string.home_stat_trips, shown == null ? 0 : shown.tripCount());
                bindStat(view.findViewById(R.id.profile_stat_cells), R.drawable.ahome_cell_fill, R.string.home_stat_cells, shown == null ? 0 : shown.cellCount());
                bindStat(view.findViewById(R.id.profile_stat_regions), R.drawable.ahome_pin_fill, R.string.home_stat_regions, shown == null ? 0 : shown.regionCount());
                String name = shown == null ? "" : shown.displayName();
                ((TextView) view.findViewById(R.id.profile_initial)).setText(name.isEmpty() ? null : name.substring(0, name.offsetByCodePoints(0, 1)));
                ImageView avatar = view.findViewById(R.id.profile_avatar);
                boolean photo = shown != null && shown.hasProfileImage();
                avatar.setVisibility(photo ? View.VISIBLE : View.GONE);
                if (photo) PostAdapter.bindAvatar(api, avatar, new Social.User(shown.userId(), shown.displayName(), true));
                view.findViewById(R.id.profile_tab_private).setVisibility(shown != null && shown.isMe() ? View.VISIBLE : View.GONE);
                view.findViewById(R.id.profile_tab_public_line).setVisibility(privateTab ? View.INVISIBLE : View.VISIBLE);
                view.findViewById(R.id.profile_tab_private_line).setVisibility(privateTab ? View.VISIBLE : View.INVISIBLE);
                view.findViewById(R.id.profile_tab_public_icon).setAlpha(privateTab ? INACTIVE_TAB : 1f);
                view.findViewById(R.id.profile_tab_private_icon).setAlpha(privateTab ? 1f : INACTIVE_TAB);
                view.findViewById(R.id.profile_tab_public).setOnClickListener(ignored -> { if (privateTab) select(false); });
                view.findViewById(R.id.profile_tab_private).setOnClickListener(ignored -> { if (!privateTab) select(true); });
                return;
            }
            if (getItemViewType(position) == EMPTY) return;
            Social.Post post = posts().get(position - 1);
            ImageView photo = (ImageView) view;
            photo.setTag(R.id.avatar_user, post.postId());
            photo.setImageDrawable(null);
            photo.setContentDescription(view.getContext().getString(R.string.post_image_description, post.author().displayName()));
            photo.setOnClickListener(ignored -> tap.open(post));
            if (!post.photos().isEmpty()) api.postPhoto(post.postId(), post.photos().get(0).index(), true, result -> {
                if (result.bitmap() != null && post.postId().equals(photo.getTag(R.id.avatar_user))) photo.setImageBitmap(result.bitmap());
            });
        }

        private static void bindStat(View stat, int icon, int label, long value) {
            ((ImageView) stat.findViewById(R.id.home_stat_icon)).setImageResource(icon);
            ((TextView) stat.findViewById(R.id.home_stat_label)).setText(label);
            ((TextView) stat.findViewById(R.id.home_stat_value)).setText(stat.getContext().getString(R.string.home_stat_count, (int) value));
        }
    }
}
