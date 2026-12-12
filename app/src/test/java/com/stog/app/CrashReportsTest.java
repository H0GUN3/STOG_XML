package com.stog.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import org.junit.Test;

public final class CrashReportsTest {
    @Test public void masksInviteTokensAndTokenParameters() {
        String token = "Abcdefghijklmnopqrstuvwxyz0123456789_-ABCDE";
        assertEquals("open https://invite.genn.club/join#<masked> failed",
            CrashReports.mask("open https://invite.genn.club/join#" + token + " failed"));
        assertEquals("GET /route?access_token=<masked>&profile=walking",
            CrashReports.mask("GET /route?access_token=pk.secret.value&profile=walking"));
    }

    @Test public void keepsCleanExceptionsUntouched() {
        IllegalStateException clean = new IllegalStateException("view not created");
        assertSame(clean, CrashReports.masked(clean, 0));
    }

    @Test public void masksCauseAndKeepsStackTrace() {
        RuntimeException error = new RuntimeException("wrapper", new IllegalArgumentException("token=abc123"));
        Throwable masked = CrashReports.masked(error, 0);
        assertEquals("java.lang.IllegalArgumentException: token=<masked>", masked.getCause().getMessage());
        assertEquals(error.getStackTrace()[0], masked.getStackTrace()[0]);
    }
}
