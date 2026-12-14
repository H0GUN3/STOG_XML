package com.stog.app;

import android.graphics.Bitmap;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.PagerSnapHelper;
import androidx.recyclerview.widget.RecyclerView;

import com.stog.app.auth.AuthApiClient;
import com.stog.app.databinding.ItemPostBinding;
import com.stog.app.social.Social;

import java.util.List;

/** Real discover posts: author, swipeable photos, like/comment/save actions, caption and date. */
public final class PostAdapter extends RecyclerView.Adapter<PostAdapter.Holder> {
    interface Actions {
        void like(Social.Post post);
        void comments(Social.Post post);
        void place(String placeId);
        void location(double latitude, double longitude);
        void profile(String userId);
        void more(Social.Post post);
    }

    private final AuthApiClient api;
    private final Actions actions;
    private List<Social.Post> posts = List.of();

    PostAdapter(AuthApiClient api, Actions actions) {
        this.api = api;
        this.actions = actions;
        setHasStableIds(true);
    }

    /** Payload for a post whose only change is its like/comment state: the row keeps its photos and avatar and only the counts rebind. */
    private static final Object COUNTS = new Object();

    /**
     * Diffs by post id. A like replaces the post record in the list, so a whole-list refresh rebound every visible row, which cleared
     * and reloaded each row's photos and avatar (the flicker of F-06); now only changed rows update, and a like or comment change only
     * its buttons.
     */
    void submit(List<Social.Post> next) {
        List<Social.Post> old = posts;
        posts = next;
        androidx.recyclerview.widget.DiffUtil.calculateDiff(new androidx.recyclerview.widget.DiffUtil.Callback() {
            @Override public int getOldListSize() { return old.size(); }
            @Override public int getNewListSize() { return next.size(); }
            @Override public boolean areItemsTheSame(int a, int b) { return old.get(a).postId().equals(next.get(b).postId()); }
            @Override public boolean areContentsTheSame(int a, int b) { return old.get(a).equals(next.get(b)); }
            @Nullable @Override public Object getChangePayload(int a, int b) {
                Social.Post before = old.get(a), after = next.get(b);
                boolean sameShown = before.author().equals(after.author()) && before.kind().equals(after.kind()) && before.caption().equals(after.caption())
                    && before.createdAt().equals(after.createdAt()) && java.util.Objects.equals(before.placeId(), after.placeId())
                    && java.util.Objects.equals(before.placeName(), after.placeName()) && before.photos().equals(after.photos()) && before.edited() == after.edited();
                return sameShown ? COUNTS : null;
            }
        }).dispatchUpdatesTo(this);
    }
    int positionOf(String postId) { for (int index = 0; index < posts.size(); index++) if (posts.get(index).postId().equals(postId)) return index; return -1; }

    @Override public long getItemId(int position) { return posts.get(position).postId().hashCode(); }
    @Override public int getItemCount() { return posts.size(); }

