# AI-RECOMMEND-001 여행 장소 AI 추천 채팅

상태: IMPLEMENTED, 로컬 API VERIFIED (2026-11-30 사용자 승인: "일정 버튼 옆에 AI 추천 버튼을 만들어서 채팅형으로 ... 장소를 5개 추천 ... 담기"). 화면 조작은 NOT_RUN.

## 범위

- 여행 상세 일정 제목 옆 'AI 추천' 버튼 → 채팅 화면. 요청을 보내면 답 한두 문장과 장소 카드 최대 5개(사진·이름·분류·거리·이유·담기).
- 담기는 기존 바구니 저장 경로를 그대로 쓴다(`plan_version`, `request_id`). 카드를 누르면 장소 상세.
- 후속 요청은 최근 대화 6턴을 함께 보내 반영한다. 대화는 서버·기기 어디에도 저장하지 않는다(화면을 닫으면 사라짐).
- 제외: 일정 자동 배치·순서 변경(AI 일정 본 단계), 장소 DB에 없는 장소 추천, 대화 기록 보관.

## 계약

- `POST /api/trips/{trip_id}/recommendations` body `{message(1~300자), history[{role: user|assistant, content(≤600자)}](≤6)}` → `{reply, places[{place_id, name, category, region_label, address, latitude, longitude, image_url, distance_m, reason}]}`.
- 구성원만(아니면 404 `TRIP_NOT_FOUND`). 위치 있는 여행 장소가 없으면 422 `TRIP_HAS_NO_PLACES`. AI 미설정·무응답·읽을 수 없는 답은 503 `AI_UNAVAILABLE`. 사용자별 하루 30회(한국 날짜, 메모리) 초과 시 429 `AI_DAILY_LIMIT`.
- 후보는 서버가 고른다: 여행 장소(일정 우선 최대 8곳) 반경 3km, 분류별 8곳(사진 있는 곳·가까운 곳 우선), 이미 여행에 담긴 장소 제외.
- AI는 후보 키(`c1`…)만 고른다. 후보에 없는 키·중복·5개 초과는 서버가 버리므로 장소 DB에 없는 장소는 응답에 나올 수 없다.
- AI 호출은 LINK-IMPORT-003과 같은 학교 게이트웨이(무료)를 `AiGateway`로 공유한다. 유료 대체 경로 없음.

## 변경 경로

- 서버: `AiGateway`(신규, `CaptionPlaceExtractor`가 이것을 쓰도록 변경), `TripRecommendationService`, `TripRecommendationController`, `PlaceCatalogService`(이미지·지역 표시 식 공유), `TripRecommendationServiceTest`. 스키마 변경 없음.
- 앱: `trip/TripRecommendFragment`, `trip/TripRecommendViewModel`, `AuthApiClient.recommendPlaces`(전용 스레드·읽기 60초, 토큰 갱신은 API 스레드에 위임), 여행 상세 버튼, 레이아웃·문자열.

## 증거 (2026-11-30)

- `gradlew -p backend test --tests "*TripRecommendationServiceTest"` 3개 통과(후보 밖 키·중복 제거, 5개 상한, 읽을 수 없는 답 503). `bootJar` 성공.
- `:app:assembleDebug` 성공, 에뮬레이터(Pixel_8)·실기기 설치 Success.
- 공개 서버 22:09 재시작(사용자 승인) 후 `127.0.0.1:8080`에서 시험 계정으로 호출: 일정·바구니가 있는 여행에 "비 오는 날 갈 만한 실내 장소" → 200, 12.3초, 여행 장소 1.3km 안의 장소와 이유·사진 URL. 후속 "그중에 카페 위주로"(history 포함) → 200, 5.6초, 카페 3곳. 빈 메시지 400 `INVALID_REQUEST`, 무인증 401, 없는 여행 404 `TRIP_NOT_FOUND`.
- NOT_RUN: 화면 조작, 담기 끝까지, 하루 상한 429, 위치 없는 여행 422, 다른 구성원·비구성원 계정, Postgres 통합 테스트.

