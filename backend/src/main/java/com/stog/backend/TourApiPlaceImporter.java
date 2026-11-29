package com.stog.backend;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Loads TourAPI (KorService2) attractions, culture, and leisure items as separate common Place rows plus one image each. */
final class TourApiPlaceImporter {
    static final String SOURCE_TYPE = "TOURAPI_KOR";
    static final int BATCH_SIZE = 500;
    static final Map<String, String> STOG_CATEGORY = Map.of("12", "ATTRACTION", "14", "CULTURE", "28", "ACTIVITY");
    static final Map<String, String> CATEGORY_LABEL = Map.of("12", "관광지", "14", "문화시설", "28", "레포츠");

    record Item(String contentId, String contentTypeId, String title, String addr1, String addr2, String mapx, String mapy,
            String regionCode, String sigunguCode, String image, String thumbnail, String license) {}
    record ImportReport(long rows, long skipped, long inserted, long updated, long images) {}
    private record Region(String label, String normalizedLabel, String sigunguName) {}

    ImportReport importItems(Connection connection, List<Item> items, String snapshot) throws SQLException {
        boolean originalAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            Map<String, Region> regions = knownRegions(connection);
            long before = count(connection);
            long rows = 0, skipped = 0, images = 0;
            try (PreparedStatement place = connection.prepareStatement(UPSERT_PLACE); PreparedStatement image = connection.prepareStatement(UPSERT_IMAGE);
                 PreparedStatement dropImage = connection.prepareStatement(DELETE_IMAGE)) {
                int pending = 0;
                for (Item item : items) {
                    Mapped mapped = map(item, regions);
                    if (mapped == null) { skipped++; continue; }
                    bindPlace(place, mapped, snapshot); place.addBatch();
                    if (mapped.image != null) {
                        image.setString(1, mapped.image); image.setString(2, mapped.thumbnail); image.setString(3, SOURCE_TYPE);
                        image.setString(4, mapped.license); image.setString(5, SOURCE_TYPE); image.setString(6, mapped.sourceKey);
                        image.addBatch(); images++;
                    } else {
                        dropImage.setString(1, SOURCE_TYPE); dropImage.setString(2, mapped.sourceKey); dropImage.addBatch();
                    }
                    rows++;
                    if (++pending == BATCH_SIZE) { place.executeBatch(); image.executeBatch(); dropImage.executeBatch(); pending = 0; }
                }
                if (pending > 0) { place.executeBatch(); image.executeBatch(); dropImage.executeBatch(); }
            }
            long inserted = count(connection) - before;
            connection.commit();
            return new ImportReport(rows, skipped, inserted, rows - inserted, images);
        } catch (SQLException exception) {
            connection.rollback(); throw exception;
        } finally {
            connection.setAutoCommit(originalAutoCommit);
        }
    }

    private static final String UPSERT_PLACE = "INSERT INTO place(id,source_type,source_key,name,normalized_name,category,normalized_category,"
        + "region_label,normalized_region_label,address,road_address,description,latitude,longitude,branch_name,source_category_code,"
        + "stog_category,sido_code,sigungu_code,sigungu_name,source_snapshot) VALUES (?,'" + SOURCE_TYPE + "',?,?,?,?,?,?,?,?,NULL,NULL,?,?,NULL,?,?,?,?,?,?) "
        + "ON CONFLICT (source_type,source_key) WHERE source_type IS NOT NULL AND source_key IS NOT NULL DO UPDATE SET "
        + "name=EXCLUDED.name,normalized_name=EXCLUDED.normalized_name,category=EXCLUDED.category,normalized_category=EXCLUDED.normalized_category,"
        + "region_label=EXCLUDED.region_label,normalized_region_label=EXCLUDED.normalized_region_label,address=EXCLUDED.address,"
        + "latitude=EXCLUDED.latitude,longitude=EXCLUDED.longitude,source_category_code=EXCLUDED.source_category_code,"
        + "stog_category=EXCLUDED.stog_category,sido_code=EXCLUDED.sido_code,sigungu_code=EXCLUDED.sigungu_code,"
        + "sigungu_name=EXCLUDED.sigungu_name,source_snapshot=EXCLUDED.source_snapshot";
    private static final String UPSERT_IMAGE = "INSERT INTO place_image(place_id,original_url,thumbnail_url,source,license_code,checked_at) "
        + "SELECT id,?,?,?,?,now() FROM place WHERE source_type=? AND source_key=? "
        + "ON CONFLICT (place_id) DO UPDATE SET original_url=EXCLUDED.original_url,thumbnail_url=EXCLUDED.thumbnail_url,"
        + "source=EXCLUDED.source,license_code=EXCLUDED.license_code,checked_at=EXCLUDED.checked_at";
    private static final String DELETE_IMAGE = "DELETE FROM place_image WHERE place_id IN (SELECT id FROM place WHERE source_type=? AND source_key=?)";

    /** Province and district names keyed by the 5-digit 법정동 시군구 code already loaded from SEMAS, so both sources filter alike. */
    private static Map<String, Region> knownRegions(Connection connection) throws SQLException {
        Map<String, Region> regions = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement("SELECT DISTINCT ON (sigungu_code) sigungu_code,region_label,"
                + "normalized_region_label,sigungu_name FROM place WHERE source_type='" + SemasPlaceImporter.SOURCE_TYPE + "' AND sigungu_code IS NOT NULL");
             ResultSet result = statement.executeQuery()) {
            while (result.next()) regions.put(result.getString(1), new Region(result.getString(2), result.getString(3), result.getString(4)));
        }
        return regions;
    }

    static Mapped map(Item item, Map<String, Region> regions) {
        String stogCategory = STOG_CATEGORY.get(item.contentTypeId());
        String contentId = text(item.contentId(), 200), name = text(item.title(), 200), addr1 = text(item.addr1(), 250);
        BigDecimal longitude = coordinate(item.mapx(), -180, 180), latitude = coordinate(item.mapy(), -90, 90);
        if (stogCategory == null || contentId == null || name == null || addr1 == null || longitude == null || latitude == null
                || longitude.signum() == 0 || latitude.signum() == 0) return null;
        String addr2 = text(item.addr2(), 49);
        String address = addr2 == null ? addr1 : addr1 + " " + addr2;
        String regionCode = text(item.regionCode(), 4), districtCode = text(item.sigunguCode(), 6);
        String sigunguCode = regionCode == null || districtCode == null ? null : regionCode + districtCode;
        Region region = sigunguCode == null ? null : regions.get(sigunguCode);
        if (region == null) region = parseRegion(addr1);
        String category = CATEGORY_LABEL.get(item.contentTypeId());
        return new Mapped(UUID.randomUUID(), contentId, name, SemasPlaceImporter.searchKey(withoutAnnotations(name)), category, SemasPlaceImporter.searchKey(category),
            region.label(), region.normalizedLabel(), address, latitude, longitude, item.contentTypeId(), stogCategory, regionCode, sigunguCode,
            region.sigunguName(), https(item.image()), https(item.thumbnail()), text(item.license(), 20));
    }

    /** Fallback when the code is new to SEMAS: "경기도 수원시 장안구 ..." becomes 경기도 / 수원시 장안구. */
    private static Region parseRegion(String address) {
        String[] parts = address.split("\\s+");
        String province = parts[0];
        String district = parts.length > 1 && district(parts[1]) ? parts[1] : null;
        if (district != null && district.endsWith("시") && parts.length > 2 && parts[2].endsWith("구")) district = district + " " + parts[2];
        return new Region(province, SemasPlaceImporter.searchKey(province), district);
    }
    private static String withoutAnnotations(String title) {
        String stripped = title.replaceAll("\\[[^\\]]*]", " ").strip();
        return stripped.isEmpty() ? title : stripped;
    }
    private static boolean district(String token) { return token.endsWith("시") || token.endsWith("군") || token.endsWith("구"); }

    private static String text(String raw, int maximum) {
        if (raw == null) return null;
        String value = Normalizer.normalize(raw, Normalizer.Form.NFC).strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > maximum || value.codePoints().anyMatch(Character::isISOControl)) return null;
        return value;
    }
    private static String https(String raw) {
        String value = text(raw, 500);
        if (value == null) return null;
        if (value.startsWith("http://")) value = "https://" + value.substring("http://".length());
        return value.startsWith("https://") && value.length() <= 500 ? value : null;
    }
    private static BigDecimal coordinate(String raw, int minimum, int maximum) {
        String value = text(raw, 40);
        if (value == null) return null;
        try {
            BigDecimal decimal = new BigDecimal(value);
            if (decimal.compareTo(BigDecimal.valueOf(minimum)) < 0 || decimal.compareTo(BigDecimal.valueOf(maximum)) > 0) return null;
            return decimal.setScale(6, RoundingMode.HALF_UP);
        } catch (NumberFormatException exception) { return null; }
    }
    private static void bindPlace(PreparedStatement statement, Mapped row, String snapshot) throws SQLException {
        statement.setObject(1, row.id); statement.setString(2, row.sourceKey); statement.setString(3, row.name); statement.setString(4, row.normalizedName);
        statement.setString(5, row.category); statement.setString(6, row.normalizedCategory); statement.setString(7, row.region);
        statement.setString(8, row.normalizedRegion); statement.setString(9, row.address); statement.setBigDecimal(10, row.latitude);
        statement.setBigDecimal(11, row.longitude); statement.setString(12, row.contentTypeId); statement.setString(13, row.stogCategory);
        statement.setString(14, row.sidoCode); statement.setString(15, row.sigunguCode); statement.setString(16, row.sigunguName); statement.setString(17, snapshot);
    }
    private static long count(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT count(*) FROM place WHERE source_type='" + SOURCE_TYPE + "'");
             ResultSet result = statement.executeQuery()) { result.next(); return result.getLong(1); }
    }

    record Mapped(UUID id, String sourceKey, String name, String normalizedName, String category, String normalizedCategory, String region,
            String normalizedRegion, String address, BigDecimal latitude, BigDecimal longitude, String contentTypeId, String stogCategory,
            String sidoCode, String sigunguCode, String sigunguName, String image, String thumbnail, String license) {}
}
