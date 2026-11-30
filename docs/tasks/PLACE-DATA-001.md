# PLACE-DATA-001: 장소 데이터 평가와 설계 후 적재

## 1. 식별과 상태

| 항목 | 값 |
| --- | --- |
| 상태 | SEMAS 적재 LOCAL VERIFIED (2026-11-21). 다음: TourAPI 적재 |
| 선행 | [MVP-TRIP-004](MVP-TRIP-004.md) SEMAS 가져오기, [MVP-TRIP-005](MVP-TRIP-005.md) R3c 검색 |
| 후속 | R3c acceptance 7(실데이터 sample + EXPLAIN)은 이 TASK의 적재 뒤에 실행 |
| 참고 | `.omo/stog-wiki/place-data-plan.md` (제안 기록) |

## 2. 목적과 현재 근거

- 개발 DB `stog_backend_dev`의 `stog_app.place`는 비어 있다. 검색·지도·상세·이미지·Instagram 대조·향후 AI 일정이 모두 장소 데이터에 의존한다.
- 현재 SEMAS 가져오기는 V6 `place` 열에 맞춰 지점명, 업종 대·중분류 코드, 시군구·행정동 코드를 버리고, 장소 하나에 출처 하나만 기록한다. 그대로 275만 건을 넣으면 업종 변환·지역 필터·출처 간 연결을 바꿀 때 전체를 다시 처리해야 한다.
- 목표(2026-11-21 사용자): 필요한 기능이 원활하게 동작하면 된다. 평가와 설계는 그 기능에 필요한 만큼만 하고 미래 대비 설계는 하지 않는다.
- 2026-11-21 사용자 판단: 바로 적재하지 않고, 데이터가 사용 목적을 충족하는지 평가하고 보완 데이터와 정제 규칙을 정한 뒤 논리 → 물리 설계 순서로 진행한다.

## 3. 범위

포함:
1. 데이터 평가: 원본 파일만 읽는 프로파일링(빈 값, 업종 분포, 중복, 좌표, 지점명 패턴), 대표 검색어 적합성.
2. 요구와 보완: 검색, 주변·지도, 상세, 이미지, Instagram 대조, AI 일정 입력별 필요 필드와 부족 필드의 보완 후보.
3. 논리 설계: 대표 장소와 출처 원본의 관계, 같은 장소 판단 규칙, 이미지, 업종 변환표, 지역 코드.
4. 물리 설계: PostGIS 여부, 인덱스, 새 additive migration(V9 이후).
5. 정제 규칙을 반영한 `stog_backend_dev` 적재와 R3c 실데이터 검증.

제외: AI 일정 기능 구현, 벡터 DB, 외부 API 실시간 연동 구현(설계에서 필드만 반영), 적용된 V1~V8 수정, `stog`·`stog_canonical_dev` 등 다른 DB 변경.

## 4. 결정

### 확정

- 원본 파일은 저장소 밖 `C:/STOG/data/place-sources/`에 둔다(2026-11-21 복원).
- 적재 대상은 `stog_backend_dev`의 `stog_app` 스키마다. `stog`, `stog_canonical_dev`는 이전 프로젝트 DB로 참고만 한다.
- 데이터 평가와 설계가 끝나기 전에는 대량 적재하지 않는다.
- 2026-11-21 사용자 선택: 소상공인은 음식·숙박·예술·스포츠·소매 대분류만 적재(약 166만). 소상공인 적재 뒤 TourAPI로 주요 관광지·설명·이미지를 바로 채운다. PostGIS를 `stog_backend_dev`와 `stog_backend_test`에 설치한다. 출처 간 병합은 지금 만들지 않는다. `Run-PostgresIntegration.ps1`의 임시 role public USAGE 변경을 승인한다.

### 제안 또는 미결정

- 데이터 차수(1차 소상공인, 2차 TourAPI·관광사진, 3차 카카오)는 위키 제안 상태다. 2단계 결과로 확정을 요청한다.
- AI 입력은 별도 저장소 없이 장소 테이블에서 만드는 요약 형태로 제안한다. 필드만 논리 설계에 반영한다.

## 4a. 평가 결과 (2026-11-21, 원본만 읽음, DB 쓰기 없음)

집계 파일: `.omo/artifacts/place-data-001/semas-20260930-profile.json`, `tourist-standard-profile.json`.

