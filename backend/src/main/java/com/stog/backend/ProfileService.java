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

/** SOCIAL-001 profiles: name, bio, profile image and the counters shown on a profile. SOCIAL-002 follows and blocks between users. */
@Service
final class ProfileService {
    static final int MAX_BIO = 150;
    /** Upper bound of the blocked-users list; one person blocking more is not expected, and the newest blocks come first. */
    static final int MAX_BLOCKED = 200;
    /** Columns of the common author/user object for a stog_user aliased {@code u}. */
    static final String USER_COLUMNS = "u.id,u.display_name,u.profile_image_key IS NOT NULL";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final SocialImageStorage images;
    private final NotificationService notifications;

    record UserRef(UUID userId, String displayName, boolean hasProfileImage) {}
    record Profile(UUID userId, String displayName, String realName, String bio, boolean hasProfileImage, long cellCount, long tripCount, long likeCount,
        long postCount, long regionCount, boolean me, long followerCount, long followingCount, boolean following, boolean blocked) {}
    record FollowState(boolean following, long followerCount) {}
    /** A PATCH: null fields stay unchanged; an empty bio or real name removes it. */
    record Change(String displayName, String realName, String bio) {}

    ProfileService(JdbcTemplate jdbc, PlatformTransactionManager transactions, SocialImageStorage images, NotificationService notifications) {
        this.jdbc = jdbc; this.transaction = new TransactionTemplate(transactions); this.images = images; this.notifications = notifications;
    }

    /** SQL condition: a block exists between users {@code a} and {@code b} in either direction. Each expression appears twice (a, b, b, a). */
    static String blocked(String a, String b) {
        return "EXISTS (SELECT 1 FROM user_block ub WHERE (ub.blocker_user_id=" + a + " AND ub.blocked_user_id=" + b + ") OR (ub.blocker_user_id=" + b
            + " AND ub.blocked_user_id=" + a + "))";
    }

    static UserRef user(ResultSet rs, int first) throws SQLException {
        return new UserRef(rs.getObject(first, UUID.class), rs.getString(first + 1), rs.getBoolean(first + 2));
    }

    Profile profile(UUID viewer, UUID userId) {
        List<Profile> rows = jdbc.query("SELECT u.id,u.display_name,u.bio,u.profile_image_key IS NOT NULL,u.real_name,"
                + "(SELECT count(*) FROM user_cell c WHERE c.owner_user_id=u.id),"
                + "(SELECT count(*) FROM trip_member m JOIN trip t ON t.id=m.trip_id WHERE m.user_id=u.id AND t.deleted_at IS NULL),"
                + "(SELECT count(*) FROM post_like l JOIN post p ON p.id=l.post_id WHERE p.author_user_id=u.id AND p.visibility='PUBLIC' AND " + PostService.VISIBLE + "),"
                + "(SELECT count(*) FROM post p WHERE p.author_user_id=u.id AND p.visibility='PUBLIC' AND " + PostService.VISIBLE + "),"
                + "(SELECT count(DISTINCT c.sigungu_code) FROM user_cell c WHERE c.owner_user_id=u.id AND c.sigungu_code IS NOT NULL),"
                + "(SELECT count(*) FROM user_follow f WHERE f.followee_user_id=u.id),(SELECT count(*) FROM user_follow f WHERE f.follower_user_id=u.id),"
                + "EXISTS (SELECT 1 FROM user_follow f WHERE f.follower_user_id=? AND f.followee_user_id=u.id),"
                + "EXISTS (SELECT 1 FROM user_block b WHERE b.blocker_user_id=? AND b.blocked_user_id=u.id) "
                // Someone who blocked the viewer looks like a missing user; a user the viewer blocked stays visible with is_blocked.
                + "FROM stog_user u WHERE u.id=? AND NOT EXISTS (SELECT 1 FROM user_block b WHERE b.blocker_user_id=u.id AND b.blocked_user_id=?)",
            (rs, row) -> new Profile(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(5), rs.getString(3), rs.getBoolean(4), rs.getLong(6), rs.getLong(7),
                rs.getLong(8), rs.getLong(9), rs.getLong(10), viewer.equals(userId), rs.getLong(11), rs.getLong(12), rs.getBoolean(13), rs.getBoolean(14)),
            viewer, viewer, userId, viewer);
        if (rows.isEmpty()) throw SocialException.userNotFound();
        return rows.get(0);
    }

