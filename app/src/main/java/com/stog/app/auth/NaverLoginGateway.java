package com.stog.app.auth;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.net.Uri;
import android.util.Base64;

import androidx.browser.customtabs.CustomTabsIntent;

import com.stog.app.AppConfig;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;

/**
 * Naver sign-in through the STOG server (C1-03). The server holds the Naver client secret, so the app only opens the
 * server's start page in a browser tab and waits for the browser to come back to {@code stog://auth/naver} with a
 * one-time code.
 *
 * <p>The code alone signs nobody in: the server accepts it only together with the verifier made here, whose hash went out
 * with the start request. A code caught by another app that claims the same link, or one pushed at this app from outside,
 * is therefore worthless. Everything here runs on the main thread.
 */
public final class NaverLoginGateway implements AuthStateMachine.ProviderGateway {
    private static final int BASE64_URL = Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING;
    private static final String HANDOFF_CODE = "[A-Za-z0-9_-]{43}";
    /** The round trip in progress. Static because the browser's answer reaches the Activity, not this gateway. */
    private static Pending pending;

    private final WeakReference<Activity> activity;

    public NaverLoginGateway(Activity activity) { this.activity = new WeakReference<>(activity); }

    @Override public String provider() { return "naver"; }

    @Override public void login(AuthStateMachine.LoginCallback callback) { open("login", callback); }

    @Override public void link(AuthStateMachine.LoginCallback callback) { open("link", callback); }

    /** The sign-in happened in the browser, so nothing of it is kept on the device. */
    @Override public void cleanup(AuthStateMachine.CompletionCallback callback) { callback.completed(true); }

    /** True for the browser's answer link, so the caller never treats it as some other link. */
    public static boolean isAnswer(Uri link) {
        return "stog".equals(link.getScheme()) && "auth".equals(link.getHost()) && "/naver".equals(link.getPath());
    }

    /**
     * Takes the browser's answer. False when no round trip was waiting for it: the app was closed while the browser was
     * open, so the sign-in it started is gone and the user has to start again.
     */
    public static boolean receive(Uri link) {
        Pending waiting = take();
        if (waiting == null) return false;
        String code = link.getQueryParameter("code");
        if (code != null && code.matches(HANDOFF_CODE)) waiting.callback.succeeded(code + "." + waiting.verifier);
        else if ("cancelled".equals(link.getQueryParameter("error"))) waiting.callback.cancelled();
        else waiting.callback.failed();
        return true;
    }

    /** The app is in front again. An answer is always delivered before this, so a round trip still waiting was closed by the user. */
    public static void returned() {
        Pending waiting = take();
        if (waiting != null) waiting.callback.cancelled();
    }

    private void open(String purpose, AuthStateMachine.LoginCallback callback) {
        Activity host = activity.get();
        if (host == null || host.isFinishing()) {
            callback.cancelled();
            return;
        }
        returned();
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        String verifier = Base64.encodeToString(random, BASE64_URL);
        Uri start = Uri.parse(AppConfig.serverBaseUri().toString()).buildUpon()
            .appendEncodedPath("api/auth/naver/start")
            .appendQueryParameter("purpose", purpose)
            .appendQueryParameter("challenge", Base64.encodeToString(sha256(verifier), BASE64_URL))
            .build();
        pending = new Pending(verifier, callback);
        try {
            new CustomTabsIntent.Builder().build().launchUrl(host, start);
        } catch (ActivityNotFoundException noBrowser) {
            take();
            callback.failed();
        }
    }

    private static Pending take() {
        Pending waiting = pending;
        pending = null;
        return waiting;
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Pending(String verifier, AuthStateMachine.LoginCallback callback) {}
}