**소상공인 20260930판**
- 16개 파일, 2,753,778행, 39열. 상가업소번호 중복 0, 좌표 누락·범위 밖 0.
- 빈 값: 지점명 90.6%, 건물명 64.3%, 층정보 49.9%. 상호명·업종·시도·시군구·도로명주소·좌표는 거의 비지 않는다.
- 업종 대분류 10개, 중분류 75개, 소분류 247개. 여행과 무관한 업종(부동산 100,598, 경영 컨설팅을 포함한 과학·기술 295,988, 교육 185,318, 수리·개인 329,283 등)이 많다. 음식·숙박·예술·스포츠 합계는 1,013,815행이다.
- 설명, 영업시간, 이미지, 폐업 여부 열은 없다.
- 검색어: 카페 업종 119,065, 상호명 포함 스타벅스 2,266 / 올리브영 1,626 / 성심당 20. 상가 검색에는 충분하다.
- 관광지 상호 완전일치: 경복궁·에버랜드만 있다. `경복궁`은 같은 이름의 식당일 가능성이 크다. 남산서울타워·불국사·성산일출봉·전주한옥마을은 없다.

**전국관광지정보 표준데이터**
- 897행(관광지 877, 관광단지 20), 고유 이름 860, CP949. 법적 지정 관광지 목록이라 경복궁·남산서울타워·불국사·성산일출봉·전주한옥마을이 없다.
- 관광지소개는 있으나 고유번호와 이미지가 없다. 주요 관광지 검색용으로 부족하다.

**DB**: `stog_backend_dev`에 pg_trgm 1.6 설치됨, PostGIS 3.6.2는 설치 가능하나 미설치.

## 4b. 기능별 필드 요구와 보완 (제안)

| 기능 | 필요한 필드 | 소상공인 | 부족분 보완 |
| --- | --- | --- | --- |
| 이름 검색 | 이름, 지점명, 업종 | 충족(지점명 분리 필요) | 주요 관광지는 TourAPI |
| 주변·지도 | 좌표, 공간 인덱스 | 충족 | PostGIS 또는 좌표 범위 인덱스 |
| 업종 필터 | STOG 공통 업종 | 소분류 코드로 변환 가능 | 변환표 작성 |
| 지역 필터 | 시도·시군구 코드 | 원본에 있음(현재 적재 시 버림) | 열 추가 |
| 상세 | 주소, 설명, 영업시간 | 주소만 | TourAPI(관광지 설명·일부 영업시간) |
| 이미지 | 대표 이미지 URL과 출처 | 없음 | TourAPI·관광사진, 업종 기본 이미지, 카카오 이미지 검색(3차) |
| Instagram 대조 | 이름, 지점명, 주소, 좌표 | 충족 | - |
| AI 일정 입력 | id, 이름, 공통 업종, 좌표, 지역, 짧은 설명 | 설명 없음 | 장소 테이블에서 바로 만든다. 별도 저장소 없음 |
| 폐업 반영 | 영업 상태 | 없음(분기 갱신 시 없어진 업소로 추정) | 다음 분기 재적재 때 결정 |

## 4c. 논리 설계 (제안, 승인 전)

- **place**: 기존 V6 테이블을 유지하고 열을 추가한다. 추가 열은 지점명, 원본 업종 코드(대·중·소), STOG 공통 업종, 시도·시군구 코드와 시군구명, 대표 이미지 참조, 원본 기준일이다. 출처 식별은 기존 `(source_type, source_key)`를 그대로 쓴다.
- **출처 간 병합은 하지 않는다.** 소상공인(상가)과 TourAPI(관광지)는 대부분 격치지 않아, 각 기록을 별도 Place로 둔다. 격치는 음식점 중복이 검색에서 실제 문제로 보이면 그때 연결 테이블을 추가한다.
- **place_image** (TourAPI 단계에서 추가): place_id, 원본 URL, 썸네일 URL, 출처, 공공누리 유형, 확인 시각. 파일은 저장하지 않는다. 이미지가 없는 장소는 앱이 업종 기본 이미지를 보여 준다.
- **업종 변환표**: 소분류 247개를 STOG 공통 업종 10개 안팎으로 묶는 고정 표. 코드에 둔다.
- **적재 범위**: 여행과 무관한 업종은 적재하지 않는다(결정 필요).

## 4d. 물리 설계 (2026-11-21)

