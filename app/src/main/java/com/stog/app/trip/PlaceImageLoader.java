package com.stog.app.trip;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import com.stog.app.auth.AuthApiClient;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Loads place images off the main thread: public TourAPI images directly, and STOG's own place/post photo paths through the signed-in
 * client. The view's tag decides whether a late result still applies.
 */
final class PlaceImageLoader {
    private static final Set<String> ALLOWED_HOSTS = Set.of("tong.visitkorea.or.kr");
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final ExecutorService WORKER = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };

    private PlaceImageLoader() {}

    static void bind(ImageView view, String url, int maxEdge) {
        view.setImageDrawable(null);
        boolean own = url != null && url.startsWith("/api/");
        if (!own && !allowed(url)) { view.setTag(null); view.setVisibility(View.GONE); return; }
        view.setTag(url); view.setVisibility(View.VISIBLE);
        Bitmap cached = CACHE.get(url);
        if (cached != null) { view.setImageBitmap(cached); return; }
        WeakReference<ImageView> target = new WeakReference<>(view);
        if (own) {
            com.stog.app.StogApplication.api(view.getContext()).placeImage(url, result -> {
                Bitmap bitmap = result.outcome() == AuthApiClient.CoverImageOutcome.CONTENT ? result.bitmap() : null;
                if (bitmap != null) CACHE.put(url, bitmap);
                ImageView current = target.get();
                if (current == null || !url.equals(current.getTag())) return;
                if (bitmap == null) current.setVisibility(View.GONE); else current.setImageBitmap(bitmap);
            });
            return;
        }
        WORKER.execute(() -> {
            Bitmap bitmap = fetch(url, maxEdge);
            if (bitmap != null) CACHE.put(url, bitmap);
            MAIN.post(() -> {
                ImageView current = target.get();
                if (current == null || !url.equals(current.getTag())) return;
                if (bitmap == null) current.setVisibility(View.GONE); else current.setImageBitmap(bitmap);
            });
        });
    }

    private static boolean allowed(String url) {
        if (url == null) return false;
        try { URL parsed = new URL(url); return "https".equals(parsed.getProtocol()) && ALLOWED_HOSTS.contains(parsed.getHost()); }
        catch (IOException exception) { return false; }
    }

    private static Bitmap fetch(String url, int maxEdge) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setInstanceFollowRedirects(false); connection.setConnectTimeout(10_000); connection.setReadTimeout(15_000);
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK || connection.getContentLengthLong() > MAX_BYTES) return null;
            byte[] bytes = readLimited(connection.getInputStream());
            return bytes.length == 0 ? null : AuthApiClient.decodeBounded(bytes, maxEdge);
        } catch (IOException | RuntimeException exception) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static byte[] readLimited(InputStream stream) throws IOException {
        try (stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192]; int total = 0;
            for (int count; (count = stream.read(buffer)) != -1;) { total += count; if (total > MAX_BYTES) throw new IOException("Image too large"); output.write(buffer, 0, count); }
            return output.toByteArray();
        }
    }
}
