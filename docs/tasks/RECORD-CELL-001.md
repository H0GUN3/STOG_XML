# RECORD-CELL-001 STOG 카메라 기록과 여행 기록 세션의 CELL

| 항목 | 내용 |
| --- | --- |
| 상태 | IMPLEMENTED, 로컬 API·에뮬레이터 VERIFIED (2026-11-29). 화면 잠금 전후 유지는 NOT_RUN |
| 승인 | 2026-11-29 사용자 결정: 5a(카메라 기록)+5b(여행 기록 세션), 구글 위치 서비스. CameraX·h3-java·play-services-location·Room·WorkManager 추가 승인(`docs/ANDROID.md` 도입 조건 충족). 명세 v1.4 4.2, 4.2.1, 6.5 |
| 범위 | 카메라 촬영→위치→메모·공개 설정→저장→H3 CELL 최초 1회 활성화, 홈 CELL 수·나의 지도·CELL 기록 시트, 여행 상세 기록 시작/일시정지/다시 시작/종료와 사진 없는 CELL |
| 제외 | 경험치·레벨, 발견 피드 게시, 오프라인 사진 대기열, 백그라운드 위치 권한(앱 화면에서 시작한 포그라운드 서비스만 사용), 갤러리·검색·링크·바구니의 CELL 생성(명세상 금지) |

## 결정과 근거

- CELL 식별은 서버 `h3-java` 4.1.1, 해상도 10(명세 초기값). 앱은 서버가 준 육각형 꼭짓점만 그린다. 앱에 H3 의존성은 없다.
- 사진 기록: `POST /api/records`(multipart `image` + JSON `record`). `(owner, request_id)` 고유로 재시도가 기록을 늘리지 않는다. 위치 정확도 200m 초과는 `LOCATION_TOO_COARSE`(422). 사진은 기존 대표 이미지 파이프라인(검증·재인코딩·비공개 파일)을 `records` 영역으로 분리해 쓴다(대표 이미지 정리 작업이 기록 사진을 지우지 않게).
- CELL 활성화: `user_cell (owner, h3_cell)` 기본키에 `ON CONFLICT DO NOTHING`. 같은 칸의 기록은 기록 수만 늘린다.
- 사진 열람: 본인, 공개 기록, 또는 기록이 연결된 여행의 구성원만.
- 세션: `record_session`(사용자당 열린 세션 1개), 활성 구간 `record_session_interval`, 샘플 `(session, seq)` 기본키. 샘플은 정확도 50m 이하이고 활성 구간 안에서 측정된 것만 인정, 같은 칸에서 인정 샘플 2개가 되면 칸을 켠다(명세 6.6 실험값의 시작점). 재전송·일시정지 중 샘플은 칸을 만들지 않는다.
- 앱 세션: 포그라운드 위치 서비스(30초·15m) → Room `record_sample` → WorkManager(네트워크 조건, 지수 재시도)로 전송, 서버 응답 후에만 삭제. 화면과 업로더는 앱 전역 `AuthApiClient` 하나를 공유해 refresh token 회전 경쟁을 피한다. 프로세스가 새로 떠서 access token이 없으면 샘플은 기기에 남아 다음 로그인 때 보낸다.
- 카메라 사진은 CameraX 회전값으로 픽셀을 바로 세우고 긴 변 2048px로 줄여 JPEG 85로 올린다(서버는 EXIF 회전을 하지 않는다).

## 변경

- 백엔드: V12 `record_entry`, `user_cell`, `record_session`, `record_session_interval`, `record_session_sample`; `RecordCells`, `RecordPhotoStorage`, `RecordService`, `RecordSessionService`, `RecordController`, `RecordException`; `TripCoverStorage` 영역 생성자; `ApiErrorHandler`.
- 앱: `record/`(Camera·Compose 화면, ViewModel, 위치 서비스, Room, 업로드 워커, 세션 저장), 메인 셸 카메라 버튼, 홈 CELL 수·나의 지도·CELL 시트, 여행 상세 기록 카드, `StogMap` 육각형·원형 사진 표시, `StogApplication` 전역 API 클라이언트, `AuthApiClient` 공용 인증 요청·multipart.

## 증거

- `assembleDebug` 성공. 백엔드 `InstagramLinkTest`·`TripCoverStorageTest`·`TripCoverRecoveryTest`·`TripProductControllerTest` 18개 통과. `TripCover*PostgresIntegration/MultipartHttpIntegration` 12개는 `STOG_TEST_JDBC_URL` 미설정으로 컨텍스트 로드 실패(NOT_RUN, 기존 Postgres 게이트).
- 로컬 API: 경복궁 사진 저장 → 칸 활성(cell_count 1), 같은 칸 두 번째 사진 → 활성 아님, 같은 request_id 재전송 → 같은 기록(200), 정확도 800m → 422, 비로그인 사진 → 401. 세션: 남산 샘플 2개 → 칸 활성, 같은 seq 재전송·일시정지 중 샘플 → 인정 0.
- 에뮬레이터(Pixel_8): 카메라 버튼 → 촬영 → 위치 → 작성 → "새 CELL을 채웠어요"; 홈 CELL 수·나의 지도 육각형·원형 사진·CELL 시트(사진·메모·현지 시각); 여행 상세 기록 시작 → 위치 4회 이동(DDP) → WorkManager 전송 → CELL 2→3; 일시정지/다시 시작/종료 → 서버 세션 종료(204)·서비스 중지. 캡처 `.omo/artifacts/place-data-001/app-record-compose.png`, `app-home-my-map.png`, `app-cell-sheet.png`.
- 고친 결함: 지도 사진 RGB_565로 인한 종료(ARGB_8888 변환), 저장 후 저장 버튼 활성 유지, 필드 초기화 전방 참조.
- NOT_RUN: 실기기의 화면 잠금 전후 기록 유지·배터리, API 23/37, 백엔드 Postgres 게이트.
- 한계: 낮은 줌에서 육각형(지름 약 130m)이 점처럼 작고 원형 사진이 칸보다 크다. 방문 판정 기준값(50m·2샘플)은 실측 전 시작값이다.
