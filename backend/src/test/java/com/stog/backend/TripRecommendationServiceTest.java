package com.stog.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class TripRecommendationServiceTest {
    private final TripRecommendationService service = new TripRecommendationService(null, new AiGateway("", "", "", ""), new PlaceWebImageService(""),
        new TripWeatherService(""));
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
    void replacesOutsideClaimsWithDataAndDropsOneComplexTwice() {
        List<TripRecommendationService.Candidate> complex = List.of(candidate("c1", "신세계센텀시티"), candidate("c2", "센텀시티"), candidate("c3", "해변 카페"));
        TripRecommendationService.Answer answer = service.answer("{\"reply\":\"현지인 맛집이에요.\",\"picks\":[{\"key\":\"c1\",\"reason\":\"실내예요\"},"
            + "{\"key\":\"c2\",\"reason\":\"실내\"},{\"key\":\"c3\",\"reason\":\"스페셜티 커피로 유명해요\"}]}", complex);
        assertEquals(List.of("신세계센텀시티", "해변 카페"), answer.picks().stream().map(TripRecommendationService.Pick::name).toList());
        assertEquals("음식점 · 여행 장소에서 500m", answer.picks().get(1).reason());
        assertEquals("후보의 분류와 거리를 기준으로 골랐어요.", answer.reply());
    }

    @Test
    void unreadableAnswerIsUnavailable() {
        SocialException failure = assertThrows(SocialException.class, () -> service.answer("추천할게요!", candidates));
        assertEquals("AI_UNAVAILABLE", failure.code());
    }

    private static TripRecommendationService.Candidate candidate(String key, String name) {
        return new TripRecommendationService.Candidate(key, UUID.randomUUID(), name, "음식점", "부산광역시 해운대구", "주소",
            new BigDecimal("35.1"), new BigDecimal("129.1"), null, 500, null);
    }
}
