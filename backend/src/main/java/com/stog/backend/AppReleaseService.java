package com.stog.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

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
 * records the current release, so a restart never re-announces it. Disabled when no repository is configured. The recent
 * releases are kept so a phone that skipped versions sees every fix and improvement since the version it runs.
 */
@Service
final class AppReleaseService {
    record Release(String versionName, String notes, String apkUrl) { }

    private static final Logger logger = LoggerFactory.getLogger(AppReleaseService.class);
    private static final int MAX_NOTES = 1500;
    private static final int RECENT_RELEASES = 10;

    private final PushService push;
    private final URI feed;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json = JsonMapper.builder().build();
    private volatile Release latest;
    private volatile List<Release> recent = List.of();

    AppReleaseService(PushService push, @Value("${stog.app-release.repo:}") String repo) {
        this.push = push;
        String name = repo.strip();
        if (!name.isEmpty() && !name.matches("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")) throw new IllegalStateException("stog.app-release.repo must be owner/name");
        feed = name.isEmpty() ? null : URI.create("https://api.github.com/repos/" + name + "/releases?per_page=" + RECENT_RELEASES);
    }

    Optional<Release> latest() { return Optional.ofNullable(latest); }

    /**
     * The latest release, its notes covering every release newer than {@code current}: fixes first, then improvements, newest
     * release first, written in the same "고친 문제" / "개선" bullet form the app already reads. Without a usable {@code current}
     * (phones from before this change) the latest release's own notes are kept.
     */
    Optional<Release> latestSince(String current) {
        Release newest = latest;
        if (newest == null || current == null || parse(current.replaceFirst("^v", "")) == null) return Optional.ofNullable(newest);
        String merged = notesSince(recent, current.replaceFirst("^v", ""));
        return Optional.of(merged.isEmpty() ? newest : new Release(newest.versionName(), merged, newest.apkUrl()));
    }

    /** Fix and improvement bullets of every release newer than {@code installed}, deduplicated; empty when none are found. */
    static String notesSince(List<Release> releases, String installed) {
        Set<String> fixes = new LinkedHashSet<>(), improvements = new LinkedHashSet<>();
        for (Release release : releases) if (newer(release.versionName(), installed)) collect(release.notes(), fixes, improvements);
        if (fixes.isEmpty() && improvements.isEmpty()) return "";
        StringBuilder notes = new StringBuilder();
        if (!fixes.isEmpty()) { notes.append("고친 문제\n"); fixes.forEach(line -> notes.append("- ").append(line).append('\n')); }
        if (!improvements.isEmpty()) { notes.append("개선\n"); improvements.forEach(line -> notes.append("- ").append(line).append('\n')); }
        String merged = notes.toString().strip();
        if (merged.length() > MAX_NOTES) {
            int cut = merged.lastIndexOf('\n', MAX_NOTES);
            merged = merged.substring(0, cut > 0 ? cut : MAX_NOTES).strip();
        }
        return merged;
    }

    private static void collect(String notes, Set<String> fixes, Set<String> improvements) {
        Set<String> section = null;
        for (String raw : notes.split("\n")) {
            String line = raw.strip();
            if (line.isEmpty()) continue;
            if (line.startsWith("- ")) { if (section != null) section.add(line.substring(2).strip()); continue; }
            section = line.contains("고친 문제") ? fixes : line.contains("개선") || line.contains("바뀐 점") ? improvements : null;
        }
    }

    @Scheduled(initialDelayString = "PT20S", fixedDelayString = "PT10M")
    void poll() {
        if (feed == null) return;
        List<Release> found;
        try {
            found = fetch();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        } catch (Exception failure) {
            logger.warn("App release check failed: {}", failure.getClass().getSimpleName());
            return;
        }
        if (found.isEmpty()) return;
        Release previous = latest;
        recent = found;
        latest = found.get(0);
        if (previous != null && newer(latest.versionName(), previous.versionName())) push.appUpdate(latest.versionName());
    }

    /** Published releases with an APK, newest version first; drafts and pre-releases are left out as /releases/latest did. */
    private List<Release> fetch() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(feed).timeout(Duration.ofSeconds(15)).header("Accept", "application/vnd.github+json")
            .header("User-Agent", "stog-backend").GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) throw new IllegalStateException("status " + response.statusCode());
        List<Release> releases = new ArrayList<>();
        for (JsonNode release : json.readTree(response.body())) {
            if (release.path("draft").asBoolean(false) || release.path("prerelease").asBoolean(false)) continue;
            Release parsed = release(release);
            if (parsed != null) releases.add(parsed);
        }
        releases.sort((a, b) -> newer(a.versionName(), b.versionName()) ? -1 : newer(b.versionName(), a.versionName()) ? 1 : 0);
        return releases;
    }

    private static Release release(JsonNode release) {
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
