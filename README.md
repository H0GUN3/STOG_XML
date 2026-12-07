<p align="center">
  <img src="docs/readme/banner.png" alt="STOG: 다녀온 곳이 지도에 하나씩 채워져요" width="100%">
</p>

<p align="center">
  <a href="https://github.com/H0GUN3/STOG_XML/releases/latest"><img src="https://img.shields.io/github/v/release/H0GUN3/STOG_XML?label=%EC%B5%9C%EC%8B%A0%20APK&color=DD4F33" alt="최신 APK"></a>
  <img src="https://img.shields.io/badge/Android-6.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 6.0+">
  <img src="https://img.shields.io/badge/Java-17-ED8B00?logo=openjdk&logoColor=white" alt="Java 17">
  <img src="https://img.shields.io/badge/Spring%20Boot-4-6DB33F?logo=springboot&logoColor=white" alt="Spring Boot 4">
  <img src="https://img.shields.io/badge/Mapbox-Maps-000000?logo=mapbox&logoColor=white" alt="Mapbox">
</p>

<p align="center"><b>여행은 끝나도, 다녀온 곳은 지도에 남아요.</b><br>
친구와 함께 여행을 짜고, 떠난 곳에서 사진 한 장을 찍으면 그 자리가 내 지도의 한 칸(CELL)으로 채워져요.</p>

<br>

## 이런 앱이에요

<table>
  <tr>
    <td width="50%" align="center"><img src="docs/readme/demo-cells.gif" alt="CELL 지도가 전국에서 부산, 해운대로 확대되는 모습" width="300"></td>
    <td width="50%">
      <h3>📍 직접 간 곳만 채워지는 CELL 지도</h3>
      <p>STOG 카메라로 찍은 사진의 위치가 육각형 칸 하나를 채워요. 검색이나 저장만으로는 채워지지 않아서, 지도를 보면 진짜 다녀온 곳이 보여요.</p>
      <p>멀리서 보면 지역별로 묶이고, 누르면 그 동네의 사진 칸까지 들어가요.</p>
    </td>
  </tr>
  <tr>
    <td width="50%">
      <h3>🗺️ 함께 짜는 여행 일정</h3>
      <p>가고 싶은 곳은 바구니에 담아 두고, 날짜별 일정으로 옮겨요. 날마다 색이 달라서 지도에서 하루 동선이 한눈에 보여요.</p>
      <p>'동선 정리'를 누르면 가장 빨리 도는 순서를 찾아 주고, 함께하는 사람의 변경도 바로 반영돼요.</p>
    </td>
    <td width="50%" align="center"><img src="docs/readme/demo-trip.gif" alt="부산 여행 상세에서 바구니, 지도, 날짜별 일정을 차례로 보는 모습" width="300"></td>
  </tr>
</table>

### 그리고

- **🔗 링크 하나로 초대:** 카톡으로 링크를 보내면 누가 어떤 여행에 초대했는지 바로 보이고, 앱이 없어도 설치부터 참여까지 이어져요.
- **📥 인스타·지도에서 장소 담기:** 인스타그램 게시물이나 카카오맵·네이버지도 장소를 STOG로 공유하면 장소를 찾아 바구니에 담아 줘요.
- **✨ STOG AI 추천:** "비 오는 날 갈 만한 곳"처럼 말하면 여행지 근처에서 어울리는 장소를 골라 줘요.
- **📸 여행 사진첩과 발견:** 함께 간 사람끼리 사진을 모으고, 공개한 기록은 다른 여행자와 나눠요.

<br>

<p align="center"><img src="docs/readme/screens.png" alt="홈, 내 여행, 여행 일정, 초대 페이지 화면" width="100%"></p>

## 설치하기

1. Android 휴대폰에서 [최신 STOG.apk](https://github.com/H0GUN3/STOG_XML/releases/latest/download/STOG.apk)를 내려받아요.
2. 파일을 열고 '출처를 알 수 없는 앱'을 물으면 허용해요.
3. 회원가입하거나 카카오·네이버·구글로 시작해요.

> 지금은 수업 프로젝트용 시험 버전이라 Play 스토어에는 올라가 있지 않아요.

## 만든 방법

| 영역 | 사용한 기술 |
| --- | --- |
| 앱 | Java, XML, Material Components, CameraX, Room, WorkManager, Mapbox Maps SDK |
| 서버 | Spring Boot, PostgreSQL(PostGIS), Flyway, H3 |
| 데이터 | 한국관광공사 TourAPI, 소상공인시장진흥공단 상가정보, 기상청 단기예보 |

글꼴·지도·데이터 출처는 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)에 모아 두었어요. 개발 규칙과 문서 안내는 [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)를 봐 주세요.

## 만든 사람들

<a href="https://github.com/H0GUN3">@H0GUN3</a> · <a href="https://github.com/SeoJCalive">@SeoJCalive</a> · <a href="https://github.com/sangdelia">@sangdelia</a>

<sub>README의 화면은 공개 데이터(한국관광공사 공공누리 제1유형 사진)로 만든 데모 계정으로 찍었어요.</sub>
