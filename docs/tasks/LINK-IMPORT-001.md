# LINK-IMPORT-001 Instagram 링크로 장소 가져오기

| 항목 | 내용 |
| --- | --- |
| 상태 | IMPLEMENTED, 로컬 API·에뮬레이터 VERIFIED (2026-11-29) |
| 승인 | 2026-11-29 사용자 진행 지시(작업 순서 4단계 "외부 링크")와 설계 승인(보조 프로세스 추가 승인). 구현은 보조 프로세스 없이 더 단순한 방식으로 했다. 명세 v1.4 4.3.3·14절. |
| 범위 | Instagram 게시물·릴스 링크 공유/붙여넣기 → 서버 작업 → 캡션의 장소 후보 → 공통 Place 대조 → 사용자가 장소 상세에서 확인·바구니 저장 |
| 제외 | 카카오·네이버 지도 링크, LLM 파싱, 로그인·쿠키·브라우저 우회, 이미지 속 글자·댓글, 후보 일괄 저장 |

## 결정과 근거

- 캡션 확보: 비로그인 일반 HTTP 요청(`User-Agent: STOG/1.0`)이 받는 공유 미리보기(`og:description`)에 게시물 캡션 전체가 있고 `og:url`에 같은 게시물 코드가 있음을 확인했다. 브라우저로 위장한 요청은 미리보기를 받지 못했다. 그래서 명세가 제안한 Node.js/Playwright 보조 프로세스를 쓰지 않는다. 페이지 JSON의 첫 `caption`은 같은 계정의 다른(고정) 게시물이었으므로 쓰지 않는다.
- 요청 대상은 `https://www.instagram.com/p/{code}/` 고정, 리디렉션 따라가지 않음(로그인 요구는 `LOGIN_REQUIRED`), 본문 2MB 상한. 앱은 링크의 `?` 뒤 추적 값을 버리고 보낸다.
- 후보: 📍/📌 줄 또는 "주소:" 줄이 주소, 바로 위 글 줄이 이름. 대조: 같은 정규화 이름 + 같은 도로명·건물번호면 `MATCHED`, 이름만 같으면 `AMBIGUOUS`, 이름이 없으면 `UNMATCHED`. 주소만으로는 대조하지 않는다(같은 건물 다른 가게를 잘못 고르는 것을 막음).
- 저장: 새 저장 경로를 만들지 않고 기존 장소 상세의 바구니 저장(버전·중복 방지)을 쓴다. 공유로 들어오면 화면에서 진행 중·예정 여행을 고른다.
- 보관: 작업과 후보(이름·주소)만 V11 `place_import_job`/`place_import_candidate`에 7일 둔다. 캡션 원문은 저장·기록하지 않는다. 요청자만 조회, 사용자당 진행 작업 3개.

## 변경

- 백엔드: V11, `InstagramLink`(링크 검증·캡션·후보·도로명 키), `PlaceImportService`, `PlaceImportController`(`POST /api/place-imports` 202, `GET /api/place-imports/{id}`), `InstagramLinkTest`.
- 앱: `PlaceImportFragment`(담을 여행 선택, 링크, 결과 카드), `TripViewModel` 가져오기 상태·폴링·복원, `AuthApiClient` 호출, 장소 검색 화면의 "인스타그램 링크로 가져오기", 공유 수신(`ACTION_SEND text/plain`, `MainActivity` singleTask).

## 증거

- `InstagramLinkTest` 5/5, `assembleDebug` 성공.
- 로컬 API(사용자 제공 실제 게시물 2건): 1번 "라이크라이크라이크 / 군산시 설림길 68-6" → MATCHED(같은 주소의 SEMAS 장소), 2번 "신당동하늘즉석떡볶이 / 군산시 미제길 25" → UNMATCHED(SEMAS 20260930 미수록 신규 가게, 같은 건물의 노래방·돈까스를 고르지 않음). 각 약 1초. 비 Instagram 링크 400, 비로그인 401.
- 에뮬레이터(Pixel_8): 공유 인텐트 → 가져오기 화면(링크 정리) → 여행 선택 → 1번 후보 → 장소 상세 → "바구니에 저장했습니다", 바구니 API에 반영. 2번 → "STOG에 없는 장소" → 이름 검색으로 이동. 캡처 `.omo/artifacts/place-data-001/app-link-import-*.png`.
- 고친 결함: 앱이 꺼진 상태에서 공유하면 ViewModel 생성 전이라 죽던 문제, 앱이 열린 상태의 두 번째 공유가 전달되지 않던 문제(singleTask로 해결).
- NOT_RUN: 실제 Instagram 앱에서의 공유(셸 인텐트로 대체), 백엔드 전체 Postgres 게이트, 실제 기기, 다른 게시물 형식 표본.
- 한계: 게시물 2건 표본. 캡션에 장소를 적지 않은 게시물은 후보가 없다. Instagram 자동 수집 약관 검토는 배포 전 과제다.

## LINK-IMPORT-002 공유 후 알림 흐름 (2026-11-30)

