package com.stog.backend;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
final class PlaceCatalogService {
    private static final int SIMILARITY_MIN_CODE_POINTS = 3;
    private static final String SIMILARITY_THRESHOLD = "0.30";
    private static final int MAX_QUERY_TOKENS = 3;
    /** Display region down to 시군구: "서울특별시 강남구"; the stored region_label stays the filter key. */
    static final String REGION_DISPLAY = "CASE WHEN p.sigungu_name IS NULL OR p.sigungu_name=p.region_label "
        + "THEN p.region_label ELSE p.region_label || ' ' || p.sigungu_name END";
    private static final String CATEGORY_RANK = "CASE p.stog_category WHEN 'ATTRACTION' THEN 0 WHEN 'FOOD' THEN 1 WHEN 'CAFE' THEN 1 "
        + "WHEN 'BAR' THEN 2 WHEN 'STAY' THEN 2 WHEN 'CULTURE' THEN 2 WHEN 'ACTIVITY' THEN 2 "
        + "WHEN 'SHOPPING' THEN 3 ELSE 4 END";
    private static final String LEAD = "(CASE WHEN match_class/2=0 THEN 0 ELSE 1 END)";
    private final JdbcTemplate jdbc;
    private final PlaceCursorCodec cursors;

    /**
     * The place's picture for {@code id}: the catalog image, else the Instagram thumbnail kept when a user added the place, else the
     * newest public post at the place. The two server paths are served with the same access checks as any other request.
     */
    static String imageUrl(String id, boolean thumbnail) {
        return "COALESCE((SELECT " + (thumbnail ? "COALESCE(i.thumbnail_url,i.original_url)" : "i.original_url") + " FROM place_image i WHERE i.place_id=" + id + "),"
            + "(SELECT '/api/places/'||f.place_id||'/photo' FROM place_photo f WHERE f.place_id=" + id + "),"
            + "(SELECT '/api/posts/'||o.id||'/photos/0" + (thumbnail ? "?thumbnail=true" : "") + "' FROM post o WHERE o.place_id=" + id
            + " AND o.visibility='PUBLIC' AND EXISTS (SELECT 1 FROM post_photo pp WHERE pp.post_id=o.id) ORDER BY o.created_at DESC LIMIT 1))";
    }
    /** Region/category names read once per process; a catalog reload is picked up after restart. */
    private volatile Vocabulary vocabulary;

    PlaceCatalogService(JdbcTemplate jdbc, PlaceCursorCodec cursors) {
        this.jdbc = jdbc; this.cursors = cursors;
    }

