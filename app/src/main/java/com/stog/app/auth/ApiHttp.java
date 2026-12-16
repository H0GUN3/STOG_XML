package com.stog.app.auth;

import androidx.annotation.Nullable;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import com.stog.app.auth.AuthApiClient.*;

import static com.stog.app.auth.AuthApiClient.MAX_RESPONSE_BYTES;
import static com.stog.app.auth.AuthApiClient.TIMEOUT_MILLIS;
import static com.stog.app.auth.AuthApiClient.UPLOAD_TIMEOUT_MILLIS;

/** C5: the HTTP calls behind {@link AuthApiClient}. It owns the connection the API thread may cut on cancel. */
final class ApiHttp {
    private final URI baseUri;
    volatile HttpURLConnection activeConnection;

    ApiHttp(URI baseUri) { this.baseUri = baseUri; }

    Response authenticatedMultipartRequest(String tripId, CoverUpload upload, String bearer) throws IOException, JSONException {
        byte[] command = new JSONObject().put("expected_plan_version", upload.expectedPlanVersion()).put("request_id", upload.requestId()).toString().getBytes(StandardCharsets.UTF_8);
        return multipartRequest("POST", "/api/trips/" + tripId + "/cover", List.of(upload.file()), "image", upload.mediaType(), "command", command, bearer);
    }
    /** Image parts first (all named {@code imagePart}), then the optional JSON part. */
    Response multipartRequest(String method, String path, List<File> files, String imagePart, String mediaType, @Nullable String jsonPart, @Nullable byte[] json, String bearer) throws IOException {
        if (!("image/jpeg".equals(mediaType) || "image/png".equals(mediaType))) throw new IOException("Invalid image type");
        for (File file : files) if (!file.isFile() || file.length() < 1 || file.length() > 8L * 1024L * 1024L) throw new IOException("Invalid image source");
        String boundary = "stog-" + UUID.randomUUID();
        byte[] imageHeader = ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + imagePart + "\"; filename=\"image\"\r\nContent-Type: " + mediaType + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] lineBreak = "\r\n".getBytes(StandardCharsets.US_ASCII);
        byte[] jsonHeader = jsonPart == null ? new byte[0] : ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + jsonPart + "\"\r\nContent-Type: application/json; charset=utf-8\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] jsonBody = json == null ? new byte[0] : json;
        byte[] end = ("--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII);
        long length = jsonPart == null ? 0 : jsonHeader.length + jsonBody.length + lineBreak.length;
        for (File file : files) length += imageHeader.length + file.length() + lineBreak.length;
        length += end.length;
        HttpURLConnection connection = (HttpURLConnection) URI.create(baseUri + path).toURL().openConnection(); activeConnection = connection;
        try {
            connection.setConnectTimeout(TIMEOUT_MILLIS); connection.setReadTimeout(UPLOAD_TIMEOUT_MILLIS); connection.setInstanceFollowRedirects(false); connection.setRequestMethod(method); connection.setRequestProperty("Accept", "application/json"); connection.setRequestProperty("Authorization", "Bearer " + bearer); connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary); connection.setUseCaches(false); connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(length);
            try (OutputStream output = connection.getOutputStream()) {
                byte[] buffer = new byte[8192];
                for (File file : files) {
                    output.write(imageHeader);
                    try (InputStream input = new FileInputStream(file)) { for (int read; (read = input.read(buffer)) != -1;) output.write(buffer, 0, read); }
                    output.write(lineBreak);
                }
                if (jsonPart != null) { output.write(jsonHeader); output.write(jsonBody); output.write(lineBreak); }
                output.write(end);
            }
            int status = connection.getResponseCode(); InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream(); return new Response(status, stream == null ? "" : readLimited(stream));
        } finally { activeConnection = null; connection.disconnect(); }
    }
    Response authenticatedImageRequest(String path, int cap, String bearer) throws IOException {
        if (!path.matches("/api/trips/[0-9a-f-]{36}/covers/[0-9a-f-]{36}/(file|thumbnail)") && !path.matches("/api/records/[0-9a-f-]{36}/(file|thumbnail)")
                && !path.matches("/api/posts/[0-9a-f-]{36}/photos/[0-9]{1,2}\\?thumbnail=(true|false)") && !path.matches("/api/users/[0-9a-f-]{36}/profile-image\\?thumbnail=(true|false)")
                && !path.matches("/api/trips/[0-9a-f-]{36}/photos/[0-9a-f-]{36}\\?thumbnail=(true|false)")
                && !path.matches("/api/places/[0-9a-f-]{36}/(web-photo|web-thumb|photo)")) throw new IOException("Invalid image path");
        HttpURLConnection connection = (HttpURLConnection) URI.create(baseUri + path).toURL().openConnection(); activeConnection = connection;
        try { connection.setConnectTimeout(TIMEOUT_MILLIS); connection.setReadTimeout(TIMEOUT_MILLIS); connection.setInstanceFollowRedirects(false); connection.setRequestMethod("GET"); connection.setRequestProperty("Accept", "image/*"); connection.setRequestProperty("Authorization", "Bearer " + bearer); connection.setUseCaches(false); int status = connection.getResponseCode(); InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream(); return status >= 400 ? new Response(status, stream == null ? "" : readLimited(stream)) : new Response(status, "", stream == null ? null : readLimitedBytes(stream, cap)); }
        finally { activeConnection = null; connection.disconnect(); }
    }
    Response authenticatedRequest(String method, String path, JSONObject body, String bearer) throws IOException {
        return authenticatedRequest(method, path, body, bearer, MAX_RESPONSE_BYTES);
    }
    Response authenticatedRequest(String method, String path, JSONObject body, String bearer, int responseCap) throws IOException {
        return openAuthenticated(method, path, body, bearer, responseCap, TIMEOUT_MILLIS, true);
    }
    /** {@code tracked} requests are the API thread's own and can be cut by a cancel; other threads leave that slot alone. */
    Response openAuthenticated(String method, String path, JSONObject body, String bearer, int responseCap, int readTimeout, boolean tracked) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(baseUri + path).toURL().openConnection();
        if (tracked) activeConnection = connection;
        try {
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(readTimeout);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + bearer);
            connection.setUseCaches(false);
            if (body != null) {
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setDoOutput(true);
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
            }
            int status = connection.getResponseCode();
            InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            return new Response(status, stream == null ? "" : readLimited(stream, responseCap));
        } finally {
            if (tracked) activeConnection = null;
            connection.disconnect();
        }
    }
    Response get(String path, String bearer) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(baseUri + path).toURL().openConnection();
        activeConnection = connection;
        try {
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("GET");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + bearer);
            connection.setUseCaches(false);
            int status = connection.getResponseCode();
            InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            return new Response(status, stream == null ? "" : readLimited(stream));
        } finally {
            activeConnection = null;
            connection.disconnect();
        }
    }
    Response request(String path, JSONObject body) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) URI.create(baseUri + path).toURL().openConnection();
        activeConnection = connection;
        try {
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setUseCaches(false);
            connection.setDoOutput(true);
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
            int status = connection.getResponseCode();
            if (status == HttpURLConnection.HTTP_NO_CONTENT) return new Response(status, "");
            InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            return new Response(status, stream == null ? "" : readLimited(stream));
        } finally {
            activeConnection = null;
            connection.disconnect();
        }
    }
    static byte[] readLimitedBytes(InputStream stream, int cap) throws IOException { try (stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) { byte[] buffer = new byte[8192]; int total = 0; for (int count; (count = stream.read(buffer)) != -1;) { total += count; if (total > cap) throw new IOException("Cover too large"); output.write(buffer, 0, count); } return output.toByteArray(); } }
    static String readLimited(InputStream stream) throws IOException { return readLimited(stream, MAX_RESPONSE_BYTES); }
    static String readLimited(InputStream stream, int cap) throws IOException {
        try (stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int total = 0;
            for (int count; (count = stream.read(buffer)) != -1;) {
                total += count;
                if (total > cap) throw new IOException("Response is too large");
                output.write(buffer, 0, count);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
