package com.stog.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

class InstagramLinkTest {
    @Test
    void postLinksWithTrackingParametersAreAcceptedAndOtherLinksAreNot() {
        assertEquals("AbCdE12_x-Y", InstagramLink.postCode("https://www.instagram.com/p/AbCdE12_x-Y/?img_index=3&fqnt=abc"));
        assertEquals("AbCdE12", InstagramLink.postCode("https://instagram.com/reel/AbCdE12"));
        assertEquals("AbCdE12", InstagramLink.postCode("https://www.instagram.com/some.user/p/AbCdE12/"));
        assertNull(InstagramLink.postCode("http://www.instagram.com/p/AbCdE12/"));
        assertNull(InstagramLink.postCode("https://www.instagram.com.evil.example/p/AbCdE12/"));
        assertNull(InstagramLink.postCode("https://user@www.instagram.com/p/AbCdE12/"));
        assertNull(InstagramLink.postCode("https://www.instagram.com/accounts/login/"));
        assertNull(InstagramLink.postCode("https://place.map.kakao.com/123"));
    }

    @Test
    void previewWrapperIsRemoved() {
        assertEquals("첫 줄\n둘째 줄", InstagramLink.captionFromPreview("12 likes, 3 comments - user on May 1, 2026: \"첫 줄\n둘째 줄\"."));
        assertEquals("감싸지 않은 글", InstagramLink.captionFromPreview("감싸지 않은 글"));
    }

    @Test
    void pinLineIsTheAddressAndTheLineAboveIsTheName() {
        String caption = "소개 문장 🎉\n다른 문장\n\n-\n\n🍰 시험카페본점\n📍 시험시 연습길 12-3\n⏰ 10:00 - 20:00\n✖ 월요일 휴무";
        assertEquals(List.of(new InstagramLink.Candidate("시험카페본점", "시험시 연습길 12-3")), InstagramLink.candidates(caption));
    }

    @Test
    void labelledAddressesAndMissingNamesAreHandled() {
        assertEquals(List.of(new InstagramLink.Candidate("가게 하나", "시험시 연습로 5")), InstagramLink.candidates("가게 하나\n주소: 시험시 연습로 5"));
        assertEquals(List.of(new InstagramLink.Candidate(null, "시험시 연습로 5")), InstagramLink.candidates("📍시험시 연습로 5"));
        assertEquals(List.of(), InstagramLink.candidates("장소 정보가 없는 글"));
    }

    @Test
    void roadKeyIgnoresSpacingAndProvincePrefix() {
        assertEquals("연습길12-3", InstagramLink.roadKey("시험시 연습길 12-3"));
        assertEquals("연습길12-3", InstagramLink.roadKey("시험도 시험시 연습길12-3"));
        assertNull(InstagramLink.roadKey("시험시 어딘가"));
    }
}
