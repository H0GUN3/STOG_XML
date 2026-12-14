package com.stog.backend;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockPart;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** SOCIAL-001 HTTP contract: wire mapping, validation before the services, status codes and error envelopes for profiles, posts and notifications. */
@WebMvcTest(controllers = {ProfileController.class, PostController.class, NotificationController.class})
@Import({SecurityConfig.class, ApiErrorHandler.class, JsonConfig.class})
@EnableWebSecurity
class SocialControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean AuthService auth;
    @MockitoBean ProfileService profiles;
    @MockitoBean PostService posts;
    @MockitoBean NotificationService notifications;
    @MockitoBean PushService push;

    private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-000000000051");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-000000000052");
    private static final UUID POST = UUID.fromString("00000000-0000-0000-0000-000000000053");
    private static final UUID REQUEST = UUID.fromString("00000000-0000-0000-0000-000000000054");
    private static final UUID RECORD = UUID.fromString("00000000-0000-0000-0000-000000000055");
    private static final UUID PLACE = UUID.fromString("00000000-0000-0000-0000-000000000056");
    private static final UUID COMMENT = UUID.fromString("00000000-0000-0000-0000-000000000057");
    private static final UUID NOTE = UUID.fromString("00000000-0000-0000-0000-000000000058");
    private static final UUID TRIP = UUID.fromString("00000000-0000-0000-0000-000000000059");
    private static final Instant AT = Instant.parse("2026-11-30T01:02:03Z");
    private static final ProfileService.UserRef AUTHOR = new ProfileService.UserRef(OTHER, "여행자", true);

    @Test
    void dailyPostIsCreatedThenReplayedAndMapsTheContractShape() throws Exception {
        PostService.Draft expected = new PostService.Draft(REQUEST, "DAILY", "  바다  ", PLACE, List.of(RECORD));
        PostService.Post post = new PostService.Post(POST, AUTHOR, "DAILY", "바다", AT, new PostService.PlaceRef(PLACE, "해변"),
            List.of(new PostService.Photo(0, 1024, 768, new BigDecimal("33.450001"), new BigDecimal("126.570001"))), 3, 1, true, false);
        when(posts.create(eq(USER), eq(expected), eq(List.of()))).thenReturn(new PostService.Created(post, true), new PostService.Created(post, false));

        String body = "{\"request_id\":\"" + REQUEST + "\",\"kind\":\"DAILY\",\"caption\":\"  바다  \",\"place_id\":\"" + PLACE + "\",\"record_ids\":[\"" + RECORD + "\"]}";
        mvc.perform(multipart("/api/posts").part(json("post", body)).with(auth()))
            .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "private, no-store"))
            .andExpect(jsonPath("$.post_id").value(POST.toString()))
            .andExpect(jsonPath("$.author.user_id").value(OTHER.toString()))
            .andExpect(jsonPath("$.author.display_name").value("여행자"))
            .andExpect(jsonPath("$.author.has_profile_image").value(true))
            .andExpect(jsonPath("$.created_at").value("2026-11-30T01:02:03Z"))
            .andExpect(jsonPath("$.place.place_id").value(PLACE.toString()))
            .andExpect(jsonPath("$.place.name").value("해변"))
            .andExpect(jsonPath("$.photos[0].index").value(0))
            .andExpect(jsonPath("$.photos[0].width").value(1024))
            .andExpect(jsonPath("$.photos[0].latitude").value(33.450001))
            .andExpect(jsonPath("$.like_count").value(3)).andExpect(jsonPath("$.comment_count").value(1))
            .andExpect(jsonPath("$.liked_by_me").value(true)).andExpect(jsonPath("$.edited").value(false));
        mvc.perform(multipart("/api/posts").part(json("post", body)).with(auth())).andExpect(status().isOk());
    }

    @Test
    void generalPostPassesEveryImageAndReusedRequestIdIsConflict() throws Exception {
        when(posts.create(eq(USER), any(), argThat(list -> list.size() == 2 && "image/png".equals(list.get(1).mediaType()))))
            .thenThrow(SocialException.requestReused());
        mvc.perform(multipart("/api/posts").part(json("post", "{\"request_id\":\"" + REQUEST + "\",\"kind\":\"GENERAL\"}"),
                image("images", "image/jpeg"), image("images", "image/png")).with(auth()))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("REQUEST_ID_REUSED"));
    }

    @Test
    void malformedPostsNeverReachTheService() throws Exception {
        mvc.perform(multipart("/api/posts").part(json("post", "{\"request_id\":\"00000000-0000-0000-0000-0000000000AB\",\"kind\":\"DAILY\"}")).with(auth()))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
        mvc.perform(multipart("/api/posts").part(json("post", "{\"request_id\":\"" + REQUEST + "\",\"kind\":\"DAILY\",\"record_ids\":[\"nope\"]}")).with(auth()))
            .andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/posts").part(json("post", "{\"request_id\":\"" + REQUEST + "\",\"kind\":\"DAILY\",\"extra\":1}")).with(auth()))
            .andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/posts").part(image("images", "image/jpeg")).with(auth())).andExpect(status().isBadRequest());
        verifyNoInteractions(posts);
    }

    @Test
    void feedUsesDefaultLimitRejectsOutOfRangeLimitsAndSerializesNullPlaceAndCursor() throws Exception {
        PostService.Post post = new PostService.Post(POST, AUTHOR, "GENERAL", null, AT, null, List.of(new PostService.Photo(0, 640, 480, null, null)), 0, 0, false, false);
        when(posts.feed(USER, null, 20)).thenReturn(new PostService.Page(List.of(post), "next-token"));
        mvc.perform(get("/api/posts").with(auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.posts[0].place").value(nullValue()))
            .andExpect(jsonPath("$.posts[0].caption").value(nullValue()))
            .andExpect(jsonPath("$.posts[0].photos[0].latitude").doesNotExist())
            .andExpect(jsonPath("$.next_cursor").value("next-token"));
        mvc.perform(get("/api/posts").param("limit", "31").with(auth())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/posts").param("limit", "0").with(auth())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/posts").param("limit", "x").with(auth())).andExpect(status().isBadRequest());

        when(posts.liked(USER, "c1", 30)).thenReturn(new PostService.Page(List.of(), null));
        mvc.perform(get("/api/me/liked-posts").param("cursor", "c1").param("limit", "30").with(auth()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.posts").isEmpty()).andExpect(jsonPath("$.next_cursor").value(nullValue()));
    }

    @Test
    void likeCommentAndDeleteRoutesMapStatusesAndBodies() throws Exception {
        when(posts.like(USER, POST)).thenReturn(new PostService.LikeState(4, true));
        mvc.perform(put("/api/posts/{id}/like", POST).with(auth()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.like_count").value(4)).andExpect(jsonPath("$.liked_by_me").value(true));

        PostService.Comment comment = new PostService.Comment(COMMENT, AUTHOR, "좋아요", AT, true);
        when(posts.addComment(USER, POST, REQUEST, "좋아요")).thenReturn(new PostService.CommentCreated(comment, true), new PostService.CommentCreated(comment, false));
        String body = "{\"request_id\":\"" + REQUEST + "\",\"body\":\"좋아요\"}";
        mvc.perform(post("/api/posts/{id}/comments", POST).with(auth()).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated()).andExpect(jsonPath("$.comment_id").value(COMMENT.toString()))
            .andExpect(jsonPath("$.can_delete").value(true)).andExpect(jsonPath("$.author.user_id").value(OTHER.toString()));
        mvc.perform(post("/api/posts/{id}/comments", POST).with(auth()).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        mvc.perform(post("/api/posts/{id}/comments", POST).with(auth()).contentType(MediaType.APPLICATION_JSON).content("{\"request_id\":\"" + REQUEST + "\"}"))
            .andExpect(status().isBadRequest());

        mvc.perform(delete("/api/posts/{id}/comments/{c}", POST, COMMENT).with(auth())).andExpect(status().isNoContent());
        verify(posts).deleteComment(USER, POST, COMMENT);
        mvc.perform(delete("/api/posts/{id}", POST).with(auth())).andExpect(status().isNoContent());
        verify(posts).delete(USER, POST);

        when(posts.post(USER, POST)).thenThrow(SocialException.postNotFound());
        mvc.perform(get("/api/posts/{id}", POST).with(auth()))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
        mvc.perform(get("/api/posts/{id}/photos/{i}", POST, "first").with(auth())).andExpect(status().isBadRequest());
    }

    @Test
    void photoAndProfileImagesArePrivateJpegResponses() throws Exception {
        when(posts.photo(USER, POST, 2, true)).thenReturn(new byte[] {1, 2, 3});
        mvc.perform(get("/api/posts/{id}/photos/{i}", POST, 2).param("thumbnail", "true").with(auth()))
            .andExpect(status().isOk()).andExpect(header().string("Content-Type", "image/jpeg"))
            .andExpect(header().string("Cache-Control", "private, no-store"));
        when(profiles.image(OTHER, false)).thenThrow(new SocialException(404, "PROFILE_IMAGE_NOT_FOUND", "The profile image was not found"));
        mvc.perform(get("/api/users/{id}/profile-image", OTHER).with(auth()))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("PROFILE_IMAGE_NOT_FOUND"));
    }

    @Test
    void profilesMapCountersAndPatchPassesOnlyGivenFields() throws Exception {
        ProfileService.Profile mine = new ProfileService.Profile(USER, "나", null, null, false, 12, 3, 7, 2, 4, true, 0, 0, false, false);
        when(profiles.profile(USER, USER)).thenReturn(mine);
        mvc.perform(get("/api/me/profile").with(auth()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.user_id").value(USER.toString()))
            .andExpect(jsonPath("$.bio").value(nullValue())).andExpect(jsonPath("$.has_profile_image").value(false))
            .andExpect(jsonPath("$.cell_count").value(12)).andExpect(jsonPath("$.trip_count").value(3))
            .andExpect(jsonPath("$.like_count").value(7)).andExpect(jsonPath("$.post_count").value(2))
            .andExpect(jsonPath("$.region_count").value(4)).andExpect(jsonPath("$.is_me").value(true));

        when(profiles.update(USER, new ProfileService.Change(null, null, ""))).thenReturn(mine);
        mvc.perform(patch("/api/me/profile").with(auth()).contentType(MediaType.APPLICATION_JSON).content("{\"bio\":\"\"}")).andExpect(status().isOk());
        verify(profiles).update(USER, new ProfileService.Change(null, null, ""));

        when(profiles.profile(USER, OTHER)).thenThrow(SocialException.userNotFound());
        mvc.perform(get("/api/users/{id}/profile", OTHER).with(auth()))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));

        when(profiles.setImage(eq(USER), argThat(image -> "image/png".equals(image.mediaType()) && image.size() == 3))).thenReturn(mine);
        mvc.perform(multipart("/api/me/profile-image").part(image("image", "image/png")).with(auth()).with(request -> { request.setMethod("PUT"); return request; }))
            .andExpect(status().isOk()).andExpect(jsonPath("$.is_me").value(true));
    }

    @Test
    void captionEditReturnsTheEditedPostAndReportsAreNoContent() throws Exception {
        PostService.Post edited = new PostService.Post(POST, AUTHOR, "GENERAL", null, AT, null, List.of(), 0, 0, false, true);
        when(posts.edit(USER, POST, "")).thenReturn(edited);
        mvc.perform(patch("/api/posts/{id}", POST).with(auth()).contentType(MediaType.APPLICATION_JSON).content("{\"caption\":\"\"}"))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "private, no-store"))
            .andExpect(jsonPath("$.edited").value(true)).andExpect(jsonPath("$.caption").value(nullValue()));
        mvc.perform(patch("/api/posts/{id}", POST).with(auth()).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        when(posts.edit(USER, OTHER, "x")).thenThrow(SocialException.postNotFound());
        mvc.perform(patch("/api/posts/{id}", OTHER).with(auth()).contentType(MediaType.APPLICATION_JSON).content("{\"caption\":\"x\"}"))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));

        mvc.perform(post("/api/posts/{id}/reports", POST).with(auth()).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"SPAM\",\"detail\":\"광고\"}"))
            .andExpect(status().isNoContent());
        verify(posts).report(USER, POST, "SPAM", "광고");
        mvc.perform(post("/api/posts/{id}/reports", POST).with(auth()).contentType(MediaType.APPLICATION_JSON).content("{\"detail\":\"x\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
    }

    @Test
    void followAndBlockRoutesMapStateAndProfileRelationFields() throws Exception {
        when(profiles.follow(USER, OTHER)).thenReturn(new ProfileService.FollowState(true, 8));
        mvc.perform(put("/api/users/{id}/follow", OTHER).with(auth()))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "private, no-store"))
            .andExpect(jsonPath("$.following").value(true)).andExpect(jsonPath("$.follower_count").value(8));
        when(profiles.unfollow(USER, OTHER)).thenThrow(SocialException.userNotFound());
        mvc.perform(delete("/api/users/{id}/follow", OTHER).with(auth()))
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.error.code").value("USER_NOT_FOUND"));

        mvc.perform(put("/api/users/{id}/block", OTHER).with(auth())).andExpect(status().isNoContent());
        verify(profiles).block(USER, OTHER);
        mvc.perform(delete("/api/users/{id}/block", OTHER).with(auth())).andExpect(status().isNoContent());
        verify(profiles).unblock(USER, OTHER);

        when(profiles.blockedUsers(USER)).thenReturn(List.of(AUTHOR));
        mvc.perform(get("/api/me/blocked-users").with(auth()))
            .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "private, no-store"))
            .andExpect(jsonPath("$.users.length()").value(1))
            .andExpect(jsonPath("$.users[0].user_id").value(OTHER.toString()))
            .andExpect(jsonPath("$.users[0].display_name").value("여행자"))
            .andExpect(jsonPath("$.users[0].has_profile_image").value(true));

        when(profiles.profile(USER, OTHER)).thenReturn(new ProfileService.Profile(OTHER, "여행자", null, null, true, 0, 0, 0, 0, 0, false, 5, 6, false, true));
        mvc.perform(get("/api/users/{id}/profile", OTHER).with(auth()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.follower_count").value(5)).andExpect(jsonPath("$.following_count").value(6))
            .andExpect(jsonPath("$.is_following").value(false)).andExpect(jsonPath("$.is_blocked").value(true));
    }

    @Test
    void notificationsOmitAbsentTargetsAndReadAllReturnsRemainingUnread() throws Exception {
        NotificationService.Item joined = new NotificationService.Item(NOTE, "TRIP_MEMBER_JOINED", AUTHOR, null, TRIP, "제주", null, null, null, null, AT, false);
        when(notifications.list(USER, null, 20)).thenReturn(new NotificationService.Page(List.of(joined), null, 5));
        mvc.perform(get("/api/notifications").with(auth()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.notifications[0].notification_id").value(NOTE.toString()))
            .andExpect(jsonPath("$.notifications[0].type").value("TRIP_MEMBER_JOINED"))
            .andExpect(jsonPath("$.notifications[0].actor.display_name").value("여행자"))
            .andExpect(jsonPath("$.notifications[0].trip_id").value(TRIP.toString()))
            .andExpect(jsonPath("$.notifications[0].trip_name").value("제주"))
            .andExpect(jsonPath("$.notifications[0].post_id").doesNotExist())
            .andExpect(jsonPath("$.notifications[0].comment_preview").doesNotExist())
            .andExpect(jsonPath("$.notifications[0].read").value(false))
            .andExpect(jsonPath("$.unread_count").value(5)).andExpect(jsonPath("$.next_cursor").value(nullValue()));
        when(notifications.unreadCount(USER)).thenReturn(5L);
        mvc.perform(get("/api/notifications/unread-count").with(auth())).andExpect(jsonPath("$.unread_count").value(5));
        when(notifications.unreadCount(USER)).thenReturn(1L);
        mvc.perform(post("/api/notifications/read").with(auth())).andExpect(status().isOk()).andExpect(jsonPath("$.unread_count").value(1));
        verify(notifications).markAllRead(USER);
    }

    @Test
    void everySocialRouteRequiresAuthentication() throws Exception {
        mvc.perform(get("/api/me/profile")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error.code").value("AUTHENTICATION_REQUIRED"));
        mvc.perform(get("/api/users/{id}/profile-image", OTHER)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/posts")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/posts/{id}/photos/{i}", POST, 0)).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/posts/{id}/like", POST)).andExpect(status().isUnauthorized());
        mvc.perform(multipart("/api/posts").part(json("post", "{}"))).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/notifications")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/notifications/read")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/users/{id}/follow", OTHER)).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/users/{id}/block", OTHER)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me/blocked-users")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/posts/{id}/reports", POST).contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"SPAM\"}"))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(profiles, posts, notifications);
    }

    private static MockPart image(String name, String type) {
        MockPart part = new MockPart(name, "photo", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF});
        part.getHeaders().setContentType(MediaType.parseMediaType(type));
        return part;
    }

    private static MockPart json(String name, String body) {
        MockPart part = new MockPart(name, body.getBytes(StandardCharsets.UTF_8));
        part.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return part;
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor auth() {
        return authentication(new UsernamePasswordAuthenticationToken(new AuthenticatedUser(USER), null, List.of()));
    }
}
