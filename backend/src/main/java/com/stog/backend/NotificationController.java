package com.stog.backend;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** SOCIAL-001 in-app notification list, unread count and mark-read. No push delivery. */
@RestController
final class NotificationController {
    private final NotificationService notifications;

    NotificationController(NotificationService notifications) { this.notifications = notifications; }

    @GetMapping("/api/notifications")
    ResponseEntity<PageResponse> list(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit, Authentication authentication) {
        NotificationService.Page page = notifications.list(ProfileController.principal(authentication), cursor, PostController.limit(limit));
        return PostController.json(new PageResponse(page.notifications().stream().map(NotificationController::item).toList(), page.nextCursor(),
            page.unreadCount()));
    }

    @GetMapping("/api/notifications/unread-count")
    ResponseEntity<UnreadResponse> unread(Authentication authentication) {
        return PostController.json(new UnreadResponse(notifications.unreadCount(ProfileController.principal(authentication))));
    }

    /** Without {@code import_job_id} marks the list read; with it, only that finished link import, once its result is opened. */
    @PostMapping("/api/notifications/read")
    ResponseEntity<UnreadResponse> read(@RequestParam(name = "import_job_id", required = false) UUID importJobId, Authentication authentication) {
        UUID me = ProfileController.principal(authentication);
        if (importJobId == null) notifications.markAllRead(me); else notifications.markImportRead(me, importJobId);
        return PostController.json(new UnreadResponse(notifications.unreadCount(me)));
    }

    private static ItemResponse item(NotificationService.Item n) {
        return new ItemResponse(n.notificationId(), n.type(), ProfileController.user(n.actor()), n.postId(), n.tripId(), n.tripName(), n.commentPreview(),
            n.importJobId(), n.importStatus(), n.importCount(), n.createdAt(), n.read());
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ItemResponse(@JsonProperty("notification_id") UUID notificationId, String type, ProfileController.UserRefResponse actor,
        @JsonProperty("post_id") UUID postId, @JsonProperty("trip_id") UUID tripId, @JsonProperty("trip_name") String tripName,
        @JsonProperty("comment_preview") String commentPreview, @JsonProperty("import_job_id") UUID importJobId,
        @JsonProperty("import_status") String importStatus, @JsonProperty("import_count") Integer importCount,
        @JsonProperty("created_at") Instant createdAt, boolean read) {}
    record PageResponse(List<ItemResponse> notifications, @JsonProperty("next_cursor") String nextCursor, @JsonProperty("unread_count") long unreadCount) {}
    record UnreadResponse(@JsonProperty("unread_count") long unreadCount) {}
}
