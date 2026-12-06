package com.stog.backend;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * SOCIAL-001 in-app notifications. Writers run inside the caller's transaction, so a notification exists exactly when its
 * action committed. Nobody is notified about their own action, and one like notification exists per (recipient, actor, post).
 * SOCIAL-002: no notification is created between users with a block in either direction, and existing ones are hidden while it lasts.
 * PUSH-001: every notification actually created is also pushed to the recipient's phones after commit.
 */
@Service
final class NotificationService {
    /** Notification {@code n} is between users without a block; binds nothing. */
    private static final String NOT_BLOCKED = " AND NOT " + ProfileService.blocked("n.recipient_user_id", "n.actor_user_id");
    /** Guard for an INSERT ... SELECT of one recipient and actor; binds recipient, actor, actor, recipient. */
    private static final String UNLESS_BLOCKED = " WHERE NOT " + ProfileService.blocked("?", "?");

    private final JdbcTemplate jdbc;
    private final SocialCursorCodec cursors;
    private final PushService push;

    record Item(UUID notificationId, String type, ProfileService.UserRef actor, UUID postId, UUID tripId, String tripName, String commentPreview,
        UUID importJobId, String importStatus, Integer importCount, Instant createdAt, boolean read) {}
    record Page(List<Item> notifications, String nextCursor, long unreadCount) {}

    NotificationService(JdbcTemplate jdbc, SocialCursorCodec cursors, PushService push) { this.jdbc = jdbc; this.cursors = cursors; this.push = push; }

    /** Runs one notification INSERT ending in {@code RETURNING id} and pushes the rows it created. */
    private void insert(String sql, Object... parameters) {
        push.notifications(jdbc.queryForList(sql, UUID.class, parameters));
    }

    void postLiked(UUID recipient, UUID actor, UUID postId) {
        if (recipient.equals(actor)) return;
        insert("INSERT INTO notification(id,recipient_user_id,actor_user_id,type,post_id) SELECT ?,?,?,'POST_LIKED',?" + UNLESS_BLOCKED
            + " ON CONFLICT (recipient_user_id,actor_user_id,post_id) WHERE type='POST_LIKED' DO NOTHING RETURNING id", UUID.randomUUID(), recipient, actor, postId,
            recipient, actor, actor, recipient);
    }

    void postCommented(UUID recipient, UUID actor, UUID postId, UUID commentId, String preview) {
        if (recipient.equals(actor)) return;
        insert("INSERT INTO notification(id,recipient_user_id,actor_user_id,type,post_id,comment_id,comment_preview) SELECT ?,?,?,'POST_COMMENTED',?,?,?"
            + UNLESS_BLOCKED + " RETURNING id", UUID.randomUUID(), recipient, actor, postId, commentId, preview, recipient, actor, actor, recipient);
    }

    /** One per (recipient, actor) pair: unfollowing and following again does not notify twice. */
    void userFollowed(UUID recipient, UUID actor) {
        if (recipient.equals(actor)) return;
        insert("INSERT INTO notification(id,recipient_user_id,actor_user_id,type) SELECT ?,?,?,'USER_FOLLOWED'" + UNLESS_BLOCKED
            + " ON CONFLICT (recipient_user_id,actor_user_id) WHERE type='USER_FOLLOWED' DO NOTHING RETURNING id", UUID.randomUUID(), recipient, actor,
            recipient, actor, actor, recipient);
    }

    /** Every other member of the trip learns that {@code joined} became a member. */
    void tripMemberJoined(UUID tripId, UUID joined) {
        insert("INSERT INTO notification(id,recipient_user_id,actor_user_id,type,trip_id) "
            + "SELECT gen_random_uuid(),m.user_id,?,'TRIP_MEMBER_JOINED',? FROM trip_member m WHERE m.trip_id=? AND m.user_id<>? AND NOT "
            + ProfileService.blocked("m.user_id", "?") + " RETURNING id", joined, tripId, tripId, joined, joined, joined);
    }

