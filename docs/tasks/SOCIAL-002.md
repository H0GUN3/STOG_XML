# SOCIAL-002 게시물 수정·신고, 사용자 차단·팔로우, 일정 드래그·삭제

상태: IN_PROGRESS (2026-11-30 사용자 착수 지시: "일정 드래그 정렬·항목 삭제 버튼 - 게시물 수정·신고·차단, 팔로우, 기능 구현 진행하자." SOCIAL-001에서 제외했던 게시물 수정·신고·차단과 팔로우를 이 지시로 범위에 넣는다.)

## 범위

- 게시물 수정: 작성자가 문구(caption)만 고친다. 사진·장소·종류는 바꾸지 않는다.
- 게시물 신고: 다른 사람 게시물을 사유와 함께 신고한다. 신고한 사람에게는 그 게시물이 더는 보이지 않는다. 운영자 처리 화면은 범위 밖이다(신고는 DB에 남는다).
- 사용자 차단: 차단 관계(어느 쪽이든)인 두 사람은 서로의 게시물·댓글을 보지 못하고, 좋아요·댓글·팔로우·알림이 생기지 않는다. 차단하면 서로의 팔로우가 풀린다.
- 팔로우: 다른 사용자를 팔로우·취소한다. 프로필에 팔로워·팔로잉 수를 보여 주고, 팔로우당하면 알림이 간다. 피드 정렬은 바꾸지 않는다.
- 일정: 같은 날 안에서 끌어서 순서를 바꾸고, 바구니·일정 항목을 지운다(기존 `PUT .../placement`, `DELETE /api/trips/{trip_id}/trip-items/{item_id}` 사용, 서버 변경 없음).

## 제외

운영자 신고 처리·제재, 팔로잉 전용 피드, 비공개 계정, 차단 목록 화면(프로필에서 차단 해제), 레벨·EXP, 푸시 알림.

## DB (V16)

- `post.edited_at TIMESTAMPTZ NULL`
- `user_follow(follower_user_id, followee_user_id, created_at)`: 기본키 두 열, 자기 자신 금지, 사용자 삭제 시 함께 삭제.
- `user_block(blocker_user_id, blocked_user_id, created_at)`: 같은 형태.
- `post_report(id, post_id, reporter_user_id, reason, detail, created_at)`: `(post_id, reporter_user_id)` 유일, reason은 `SPAM|ABUSE|INAPPROPRIATE|OTHER`, detail 0~500자.
- `notification.type`에 `USER_FOLLOWED` 추가(post·comment·trip 모두 NULL).

## API 계약 (JSON snake_case, 모두 인증 필요, 오류는 기존 `{"error":{"code","message"}}`)

- `PATCH /api/posts/{post_id}` body `{"caption": 0~2000자}`(빈 문자열 = 문구 삭제) → Post. 작성자가 아니면 404 `POST_NOT_FOUND`. Post 객체에 `"edited": true|false` 추가.
- `POST /api/posts/{post_id}/reports` body `{"reason":"SPAM|ABUSE|INAPPROPRIATE|OTHER","detail"?:0~500자}` → 204. 같은 사람이 다시 신고해도 204(처음 신고 유지). 자기 게시물은 400 `INVALID_REQUEST`. 신고 뒤 그 게시물은 신고자의 피드·목록·단건 조회에서 빠진다(단건은 404).
- `PUT /api/users/{user_id}/block`, `DELETE /api/users/{user_id}/block` → 204(멱등). 자기 자신 400. 없는 사용자 404 `USER_NOT_FOUND`.
- 차단 효과: 차단 관계 상대의 게시물은 피드·사용자 게시물·좋아요한 게시물에서 빠지고 단건 조회는 404, 그 게시물에 좋아요·댓글은 404, 댓글 목록에서 상대 댓글은 빠진다. 상대가 만든 알림은 목록에서 빠지고 새로 만들어지지 않는다.
- `PUT /api/users/{user_id}/follow`, `DELETE /api/users/{user_id}/follow` → `{"following":bool,"follower_count":n}`(멱등). 자기 자신 400, 차단 관계면 404 `USER_NOT_FOUND`. 팔로우 알림은 같은 사람 쌍에 하나만 둔다.
- 프로필 응답에 `follower_count`, `following_count`, `is_following`(내가 팔로우 중), `is_blocked`(내가 차단함) 추가. 상대가 나를 차단했으면 프로필은 404 `USER_NOT_FOUND`. 내가 차단한 사용자의 프로필은 보이되(`is_blocked=true`) 게시물 목록은 비어 있다.
- 알림 `type`에 `USER_FOLLOWED`(actor만 있음).
- 게시물 사진(`GET /api/posts/{post_id}/photos/{index}`)도 신고·차단으로 가려진 보는 사람에게는 404.

