package com.stog.backend;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Server-side Naver login (C1-03). The app opens {@link #start} in a browser tab, Naver sends the browser to the callback
 * ({@link #complete}), and the app trades the one-time handoff code it gets back for its result ({@link #redeem}).
 *
 * <p>Three things keep a round trip with the app and browser that began it. The state must come back in the same browser
 * (cookie) and works once. The handoff code works once, for two minutes, and only together with a verifier whose SHA-256 the
 * app registered at the start, so a code caught by another app or page is worthless. The purpose chosen at the start decides
 * the only endpoint that accepts the code: a login code cannot link and a link code cannot sign in. Which account a link
 * code attaches to comes from the signed-in request that redeems it, never from anything the browser carried.
 */
@Service
final class NaverLoginService {
    enum Purpose { LOGIN, LINK }
    record Started(String state, URI authorizeUri) {}

    /** Long enough to sign in at Naver, two-step verification included. */
    static final long STATE_SECONDS = 600;
    /** The app redeems the code as soon as the browser hands it over. */
    static final long HANDOFF_SECONDS = 120;
    /** Starting needs no sign-in, so the number of open round trips is capped; expired ones are removed on every start. */
    static final int MAX_PENDING_STATES = 5000;
    /** 32 random bytes in unpadded base64url: the shape of every state, handoff code, verifier and challenge. */
    private static final String SECRET = "[A-Za-z0-9_-]{43}";
    private static final Pattern CREDENTIAL = Pattern.compile("(" + SECRET + ")\\.(" + SECRET + ")");

    private final JdbcTemplate jdbc;
    private final NaverTokenVerifier naver;

    NaverLoginService(JdbcTemplate jdbc, NaverTokenVerifier naver) {
        this.jdbc = jdbc;
        this.naver = naver;
    }

    /** {@code challenge} is the base64url SHA-256 of the verifier the app keeps to itself. */
    Started start(String purpose, String challenge) {
        Purpose parsed = "login".equals(purpose) ? Purpose.LOGIN : "link".equals(purpose) ? Purpose.LINK : null;
        if (parsed == null || challenge == null || !challenge.matches(SECRET)) throw AuthException.invalid();
        byte[] appChallenge;
        try {
            appChallenge = Base64.getUrlDecoder().decode(challenge);
        } catch (IllegalArgumentException exception) {
            throw AuthException.invalid();
        }
        String state = AuthService.token();
        URI authorizeUri = naver.authorizeUri(state);
        jdbc.update("DELETE FROM auth_naver_state WHERE expires_at<=clock_timestamp()");
        jdbc.update("DELETE FROM auth_naver_handoff WHERE expires_at<=clock_timestamp()");
        int opened = jdbc.update("INSERT INTO auth_naver_state(state_hash,purpose,app_challenge,expires_at) "
                + "SELECT ?,?,?,clock_timestamp()+INTERVAL '" + STATE_SECONDS + " seconds' "
                + "WHERE (SELECT count(*) FROM auth_naver_state)<" + MAX_PENDING_STATES,
            AuthService.hash(state), parsed.name(), appChallenge);
        if (opened == 0) throw AuthException.unavailable();
        return new Started(state, authorizeUri);
    }

    /**
     * {@code browserState} is the state this browser was given at the start. The state is spent before Naver is asked
     * anything, so a refused or failed sign-in cannot be replayed either.
     */
    String complete(String state, String browserState, String code) {
        if (state == null || !state.matches(SECRET) || browserState == null || !MessageDigest.isEqual(
                state.getBytes(StandardCharsets.US_ASCII), browserState.getBytes(StandardCharsets.US_ASCII))) {
            throw AuthException.required();
        }
        List<Flow> flows = jdbc.query("DELETE FROM auth_naver_state WHERE state_hash=? "
                + "RETURNING purpose,app_challenge,expires_at>clock_timestamp()",
            (result, row) -> new Flow(result.getString(1), result.getBytes(2), result.getBoolean(3)), AuthService.hash(state));
        if (flows.isEmpty() || !flows.get(0).live()) throw AuthException.required();
        if (code == null || code.isBlank() || code.length() > 512) throw AuthException.required();
        ProviderIdentity identity = naver.verifyCode(code, state);
        String handoff = AuthService.token();
        jdbc.update("INSERT INTO auth_naver_handoff(code_hash,purpose,app_challenge,subject,nickname,real_name,expires_at) "
                + "VALUES (?,?,?,?,?,?,clock_timestamp()+INTERVAL '" + HANDOFF_SECONDS + " seconds')",
            AuthService.hash(handoff), flows.get(0).purpose(), flows.get(0).appChallenge(),
            identity.subject(), identity.nickname(), identity.realName());
        return handoff;
    }

    /** {@code credential} is {@code <handoff code>.<verifier>}. The code is spent by this call even when it is refused. */
    ProviderIdentity redeem(Purpose purpose, String credential) {
        Matcher parts = CREDENTIAL.matcher(credential == null ? "" : credential);
        if (!parts.matches()) throw AuthException.invalid();
        List<Handoff> handoffs = jdbc.query("DELETE FROM auth_naver_handoff WHERE code_hash=? "
                + "RETURNING purpose,app_challenge,subject,nickname,real_name,expires_at>clock_timestamp()",
            (result, row) -> new Handoff(result.getString(1), result.getBytes(2), result.getString(3), result.getString(4),
                result.getString(5), result.getBoolean(6)), AuthService.hash(parts.group(1)));
        if (handoffs.isEmpty()) throw AuthException.required();
        Handoff handoff = handoffs.get(0);
        if (!handoff.live() || !handoff.purpose().equals(purpose.name())
                || !MessageDigest.isEqual(handoff.appChallenge(), AuthService.hash(parts.group(2)))) {
            throw AuthException.required();
        }
        return new ProviderIdentity(handoff.subject(), HANDOFF_SECONDS, handoff.nickname(), handoff.realName());
    }

    private record Flow(String purpose, byte[] appChallenge, boolean live) {}
    private record Handoff(String purpose, byte[] appChallenge, String subject, String nickname, String realName, boolean live) {}
}
