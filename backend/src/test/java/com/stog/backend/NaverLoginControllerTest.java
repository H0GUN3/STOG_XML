package com.stog.backend;

import java.net.URI;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** C1-03: what a browser and the app see of the Naver round trip, with the security filter chain in place. */
@WebMvcTest(controllers = {NaverLoginController.class, AuthController.class})
@Import({SecurityConfig.class, JsonConfig.class})
@EnableWebSecurity
class NaverLoginControllerTest {
    private static final String STATE = "s".repeat(43);
    private static final String HANDOFF = "h".repeat(43);

    @Autowired MockMvc mvc;
    @MockitoBean NaverLoginService naverLogin;
    @MockitoBean AuthService authService;

    @Test
    void startNeedsNoSignInSendsTheBrowserToNaverAndBindsTheStateToIt() throws Exception {
        when(naverLogin.start("login", "challenge")).thenReturn(
            new NaverLoginService.Started(STATE, URI.create("https://nid.naver.com/oauth2.0/authorize?state=" + STATE)));

        MvcResult result = mvc.perform(get("/api/auth/naver/start").param("purpose", "login").param("challenge", "challenge"))
            .andExpect(status().isFound()).andReturn();

        assertEquals("https://nid.naver.com/oauth2.0/authorize?state=" + STATE, result.getResponse().getHeader("Location"));
        String cookie = result.getResponse().getHeader("Set-Cookie");
        assertTrue(cookie.startsWith("__Host-stog-naver-state=" + STATE + ";"));
        for (String attribute : new String[] {"Path=/", "Secure", "HttpOnly", "SameSite=Lax", "Max-Age=600"}) {
            assertTrue(cookie.contains(attribute), attribute);
        }
        assertTrue(!cookie.contains("Domain="), "a __Host- cookie carries no Domain");
        assertEquals("no-store", result.getResponse().getHeader("Cache-Control"));
        assertEquals("no-referrer", result.getResponse().getHeader("Referrer-Policy"));
    }

