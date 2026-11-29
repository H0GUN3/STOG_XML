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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** RECORD-CELL-001 against real PostgreSQL and media storage: one activation per cell, idempotent records, sample thresholds, access rules. */
@SpringBootTest
@AutoConfigureMockMvc
@ContextConfiguration(initializers = BasketSavePostgresIntegrationTest.DatabaseSafetyGate.class)
class RecordCellPostgresIntegrationTest {
    private static final double LAT = 37.566500, LNG = 126.978000, FAR_LAT = 37.576500;

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired RecordPhotoStorage photos;
    @Autowired RecordCells cells;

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
    void secondPhotoInSameCellAddsRecordButNotCellAndRequestIdReplays() throws Exception {
        try (Fixture f = new Fixture(jdbc, photos)) {
            UUID request = UUID.randomUUID();
            MvcResult first = record(f.owner, request, LAT, LNG, "12", null);
            assertEquals(201, first.getResponse().getStatus(), first.getResponse().getContentAsString());
            assertTrue(body(first).get("cell_activated").asBoolean());
            assertEquals(cells.id(cells.cell(LAT, LNG)), body(first).get("cell_id").asText());

            MvcResult replay = record(f.owner, request, LAT, LNG, "12", null);
            assertEquals(200, replay.getResponse().getStatus());
            assertEquals(body(first).get("record_id"), body(replay).get("record_id"));

            MvcResult second = record(f.owner, UUID.randomUUID(), LAT, LNG, "200", null);
            assertEquals(201, second.getResponse().getStatus());
            assertFalse(body(second).get("cell_activated").asBoolean());
            assertEquals(1, body(second).get("cell_count").asLong());
            assertEquals(2, count("SELECT count(*) FROM record_entry WHERE owner_user_id=?", f.owner));
            assertEquals(1, count("SELECT count(*) FROM user_cell WHERE owner_user_id=? AND source='PHOTO'", f.owner));
        }
    }

    @Test
    void coarsePhotoLocationCreatesNothing() throws Exception {
        try (Fixture f = new Fixture(jdbc, photos)) {
            MvcResult coarse = record(f.owner, UUID.randomUUID(), LAT, LNG, "200.5", null);
            assertEquals(422, coarse.getResponse().getStatus());
            assertEquals("LOCATION_TOO_COARSE", body(coarse).at("/error/code").asText());
            assertEquals(0, count("SELECT count(*) FROM record_entry WHERE owner_user_id=?", f.owner));
            assertEquals(0, count("SELECT count(*) FROM user_cell WHERE owner_user_id=?", f.owner));
        }
    }

    @Test
    void tripRecordsNeedMembershipAndPrivatePhotosStayWithOwnerAndTripMembers() throws Exception {
        try (Fixture f = new Fixture(jdbc, photos)) {
            MvcResult notMember = record(f.outsider, UUID.randomUUID(), LAT, LNG, "5", f.trip);
            assertEquals(404, notMember.getResponse().getStatus());
            assertEquals("TRIP_NOT_FOUND", body(notMember).at("/error/code").asText());
            assertEquals(0, count("SELECT count(*) FROM user_cell WHERE owner_user_id=?", f.outsider));

            UUID record = UUID.fromString(body(record(f.owner, UUID.randomUUID(), LAT, LNG, "5", f.trip)).get("record_id").asText());
            assertEquals(200, photo(f.owner, record));
            assertEquals(200, photo(f.member, record));
            assertEquals(404, photo(f.outsider, record));
        }
    }

    @Test
    void sessionActivatesCellOnlyAfterTwoPreciseSamplesAndResentSamplesCountOnce() throws Exception {
        try (Fixture f = new Fixture(jdbc, photos)) {
            JsonNode session = body(mvc.perform(post("/api/record-sessions").with(auth(f.owner)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"trip_id\":\"" + f.trip + "\",\"request_id\":\"" + UUID.randomUUID() + "\"}")).andReturn());
            UUID id = UUID.fromString(session.get("session_id").asText());
            Instant at = Instant.parse(session.get("started_at").asText()).plusMillis(1);

            JsonNode one = samples(f.owner, id, sample(0, LAT, 10, at), sample(1, FAR_LAT, 10, at), sample(2, FAR_LAT, 50.5, at));
            assertEquals(2, one.get("counted").asInt());
            assertEquals(0, one.get("activated_cells").asInt());

            JsonNode two = samples(f.owner, id, sample(3, LAT, 50, at), sample(0, LAT, 10, at));
            assertEquals(1, two.get("counted").asInt());
            assertEquals(1, two.get("activated_cells").asInt());
            assertEquals(1, two.get("cell_count").asLong());

            JsonNode resent = samples(f.owner, id, sample(3, LAT, 50, at), sample(1, FAR_LAT, 10, at));
            assertEquals(0, resent.get("counted").asInt());
            assertEquals(0, resent.get("activated_cells").asInt());
            assertEquals(1, count("SELECT count(*) FROM user_cell WHERE owner_user_id=? AND source='SESSION'", f.owner));

            MvcResult foreign = mvc.perform(post("/api/record-sessions/{id}/samples", id).with(auth(f.member)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"samples\":[" + sample(9, LAT, 5, at) + "]}")).andReturn();
            assertEquals(404, foreign.getResponse().getStatus());
            assertEquals("SESSION_NOT_FOUND", body(foreign).at("/error/code").asText());
        }
    }

