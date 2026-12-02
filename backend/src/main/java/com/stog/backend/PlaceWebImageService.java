package com.stog.backend;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * A web picture for a place that has none, found through Kakao (Daum) image search. Kakao's terms do not allow storing results, so the
 * search answer and the relayed photo live only in memory for 24 hours; nothing is written to the database.
 */
@Service
final class PlaceWebImageService {
    private static final URI SEARCH = URI.create("https://dapi.kakao.com/v2/search/image");
    private static final Duration TTL = Duration.ofHours(24);
    private static final Duration FAILURE_TTL = Duration.ofMinutes(10);
    private static final Duration SEARCH_TIMEOUT = Duration.ofMillis(500);
    private static final Duration PHOTO_TIMEOUT = Duration.ofSeconds(4);
    private static final int MAX_LOOKUPS = 5000, MAX_PHOTOS = 300, MAX_THUMBNAILS = 3000;
    private static final int MAX_SOURCE_BYTES = 5 * 1024 * 1024, PHOTO_EDGE = 1024, MAX_PHOTO_BYTES = 320 * 1024;
    private static final int THUMBNAIL_EDGE = 256, MAX_THUMBNAIL_BYTES = 48 * 1024;
    /** Kakao's free image search quota is 30,000 a day; stopping short leaves room for detail screens and clock drift. */
    private static final int DAILY_SEARCH_LIMIT = 25_000;
    private static final ZoneId QUOTA_ZONE = ZoneId.of("Asia/Seoul");
    private static final String USER_AGENT = "STOG/1.0 (place photo)";

    record Hit(String source, String link) {}
    private record Candidate(String imageUrl, String thumbnailUrl, String source, String link) {}
    private record Lookup(Instant expires, List<Candidate> candidates) {}
    private record Photo(Instant expires, byte[] jpeg) {}

    private final String key;
    private final ObjectMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(500)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final Map<UUID, Lookup> lookups = lru(MAX_LOOKUPS);
    private final Map<UUID, Photo> photos = lru(MAX_PHOTOS);
    private final Map<UUID, Photo> thumbnails = lru(MAX_THUMBNAILS);
    private LocalDate quotaDay = LocalDate.now(QUOTA_ZONE);
    private int quotaUsed;

    PlaceWebImageService(@Value("${stog.place.web-image.kakao-key:}") String key) {
        this.key = key == null ? "" : key.trim();
    }

    /** The row picture for a list: the place's own image, else a lazily searched web thumbnail; no search happens until it is loaded. */
    String listImageUrl(UUID placeId, String ownImageUrl) {
        if (ownImageUrl != null || key.isEmpty()) return ownImageUrl;
        return "/api/places/" + placeId + "/web-thumb";
    }

    Hit find(UUID placeId, String name, String region) {
        List<Candidate> candidates = candidates(placeId, name, region);
        return candidates.isEmpty() ? null : new Hit(candidates.get(0).source(), candidates.get(0).link());
    }

    /**
     * The first result's photo as a bounded JPEG, falling back to Kakao's thumbnail of the same picture so the shown source stays right.
     * When neither loads, that result is dropped so the next detail request offers the following one.
     */
    byte[] photo(UUID placeId, String name, String region) {
        Photo cached = photos.get(placeId);
        if (cached != null && cached.expires().isAfter(Instant.now())) return cached.jpeg();
        List<Candidate> candidates = candidates(placeId, name, region);
        if (candidates.isEmpty()) throw notFound();
        Candidate first = candidates.get(0);
        byte[] jpeg = download(first.imageUrl(), PHOTO_EDGE, MAX_PHOTO_BYTES);
        if (jpeg == null) jpeg = download(first.thumbnailUrl(), PHOTO_EDGE, MAX_PHOTO_BYTES);
        if (jpeg == null) {
            Lookup lookup = lookups.get(placeId);
            if (lookup != null) lookups.put(placeId, new Lookup(lookup.expires(), lookup.candidates().stream().filter(c -> c != first).toList()));
            throw notFound();
        }
        photos.put(placeId, new Photo(Instant.now().plus(TTL), jpeg));
        return jpeg;
    }

    /** For list rows: only Kakao's own small thumbnail of the first result, never the original, so a screen of rows stays light. */
    byte[] thumbnail(UUID placeId, String name, String region) {
        Photo cached = thumbnails.get(placeId);
        if (cached != null && cached.expires().isAfter(Instant.now())) return cached.jpeg();
        List<Candidate> candidates = candidates(placeId, name, region);
        byte[] jpeg = candidates.isEmpty() ? null : download(candidates.get(0).thumbnailUrl(), THUMBNAIL_EDGE, MAX_THUMBNAIL_BYTES);
        if (jpeg == null) throw notFound();
        thumbnails.put(placeId, new Photo(Instant.now().plus(TTL), jpeg));
        return jpeg;
    }

