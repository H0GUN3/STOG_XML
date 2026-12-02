package com.stog.backend;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Verifies a Naver access token by reading the profile it grants. Naver exposes no token-to-client lookup, so unlike Kakao and
 * Google this cannot prove the token was issued to STOG; the one-time exchange table still blocks replaying the same token.
 */
@Component
final class NaverTokenVerifier {
    static final URI PROFILE_URI = URI.create("https://openapi.naver.com/v1/nid/me");
    /** Naver access tokens live one hour; the replay record must outlast the token. */
    private static final long TOKEN_LIFETIME_SECONDS = Duration.ofHours(1).toSeconds();

    private final ObjectMapper json;
    private final HttpClient client;
    private final boolean enabled;

    NaverTokenVerifier(ObjectMapper json, @Value("${stog.auth.naver.enabled:false}") boolean enabled) {
        this.json = json;
        this.enabled = enabled;
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    ProviderIdentity verify(String accessToken) {
        if (!enabled) throw AuthException.unavailable();
        HttpResponse<String> response;
        try {
            HttpRequest request = HttpRequest.newBuilder(PROFILE_URI).timeout(Duration.ofSeconds(8))
                .header("Authorization", "Bearer " + accessToken).GET().build();
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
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
        if (body == null || !body.isObject() || !"00".equals(text(body, "resultcode"))) throw AuthException.required();
        JsonNode profile = body.get("response");
        String subject = profile == null || !profile.isObject() ? null : text(profile, "id");
        if (subject == null || !subject.matches("[A-Za-z0-9_-]{1,64}")) throw AuthException.required();
        String name = text(profile, "name");
        String nickname = text(profile, "nickname");
        return new ProviderIdentity(subject, TOKEN_LIFETIME_SECONDS, nickname != null ? nickname : name, name);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || !value.isString() ? null : value.asString();
    }
}
