package com.stog.backend;

import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/place-imports")
final class PlaceImportController {
    private final PlaceImportService service;
    private final PlaceCatalogService places;
    private final PlaceWebImageService webImages;

    PlaceImportController(PlaceImportService service, PlaceCatalogService places, PlaceWebImageService webImages) { this.service = service; this.places = places; this.webImages = webImages; }

    @PostMapping
    ResponseEntity<JobResponse> create(@Valid @RequestBody CreateRequest request, Authentication authentication) {
        PlaceImportService.Job job = service.submit(principal(authentication), request.url(), request.text(), TripProductController.canonicalUuid(request.requestId()));
        return ResponseEntity.status(202).header("Cache-Control", "private, no-store").body(response(job));
    }

    @GetMapping("/{jobId}")
    ResponseEntity<JobResponse> job(@PathVariable String jobId, Authentication authentication) {
        PlaceImportService.Job job = service.job(principal(authentication), TripProductController.canonicalUuid(jobId));
        return ResponseEntity.ok().header("Cache-Control", "private, no-store").body(response(job));
    }

    /** LINK-IMPORT-003: the user adds an unmatched candidate as a new place; 200 with the candidate now pointing at it. */
    @PostMapping("/{jobId}/candidates/{ordinal}/place")
    ResponseEntity<CandidateResponse> addPlace(@PathVariable String jobId, @PathVariable int ordinal, Authentication authentication) {
        if (ordinal < 0 || ordinal >= InstagramLink.MAX_CANDIDATES) throw new PlaceCatalogException(404, "IMPORT_NOT_FOUND", "The link import was not found");
        PlaceImportService.Candidate candidate = service.addPlace(principal(authentication), TripProductController.canonicalUuid(jobId), ordinal);
        return ResponseEntity.ok().header("Cache-Control", "private, no-store").body(candidate(candidate));
    }

    private JobResponse response(PlaceImportService.Job job) {
        return new JobResponse(job.jobId(), job.status(), job.failureCode(), job.candidates().stream().map(this::candidate).toList());
    }

    private CandidateResponse candidate(PlaceImportService.Candidate candidate) {
        return new CandidateResponse(candidate.ordinal(), candidate.name(), candidate.address(), candidate.matchStatus(),
            candidate.placeId() == null ? null : place(candidate.placeId()));
    }

    private PlaceResponse place(UUID placeId) {
        try {
            PlaceCatalogService.Place place = places.detail(placeId);
            return new PlaceResponse(place.placeId(), place.name(), place.category(), place.regionLabel(), place.address(), webImages.listImageUrl(place.placeId(), place.imageUrl()));
        } catch (PlaceCatalogException missing) {
            return null;
        }
    }

    private static UUID principal(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedUser user))
            throw new PlaceCatalogException(401, "AUTHENTICATION_REQUIRED", "Authentication is required");
        return user.userId();
    }

    record CreateRequest(@NotNull String url, @JsonProperty("request_id") @NotNull String requestId,
        @jakarta.validation.constraints.Size(max = MapShareLink.MAX_TEXT) String text) {}
    record JobResponse(@JsonProperty("job_id") UUID jobId, String status, @JsonProperty("failure_code") String failureCode, List<CandidateResponse> candidates) {}
    record CandidateResponse(int ordinal, String name, String address, @JsonProperty("match_status") String matchStatus, PlaceResponse place) {}
    record PlaceResponse(@JsonProperty("place_id") UUID placeId, String name, String category, @JsonProperty("region_label") String regionLabel,
        String address, @JsonProperty("image_url") String imageUrl) {}
}