- PostGIS 3.6.2를 `stog_backend_dev`와 `stog_backend_test`의 `public`에 설치했다(postgres, `CREATE EXTENSION IF NOT EXISTS postgis SCHEMA public`). migration은 확장을 만들지 않는다.
- `V9__place_catalog_enrichment.sql`(additive): `place`에 `branch_name`, `source_category_code`(소분류 코드), `stog_category`, `sido_code`, `sigungu_code`, `sigungu_name`, `source_snapshot`, 그리고 위도·경도에서 계산되는 `location public.geography(Point,4326)` 저장 생성 열을 추가한다. 인덱스는 `location` GiST, `stog_category`, `sigungu_code`.
- STOG 공통 업종은 소수의 고정 코드(예: FOOD, CAFE, BAR, STAY, CULTURE, ACTIVITY, SHOPPING, CONVENIENCE)로 두고 중분류·소분류 코드에서 Java 변환표로 계산한다.
- SEMAS importer는 대분류 음식·소매·예술·스포츠·숙박만 받고 나머지는 오류가 아닌 제외 건수로 집계한다. 이미지 테이블은 TourAPI 단계에서 추가한다.

## 5. 변경 경로와 영향

- 1~2단계: 문서와 `.omo/artifacts/place-data-001/`의 집계 결과만 만든다. DB와 코드 변경 없음.
- 3~4단계: 설계 문서, 이후 승인 시 `backend/` migration과 importer 변경.
- 5단계: `stog_backend_dev` 쓰기. 시작 전에 사용자 승인을 받는다.

## 6. 계약과 실패 동작

설계 단계에서 정한다.

## 7. 수용 기준과 검증 계획

1. 프로파일링 결과가 원본별 행 수, 열별 빈 값 비율, 업종·지역 분포, 중복 키, 좌표 범위 오류를 숫자로 담는다.
2. 사용 목적별 필드 요구표에 충족/부족/보완 후보가 표시된다.
3. 논리 설계와 물리 설계가 이 문서 또는 연결 문서에 있고 사용자가 승인한다.
4. 적재 후 행 수와 거부 건수가 보고되고, R3c 대표 검색어 결과와 `EXPLAIN (ANALYZE, BUFFERS)`가 기록된다.

## 8. 실제 증거 (2026-11-21)

- 프로파일링: `.omo/artifacts/place-data-001/semas-20260930-profile.json`, `tourist-standard-profile.json` (원본만 읽음).
- PostGIS 3.6.2: `stog_backend_dev`, `stog_backend_test`의 `public`에 설치(postgres).
- 백엔드 전체 게이트: `Run-PostgresIntegration.ps1 -ArtifactSubdirectory place-data-001-v9` 1차 155개 중 1 실패(`stogCategory` null 코드 NPE) → 수정 후 재실행 155/155 PASS, BUILD SUCCESSFUL. 로그 `.omo/artifacts/place-data-001-v9-gate.log`.
- 개발 DB 적재: `.omo/local/ops/Load-Semas20260930.ps1`(로컬 전용). Flyway 7→9 적용. TEMP를 적재 동안만 부여 후 회수(`TEMP=f` 확인). 결과 `{"result":"PASS","snapshot":"20260930","files":16,"rows":1663282,"excluded":1090496,"inserted":1663282,"updated":0}`, STOG 업종 8종, location 1,663,282/1,663,282. 로그 `.omo/artifacts/place-data-001/dev-load.log`. 첫 시도는 한글 ZIP 경로 인코딩으로 가져오기 전 실패했고 파일명을 `SEMAS_store_20260930.zip`으로 바꿔 재실행했다.
- R3c 실데이터 검색(`EXPLAIN (ANALYZE, BUFFERS)`, 서비스 SQL과 같은 형태, 한도 21): 스타벅스 43.0ms, 카페 103.3ms(2글자라 유사도·trigram 인덱스 미사용), 성심당 11.5ms, 스타박스 22.7ms, "해운대 횟집" 10.4ms. 3글자 이상은 `place_normalized_name_trgm_idx` 사용. 계획 파일 `.omo/artifacts/place-data-001/explain-*.txt`.
- 관찰된 품질 한계(후속): 같은 이름 동점은 UUID 순이라 지역이 무작위로 섞인다. 여러 단어 검색("해운대 횟집")은 단어별로 나눠 맞추지 않는다. 위치 기반 정렬은 지도 작업과 함께 다룬다.
- 2026-11-26 검색 순위 V2·커서 V3(MVP-TRIP-005 §3a): 같은 점수는 여행 업종 순위(FOOD·CAFE > BAR·STAY·CULTURE·ACTIVITY > SHOPPING > CONVENIENCE·NULL)로 정렬하고, 2~3단어 검색은 단어별로 지역(시군구·시도 접두)·소분류·이름 조건을 모두 만족하는 행을 새 class 3으로 올린다. V10 없음(기존 `place_sigungu_code_idx`·trigram GIN 사용).
  - 개발 DB `EXPLAIN (ANALYZE, BUFFERS)`(읽기 전용, 한도 21): 해운대 횟집 50.4ms(1위 횟집 업종, 전부 부산 해운대구), 성심당 9.6ms(대전 빵/도넛 2건이 시계/귀금속보다 먼저), 부산 돼지국밥 55.2ms, 제주 흑돼지 23.2ms, 전주 비빔밥 15.1ms, 맘스터치 해운대 19.5ms, 강남 카페 277.1ms, 서울 카페 670.9ms. 계획 `.omo/artifacts/place-data-001/explain-v3-a.txt`, `explain-v3-b.txt`. 지역·업종 어휘 최초 적재는 약 1.1초(지역 334ms + 업종 788ms)이며 프로세스당 한 번, 재시작 시 다시 읽는다.
  - 게이트 `Run-PostgresIntegration.ps1 -ArtifactSubdirectory place-search-v3`: 1차(00:38)는 테스트 시작 중 Windows 커밋 메모리 부족으로 Gradle daemon과 테스트 JVM이 native malloc 실패, 테스트 미실행(gradleExit 1, 증거 `.omo/artifacts/place-search-v3-crash-0038/`). 2차는 이번 실행에만 `JAVA_TOOL_OPTIONS=-XX:TieredStopAtLevel=1`(C2 JIT 끔)을 주어 재실행: gradleExit 0, BUILD SUCCESSFUL, `backend/build/test-results` XML 22개 suite 158/158 PASS(실패·오류·건너뜀 0, 2026-11-25T15:45:39Z~15:47:10Z). 로그 `.omo/artifacts/place-search-v3-gate.log`.
