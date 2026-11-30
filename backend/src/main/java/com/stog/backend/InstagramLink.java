package com.stog.backend;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Instagram post links and captions: URL validation, caption extraction from the share preview, and place candidates. */
final class InstagramLink {
    static final int MAX_CANDIDATES = 10;
    private static final Set<String> HOSTS = Set.of("instagram.com", "www.instagram.com", "m.instagram.com");
    private static final Pattern POST_PATH = Pattern.compile("^/(?:[A-Za-z0-9._]{1,30}/)?(?:p|reel|reels)/([A-Za-z0-9_-]{5,40})/?$");
    private static final Pattern ADDRESS_LABEL = Pattern.compile("^(?:주소|위치)\\s*[:：]\\s*(.+)$");
    private static final Pattern ROAD = Pattern.compile("([가-힣A-Za-z0-9]+(?:로|길))\\s*(\\d+(?:-\\d+)?)");

    record Candidate(String name, String address) {}

    private InstagramLink() {}

    static String postCode(String url) {
        if (url == null || url.length() > 2048) return null;
        try {
            URI uri = new URI(url.strip());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || !HOSTS.contains(uri.getHost().toLowerCase())
                    || uri.getUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getRawPath() == null) return null;
            Matcher matcher = POST_PATH.matcher(uri.getRawPath());
            return matcher.matches() ? matcher.group(1) : null;
        } catch (Exception exception) {
            return null;
        }
    }

    /** The share preview reads `N likes, M comments - user on date: "caption".`; anything else is used whole. */
    static String captionFromPreview(String description) {
        int start = description.indexOf(": \"");
        int end = description.lastIndexOf('"');
        return start >= 0 && end > start + 3 ? description.substring(start + 3, end) : description;
    }

    /** A 📍/📌 line or a "주소:" line is an address; the nearest text line above it is the place name. */
    static List<Candidate> candidates(String caption) {
        String[] lines = caption.split("\\R");
        List<Candidate> found = new ArrayList<>();
        for (int index = 0; index < lines.length && found.size() < MAX_CANDIDATES; index++) {
            String address = address(lines[index]);
            if (address == null) continue;
            String name = null;
            for (int previous = index - 1; previous >= Math.max(0, index - 2) && name == null; previous--) {
                String text = withoutLeadingSymbols(lines[previous]);
                if (!text.isEmpty() && address(lines[previous]) == null) name = limit(text, 200);
            }
            found.add(new Candidate(name, limit(address, 300)));
        }
        return found;
    }

    /** Road name plus building number without spaces ("설림길68-6"), used to compare addresses; null when absent. */
    static String roadKey(String address) {
        if (address == null) return null;
        Matcher matcher = ROAD.matcher(address);
        return matcher.find() ? matcher.group(1) + matcher.group(2) : null;
    }

    /** "미제길 25" as written in catalog road addresses, for a LIKE lookup; null when absent. */
    static String roadPart(String address) {
        if (address == null) return null;
        Matcher matcher = ROAD.matcher(address);
        return matcher.find() ? matcher.group(1) + " " + matcher.group(2) : null;
    }

    private static String address(String line) {
        String trimmed = line.strip();
        if (trimmed.startsWith("📍") || trimmed.startsWith("📌")) {
            String text = withoutLeadingSymbols(trimmed);
            return text.isEmpty() ? null : text;
        }
        Matcher labelled = ADDRESS_LABEL.matcher(withoutLeadingSymbols(trimmed));
        return labelled.matches() ? labelled.group(1).strip() : null;
    }

    private static String withoutLeadingSymbols(String line) {
        int offset = 0;
        while (offset < line.length() && !Character.isLetterOrDigit(line.codePointAt(offset))) offset += Character.charCount(line.codePointAt(offset));
        return line.substring(offset).strip();
    }

    private static String limit(String value, int maximum) {
        return value.codePointCount(0, value.length()) <= maximum ? value : value.substring(0, value.offsetByCodePoints(0, maximum));
    }
}
