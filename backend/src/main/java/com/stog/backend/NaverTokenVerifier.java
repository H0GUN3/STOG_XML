package com.stog.backend;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Talks to Naver for the server-side login (C1-03). The server trades the authorization code for an access token with the
 * client secret, so the token is known to be issued to STOG, and then reads the profile that token grants. Naver exposes no
 * token-to-client lookup, which is why a token handed in by a client is never accepted.
 */
@Component
final class NaverTokenVerifier {
    static final URI AUTHORIZE_URI = URI.create("https://nid.naver.com/oauth2.0/authorize");
    static final URI TOKEN_URI = URI.create("https://nid.naver.com/oauth2.0/token");
    static final URI PROFILE_URI = URI.create("https://openapi.naver.com/v1/nid/me");
    /** Naver access tokens live one hour. */
    private static final long TOKEN_LIFETIME_SECONDS = Duration.ofHours(1).toSeconds();

    private final ObjectMapper json;
    private final HttpClient client;
    private final boolean enabled;
    private final String clientId;
    private final String clientSecret;
    private final String callbackUri;
    private final URI tokenUri;
    private final URI profileUri;

    @Autowired
    NaverTokenVerifier(ObjectMapper json, @Value("${stog.auth.naver.enabled:false}") boolean enabled,
            @Value("${stog.auth.naver.client-id:}") String clientId,
            @Value("${stog.auth.naver.client-secret:}") String clientSecret,
            @Value("${stog.auth.naver.callback-uri:}") String callbackUri) {
        this(json, enabled, clientId, clientSecret, callbackUri, TOKEN_URI, PROFILE_URI);
    }

    /** Tests point the two server-to-server calls at a local fixture; production always uses the official endpoints. */
    NaverTokenVerifier(ObjectMapper json, boolean enabled, String clientId, String clientSecret, String callbackUri,
            URI tokenUri, URI profileUri) {
        this.json = json;
        this.clientId = clientId.strip();
        this.clientSecret = clientSecret.strip();
        this.callbackUri = callbackUri.strip();
        // Fail closed: a missing ID, secret or callback turns Naver login off instead of sending a broken request.
        this.enabled = enabled && !this.clientId.isEmpty() && !this.clientSecret.isEmpty() && !this.callbackUri.isEmpty();
        this.tokenUri = tokenUri;
        this.profileUri = profileUri;
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** The Naver login page for one round trip. Naver sends the browser back to the callback with this state. */
    URI authorizeUri(String state) {
        if (!enabled) throw AuthException.unavailable();
        return URI.create(AUTHORIZE_URI + "?response_type=code&client_id=" + encode(clientId)
            + "&redirect_uri=" + encode(callbackUri) + "&state=" + encode(state));
    }

    /** Trades the code Naver gave the callback for the identity of the person who signed in. */
    ProviderIdentity verifyCode(String code, String state) {
        if (!enabled) throw AuthException.unavailable();
        return profile(accessToken(code, state));
    }

    private String accessToken(String code, String state) {
        // The secret travels in the request body, not the URL, so it stays out of access logs along the way.
        String form = "grant_type=authorization_code&client_id=" + encode(clientId) + "&client_secret=" + encode(clientSecret)
            + "&redirect_uri=" + encode(callbackUri) + "&code=" + encode(code) + "&state=" + encode(state);
        JsonNode body = send(HttpRequest.newBuilder(tokenUri).timeout(Duration.ofSeconds(8))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form)));
        // Naver answers 200 with an error field for a wrong, expired or already used code.
        String token = text(body, "access_token");
        if (token == null || token.isBlank()) throw AuthException.required();
        return token;
    }

    private ProviderIdentity profile(String accessToken) {
        JsonNode body = send(HttpRequest.newBuilder(profileUri).timeout(Duration.ofSeconds(8))
            .header("Authorization", "Bearer " + accessToken).GET());
        if (!"00".equals(text(body, "resultcode"))) throw AuthException.required();
        JsonNode profile = body.get("response");
        String subject = profile == null || !profile.isObject() ? null : text(profile, "id");
        if (subject == null || !subject.matches("[A-Za-z0-9_-]{1,64}")) throw AuthException.required();
        String name = text(profile, "name");
        String nickname = text(profile, "nickname");
        return new ProviderIdentity(subject, TOKEN_LIFETIME_SECONDS, nickname != null ? nickname : name, name);
    }

    private JsonNode send(HttpRequest.Builder request) {
        HttpResponse<String> response;
        try {
            response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw AuthException.unavailable();
        } catch (IOException | IllegalArgumentException exception) {
            throw AuthException.unavailable();
        }
        if (response.statusCode() == 401 || response.statusCode() == 403) throw AuthException.required();
        if (response.statusCode() != 200) throw AuthException.unavailable();
        JsonNode body;
        try {
            body = json.readTree(response.body());
        } catch (RuntimeException exception) {
            throw AuthException.unavailable();
        }
        if (body == null || !body.isObject()) throw AuthException.required();
        return body;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || !value.isString() ? null : value.asString();
    }
}
