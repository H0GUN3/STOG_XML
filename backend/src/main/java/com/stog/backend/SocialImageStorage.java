package com.stog.backend;

import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

import jakarta.annotation.PostConstruct;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.InputStreamSource;
import org.springframework.stereotype.Component;

/**
 * Profile images, gallery post images and trip album photos use the cover pipeline (container validation, re-encoding to
 * JPEG with a 2048px display and 512px thumbnail, private files) in their own "profiles", "posts" and "trip-photos" areas.
 */
@Component
final class SocialImageStorage {
    static final long MAX_UPLOAD = 4L * 1024 * 1024;

    enum Area { PROFILES, POSTS, TRIP_PHOTOS }

    record Image(String mediaType, long size, InputStreamSource source) {}
    record Stored(UUID key, long byteSize, long thumbnailByteSize, int width, int height, byte[] sha256) {}

    private final TripCoverStorage profiles;
    private final TripCoverStorage posts;
    private final TripCoverStorage tripPhotos;

    SocialImageStorage(@Value("${stog.media.root:}") String root) {
        this.profiles = new TripCoverStorage(root, "profiles");
        this.posts = new TripCoverStorage(root, "posts");
        this.tripPhotos = new TripCoverStorage(root, "trip-photos");
    }

    @PostConstruct
    void initialize() { profiles.initialize(); posts.initialize(); tripPhotos.initialize(); }

    /** Validates, re-encodes and moves the image to its final (not yet committed) place under a new key. */
    Stored store(Area area, Image image) {
        if (image.size() < 1) throw invalidImage();
        // The server decoder reads JPEG and PNG only; WebP is rejected rather than stored unreadable.
        if (!"image/jpeg".equals(image.mediaType()) && !"image/png".equals(image.mediaType())) throw invalidImage();
        if (image.size() > MAX_UPLOAD) throw new SocialException(413, "IMAGE_TOO_LARGE", "The image is too large");
        TripCoverStorage storage = storage(area);
        try (InputStream input = image.source().getInputStream()) {
            TripCoverStorage.Stage stage = storage.stage(input, image.size(), image.mediaType());
            UUID key = UUID.randomUUID();
            try { storage.commitStage(stage, key); }
            catch (RuntimeException failure) { storage.discard(stage); throw failure; }
            return new Stored(key, stage.displaySize(), stage.thumbnailSize(), stage.displayWidth(), stage.displayHeight(), stage.inputSha256());
        } catch (TripCoverException exception) {
            throw translate(exception);
        } catch (IOException exception) {
            throw storageFailed();
        }
    }

    void markCommitted(Area area, UUID key) {
        try { storage(area).markCommitted(key); } catch (TripCoverException exception) { throw translate(exception); }
    }

    void delete(Area area, UUID key) { storage(area).deleteFinal(key); }

    byte[] read(Area area, UUID key, boolean thumbnail, long expectedSize) {
        try { return storage(area).read(key, thumbnail, expectedSize); } catch (TripCoverException exception) { throw translate(exception); }
    }

    private TripCoverStorage storage(Area area) {
        return switch (area) { case PROFILES -> profiles; case POSTS -> posts; case TRIP_PHOTOS -> tripPhotos; };
    }

    private static SocialException translate(TripCoverException exception) {
        return switch (exception.status()) {
            case 400 -> invalidImage();
            case 413 -> new SocialException(413, "IMAGE_TOO_LARGE", "The image is too large");
            default -> storageFailed();
        };
    }

    private static SocialException invalidImage() { return new SocialException(400, "INVALID_IMAGE", "The image is invalid"); }
    private static SocialException storageFailed() { return new SocialException(503, "MEDIA_STORAGE_FAILED", "The image could not be stored"); }
}
