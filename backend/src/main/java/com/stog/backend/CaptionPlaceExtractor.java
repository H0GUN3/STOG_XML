package com.stog.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * LINK-IMPORT-003: reads place names and addresses out of an Instagram caption with the school AI gateway (OpenAI-compatible,
 * free). The model only reads; every name and address it returns must appear in the caption itself, so it cannot invent a place.
 * Without configuration, or on any failure, the caller keeps the rule-based candidates.
 */
@Component
final class CaptionPlaceExtractor {
    private static final int MAX_CAPTION_CHARS = 4000;
    private static final String INSTRUCTION = "인스타그램 게시물 본문에서 방문할 수 있는 장소(가게·관광지 등)를 찾아 JSON으로만 답하세요. "
        + "형식: {\"places\":[{\"name\":\"상호 또는 장소 이름\",\"address\":\"주소\"}]}. "
        + "본문에 그대로 적힌 글자만 복사하고 고치거나 지어내지 마세요. 계정명(@...), 해시태그, 행사 이름은 장소 이름이 아닙니다. "
        + "주소가 없는 장소는 빼고, 장소가 없으면 {\"places\":[]}로 답하세요.";

    private final String baseUrl;
    private final String apiKey;
    private final String model;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json = JsonMapper.builder().build();

    CaptionPlaceExtractor(@Value("${stog.ai.base-url:}") String baseUrl, @Value("${stog.ai.api-key:}") String apiKey,
            @Value("${stog.ai.model:gpt-6.2-sol}") String model) {
        this.baseUrl = baseUrl.strip(); this.apiKey = apiKey.strip(); this.model = model.strip();
    }

    boolean enabled() { return baseUrl.startsWith("https://") && !apiKey.isEmpty() && !model.isEmpty(); }

    /** Null when disabled or the call fails; otherwise the verified candidates, possibly empty. */
    List<InstagramLink.Candidate> extract(String caption) {
        if (!enabled() || caption == null || caption.isBlank()) return null;
        try {
            String text = caption.length() > MAX_CAPTION_CHARS ? caption.substring(0, MAX_CAPTION_CHARS) : caption;
            ObjectNode body = json.createObjectNode().put("model", model).put("max_tokens", 600).put("temperature", 0);
            ArrayNode messages = body.putArray("messages");
            messages.addObject().put("role", "system").put("content", INSTRUCTION);
            messages.addObject().put("role", "user").put("content", text);
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl.replaceAll("/+$", "") + "/chat/completions/")).timeout(Duration.ofSeconds(40))
                .header("Authorization", "Bearer " + apiKey).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body), StandardCharsets.UTF_8)).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200 || response.body().length() > 200_000) return null;
            String content = json.readTree(response.body()).path("choices").path(0).path("message").path("content").asString("");
            return verified(content, text);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception failure) {
            return null;
        }
    }

    /** Keeps entries whose name and address both occur in the caption (whitespace-insensitive); at most MAX_CANDIDATES. */
    List<InstagramLink.Candidate> verified(String content, String caption) {
        int start = content.indexOf('{'), end = content.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        JsonNode places = json.readTree(content.substring(start, end + 1)).path("places");
        if (!places.isArray()) return null;
        String haystack = squash(caption);
        List<InstagramLink.Candidate> found = new ArrayList<>();
        for (JsonNode place : places) {
            String name = place.path("name").asString("").strip(), address = place.path("address").asString("").strip();
            if (name.isEmpty() || address.isEmpty() || name.length() > 200 || address.length() > 300) continue;
            if (!haystack.contains(squash(name)) || !haystack.contains(squash(address))) continue;
            found.add(new InstagramLink.Candidate(name, address));
            if (found.size() == InstagramLink.MAX_CANDIDATES) break;
        }
        return found;
    }

    private static String squash(String value) { return value.replaceAll("\\s+", ""); }
}
