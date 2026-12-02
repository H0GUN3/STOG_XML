package com.stog.backend;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Verifies a Google ID token with Google's tokeninfo endpoint: it must be issued by Google for STOG's web client and unexpired. */
@Component
final class GoogleTokenVerifier {
    static final URI TOKEN_INFO_URI = URI.create("https://oauth2.googleapis.com/tokeninfo");
    private static final Set<String> ISSUERS = Set.of("accounts.google.com", "https://accounts.google.com");

    private final ObjectMapper json;
    private final HttpClient client;
    private final boolean enabled;
    private final String clientId;

    GoogleTokenVerifier(ObjectMapper json,
            @Value("${stog.auth.google.enabled:false}") boolean enabled,
            @Value("${stog.auth.google.client-id:}") String clientId) {
        this.json = json;
        this.enabled = enabled;
        this.clientId = clientId == null ? "" : clientId.trim();
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    ProviderIdentity verify(String idToken) {
        if (!enabled || !clientId.endsWith(".apps.googleusercontent.com")) throw AuthException.unavailable();
        HttpResponse<String> response;
        try {
            HttpRequest request = HttpRequest.newBuilder(TOKEN_INFO_URI).timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("id_token=" + URLEncoder.encode(idToken, StandardCharsets.UTF_8)))
                .build();
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw AuthException.unavailable();
        } catch (IOException | IllegalArgumentException exception) {
            throw AuthException.unavailable();
        }
        if (response.statusCode() == 400) throw AuthException.required();
        if (response.statusCode() != 200) throw AuthException.unavailable();
        JsonNode info;
        try {
            info = json.readTree(response.body());
        } catch (RuntimeException exception) {
            throw AuthException.unavailable();
        }
        if (info == null || !info.isObject()) throw AuthException.unavailable();
        if (!clientId.equals(text(info, "aud")) || !ISSUERS.contains(text(info, "iss"))) throw AuthException.required();
        String subject = text(info, "sub");
        if (subject == null || !subject.matches("[0-9]{1,64}")) throw AuthException.required();
        long expiresIn;
        try {
            expiresIn = Long.parseLong(text(info, "exp")) - Instant.now().getEpochSecond();
        } catch (NumberFormatException | NullPointerException exception) {
            throw AuthException.required();
        }
        if (expiresIn <= 0) throw AuthException.required();
        String name = text(info, "name");
        return new ProviderIdentity(subject, expiresIn, name, name);
    }

    private static String text(JsonNode info, String field) {
        JsonNode value = info.get(field);
        return value == null || !value.isString() ? null : value.asString();
    }
}
