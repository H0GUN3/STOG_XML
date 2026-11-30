# SOCIAL-001 프로필·발견 게시물·알림·방문 지역

상태: IN_PROGRESS (2026-11-30 사용자 착수 지시: "발견 탭 피드는 초기 사용자가 없으니 놔두고 그 이후로 다른 사용자들이 올리고 공유할 수 있도록 기능 모두 구현", "사용자 프로필은 기능 만들어서 연결", "알림 기능 만들고, 순차적으로 작업 모두 진행").

## 범위

- 프로필(v1.4 380~396): 프로필 이미지 변경, 이름·소개 수정, 지표(CELL 수·여행 수·받은 좋아요 수·방문 지역 수), 3열 게시물 그리드, 다른 사용자 프로필.
- 발견(v1.4 352~377): 게시물 세 종류(일상 = 본인 STOG 카메라 공개 기록 1장, 여행 사진 = 같은 여행의 본인 공개 기록 여러 장, 일반 = 갤러리 사진), 피드, 좋아요, 좋아요한 게시물, 댓글(바텀시트), 작성자 프로필 이동, 게시물 장소 → 기존 바구니 저장 흐름.
- 기존 샘플 피드는 실제 게시물 뒤에 그대로 둔다(초기 사용자 없음).
- 알림: 앱 안 알림 목록과 읽지 않은 수. 종류는 내 게시물 좋아요, 내 게시물 댓글, 내 여행에 구성원 참여. 푸시(FCM 등 외부 서비스)는 제외.
- 방문 지역: 2026-11-02 사용자 결정 "채운 CELL이 속한 시·군·구 수". CELL 중심에서 가장 가까운(3km 이내) `place.sigungu_code`로 정한다.

## 제외

팔로우(명세에 없음), 레벨·EXP 수치(명세상 밸런싱 후 확정), 푸시 알림, 게시물 신고·차단, 게시물 수정, 공개 지도 마커.

## 불변조건

- 기록 기반 사진은 작성자 본인 소유이며 `visibility = 'PUBLIC'`인 것만 게시할 수 있다. 비공개 기록은 어떤 경로로도 피드·이미지 API에 노출되지 않는다.
- 게시물·좋아요·댓글은 여행 `plan_version`을 바꾸지 않으며 CELL·EXP를 만들지 않는다.
- 생성 요청은 `request_id`로 멱등. 자신에게는 알림을 만들지 않는다. 같은 사람의 같은 게시물 좋아요 알림은 하나만 둔다.
- 모든 API는 기존 인증 필터(제한 모드 포함)를 따른다. 오류는 기존 `{"error":{"code","message"}}` 형식.

## API 계약 (JSON snake_case, 모두 인증 필요)

공통 `author`/`user` 객체: `{"user_id","display_name","has_profile_image"}`.

### 프로필
- `GET /api/me/profile`, `GET /api/users/{user_id}/profile` → `{"user_id","display_name","bio","has_profile_image","cell_count","trip_count","like_count","post_count","region_count","is_me"}`. 없는 사용자 404 `USER_NOT_FOUND`.
- `PATCH /api/me/profile` body `{"display_name"?: 1~40자, "bio"?: 0~150자(빈 문자열 = 삭제)}` → 프로필.
- `PUT /api/me/profile-image` multipart part `image`(JPEG/PNG/WebP, 4MB, 2048px 이하) → 프로필. `DELETE /api/me/profile-image` → 프로필.
- `GET /api/users/{user_id}/profile-image?thumbnail=true|false` → 이미지, 없으면 404.
- 기존 기록 요약 응답(`GET /api/records/summary`)에 `region_count` 추가.

