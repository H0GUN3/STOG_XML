# PUBLIC-SERVER-001 시험 서버 공개 (초대 전용)

상태: IMPLEMENTED, 외부 API VERIFIED (2026-11-30). 초대 페이지 도메인은 DNS 레코드 대기.

## 범위와 결정
- 사용자 결정(2026-11-29): 도메인 `genn.club`(Cloudflare Free)을 서버 공개 승인으로 본다. 서버 `api.genn.club`, 초대 페이지 `invite.genn.club/join`. 시험 단계라 가입은 막고 초대받은 사람만 쓴다.
- 서버는 개발 PC의 127.0.0.1:8080 그대로이고 Cloudflare Named Tunnel(`cloudflared`, 무료)이 `api.genn.club`을 연결한다. PC와 터널이 켜져 있을 때만 서비스된다. 이 네트워크는 QUIC(UDP 7844)를 막아 터널은 `protocol: http2`로 연결한다.
- 제한 모드(`STOG_AUTH_RESTRICTED_OWNER_ENABLED=true`) 확장: owner와 `stog_user.invite_admitted_at`이 있는 계정만 로그인·갱신·API 접근을 허용한다. 회원가입과 기존 계정 로그인은 요청에 유효한 `invitation_token`(취소·만료되지 않은 초대, 삭제되지 않은 여행)이 있을 때만 통과하고, 그때 `invite_admitted_at`을 기록한다. 초대 수락(참여)은 기존 참여 API가 그대로 처리한다. 카카오 교환은 화면에서 쓰지 않아 기존 owner/허용 계정만 통과한다.
- owner는 개발 DB의 비밀번호 계정 `test`로 바꿨다(보호된 로컬 설정, 이전 값은 백업).
- 제외: 서버 상시 운영, 결제·과금, 배포 서명, 카카오 초대 가입, 시험 계정 정리.

## 변경
- `V14__invite_admission.sql`: `stog_user.invite_admitted_at`.
- `AuthService`, `AuthController`: signup/login에 선택 필드 `invitation_token`, 접근 허용 규칙.
- 앱: 로그인 전 받은 초대 링크의 토큰을 로그인·가입 요청에 함께 보낸다(`AuthApiClient`, `AuthViewModel`, `MainFragment`). 초대 기본 호스트 `invite.genn.club`, 가입 불가 문구를 초대 안내로 변경.
- 로컬(커밋 제외): `Run-LocalBackend.ps1 -Public`, `~/.cloudflared/config.yml`, `local.properties`의 서버 주소 `https://api.genn.club`.
- 시험 APK(arm64): GitHub Release `invite-test-20261130`. 초대 페이지의 내려받기 링크를 갱신해 Pages에 배포했다.

## 증거
- `bootJar compileTestJava`, `:app:assembleDebug`(arm64 포함) exit 0. V14 적용 로그 확인.
- 로컬 제한 모드: 초대 없는 가입 503, 잘못된 초대 503, 유효한 초대 가입 201 → 여행 목록 200 → 참여 201, 허용 안 된 기존 계정 로그인 401, 같은 계정이 초대와 함께 로그인 200 → 갱신 200, 초대 가입 계정 재로그인 200.
- 외부 `https://api.genn.club`: 잘못된 refresh 401, 초대 없는 가입 503, 초대 가입 계정 로그인 200·여행 목록 200, SSE `/api/trips/{id}/events` 200 `text/event-stream`(약 0.3초).

## NOT_RUN / 남은 것
- `invite.genn.club`: CNAME(`invite` → `stog-invite.pages.dev`, Proxy) 추가 후 Pages 도메인 active. 2026-11-30 외부 확인: `/join` 308 → `/join/` 200(페이지의 APK 링크 `invite-test-20261130`), `/.well-known/assetlinks.json` 200 JSON. 실기기에서 앱 링크 자동 검증과 설치·가입 흐름은 NOT_RUN.
- owner `test` 계정 로그인, 실기기 설치·초대 링크, Postgres 통합 테스트 게이트는 NOT_RUN.
- 검증용 시험 계정 `stogpub*` 3개와 여행 "공개 시험"이 개발 DB에 추가됨(기존 시험 계정 정리 때 함께 삭제).

## 2026-12-01 변경

- 사용자 결정으로 회원가입을 연다. 제한 모드(소유자·초대 계정만)를 끄고 `Run-LocalBackend.ps1`을 `-Public` 없이 실행한다. 초대 링크 주소는 그대로다.
