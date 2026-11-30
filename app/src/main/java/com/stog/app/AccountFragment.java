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
    private static final String USER = "user";
    private FragmentAccountBinding binding;
    private SocialViewModel social;
    @Nullable private BottomSheetDialog moreSheet;
    @Nullable private String gridFeed;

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
        GridLayoutManager layout = new GridLayoutManager(requireContext(), COLUMNS);
        layout.setSpanSizeLookup(new GridLayoutManager.SpanSizeLookup() {
            @Override public int getSpanSize(int position) { return position == 0 ? COLUMNS : 1; }
        });
        binding.accountContent.setLayoutManager(layout);
        ProfileAdapter adapter = new ProfileAdapter(social.api(), post -> {
            if (gridFeed != null) ((MainFragment) requireParentFragment()).openPostList(gridFeed, post.postId());
        });
        binding.accountContent.setAdapter(adapter);
        binding.accountContent.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView list, int dx, int dy) {
                if (dy > 0 && gridFeed != null && layout.findLastVisibleItemPosition() >= adapter.getItemCount() - COLUMNS) social.loadFeed(gridFeed, true);
            }
        });
        social.profile(profileKey()).observe(getViewLifecycleOwner(), profileState -> {
            adapter.setProfile(profileState.profile());
            if (profileState.profile() != null && gridFeed == null) {
                gridFeed = SocialViewModel.userFeed(profileState.profile().userId());
                social.feed(gridFeed).observe(getViewLifecycleOwner(), feed -> adapter.setPosts(feed.posts()));
                social.loadFeed(gridFeed, false);
            }
        });
        social.reloadProfile(profileKey());
    }

    void showMoreSheet() {
        SheetAccountMoreBinding sheet = SheetAccountMoreBinding.inflate(getLayoutInflater());
        BottomSheetDialog dialog = new BottomSheetDialog(requireContext());
        dialog.setContentView(sheet.getRoot());
        sheet.sheetEditProfile.setOnClickListener(ignored -> {
            dialog.dismiss();
            ((MainFragment) requireParentFragment()).openProfileEdit();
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
        binding.accountContent.setAdapter(null);
        binding = null;
        super.onDestroyView();
    }

    private interface GridTap { void open(Social.Post post); }

    private static final class ProfileAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final int HEADER = 0;
        private static final int PHOTO = 1;
        private final AuthApiClient api;
        private final GridTap tap;
        @Nullable private Social.Profile profile;
        private List<Social.Post> posts = List.of();

        ProfileAdapter(AuthApiClient api, GridTap tap) { this.api = api; this.tap = tap; }

        void setProfile(@Nullable Social.Profile value) { profile = value; notifyItemChanged(0); }
        void setPosts(List<Social.Post> value) { posts = value; notifyDataSetChanged(); }

        @Override public int getItemViewType(int position) { return position == 0 ? HEADER : PHOTO; }
        @Override public int getItemCount() { return posts.size() + 1; }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            LayoutInflater inflater = LayoutInflater.from(parent.getContext());
            View view = inflater.inflate(type == HEADER ? R.layout.item_profile_header : R.layout.item_profile_photo, parent, false);
            if (type == PHOTO) view.getLayoutParams().height = parent.getMeasuredWidth() / COLUMNS;
            return new RecyclerView.ViewHolder(view) { };
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            View view = holder.itemView;
            if (position == 0) {
                Social.Profile shown = profile;
                ((TextView) view.findViewById(R.id.profile_name)).setText(shown == null ? "" : shown.displayName());
                TextView bio = view.findViewById(R.id.profile_bio);
                bio.setText(shown == null ? "" : shown.bio());
                bio.setVisibility(shown == null || shown.bio().isEmpty() ? View.GONE : View.VISIBLE);
                ((TextView) view.findViewById(R.id.profile_post_count)).setText(String.valueOf(shown == null ? 0 : shown.postCount()));
                ((TextView) view.findViewById(R.id.profile_like_count)).setText(String.valueOf(shown == null ? 0 : shown.likeCount()));
                bindStat(view.findViewById(R.id.profile_stat_trips), R.drawable.ahome_trip_fill, R.string.home_stat_trips, shown == null ? 0 : shown.tripCount());
                bindStat(view.findViewById(R.id.profile_stat_cells), R.drawable.ahome_cell_fill, R.string.home_stat_cells, shown == null ? 0 : shown.cellCount());
                bindStat(view.findViewById(R.id.profile_stat_regions), R.drawable.ahome_pin_fill, R.string.home_stat_regions, shown == null ? 0 : shown.regionCount());
                String name = shown == null ? "" : shown.displayName();
                ((TextView) view.findViewById(R.id.profile_initial)).setText(name.isEmpty() ? null : name.substring(0, name.offsetByCodePoints(0, 1)));
                ImageView avatar = view.findViewById(R.id.profile_avatar);
                boolean photo = shown != null && shown.hasProfileImage();
                avatar.setVisibility(photo ? View.VISIBLE : View.GONE);
                if (photo) PostAdapter.bindAvatar(api, avatar, new Social.User(shown.userId(), shown.displayName(), true));
                return;
            }
            Social.Post post = posts.get(position - 1);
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
