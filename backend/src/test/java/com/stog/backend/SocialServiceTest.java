package com.stog.backend;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** SOCIAL-001 rules that need no database: post shape, text bounds, request fingerprints, cursor binding and self-notification. */
class SocialServiceTest {
    private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-000000000061");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000062");
    private static final UUID REQUEST = UUID.fromString("00000000-0000-0000-0000-000000000063");
    private static final UUID RECORD = UUID.fromString("00000000-0000-0000-0000-000000000064");
    private static final UUID RECORD2 = UUID.fromString("00000000-0000-0000-0000-000000000065");
    private static final UUID POST = UUID.fromString("00000000-0000-0000-0000-000000000066");

    @Test
    void postKindsNeedTheirOwnPhotoSources() {
        assertEquals(List.of(RECORD), PostService.validate(draft("DAILY", null, List.of(RECORD)), 0).recordIds());
        assertEquals(2, PostService.validate(draft("TRIP", null, List.of(RECORD, RECORD2)), 0).recordIds().size());
        assertEquals(List.of(), PostService.validate(draft("GENERAL", null, null), 3).recordIds());

        assertInvalid(draft("DAILY", null, List.of(RECORD, RECORD2)), 0);
        assertInvalid(draft("DAILY", null, List.of(RECORD)), 1);
        assertInvalid(draft("TRIP", null, List.of()), 0);
        assertInvalid(draft("TRIP", null, Collections.nCopies(11, RECORD)), 0);
        assertInvalid(draft("TRIP", null, List.of(RECORD, RECORD)), 0);
        assertInvalid(draft("GENERAL", null, null), 0);
        assertInvalid(draft("GENERAL", null, null), 11);
        assertInvalid(draft("GENERAL", null, List.of(RECORD)), 1);
        assertInvalid(draft("STORY", null, List.of(RECORD)), 0);
        assertInvalid(new PostService.Draft(null, "DAILY", null, null, List.of(RECORD)), 0);
    }

    @Test
    void captionsAreTrimmedBoundedAndBlankMeansNone() {
        assertEquals("바다\n노을", PostService.validate(draft("DAILY", "  바다\n노을 ", List.of(RECORD)), 0).caption());
        assertNull(PostService.validate(draft("DAILY", "   ", List.of(RECORD)), 0).caption());
        assertEquals(2000, PostService.validate(draft("DAILY", "가".repeat(2000), List.of(RECORD)), 0).caption().length());
        assertInvalid(draft("DAILY", "가".repeat(2001), List.of(RECORD)), 0);
        assertInvalid(draft("DAILY", "a\u0007b", List.of(RECORD)), 0);
    }

    @Test
    void freeTextIsTrimmedBoundedAndEmptyMeansNone() {
        assertNull(PostService.text("  ", PostService.MAX_CAPTION));
        assertEquals("고침", PostService.text(" 고침 ", PostService.MAX_CAPTION));
        assertEquals(500, PostService.text("가".repeat(500), PostService.MAX_REPORT_DETAIL).length());
        assertThrows(SocialException.class, () -> PostService.text("가".repeat(501), PostService.MAX_REPORT_DETAIL));
        assertThrows(SocialException.class, () -> PostService.text("a\u0000b", PostService.MAX_CAPTION));
    }

    @Test
    void invalidEditsReportsAndSelfRelationsTouchNoDatabase() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PostService posts = new PostService(jdbc, mock(PlatformTransactionManager.class), mock(SocialImageStorage.class), mock(RecordPhotoStorage.class),
            new SocialCursorCodec(), mock(NotificationService.class));
        assertEquals("INVALID_REQUEST", assertThrows(SocialException.class, () -> posts.edit(USER, POST, null)).code());
        assertThrows(SocialException.class, () -> posts.edit(USER, POST, "가".repeat(2001)));
        assertThrows(SocialException.class, () -> posts.report(USER, POST, "RUDE", null));
        assertThrows(SocialException.class, () -> posts.report(USER, POST, null, null));
        assertThrows(SocialException.class, () -> posts.report(USER, POST, "OTHER", "x".repeat(501)));

        ProfileService profiles = new ProfileService(jdbc, mock(PlatformTransactionManager.class), mock(SocialImageStorage.class),
            mock(NotificationService.class));
        assertEquals(400, assertThrows(SocialException.class, () -> profiles.follow(USER, USER)).status());
        assertEquals(400, assertThrows(SocialException.class, () -> profiles.unfollow(USER, USER)).status());
        assertEquals(400, assertThrows(SocialException.class, () -> profiles.block(USER, USER)).status());
        assertEquals(400, assertThrows(SocialException.class, () -> profiles.unblock(USER, USER)).status());
        verifyNoInteractions(jdbc);
    }

    @Test
    void commentBodiesAndPreviewsCountCodePoints() {
        assertEquals("좋아요", PostService.commentBody("  좋아요 "));
        assertThrows(SocialException.class, () -> PostService.commentBody("   "));
        assertThrows(SocialException.class, () -> PostService.commentBody(null));
        assertThrows(SocialException.class, () -> PostService.commentBody("x".repeat(501)));
        String emoji = "\uD83D\uDE00".repeat(120);
        assertEquals(100, PostService.preview(emoji).codePointCount(0, PostService.preview(emoji).length()));
        assertEquals("짧음", PostService.preview("짧음"));
    }

    @Test
    void bioAllowsEmptyAsRemovalAndRejectsOverlongOrControlText() {
        assertNull(ProfileService.bio("   "));
        assertEquals("안녕\n하세요", ProfileService.bio(" 안녕\n하세요 "));
        assertEquals(150, ProfileService.bio("나".repeat(150)).length());
        assertThrows(SocialException.class, () -> ProfileService.bio("나".repeat(151)));
        assertThrows(SocialException.class, () -> ProfileService.bio("a\tb"));
        assertThrows(SocialException.class, () -> ProfileService.displayName("  "));
        assertEquals("여행자", ProfileService.displayName(" 여행자 "));
    }

    @Test
    void fingerprintsMatchOnlyIdenticalRequests() {
        SocialImageStorage.Stored image = new SocialImageStorage.Stored(UUID.randomUUID(), 1, 1, 1, 1, new byte[] {1, 2});
        SocialImageStorage.Stored otherImage = new SocialImageStorage.Stored(UUID.randomUUID(), 1, 1, 1, 1, new byte[] {1, 3});
        PostService.Draft base = draft("TRIP", "a", List.of(RECORD, RECORD2));
        assertArrayEquals(PostService.fingerprint(base, List.of()), PostService.fingerprint(draft("TRIP", "a", List.of(RECORD, RECORD2)), List.of()));
        assertFalse(java.util.Arrays.equals(PostService.fingerprint(base, List.of()), PostService.fingerprint(draft("TRIP", "a", List.of(RECORD2, RECORD)), List.of())));
        assertFalse(java.util.Arrays.equals(PostService.fingerprint(base, List.of()), PostService.fingerprint(draft("TRIP", "b", List.of(RECORD, RECORD2)), List.of())));
        PostService.Draft general = draft("GENERAL", null, List.of());
        assertFalse(java.util.Arrays.equals(PostService.fingerprint(general, List.of(image)), PostService.fingerprint(general, List.of(otherImage))));
    }

    @Test
    void invalidPostsTouchNeitherStorageNorDatabase() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SocialImageStorage images = mock(SocialImageStorage.class);
        PostService service = new PostService(jdbc, mock(PlatformTransactionManager.class), images, mock(RecordPhotoStorage.class),
            new SocialCursorCodec(), mock(NotificationService.class));
        SocialImageStorage.Image upload = new SocialImageStorage.Image("image/jpeg", 3, new MockMultipartFile("images", new byte[] {1, 2, 3}));
        assertThrows(SocialException.class, () -> service.create(USER, draft("DAILY", null, List.of(RECORD)), List.of(upload)));
        assertThrows(SocialException.class, () -> service.addComment(USER, POST, REQUEST, " "));
        verifyNoInteractions(jdbc, images);
    }

    @Test
    void unsupportedOrOversizedImagesAreRejectedBeforeDecoding() {
        SocialImageStorage storage = new SocialImageStorage("unused");
        SocialException webp = assertThrows(SocialException.class, () -> storage.store(SocialImageStorage.Area.POSTS,
            new SocialImageStorage.Image("image/webp", 10, new MockMultipartFile("image", new byte[10]))));
        assertEquals("INVALID_IMAGE", webp.code());
        SocialException large = assertThrows(SocialException.class, () -> storage.store(SocialImageStorage.Area.PROFILES,
            new SocialImageStorage.Image("image/jpeg", SocialImageStorage.MAX_UPLOAD + 1, new MockMultipartFile("image", new byte[1]))));
        assertEquals(413, large.status());
        assertEquals("IMAGE_TOO_LARGE", large.code());
    }

    @Test
    void nobodyIsNotifiedAboutTheirOwnLikeOrComment() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PushService push = mock(PushService.class);
        NotificationService service = new NotificationService(jdbc, new SocialCursorCodec(), push);
        service.postLiked(USER, USER, POST);
        service.postCommented(USER, USER, POST, UUID.randomUUID(), "hi");
        service.userFollowed(USER, USER);
        verifyNoInteractions(jdbc, push);
    }

    @Test
    void cursorsAreBoundToViewerListScopeAndLifetime() {
        Instant now = Instant.parse("2026-11-30T00:00:00Z");
        SecretKeySpec key = new SecretKeySpec(new byte[32], "AES");
        SocialCursorCodec codec = new SocialCursorCodec(key, new SecureRandom(), Clock.fixed(now, ZoneOffset.UTC));
        SocialCursorCodec.Position position = new SocialCursorCodec.Position(Instant.parse("2026-11-29T10:00:00.123456Z"), POST);
        String token = codec.encode(USER, SocialCursorCodec.Endpoint.COMMENTS, POST, position);

        assertEquals(position, codec.decode(token, USER, SocialCursorCodec.Endpoint.COMMENTS, POST));
        assertCursorInvalid(() -> codec.decode(token, OTHER, SocialCursorCodec.Endpoint.COMMENTS, POST));
        assertCursorInvalid(() -> codec.decode(token, USER, SocialCursorCodec.Endpoint.FEED, POST));
        assertCursorInvalid(() -> codec.decode(token, USER, SocialCursorCodec.Endpoint.COMMENTS, RECORD));
        char flipped = token.charAt(10) == 'A' ? 'B' : 'A';
        String tampered = token.substring(0, 10) + flipped + token.substring(11);
        assertCursorInvalid(() -> codec.decode(tampered, USER, SocialCursorCodec.Endpoint.COMMENTS, POST));
        assertCursorInvalid(() -> codec.decode("not a cursor", USER, SocialCursorCodec.Endpoint.COMMENTS, POST));

        SocialCursorCodec later = new SocialCursorCodec(key, new SecureRandom(), Clock.fixed(now.plusSeconds(24 * 3600), ZoneOffset.UTC));
        assertCursorInvalid(() -> later.decode(token, USER, SocialCursorCodec.Endpoint.COMMENTS, POST));
        SocialCursorCodec otherKey = new SocialCursorCodec(new SecretKeySpec(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16}, "AES"),
            new SecureRandom(), Clock.fixed(now, ZoneOffset.UTC));
        assertCursorInvalid(() -> otherKey.decode(token, USER, SocialCursorCodec.Endpoint.COMMENTS, POST));
    }

    private static void assertCursorInvalid(org.junit.jupiter.api.function.Executable decode) {
        assertEquals("INVALID_CURSOR", assertThrows(SocialException.class, decode).code());
    }

    private static void assertInvalid(PostService.Draft draft, int images) {
        assertEquals("INVALID_REQUEST", assertThrows(SocialException.class, () -> PostService.validate(draft, images)).code());
    }

    private static PostService.Draft draft(String kind, String caption, List<UUID> records) {
        return new PostService.Draft(REQUEST, kind, caption, null, records);
    }
}
