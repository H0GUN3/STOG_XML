package com.stog.backend;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** SOCIAL-001 discovery posts, likes and comments; SOCIAL-002 caption edits and reports. */
@RestController
final class PostController {
    static final int DEFAULT_LIMIT = 20;
    static final int MAX_LIMIT = 30;

    private final PostService posts;

    PostController(PostService posts) { this.posts = posts; }

    @PostMapping(value = "/api/posts", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<PostResponse> create(@Valid @RequestPart("post") PostRequest request, @RequestPart(value = "images", required = false) List<MultipartFile> images,
            Authentication authentication) {
        UUID author = ProfileController.principal(authentication);
        PostService.Draft draft = new PostService.Draft(TripProductController.canonicalUuid(request.requestId()), request.kind(), request.caption(),
            request.placeId() == null ? null : TripProductController.canonicalUuid(request.placeId()),
            request.recordIds() == null ? null : request.recordIds().stream().map(TripProductController::canonicalUuid).toList(), request.visibility());
        List<SocialImageStorage.Image> uploads = images == null ? List.of() : images.stream().map(ProfileController::image).toList();
        PostService.Created created = posts.create(author, draft, uploads);
        return ResponseEntity.status(created.created() ? 201 : 200).header("Cache-Control", "private, no-store").body(post(created.post()));
    }

    @GetMapping("/api/posts")
    ResponseEntity<PageResponse> feed(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit, Authentication authentication) {
        return json(page(posts.feed(ProfileController.principal(authentication), cursor, limit(limit))));
    }

    @GetMapping("/api/users/{userId}/posts")
    ResponseEntity<PageResponse> byUser(@PathVariable String userId, @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit,
            Authentication authentication) {
        return json(page(posts.byAuthor(ProfileController.principal(authentication), TripProductController.canonicalUuid(userId), cursor, limit(limit))));
    }

    @GetMapping("/api/me/private-posts")
    ResponseEntity<PageResponse> privatePosts(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit,
            Authentication authentication) {
        return json(page(posts.privatePosts(ProfileController.principal(authentication), cursor, limit(limit))));
    }

    @GetMapping("/api/me/liked-posts")
    ResponseEntity<PageResponse> liked(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit, Authentication authentication) {
        return json(page(posts.liked(ProfileController.principal(authentication), cursor, limit(limit))));
    }

    @GetMapping("/api/posts/{postId}")
    ResponseEntity<PostResponse> detail(@PathVariable String postId, Authentication authentication) {
        return json(post(posts.post(ProfileController.principal(authentication), TripProductController.canonicalUuid(postId))));
    }

    @PatchMapping(value = "/api/posts/{postId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<PostResponse> edit(@PathVariable String postId, @Valid @RequestBody EditRequest request, Authentication authentication) {
        return json(post(posts.edit(ProfileController.principal(authentication), TripProductController.canonicalUuid(postId), request.caption())));
    }

    @PostMapping(value = "/api/posts/{postId}/reports", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> report(@PathVariable String postId, @Valid @RequestBody ReportRequest request, Authentication authentication) {
        posts.report(ProfileController.principal(authentication), TripProductController.canonicalUuid(postId), request.reason(), request.detail());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/api/posts/{postId}")
    ResponseEntity<Void> delete(@PathVariable String postId, Authentication authentication) {
        posts.delete(ProfileController.principal(authentication), TripProductController.canonicalUuid(postId));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/posts/{postId}/photos/{index}")
    ResponseEntity<byte[]> photo(@PathVariable String postId, @PathVariable int index, @RequestParam(defaultValue = "false") boolean thumbnail,
            Authentication authentication) {
        return ProfileController.jpeg(posts.photo(ProfileController.principal(authentication), TripProductController.canonicalUuid(postId), index, thumbnail));
    }

    @PutMapping("/api/posts/{postId}/like")
    ResponseEntity<LikeResponse> like(@PathVariable String postId, Authentication authentication) {
        return json(like(posts.like(ProfileController.principal(authentication), TripProductController.canonicalUuid(postId))));
    }

    @DeleteMapping("/api/posts/{postId}/like")
    ResponseEntity<LikeResponse> unlike(@PathVariable String postId, Authentication authentication) {
        return json(like(posts.unlike(ProfileController.principal(authentication), TripProductController.canonicalUuid(postId))));
    }

    @GetMapping("/api/posts/{postId}/comments")
    ResponseEntity<CommentPageResponse> comments(@PathVariable String postId, @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit, Authentication authentication) {
        PostService.CommentPage page = posts.comments(ProfileController.principal(authentication), TripProductController.canonicalUuid(postId), cursor, limit(limit));
        return json(new CommentPageResponse(page.comments().stream().map(PostController::comment).toList(), page.nextCursor()));
    }

    @PostMapping(value = "/api/posts/{postId}/comments", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<CommentResponse> addComment(@PathVariable String postId, @Valid @RequestBody CommentRequest request, Authentication authentication) {
        PostService.CommentCreated created = posts.addComment(ProfileController.principal(authentication), TripProductController.canonicalUuid(postId),
            TripProductController.canonicalUuid(request.requestId()), request.body());
        return ResponseEntity.status(created.created() ? 201 : 200).header("Cache-Control", "private, no-store").body(comment(created.comment()));
    }

    @DeleteMapping("/api/posts/{postId}/comments/{commentId}")
    ResponseEntity<Void> deleteComment(@PathVariable String postId, @PathVariable String commentId, Authentication authentication) {
        posts.deleteComment(ProfileController.principal(authentication), TripProductController.canonicalUuid(postId), TripProductController.canonicalUuid(commentId));
        return ResponseEntity.noContent().build();
    }

    /** limit 1..30, default 20. */
    static int limit(Integer limit) {
        if (limit == null) return DEFAULT_LIMIT;
        if (limit < 1 || limit > MAX_LIMIT) throw SocialException.invalid();
        return limit;
    }

    static <T> ResponseEntity<T> json(T body) { return ResponseEntity.ok().header("Cache-Control", "private, no-store").body(body); }

    private static PageResponse page(PostService.Page page) {
        return new PageResponse(page.posts().stream().map(PostController::post).toList(), page.nextCursor());
    }

    private static PostResponse post(PostService.Post p) {
        return new PostResponse(p.postId(), ProfileController.user(p.author()), p.kind(), p.caption(), p.createdAt(),
            p.place() == null ? null : new PlaceResponse(p.place().placeId(), p.place().name()),
            p.photos().stream().map(photo -> new PhotoResponse(photo.index(), photo.width(), photo.height(), photo.latitude(), photo.longitude())).toList(),
            p.likeCount(), p.commentCount(), p.likedByMe(), p.edited());
    }

    private static LikeResponse like(PostService.LikeState state) { return new LikeResponse(state.likeCount(), state.likedByMe()); }

    private static CommentResponse comment(PostService.Comment c) {
        return new CommentResponse(c.commentId(), ProfileController.user(c.author()), c.body(), c.createdAt(), c.canDelete());
    }

    record PostRequest(@JsonProperty("request_id") @NotNull String requestId, @NotNull String kind, String caption, @JsonProperty("place_id") String placeId,
        @JsonProperty("record_ids") List<String> recordIds, String visibility) {}
    record PostResponse(@JsonProperty("post_id") UUID postId, ProfileController.UserRefResponse author, String kind, String caption,
        @JsonProperty("created_at") Instant createdAt, PlaceResponse place, List<PhotoResponse> photos, @JsonProperty("like_count") long likeCount,
        @JsonProperty("comment_count") long commentCount, @JsonProperty("liked_by_me") boolean likedByMe, boolean edited) {}
    record EditRequest(@NotNull String caption) {}
    record ReportRequest(@NotNull String reason, String detail) {}
    record PlaceResponse(@JsonProperty("place_id") UUID placeId, String name) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record PhotoResponse(int index, int width, int height, BigDecimal latitude, BigDecimal longitude) {}
    record PageResponse(List<PostResponse> posts, @JsonProperty("next_cursor") String nextCursor) {}
    record LikeResponse(@JsonProperty("like_count") long likeCount, @JsonProperty("liked_by_me") boolean likedByMe) {}
    record CommentRequest(@JsonProperty("request_id") @NotNull String requestId, @NotNull String body) {}
    record CommentResponse(@JsonProperty("comment_id") UUID commentId, ProfileController.UserRefResponse author, String body,
        @JsonProperty("created_at") Instant createdAt, @JsonProperty("can_delete") boolean canDelete) {}
    record CommentPageResponse(List<CommentResponse> comments, @JsonProperty("next_cursor") String nextCursor) {}
}