    Page search(UUID principal, String query, String region, String category, Near near, int requestedLimit, String cursorToken) {
        String nearKey = near == null ? null : near.key();
        PlaceCursorCodec.Cursor cursor = cursorToken == null ? null
            : cursors.decode(cursorToken, principal, requestedLimit, query, region, category, nearKey);
        int limit = cursor == null ? requestedLimit : cursor.limit();
        boolean similarity = query.codePointCount(0, query.length()) >= SIMILARITY_MIN_CODE_POINTS;
        String escaped = escapeLike(query);
        List<Object> arguments = new ArrayList<>();
        StringBuilder sql = new StringBuilder();
        if (similarity) {
            // Statement-local threshold: the % operand below depends on this materialized row, so
            // set_config(..., true) is evaluated before the operator or its index scan executes.
            sql.append("WITH config AS MATERIALIZED (SELECT set_config('pg_trgm.similarity_threshold','")
                .append(SIMILARITY_THRESHOLD).append("',true) AS threshold,CAST(? AS text) AS query),");
            arguments.add(query);
        } else {
            sql.append("WITH ");
        }
        TokenPlan tokens = tokenPlan(query);
        sql.append("ranked AS (SELECT p.id,p.name,p.category," + REGION_DISPLAY + " AS region_label,p.address,p.latitude,p.longitude,p.normalized_name,");
        if (near == null) sql.append("CAST(NULL AS double precision) AS distance_km,");
        else {
            // Equirectangular distance: accurate to well under 1% at Korean latitudes and cheap enough for every matched row.
            sql.append("111.32*sqrt(power(CAST(p.latitude AS double precision)-?,2)+power((CAST(p.longitude AS double precision)-?)*cos(radians(?)),2)) AS distance_km,");
            arguments.add(near.latitude()); arguments.add(near.longitude()); arguments.add(near.latitude());
        }
        sql.append("(p.source_type='" + TourApiPlaceImporter.SOURCE_TYPE
            + "' AND p.stog_category IN ('ATTRACTION','CULTURE','ACTIVITY')) AS landmark,"
            + "CASE WHEN p.normalized_name=? THEN 0 WHEN p.normalized_name LIKE ? ESCAPE '\\' THEN 1 "
            + "WHEN p.normalized_name LIKE ? ESCAPE '\\' THEN 2 ");
        arguments.add(query); arguments.add(escaped + "%"); arguments.add("%" + escaped + "%");
        if (tokens != null) { sql.append("WHEN "); appendTokenMatch(sql, arguments, tokens); sql.append(" THEN 3 "); }
        sql.append("ELSE 4 END AS base_class,public.similarity(p.normalized_name,?) AS match_score,")
            .append(CATEGORY_RANK).append(" AS category_rank "
            + "FROM place p WHERE p.name IS NOT NULL AND p.normalized_name IS NOT NULL AND p.duplicate_of IS NULL "
            + "AND (p.normalized_name LIKE ? ESCAPE '\\'");
        arguments.add(query); arguments.add("%" + escaped + "%");
        if (similarity) sql.append(" OR p.normalized_name OPERATOR(public.%) "
            + "(SELECT c.query FROM config c WHERE c.threshold IS NOT NULL)");
        if (tokens != null) { sql.append(" OR "); appendTokenMatch(sql, arguments, tokens); }
        sql.append(')');
        if (region != null) { sql.append(" AND p.normalized_region_label=?"); arguments.add(region); }
        if (category != null) { sql.append(" AND p.normalized_category=?"); arguments.add(category); }
        // Text class: a landmark (tourism catalog attraction/culture/leisure) whose name equals or starts with the query comes first, then
        // same-named places and landmarks containing the query, then other prefix/contains matches. A place with a photo leads its class.
        sql.append("),imaged AS (SELECT r.*," + imageUrl("r.id", true) + " AS image_url FROM ranked r)"
            + " SELECT id,name,category,region_label,address,latitude,longitude,normalized_name,match_class,match_score,category_rank,image_url,distance_bucket,distance_km FROM "
            + "(SELECT m.*," + (near == null ? "0" : "CASE WHEN m.distance_km IS NULL THEN 5 WHEN m.distance_km<=1 THEN 0 WHEN m.distance_km<=3 THEN 1 WHEN m.distance_km<=10 THEN 2 "
                + "WHEN m.distance_km<=30 THEN 3 WHEN m.distance_km<=100 THEN 4 ELSE 5 END")
            + " AS distance_bucket,(CASE WHEN m.base_class>=3 THEN m.base_class WHEN m.landmark THEN CASE WHEN m.base_class<=1 THEN 0 ELSE 1 END "
            + "WHEN m.base_class=0 THEN 1 ELSE 2 END)*2"
            + "+CASE WHEN m.image_url IS NULL THEN 1 ELSE 0 END AS match_class FROM imaged m) scored");
        if (cursor != null) {
            PlaceCursorCodec.Rank last = cursor.last();
            sql.append(" WHERE (" + LEAD + ">? OR (" + LEAD + "=? AND (distance_bucket>? OR (distance_bucket=? AND "
                + "(match_class>? OR (match_class=? AND (match_score<CAST(? AS real) OR (match_score=CAST(? AS real) "
                + "AND (category_rank>? OR (category_rank=? AND (normalized_name>? OR (normalized_name=? AND id>?))))))))))))");
            int lead = last.matchClass() / 2 == 0 ? 0 : 1;
            arguments.add(lead); arguments.add(lead);
            arguments.add(last.distanceBucket()); arguments.add(last.distanceBucket());
            arguments.add(last.matchClass()); arguments.add(last.matchClass());
            arguments.add(last.score()); arguments.add(last.score());
            arguments.add(last.categoryRank()); arguments.add(last.categoryRank());
            arguments.add(last.normalizedName()); arguments.add(last.normalizedName()); arguments.add(last.placeId());
        }
        // Only a landmark named by the query (불국사) outranks distance; otherwise nearer places come first, then name match and photo,
        // because someone searching "국밥" wants the ones around them rather than a shop literally named 국밥 300 km away.
        sql.append(" ORDER BY " + LEAD + " ASC,distance_bucket ASC,match_class ASC,match_score DESC,category_rank ASC,normalized_name ASC,id ASC LIMIT ?");
        arguments.add(limit + 1);
        List<Row> rows = jdbc.query(sql.toString(), PlaceCatalogService::mapRow, arguments.toArray());
        boolean hasMore = rows.size() > limit;
        if (hasMore) rows = new ArrayList<>(rows.subList(0, limit));
        String next = null;
        if (hasMore) {
            Row last = rows.get(rows.size()-1);
            next = cursors.encode(principal, limit, query, region, category, nearKey, last.rank());
        }
        return new Page(rows.stream().map(Row::place).toList(), next);
    }