### 게시물
- `POST /api/posts` multipart: part `post`(JSON) `{"request_id","kind":"DAILY|TRIP|GENERAL","caption"?: 0~2000자,"place_id"?,"record_ids"?: [...]}` + part `images`(GENERAL만, 1~10장). DAILY는 record_ids 1개, TRIP은 같은 여행 record_ids 1~10개(게시물 `trip_id`는 그 여행). → 새로 만들면 201, 같은 request_id 재전송은 200, 다른 내용으로 재사용은 409 `REQUEST_ID_REUSED`.
- Post 객체: `{"post_id","author","kind","caption","created_at","place":{"place_id","name"}|null,"photos":[{"index","width","height","latitude"?,"longitude"?}],"like_count","comment_count","liked_by_me"}`.
- `GET /api/posts?cursor&limit(1~30, 기본 20)` 최신순 → `{"posts":[...],"next_cursor"}`.
- `GET /api/users/{user_id}/posts?cursor&limit`, `GET /api/me/liked-posts?cursor&limit`, `GET /api/posts/{post_id}`.
- `GET /api/records?trip_id=` → `{"records":[{"record_id","memo","visibility","captured_at","trip_id"}]}`: 그 여행의 내 기록(최신순 100개), 여행 구성원이 아니면 404 `TRIP_NOT_FOUND`. 앱 여행 사진 게시 화면은 `PUBLIC`만 고르게 하고 비공개는 개수만 알린다.
- `DELETE /api/posts/{post_id}` 작성자만(아니면 404) → 204.
- `GET /api/posts/{post_id}/photos/{index}?thumbnail=true|false` → 이미지.
- `PUT /api/posts/{post_id}/like`, `DELETE /api/posts/{post_id}/like` → `{"like_count","liked_by_me"}` (멱등).
- `GET /api/posts/{post_id}/comments?cursor&limit` 오래된 순 → `{"comments":[{"comment_id","author","body","created_at","can_delete"}],"next_cursor"}`.
- `POST /api/posts/{post_id}/comments` `{"request_id","body": 1~500자}` → 댓글 201/200. `DELETE /api/posts/{post_id}/comments/{comment_id}` 댓글 작성자 또는 게시물 작성자 → 204.

### 알림
- `GET /api/notifications?cursor&limit` 최신순 → `{"notifications":[{"notification_id","type":"POST_LIKED|POST_COMMENTED|TRIP_MEMBER_JOINED","actor","post_id"?,"trip_id"?,"trip_name"?,"comment_preview"?,"created_at","read"}],"next_cursor","unread_count"}`.
- `GET /api/notifications/unread-count` → `{"unread_count"}`.
- `POST /api/notifications/read` → 모두 읽음, `{"unread_count":0}`.

## 증거 (2026-11-30)

상태: IMPLEMENTED, 백엔드 단위·컨트롤러 테스트 VERIFIED, 개발 DB V15 적용 VERIFIED, 앱 화면 흐름 NOT_RUN(사용자 확인 대기).

- 백엔드: `V15__social.sql`(프로필 열, `user_cell.sigungu_code`와 기존 행 채우기, post/post_photo/post_like/post_comment/notification), `ProfileService`, `PostService`, `NotificationService`, `PostController`, `NotificationController`, `SocialImageStorage`, `SocialCursorCodec`, `SocialException`; `RecordService` 새 CELL에 시군구 기록, `/api/records/summary`에 `region_count`; `TripCollaborationService` 참여 시 알림.
- `gradlew -p backend test` (Social·TripSchedule·Record·BasketSave·TripProduct 컨트롤러/서비스 테스트) 48개 통과, 실패·건너뜀 0. `bootJar` 성공. `SocialPostgresIntegrationTest` NOT_RUN(`STOG_TEST_*` 없음, 기존 안전 게이트는 이미 마이그레이션된 스키마를 거부하는 기존 문제).
- 개발 서버 재시작: Flyway "Successfully applied 1 migration ... now at version v15", `https://api.genn.club/api/me` 401(정상, 인증 필요).
- 앱: `PostAdapter`, `PostActions`, `DiscoverFragment`(실제 게시물 + 샘플), `PostListFragment`, `PostComposeFragment`, `AccountFragment`(실제 프로필), `ProfileEditFragment`, `NotificationsFragment`, 종 배지, 기록 저장 후 "발견에 게시하기", 홈 방문 지역 수. `assembleDebug` 성공, Pixel_8 설치·실행 후 크래시 로그 없음.
- 계약과 다른 점: WebP 업로드 400(서버 디코더 JPEG/PNG만, 앱은 항상 JPEG로 변환), 2048px 초과는 축소, 멀티파트 요청 상한 42MB, 사진 `index`는 0부터.
- 2026-11-30 추가: 여행 상세 '여행 사진 게시하기' → `PostComposeFragment.forTrip`(내 공개 기록 썸네일 최대 10장 선택, 선택 순서대로 TRIP 게시), 장소 없는 게시물은 사진 탭 → 위치 버튼으로 그 사진 좌표 지도(`PhotoLocationFragment`, `StogMap.showPoint`). 백엔드 `RecordService.tripRecords`. `assembleDebug`·`bootJar` 성공, 공개 모드 서버 새 jar로 재시작 후 `GET /api/records?trip_id=` 로컬·`api.genn.club` 모두 401(인증 필요, 정상). 화면 흐름 NOT_RUN(형 확인 대기), 새 API 자동 테스트 없음.
- 남은 것: 푸시 알림, 실제 두 계정 간 좋아요·댓글·알림 흐름 확인.
