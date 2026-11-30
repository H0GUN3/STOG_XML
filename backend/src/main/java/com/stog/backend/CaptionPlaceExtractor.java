package com.stog.backend;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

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

    private final AiGateway gateway;
    private final ObjectMapper json = JsonMapper.builder().build();

    CaptionPlaceExtractor(AiGateway gateway) { this.gateway = gateway; }

    boolean enabled() { return gateway.enabled(); }

    /** Null when disabled or the call fails; otherwise the verified candidates, possibly empty. */
    List<InstagramLink.Candidate> extract(String caption) {
        if (!enabled() || caption == null || caption.isBlank()) return null;
        String text = caption.length() > MAX_CAPTION_CHARS ? caption.substring(0, MAX_CAPTION_CHARS) : caption;
        String content = gateway.chat(INSTRUCTION, List.of(new AiGateway.Message("user", text)), 600, 0);
        if (content == null) return null;
        try {
            return verified(content, text);
        } catch (RuntimeException unreadable) {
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
