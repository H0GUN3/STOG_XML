package com.stog.backend;

import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * RECORD-CELL-001 guards that must hold before any storage or database write: coarse or malformed records are rejected,
 * a repeated request_id replays the stored record without staging a new photo, and trip-linked records need membership.
 * Cell activation itself is exercised against PostgreSQL in RecordCellPostgresIntegrationTest.
 */
class RecordServiceTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000031");
    private static final UUID REQUEST = UUID.fromString("00000000-0000-0000-0000-000000000032");
    private static final UUID RECORD = UUID.fromString("00000000-0000-0000-0000-000000000033");
    private static final UUID TRIP = UUID.fromString("00000000-0000-0000-0000-000000000034");
    private static final UUID SESSION = UUID.fromString("00000000-0000-0000-0000-000000000035");

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final RecordPhotoStorage photos = mock(RecordPhotoStorage.class);
    private final RecordCells cells = RecordCellsTest.newCells();
    private final RecordService records = new RecordService(jdbc, transactions, photos, cells);

    @Test
    void accuracyAboveTwoHundredMetresIsRejectedBeforeStorageOrDatabase() {
        RecordException rejected = assertThrows(RecordException.class, () -> create(draft(200.01, "PRIVATE", null, Instant.now(), null)));
        assertEquals(422, rejected.status());
        assertEquals("LOCATION_TOO_COARSE", rejected.code());
        verifyNoInteractions(jdbc, transactions, photos);
    }

    @Test
    void malformedRecordsAreInvalidBeforeStorageOrDatabase() {
        List<RecordService.Draft> drafts = List.of(
            draft(-1.0, "PRIVATE", null, Instant.now(), null),
            draft(Double.NaN, "PRIVATE", null, Instant.now(), null),
            draft(10.0, "FRIENDS", null, Instant.now(), null),
            draft(10.0, "PRIVATE", "가".repeat(RecordService.MAX_MEMO + 1), Instant.now(), null),
            draft(10.0, "PRIVATE", null, Instant.now().plusSeconds(3600), null),
            new RecordService.Draft(REQUEST, 91, 126.97, 10.0, Instant.now(), null, "PRIVATE", null),
            new RecordService.Draft(null, 37.56, 126.97, 10.0, Instant.now(), null, "PRIVATE", null));
        for (RecordService.Draft draft : drafts) {
            RecordException rejected = assertThrows(RecordException.class, () -> records.create(OWNER, draft, "image/jpeg", 3, image()));
            assertEquals(400, rejected.status(), draft.toString());
            assertEquals("INVALID_REQUEST", rejected.code());
        }
        verifyNoInteractions(jdbc, transactions, photos);
    }

    @Test
    void repeatedRequestIdReplaysStoredRecordWithoutStagingAnotherPhoto() {
        String cellId = cells.id(cells.cell(37.566500, 126.978000));
        when(jdbc.query(anyString(), any(RowMapper.class), eq(OWNER), eq(REQUEST)))
            .thenReturn(List.of(new RecordService.Saved(RECORD, cellId, false, 0, false)));
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(OWNER))).thenReturn(4L);

        RecordService.Saved replay = create(draft(RecordService.MAX_PHOTO_ACCURACY_M, "PUBLIC", "memo", Instant.now(), TRIP));

        assertEquals(new RecordService.Saved(RECORD, cellId, false, 4, false), replay);
        verifyNoInteractions(transactions, photos);
    }

    @Test
    void tripLinkedRecordFromNonMemberIsHiddenAsMissingTripBeforeStorage() {
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(TRIP), eq(OWNER))).thenReturn(false);

        RecordException rejected = assertThrows(RecordException.class, () -> create(draft(5.0, "PRIVATE", null, Instant.now(), TRIP)));

        assertEquals(404, rejected.status());
        assertEquals("TRIP_NOT_FOUND", rejected.code());
        verifyNoInteractions(transactions, photos);
    }

    @Test
    void sessionSampleBatchesAreBoundedAndValidatedBeforeTheDatabase() {
        RecordSessionService sessions = new RecordSessionService(jdbc, transactions, records, cells);
        RecordSessionService.Sample good = new RecordSessionService.Sample(0, 37.5665, 126.978, 10, Instant.now());
        List<List<RecordSessionService.Sample>> batches = List.of(
            List.of(),
            java.util.Collections.nCopies(RecordSessionService.MAX_BATCH + 1, good),
            List.of(good, new RecordSessionService.Sample(-1, 37.5665, 126.978, 10, Instant.now())),
            List.of(new RecordSessionService.Sample(1, 37.5665, 126.978, -3, Instant.now())),
            List.of(new RecordSessionService.Sample(1, 37.5665, 181, 10, Instant.now())),
            List.of(new RecordSessionService.Sample(1, 37.5665, 126.978, 10, null)));
        for (List<RecordSessionService.Sample> batch : batches) {
            RecordException rejected = assertThrows(RecordException.class, () -> sessions.samples(OWNER, SESSION, batch));
            assertEquals(400, rejected.status());
            assertEquals("INVALID_REQUEST", rejected.code());
        }
        verifyNoInteractions(jdbc, transactions);
    }

    private RecordService.Saved create(RecordService.Draft draft) { return records.create(OWNER, draft, "image/jpeg", 3, image()); }

    private static RecordService.Draft draft(Double accuracy, String visibility, String memo, Instant capturedAt, UUID trip) {
        return new RecordService.Draft(REQUEST, 37.566500, 126.978000, accuracy, capturedAt, memo, visibility, trip);
    }

    private static ByteArrayInputStream image() { return new ByteArrayInputStream(new byte[] {1, 2, 3}); }
}
