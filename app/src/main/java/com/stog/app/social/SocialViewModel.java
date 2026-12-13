package com.stog.app.social;

import android.app.Application;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.stog.app.StogApplication;
import com.stog.app.auth.AuthApiClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Activity-scoped state for the discover feed, profiles, comments, the post composer and notifications. */
public final class SocialViewModel extends AndroidViewModel {
    public enum Kind { LOADING, CONTENT, ERROR, AUTH_ENDED }
    public enum SaveKind { IDLE, SAVING, SAVED, FAILED }
    public record FeedState(Kind kind, List<Social.Post> posts, @Nullable String nextCursor) {}
    public record ProfileState(Kind kind, @Nullable Social.Profile profile) {}
    public record CommentsState(String postId, Kind kind, List<Social.Comment> comments) {}
    /** {@code nextCursor} is set while older notifications remain on the server; {@code loadingMore} while they are being fetched. */
    public record NoticesState(Kind kind, List<Social.Notice> notices, @Nullable String nextCursor, boolean loadingMore) {
        static NoticesState loading() { return new NoticesState(Kind.LOADING, List.of(), null, false); }
        NoticesState with(List<Social.Notice> next) { return new NoticesState(kind, next, nextCursor, loadingMore); }
    }
    /** {@code source} is the device picture it came from, so the in-app gallery can show and undo the selection. */
    public record DraftImage(File file, Bitmap preview, Uri source) {}
    public record GalleryState(Kind kind, List<Uri> images) {}
    /** The users I blocked; CONTENT with no users is the empty list. */
    public record BlockedState(Kind kind, List<Social.User> users) {}
    /** My public records of one trip that a trip post can show; private ones are only counted. */

    public static final int MAX_GALLERY_IMAGES = 600;
    public static final String FEED = "feed", LIKED = "liked", ME = "me", MY_PRIVATE = "private";
    public static final int MAX_POST_IMAGES = 10;
    private static final int PAGE = 20;
    /** The largest page the server accepts (`limit` 1 to 30). */
    private static final int MAX_PAGE = 30;
    private static final int MAX_COMMENT_PAGES = 10;

    private final AuthApiClient api;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService imageWork = Executors.newSingleThreadExecutor();
    private final Map<String, MutableLiveData<FeedState>> feeds = new HashMap<>();
    private final Map<String, MutableLiveData<ProfileState>> profiles = new HashMap<>();
    private final MutableLiveData<CommentsState> comments = new MutableLiveData<>(null);
    private final MutableLiveData<NoticesState> notices = new MutableLiveData<>(NoticesState.loading());
    private final MutableLiveData<Long> unread = new MutableLiveData<>(0L);
    private final MutableLiveData<SaveKind> postSave = new MutableLiveData<>(SaveKind.IDLE);
    private final MutableLiveData<SaveKind> profileSave = new MutableLiveData<>(SaveKind.IDLE);
    private final MutableLiveData<List<DraftImage>> draft = new MutableLiveData<>(List.of());
    private final MutableLiveData<GalleryState> gallery = new MutableLiveData<>(new GalleryState(Kind.LOADING, List.of()));
    private final MutableLiveData<BlockedState> blocked = new MutableLiveData<>(new BlockedState(Kind.LOADING, List.of()));
    private final java.util.Set<Uri> addingImages = new java.util.HashSet<>();
    private String postRequestId;
    /** Changes on every account switch so a late delete failure never puts a previous account's notification back. */
    private int noticeSession;
    private String commentRequestId;
    private boolean unreadInFlight;
    private boolean noticesPrefetched;

    public SocialViewModel(@NonNull Application application) {
        super(application);
        api = StogApplication.api(application);
    }

    public AuthApiClient api() { return api; }
    public static String userFeed(String userId) { return "user:" + userId; }
    public static String singlePost(String postId) { return "post:" + postId; }


    public LiveData<FeedState> feed(String key) { return feedData(key); }

    private MutableLiveData<FeedState> feedData(String key) {
        return feeds.computeIfAbsent(key, ignored -> new MutableLiveData<>(new FeedState(Kind.LOADING, List.of(), null)));
    }

