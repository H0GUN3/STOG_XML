package com.stog.app;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Crash reports go to Firebase Crashlytics with the stack trace and the exception message. A message can quote a URL or an
 * invite link, so token-shaped text is masked before Crashlytics sees the crash; no user id or custom key is ever attached.
 */
final class CrashReports {
    private static final Pattern SECRET = Pattern.compile("(?i)((?:access_|refresh_|invitation_)?token=)[^&\\s]+|[A-Za-z0-9_-]{40,}");
    private static final int MAX_CAUSES = 8;

    private CrashReports() {}

    /**
     * Wraps the handler Crashlytics installed while FirebaseApp started, so it receives the masked crash. If masking itself fails,
     * the original crash still goes on: a throwing handler never reaches the system's kill step, and the app would hang instead.
     */
    static void install() {
        Thread.UncaughtExceptionHandler crashlytics = Thread.getDefaultUncaughtExceptionHandler();
        if (crashlytics == null) return;
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            Throwable reported;
            try { reported = masked(error, 0); } catch (Throwable maskFailure) { reported = error; }
            crashlytics.uncaughtException(thread, reported);
        });
    }

    static Throwable masked(Throwable error, int depth) {
        if (error == null || depth >= MAX_CAUSES) return null;
        Throwable cause = error.getCause() == error ? null : masked(error.getCause(), depth + 1);
        String message = error.getMessage();
        String clean = message == null ? null : mask(message);
        if (java.util.Objects.equals(message, clean) && cause == error.getCause()) return error;
        Masked copy = new Masked(error.getClass().getName() + (clean == null ? "" : ": " + clean), cause);
        copy.setStackTrace(error.getStackTrace());
        return copy;
    }

    static String mask(String text) {
        Matcher matcher = SECRET.matcher(text);
        StringBuffer out = new StringBuffer();
        while (matcher.find()) matcher.appendReplacement(out, Matcher.quoteReplacement((matcher.group(1) == null ? "" : matcher.group(1)) + "<masked>"));
        return matcher.appendTail(out).toString();
    }

    private static final class Masked extends RuntimeException {
        Masked(String message, Throwable cause) { super(message, cause); }
    }
}
