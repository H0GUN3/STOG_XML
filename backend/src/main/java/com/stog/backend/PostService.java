package com.stog.backend;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * SOCIAL-001 discovery posts, likes and comments. Record photos are only the author's own PUBLIC records and stay visible only
 * while they remain PUBLIC; a post without any visible photo is hidden everywhere. Nothing here touches plan_version, CELL or EXP.
 * SOCIAL-002: a post is also hidden from a viewer who reported it and between users with a block in either direction.
 */
@Service
final class PostService {
    static final int MAX_CAPTION = 2000;
    static final int MAX_PHOTOS = 10;
    static final int MAX_COMMENT = 500;
    static final int PREVIEW = 100;
    static final int MAX_REPORT_DETAIL = 500;
    static final Set<String> REPORT_REASONS = Set.of("SPAM", "ABUSE", "INAPPROPRIATE", "OTHER");
    /** A photo row {@code ph} (with its record {@code r}, left-joined) of post {@code p} may be shown. */
    static final String PHOTO_VISIBLE = "(ph.record_id IS NULL OR (r.visibility='PUBLIC' AND r.owner_user_id=p.author_user_id))";
    /** Post {@code p} has at least one visible photo. */
    static final String VISIBLE = "EXISTS (SELECT 1 FROM post_photo ph LEFT JOIN record_entry r ON r.id=ph.record_id WHERE ph.post_id=p.id AND "
        + PHOTO_VISIBLE + ")";
    private static final String POST_COLUMNS = "p.id,p.kind,p.caption,p.created_at,pl.id,pl.name," + ProfileService.USER_COLUMNS + ","
        + "(SELECT count(*) FROM post_like l WHERE l.post_id=p.id),(SELECT count(*) FROM post_comment c WHERE c.post_id=p.id),"
        + "EXISTS (SELECT 1 FROM post_like l WHERE l.post_id=p.id AND l.user_id=?),p.edited_at IS NOT NULL";
    /** Post {@code p} is blocked for the viewer; binds the viewer twice. */
    private static final String NOT_BLOCKED = " AND NOT " + ProfileService.blocked("?", "p.author_user_id");
    /** Post {@code p} is shared, or private and the viewer's own; neither reported by nor blocked for the viewer; binds the viewer four times. */
    private static final String NOT_HIDDEN = " AND (p.visibility='PUBLIC' OR p.author_user_id=?)"
        + " AND NOT EXISTS (SELECT 1 FROM post_report pr WHERE pr.post_id=p.id AND pr.reporter_user_id=?)" + NOT_BLOCKED;
    private static final String POST_FROM = " FROM post p JOIN stog_user u ON u.id=p.author_user_id LEFT JOIN place pl ON pl.id=p.place_id ";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final SocialImageStorage images;
    private final RecordPhotoStorage recordPhotos;
    private final SocialCursorCodec cursors;
    private final NotificationService notifications;

    static final Set<String> VISIBILITIES = Set.of("PUBLIC", "PRIVATE");
    private static final String SHARED = " AND p.visibility='PUBLIC'";

    record Draft(UUID requestId, String kind, String caption, UUID placeId, List<UUID> recordIds, String visibility) {
        Draft(UUID requestId, String kind, String caption, UUID placeId, List<UUID> recordIds) { this(requestId, kind, caption, placeId, recordIds, null); }
    }
    record Created(Post post, boolean created) {}
    record PlaceRef(UUID placeId, String name) {}
    record Photo(int index, int width, int height, BigDecimal latitude, BigDecimal longitude) {}
    record Post(UUID postId, ProfileService.UserRef author, String kind, String caption, Instant createdAt, PlaceRef place, List<Photo> photos,
        long likeCount, long commentCount, boolean likedByMe, boolean edited) {}
    record Page(List<Post> posts, String nextCursor) {}
    record LikeState(long likeCount, boolean likedByMe) {}
    record Comment(UUID commentId, ProfileService.UserRef author, String body, Instant createdAt, boolean canDelete) {}
    record CommentCreated(Comment comment, boolean created) {}
    record CommentPage(List<Comment> comments, String nextCursor) {}
    private record Row(Post post, Instant sortAt) {}
    private record Prior(UUID id, byte[] fingerprint) {}