- 2026-11-30 밤 화면 다듬기(형 결정): 'STOG AI' 주황 버튼, 헤더 STOG 로고, 옛 로고 프로필 말풍선, 자기소개 3줄, 입력창 위 예시 버튼 한 줄, 키보드 자동 열림·위 여백 제거. 빌드·설치만, 화면 NOT_RUN.

## 2026-12-01 모델·규칙·날씨 (사용자 승인)

- 모델: 기본 `gpt-6-luna`, 읽을 수 없는 답이면 `claude-haiku-5-5`로 한 번 재시도(`stog.ai.fallback-model`). 게이트웨이는 무료지만 월 5,000 크레딧 한도. 같은 요청 실측 Sol 2.4~5.1, Luna 약 0.19, Haiku 약 0.48 크레딧/회. 10개 상황 × 2회 평가: Luna 20/20·평균 3.2초, Haiku 19/20·3.9초. LINK-IMPORT-003 캐션 읽기도 같은 기본 모델을 쓴다.
- 바깥 정보 금지: 지시문에 주어진 정보만 쓰도록 명시(유도 질문 6/6 준수), 서버가 이유·reply에 유명·인기·맛집·평점 등 표현이 있으면 데이터 문장(분류 · 거리)으로 바꾼다.
- 이름이 서로 포함되는 장소(한 단지)는 하나만, 요청에 아이·가족 등이 있으면 BAR 분류를 후보에서 럀다.
- 날씨: `TripWeatherService`가 기상청 단기예보(공공데이터포털, `TOURAPI_SERVICE_KEY`)를 여행 장소 중심 격자로 조회(발표 단위 메모리 캐시, 3초 제한, 실패 시 날씨 없음). 오늘~글피 안의 여행 날짜 중 9~21시에 비·눈이 있거나 강수확률 60% 이상인 날만 서버 문장으로 만들어 AI에 넘기고 응답 `weather_notice`(선택)로 준다. 앱은 답 위에 '날씨 안내' 말풍선으로 표시.
- 증거: `TripRecommendationServiceTest` 4개·`TripWeatherServiceTest` 3개 통과, `bootJar`·`:app:assembleDebug`·androidTest 컴파일 성공. 기상청 API는 같은 키로 직접 호출 200(0.15초) 확인. NOT_RUN: 서버 재시작 후 실제 추천·날씨 호출, 화면.

## 2026-12-01 장소 데이터 보강 ① (사용자 승인)

- 측정: 추천 후보 64곳 중 TourAPI가 43~46곳(67~72%)인데 분류가 7종(관광지·문화시설 등)뿐이고 설명문 0%. 군산 후보에 사후면세점 8·요트 5곳, 술집 후보에 일반·무도 유흥 주점이 섞임.
- 실험(군산 실제 후보, Luna, 10상황×2회, 크레딧 26.75): 맞는 장소 비율 보강 전 0.74 → 세부분류·실내/실외 0.96 → +상세(이용시간·휴무·요금·소개) 0.97. 상세는 프롬프트가 2,595→4,950 토큰으로 늘고 월요일·요금 질문에서만 효과(0.68→1.00) → ①만 구현, ② 보류.
- 구현: V24 `place.source_detail_code`(TourAPI lclsSystm3, nullable·테이블 재작성 없음) + `place_class`(246행: 이름·그룹·INDOOR/OUTDOOR/NULL·recommendable). 규칙은 중분류 단위, 애매한 분류(고택·근대건축물 등)는 NULL. 추천 제외 19개(면세점·교통시설·연회장·어학당·학교·카지노·추천코스). TourAPI 적재기가 lclsSystm3를 저장. 추천 후보는 `문화시설 > 박물관 · 실내`처럼 보이고 추천 제외 분류와 SEMAS I21101·I21102(유흥 주점)는 빠진다.

## 남은 것

- 장소 DB에 없는 최신 장소는 추천하지 못한다.
- 하루 상한은 메모리라 서버 재시작 시 초기화된다.
- 프롬프트 품질(요청 해석, 이유 문장)은 실제 호출을 보고 조정.
