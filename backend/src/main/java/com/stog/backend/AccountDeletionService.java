package com.stog.backend;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deletes an account in one transaction: every personal row goes, trips are handed over or closed, and the user row stays only
 * as an anonymous placeholder because shared trip history (items, covers, command records) still points at it. Stored image
 * files are removed after the commit, so a rolled-back deletion never loses a file.
 */
@Service
final class AccountDeletionService {
    static final String DELETED_NAME = "탈퇴한 사용자";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final TripCollaborationService trips;
    private final SocialImageStorage images;
    private final RecordPhotoStorage recordPhotos;

    AccountDeletionService(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, TripCollaborationService trips,
            SocialImageStorage images, RecordPhotoStorage recordPhotos) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.trips = trips;
        this.images = images;
        this.recordPhotos = recordPhotos;
    }

    private record Files(List<UUID> posts, List<UUID> tripPhotos, List<UUID> records, List<UUID> profile) {}

    void delete(UUID userId) {
        Files files = transactions.execute(status -> {
            List<UUID> locked = jdbc.query("SELECT id FROM stog_user WHERE id=? AND deleted_at IS NULL FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), userId);
            if (locked.isEmpty()) throw AuthException.required();
            trips.removeDeletedAccount(userId);
            Files keys = new Files(
                keys("SELECT p.storage_key FROM post_photo p JOIN post o ON o.id=p.post_id "
                    + "WHERE o.author_user_id=? AND p.storage_key IS NOT NULL", userId),
                keys("SELECT storage_key FROM trip_photo WHERE uploader_user_id=?", userId),
                keys("SELECT storage_key FROM record_entry WHERE owner_user_id=?", userId),
                keys("SELECT profile_image_key FROM stog_user WHERE id=? AND profile_image_key IS NOT NULL", userId));
            jdbc.update("DELETE FROM post WHERE author_user_id=?", userId);
            jdbc.update("DELETE FROM post_like WHERE user_id=?", userId);
            jdbc.update("DELETE FROM post_comment WHERE author_user_id=?", userId);
            jdbc.update("DELETE FROM post_report WHERE reporter_user_id=?", userId);
            jdbc.update("DELETE FROM notification WHERE recipient_user_id=? OR actor_user_id=?", userId, userId);
            jdbc.update("DELETE FROM user_follow WHERE follower_user_id=? OR followee_user_id=?", userId, userId);
            jdbc.update("DELETE FROM user_block WHERE blocker_user_id=? OR blocked_user_id=?", userId, userId);
            jdbc.update("DELETE FROM trip_photo WHERE uploader_user_id=?", userId);
            jdbc.update("DELETE FROM record_entry WHERE owner_user_id=?", userId);
            jdbc.update("DELETE FROM record_session WHERE owner_user_id=?", userId);
            jdbc.update("DELETE FROM user_cell WHERE owner_user_id=?", userId);
            jdbc.update("DELETE FROM place_import_job WHERE owner_user_id=?", userId);
            jdbc.update("UPDATE place_photo SET added_by_user_id=NULL WHERE added_by_user_id=?", userId);
            jdbc.update("DELETE FROM auth_identity WHERE user_id=?", userId);
            jdbc.update("DELETE FROM auth_password_credential WHERE user_id=?", userId);
            jdbc.update("DELETE FROM auth_session WHERE user_id=?", userId);
            jdbc.update("UPDATE stog_user SET display_name=?,real_name=NULL,bio=NULL,profile_image_key=NULL,"
                + "profile_image_byte_size=NULL,profile_image_thumbnail_byte_size=NULL,terms_version=NULL,terms_agreed_at=NULL,"
                + "deleted_at=clock_timestamp() WHERE id=?", DELETED_NAME, userId);
            return keys;
        });
        for (UUID key : files.posts()) images.delete(SocialImageStorage.Area.POSTS, key);
        for (UUID key : files.tripPhotos()) images.delete(SocialImageStorage.Area.TRIP_PHOTOS, key);
        for (UUID key : files.profile()) images.delete(SocialImageStorage.Area.PROFILES, key);
        for (UUID key : files.records()) recordPhotos.delete(key);
    }

    private List<UUID> keys(String sql, UUID userId) {
        return new ArrayList<>(jdbc.queryForList(sql, UUID.class, userId));
    }
}
