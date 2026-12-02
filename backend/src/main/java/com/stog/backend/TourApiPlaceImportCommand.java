package com.stog.backend;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

public final class TourApiPlaceImportCommand {
    private static final String ENDPOINT = "https://apis.data.go.kr/B551011/KorService2/areaBasedList2";
    private static final List<String> CONTENT_TYPES = List.of("12", "14", "28", "15", "32", "38", "39");
    private static final int PAGE_SIZE = 1000;
    private static final int MAX_PAGES_PER_TYPE = 40;
    private static final int MAX_BODY_CHARS = 8 * 1024 * 1024;

    private TourApiPlaceImportCommand() {}

    public static void main(String[] args) throws Exception {
        String rawKey = requiredEnv("TOURAPI_SERVICE_KEY");
        String serviceKey = rawKey.contains("%") ? URLDecoder.decode(rawKey, StandardCharsets.UTF_8) : rawKey;
        String url = requiredEnv("STOG_IMPORT_JDBC_URL"), user = requiredEnv("STOG_IMPORT_DB_USERNAME"), password = requiredEnv("STOG_IMPORT_DB_PASSWORD");
        if (!url.equals(requiredEnv("STOG_IMPORT_CONFIRM_TARGET")) || !(url.startsWith("jdbc:postgresql://127.0.0.1:") || url.startsWith("jdbc:postgresql://localhost:"))
                || !url.contains("currentSchema=")) throw new IllegalArgumentException("Explicit isolated/local JDBC target confirmation is required");
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER).build();
        ObjectMapper json = JsonMapper.builder().build();
        List<TourApiPlaceImporter.Item> items = new ArrayList<>();
        int calls = 0;
        for (String contentType : CONTENT_TYPES) {
            long total = -1; int fetched = 0;
            for (int page = 1; page <= MAX_PAGES_PER_TYPE && (total < 0 || fetched < total); page++) {
                JsonNode body = fetch(http, json, serviceKey, contentType, page); calls++;
                total = body.path("totalCount").asLong();
                JsonNode list = body.path("items").path("item");
                if (!list.isArray() || list.isEmpty()) break;
                for (JsonNode node : list) { items.add(item(node)); fetched++; }
            }
            if (fetched < total) throw new IllegalStateException("TourAPI content type " + contentType + " incomplete: " + fetched + "/" + total);
        }
        String snapshot = LocalDate.now(ZoneId.of("Asia/Seoul")).format(DateTimeFormatter.BASIC_ISO_DATE);
        TourApiPlaceImporter.ImportReport report;
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            report = new TourApiPlaceImporter().importItems(connection, items, snapshot);
        }
        System.out.println("{\"result\":\"PASS\",\"source\":\"" + TourApiPlaceImporter.SOURCE_TYPE + "\",\"snapshot\":\"" + snapshot + "\",\"api_calls\":" + calls
            + ",\"fetched\":" + items.size() + ",\"rows\":" + report.rows() + ",\"skipped\":" + report.skipped() + ",\"inserted\":" + report.inserted()
            + ",\"updated\":" + report.updated() + ",\"images\":" + report.images() + ",\"merged_into_semas\":" + report.merged() + "}");
    }

    private static JsonNode fetch(HttpClient http, ObjectMapper json, String serviceKey, String contentType, int page) throws Exception {
        String query = "serviceKey=" + URLEncoder.encode(serviceKey, StandardCharsets.UTF_8) + "&MobileOS=AND&MobileApp=STOG&_type=json&arrange=A"
            + "&contentTypeId=" + contentType + "&numOfRows=" + PAGE_SIZE + "&pageNo=" + page;
        HttpRequest request = HttpRequest.newBuilder(URI.create(ENDPOINT + "?" + query)).timeout(Duration.ofSeconds(60)).GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) throw new IllegalStateException("TourAPI HTTP " + response.statusCode() + " for content type " + contentType + " page " + page);
        if (response.body().length() > MAX_BODY_CHARS) throw new IllegalStateException("TourAPI response too large");
        JsonNode root = json.readTree(response.body()).path("response");
        String code = root.path("header").path("resultCode").asString("");
        if (!"0000".equals(code)) throw new IllegalStateException("TourAPI result " + code + " for content type " + contentType + " page " + page);
        return root.path("body");
    }

    private static TourApiPlaceImporter.Item item(JsonNode node) {
        return new TourApiPlaceImporter.Item(field(node, "contentid"), field(node, "contenttypeid"), field(node, "title"), field(node, "addr1"),
            field(node, "addr2"), field(node, "mapx"), field(node, "mapy"), field(node, "lDongRegnCd"), field(node, "lDongSignguCd"),
            field(node, "firstimage"), field(node, "firstimage2"), field(node, "cpyrhtDivCd"), field(node, "lclsSystm3"));
    }
    private static String field(JsonNode node, String name) { JsonNode value = node.get(name); return value == null || value.isNull() ? null : value.asString(); }
    private static String requiredEnv(String name) { String value = System.getenv(name); if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + name); return value.strip(); }
}
