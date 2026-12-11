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

import com.stog.app.databinding.FragmentDiscoverBinding;
import com.stog.app.social.SocialViewModel;

/** Discover feed: public posts newest first. */
public final class DiscoverFragment extends Fragment {
    private FragmentDiscoverBinding binding;
    private SocialViewModel social;
    private PostActions actions;

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentDiscoverBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        social = new ViewModelProvider(requireActivity()).get(SocialViewModel.class);
        actions = new PostActions(this, social);
        PostAdapter posts = new PostAdapter(social.api(), actions);
        LinearLayoutManager layout = new LinearLayoutManager(requireContext());
        binding.discoverFeed.setLayoutManager(layout);
        binding.discoverFeed.setAdapter(posts);
        binding.discoverFeed.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView list, int dx, int dy) {
                if (dy > 0 && layout.findLastVisibleItemPosition() >= posts.getItemCount() - 2) social.loadFeed(SocialViewModel.FEED, true);
            }
        });
        binding.discoverCompose.setOnClickListener(ignored -> ((MainFragment) requireParentFragment()).openPostCompose());
        social.feed(SocialViewModel.FEED).observe(getViewLifecycleOwner(), feed -> {
            posts.submit(feed.posts());
            boolean empty = feed.posts().isEmpty();
            if (empty && feed.kind() == SocialViewModel.Kind.CONTENT) EmptyState.show(binding.discoverEmpty, R.drawable.ic_camera_24,
                    R.string.discover_empty, R.string.discover_empty_body, R.string.post_compose_title,
                    ignored -> ((MainFragment) requireParentFragment()).openPostCompose());
            else if (empty && feed.kind() == SocialViewModel.Kind.ERROR) EmptyState.show(binding.discoverEmpty, R.drawable.ic_camera_24,
                    R.string.posts_error, R.string.discover_error_body, R.string.trips_retry,
                    ignored -> social.loadFeed(SocialViewModel.FEED, false));
            else EmptyState.hide(binding.discoverEmpty);
        });
        social.loadFeed(SocialViewModel.FEED, false);
        social.reloadProfile(SocialViewModel.ME);
    }

    @Override public void onDestroyView() {
        actions.release();
        binding.discoverFeed.setAdapter(null);
        binding = null;
        super.onDestroyView();
    }
}
