package com.stog.backend;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * PUSH-001: sends each committed in-app notification to the recipient's phones through FCM HTTP v1 as a data message, so the app
 * builds the text from its own resources. Disabled when no service-account file is configured; a configured file that cannot be
 * read stops startup. Delivery runs after commit on one background thread and never affects the action that caused it.
 */
@Service
final class PushService {
    private static final Logger logger = LoggerFactory.getLogger(PushService.class);
    private static final String SCOPE = "https://www.googleapis.com/auth/firebase.messaging";

    private final JdbcTemplate jdbc;
    private final String clientEmail;
    private final PrivateKey signingKey;
    private final URI tokenUri;
    private final URI endpoint;
    private String accessToken;
    private Instant accessExpiry = Instant.EPOCH;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json = JsonMapper.builder().build();
    private final ExecutorService sender = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "stog-push");
        thread.setDaemon(true);
        return thread;
    });

    PushService(JdbcTemplate jdbc, @Value("${stog.push.credentials-file:}") String credentialsFile) throws IOException {
        this.jdbc = jdbc;
        if (credentialsFile.isBlank()) {
            clientEmail = null;
            signingKey = null;
            tokenUri = null;
            endpoint = null;
            logger.info("Push delivery disabled: no FCM service-account file configured");
            return;
        }
        JsonNode account;
        try (InputStream input = Files.newInputStream(Path.of(credentialsFile.strip()))) { account = json.readTree(input); }
        String projectId = account.path("project_id").asString("");
        String token = account.path("token_uri").asString("");
        clientEmail = account.path("client_email").asString("");
        if (!"service_account".equals(account.path("type").asString("")) || !projectId.matches("[a-z0-9-]{1,64}")
                || !token.equals("https://oauth2.googleapis.com/token") || clientEmail.isEmpty()) {
            throw new IllegalStateException("FCM service-account file is not a valid Google service account");
        }
        String pem = account.path("private_key").asString("").replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
        try {
            signingKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)));
        } catch (java.security.GeneralSecurityException | IllegalArgumentException invalid) {
            throw new IllegalStateException("FCM service-account private key is unreadable");
        }
        tokenUri = URI.create(token);
        endpoint = URI.create("https://fcm.googleapis.com/v1/projects/" + projectId + "/messages:send");
    }

    /** Binds an FCM token to the session behind this access token; one token per session, and a token moves with its device. */
    void register(UUID user, String accessToken, String token) {
        byte[] session = AuthService.hash(accessToken);
        jdbc.update("INSERT INTO push_token(token,user_id,session_id) SELECT ?,user_id,id FROM auth_session WHERE access_token_hash=? AND user_id=? AND revoked_at IS NULL "
            + "ON CONFLICT (token) DO UPDATE SET user_id=EXCLUDED.user_id,session_id=EXCLUDED.session_id,updated_at=clock_timestamp()", token, session, user);
        jdbc.update("DELETE FROM push_token WHERE token<>? AND session_id=(SELECT id FROM auth_session WHERE access_token_hash=?)", token, session);
    }

    /** Pushes these notifications once the surrounding transaction commits (at once outside a transaction). */
    void notifications(List<UUID> notificationIds) {
        if (signingKey == null || notificationIds.isEmpty()) return;
        List<UUID> ids = List.copyOf(notificationIds);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { sender.execute(() -> deliver(ids)); }
            });
        } else {
            sender.execute(() -> deliver(ids));
        }
    }

    /** One update notice to every phone with a live sign-in; the app ignores it when it already runs this version. */
    void appUpdate(String versionName) {
        if (signingKey == null) return;
        sender.execute(() -> {
            try {
                List<String> tokens = jdbc.queryForList("SELECT DISTINCT p.token FROM push_token p JOIN auth_session s ON s.id=p.session_id "
                    + "WHERE s.revoked_at IS NULL AND s.absolute_expires_at>clock_timestamp()", String.class);
                if (tokens.isEmpty()) return;
                String bearer = accessToken();
                Map<String, String> data = Map.of("type", "APP_UPDATE", "version_name", versionName);
                for (String token : tokens) {
                    try {
                        send(bearer, token, data);
                    } catch (IOException failure) {
                        logger.warn("Update push failed: {}", failure.getClass().getSimpleName());
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (Exception failure) {
                logger.warn("Update push failed: {}", failure.getClass().getSimpleName());
            }
        });
    }

    private void deliver(List<UUID> ids) {
        for (UUID id : ids) {
            try {
                deliver(id);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception failure) {
                logger.warn("Push delivery failed: {}", failure.getClass().getSimpleName());
            }
        }
    }

    private void deliver(UUID notificationId) throws IOException, InterruptedException {
        List<Map<String, String>> rows = jdbc.query("SELECT n.recipient_user_id,n.type,u.display_name,n.post_id,n.trip_id,CASE WHEN t.deleted_at IS NULL THEN t.name END,"
                + "n.comment_preview,n.import_job_id,j.status,(SELECT count(*) FROM place_import_candidate c WHERE c.job_id=n.import_job_id),"
                + "(SELECT c.raw_name FROM place_import_candidate c WHERE c.job_id=n.import_job_id ORDER BY c.ordinal LIMIT 1) "
                + "FROM notification n JOIN stog_user u ON u.id=n.actor_user_id LEFT JOIN trip t ON t.id=n.trip_id "
                + "LEFT JOIN place_import_job j ON j.id=n.import_job_id WHERE n.id=?",
            (rs, row) -> {
                Map<String, String> data = new LinkedHashMap<>();
                data.put("recipient", rs.getString(1));
                data.put("notification_id", notificationId.toString());
                data.put("type", rs.getString(2));
                put(data, "actor_name", rs.getString(3));
                put(data, "post_id", rs.getString(4));
                put(data, "trip_id", rs.getString(5));
                put(data, "trip_name", rs.getString(6));
                put(data, "comment_preview", rs.getString(7));
                put(data, "import_job_id", rs.getString(8));
                put(data, "import_status", rs.getString(9));
                if (rs.getString(8) != null) data.put("import_count", Long.toString(rs.getLong(10)));
                put(data, "import_first_name", rs.getString(11));
                return data;
            }, notificationId);
        if (rows.isEmpty()) return;
        Map<String, String> data = rows.get(0);
        UUID recipient = UUID.fromString(data.remove("recipient"));
        List<String> tokens = jdbc.queryForList("SELECT p.token FROM push_token p JOIN auth_session s ON s.id=p.session_id WHERE p.user_id=? "
            + "AND s.revoked_at IS NULL AND s.absolute_expires_at>clock_timestamp()", String.class, recipient);
        if (tokens.isEmpty()) return;
        String bearer = accessToken();
        for (String token : tokens) send(bearer, token, data);
    }

    /** OAuth access token from a self-signed service-account JWT (RFC 7523); reused until a minute before it expires. Sender thread only. */
    private String accessToken() throws IOException, InterruptedException {
        Instant now = Instant.now();
        if (accessToken != null && now.isBefore(accessExpiry.minusSeconds(60))) return accessToken;
        Base64.Encoder url = Base64.getUrlEncoder().withoutPadding();
        String header = url.encodeToString("{\"alg\":\"RS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
        ObjectNode claims = json.createObjectNode().put("iss", clientEmail).put("scope", SCOPE).put("aud", tokenUri.toString())
            .put("iat", now.getEpochSecond()).put("exp", now.getEpochSecond() + 3600);
        String unsigned = header + "." + url.encodeToString(json.writeValueAsBytes(claims));
        String assertion;
        try {
            Signature signer = Signature.getInstance("SHA256withRSA");
            signer.initSign(signingKey);
            signer.update(unsigned.getBytes(StandardCharsets.US_ASCII));
            assertion = unsigned + "." + url.encodeToString(signer.sign());
        } catch (java.security.GeneralSecurityException failure) {
            throw new IOException("JWT signing failed");
        }
        HttpRequest request = HttpRequest.newBuilder(tokenUri).timeout(Duration.ofSeconds(15)).header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=" + assertion)).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) throw new IOException("OAuth token request failed with status " + response.statusCode());
        JsonNode body = json.readTree(response.body());
        accessToken = body.path("access_token").asString("");
        accessExpiry = now.plusSeconds(body.path("expires_in").asLong(0));
        if (accessToken.isEmpty()) throw new IOException("OAuth token response had no access token");
        return accessToken;
    }

    private void send(String bearer, String token, Map<String, String> data) throws IOException, InterruptedException {
        ObjectNode body = json.createObjectNode();
        ObjectNode message = body.putObject("message").put("token", token);
        message.putObject("android").put("priority", "high").put("ttl", "86400s");
        ObjectNode values = message.putObject("data");
        data.forEach(values::put);
        HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(15)).header("Authorization", "Bearer " + bearer)
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8)).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() == 200) return;
        // FCM answers 404 UNREGISTERED for an uninstalled app or a rotated token; such a token never works again.
        if (response.statusCode() == 404 || response.body().contains("\"UNREGISTERED\"")) {
            jdbc.update("DELETE FROM push_token WHERE token=?", token);
            return;
        }
        logger.warn("FCM rejected a push with status {}", response.statusCode());
    }

    private static void put(Map<String, String> data, String key, String value) { if (value != null) data.put(key, value); }
}
