package com.stog.backend;

import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
final class RecordController {
    private final RecordService records;
    private final RecordSessionService sessions;

    RecordController(RecordService records, RecordSessionService sessions) { this.records = records; this.sessions = sessions; }

    @PostMapping(value = "/api/records", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<SavedResponse> create(@RequestPart("image") MultipartFile image, @Valid @RequestPart("record") RecordRequest request, Authentication authentication) {
        UUID owner = principal(authentication);
        if (image.isEmpty() || !"image/jpeg".equals(image.getContentType()) && !"image/png".equals(image.getContentType())) throw RecordService.invalid();
        RecordService.Draft draft = new RecordService.Draft(TripProductController.canonicalUuid(request.requestId()), request.latitude(), request.longitude(),
            request.accuracyM(), instant(request.capturedAt()), blankToNull(request.memo()), request.visibility(),
            request.tripId() == null ? null : TripProductController.canonicalUuid(request.tripId()));
        try {
            RecordService.Saved saved = records.create(owner, draft, image.getContentType(), image.getSize(), image.getInputStream());
            return ResponseEntity.status(saved.created() ? 201 : 200).header("Cache-Control", "private, no-store")
                .body(new SavedResponse(saved.recordId(), saved.cellId(), saved.cellActivated(), saved.cellCount()));
        } catch (IOException exception) {
            throw new RecordException(503, "MEDIA_STORAGE_FAILED", "The photo could not be stored");
        }
    }

    @GetMapping("/api/records/summary")
    ResponseEntity<SummaryResponse> summary(Authentication authentication) {
        UUID owner = principal(authentication);
        return privateJson(new SummaryResponse(records.cellCount(owner), records.regionCount(owner)));
    }

    @GetMapping("/api/records/cells")
    ResponseEntity<CellsResponse> cells(@RequestParam double south, @RequestParam double west, @RequestParam double north, @RequestParam double east,
            Authentication authentication) {
        List<CellResponse> cells = records.cellsIn(principal(authentication), south, west, north, east).stream().map(cell -> new CellResponse(cell.cellId(),
            cell.boundary().stream().map(point -> List.of(point.lng, point.lat)).toList(), cell.latestRecordId(), cell.recordCount(), cell.source(), cell.region(), cell.province())).toList();
        return privateJson(new CellsResponse(cells));
    }

    @GetMapping("/api/records/cells/{cellId}")
    ResponseEntity<CellRecordsResponse> cellRecords(@PathVariable String cellId, Authentication authentication) {
        List<EntryResponse> entries = records.cellRecords(principal(authentication), cellId).stream()
            .map(entry -> new EntryResponse(entry.recordId(), entry.memo(), entry.visibility(), entry.capturedAt(), entry.tripId())).toList();
        return privateJson(new CellRecordsResponse(cellId, entries));
    }

    @GetMapping("/api/records")
    ResponseEntity<TripRecordsResponse> tripRecords(@RequestParam("trip_id") String tripId, Authentication authentication) {
        List<EntryResponse> entries = records.tripRecords(principal(authentication), TripProductController.canonicalUuid(tripId)).stream()
            .map(entry -> new EntryResponse(entry.recordId(), entry.memo(), entry.visibility(), entry.capturedAt(), entry.tripId())).toList();
        return privateJson(new TripRecordsResponse(entries));
    }

    @GetMapping("/api/records/{recordId}/thumbnail")
    ResponseEntity<byte[]> thumbnail(@PathVariable String recordId, Authentication authentication) { return photo(recordId, authentication, true); }

    @GetMapping("/api/records/{recordId}/file")
    ResponseEntity<byte[]> file(@PathVariable String recordId, Authentication authentication) { return photo(recordId, authentication, false); }

    @PostMapping(value = "/api/record-sessions", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<SessionResponse> start(@Valid @RequestBody StartRequest request, Authentication authentication) {
        return privateJson(session(sessions.start(principal(authentication), TripProductController.canonicalUuid(request.tripId()),
            TripProductController.canonicalUuid(request.requestId()))));
    }

    @GetMapping("/api/record-sessions/open")
    ResponseEntity<SessionResponse> open(Authentication authentication) {
        RecordSessionService.Session session = sessions.open(principal(authentication));
        return session == null ? ResponseEntity.noContent().build() : privateJson(session(session));
    }

    @PostMapping("/api/record-sessions/{sessionId}/pause")
    ResponseEntity<SessionResponse> pause(@PathVariable String sessionId, Authentication authentication) { return change(sessionId, "PAUSED", authentication); }

    @PostMapping("/api/record-sessions/{sessionId}/resume")
    ResponseEntity<SessionResponse> resume(@PathVariable String sessionId, Authentication authentication) { return change(sessionId, "ACTIVE", authentication); }

    @PostMapping("/api/record-sessions/{sessionId}/end")
    ResponseEntity<SessionResponse> end(@PathVariable String sessionId, Authentication authentication) { return change(sessionId, "ENDED", authentication); }

    @PostMapping(value = "/api/record-sessions/{sessionId}/samples", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<UploadResponse> samples(@PathVariable String sessionId, @Valid @RequestBody SamplesRequest request, Authentication authentication) {
        List<RecordSessionService.Sample> samples = request.samples().stream().map(sample -> new RecordSessionService.Sample(sample.seq(), sample.latitude(),
            sample.longitude(), sample.accuracyM(), instant(sample.recordedAt()))).toList();
        RecordSessionService.Upload upload = sessions.samples(principal(authentication), TripProductController.canonicalUuid(sessionId), samples);
        return privateJson(new UploadResponse(upload.received(), upload.counted(), upload.activatedCells(), upload.cellCount()));
    }

    private ResponseEntity<SessionResponse> change(String sessionId, String target, Authentication authentication) {
        return privateJson(session(sessions.change(principal(authentication), TripProductController.canonicalUuid(sessionId), target)));
    }

    @GetMapping("/api/records/previews")
    ResponseEntity<PreviewsResponse> previews(@RequestParam("ids") String ids, Authentication authentication) {
        List<UUID> recordIds = java.util.Arrays.stream(ids.split(",")).map(String::strip).filter(id -> !id.isEmpty())
            .map(TripProductController::canonicalUuid).distinct().toList();
        if (recordIds.isEmpty() || recordIds.size() > RecordService.MAX_PREVIEWS) throw RecordService.invalid();
        java.util.Map<String, String> encoded = new java.util.LinkedHashMap<>();
        records.previews(principal(authentication), recordIds).forEach((id, bytes) -> encoded.put(id.toString(), java.util.Base64.getEncoder().encodeToString(bytes)));
        return privateJson(new PreviewsResponse(encoded));
    }

    private ResponseEntity<byte[]> photo(String recordId, Authentication authentication, boolean thumbnail) {
        byte[] bytes = records.photo(principal(authentication), TripProductController.canonicalUuid(recordId), thumbnail).bytes();
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).header("Cache-Control", "private, no-store")
            .header("X-Content-Type-Options", "nosniff").contentLength(bytes.length).body(bytes);
    }

    private static SessionResponse session(RecordSessionService.Session session) {
        return new SessionResponse(session.sessionId(), session.tripId(), session.status(), session.startedAt());
    }

    private static Instant instant(String value) {
        try { return Instant.parse(value); } catch (DateTimeParseException | NullPointerException exception) { throw RecordService.invalid(); }
    }

    private static String blankToNull(String value) { return value == null || value.isBlank() ? null : value.strip(); }

    private static <T> ResponseEntity<T> privateJson(T body) { return ResponseEntity.ok().header("Cache-Control", "private, no-store").body(body); }

    private static UUID principal(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedUser user))
            throw new RecordException(401, "AUTHENTICATION_REQUIRED", "Authentication is required");
        return user.userId();
    }

