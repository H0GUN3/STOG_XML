package com.stog.backend;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import jakarta.servlet.http.Cookie;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** C1-03: the Naver round trip against real tables. Naver itself is replaced; its HTTP calls are in NaverTokenVerifierTest. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ContextConfiguration(initializers = BasketSavePostgresIntegrationTest.DatabaseSafetyGate.class)
class NaverLoginPostgresIntegrationTest {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String AUTHORIZE = "https://nid.naver.com/oauth2.0/authorize?state=";
    private static final String APP_CODE = "stog://auth/naver?code=";
    private static final String APP_FAILED = "stog://auth/naver?error=failed";
    private static final ProviderIdentity TRAVELER = new ProviderIdentity("naver-subject_1", 3600, "여행자", "김여행");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @MockitoBean NaverTokenVerifier naver;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> BasketSavePostgresIntegrationTest.required("STOG_TEST_JDBC_URL"));
        properties.add("spring.datasource.username", () -> BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_USERNAME"));
        properties.add("spring.datasource.password", () -> BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_PASSWORD"));
        properties.add("spring.datasource.hikari.schema", () -> BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_SCHEMA"));
        properties.add("spring.flyway.default-schema", () -> BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_SCHEMA"));
        properties.add("spring.flyway.schemas", () -> BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_SCHEMA"));
        properties.add("spring.flyway.create-schemas", () -> "false");
        properties.add("stog.auth.restricted-owner.enabled", () -> "false");
    }

    @BeforeEach
    void naverAnswers() {
        when(naver.authorizeUri(anyString())).thenAnswer(call -> URI.create(AUTHORIZE + call.getArgument(0)));
        when(naver.verifyCode(eq("good-code"), anyString())).thenReturn(TRAVELER);
        when(naver.verifyCode(eq("refused-code"), anyString())).thenThrow(AuthException.required());
    }

    @AfterEach
    void cleanRows() {
        jdbc.update("DELETE FROM auth_naver_state");
        jdbc.update("DELETE FROM auth_naver_handoff");
        jdbc.update("DELETE FROM auth_refresh_token");
        jdbc.update("DELETE FROM auth_session");
        jdbc.update("DELETE FROM auth_login_exchange");
        jdbc.update("DELETE FROM auth_identity");
        jdbc.update("DELETE FROM auth_password_credential");
        jdbc.update("DELETE FROM stog_user");
    }

    @Test
    void startStoresOnlyTheStateHashAndBindsTheBrowser() throws Exception {
        String verifier = secret();
        MvcResult result = mvc.perform(get("/api/auth/naver/start").param("purpose", "login").param("challenge", challenge(verifier)))
            .andExpect(status().isFound()).andReturn();

        String location = result.getResponse().getHeader("Location");
        assertTrue(location.startsWith(AUTHORIZE));
        String state = location.substring(AUTHORIZE.length());
        assertTrue(state.matches("[A-Za-z0-9_-]{43}"));
        String cookie = result.getResponse().getHeader("Set-Cookie");
        assertTrue(cookie.startsWith(NaverLoginController.STATE_COOKIE + "=" + state + ";"));
        for (String attribute : new String[] {"Path=/", "Secure", "HttpOnly", "SameSite=Lax", "Max-Age=600"}) {
            assertTrue(cookie.contains(attribute), attribute);
        }
        assertEquals("no-store", result.getResponse().getHeader("Cache-Control"));
        assertEquals(1, count("SELECT count(*) FROM auth_naver_state WHERE state_hash=? AND purpose='LOGIN' AND app_challenge=? "
            + "AND expires_at>clock_timestamp()", AuthService.hash(state), AuthService.hash(verifier)));
        assertEquals(1, count("SELECT count(*) FROM auth_naver_state"));
    }

    @Test
    void startRejectsUnknownPurposeAndMalformedChallengeWithoutWriting() throws Exception {
        String challenge = challenge(secret());
        for (MockHttpServletRequestBuilder request : new MockHttpServletRequestBuilder[] {
                get("/api/auth/naver/start").param("challenge", challenge),
                get("/api/auth/naver/start").param("purpose", "admin").param("challenge", challenge),
                get("/api/auth/naver/start").param("purpose", "login"),
                get("/api/auth/naver/start").param("purpose", "login").param("challenge", "short"),
                get("/api/auth/naver/start").param("purpose", "login").param("challenge", challenge + "=") }) {
            mvc.perform(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
        }
        assertEquals(0, count("SELECT count(*) FROM auth_naver_state"));
    }

    @Test
    void startSendsTheAppAFailureWhenNaverLoginIsOffOrTooManyRoundTripsAreOpen() throws Exception {
        when(naver.authorizeUri(anyString())).thenThrow(AuthException.unavailable());
        assertEquals(APP_FAILED, startLocation());
        assertEquals(0, count("SELECT count(*) FROM auth_naver_state"));

        doAnswer(call -> URI.create(AUTHORIZE + call.getArgument(0))).when(naver).authorizeUri(anyString());
        jdbc.update("INSERT INTO auth_naver_state(state_hash,purpose,app_challenge,expires_at) "
            + "SELECT sha256(convert_to(g::text,'UTF8')),'LOGIN',sha256('c'::bytea),clock_timestamp()-INTERVAL '1 second' "
            + "FROM generate_series(1,?) g", NaverLoginService.MAX_PENDING_STATES);
        assertTrue(startLocation().startsWith(AUTHORIZE), "expired round trips do not count against the cap");
        assertEquals(1, count("SELECT count(*) FROM auth_naver_state"));

        jdbc.update("INSERT INTO auth_naver_state(state_hash,purpose,app_challenge,expires_at) "
            + "SELECT sha256(convert_to(g::text,'UTF8')),'LOGIN',sha256('c'::bytea),clock_timestamp()+INTERVAL '5 minutes' "
            + "FROM generate_series(1,?) g", NaverLoginService.MAX_PENDING_STATES - 1);
        assertEquals(APP_FAILED, startLocation());
        assertEquals(NaverLoginService.MAX_PENDING_STATES, count("SELECT count(*) FROM auth_naver_state"));
    }

    @Test
    void loginRoundTripIssuesTokensOnceAndNeverPutsThemInAUrl() throws Exception {
        Flow flow = start("login");
        String location = callback(flow.state(), flow.state(), "good-code", null);

        assertTrue(location.matches("stog://auth/naver\\?code=[A-Za-z0-9_-]{43}"), "only a one-time code travels in the URL");
        String code = location.substring(APP_CODE.length());
        assertEquals(0, count("SELECT count(*) FROM auth_naver_state"));
        assertEquals(1, count("SELECT count(*) FROM auth_naver_handoff WHERE code_hash=? AND purpose='LOGIN' "
            + "AND expires_at>clock_timestamp() AND expires_at<=clock_timestamp()+INTERVAL '120 seconds'", AuthService.hash(code)));
        assertEquals(0, count("SELECT count(*) FROM auth_session"));

        String credential = code + "." + flow.verifier();
        MvcResult exchanged = exchange(credential).andExpect(status().isOk())
            .andExpect(jsonPath("$.token_type").value("Bearer")).andReturn();
        String access = json.readTree(exchanged.getResponse().getContentAsString()).get("access_token").asString();
        assertFalse(location.contains(access));
        assertEquals(1, count("SELECT count(*) FROM auth_identity WHERE provider='NAVER' AND subject='naver-subject_1'"));
        assertEquals(1, count("SELECT count(*) FROM stog_user WHERE display_name='여행자' AND real_name='김여행'"));
        assertEquals(0, count("SELECT count(*) FROM auth_naver_handoff"));

        exchange(credential).andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.error.code").value("AUTHENTICATION_REQUIRED"));
        assertEquals(1, count("SELECT count(*) FROM auth_session"));
    }

    @Test
    void callbackRefusesUnknownReusedAndExpiredStatesBeforeAskingNaver() throws Exception {
        String unknown = secret();
        assertEquals(APP_FAILED, callback(unknown, unknown, "good-code", null));
        assertEquals(APP_FAILED, callback("not-a-state", "not-a-state", "good-code", null));
        assertEquals(APP_FAILED, callback(null, null, "good-code", null));

        Flow expired = start("login");
        jdbc.update("UPDATE auth_naver_state SET expires_at=clock_timestamp()-INTERVAL '1 second'");
        assertEquals(APP_FAILED, callback(expired.state(), expired.state(), "good-code", null));
        verify(naver, never()).verifyCode(anyString(), anyString());

        Flow reused = start("login");
        assertTrue(callback(reused.state(), reused.state(), "good-code", null).startsWith(APP_CODE));
        assertEquals(APP_FAILED, callback(reused.state(), reused.state(), "good-code", null));
        verify(naver, times(1)).verifyCode(anyString(), anyString());
        assertEquals(1, count("SELECT count(*) FROM auth_naver_handoff"));
    }

    @Test
    void callbackRefusesAStateThatThisBrowserDidNotStart() throws Exception {
        Flow flow = start("login");

        assertEquals(APP_FAILED, callback(flow.state(), null, "good-code", null));
        assertEquals(APP_FAILED, callback(flow.state(), start("login").state(), "good-code", null));

        verify(naver, never()).verifyCode(anyString(), anyString());
        assertEquals(0, count("SELECT count(*) FROM auth_naver_handoff"));
    }

    @Test
    void refusedConsentAndRefusedCodeSpendTheStateWithoutAHandoff() throws Exception {
        Flow cancelled = start("login");
        assertEquals("stog://auth/naver?error=cancelled", callback(cancelled.state(), cancelled.state(), null, "access_denied"));
        assertEquals(APP_FAILED, callback(cancelled.state(), cancelled.state(), "good-code", null));

        Flow refused = start("login");
        assertEquals(APP_FAILED, callback(refused.state(), refused.state(), "refused-code", null));
        assertEquals(APP_FAILED, callback(refused.state(), refused.state(), "good-code", null));

        assertEquals(0, count("SELECT count(*) FROM auth_naver_state"));
        assertEquals(0, count("SELECT count(*) FROM auth_naver_handoff"));
    }

    @Test
    void handoffNeedsTheStartingAppsVerifierAndIsSpentByAWrongOne() throws Exception {
        Flow flow = start("login");
        String code = handoffCode(flow);

        exchange(code + "." + secret()).andExpect(status().isUnauthorized());
        exchange(code + "." + flow.verifier()).andExpect(status().isUnauthorized());

        assertEquals(0, count("SELECT count(*) FROM auth_naver_handoff"));
        assertEquals(0, count("SELECT count(*) FROM auth_session"));
        assertEquals(0, count("SELECT count(*) FROM stog_user"));
    }

    @Test
    void expiredUnknownAndMalformedHandoffsIssueNothing() throws Exception {
        Flow flow = start("login");
        String code = handoffCode(flow);
        jdbc.update("UPDATE auth_naver_handoff SET expires_at=clock_timestamp()-INTERVAL '1 second'");

        exchange(code + "." + flow.verifier()).andExpect(status().isUnauthorized());
        exchange(secret() + "." + secret()).andExpect(status().isUnauthorized());
        for (String malformed : new String[] {code, code + ".", code + "." + flow.verifier() + "x", "naver-access-token"}) {
            exchange(malformed).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));
        }
        mvc.perform(post("/api/auth/naver/exchange").contentType(MediaType.APPLICATION_JSON)
                .content("{\"naver_access_token\":\"token-from-another-app\"}"))
            .andExpect(status().isBadRequest());
        assertEquals(0, count("SELECT count(*) FROM auth_session"));
    }

    @Test
    void linkRoundTripAttachesNaverToTheSignedInAccountOnly() throws Exception {
        String access = signup("naverlink01");
        Flow flow = start("link");
        String credential = handoffCode(flow) + "." + flow.verifier();
        assertEquals(1, count("SELECT count(*) FROM auth_naver_handoff WHERE purpose='LINK'"));

        link(null, credential).andExpect(status().isUnauthorized());
        assertEquals(1, count("SELECT count(*) FROM auth_naver_handoff"), "an unauthenticated request never reaches the handoff");
        link(access, credential).andExpect(status().isNoContent());

        assertEquals(1, count("SELECT count(*) FROM auth_identity i JOIN auth_password_credential p ON p.user_id=i.user_id "
            + "WHERE i.provider='NAVER' AND i.subject='naver-subject_1' AND p.username='naverlink01'"));
        assertEquals(1, count("SELECT count(*) FROM stog_user"));
        link(access, credential).andExpect(status().isUnauthorized());
    }

    @Test
    void aLoginHandoffCannotLinkAndALinkHandoffCannotSignIn() throws Exception {
        String access = signup("naverlink02");
        Flow login = start("login");
        link(access, handoffCode(login) + "." + login.verifier()).andExpect(status().isUnauthorized());
        Flow link = start("link");
        exchange(handoffCode(link) + "." + link.verifier()).andExpect(status().isUnauthorized());

        assertEquals(0, count("SELECT count(*) FROM auth_identity"));
        assertEquals(0, count("SELECT count(*) FROM auth_naver_handoff"));
        assertEquals(1, count("SELECT count(*) FROM auth_session"));
    }

    private record Flow(String verifier, String state) {}

    private Flow start(String purpose) throws Exception {
        String verifier = secret();
        String location = mvc.perform(get("/api/auth/naver/start").param("purpose", purpose).param("challenge", challenge(verifier)))
            .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
        assertTrue(location.startsWith(AUTHORIZE));
        return new Flow(verifier, location.substring(AUTHORIZE.length()));
    }

    private String startLocation() throws Exception {
        return mvc.perform(get("/api/auth/naver/start").param("purpose", "login").param("challenge", challenge(secret())))
            .andExpect(status().isFound()).andReturn().getResponse().getHeader("Location");
    }

    private String callback(String state, String browserState, String code, String error) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/auth/naver/callback");
        if (state != null) request.param("state", state);
        if (code != null) request.param("code", code);
        if (error != null) request.param("error", error);
        if (browserState != null) request.cookie(new Cookie(NaverLoginController.STATE_COOKIE, browserState));
        MvcResult result = mvc.perform(request).andExpect(status().isFound()).andReturn();
        assertTrue(result.getResponse().getHeader("Set-Cookie").contains("Max-Age=0"), "the browser binding is cleared");
        return result.getResponse().getHeader("Location");
    }

    private String handoffCode(Flow flow) throws Exception {
        String location = callback(flow.state(), flow.state(), "good-code", null);
        assertTrue(location.startsWith(APP_CODE));
        return location.substring(APP_CODE.length());
    }

    private ResultActions exchange(String credential) throws Exception {
        return mvc.perform(post("/api/auth/naver/exchange").contentType(MediaType.APPLICATION_JSON)
            .content("{\"naver_handoff\":\"" + credential + "\"}"));
    }

    private ResultActions link(String access, String credential) throws Exception {
        MockHttpServletRequestBuilder request = put("/api/me/identities/naver").contentType(MediaType.APPLICATION_JSON)
            .content("{\"provider_token\":\"" + credential + "\"}");
        if (access != null) request.header("Authorization", "Bearer " + access);
        return mvc.perform(request);
    }

    private String signup(String username) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + username + "\",\"password\":\"valid native passphrase 2048!\",\"display_name\":\"여행자\"}"))
            .andExpect(status().isCreated()).andReturn();
        return json.readTree(result.getResponse().getContentAsString()).get("access_token").asString();
    }

    private int count(String sql, Object... arguments) {
        return jdbc.queryForObject(sql, Integer.class, arguments);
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
