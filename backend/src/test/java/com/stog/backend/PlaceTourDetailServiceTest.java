package com.stog.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PlaceTourDetailServiceTest {
    private static JsonNode node(String json) { return JsonMapper.builder().build().readTree(json); }

    @Test void attractionKeepsPlainLinesAndHomepageUrl() {
        JsonNode common = node("{\"overview\":\"호수 둘레길<br>\\n<br />야경 &amp; 분수\",\"tel\":\"063-000-0000\","
            + "\"homepage\":\"<a href=\\\"https://www.gunsan.go.kr/tour/\\\" target=\\\"_blank\\\">군산시</a>\"}");
        JsonNode intro = node("{\"usetime\":\"상시 개방\",\"restdate\":\"연중무휴\",\"infocenter\":\"\"}");
        PlaceTourDetailService.Info info = PlaceTourDetailService.info("12", common, intro);
        assertEquals("호수 둘레길\n야경 & 분수", info.overview());
        assertEquals("상시 개방", info.hours());
        assertEquals("연중무휴", info.closed());
        assertNull(info.fee());
        assertEquals("063-000-0000", info.contact());
        assertEquals("https://www.gunsan.go.kr/tour/", info.homepage());
        assertNull(info.period());
    }

    @Test void festivalHasPeriodAndLodgingHasCheckTimes() {
        PlaceTourDetailService.Info festival = PlaceTourDetailService.info("15", node("{}"),
            node("{\"eventstartdate\":\"20260328\",\"eventenddate\":\"20260412\",\"playtime\":\"12:00~22:00\",\"usetimefestival\":\"무료\"}"));
        assertEquals("2026.03.28 ~ 2026.04.12", festival.period());
        assertEquals("무료", festival.fee());
        PlaceTourDetailService.Info lodging = PlaceTourDetailService.info("32", node("{}"), node("{\"checkintime\":\"15:00\",\"checkouttime\":\"11:00\"}"));
        assertEquals("체크인 15:00 · 체크아웃 11:00", lodging.hours());
    }
}
