package com.stog.backend;

import java.net.URI;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * C1-03 decisions of the Naver round trip, given what the tables answer. A state and a handoff are read only by the DELETE
 * that spends them; that statement against real tables is in NaverLoginPostgresIntegrationTest.
 */
class NaverLoginServiceTest {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String SPEND_STATE = "DELETE FROM auth_naver_state WHERE state_hash=? RETURNING";
    private static final String SPEND_HANDOFF = "DELETE FROM auth_naver_handoff WHERE code_hash=? RETURNING";
    private static final ProviderIdentity TRAVELER = new ProviderIdentity("naver-subject_1", 3600, "여행자", "김여행");

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final NaverTokenVerifier naver = mock(NaverTokenVerifier.class);
    private final NaverLoginService service = new NaverLoginService(jdbc, naver);
    private final String verifier = secret();
    private final String state = secret();
    private final String code = secret();

    @Test
    void startRejectsUnknownPurposeAndMalformedChallengeBeforeNaverOrTheDatabase() {
        String challenge = challenge(verifier);
        assertStatus(400, () -> service.start(null, challenge));
        assertStatus(400, () -> service.start("admin", challenge));
        assertStatus(400, () -> service.start("LOGIN", challenge));
        assertStatus(400, () -> service.start("login", null));
        assertStatus(400, () -> service.start("login", challenge.substring(1)));
        assertStatus(400, () -> service.start("login", challenge + "="));
        assertStatus(400, () -> service.start("login", "+" + challenge.substring(1)));
        verifyNoInteractions(jdbc, naver);
    }

    @Test
    void startStoresHashesOnlyAndIsRefusedWhenNoRoundTripSlotIsFree() {
        when(naver.authorizeUri(anyString())).thenAnswer(call -> URI.create("https://nid.naver.com/?state=" + call.getArgument(0)));
        assertStatus(503, () -> service.start("login", challenge(verifier)));

        when(jdbc.update(startsWith("INSERT INTO auth_naver_state"), any(), any(), any())).thenReturn(1);
        NaverLoginService.Started started = service.start("link", challenge(verifier));

        assertTrue(started.state().matches("[A-Za-z0-9_-]{43}"));
        assertEquals("https://nid.naver.com/?state=" + started.state(), started.authorizeUri().toString());
        verify(jdbc).update(startsWith("INSERT INTO auth_naver_state"),
            eq(AuthService.hash(started.state())), eq("LINK"), eq(AuthService.hash(verifier)));
    }

    @Test
    void startWritesNothingWhenNaverLoginIsOff() {
        when(naver.authorizeUri(anyString())).thenThrow(AuthException.unavailable());
        assertStatus(503, () -> service.start("login", challenge(verifier)));
        verifyNoInteractions(jdbc);
    }

    @Test
    void callbackNeedsTheSameStateFromTheBrowserBeforeAnythingIsRead() {
        assertStatus(401, () -> service.complete(state, null, "naver-code"));
        assertStatus(401, () -> service.complete(state, secret(), "naver-code"));
        assertStatus(401, () -> service.complete(null, null, "naver-code"));
        assertStatus(401, () -> service.complete("not-a-state", "not-a-state", "naver-code"));
        verifyNoInteractions(jdbc, naver);
    }

    @Test
    void unknownReusedOrExpiredStateNeverReachesNaver() throws SQLException {
        assertStatus(401, () -> service.complete(state, state, "naver-code"));
        stateRow("LOGIN", false);
        assertStatus(401, () -> service.complete(state, state, "naver-code"));
        verifyNoInteractions(naver);
    }

    @Test
    void liveStateWithoutACodeIsSpentWithoutAskingNaver() throws SQLException {
        stateRow("LOGIN", true);
        assertStatus(401, () -> service.complete(state, state, null));
        assertStatus(401, () -> service.complete(state, state, " "));
        assertStatus(401, () -> service.complete(state, state, "c".repeat(513)));
        verifyNoInteractions(naver);
    }

    @Test
    void identityNaverRefusesLeavesNoHandoff() throws SQLException {
        stateRow("LOGIN", true);
        when(naver.verifyCode("naver-code", state)).thenThrow(AuthException.required());
        assertStatus(401, () -> service.complete(state, state, "naver-code"));
        verify(jdbc, never()).update(startsWith("INSERT INTO auth_naver_handoff"), any(), any(), any(), any(), any(), any());
    }