    private List<Candidate> candidates(UUID placeId, String name, String region) {
        if (key.isEmpty() || name == null || name.isBlank()) return List.of();
        Lookup cached = lookups.get(placeId);
        if (cached != null && cached.expires().isAfter(Instant.now())) return cached.candidates();
        if (!takeQuota()) return List.of();
        Lookup fresh;
        try {
            fresh = new Lookup(Instant.now().plus(TTL), search(query(name, region)));
        } catch (IOException | RuntimeException failure) {
            fresh = new Lookup(Instant.now().plus(FAILURE_TTL), List.of());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return List.of();
        }
        lookups.put(placeId, fresh);
        return fresh.candidates();
    }

    private synchronized boolean takeQuota() {
        LocalDate today = LocalDate.now(QUOTA_ZONE);
        if (!today.equals(quotaDay)) { quotaDay = today; quotaUsed = 0; }
        if (quotaUsed >= DAILY_SEARCH_LIMIT) return false;
        quotaUsed++;
        return true;
    }

    /** "금천 통큰대포삼겹": the district narrows chains and same-named shops far better than the name alone. */
    static String query(String name, String region) {
        String[] parts = region == null ? new String[0] : region.trim().split("\\s+");
        String area = parts.length > 1 ? parts[1] : parts.length == 1 ? parts[0] : "";
        String shortened = area.replaceAll("(특별자치시|특별자치도|특별시|광역시|시|군|구|도)$", "");
        if (shortened.codePointCount(0, shortened.length()) >= 2) area = shortened;
        return (area.isEmpty() ? "" : area + " ") + name.trim();
    }

    private List<Candidate> search(String query) throws IOException, InterruptedException {
        URI uri = URI.create(SEARCH + "?sort=accuracy&size=15&query=" + URLEncoder.encode(query, StandardCharsets.UTF_8));
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri).timeout(SEARCH_TIMEOUT).header("Authorization", "KakaoAK " + key).GET().build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) throw new IOException("Kakao image search returned " + response.statusCode());
        List<Candidate> usable = new ArrayList<>();
        for (JsonNode document : json.readTree(response.body()).path("documents")) {
            int width = document.path("width").asInt(), height = document.path("height").asInt();
            String source = document.path("display_sitename").asString("");
            if (!usable(width, height, source)) continue;
            String link = document.path("doc_url").asString("");
            usable.add(new Candidate(document.path("image_url").asString(""), document.path("thumbnail_url").asString(""), source.isBlank() ? null : source,
                link.startsWith("http://") || link.startsWith("https://") ? link : null));
            if (usable.size() == 3) break;
        }
        return List.copyOf(usable);
    }

    /** Drops thumbnails, long screenshots and menu boards, shopping listings, and the 500x300 map/place cards blogs embed. */
    private static boolean usable(int width, int height, String source) {
        if (Math.min(width, height) < 300 || width == 500 && height == 300) return false;
        double ratio = (double) width / height;
        return ratio >= 0.6 && ratio <= 2.0 && !source.contains("쇼핑");
    }

    /** Only public web hosts: the address is resolved first and private, loopback and link-local targets are refused. */
    private byte[] download(String url, int edge, int maxBytes) {
        try {
            URI uri = URI.create(url);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("https") && !scheme.equals("http") || uri.getHost() == null || uri.getUserInfo() != null) return null;
            for (InetAddress address : InetAddress.getAllByName(uri.getHost())) if (!publicAddress(address)) return null;
            HttpResponse<InputStream> response = http.send(HttpRequest.newBuilder(uri).timeout(PHOTO_TIMEOUT).header("User-Agent", USER_AGENT).GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
            byte[] bytes;
            try (InputStream body = response.body()) { bytes = body.readNBytes(MAX_SOURCE_BYTES + 1); }
            String type = response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
            if (response.statusCode() != 200 || bytes.length > MAX_SOURCE_BYTES || !type.startsWith("image/")) return null;
            byte[] jpeg = JpegImages.scaled(bytes, edge, maxBytes);
            return jpeg == null && webp(bytes) && bytes.length <= maxBytes ? bytes : jpeg;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception failure) {
            return null;
        }
    }

    /** Java cannot read WebP, which many food sites serve; the phone can, so a small enough WebP is relayed unchanged. */
    static boolean webp(byte[] bytes) {
        return bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
            && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
    }

    private static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isSiteLocalAddress()
            || address.isMulticastAddress()) return false;
        byte[] raw = address.getAddress();
        if (address instanceof Inet6Address) return (raw[0] & 0xfe) != 0xfc;
        int first = raw[0] & 0xff, second = raw[1] & 0xff;
        return first != 0 && !(first == 100 && second >= 64 && second < 128) && !(first == 198 && (second == 18 || second == 19));
    }

    private static PlaceCatalogException notFound() {
        return new PlaceCatalogException(404, "PLACE_PHOTO_NOT_FOUND", "The place has no photo");
    }

    private static <V> Map<UUID, V> lru(int capacity) {
        return Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<UUID, V> eldest) { return size() > capacity; }
        });
    }
}