- NOT_RUN: Android에서 실제 검색 화면 확인, TourAPI 적재.

- 검색 품질 평가(2026-11-26, 고정 검색어 12개 × 상위 10개, 판정 규칙은 `search-eval-*.json`): 개선 전 SQL 45/120 → 개선 후 실제 API 103/120. 여러 단어 6종(해운대 횟집, 강남 카페, 부산 돼지국밥, 제주 흑돼지, 전주 비빔밥, 맘스터치 해운대) 0~2/10 → 10/10. 성심당은 상위 2개가 빵집으로 바뀜(3/10, 판정 대상 빵집 수 한계). 홍대 술집 0/10(동네 별칭 미지원). API 응답 18~546ms, 카페 1,018ms(두 글자, 인덱스 미사용).
- 앱 확인(Pixel_8 emulator-5554, 로컬 백엔드 + adb reverse): 로그인 → 홈 → 장소 찾기 → "GS25" 검색 결과 표시까지 확인. 캡처 `.omo/artifacts/place-data-001/app-search-gs25.png`. 상세 화면 확인은 다른 앱이 포그라운드로 올라와 중단(NOT_RUN). adb는 한글 입력이 안 돼 한글 검색어는 API로만 확인.
- 개발 DB에 평가용 계정 2개(`stogeval*`, `stogqa*`)를 만들었다.

