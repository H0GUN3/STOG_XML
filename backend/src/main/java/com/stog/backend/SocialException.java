package com.stog.backend;

/** SOCIAL-001 profile, post, comment and notification failures rendered with the common error envelope. */
final class SocialException extends RuntimeException {
    private final int status;
    private final String code;

    SocialException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    int status() { return status; }
    String code() { return code; }

    static SocialException invalid() { return new SocialException(400, "INVALID_REQUEST", "The request is invalid"); }
    static SocialException userNotFound() { return new SocialException(404, "USER_NOT_FOUND", "The user was not found"); }
    static SocialException postNotFound() { return new SocialException(404, "POST_NOT_FOUND", "The post was not found"); }
    static SocialException requestReused() { return new SocialException(409, "REQUEST_ID_REUSED", "The request ID was already used for a different request"); }
}
