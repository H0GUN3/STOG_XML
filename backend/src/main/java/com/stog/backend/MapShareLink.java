package com.stog.backend;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LINK-IMPORT-004: a place shared from Kakao Map or Naver Map. The share text already carries the place name and its address, so the
 * server reads only that text; the short link is kept as an identifier and never fetched.
 * Kakao: "[카카오맵] 이름\n주소\n\nhttps://kko.to/CODE". Naver: "[네이버지도] 이름 주소 (상세) https://naver.me/CODE".
 */
final class MapShareLink {
    static final int MAX_TEXT = 2000;
    record Shared(String provider, String code, InstagramLink.Candidate candidate) {}

    private static final Pattern LINK = Pattern.compile("https://(kko\\.to|naver\\.me)/([A-Za-z0-9_-]{4,32})");
    private static final String REGION = "(?:서울|부산|대구|인천|광주|대전|울산|세종|경기|강원|충북|충청북도|충남|충청남도|전북|전라북도|전남|전라남도|경북|경상북도|경남|경상남도|제주)\\S*"
        + "(?:\\s+\\S+?(?:시|군|구))?(?:\\s+\\S+?구)?";
    private static final String ROAD = "\\s+\\S+?(?:로|길)\\s*\\d+(?:-\\d+)?(?:\\s*\\([^()]{1,20}\\))?";
    /** Lot-number form Kakao uses for parks and lakes: optional town (읍/면), then 동/리/가 and the lot number ("나운동 1223-4", "산 12"). */
    private static final String LOT = "(?:\\s+\\S+?(?:읍|면))?\\s+\\S+?(?:동|리|가)\\s+(?:산\\s*)?\\d+(?:-\\d+)?";
    /** A Korean address: province or metropolitan city with optional city/county/district, then a road address or, failing that, a lot number. */
    private static final Pattern ADDRESS = Pattern.compile(REGION + "(?:" + ROAD + "|" + LOT + ")");
    private static final Pattern LOT_KEY = Pattern.compile("(\\S+?(?:동|리|가))\\s+(산\\s*)?(\\d+(?:-\\d+)?)");

    private MapShareLink() { }

    /** Village and lot number without spaces ("나운동1223-4"), to compare lot-number addresses; null when absent. */
    static String lotKey(String address) {
        if (address == null) return null;
        Matcher matcher = LOT_KEY.matcher(address);
        return matcher.find() ? matcher.group(1) + (matcher.group(2) == null ? "" : "산") + matcher.group(3) : null;
    }

    /** Null unless the link is a Kakao or Naver short link that appears in a share text with the matching app tag, a name and an address. */
    static Shared parse(String url, String text) {
        if (url == null || text == null || text.length() > MAX_TEXT) return null;
        Matcher link = LINK.matcher(url.strip());
        if (!link.matches() || !text.contains(link.group())) return null;
        boolean kakao = "kko.to".equals(link.group(1));
        String tag = kakao ? "[카카오맵]" : "[네이버지도]";
        int at = text.indexOf(tag);
        if (at < 0) return null;
        String body = text.substring(at + tag.length()).replace(link.group(), " ").replaceAll("\\s+", " ").strip();
        Matcher address = ADDRESS.matcher(body);
        if (!address.find()) return null;
        String name = body.substring(0, address.start()).strip();
        String road = address.group().strip();
        if (name.isEmpty() || name.length() > 200 || road.length() > 300) return null;
        return new Shared(kakao ? "KAKAO_MAP" : "NAVER_MAP", link.group(2), new InstagramLink.Candidate(name, road));
    }
}
