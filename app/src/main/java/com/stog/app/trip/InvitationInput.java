package com.stog.app.trip;

import java.net.URI;
/** Memory-only invitation capability parser. It deliberately exposes no token formatting for UI. */
public final class InvitationInput {
    private static final String HOST = com.stog.app.BuildConfig.STOG_INVITE_HOST;
    private InvitationInput() { }

    private static java.util.regex.Pattern sharedLink(String host) {
        return java.util.regex.Pattern.compile("stog://trip-invitations/\\S*|https://" + java.util.regex.Pattern.quote(host) + "/join/?#\\S*");
    }

    public static boolean containsLink(String text) { return text != null && sharedLink(HOST).matcher(text).find(); }

    public static String parse(String raw) { return parse(raw, HOST); }

    static String parse(String raw, String host) {
        if (raw == null) return null;
        String value = raw.trim();
        java.util.regex.Matcher shared = sharedLink(host).matcher(value);
        if (shared.find()) value = shared.group();
        String token = value;
        if (value.contains("://")) {
            try {
                URI uri = URI.create(value);
                if ("https".equals(uri.getScheme())) {
                    if (!host.equals(uri.getHost()) || uri.getUserInfo() != null || uri.getPort() != -1 || uri.getQuery() != null
                            || !("/join".equals(uri.getPath()) || "/join/".equals(uri.getPath())) || uri.getFragment() == null) return null;
                    value = uri.getFragment();
                } else if (!"stog".equals(uri.getScheme()) || !"trip-invitations".equals(uri.getHost())
                        || uri.getUserInfo() != null || uri.getPort() != -1 || uri.getQuery() != null
                        || uri.getFragment() != null || uri.getPath() == null
                        || !uri.getPath().matches("/[A-Za-z0-9_-]{43}")) return null;
                else value = uri.getPath().substring(1);
                token = value;
            } catch (IllegalArgumentException exception) { return null; }
        }
        if (!token.matches("[A-Za-z0-9_-]{43}")) return null;
        // A 43-character unpadded Base64URL value represents exactly 32 bytes only when
        // its final sextet has no noncanonical unused bits. This avoids API-26 java.util.Base64.
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        return (alphabet.indexOf(token.charAt(42)) & 3) == 0 ? token : null;
    }
}