    PostService(JdbcTemplate jdbc, PlatformTransactionManager transactions, SocialImageStorage images, RecordPhotoStorage recordPhotos,
            SocialCursorCodec cursors, NotificationService notifications) {
        this.jdbc = jdbc; this.transaction = new TransactionTemplate(transactions); this.images = images; this.recordPhotos = recordPhotos;
        this.cursors = cursors; this.notifications = notifications;
    }

    Created create(UUID author, Draft raw, List<SocialImageStorage.Image> uploads) {
        Draft draft = validate(raw, uploads.size());
        List<SocialImageStorage.Stored> stored = new ArrayList<>();
        try {
            for (SocialImageStorage.Image upload : uploads) stored.add(images.store(SocialImageStorage.Area.POSTS, upload));
            byte[] fingerprint = fingerprint(draft, stored);
            Prior prior = prior(author, draft.requestId());
            if (prior != null) {
                discard(stored);
                return replay(author, prior, fingerprint);
            }
            UUID postId = UUID.randomUUID();
            try {
                transaction.executeWithoutResult(status -> insert(author, postId, draft, stored, fingerprint));
            } catch (DuplicateKeyException race) {
                discard(stored);
                Prior winner = prior(author, draft.requestId());
                if (winner == null) throw race;
                return replay(author, winner, fingerprint);
            }
            // The rows are committed: from here on the files belong to the post and must not be cleaned up on a later failure.
            List<SocialImageStorage.Stored> committed = List.copyOf(stored);
            stored.clear();
            for (SocialImageStorage.Stored image : committed) images.markCommitted(SocialImageStorage.Area.POSTS, image.key());
            return new Created(post(author, postId), true);
        } catch (RuntimeException failure) {
            discard(stored);
            throw failure;
        }
    }

