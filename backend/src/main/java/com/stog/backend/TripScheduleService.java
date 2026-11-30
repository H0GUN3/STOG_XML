package com.stog.backend;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Schedule edits (SCHEDULE-SYNC-001). A trip item stays one row: placing it on a day gives it a date and order, moving it
 * back to the basket clears both. Each edit checks plan_version, replays a repeated request_id, renumbers the affected
 * days in the same transaction, and announces the new version only after commit.
 */
@Service
final class TripScheduleService {
    static final String PLACE = "PLACE_TRIP_ITEM_V1";
    static final String REMOVE = "REMOVE_TRIP_ITEM_V1";
    static final String ORDER_DAY = "ORDER_TRIP_DAY_V1";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final TripPlanEventPublisher events;

    record Trip(long planVersion, LocalDate start, LocalDate end) {}
    record Item(UUID id, UUID placeId, LocalDate date) {}
    record Scheduled(UUID tripItemId, UUID placeId, LocalDate date, long sortOrder, String name, BigDecimal latitude, BigDecimal longitude) {}
    record Schedule(UUID tripId, long planVersion, List<Scheduled> items) {}

    TripScheduleService(JdbcTemplate jdbc, PlatformTransactionManager transactions, TripPlanEventPublisher events) {
        this.jdbc = jdbc; this.transactions = new TransactionTemplate(transactions); this.events = events;
    }

    long version(UUID principal, UUID tripId) { return trip(principal, tripId, false).planVersion(); }

