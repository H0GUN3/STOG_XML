package com.stog.backend;

import java.io.InputStream;
import java.util.UUID;

import jakarta.annotation.PostConstruct;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Record photos use the cover image pipeline (validation, re-encoding, private files) in their own "records" area. */
@Component
final class RecordPhotoStorage {
    private final TripCoverStorage images;

    RecordPhotoStorage(@Value("${stog.media.root:}") String root) { this.images = new TripCoverStorage(root, "records"); }

    @PostConstruct
    void initialize() { images.initialize(); }

    TripCoverStorage.Stage stage(InputStream input, long declaredSize, String mediaType) { return images.stage(input, declaredSize, mediaType); }
    TripCoverStorage.Stage commit(TripCoverStorage.Stage stage, UUID storageKey) { return images.commitStage(stage, storageKey); }
    void markCommitted(UUID storageKey) { images.markCommitted(storageKey); }
    void discard(TripCoverStorage.Stage stage) { images.discard(stage); }
    void delete(UUID storageKey) { images.deleteFinal(storageKey); }
    byte[] read(UUID storageKey, boolean thumbnail, long expectedSize) { return images.read(storageKey, thumbnail, expectedSize); }
}
