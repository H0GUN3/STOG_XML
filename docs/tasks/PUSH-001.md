# PUSH-001 폰 푸시 알림 (FCM)

## 범위

- 2026-12-06 사용자 결정: 앱이 꺼져 있어도 폰 알림을 받도록 FCM을 붙인다. 인스타·지도 가져오기 완료(A)와 좋아요·댓글·팔로우·여행 참여 알림(B)을 모두 보낸다. Firebase 프로젝트 `stog-f6461`, 애널리틱스는 끔. FCM은 무료다.
- 새 알림 종류는 만들지 않는다. 앱 안 알림(`notification` 행)이 실제로 생긴 경우에만, 같은 내용을 commit 뒤에 폰으로 보낸다. 차단·자기 알림 규칙은 기존 그대로 따른다.
- 여행 "초대"는 링크로 전달되어 서버가 받는 사람을 모르므로 푸시 대상이 아니다. 초대받은 사람이 참여하면 기존 구성원에게 `TRIP_MEMBER_JOINED`가 간다.

## 설계

- 서버: `push_token`(V29)이 토큰을 등록한 로그인 세션에 묶는다. 보낼 때 세션이 살아 있는 토큰만 고르므로 로그아웃·만료·탈퇴 뒤에는 이전 계정 알림이 그 폰에 가지 않는다. 세션당 토큰 하나, 같은 토큰은 새 계정으로 옮겨진다.
- 서버는 Firebase Admin SDK 없이 서비스 계정 JWT(RFC 7523)로 OAuth 토큰을 받아 FCM HTTP v1에 data 메시지를 보낸다. `google-auth-library` 최신판은 공개되지 않은 의존성을 가리켜 쓰지 않았다. 발송은 commit 뒤 한 개의 백그라운드 스레드에서 하며 실패해도 원래 동작에 영향이 없다. FCM이 `UNREGISTERED`로 답한 토큰은 지운다.
- 앱: `StogPushService`가 data 메시지를 앱 문자열 리소스로 바꿔 알림을 띄운다. 가져오기 완료는 기존 `ImportNotifier`와 같은 알림(job id)으로 띄워 폴링 결과와 겹치지 않는다. 그 밖의 알림을 누르면 알림 화면이 열린다. 로그인 때 토큰을 등록하고 알림 권한(Android 13+)을 요청하며, 기기 세션이 지워지면 토큰을 삭제한다.
- `firebase-messaging`은 minSdk 23을 지키려고 25.1.3을 쓴다(26.x는 minSdk 24). google-services Gradle 플러그인 없이 `FirebaseOptions`로 직접 초기화한다.

## 설정 (값은 저장소 밖)

- 앱: ignored `local.properties`의 `stog.firebase.appId`, `stog.firebase.apiKey`, `stog.firebase.projectId`, `stog.firebase.senderId`(APK에 보이는 식별자, 비밀 아님). 없으면 푸시는 꺼진다.
- 서버: `STOG_FCM_CREDENTIALS_FILE` → `stog.push.credentials-file`. 서비스 계정 키는 `%LOCALAPPDATA%\STOG\local-backend\fcm-service-account.json`에 두고 `.omo/local/ops/Run-LocalBackend.ps1`이 있으면 넘긴다. 비어 있으면 푸시는 꺼지고, 지정했는데 읽을 수 없으면 서버가 시작하지 않는다.

## 증거

- `backend bootJar` exit 0, `SocialServiceTest` exit 0(자기 알림은 DB·푸시 모두 호출 없음).
- `:app:assembleDebug` exit 0.
- 서비스 계정 키로 같은 JWT 방식의 Google OAuth 토큰 발급 200 확인.
- VERIFIED (2026-12-06): 서버 재시작 후 V29 적용(`now at version v29`). S22+(RFCT518QHZD)에서 시스템 알림 수신, 상단 알림 아이콘, 앱 아이콘 배지를 사용자가 직접 확인했다(캡처는 `PLACE_IMPORTED` 알림).
- NOT_RUN: 로그아웃 뒤 미수신.