    /** LINK-IMPORT-002: the owner learns that their link import finished or failed; one per job. */
    void placeImported(UUID owner, UUID jobId) {
        insert("INSERT INTO notification(id,recipient_user_id,actor_user_id,type,import_job_id) VALUES (?,?,?,'PLACE_IMPORTED',?) "
            + "ON CONFLICT (import_job_id) WHERE type='PLACE_IMPORTED' DO NOTHING RETURNING id", UUID.randomUUID(), owner, owner, jobId);
    }

    Page list(UUID me, String cursor, int limit) {
        SocialCursorCodec.Position after = cursor == null ? null : cursors.decode(cursor, me, SocialCursorCodec.Endpoint.NOTIFICATIONS, SocialCursorCodec.NO_SCOPE);
        List<Object> parameters = new ArrayList<>(List.of(me));
        String keyset = "";
        if (after != null) {
            keyset = " AND (n.created_at,n.id) < (?,?)";
            parameters.add(Timestamp.from(after.at()));
            parameters.add(after.id());
        }
        parameters.add(limit + 1);
        // The trip name is shown only while the recipient can still see the trip.
        List<Item> rows = jdbc.query("SELECT n.id,n.type," + ProfileService.USER_COLUMNS + ",n.post_id,n.trip_id,CASE WHEN t.deleted_at IS NULL AND EXISTS "
                + "(SELECT 1 FROM trip_member m WHERE m.trip_id=n.trip_id AND m.user_id=n.recipient_user_id) THEN t.name END,n.comment_preview,n.created_at,"
                + "n.read_at IS NOT NULL,n.import_job_id,j.status,(SELECT count(*) FROM place_import_candidate c WHERE c.job_id=n.import_job_id) "
                + "FROM notification n JOIN stog_user u ON u.id=n.actor_user_id LEFT JOIN trip t ON t.id=n.trip_id LEFT JOIN place_import_job j ON j.id=n.import_job_id "
                + "WHERE n.recipient_user_id=?" + NOT_BLOCKED + keyset + " ORDER BY n.created_at DESC,n.id DESC LIMIT ?",
            (rs, row) -> new Item(rs.getObject(1, UUID.class), rs.getString(2), ProfileService.user(rs, 3), rs.getObject(6, UUID.class),
                rs.getObject(7, UUID.class), rs.getString(8), rs.getString(9), rs.getObject(12, UUID.class), rs.getString(13),
                rs.getObject(12) == null ? null : rs.getInt(14), rs.getTimestamp(10).toInstant(), rs.getBoolean(11)), parameters.toArray());
        String next = null;
        if (rows.size() > limit) {
            rows = rows.subList(0, limit);
            Item last = rows.get(limit - 1);
            next = cursors.encode(me, SocialCursorCodec.Endpoint.NOTIFICATIONS, SocialCursorCodec.NO_SCOPE,
                new SocialCursorCodec.Position(last.createdAt(), last.notificationId()));
        }
        return new Page(rows, next, unreadCount(me));
    }

    long unreadCount(UUID me) {
        Long count = jdbc.queryForObject("SELECT count(*) FROM notification n WHERE n.recipient_user_id=? AND n.read_at IS NULL" + NOT_BLOCKED, Long.class, me);
        return count == null ? 0 : count;
    }

    /** Opening the list reads everything except finished link imports: those stay unread until their result is opened. */
    void markAllRead(UUID me) {
        jdbc.update("UPDATE notification SET read_at=clock_timestamp() WHERE recipient_user_id=? AND read_at IS NULL AND type<>'PLACE_IMPORTED'", me);
    }

    /** Deletes one of my notifications; false when it is not mine or already gone. */
    boolean delete(UUID me, UUID notificationId) {
        return jdbc.update("DELETE FROM notification WHERE id=? AND recipient_user_id=?", notificationId, me) == 1;
    }

    void markImportRead(UUID me, UUID importJobId) {
        jdbc.update("UPDATE notification SET read_at=clock_timestamp() WHERE recipient_user_id=? AND type='PLACE_IMPORTED' AND import_job_id=? AND read_at IS NULL",
            me, importJobId);
    }
}
