# SCHEDULE-SYNC-001 바구니↔일정 이동과 실시간 동기화

| 항목 | 내용 |
| --- | --- |
| 상태 | IMPLEMENTED, 로컬 API·에뮬레이터 VERIFIED (2026-11-29) |
| 승인 | 2026-11-29 사용자 작업 순서 6단계 "일정 동기화". 명세 v1.4 5.3(동기화 원칙), 8.1(이동·버전·중복 방지). 새 의존성 없음(SSE는 서버 SseEmitter, 앱 HttpURLConnection) |
| 범위 | 바구니 항목을 날짜별 일정에 넣기, 같은 날 순서 변경, 바구니로 되돌리기, 항목 삭제 API, 여행 구성원에게 커밋 후 SSE 알림과 앱의 자동 재조회, 여행 지도에 일정 장소 표시 |
| 제외 | 드래그 정렬(위·아래 버튼으로 대체), AI 일정(7단계), 동선 계산, 앱 삭제 버튼, 같은 장소의 일정 중복 허용 정책(명세상 미결정) |

## 결정과 근거

- TripItem은 한 행 그대로다. 일정에 넣으면 날짜·순서가 생기고 바구니로 되돌리면 둘 다 지운다(복사본 없음, 8.1).
- `PUT /api/trips/{trip}/trip-items/{item}/placement` `{schedule_date|null, position?, expected_plan_version, request_id}`, `DELETE /api/trips/{trip}/trip-items/{item}`, `GET /api/trips/{trip}/schedule`. 한 트랜잭션에서 여행 행 잠금 → 같은 request_id면 저장된 결과로 응답(입력이 다르면 409) → plan_version 비교(다르면 409 + 현재 버전) → 이동과 해당 날짜 순서 재번호 → 버전 +1 → 명령 기록(`trip_command_execution`, V13에 명령 종류 추가) → 커밋 후 이벤트.
- 여행 기간 밖 날짜는 400, 지난 여행은 409, 같은 장소가 이미 바구니에 있으면 되돌리기 409.
- SSE `GET /api/trips/{trip}/events`: 구성원만 연결, 알림 내용은 `{trip_id, plan_version}`뿐, 연결 직후 현재 버전을 한 번 보낸다. 앱은 알림마다(재연결 포함) 300ms로 묶어 일정·바구니를 REST로 다시 읽는다. 이벤트 저장소는 없다(5.3).
- 앱 SSE는 여행 상세 화면이 보일 때(onStart~onStop)만 연결하고, 끊기면 2초부터 최대 30초 간격으로 다시 연결한다.

## 증거

- 백엔드 `compileJava`, 앱 `assembleDebug` 성공.
- 로컬 API: 바구니→1일차(버전 4→5), 같은 request_id 재전송 → 같은 결과, 오래된 버전 → 409 `PLAN_VERSION_CONFLICT`(current 5), 기간 밖 날짜 → 400, 같은 날 1번 위치 삽입 후 재번호, 바구니로 되돌린 뒤 남은 항목 재번호, 비로그인 SSE → 401. SSE 연결 중 연속 변경 3번 → 버전 8,9,10,11 모두 수신.
- 에뮬레이터(Pixel_8): 바구니 행 "일정에 넣기" → 날짜 선택 → 2일차 추가, ↑ 버튼으로 순서 변경, 앱을 건드리지 않은 상태에서 API로 남산을 다른 날로 옮기자 화면이 자동 갱신, 지도에 "1일차/2일차" 라벨. 캡처 `.omo/artifacts/place-data-001/app-trip-schedule.png`.
- NOT_RUN: 두 실제 기기 동시 편집, 장시간 SSE 연결·프록시 타임아웃, 백엔드 Postgres 게이트, 일정 API 자동 테스트.
- 남은 일: 카메라 버튼이 일정 행 오른쪽 버튼을 가린다. 드래그 정렬과 앱 삭제 버튼은 후속.
