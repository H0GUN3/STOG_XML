package com.stog.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class MapShareLinkTest {
    @Test void kakaoShareGivesNameAndRoadAddress() {
        String text = "[카카오맵] 국립군산대학교 미룡캠퍼스\n전북특별자치도 군산시 대학로 558 (미룡동)\n\nhttps://kko.to/-cO8aS3grt";
        MapShareLink.Shared shared = MapShareLink.parse("https://kko.to/-cO8aS3grt", text);
        assertEquals("KAKAO_MAP", shared.provider());
        assertEquals("-cO8aS3grt", shared.code());
        assertEquals("국립군산대학교 미룡캠퍼스", shared.candidate().name());
        assertEquals("전북특별자치도 군산시 대학로 558 (미룡동)", shared.candidate().address());
    }

    @Test void naverShareGivesNameAndRoadAddress() {
        String text = "[네이버지도] 이성당 전북 군산시 중앙로 177 이성당 https://naver.me/5Z19p96J";
        MapShareLink.Shared shared = MapShareLink.parse("https://naver.me/5Z19p96J", text);
        assertEquals("NAVER_MAP", shared.provider());
        assertEquals("이성당", shared.candidate().name());
        assertEquals("전북 군산시 중앙로 177", shared.candidate().address());
    }

    @Test void kakaoShareWithLotNumberAddress() {
        String text = "[카카오맵] 은파호수공원\n전북특별자치도 군산시 나운동 1223-4\n\nhttps://kko.to/l7uleH8mRd";
        MapShareLink.Shared shared = MapShareLink.parse("https://kko.to/l7uleH8mRd", text);
        assertEquals("은파호수공원", shared.candidate().name());
        assertEquals("전북특별자치도 군산시 나운동 1223-4", shared.candidate().address());
        assertEquals("나운동1223-4", MapShareLink.lotKey(shared.candidate().address()));
        assertEquals("미룡동산70", MapShareLink.lotKey("전북특별자치도 군산시 미룡동 산 70"));
    }

    @Test void rejectsLinksWithoutTheirShareText() {
        assertNull(MapShareLink.parse("https://kko.to/-cO8aS3grt", "https://kko.to/-cO8aS3grt"));
        assertNull(MapShareLink.parse("https://naver.me/5Z19p96J", "[카카오맵] 이성당 전북 군산시 중앙로 177 https://naver.me/5Z19p96J"));
        assertNull(MapShareLink.parse("https://evil.example/kko.to/abcd", "[카카오맵] 이성당 전북 군산시 중앙로 177 https://evil.example/kko.to/abcd"));
        assertNull(MapShareLink.parse("https://naver.me/5Z19p96J", "[네이버지도] 이성당 https://naver.me/5Z19p96J"));
    }
}
