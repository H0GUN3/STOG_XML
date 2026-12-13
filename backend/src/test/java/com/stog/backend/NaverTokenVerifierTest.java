package com.stog.backend;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NaverTokenVerifierTest {
    private static final String CLIENT_ID = "fixture-client";
    private static final String CLIENT_SECRET = "fixture-secret";
    private static final String CALLBACK = "https://api.example.test/api/auth/naver/callback";

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private HttpServer naver;
    private volatile String tokenResponse = "{\"access_token\":\"fixture-token\",\"token_type\":\"bearer\",\"expires_in\":\"3600\"}";
    private volatile String profileResponse =
        "{\"resultcode\":\"00\",\"message\":\"success\",\"response\":{\"id\":\"naver-subject_1\",\"nickname\":\"여행자\",\"name\":\"김여행\"}}";

    @BeforeEach
    void startNaver() throws IOException {
        naver = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        naver.createContext("/token", exchange -> {
            requests.add(exchange.getRequestMethod() + " token query=" + exchange.getRequestURI().getRawQuery()
                + " body=" + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, tokenResponse);
        });
        naver.createContext("/profile", exchange -> {
            requests.add(exchange.getRequestMethod() + " profile authorization="
                + exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, profileResponse);
        });
        naver.start();
    }

    @AfterEach
    void stopNaver() {
        naver.stop(0);
    }

    @Test
    void codeIsTradedWithTheSecretInTheBodyAndTheProfileIsRead() {
        ProviderIdentity identity = verifier(true, CLIENT_SECRET).verifyCode("fixture code/1", "fixture-state");

        assertEquals("naver-subject_1", identity.subject());
        assertEquals("여행자", identity.nickname());
        assertEquals("김여행", identity.realName());
        assertEquals(2, requests.size());
        assertEquals("POST token query=null body=grant_type=authorization_code&client_id=fixture-client"
            + "&client_secret=fixture-secret&redirect_uri=https%3A%2F%2Fapi.example.test%2Fapi%2Fauth%2Fnaver%2Fcallback"
            + "&code=fixture+code%2F1&state=fixture-state", requests.get(0));
        assertEquals("GET profile authorization=Bearer fixture-token", requests.get(1));
    }

    @Test
    void codeNaverRefusesIsAuthenticationRequiredAndNoProfileIsRead() {
        tokenResponse = "{\"error\":\"invalid_request\",\"error_description\":\"no valid data in session\"}";

        AuthException failure = assertThrows(AuthException.class,
            () -> verifier(true, CLIENT_SECRET).verifyCode("used-code", "fixture-state"));

        assertEquals(401, failure.status());
        assertEquals(1, requests.size());
    }

    @Test
    void profileWithoutUsableSubjectIsAuthenticationRequired() {
        profileResponse = "{\"resultcode\":\"00\",\"response\":{\"id\":\"has space\"}}";

        AuthException failure = assertThrows(AuthException.class,
            () -> verifier(true, CLIENT_SECRET).verifyCode("fixture-code", "fixture-state"));

        assertEquals(401, failure.status());
    }

    @Test
    void missingSecretOrDisabledFlagSendsNothing() {
        for (NaverTokenVerifier closed : List.of(verifier(true, " "), verifier(false, CLIENT_SECRET))) {
            assertEquals(503, assertThrows(AuthException.class, () -> closed.authorizeUri("fixture-state")).status());
            assertEquals(503, assertThrows(AuthException.class, () -> closed.verifyCode("fixture-code", "fixture-state")).status());
        }
        assertTrue(requests.isEmpty());
    }

    @Test
    void authorizePageCarriesTheClientIdCallbackAndStateButNeverTheSecret() {
        URI page = verifier(true, CLIENT_SECRET).authorizeUri("fixture-state");

        assertEquals("nid.naver.com", page.getHost());
        assertEquals("/oauth2.0/authorize", page.getPath());
        assertEquals("response_type=code&client_id=fixture-client"
            + "&redirect_uri=https%3A%2F%2Fapi.example.test%2Fapi%2Fauth%2Fnaver%2Fcallback&state=fixture-state", page.getRawQuery());
        assertFalse(page.toString().contains(CLIENT_SECRET));
        assertNull(page.getFragment());
    }

    private NaverTokenVerifier verifier(boolean enabled, String secret) {
        String base = "http://127.0.0.1:" + naver.getAddress().getPort();
        return new NaverTokenVerifier(new ObjectMapper(), enabled, CLIENT_ID, secret, CALLBACK,
            URI.create(base + "/token"), URI.create(base + "/profile"));
    }

    private static void respond(HttpExchange exchange, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
