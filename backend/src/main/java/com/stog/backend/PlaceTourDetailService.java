package com.stog.backend;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * PLACE-DETAIL-001: description, hours, closed days, fee and contact of a TourAPI place. Fetched from TourAPI (detailCommon2 +
 * detailIntro2) when the place's detail is opened and kept in place_tour_detail for {@link #FRESH}; any TourAPI failure only
 * means the detail shows without this text.
 */
@Component
class PlaceTourDetailService {
    private static final String ENDPOINT = "https://apis.data.go.kr/B551011/KorService2/";
    private static final Duration FRESH = Duration.ofDays(30);
    /** Each of the two operations allows 1,000 calls a day on the development account; keep a margin for manual checks. */
    private static final int DAILY_FETCHES = 900;
    private static final int MAX_BODY_CHARS = 200_000;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Pattern URL = Pattern.compile("https?://[^\\s\"'<>]+");
    private static final Pattern BREAK = Pattern.compile("(?i)<br\\s*/?>");
    private static final Pattern TAG = Pattern.compile("<[^>]*>");
    /** detailIntro2 field names per content type: hours, closed days, fee, contact. */
    private static final Map<String, List<String>> INTRO_FIELDS = Map.of(
        "12", List.of("usetime", "restdate", "", "infocenter"),
        "14", List.of("usetimeculture", "restdateculture", "usefee", "infocenterculture"),
        "15", List.of("playtime", "", "usetimefestival", "sponsor1tel"),
        "28", List.of("usetimeleports", "restdateleports", "usefeeleports", "infocenterleports"),
        "32", List.of("", "", "", "infocenterlodging"),
        "38", List.of("opentime", "restdateshopping", "", "infocentershopping"),
        "39", List.of("opentimefood", "restdatefood", "", "infocenterfood"));

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Info(String overview, String hours, String closed, String fee, String contact, String homepage, String period) {
        boolean empty() { return overview == null && hours == null && closed == null && fee == null && contact == null && homepage == null && period == null; }
    }
    private record Source(String contentId, String contentType) {}
    private record Stored(Info info, Instant fetchedAt) {}

    private final JdbcTemplate jdbc;
    private final String serviceKey;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json = JsonMapper.builder().build();
    private LocalDate budgetDay;
    private int fetchesToday;

    PlaceTourDetailService(JdbcTemplate jdbc, @Value("${stog.place.tour-detail.service-key:}") String serviceKey) {
        this.jdbc = jdbc;
        String key = serviceKey.strip();
        this.serviceKey = key.contains("%") ? URLDecoder.decode(key, StandardCharsets.UTF_8) : key;
    }

    Info find(UUID placeId) {
        List<Source> sources = jdbc.query("SELECT source_key, source_category_code FROM place WHERE id=? AND source_type=?",
            (row, index) -> new Source(row.getString(1), row.getString(2)), placeId, TourApiPlaceImporter.SOURCE_TYPE);
        if (sources.isEmpty() || !INTRO_FIELDS.containsKey(sources.get(0).contentType())) return null;
        Stored stored = stored(placeId);
        if (stored != null && stored.fetchedAt().isAfter(Instant.now().minus(FRESH))) return stored.info();
        Info fetched = serviceKey.isEmpty() || !reserveFetch() ? null : fetch(sources.get(0));
        if (fetched == null) return stored == null ? null : stored.info();
        save(placeId, fetched);
        return fetched.empty() ? null : fetched;
    }

