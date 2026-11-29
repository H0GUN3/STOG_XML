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

    PlaceImportController(PlaceImportService service, PlaceCatalogService places) { this.service = service; this.places = places; }

    @PostMapping
    ResponseEntity<JobResponse> create(@Valid @RequestBody CreateRequest request, Authentication authentication) {
        PlaceImportService.Job job = service.submit(principal(authentication), request.url(), TripProductController.canonicalUuid(request.requestId()));
        return ResponseEntity.status(202).header("Cache-Control", "private, no-store").body(response(job));
    }

    @GetMapping("/{jobId}")
    ResponseEntity<JobResponse> job(@PathVariable String jobId, Authentication authentication) {
        PlaceImportService.Job job = service.job(principal(authentication), TripProductController.canonicalUuid(jobId));
        return ResponseEntity.ok().header("Cache-Control", "private, no-store").body(response(job));
    }

    private JobResponse response(PlaceImportService.Job job) {
        List<CandidateResponse> candidates = job.candidates().stream().map(candidate -> new CandidateResponse(candidate.name(), candidate.address(),
            candidate.matchStatus(), candidate.placeId() == null ? null : place(candidate.placeId()))).toList();
        return new JobResponse(job.jobId(), job.status(), job.failureCode(), candidates);
    }

    private PlaceResponse place(UUID placeId) {
        try {
            PlaceCatalogService.Place place = places.detail(placeId);
            return new PlaceResponse(place.placeId(), place.name(), place.category(), place.regionLabel(), place.address(), place.imageUrl());
        } catch (PlaceCatalogException missing) {
            return null;
        }
    }

    private static UUID principal(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedUser user))
            throw new PlaceCatalogException(401, "AUTHENTICATION_REQUIRED", "Authentication is required");
        return user.userId();
    }

    record CreateRequest(@NotNull String url, @JsonProperty("request_id") @NotNull String requestId) {}
    record JobResponse(@JsonProperty("job_id") UUID jobId, String status, @JsonProperty("failure_code") String failureCode, List<CandidateResponse> candidates) {}
    record CandidateResponse(String name, String address, @JsonProperty("match_status") String matchStatus, PlaceResponse place) {}
    record PlaceResponse(@JsonProperty("place_id") UUID placeId, String name, String category, @JsonProperty("region_label") String regionLabel,
        String address, @JsonProperty("image_url") String imageUrl) {}
}
