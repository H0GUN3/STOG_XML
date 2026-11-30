package com.stog.backend;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/trips/{tripId}/photos")
public class TripPhotoController {
    private final TripPhotoService photos;

    public TripPhotoController(TripPhotoService photos) { this.photos = photos; }

    @GetMapping
    ResponseEntity<ListResponse> list(@PathVariable String tripId, Authentication authentication) {
        List<PhotoResponse> items = photos.list(ProfileController.principal(authentication), TripProductController.canonicalUuid(tripId))
            .stream().map(TripPhotoController::response).toList();
        return privateJson(200, new ListResponse(items));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<PhotoResponse> upload(@PathVariable String tripId, @RequestPart("image") MultipartFile image,
            @Valid @RequestPart("photo") UploadRequest request, Authentication authentication) {
        TripPhotoService.Photo photo = photos.upload(ProfileController.principal(authentication), TripProductController.canonicalUuid(tripId),
            TripProductController.canonicalUuid(request.requestId()), ProfileController.image(image));
        return privateJson(201, response(photo));
    }

    @GetMapping("/{photoId}")
    ResponseEntity<byte[]> file(@PathVariable String tripId, @PathVariable String photoId,
            @RequestParam(defaultValue = "false") boolean thumbnail, Authentication authentication) {
        return ProfileController.jpeg(photos.read(ProfileController.principal(authentication), TripProductController.canonicalUuid(tripId),
            TripProductController.canonicalUuid(photoId), thumbnail));
    }

    @DeleteMapping("/{photoId}")
    ResponseEntity<Void> delete(@PathVariable String tripId, @PathVariable String photoId, Authentication authentication) {
        photos.delete(ProfileController.principal(authentication), TripProductController.canonicalUuid(tripId), TripProductController.canonicalUuid(photoId));
        return ResponseEntity.noContent().header("Cache-Control", "private, no-store").build();
    }

    private static PhotoResponse response(TripPhotoService.Photo photo) {
        return new PhotoResponse(photo.photoId(), photo.uploaderUserId(), photo.uploaderName(), photo.mine(), photo.width(), photo.height(), photo.createdAt());
    }

    private static <T> ResponseEntity<T> privateJson(int status, T body) {
        return ResponseEntity.status(status).header("Cache-Control", "private, no-store").header("X-Content-Type-Options", "nosniff").body(body);
    }

    record UploadRequest(@JsonProperty("request_id") @NotNull String requestId) {}
    record ListResponse(List<PhotoResponse> items) {}
    record PhotoResponse(@JsonProperty("photo_id") UUID photoId, @JsonProperty("uploader_user_id") UUID uploaderUserId,
        @JsonProperty("uploader_name") String uploaderName, boolean mine, int width, int height,
        @JsonProperty("created_at") OffsetDateTime createdAt) {}
}