    record RecordRequest(@JsonProperty("request_id") @NotNull String requestId, @NotNull Double latitude, @NotNull Double longitude,
        @JsonProperty("accuracy_m") Double accuracyM, @JsonProperty("captured_at") @NotNull String capturedAt, String memo,
        @NotNull String visibility, @JsonProperty("trip_id") String tripId) {}
    record SavedResponse(@JsonProperty("record_id") UUID recordId, @JsonProperty("cell_id") String cellId,
        @JsonProperty("cell_activated") boolean cellActivated, @JsonProperty("cell_count") long cellCount) {}
    record SummaryResponse(@JsonProperty("cell_count") long cellCount, @JsonProperty("region_count") long regionCount) {}
    record CellsResponse(List<CellResponse> cells) {}
    record PreviewsResponse(java.util.Map<String, String> previews) {}
    record CellResponse(@JsonProperty("cell_id") String cellId, List<List<Double>> boundary, @JsonProperty("latest_record_id") UUID latestRecordId,
        @JsonProperty("record_count") long recordCount, String source, String region, String province) {}
    record CellRecordsResponse(@JsonProperty("cell_id") String cellId, List<EntryResponse> records) {}
    record TripRecordsResponse(List<EntryResponse> records) {}
    record EntryResponse(@JsonProperty("record_id") UUID recordId, String memo, String visibility, @JsonProperty("captured_at") Instant capturedAt,
        @JsonProperty("trip_id") UUID tripId) {}
    record StartRequest(@JsonProperty("trip_id") @NotNull String tripId, @JsonProperty("request_id") @NotNull String requestId) {}
    record SessionResponse(@JsonProperty("session_id") UUID sessionId, @JsonProperty("trip_id") UUID tripId, String status,
        @JsonProperty("started_at") Instant startedAt) {}
    record SampleRequest(@NotNull Integer seq, @NotNull Double latitude, @NotNull Double longitude, @JsonProperty("accuracy_m") @NotNull Double accuracyM,
        @JsonProperty("recorded_at") @NotNull String recordedAt) {}
    record SamplesRequest(@NotNull List<@Valid SampleRequest> samples) {}
    record UploadResponse(int received, int counted, @JsonProperty("activated_cells") int activatedCells, @JsonProperty("cell_count") long cellCount) {}
}
