package com.stog.backend;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** SCHEDULE-SYNC-001 against real PostgreSQL: one TripItem row moves between basket and days, versioned, idempotent, atomic, announced after commit. */
@SpringBootTest
@AutoConfigureMockMvc
@Import({RealJdbcProbe.class, TripCollaborationPostgresIntegrationTest.EventConfig.class})
@ContextConfiguration(initializers = BasketSavePostgresIntegrationTest.DatabaseSafetyGate.class)
class TripSchedulePostgresIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired RealJdbcProbe.Probe probe;
    @Autowired TripCollaborationPostgresIntegrationTest.EventProbe events;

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

    @BeforeEach void reset() { probe.reset(); events.events.clear(); events.fail = false; }

    @Test
    void basketToDayReorderAndUndoMoveTheSameRowAndAnnounceEachCommittedVersion() throws Exception {
        try (Fixture f = new Fixture(jdbc)) {
            UUID a = f.basketItem(), b = f.basketItem();
            assertEquals(200, place(f.member, f.trip, a, f.day1, null, 0, UUID.randomUUID()).getResponse().getStatus());
            assertEquals(200, place(f.member, f.trip, b, f.day1, 1, 1, UUID.randomUUID()).getResponse().getStatus());
            assertEquals(List.of(b, a), f.day(f.day1));
            assertEquals(3, version(place(f.member, f.trip, a, f.day1, 1, 2, UUID.randomUUID())));
            assertEquals(List.of(a, b), f.day(f.day1));
            assertEquals(4, version(place(f.member, f.trip, b, f.day2, 99, 3, UUID.randomUUID())));
            assertEquals(List.of(a), f.day(f.day1));
            assertEquals(List.of(b), f.day(f.day2));
            assertEquals(5, version(place(f.member, f.trip, a, null, null, 4, UUID.randomUUID())));

            assertEquals(2, count("SELECT count(*) FROM trip_item WHERE trip_id=?", f.trip));
            assertEquals(1, count("SELECT count(*) FROM trip_item WHERE id=? AND schedule_date IS NULL AND sort_order IS NULL", a));
            assertEquals(1L, jdbc.queryForObject("SELECT sort_order FROM trip_item WHERE id=?", Long.class, b));
            JsonNode schedule = body(mvc.perform(get("/api/trips/{id}/schedule", f.trip).with(auth(f.member))).andReturn());
            assertEquals(5, schedule.get("plan_version").asLong());
            assertEquals(1, schedule.get("items").size());
            assertEquals(b.toString(), schedule.at("/items/0/trip_item_id").asText());
            assertEquals(List.of(1L, 2L, 3L, 4L, 5L), events.events.stream().filter(e -> e.tripId().equals(f.trip)).map(TripPlanChangedEvent::planVersion).toList());
        }
    }

    @Test
    void staleVersionConflictsWithoutChangesLedgerOrEvent() throws Exception {
        try (Fixture f = new Fixture(jdbc)) {
            UUID a = f.basketItem();
            jdbc.update("UPDATE trip SET plan_version=7 WHERE id=?", f.trip);
            MvcResult stale = place(f.member, f.trip, a, f.day1, null, 6, UUID.randomUUID());
            assertEquals(409, stale.getResponse().getStatus());
            assertEquals("PLAN_VERSION_CONFLICT", body(stale).at("/error/code").asText());
            assertEquals(7, body(stale).at("/error/current_plan_version").asLong());
            assertEquals(1, count("SELECT count(*) FROM trip_item WHERE id=? AND schedule_date IS NULL", a));
            assertEquals(0, count("SELECT count(*) FROM trip_command_execution WHERE trip_id=?", f.trip));
            assertTrue(events.events.isEmpty());
        }
    }

    @Test
    void repeatedRequestIdReplaysOnceAndChangedInputIsRejected() throws Exception {
        try (Fixture f = new Fixture(jdbc)) {
            UUID a = f.basketItem(), request = UUID.randomUUID();
            assertEquals(1, version(place(f.member, f.trip, a, f.day1, null, 0, request)));
            MvcResult replay = place(f.member, f.trip, a, f.day1, null, 0, request);
            assertEquals(200, replay.getResponse().getStatus());
            assertEquals(1, version(replay));
            assertEquals(1L, jdbc.queryForObject("SELECT plan_version FROM trip WHERE id=?", Long.class, f.trip));
            assertEquals(1, count("SELECT count(*) FROM trip_command_execution WHERE trip_id=? AND request_id=?", f.trip, request));
            assertEquals(1, events.events.size());
            MvcResult reused = place(f.member, f.trip, a, f.day2, null, 0, request);
            assertEquals(409, reused.getResponse().getStatus());
            assertEquals("REQUEST_ID_REUSED", body(reused).at("/error/code").asText());
            assertEquals(List.of(a), f.day(f.day1));
        }
    }

    @Test
    void outsidersAndOutOfRangeDatesCannotChangeThePlan() throws Exception {
        try (Fixture f = new Fixture(jdbc)) {
            UUID a = f.basketItem();
            MvcResult outsider = place(f.outsider, f.trip, a, f.day1, null, 0, UUID.randomUUID());
            assertEquals(404, outsider.getResponse().getStatus());
            assertEquals("TRIP_NOT_FOUND", body(outsider).at("/error/code").asText());
            assertEquals(404, mvc.perform(get("/api/trips/{id}/schedule", f.trip).with(auth(f.outsider))).andReturn().getResponse().getStatus());
            MvcResult outside = place(f.member, f.trip, a, f.day2.plusDays(5), null, 0, UUID.randomUUID());
            assertEquals(400, outside.getResponse().getStatus());
            assertEquals("DATE_OUTSIDE_TRIP", body(outside).at("/error/code").asText());
            assertEquals(0L, jdbc.queryForObject("SELECT plan_version FROM trip WHERE id=?", Long.class, f.trip));
            assertTrue(events.events.isEmpty());
        }
    }

    @Test
    void removeDeletesTheRowAndRenumbersItsDay() throws Exception {
        try (Fixture f = new Fixture(jdbc)) {
            UUID a = f.basketItem(), b = f.basketItem();
            place(f.member, f.trip, a, f.day1, null, 0, UUID.randomUUID());
            place(f.member, f.trip, b, f.day1, null, 1, UUID.randomUUID());
            MvcResult removed = mvc.perform(delete("/api/trips/{t}/trip-items/{i}", f.trip, a).with(auth(f.member)).contentType("application/json")
                .content("{\"expected_plan_version\":2,\"request_id\":\"" + UUID.randomUUID() + "\"}")).andReturn();
            assertEquals(3, version(removed));
            assertEquals(0, count("SELECT count(*) FROM trip_item WHERE id=?", a));
            assertEquals(1L, jdbc.queryForObject("SELECT sort_order FROM trip_item WHERE id=?", Long.class, b));
        }
    }

    @Test
    void ledgerFailureRollsBackPlacementAndVersionWithoutEvent() throws Exception {
        try (Fixture f = new Fixture(jdbc)) {
            UUID a = f.basketItem();
            jdbc.execute("CREATE FUNCTION test_fail_schedule_ledger() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                + "IF NEW.trip_id = '" + f.trip + "'::uuid THEN RAISE EXCEPTION 'synthetic ledger failure'; END IF; RETURN NEW; END $$");
            jdbc.execute("CREATE TRIGGER test_fail_schedule_ledger BEFORE INSERT ON trip_command_execution "
                + "FOR EACH ROW EXECUTE FUNCTION test_fail_schedule_ledger()");
            try {
                MvcResult failed = place(f.member, f.trip, a, f.day1, null, 0, UUID.randomUUID());
                assertEquals(503, failed.getResponse().getStatus());
                assertEquals(1, count("SELECT count(*) FROM trip_item WHERE id=? AND schedule_date IS NULL", a));
                assertEquals(0L, jdbc.queryForObject("SELECT plan_version FROM trip WHERE id=?", Long.class, f.trip));
                assertTrue(events.events.isEmpty());
            } finally {
                jdbc.execute("DROP TRIGGER test_fail_schedule_ledger ON trip_command_execution");
                jdbc.execute("DROP FUNCTION test_fail_schedule_ledger()");
            }
        }
    }

    /**
     * Regression: a day-to-day move used to pass through schedule_date=NULL and collide with trip_item_one_basket_place_idx when
     * the same place also had a basket row (possible in data saved before basket save started rejecting scheduled places).
     */
    @Test
    void scheduledItemMovesBetweenDaysWhileSamePlaceIsAlsoInBasket() throws Exception {
        try (Fixture f = new Fixture(jdbc)) {
            UUID scheduled = f.basketItem();
            assertEquals(1, version(place(f.member, f.trip, scheduled, f.day1, null, 0, UUID.randomUUID())));
            f.basketItem(f.places.get(0));
            MvcResult moved = place(f.member, f.trip, scheduled, f.day2, null, 1, UUID.randomUUID());
            assertEquals(200, moved.getResponse().getStatus(), moved.getResponse().getContentAsString());
            assertEquals(List.of(scheduled), f.day(f.day2));
        }
    }

    private MvcResult place(UUID user, UUID trip, UUID item, LocalDate date, Integer position, long expected, UUID request) throws Exception {
        String content = "{\"schedule_date\":" + (date == null ? "null" : "\"" + date + "\"") + (position == null ? "" : ",\"position\":" + position)
            + ",\"expected_plan_version\":" + expected + ",\"request_id\":\"" + request + "\"}";
        return mvc.perform(put("/api/trips/{t}/trip-items/{i}/placement", trip, item).with(auth(user)).contentType("application/json").content(content)).andReturn();
    }

    private long version(MvcResult result) throws Exception {
        assertEquals(200, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        return body(result).get("plan_version").asLong();
    }

    private JsonNode body(MvcResult result) throws Exception { return json.readTree(result.getResponse().getContentAsString()); }

    private int count(String sql, Object... arguments) { return jdbc.queryForObject(sql, Integer.class, arguments); }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor auth(UUID user) {
        return authentication(new UsernamePasswordAuthenticationToken(new AuthenticatedUser(user), null, List.of()));
    }

    static final class Fixture implements AutoCloseable {
        final JdbcTemplate jdbc;
        final UUID member = UUID.randomUUID(), outsider = UUID.randomUUID(), trip = UUID.randomUUID();
        final LocalDate day1 = LocalDate.now(ZoneOffset.UTC).plusDays(2), day2 = day1.plusDays(1);
        final List<UUID> places = new ArrayList<>();

        Fixture(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
            jdbc.update("INSERT INTO stog_user(id) VALUES (?),(?)", member, outsider);
            jdbc.update("INSERT INTO trip(id,name,region_label,start_date,end_date,plan_version) VALUES (?,?,?,?,?,0)", trip, "일정", "제주", day1, day2);
            jdbc.update("INSERT INTO trip_member(trip_id,user_id,role) VALUES (?,?,'ADMIN')", trip, member);
        }

        UUID basketItem() {
            UUID place = UUID.randomUUID();
            places.add(place);
            jdbc.update("INSERT INTO place(id) VALUES (?)", place);
            return basketItem(place);
        }

        UUID basketItem(UUID place) {
            UUID item = UUID.randomUUID();
            jdbc.update("INSERT INTO trip_item(id,trip_id,place_id,created_by_user_id) VALUES (?,?,?,?)", item, trip, place, member);
            return item;
        }

        List<UUID> day(LocalDate date) {
            return jdbc.queryForList("SELECT id FROM trip_item WHERE trip_id=? AND schedule_date=? ORDER BY sort_order", UUID.class, trip, date);
        }

        @Override public void close() {
            jdbc.update("DELETE FROM trip_command_execution WHERE trip_id=?", trip);
            jdbc.update("DELETE FROM trip_item WHERE trip_id=?", trip);
            jdbc.update("DELETE FROM trip_member WHERE trip_id=?", trip);
            jdbc.update("DELETE FROM trip WHERE id=?", trip);
            for (UUID place : places) jdbc.update("DELETE FROM place WHERE id=?", place);
            jdbc.update("DELETE FROM stog_user WHERE id IN (?,?)", member, outsider);
        }
    }
}
