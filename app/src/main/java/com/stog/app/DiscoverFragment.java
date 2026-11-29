package com.stog.app;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.stog.app.databinding.FragmentDiscoverBinding;
import com.stog.app.databinding.ItemPostBinding;
import com.stog.app.social.SocialViewModel;

/** Discover feed: real posts newest first, followed by the bundled sample posts while there are few users. */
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
        binding.discoverFeed.setAdapter(new ConcatAdapter(posts, new SampleAdapter()));
        binding.discoverFeed.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView list, int dx, int dy) {
                if (dy > 0 && layout.findLastVisibleItemPosition() >= posts.getItemCount() - 2) social.loadFeed(SocialViewModel.FEED, true);
            }
        });
        binding.discoverCompose.setOnClickListener(ignored -> ((MainFragment) requireParentFragment()).openPostCompose());
        binding.discoverLiked.setOnClickListener(ignored -> ((MainFragment) requireParentFragment()).openPostList(SocialViewModel.LIKED, null));
        social.feed(SocialViewModel.FEED).observe(getViewLifecycleOwner(), feed -> posts.submit(feed.posts()));
        social.profile(SocialViewModel.ME).observe(getViewLifecycleOwner(), me -> posts.setMyUserId(me.profile() == null ? null : me.profile().userId()));
        social.loadFeed(SocialViewModel.FEED, false);
        social.reloadProfile(SocialViewModel.ME);
    }

    @Override public void onDestroyView() {
        actions.release();
        binding.discoverFeed.setAdapter(null);
        binding = null;
        super.onDestroyView();
    }

    private static final class SampleAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            ItemPostBinding view = ItemPostBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
            view.postMedia.getLayoutParams().height = parent.getMeasuredWidth();
            view.postLikeCount.setVisibility(View.GONE);
            view.postCommentCount.setVisibility(View.GONE);
            view.postDate.setVisibility(View.GONE);
            return new RecyclerView.ViewHolder(view.getRoot()) { };
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            int[] post = SamplePosts.ALL[position];
            ItemPostBinding view = ItemPostBinding.bind(holder.itemView);
            view.postImage.setImageResource(post[0]);
            String author = view.getRoot().getContext().getString(post[1]);
            view.postImage.setContentDescription(view.getRoot().getContext().getString(R.string.post_image_description, author));
            view.postAuthor.setText(author);
            view.postPlace.setText(post[2]);
            view.postCaption.setText(post[3]);
        }

        @Override public int getItemCount() { return SamplePosts.ALL.length; }
    }
}
