package com.stog.backend;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import javax.imageio.ImageIO;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockPart;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * SOCIAL-001 against real PostgreSQL (V1-V15) and media storage: only own PUBLIC records are postable and private records never leak,
 * request_id replays, one like notification per actor, no self notifications, plan_version/CELL untouched, and CELL regions.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ContextConfiguration(initializers = BasketSavePostgresIntegrationTest.DatabaseSafetyGate.class)
class SocialPostgresIntegrationTest {
    private static final double LAT = 37.572000, LNG = 126.979000;

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired RecordPhotoStorage recordPhotos;
    @Autowired SocialImageStorage socialImages;
    @Autowired NotificationService notifications;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> BasketSavePostgresIntegrationTest.required("STOG_TEST_JDBC_URL"));
        properties.add("spring.datasource.username", () -> BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_USERNAME"));
        properties.add("spring.datasource.password", () -> BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_PASSWORD"));
        properties.add("spring.datasource.hikari.schema", () -> BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_SCHEMA"));
        properties.add("spring.flyway.default-schema", () -> BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_SCHEMA"));
        properties.add("spring.flyway.schemas", () -> BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_SCHEMA"));
        properties.add("spring.flyway.create-schemas", () -> "false");
    }

    @Test
    void publicRecordPostReplaysAndLikesCommentsNotifyOnceWithoutTouchingPlanOrCells() throws Exception {
        try (Fixture f = new Fixture()) {
            UUID record = record(f.owner, "PUBLIC");
            assertEquals("11110", jdbc.queryForObject("SELECT sigungu_code FROM user_cell WHERE owner_user_id=?", String.class, f.owner));
            assertEquals(1, body(mvc.perform(get("/api/records/summary").with(auth(f.owner))).andReturn()).get("region_count").asInt());
            long plan = planVersion(f), cells = count("SELECT count(*) FROM user_cell");

            UUID request = UUID.randomUUID();
            MvcResult created = createPost(f.owner, request, "DAILY", "바다", record);
            assertEquals(201, created.getResponse().getStatus(), created.getResponse().getContentAsString());
            JsonNode post = body(created);
            assertEquals("DAILY", post.get("kind").asText());
            assertEquals(f.place.toString(), post.at("/place/place_id").asText());
            assertEquals(1, post.get("photos").size());
            MvcResult replay = createPost(f.owner, request, "DAILY", "바다", record);
            assertEquals(200, replay.getResponse().getStatus());
            assertEquals(post.get("post_id"), body(replay).get("post_id"));
            MvcResult reused = createPost(f.owner, request, "DAILY", "다른 글", record);
            assertEquals(409, reused.getResponse().getStatus());
            assertEquals("REQUEST_ID_REUSED", body(reused).at("/error/code").asText());
            UUID postId = UUID.fromString(post.get("post_id").asText());

            for (int i = 0; i < 2; i++) like(f.other, postId, true);
            like(f.other, postId, false);
            JsonNode relike = like(f.other, postId, true);
            assertEquals(1, relike.get("like_count").asInt());
            assertTrue(relike.get("liked_by_me").asBoolean());
            like(f.owner, postId, true);
            assertEquals(1, count("SELECT count(*) FROM notification WHERE recipient_user_id=? AND type='POST_LIKED'", f.owner));
            assertEquals(0, count("SELECT count(*) FROM notification WHERE recipient_user_id=actor_user_id"));

            UUID commentRequest = UUID.randomUUID();
            assertEquals(201, comment(f.other, postId, commentRequest, "멋져요").getResponse().getStatus());
            MvcResult again = comment(f.other, postId, commentRequest, "멋져요");
            assertEquals(200, again.getResponse().getStatus());
            assertEquals(409, comment(f.other, postId, commentRequest, "다른 댓글").getResponse().getStatus());
            assertEquals(1, count("SELECT count(*) FROM notification WHERE recipient_user_id=? AND type='POST_COMMENTED'", f.owner));
            JsonNode comments = body(mvc.perform(get("/api/posts/{id}/comments", postId).with(auth(f.owner))).andReturn());
            assertEquals(1, comments.get("comments").size());
            assertTrue(comments.at("/comments/0/can_delete").asBoolean());
            UUID commentId = UUID.fromString(comments.at("/comments/0/comment_id").asText());
            assertEquals(404, mvc.perform(delete("/api/posts/{p}/comments/{c}", postId, commentId).with(auth(f.third))).andReturn().getResponse().getStatus());
            assertEquals(204, mvc.perform(delete("/api/posts/{p}/comments/{c}", postId, commentId).with(auth(f.owner))).andReturn().getResponse().getStatus());
            assertEquals(0, count("SELECT count(*) FROM notification WHERE recipient_user_id=? AND type='POST_COMMENTED'", f.owner));

            JsonNode inbox = body(mvc.perform(get("/api/notifications").with(auth(f.owner))).andReturn());
            assertEquals(1, inbox.get("unread_count").asInt());
            assertEquals("POST_LIKED", inbox.at("/notifications/0/type").asText());
            assertEquals(0, body(mvc.perform(post("/api/notifications/read").with(auth(f.owner))).andReturn()).get("unread_count").asInt());
            assertEquals(0, body(mvc.perform(get("/api/notifications/unread-count").with(auth(f.owner))).andReturn()).get("unread_count").asInt());

            JsonNode profile = body(mvc.perform(get("/api/users/{id}/profile", f.owner).with(auth(f.other))).andReturn());
            assertEquals(1, profile.get("post_count").asInt());
            assertEquals(2, profile.get("like_count").asInt());
            assertEquals(1, profile.get("region_count").asInt());
            assertEquals(1, profile.get("trip_count").asInt());
            assertFalse(profile.get("is_me").asBoolean());
            assertEquals(plan, planVersion(f));
            assertEquals(cells, count("SELECT count(*) FROM user_cell"));
        }
    }

    @Test
    void privateAndForeignRecordsCannotBePostedAndRecordsMadePrivateDisappear() throws Exception {
        try (Fixture f = new Fixture()) {
            UUID privateRecord = record(f.owner, "PRIVATE");
            MvcResult denied = createPost(f.owner, UUID.randomUUID(), "DAILY", null, privateRecord);
            assertEquals(404, denied.getResponse().getStatus());
            assertEquals("RECORD_NOT_FOUND", body(denied).at("/error/code").asText());

            UUID publicRecord = record(f.owner, "PUBLIC");
            assertEquals(404, createPost(f.other, UUID.randomUUID(), "DAILY", null, publicRecord).getResponse().getStatus());
            assertEquals(0, count("SELECT count(*) FROM post WHERE author_user_id IN (?,?)", f.owner, f.other));

            UUID postId = UUID.fromString(body(createPost(f.owner, UUID.randomUUID(), "DAILY", null, publicRecord)).get("post_id").asText());
            assertEquals(200, mvc.perform(get("/api/posts/{id}/photos/0", postId).param("thumbnail", "true").with(auth(f.third))).andReturn().getResponse().getStatus());
            jdbc.update("UPDATE record_entry SET visibility='PRIVATE' WHERE id=?", publicRecord);
            assertEquals(404, mvc.perform(get("/api/posts/{id}", postId).with(auth(f.third))).andReturn().getResponse().getStatus());
            assertEquals(404, mvc.perform(get("/api/posts/{id}/photos/0", postId).with(auth(f.third))).andReturn().getResponse().getStatus());
            assertEquals(404, mvc.perform(put("/api/posts/{id}/like", postId).with(auth(f.third))).andReturn().getResponse().getStatus());
            JsonNode feed = body(mvc.perform(get("/api/users/{id}/posts", f.owner).with(auth(f.third))).andReturn());
            assertEquals(0, feed.get("posts").size());
        }
    }

    @Test
    void generalPostStoresGalleryImagesPagesNewestFirstAndOnlyTheAuthorDeletes() throws Exception {
        try (Fixture f = new Fixture()) {
            UUID first = UUID.fromString(body(general(f.owner, 2)).get("post_id").asText());
            JsonNode second = body(general(f.owner, 1));
            assertEquals(1, second.get("photos").size());
            UUID secondId = UUID.fromString(second.get("post_id").asText());
            assertEquals(200, mvc.perform(get("/api/posts/{id}/photos/1", first).with(auth(f.other))).andReturn().getResponse().getStatus());

            JsonNode page = body(mvc.perform(get("/api/users/{id}/posts", f.owner).param("limit", "1").with(auth(f.other))).andReturn());
            assertEquals(secondId.toString(), page.at("/posts/0/post_id").asText());
            JsonNode next = body(mvc.perform(get("/api/users/{id}/posts", f.owner).param("limit", "1").param("cursor", page.get("next_cursor").asText())
                .with(auth(f.other))).andReturn());
            assertEquals(first.toString(), next.at("/posts/0/post_id").asText());
            assertEquals(400, mvc.perform(get("/api/posts").param("cursor", page.get("next_cursor").asText()).with(auth(f.other))).andReturn().getResponse().getStatus());

            assertEquals(404, mvc.perform(delete("/api/posts/{id}", first).with(auth(f.other))).andReturn().getResponse().getStatus());
            assertEquals(204, mvc.perform(delete("/api/posts/{id}", first).with(auth(f.owner))).andReturn().getResponse().getStatus());
            assertEquals(404, mvc.perform(get("/api/posts/{id}", first).with(auth(f.owner))).andReturn().getResponse().getStatus());
        }
    }

    @Test
    void deletingARecordPostRemovesItsOnlyRecordAndTheCellNothingElseSupports() throws Exception {
        try (Fixture f = new Fixture()) {
            UUID record = record(f.owner, "PUBLIC");
            UUID shared = UUID.fromString(body(createPost(f.owner, UUID.randomUUID(), "DAILY", null, record)).get("post_id").asText());
            UUID again = UUID.fromString(body(createPost(f.owner, UUID.randomUUID(), "DAILY", null, record)).get("post_id").asText());
            assertEquals(204, mvc.perform(delete("/api/posts/{id}", shared).with(auth(f.owner))).andReturn().getResponse().getStatus());
            assertEquals(1, count("SELECT count(*) FROM record_entry WHERE id=?", record));
            assertEquals(1, count("SELECT count(*) FROM user_cell WHERE owner_user_id=?", f.owner));

            UUID kept = record(f.owner, "PRIVATE");
            assertEquals(204, mvc.perform(delete("/api/posts/{id}", again).with(auth(f.owner))).andReturn().getResponse().getStatus());
            assertEquals(0, count("SELECT count(*) FROM record_entry WHERE id=?", record));
            assertEquals(1, count("SELECT count(*) FROM user_cell WHERE owner_user_id=?", f.owner));

            jdbc.update("DELETE FROM record_entry WHERE id=?", kept);
            UUID last = record(f.owner, "PUBLIC");
            UUID only = UUID.fromString(body(createPost(f.owner, UUID.randomUUID(), "DAILY", null, last)).get("post_id").asText());
            assertEquals(204, mvc.perform(delete("/api/posts/{id}", only).with(auth(f.owner))).andReturn().getResponse().getStatus());
            assertEquals(0, count("SELECT count(*) FROM record_entry WHERE owner_user_id=?", f.owner));
            assertEquals(0, count("SELECT count(*) FROM user_cell WHERE owner_user_id=?", f.owner));
            assertEquals(0, body(mvc.perform(get("/api/records/summary").with(auth(f.owner))).andReturn()).get("cell_count").asInt());

            UUID tripRecord = record(f.owner, "PUBLIC", f.trip);
            UUID tripPost = UUID.fromString(body(createPost(f.owner, UUID.randomUUID(), "TRIP", null, tripRecord)).get("post_id").asText());
            assertEquals(204, mvc.perform(delete("/api/posts/{id}", tripPost).with(auth(f.owner))).andReturn().getResponse().getStatus());
            assertEquals(1, count("SELECT count(*) FROM record_entry WHERE id=?", tripRecord));
            assertEquals(1, count("SELECT count(*) FROM user_cell WHERE owner_user_id=?", f.owner));
        }
    }

    @Test
    void profileImageAndTextChangeAndTripJoinNotifiesOtherMembers() throws Exception {
        try (Fixture f = new Fixture()) {
            MockPart image = new MockPart("image", "me.jpg", jpeg());
            image.getHeaders().setContentType(MediaType.IMAGE_JPEG);
            MvcResult set = mvc.perform(multipart("/api/me/profile-image").part(image).with(auth(f.owner)).with(r -> { r.setMethod("PUT"); return r; })).andReturn();
            assertEquals(200, set.getResponse().getStatus(), set.getResponse().getContentAsString());
            assertTrue(body(set).get("has_profile_image").asBoolean());
            assertEquals(200, mvc.perform(get("/api/users/{id}/profile-image", f.owner).param("thumbnail", "true").with(auth(f.other))).andReturn().getResponse().getStatus());
            assertEquals(200, mvc.perform(delete("/api/me/profile-image").with(auth(f.owner))).andReturn().getResponse().getStatus());
            assertEquals(404, mvc.perform(get("/api/users/{id}/profile-image", f.owner).with(auth(f.other))).andReturn().getResponse().getStatus());

            JsonNode changed = body(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/me/profile").with(auth(f.owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"display_name\":\"새 이름\",\"bio\":\"안녕\"}")).andReturn());
            assertEquals("새 이름", changed.get("display_name").asText());
            assertEquals("안녕", changed.get("bio").asText());

            jdbc.update("INSERT INTO trip_member(trip_id,user_id,role) VALUES (?,?,'MEMBER')", f.trip, f.third);
            notifications.tripMemberJoined(f.trip, f.third);
            assertEquals(0, count("SELECT count(*) FROM notification WHERE recipient_user_id=?", f.third));
            JsonNode inbox = body(mvc.perform(get("/api/notifications").with(auth(f.other))).andReturn());
            assertEquals("TRIP_MEMBER_JOINED", inbox.at("/notifications/0/type").asText());
            assertEquals("소셜", inbox.at("/notifications/0/trip_name").asText());
            assertEquals(f.third.toString(), inbox.at("/notifications/0/actor/user_id").asText());
        }
    }

    @Test
    void blockedUsersListOnlyTheViewersOwnBlocksNewestFirstAndUnblockRemovesThem() throws Exception {
        try (Fixture f = new Fixture()) {
            assertEquals(0, body(mvc.perform(get("/api/me/blocked-users").with(auth(f.owner))).andReturn()).get("users").size());
            assertEquals(204, mvc.perform(put("/api/users/{id}/block", f.other).with(auth(f.owner))).andReturn().getResponse().getStatus());
            assertEquals(204, mvc.perform(put("/api/users/{id}/block", f.third).with(auth(f.owner))).andReturn().getResponse().getStatus());
            assertEquals(204, mvc.perform(put("/api/users/{id}/block", f.owner).with(auth(f.third))).andReturn().getResponse().getStatus());

            JsonNode mine = body(mvc.perform(get("/api/me/blocked-users").with(auth(f.owner))).andReturn()).get("users");
            assertEquals(2, mine.size());
            assertEquals(f.third.toString(), mine.at("/0/user_id").asText());
            assertEquals("방문자", mine.at("/0/display_name").asText());
            assertFalse(mine.at("/0/has_profile_image").asBoolean());
            assertEquals(f.other.toString(), mine.at("/1/user_id").asText());
            JsonNode theirs = body(mvc.perform(get("/api/me/blocked-users").with(auth(f.third))).andReturn()).get("users");
            assertEquals(1, theirs.size());
            assertEquals(f.owner.toString(), theirs.at("/0/user_id").asText());

            assertEquals(204, mvc.perform(delete("/api/users/{id}/block", f.other).with(auth(f.owner))).andReturn().getResponse().getStatus());
            JsonNode after = body(mvc.perform(get("/api/me/blocked-users").with(auth(f.owner))).andReturn()).get("users");
            assertEquals(1, after.size());
            assertEquals(f.third.toString(), after.at("/0/user_id").asText());
        }
    }

    private UUID record(UUID user, String visibility) throws Exception { return record(user, visibility, null); }

    private UUID record(UUID user, String visibility, UUID trip) throws Exception {
        MockPart image = new MockPart("image", "photo.jpg", jpeg());
        image.getHeaders().setContentType(MediaType.IMAGE_JPEG);
        MockPart record = json("record", "{\"request_id\":\"" + UUID.randomUUID() + "\",\"latitude\":" + LAT + ",\"longitude\":" + LNG
            + ",\"accuracy_m\":5,\"captured_at\":\"" + Instant.now().minusSeconds(60) + "\",\"visibility\":\"" + visibility + "\",\"trip_id\":" + (trip == null ? "null" : "\"" + trip + "\"") + "}");
        MvcResult result = mvc.perform(multipart("/api/records").part(image, record).with(auth(user))).andReturn();
        assertTrue(result.getResponse().getStatus() < 300, result.getResponse().getContentAsString());
        return UUID.fromString(body(result).get("record_id").asText());
    }

    private MvcResult createPost(UUID user, UUID request, String kind, String caption, UUID record) throws Exception {
        String place = "\"" + jdbc.queryForObject("SELECT id FROM place WHERE sigungu_code='11110' AND name='소셜테스트장소' LIMIT 1", UUID.class) + "\"";
        return mvc.perform(multipart("/api/posts").part(json("post", "{\"request_id\":\"" + request + "\",\"kind\":\"" + kind + "\",\"caption\":"
            + (caption == null ? "null" : "\"" + caption + "\"") + ",\"place_id\":" + place + ",\"record_ids\":[\"" + record + "\"]}")).with(auth(user))).andReturn();
    }

    private MvcResult general(UUID user, int images) throws Exception {
        var request = multipart("/api/posts").part(json("post", "{\"request_id\":\"" + UUID.randomUUID() + "\",\"kind\":\"GENERAL\"}"));
        for (int i = 0; i < images; i++) {
            MockPart image = new MockPart("images", "g" + i + ".jpg", jpeg());
            image.getHeaders().setContentType(MediaType.IMAGE_JPEG);
            request.part(image);
        }
        MvcResult result = mvc.perform(request.with(auth(user))).andReturn();
        assertEquals(201, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        return result;
    }

    private JsonNode like(UUID user, UUID postId, boolean like) throws Exception {
        MvcResult result = mvc.perform((like ? put("/api/posts/{id}/like", postId) : delete("/api/posts/{id}/like", postId)).with(auth(user))).andReturn();
        assertEquals(200, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        return body(result);
    }

    private MvcResult comment(UUID user, UUID postId, UUID request, String text) throws Exception {
        return mvc.perform(post("/api/posts/{id}/comments", postId).with(auth(user)).contentType(MediaType.APPLICATION_JSON)
            .content("{\"request_id\":\"" + request + "\",\"body\":\"" + text + "\"}")).andReturn();
    }

    private long planVersion(Fixture f) { return jdbc.queryForObject("SELECT plan_version FROM trip WHERE id=?", Long.class, f.trip); }

    private static MockPart json(String name, String body) {
        MockPart part = new MockPart(name, body.getBytes(StandardCharsets.UTF_8));
        part.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return part;
    }

    private static byte[] jpeg() throws Exception {
        BufferedImage image = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try { graphics.setColor(Color.ORANGE); graphics.fillRect(0, 0, 64, 48); } finally { graphics.dispose(); }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", output);
        return output.toByteArray();
    }

    private JsonNode body(MvcResult result) throws Exception { return json.readTree(result.getResponse().getContentAsString()); }

    private long count(String sql, Object... arguments) { return jdbc.queryForObject(sql, Long.class, arguments); }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor auth(UUID user) {
        return authentication(new UsernamePasswordAuthenticationToken(new AuthenticatedUser(user), null, List.of()));
    }

    final class Fixture implements AutoCloseable {
        final UUID owner = UUID.randomUUID(), other = UUID.randomUUID(), third = UUID.randomUUID(), trip = UUID.randomUUID(), place = UUID.randomUUID();

        Fixture() {
            jdbc.update("INSERT INTO stog_user(id,display_name) VALUES (?,'작성자'),(?,'이웃'),(?,'방문자')", owner, other, third);
            LocalDate today = LocalDate.now(ZoneOffset.UTC);
            jdbc.update("INSERT INTO trip(id,name,region_label,start_date,end_date,plan_version) VALUES (?,'소셜','서울',?,?,4)", trip, today, today.plusDays(1));
            jdbc.update("INSERT INTO trip_member(trip_id,user_id,role) VALUES (?,?,'ADMIN'),(?,?,'MEMBER')", trip, owner, trip, other);
            jdbc.update("INSERT INTO place(id,name,normalized_name,latitude,longitude,sigungu_code,sigungu_name) VALUES (?,'소셜테스트장소','소셜테스트장소',?,?,'11110','종로구')",
                place, LAT + 0.001, LNG + 0.001);
        }

        @Override public void close() {
            Object[] users = {owner, other, third};
            List<UUID> postFiles = jdbc.queryForList("SELECT ph.storage_key FROM post_photo ph JOIN post p ON p.id=ph.post_id WHERE ph.storage_key IS NOT NULL "
                + "AND p.author_user_id IN (?,?,?)", UUID.class, users);
            List<UUID> profileFiles = jdbc.queryForList("SELECT profile_image_key FROM stog_user WHERE profile_image_key IS NOT NULL AND id IN (?,?,?)", UUID.class, users);
            List<UUID> recordFiles = jdbc.queryForList("SELECT storage_key FROM record_entry WHERE owner_user_id IN (?,?,?)", UUID.class, users);
            jdbc.update("DELETE FROM notification WHERE recipient_user_id IN (?,?,?) OR actor_user_id IN (?,?,?)", owner, other, third, owner, other, third);
            jdbc.update("DELETE FROM post WHERE author_user_id IN (?,?,?)", users);
            jdbc.update("DELETE FROM record_entry WHERE owner_user_id IN (?,?,?)", users);
            jdbc.update("DELETE FROM user_cell WHERE owner_user_id IN (?,?,?)", users);
            jdbc.update("DELETE FROM trip_member WHERE trip_id=?", trip);
            jdbc.update("DELETE FROM trip WHERE id=?", trip);
            jdbc.update("DELETE FROM place WHERE id=?", place);
            jdbc.update("DELETE FROM stog_user WHERE id IN (?,?,?)", users);
            postFiles.forEach(key -> socialImages.delete(SocialImageStorage.Area.POSTS, key));
            profileFiles.forEach(key -> socialImages.delete(SocialImageStorage.Area.PROFILES, key));
            recordFiles.forEach(recordPhotos::delete);
        }
    }
}