    /** Idempotent. The followee is notified once per pair, however often the follow is toggled. */
    FollowState follow(UUID me, UUID target) {
        return transaction.execute(status -> {
            lockReachable(me, target);
            if (jdbc.update("INSERT INTO user_follow(follower_user_id,followee_user_id) VALUES (?,?) ON CONFLICT DO NOTHING", me, target) == 1)
                notifications.userFollowed(target, me);
            return followState(me, target);
        });
    }

    FollowState unfollow(UUID me, UUID target) {
        return transaction.execute(status -> {
            lockReachable(me, target);
            jdbc.update("DELETE FROM user_follow WHERE follower_user_id=? AND followee_user_id=?", me, target);
            return followState(me, target);
        });
    }

    /** Idempotent. Follows in both directions end in the same transaction. */
    void block(UUID me, UUID target) {
        transaction.executeWithoutResult(status -> {
            lockPair(me, target);
            jdbc.update("INSERT INTO user_block(blocker_user_id,blocked_user_id) VALUES (?,?) ON CONFLICT DO NOTHING", me, target);
            jdbc.update("DELETE FROM user_follow WHERE (follower_user_id=? AND followee_user_id=?) OR (follower_user_id=? AND followee_user_id=?)",
                me, target, target, me);
        });
    }

    void unblock(UUID me, UUID target) {
        transaction.executeWithoutResult(status -> {
            lockPair(me, target);
            jdbc.update("DELETE FROM user_block WHERE blocker_user_id=? AND blocked_user_id=?", me, target);
        });
    }

    /** The users {@code me} blocked, newest block first, at most {@link #MAX_BLOCKED}. Only the blocker's own list is readable. */
    List<UserRef> blockedUsers(UUID me) {
        return jdbc.query("SELECT " + USER_COLUMNS + " FROM user_block b JOIN stog_user u ON u.id=b.blocked_user_id WHERE b.blocker_user_id=? "
            + "ORDER BY b.created_at DESC,u.id LIMIT " + MAX_BLOCKED, (rs, row) -> user(rs, 1), me);
    }

    /**
     * Locks both users in id order so a follow and a block of the same pair cannot interleave (a follow committed after a block's cleanup).
     * NO KEY UPDATE leaves inserts that only reference the users unblocked.
     */
    private void lockPair(UUID me, UUID target) {
        if (me.equals(target)) throw SocialException.invalid();
        if (jdbc.queryForList("SELECT id FROM stog_user WHERE id IN (?,?) ORDER BY id FOR NO KEY UPDATE", UUID.class, me, target).size() != 2)
            throw SocialException.userNotFound();
    }

    private void lockReachable(UUID me, UUID target) {
        lockPair(me, target);
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT " + blocked("?", "?"), Boolean.class, me, target, target, me)))
            throw SocialException.userNotFound();
    }

    private FollowState followState(UUID me, UUID target) {
        return jdbc.queryForObject("SELECT count(*),bool_or(follower_user_id=?) FROM user_follow WHERE followee_user_id=?",
            (rs, row) -> new FollowState(rs.getBoolean(2), rs.getLong(1)), me, target);
    }

    Profile update(UUID me, Change change) {
        String name = change.displayName() == null ? null : displayName(change.displayName());
        String realName = change.realName() == null || change.realName().isBlank() ? null : displayName(change.realName());
        String bio = change.bio() == null ? null : bio(change.bio());
        if (jdbc.update("UPDATE stog_user SET display_name=COALESCE(?,display_name),real_name=CASE WHEN ? THEN ? ELSE real_name END,"
                + "bio=CASE WHEN ? THEN ? ELSE bio END WHERE id=?",
                name, change.realName() != null, realName, change.bio() != null, bio, me) == 0) throw SocialException.userNotFound();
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