    private Stored stored(UUID placeId) {
        List<Stored> rows = jdbc.query("SELECT overview,hours,closed,fee,contact,homepage,period,fetched_at FROM place_tour_detail WHERE place_id=?",
            (row, index) -> {
                Info info = new Info(row.getString(1), row.getString(2), row.getString(3), row.getString(4), row.getString(5), row.getString(6), row.getString(7));
                return new Stored(info.empty() ? null : info, row.getTimestamp(8).toInstant());
            }, placeId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void save(UUID placeId, Info info) {
        jdbc.update("INSERT INTO place_tour_detail(place_id,overview,hours,closed,fee,contact,homepage,period,fetched_at) VALUES (?,?,?,?,?,?,?,?,?) "
            + "ON CONFLICT (place_id) DO UPDATE SET overview=EXCLUDED.overview,hours=EXCLUDED.hours,closed=EXCLUDED.closed,fee=EXCLUDED.fee,"
            + "contact=EXCLUDED.contact,homepage=EXCLUDED.homepage,period=EXCLUDED.period,fetched_at=EXCLUDED.fetched_at",
            placeId, info.overview(), info.hours(), info.closed(), info.fee(), info.contact(), info.homepage(), info.period(), Timestamp.from(Instant.now()));
    }

    private synchronized boolean reserveFetch() {
        LocalDate today = LocalDate.now(SEOUL);
        if (!today.equals(budgetDay)) { budgetDay = today; fetchesToday = 0; }
        if (fetchesToday >= DAILY_FETCHES) return false;
        fetchesToday++;
        return true;
    }

    private Info fetch(Source source) {
        CompletableFuture<JsonNode> common = item("detailCommon2", "contentId=" + source.contentId());
        CompletableFuture<JsonNode> intro = item("detailIntro2", "contentId=" + source.contentId() + "&contentTypeId=" + source.contentType());
        JsonNode commonItem = common.join(), introItem = intro.join();
        if (commonItem == null || introItem == null) return null;
        return info(source.contentType(), commonItem, introItem);
    }

    static Info info(String contentType, JsonNode common, JsonNode intro) {
        List<String> fields = INTRO_FIELDS.get(contentType);
        String hours = "32".equals(contentType) ? lodgingHours(intro) : text(intro, fields.get(0), 500);
        String contact = text(intro, fields.get(3), 300);
        if (contact == null) contact = text(common, "tel", 300);
        return new Info(text(common, "overview", 6000), hours, text(intro, fields.get(1), 500), text(intro, fields.get(2), 1000),
            contact, homepage(common.path("homepage").asString("")), "15".equals(contentType) ? period(intro) : null);
    }

    private CompletableFuture<JsonNode> item(String operation, String query) {
        String url = ENDPOINT + operation + "?serviceKey=" + URLEncoder.encode(serviceKey, StandardCharsets.UTF_8)
            + "&MobileOS=AND&MobileApp=STOG&_type=json&" + query;
        return http.sendAsync(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            .thenApply(response -> {
                if (response.statusCode() != 200 || response.body().length() > MAX_BODY_CHARS) return null;
                JsonNode root = json.readTree(response.body()).path("response");
                if (!"0000".equals(root.path("header").path("resultCode").asString(""))) return null;
                JsonNode item = root.path("body").path("items").path("item");
                return item.isArray() ? (item.isEmpty() ? json.createObjectNode() : item.get(0)) : json.createObjectNode();
            })
            .exceptionally(failure -> null);
    }

    /** TourAPI text carries HTML line breaks, tags and entities; this keeps the plain lines. */
    static String text(JsonNode item, String field, int max) {
        if (field.isEmpty()) return null;
        String raw = item.path(field).asString("");
        String plain = HtmlUtils.htmlUnescape(TAG.matcher(BREAK.matcher(raw).replaceAll("\n")).replaceAll(""));
        String lines = plain.replace("\r", "").lines().map(String::strip).filter(line -> !line.isEmpty()).collect(Collectors.joining("\n"));
        if (lines.isEmpty()) return null;
        return lines.length() > max ? lines.substring(0, max - 1) + "…" : lines;
    }

    static String homepage(String raw) {
        Matcher match = URL.matcher(HtmlUtils.htmlUnescape(raw));
        if (!match.find()) return null;
        String url = match.group();
        return url.length() > 500 ? null : url;
    }

    private static String lodgingHours(JsonNode intro) {
        String in = text(intro, "checkintime", 100), out = text(intro, "checkouttime", 100);
        if (in == null && out == null) return null;
        return (in == null ? "" : "체크인 " + in) + (in != null && out != null ? " · " : "") + (out == null ? "" : "체크아웃 " + out);
    }

    private static String period(JsonNode intro) {
        String start = date(intro.path("eventstartdate").asString("")), end = date(intro.path("eventenddate").asString(""));
        if (start == null) return null;
        return end == null || end.equals(start) ? start : start + " ~ " + end;
    }

    private static String date(String raw) {
        return raw.matches("[0-9]{8}") ? raw.substring(0, 4) + "." + raw.substring(4, 6) + "." + raw.substring(6) : null;
    }
}
