package com.stog.backend;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** SCHEDULE-SYNC-001 HTTP contract: wire mapping, validation before the service, error envelopes, and the SSE payload. */
@WebMvcTest(TripScheduleController.class)
@Import({SecurityConfig.class, ApiErrorHandler.class, JsonConfig.class, TripEventStream.class})
@EnableWebSecurity
class TripScheduleControllerTest {
    @Autowired MockMvc mvc;
    @Autowired TripEventStream stream;
    @MockitoBean TripScheduleService schedule;

    private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-000000000021");
    private static final UUID TRIP = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID ITEM = UUID.fromString("00000000-0000-0000-0000-000000000022");
    private static final UUID OTHER_ITEM = UUID.fromString("00000000-0000-0000-0000-000000000023");
    private static final UUID PLACE = UUID.fromString("00000000-0000-0000-0000-000000000024");
    private static final UUID REQUEST = UUID.fromString("00000000-0000-0000-0000-0000000000f5");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 2);

    @Test
    void scheduleReadSerializesOrderedDayItemsWithPlanVersion() throws Exception {
        when(schedule.schedule(USER, TRIP)).thenReturn(new TripScheduleService.Schedule(TRIP, 6, List.of(
            new TripScheduleService.Scheduled(ITEM, PLACE, DAY, 1, "성산일출봉", new BigDecimal("33.458000"), new BigDecimal("126.942000")),
            new TripScheduleService.Scheduled(OTHER_ITEM, PLACE, DAY, 2, null, null, null))));

        mvc.perform(get("/api/trips/{id}/schedule", TRIP).with(auth()))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "private, no-store"))
            .andExpect(jsonPath("$.trip_id").value(TRIP.toString()))
            .andExpect(jsonPath("$.plan_version").value(6))
            .andExpect(jsonPath("$.items[0].trip_item_id").value(ITEM.toString()))
            .andExpect(jsonPath("$.items[0].place_id").value(PLACE.toString()))
            .andExpect(jsonPath("$.items[0].schedule_date").value("2026-12-02"))
            .andExpect(jsonPath("$.items[0].sort_order").value(1))
            .andExpect(jsonPath("$.items[0].place.name").value("성산일출봉"))
            .andExpect(jsonPath("$.items[0].place.latitude").value(33.458))
            .andExpect(jsonPath("$.items[1].sort_order").value(2))
            .andExpect(jsonPath("$.items[1].place.name").value(nullValue()));
    }

    @Test
    void placementPassesDatePositionVersionAndRequestIdToTheSameItem() throws Exception {
        when(schedule.place(USER, TRIP, ITEM, DAY, 2, 3L, REQUEST)).thenReturn(4L);

        mvc.perform(put("/api/trips/{t}/trip-items/{i}/placement", TRIP, ITEM).with(auth()).contentType(MediaType.APPLICATION_JSON)
                .content(placement("\"2026-12-02\"", "2", "3", REQUEST.toString())))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "private, no-store"))
            .andExpect(jsonPath("$.plan_version").value(4));
        verify(schedule).place(USER, TRIP, ITEM, DAY, 2, 3L, REQUEST);
    }

    @Test
    void nullDateMovesBackToBasketAndOmittedPositionAppends() throws Exception {
        when(schedule.place(USER, TRIP, ITEM, null, null, 5L, REQUEST)).thenReturn(6L);

        mvc.perform(put("/api/trips/{t}/trip-items/{i}/placement", TRIP, ITEM).with(auth()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"schedule_date\":null,\"expected_plan_version\":5,\"request_id\":\"" + REQUEST + "\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.plan_version").value(6));
        verify(schedule).place(USER, TRIP, ITEM, null, null, 5L, REQUEST);
    }

    @Test
    void invalidPlacementAndRemoveRequestsNeverReachTheService() throws Exception {
        String request = REQUEST.toString();
        for (String body : List.of(
                placement("\"2026-12-02\"", "0", "3", request),
                placement("\"2026-02-30\"", "1", "3", request),
                placement("\"2026-12-02\"", "1", "-1", request),
                placement("\"2026-12-02\"", "1", "null", request),
                "{\"schedule_date\":\"2026-12-02\",\"expected_plan_version\":3}",
                placement("\"2026-12-02\"", "1", "3", request.toUpperCase()),
                placement("\"2026-12-02\"", "1", "3", request).replace("}", ",\"unknown\":1}"))) {
            mvc.perform(put("/api/trips/{t}/trip-items/{i}/placement", TRIP, ITEM).with(auth()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
        }
        mvc.perform(delete("/api/trips/{t}/trip-items/{i}", TRIP, ITEM).with(auth()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"expected_plan_version\":-2,\"request_id\":\"" + REQUEST + "\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
        mvc.perform(delete("/api/trips/{t}/trip-items/{i}", TRIP, ITEM).with(auth()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"expected_plan_version\":2}"))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(schedule);
    }

    @Test
    void staleVersionAndReusedRequestIdUseConflictEnvelopes() throws Exception {
        when(schedule.place(eq(USER), eq(TRIP), eq(ITEM), any(), any(), anyLong(), eq(REQUEST)))
            .thenThrow(new TripCollaborationException(409, "PLAN_VERSION_CONFLICT", "The trip plan has changed", 9L, null, null));
        mvc.perform(put("/api/trips/{t}/trip-items/{i}/placement", TRIP, ITEM).with(auth()).contentType(MediaType.APPLICATION_JSON)
                .content(placement("\"2026-12-02\"", "1", "3", REQUEST.toString())))
            .andExpect(status().isConflict()).andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(jsonPath("$.error.code").value("PLAN_VERSION_CONFLICT"))
            .andExpect(jsonPath("$.error.current_plan_version").value(9));

        when(schedule.remove(USER, TRIP, ITEM, 3L, REQUEST))
            .thenThrow(new TripCollaborationException(409, "REQUEST_ID_REUSED", "The request id was used for another change"));
        mvc.perform(delete("/api/trips/{t}/trip-items/{i}", TRIP, ITEM).with(auth()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"expected_plan_version\":3,\"request_id\":\"" + REQUEST + "\"}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("REQUEST_ID_REUSED"))
            .andExpect(jsonPath("$.error.current_plan_version").doesNotExist());
    }

    @Test
    void unauthenticatedScheduleRoutesAreRejectedBeforeTheService() throws Exception {
        mvc.perform(get("/api/trips/{id}/schedule", TRIP)).andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.error.code").value("AUTHENTICATION_REQUIRED"));
        mvc.perform(put("/api/trips/{t}/trip-items/{i}/placement", TRIP, ITEM).contentType(MediaType.APPLICATION_JSON)
                .content(placement("null", "1", "0", REQUEST.toString()))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/trips/{id}/events", TRIP)).andExpect(status().isUnauthorized());
        verifyNoInteractions(schedule);
    }

    @Test
    void eventStreamSendsOnlyTripIdAndPlanVersionForItsOwnTrip() throws Exception {
        when(schedule.version(USER, TRIP)).thenReturn(3L);

        MvcResult opened = mvc.perform(get("/api/trips/{id}/events", TRIP).with(auth()).accept(MediaType.TEXT_EVENT_STREAM))
            .andExpect(request().asyncStarted()).andReturn();
        String initial = opened.getResponse().getContentAsString();
        assertTrue(initial.contains("event:plan\n"), initial);
        assertTrue(initial.contains("data:{\"trip_id\":\"" + TRIP + "\",\"plan_version\":3}\n"), initial);

        stream.changed(new TripPlanChangedEvent(UUID.fromString("00000000-0000-0000-0000-0000000000b2"), 99));
        stream.changed(new TripPlanChangedEvent(TRIP, 4));
        String after = opened.getResponse().getContentAsString();
        assertTrue(after.contains("data:{\"trip_id\":\"" + TRIP + "\",\"plan_version\":4}\n"), after);
        assertFalse(after.contains("99"), after);
        assertEquals(2, after.split("event:plan").length - 1, after);
    }

    @Test
    void eventStreamRejectsMembershipFailureBeforeOpening() throws Exception {
        when(schedule.version(USER, TRIP)).thenThrow(new TripCollaborationException(404, "TRIP_NOT_FOUND", "The trip was not found"));
        mvc.perform(get("/api/trips/{id}/events", TRIP).with(auth()))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("TRIP_NOT_FOUND"));
    }

    /** Regression: without an explicit JSON Content-Type the error envelope was not writable for Accept: text/event-stream and the 404 became a servlet error. */
    @Test
    void eventStreamMembershipFailureKeepsJsonEnvelopeForSseClients() throws Exception {
        when(schedule.version(USER, TRIP)).thenThrow(new TripCollaborationException(404, "TRIP_NOT_FOUND", "The trip was not found"));
        mvc.perform(get("/api/trips/{id}/events", TRIP).with(auth()).accept(MediaType.TEXT_EVENT_STREAM))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("TRIP_NOT_FOUND"));
    }

    @Test
    void eventStreamCapsOpenStreamsPerTrip() {
        UUID crowded = UUID.fromString("00000000-0000-0000-0000-0000000000c3");
        for (int index = 0; index < TripEventStream.MAX_PER_TRIP; index++) stream.open(crowded, 1);
        TripCollaborationException rejected = assertThrows(TripCollaborationException.class, () -> stream.open(crowded, 1));
        assertEquals(429, rejected.status());
        assertEquals("TOO_MANY_STREAMS", rejected.code());
    }

    private static String placement(String date, String position, String version, String request) {
        return "{\"schedule_date\":" + date + ",\"position\":" + position + ",\"expected_plan_version\":" + version
            + ",\"request_id\":\"" + request + "\"}";
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor auth() {
        return authentication(new UsernamePasswordAuthenticationToken(new AuthenticatedUser(USER), null, List.of()));
    }
}
