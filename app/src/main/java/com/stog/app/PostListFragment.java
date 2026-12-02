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

import com.stog.app.databinding.FragmentPostListBinding;
import com.stog.app.social.SocialViewModel;

/** One feed of posts (liked posts or one user's posts), optionally scrolled to the post that was tapped in a grid. */
public final class PostListFragment extends Fragment {
    private static final String FEED = "feed", START = "start";

    private FragmentPostListBinding binding;
    private PostActions actions;
    private boolean scrolled;

    static PostListFragment create(String feed, @Nullable String startPostId) {
        PostListFragment fragment = new PostListFragment();
        Bundle arguments = new Bundle();
        arguments.putString(FEED, feed);
        arguments.putString(START, startPostId);
        fragment.setArguments(arguments);
        return fragment;
    }

    String feedKey() { return requireArguments().getString(FEED); }

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentPostListBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        scrolled = state != null;
        SocialViewModel social = new ViewModelProvider(requireActivity()).get(SocialViewModel.class);
        actions = new PostActions(this, social);
        PostAdapter posts = new PostAdapter(social.api(), actions);
        LinearLayoutManager layout = new LinearLayoutManager(requireContext());
        binding.postList.setLayoutManager(layout);
        binding.postList.setAdapter(posts);
        String key = feedKey();
        binding.postList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView list, int dx, int dy) {
                if (dy > 0 && layout.findLastVisibleItemPosition() >= posts.getItemCount() - 2) social.loadFeed(key, true);
            }
        });
        social.feed(key).observe(getViewLifecycleOwner(), feed -> {
            posts.submit(feed.posts());
            boolean empty = feed.posts().isEmpty();
            boolean none = empty && feed.kind() == SocialViewModel.Kind.CONTENT;
            binding.postListStatus.setVisibility(empty && !none ? View.VISIBLE : View.GONE);
            boolean liked = SocialViewModel.LIKED.equals(key);
            if (none) EmptyState.show(binding.postListEmpty, liked ? R.drawable.ic_favorite_border_24 : R.drawable.ic_camera_24,
                    liked ? R.string.liked_posts_empty : R.string.posts_empty, liked ? R.string.liked_posts_empty_body : R.string.posts_empty_body);
            else EmptyState.hide(binding.postListEmpty);
            binding.postListStatus.setText(switch (feed.kind()) {
                case LOADING -> getString(R.string.posts_loading);
                case ERROR, AUTH_ENDED -> getString(R.string.posts_error);
                case CONTENT -> getString(SocialViewModel.LIKED.equals(key) ? R.string.liked_posts_empty : R.string.posts_empty);
            });
            String start = requireArguments().getString(START);
            int position = start == null ? -1 : posts.positionOf(start);
            if (!scrolled && position >= 0) { scrolled = true; layout.scrollToPositionWithOffset(position, 0); }
        });
        social.loadFeed(key, false);
    }

    @Override public void onDestroyView() {
        actions.release();
        binding.postList.setAdapter(null);
        binding = null;
        super.onDestroyView();
    }
}
