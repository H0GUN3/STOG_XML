package com.stog.backend;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** SOCIAL-001 profiles: name, bio, profile image and the counters shown on a profile. */
@Service
final class ProfileService {
    static final int MAX_BIO = 150;
    /** Columns of the common author/user object for a stog_user aliased {@code u}. */
    static final String USER_COLUMNS = "u.id,u.display_name,u.profile_image_key IS NOT NULL";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final SocialImageStorage images;

    record UserRef(UUID userId, String displayName, boolean hasProfileImage) {}
    record Profile(UUID userId, String displayName, String bio, boolean hasProfileImage, long cellCount, long tripCount, long likeCount,
        long postCount, long regionCount, boolean me) {}
    /** A PATCH: null fields stay unchanged; an empty bio removes it. */
    record Change(String displayName, String bio) {}

    ProfileService(JdbcTemplate jdbc, PlatformTransactionManager transactions, SocialImageStorage images) {
        this.jdbc = jdbc; this.transaction = new TransactionTemplate(transactions); this.images = images;
    }

    static UserRef user(ResultSet rs, int first) throws SQLException {
        return new UserRef(rs.getObject(first, UUID.class), rs.getString(first + 1), rs.getBoolean(first + 2));
    }

    Profile profile(UUID viewer, UUID userId) {
        List<Profile> rows = jdbc.query("SELECT u.id,u.display_name,u.bio,u.profile_image_key IS NOT NULL,"
                + "(SELECT count(*) FROM user_cell c WHERE c.owner_user_id=u.id),"
                + "(SELECT count(*) FROM trip_member m JOIN trip t ON t.id=m.trip_id WHERE m.user_id=u.id AND t.deleted_at IS NULL),"
                + "(SELECT count(*) FROM post_like l JOIN post p ON p.id=l.post_id WHERE p.author_user_id=u.id AND " + PostService.VISIBLE + "),"
                + "(SELECT count(*) FROM post p WHERE p.author_user_id=u.id AND " + PostService.VISIBLE + "),"
                + "(SELECT count(DISTINCT c.sigungu_code) FROM user_cell c WHERE c.owner_user_id=u.id AND c.sigungu_code IS NOT NULL) "
                + "FROM stog_user u WHERE u.id=?",
            (rs, row) -> new Profile(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getBoolean(4), rs.getLong(5), rs.getLong(6),
                rs.getLong(7), rs.getLong(8), rs.getLong(9), viewer.equals(userId)), userId);
        if (rows.isEmpty()) throw SocialException.userNotFound();
        return rows.get(0);
    }

    Profile update(UUID me, Change change) {
        String name = change.displayName() == null ? null : displayName(change.displayName());
        String bio = change.bio() == null ? null : bio(change.bio());
        if (jdbc.update("UPDATE stog_user SET display_name=COALESCE(?,display_name),bio=CASE WHEN ? THEN ? ELSE bio END WHERE id=?",
                name, change.bio() != null, bio, me) == 0) throw SocialException.userNotFound();
        return profile(me, me);
    }

    Profile setImage(UUID me, SocialImageStorage.Image image) {
        SocialImageStorage.Stored stored = images.store(SocialImageStorage.Area.PROFILES, image);
        UUID previous;
        try {
            previous = transaction.execute(status -> {
                List<UUID> old = jdbc.query("SELECT profile_image_key FROM stog_user WHERE id=? FOR UPDATE", (rs, row) -> rs.getObject(1, UUID.class), me);
                if (old.isEmpty()) throw SocialException.userNotFound();
                jdbc.update("UPDATE stog_user SET profile_image_key=?,profile_image_byte_size=?,profile_image_thumbnail_byte_size=? WHERE id=?",
                    stored.key(), stored.byteSize(), stored.thumbnailByteSize(), me);
                return old.get(0);
            });
        } catch (RuntimeException failure) {
            images.delete(SocialImageStorage.Area.PROFILES, stored.key());
            throw failure;
        }
        images.markCommitted(SocialImageStorage.Area.PROFILES, stored.key());
        if (previous != null) images.delete(SocialImageStorage.Area.PROFILES, previous);
        return profile(me, me);
    }

    Profile removeImage(UUID me) {
        UUID previous = transaction.execute(status -> {
            List<UUID> old = jdbc.query("SELECT profile_image_key FROM stog_user WHERE id=? FOR UPDATE", (rs, row) -> rs.getObject(1, UUID.class), me);
            if (old.isEmpty()) throw SocialException.userNotFound();
            jdbc.update("UPDATE stog_user SET profile_image_key=NULL,profile_image_byte_size=NULL,profile_image_thumbnail_byte_size=NULL WHERE id=?", me);
            return old.get(0);
        });
        if (previous != null) images.delete(SocialImageStorage.Area.PROFILES, previous);
        return profile(me, me);
    }

    byte[] image(UUID userId, boolean thumbnail) {
        List<Object[]> rows = jdbc.query("SELECT profile_image_key,profile_image_byte_size,profile_image_thumbnail_byte_size FROM stog_user WHERE id=?",
            (rs, row) -> new Object[] {rs.getObject(1, UUID.class), rs.getLong(2), rs.getLong(3)}, userId);
        if (rows.isEmpty()) throw SocialException.userNotFound();
        Object[] row = rows.get(0);
        if (row[0] == null) throw new SocialException(404, "PROFILE_IMAGE_NOT_FOUND", "The profile image was not found");
        return images.read(SocialImageStorage.Area.PROFILES, (UUID) row[0], thumbnail, (Long) (thumbnail ? row[2] : row[1]));
    }

    static String displayName(String raw) {
        try { return AuthService.displayName(raw); } catch (AuthException exception) { throw SocialException.invalid(); }
    }

    /** 0..150 code points after trimming; empty means "remove". Line breaks are allowed, other control characters are not. */
    static String bio(String raw) {
        String value = Normalizer.normalize(raw, Normalizer.Form.NFC).strip();
        if (value.codePointCount(0, value.length()) > MAX_BIO || value.codePoints().anyMatch(point -> point != '\n' && Character.isISOControl(point)))
            throw SocialException.invalid();
        return value.isEmpty() ? null : value;
    }
}
