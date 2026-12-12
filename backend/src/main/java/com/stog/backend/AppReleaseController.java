package com.stog.backend;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
final class AppReleaseController {
    private final AppReleaseService releases;

    AppReleaseController(AppReleaseService releases) { this.releases = releases; }

    @GetMapping("/api/app/latest")
    ResponseEntity<Map<String, String>> latest(@RequestParam(required = false) String current) {
        return releases.latestSince(current)
            .map(release -> ResponseEntity.ok(Map.of("version_name", release.versionName(), "notes", release.notes(), "apk_url", release.apkUrl())))
            .orElseGet(() -> ResponseEntity.noContent().build());
    }
}
