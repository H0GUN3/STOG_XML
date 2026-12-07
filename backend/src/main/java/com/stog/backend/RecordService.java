package com.stog.backend;

import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.uber.h3core.util.LatLng;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * STOG camera records (RECORD-CELL-001). A saved photo activates the owner's H3 cell once; later records in the same
 * cell only add records. Gallery, search, links and baskets never call this path.
 */
@Service
final class RecordService {
    static final double MAX_PHOTO_ACCURACY_M = 200;
    static final int MAX_MEMO = 500;
    static final int MAX_AREA_CELLS = 500;
    static final int REGION_RADIUS_M = 3000;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final RecordPhotoStorage photos;
    private final RecordCells cells;

    record Draft(UUID requestId, double latitude, double longitude, Double accuracyM, Instant capturedAt, String memo, String visibility, UUID tripId) {}
    record Saved(UUID recordId, String cellId, boolean cellActivated, long cellCount, boolean created) {}
    record CellArea(String cellId, List<LatLng> boundary, UUID latestRecordId, long recordCount, String source, String region, String province) {}

    /** Short 시도 name for map groups: 서울특별시 -> 서울, 전북특별자치도 -> 전북, 경기도 -> 경기, 충청북도 -> 충북. */
    static String provinceLabel(String sido) {
        if (sido == null || sido.isBlank()) return null;
        String name = sido.strip(), stem = name.replaceFirst("(특별자치시|특별자치도|특별시|광역시)$", "");
        if (!stem.equals(name)) return stem;
        if (name.length() == 4 && name.endsWith("도")) return "" + name.charAt(0) + name.charAt(2);
        if (name.length() == 3 && name.endsWith("도")) return name.substring(0, 2);
        return name;
    }

    /** Short map label: the city for 특별시·광역시·세종 (부산), otherwise the 시·군 without its suffix (군산시 -> 군산, 수원시 팔달구 -> 수원). */
    static String regionLabel(String sido, String sigungu) {
        if (sido != null && (sido.endsWith("특별시") || sido.endsWith("광역시") || sido.endsWith("특별자치시")))
            return sido.replaceFirst("(특별자치시|특별시|광역시)$", "");
        if (sigungu == null || sigungu.isBlank()) return null;
        String city = sigungu.strip().split("\\s+")[0];
        return city.length() > 2 && (city.endsWith("시") || city.endsWith("군")) ? city.substring(0, city.length() - 1) : city;
    }
    record Entry(UUID recordId, String memo, String visibility, Instant capturedAt, UUID tripId) {}
    record Photo(byte[] bytes) {}

    RecordService(JdbcTemplate jdbc, PlatformTransactionManager transactions, RecordPhotoStorage photos, RecordCells cells) {
        this.jdbc = jdbc; this.transaction = new TransactionTemplate(transactions); this.photos = photos; this.cells = cells;
    }

    Saved create(UUID owner, Draft draft, String mediaType, long declaredSize, InputStream image) {
        validate(draft);
        Saved existing = existing(owner, draft.requestId());
        if (existing != null) return existing;
        if (draft.tripId() != null) requireMember(owner, draft.tripId());
        long cell = cells.cell(draft.latitude(), draft.longitude());
        LatLng center = cells.center(cell);
        TripCoverStorage.Stage stage = photos.stage(image, declaredSize, mediaType);
        UUID storageKey = UUID.randomUUID();
        TripCoverStorage.Stage stored;
        try { stored = photos.commit(stage, storageKey); }
        catch (RuntimeException failure) { photos.discard(stage); throw failure; }
        UUID recordId = UUID.randomUUID();
        try {
            boolean activated = Boolean.TRUE.equals(transaction.execute(status -> {
                jdbc.update("INSERT INTO record_entry(id,owner_user_id,trip_id,request_id,h3_cell,latitude,longitude,accuracy_m,captured_at,memo,visibility,"
                    + "storage_key,byte_size,width,height,thumbnail_byte_size) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    recordId, owner, draft.tripId(), draft.requestId(), cell, coordinate(draft.latitude()), coordinate(draft.longitude()),
                    draft.accuracyM(), Timestamp.from(draft.capturedAt()), draft.memo(), draft.visibility(), storageKey,
                    stored.displaySize(), stored.displayWidth(), stored.displayHeight(), stored.thumbnailSize());
                return activate(owner, cell, center, "PHOTO");
            }));
            photos.markCommitted(storageKey);
            return new Saved(recordId, cells.id(cell), activated, cellCount(owner), true);
        } catch (DuplicateKeyException race) {
            photos.delete(storageKey);
            Saved winner = existing(owner, draft.requestId());
            if (winner == null) throw race;
            return winner;
        } catch (RuntimeException failure) {
            photos.delete(storageKey);
            throw failure;
        }
    }

