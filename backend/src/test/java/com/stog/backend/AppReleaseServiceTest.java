package com.stog.backend;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AppReleaseServiceTest {
    private static final List<AppReleaseService.Release> RECENT = List.of(
        new AppReleaseService.Release("0.1.10", "고친 문제\n- 댓글이 30개를 넘으면 안 보이던 문제\n개선\n- 다크 모드", "a"),
        new AppReleaseService.Release("0.1.9", "고친 문제\n- 업데이트 확인이 안 되던 문제\n개선\n- 업데이트 카드\n설치 방법\n- 파일을 받아 여세요", "b"),
        new AppReleaseService.Release("0.1.8", "개선\n- 바텀 시트", "c"));

    @Test
    void skippedReleasesAreMergedFixesFirstNewestFirst() {
        assertEquals("고친 문제\n- 댓글이 30개를 넘으면 안 보이던 문제\n- 업데이트 확인이 안 되던 문제\n개선\n- 다크 모드\n- 업데이트 카드\n- 바텀 시트",
            AppReleaseService.notesSince(RECENT, "0.1.7"));
    }

    @Test
    void onlyReleasesNewerThanTheInstalledOneCount() {
        assertEquals("고친 문제\n- 댓글이 30개를 넘으면 안 보이던 문제\n개선\n- 다크 모드", AppReleaseService.notesSince(RECENT, "0.1.9"));
        assertEquals("", AppReleaseService.notesSince(RECENT, "0.1.10"));
    }
}