    @Test
    void liveStateLeavesTheVerifiedIdentityUnderAHashedOneTimeCode() throws SQLException {
        stateRow("LINK", true);
        when(naver.verifyCode("naver-code", state)).thenReturn(TRAVELER);

        String handoff = service.complete(state, state, "naver-code");

        assertTrue(handoff.matches("[A-Za-z0-9_-]{43}"));
        verify(jdbc).update(startsWith("INSERT INTO auth_naver_handoff"), eq(AuthService.hash(handoff)), eq("LINK"),
            eq(AuthService.hash(verifier)), eq("naver-subject_1"), eq("여행자"), eq("김여행"));
    }

    @Test
    void malformedCredentialIsRejectedBeforeTheDatabase() {
        for (String malformed : new String[] {null, "", code, code + ".", "." + verifier, code + "." + verifier + "x",
                code + "." + verifier + "." + verifier, "naver-access-token"}) {
            assertStatus(400, () -> service.redeem(NaverLoginService.Purpose.LOGIN, malformed));
        }
        verifyNoInteractions(jdbc);
    }

    @Test
    void handoffIsRefusedWhenUnknownReusedExpiredForAnotherPurposeOrWithAnotherVerifier() throws SQLException {
        String credential = code + "." + verifier;
        assertStatus(401, () -> service.redeem(NaverLoginService.Purpose.LOGIN, credential));
        handoffRow("LOGIN", false);
        assertStatus(401, () -> service.redeem(NaverLoginService.Purpose.LOGIN, credential));
        handoffRow("LOGIN", true);
        assertStatus(401, () -> service.redeem(NaverLoginService.Purpose.LINK, credential));
        assertStatus(401, () -> service.redeem(NaverLoginService.Purpose.LOGIN, code + "." + secret()));
        handoffRow("LINK", true);
        assertStatus(401, () -> service.redeem(NaverLoginService.Purpose.LOGIN, credential));
    }

    @Test
    void handoffWithTheStartingVerifierAndPurposeGivesTheIdentity() throws SQLException {
        handoffRow("LINK", true);

        ProviderIdentity identity = service.redeem(NaverLoginService.Purpose.LINK, code + "." + verifier);

        assertEquals("naver-subject_1", identity.subject());
        assertEquals("여행자", identity.nickname());
        assertEquals("김여행", identity.realName());
        assertTrue(identity.credentialExpiresIn() > 0);
    }

    /** What the state-spending DELETE answers for this test's state. */
    @SuppressWarnings("unchecked")
    private void stateRow(String purpose, boolean live) throws SQLException {
        ResultSet row = mock(ResultSet.class);
        when(row.getString(1)).thenReturn(purpose);
        when(row.getBytes(2)).thenReturn(AuthService.hash(verifier));
        when(row.getBoolean(3)).thenReturn(live);
        when(jdbc.query(startsWith(SPEND_STATE), any(RowMapper.class), eq(AuthService.hash(state))))
            .thenAnswer(call -> List.of(call.<RowMapper<Object>>getArgument(1).mapRow(row, 0)));
    }

    /** What the handoff-spending DELETE answers for this test's code. */
    @SuppressWarnings("unchecked")
    private void handoffRow(String purpose, boolean live) throws SQLException {
        ResultSet row = mock(ResultSet.class);
        when(row.getString(1)).thenReturn(purpose);
        when(row.getBytes(2)).thenReturn(AuthService.hash(verifier));
        when(row.getString(3)).thenReturn(TRAVELER.subject());
        when(row.getString(4)).thenReturn(TRAVELER.nickname());
        when(row.getString(5)).thenReturn(TRAVELER.realName());
        when(row.getBoolean(6)).thenReturn(live);
        when(jdbc.query(startsWith(SPEND_HANDOFF), any(RowMapper.class), eq(AuthService.hash(code))))
            .thenAnswer(call -> List.of(call.<RowMapper<Object>>getArgument(1).mapRow(row, 0)));
    }

    private static void assertStatus(int status, Runnable call) {
        assertEquals(status, assertThrows(AuthException.class, call::run).status());
    }

    private static String secret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String challenge(String verifier) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(AuthService.hash(verifier));
    }
}