- 상태: IMPLEMENTED, 에뮬레이터 VERIFIED(실제 게시물 4건). 승인: 2026-11-30 사용자 결정(공유 → 앱이 받음 → 알림 → 여행 선택 → 추출 장소 확인 → 담기).
- 흐름: 공유 시트에서 STOG를 고르면 화면 없는 `ShareReceiverActivity`가 링크를 제출하고 토스트만 띄운 뒤 끝난다(사용자는 Instagram에 남음). 서버는 작업이 끝나거나 실패하면 `PLACE_IMPORTED` 알림을 남긴다. 알림을 누르면 가져오기 화면이 그 작업으로 열리고, 담을 여행을 고른 뒤 대조된 후보는 카드의 "바구니에 담기"로 바로 저장한다(기존 바구니 저장 API, plan_version·request_id 유지). 카드를 누르면 장소 상세, STOG에 없는 장소는 이름 검색.
- 초대 링크·Instagram 외 글·로그인 없음은 예전처럼 `MainActivity`로 넘긴다. 앱이 꺼져 있으면 저장된 세션을 한 번 복원한 뒤 같은 request_id로 다시 보낸다.
- 변경: V18 `notification.import_job_id`·`PLACE_IMPORTED`(수신자=행위자 허용, 작업당 1개, 작업 만료 7일에 함께 삭제), `NotificationService.placeImported`, `PlaceImportService`(완료·실패·시간 초과 때 알림), 알림 응답 `import_job_id/import_status/import_count`. 앱: `ShareReceiverActivity`, `NotificationsFragment`, `MainFragment.openImportJob`·복귀 시 배지 갱신, `PlaceImportFragment` 바로 담기, 초대 공유창 제외 대상 변경.
- 증거: `assembleDebug` 성공. 백엔드 단위·컨트롤러 테스트 26건 통과(Postgres 게이트 `SemasPlaceImporterPostgresIntegrationTest` 5건은 기존처럼 실패). 개발 DB V18 적용(공개 서버 16:30 재시작). 에뮬레이터: 앱을 끈 상태에서 공유 인텐트 → 홈 화면 유지 → 앱을 열면 "새 알림 2개" → 알림 문구 → 누르면 가져오기 화면에 실패 상태(가짜 게시물 코드). 이전에 받은 실제 게시물 4건을 앱을 끈 상태에서 공유 → 알림 "장소 3곳/1곳/1곳/1곳" → "라이크라이크라이크"(찾음) 알림 열기 → 여행 없이 담기는 여행 선택 안내 → 진행 중 여행 선택 → "바구니에 담기" → 버튼이 "담았어요". 나머지 후보는 STOG에 없는 장소(신규 가게·행사, 계정명이 이름으로 잡힌 게시물 1건).
- 고친 결함: 앱이 꺼진 상태의 공유가 세션 복원 전이라 로그인 만료로 처리되던 문제, 이전 화면의 여행 ID가 남아 여행 칸이 비었는데 담기가 진행되던 문제.
- NOT_RUN: 실제 Instagram 앱 공유, 토스트 문구 표시(UI 덤프에 잡히지 않음). 푸시 알림은 없으므로 앱을 열어야 알림을 본다.
## LINK-IMPORT-003 AI 캡션 읽기와 미등록 장소 추가 (2026-11-30)

- 캡션은 학교 AI 게이트웨이(무료, `STOG_AI_BASE_URL`/`STOG_AI_API_KEY`, 모델 `gpt-6.2-sol`)로 읽는다. 모델이 돌려준 이름·주소가 캡션 원문에 그대로 있을 때만 후보로 쓰고, 설정이 없거나 실패하면 기존 규칙(📍/주소: 줄)으로 읽는다. 결과: 계정명이 이름으로 잡히던 게시물이 "슬링"(확인 필요)·"예술 공간 결"(찾음)·"애드리브"(찾음)로, 행사 게시물(밤밤페스타)은 후보 없음.
- 미등록 후보는 "새 장소로 추가하고 담기"로 사용자가 고를 때만 공통 Place(`USER_IMPORT`)로 추가한다. 위치는 같은 도로명주소의 카탈로그 장소 좌표를 빌린다(새 지오코딩 API 없음, V19 road_address 삼중자 인덱스). 시군구가 여러 곳이면 추가하지 않는다. 같은 이름이 150m 안에 있으면 그 장소를 쓴다. 게시물 첫 사진은 Instagram CDN에서만 받아 480px JPEG(최대 128KB)로 작업에 두고, 새 장소의 `place_photo`로 옮긴다.
- 변경: V19(`place_import_job.thumbnail_jpeg`, `place_photo`, 인덱스), `CaptionPlaceExtractor`, `PlaceImportService.addPlace`, `POST /api/place-imports/{id}/candidates/{ordinal}/place`, `GET /api/places/{id}/photo`, 후보 응답 `ordinal`. 앱: 후보 버튼, `TripViewModel.addImportedPlace`, `PlaceImageLoader`의 서버 사진 경로.
- 증거: API로 "신당동하늘즉석떡볶이" 추가(군산시 미제길 25, 좌표 차용) → 재요청 같은 장소, 사진 200 image/jpeg 46,883B, 검색 1위·사진 있음. 에뮬레이터: 이전 작업의 같은 미등록 후보에서 여행 선택 → 버튼 → 기존 장소 재사용 연결 → "담았어요". USER_IMPORT 1곳.
- 고친 결함: V19의 `gin_trgm_ops`를 스키마 없이 써서 서버 기동 실패(공개 서버 수 분 중단) → `public.gin_trgm_ops`. `source_snapshot` 20자 초과로 추가 실패 → 날짜로.
- 한계: 사용자 추가 장소는 모든 사용자 검색에 보인다(신고·정리 기능 없음). 도로명이 아닌 주소(지번·"덕진공원 일원")는 추가할 수 없다. 화면의 사진 표시는 덤프로만 확인(캡처 없음).
