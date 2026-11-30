package com.stog.backend;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class TripPhotoService {
    static final int MAX_PHOTOS_PER_TRIP = 500;
    static final int MAX_LIST = 500;

    record Photo(UUID photoId, UUID uploaderUserId, String uploaderName, boolean mine, int width, int height, OffsetDateTime createdAt) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final SocialImageStorage images;

    TripPhotoService(JdbcTemplate jdbc, PlatformTransactionManager transactions, SocialImageStorage images) {
        this.jdbc = jdbc; this.transaction = new TransactionTemplate(transactions); this.images = images;
    }

    List<Photo> list(UUID viewer, UUID tripId) {
        requireMember(viewer, tripId);
        return jdbc.query("SELECT p.id,p.uploader_user_id,u.display_name,p.width,p.height,p.created_at FROM trip_photo p "
                + "JOIN stog_user u ON u.id=p.uploader_user_id WHERE p.trip_id=? ORDER BY p.created_at DESC, p.id DESC LIMIT " + MAX_LIST,
            (rs, row) -> new Photo(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                viewer.equals(rs.getObject(2, UUID.class)), rs.getInt(4), rs.getInt(5), rs.getObject(6, OffsetDateTime.class)),
            tripId);
    }

    Photo upload(UUID uploader, UUID tripId, UUID requestId, SocialImageStorage.Image image) {
        requireMember(uploader, tripId);
        Photo prior = byRequest(uploader, tripId, requestId);
        if (prior != null) return prior;
        SocialImageStorage.Stored stored = images.store(SocialImageStorage.Area.TRIP_PHOTOS, image);
        UUID photoId = UUID.randomUUID();
        try {
            transaction.executeWithoutResult(status -> {
                // Lock the trip row so concurrent uploads cannot pass the per-trip cap together.
                jdbc.queryForObject("SELECT id FROM trip WHERE id=? FOR UPDATE", UUID.class, tripId);
                Integer count = jdbc.queryForObject("SELECT count(*) FROM trip_photo WHERE trip_id=?", Integer.class, tripId);
                if (count != null && count >= MAX_PHOTOS_PER_TRIP)
                    throw new SocialException(409, "TRIP_PHOTO_LIMIT", "The trip already has the maximum number of photos");
                jdbc.update("INSERT INTO trip_photo(id,trip_id,uploader_user_id,request_id,storage_key,byte_size,thumbnail_byte_size,width,height) "
                        + "VALUES (?,?,?,?,?,?,?,?,?)", photoId, tripId, uploader, requestId, stored.key(), stored.byteSize(),
                    stored.thumbnailByteSize(), stored.width(), stored.height());
            });
        } catch (DuplicateKeyException race) {
            images.delete(SocialImageStorage.Area.TRIP_PHOTOS, stored.key());
            Photo winner = byRequest(uploader, tripId, requestId);
            if (winner == null) throw SocialException.requestReused();
            return winner;
        } catch (RuntimeException failure) {
            images.delete(SocialImageStorage.Area.TRIP_PHOTOS, stored.key());
            throw failure;
        }
        images.markCommitted(SocialImageStorage.Area.TRIP_PHOTOS, stored.key());
        return photo(uploader, tripId, photoId);
    }

    byte[] read(UUID viewer, UUID tripId, UUID photoId, boolean thumbnail) {
        requireMember(viewer, tripId);
        List<Object[]> rows = jdbc.query("SELECT storage_key,byte_size,thumbnail_byte_size FROM trip_photo WHERE id=? AND trip_id=?",
            (rs, row) -> new Object[] {rs.getObject(1, UUID.class), rs.getLong(2), rs.getLong(3)}, photoId, tripId);
        if (rows.isEmpty()) throw notFound();
        Object[] row = rows.get(0);
        return images.read(SocialImageStorage.Area.TRIP_PHOTOS, (UUID) row[0], thumbnail, (Long) (thumbnail ? row[2] : row[1]));
    }

    void delete(UUID viewer, UUID tripId, UUID photoId) {
        requireMember(viewer, tripId);
        List<UUID> keys = jdbc.query("DELETE FROM trip_photo WHERE id=? AND trip_id=? AND uploader_user_id=? RETURNING storage_key",
            (rs, row) -> rs.getObject(1, UUID.class), photoId, tripId, viewer);
        if (keys.isEmpty()) throw notFound();
        images.delete(SocialImageStorage.Area.TRIP_PHOTOS, keys.get(0));
    }

    private Photo byRequest(UUID uploader, UUID tripId, UUID requestId) {
        List<UUID> ids = jdbc.query("SELECT id FROM trip_photo WHERE uploader_user_id=? AND request_id=? AND trip_id=?",
            (rs, row) -> rs.getObject(1, UUID.class), uploader, requestId, tripId);
        return ids.isEmpty() ? null : photo(uploader, tripId, ids.get(0));
    }

    private Photo photo(UUID viewer, UUID tripId, UUID photoId) {
        return list(viewer, tripId).stream().filter(photo -> photo.photoId().equals(photoId)).findFirst().orElseThrow(TripPhotoService::notFound);
    }

    private void requireMember(UUID user, UUID tripId) {
        Boolean member = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM trip_member m JOIN trip t ON t.id=m.trip_id "
            + "WHERE m.trip_id=? AND m.user_id=? AND t.deleted_at IS NULL)", Boolean.class, tripId, user);
        if (!Boolean.TRUE.equals(member)) throw new SocialException(404, "TRIP_NOT_FOUND", "The trip was not found");
    }

    private static SocialException notFound() { return new SocialException(404, "TRIP_PHOTO_NOT_FOUND", "The photo was not found"); }
}
