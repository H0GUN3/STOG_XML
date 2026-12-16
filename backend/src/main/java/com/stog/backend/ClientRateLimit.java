package com.stog.backend;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Per-client request count in one-minute windows for unauthenticated endpoints. The client is the address Cloudflare saw, else the peer. */
final class ClientRateLimit {
    private static final int MAX_CLIENTS = 10_000;
    private final int perMinute;
    private final Map<String, long[]> windows = new ConcurrentHashMap<>();

    ClientRateLimit(int perMinute) {
        this.perMinute = perMinute;
    }

    /** Counts this request; false once the client is over the limit for the current minute. */
    boolean allow(HttpServletRequest request) {
        String forwarded = request.getHeader("CF-Connecting-IP");
        String client = forwarded == null || forwarded.isBlank() ? request.getRemoteAddr() : forwarded.trim();
        long minute = System.currentTimeMillis() / 60_000;
        if (windows.size() > MAX_CLIENTS) windows.clear();
        long[] window = windows.compute(client, (key, value) ->
            value == null || value[0] != minute ? new long[] {minute, 1} : new long[] {minute, value[1] + 1});
        return window[1] <= perMinute;
    }
}
