package com.stog.backend;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.annotation.PreDestroy;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HtmlUtils;

/**
 * Instagram link import (LINK-IMPORT-001). The server only requests https://www.instagram.com/p/{code}/ without login,
 * cookies or redirects, reads the share preview, and keeps place candidates (never the caption) for seven days.
 */
@Service
final class PlaceImportService {
    static final int MAX_ACTIVE_JOBS = 3;
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final String USER_AGENT = "STOG/1.0 (place link import)";
    private static final Pattern OG_DESCRIPTION = Pattern.compile("<meta property=\"og:description\" content=\"([^\"]*)\"");
    private static final Pattern OG_URL = Pattern.compile("<meta property=\"og:url\" content=\"([^\"]*)\"");
    private static final Pattern OG_IMAGE = Pattern.compile("<meta property=\"og:image\" content=\"([^\"]*)\"");
    private static final int MAX_PHOTO_BYTES = 5 * 1024 * 1024;
    private static final int THUMBNAIL_EDGE = 480;
    private static final int MAX_THUMBNAIL_BYTES = 128 * 1024;
    static final String USER_IMPORT_SOURCE = "USER_IMPORT";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final NotificationService notifications;
    private final CaptionPlaceExtractor extractor;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> { Thread thread = new Thread(runnable, "place-import"); thread.setDaemon(true); return thread; });

    record Job(UUID jobId, String status, String failureCode, List<Candidate> candidates) {}
    record Candidate(int ordinal, String name, String address, String matchStatus, UUID placeId) {}
    private record Preview(String caption, String imageUrl) {}
    private record Neighbor(String roadAddress, java.math.BigDecimal latitude, java.math.BigDecimal longitude, String sidoCode, String sigunguCode,
        String sigunguName, String regionLabel, String normalizedRegionLabel) {}
    private record Match(String status, UUID placeId) {}
    private record NamedPlace(UUID id, String roadAddress, String address) {}
    private static final class ImportFailure extends Exception { final String code; ImportFailure(String code) { super(code, null, false, false); this.code = code; } }

    PlaceImportService(JdbcTemplate jdbc, PlatformTransactionManager transactions, NotificationService notifications, CaptionPlaceExtractor extractor) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.notifications = notifications;
        this.extractor = extractor;
    }

    @PreDestroy
    void stop() { worker.shutdownNow(); }

    Job submit(UUID owner, String url, String text, UUID requestId) {
        String code = InstagramLink.postCode(url);
        if (code == null) {
            MapShareLink.Shared shared = MapShareLink.parse(url, text);
            if (shared == null) throw new PlaceCatalogException(400, "UNSUPPORTED_LINK", "Only Instagram post links and Kakao or Naver map shares are supported");
            return submitShared(owner, shared, requestId);
        }
        UUID[] created = new UUID[1];
        UUID jobId;
        try {
            jobId = transaction.execute(status -> {
                jdbc.update("DELETE FROM place_import_job WHERE expires_at < clock_timestamp()");
                List<UUID> existing = jdbc.queryForList("SELECT id FROM place_import_job WHERE owner_user_id=? AND request_id=?", UUID.class, owner, requestId);
                if (!existing.isEmpty()) return existing.get(0);
                failStale(owner);
                Long active = jdbc.queryForObject("SELECT count(*) FROM place_import_job WHERE owner_user_id=? AND status IN ('QUEUED','RUNNING')", Long.class, owner);
                if (active != null && active >= MAX_ACTIVE_JOBS) throw new PlaceCatalogException(429, "TOO_MANY_IMPORTS", "Too many link imports are running");
                UUID id = UUID.randomUUID();
                jdbc.update("INSERT INTO place_import_job(id,owner_user_id,request_id,provider,post_code,status,expires_at) "
                    + "VALUES (?,?,?,'INSTAGRAM',?,'QUEUED',clock_timestamp()+interval '7 days')", id, owner, requestId, code);
                created[0] = id;
                return id;
            });
        } catch (DuplicateKeyException race) {
            jobId = jdbc.queryForObject("SELECT id FROM place_import_job WHERE owner_user_id=? AND request_id=?", UUID.class, owner, requestId);
        }
        if (created[0] != null) worker.execute(() -> process(created[0]));
        return job(owner, jobId);
    }

    /** LINK-IMPORT-004: the share text already names the place, so the job is matched and finished in one transaction without a fetch. */
    private Job submitShared(UUID owner, MapShareLink.Shared shared, UUID requestId) {
        UUID jobId;
        try {
            jobId = transaction.execute(status -> {
                jdbc.update("DELETE FROM place_import_job WHERE expires_at < clock_timestamp()");
                List<UUID> existing = jdbc.queryForList("SELECT id FROM place_import_job WHERE owner_user_id=? AND request_id=?", UUID.class, owner, requestId);
                if (!existing.isEmpty()) return existing.get(0);
                UUID id = UUID.randomUUID();
                jdbc.update("INSERT INTO place_import_job(id,owner_user_id,request_id,provider,post_code,status,expires_at) "
                    + "VALUES (?,?,?,?,?,'RUNNING',clock_timestamp()+interval '7 days')", id, owner, requestId, shared.provider(), shared.code());
                Match match = match(shared.candidate());
                jdbc.update("INSERT INTO place_import_candidate(id,job_id,ordinal,raw_name,raw_address,match_status,place_id) VALUES (?,?,0,?,?,?,?)",
                    UUID.randomUUID(), id, shared.candidate().name(), shared.candidate().address(), match.status(), match.placeId());
                jdbc.update("UPDATE place_import_job SET status='DONE',updated_at=clock_timestamp() WHERE id=?", id);
                notifications.placeImported(owner, id);
                return id;
            });
        } catch (DuplicateKeyException race) {
            jobId = jdbc.queryForObject("SELECT id FROM place_import_job WHERE owner_user_id=? AND request_id=?", UUID.class, owner, requestId);
        }
        return job(owner, jobId);
    }

    Job job(UUID owner, UUID jobId) {
        failStale(owner);
        List<String[]> rows = jdbc.query("SELECT status,failure_code FROM place_import_job WHERE id=? AND owner_user_id=? AND expires_at > clock_timestamp()",
            (rs, row) -> new String[] {rs.getString(1), rs.getString(2)}, jobId, owner);
        if (rows.isEmpty()) throw new PlaceCatalogException(404, "IMPORT_NOT_FOUND", "The link import was not found");
        List<Candidate> candidates = jdbc.query("SELECT ordinal,raw_name,raw_address,match_status,place_id FROM place_import_candidate WHERE job_id=? ORDER BY ordinal",
            (rs, row) -> new Candidate(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class)), jobId);
        return new Job(jobId, rows.get(0)[0], rows.get(0)[1], candidates);
    }

    private void failStale(UUID owner) {
        transaction.executeWithoutResult(status -> {
            List<UUID> stale = jdbc.queryForList("UPDATE place_import_job SET status='FAILED',failure_code='TIMEOUT',updated_at=clock_timestamp() WHERE owner_user_id=? "
                + "AND status IN ('QUEUED','RUNNING') AND updated_at < clock_timestamp() - interval '2 minutes' RETURNING id", UUID.class, owner);
            for (UUID jobId : stale) notifications.placeImported(owner, jobId);
        });
    }

    private void process(UUID jobId) {
        if (jdbc.update("UPDATE place_import_job SET status='RUNNING',updated_at=clock_timestamp() WHERE id=? AND status='QUEUED'", jobId) == 0) return;
        try {
            String code = jdbc.queryForObject("SELECT post_code FROM place_import_job WHERE id=?", String.class, jobId);
            Preview preview = fetchPreview(code);
            List<InstagramLink.Candidate> read = extractor.extract(preview.caption());
            List<InstagramLink.Candidate> found = read != null ? read : InstagramLink.candidates(preview.caption());
            byte[] thumbnail = found.isEmpty() ? null : thumbnail(preview.imageUrl());
            transaction.executeWithoutResult(status -> {
                if (thumbnail != null) jdbc.update("UPDATE place_import_job SET thumbnail_jpeg=? WHERE id=?", thumbnail, jobId);
                int ordinal = 0;
                for (InstagramLink.Candidate candidate : found) {
                    Match match = match(candidate);
                    jdbc.update("INSERT INTO place_import_candidate(id,job_id,ordinal,raw_name,raw_address,match_status,place_id) VALUES (?,?,?,?,?,?,?)",
                        UUID.randomUUID(), jobId, ordinal++, candidate.name(), candidate.address(), match.status(), match.placeId());
                }
                List<UUID> owner = jdbc.queryForList("UPDATE place_import_job SET status='DONE',updated_at=clock_timestamp() WHERE id=? AND status='RUNNING' "
                    + "RETURNING owner_user_id", UUID.class, jobId);
                if (!owner.isEmpty()) notifications.placeImported(owner.get(0), jobId);
            });
        } catch (ImportFailure failure) {
            fail(jobId, failure.code);
        } catch (RuntimeException unexpected) {
            fail(jobId, "IMPORT_FAILED");
        }
    }

    private void fail(UUID jobId, String code) {
        transaction.executeWithoutResult(status -> {
            List<UUID> owner = jdbc.queryForList("UPDATE place_import_job SET status='FAILED',failure_code=?,updated_at=clock_timestamp() WHERE id=? AND status='RUNNING' "
                + "RETURNING owner_user_id", UUID.class, code, jobId);
            if (!owner.isEmpty()) notifications.placeImported(owner.get(0), jobId);
        });
    }

    /**
     * LINK-IMPORT-003: adds an unmatched candidate as a new common Place after the user asked for it. The position is borrowed from a
     * catalog place at the same road address (no geocoding service); a place with the same name within 150 m is reused instead.
     */
    Candidate addPlace(UUID owner, UUID jobId, int ordinal) {
        return transaction.execute(status -> {
            List<Candidate> rows = jdbc.query("SELECT c.ordinal,c.raw_name,c.raw_address,c.match_status,c.place_id FROM place_import_candidate c "
                    + "JOIN place_import_job j ON j.id=c.job_id WHERE c.job_id=? AND c.ordinal=? AND j.owner_user_id=? AND j.status='DONE' "
                    + "AND j.expires_at > clock_timestamp() FOR UPDATE OF c",
                (rs, row) -> new Candidate(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class)), jobId, ordinal, owner);
            if (rows.isEmpty()) throw new PlaceCatalogException(404, "IMPORT_NOT_FOUND", "The link import was not found");
            Candidate candidate = rows.get(0);
            if (candidate.placeId() != null) return candidate;
            if (candidate.name() == null) throw new PlaceCatalogException(422, "PLACE_NAME_MISSING", "The candidate has no place name");
            Neighbor neighbor = neighbor(candidate.address());
            String normalizedName = SemasPlaceImporter.searchKey(candidate.name());
            List<UUID> nearby = jdbc.queryForList("SELECT id FROM place WHERE normalized_name=? AND location IS NOT NULL AND public.ST_DWithin(location,"
                + "public.ST_SetSRID(public.ST_MakePoint(?,?),4326)::public.geography,150) LIMIT 1", UUID.class, normalizedName,
                neighbor.longitude().doubleValue(), neighbor.latitude().doubleValue());
            UUID placeId = nearby.isEmpty() ? null : nearby.get(0);
            if (placeId == null) {
                placeId = UUID.randomUUID();
                String category = "사용자 추가 장소";
                jdbc.update("INSERT INTO place(id,source_type,source_key,name,normalized_name,category,normalized_category,region_label,normalized_region_label,"
                    + "address,road_address,latitude,longitude,sido_code,sigungu_code,sigungu_name,source_snapshot) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    placeId, USER_IMPORT_SOURCE, jobId + ":" + ordinal, candidate.name(), normalizedName, category, SemasPlaceImporter.searchKey(category),
                    neighbor.regionLabel(), neighbor.normalizedRegionLabel(), candidate.address(), neighbor.roadAddress(), neighbor.latitude(), neighbor.longitude(),
                    neighbor.sidoCode(), neighbor.sigunguCode(), neighbor.sigunguName(),
                    java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).format(java.time.format.DateTimeFormatter.BASIC_ISO_DATE));
                jdbc.update("INSERT INTO place_photo(place_id,jpeg,source,added_by_user_id) SELECT ?,thumbnail_jpeg,'INSTAGRAM_POST',? FROM place_import_job "
                    + "WHERE id=? AND thumbnail_jpeg IS NOT NULL", placeId, owner, jobId);
            }
            jdbc.update("UPDATE place_import_candidate SET place_id=?,match_status='MATCHED' WHERE job_id=? AND ordinal=?", placeId, jobId, ordinal);
            return new Candidate(ordinal, candidate.name(), candidate.address(), "MATCHED", placeId);
        });
    }

    /** The catalog place at the candidate's road address; when the caption omits the city, every match must share one district. */
    private Neighbor neighbor(String address) {
        String road = InstagramLink.roadPart(address), key = InstagramLink.roadKey(address);
        if (road == null) throw new PlaceCatalogException(422, "ADDRESS_NOT_FOUND", "The address could not be located");
        List<Neighbor> found = jdbc.query("SELECT road_address,latitude,longitude,sido_code,sigungu_code,sigungu_name,region_label,normalized_region_label FROM place "
                + "WHERE road_address LIKE ? ESCAPE '\\' AND latitude IS NOT NULL AND sigungu_code IS NOT NULL LIMIT 200",
            (rs, row) -> new Neighbor(rs.getString(1), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getString(4), rs.getString(5), rs.getString(6),
                rs.getString(7), rs.getString(8)),
            "%" + road.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        List<Neighbor> same = found.stream().filter(place -> key.equals(InstagramLink.roadKey(place.roadAddress()))).toList();
        List<Neighbor> named = same.stream().filter(place -> place.sigunguName() != null
            && java.util.Arrays.stream(place.sigunguName().split(" ")).anyMatch(address::contains)).toList();
        List<Neighbor> chosen = named.isEmpty() ? same : named;
        if (chosen.isEmpty()) throw new PlaceCatalogException(422, "ADDRESS_NOT_FOUND", "The address could not be located");
        if (chosen.stream().map(Neighbor::sigunguCode).distinct().count() > 1)
            throw new PlaceCatalogException(422, "ADDRESS_AMBIGUOUS", "The address matches several districts");
        return chosen.get(0);
    }

    /** The post's first photo, scaled to a small JPEG; only Instagram's CDN hosts are fetched, and any failure just means no thumbnail. */
    private byte[] thumbnail(String imageUrl) {
        try {
            if (imageUrl == null) return null;
            URI uri = URI.create(imageUrl);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
            if (!"https".equals(uri.getScheme()) || !(host.endsWith(".cdninstagram.com") || host.endsWith(".fbcdn.net"))) return null;
            HttpResponse<InputStream> response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20)).header("User-Agent", USER_AGENT).GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
            byte[] bytes;
            try (InputStream body = response.body()) { bytes = body.readNBytes(MAX_PHOTO_BYTES + 1); }
            if (response.statusCode() != 200 || bytes.length > MAX_PHOTO_BYTES) return null;
            return JpegImages.scaled(bytes, THUMBNAIL_EDGE, MAX_THUMBNAIL_BYTES);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception failure) {
            return null;
        }
    }

    private Preview fetchPreview(String code) throws ImportFailure {
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://www.instagram.com/p/" + code + "/")).timeout(Duration.ofSeconds(20))
            .header("User-Agent", USER_AGENT).header("Accept-Language", "ko-KR,ko;q=0.9").GET().build();
        HttpResponse<InputStream> response;
        try { response = http.send(request, HttpResponse.BodyHandlers.ofInputStream()); }
        catch (IOException exception) { throw new ImportFailure("FETCH_FAILED"); }
        catch (InterruptedException exception) { Thread.currentThread().interrupt(); throw new ImportFailure("FETCH_FAILED"); }
        int status = response.statusCode();
        if (status == 404) throw new ImportFailure("POST_NOT_FOUND");
        if (status >= 300 && status < 400) {
            String location = response.headers().firstValue("Location").orElse("");
            throw new ImportFailure(location.contains("/accounts/login") ? "LOGIN_REQUIRED" : "FETCH_FAILED");
        }
        if (status != 200) throw new ImportFailure("FETCH_FAILED");
        String html;
        try (InputStream body = response.body()) {
            byte[] bytes = body.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) throw new ImportFailure("FETCH_FAILED");
            html = new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException exception) { throw new ImportFailure("FETCH_FAILED"); }
        Matcher url = OG_URL.matcher(html), description = OG_DESCRIPTION.matcher(html);
        if (!description.find() || !url.find()) throw new ImportFailure("CAPTION_NOT_FOUND");
        String pageUrl = HtmlUtils.htmlUnescape(url.group(1));
        if (!pageUrl.contains("/p/" + code + "/") && !pageUrl.contains("/reel/" + code + "/")) throw new ImportFailure("CAPTION_MISMATCH");
        Matcher image = OG_IMAGE.matcher(html);
        return new Preview(InstagramLink.captionFromPreview(HtmlUtils.htmlUnescape(description.group(1))),
            image.find() ? HtmlUtils.htmlUnescape(image.group(1)) : null);
    }

    /** Same name at the same road address is a match; the same name elsewhere needs the user's check; no name match is unmatched. */
    private Match match(InstagramLink.Candidate candidate) {
        if (candidate.name() == null) return new Match("UNMATCHED", null);
        String key = SemasPlaceImporter.searchKey(candidate.name());
        List<NamedPlace> named = jdbc.query("SELECT id,coalesce(road_address,''),coalesce(address,'') FROM place WHERE normalized_name=? OR normalized_name=? LIMIT 50",
            (rs, row) -> new NamedPlace(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)), key, key.replace(" ", ""));
        if (named.isEmpty()) return new Match("UNMATCHED", null);
        String road = InstagramLink.roadKey(candidate.address());
        if (road != null) {
            List<NamedPlace> here = named.stream().filter(place -> InstagramLink.roadKey(place.roadAddress()) != null && road.equals(InstagramLink.roadKey(place.roadAddress()))
                || road.equals(InstagramLink.roadKey(place.address()))).toList();
            if (here.size() == 1) return new Match("MATCHED", here.get(0).id());
            if (!here.isEmpty()) return new Match("AMBIGUOUS", here.get(0).id());
        } else {
            String lot = MapShareLink.lotKey(candidate.address());
            List<NamedPlace> here = lot == null ? List.of() : named.stream().filter(place -> lot.equals(MapShareLink.lotKey(place.address()))).toList();
            if (here.size() == 1) return new Match("MATCHED", here.get(0).id());
            if (!here.isEmpty()) return new Match("AMBIGUOUS", here.get(0).id());
        }
        return new Match("AMBIGUOUS", named.get(0).id());
    }
}
