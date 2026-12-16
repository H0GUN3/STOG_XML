package com.stog.backend;

import java.net.URI;
import java.time.Duration;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The two pages of the Naver login round trip that a browser visits. Both only redirect; neither shows or returns a token. */
@RestController
@RequestMapping("/api/auth/naver")
final class NaverLoginController {
    /** Where the browser hands the result back to the app. Fixed here and never taken from a request. */
    static final String APP_REDIRECT = "stog://auth/naver";
    /** The __Host- prefix stops any other genn.club site from planting this cookie in the browser. */
    static final String STATE_COOKIE = "__Host-stog-naver-state";

    private final NaverLoginService service;
    /** Each start stores a pending state; the per-client limit keeps one client from filling the shared cap that every login waits on. */
    private final ClientRateLimit startLimit = new ClientRateLimit(10);

    NaverLoginController(NaverLoginService service) {
        this.service = service;
    }

    @GetMapping("/start")
    ResponseEntity<Void> start(@RequestParam(required = false) String purpose,
            @RequestParam(required = false) String challenge, jakarta.servlet.http.HttpServletRequest request) {
        if (!startLimit.allow(request)) return toApp("error=failed");
        NaverLoginService.Started started;
        try {
            started = service.start(purpose, challenge);
        } catch (AuthException exception) {
            if (exception.status() == HttpStatus.BAD_REQUEST.value()) throw exception;
            return toApp("error=failed");
        }
        return redirect(started.authorizeUri(), stateCookie(started.state(), NaverLoginService.STATE_SECONDS));
    }

    @GetMapping("/callback")
    ResponseEntity<Void> callback(@RequestParam(required = false) String state, @RequestParam(required = false) String code,
            @RequestParam(required = false) String error,
            @CookieValue(name = STATE_COOKIE, required = false) String browserState) {
        try {
            return toApp("code=" + service.complete(state, browserState, code));
        } catch (AuthException exception) {
            return toApp("access_denied".equals(error) ? "error=cancelled" : "error=failed");
        }
    }

    private static ResponseEntity<Void> toApp(String result) {
        return redirect(URI.create(APP_REDIRECT + "?" + result), stateCookie("", 0));
    }

    private static ResponseEntity<Void> redirect(URI location, ResponseCookie cookie) {
        return ResponseEntity.status(HttpStatus.FOUND).location(location)
            .header(HttpHeaders.SET_COOKIE, cookie.toString())
            .cacheControl(CacheControl.noStore()).header("Pragma", "no-cache")
            .header("Referrer-Policy", "no-referrer").build();
    }

    private static ResponseCookie stateCookie(String value, long seconds) {
        return ResponseCookie.from(STATE_COOKIE, value).httpOnly(true).secure(true).sameSite("Lax").path("/")
            .maxAge(Duration.ofSeconds(seconds)).build();
    }
}