    private void insert(UUID author, UUID postId, Draft draft, List<SocialImageStorage.Stored> stored, byte[] fingerprint) {
        if (draft.placeId() != null && !Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM place WHERE id=?)", Boolean.class, draft.placeId())))
            throw new SocialException(404, "PLACE_NOT_FOUND", "The place was not found");
        UUID tripId = null;
        if (!draft.recordIds().isEmpty()) {
            Object[] arguments = new Object[draft.recordIds().size() + 1];
            arguments[0] = author;
            for (int i = 0; i < draft.recordIds().size(); i++) arguments[i + 1] = draft.recordIds().get(i);
            // Only the author's own PUBLIC records; anything else is reported as not found so other users' records stay undisclosed.
            Map<UUID, UUID> trips = new LinkedHashMap<>();
            jdbc.query("SELECT id,trip_id FROM record_entry WHERE owner_user_id=? AND visibility='PUBLIC' AND id IN (" + placeholders(draft.recordIds().size())
                + ") FOR SHARE", rs -> { trips.put(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)); }, arguments);
            if (trips.size() != draft.recordIds().size()) throw new SocialException(404, "RECORD_NOT_FOUND", "The record was not found");
            if ("TRIP".equals(draft.kind())) {
                Set<UUID> distinct = new HashSet<>(trips.values());
                tripId = trips.values().iterator().next();
                if (distinct.size() != 1 || tripId == null)
                    throw new SocialException(400, "RECORDS_NOT_IN_SAME_TRIP", "Trip posts need records of one trip");
            }
        }
        jdbc.update("INSERT INTO post(id,author_user_id,request_id,input_sha256,kind,caption,place_id,trip_id,visibility) VALUES (?,?,?,?,?,?,?,?,?)",
            postId, author, draft.requestId(), fingerprint, draft.kind(), draft.caption(), draft.placeId(), tripId, draft.visibility());
        for (int i = 0; i < draft.recordIds().size(); i++)
            jdbc.update("INSERT INTO post_photo(post_id,photo_index,record_id) VALUES (?,?,?)", postId, i, draft.recordIds().get(i));
        for (int i = 0; i < stored.size(); i++) {
            SocialImageStorage.Stored image = stored.get(i);
            jdbc.update("INSERT INTO post_photo(post_id,photo_index,storage_key,byte_size,thumbnail_byte_size,width,height) VALUES (?,?,?,?,?,?,?)",
                postId, i, image.key(), image.byteSize(), image.thumbnailByteSize(), image.width(), image.height());
        }
    }

    private Created replay(UUID author, Prior prior, byte[] fingerprint) {
        if (!Arrays.equals(prior.fingerprint(), fingerprint)) throw SocialException.requestReused();
        return new Created(post(author, prior.id()), false);
    }

    private Prior prior(UUID author, UUID requestId) {
        List<Prior> rows = jdbc.query("SELECT id,input_sha256 FROM post WHERE author_user_id=? AND request_id=?",
            (rs, row) -> new Prior(rs.getObject(1, UUID.class), rs.getBytes(2)), author, requestId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void discard(List<SocialImageStorage.Stored> stored) {
        for (SocialImageStorage.Stored image : stored) images.delete(SocialImageStorage.Area.POSTS, image.key());
        stored.clear();
    }

    Post post(UUID viewer, UUID postId) {
        List<Row> rows = rows(viewer, "", "p.created_at", " AND p.id=?", List.of(postId), null, 1);
        if (rows.isEmpty()) throw SocialException.postNotFound();
        return rows.get(0).post();
    }

    Page feed(UUID viewer, String cursor, int limit) {
        return page(viewer, SocialCursorCodec.Endpoint.FEED, SocialCursorCodec.NO_SCOPE, cursor, limit, "", "p.created_at", SHARED, List.of());
    }

    Page byAuthor(UUID viewer, UUID author, String cursor, int limit) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM stog_user WHERE id=?)", Boolean.class, author)))
            throw SocialException.userNotFound();
        return page(viewer, SocialCursorCodec.Endpoint.USER_POSTS, author, cursor, limit, "", "p.created_at", SHARED + " AND p.author_user_id=?", List.of(author));
    }

    /** The viewer's own private posts; nobody else can list them. */
    Page privatePosts(UUID viewer, String cursor, int limit) {
        return page(viewer, SocialCursorCodec.Endpoint.PRIVATE_POSTS, SocialCursorCodec.NO_SCOPE, cursor, limit, "", "p.created_at",
            " AND p.visibility='PRIVATE' AND p.author_user_id=?", List.of(viewer));
    }

    Page liked(UUID viewer, String cursor, int limit) {
        return page(viewer, SocialCursorCodec.Endpoint.LIKED_POSTS, SocialCursorCodec.NO_SCOPE, cursor, limit,
            "JOIN post_like ml ON ml.post_id=p.id AND ml.user_id=? ", "ml.created_at", SHARED, List.of(viewer));
    }

    private Page page(UUID viewer, SocialCursorCodec.Endpoint endpoint, UUID scope, String cursor, int limit, String join, String sortAt, String filter,
            List<Object> arguments) {
        SocialCursorCodec.Position after = cursor == null ? null : cursors.decode(cursor, viewer, endpoint, scope);
        List<Row> rows = rows(viewer, join, sortAt, filter, arguments, after, limit + 1);
        String next = null;
        if (rows.size() > limit) {
            rows = rows.subList(0, limit);
            Row last = rows.get(limit - 1);
            next = cursors.encode(viewer, endpoint, scope, new SocialCursorCodec.Position(last.sortAt(), last.post().postId()));
        }
        return new Page(rows.stream().map(Row::post).toList(), next);
    }

    /** Newest first by {@code sortAt}, then id; join arguments come before filter arguments in {@code arguments}. */
    private List<Row> rows(UUID viewer, String join, String sortAt, String filter, List<Object> arguments, SocialCursorCodec.Position after, int limit) {
        List<Object> parameters = new ArrayList<>();
        parameters.add(viewer);
        parameters.addAll(arguments);
        String keyset = "";
        if (after != null) {
            keyset = " AND (" + sortAt + ",p.id) < (?,?)";
            parameters.add(Timestamp.from(after.at()));
            parameters.add(after.id());
        }
        parameters.addAll(List.of(viewer, viewer, viewer, viewer));
        parameters.add(limit);
        List<Row> rows = jdbc.query("SELECT " + POST_COLUMNS + "," + sortAt + POST_FROM + join + "WHERE " + VISIBLE + filter + keyset + NOT_HIDDEN
                + " ORDER BY " + sortAt + " DESC,p.id DESC LIMIT ?",
            (rs, row) -> new Row(new Post(rs.getObject(1, UUID.class), ProfileService.user(rs, 7), rs.getString(2), rs.getString(3),
                rs.getTimestamp(4).toInstant(), rs.getObject(5) == null ? null : new PlaceRef(rs.getObject(5, UUID.class), rs.getString(6)), List.of(),
                rs.getLong(10), rs.getLong(11), rs.getBoolean(12), rs.getBoolean(13)), rs.getTimestamp(14).toInstant()), parameters.toArray());
        if (rows.isEmpty()) return rows;
        Map<UUID, List<Photo>> photos = photos(rows.stream().map(row -> row.post().postId()).toList());
        return rows.stream().map(row -> {
            Post p = row.post();
            return new Row(new Post(p.postId(), p.author(), p.kind(), p.caption(), p.createdAt(), p.place(),
                photos.getOrDefault(p.postId(), List.of()), p.likeCount(), p.commentCount(), p.likedByMe(), p.edited()), row.sortAt());
        }).toList();
    }

    private Map<UUID, List<Photo>> photos(List<UUID> postIds) {
        Map<UUID, List<Photo>> result = new LinkedHashMap<>();
        jdbc.query("SELECT ph.post_id,ph.photo_index,COALESCE(ph.width,r.width),COALESCE(ph.height,r.height),r.latitude,r.longitude FROM post_photo ph "
                + "JOIN post p ON p.id=ph.post_id LEFT JOIN record_entry r ON r.id=ph.record_id WHERE ph.post_id IN (" + placeholders(postIds.size()) + ") AND "
                + PHOTO_VISIBLE + " ORDER BY ph.post_id,ph.photo_index",
            rs -> { result.computeIfAbsent(rs.getObject(1, UUID.class), key -> new ArrayList<>())
                .add(new Photo(rs.getInt(2), rs.getInt(3), rs.getInt(4), rs.getBigDecimal(5), rs.getBigDecimal(6))); },
            postIds.toArray());
        return result;
    }

    /** Hidden from a viewer who reported the post or is in a block with its author, like the post itself. */
    byte[] photo(UUID viewer, UUID postId, int index, boolean thumbnail) {
        if (index < 0 || index >= MAX_PHOTOS) throw photoNotFound();
        List<Object[]> rows = jdbc.query("SELECT ph.storage_key,ph.byte_size,ph.thumbnail_byte_size,r.storage_key,r.byte_size,r.thumbnail_byte_size "
                + "FROM post_photo ph JOIN post p ON p.id=ph.post_id LEFT JOIN record_entry r ON r.id=ph.record_id WHERE ph.post_id=? AND ph.photo_index=? AND "
                + PHOTO_VISIBLE + NOT_HIDDEN,
            (rs, row) -> new Object[] {rs.getObject(1, UUID.class), rs.getLong(2), rs.getLong(3), rs.getObject(4, UUID.class), rs.getLong(5), rs.getLong(6)},
            postId, index, viewer, viewer, viewer, viewer);
        if (rows.isEmpty()) throw photoNotFound();
        Object[] row = rows.get(0);
        if (row[0] != null) return images.read(SocialImageStorage.Area.POSTS, (UUID) row[0], thumbnail, (Long) (thumbnail ? row[2] : row[1]));
        return recordPhotos.read((UUID) row[3], thumbnail, (Long) (thumbnail ? row[5] : row[4]));
    }

    /** Author only, caption only; an empty caption removes it. {@code edited} turns on only when the caption actually changes. */
    Post edit(UUID viewer, UUID postId, String rawCaption) {
        if (rawCaption == null) throw SocialException.invalid();
        String caption = text(rawCaption, MAX_CAPTION);
        if (jdbc.update("UPDATE post SET edited_at=CASE WHEN caption IS DISTINCT FROM ? THEN clock_timestamp() ELSE edited_at END,caption=? "
                + "WHERE id=? AND author_user_id=?", caption, caption, postId, viewer) == 0) throw SocialException.postNotFound();
        return post(viewer, postId);
    }

    /** Someone else's post the viewer can still see; a repeated report keeps the first one. The post disappears for the reporter. */
    void report(UUID viewer, UUID postId, String reason, String rawDetail) {
        if (reason == null || !REPORT_REASONS.contains(reason)) throw SocialException.invalid();
        String detail = rawDetail == null ? null : text(rawDetail, MAX_REPORT_DETAIL);
        transaction.executeWithoutResult(status -> {
            List<UUID> authors = jdbc.query("SELECT p.author_user_id FROM post p WHERE p.id=? AND " + VISIBLE + SHARED + NOT_BLOCKED,
                (rs, row) -> rs.getObject(1, UUID.class), postId, viewer, viewer);
            if (authors.isEmpty()) throw SocialException.postNotFound();
            if (authors.get(0).equals(viewer)) throw SocialException.invalid();
            jdbc.update("INSERT INTO post_report(id,post_id,reporter_user_id,reason,detail) VALUES (?,?,?,?,?) ON CONFLICT (post_id,reporter_user_id) DO NOTHING",
                UUID.randomUUID(), postId, viewer, reason, detail);
        });
    }

    /**
     * Author only; anyone else sees the same 404 as for a missing post. The author's trip-less STOG records that no other post shows go with the
     * post (X-10), and so does each of their PHOTO cells that no remaining record supports; trip records stay in the trip album with their cells. A cell a record session also visited stays, as a SESSION cell.
     */
    void delete(UUID viewer, UUID postId) {
        List<UUID> recordKeys = new ArrayList<>();
        List<UUID> keys = transaction.execute(status -> {
            List<UUID> owned = jdbc.query("SELECT id FROM post WHERE id=? AND author_user_id=? FOR UPDATE", (rs, row) -> rs.getObject(1, UUID.class), postId, viewer);
            if (owned.isEmpty()) throw SocialException.postNotFound();
            List<UUID> files = jdbc.queryForList("SELECT storage_key FROM post_photo WHERE post_id=? AND storage_key IS NOT NULL", UUID.class, postId);
            Map<UUID, Object[]> records = new LinkedHashMap<>();
            jdbc.query("SELECT r.id,r.storage_key,r.h3_cell FROM post_photo ph JOIN record_entry r ON r.id=ph.record_id WHERE ph.post_id=? AND r.owner_user_id=? AND r.trip_id IS NULL "
                    + "AND NOT EXISTS (SELECT 1 FROM post_photo o WHERE o.record_id=r.id AND o.post_id<>ph.post_id) FOR UPDATE OF r",
                rs -> { records.put(rs.getObject(1, UUID.class), new Object[] {rs.getObject(2, UUID.class), rs.getLong(3)}); }, postId, viewer);
            jdbc.update("DELETE FROM post WHERE id=?", postId);
            Set<Long> cells = new HashSet<>();
            for (Map.Entry<UUID, Object[]> record : records.entrySet()) {
                jdbc.update("DELETE FROM record_entry WHERE id=?", record.getKey());
                recordKeys.add((UUID) record.getValue()[0]);
                cells.add((Long) record.getValue()[1]);
            }
            for (long cell : cells) releasePhotoCell(viewer, cell);
            return files;
        });
        for (UUID key : keys) images.delete(SocialImageStorage.Area.POSTS, key);
        for (UUID key : recordKeys) recordPhotos.delete(key);
    }

    /** A PHOTO cell needs a record in it; without one it becomes SESSION if a record session counted a visit there, otherwise it is removed. */
    private void releasePhotoCell(UUID owner, long cell) {
        String noRecord = " AND NOT EXISTS (SELECT 1 FROM record_entry r WHERE r.owner_user_id=c.owner_user_id AND r.h3_cell=c.h3_cell)";
        String visited = "EXISTS (SELECT 1 FROM record_session s WHERE s.owner_user_id=c.owner_user_id AND (SELECT count(*) FROM record_session_sample x "
            + "WHERE x.session_id=s.id AND x.h3_cell=c.h3_cell AND x.accepted)>=" + RecordSessionService.VISIT_SAMPLES + ")";
        jdbc.update("DELETE FROM user_cell c WHERE c.owner_user_id=? AND c.h3_cell=? AND c.source='PHOTO'" + noRecord + " AND NOT " + visited, owner, cell);
        jdbc.update("UPDATE user_cell c SET source='SESSION' WHERE c.owner_user_id=? AND c.h3_cell=? AND c.source='PHOTO'" + noRecord + " AND " + visited, owner, cell);
    }

    LikeState like(UUID viewer, UUID postId) {
        return transaction.execute(status -> {
            UUID author = visibleAuthor(viewer, postId);
            if (jdbc.update("INSERT INTO post_like(post_id,user_id) VALUES (?,?) ON CONFLICT DO NOTHING", postId, viewer) == 1)
                notifications.postLiked(author, viewer, postId);
            return likeState(viewer, postId);
        });
    }

    LikeState unlike(UUID viewer, UUID postId) {
        return transaction.execute(status -> {
            visibleAuthor(viewer, postId);
            jdbc.update("DELETE FROM post_like WHERE post_id=? AND user_id=?", postId, viewer);
            return likeState(viewer, postId);
        });
    }

    private LikeState likeState(UUID viewer, UUID postId) {
        return jdbc.queryForObject("SELECT count(*),bool_or(user_id=?) FROM post_like WHERE post_id=?",
            (rs, row) -> new LikeState(rs.getLong(1), rs.getBoolean(2)), viewer, postId);
    }

    CommentPage comments(UUID viewer, UUID postId, String cursor, int limit) {
        visibleAuthor(viewer, postId);
        SocialCursorCodec.Position after = cursor == null ? null : cursors.decode(cursor, viewer, SocialCursorCodec.Endpoint.COMMENTS, postId);
        List<Object> parameters = new ArrayList<>(List.of(viewer, viewer, postId, viewer, viewer));
        String keyset = "";
        if (after != null) {
            keyset = " AND (c.created_at,c.id) > (?,?)";
            parameters.add(Timestamp.from(after.at()));
            parameters.add(after.id());
        }
        parameters.add(limit + 1);
        List<Comment> rows = jdbc.query(COMMENT_SELECT + "WHERE c.post_id=? AND NOT " + ProfileService.blocked("?", "c.author_user_id") + keyset + " ORDER BY c.created_at,c.id LIMIT ?", this::comment, parameters.toArray());
        String next = null;
        if (rows.size() > limit) {
            rows = rows.subList(0, limit);
            Comment last = rows.get(limit - 1);
            next = cursors.encode(viewer, SocialCursorCodec.Endpoint.COMMENTS, postId, new SocialCursorCodec.Position(last.createdAt(), last.commentId()));
        }
        return new CommentPage(rows, next);
    }

    CommentCreated addComment(UUID viewer, UUID postId, UUID requestId, String rawBody) {
        String body = commentBody(rawBody);
        try {
            return transaction.execute(status -> {
                CommentCreated replay = commentReplay(viewer, postId, requestId, body);
                if (replay != null) return replay;
                UUID author = visibleAuthor(viewer, postId);
                UUID commentId = UUID.randomUUID();
                jdbc.update("INSERT INTO post_comment(id,post_id,author_user_id,request_id,body) VALUES (?,?,?,?,?)", commentId, postId, viewer, requestId, body);
                notifications.postCommented(author, viewer, postId, commentId, preview(body));
                return new CommentCreated(comment(viewer, commentId), true);
            });
        } catch (DuplicateKeyException race) {
            CommentCreated replay = commentReplay(viewer, postId, requestId, body);
            if (replay == null) throw race;
            return replay;
        }
    }

    private CommentCreated commentReplay(UUID viewer, UUID postId, UUID requestId, String body) {
        List<Object[]> prior = jdbc.query("SELECT id,post_id,body FROM post_comment WHERE author_user_id=? AND request_id=?",
            (rs, row) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3)}, viewer, requestId);
        if (prior.isEmpty()) return null;
        if (!postId.equals(prior.get(0)[1]) || !body.equals(prior.get(0)[2])) throw SocialException.requestReused();
        return new CommentCreated(comment(viewer, (UUID) prior.get(0)[0]), false);
    }

    /** The comment's author or the post's author may delete it. */
    void deleteComment(UUID viewer, UUID postId, UUID commentId) {
        if (jdbc.update("DELETE FROM post_comment c USING post p WHERE c.id=? AND c.post_id=? AND p.id=c.post_id AND (c.author_user_id=? OR p.author_user_id=?)",
                commentId, postId, viewer, viewer) == 0) throw new SocialException(404, "COMMENT_NOT_FOUND", "The comment was not found");
    }

    private static final String COMMENT_SELECT = "SELECT c.id," + ProfileService.USER_COLUMNS + ",c.body,c.created_at,(c.author_user_id=? OR p.author_user_id=?) "
        + "FROM post_comment c JOIN post p ON p.id=c.post_id JOIN stog_user u ON u.id=c.author_user_id ";

    private Comment comment(UUID viewer, UUID commentId) {
        return jdbc.queryForObject(COMMENT_SELECT + "WHERE c.id=?", this::comment, viewer, viewer, commentId);
    }

    private Comment comment(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Comment(rs.getObject(1, UUID.class), ProfileService.user(rs, 2), rs.getString(5), rs.getTimestamp(6).toInstant(), rs.getBoolean(7));
    }

    /** Author of a post the viewer may see and act on (not reported by the viewer, no block either way). */
    private UUID visibleAuthor(UUID viewer, UUID postId) {
        List<UUID> rows = jdbc.query("SELECT p.author_user_id FROM post p WHERE p.id=? AND " + VISIBLE + NOT_HIDDEN + " FOR SHARE OF p",
            (rs, row) -> rs.getObject(1, UUID.class), postId, viewer, viewer, viewer, viewer);
        if (rows.isEmpty()) throw SocialException.postNotFound();
        return rows.get(0);
    }

    /** Shape rules from the contract, checked before any storage or database work. Returns the draft with a normalized caption. */
    static Draft validate(Draft draft, int imageCount) {
        if (draft.requestId() == null || draft.kind() == null) throw SocialException.invalid();
        List<UUID> records = draft.recordIds() == null ? List.of() : draft.recordIds();
        if (records.stream().anyMatch(java.util.Objects::isNull) || new HashSet<>(records).size() != records.size()) throw SocialException.invalid();
        switch (draft.kind()) {
            case "DAILY" -> { if (records.size() != 1 || imageCount != 0) throw SocialException.invalid(); }
            case "TRIP" -> { if (records.isEmpty() || records.size() > MAX_PHOTOS || imageCount != 0) throw SocialException.invalid(); }
            case "GENERAL" -> { if (!records.isEmpty() || imageCount < 1 || imageCount > MAX_PHOTOS) throw SocialException.invalid(); }
            default -> throw SocialException.invalid();
        }
        String visibility = draft.visibility() == null ? "PUBLIC" : draft.visibility();
        if (!VISIBILITIES.contains(visibility)) throw SocialException.invalid();
        String caption = draft.caption() == null ? null : text(draft.caption(), MAX_CAPTION);
        return new Draft(draft.requestId(), draft.kind(), caption, draft.placeId(), Collections.unmodifiableList(records), visibility);
    }

    /** Optional free text: trimmed, at most {@code max} code points, line breaks only; empty means none. */
    static String text(String raw, int max) {
        String value = Normalizer.normalize(raw, Normalizer.Form.NFC).strip();
        if (value.codePointCount(0, value.length()) > max || value.codePoints().anyMatch(point -> point != '\n' && Character.isISOControl(point)))
            throw SocialException.invalid();
        return value.isEmpty() ? null : value;
    }

    static String commentBody(String raw) {
        if (raw == null) throw SocialException.invalid();
        String body = Normalizer.normalize(raw, Normalizer.Form.NFC).strip();
        int length = body.codePointCount(0, body.length());
        if (length < 1 || length > MAX_COMMENT || body.codePoints().anyMatch(point -> point != '\n' && Character.isISOControl(point)))
            throw SocialException.invalid();
        return body;
    }

    static String preview(String body) {
        return body.codePointCount(0, body.length()) <= PREVIEW ? body : body.substring(0, body.offsetByCodePoints(0, PREVIEW));
    }

    /** Same request: same kind, caption, place, record order and image bytes. */
    static byte[] fingerprint(Draft draft, List<SocialImageStorage.Stored> stored) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            update(digest, draft.kind());
            update(digest, draft.caption() == null ? "\u0000" : draft.caption());
            update(digest, String.valueOf(draft.placeId()));
            for (UUID record : draft.recordIds()) update(digest, record.toString());
            update(digest, draft.visibility() == null ? "PUBLIC" : draft.visibility());
            for (SocialImageStorage.Stored image : stored) { digest.update((byte) 1); digest.update(image.sha256()); }
            return digest.digest();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static void update(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());
        digest.update(bytes);
    }

    private static String placeholders(int count) { return String.join(",", Collections.nCopies(count, "?")); }

    private static SocialException photoNotFound() { return new SocialException(404, "PHOTO_NOT_FOUND", "The photo was not found"); }
}