    @Test
    void outsiderCannotStartSessionForTrip() throws Exception {
        try (Fixture f = new Fixture(jdbc, photos)) {
            MvcResult denied = mvc.perform(post("/api/record-sessions").with(auth(f.outsider)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"trip_id\":\"" + f.trip + "\",\"request_id\":\"" + UUID.randomUUID() + "\"}")).andReturn();
            assertEquals(404, denied.getResponse().getStatus());
            assertEquals(0, count("SELECT count(*) FROM record_session WHERE owner_user_id=?", f.outsider));
        }
    }

    private MvcResult record(UUID user, UUID request, double lat, double lng, String accuracy, UUID trip) throws Exception {
        MockPart image = new MockPart("image", "photo.jpg", jpeg());
        image.getHeaders().setContentType(MediaType.IMAGE_JPEG);
        MockPart record = new MockPart("record", ("{\"request_id\":\"" + request + "\",\"latitude\":" + lat + ",\"longitude\":" + lng
            + ",\"accuracy_m\":" + accuracy + ",\"captured_at\":\"" + Instant.now().minusSeconds(60) + "\",\"visibility\":\"PRIVATE\",\"trip_id\":"
            + (trip == null ? "null" : "\"" + trip + "\"") + "}").getBytes(StandardCharsets.UTF_8));
        record.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return mvc.perform(multipart("/api/records").part(image, record).with(auth(user))).andReturn();
    }

    private int photo(UUID viewer, UUID record) throws Exception {
        return mvc.perform(get("/api/records/{id}/thumbnail", record).with(auth(viewer))).andReturn().getResponse().getStatus();
    }

    private JsonNode samples(UUID user, UUID session, String... samples) throws Exception {
        MvcResult result = mvc.perform(post("/api/record-sessions/{id}/samples", session).with(auth(user)).contentType(MediaType.APPLICATION_JSON)
            .content("{\"samples\":[" + String.join(",", samples) + "]}")).andReturn();
        assertEquals(200, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        return body(result);
    }

    private static String sample(int seq, double lat, double accuracy, Instant at) {
        return "{\"seq\":" + seq + ",\"latitude\":" + lat + ",\"longitude\":" + LNG + ",\"accuracy_m\":" + accuracy + ",\"recorded_at\":\"" + at + "\"}";
    }

    private static byte[] jpeg() throws Exception {
        BufferedImage image = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try { graphics.setColor(Color.GREEN); graphics.fillRect(0, 0, 64, 48); } finally { graphics.dispose(); }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", output);
        return output.toByteArray();
    }

    private JsonNode body(MvcResult result) throws Exception { return json.readTree(result.getResponse().getContentAsString()); }

    private int count(String sql, Object... arguments) { return jdbc.queryForObject(sql, Integer.class, arguments); }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor auth(UUID user) {
        return authentication(new UsernamePasswordAuthenticationToken(new AuthenticatedUser(user), null, List.of()));
    }

    static final class Fixture implements AutoCloseable {
        final JdbcTemplate jdbc;
        final RecordPhotoStorage photos;
        final UUID owner = UUID.randomUUID(), member = UUID.randomUUID(), outsider = UUID.randomUUID(), trip = UUID.randomUUID();

        Fixture(JdbcTemplate jdbc, RecordPhotoStorage photos) {
            this.jdbc = jdbc; this.photos = photos;
            jdbc.update("INSERT INTO stog_user(id) VALUES (?),(?),(?)", owner, member, outsider);
            LocalDate today = LocalDate.now(ZoneOffset.UTC);
            jdbc.update("INSERT INTO trip(id,name,region_label,start_date,end_date,plan_version) VALUES (?,?,?,?,?,0)", trip, "기록", "서울", today, today.plusDays(1));
            jdbc.update("INSERT INTO trip_member(trip_id,user_id,role) VALUES (?,?,'ADMIN'),(?,?,'MEMBER')", trip, owner, trip, member);
        }

        @Override public void close() {
            List<UUID> keys = jdbc.queryForList("SELECT storage_key FROM record_entry WHERE owner_user_id IN (?,?,?)", UUID.class, owner, member, outsider);
            jdbc.update("DELETE FROM record_entry WHERE owner_user_id IN (?,?,?)", owner, member, outsider);
            keys.forEach(photos::delete);
            jdbc.update("DELETE FROM record_session WHERE owner_user_id IN (?,?,?)", owner, member, outsider);
            jdbc.update("DELETE FROM user_cell WHERE owner_user_id IN (?,?,?)", owner, member, outsider);
            jdbc.update("DELETE FROM trip_member WHERE trip_id=?", trip);
            jdbc.update("DELETE FROM trip WHERE id=?", trip);
            jdbc.update("DELETE FROM stog_user WHERE id IN (?,?,?)", owner, member, outsider);
        }
    }
}