## 앱 변경

- 발견 게시물 카드(실제·샘플 같은 배치): 위에 프로필 사진·이름(아래 줄에 장소·날짜, 수정되면 "· 수정됨"), 가운데 사진, 사진 아래 문구, 맨 아래 좋아요·댓글·저장. 장소 이름은 사진 위가 아니라 머리줄로 옮겼다.
- 게시물 ⋮: 내 글은 수정·삭제, 남의 글은 신고(사유 4개)·차단.
- 다른 사용자 프로필: 팔로우/팔로잉 버튼, 팔로워·팔로잉 수, ⋮에서 차단·차단 해제, 차단 중이면 안내 문구와 차단 해제 버튼. 2026-11-30 사용자 지시 "프로필에서 좋아요는 빼자."로 프로필의 좋아요 수는 뺐다.
- 알림: "○○님이 회원님을 팔로우해요."(누르면 그 사람 프로필).
- 일정: 같은 날 안에서 손잡이를 끌어 순서 변경(화면 낭독기용 위로/아래로 동작 유지, ↑↓ 버튼은 제거), 바구니·일정 행의 휴지통 버튼(확인 후 삭제). 같은 여행을 다시 불러올 때 화면을 비우지 않아 편집 뒤 스크롤이 유지된다.

## 증거 (2026-11-30)

상태: IMPLEMENTED, 백엔드 단위·컨트롤러 테스트 VERIFIED, 개발 DB V16 적용 VERIFIED, 에뮬레이터 흐름 VERIFIED(Pixel_8, 공개 모드 서버).

- 백엔드: `V16__social_moderation.sql`, `PostService`·`PostController`·`ProfileService`·`ProfileController`·`NotificationService`, `SocialControllerTest`·`SocialServiceTest`. `gradlew -p backend test --tests "*SocialControllerTest" --tests "*SocialServiceTest"` 22개 통과, `bootJar` 성공. Postgres 통합 테스트는 `STOG_TEST_JDBC_URL` 없음으로 NOT_RUN(새 기능의 DB 통합 테스트도 아직 없음).
- 서버 재시작 로그: "Migrating schema stog_app to version 16 - social moderation", "Successfully applied 1 migration ... v16".
- 에뮬레이터(시험 계정 `test` + 초대로 만든 시험 계정 `stogsocial01`): 실제 게시물이 샘플과 같은 배치로 표시, 좋아요 0→1, 팔로우 0→1과 상대에게 `USER_FOLLOWED`·`POST_LIKED` 알림, 차단 시 팔로우 해제·안내·게시물이 피드와 프로필 그리드에서 사라짐, 차단 해제, 내 글 문구 수정과 "· 수정됨", 남의 글 신고 후 피드에서 사라지고 단건·사진 조회 404(작성자는 200). 일정 끌어서 1·2번 교환(서버 저장 확인, 스크롤 유지), 휴지통으로 일정 항목 삭제.
- 남은 것: 차단·신고된 항목이 게시물·프로필의 좋아요·댓글 수에는 계속 포함됨, 신고 운영자 처리 화면 없음, 다른 날로 끌어 옮기기는 없음(바구니로 보낸 뒤 다시 넣기), 새 기능 Postgres 통합 테스트 없음.
