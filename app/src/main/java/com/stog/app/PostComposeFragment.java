package com.stog.app;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.util.Size;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.PagerSnapHelper;
import androidx.recyclerview.widget.RecyclerView;

import com.stog.app.databinding.FragmentPostComposeBinding;
import com.stog.app.databinding.ItemDraftImageBinding;
import com.stog.app.databinding.ItemGalleryPhotoBinding;
import com.stog.app.social.SocialViewModel;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * General post: pick up to ten device pictures from an in-app gallery, then "다음" to write the caption and share.
 * Opened for a trip, it is a one-page trip post from my public records of that trip.
 */
public final class PostComposeFragment extends Fragment {
    private static final String ARG_TRIP_ID = "trip_id";
    private static final String STATE_WRITING = "writing";
    private static final String STATE_FOCUS = "focus";
    private static final int GALLERY_COLUMNS = 4;
    private static final int THUMB_CACHE = 160;
    private static final int PAGE_CACHE = 3;
    private FragmentPostComposeBinding binding;
    private SocialViewModel social;
    private boolean writing;
    @Nullable private Uri focus;
    private final ExecutorService thumbs = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<Uri, Bitmap> thumbCache = new LruCache<>(THUMB_CACHE);
    private final LruCache<java.io.File, Bitmap> pageCache = new LruCache<>(PAGE_CACHE);
    private final ActivityResultLauncher<PickVisualMediaRequest> picker = registerForActivityResult(
        new ActivityResultContracts.PickMultipleVisualMedia(SocialViewModel.MAX_POST_IMAGES), this::picked);
    private final ActivityResultLauncher<String[]> mediaAccess = registerForActivityResult(
        new ActivityResultContracts.RequestMultiplePermissions(), this::accessAnswered);
    private final OnBackPressedCallback backToGallery = new OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() { showWriting(false); }
    };

    public static PostComposeFragment forTrip(String tripId) {
        Bundle arguments = new Bundle();
        arguments.putString(ARG_TRIP_ID, tripId);
        PostComposeFragment fragment = new PostComposeFragment();
        fragment.setArguments(arguments);
        return fragment;
    }

    boolean forTrip() { return tripId() != null; }

    @Nullable private String tripId() { return getArguments() == null ? null : getArguments().getString(ARG_TRIP_ID); }

    boolean stepBack() {
        if (!writing || forTrip()) return false;
        showWriting(false);
        return true;
    }

    @Override public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle state) {
        binding = FragmentPostComposeBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        super.onViewCreated(view, state);
        social = new ViewModelProvider(requireActivity()).get(SocialViewModel.class);
        if (state == null) social.startPost();
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), backToGallery);
        binding.composeImages.setLayoutManager(new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false));
        String tripId = tripId();
        if (tripId != null) bindTrip(tripId, state == null);
        else {
            writing = state != null && state.getBoolean(STATE_WRITING);
            String focused = state == null ? null : state.getString(STATE_FOCUS);
            focus = focused == null ? null : Uri.parse(focused);
            bindGallery();
        }
        social.postSave().observe(getViewLifecycleOwner(), save -> {
            render();
            if (save == SocialViewModel.SaveKind.SAVED) { social.startPost(); getParentFragmentManager().popBackStack(); }
        });
    }

    @Override public void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(STATE_WRITING, writing);
        if (focus != null) state.putString(STATE_FOCUS, focus.toString());
    }

    private void bindGallery() {
        binding.composeHero.getLayoutParams().height = getResources().getDisplayMetrics().widthPixels;
        GalleryAdapter gallery = new GalleryAdapter();
        binding.composeGallery.setLayoutManager(new GridLayoutManager(requireContext(), GALLERY_COLUMNS));
        binding.composeGallery.setAdapter(gallery);
        DraftAdapter drafts = new DraftAdapter();
        binding.composeImages.setPadding(0, 0, 0, 0);
        binding.composeImages.setAdapter(drafts);
        new PagerSnapHelper().attachToRecyclerView(binding.composeImages);
        binding.composeImages.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView list, int dx, int dy) { showPageIndex(); }
        });
        binding.composePick.setOnClickListener(ignored -> picker.launch(new PickVisualMediaRequest.Builder()
            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build()));
        binding.composeAllowMore.setOnClickListener(ignored -> mediaAccess.launch(mediaPermissions()));
        binding.composeNext.setOnClickListener(ignored -> showWriting(true));
        binding.composeSubmit.setOnClickListener(ignored -> social.submitPost(String.valueOf(binding.composeCaption.getText()), binding.composePrivate.isChecked()));
        social.gallery().observe(getViewLifecycleOwner(), state -> { gallery.submit(state.images()); renderGallery(); });
        social.draft().observe(getViewLifecycleOwner(), images -> { drafts.submit(images); gallery.refresh(); render(); });
        showWriting(writing);
        if (hasMediaAccess()) { if (social.gallery().getValue().kind() != SocialViewModel.Kind.CONTENT) social.loadGallery(); }
        else mediaAccess.launch(mediaPermissions());
    }

    private void bindTrip(String tripId, boolean fresh) {
        binding.composePickPage.setVisibility(View.GONE);
        binding.composeWritePage.setVisibility(View.VISIBLE);
        RecordAdapter records = new RecordAdapter();
        binding.composeImages.setAdapter(records);
        binding.composeRetry.setOnClickListener(ignored -> social.loadTripRecords(tripId));
        binding.composeSubmit.setOnClickListener(ignored -> social.submitTripPost(String.valueOf(binding.composeCaption.getText()), binding.composePrivate.isChecked()));
        SocialViewModel.TripRecordsState loaded = social.tripRecords().getValue();
        if (fresh || loaded == null || !tripId.equals(loaded.tripId())) social.loadTripRecords(tripId);
        social.tripRecords().observe(getViewLifecycleOwner(), state -> {
            records.submit(state == null ? List.of() : state.recordIds(), social.pickedRecords().getValue());
            render();
        });
        social.pickedRecords().observe(getViewLifecycleOwner(), picked -> {
            SocialViewModel.TripRecordsState state = social.tripRecords().getValue();
            records.submit(state == null ? List.of() : state.recordIds(), picked);
            render();
        });
    }

    private void showWriting(boolean value) {
        writing = value && !social.draft().getValue().isEmpty();
        backToGallery.setEnabled(writing);
        binding.composePickPage.setVisibility(writing ? View.GONE : View.VISIBLE);
        binding.composeWritePage.setVisibility(writing ? View.VISIBLE : View.GONE);
    }

    private static String[] mediaPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            return new String[] {Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED};
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return new String[] {Manifest.permission.READ_MEDIA_IMAGES};
        return new String[] {Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    private boolean granted(String permission) {
        return ContextCompat.checkSelfPermission(requireContext(), permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasMediaAccess() {
        for (String permission : mediaPermissions()) if (granted(permission)) return true;
        return false;
    }

    /** Android 14 can grant only the pictures the user chose; they can widen that choice later. */
    private boolean partialAccess() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            && !granted(Manifest.permission.READ_MEDIA_IMAGES) && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED);
    }

    private void accessAnswered(Map<String, Boolean> answers) {
        if (binding == null) return;
        if (hasMediaAccess()) social.loadGallery(); else renderGallery();
    }

    private void picked(List<Uri> images) { if (!images.isEmpty()) social.addDraftImages(images); }

    private void renderGallery() {
        if (binding == null) return;
        SocialViewModel.GalleryState state = social.gallery().getValue();
        boolean access = hasMediaAccess();
        boolean empty = access && state.kind() == SocialViewModel.Kind.CONTENT && state.images().isEmpty();
        boolean blocked = !access || state.kind() == SocialViewModel.Kind.ERROR || empty;
        binding.composeGallery.setVisibility(blocked ? View.GONE : View.VISIBLE);
        binding.composeGalleryBlocked.setVisibility(blocked ? View.VISIBLE : View.GONE);
        binding.composeGalleryMessage.setText(empty ? R.string.post_gallery_empty : R.string.post_gallery_denied);
        binding.composeAllowMore.setVisibility(partialAccess() ? View.VISIBLE : View.GONE);
    }

    private void render() {
        if (binding == null) return;
        SocialViewModel.SaveKind save = social.postSave().getValue();
        boolean saving = save == SocialViewModel.SaveKind.SAVING;
        binding.composeProgress.setVisibility(saving ? View.VISIBLE : View.GONE);
        if (forTrip()) { renderTrip(save, saving); return; }
        List<SocialViewModel.DraftImage> images = social.draft().getValue();
        int count = images.size();
        if (count == 0 && writing) showWriting(false);
        binding.composeNext.setEnabled(count > 0);
        binding.composeCount.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
        binding.composeCount.setText(getString(R.string.post_image_badge, count, SocialViewModel.MAX_POST_IMAGES));
        showHero(images);
        showPageIndex();
        binding.composeSubmit.setEnabled(!saving && count > 0);
        status(save == SocialViewModel.SaveKind.FAILED ? getString(R.string.post_submit_failed) : null);
    }

    private void showHero(List<SocialViewModel.DraftImage> images) {
        SocialViewModel.DraftImage shown = null;
        for (SocialViewModel.DraftImage image : images) if (image.source() != null && image.source().equals(focus)) shown = image;
        if (shown == null && !images.isEmpty()) shown = images.get(images.size() - 1);
        binding.composeHeroHint.setVisibility(shown == null ? View.VISIBLE : View.GONE);
        if (shown == null) binding.composeHeroImage.setImageDrawable(null); else binding.composeHeroImage.setImageBitmap(shown.preview());
    }

    private void showPageIndex() {
        if (binding == null) return;
        int count = social.draft().getValue().size();
        LinearLayoutManager layout = (LinearLayoutManager) binding.composeImages.getLayoutManager();
        int page = layout == null ? 0 : Math.max(0, layout.findFirstCompletelyVisibleItemPosition());
        binding.composePageIndex.setVisibility(count > 1 ? View.VISIBLE : View.GONE);
        binding.composePageIndex.setText(getString(R.string.post_image_badge, Math.min(page + 1, count), count));
    }

    private void renderTrip(SocialViewModel.SaveKind save, boolean saving) {
        SocialViewModel.TripRecordsState state = social.tripRecords().getValue();
        SocialViewModel.Kind kind = state == null ? SocialViewModel.Kind.LOADING : state.kind();
        int picked = social.pickedRecords().getValue().size();
        boolean failed = kind == SocialViewModel.Kind.ERROR || kind == SocialViewModel.Kind.AUTH_ENDED;
        binding.composeRetry.setVisibility(kind == SocialViewModel.Kind.ERROR ? View.VISIBLE : View.GONE);
        binding.composeImages.setVisibility(kind == SocialViewModel.Kind.CONTENT && !state.recordIds().isEmpty() ? View.VISIBLE : View.GONE);
        binding.composeSubmit.setEnabled(!saving && picked > 0);
        String text;
        if (save == SocialViewModel.SaveKind.FAILED) text = getString(R.string.post_submit_failed);
        else if (kind == SocialViewModel.Kind.LOADING) text = getString(R.string.post_trip_records_loading);
        else if (failed) text = getString(R.string.post_trip_records_error);
        else if (state.recordIds().isEmpty()) text = getString(R.string.post_trip_records_empty);
        else text = getString(R.string.post_trip_picked, picked, SocialViewModel.MAX_POST_IMAGES);
        if (kind == SocialViewModel.Kind.CONTENT && state.privateCount() > 0) text += "\n" + getString(R.string.post_trip_private_note, state.privateCount());
        status(text);
    }

    private void status(@Nullable String text) {
        binding.composeStatus.setText(text);
        binding.composeStatus.setVisibility(text == null ? View.GONE : View.VISIBLE);
    }

    private void loadThumb(ImageView view, Uri image) {
        view.setTag(image);
        Bitmap cached = thumbCache.get(image);
        view.setImageBitmap(cached);
        if (cached != null) return;
        ContentResolver resolver = requireContext().getApplicationContext().getContentResolver();
        int size = getResources().getDimensionPixelSize(R.dimen.gallery_thumb);
        thumbs.execute(() -> {
            Bitmap bitmap = null;
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) bitmap = resolver.loadThumbnail(image, new Size(size, size), null);
                else bitmap = MediaStore.Images.Thumbnails.getThumbnail(resolver, ContentUris.parseId(image), MediaStore.Images.Thumbnails.MINI_KIND, null);
            } catch (IOException | SecurityException unreadable) { /* The cell stays empty; the picture can still be selected. */ }
            Bitmap loaded = bitmap;
            main.post(() -> {
                if (loaded == null) return;
                thumbCache.put(image, loaded);
                if (image.equals(view.getTag())) view.setImageBitmap(loaded);
            });
        });
    }

    /** The full-width page shows the small preview first, then the upload file decoded at screen width; only a few stay cached. */
    private void loadPage(ImageView view, java.io.File file, int width) {
        thumbs.execute(() -> {
            android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(file.getPath(), bounds);
            android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
            options.inSampleSize = 1;
            while (bounds.outWidth / (options.inSampleSize * 2) >= width) options.inSampleSize *= 2;
            Bitmap decoded = android.graphics.BitmapFactory.decodeFile(file.getPath(), options);
            main.post(() -> {
                if (decoded == null) return;
                pageCache.put(file, decoded);
                if (file.equals(view.getTag())) view.setImageBitmap(decoded);
            });
        });
    }

    @Override public void onDestroyView() {
        pageCache.evictAll();
        binding.composeImages.setAdapter(null);
        binding.composeGallery.setAdapter(null);
        binding = null;
        super.onDestroyView();
    }

    @Override public void onDestroy() { thumbs.shutdownNow(); super.onDestroy(); }

    private final class GalleryAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private List<Uri> images = List.of();

        GalleryAdapter() { setHasStableIds(true); }

        void submit(List<Uri> next) { images = next; notifyDataSetChanged(); }
        void refresh() { notifyItemRangeChanged(0, images.size()); }

        @Override public long getItemId(int position) { return ContentUris.parseId(images.get(position)); }
        @Override public int getItemCount() { return images.size(); }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            ItemGalleryPhotoBinding view = ItemGalleryPhotoBinding.inflate(getLayoutInflater(), parent, false);
            view.getRoot().getLayoutParams().height = parent.getMeasuredWidth() / GALLERY_COLUMNS;
            return new RecyclerView.ViewHolder(view.getRoot()) { };
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ItemGalleryPhotoBinding view = ItemGalleryPhotoBinding.bind(holder.itemView);
            Uri image = images.get(position);
            loadThumb(view.galleryImage, image);
            int order = -1;
            List<SocialViewModel.DraftImage> drafts = social.draft().getValue();
            for (int index = 0; index < drafts.size(); index++) if (image.equals(drafts.get(index).source())) order = index;
            boolean selected = order >= 0;
            view.galleryOrder.setText(selected ? String.valueOf(order + 1) : null);
            view.galleryOrder.setBackgroundResource(selected ? R.drawable.gallery_order_on : R.drawable.gallery_order_off);
            view.galleryDim.setVisibility(selected ? View.VISIBLE : View.GONE);
            holder.itemView.setContentDescription(selected ? getString(R.string.post_gallery_selected, order + 1) : getString(R.string.post_gallery_photo));
            holder.itemView.setOnClickListener(ignored -> {
                focus = image;
                social.toggleGalleryImage(image);
            });
        }
    }

    private final class DraftAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private List<SocialViewModel.DraftImage> images = List.of();

        void submit(List<SocialViewModel.DraftImage> next) { images = next; notifyDataSetChanged(); }

        @Override public int getItemCount() { return images.size(); }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            View page = ItemDraftImageBinding.inflate(getLayoutInflater(), parent, false).getRoot();
            ViewGroup.MarginLayoutParams size = (ViewGroup.MarginLayoutParams) page.getLayoutParams();
            size.width = parent.getMeasuredWidth();
            size.height = parent.getMeasuredWidth();
            size.setMarginEnd(0);
            return new RecyclerView.ViewHolder(page) { };
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ItemDraftImageBinding view = ItemDraftImageBinding.bind(holder.itemView);
            SocialViewModel.DraftImage image = images.get(position);
            view.draftImage.setTag(image.file());
            Bitmap sharp = pageCache.get(image.file());
            view.draftImage.setImageBitmap(sharp != null ? sharp : image.preview());
            if (sharp == null) loadPage(view.draftImage, image.file(), holder.itemView.getLayoutParams().width);
            view.draftRemove.setOnClickListener(ignored -> social.removeDraftImage(holder.getBindingAdapterPosition()));
        }
    }

    private final class RecordAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private static final float UNPICKED_ALPHA = 0.4f;
        private List<String> recordIds = List.of();
        private List<String> picked = List.of();

        RecordAdapter() { setHasStableIds(true); }

        void submit(List<String> nextRecords, List<String> nextPicked) { recordIds = nextRecords; picked = nextPicked; notifyDataSetChanged(); }

        @Override public long getItemId(int position) { return recordIds.get(position).hashCode(); }
        @Override public int getItemCount() { return recordIds.size(); }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            ItemDraftImageBinding view = ItemDraftImageBinding.inflate(getLayoutInflater(), parent, false);
            view.draftRemove.setVisibility(View.GONE);
            return new RecyclerView.ViewHolder(view.getRoot()) { };
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ItemDraftImageBinding view = ItemDraftImageBinding.bind(holder.itemView);
            String recordId = recordIds.get(position);
            int order = picked.indexOf(recordId);
            view.draftImage.setAlpha(order >= 0 ? 1f : UNPICKED_ALPHA);
            holder.itemView.setSelected(order >= 0);
            holder.itemView.setContentDescription(order >= 0 ? getString(R.string.post_trip_record_picked, order + 1) : getString(R.string.post_trip_record_unpicked));
            holder.itemView.setOnClickListener(ignored -> social.toggleRecord(recordId));
            if (!recordId.equals(view.draftImage.getTag())) {
                view.draftImage.setTag(recordId);
                view.draftImage.setImageDrawable(null);
                social.api().recordImage(recordId, true, result -> {
                    if (result.bitmap() != null && recordId.equals(view.draftImage.getTag())) view.draftImage.setImageBitmap(result.bitmap());
                });
            }
        }
    }
}
