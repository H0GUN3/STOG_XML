package com.stog.backend;

import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
final class ProfileController {
    private final AuthService service;
    private final ProfileService profiles;

    ProfileController(AuthService service, ProfileService profiles) {
        this.service = service;
        this.profiles = profiles;
    }

    @GetMapping("/api/me")
    ResponseEntity<ProfileResponse> me(Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("Pragma", "no-cache")
            .body(new ProfileResponse(service.currentDisplayName(principal(authentication))));
    }

    @GetMapping("/api/me/profile")
    ResponseEntity<UserProfileResponse> myProfile(Authentication authentication) {
        UUID me = principal(authentication);
        return json(profiles.profile(me, me));
    }

    @GetMapping("/api/users/{userId}/profile")
    ResponseEntity<UserProfileResponse> profile(@PathVariable String userId, Authentication authentication) {
        return json(profiles.profile(principal(authentication), TripProductController.canonicalUuid(userId)));
    }

    @PutMapping("/api/users/{userId}/follow")
    ResponseEntity<FollowResponse> follow(@PathVariable String userId, Authentication authentication) {
        return PostController.json(follow(profiles.follow(principal(authentication), TripProductController.canonicalUuid(userId))));
    }

    @DeleteMapping("/api/users/{userId}/follow")
    ResponseEntity<FollowResponse> unfollow(@PathVariable String userId, Authentication authentication) {
        return PostController.json(follow(profiles.unfollow(principal(authentication), TripProductController.canonicalUuid(userId))));
    }

    @PutMapping("/api/users/{userId}/block")
    ResponseEntity<Void> block(@PathVariable String userId, Authentication authentication) {
        profiles.block(principal(authentication), TripProductController.canonicalUuid(userId));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/api/users/{userId}/block")
    ResponseEntity<Void> unblock(@PathVariable String userId, Authentication authentication) {
        profiles.unblock(principal(authentication), TripProductController.canonicalUuid(userId));
        return ResponseEntity.noContent().build();
    }

    /** F-07: the viewer's own blocked users, so a block can be lifted without reaching the profile through posts that are now hidden. */
    @GetMapping("/api/me/blocked-users")
    ResponseEntity<BlockedUsersResponse> blockedUsers(Authentication authentication) {
        return PostController.json(new BlockedUsersResponse(profiles.blockedUsers(principal(authentication)).stream().map(ProfileController::user).toList()));
    }

    @PatchMapping(value = "/api/me/profile", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<UserProfileResponse> update(@RequestBody ProfileChange change, Authentication authentication) {
        return json(profiles.update(principal(authentication), new ProfileService.Change(change.displayName(), change.realName(), change.bio())));
    }

    @PutMapping(value = "/api/me/profile-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<UserProfileResponse> setImage(@RequestPart("image") MultipartFile image, Authentication authentication) {
        return json(profiles.setImage(principal(authentication), image(image)));
    }

    @DeleteMapping("/api/me/profile-image")
    ResponseEntity<UserProfileResponse> removeImage(Authentication authentication) {
        return json(profiles.removeImage(principal(authentication)));
    }

    @GetMapping("/api/users/{userId}/profile-image")
    ResponseEntity<byte[]> image(@PathVariable String userId, @RequestParam(defaultValue = "false") boolean thumbnail, Authentication authentication) {
        principal(authentication);
        return jpeg(profiles.image(TripProductController.canonicalUuid(userId), thumbnail));
    }

    static UUID principal(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedUser user)) throw AuthException.required();
        return user.userId();
    }

    static SocialImageStorage.Image image(MultipartFile file) {
        return new SocialImageStorage.Image(file.getContentType(), file.getSize(), file);
    }

    static ResponseEntity<byte[]> jpeg(byte[] bytes) {
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).header("Cache-Control", "private, no-store")
            .header("X-Content-Type-Options", "nosniff").contentLength(bytes.length).body(bytes);
    }

    static UserRefResponse user(ProfileService.UserRef user) {
        return new UserRefResponse(user.userId(), user.displayName(), user.hasProfileImage());
    }

    private static ResponseEntity<UserProfileResponse> json(ProfileService.Profile p) {
        return ResponseEntity.ok().header("Cache-Control", "private, no-store").body(new UserProfileResponse(p.userId(), p.displayName(), p.realName(), p.bio(),
            p.hasProfileImage(), p.cellCount(), p.tripCount(), p.likeCount(), p.postCount(), p.regionCount(), p.me(), p.followerCount(), p.followingCount(),
            p.following(), p.blocked()));
    }

    private static FollowResponse follow(ProfileService.FollowState state) { return new FollowResponse(state.following(), state.followerCount()); }

    record ProfileResponse(@JsonProperty("display_name") String displayName) {}
    record ProfileChange(@JsonProperty("display_name") String displayName, @JsonProperty("real_name") String realName, String bio) {}
    record UserRefResponse(@JsonProperty("user_id") UUID userId, @JsonProperty("display_name") String displayName,
        @JsonProperty("has_profile_image") boolean hasProfileImage) {}
    record UserProfileResponse(@JsonProperty("user_id") UUID userId, @JsonProperty("display_name") String displayName,
        @JsonProperty("real_name") String realName, String bio,
        @JsonProperty("has_profile_image") boolean hasProfileImage, @JsonProperty("cell_count") long cellCount, @JsonProperty("trip_count") long tripCount,
        @JsonProperty("like_count") long likeCount, @JsonProperty("post_count") long postCount, @JsonProperty("region_count") long regionCount,
        @JsonProperty("is_me") boolean isMe, @JsonProperty("follower_count") long followerCount, @JsonProperty("following_count") long followingCount,
        @JsonProperty("is_following") boolean isFollowing, @JsonProperty("is_blocked") boolean isBlocked) {}
    record BlockedUsersResponse(List<UserRefResponse> users) {}
    record FollowResponse(boolean following, @JsonProperty("follower_count") long followerCount) {}
}