    /** Activates a cell once; its region is the sigungu of the nearest place within 3 km of the cell center (SOCIAL-001). */
    boolean activate(UUID owner, long cell, LatLng center, String source) {
        String point = "public.ST_SetSRID(public.ST_MakePoint(?,?),4326)::public.geography";
        return jdbc.update("INSERT INTO user_cell(owner_user_id,h3_cell,source,center_lat,center_lng,sigungu_code) VALUES (?,?,?,?,?,(SELECT p.sigungu_code FROM place p "
                + "WHERE p.sigungu_code IS NOT NULL AND p.location IS NOT NULL AND public.ST_DWithin(p.location," + point + "," + REGION_RADIUS_M + ") "
                + "ORDER BY public.ST_Distance(p.location," + point + "),p.id LIMIT 1)) ON CONFLICT DO NOTHING",
            owner, cell, source, coordinate(center.lat), coordinate(center.lng), center.lng, center.lat, center.lng, center.lat) == 1;
    }

    long cellCount(UUID owner) {
        Long count = jdbc.queryForObject("SELECT count(*) FROM user_cell WHERE owner_user_id=?", Long.class, owner);
        return count == null ? 0 : count;
    }

    /** Distinct sigungu regions of the owner's filled cells. */
    long regionCount(UUID owner) {
        Long count = jdbc.queryForObject("SELECT count(DISTINCT sigungu_code) FROM user_cell WHERE owner_user_id=? AND sigungu_code IS NOT NULL", Long.class, owner);
        return count == null ? 0 : count;
    }

    List<CellArea> cellsIn(UUID owner, double south, double west, double north, double east) {
        if (!(south < north && west < east) || south < -90 || north > 90 || west < -180 || east > 180) throw invalid();
        double margin = 0.01;
        return jdbc.query("SELECT c.h3_cell,c.source,(SELECT r.id FROM record_entry r WHERE r.owner_user_id=c.owner_user_id AND r.h3_cell=c.h3_cell "
                + "ORDER BY r.captured_at DESC,r.id LIMIT 1),(SELECT count(*) FROM record_entry r WHERE r.owner_user_id=c.owner_user_id AND r.h3_cell=c.h3_cell)"
                + ",n.region_label,n.sigungu_name FROM user_cell c LEFT JOIN LATERAL (SELECT p.region_label,p.sigungu_name FROM place p "
                + "WHERE p.sigungu_code=c.sigungu_code AND p.sigungu_name IS NOT NULL LIMIT 1) n ON true "
                + "WHERE c.owner_user_id=? AND c.center_lat BETWEEN ? AND ? AND c.center_lng BETWEEN ? AND ? ORDER BY c.activated_at DESC LIMIT ?",
            (rs, row) -> new CellArea(cells.id(rs.getLong(1)), cells.boundary(rs.getLong(1)), rs.getObject(3, UUID.class), rs.getLong(4), rs.getString(2),
                regionLabel(rs.getString(5), rs.getString(6)), provinceLabel(rs.getString(5))),
            owner, south - margin, north + margin, west - margin, east + margin, MAX_AREA_CELLS);
    }

    List<Entry> cellRecords(UUID owner, String cellId) {
        long cell = cells.parse(cellId);
        return jdbc.query("SELECT id,memo,visibility,captured_at,trip_id FROM record_entry WHERE owner_user_id=? AND h3_cell=? ORDER BY captured_at DESC,id LIMIT 50",
            (rs, row) -> new Entry(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant(), rs.getObject(5, UUID.class)), owner, cell);
    }

    /** My records linked to one trip I belong to, newest first; the trip post composer offers the public ones. */
    List<Entry> tripRecords(UUID owner, UUID tripId) {
        requireMember(owner, tripId);
        return jdbc.query("SELECT id,memo,visibility,captured_at,trip_id FROM record_entry WHERE owner_user_id=? AND trip_id=? ORDER BY captured_at DESC,id LIMIT 100",
            (rs, row) -> new Entry(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant(), rs.getObject(5, UUID.class)), owner, tripId);
    }

