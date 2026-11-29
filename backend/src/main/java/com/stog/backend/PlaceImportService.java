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

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> { Thread thread = new Thread(runnable, "place-import"); thread.setDaemon(true); return thread; });

    record Job(UUID jobId, String status, String failureCode, List<Candidate> candidates) {}
    record Candidate(String name, String address, String matchStatus, UUID placeId) {}
    private record Match(String status, UUID placeId) {}
    private record NamedPlace(UUID id, String roadAddress, String address) {}
    private static final class ImportFailure extends Exception { final String code; ImportFailure(String code) { super(code, null, false, false); this.code = code; } }

    PlaceImportService(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
    }

    @PreDestroy
    void stop() { worker.shutdownNow(); }

    Job submit(UUID owner, String url, UUID requestId) {
        String code = InstagramLink.postCode(url);
        if (code == null) throw new PlaceCatalogException(400, "UNSUPPORTED_LINK", "Only Instagram post links are supported");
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

    Job job(UUID owner, UUID jobId) {
        failStale(owner);
        List<String[]> rows = jdbc.query("SELECT status,failure_code FROM place_import_job WHERE id=? AND owner_user_id=? AND expires_at > clock_timestamp()",
            (rs, row) -> new String[] {rs.getString(1), rs.getString(2)}, jobId, owner);
        if (rows.isEmpty()) throw new PlaceCatalogException(404, "IMPORT_NOT_FOUND", "The link import was not found");
        List<Candidate> candidates = jdbc.query("SELECT raw_name,raw_address,match_status,place_id FROM place_import_candidate WHERE job_id=? ORDER BY ordinal",
            (rs, row) -> new Candidate(rs.getString(1), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class)), jobId);
        return new Job(jobId, rows.get(0)[0], rows.get(0)[1], candidates);
    }

    private void failStale(UUID owner) {
        jdbc.update("UPDATE place_import_job SET status='FAILED',failure_code='TIMEOUT',updated_at=clock_timestamp() WHERE owner_user_id=? "
            + "AND status IN ('QUEUED','RUNNING') AND updated_at < clock_timestamp() - interval '2 minutes'", owner);
    }

    private void process(UUID jobId) {
        if (jdbc.update("UPDATE place_import_job SET status='RUNNING',updated_at=clock_timestamp() WHERE id=? AND status='QUEUED'", jobId) == 0) return;
        try {
            String code = jdbc.queryForObject("SELECT post_code FROM place_import_job WHERE id=?", String.class, jobId);
            List<InstagramLink.Candidate> found = InstagramLink.candidates(fetchCaption(code));
            transaction.executeWithoutResult(status -> {
                int ordinal = 0;
                for (InstagramLink.Candidate candidate : found) {
                    Match match = match(candidate);
                    jdbc.update("INSERT INTO place_import_candidate(id,job_id,ordinal,raw_name,raw_address,match_status,place_id) VALUES (?,?,?,?,?,?,?)",
                        UUID.randomUUID(), jobId, ordinal++, candidate.name(), candidate.address(), match.status(), match.placeId());
                }
                jdbc.update("UPDATE place_import_job SET status='DONE',updated_at=clock_timestamp() WHERE id=? AND status='RUNNING'", jobId);
            });
        } catch (ImportFailure failure) {
            fail(jobId, failure.code);
        } catch (RuntimeException unexpected) {
            fail(jobId, "IMPORT_FAILED");
        }
    }

    private void fail(UUID jobId, String code) {
        jdbc.update("UPDATE place_import_job SET status='FAILED',failure_code=?,updated_at=clock_timestamp() WHERE id=? AND status='RUNNING'", code, jobId);
    }

    private String fetchCaption(String code) throws ImportFailure {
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
        return InstagramLink.captionFromPreview(HtmlUtils.htmlUnescape(description.group(1)));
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
        }
        return new Match("AMBIGUOUS", named.get(0).id());
    }
}