    Place detail(UUID placeId) {
        List<Place> rows = jdbc.query("SELECT p.id,p.name,p.category," + REGION_DISPLAY + " AS region_label,p.address,p.road_address,p.description,p.latitude,p.longitude,"
                + imageUrl("p.id", false) + " FROM place p WHERE id=? AND name IS NOT NULL AND normalized_name IS NOT NULL",
            PlaceCatalogService::mapDetail, placeId);
        if (rows.isEmpty()) throw new PlaceCatalogException(404,"PLACE_NOT_FOUND","The place was not found");
        return rows.get(0);
    }

    byte[] photo(UUID placeId) {
        List<byte[]> rows = jdbc.query("SELECT jpeg FROM place_photo WHERE place_id=?", (rs, row) -> rs.getBytes(1), placeId);
        if (rows.isEmpty()) throw new PlaceCatalogException(404, "PLACE_PHOTO_NOT_FOUND", "The place has no photo");
        return rows.get(0);
    }

    /** Test hook: the next search re-reads region/category names from the catalog. */
    void reloadVocabulary() { vocabulary = null; }

    /**
     * Splits a 2-3 token query (1-code-point tokens ignored) into region, category and name constraints. Returns null when
     * the query is not multi-token or no constraint can use an index (a region's sigungu_code btree or a 3+ code point
     * name token's trigram GIN), so the catalog is never scanned sequentially for this class.
     */
    private TokenPlan tokenPlan(String query) {
        List<String> tokens = new ArrayList<>();
        for (String part : query.split(" ")) if (part.codePointCount(0, part.length()) >= 2) tokens.add(part);
        if (tokens.size() < 2 || tokens.size() > MAX_QUERY_TOKENS) return null;
        Vocabulary words = vocabulary();
        List<Set<String>> regions = new ArrayList<>();
        List<CategoryToken> categories = new ArrayList<>();
        List<String> names = new ArrayList<>();
        boolean indexable = false;
        for (String token : tokens) {
            Set<String> codes = words.regionCodes(token);
            if (!codes.isEmpty()) { regions.add(codes); indexable = true; continue; }
            List<String> matched = words.categories(token);
            if (!matched.isEmpty()) { categories.add(new CategoryToken(token, matched)); continue; }
            names.add(token);
            if (token.codePointCount(0, token.length()) >= SIMILARITY_MIN_CODE_POINTS) indexable = true;
        }
        return indexable ? new TokenPlan(regions, categories, names) : null;
    }

