package com.stog.backend;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockPart;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** RECORD-CELL-001 HTTP contract: photo record create/replay status codes, error envelopes, and record-session wiring. */
@WebMvcTest(RecordController.class)
@Import({SecurityConfig.class, ApiErrorHandler.class, JsonConfig.class})
@EnableWebSecurity
class RecordControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean RecordService records;
    @MockitoBean RecordSessionService sessions;

    private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-000000000041");
    private static final UUID REQUEST = UUID.fromString("00000000-0000-0000-0000-000000000042");
    private static final UUID RECORD = UUID.fromString("00000000-0000-0000-0000-000000000043");
    private static final UUID TRIP = UUID.fromString("00000000-0000-0000-0000-0000000000e4");
    private static final UUID SESSION = UUID.fromString("00000000-0000-0000-0000-000000000045");
    private static final String CELL = "8a30e1ca1a4ffff";
    private static final Instant CAPTURED = Instant.parse("2026-11-29T01:02:03Z");

    @Test
    void firstPhotoRecordIsCreatedAndRepeatedRequestReplaysWithOk() throws Exception {
        RecordService.Draft expected = new RecordService.Draft(REQUEST, 37.5665, 126.978, 12.5, CAPTURED, "점심", "PRIVATE", TRIP);
        when(records.create(eq(USER), eq(expected), eq("image/jpeg"), anyLong(), any()))
            .thenReturn(new RecordService.Saved(RECORD, CELL, true, 1, true), new RecordService.Saved(RECORD, CELL, false, 1, false));

        mvc.perform(multipart("/api/records").part(image("image/jpeg"), record("12.5", "  점심  ", TRIP.toString())).with(auth()))
            .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "private, no-store"))
            .andExpect(jsonPath("$.record_id").value(RECORD.toString()))
            .andExpect(jsonPath("$.cell_id").value(CELL))
            .andExpect(jsonPath("$.cell_activated").value(true))
            .andExpect(jsonPath("$.cell_count").value(1));
        mvc.perform(multipart("/api/records").part(image("image/jpeg"), record("12.5", "  점심  ", TRIP.toString())).with(auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.record_id").value(RECORD.toString()))
            .andExpect(jsonPath("$.cell_activated").value(false));
    }

    @Test
    void nonPhotoUploadsAndMalformedRecordsNeverReachTheService() throws Exception {
        mvc.perform(multipart("/api/records").part(image("image/gif"), record("5", null, null)).with(auth()))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
        mvc.perform(multipart("/api/records").part(image("image/png"), record("5", null, TRIP.toString().toUpperCase())).with(auth()))
            .andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/records").part(image("image/png"), json("record",
                "{\"request_id\":\"" + REQUEST + "\",\"latitude\":37.5,\"longitude\":126.9,\"captured_at\":\"yesterday\",\"visibility\":\"PRIVATE\"}")).with(auth()))
            .andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/records").part(record("5", null, null)).with(auth()))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(records);
    }

    @Test
    void coarseLocationIsReportedAsUnprocessable() throws Exception {
        when(records.create(eq(USER), any(), eq("image/png"), anyLong(), any()))
            .thenThrow(new RecordException(422, "LOCATION_TOO_COARSE", "The location is not precise enough to record a cell"));
        mvc.perform(multipart("/api/records").part(image("image/png"), record("250", null, null)).with(auth()))
            .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.error.code").value("LOCATION_TOO_COARSE"));
    }

    @Test
    void sessionSamplesAreMappedInOrderAndCountsReturned() throws Exception {
        Instant first = Instant.parse("2026-11-29T01:00:00Z"), second = Instant.parse("2026-11-29T01:00:30Z");
        List<RecordSessionService.Sample> samples = List.of(
            new RecordSessionService.Sample(0, 37.5665, 126.978, 8, first), new RecordSessionService.Sample(1, 37.5665, 126.978, 60, second));
        when(sessions.samples(USER, SESSION, samples)).thenReturn(new RecordSessionService.Upload(2, 1, 0, 3));

        mvc.perform(post("/api/record-sessions/{id}/samples", SESSION).with(auth()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"samples\":[" + sample(0, "8", first) + "," + sample(1, "60", second) + "]}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.received").value(2)).andExpect(jsonPath("$.counted").value(1))
            .andExpect(jsonPath("$.activated_cells").value(0)).andExpect(jsonPath("$.cell_count").value(3));
        verify(sessions).samples(USER, SESSION, samples);

        mvc.perform(post("/api/record-sessions/{id}/samples", SESSION).with(auth()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"samples\":[{\"seq\":0,\"latitude\":37.5,\"longitude\":126.9,\"recorded_at\":\"" + first + "\"}]}"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void sessionStartOpenAndOwnershipFailuresUseRecordEnvelopes() throws Exception {
        when(sessions.start(USER, TRIP, REQUEST)).thenReturn(new RecordSessionService.Session(SESSION, TRIP, "ACTIVE", CAPTURED));
        mvc.perform(post("/api/record-sessions").with(auth()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"trip_id\":\"" + TRIP + "\",\"request_id\":\"" + REQUEST + "\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.session_id").value(SESSION.toString()))
            .andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.started_at").value("2026-11-29T01:02:03Z"));

        mvc.perform(get("/api/record-sessions/open").with(auth())).andExpect(status().isNoContent());

        when(sessions.change(USER, SESSION, "PAUSED")).thenThrow(new RecordException(404, "SESSION_NOT_FOUND", "The record session was not found"));
        mvc.perform(post("/api/record-sessions/{id}/pause", SESSION).with(auth()))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("SESSION_NOT_FOUND"));
    }

    @Test
    void summaryReportsCellsAndVisitedRegions() throws Exception {
        when(records.cellCount(USER)).thenReturn(9L);
        when(records.regionCount(USER)).thenReturn(2L);
        mvc.perform(get("/api/records/summary").with(auth()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.cell_count").value(9)).andExpect(jsonPath("$.region_count").value(2));
    }

    @Test
    void unauthenticatedRecordRoutesAreRejected() throws Exception {
        mvc.perform(multipart("/api/records").part(image("image/jpeg"), record("5", null, null)))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.code").value("AUTHENTICATION_REQUIRED"));
        mvc.perform(get("/api/records/summary")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/records/{id}/file", RECORD)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/record-sessions/{id}/samples", SESSION).contentType(MediaType.APPLICATION_JSON).content("{\"samples\":[]}"))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(records, sessions);
    }

    private static MockPart image(String type) {
        MockPart part = new MockPart("image", "photo", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF});
        part.getHeaders().setContentType(MediaType.parseMediaType(type));
        return part;
    }

    private static MockPart record(String accuracy, String memo, String trip) {
        return json("record", "{\"request_id\":\"" + REQUEST + "\",\"latitude\":37.5665,\"longitude\":126.978,\"accuracy_m\":" + accuracy
            + ",\"captured_at\":\"" + CAPTURED + "\",\"memo\":" + (memo == null ? "null" : "\"" + memo + "\"")
            + ",\"visibility\":\"PRIVATE\",\"trip_id\":" + (trip == null ? "null" : "\"" + trip + "\"") + "}");
    }

    private static MockPart json(String name, String body) {
        MockPart part = new MockPart(name, body.getBytes(StandardCharsets.UTF_8));
        part.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return part;
    }

    private static String sample(int seq, String accuracy, Instant at) {
        return "{\"seq\":" + seq + ",\"latitude\":37.5665,\"longitude\":126.978,\"accuracy_m\":" + accuracy + ",\"recorded_at\":\"" + at + "\"}";
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor auth() {
        return authentication(new UsernamePasswordAuthenticationToken(new AuthenticatedUser(USER), null, List.of()));
    }
}
