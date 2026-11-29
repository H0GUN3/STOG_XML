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
