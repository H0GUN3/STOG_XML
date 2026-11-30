package com.stog.backend;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/trips/{tripId}")
final class TripScheduleController {
    private final TripScheduleService schedule;
    private final TripEventStream stream;

    TripScheduleController(TripScheduleService schedule, TripEventStream stream) { this.schedule = schedule; this.stream = stream; }

    @GetMapping("/schedule")
    ResponseEntity<ScheduleResponse> read(@PathVariable String tripId, Authentication authentication) {
        TripScheduleService.Schedule result = schedule.schedule(principal(authentication), TripProductController.canonicalUuid(tripId));
        List<ItemResponse> items = result.items().stream().map(item -> new ItemResponse(item.tripItemId(), item.placeId(), item.date(), item.sortOrder(),
            new PlaceResponse(item.name(), item.latitude(), item.longitude()))).toList();
        return ResponseEntity.ok().header("Cache-Control", "private, no-store").body(new ScheduleResponse(result.tripId(), result.planVersion(), items));
    }

    @PutMapping(value = "/trip-items/{itemId}/placement", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<VersionResponse> place(@PathVariable String tripId, @PathVariable String itemId, @Valid @RequestBody PlacementRequest request,
            Authentication authentication) {
        if (request.position() != null && request.position() < 1) throw invalid();
        long version = schedule.place(principal(authentication), TripProductController.canonicalUuid(tripId), TripProductController.canonicalUuid(itemId),
            date(request.scheduleDate()), request.position(), nonNegative(request.expectedPlanVersion()), TripProductController.canonicalUuid(request.requestId()));
        return ResponseEntity.ok().header("Cache-Control", "private, no-store").body(new VersionResponse(version));
    }

    @PutMapping(value = "/schedule/days/{date}/order", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<VersionResponse> orderDay(@PathVariable String tripId, @PathVariable String date, @Valid @RequestBody OrderRequest request,
            Authentication authentication) {
        if (request.tripItemIds() == null || request.tripItemIds().isEmpty() || request.tripItemIds().size() > 500) throw invalid();
        List<UUID> order = request.tripItemIds().stream().map(TripProductController::canonicalUuid).toList();
        if (new java.util.HashSet<>(order).size() != order.size()) throw invalid();
        long version = schedule.orderDay(principal(authentication), TripProductController.canonicalUuid(tripId), date(date), order,
            nonNegative(request.expectedPlanVersion()), TripProductController.canonicalUuid(request.requestId()));
        return ResponseEntity.ok().header("Cache-Control", "private, no-store").body(new VersionResponse(version));
    }

    @DeleteMapping(value = "/trip-items/{itemId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<VersionResponse> remove(@PathVariable String tripId, @PathVariable String itemId, @Valid @RequestBody CommandRequest request,
            Authentication authentication) {
        long version = schedule.remove(principal(authentication), TripProductController.canonicalUuid(tripId), TripProductController.canonicalUuid(itemId),
            nonNegative(request.expectedPlanVersion()), TripProductController.canonicalUuid(request.requestId()));
        return ResponseEntity.ok().header("Cache-Control", "private, no-store").body(new VersionResponse(version));
    }

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter events(@PathVariable String tripId, Authentication authentication) {
        UUID trip = TripProductController.canonicalUuid(tripId);
        return stream.open(trip, schedule.version(principal(authentication), trip));
    }

    private static LocalDate date(String value) {
        if (value == null) return null;
        try { return LocalDate.parse(value); } catch (DateTimeParseException exception) { throw invalid(); }
    }

    private static long nonNegative(Long value) { if (value == null || value < 0) throw invalid(); return value; }

    private static TripCollaborationException invalid() { return new TripCollaborationException(400, "INVALID_REQUEST", "The request is invalid"); }

    private static UUID principal(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedUser user))
            throw new TripCollaborationException(401, "AUTHENTICATION_REQUIRED", "Authentication is required");
        return user.userId();
    }

    record PlacementRequest(@JsonProperty("schedule_date") String scheduleDate, Integer position,
        @JsonProperty("expected_plan_version") @NotNull Long expectedPlanVersion, @JsonProperty("request_id") @NotNull String requestId) {}
    record OrderRequest(@JsonProperty("trip_item_ids") List<String> tripItemIds,
        @JsonProperty("expected_plan_version") @NotNull Long expectedPlanVersion, @JsonProperty("request_id") @NotNull String requestId) {}
    record CommandRequest(@JsonProperty("expected_plan_version") @NotNull Long expectedPlanVersion, @JsonProperty("request_id") @NotNull String requestId) {}
    record VersionResponse(@JsonProperty("plan_version") long planVersion) {}
    record ScheduleResponse(@JsonProperty("trip_id") UUID tripId, @JsonProperty("plan_version") long planVersion, List<ItemResponse> items) {}
    record ItemResponse(@JsonProperty("trip_item_id") UUID tripItemId, @JsonProperty("place_id") UUID placeId,
        @JsonProperty("schedule_date") LocalDate scheduleDate, @JsonProperty("sort_order") long sortOrder, PlaceResponse place) {}
    record PlaceResponse(String name, java.math.BigDecimal latitude, java.math.BigDecimal longitude) {}
}