    Schedule schedule(UUID principal, UUID tripId) {
        Trip trip = trip(principal, tripId, false);
        List<Scheduled> items = jdbc.query("SELECT ti.id,ti.place_id,ti.schedule_date,ti.sort_order,p.name,p.latitude,p.longitude FROM trip_item ti "
                + "JOIN place p ON p.id=ti.place_id WHERE ti.trip_id=? AND ti.schedule_date IS NOT NULL ORDER BY ti.schedule_date,ti.sort_order LIMIT 500",
            (rs, row) -> new Scheduled(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, LocalDate.class), rs.getLong(4),
                rs.getString(5), rs.getBigDecimal(6), rs.getBigDecimal(7)), tripId);
        return new Schedule(tripId, trip.planVersion(), items);
    }

    /** date null moves the item to the basket; otherwise it goes to that day at the 1-based position (clamped to the end). */
    long place(UUID principal, UUID tripId, UUID itemId, LocalDate date, Integer position, long expected, UUID requestId) {
        byte[] input = digest(PLACE, itemId, date, position, expected, "");
        return run(principal, tripId, itemId, PLACE, requestId, input, expected, (trip, item) -> {
            if (date != null && (date.isBefore(trip.start()) || date.isAfter(trip.end())))
                throw new TripCollaborationException(400, "DATE_OUTSIDE_TRIP", "The date is outside the trip");
            if (date == null && item.date() == null) return false;
            if (date == null && Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM trip_item WHERE trip_id=? AND place_id=? AND id<>? "
                    + "AND schedule_date IS NULL)", Boolean.class, tripId, item.placeId(), itemId)))
                throw new TripCollaborationException(409, "ALREADY_IN_BASKET", "The place is already in the basket");
            List<UUID> day = date == null ? List.of() : jdbc.queryForList("SELECT id FROM trip_item WHERE trip_id=? AND schedule_date=? AND id<>? "
                + "ORDER BY sort_order FOR UPDATE", UUID.class, tripId, date, itemId);
            // A day-to-day move must not pass through the basket state: the same place may already sit in the basket (one basket row per place).
            if (date == null) jdbc.update("UPDATE trip_item SET schedule_date=NULL,sort_order=NULL WHERE id=?", itemId);
            else jdbc.update("UPDATE trip_item SET schedule_date=?,sort_order=? WHERE id=?", date, Long.MAX_VALUE, itemId);
            if (item.date() != null) renumber(tripId, item.date());
            if (date != null) {
                List<UUID> ordered = new java.util.ArrayList<>(day);
                int at = position == null ? ordered.size() : Math.max(0, Math.min(ordered.size(), position - 1));
                ordered.add(at, itemId);
                for (int index = 0; index < ordered.size(); index++)
                    jdbc.update("UPDATE trip_item SET schedule_date=?,sort_order=? WHERE id=?", date, index + 1L, ordered.get(index));
            }
            return true;
        });
    }

    long remove(UUID principal, UUID tripId, UUID itemId, long expected, UUID requestId) {
        byte[] input = digest(REMOVE, itemId, null, null, expected, "");
        return run(principal, tripId, itemId, REMOVE, requestId, input, expected, (trip, item) -> {
            jdbc.update("DELETE FROM trip_item WHERE id=?", itemId);
            if (item.date() != null) renumber(tripId, item.date());
            return true;
        });
    }

    /** Puts one day's items in exactly the given order; the list must hold every item of that day once. */
    long orderDay(UUID principal, UUID tripId, LocalDate date, List<UUID> order, long expected, UUID requestId) {
        byte[] input = digest(ORDER_DAY, null, date, null, expected, order.toString());
        return run(principal, tripId, null, ORDER_DAY, requestId, input, expected, (trip, ignored) -> {
            List<UUID> day = jdbc.queryForList("SELECT id FROM trip_item WHERE trip_id=? AND schedule_date=? ORDER BY sort_order FOR UPDATE", UUID.class, tripId, date);
            if (day.size() != order.size() || !new java.util.HashSet<>(day).equals(new java.util.HashSet<>(order)))
                throw new TripCollaborationException(409, "SCHEDULE_DAY_CHANGED", "The day's items do not match the requested order");
            if (day.equals(order)) return false;
            for (int index = 0; index < order.size(); index++)
                jdbc.update("UPDATE trip_item SET sort_order=? WHERE id=?", index + 1L, order.get(index));
            return true;
        });
    }

    private interface Change { boolean apply(Trip trip, Item item); }

    private long run(UUID principal, UUID tripId, UUID itemId, String command, UUID requestId, byte[] input, long expected, Change change) {
        try {
            return transactions.execute(status -> {
                Trip trip = trip(principal, tripId, true);
                Object[] prior = prior(principal, tripId, command, requestId);
                if (prior != null) {
                    if (!Arrays.equals((byte[]) prior[0], input)) throw new TripCollaborationException(409, "REQUEST_ID_REUSED", "The request id was used for another change");
                    return (Long) prior[1];
                }
                if (trip.end().isBefore(jdbc.queryForObject("SELECT clock_timestamp()::date", LocalDate.class)))
                    throw new TripCollaborationException(409, "TRIP_NOT_ELIGIBLE", "The trip can no longer be changed");
                if (trip.planVersion() != expected)
                    throw new TripCollaborationException(409, "PLAN_VERSION_CONFLICT", "The trip plan has changed", trip.planVersion(), null, null);
                Item item = null;
                if (itemId != null) {
                    List<Item> items = jdbc.query("SELECT id,place_id,schedule_date FROM trip_item WHERE trip_id=? AND id=? FOR UPDATE",
                        (rs, row) -> new Item(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, LocalDate.class)), tripId, itemId);
                    if (items.isEmpty()) throw new TripCollaborationException(404, "TRIP_ITEM_NOT_FOUND", "The trip item was not found");
                    item = items.get(0);
                }
                long version = trip.planVersion();
                if (change.apply(trip, item)) {
                    if (version == Long.MAX_VALUE) throw new TripCollaborationException(409, "PLAN_VERSION_LIMIT_REACHED", "The trip plan version cannot be incremented");
                    version++;
                    jdbc.update("UPDATE trip SET plan_version=? WHERE id=?", version, tripId);
                    long committed = version;
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCommit() { events.publishAfterCommit(new TripPlanChangedEvent(tripId, committed)); }
                    });
                }
                jdbc.update("WITH sampled AS (SELECT clock_timestamp() completed_at) INSERT INTO trip_command_execution(principal_user_id,trip_id,command_type,"
                    + "request_id,input_sha256,response_status,result_json,completed_at,expires_at) SELECT ?,?,?,?,?,200,?::jsonb,completed_at,"
                    + "completed_at+INTERVAL '24 hours' FROM sampled", principal, tripId, command, requestId, input, "{\"plan_version\":" + version + "}");
                return version;
            });
        } catch (DataIntegrityViolationException race) {
            Object[] winner = transactions.execute(status -> prior(principal, tripId, command, requestId));
            if (winner == null || !Arrays.equals((byte[]) winner[0], input)) throw race;
            return (Long) winner[1];
        }
    }

    private Object[] prior(UUID principal, UUID tripId, String command, UUID requestId) {
        List<Object[]> rows = jdbc.query("SELECT input_sha256,(result_json->>'plan_version')::bigint,expires_at FROM trip_command_execution "
                + "WHERE principal_user_id=? AND trip_id=? AND command_type=? AND request_id=?",
            (rs, row) -> new Object[] {rs.getBytes(1), rs.getLong(2), rs.getObject(3, OffsetDateTime.class)}, principal, tripId, command, requestId);
        if (rows.isEmpty()) return null;
        if (((OffsetDateTime) rows.get(0)[2]).isBefore(OffsetDateTime.now())) {
            jdbc.update("DELETE FROM trip_command_execution WHERE principal_user_id=? AND trip_id=? AND command_type=? AND request_id=? "
                + "AND expires_at<=clock_timestamp()", principal, tripId, command, requestId);
            return null;
        }
        return rows.get(0);
    }

    private Trip trip(UUID principal, UUID tripId, boolean lock) {
        List<Trip> rows = jdbc.query("SELECT t.plan_version,t.start_date,t.end_date FROM trip t JOIN trip_member m ON m.trip_id=t.id AND m.user_id=? "
                + "WHERE t.id=? AND t.deleted_at IS NULL" + (lock ? " FOR UPDATE OF t" : ""),
            (rs, row) -> new Trip(rs.getLong(1), rs.getObject(2, LocalDate.class), rs.getObject(3, LocalDate.class)), principal, tripId);
        if (rows.isEmpty()) throw new TripCollaborationException(404, "TRIP_NOT_FOUND", "The trip was not found");
        return rows.get(0);
    }

    private void renumber(UUID tripId, LocalDate date) {
        List<UUID> ids = jdbc.queryForList("SELECT id FROM trip_item WHERE trip_id=? AND schedule_date=? ORDER BY sort_order", UUID.class, tripId, date);
        for (int index = 0; index < ids.size(); index++) jdbc.update("UPDATE trip_item SET sort_order=? WHERE id=?", index + 1L, ids.get(index));
    }

    private static byte[] digest(String command, UUID itemId, LocalDate date, Integer position, long expected, String extra) {
        try {
            return MessageDigest.getInstance("SHA-256").digest((command + "|" + itemId + "|" + date + "|" + position + "|" + expected
                + (extra.isEmpty() ? "" : "|" + extra)).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
