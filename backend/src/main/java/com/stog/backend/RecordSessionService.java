package com.stog.backend;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Trip record sessions (RECORD-CELL-001 5b). The app sends numbered location samples; a sample counts only when it is
 * precise enough and was measured inside an active interval, and a cell is activated after two counted samples in it.
 * Re-sent samples are ignored by (session, seq), so retries never add cells twice.
 */
@Service
final class RecordSessionService {
    static final double MAX_SAMPLE_ACCURACY_M = 50;
    static final int VISIT_SAMPLES = 2;
    static final int MAX_BATCH = 200;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final RecordService records;
    private final RecordCells cells;

    record Session(UUID sessionId, UUID tripId, String status, Instant startedAt) {}
    record Sample(int seq, double latitude, double longitude, double accuracyM, Instant recordedAt) {}
    record Upload(int received, int counted, int activatedCells, long cellCount) {}

    RecordSessionService(JdbcTemplate jdbc, PlatformTransactionManager transactions, RecordService records, RecordCells cells) {
        this.jdbc = jdbc; this.transaction = new TransactionTemplate(transactions); this.records = records; this.cells = cells;
    }

    Session start(UUID owner, UUID tripId, UUID requestId) {
        records.requireMember(owner, tripId);
        try {
            return transaction.execute(status -> {
                Session repeated = one("SELECT id,trip_id,status,started_at FROM record_session WHERE owner_user_id=? AND request_id=?", owner, requestId);
                if (repeated != null) return repeated;
                Session open = open(owner);
                if (open != null) {
                    if (open.tripId().equals(tripId)) return open;
                    throw new RecordException(409, "SESSION_ALREADY_OPEN", "Another trip is being recorded");
                }
                UUID id = UUID.randomUUID();
                jdbc.update("INSERT INTO record_session(id,owner_user_id,trip_id,request_id,status) VALUES (?,?,?,?,'ACTIVE')", id, owner, tripId, requestId);
                jdbc.update("INSERT INTO record_session_interval(session_id,opened_at) SELECT id,started_at FROM record_session WHERE id=?", id);
                return one("SELECT id,trip_id,status,started_at FROM record_session WHERE id=?", id);
            });
        } catch (DuplicateKeyException race) {
            Session open = open(owner);
            if (open != null && open.tripId().equals(tripId)) return open;
            throw new RecordException(409, "SESSION_ALREADY_OPEN", "Another trip is being recorded");
        }
    }

    Session open(UUID owner) { return one("SELECT id,trip_id,status,started_at FROM record_session WHERE owner_user_id=? AND status IN ('ACTIVE','PAUSED')", owner); }

    Session change(UUID owner, UUID sessionId, String target) {
        return transaction.execute(status -> {
            Session session = owned(owner, sessionId, true);
            if (session.status().equals(target) || "ENDED".equals(session.status())) return session;
            switch (target) {
                case "PAUSED", "ENDED" -> {
                    jdbc.update("UPDATE record_session_interval SET closed_at=clock_timestamp() WHERE session_id=? AND closed_at IS NULL", sessionId);
                    jdbc.update("UPDATE record_session SET status=?,ended_at=CASE WHEN ?='ENDED' THEN clock_timestamp() END WHERE id=?", target, target, sessionId);
                }
                case "ACTIVE" -> {
                    jdbc.update("INSERT INTO record_session_interval(session_id,opened_at) VALUES (?,clock_timestamp())", sessionId);
                    jdbc.update("UPDATE record_session SET status='ACTIVE' WHERE id=?", sessionId);
                }
                default -> throw RecordService.invalid();
            }
            return owned(owner, sessionId, false);
        });
    }

    Upload samples(UUID owner, UUID sessionId, List<Sample> samples) {
        if (samples.isEmpty() || samples.size() > MAX_BATCH) throw RecordService.invalid();
        for (Sample sample : samples) validate(sample);
        return transaction.execute(status -> {
            owned(owner, sessionId, true);
            Instant now = Instant.now();
            int counted = 0;
            Set<Long> touched = new HashSet<>();
            for (Sample sample : samples) {
                long cell = cells.cell(sample.latitude(), sample.longitude());
                boolean accepted = sample.accuracyM() <= MAX_SAMPLE_ACCURACY_M && !sample.recordedAt().isAfter(now.plus(Duration.ofMinutes(1)))
                    && Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM record_session_interval WHERE session_id=? AND opened_at<=? AND (closed_at IS NULL OR closed_at>=?))",
                        Boolean.class, sessionId, Timestamp.from(sample.recordedAt()), Timestamp.from(sample.recordedAt())));
                int inserted = jdbc.update("INSERT INTO record_session_sample(session_id,seq,latitude,longitude,accuracy_m,recorded_at,h3_cell,accepted) VALUES (?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING",
                    sessionId, sample.seq(), RecordService.coordinate(sample.latitude()), RecordService.coordinate(sample.longitude()), sample.accuracyM(),
                    Timestamp.from(sample.recordedAt()), cell, accepted);
                if (inserted == 1 && accepted) { counted++; touched.add(cell); }
            }
            int activated = 0;
            for (long cell : touched) {
                Long hits = jdbc.queryForObject("SELECT count(*) FROM record_session_sample WHERE session_id=? AND h3_cell=? AND accepted", Long.class, sessionId, cell);
                if (hits != null && hits >= VISIT_SAMPLES && records.activate(owner, cell, cells.center(cell), "SESSION")) activated++;
            }
            return new Upload(samples.size(), counted, activated, records.cellCount(owner));
        });
    }

    private Session owned(UUID owner, UUID sessionId, boolean lock) {
        Session session = one("SELECT id,trip_id,status,started_at FROM record_session WHERE id=? AND owner_user_id=?" + (lock ? " FOR UPDATE" : ""), sessionId, owner);
        if (session == null) throw new RecordException(404, "SESSION_NOT_FOUND", "The record session was not found");
        return session;
    }

    private Session one(String sql, Object... arguments) {
        List<Session> rows = jdbc.query(sql, (rs, row) -> new Session(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
            rs.getTimestamp(4).toInstant()), arguments);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static void validate(Sample sample) {
        if (sample.seq() < 0 || !Double.isFinite(sample.latitude()) || !Double.isFinite(sample.longitude()) || Math.abs(sample.latitude()) > 90
                || Math.abs(sample.longitude()) > 180 || !Double.isFinite(sample.accuracyM()) || sample.accuracyM() < 0 || sample.recordedAt() == null) throw RecordService.invalid();
    }
}