    private static void appendTokenMatch(StringBuilder sql, List<Object> arguments, TokenPlan plan) {
        List<String> parts = new ArrayList<>();
        for (Set<String> codes : plan.regions()) {
            parts.add("p.sigungu_code IN (" + placeholders(codes.size()) + ")"); arguments.addAll(codes);
        }
        for (CategoryToken token : plan.categories()) {
            parts.add("(p.category IN (" + placeholders(token.categories().size()) + ") OR p.normalized_name LIKE ? ESCAPE '\\')");
            arguments.addAll(token.categories()); arguments.add("%" + escapeLike(token.token()) + "%");
        }
        for (String name : plan.names()) {
            parts.add("p.normalized_name LIKE ? ESCAPE '\\'"); arguments.add("%" + escapeLike(name) + "%");
        }
        sql.append('(').append(String.join(" AND ", parts)).append(')');
    }

    private static String placeholders(int count) { return String.join(",", java.util.Collections.nCopies(count, "?")); }

    private Vocabulary vocabulary() {
        Vocabulary loaded = vocabulary;
        if (loaded != null) return loaded;
        synchronized (this) {
            if (vocabulary == null) {
                List<Region> regions = jdbc.query("SELECT DISTINCT sigungu_code,sigungu_name,region_label FROM place "
                        + "WHERE sigungu_code IS NOT NULL AND sigungu_name IS NOT NULL",
                    (rs, ignored) -> new Region(rs.getString(1), lower(rs.getString(2)), lower(rs.getString(3))));
                List<String> categories = jdbc.queryForList("SELECT DISTINCT category FROM place WHERE category IS NOT NULL",
                    String.class);
                vocabulary = new Vocabulary(regions, categories);
            }
            return vocabulary;
        }
    }

    private static String lower(String value) { return value == null ? null : value.toLowerCase(Locale.ROOT); }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
    private static Row mapRow(ResultSet rs,int ignored)throws SQLException {
        Place place=new Place(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),
            null,null,rs.getBigDecimal(6),rs.getBigDecimal(7),rs.getString(12),distanceMeters(rs.getObject(14,Double.class)));
        return new Row(place,new PlaceCursorCodec.Rank(rs.getInt(9),rs.getInt(13),rs.getFloat(10),rs.getInt(11),rs.getString(8),place.placeId()));
    }
    private static Integer distanceMeters(Double km) { return km == null ? null : (int) Math.round(km * 1000); }
    private static Place mapDetail(ResultSet rs,int ignored)throws SQLException {
        return new Place(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),
            rs.getString(6),rs.getString(7),rs.getBigDecimal(8),rs.getBigDecimal(9),rs.getString(10),null);
    }

    record Page(List<Place> items,String nextCursor) {}
    record Place(UUID placeId,String name,String category,String regionLabel,String address,String roadAddress,
        String description,BigDecimal latitude,BigDecimal longitude,String imageUrl,Integer distanceMeters) {}
    private record Row(Place place,PlaceCursorCodec.Rank rank) {}
    /** The searcher's position, rounded by the controller to about 1 km so a cursor never carries a precise location. */
    record Near(double latitude,double longitude) { String key() { return latitude + "," + longitude; } }
    private record Region(String sigunguCode,String sigunguName,String regionLabel) {}
    private record CategoryToken(String token,List<String> categories) {}
    private record TokenPlan(List<Set<String>> regions,List<CategoryToken> categories,List<String> names) {}
    private record Vocabulary(List<Region> regions,List<String> categories) {
        /** Prefix match on sigungu name (해운대 -> 해운대구) or sido label (부산 -> every sigungu of 부산광역시). */
        Set<String> regionCodes(String token) {
            Set<String> codes = new LinkedHashSet<>();
            for (Region region : regions)
                if (region.sigunguName().startsWith(token) || region.regionLabel() != null && region.regionLabel().startsWith(token))
                    codes.add(region.sigunguCode());
            return codes;
        }
        /** Exact category names win (카페 -> 카페 only); otherwise every category containing the token. */
        List<String> categories(String token) {
            List<String> exact = categories.stream().filter(category -> category.toLowerCase(Locale.ROOT).equals(token)).toList();
            if (!exact.isEmpty()) return exact;
            return categories.stream().filter(category -> category.toLowerCase(Locale.ROOT).contains(token)).toList();
        }
    }
}
