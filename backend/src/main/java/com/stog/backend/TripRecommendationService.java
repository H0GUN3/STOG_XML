package com.stog.backend;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * AI-RECOMMEND-001: suggests up to five places for a trip from a member's chat request. The server chooses the candidates from
 * the place catalog around the trip's own places; the model only picks among short candidate keys, and any key it invents is
 * dropped, so every answer is a real catalog place. Conversations are not stored.
 */
@Service
class TripRecommendationService {
    static final int MAX_PICKS = 5;
    static final int MAX_MESSAGE_CHARS = 300;
    static final int MAX_HISTORY = 6;
    static final int DAILY_LIMIT = 30;
    private static final int MAX_ANCHORS = 8;
    private static final int RADIUS_M = 3000;
    private static final int PER_CATEGORY = 8;
    private static final List<String> CATEGORIES = List.of("ATTRACTION", "CULTURE", "ACTIVITY", "FOOD", "CAFE", "BAR", "SHOPPING", "STAY");
    private static final ZoneId QUOTA_ZONE = ZoneId.of("Asia/Seoul");
    private static final String INSTRUCTION = "당신은 여행 앱 STOG의 장소 추천 도우미입니다. 사용자의 여행 정보와 후보 장소 목록이 주어집니다. "
        + "사용자의 요청에 가장 잘 맞는 장소를 후보 목록에서만 최대 5개 고르세요. 후보에 없는 장소는 절대 만들지 마세요. "
        + "이미 여행에 담긴 장소는 후보에 없습니다. 거리(km)는 여행 장소에서 가장 가까운 거리입니다. "
        + "JSON으로만 답하세요. 형식: {\"reply\":\"요청에 대한 한두 문장 답\",\"picks\":[{\"key\":\"후보 키(c숫자)\",\"reason\":\"추천 이유 한 문장\"}]}. "
        + "맞는 후보가 없으면 picks를 비우고 reply에 이유를 짧게 쓰세요. 답은 한국어 해요체로 쓰세요.";

    record Turn(String role, String content) {}
    record Pick(UUID placeId, String name, String category, String regionLabel, String address, BigDecimal latitude,
        BigDecimal longitude, String imageUrl, Integer distanceMeters, String reason) {}
    record Answer(String reply, List<Pick> picks) {}
    private record TripPlace(String name, String date, double latitude, double longitude) {}
    record Candidate(String key, UUID placeId, String name, String category, String regionLabel, String address,
        BigDecimal latitude, BigDecimal longitude, String imageUrl, int distanceMeters) {}
    private record Quota(LocalDate day, int used) {}

    private final JdbcTemplate jdbc;
    private final AiGateway gateway;
    private final PlaceWebImageService webImages;
    private final ObjectMapper json = JsonMapper.builder().build();
    private final Map<UUID, Quota> quotas = new ConcurrentHashMap<>();

    TripRecommendationService(JdbcTemplate jdbc, AiGateway gateway, PlaceWebImageService webImages) {
        this.jdbc = jdbc; this.gateway = gateway; this.webImages = webImages;
    }

    Answer recommend(UUID user, UUID tripId, String message, List<Turn> history) {
        String trip = tripSummary(user, tripId);
        if (!gateway.enabled()) throw new SocialException(503, "AI_UNAVAILABLE", "Recommendations are not available");
        List<TripPlace> tripPlaces = tripPlaces(tripId);
        if (tripPlaces.isEmpty()) throw new SocialException(422, "TRIP_HAS_NO_PLACES", "Add a place with a location to the trip first");
        List<Candidate> candidates = candidates(tripId, tripPlaces);
        if (candidates.isEmpty()) return new Answer("여행 장소 주변에서 추천할 만한 장소를 찾지 못했어요.", List.of());
        take(user);
        List<AiGateway.Message> conversation = new ArrayList<>();
        for (Turn turn : history) conversation.add(new AiGateway.Message(turn.role(), turn.content()));
        conversation.add(new AiGateway.Message("user", context(trip, tripPlaces, candidates) + "\n\n사용자 요청: " + message));
        String content = gateway.chat(INSTRUCTION, conversation, 900, 0.4);
        if (content == null) throw new SocialException(503, "AI_UNAVAILABLE", "The recommendation service did not answer");
        return answer(content, candidates);
    }

    private String tripSummary(UUID user, UUID tripId) {
        List<String> rows = jdbc.query("SELECT t.name,t.region_label,t.start_date,t.end_date FROM trip t JOIN trip_member m ON m.trip_id=t.id AND m.user_id=? "
                + "WHERE t.id=? AND t.deleted_at IS NULL",
            (rs, row) -> "여행: " + rs.getString(1) + (rs.getString(2) == null ? "" : " (" + rs.getString(2) + ")") + ", "
                + rs.getString(3) + " ~ " + rs.getString(4), user, tripId);
        if (rows.isEmpty()) throw new SocialException(404, "TRIP_NOT_FOUND", "The trip was not found");
        return rows.get(0);
    }

    private List<TripPlace> tripPlaces(UUID tripId) {
        return jdbc.query("SELECT p.name,i.schedule_date,p.latitude,p.longitude FROM trip_item i JOIN place p ON p.id=i.place_id "
                + "WHERE i.trip_id=? AND p.latitude IS NOT NULL AND p.longitude IS NOT NULL AND p.name IS NOT NULL "
                + "ORDER BY i.schedule_date NULLS LAST,i.sort_order,i.created_at LIMIT 40",
            (rs, row) -> new TripPlace(rs.getString(1), rs.getString(2), rs.getDouble(3), rs.getDouble(4)), tripId);
    }

