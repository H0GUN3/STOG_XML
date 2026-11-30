# TRIP-ALBUM-001 여행 구성원 공유 사진첩

상태: IMPLEMENTED (2026-11-30 사용자 승인). 여행 상세의 '여행 사진 게시하기' 버튼을 구성원 전용 공유 사진첩으로 바꾼다.

## 범위

- 여행 구성원만 보는 사진첩: 올리기(한 번에 최대 20장), 격자 보기, 크게 보기, 기기에 저장(Pictures/STOG), 본인이 올린 사진 삭제.
- 서버는 사진을 긴 변 2048px JPEG로 다시 인코딩해 저장한다(원본 화질 보존 아님). 여행당 500장 상한.
- 제외: 발견 피드 게시(기존 게시 화면 유지), 다른 구성원 사진 삭제, 원본 화질 보관, 동영상.

## 계약

- `GET /api/trips/{trip_id}/photos`: 구성원만, 최신순.
- `POST /api/trips/{trip_id}/photos`: multipart `image` + `photo`(`request_id`), 같은 `request_id`는 같은 결과를 돌려준다.
- `GET /api/trips/{trip_id}/photos/{photo_id}?thumbnail=`: 구성원만 파일 접근.
- `DELETE /api/trips/{trip_id}/photos/{photo_id}`: 올린 사람만.
- 비구성원은 404, 미인증은 401. 저장소 영역 `trip-photos`.
- 스키마: `V20__trip_photo.sql` (`trip_photo`).

## 변경 경로

- 서버: `TripPhotoController`, `TripPhotoService`, `V20__trip_photo.sql`.
- 앱: `trip/TripPhotosFragment`, `trip/TripPhotosViewModel`, 여행 상세 버튼 연결.

## 증거 (2026-11-30)

- 개발 DB V20 적용, 공개 서버 재시작 후 API 확인: 올리기 201, 목록, 파일 조회, 미인증 401, 비구성원 404, 삭제 204.
- 에뮬레이터(Pixel_8)와 실기기에 APK 설치.
- NOT_RUN: 화면 조작 전체, 다른 구성원 계정 시점, Android 9 이하 저장 권한, Postgres 통합 테스트.

## 남은 것

- 기록으로 TRIP 게시하던 `PostComposeFragment.forTrip` 경로는 진입점이 없어졌다. 삭제 여부는 사용자 결정 대기.
