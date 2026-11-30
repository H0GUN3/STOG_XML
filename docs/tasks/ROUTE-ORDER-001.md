# ROUTE-ORDER-001 하루 동선 정리와 경로 표시

상태: IMPLEMENTED (2026-11-30 사용자 승인). 날짜별 일정을 짧은 동선 순서로 바꾸고, 여행 지도에 날짜별 경로를 그린다. 같은 날 여행 상세 화면 정리와 날짜별 색도 함께 기록한다.

## 범위

- 동선 정리: 일차 헤더의 '동선 정리' → 현재 순서와 제안 순서 비교 대화상자 → '적용'.
  - Mapbox Optimization v1은 한국에서 `NotImplemented`라 쓰지 않는다. 앱 `TripRoutePlanner`가 Mapbox Matrix(도보·자동차 각 1회)로 이동 시간표를 받고 Held-Karp로 최단 순서를 계산한다. 첫 장소는 고정, 하루 3~12곳, 좌표 없는 장소가 있으면 버튼을 숨긴다.
  - 구간 수단(사용자 결정): 직선거리 1.5km 미만은 도보, 이상은 자동차. 결과 창에 도보·차 시간을 나눠 보여 준다.
- 경로 선: 지도에 날짜별 색으로 방문 순서를 잇는다. Directions로 실제 길 모양을 받고(같은 수단 연속 구간은 요청 1번), 도보는 점선·차는 실선. 길을 못 찾으면(바다 등) 직선. 앱 메모리 캐시 64개라 일정이 바뀔 때만 다시 요청한다.
- 날짜별 색: `schedule_day_colors` 7색 순환(브랜드 주황은 바구니 마커용으로 뺌). 일차 헤더 왼쪽 띠, 순번 원·연결선, 지도 마커에 같은 색. 마커 안에 일차별 순번.
- 여행 상세 정리: 지도 260dp, 지도 오른쪽 아래 크게 보기 → `TripMapFragment`(전체 화면, `TripMapContent` 공유, 바텀 시트에 일차별 일정·일차 헤더 탭하면 그날 장소에 맞춤·장소 탭하면 확대). 바구니 '장소 추가'는 헤더의 + 아이콘, 일정 줄은 바구니 아이콘 하나(바구니로 되돌리기), 완전 삭제는 바구니에서만. 여행 기록 카드 표면 색조 제거.
- 제외: 날짜 간 자동 배분, 시간대·영업시간 고려, 대중교통, AI 일정.

## 계약

- `PUT /api/trips/{trip_id}/schedule/days/{date}/order`: 그날 항목 ID 전체 순서 + `plan_version` + `request_id`. 한 트랜잭션, 커밋 후 SSE. 옛 `plan_version`은 409, 그날 항목과 불일치하면 409 `SCHEDULE_DAY_CHANGED`. 명령 타입 `ORDER_TRIP_DAY_V1` (`V21__trip_day_order_command.sql`).
- Mapbox Matrix·Directions는 앱의 공개 토큰으로 호출한다. 개발 단계 무료 쿼터 범위 사용(2026-11-03 비용 결정), 배포 전 과금 상한 재검토.

## 변경 경로

- 서버: 일정 서비스·컨트롤러의 하루 순서 명령, `V21__trip_day_order_command.sql`.
- 앱: `trip/TripRoutePlanner`, `trip/TripMapContent`, `trip/TripMapFragment`, 여행 상세 일정 어댑터·레이아웃, `schedule_day_colors`.

## 증거 (2026-11-30)

- 개발 DB V21 적용, 공개 서버 재시작. API: 바꾸기 200 → 되돌리기 200, 옛 버전 409, 항목 누락 409.
- `assembleDebug` 성공, 에뮬레이터·실기기에 APK 설치. androidTest 컴파일 통과(없어진 검색 필터 칸 참조 수정), 실행은 NOT_RUN.
- NOT_RUN: 동선 정리·경로 선·날짜별 색·전체 화면 지도의 화면 확인, 두 기기 동시 편집.