    /** Called on every sign-in and sign-out so feeds, profiles and notices of the previous account never show for the next one. */
    public void resetSession() {
        for (MutableLiveData<FeedState> feed : feeds.values()) feed.setValue(new FeedState(Kind.LOADING, List.of(), null));
        for (MutableLiveData<ProfileState> profile : profiles.values()) profile.setValue(new ProfileState(Kind.LOADING, null));
        notices.setValue(NoticesState.loading());
        blocked.setValue(new BlockedState(Kind.LOADING, List.of()));
        noticeSession++;
        noticesPrefetched = false;
        unread.setValue(0L);
        comments.setValue(null);
        draft.setValue(List.of());
    }

    public void loadFeed(String key, boolean more) {
        MutableLiveData<FeedState> data = feedData(key);
        FeedState current = data.getValue();
        if (more && (current == null || current.nextCursor() == null)) return;
        if (key.startsWith("post:")) { loadSinglePost(data, key.substring("post:".length())); return; }
        String base = FEED.equals(key) ? "/api/posts" : LIKED.equals(key) ? "/api/me/liked-posts" : MY_PRIVATE.equals(key) ? "/api/me/private-posts"
            : "/api/users/" + key.substring("user:".length()) + "/posts";
        String path = base + "?limit=" + PAGE + (more ? "&cursor=" + Uri.encode(current.nextCursor()) : "");
        if (!more) data.setValue(new FeedState(Kind.LOADING, current == null ? List.of() : current.posts(), null));
        if (!more && (current == null || current.posts().isEmpty())) api.cachedJson(path, saved -> {
            FeedState now = data.getValue();
            if (now == null || now.kind() != Kind.LOADING || !now.posts().isEmpty()) return;
            try {
                List<Social.Post> posts = new ArrayList<>();
                JSONArray array = saved.body().getJSONArray("posts");
                for (int index = 0; index < array.length(); index++) posts.add(Social.post(array.getJSONObject(index)));
                data.setValue(new FeedState(Kind.LOADING, posts, null));
            } catch (JSONException ignored) { }
        });
        api.json("GET", path, null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) {
                data.setValue(new FeedState(result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED ? Kind.AUTH_ENDED : Kind.ERROR,
                    more && current != null ? current.posts() : List.of(), more && current != null ? current.nextCursor() : null));
                return;
            }
            try {
                List<Social.Post> posts = new ArrayList<>(more && current != null ? current.posts() : List.of());
                JSONArray array = result.body().getJSONArray("posts");
                for (int index = 0; index < array.length(); index++) posts.add(Social.post(array.getJSONObject(index)));
                data.setValue(new FeedState(Kind.CONTENT, posts, result.body().isNull("next_cursor") ? null : result.body().optString("next_cursor", null)));
            } catch (JSONException invalid) { data.setValue(new FeedState(Kind.ERROR, List.of(), null)); }
        });
    }

    private void loadSinglePost(MutableLiveData<FeedState> data, String postId) {
        api.json("GET", "/api/posts/" + postId, null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) { data.setValue(new FeedState(result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED ? Kind.AUTH_ENDED : Kind.ERROR, List.of(), null)); return; }
            try { data.setValue(new FeedState(Kind.CONTENT, List.of(Social.post(result.body())), null)); }
            catch (JSONException invalid) { data.setValue(new FeedState(Kind.ERROR, List.of(), null)); }
        });
    }

    /** Optimistic like toggle mirrored into every loaded feed; the server's counts replace the guess, a failure restores the post. */
    public void toggleLike(Social.Post post) {
        boolean liking = !post.likedByMe();
        replacePost(post.withLike(Math.max(0, post.likeCount() + (liking ? 1 : -1)), liking));
        api.json(liking ? "PUT" : "DELETE", "/api/posts/" + post.postId() + "/like", null, result -> {
            if (result.outcome() == AuthApiClient.JsonOutcome.SUCCESS) {
                replacePost(post.withLike(result.body().optLong("like_count"), result.body().optBoolean("liked_by_me")));
                if (!liking) dropFromFeed(LIKED, post.postId()); else loadFeedIfLoaded(LIKED);
            } else replacePost(post);
        });
    }

    public void deletePost(String postId) {
        api.json("DELETE", "/api/posts/" + postId, null, result -> {
            if (result.outcome() == AuthApiClient.JsonOutcome.NO_CONTENT || result.outcome() == AuthApiClient.JsonOutcome.SUCCESS) {
                for (String key : feeds.keySet()) dropFromFeed(key, postId);
                reloadProfile(ME);
            }
        });
    }

    /** Author only; the server's post replaces the one in every loaded list. */
    public void editPost(String postId, String caption, java.util.function.Consumer<Boolean> done) {
        JSONObject body;
        try { body = new JSONObject().put("caption", caption.strip()); } catch (JSONException impossible) { return; }
        api.json("PATCH", "/api/posts/" + postId, body, result -> {
            boolean saved = result.outcome() == AuthApiClient.JsonOutcome.SUCCESS;
            if (saved) try { replacePost(Social.post(result.body())); } catch (JSONException invalid) { saved = false; }
            done.accept(saved);
        });
    }

    /** A reported post disappears from the reporter's lists, as the server now hides it. */
    public void reportPost(String postId, String reason, java.util.function.Consumer<Boolean> done) {
        JSONObject body;
        try { body = new JSONObject().put("reason", reason); } catch (JSONException impossible) { return; }
        api.json("POST", "/api/posts/" + postId + "/reports", body, result -> {
            boolean sent = result.outcome() == AuthApiClient.JsonOutcome.NO_CONTENT || result.outcome() == AuthApiClient.JsonOutcome.SUCCESS;
            if (sent) for (String key : feeds.keySet()) dropFromFeed(key, postId);
            done.accept(sent);
        });
    }

    /** Blocking hides the user's posts everywhere and ends follows both ways; unblocking reloads their profile. */
    public void setBlocked(String userId, boolean block, java.util.function.Consumer<Boolean> done) {
        api.json(block ? "PUT" : "DELETE", "/api/users/" + userId + "/block", null, result -> {
            boolean changed = result.outcome() == AuthApiClient.JsonOutcome.NO_CONTENT || result.outcome() == AuthApiClient.JsonOutcome.SUCCESS;
            if (changed) {
                if (block) dropAuthor(userId);
                else {
                    dropBlocked(userId);
                    loadFeedIfLoaded(FEED);
                }
                reloadProfile(userId);
                reloadProfile(ME);
                loadFeedIfLoaded(userFeed(userId));
            }
            done.accept(changed);
        });
    }

    public LiveData<BlockedState> blocked() { return blocked; }

    /** The list keeps its rows while reloading; a reply that arrives after an account switch is dropped. */
    public void loadBlocked() {
        blocked.setValue(new BlockedState(Kind.LOADING, blocked.getValue().users()));
        int session = noticeSession;
        api.json("GET", "/api/me/blocked-users", null, result -> {
            if (session != noticeSession) return;
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) {
                blocked.setValue(new BlockedState(result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED ? Kind.AUTH_ENDED : Kind.ERROR, List.of()));
                return;
            }
            try {
                List<Social.User> users = new ArrayList<>();
                JSONArray array = result.body().getJSONArray("users");
                for (int index = 0; index < array.length(); index++) users.add(Social.user(array.getJSONObject(index)));
                blocked.setValue(new BlockedState(Kind.CONTENT, List.copyOf(users)));
            } catch (JSONException invalid) { blocked.setValue(new BlockedState(Kind.ERROR, List.of())); }
        });
    }

    private void dropBlocked(String userId) {
        BlockedState state = blocked.getValue();
        List<Social.User> users = new ArrayList<>(state.users());
        if (users.removeIf(user -> user.userId().equals(userId))) blocked.setValue(new BlockedState(state.kind(), List.copyOf(users)));
    }

    public void setFollowing(String userId, boolean follow) {
        MutableLiveData<ProfileState> data = profileData(userId);
        api.json(follow ? "PUT" : "DELETE", "/api/users/" + userId + "/follow", null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) return;
            ProfileState current = data.getValue();
            if (current != null && current.profile() != null)
                data.setValue(new ProfileState(current.kind(), current.profile().withFollow(result.body().optBoolean("following"), result.body().optLong("follower_count"))));
            reloadProfile(ME);
        });
    }

    private void dropAuthor(String userId) {
        for (MutableLiveData<FeedState> data : feeds.values()) {
            FeedState state = data.getValue();
            if (state == null) continue;
            List<Social.Post> posts = new ArrayList<>(state.posts());
            if (posts.removeIf(post -> post.author().userId().equals(userId))) data.setValue(new FeedState(state.kind(), posts, state.nextCursor()));
        }
    }

    private void replacePost(Social.Post post) {
        for (MutableLiveData<FeedState> data : feeds.values()) {
            FeedState state = data.getValue();
            if (state == null) continue;
            List<Social.Post> posts = new ArrayList<>(state.posts());
            boolean changed = false;
            for (int index = 0; index < posts.size(); index++) if (posts.get(index).postId().equals(post.postId())) { posts.set(index, post); changed = true; }
            if (changed) data.setValue(new FeedState(state.kind(), posts, state.nextCursor()));
        }
    }

    private void dropFromFeed(String key, String postId) {
        MutableLiveData<FeedState> data = feeds.get(key);
        FeedState state = data == null ? null : data.getValue();
        if (state == null) return;
        List<Social.Post> posts = new ArrayList<>(state.posts());
        if (posts.removeIf(post -> post.postId().equals(postId))) data.setValue(new FeedState(state.kind(), posts, state.nextCursor()));
    }

    private void loadFeedIfLoaded(String key) { if (feeds.containsKey(key)) loadFeed(key, false); }


    public LiveData<ProfileState> profile(String key) { return profileData(key); }

    private MutableLiveData<ProfileState> profileData(String key) {
        return profiles.computeIfAbsent(key, ignored -> new MutableLiveData<>(new ProfileState(Kind.LOADING, null)));
    }

    public void reloadProfile(String key) {
        MutableLiveData<ProfileState> data = profileData(key);
        String path = ME.equals(key) ? "/api/me/profile" : "/api/users/" + key + "/profile";
        ProfileState shown = data.getValue();
        if (shown == null || shown.profile() == null) api.cachedJson(path, saved -> {
            ProfileState now = data.getValue();
            if (now != null && now.profile() != null) return;
            try { data.setValue(new ProfileState(Kind.CONTENT, Social.profile(saved.body()))); } catch (JSONException ignored) { }
        });
        api.json("GET", path, null, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) {
                ProfileState previous = data.getValue();
                data.setValue(new ProfileState(result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED ? Kind.AUTH_ENDED : Kind.ERROR, previous == null ? null : previous.profile()));
                return;
            }
            try { data.setValue(new ProfileState(Kind.CONTENT, Social.profile(result.body()))); }
            catch (JSONException invalid) { data.setValue(new ProfileState(Kind.ERROR, null)); }
        });
    }

    public LiveData<SaveKind> profileSave() { return profileSave; }
    public void resetProfileSave() { profileSave.setValue(SaveKind.IDLE); }

    /** An empty real name or bio removes it. */
    public void updateProfile(String displayName, String realName, String bio) {
        if (profileSave.getValue() == SaveKind.SAVING) return;
        JSONObject body;
        try { body = new JSONObject().put("display_name", displayName).put("real_name", realName).put("bio", bio); } catch (JSONException invalid) { profileSave.setValue(SaveKind.FAILED); return; }
        profileSave.setValue(SaveKind.SAVING);
        api.json("PATCH", "/api/me/profile", body, this::profileSaved);
    }

    public void setProfileImage(Uri image) {
        if (profileSave.getValue() == SaveKind.SAVING) return;
        profileSave.setValue(SaveKind.SAVING);
        File directory = new File(getApplication().getCacheDir(), "social");
        imageWork.execute(() -> {
            try {
                File file = ImageInput.jpegForUpload(getApplication().getContentResolver(), image, directory);
                main.post(() -> api.upload("PUT", "/api/me/profile-image", List.of(file), "image", null, null, result -> { file.delete(); profileSaved(result); }));
            } catch (IOException failure) { main.post(() -> profileSave.setValue(SaveKind.FAILED)); }
        });
    }

    public void removeProfileImage() {
        profileSave.setValue(SaveKind.SAVING);
        api.json("DELETE", "/api/me/profile-image", null, this::profileSaved);
    }

    private void profileSaved(AuthApiClient.JsonResult result) {
        if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) { profileSave.setValue(SaveKind.FAILED); return; }
        api.forgetProfileImages();
        try { profileData(ME).setValue(new ProfileState(Kind.CONTENT, Social.profile(result.body()))); profileSave.setValue(SaveKind.SAVED); }
        catch (JSONException invalid) { profileSave.setValue(SaveKind.FAILED); }
    }


    public LiveData<CommentsState> comments() { return comments; }

    public void openComments(String postId) {
        commentRequestId = UUID.randomUUID().toString();
        comments.setValue(new CommentsState(postId, Kind.LOADING, List.of()));
        loadComments(postId);
    }

    public void closeComments() { comments.setValue(null); }

    private void loadComments(String postId) { loadComments(postId, null, new ArrayList<>(), 0); }

    /** The server pages oldest first, so every page is read; stopping at the first would hide the newest comments. */
    private void loadComments(String postId, @Nullable String cursor, List<Social.Comment> loaded, int pages) {
        String query = "/api/posts/" + postId + "/comments?limit=" + MAX_PAGE + (cursor == null ? "" : "&cursor=" + android.net.Uri.encode(cursor));
        api.json("GET", query, null, result -> {
            CommentsState open = comments.getValue();
            if (open == null || !open.postId().equals(postId)) return;
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) { comments.setValue(new CommentsState(postId, Kind.ERROR, open.comments())); return; }
            try {
                JSONArray array = result.body().getJSONArray("comments");
                for (int index = 0; index < array.length(); index++) loaded.add(Social.comment(array.getJSONObject(index)));
                String next = result.body().isNull("next_cursor") ? null : result.body().optString("next_cursor", null);
                if (next != null && pages + 1 < MAX_COMMENT_PAGES) { loadComments(postId, next, loaded, pages + 1); return; }
                comments.setValue(new CommentsState(postId, Kind.CONTENT, List.copyOf(loaded)));
                if (next == null) updateCommentCount(postId, loaded.size());
            } catch (JSONException invalid) { comments.setValue(new CommentsState(postId, Kind.ERROR, List.of())); }
        });
    }

    public void addComment(String body, java.util.function.Consumer<Boolean> done) {
        CommentsState open = comments.getValue();
        if (open == null || body.isBlank()) return;
        JSONObject request;
        try { request = new JSONObject().put("request_id", commentRequestId).put("body", body.strip()); } catch (JSONException invalid) { return; }
        api.json("POST", "/api/posts/" + open.postId() + "/comments", request, result -> {
            boolean sent = result.outcome() == AuthApiClient.JsonOutcome.SUCCESS;
            if (sent) commentRequestId = UUID.randomUUID().toString();
            done.accept(sent);
            loadComments(open.postId());
        });
    }

    public void deleteComment(String commentId, java.util.function.Consumer<Boolean> done) {
        CommentsState open = comments.getValue();
        if (open == null) return;
        api.json("DELETE", "/api/posts/" + open.postId() + "/comments/" + commentId, null, result -> {
            done.accept(result.outcome() == AuthApiClient.JsonOutcome.SUCCESS || result.outcome() == AuthApiClient.JsonOutcome.NO_CONTENT);
            loadComments(open.postId());
        });
    }

    private void updateCommentCount(String postId, int count) {
        for (MutableLiveData<FeedState> data : feeds.values()) {
            FeedState state = data.getValue();
            if (state == null) continue;
            for (Social.Post post : state.posts()) if (post.postId().equals(postId) && post.commentCount() != count) { replacePost(post.withComments(count)); return; }
        }
    }


    public LiveData<List<DraftImage>> draft() { return draft; }
    public LiveData<SaveKind> postSave() { return postSave; }

    public void addDraftImages(List<Uri> images) {
        File directory = new File(getApplication().getCacheDir(), "social");
        List<DraftImage> current = new ArrayList<>(draft.getValue());
        imageWork.execute(() -> {
            List<DraftImage> added = new ArrayList<>();
            for (Uri image : images) {
                if (current.size() + added.size() >= MAX_POST_IMAGES) break;
                try {
                    File file = ImageInput.jpegForUpload(getApplication().getContentResolver(), image, directory);
                    Bitmap preview = AuthApiClient.decodeBounded(java.nio.file.Files.readAllBytes(file.toPath()), 512);
                    if (preview != null) added.add(new DraftImage(file, preview, image)); else file.delete();
                } catch (IOException skipped) { /* An unreadable selection is left out of the draft; the others still attach. */ }
            }
            main.post(() -> {
                addingImages.removeAll(images);
                List<DraftImage> next = new ArrayList<>(draft.getValue());
                for (DraftImage image : added) if (next.size() < MAX_POST_IMAGES) next.add(image); else image.file().delete();
                draft.setValue(next);
            });
        });
    }

    public LiveData<GalleryState> gallery() { return gallery; }

    /** Newest device pictures first; the caller has already been granted read access. */
    public void loadGallery() {
        gallery.setValue(new GalleryState(Kind.LOADING, List.of()));
        imageWork.execute(() -> {
            List<Uri> images = new ArrayList<>();
            Uri collection = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            try (android.database.Cursor cursor = getApplication().getContentResolver().query(collection,
                    new String[] {android.provider.MediaStore.Images.Media._ID}, null, null,
                    android.provider.MediaStore.Images.Media.DATE_ADDED + " DESC")) {
                while (cursor != null && cursor.moveToNext() && images.size() < MAX_GALLERY_IMAGES)
                    images.add(android.content.ContentUris.withAppendedId(collection, cursor.getLong(0)));
                main.post(() -> gallery.setValue(new GalleryState(Kind.CONTENT, images)));
            } catch (SecurityException denied) {
                main.post(() -> gallery.setValue(new GalleryState(Kind.ERROR, List.of())));
            }
        });
    }

    /** Selecting a device picture adds it to the draft; selecting it again removes it. */
    public void toggleGalleryImage(Uri image) {
        List<DraftImage> current = draft.getValue();
        for (int index = 0; index < current.size(); index++) if (image.equals(current.get(index).source())) { removeDraftImage(index); return; }
        if (addingImages.contains(image) || current.size() + addingImages.size() >= MAX_POST_IMAGES) return;
        addingImages.add(image);
        addDraftImages(List.of(image));
    }

    public void removeDraftImage(int index) {
        List<DraftImage> next = new ArrayList<>(draft.getValue());
        if (index < 0 || index >= next.size()) return;
        DraftImage removed = next.remove(index);
        removed.file().delete();
        draft.setValue(next);
    }

    public void startPost() { if (postRequestId == null) postRequestId = UUID.randomUUID().toString(); postSave.setValue(SaveKind.IDLE); }

    public void submitPost(String caption, boolean onlyMe) {
        List<DraftImage> images = draft.getValue();
        if (images.isEmpty() || postSave.getValue() == SaveKind.SAVING) return;
        List<File> files = new ArrayList<>();
        for (DraftImage image : images) files.add(image.file());
        JSONObject post;
        try {
            post = new JSONObject().put("request_id", postRequestId).put("kind", "GENERAL").put("caption", caption.strip())
                .put("visibility", onlyMe ? "PRIVATE" : "PUBLIC");
        } catch (JSONException invalid) { postSave.setValue(SaveKind.FAILED); return; }
        postSave.setValue(SaveKind.SAVING);
        api.upload("POST", "/api/posts", files, "images", "post", post, result -> {
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) { postSave.setValue(SaveKind.FAILED); return; }
            clearDraft();
            postRequestId = null;
            postSave.setValue(SaveKind.SAVED);
            loadFeed(FEED, false);
            loadFeed(MY_PRIVATE, false);
            reloadProfile(ME);
        });
    }

    public void clearDraft() {
        for (DraftImage image : draft.getValue()) { image.file().delete(); if (!image.preview().isRecycled()) image.preview().recycle(); }
        draft.setValue(List.of());
    }


    public LiveData<NoticesState> notices() { return notices; }
    public LiveData<Long> unread() { return unread; }

    /**
     * Sign-in, the toolbar update and onResume each asked for the count, three requests within a second of start; one in flight
     * now answers them all (main thread only).
     */
    public void refreshUnread() {
        if (unreadInFlight) return;
        unreadInFlight = true;
        api.jsonBackground("GET", "/api/notifications/unread-count", null, result -> {
            unreadInFlight = false;
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) return;
            long count = result.body().optLong("unread_count");
            Long previous = unread.getValue();
            unread.setValue(count);
            // The first count of a session also fills the notice list once, so sign-in no longer fetches it twice.
            if (!noticesPrefetched || (count > 0 && (previous == null || count != previous))) {
                noticesPrefetched = true;
                prefetchNotices();
            }
        });
    }

    /**
     * Loads the latest page of notifications, then marks them all read on the server; the list keeps showing which ones were new.
     * Older pages come only through {@link #loadMoreNotices}. Finished link imports stay unread until their result is opened
     * ({@link #markImportRead}).
     */
    public void loadNotices() {
        notices.setValue(new NoticesState(Kind.LOADING, notices.getValue().notices(), null, false));
        fetchNotices(true);
    }

    /** Fills the list in the background so the notifications screen opens with it; nothing is marked read until it is opened. */
    public void prefetchNotices() { fetchNotices(false); }

    private void fetchNotices(boolean markRead) {
        AuthApiClient.JsonCallback done = result -> {
            if (!markRead && result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) return;
            if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) {
                notices.setValue(new NoticesState(result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED ? Kind.AUTH_ENDED : Kind.ERROR, List.of(), null, false));
                return;
            }
            try {
                notices.setValue(new NoticesState(Kind.CONTENT, parseNotices(result.body()), nextCursor(result.body()), false));
                if (markRead && result.body().optLong("unread_count") > 0) api.json("POST", "/api/notifications/read", null, this::applyUnread);
            } catch (JSONException invalid) { notices.setValue(new NoticesState(Kind.ERROR, List.of(), null, false)); }
        };
        String path = "/api/notifications?limit=" + PAGE;
        // The open screen waits for its list; a prefetch must not take a read slot from the screen the user is looking at.
        if (markRead) api.json("GET", path, null, done); else api.jsonBackground("GET", path, null, done);
    }

    /**
     * Appends the next older page. The result is dropped when the list was reloaded or the account changed meanwhile, since its
     * cursor no longer continues the list on screen. {@code failed} runs when the page could not be loaded.
     */
    public void loadMoreNotices(Runnable failed) {
        NoticesState current = notices.getValue();
        String cursor = current.nextCursor();
        if (cursor == null || current.loadingMore()) return;
        notices.setValue(new NoticesState(current.kind(), current.notices(), cursor, true));
        api.json("GET", "/api/notifications?limit=" + PAGE + "&cursor=" + Uri.encode(cursor), null, result -> {
            NoticesState now = notices.getValue();
            if (!cursor.equals(now.nextCursor())) return;
            try {
                if (result.outcome() != AuthApiClient.JsonOutcome.SUCCESS) throw new JSONException("page not loaded");
                List<Social.Notice> merged = new ArrayList<>(now.notices());
                java.util.Set<String> shown = new java.util.HashSet<>();
                for (Social.Notice notice : merged) shown.add(notice.noticeId());
                for (Social.Notice notice : parseNotices(result.body())) if (shown.add(notice.noticeId())) merged.add(notice);
                notices.setValue(new NoticesState(now.kind(), merged, nextCursor(result.body()), false));
            } catch (JSONException notLoaded) {
                notices.setValue(new NoticesState(now.kind(), now.notices(), cursor, false));
                failed.run();
            }
        });
    }

    private static List<Social.Notice> parseNotices(JSONObject body) throws JSONException {
        List<Social.Notice> list = new ArrayList<>();
        JSONArray array = body.getJSONArray("notifications");
        for (int index = 0; index < array.length(); index++) list.add(Social.notice(array.getJSONObject(index)));
        return list;
    }

    @Nullable private static String nextCursor(JSONObject body) { return body.isNull("next_cursor") ? null : body.optString("next_cursor", null); }

    /**
     * Removes the notification at once; if the server refuses for a reason other than it being gone, it is put back in order and
     * {@code failed} runs.
     */
    public void deleteNotice(Social.Notice removed, Runnable failed) {
        NoticesState before = notices.getValue();
        List<Social.Notice> kept = new ArrayList<>(before.notices());
        kept.removeIf(notice -> notice.noticeId().equals(removed.noticeId()));
        notices.setValue(before.with(kept));
        int session = noticeSession;
        api.json("DELETE", "/api/notifications/" + removed.noticeId(), null, result -> {
            if (session != noticeSession) return;
            if (result.outcome() == AuthApiClient.JsonOutcome.SUCCESS) { applyUnread(result); return; }
            if (result.status() == 404 || result.outcome() == AuthApiClient.JsonOutcome.AUTH_ENDED) return;
            NoticesState now = notices.getValue();
            List<Social.Notice> restored = new ArrayList<>(now.notices());
            restored.add(removed);
            restored.sort((a, b) -> java.time.Instant.parse(b.createdAt()).compareTo(java.time.Instant.parse(a.createdAt())));
            notices.setValue(now.with(restored));
            failed.run();
        });
    }

    public void markImportRead(String importJobId) {
        api.json("POST", "/api/notifications/read?import_job_id=" + importJobId, null, this::applyUnread);
    }

    private void applyUnread(AuthApiClient.JsonResult read) {
        if (read.outcome() == AuthApiClient.JsonOutcome.SUCCESS) unread.setValue(read.body().optLong("unread_count"));
    }

    @Override protected void onCleared() {
        clearDraft();
        imageWork.shutdownNow();
        super.onCleared();
    }
}