- 2026-11-29 TourAPI 단계(사용자 진행 지시). 적재 전 근거: 개발 DB 이미지 0건·설명 0건, 대표 관광지 10곳 중 9곳이 관광지 행 없음(같은 이름 상가만 검색).
  - V10: `stog_category`에 `ATTRACTION` 추가, `place_image`(place당 대표 1개, URL·공공누리 코드·확인 시각, 파일 미저장, https만).
  - `TourApiPlaceImportCommand`/`TourApiPlaceImporter`(gradle `importTourApiPlaces`): KorService2 `areaBasedList2` 유형 12·14·28만, 별도 Place(`TOURAPI_KOR`), 출처 간 병합 없음. 시도·시군구는 법정동 코드(`lDongRegnCd`+`lDongSignguCd`)로 SEMAS 이름을 재사용하고 없으면 주소에서 추출. 검색 키는 `[…]` 주석을 버린다. 키는 사용자 환경변수 `TOURAPI_SERVICE_KEY`(인코딩 키면 디코딩).
  - 개발 DB 적재(`.omo/local/ops/Load-TourApi.ps1`): Flyway 9→10, API 호출 20회, 19,061건 중 19,051 적재(좌표·주소 없는 10건 제외), 이미지 17,818. 재실행은 19,051 update로 멱등. 로그 `.omo/artifacts/place-data-001/tourapi-load*.log`.
  - 순위: 같은 점수에서 ATTRACTION을 단독 1순위로(커서 category_rank 0~4), `PlaceCursorCodecTest` 5/5 PASS.
  - API 재측정(로컬 백엔드, 상위 3): 성산일출봉·경복궁·해운대해수욕장·광안리해수욕장·남이섬 1위 관광지(이미지 있음), 롯데월드 2위. 불국사·감천문화마을·전주한옥마을은 TourAPI 이름이 지역 접두어(경주 불국사, 부산 감천문화마을, 전북 전주 한옥마을)라 포함 일치 class로 밀리고, N서울타워는 `남산서울타워`로만 있다. 응답 7~41ms.
  - 앱(Pixel_8 emulator-5554, 로컬 백엔드 + adb reverse): "DMZ" 검색에서 이미지 있는 행은 TourAPI 사진, 없는 행은 빈 칸 없이 표시, 지역은 시군구까지. 캐프처 `.omo/artifacts/place-data-001/app-search-dmz-tourapi.png`. 상세 화면 이미지는 NOT_RUN.
  - NOT_RUN/한계: 백엔드 전체 Postgres 게이트, 설명(overview는 장소마다 호출 필요해 개발계정 한도를 넘음). 기존 `ConfiguredAuthUiTest`가 없는 id(`auth_signup_mode`)를 참조해 androidTest 컴파일이 실패한다(이번 변경 전부터).

## 9. 검토, blocker, 복구

- 5단계는 사용자 승인 전 실행하지 않는다.

## 10. 완료와 인계

진행 중.
## PLACE-DATA-002 TourAPI 유형 확장·검색 순위·사진 대체 (2026-11-30)

- 승인: 2026-11-30 사용자 결정(TourAPI 미적재 유형 → 검색 순위 → 인스타 미등록 장소 추가 → 사진 대체). 사진은 TourAPI 사진, 없으면 인스타 게시물 첫 장 썸네일.
- TourAPI: 음식점(39)·숙박(32)·쇼핑(38)·축제/행사(15) 추가. 음식점·숙박·쇼핑은 같은 이름의 SEMAS 가게가 150m 안에 하나뿐이면 새 행을 만들지 않고 그 가게에 사진만 붙인다(중복 방지). TourAPI 이름의 앞쪽 지역 약칭(경주, 전북 전주 등)은 검색 키에서 뺀다. 결과(개발 DB): TourAPI 39,837곳, SEMAS 가게에 사진 8,685곳, 이미지 17,818 → 41,936, 전체 장소 1,703,120. 스크립트 `.omo/local/ops/Load-TourApi.ps1 -SkipMigrate`(서버를 끄지 않고 적재, 재실행 멱등).
- 순위: 글자 일치 등급을 다시 나눔(관광지·문화시설·레포츠 TourAPI는 이름이 같거나 앞부분 일치면 1등급, 포함이면 같은 이름 가게와 같은 2등급), 같은 등급에서 사진 있는 곳 먼저. 커서 RANKING_VERSION 3. 측정(로컬 API, 상위 5): 불국사·경주 불국사·경복궁·전주 한옥마을 1위가 대표 관광지, 해운대는 사진 있는 관광지 5곳(해운대해수욕장 4위), 성심당은 대전 성심당 빵집 1위.
- 사진 대체: 검색·상세 image_url = 카탈로그 사진 → 사용자 추가 장소의 인스타 썸네일(`/api/places/{id}/photo`) → 그 장소가 달린 최신 공개 게시물 사진. 앱은 `/api/` 경로를 로그인 세션으로 받는다. 업종별 기본 이미지는 706244c "사진 없는 장소 빈 칸 제거" 결정과 충돌해 넣지 않았다.
- 테스트: `PlaceCursorCodecTest`(새 등급·버전으로 갱신)·`PlaceCatalogController*`·`InstagramLink*`·`SemasPlaceImporterTest` 통과. NOT_RUN: 공개 게시물 사진 대체(조건에 맞는 개발 데이터 없음), Postgres 게이트.