    @Test
    void startAnswersABadRequestAsJsonAndAnUnavailableLoginAsAnAppFailure() throws Exception {
        when(naverLogin.start(any(), any())).thenThrow(AuthException.invalid());
        mvc.perform(get("/api/auth/naver/start")).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));

        doThrow(AuthException.unavailable()).when(naverLogin).start(any(), any());
        assertEquals("stog://auth/naver?error=failed", location(mvc.perform(
            get("/api/auth/naver/start").param("purpose", "login").param("challenge", "challenge")).andReturn()));
    }

    @Test
    void oneClientCannotKeepStartingLoginsWhileOthersStillCan() throws Exception {
        when(naverLogin.start(any(), any())).thenReturn(
            new NaverLoginService.Started(STATE, URI.create("https://nid.naver.com/oauth2.0/authorize?state=" + STATE)));
        // 21 starts hold more than 10 in one minute window even if the clock crosses a minute during the loop.
        int refused = 0;
        for (int attempt = 0; attempt < 21; attempt++) {
            String location = location(mvc.perform(get("/api/auth/naver/start").header("CF-Connecting-IP", "203.0.113.7")
                .param("purpose", "login").param("challenge", "challenge")).andReturn());
            if ("stog://auth/naver?error=failed".equals(location)) refused++;
        }
        assertTrue(refused >= 1);
        assertTrue(location(mvc.perform(get("/api/auth/naver/start").header("CF-Connecting-IP", "203.0.113.8")
            .param("purpose", "login").param("challenge", "challenge")).andReturn()).startsWith("https://nid.naver.com/"));
    }

    @Test
    void oneClientCannotFloodSignupsOrProviderExchangesWhileOthersStillCan() throws Exception {
        AuthService.Tokens tokens = new AuthService.Tokens("access", 900, "refresh", 2592000);
        when(authService.signup(any(), any(), any(), any(), any())).thenReturn(tokens);
        when(authService.exchangeNaver(any())).thenReturn(tokens);
        // Twice the cap plus one holds more than the cap in one minute window even if the clock crosses a minute.
        assertTrue(rateLimited("/api/auth/signup",
            "{\"username\":\"flood\",\"password\":\"pw\",\"display_name\":\"f\"}", "203.0.113.21", 61) >= 1);
        assertTrue(rateLimited("/api/auth/naver/exchange", "{\"naver_handoff\":\"" + HANDOFF + "\"}", "203.0.113.22", 121) >= 1);
        assertEquals(0, rateLimited("/api/auth/naver/exchange", "{\"naver_handoff\":\"" + HANDOFF + "\"}", "203.0.113.23", 1));
    }

    private int rateLimited(String path, String body, String client, int attempts) throws Exception {
        int refused = 0;
        for (int attempt = 0; attempt < attempts; attempt++) {
            int status = mvc.perform(post(path).header("CF-Connecting-IP", client)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse().getStatus();
            if (status == 429) refused++;
        }
        return refused;
    }

    @Test
    void callbackHandsTheAppOnlyAOneTimeCodeAndClearsTheBinding() throws Exception {
        when(naverLogin.complete(STATE, STATE, "naver-code")).thenReturn(HANDOFF);

        MvcResult result = mvc.perform(get("/api/auth/naver/callback").param("state", STATE).param("code", "naver-code")
                .cookie(new Cookie(NaverLoginController.STATE_COOKIE, STATE)))
            .andExpect(status().isFound()).andReturn();

        assertEquals("stog://auth/naver?code=" + HANDOFF, location(result));
        assertTrue(result.getResponse().getHeader("Set-Cookie").startsWith("__Host-stog-naver-state=;"));
        assertTrue(result.getResponse().getHeader("Set-Cookie").contains("Max-Age=0"));
        assertEquals("no-store", result.getResponse().getHeader("Cache-Control"));
    }

    @Test
    void callbackPassesAMissingBrowserStateOnAsMissing() throws Exception {
        when(naverLogin.complete(STATE, null, "naver-code")).thenThrow(AuthException.required());

        assertEquals("stog://auth/naver?error=failed", location(mvc.perform(
            get("/api/auth/naver/callback").param("state", STATE).param("code", "naver-code")).andReturn()));
        verify(naverLogin).complete(STATE, null, "naver-code");
    }

    @Test
    void callbackFailuresGoBackToTheAppAndTheTargetNeverComesFromTheRequest() throws Exception {
        when(naverLogin.complete(any(), any(), any())).thenThrow(AuthException.required());

        assertEquals("stog://auth/naver?error=cancelled", location(mvc.perform(get("/api/auth/naver/callback")
            .param("state", STATE).param("error", "access_denied").cookie(new Cookie(NaverLoginController.STATE_COOKIE, STATE))).andReturn()));
        assertEquals("stog://auth/naver?error=failed", location(mvc.perform(get("/api/auth/naver/callback")
            .param("state", STATE).param("code", "naver-code").param("redirect_uri", "https://attacker.example/")
            .param("next", "https://attacker.example/").param("error", "server_error")).andReturn()));
        assertEquals("stog://auth/naver?error=failed", location(mvc.perform(get("/api/auth/naver/callback")).andReturn()));

        doThrow(AuthException.unavailable()).when(naverLogin).complete(any(), any(), any());
        assertEquals("stog://auth/naver?error=failed", location(mvc.perform(get("/api/auth/naver/callback")
            .param("state", STATE).param("code", "naver-code")).andReturn()));
    }

    @Test
    void exchangeTakesTheHandoffAndNoLongerANaverAccessToken() throws Exception {
        when(authService.exchangeNaver(HANDOFF + "." + STATE)).thenReturn(new AuthService.Tokens("access", 900, "refresh", 2592000));

        mvc.perform(post("/api/auth/naver/exchange").contentType(MediaType.APPLICATION_JSON)
                .content("{\"naver_handoff\":\"" + HANDOFF + "." + STATE + "\"}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.access_token").value("access"));
        mvc.perform(post("/api/auth/naver/exchange").contentType(MediaType.APPLICATION_JSON)
                .content("{\"naver_access_token\":\"token-from-another-app\"}"))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"));

        verify(authService).exchangeNaver(HANDOFF + "." + STATE);
        verifyNoInteractions(naverLogin);
    }

    private static String location(MvcResult result) {
        assertEquals(302, result.getResponse().getStatus());
        return result.getResponse().getHeader("Location");
    }
}
