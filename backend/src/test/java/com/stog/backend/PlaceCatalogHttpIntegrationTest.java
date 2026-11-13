package com.stog.backend;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers=BasketSavePostgresIntegrationTest.DatabaseSafetyGate.class)
class PlaceCatalogHttpIntegrationTest {
    private static final HttpClient HTTP=HttpClient.newHttpClient();
    private static final UUID USER=UUID.fromString("00000000-0000-0000-0000-000000000091");
    private static final UUID OTHER=UUID.fromString("00000000-0000-0000-0000-000000000092");
    @Value("${local.server.port}")int serverPort;
    @MockitoBean AuthService authService;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;
    @Autowired PlaceCatalogService catalog;
    private final java.util.ArrayList<UUID> places=new java.util.ArrayList<>(),trips=new java.util.ArrayList<>();

    @DynamicPropertySource static void databaseProperties(DynamicPropertyRegistry p){
        p.add("spring.datasource.url",()->BasketSavePostgresIntegrationTest.required("STOG_TEST_JDBC_URL"));
        p.add("spring.datasource.username",()->BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_USERNAME"));
        p.add("spring.datasource.password",()->BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_PASSWORD"));
        p.add("spring.datasource.hikari.schema",()->BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_SCHEMA"));
        p.add("spring.flyway.default-schema",()->BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_SCHEMA"));
        p.add("spring.flyway.schemas",()->BasketSavePostgresIntegrationTest.required("STOG_TEST_DB_SCHEMA"));
        p.add("spring.flyway.create-schemas",()->"false");
    }
    @BeforeEach void setup(){when(authService.authenticateAccess("place-access")).thenReturn(new AuthenticatedUser(USER));when(authService.authenticateAccess("other-access")).thenReturn(new AuthenticatedUser(OTHER));}
    @AfterEach void cleanup(){
        for(UUID trip:trips){jdbc.update("DELETE FROM request_execution WHERE input_trip_id=?",trip);jdbc.update("DELETE FROM trip_item WHERE trip_id=?",trip);jdbc.update("DELETE FROM trip_member WHERE trip_id=?",trip);jdbc.update("DELETE FROM trip WHERE id=?",trip);}
        for(UUID place:places)jdbc.update("DELETE FROM place WHERE id=?",place);
        jdbc.update("DELETE FROM stog_user WHERE id IN (?,?)",USER,OTHER);
        catalog.reloadVocabulary();
    }

    @Test void equalMatchesBreakTiesByTravelCategoryRankAcrossV3KeysetPages()throws Exception{
        UUID shopping=enriched("타이브레이크당","시계/귀금속 소매업","SHOPPING",null,null,null);
        UUID none=enriched("타이브레이크당",null,null,null,null,null);
        UUID bar=enriched("타이브레이크당","호프","BAR",null,null,null);
        UUID convenience=enriched("타이브레이크당","편의점","CONVENIENCE",null,null,null);
        UUID cafe=enriched("타이브레이크당","빵/도넛","CAFE",null,null,null);
        UUID food=enriched("타이브레이크당","한식","FOOD",null,null,null);
        List<String> expected=new java.util.ArrayList<>(java.util.stream.Stream.of(cafe,food).map(UUID::toString).sorted().toList());
        expected.add(bar.toString());expected.add(shopping.toString());
        expected.addAll(java.util.stream.Stream.of(none,convenience).map(UUID::toString).sorted().toList());
        assertEquals(expected,ids(body(get("place-access","/api/places?query="+enc("타이브레이크당")+"&limit=50","application/json"))));
        List<String> paged=new java.util.ArrayList<>();String cursor=null;int pages=0;
        do{
            JsonNode page=body(get("place-access","/api/places?query="+enc("타이브레이크당")+"&limit=1"+(cursor==null?"":"&cursor="+enc(cursor)),"application/json"));
            paged.addAll(ids(page));pages++;cursor=page.get("next_cursor").isNull()?null:page.get("next_cursor").asText();
        }while(cursor!=null&&pages<10);
        assertEquals(expected,paged);assertEquals(6,pages);
    }

    @Test void multiTokenRegionCategoryAndNameMatchesRankAboveSimilarityWhileSingleTokensStayNameOnly()throws Exception{
        UUID regionCategory=enriched("바다마을테스트","테스트횟집","FOOD","T9001","해운대테스트구","부산테스트시");
        UUID otherRegion=enriched("바다마을테스트","테스트횟집","FOOD","T9002","수영테스트구","부산테스트시");
        UUID typo=enriched("해운대테스트 테스트회집","호프","BAR","T9002","수영테스트구","부산테스트시");
        UUID chainHere=enriched("맘스터치테스트 본점","버거","FOOD","T9001","해운대테스트구","부산테스트시");
        UUID chainElsewhere=enriched("맘스터치테스트 수영점","버거","FOOD","T9002","수영테스트구","부산테스트시");
        catalog.reloadVocabulary();
        // region token (sigungu prefix) + category token: the region/category row outranks the whole-phrase typo hit.
        List<String> regionAndCategory=ids(body(get("place-access","/api/places?query="+enc("해운대테스트 테스트횟집")+"&limit=50","application/json")));
        assertEquals(regionCategory.toString(),regionAndCategory.get(0));
        assertTrue(regionAndCategory.indexOf(typo.toString())>0,regionAndCategory.toString());
        // same name and category in another sigungu: only a weak whole-phrase similarity hit, never a token match.
        assertFalse(regionAndCategory.contains(otherRegion.toString()),regionAndCategory.toString());
        // region token + name token, in either order.
        for(String query:List.of("해운대테스트 맘스터치테스트","맘스터치테스트 해운대테스트")){
            List<String> regionAndName=ids(body(get("place-access","/api/places?query="+enc(query)+"&limit=50","application/json")));
            assertEquals(chainHere.toString(),regionAndName.get(0),query);
            assertTrue(!regionAndName.contains(chainElsewhere.toString())||regionAndName.indexOf(chainElsewhere.toString())>0,query);
        }
        // single token: name-only matching as before; a region name alone never admits rows by region.
        List<String> single=ids(body(get("place-access","/api/places?query="+enc("해운대테스트")+"&limit=50","application/json")));
        assertEquals(List.of(typo.toString()),single);
    }

    @Test void unicodeFiltersKeysetDetailAndReadsAreExactAndReadOnly()throws Exception{
        UUID one=place("SEMAS","1","제주 카페","제주 카페","카페","카페","제주","제주","주소1","도로1","설명",33.1,126.1);
        UUID two=place("SEMAS","2","제주 카페 둘","제주 카페 둘","카페","카페","제주","제주",null,null,null,null,null);
        place(null,null,null,null,null,null,null,null,null,null,null,null,null);
        Map<String,Object> before=jdbc.queryForMap("SELECT * FROM place WHERE id=?",one);int items=count("SELECT count(*) FROM trip_item");
        JsonNode first=body(get("place-access","/api/places?query="+enc("  제주   카페  ")+"&region="+enc("제주")+"&category="+enc("카페")+"&limit=1","application/json"));
        assertEquals(one.toString(),first.at("/items/0/place_id").asText());String cursor=first.get("next_cursor").asText();assertFalse(cursor.isBlank());
        JsonNode second=body(get("place-access","/api/places?query="+enc("제주 카페")+"&region="+enc("제주")+"&category="+enc("카페")+"&limit=1&cursor="+enc(cursor),"application/json"));
        assertEquals(two.toString(),second.at("/items/0/place_id").asText());assertTrue(second.get("next_cursor").isNull());
        JsonNode detail=body(get("place-access","/api/places/"+one,"application/json"));assertEquals("도로1",detail.get("road_address").asText());assertEquals("설명",detail.get("description").asText());
        assertEquals(before,jdbc.queryForMap("SELECT * FROM place WHERE id=?",one));assertEquals(items,count("SELECT count(*) FROM trip_item"));
    }

    @Test void literalLikeCharactersLegacyMissingDuplicateAndErrorNegotiationAreExact()throws Exception{
        UUID percent=place("S","p","100% 카페","100% 카페",null,null,null,null,null,null,null,null,null);
        place("S","u","100x 카페","100x 카페",null,null,null,null,null,null,null,null,null);
        UUID underscore=place("S","us","under_score","under_score",null,null,null,null,null,null,null,null,null);
        place("S","ux","underxscore","underxscore",null,null,null,null,null,null,null,null,null);
        UUID slash=place("S","bs","path\\shop","path\\shop",null,null,null,null,null,null,null,null,null);
        place("S","bx","pathxshop","pathxshop",null,null,null,null,null,null,null,null,null);
        // 3+ code points may add similarity-only candidates, but the literal match must rank first.
        assertEquals(percent.toString(),body(get("place-access","/api/places?query="+enc("100%"),"application/json")).at("/items/0/place_id").asText());
        assertEquals(underscore.toString(),body(get("place-access","/api/places?query="+enc("under_score"),"application/json")).at("/items/0/place_id").asText());
        assertEquals(slash.toString(),body(get("place-access","/api/places?query="+enc("path\\shop"),"application/json")).at("/items/0/place_id").asText());
        // 2 code points are literal substring-only: no wildcard expansion and no typo admission.
        assertEquals(List.of(percent.toString()),ids(body(get("place-access","/api/places?query="+enc("0%"),"application/json"))));
        assertEquals(List.of(underscore.toString()),ids(body(get("place-access","/api/places?query="+enc("r_"),"application/json"))));
        assertEquals(List.of(slash.toString()),ids(body(get("place-access","/api/places?query="+enc("h\\"),"application/json"))));
        assertEquals(List.of(),ids(body(get("place-access","/api/places?query="+enc("%%"),"application/json"))));
        assertEquals(List.of(),ids(body(get("place-access","/api/places?query="+enc("__"),"application/json"))));
        UUID legacy=place(null,null,null,null,null,null,null,null,null,null,null,null,null);
        HttpResponse<String> legacyResponse=get("place-access","/api/places/"+legacy,"image/jpeg");assertError(legacyResponse,404,"PLACE_NOT_FOUND");assertTrue(legacyResponse.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        assertError(get("place-access","/api/places/"+UUID.randomUUID(),"application/json"),404,"PLACE_NOT_FOUND");
        assertError(get("place-access","/api/places?query=ab&query=cd","image/jpeg"),400,"INVALID_REQUEST");
        assertError(get(null,"/api/places?query=ab","application/json"),401,"AUTHENTICATION_REQUIRED");
    }

    @Test void cursorBindsPrincipalFilterAndLimitAndExistingBasketReplayUsesSamePlace()throws Exception{
        UUID place=place("S","1","가게 하나","가게 하나","식당","식당","서울","서울",null,null,null,null,null);
        place("S","2","가게 둘","가게 둘","식당","식당","서울","서울",null,null,null,null,null);
        JsonNode first=body(get("place-access","/api/places?query="+enc("가게")+"&limit=1","application/json"));String cursor=first.get("next_cursor").asText();
        assertError(get("other-access","/api/places?query="+enc("가게")+"&limit=1&cursor="+enc(cursor),"application/json"),400,"INVALID_CURSOR");
        assertError(get("place-access","/api/places?query="+enc("다른")+"&limit=1&cursor="+enc(cursor),"application/json"),400,"INVALID_CURSOR");
        assertError(get("place-access","/api/places?query="+enc("가게")+"&limit=2&cursor="+enc(cursor),"application/json"),400,"INVALID_CURSOR");
        jdbc.update("INSERT INTO stog_user(id) VALUES (?),(?)",USER,OTHER);UUID trip=UUID.randomUUID();trips.add(trip);
        jdbc.update("INSERT INTO trip(id,name,region_label,start_date,end_date,plan_version) VALUES (?,?,?,?,?,0)",trip,"trip","서울",LocalDate.now(),LocalDate.now().plusDays(1));
        jdbc.update("INSERT INTO trip_member(trip_id,user_id,role) VALUES (?,?,'ADMIN')",trip,USER);UUID request=UUID.randomUUID();String payload="{\"place_id\":\""+place+"\",\"expected_plan_version\":0,\"request_id\":\""+request+"\"}";
        HttpResponse<String> created=post("place-access","/api/trips/"+trip+"/trip-items",payload);assertEquals(201,created.statusCode());
        HttpResponse<String> replay=post("place-access","/api/trips/"+trip+"/trip-items",payload);assertEquals(201,replay.statusCode());assertEquals(json.readTree(created.body()),json.readTree(replay.body()));assertEquals(1,count("SELECT count(*) FROM trip_item WHERE trip_id=? AND place_id=?",trip,place));
    }

    @Test void exactPrefixInfixTypoRankWithDeterministicTiesAndStableKeysetPages()throws Exception{
        UUID exactA=place("S","r1","Harbor Cafe","harbor cafe",null,null,null,null,null,null,null,null,null);
        UUID exactB=place("S","r2","Harbor Cafe","harbor cafe",null,null,null,null,null,null,null,null,null);
        UUID prefixAnnex=place("S","r3","Harbor Cafe Annex","harbor cafe annex",null,null,null,null,null,null,null,null,null);
        UUID prefixCafes=place("S","r4","Harbor Cafes","harbor cafes",null,null,null,null,null,null,null,null,null);
        UUID infixOld=place("S","r5","Old Harbor Cafe","old harbor cafe",null,null,null,null,null,null,null,null,null);
        UUID infixNew=place("S","r6","New Harbor Cafe","new harbor cafe",null,null,null,null,null,null,null,null,null);
        UUID typo=place("S","r7","Harbour Cafe","harbour cafe",null,null,null,null,null,null,null,null,null);
        place("S","r8","Quiet Tea House","quiet tea house",null,null,null,null,null,null,null,null,null);
        place(null,null,null,null,null,null,null,null,null,null,null,null,null);
        List<String> exact=java.util.stream.Stream.of(exactA,exactB).map(UUID::toString).sorted().toList();
        List<String> expected=new java.util.ArrayList<>(exact);
        // prefix: higher similarity first (cafes 11/14 > annex 12/18); infix: equal 12/16 score, then name.
        expected.addAll(List.of(prefixCafes.toString(),prefixAnnex.toString(),infixNew.toString(),infixOld.toString(),typo.toString()));
        assertEquals(expected,ids(body(get("place-access","/api/places?query="+enc("Harbor  Cafe")+"&limit=50","application/json"))));
        List<String> paged=new java.util.ArrayList<>();String cursor=null;int pages=0;
        do{
            String path="/api/places?query="+enc("harbor cafe")+"&limit=2"+(cursor==null?"":"&cursor="+enc(cursor));
            JsonNode page=body(get("place-access",path,"application/json"));paged.addAll(ids(page));pages++;
            cursor=page.get("next_cursor").isNull()?null:page.get("next_cursor").asText();
        }while(cursor!=null&&pages<10);
        assertEquals(expected,paged);assertEquals(4,pages);
    }

    @Test void regionAndCategoryFiltersApplyToInfixAndSimilarityCandidates()throws Exception{
        UUID exactSeoul=place("S","f1","Harbor Cafe","harbor cafe","Cafe","cafe","Seoul","seoul",null,null,null,null,null);
        UUID infixBusanCafe=place("S","f2","Old Harbor Cafe","old harbor cafe","Cafe","cafe","Busan","busan",null,null,null,null,null);
        UUID infixBusanBar=place("S","f3","New Harbor Cafe","new harbor cafe","Bar","bar","Busan","busan",null,null,null,null,null);
        UUID typoBusanCafe=place("S","f4","Harbour Cafe","harbour cafe","Cafe","cafe","Busan","busan",null,null,null,null,null);
        String base="/api/places?query="+enc("harbor cafe");
        assertEquals(List.of(infixBusanCafe.toString(),typoBusanCafe.toString()),ids(body(get("place-access",base+"&region="+enc("BUSAN")+"&category="+enc("cafe"),"application/json"))));
        assertEquals(List.of(infixBusanBar.toString(),infixBusanCafe.toString(),typoBusanCafe.toString()),ids(body(get("place-access",base+"&region=busan","application/json"))));
        assertEquals(List.of(exactSeoul.toString(),infixBusanCafe.toString(),typoBusanCafe.toString()),ids(body(get("place-access",base+"&category=cafe","application/json"))));
        assertEquals(List.of(),ids(body(get("place-access",base+"&region=busan&category=museum","application/json"))));
    }

    @Test void twoCodePointQueriesAreSubstringOnlyWhileLongerQueriesAdmitTypoMatches()throws Exception{
        UUID single=place("S","t1","Q","q",null,null,null,null,null,null,null,null,null);
        UUID dbl=place("S","t2","QQ","qq",null,null,null,null,null,null,null,null,null);
        // similarity("q","q!") is 1.0, but two code points never use trigram similarity.
        assertEquals(List.of(),ids(body(get("place-access","/api/places?query="+enc("q!"),"application/json"))));
        assertFalse(ids(body(get("place-access","/api/places?query="+enc("qq!"),"application/json"))).contains(single.toString()));
        assertEquals(List.of(dbl.toString()),ids(body(get("place-access","/api/places?query="+enc("qq!"),"application/json"))));
        assertEquals(List.of(dbl.toString()),ids(body(get("place-access","/api/places?query=qq","application/json"))));
    }

    @Test void sqlLookingAndUnicodeTextStaysParameterSafe()throws Exception{
        UUID sql=place("S","q1","x' OR 1=1 --","x' or 1=1 --",null,null,null,null,null,null,null,null,null);
        UUID korean=place("S","q2","서귀포 바다 카페","서귀포 바다 카페",null,null,null,null,null,null,null,null,null);
        place("S","q3","plain shop","plain shop",null,null,null,null,null,null,null,null,null);
        int before=count("SELECT count(*) FROM place");
        assertEquals(sql.toString(),body(get("place-access","/api/places?query="+enc("' OR 1=1 --"),"application/json")).at("/items/0/place_id").asText());
        assertEquals(List.of(),ids(body(get("place-access","/api/places?query="+enc("'; DROP TABLE place; --"),"application/json"))));
        assertEquals(korean.toString(),body(get("place-access","/api/places?query="+enc("바다"),"application/json")).at("/items/0/place_id").asText());
        assertEquals(korean.toString(),body(get("place-access","/api/places?query="+enc("바다 카페"),"application/json")).at("/items/0/place_id").asText());
        assertEquals(before,count("SELECT count(*) FROM place"));
    }

    private static List<String> ids(JsonNode page){List<String> ids=new java.util.ArrayList<>();page.get("items").forEach(item->ids.add(item.get("place_id").asText()));return ids;}
    private UUID place(String st,String sk,String name,String normalized,String category,String normalizedCategory,String region,String normalizedRegion,String address,String road,String description,Double lat,Double lon){UUID id=UUID.randomUUID();places.add(id);jdbc.update("INSERT INTO place(id,source_type,source_key,name,normalized_name,category,normalized_category,region_label,normalized_region_label,address,road_address,description,latitude,longitude) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",id,st,sk,name,normalized,category,normalizedCategory,region,normalizedRegion,address,road,description,lat,lon);return id;}
    private UUID enriched(String name,String category,String stogCategory,String sigunguCode,String sigunguName,String regionLabel){
        UUID id=UUID.randomUUID();places.add(id);
        jdbc.update("INSERT INTO place(id,source_type,source_key,name,normalized_name,category,normalized_category,region_label,normalized_region_label,stog_category,sigungu_code,sigungu_name) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
            id,"S",id.toString(),name,name.toLowerCase(java.util.Locale.ROOT),category,category==null?null:category.toLowerCase(java.util.Locale.ROOT),regionLabel,regionLabel,stogCategory,sigunguCode,sigunguName);
        return id;
    }
    private HttpResponse<String> get(String token,String path,String accept)throws Exception{HttpRequest.Builder b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+serverPort+path)).header("Accept",accept);if(token!=null)b.header("Authorization","Bearer "+token);return HTTP.send(b.GET().build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));}
    private HttpResponse<String> post(String token,String path,String body)throws Exception{return HTTP.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+serverPort+path)).header("Authorization","Bearer "+token).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));}
    private JsonNode body(HttpResponse<String> response){assertEquals(200,response.statusCode(),response.body());return json.readTree(response.body());}
    private void assertError(HttpResponse<String> response,int status,String code){assertEquals(status,response.statusCode(),response.body());assertEquals(code,json.readTree(response.body()).at("/error/code").asText());}
    private int count(String sql,Object...args){return jdbc.queryForObject(sql,Integer.class,args);}
    private static String enc(String value){return URLEncoder.encode(value,StandardCharsets.UTF_8);}
}