    /** Owner always; others only for public records or, for trip-linked records, members of that trip. */
    Photo photo(UUID viewer, UUID recordId, boolean thumbnail) {
        List<Object[]> rows = jdbc.query("SELECT r.storage_key,r.byte_size,r.thumbnail_byte_size FROM record_entry r WHERE r.id=? AND (r.owner_user_id=? OR r.visibility='PUBLIC' "
                + "OR (r.trip_id IS NOT NULL AND EXISTS (SELECT 1 FROM trip_member m WHERE m.trip_id=r.trip_id AND m.user_id=?)))",
            (rs, row) -> new Object[] {rs.getObject(1, UUID.class), rs.getLong(2), rs.getLong(3)}, recordId, viewer, viewer);
        if (rows.isEmpty()) throw new RecordException(404, "RECORD_NOT_FOUND", "The record was not found");
        Object[] row = rows.get(0);
        return new Photo(photos.read((UUID) row[0], thumbnail, (Long) (thumbnail ? row[2] : row[1])));
    }

    /** Map previews: the map's small cell pictures in one call, each the record thumbnail scaled to a 192px JPEG; records the viewer may not see are left out. */
    java.util.Map<UUID, byte[]> previews(UUID viewer, List<UUID> recordIds) {
        java.util.Map<UUID, byte[]> found = new java.util.LinkedHashMap<>();
        if (recordIds.isEmpty()) return found;
        String marks = String.join(",", java.util.Collections.nCopies(recordIds.size(), "?"));
        List<Object> arguments = new java.util.ArrayList<>(recordIds);
        arguments.add(viewer); arguments.add(viewer);
        List<Object[]> rows = jdbc.query("SELECT r.id,r.storage_key,r.thumbnail_byte_size FROM record_entry r WHERE r.id IN (" + marks + ") AND (r.owner_user_id=? OR r.visibility='PUBLIC' "
                + "OR (r.trip_id IS NOT NULL AND EXISTS (SELECT 1 FROM trip_member m WHERE m.trip_id=r.trip_id AND m.user_id=?)))",
            (rs, row) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3)}, arguments.toArray());
        for (Object[] row : rows) {
            try {
                byte[] small = JpegImages.scaled(photos.read((UUID) row[1], true, (Long) row[2]), PREVIEW_EDGE, PREVIEW_MAX_BYTES);
                if (small != null) found.put((UUID) row[0], small);
            } catch (java.io.IOException | RuntimeException unreadable) {
                // One unreadable picture must not hide the others; that cell simply keeps its plain badge.
            }
        }
        return found;
    }
    static final int PREVIEW_EDGE = 192, PREVIEW_MAX_BYTES = 24_000, MAX_PREVIEWS = 50;

    void requireMember(UUID user, UUID tripId) {
        Boolean member = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM trip_member m JOIN trip t ON t.id=m.trip_id WHERE m.trip_id=? AND m.user_id=? AND t.deleted_at IS NULL)",
            Boolean.class, tripId, user);
        if (!Boolean.TRUE.equals(member)) throw new RecordException(404, "TRIP_NOT_FOUND", "The trip was not found");
    }

    private Saved existing(UUID owner, UUID requestId) {
        List<Saved> rows = jdbc.query("SELECT id,h3_cell FROM record_entry WHERE owner_user_id=? AND request_id=?",
            (rs, row) -> new Saved(rs.getObject(1, UUID.class), cells.id(rs.getLong(2)), false, 0, false), owner, requestId);
        return rows.isEmpty() ? null : new Saved(rows.get(0).recordId(), rows.get(0).cellId(), false, cellCount(owner), false);
    }

    private static void validate(Draft draft) {
        if (draft.requestId() == null || !Double.isFinite(draft.latitude()) || !Double.isFinite(draft.longitude())
                || Math.abs(draft.latitude()) > 90 || Math.abs(draft.longitude()) > 180 || draft.capturedAt() == null) throw invalid();
        if (draft.accuracyM() != null && (!Double.isFinite(draft.accuracyM()) || draft.accuracyM() < 0)) throw invalid();
        if (draft.accuracyM() != null && draft.accuracyM() > MAX_PHOTO_ACCURACY_M)
            throw new RecordException(422, "LOCATION_TOO_COARSE", "The location is not precise enough to record a cell");
        if (draft.capturedAt().isAfter(Instant.now().plus(Duration.ofMinutes(5)))) throw invalid();
        if (draft.memo() != null && draft.memo().codePointCount(0, draft.memo().length()) > MAX_MEMO) throw invalid();
        if (!"PRIVATE".equals(draft.visibility()) && !"PUBLIC".equals(draft.visibility())) throw invalid();
    }

    static BigDecimal coordinate(double value) { return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP); }
    static RecordException invalid() { return new RecordException(400, "INVALID_REQUEST", "The request is invalid"); }
}
