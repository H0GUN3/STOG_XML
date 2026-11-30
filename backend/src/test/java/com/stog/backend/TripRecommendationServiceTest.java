package com.stog.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class TripRecommendationServiceTest {
    private final TripRecommendationService service = new TripRecommendationService(null, new AiGateway("", "", ""), new PlaceWebImageService(""));
    private final List<TripRecommendationService.Candidate> candidates = List.of(candidate("c1", "해변 카페"), candidate("c2", "시장 국밥"), candidate("c3", "전망대"));

    @Test
    void keepsOnlyCandidateKeysOnceInOrder() {
        TripRecommendationService.Answer answer = service.answer("```json\n{\"reply\":\"바다 근처예요.\",\"picks\":[{\"key\":\"c2\",\"reason\":\"따뜻해요\"},"
            + "{\"key\":\"c9\",\"reason\":\"없는 곳\"},{\"key\":\"서울타워\"},{\"key\":\"c2\",\"reason\":\"중복\"},{\"key\":\"c1\",\"reason\":\"바다 전망\"}]}\n```", candidates);
        assertEquals("바다 근처예요.", answer.reply());
        assertEquals(List.of("시장 국밥", "해변 카페"), answer.picks().stream().map(TripRecommendationService.Pick::name).toList());
        assertEquals("따뜻해요", answer.picks().get(0).reason());
    }

    @Test
    void capsPicksAtFive() {
        List<TripRecommendationService.Candidate> many = java.util.stream.IntStream.rangeClosed(1, 7).mapToObj(i -> candidate("c" + i, "장소" + i)).toList();
        StringBuilder picks = new StringBuilder();
        for (int i = 1; i <= 7; i++) picks.append(i == 1 ? "" : ",").append("{\"key\":\"c").append(i).append("\"}");
        assertEquals(5, service.answer("{\"reply\":\"\",\"picks\":[" + picks + "]}", many).picks().size());
    }

    @Test
    void unreadableAnswerIsUnavailable() {
        SocialException failure = assertThrows(SocialException.class, () -> service.answer("추천할게요!", candidates));
        assertEquals("AI_UNAVAILABLE", failure.code());
    }

    private static TripRecommendationService.Candidate candidate(String key, String name) {
        return new TripRecommendationService.Candidate(key, UUID.randomUUID(), name, "음식점", "부산광역시 해운대구", "주소",
            new BigDecimal("35.1"), new BigDecimal("129.1"), null, 500);
    }
}
