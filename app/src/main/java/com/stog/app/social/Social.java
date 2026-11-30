package com.stog.app.social;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Profile, post, comment and notification values parsed from the SOCIAL-001 API. */
public final class Social {
    private Social() { }

    public record User(String userId, String displayName, boolean hasProfileImage) {}
    public record Photo(int index, int width, int height, @Nullable Double latitude, @Nullable Double longitude) {}
    public record Post(String postId, User author, String kind, String caption, String createdAt, @Nullable String placeId, @Nullable String placeName,
                       List<Photo> photos, long likeCount, long commentCount, boolean likedByMe, boolean edited) {
        Post withLike(long count, boolean liked) { return new Post(postId, author, kind, caption, createdAt, placeId, placeName, photos, count, commentCount, liked, edited); }
        Post withComments(long count) { return new Post(postId, author, kind, caption, createdAt, placeId, placeName, photos, likeCount, count, likedByMe, edited); }
    }
    public record Comment(String commentId, User author, String body, String createdAt, boolean canDelete) {}
    public record Profile(String userId, String displayName, String realName, String bio, boolean hasProfileImage, long cellCount, long tripCount, long likeCount,
                          long postCount, long regionCount, boolean isMe, long followerCount, long followingCount, boolean isFollowing, boolean isBlocked) {
        Profile withFollow(boolean following, long followers) {
            return new Profile(userId, displayName, realName, bio, hasProfileImage, cellCount, tripCount, likeCount, postCount, regionCount, isMe, followers, followingCount, following, isBlocked);
        }
    }
    public record Notice(String noticeId, String type, User actor, @Nullable String postId, @Nullable String tripId, @Nullable String tripName,
                         @Nullable String commentPreview, @Nullable String importJobId, @Nullable String importStatus, int importCount,
                         String createdAt, boolean read) {}

    static User user(JSONObject json) throws JSONException {
        return new User(json.getString("user_id"), json.optString("display_name", ""), json.optBoolean("has_profile_image"));
    }

    static Post post(JSONObject json) throws JSONException {
        JSONObject place = json.optJSONObject("place");
        List<Photo> photos = new ArrayList<>();
        JSONArray array = json.getJSONArray("photos");
        for (int index = 0; index < array.length(); index++) {
            JSONObject photo = array.getJSONObject(index);
            photos.add(new Photo(photo.getInt("index"), photo.optInt("width"), photo.optInt("height"),
                photo.has("latitude") && !photo.isNull("latitude") ? photo.getDouble("latitude") : null,
                photo.has("longitude") && !photo.isNull("longitude") ? photo.getDouble("longitude") : null));
        }
        return new Post(json.getString("post_id"), user(json.getJSONObject("author")), json.getString("kind"), text(json, "caption"),
            json.getString("created_at"), place == null ? null : place.getString("place_id"), place == null ? null : place.optString("name", null),
            photos, json.optLong("like_count"), json.optLong("comment_count"), json.optBoolean("liked_by_me"), json.optBoolean("edited"));
    }

    static Comment comment(JSONObject json) throws JSONException {
        return new Comment(json.getString("comment_id"), user(json.getJSONObject("author")), json.getString("body"), json.getString("created_at"), json.optBoolean("can_delete"));
    }

    static Profile profile(JSONObject json) throws JSONException {
        return new Profile(json.getString("user_id"), json.optString("display_name", ""), text(json, "real_name"), text(json, "bio"), json.optBoolean("has_profile_image"),
            json.optLong("cell_count"), json.optLong("trip_count"), json.optLong("like_count"), json.optLong("post_count"), json.optLong("region_count"),
            json.optBoolean("is_me"), json.optLong("follower_count"), json.optLong("following_count"), json.optBoolean("is_following"),
            json.optBoolean("is_blocked"));
    }

    static Notice notice(JSONObject json) throws JSONException {
        return new Notice(json.getString("notification_id"), json.getString("type"), user(json.getJSONObject("actor")), optional(json, "post_id"),
            optional(json, "trip_id"), optional(json, "trip_name"), optional(json, "comment_preview"), optional(json, "import_job_id"), optional(json, "import_status"),
            json.optInt("import_count"), json.getString("created_at"), json.optBoolean("read"));
    }

    private static String text(JSONObject json, String key) { return json.isNull(key) ? "" : json.optString(key, ""); }
    @Nullable private static String optional(JSONObject json, String key) { return json.has(key) && !json.isNull(key) ? json.optString(key) : null; }

    public static String localDate(android.content.Context context, String instant) {
        try { return java.time.format.DateTimeFormatter.ofPattern(context.getString(com.stog.app.R.string.date_pattern)).format(java.time.Instant.parse(instant).atZone(java.time.ZoneId.systemDefault())); }
        catch (java.time.format.DateTimeParseException invalid) { return ""; }
    }
}
