package com.stog.backend;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
final class AuthController {
    private final AuthService service;
    /**
     * Per-address caps on account creation paths so one client cannot flood signups or provider exchanges.
     * High enough for a classroom sharing one Wi-Fi address; shared by the three provider exchanges.
     */
    private final ClientRateLimit signupLimit = new ClientRateLimit(30);
    private final ClientRateLimit exchangeLimit = new ClientRateLimit(60);

    AuthController(AuthService service) {
        this.service = service;
    }

    @PostMapping("/signup")
    ResponseEntity<TokenResponse> signup(@Valid @RequestBody SignupRequest request, HttpServletRequest http) {
        limit(signupLimit, http);
        return tokenResponse(HttpStatus.CREATED, service.signup(
            request.username(), request.password(), request.displayName(), request.realName(), request.invitationToken()));
    }

    @PostMapping("/login")
    ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        return tokenResponse(HttpStatus.OK, service.login(request.username(), request.password(), request.invitationToken()));
    }

    @PostMapping("/kakao/exchange")
    ResponseEntity<TokenResponse> exchange(@Valid @RequestBody KakaoExchangeRequest request, HttpServletRequest http) {
        limit(exchangeLimit, http);
        return tokenResponse(HttpStatus.OK, service.exchange(request.kakaoAccessToken()));
    }

    @PostMapping("/google/exchange")
    ResponseEntity<TokenResponse> exchangeGoogle(@Valid @RequestBody GoogleExchangeRequest request, HttpServletRequest http) {
        limit(exchangeLimit, http);
        return tokenResponse(HttpStatus.OK, service.exchangeGoogle(request.googleIdToken()));
    }

    @PostMapping("/naver/exchange")
    ResponseEntity<TokenResponse> exchangeNaver(@Valid @RequestBody NaverExchangeRequest request, HttpServletRequest http) {
        limit(exchangeLimit, http);
        return tokenResponse(HttpStatus.OK, service.exchangeNaver(request.naverHandoff()));
    }

    @PostMapping("/refresh")
    ResponseEntity<TokenResponse> refresh(@Valid @RequestBody RefreshRequest request) {
        return tokenResponse(HttpStatus.OK, service.refresh(request.refreshToken()));
    }

    @PostMapping("/logout")
    ResponseEntity<Void> logout(@Valid @RequestBody RefreshRequest request) {
        service.logout(request.refreshToken());
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).header("Pragma", "no-cache").build();
    }

    private static void limit(ClientRateLimit limit, HttpServletRequest http) {
        if (!limit.allow(http)) throw new AuthException(429, "AUTH_RATE_LIMITED", "Too many requests from this client");
    }

    private static ResponseEntity<TokenResponse> tokenResponse(HttpStatus status, AuthService.Tokens tokens) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).header("Pragma", "no-cache")
            .body(new TokenResponse("Bearer", tokens.accessToken(), tokens.accessExpiresIn(),
                tokens.refreshToken(), tokens.refreshExpiresIn(), tokens.newAccount()));
    }

    record SignupRequest(
        @NotBlank @Size(max = 32) String username,
        @NotNull String password,
        @JsonProperty("display_name") @NotBlank @Size(max = 80) String displayName,
        @JsonProperty("real_name") @Size(max = 80) String realName,
        @JsonProperty("invitation_token") @Size(max = 64) @Pattern(regexp = "[A-Za-z0-9_-]+") String invitationToken) {}

    record LoginRequest(
        @NotBlank @Size(max = 32) String username,
        @NotNull String password,
        @JsonProperty("invitation_token") @Size(max = 64) @Pattern(regexp = "[A-Za-z0-9_-]+") String invitationToken) {}

    record KakaoExchangeRequest(
        @JsonProperty("kakao_access_token") @NotBlank @Size(max = 4096) @Pattern(regexp = "\\S+") String kakaoAccessToken) {}

    record GoogleExchangeRequest(
        @JsonProperty("google_id_token") @NotBlank @Size(max = 4096) @Pattern(regexp = "\\S+") String googleIdToken) {}

    record NaverExchangeRequest(
        @JsonProperty("naver_handoff") @NotBlank @Size(max = 128) @Pattern(regexp = "\\S+") String naverHandoff) {}

    record RefreshRequest(
        @JsonProperty("refresh_token") @NotBlank @Size(max = 4096) @Pattern(regexp = "\\S+") String refreshToken) {}

    record TokenResponse(
        @JsonProperty("token_type") String tokenType,
        @JsonProperty("access_token") String accessToken,
        @JsonProperty("access_expires_in") long accessExpiresIn,
        @JsonProperty("refresh_token") String refreshToken,
        @JsonProperty("refresh_expires_in") long refreshExpiresIn,
        @JsonProperty("new_account") boolean newAccount) {}
}