    @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        ItemPostBinding binding = ItemPostBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        binding.postMedia.getLayoutParams().height = parent.getMeasuredWidth();
        binding.postImage.setVisibility(View.GONE);
        binding.postPhotos.setVisibility(View.VISIBLE);
        binding.postPhotos.setLayoutManager(new LinearLayoutManager(parent.getContext(), LinearLayoutManager.HORIZONTAL, false));
        new PagerSnapHelper().attachToRecyclerView(binding.postPhotos);
        return new Holder(binding);
    }

    @Override public void onBindViewHolder(@NonNull Holder holder, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && payloads.stream().allMatch(payload -> payload == COUNTS)) bindCounts(holder.binding, posts.get(position));
        else onBindViewHolder(holder, position);
    }

    @Override public void onBindViewHolder(@NonNull Holder holder, int position) {
        Social.Post post = posts.get(position);
        ItemPostBinding view = holder.binding;
        view.postAuthor.setText(post.author().displayName());
        view.postPlace.setText(post.placeName() == null ? "" : post.placeName());
        view.postPlace.setVisibility(post.placeName() == null ? View.GONE : View.VISIBLE);
        bindAvatar(api, view.postAvatar, post.author());
        view.postHeader.setOnClickListener(ignored -> actions.profile(post.author().userId()));
        view.postMore.setOnClickListener(ignored -> actions.more(post));
        PhotoAdapter photos = new PhotoAdapter(api, post);
        view.postPhotos.setAdapter(photos);
        view.postPhotoOverlay.setVisibility(View.GONE);
        view.postLocation.setVisibility(View.GONE);
        view.postLocation.setContentDescription(view.getRoot().getContext().getString(post.placeId() != null ? R.string.post_open_place : R.string.post_open_location));
        int[] shown = {0};
        Runnable showLocation = () -> view.postLocation.setVisibility(view.postPhotoOverlay.getVisibility() == View.VISIBLE
            && (post.placeId() != null || located(post, shown[0])) ? View.VISIBLE : View.GONE);
        photos.onTap = () -> {
            view.postPhotoOverlay.setVisibility(view.postPhotoOverlay.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            showLocation.run();
        };
        view.postPhotoOverlay.setOnClickListener(ignored -> photos.onTap.run());
        view.postLocation.setOnClickListener(ignored -> {
            if (post.placeId() != null) { actions.place(post.placeId()); return; }
            if (!located(post, shown[0])) return;
            Social.Photo photo = post.photos().get(shown[0]);
            actions.location(photo.latitude(), photo.longitude());
        });
        updateIndex(view, 0, post.photos().size());
        view.postPhotos.clearOnScrollListeners();
        view.postPhotos.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrollStateChanged(@NonNull RecyclerView list, int state) {
                if (state != RecyclerView.SCROLL_STATE_IDLE || !(list.getLayoutManager() instanceof LinearLayoutManager manager)) return;
                int index = manager.findFirstCompletelyVisibleItemPosition();
                if (index >= 0) shown[0] = index;
                updateIndex(view, index, post.photos().size());
                showLocation.run();
            }
        });
        bindCounts(view, post);
        view.postSave.setVisibility(post.placeId() == null ? View.INVISIBLE : View.VISIBLE);
        view.postSave.setOnClickListener(ignored -> actions.place(post.placeId()));
        android.text.SpannableStringBuilder caption = new android.text.SpannableStringBuilder(post.author().displayName());
        caption.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, caption.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        view.postCaption.setText(caption.append(' ').append(post.caption()));
        view.postCaption.setVisibility(post.caption().isEmpty() ? View.GONE : View.VISIBLE);
        view.postDate.setText(Social.localDate(view.getRoot().getContext(), post.createdAt()));
    }

    /** The like and comment buttons; their listeners take the current post so the next tap toggles from the shown state. */
    private void bindCounts(ItemPostBinding view, Social.Post post) {
        view.postLike.setImageResource(post.likedByMe() ? R.drawable.ic_favorite_24 : R.drawable.ic_favorite_border_24);
        view.postLike.setContentDescription(view.getRoot().getContext().getString(post.likedByMe() ? R.string.post_unlike : R.string.post_like));
        view.postLike.setOnClickListener(ignored -> actions.like(post));
        view.postLikeCount.setText(String.valueOf(post.likeCount()));
        view.postComment.setOnClickListener(ignored -> actions.comments(post));
        view.postCommentCount.setText(String.valueOf(post.commentCount()));
    }

    private static boolean located(Social.Post post, int index) {
        if (index < 0 || index >= post.photos().size()) return false;
        Social.Photo photo = post.photos().get(index);
        return photo.latitude() != null && photo.longitude() != null;
    }

    private static void updateIndex(ItemPostBinding view, int index, int count) {
        view.postPhotoIndex.setVisibility(count > 1 ? View.VISIBLE : View.GONE);
        if (count > 1) view.postPhotoIndex.setText(view.getRoot().getContext().getString(R.string.post_photo_index, Math.max(0, index) + 1, count));
    }

    /**
     * Shows a user's profile thumbnail in a round avatar view; without one (or until it loads) the STOG hexagon with the first letter of
     * the name, the same badge everywhere a person appears. A recycled view ignores late results.
     */
    public static void bindAvatar(AuthApiClient api, ImageView avatar, Social.User user) {
        avatar.setTag(R.id.avatar_user, user.userId());
        avatar.setPadding(0, 0, 0, 0);
        avatar.setClipToOutline(false);
        avatar.setBackgroundResource(R.drawable.profile_badge);
        avatar.setScaleType(ImageView.ScaleType.FIT_XY);
        avatar.setImageDrawable(new InitialDrawable(initial(user.displayName()),
            com.google.android.material.color.MaterialColors.getColor(avatar, com.google.android.material.R.attr.colorSurface)));
        if (!user.hasProfileImage()) return;
        api.profileImage(user.userId(), true, result -> {
            Bitmap bitmap = result.bitmap();
            if (bitmap == null || !user.userId().equals(avatar.getTag(R.id.avatar_user))) return;
            avatar.setBackgroundResource(R.drawable.bg_avatar);
            avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
            avatar.setClipToOutline(true);
            avatar.setImageBitmap(bitmap);
        });
    }

    private static String initial(@Nullable String name) {
        String trimmed = name == null ? "" : name.strip();
        return trimmed.isEmpty() ? "" : trimmed.substring(0, trimmed.offsetByCodePoints(0, 1));
    }

    /** The letter drawn over the hexagon background, sized to the view so small rows and the large profile badge match. */
    private static final class InitialDrawable extends android.graphics.drawable.Drawable {
        private final String letter;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        InitialDrawable(String letter, int color) {
            this.letter = letter;
            paint.setColor(color);
            paint.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            paint.setTextAlign(android.graphics.Paint.Align.CENTER);
        }
        @Override public void draw(@NonNull android.graphics.Canvas canvas) {
            android.graphics.Rect box = getBounds();
            paint.setTextSize(box.height() * 0.42f);
            android.graphics.Paint.FontMetrics metrics = paint.getFontMetrics();
            // The badge's dark hexagon is centred 1.5/80 above the view centre (its colored edge peeks out below), so the letter follows it.
            float centreY = box.exactCenterY() - box.height() * 0.01875f;
            canvas.drawText(letter, box.exactCenterX(), centreY - (metrics.ascent + metrics.descent) / 2f, paint);
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(@Nullable android.graphics.ColorFilter filter) { paint.setColorFilter(filter); }
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ItemPostBinding binding;
        Holder(ItemPostBinding binding) { super(binding.getRoot()); this.binding = binding; }
    }

    private static final class PhotoAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final AuthApiClient api;
        private final Social.Post post;
        Runnable onTap = () -> { };

        PhotoAdapter(AuthApiClient api, Social.Post post) { this.api = api; this.post = post; }

        @Override public int getItemCount() { return post.photos().size(); }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            ImageView image = (ImageView) LayoutInflater.from(parent.getContext()).inflate(R.layout.item_post_photo, parent, false);
            // Full width from the list's own measure: a holder created before the feed was measured again (after returning from another
            // app) must not keep a stale or zero width, which squeezed every photo into one page and left the last one showing.
            image.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return new RecyclerView.ViewHolder(image) { };
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ImageView image = (ImageView) holder.itemView;
            Social.Photo photo = post.photos().get(position);
            String key = post.postId() + "/" + photo.index();
            image.setTag(R.id.avatar_user, key);
            image.setImageDrawable(null);
            image.setContentDescription(image.getContext().getString(R.string.post_image_description, post.author().displayName()));
            image.setOnClickListener(ignored -> onTap.run());
            api.postPhoto(post.postId(), photo.index(), false, result -> {
                if (result.bitmap() != null && key.equals(image.getTag(R.id.avatar_user))) image.setImageBitmap(result.bitmap());
            });
        }
    }
}
