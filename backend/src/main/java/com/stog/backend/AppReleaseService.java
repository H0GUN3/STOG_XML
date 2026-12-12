package com.stog.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * APP-UPDATE: polls the public GitHub release feed of the configured repository and serves the latest APK to the app. When a
 * newer version appears than the one seen before, every signed-in phone gets one update push. The first poll after startup only
 * records the current release, so a restart never re-announces it. Disabled when no repository is configured.
 */
@Service
final class AppReleaseService {
    record Release(String versionName, String notes, String apkUrl) { }

    private static final Logger logger = LoggerFactory.getLogger(AppReleaseService.class);
    private static final int MAX_NOTES = 1500;

    private final PushService push;
    private final URI feed;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json = JsonMapper.builder().build();
    private volatile Release latest;

    AppReleaseService(PushService push, @Value("${stog.app-release.repo:}") String repo) {
        this.push = push;
        String name = repo.strip();
        if (!name.isEmpty() && !name.matches("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")) throw new IllegalStateException("stog.app-release.repo must be owner/name");
        feed = name.isEmpty() ? null : URI.create("https://api.github.com/repos/" + name + "/releases/latest");
    }

    Optional<Release> latest() { return Optional.ofNullable(latest); }

    @Scheduled(initialDelayString = "PT20S", fixedDelayString = "PT10M")
    void poll() {
        if (feed == null) return;
        Release found;
        try {
            found = fetch();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception failure) {
            logger.warn("App release check failed: {}", failure.getClass().getSimpleName());
            return;
        }
        if (found == null) return;
        Release previous = latest;
        latest = found;
        if (previous != null && newer(found.versionName(), previous.versionName())) push.appUpdate(found.versionName());
    }

    private Release fetch() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(feed).timeout(Duration.ofSeconds(15)).header("Accept", "application/vnd.github+json")
            .header("User-Agent", "stog-backend").GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) throw new IllegalStateException("status " + response.statusCode());
        JsonNode release = json.readTree(response.body());
        String version = release.path("tag_name").asString("").replaceFirst("^v", "");
        if (parse(version) == null) return null;
        String apk = null;
        for (JsonNode asset : release.path("assets")) {
            String url = asset.path("browser_download_url").asString("");
            if ("STOG.apk".equals(asset.path("name").asString("")) && url.startsWith("https://github.com/")) apk = url;
        }
        if (apk == null) return null;
        String notes = release.path("body").asString("").replaceAll("(?m)^#+\\s*", "").replace("**", "").replace("\r", "").strip();
        if (notes.length() > MAX_NOTES) notes = notes.substring(0, MAX_NOTES).strip() + "…";
        return new Release(version, notes, apk);
    }

    static boolean newer(String candidate, String current) {
        int[] a = parse(candidate), b = parse(current);
        if (a == null || b == null) return false;
        for (int i = 0; i < 3; i++) if (a[i] != b[i]) return a[i] > b[i];
        return false;
    }

    private static int[] parse(String version) {
        if (!version.matches("\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}")) return null;
        String[] parts = version.split("\\.");
        return new int[] { Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]) };
    }
}