    /**
     * Up to {@value #PER_CATEGORY} places per category within {@value #RADIUS_M} m of the first {@value #MAX_ANCHORS} trip places
     * (schedule first), places with a catalog photo first, then nearest; places already in the trip are left out.
     */
    private List<Candidate> candidates(UUID tripId, List<TripPlace> tripPlaces) {
        List<Object> arguments = new ArrayList<>();
        StringBuilder anchors = new StringBuilder();
        for (TripPlace place : tripPlaces.subList(0, Math.min(MAX_ANCHORS, tripPlaces.size()))) {
            if (!anchors.isEmpty()) anchors.append(" UNION ALL ");
            anchors.append("SELECT public.ST_SetSRID(public.ST_MakePoint(?,?),4326)::public.geography AS g");
            arguments.add(place.longitude()); arguments.add(place.latitude());
        }
        String sql = "WITH anchors AS (" + anchors + "),"
            + "near AS (SELECT p.id,min(public.ST_Distance(p.location,a.g)) AS d FROM anchors a JOIN place p ON public.ST_DWithin(p.location,a.g," + RADIUS_M + ") "
            + "WHERE p.location IS NOT NULL AND p.name IS NOT NULL AND p.stog_category IN (" + String.join(",", CATEGORIES.stream().map(c -> "'" + c + "'").toList()) + ") "
            + "AND NOT EXISTS (SELECT 1 FROM trip_item i WHERE i.trip_id=? AND i.place_id=p.id) GROUP BY p.id),"
            + "ranked AS (SELECT n.id,n.d,row_number() OVER (PARTITION BY p.stog_category ORDER BY (EXISTS (SELECT 1 FROM place_image pi WHERE pi.place_id=n.id)) DESC,n.d,n.id) AS rn "
            + "FROM near n JOIN place p ON p.id=n.id) "
            + "SELECT p.id,p.name,p.category," + PlaceCatalogService.REGION_DISPLAY + ",p.address,p.latitude,p.longitude," + PlaceCatalogService.imageUrl("p.id", true) + ",r.d "
            + "FROM ranked r JOIN place p ON p.id=r.id WHERE r.rn<=" + PER_CATEGORY + " ORDER BY r.d,p.id";
        arguments.add(tripId);
        return jdbc.query(sql, (rs, row) -> new Candidate("c" + (row + 1), rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
            rs.getString(4), rs.getString(5), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getString(8), (int) Math.round(rs.getDouble(9))), arguments.toArray());
    }

    private static String context(String trip, List<TripPlace> tripPlaces, List<Candidate> candidates) {
        StringBuilder text = new StringBuilder(trip).append("\n여행에 담긴 장소:");
        for (TripPlace place : tripPlaces) text.append("\n- ").append(place.name()).append(place.date() == null ? " (바구니)" : " (" + place.date() + " 일정)");
        text.append("\n\n후보 장소 (키 | 이름 | 분류 | 지역 | 거리km):");
        for (Candidate candidate : candidates)
            text.append("\n").append(candidate.key()).append(" | ").append(candidate.name()).append(" | ").append(candidate.category() == null ? "" : candidate.category())
                .append(" | ").append(candidate.regionLabel() == null ? "" : candidate.regionLabel()).append(" | ")
                .append(String.format(java.util.Locale.ROOT, "%.1f", candidate.distanceMeters() / 1000.0));
        return text.toString();
    }

    /** Reads the model's JSON; keys not in the candidate list, repeats and anything past five are dropped. */
    Answer answer(String content, List<Candidate> candidates) {
        Map<String, Candidate> byKey = new HashMap<>();
        for (Candidate candidate : candidates) byKey.put(candidate.key(), candidate);
        int start = content.indexOf('{'), end = content.lastIndexOf('}');
        if (start < 0 || end <= start) throw new SocialException(503, "AI_UNAVAILABLE", "The recommendation could not be read");
        JsonNode root;
        try { root = json.readTree(content.substring(start, end + 1)); }
        catch (RuntimeException unreadable) { throw new SocialException(503, "AI_UNAVAILABLE", "The recommendation could not be read"); }
        String reply = clip(root.path("reply").asString("").strip(), 300);
        Map<String, String> chosen = new LinkedHashMap<>();
        for (JsonNode pick : root.path("picks")) {
            String key = pick.path("key").asString("").strip();
            if (!byKey.containsKey(key) || chosen.containsKey(key)) continue;
            chosen.put(key, clip(pick.path("reason").asString("").strip(), 120));
            if (chosen.size() == MAX_PICKS) break;
        }
        List<Pick> picks = new ArrayList<>();
        for (Map.Entry<String, String> entry : chosen.entrySet()) {
            Candidate c = byKey.get(entry.getKey());
            picks.add(new Pick(c.placeId(), c.name(), c.category(), c.regionLabel(), c.address(), c.latitude(), c.longitude(),
                webImages.listImageUrl(c.placeId(), c.imageUrl()), c.distanceMeters(), entry.getValue()));
        }
        if (reply.isEmpty()) reply = picks.isEmpty() ? "요청에 맞는 장소를 찾지 못했어요." : "이런 곳은 어때요?";
        return new Answer(reply, picks);
    }

    /** One AI call per request, at most {@value #DAILY_LIMIT} a day per user (Korean calendar day); kept in memory only. */
    private void take(UUID user) {
        LocalDate today = LocalDate.now(QUOTA_ZONE);
        Quota after = quotas.compute(user, (ignored, quota) -> {
            Quota current = quota == null || !quota.day().equals(today) ? new Quota(today, 0) : quota;
            return new Quota(today, Math.min(current.used() + 1, DAILY_LIMIT + 1));
        });
        if (after.used() > DAILY_LIMIT) throw new SocialException(429, "AI_DAILY_LIMIT", "The daily recommendation limit was reached");
    }

    private static String clip(String value, int max) { return value.length() > max ? value.substring(0, max) : value; }
}
