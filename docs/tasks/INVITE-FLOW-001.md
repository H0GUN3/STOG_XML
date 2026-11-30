# INVITE-FLOW-001 여행 초대 사용 흐름 보완

| 항목 | 내용 |
| --- | --- |
| 상태 | IMPLEMENTED, 에뮬레이터 VERIFIED (2026-11-29) |
| 승인 | 2026-11-29 사용자 질문("초대 눌렀을 때 사용 흐름 고려함?") 뒤 수정·확인 진행 선택 |
| 범위 | 초대 공유 문구, 공유창에서 STOG 제외, 공유받은 초대 문구의 참여 화면 연결, 문구 통째 붙여넣기, 참여 화면 즉시 닫힘 결함, 참여 후 여행 상세 이동 |
| 제외 | 백엔드 공개(친구 휴대폰 로그인), Play 스토어 배포 |

## 문제와 원인

- LINK-IMPORT-001에서 STOG가 텍스트 공유(`ACTION_SEND`)를 받게 되면서, 초대 공유창에 STOG 자신이 보이고, 초대 문구를 STOG로 공유하면 인스타그램 가져오기로 가서 "인스타그램 링크만" 오류가 났다.
- 공유 내용이 `stog://trip-invitations/<토큰>` 한 줄뿐이었다. 메신저는 이 주소를 링크로 인식하지 않는 경우가 많은데 안내가 없었다.
- 참여 화면은 협업 상태가 SUCCESS면 스스로 닫는다. 초대 공유나 이전 참여의 SUCCESS가 남아 있으면 "초대 링크로 참여"를 눌러도 화면이 열리자마자 닫혔다(기존 결함).
- 참여 응답의 `trip_id`를 검증만 하고 버려서, 참여 후 홈으로만 돌아갔다.

## 변경

- 공유 문구: 여행 이름, 링크, "눌리지 않으면 내 여행 → 초대 링크로 참여에 통째로 붙여 넣기", 10분 유효. 공유창에서 STOG 제외(API 24+).
- `InvitationInput`: 문장 속 `stog://trip-invitations/…`를 공백 전까지 골라 기존 검증(쿼리·형식 거절)을 그대로 적용. `MainActivity`: 공유받은 글에 초대 링크가 있으면 참여 흐름으로.
- `TripViewModel.startManualJoin()`으로 직접 열 때 상태 초기화, 참여 성공 시 응답 `trip_id`로 여행 상세 이동.

## 증거

- `InvitationInputTest`(문장 속 링크 추출, 문장 속 위조 쿼리 거절 추가), `testDebugUnitTest`, `assembleDebug` 성공.
- 에뮬레이터(Pixel_8, 로컬 서버): 초대 공유창에 STOG 없음; 로그아웃 상태 링크 → 로그인 → 참여 화면; 앱이 켜진 상태 링크 → 참여 화면; 초대 문구를 STOG로 공유 → 참여 화면; 문구 통째 붙여넣기로 참여(구성원 3명); 링크 참여 후 해당 여행 상세로 이동해 일정 표시; 참여 성공 뒤 "초대 링크로 참여" 다시 열림. 앱 종료 없음.
- NOT_RUN: 실제 카카오톡·문자에서 링크 인식 여부, 메시지 앱에 전달된 문구 화면, 새 구성원 화면의 원격 변경 실시간 반영(기존 구성원 화면은 SCHEDULE-SYNC-001에서 확인).
- 관찰: 초대 발급은 사용자별 횟수 제한(429, retry-after)이 있어 연속 시험 중 걸렸다(정상 보호 동작). 참여 시 plan_version이 올라가므로, 참여 전 버전으로 보낸 일정 변경은 409가 된다(정상).

## https 초대 링크 (2026-11-29 추가, 사용자 승인: Cloudflare, 초대 페이지만 먼저, 시험용 APK는 GitHub Releases)

- 초대 링크: `https://stog-invite.pages.dev/join#<토큰>`. 토큰은 `#` 뒤라 웹 서버(Cloudflare)로 전송되지 않는다. 서버 설정 `stog.invite.link-prefix`(`STOG_INVITE_LINK_PREFIX`), 기본값은 기존 `stog://trip-invitations/`(기존 Postgres 테스트 계약 유지). 로컬 실행에서만 https 앞부분을 지정한다.
- 초대 페이지: `invite-site/`(정적 HTML, Cloudflare Pages 무료 `stog-invite` 프로젝트). `/join`은 앱 열기(`stog://`), 링크 복사, 시험용 APK 내려받기 안내. `/.well-known/assetlinks.json`은 디버그 서명 SHA-256으로 Android 앱 링크를 인증한다(배포 서명 확정 시 교체).
- 앱: `STOG_INVITE_HOST`(기본 `stog-invite.pages.dev`, `stog.invite.host`/`STOG_INVITE_HOST`로 변경) 빌드 설정, `autoVerify` https `/join` 인텐트 필터, `InvitationInput`이 같은 호스트의 `/join#토큰`만 받는다(다른 호스트·쿼리·경로는 거절). 서버 응답 `invite_uri` 검증도 같은 파서로 한다.
- 시험용 APK: `-PstogAbi=arm64-v8a` 디버그 빌드(약 40.6MB, Pages 25MiB 제한 초과로 GitHub Releases `invite-test-20261129` prerelease에 둠).
- 배포 도구: wrangler 4.169는 Pages 명령을 Workers로 넘겨 `pages:write` 권한만으로 실패해서 wrangler 4.40.0으로 Pages API를 직접 사용했다. OAuth 권한은 account:read, user:read, pages:write.

증거: Pages 배포 후 `/join` 200, `assetlinks.json` 200 JSON, APK 200(40,586,801 bytes). 에뮬레이터 `pm get-app-links` → `stog-invite.pages.dev: verified`. 서버가 https 초대 주소 발급(201), 패키지 지정 없이 https 링크 열기 → STOG 바로 실행 → 로그인 → 참여 화면 → 참여 → 해당 여행 상세. `InvitationInputTest`(https 허용, 다른 호스트·쿼리·경로 거절)와 `assembleDebug` 성공.

NOT_RUN: 앱이 없는 실제 휴대폰에서 페이지 → APK 설치 → 참여, 실제 카카오톡에서의 https 링크 동작. 서버가 공개되지 않아 친구 휴대폰에서는 설치 후 로그인이 되지 않는다(백엔드 공개는 별도 결정).
