# PROFILE-NAME-001 실명과 닉네임 분리

상태: IMPLEMENTED (2026-11-30 사용자 결정). 프로필 헤더와 여행 구성원에는 실명을, 그 밖의 공개 표시에는 닉네임을 쓴다.

## 범위

- 서버 `stog_user.real_name`(선택, 1~40자, `V22__user_real_name.sql`). 가입 화면에 '이름 (선택)', 프로필 편집에 이름·닉네임 두 칸.
- 프로필 헤더는 실명(없으면 닉네임). 게시물·댓글·알림 등 나머지는 닉네임(`display_name`).
- 여행 구성원 이름: `COALESCE(member_label, real_name, display_name)` (여행 상세 카드·구성원 화면). 상세 카드 날짜는 'yyyy년 M월 d일(E)'.
- 프로필 화면 위쪽 바는 STOG 로고 대신 닉네임(내·다른 사람 프로필 모두, `MainFragment.refreshToolbar`). 헤더 이름은 HeadlineSmall.
- 제외: 실명 인증, 실명 검색, 실명 공개 범위 설정.

## 증거 (2026-11-30)

- 개발 DB V22 적용, 공개 서버 재시작으로 반영. 시험 계정에 이름·닉네임을 따로 넣어 확인.
- `assembleDebug` 성공, 에뮬레이터·실기기 설치.
- NOT_RUN: 다른 계정 시점의 표시, Postgres 통합 테스트.
