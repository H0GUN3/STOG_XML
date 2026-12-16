package com.stog.app.auth;

import androidx.annotation.Nullable;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class AuthApiClient implements AuthStateMachine.SessionGateway, AutoCloseable {
    static final int TIMEOUT_MILLIS = 10_000;
    /** Several photos are stored and resized before the server answers, which can outlast the plain request timeout on a phone line. */
    static final int UPLOAD_TIMEOUT_MILLIS = 60_000;
    static final int MAX_RESPONSE_BYTES = 32_768;
    private static final int MAX_PLACE_RESPONSE_BYTES = 256 * 1024;
    static final int MAX_DISPLAY_BYTES = 4 * 1024 * 1024;
    static final int MAX_THUMBNAIL_BYTES = 512 * 1024;

    private final URI baseUri;
    private final ApiHttp http;
    private final SecureRefreshStore store;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    /** Image downloads run here so a screen of pictures never queues API calls; token refresh stays on {@link #executor}. */
    private final ExecutorService imageExecutor = Executors.newFixedThreadPool(4);
    /** GETs run here in parallel unless a write is still queued or running, so a read issued after a write still sees it. */
    private final ExecutorService readExecutor = Executors.newFixedThreadPool(3);
    /** Calls no screen is waiting for (push token, update check, unread count, notice prefetch) take turns here instead of a read slot. */
    private final ExecutorService backgroundExecutor = Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicInteger pendingSerial = new java.util.concurrent.atomic.AtomicInteger();
    /** One refresh at a time: refresh tokens rotate, so two concurrent refreshes would sign the user out. */
    private final Object refreshLock = new Object();
    /** Encoded bytes of immutable protected images (covers by cover id, records, post and trip photos); cleared whenever the signed-in account changes. */
    /**
     * Profile thumbnails for this session, memory only: the server does not say when someone changes their picture, so a restart refetches.
     * A row list repeating one person asks the server once (main thread only).
     */
    private final android.util.LruCache<String, Bitmap> avatars = new android.util.LruCache<>(128);
    private final java.util.Map<String, java.util.List<CoverImageCallback>> avatarWaiters = new java.util.HashMap<>();
    private final android.util.LruCache<String, byte[]> imageBytes = new android.util.LruCache<>(8 * 1024 * 1024) { @Override protected int sizeOf(String key, byte[] value) { return value.length; } };
    /** App-private disk copy of the same immutable images so a restarted app shows them at once; emptied whenever the signed-in account changes. */
    private volatile File imageDiskDir;
    private static final long DISK_CACHE_MAX_BYTES = 50L * 1024 * 1024, DISK_CACHE_TRIM_TO_BYTES = 40L * 1024 * 1024;
    private final ExecutorService recommendExecutor = Executors.newSingleThreadExecutor();
    private static final int RECOMMEND_TIMEOUT_MILLIS = 60_000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<AuthStateMachine.CompletionCallback> restoreCallbacks = new ArrayList<>();
    private volatile String accessToken;
    private volatile String invitationToken;
    private boolean restoreInFlight;
    private long authGeneration;
    private long readGeneration;
    private long collaborationGeneration;
    private long coverGeneration;
    private long placeGeneration;

    public interface NativeAuthCallback {
        void completed(boolean succeeded, String errorCode);
    }

    public AuthApiClient(URI baseUri, SecureRefreshStore store) {
        this.baseUri = baseUri;
        this.http = new ApiHttp(baseUri);
        this.store = store;
    }

    @Override public void restore(AuthStateMachine.CompletionCallback callback) {
        synchronized (restoreCallbacks) {
            restoreCallbacks.add(callback);
            if (restoreInFlight) return;
            restoreInFlight = true;
        }
        final long generation;
        synchronized (this) { generation = authGeneration; }
        serial(() -> {
            boolean succeeded = false;
            String refresh = store.read();
            if (refresh != null) {
                try {
                    Tokens tokens = tokenRequest("/api/auth/refresh", new JSONObject().put("refresh_token", refresh));
                    succeeded = accept(tokens, generation);
                } catch (RefreshRejected | JSONException | GeneralSecurityException rejected) {
                    clearLocal(generation);
                } catch (IOException unreachable) {
                    // The server could not be reached: keep the refresh token so the next start can restore the session.
                }
            }
            List<AuthStateMachine.CompletionCallback> callbacks;
            synchronized (restoreCallbacks) {
                callbacks = new ArrayList<>(restoreCallbacks);
                restoreCallbacks.clear();
                restoreInFlight = false;
            }
            boolean result = succeeded;
            main.post(() -> {
                for (AuthStateMachine.CompletionCallback item : callbacks) item.completed(result);
            });
        });
    }

    /** Pending invitation sent with login/signup so a restricted test server can admit the invited account. */
    void setInvitationToken(String token) { invitationToken = token; }

    @Override public void login(String username, String password, AuthStateMachine.AuthCallback callback) {
        try {
            nativeAuth("/api/auth/login", new JSONObject()
                .put("username", username)
                .put("password", password)
                .putOpt("invitation_token", invitationToken), HttpURLConnection.HTTP_OK, callback);
        } catch (JSONException exception) {
            callback.completed(false, "INVALID_REQUEST");
        }
    }

    @Override public void signup(String username, String password, String displayName, String realName, AuthStateMachine.AuthCallback callback) {
        try {
            nativeAuth("/api/auth/signup", new JSONObject()
                .put("username", username)
                .put("password", password)
                .put("display_name", displayName)
                .putOpt("real_name", realName.isEmpty() ? null : realName)
                .putOpt("invitation_token", invitationToken), HttpURLConnection.HTTP_CREATED, callback);
        } catch (JSONException exception) {
            callback.completed(false, "INVALID_REQUEST");
        }
    }

    @Override public void exchange(String providerAccessToken, AuthStateMachine.CompletionCallback callback) {
        exchange("kakao", providerAccessToken, callback);
    }

    @Override public void exchange(String provider, String providerToken, AuthStateMachine.CompletionCallback callback) {
        String field = switch (provider) {
            case "kakao" -> "kakao_access_token";
            case "google" -> "google_id_token";
            case "naver" -> "naver_handoff";
            default -> null;
        };
        if (field == null) {
            callback.completed(false);
            return;
        }
        final long generation;
        synchronized (this) { generation = authGeneration; }
        serial(() -> {
            boolean succeeded = false;
            try {
                Tokens tokens = tokenRequest("/api/auth/" + provider + "/exchange", new JSONObject().put(field, providerToken));
                succeeded = accept(tokens, generation);
            } catch (IOException | JSONException | GeneralSecurityException ignored) {
                clearLocal(generation);
            }
            complete(callback, succeeded);
        });
    }

    private void nativeAuth(String path, JSONObject body, int successStatus, AuthStateMachine.AuthCallback callback) {
        final long generation;
        synchronized (this) { generation = authGeneration; }
        serial(() -> {
            boolean succeeded = false;
            String errorCode = "NETWORK_ERROR";
            try {
                Response response = http.request(path, body);
                if (response.statusCode() != successStatus) {
                    errorCode = ApiJson.errorCodeValue(response);
                } else {
                    Tokens tokens = ApiJson.parseTokens(response);
                    succeeded = accept(tokens, generation);
                    if (!succeeded) errorCode = "NETWORK_ERROR";
                }
            } catch (IOException | JSONException | GeneralSecurityException ignored) {
                synchronized (this) {
                    // Clear this attempt's credentials without invalidating its failure callback.
                    if (authGeneration == generation) clearLocalUnconditionally();
                }
            }
            completeNativeAuth(generation, callback, succeeded, errorCode);
        });
    }

    @Override public void logout(AuthStateMachine.CompletionCallback callback) {
        synchronized (this) {
            authGeneration++; imageBytes.evictAll(); avatars.evictAll(); wipeImageDisk();
            readGeneration++;
            collaborationGeneration++;
            placeGeneration++;
            accessToken = null;
        }
        serial(() -> {
            boolean revoked = false;
            String refresh = store.read();
            try {
                if (refresh != null) {
                    revoked = http.request("/api/auth/logout", new JSONObject().put("refresh_token", refresh))
                        .statusCode() == HttpURLConnection.HTTP_NO_CONTENT;
                }
            } catch (IOException | JSONException ignored) {
                // Local credentials are still removed below; the UI exposes that server revoke is unconfirmed.
            } finally {
                clearLocalUnconditionally();
            }
            complete(callback, revoked);
        });
    }

    public void currentTripItem(String tripId, String tripItemId, TripItemCallback callback) {
        final long request;
        final long generation;
        synchronized (this) {
            request = ++readGeneration;
            generation = authGeneration;
        }
        serial(() -> readTripItem(request, generation, tripId, tripItemId, callback));
    }

    public synchronized void cancelCurrentTripItem() { readGeneration++; }

    /** R1 trip product calls share the authenticated transport and its single refresh retry. */
    public void currentTrips(TripPageCallback callback) { currentTrips(null, callback); }

    public void currentTrips(String cursor, TripPageCallback callback) {
        if (cursor != null && (!cursor.matches("[A-Za-z0-9_-]{1,1024}"))) {
            main.post(() -> callback.completed(TripPageResult.invalidCursor()));
            return;
        }
        runTripPageRequest("GET", "/api/trips?limit=20" + (cursor == null ? "" : "&cursor=" + cursor), null, callback);
    }

    public void currentDisplayName(DisplayNameCallback callback) {
        final long generation;
        synchronized (this) { generation = authGeneration; }
        lane("GET", () -> {
            String name = null;
            try {
                ProtectedResponse response = protectedResponse("GET", "/api/me", null, generation);
                if (!response.authEnded() && response.response().statusCode() == HttpURLConnection.HTTP_OK) {
                    JSONObject root = new JSONObject(response.response().body());
                    name = root.isNull("display_name") ? null : root.getString("display_name");
                }
            } catch (IOException | JSONException exception) { name = null; }
            final String result = name;
            main.post(() -> { synchronized (AuthApiClient.this) { if (authGeneration != generation) return; } callback.completed(result); });
        });
    }

    public void createTrip(TripCreateRequest request, TripCallback callback) {
        try {
            JSONObject body = new JSONObject().put("name", request.name()).put("region_label", request.regionLabel())
                .put("start_date", request.startDate()).put("end_date", request.endDate())
                .put("request_id", request.requestId());
            runTripRequest("POST", "/api/trips", body, true, callback);
        } catch (JSONException exception) { main.post(() -> callback.completed(TripResult.retryable())); }
    }

    public void tripDetail(String tripId, TripCallback callback) {
        runTripRequest("GET", "/api/trips/" + tripId, null, false, callback);
    }

    public void tripBasket(String tripId, BasketCallback callback) {
        final long request;
        final long generation;
        synchronized (this) { request = ++readGeneration; generation = authGeneration; }
        lane("GET", () -> {
            BasketResult result;
            try {
                ProtectedResponse response = protectedResponse("GET", "/api/trips/" + tripId
                    + "/trip-items?state=BASKET&limit=20", null, generation);
                result = response.authEnded() ? BasketResult.authEnded() : ApiJson.parseBasket(response.response());
            } catch (IOException | JSONException exception) { result = BasketResult.retryable(); }
            completeBasket(request, callback, result);
        });
    }

    /** R2a collaboration routes use the same Bearer/one-refresh transport as R1. */
    public void updateTrip(String tripId, TripUpdateRequest request, CollaborationCallback callback) {
        try {
            JSONObject body = new JSONObject().put("name", request.name()).put("region_label", request.regionLabel())
                .put("start_date", request.startDate()).put("end_date", request.endDate())
                .put("expected_plan_version", request.expectedPlanVersion()).put("request_id", request.requestId());
            runCollaborationRequest("PUT", "/api/trips/" + tripId, body, CollaborationPayload.TRIP, callback);
        } catch (JSONException exception) { postCollaboration(callback, CollaborationResult.retryable()); }
    }

    public void members(String tripId, String cursor, CollaborationCallback callback) {
        if (cursor != null && !cursor.matches("[A-Za-z0-9_-]{1,1024}")) { postCollaboration(callback, CollaborationResult.invalidCursor()); return; }
        runCollaborationRequest("GET", "/api/trips/" + tripId + "/members?limit=20"
            + (cursor == null ? "" : "&cursor=" + cursor), null, CollaborationPayload.MEMBERS, callback);
    }

    public void updateMemberRole(String tripId, String memberUserId, String role, long expectedVersion, String requestId, CollaborationCallback callback) {
        try {
            JSONObject body = new JSONObject().put("role", role).put("expected_plan_version", expectedVersion).put("request_id", requestId);
            runCollaborationRequest("PUT", "/api/trips/" + tripId + "/members/" + memberUserId + "/role", body, CollaborationPayload.MEMBER_COMMAND, callback);
        } catch (JSONException exception) { postCollaboration(callback, CollaborationResult.retryable()); }
    }
    public void removeMember(String tripId, String memberUserId, long expectedVersion, String requestId, CollaborationCallback callback) { versionedCommand("DELETE", "/api/trips/" + tripId + "/members/" + memberUserId, expectedVersion, requestId, callback); }
    public void leaveTrip(String tripId, long expectedVersion, String requestId, CollaborationCallback callback) { versionedCommand("POST", "/api/trips/" + tripId + "/leave", expectedVersion, requestId, callback); }
    public void deleteTrip(String tripId, long expectedVersion, String requestId, CollaborationCallback callback) { versionedCommand("DELETE", "/api/trips/" + tripId, expectedVersion, requestId, callback); }
    public void issueInvitation(String tripId, String token, String requestId, CollaborationCallback callback) {
        try { runCollaborationRequest("POST", "/api/trips/" + tripId + "/invitation", new JSONObject().put("invitation_token", token).put("request_id", requestId), CollaborationPayload.INVITATION, callback); }
        catch (JSONException exception) { postCollaboration(callback, CollaborationResult.retryable()); }
    }
    public void revokeInvitation(String tripId, String requestId, CollaborationCallback callback) {
        try { runCollaborationRequest("DELETE", "/api/trips/" + tripId + "/invitation", new JSONObject().put("request_id", requestId), CollaborationPayload.EMPTY, callback); }
        catch (JSONException exception) { postCollaboration(callback, CollaborationResult.retryable()); }
    }
    public void joinInvitation(String token, String memberLabel, String requestId, CollaborationCallback callback) {
        try { runCollaborationRequest("POST", "/api/trip-invitations/join", new JSONObject().put("invitation_token", token).put("member_label", memberLabel).put("request_id", requestId), CollaborationPayload.JOIN, callback); }
        catch (JSONException exception) { postCollaboration(callback, CollaborationResult.retryable()); }
    }
    /** R2b foreground upload keeps only an app-private, bounded source file for ambiguous retry. */
    public void setTripCover(String tripId, CoverUpload upload, CoverCallback callback) {
        final long request; final long generation;
        synchronized (this) { request = ++coverGeneration; generation = authGeneration; }
        serial(() -> {
            CoverResult result;
            try { ProtectedResponse response = protectedMultipartResponse(tripId, upload, generation); result = response.authEnded() ? CoverResult.authEnded() : ApiJson.parseCoverCommand(response.response()); }
            catch (IOException | JSONException exception) { result = CoverResult.retryable(); }
            completeCover(request, callback, result);
        });
    }
    public void removeTripCover(String tripId, long expectedVersion, String requestId, CoverCallback callback) {
        final long request; final long generation;
        synchronized (this) { request = ++coverGeneration; generation = authGeneration; }
        serial(() -> {
            CoverResult result;
            try { ProtectedResponse response = protectedResponse("DELETE", "/api/trips/" + tripId + "/cover", new JSONObject().put("expected_plan_version", expectedVersion).put("request_id", requestId), generation); result = response.authEnded() ? CoverResult.authEnded() : ApiJson.parseCoverCommand(response.response()); }
            catch (IOException | JSONException exception) { result = CoverResult.retryable(); }
            completeCover(request, callback, result);
        });
    }
    public void coverImage(Cover cover, boolean thumbnail, CoverImageCallback callback) {
        final long request; synchronized (this) { request = coverGeneration; }
        image(thumbnail ? cover.thumbnailPath() : cover.filePath(), thumbnail, "cover:" + cover.coverId() + (thumbnail ? ":t" : ":f"), result -> {
            synchronized (AuthApiClient.this) { if (coverGeneration != request) { if (result.bitmap() != null) result.bitmap().recycle(); return; } }
            callback.completed(result);
        });
    }
    public synchronized void cancelCoverRequests() { coverGeneration++; }

    /** Record, record-session, schedule, profile, post and notification calls return the raw JSON; their view models parse it. */
    public void json(String method, String path, JSONObject body, JsonCallback callback) {
        final long generation; synchronized (this) { generation = authGeneration; }
        lane(method, () -> {
            JsonResult result = jsonNow(method, path, body, generation);
            if ("GET".equals(method) && result.outcome() == JsonOutcome.SUCCESS) storeScreen(path, result.body(), generation);
            main.post(() -> callback.completed(result));
        });
    }
    /**
     * For a call no screen is waiting for. At sign-in six of these used to fill the three read slots ahead of the home screen's
     * own reads, so they now take turns on one thread of their own. A write here (the push token) is never read back, so it
     * skips the write queue; a read still waits behind a queued write so it sees it.
     */
    public void jsonBackground(String method, String path, JSONObject body, JsonCallback callback) {
        final long generation; synchronized (this) { generation = authGeneration; }
        Runnable task = () -> {
            JsonResult result = jsonNow(method, path, body, generation);
            if ("GET".equals(method) && result.outcome() == JsonOutcome.SUCCESS) storeScreen(path, result.body(), generation);
            main.post(() -> callback.completed(result));
        };
        if ("GET".equals(method) && pendingSerial.get() > 0) serial(task); else backgroundExecutor.execute(task);
    }
    /** Blocking form for background upload work; never call it on the main thread. */
    public JsonResult jsonBlocking(String method, String path, JSONObject body) {
        final long generation; synchronized (this) { generation = authGeneration; }
        return jsonNow(method, path, body, generation);
    }
    public void uploadRecord(File photo, String mediaType, JSONObject record, JsonCallback callback) {
        final long generation; synchronized (this) { generation = authGeneration; }
        serial(() -> {
            JsonResult result;
            try {
                byte[] json = record.toString().getBytes(StandardCharsets.UTF_8);
                ProtectedResponse response = protectedWith(bearer -> http.multipartRequest("POST", "/api/records", List.of(photo), "image", mediaType, "record", json, bearer), generation);
                result = response.authEnded() ? JsonResult.of(JsonOutcome.AUTH_ENDED) : ApiJson.jsonResult(response.response());
            } catch (IOException | JSONException exception) { result = JsonResult.of(JsonOutcome.RETRYABLE_ERROR); }
            JsonResult delivered = result; main.post(() -> callback.completed(delivered));
        });
    }
    /**
     * Multipart upload for posts (part "post", gallery images in "images", none for record-based posts) and the profile image
     * (part "image", no JSON part).
     */
    public void upload(String method, String path, List<File> images, String imagePart, @Nullable String jsonPart, @Nullable JSONObject json, JsonCallback callback) {
        if (!("POST".equals(method) && "/api/posts".equals(path)) && !("PUT".equals(method) && "/api/me/profile-image".equals(path))
                && !("POST".equals(method) && path.matches("/api/trips/[0-9a-f-]{36}/photos"))) throw new IllegalArgumentException("Unsupported upload path");
        final long generation; synchronized (this) { generation = authGeneration; }
        serial(() -> {
            JsonResult result;
            try {
                byte[] body = json == null ? null : json.toString().getBytes(StandardCharsets.UTF_8);
                ProtectedResponse response = protectedWith(bearer -> http.multipartRequest(method, path, images, imagePart, "image/jpeg", jsonPart, body, bearer), generation);
                result = response.authEnded() ? JsonResult.of(JsonOutcome.AUTH_ENDED) : ApiJson.jsonResult(response.response());
            } catch (IOException | JSONException exception) { result = JsonResult.of(JsonOutcome.RETRYABLE_ERROR); }
            JsonResult delivered = result; main.post(() -> callback.completed(delivered));
        });
    }
    public void recordImage(String recordId, boolean thumbnail, CoverImageCallback callback) {
        String path = "/api/records/" + recordId + "/" + (thumbnail ? "thumbnail" : "file"); image(path, thumbnail, path, callback);
    }
    public void postPhoto(String postId, int index, boolean thumbnail, CoverImageCallback callback) {
        String path = "/api/posts/" + postId + "/photos/" + index + "?thumbnail=" + thumbnail; image(path, thumbnail, path, callback);
    }
    public void profileImage(String userId, boolean thumbnail, CoverImageCallback callback) {
        String path = "/api/users/" + userId + "/profile-image?thumbnail=" + thumbnail;
        Bitmap hit = avatars.get(path);
        if (hit != null) { callback.completed(CoverImageResult.content(hit)); return; }
        java.util.List<CoverImageCallback> waiting = avatarWaiters.get(path);
        if (waiting != null) { waiting.add(callback); return; }
        java.util.List<CoverImageCallback> started = new java.util.ArrayList<>(java.util.List.of(callback));
        avatarWaiters.put(path, started);
        final long generation; synchronized (this) { generation = authGeneration; }
        image(path, thumbnail, result -> {
            avatarWaiters.remove(path);
            if (result.outcome() == CoverImageOutcome.CONTENT && currentAuth(generation)) avatars.put(path, result.bitmap());
            for (CoverImageCallback each : started) each.completed(result);
        });
    }
    /** After my own picture changes; other people's changes show after a restart. */
    public void forgetProfileImages() { avatars.evictAll(); }
    public void tripPhoto(String tripId, String photoId, boolean thumbnail, CoverImageCallback callback) {
        String path = tripPhotoPath(tripId, photoId, thumbnail); image(path, thumbnail, path, callback);
    }
    /** The full trip album JPEG as served (for saving to the device), or null on failure or ended session. */
    public void tripPhotoBytes(String tripId, String photoId, BytesCallback callback) {
        final long generation; synchronized (this) { generation = authGeneration; }
        serial(() -> {
            byte[] result = null;
            try {
                ProtectedResponse response = protectedImageResponse(tripPhotoPath(tripId, photoId, false), MAX_DISPLAY_BYTES, generation);
                if (!response.authEnded() && response.response().statusCode() == HttpURLConnection.HTTP_OK) result = response.response().bytes();
            } catch (IOException | JSONException ignored) { result = null; }
            byte[] delivered = result; main.post(() -> callback.completed(delivered));
        });
    }
    private static String tripPhotoPath(String tripId, String photoId, boolean thumbnail) {
        return "/api/trips/" + tripId + "/photos/" + photoId + "?thumbnail=" + thumbnail;
    }
    /** A place picture served by STOG itself (user-added place photo or a public post photo), fetched with the session. */
    public void placeImage(String path, CoverImageCallback callback) {
        if (!path.startsWith("/api/places/") && !path.startsWith("/api/posts/")) { main.post(() -> callback.completed(CoverImageResult.error())); return; }
        image(path, false, callback);
    }
    private void image(String path, boolean thumbnail, CoverImageCallback callback) { image(path, thumbnail, null, callback); }
    private void image(String path, boolean thumbnail, String cacheKey, CoverImageCallback callback) {
        final long generation; synchronized (this) { generation = authGeneration; }
        int cap = thumbnail ? MAX_THUMBNAIL_BYTES : MAX_DISPLAY_BYTES;
        imageExecutor.execute(() -> {
            CoverImageResult result;
            try {
                String token = currentAccess(generation);
                byte[] cached = cacheKey == null || token == null ? null : cachedBytes(cacheKey);
                Bitmap hit = cached == null ? null : decodeBounded(cached, 1024);
                if (token == null) result = CoverImageResult.authEnded();
                else if (hit != null) result = CoverImageResult.content(hit);
                else {
                    Response response = http.authenticatedImageRequest(path, cap, token);
                    if (response.statusCode() == HttpURLConnection.HTTP_UNAUTHORIZED) { serial(() -> refreshedImage(path, cap, cacheKey, generation, callback)); return; }
                    result = cacheImage(cacheKey, response, parseCoverImage(response, cap), generation);
                }
            } catch (IOException exception) { result = CoverImageResult.error(); }
            CoverImageResult delivered = result; main.post(() -> callback.completed(delivered));
        });
    }
    private void refreshedImage(String path, int cap, String cacheKey, long generation, CoverImageCallback callback) {
        CoverImageResult result;
        try { ProtectedResponse response = protectedImageResponse(path, cap, generation); result = response.authEnded() ? CoverImageResult.authEnded() : cacheImage(cacheKey, response.response(), parseCoverImage(response.response(), cap), generation); }
        catch (IOException | JSONException exception) { result = CoverImageResult.error(); }
        CoverImageResult delivered = result; main.post(() -> callback.completed(delivered));
    }
    private JsonResult jsonNow(String method, String path, JSONObject body, long generation) {
        if (!path.startsWith("/api/records") && !path.startsWith("/api/record-sessions") && !path.startsWith("/api/trips/") && !path.startsWith("/api/me/") && !path.equals("/api/me")
                && !path.startsWith("/api/users/") && !path.startsWith("/api/posts") && !path.startsWith("/api/notifications") && !path.equals("/api/app/latest") && !path.startsWith("/api/app/latest?")) throw new IllegalArgumentException("Unsupported JSON path");
        try {
            ProtectedResponse response = protectedResponse(method, path, body, generation);
            return response.authEnded() ? JsonResult.of(JsonOutcome.AUTH_ENDED) : ApiJson.jsonResult(response.response());
        } catch (IOException | JSONException exception) { return JsonResult.of(JsonOutcome.RETRYABLE_ERROR); }
    }

    /**
     * Listens to a trip's server-sent plan changes on its own thread and calls back on the main thread for each event,
     * including the first one after every (re)connection, so the caller always re-reads over REST. Close to stop.
     */
    public java.io.Closeable tripEvents(String tripId, Runnable changed) {
        java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicReference<HttpURLConnection> open = new java.util.concurrent.atomic.AtomicReference<>();
        Thread listener = new Thread(() -> {
            long delay = 2000;
            while (!closed.get()) {
                long generation; synchronized (this) { generation = authGeneration; }
                String token = currentAccess(generation);
                if (token == null) return;
                HttpURLConnection connection = null;
                try {
                    connection = (HttpURLConnection) URI.create(baseUri + "/api/trips/" + tripId + "/events").toURL().openConnection();
                    open.set(connection);
                    connection.setConnectTimeout(TIMEOUT_MILLIS); connection.setReadTimeout(30 * 60 * 1000); connection.setInstanceFollowRedirects(false);
                    connection.setRequestProperty("Accept", "text/event-stream"); connection.setRequestProperty("Authorization", "Bearer " + token); connection.setUseCaches(false);
                    int status = connection.getResponseCode();
                    if (status == HttpURLConnection.HTTP_NOT_FOUND || status == HttpURLConnection.HTTP_FORBIDDEN) return;
                    if (status == HttpURLConnection.HTTP_OK) {
                        delay = 2000;
                        try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                            for (String line; !closed.get() && (line = reader.readLine()) != null;) if (line.startsWith("data:")) main.post(() -> { if (!closed.get()) changed.run(); });
                        }
                    }
                } catch (IOException ignored) {
                } finally {
                    if (connection != null) connection.disconnect();
                    open.set(null);
                }
                if (closed.get()) return;
                try { Thread.sleep(delay); } catch (InterruptedException interrupted) { return; }
                delay = Math.min(delay * 2, 30_000);
            }
        }, "trip-events");
        listener.setDaemon(true);
        listener.start();
        return () -> { closed.set(true); HttpURLConnection connection = open.get(); if (connection != null) connection.disconnect(); listener.interrupt(); };
    }

    /** R3a catalog reads and the existing basket command share the Bearer/refresh-once transport. */
    /** {@code near} is "lat,lng" already rounded to about 1 km, or null to rank without the user's position. */
    public void searchPlaces(String query, String region, String category, @Nullable String near, String cursor, PlacePageCallback callback) {
        if (cursor != null && !cursor.matches("[A-Za-z0-9_-]{1,4096}")) { main.post(() -> callback.completed(PlacePageResult.invalidCursor())); return; }
        StringBuilder path = new StringBuilder("/api/places?query=").append(android.net.Uri.encode(query));
        if (region != null) path.append("&region=").append(android.net.Uri.encode(region));
        if (category != null) path.append("&category=").append(android.net.Uri.encode(category));
        if (near != null) path.append("&near=").append(android.net.Uri.encode(near));
        path.append("&limit=20");
        if (cursor != null) path.append("&cursor=").append(cursor);
        runPlacePageRequest(path.toString(), callback);
    }

    public void placeDetail(String placeId, PlaceCallback callback) {
        final long request; final long generation;
        synchronized (this) { request = ++placeGeneration; generation = authGeneration; }
        lane("GET", () -> {
            PlaceResult result;
            try { ProtectedResponse response = protectedResponse("GET", "/api/places/" + placeId, null, generation, MAX_PLACE_RESPONSE_BYTES); result = response.authEnded() ? PlaceResult.authEnded() : ApiJson.parsePlaceDetail(response.response()); }
            catch (IOException | JSONException exception) { result = PlaceResult.retryable(); }
            PlaceResult delivered = result; main.post(() -> { synchronized (AuthApiClient.this) { if (placeGeneration != request) return; } callback.completed(delivered); });
        });
    }

    /** {@code shareText} is the whole Kakao/Naver map share (LINK-IMPORT-004) and null for an Instagram link. */
    public void createPlaceImport(String url, String shareText, String requestId, ImportCallback callback) {
        sendImport("POST", "/api/place-imports", url, shareText, requestId, callback);
    }

    public void placeImport(String jobId, ImportCallback callback) {
        sendImport("GET", "/api/place-imports/" + jobId, null, null, null, callback);
    }

    /** LINK-IMPORT-003: adds an unmatched candidate as a new place; the result candidate then carries that place. */
    public void addImportPlace(String jobId, int ordinal, AddPlaceCallback callback) {
        final long generation; synchronized (this) { generation = authGeneration; }
        serial(() -> {
            AddPlaceResult result;
            try {
                ProtectedResponse response = protectedResponse("POST", "/api/place-imports/" + jobId + "/candidates/" + ordinal + "/place", new JSONObject(), generation,
                    MAX_PLACE_RESPONSE_BYTES);
                if (response.authEnded()) result = new AddPlaceResult(AddPlaceOutcome.AUTH_ENDED, null);
                else if (response.response().statusCode() == HttpURLConnection.HTTP_OK)
                    result = new AddPlaceResult(AddPlaceOutcome.SUCCESS, ApiJson.parseCandidate(new JSONObject(response.response().body())));
                else {
                    String code = ApiJson.errorCodeValue(response.response());
                    result = new AddPlaceResult("ADDRESS_NOT_FOUND".equals(code) || "ADDRESS_AMBIGUOUS".equals(code) || "PLACE_NAME_MISSING".equals(code)
                        ? AddPlaceOutcome.NOT_LOCATED : AddPlaceOutcome.RETRYABLE_ERROR, null);
                }
            } catch (IOException | JSONException exception) { result = new AddPlaceResult(AddPlaceOutcome.RETRYABLE_ERROR, null); }
            AddPlaceResult delivered = result; main.post(() -> callback.completed(delivered));
        });
    }

    private void sendImport(String method, String path, String url, String shareText, String requestId, ImportCallback callback) {
        final long generation; synchronized (this) { generation = authGeneration; }
        serial(() -> {
            ImportResult result;
            try {
                JSONObject body = url == null ? null : new JSONObject().put("url", url).put("request_id", requestId);
                if (body != null && shareText != null) body.put("text", shareText);
                ProtectedResponse response = protectedResponse(method, path, body, generation, MAX_PLACE_RESPONSE_BYTES);
                result = response.authEnded() ? ImportResult.of(ImportOutcome.AUTH_ENDED) : ApiJson.parseImport(response.response());
            } catch (IOException | JSONException exception) { result = ImportResult.of(ImportOutcome.RETRYABLE_ERROR); }
            ImportResult delivered = result; main.post(() -> callback.completed(delivered));
        });
    }



    public void savePlaceToBasket(String tripId, String placeId, long expectedVersion, String requestId, BasketSaveCallback callback) {
        final long request; final long generation;
        synchronized (this) { request = ++placeGeneration; generation = authGeneration; }
        serial(() -> {
            BasketSaveResult result;
            try {
                JSONObject body = new JSONObject().put("place_id", placeId).put("expected_plan_version", expectedVersion).put("request_id", requestId);
                ProtectedResponse response = protectedResponse("POST", "/api/trips/" + tripId + "/trip-items", body, generation);
                result = response.authEnded() ? BasketSaveResult.authEnded() : ApiJson.parseBasketSave(response.response());
            } catch (IOException | JSONException exception) { result = BasketSaveResult.retryable(); }
            BasketSaveResult delivered = result; main.post(() -> { synchronized (AuthApiClient.this) { if (placeGeneration != request) return; } callback.completed(delivered); });
        });
    }

    public synchronized void cancelPlaceRequests() { placeGeneration++; }

    private void runPlacePageRequest(String path, PlacePageCallback callback) {
        final long request; final long generation;
        synchronized (this) { request = ++placeGeneration; generation = authGeneration; }
        lane("GET", () -> {
            PlacePageResult result;
            try { ProtectedResponse response = protectedResponse("GET", path, null, generation, MAX_PLACE_RESPONSE_BYTES); result = response.authEnded() ? PlacePageResult.authEnded() : ApiJson.parsePlacePage(response.response()); }
            catch (IOException | JSONException exception) { result = PlacePageResult.retryable(); }
            PlacePageResult delivered = result; main.post(() -> { synchronized (AuthApiClient.this) { if (placeGeneration != request) return; } callback.completed(delivered); });
        });
    }

    private void versionedCommand(String method, String path, long expectedVersion, String requestId, CollaborationCallback callback) {
        try { runCollaborationRequest(method, path, new JSONObject().put("expected_plan_version", expectedVersion).put("request_id", requestId), CollaborationPayload.EMPTY, callback); }
        catch (JSONException exception) { postCollaboration(callback, CollaborationResult.retryable()); }
    }
    private void runCollaborationRequest(String method, String path, JSONObject body, CollaborationPayload payload, CollaborationCallback callback) {
        final long request; final long generation;
        synchronized (this) { request = ++collaborationGeneration; generation = authGeneration; }
        lane(method, () -> {
            CollaborationResult result;
            try { ProtectedResponse response = protectedResponse(method, path, body, generation); result = response.authEnded() ? CollaborationResult.authEnded() : ApiJson.parseCollaboration(response.response(), payload); }
            catch (IOException | JSONException exception) { result = CollaborationResult.retryable(); }
            CollaborationResult delivered = result;
            main.post(() -> { synchronized (AuthApiClient.this) { if (collaborationGeneration != request) return; } callback.completed(delivered); });
        });
    }
    private void postCollaboration(CollaborationCallback callback, CollaborationResult result) { main.post(() -> callback.completed(result)); }

    String accessToken() { return accessToken; }

    private void runTripRequest(String method, String path, JSONObject body, boolean requireMetadata, TripCallback callback) {
        final long request;
        final long generation;
        synchronized (this) { request = ++readGeneration; generation = authGeneration; }
        lane(method, () -> {
            TripResult result;
            try {
                ProtectedResponse response = protectedResponse(method, path, body, generation);
                result = response.authEnded() ? TripResult.authEnded() : ApiJson.parseTrip(response.response(), requireMetadata);
            } catch (IOException | JSONException exception) { result = TripResult.retryable(); }
            completeTrip(request, callback, result);
        });
    }

    private void runTripPageRequest(String method, String path, JSONObject body, TripPageCallback callback) {
        final long request;
        final long generation;
        synchronized (this) { request = ++readGeneration; generation = authGeneration; }
        lane(method, () -> {
            TripPageResult result;
            try {
                ProtectedResponse response = protectedResponse(method, path, body, generation);
                result = response.authEnded() ? TripPageResult.authEnded() : ApiJson.parseTripPage(response.response());
            } catch (IOException | JSONException exception) { result = TripPageResult.retryable(); }
            completeTripPage(request, callback, result);
        });
    }

    private interface BearerRequest { Response send(String bearer) throws IOException, JSONException; }
    /** Sends once with the current access token and, on 401, refreshes once and retries; the same rule as JSON requests. */
    private void serial(Runnable task) {
        pendingSerial.incrementAndGet();
        try { executor.execute(() -> { try { task.run(); } finally { pendingSerial.decrementAndGet(); } }); }
        catch (RuntimeException rejected) { pendingSerial.decrementAndGet(); throw rejected; }
    }
    private void lane(String method, Runnable task) {
        if ("GET".equals(method) && pendingSerial.get() == 0) readExecutor.execute(task); else serial(task);
    }
    private ProtectedResponse protectedWith(BearerRequest request, long generation) throws IOException, JSONException {
        String token = currentAccess(generation);
        if (token == null) return new ProtectedResponse(true, null);
        Response response = request.send(token);
        if (response.statusCode() != HttpURLConnection.HTTP_UNAUTHORIZED) return new ProtectedResponse(false, response);
        if (!refreshAccess(generation, token)) return new ProtectedResponse(true, null);
        String renewed = currentAccess(generation);
        if (renewed != null) {
            response = request.send(renewed);
            if (response.statusCode() != HttpURLConnection.HTTP_UNAUTHORIZED) return new ProtectedResponse(false, response);
        }
        clearLocal(generation); return new ProtectedResponse(true, null);
    }
    private ProtectedResponse protectedMultipartResponse(String tripId, CoverUpload upload, long generation) throws IOException, JSONException {
        return protectedWith(bearer -> http.authenticatedMultipartRequest(tripId, upload, bearer), generation);
    }
    private ProtectedResponse protectedImageResponse(String path, int cap, long generation) throws IOException, JSONException {
        return protectedWith(bearer -> http.authenticatedImageRequest(path, cap, bearer), generation);
    }
    private ProtectedResponse protectedResponse(String method, String path, JSONObject body, long generation)
            throws IOException, JSONException {
        return protectedResponse(method, path, body, generation, MAX_RESPONSE_BYTES);
    }

    private ProtectedResponse protectedResponse(String method, String path, JSONObject body, long generation, int responseCap)
            throws IOException, JSONException {
        String token = currentAccess(generation);
        if (token == null) return new ProtectedResponse(true, null);
        Response response = http.authenticatedRequest(method, path, body, token, responseCap);
        if (response.statusCode() != HttpURLConnection.HTTP_UNAUTHORIZED) return new ProtectedResponse(false, response);
        if (!refreshAccess(generation, token)) return new ProtectedResponse(true, null);
        String renewed = currentAccess(generation);
        if (renewed != null) {
            response = http.authenticatedRequest(method, path, body, renewed, responseCap);
            if (response.statusCode() != HttpURLConnection.HTTP_UNAUTHORIZED) return new ProtectedResponse(false, response);
        }
        clearLocal(generation);
        return new ProtectedResponse(true, null);
    }

    /**
     * Rotates the access token with the stored refresh token. False when the session is over (it is cleared when the server refused
     * the refresh token); a transient failure throws instead and keeps the session. Runs only on the API thread, so two refreshes
     * never race with the same rotating refresh token.
     */
    /** Refreshes once for everyone that saw the same expired token; a caller arriving after another thread already refreshed just reuses the new token. */
    private boolean refreshAccess(long generation, String expiredToken) throws IOException {
        synchronized (refreshLock) {
            String current = currentAccess(generation);
            if (current == null) return false;
            if (!current.equals(expiredToken)) return true;
            String refresh = store.read();
            if (refresh == null) { clearLocal(generation); return false; }
            try {
                return accept(tokenRequest("/api/auth/refresh", new JSONObject().put("refresh_token", refresh)), generation);
            } catch (RefreshRejected | JSONException | GeneralSecurityException rejected) {
                clearLocal(generation);
                return false;
            }
        }
    }

    /**
     * AI place recommendations take tens of seconds, so they run on their own thread with a long read timeout instead of holding up
     * every other call on the API thread. A 401 hands the token refresh to the API thread and then retries once here.
     */
    public void recommendPlaces(String tripId, JSONObject body, JsonCallback callback) {
        if (!tripId.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException("Unsupported trip id");
        String path = "/api/trips/" + tripId + "/recommendations";
        final long generation; synchronized (this) { generation = authGeneration; }
        recommendExecutor.execute(() -> recommendAttempt(path, body, generation, true, callback));
    }

    private void recommendAttempt(String path, JSONObject body, long generation, boolean mayRefresh, JsonCallback callback) {
        JsonResult result;
        try {
            String token = currentAccess(generation);
            if (token == null) result = JsonResult.of(JsonOutcome.AUTH_ENDED);
            else {
                Response response = http.openAuthenticated("POST", path, body, token, MAX_RESPONSE_BYTES, RECOMMEND_TIMEOUT_MILLIS, false);
                if (response.statusCode() == HttpURLConnection.HTTP_UNAUTHORIZED && mayRefresh) {
                    serial(() -> {
                        JsonResult ended;
                        try {
                            if (refreshAccess(generation, token)) { recommendExecutor.execute(() -> recommendAttempt(path, body, generation, false, callback)); return; }
                            ended = JsonResult.of(JsonOutcome.AUTH_ENDED);
                        } catch (IOException transientFailure) { ended = JsonResult.of(JsonOutcome.RETRYABLE_ERROR); }
                        JsonResult delivered = ended; main.post(() -> callback.completed(delivered));
                    });
                    return;
                }
                result = response.statusCode() == HttpURLConnection.HTTP_UNAUTHORIZED ? JsonResult.of(JsonOutcome.AUTH_ENDED) : ApiJson.jsonResult(response);
            }
        } catch (IOException | JSONException exception) { result = JsonResult.of(JsonOutcome.RETRYABLE_ERROR); }
        JsonResult delivered = result; main.post(() -> callback.completed(delivered));
    }

    private Tokens tokenRequest(String path, JSONObject body) throws IOException, JSONException {
        Response response = http.request(path, body);
        int status = response.statusCode();
        if (status == HttpURLConnection.HTTP_BAD_REQUEST || status == HttpURLConnection.HTTP_UNAUTHORIZED || status == HttpURLConnection.HTTP_FORBIDDEN)
            throw new RefreshRejected();
        if (status != HttpURLConnection.HTTP_OK) throw new IOException("Authentication request failed");
        return ApiJson.parseTokens(response);
    }

    /** The server answered and refused the token; only this ends the session. Other failures are transient. */
    private static final class RefreshRejected extends IOException {
        RefreshRejected() { super("Authentication rejected"); }
    }


    private void readTripItem(long request, long generation, String tripId, String tripItemId,
            TripItemCallback callback) {
        String token = currentAccess(generation);
        if (token == null) {
            completeRead(request, callback, TripItemResult.authEnded());
            return;
        }
        try {
            Response response = http.get("/api/trips/" + tripId + "/trip-items/" + tripItemId, token);
            if (response.statusCode() == HttpURLConnection.HTTP_UNAUTHORIZED) {
                String refresh = store.read();
                if (refresh == null) {
                    clearLocal(generation);
                    completeRead(request, callback, TripItemResult.authEnded());
                    return;
                }
                Tokens tokens;
                try {
                    tokens = tokenRequest("/api/auth/refresh", new JSONObject().put("refresh_token", refresh));
                    if (!accept(tokens, generation)) return;
                } catch (RefreshRejected | JSONException | GeneralSecurityException rejected) {
                    clearLocal(generation);
                    completeRead(request, callback, TripItemResult.authEnded());
                    return;
                }
                response = http.get("/api/trips/" + tripId + "/trip-items/" + tripItemId, tokens.accessToken());
                if (response.statusCode() == HttpURLConnection.HTTP_UNAUTHORIZED) {
                    clearLocal(generation);
                    completeRead(request, callback, TripItemResult.authEnded());
                    return;
                }
            }
            completeRead(request, callback, ApiJson.parseTripItem(response));
        } catch (IOException | JSONException ignored) {
            if (currentAuth(generation)) completeRead(request, callback, TripItemResult.retryable());
        }
    }























    public void setImageDiskCache(File directory) { imageDiskDir = directory; }

    private volatile File screenDiskDir;
    public void setScreenCache(File directory) { screenDiskDir = directory; }

    /** Only public first pages are kept, and only for the current session: the folder is wiped with the session. */
    private static boolean screenCacheable(String path) {
        if (path.contains("cursor=")) return false;
        return path.startsWith("/api/posts?") || path.equals("/api/me/profile")
            || path.matches("/api/users/[0-9a-f-]{36}/(profile|posts\\?.*)");
    }

    /** Delivers the saved response of a GET for the current session, or nothing when there is none. */
    public void cachedJson(String path, JsonCallback callback) {
        final long generation; synchronized (this) { generation = authGeneration; }
        File directory = screenDiskDir;
        if (directory == null || !screenCacheable(path)) return;
        imageExecutor.execute(() -> {
            if (currentAccess(generation) == null) return;
            File file = new File(directory, diskName(path));
            if (!file.isFile()) return;
            JSONObject body;
            try { body = new JSONObject(new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)); }
            catch (IOException | JSONException unreadable) { file.delete(); return; }
            main.post(() -> { if (currentAuth(generation)) callback.completed(new JsonResult(JsonOutcome.SUCCESS, 200, null, body)); });
        });
    }

    private void storeScreen(String path, JSONObject body, long generation) {
        File directory = screenDiskDir;
        if (directory == null || body == null || !screenCacheable(path)) return;
        imageExecutor.execute(() -> {
            if (!currentAuth(generation)) return;
            if (!directory.isDirectory() && !directory.mkdirs()) return;
            try { java.nio.file.Files.write(new File(directory, diskName(path)).toPath(), body.toString().getBytes(StandardCharsets.UTF_8)); }
            catch (IOException ignored) { }
        });
    }
    private byte[] cachedBytes(String key) {
        byte[] bytes = imageBytes.get(key);
        File directory = imageDiskDir;
        if (bytes != null || directory == null) return bytes;
        File file = new File(directory, diskName(key));
        if (!file.isFile()) return null;
        try { bytes = java.nio.file.Files.readAllBytes(file.toPath()); } catch (IOException unreadable) { file.delete(); return null; }
        file.setLastModified(System.currentTimeMillis());
        imageBytes.put(key, bytes);
        return bytes;
    }
    private void storeBytes(String key, byte[] bytes, long generation) {
        imageBytes.put(key, bytes);
        File directory = imageDiskDir;
        if (directory == null || (!directory.isDirectory() && !directory.mkdirs())) return;
        File target = new File(directory, diskName(key));
        try {
            File part = File.createTempFile("image", ".part", directory);
            java.nio.file.Files.write(part.toPath(), bytes);
            if (!part.renameTo(target)) { part.delete(); return; }
        } catch (IOException full) { return; }
        if (!currentAuth(generation)) { target.delete(); return; }
        trimImageDisk(directory);
    }
    private static void trimImageDisk(File directory) {
        File[] files = directory.listFiles();
        if (files == null) return;
        long total = 0; for (File file : files) total += file.length();
        if (total <= DISK_CACHE_MAX_BYTES) return;
        java.util.Arrays.sort(files, java.util.Comparator.comparingLong(File::lastModified));
        for (File file : files) { if (total <= DISK_CACHE_TRIM_TO_BYTES) break; total -= file.length(); file.delete(); }
    }
    private void wipeImageDisk() {
        for (File directory : new File[] {imageDiskDir, screenDiskDir}) {
            if (directory == null) continue;
            imageExecutor.execute(() -> { File[] files = directory.listFiles(); if (files != null) for (File file : files) file.delete(); });
        }
    }
    private static String diskName(String key) {
        try { byte[] digest = java.security.MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)); StringBuilder name = new StringBuilder(); for (byte value : digest) name.append(String.format(java.util.Locale.ROOT, "%02x", value)); return name.toString(); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    public interface PreviewsCallback { void completed(java.util.Map<String, Bitmap> previews); }
    /** Small map pictures for many records: cached ones come from memory or disk, the rest in requests of at most 50 instead of one per record. */
    public void recordPreviews(List<String> recordIds, PreviewsCallback callback) {
        final long generation; synchronized (this) { generation = authGeneration; }
        imageExecutor.execute(() -> {
            java.util.Map<String, Bitmap> found = new java.util.LinkedHashMap<>();
            List<String> missing = new java.util.ArrayList<>();
            for (String id : recordIds) {
                byte[] cached = cachedBytes("preview:" + id);
                Bitmap bitmap = cached == null ? null : decodeBounded(cached, 256);
                if (bitmap != null) found.put(id, bitmap); else missing.add(id);
            }
            for (int start = 0; start < missing.size() && currentAuth(generation); start += 50) {
                List<String> chunk = missing.subList(start, Math.min(missing.size(), start + 50));
                try {
                    ProtectedResponse response = protectedResponse("GET", "/api/records/previews?ids=" + String.join(",", chunk), null, generation, 2 * 1024 * 1024);
                    if (response.authEnded() || response.response().statusCode() != HttpURLConnection.HTTP_OK) break;
                    JSONObject previews = new JSONObject(response.response().body()).optJSONObject("previews");
                    if (previews == null) break;
                    for (String id : chunk) {
                        String encoded = previews.optString(id, "");
                        if (encoded.isEmpty()) continue;
                        byte[] bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT);
                        Bitmap bitmap = decodeBounded(bytes, 256);
                        if (bitmap == null) continue;
                        if (currentAuth(generation)) storeBytes("preview:" + id, bytes, generation);
                        found.put(id, bitmap);
                    }
                } catch (IOException | JSONException | IllegalArgumentException failed) { break; }
            }
            main.post(() -> callback.completed(found));
        });
    }

    /** Keeps the encoded bytes of a decoded image for this account only; a sign-out in between drops them. */
    private CoverImageResult cacheImage(String cacheKey, Response response, CoverImageResult result, long generation) {
        if (cacheKey != null && result.outcome() == CoverImageOutcome.CONTENT && currentAuth(generation)) storeBytes(cacheKey, response.bytes(), generation);
        return result;
    }
    private static CoverImageResult parseCoverImage(Response response, int cap) {
        if (response.statusCode() == HttpURLConnection.HTTP_NOT_FOUND) return CoverImageResult.missing();
        if (response.statusCode() != HttpURLConnection.HTTP_OK || response.bytes() == null || response.bytes().length < 1 || response.bytes().length > cap) return CoverImageResult.error();
        Bitmap bitmap = decodeBounded(response.bytes(), 1024);
        return bitmap == null ? CoverImageResult.error() : CoverImageResult.content(bitmap);
    }
    public static Bitmap decodeBounded(byte[] bytes, int maxEdge) {
        BitmapFactory.Options bounds = new BitmapFactory.Options(); bounds.inJustDecodeBounds = true; BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth < 1 || bounds.outHeight < 1) return null;
        int sample = 1; while (bounds.outWidth / sample > maxEdge || bounds.outHeight / sample > maxEdge) sample *= 2;
        BitmapFactory.Options decode = new BitmapFactory.Options(); decode.inSampleSize = sample; decode.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, decode);
    }

    private synchronized boolean accept(Tokens tokens, long generation) throws GeneralSecurityException {
        if (authGeneration != generation) return false;
        store.write(tokens.refreshToken());
        if (authGeneration != generation) {
            store.clear();
            return false;
        }
        accessToken = tokens.accessToken();
        if (tokens.newAccount()) welcomePending = true;
        return true;
    }

    /** Memory only, for this session: a social sign-in just created the account, so the names should be checked once. */
    private boolean welcomePending;

    /** True once after a social sign-in created the account; reading it clears it. */
    public synchronized boolean takeWelcome() {
        boolean pending = welcomePending;
        welcomePending = false;
        return pending;
    }

    private synchronized String currentAccess(long generation) {
        return authGeneration == generation ? accessToken : null;
    }

    private synchronized boolean currentAuth(long generation) { return authGeneration == generation; }

    private synchronized void clearLocal(long generation) {
        if (authGeneration != generation) return;
        authGeneration++; imageBytes.evictAll(); avatars.evictAll(); wipeImageDisk();
        accessToken = null; welcomePending = false;
        store.clear();
        notifySessionCleared();
    }

    private synchronized void clearLocalUnconditionally() {
        imageBytes.evictAll(); avatars.evictAll(); wipeImageDisk();
        accessToken = null; welcomePending = false;
        store.clear();
        notifySessionCleared();
    }

    private volatile Runnable sessionClearedListener;

    /** Runs off the main thread whenever this device's session is erased (logout, expiry, deletion), for data kept outside this client. */
    public void setSessionClearedListener(Runnable listener) { sessionClearedListener = listener; }

    private void notifySessionCleared() {
        Runnable listener = sessionClearedListener;
        if (listener != null) imageExecutor.execute(listener);
    }

    private void completeCover(long request, CoverCallback callback, CoverResult result) { main.post(() -> { synchronized (AuthApiClient.this) { if (coverGeneration != request) return; } callback.completed(result); }); }
    private void completeCoverImage(long request, CoverImageCallback callback, CoverImageResult result) { main.post(() -> { synchronized (AuthApiClient.this) { if (coverGeneration != request) { if (result.bitmap() != null) result.bitmap().recycle(); return; } } callback.completed(result); }); }
    private void completeTrip(long request, TripCallback callback, TripResult result) {
        main.post(() -> { synchronized (AuthApiClient.this) { if (readGeneration != request) return; } callback.completed(result); });
    }

    private void completeTripPage(long request, TripPageCallback callback, TripPageResult result) {
        main.post(() -> { synchronized (AuthApiClient.this) { if (readGeneration != request) return; } callback.completed(result); });
    }

    private void completeBasket(long request, BasketCallback callback, BasketResult result) {
        main.post(() -> { synchronized (AuthApiClient.this) { if (readGeneration != request) return; } callback.completed(result); });
    }

    private void completeRead(long request, TripItemCallback callback, TripItemResult result) {
        main.post(() -> {
            synchronized (AuthApiClient.this) {
                if (readGeneration != request) return;
            }
            callback.completed(result);
        });
    }

    private void completeNativeAuth(long generation, AuthStateMachine.AuthCallback callback,
            boolean succeeded, String errorCode) {
        main.post(() -> {
            synchronized (AuthApiClient.this) {
                if (authGeneration != generation) return;
            }
            callback.completed(succeeded, succeeded ? null : errorCode);
        });
    }

    private void complete(AuthStateMachine.CompletionCallback callback, boolean succeeded) {
        main.post(() -> callback.completed(succeeded));
    }

    @Override public void close() {
        synchronized (this) {
            authGeneration++; imageBytes.evictAll(); avatars.evictAll(); wipeImageDisk();
            readGeneration++;
            collaborationGeneration++;
            placeGeneration++;
            accessToken = null;
        }
        HttpURLConnection connection = http.activeConnection;
        if (connection != null) connection.disconnect();
        executor.shutdownNow();
    }

    public interface TripItemCallback { void completed(TripItemResult result); }
    public interface CollaborationCallback { void completed(CollaborationResult result); }
    public interface CoverCallback { void completed(CoverResult result); }
    public interface CoverImageCallback { void completed(CoverImageResult result); }
    public interface TripCallback { void completed(TripResult result); }
    public interface TripPageCallback { void completed(TripPageResult result); }
    public interface DisplayNameCallback { void completed(String displayName); }
    public interface BasketCallback { void completed(BasketResult result); }
    public interface PlacePageCallback { void completed(PlacePageResult result); }
    public interface PlaceCallback { void completed(PlaceResult result); }
    public interface BasketSaveCallback { void completed(BasketSaveResult result); }

    public enum PlaceOutcome { SUCCESS, NOT_FOUND, INVALID_CURSOR, RETRYABLE_ERROR, AUTH_ENDED }
    public record Place(String placeId, String name, String category, String regionLabel, String address,
            String roadAddress, String description, Double latitude, Double longitude, String imageUrl, String imageSource, String imageLink, Integer distanceMeters,
            PlaceInfo info) {}
    public record PlaceInfo(String overview, String hours, String closed, String fee, String contact, String homepage, String period) {}
    public record PlacePage(List<Place> items, String nextCursor) {}
    public record PlacePageResult(PlaceOutcome outcome, PlacePage page) {
        static PlacePageResult success(PlacePage page) { return new PlacePageResult(PlaceOutcome.SUCCESS, page); }
        static PlacePageResult invalidCursor() { return new PlacePageResult(PlaceOutcome.INVALID_CURSOR, null); }
        static PlacePageResult retryable() { return new PlacePageResult(PlaceOutcome.RETRYABLE_ERROR, null); }
        static PlacePageResult authEnded() { return new PlacePageResult(PlaceOutcome.AUTH_ENDED, null); }
    }
    public record PlaceResult(PlaceOutcome outcome, Place place) {
        static PlaceResult success(Place place) { return new PlaceResult(PlaceOutcome.SUCCESS, place); }
        static PlaceResult notFound() { return new PlaceResult(PlaceOutcome.NOT_FOUND, null); }
        static PlaceResult retryable() { return new PlaceResult(PlaceOutcome.RETRYABLE_ERROR, null); }
        static PlaceResult authEnded() { return new PlaceResult(PlaceOutcome.AUTH_ENDED, null); }
    }
    public enum BasketSaveOutcome { CREATED, ALREADY_EXISTS, VERSION_CONFLICT, TRIP_ENDED, TRIP_INACCESSIBLE, RETRYABLE_ERROR, AUTH_ENDED }
    public enum JsonOutcome { SUCCESS, NO_CONTENT, REJECTED, RETRYABLE_ERROR, AUTH_ENDED }
    public record JsonResult(JsonOutcome outcome, int status, String errorCode, JSONObject body) { static JsonResult of(JsonOutcome outcome) { return new JsonResult(outcome, 0, null, null); } }
    public interface JsonCallback { void completed(JsonResult result); }
    public interface BytesCallback { void completed(byte[] bytes); }
    public enum ImportOutcome { SUCCESS, UNSUPPORTED_LINK, BUSY, NOT_FOUND, RETRYABLE_ERROR, AUTH_ENDED }
    public record ImportCandidate(int ordinal, String name, String address, String matchStatus, Place place) {}
    public enum AddPlaceOutcome { SUCCESS, NOT_LOCATED, RETRYABLE_ERROR, AUTH_ENDED }
    public record AddPlaceResult(AddPlaceOutcome outcome, ImportCandidate candidate) {}
    public interface AddPlaceCallback { void completed(AddPlaceResult result); }
    public record ImportJob(String jobId, String status, String failureCode, List<ImportCandidate> candidates) {}
    public record ImportResult(ImportOutcome outcome, ImportJob job) { static ImportResult of(ImportOutcome outcome) { return new ImportResult(outcome, null); } }
    public interface ImportCallback { void completed(ImportResult result); }
    public record BasketSave(String tripItemId, String placeId, long planVersion) {}
    public record BasketSaveResult(BasketSaveOutcome outcome, BasketSave saved) {
        static BasketSaveResult created(BasketSave saved) { return new BasketSaveResult(BasketSaveOutcome.CREATED, saved); }
        static BasketSaveResult alreadyExists(BasketSave saved) { return new BasketSaveResult(BasketSaveOutcome.ALREADY_EXISTS, saved); }
        static BasketSaveResult versionConflict() { return new BasketSaveResult(BasketSaveOutcome.VERSION_CONFLICT, null); }
        static BasketSaveResult tripEnded() { return new BasketSaveResult(BasketSaveOutcome.TRIP_ENDED, null); }
        static BasketSaveResult tripInaccessible() { return new BasketSaveResult(BasketSaveOutcome.TRIP_INACCESSIBLE, null); }
        static BasketSaveResult retryable() { return new BasketSaveResult(BasketSaveOutcome.RETRYABLE_ERROR, null); }
        static BasketSaveResult authEnded() { return new BasketSaveResult(BasketSaveOutcome.AUTH_ENDED, null); }
    }

    public enum TripOutcome { SUCCESS, TRIP_NOT_FOUND, INVALID_REQUEST, INVALID_CURSOR, REQUEST_ID_REUSED, RETRYABLE_ERROR, AUTH_ENDED }
    public enum CollaborationOutcome { SUCCESS, INVALID_CURSOR, TRIP_NOT_FOUND, INVITATION_UNUSABLE, ADMIN_REQUIRED, ADMIN_CANNOT_LEAVE, FORBIDDEN, VERSION_CONFLICT, DATE_RANGE_CONFLICT, LAST_ADMIN_REQUIRED, REQUEST_ID_REUSED, RETRYABLE_ERROR, AUTH_ENDED }
    public record TripUpdateRequest(String name, String regionLabel, String startDate, String endDate, long expectedPlanVersion, String requestId) {}
    public record Member(String memberUserId, String role, String memberLabel, boolean self) {}
    public record MemberPage(String tripId, long planVersion, long memberCount, List<Member> items, String nextCursor) {}
    public record CollaborationResult(CollaborationOutcome outcome, Trip trip, MemberPage members, Member member, String inviteUri, String joinedTripId) {
        static CollaborationResult success(Trip trip, MemberPage members, Member member, String inviteUri) { return new CollaborationResult(CollaborationOutcome.SUCCESS, trip, members, member, inviteUri, null); }
        static CollaborationResult joined(String tripId) { return new CollaborationResult(CollaborationOutcome.SUCCESS, null, null, null, null, tripId); }
        static CollaborationResult invalidCursor() { return new CollaborationResult(CollaborationOutcome.INVALID_CURSOR, null, null, null, null, null); }
        static CollaborationResult tripNotFound() { return new CollaborationResult(CollaborationOutcome.TRIP_NOT_FOUND, null, null, null, null, null); }
        static CollaborationResult invitationUnusable() { return new CollaborationResult(CollaborationOutcome.INVITATION_UNUSABLE, null, null, null, null, null); }
        static CollaborationResult adminRequired() { return new CollaborationResult(CollaborationOutcome.ADMIN_REQUIRED, null, null, null, null, null); }
        static CollaborationResult adminCannotLeave() { return new CollaborationResult(CollaborationOutcome.ADMIN_CANNOT_LEAVE, null, null, null, null, null); }
        static CollaborationResult forbidden() { return new CollaborationResult(CollaborationOutcome.FORBIDDEN, null, null, null, null, null); }
        static CollaborationResult versionConflict() { return new CollaborationResult(CollaborationOutcome.VERSION_CONFLICT, null, null, null, null, null); }
        static CollaborationResult dateRangeConflict() { return new CollaborationResult(CollaborationOutcome.DATE_RANGE_CONFLICT, null, null, null, null, null); }
        static CollaborationResult lastAdminRequired() { return new CollaborationResult(CollaborationOutcome.LAST_ADMIN_REQUIRED, null, null, null, null, null); }
        static CollaborationResult requestIdReused() { return new CollaborationResult(CollaborationOutcome.REQUEST_ID_REUSED, null, null, null, null, null); }
        static CollaborationResult retryable() { return new CollaborationResult(CollaborationOutcome.RETRYABLE_ERROR, null, null, null, null, null); }
        static CollaborationResult authEnded() { return new CollaborationResult(CollaborationOutcome.AUTH_ENDED, null, null, null, null, null); }
    }
    enum CollaborationPayload { TRIP, MEMBERS, MEMBER_COMMAND, INVITATION, JOIN, EMPTY }
    public enum BasketOutcome { SUCCESS, TRIP_NOT_FOUND, INVALID_CURSOR, VERSION_CONFLICT, RETRYABLE_ERROR, AUTH_ENDED }
    public record TripCreateRequest(String name, String regionLabel, String startDate, String endDate, String requestId) {}
    public record Cover(String coverId, long byteSize, int width, int height, long thumbnailByteSize, int thumbnailWidth, int thumbnailHeight, String filePath, String thumbnailPath) {}
    public record CoverUpload(File file, String mediaType, long expectedPlanVersion, String requestId) {}
    public enum CoverOutcome { SUCCESS, MISSING, VERSION_CONFLICT, RETRYABLE_ERROR, AUTH_ENDED }
    public record CoverResult(CoverOutcome outcome, Cover cover, long planVersion) { static CoverResult success(Cover cover, long version) { return new CoverResult(CoverOutcome.SUCCESS, cover, version); } static CoverResult missing() { return new CoverResult(CoverOutcome.MISSING, null, -1); } static CoverResult versionConflict() { return new CoverResult(CoverOutcome.VERSION_CONFLICT, null, -1); } static CoverResult retryable() { return new CoverResult(CoverOutcome.RETRYABLE_ERROR, null, -1); } static CoverResult authEnded() { return new CoverResult(CoverOutcome.AUTH_ENDED, null, -1); } }
    public enum CoverImageOutcome { CONTENT, MISSING, ERROR, AUTH_ENDED }
    public record CoverImageResult(CoverImageOutcome outcome, Bitmap bitmap) { static CoverImageResult content(Bitmap value) { return new CoverImageResult(CoverImageOutcome.CONTENT, value); } static CoverImageResult missing() { return new CoverImageResult(CoverImageOutcome.MISSING, null); } static CoverImageResult error() { return new CoverImageResult(CoverImageOutcome.ERROR, null); } static CoverImageResult authEnded() { return new CoverImageResult(CoverImageOutcome.AUTH_ENDED, null); } }
    public record Trip(String tripId, String name, String regionLabel, String startDate, String endDate,
            String status, String role, long memberCount, long planVersion, Cover cover) {}
    public record TripPage(String asOfDate, List<Trip> items, String nextCursor) {}
    public record BasketItem(String tripItemId, String placeId, String createdAt, String placeName, Double latitude, Double longitude) {}
    public record BasketPage(String tripId, long planVersion, List<BasketItem> items, String nextCursor) {}
    public record TripResult(TripOutcome outcome, Trip trip) {
        static TripResult success(Trip trip) { return new TripResult(TripOutcome.SUCCESS, trip); }
        static TripResult tripNotFound() { return new TripResult(TripOutcome.TRIP_NOT_FOUND, null); }
        static TripResult invalidRequest() { return new TripResult(TripOutcome.INVALID_REQUEST, null); }
        static TripResult requestIdReused() { return new TripResult(TripOutcome.REQUEST_ID_REUSED, null); }
        static TripResult retryable() { return new TripResult(TripOutcome.RETRYABLE_ERROR, null); }
        static TripResult authEnded() { return new TripResult(TripOutcome.AUTH_ENDED, null); }
    }
    public record TripPageResult(TripOutcome outcome, TripPage page) {
        static TripPageResult success(TripPage page) { return new TripPageResult(TripOutcome.SUCCESS, page); }
        static TripPageResult invalidCursor() { return new TripPageResult(TripOutcome.INVALID_CURSOR, null); }
        static TripPageResult retryable() { return new TripPageResult(TripOutcome.RETRYABLE_ERROR, null); }
        static TripPageResult authEnded() { return new TripPageResult(TripOutcome.AUTH_ENDED, null); }
    }
    public record BasketResult(BasketOutcome outcome, BasketPage page) {
        static BasketResult success(BasketPage page) { return new BasketResult(BasketOutcome.SUCCESS, page); }
        static BasketResult tripNotFound() { return new BasketResult(BasketOutcome.TRIP_NOT_FOUND, null); }
        static BasketResult invalidCursor() { return new BasketResult(BasketOutcome.INVALID_CURSOR, null); }
        static BasketResult versionConflict() { return new BasketResult(BasketOutcome.VERSION_CONFLICT, null); }
        static BasketResult retryable() { return new BasketResult(BasketOutcome.RETRYABLE_ERROR, null); }
        static BasketResult authEnded() { return new BasketResult(BasketOutcome.AUTH_ENDED, null); }
    }

    public enum TripItemOutcome { SUCCESS, TRIP_NOT_FOUND, ITEM_NOT_FOUND, RETRYABLE_ERROR, AUTH_ENDED }

    public record TripItem(String tripItemId, String placeId, String state, String scheduleDate,
            Long sortOrder, long planVersion) {}

    public record TripItemResult(TripItemOutcome outcome, TripItem item) {
        static TripItemResult success(TripItem item) { return new TripItemResult(TripItemOutcome.SUCCESS, item); }
        static TripItemResult tripNotFound() { return new TripItemResult(TripItemOutcome.TRIP_NOT_FOUND, null); }
        static TripItemResult itemNotFound() { return new TripItemResult(TripItemOutcome.ITEM_NOT_FOUND, null); }
        static TripItemResult retryable() { return new TripItemResult(TripItemOutcome.RETRYABLE_ERROR, null); }
        static TripItemResult authEnded() { return new TripItemResult(TripItemOutcome.AUTH_ENDED, null); }
    }

    record Tokens(String accessToken, String refreshToken, boolean newAccount) {}
    record Response(int statusCode, String body, byte[] bytes) { Response(int statusCode, String body) { this(statusCode, body, null); } }
    private record ProtectedResponse(boolean authEnded, Response response) {}
}
