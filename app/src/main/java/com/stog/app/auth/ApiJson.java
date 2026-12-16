package com.stog.app.auth;

import org.json.JSONException;
import org.json.JSONObject;
import java.net.HttpURLConnection;
import java.net.URI;
import java.text.ParsePosition;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;
import com.stog.app.auth.AuthApiClient.*;

/** C5: turns {@link AuthApiClient} server responses into its result records. Pure functions; no client state. */
final class ApiJson {
    private ApiJson() {}

    static JsonResult jsonResult(Response response) throws JSONException {
        int status = response.statusCode();
        if (status == HttpURLConnection.HTTP_NO_CONTENT) return new JsonResult(JsonOutcome.NO_CONTENT, status, null, null);
        if (status >= 200 && status < 300) return new JsonResult(JsonOutcome.SUCCESS, status, null, new JSONObject(response.body()));
        if (status >= 500 || status == 408 || status == 429) return new JsonResult(JsonOutcome.RETRYABLE_ERROR, status, errorCodeValue(response), null);
        return new JsonResult(JsonOutcome.REJECTED, status, errorCodeValue(response), null);
    }
    static ImportResult parseImport(Response response) throws JSONException {
        int status = response.statusCode();
        if (status == HttpURLConnection.HTTP_BAD_REQUEST && "UNSUPPORTED_LINK".equals(errorCodeValue(response))) return ImportResult.of(ImportOutcome.UNSUPPORTED_LINK);
        if (status == 429) return ImportResult.of(ImportOutcome.BUSY);
        if (status == HttpURLConnection.HTTP_NOT_FOUND) return ImportResult.of(ImportOutcome.NOT_FOUND);
        if (status != HttpURLConnection.HTTP_OK && status != HttpURLConnection.HTTP_ACCEPTED) return ImportResult.of(ImportOutcome.RETRYABLE_ERROR);
        JSONObject json = new JSONObject(response.body());
        String jobStatus = requiredString(json, "status");
        if (!java.util.Set.of("QUEUED", "RUNNING", "DONE", "FAILED").contains(jobStatus)) throw new JSONException("Invalid import status");
        List<ImportCandidate> candidates = new ArrayList<>();
        org.json.JSONArray array = json.getJSONArray("candidates");
        for (int index = 0; index < array.length() && index < 10; index++) candidates.add(parseCandidate(array.getJSONObject(index)));
        return new ImportResult(ImportOutcome.SUCCESS, new ImportJob(canonicalUuid(requiredString(json, "job_id")), jobStatus, optionalString(json, "failure_code"), candidates));
    }
    static ImportCandidate parseCandidate(JSONObject item) throws JSONException {
        String match = requiredString(item, "match_status");
        if (!java.util.Set.of("MATCHED", "AMBIGUOUS", "UNMATCHED").contains(match)) throw new JSONException("Invalid match status");
        int ordinal = item.getInt("ordinal");
        if (ordinal < 0 || ordinal >= 10) throw new JSONException("Invalid ordinal");
        Place place = null;
        if (item.has("place") && !item.isNull("place")) {
            JSONObject summary = item.getJSONObject("place");
            place = new Place(canonicalUuid(requiredString(summary, "place_id")), requiredString(summary, "name"), optionalString(summary, "category"),
                optionalString(summary, "region_label"), optionalString(summary, "address"), null, null, null, null, optionalString(summary, "image_url"), null, null, null, null);
        }
        return new ImportCandidate(ordinal, optionalString(item, "name"), requiredString(item, "address"), match, place);
    }
    static Tokens parseTokens(Response response) throws JSONException {
        JSONObject json = new JSONObject(response.body());
        if (!"Bearer".equals(json.getString("token_type"))) throw new JSONException("Unexpected token type");
        String access = json.getString("access_token");
        String refresh = json.getString("refresh_token");
        long accessExpiry = json.getLong("access_expires_in");
        long refreshExpiry = json.getLong("refresh_expires_in");
        if (access.isBlank() || refresh.isBlank() || access.length() > 4096 || refresh.length() > 4096
                || accessExpiry <= 0 || refreshExpiry <= 0) throw new JSONException("Invalid token response");
        return new Tokens(access, refresh, json.optBoolean("new_account", false));
    }
    static TripItemResult parseTripItem(Response response) throws JSONException {
        if (response.statusCode() == HttpURLConnection.HTTP_OK) {
            JSONObject json = new JSONObject(response.body());
            if (json.length() != 6 || !json.has("trip_item_id") || !json.has("place_id")
                    || !json.has("state") || !json.has("schedule_date") || !json.has("sort_order")
                    || !json.has("plan_version")) throw new JSONException("Unexpected TripItem response");
            String tripItemId = canonicalUuid(json.getString("trip_item_id"));
            String placeId = canonicalUuid(json.getString("place_id"));
            String state = json.getString("state");
            String scheduleDate = json.isNull("schedule_date") ? null : validIsoDate(json.getString("schedule_date"));
            Long sortOrder = json.isNull("sort_order") ? null : strictLong(json.get("sort_order"));
            long planVersion = strictLong(json.get("plan_version"));
            boolean basket = "BASKET".equals(state) && scheduleDate == null && sortOrder == null;
            boolean scheduled = "SCHEDULED".equals(state) && scheduleDate != null
                && sortOrder != null && sortOrder > 0;
            if (planVersion < 0 || !(basket || scheduled)) throw new JSONException("Invalid TripItem response");
            return TripItemResult.success(new TripItem(tripItemId, placeId, state, scheduleDate, sortOrder, planVersion));
        }
        if (response.statusCode() == HttpURLConnection.HTTP_NOT_FOUND) {
            JSONObject root = new JSONObject(response.body());
            JSONObject error = root.getJSONObject("error");
            String code = error.getString("code");
            if ("TRIP_NOT_FOUND_OR_NOT_ACCESSIBLE".equals(code)) return TripItemResult.tripNotFound();
            if ("TRIP_ITEM_NOT_FOUND".equals(code)) return TripItemResult.itemNotFound();
        }
        return TripItemResult.retryable();
    }
    static CollaborationResult parseCollaboration(Response response, CollaborationPayload payload) throws JSONException {
        if (response.statusCode() == HttpURLConnection.HTTP_OK || response.statusCode() == HttpURLConnection.HTTP_CREATED || response.statusCode() == HttpURLConnection.HTTP_NO_CONTENT) {
            if (payload == CollaborationPayload.EMPTY) return CollaborationResult.success(null, null, null, null);
            JSONObject json = new JSONObject(response.body());
            if (payload == CollaborationPayload.MEMBER_COMMAND) {
                if (json.length() != 4 || !("UPDATED".equals(requiredString(json, "result")) || "UNCHANGED".equals(requiredString(json, "result")))
                        || !("ADMIN".equals(requiredString(json, "role")) || "MEMBER".equals(requiredString(json, "role")))
                        || strictLong(json.get("plan_version")) < 0) throw new JSONException("Invalid member command response");
                return CollaborationResult.success(null, null, null, null);
            }
            if (payload == CollaborationPayload.TRIP) return CollaborationResult.success(parseTripObject(json, true, true), null, null, null);
            if (payload == CollaborationPayload.MEMBERS) return CollaborationResult.success(null, parseMemberPage(json), null, null);
            if (payload == CollaborationPayload.INVITATION) {
                if (json.length() != 3 || !"ISSUED".equals(requiredString(json, "result")) || !json.has("invite_uri") || !json.has("expires_at")) throw new JSONException("Invalid invitation response");
                String uri = requiredString(json, "invite_uri"); if (com.stog.app.trip.InvitationInput.parse(uri) == null) throw new JSONException("Invalid invitation URI");
                return CollaborationResult.success(null, null, null, uri);
            }
            if (payload == CollaborationPayload.JOIN) {
                String result = requiredString(json, "result"); String role = requiredString(json, "role");
                if (json.length() != 5 || !("JOINED".equals(result) || "ALREADY_MEMBER".equals(result)) || !("MEMBER".equals(role) || "ADMIN".equals(role))
                        || strictLong(json.get("plan_version")) < 0 || !json.has("trip_id") || !json.has("member_label")) throw new JSONException("Invalid join response");
                String joinedTrip = canonicalUuid(requiredString(json, "trip_id"));
                if (!json.isNull("member_label")) requiredString(json, "member_label");
                return CollaborationResult.joined(joinedTrip);
            }
        }
        String code = errorCodeValue(response);
        if (response.statusCode() == HttpURLConnection.HTTP_BAD_REQUEST && "INVALID_CURSOR".equals(code)) return CollaborationResult.invalidCursor();
        if (response.statusCode() == HttpURLConnection.HTTP_NOT_FOUND) return "INVITATION_NOT_FOUND_OR_NOT_USABLE".equals(code) ? CollaborationResult.invitationUnusable() : CollaborationResult.tripNotFound();
        if (response.statusCode() == HttpURLConnection.HTTP_FORBIDDEN) return "ADMIN_REQUIRED".equals(code) ? CollaborationResult.adminRequired() : "ADMIN_CANNOT_LEAVE".equals(code) ? CollaborationResult.adminCannotLeave() : CollaborationResult.forbidden();
        if (response.statusCode() == HttpURLConnection.HTTP_CONFLICT) {
            if ("PLAN_VERSION_CONFLICT".equals(code)) return CollaborationResult.versionConflict();
            if ("TRIP_DATE_RANGE_CONFLICT".equals(code)) return CollaborationResult.dateRangeConflict();
            if ("LAST_ADMIN_REQUIRED".equals(code)) return CollaborationResult.lastAdminRequired();
            if ("REQUEST_ID_REUSED".equals(code)) return CollaborationResult.requestIdReused();
        }
        return CollaborationResult.retryable();
    }
    static MemberPage parseMemberPage(JSONObject root) throws JSONException {
        if (root.length() != 5 || !root.has("trip_id") || !root.has("plan_version") || !root.has("member_count") || !root.has("items") || !root.has("next_cursor")) throw new JSONException("Invalid members response");
        long version = strictLong(root.get("plan_version")); long count = strictLong(root.get("member_count")); if (version < 0 || count < 1) throw new JSONException("Invalid member page");
        org.json.JSONArray array = root.getJSONArray("items"); List<Member> members = new ArrayList<>();
        for (int index = 0; index < array.length(); index++) {
            JSONObject item = array.getJSONObject(index); if (item.length() != 4 || !item.has("member_user_id") || !item.has("role") || !item.has("member_label") || !item.has("is_self")) throw new JSONException("Invalid member");
            String role = requiredString(item, "role"); if (!("ADMIN".equals(role) || "MEMBER".equals(role)) || !(item.get("is_self") instanceof Boolean)) throw new JSONException("Invalid member");
            members.add(new Member(canonicalUuid(requiredString(item, "member_user_id")), role, optionalString(item, "member_label"), item.getBoolean("is_self")));
        }
        return new MemberPage(canonicalUuid(requiredString(root, "trip_id")), version, count, members, optionalString(root, "next_cursor"));
    }
    static TripPageResult parseTripPage(Response response) throws JSONException {
        if (response.statusCode() == HttpURLConnection.HTTP_BAD_REQUEST && errorCode(response, "INVALID_CURSOR")) {
            return TripPageResult.invalidCursor();
        }
        if (response.statusCode() != HttpURLConnection.HTTP_OK) return TripPageResult.retryable();
        JSONObject root = new JSONObject(response.body());
        if (root.length() != 3 || !root.has("as_of_date") || !root.has("items") || !root.has("next_cursor")) {
            throw new JSONException("Unexpected trip list response");
        }
        List<Trip> trips = new ArrayList<>();
        org.json.JSONArray items = root.getJSONArray("items");
        for (int index = 0; index < items.length(); index++) trips.add(parseTripObject(items.getJSONObject(index), false, false));
        return TripPageResult.success(new TripPage(validIsoDate(requiredString(root, "as_of_date")), trips,
            optionalString(root, "next_cursor")));
    }
    static TripResult parseTrip(Response response, boolean requireMetadata) throws JSONException {
        if (response.statusCode() == HttpURLConnection.HTTP_NOT_FOUND) return TripResult.tripNotFound();
        if (response.statusCode() == HttpURLConnection.HTTP_BAD_REQUEST && errorCode(response, "INVALID_REQUEST")) {
            return TripResult.invalidRequest();
        }
        if (response.statusCode() == HttpURLConnection.HTTP_CONFLICT && errorCode(response, "REQUEST_ID_REUSED")) {
            return TripResult.requestIdReused();
        }
        if (response.statusCode() != HttpURLConnection.HTTP_OK && response.statusCode() != HttpURLConnection.HTTP_CREATED) {
            return TripResult.retryable();
        }
        return TripResult.success(parseTripObject(new JSONObject(response.body()), true, requireMetadata));
    }
    static PlacePageResult parsePlacePage(Response response) throws JSONException {
        String code = errorCodeValue(response);
        if (response.statusCode() == HttpURLConnection.HTTP_BAD_REQUEST && "INVALID_CURSOR".equals(code)) return PlacePageResult.invalidCursor();
        if (response.statusCode() != HttpURLConnection.HTTP_OK) return PlacePageResult.retryable();
        JSONObject root = new JSONObject(response.body());
        if (root.length() != 2 || !root.has("items") || !root.has("next_cursor")) throw new JSONException("Unexpected place page");
        org.json.JSONArray array = root.getJSONArray("items"); List<Place> places = new ArrayList<>();
        for (int index = 0; index < array.length(); index++) places.add(parsePlace(array.getJSONObject(index), false));
        String cursor = optionalString(root, "next_cursor");
        if (cursor != null && !cursor.matches("[A-Za-z0-9_-]{1,4096}")) throw new JSONException("Invalid place cursor");
        return PlacePageResult.success(new PlacePage(places, cursor));
    }
    static PlaceResult parsePlaceDetail(Response response) throws JSONException {
        if (response.statusCode() == HttpURLConnection.HTTP_NOT_FOUND && "PLACE_NOT_FOUND".equals(errorCodeValue(response))) return PlaceResult.notFound();
        if (response.statusCode() != HttpURLConnection.HTTP_OK) return PlaceResult.retryable();
        return PlaceResult.success(parsePlace(new JSONObject(response.body()), true));
    }
    static Place parsePlace(JSONObject json, boolean detail) throws JSONException {
        boolean image = json.has("image_url");
        boolean webImage = detail && json.has("image_source"), webLink = detail && json.has("image_link"), distance = !detail && json.has("distance_m");
        boolean info = detail && json.has("info");
        int fields = (detail ? 9 : 7) + (image ? 1 : 0) + (webImage ? 1 : 0) + (webLink ? 1 : 0) + (distance ? 1 : 0) + (info ? 1 : 0);
        if (json.length() != fields || !json.has("place_id") || !json.has("name") || !json.has("category")
                || !json.has("region_label") || !json.has("address") || !json.has("latitude") || !json.has("longitude")
                || (detail && (!json.has("road_address") || !json.has("description")))) throw new JSONException("Unexpected place");
        String name = requiredString(json, "name"); if (name.isBlank()) throw new JSONException("Invalid place name");
        Double latitude = optionalDecimal(json, "latitude"); Double longitude = optionalDecimal(json, "longitude");
        if ((latitude == null) != (longitude == null) || (latitude != null && (latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180))) throw new JSONException("Invalid coordinates");
        return new Place(canonicalUuid(requiredString(json, "place_id")), name, optionalString(json, "category"),
            optionalString(json, "region_label"), optionalString(json, "address"), detail ? optionalString(json, "road_address") : null,
            detail ? optionalString(json, "description") : null, latitude, longitude, image ? optionalString(json, "image_url") : null,
            webImage ? optionalString(json, "image_source") : null, webLink ? webLink(optionalString(json, "image_link")) : null,
            distance && !json.isNull("distance_m") ? json.getInt("distance_m") : null, info ? parsePlaceInfo(json.getJSONObject("info")) : null);
    }
    static PlaceInfo parsePlaceInfo(JSONObject json) throws JSONException {
        return new PlaceInfo(optionalString(json, "overview"), optionalString(json, "hours"), optionalString(json, "closed"),
            optionalString(json, "fee"), optionalString(json, "contact"), webLink(optionalString(json, "homepage")), optionalString(json, "period"));
    }
    static String webLink(String link) {
        return link != null && (link.startsWith("https://") || link.startsWith("http://")) ? link : null;
    }
    static Double optionalDecimal(JSONObject json, String key) throws JSONException {
        if (json.isNull(key)) return null; Object value = json.get(key);
        if (!(value instanceof Number)) throw new JSONException("Invalid decimal");
        double number = ((Number) value).doubleValue(); if (!Double.isFinite(number)) throw new JSONException("Invalid decimal"); return number;
    }
    static BasketSaveResult parseBasketSave(Response response) throws JSONException {
        if (response.statusCode() == HttpURLConnection.HTTP_OK || response.statusCode() == HttpURLConnection.HTTP_CREATED) {
            JSONObject json = new JSONObject(response.body());
            if (json.length() != 4 || !json.has("result") || !json.has("trip_item_id") || !json.has("place_id") || !json.has("plan_version")) throw new JSONException("Unexpected basket save");
            String result = requiredString(json, "result"); long version = strictLong(json.get("plan_version"));
            if (version < 0 || !("CREATED".equals(result) || "ALREADY_EXISTS".equals(result))) throw new JSONException("Invalid basket save");
            BasketSave saved = new BasketSave(canonicalUuid(requiredString(json, "trip_item_id")), canonicalUuid(requiredString(json, "place_id")), version);
            return "CREATED".equals(result) ? BasketSaveResult.created(saved) : BasketSaveResult.alreadyExists(saved);
        }
        String code = errorCodeValue(response);
        if (response.statusCode() == HttpURLConnection.HTTP_CONFLICT && "PLAN_VERSION_CONFLICT".equals(code)) return BasketSaveResult.versionConflict();
        if (response.statusCode() == HttpURLConnection.HTTP_CONFLICT && "TRIP_NOT_ELIGIBLE".equals(code)) return BasketSaveResult.tripEnded();
        if (response.statusCode() == HttpURLConnection.HTTP_NOT_FOUND && "TRIP_NOT_FOUND_OR_NOT_ACCESSIBLE".equals(code)) return BasketSaveResult.tripInaccessible();
        return BasketSaveResult.retryable();
    }
    static BasketResult parseBasket(Response response) throws JSONException {
        if (response.statusCode() == HttpURLConnection.HTTP_BAD_REQUEST && errorCode(response, "INVALID_CURSOR")) {
            return BasketResult.invalidCursor();
        }
        if (response.statusCode() == HttpURLConnection.HTTP_NOT_FOUND) return BasketResult.tripNotFound();
        if (response.statusCode() == HttpURLConnection.HTTP_CONFLICT && errorCode(response, "PLAN_VERSION_CONFLICT")) {
            return BasketResult.versionConflict();
        }
        if (response.statusCode() != HttpURLConnection.HTTP_OK) return BasketResult.retryable();
        JSONObject root = new JSONObject(response.body());
        if (root.length() != 4 || !root.has("trip_id") || !root.has("plan_version") || !root.has("items")
                || !root.has("next_cursor")) throw new JSONException("Unexpected basket response");
        long version = strictLong(root.get("plan_version"));
        if (version < 0) throw new JSONException("Invalid basket version");
        List<BasketItem> items = new ArrayList<>();
        org.json.JSONArray array = root.getJSONArray("items");
        for (int index = 0; index < array.length(); index++) {
            JSONObject item = array.getJSONObject(index);
            if (item.length() != (item.has("place") ? 7 : 6) || !item.has("trip_item_id") || !item.has("place_id") || !item.has("state")
                    || !item.has("schedule_date") || !item.has("sort_order") || !item.has("created_at")
                    || !"BASKET".equals(requiredString(item, "state")) || !item.isNull("schedule_date")
                    || !item.isNull("sort_order")) {
                throw new JSONException("Invalid basket item");
            }
            String createdAt = requiredString(item, "created_at");
            if (!createdAt.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]+)?Z")) {
                throw new JSONException("Invalid basket timestamp");
            }
            String placeName = null; Double latitude = null, longitude = null;
            if (item.has("place") && !item.isNull("place")) {
                JSONObject place = item.getJSONObject("place");
                placeName = optionalString(place, "name"); latitude = optionalDecimal(place, "latitude"); longitude = optionalDecimal(place, "longitude");
                if ((latitude == null) != (longitude == null) || (latitude != null && (latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180))) throw new JSONException("Invalid basket place");
            }
            items.add(new BasketItem(canonicalUuid(requiredString(item, "trip_item_id")),
                canonicalUuid(requiredString(item, "place_id")), createdAt, placeName, latitude, longitude));
        }
        return BasketResult.success(new BasketPage(canonicalUuid(requiredString(root, "trip_id")), version, items,
            optionalString(root, "next_cursor")));
    }
    static Trip parseTripObject(JSONObject json, boolean includesAsOfDate, boolean requireMetadata) throws JSONException {
        int expectedFields = includesAsOfDate ? 11 : 10;
        if (json.length() != expectedFields || !json.has("trip_id") || !json.has("name") || !json.has("region_label")
                || !json.has("start_date") || !json.has("end_date") || !json.has("status") || !json.has("role")
                || !json.has("member_count") || !json.has("plan_version") || !json.has("cover") || (includesAsOfDate && !json.has("as_of_date"))) {
            throw new JSONException("Unexpected trip response");
        }
        if (includesAsOfDate) validIsoDate(requiredString(json, "as_of_date"));
        String status = requiredString(json, "status");
        String role = requiredString(json, "role");
        long members = strictLong(json.get("member_count"));
        long version = strictLong(json.get("plan_version"));
        if (!("ONGOING".equals(status) || "UPCOMING".equals(status) || "PAST".equals(status))
                || !("ADMIN".equals(role) || "MEMBER".equals(role)) || members < 1 || version < 0) {
            throw new JSONException("Invalid trip fields");
        }
        String name = requireMetadata ? requiredString(json, "name") : optionalString(json, "name");
        String region = requireMetadata ? requiredString(json, "region_label") : optionalString(json, "region_label");
        return new Trip(canonicalUuid(requiredString(json, "trip_id")), name, region,
            validIsoDate(requiredString(json, "start_date")), validIsoDate(requiredString(json, "end_date")),
            status, role, members, version, parseCover(json));
    }
    static Cover parseCover(JSONObject trip) throws JSONException {
        if (trip.isNull("cover")) return null;
        JSONObject value = trip.getJSONObject("cover");
        if (value.length() != 10 || !value.has("cover_id") || !value.has("media_type") || !value.has("byte_size") || !value.has("width") || !value.has("height") || !value.has("thumbnail_byte_size") || !value.has("thumbnail_width") || !value.has("thumbnail_height") || !value.has("file_path") || !value.has("thumbnail_path")) throw new JSONException("Invalid cover");
        long bytes = strictLong(value.get("byte_size")); long thumbnailBytes = strictLong(value.get("thumbnail_byte_size")); long width = strictLong(value.get("width")); long height = strictLong(value.get("height")); long thumbnailWidth = strictLong(value.get("thumbnail_width")); long thumbnailHeight = strictLong(value.get("thumbnail_height"));
        String id = canonicalUuid(requiredString(value, "cover_id")); String file = requiredString(value, "file_path"); String thumbnail = requiredString(value, "thumbnail_path");
        if (!"image/jpeg".equals(requiredString(value, "media_type")) || bytes < 1 || bytes > AuthApiClient.MAX_DISPLAY_BYTES || thumbnailBytes < 1 || thumbnailBytes > AuthApiClient.MAX_THUMBNAIL_BYTES || width < 1 || width > 2048 || height < 1 || height > 2048 || thumbnailWidth < 1 || thumbnailWidth > 512 || thumbnailHeight < 1 || thumbnailHeight > 512 || !file.matches("/api/trips/[0-9a-f-]{36}/covers/[0-9a-f-]{36}/file") || !thumbnail.matches("/api/trips/[0-9a-f-]{36}/covers/[0-9a-f-]{36}/thumbnail")) throw new JSONException("Invalid cover");
        return new Cover(id, bytes, (int) width, (int) height, thumbnailBytes, (int) thumbnailWidth, (int) thumbnailHeight, file, thumbnail);
    }
    static String requiredString(JSONObject json, String key) throws JSONException {
        if (json.isNull(key) || !(json.get(key) instanceof String)) throw new JSONException("Invalid string");
        return (String) json.get(key);
    }
    static String optionalString(JSONObject json, String key) throws JSONException {
        if (json.isNull(key)) return null;
        return requiredString(json, key);
    }
    static boolean errorCode(Response response, String expected) throws JSONException {
        JSONObject root = new JSONObject(response.body());
        return root.length() == 1 && root.has("error") && expected.equals(root.getJSONObject("error").getString("code"));
    }
    static String errorCodeValue(Response response) {
        try { JSONObject root = new JSONObject(response.body()); return root.has("error") ? root.getJSONObject("error").optString("code", "") : ""; }
        catch (JSONException exception) { return ""; }
    }
    static String canonicalUuid(String value) throws JSONException {
        try {
            if (!UUID.fromString(value).toString().equals(value)) throw new IllegalArgumentException();
            return value;
        } catch (IllegalArgumentException exception) {
            throw new JSONException("Invalid UUID response");
        }
    }
    static String validIsoDate(String value) throws JSONException {
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new JSONException("Invalid date response");
        SimpleDateFormat parser = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
        parser.setLenient(false);
        parser.setTimeZone(TimeZone.getTimeZone("UTC"));
        ParsePosition position = new ParsePosition(0);
        java.util.Date parsed = parser.parse(value, position);
        if (parsed == null || position.getIndex() != value.length() || position.getErrorIndex() >= 0
                || !parser.format(parsed).equals(value)) throw new JSONException("Invalid date response");
        return value;
    }
    static long strictLong(Object value) throws JSONException {
        if (!(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)) {
            throw new JSONException("Invalid integer response");
        }
        return ((Number) value).longValue();
    }
    static CoverResult parseCoverCommand(Response response) throws JSONException {
        if (response.statusCode() == HttpURLConnection.HTTP_OK || response.statusCode() == HttpURLConnection.HTTP_CREATED) {
            JSONObject json = new JSONObject(response.body()); String result = requiredString(json, "result"); long version = strictLong(json.get("plan_version"));
            if (version >= 0 && "SET".equals(result) && json.length() == 3 && json.has("cover")) return CoverResult.success(parseCover(json), version);
            if (version >= 0 && ("REMOVED".equals(result) || "UNCHANGED".equals(result)) && json.length() == 2) return CoverResult.success(null, version);
        }
        String code = errorCodeValue(response);
        if (response.statusCode() == HttpURLConnection.HTTP_NOT_FOUND && "COVER_NOT_FOUND".equals(code)) return CoverResult.missing();
        if (response.statusCode() == HttpURLConnection.HTTP_CONFLICT && "PLAN_VERSION_CONFLICT".equals(code)) return CoverResult.versionConflict();
        return CoverResult.retryable();
    }
}
