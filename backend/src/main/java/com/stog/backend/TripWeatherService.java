package com.stog.backend;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * AI-RECOMMEND-001 weather: the KMA short-term forecast (data.go.kr, free) for a trip's area. Only days worth telling are
 * described (rain or snow during the day, or a high chance of it), as server-written text; any failure means no weather.
 */
@Component
class TripWeatherService {
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final String ENDPOINT = "https://apis.data.go.kr/1360000/VilageFcstInfoService_2.0/getVilageFcst";
    private static final int[] BASE_HOURS = {2, 5, 8, 11, 14, 17, 20, 23};
    private static final int RELEASE_DELAY_MINUTES = 15;
    private static final int DAY_FROM = 9, DAY_TO = 21;
    private static final int LIKELY_RAIN_PERCENT = 60;
    private static final int FORECAST_DAYS = 3;
    private static final int MAX_CACHE = 200;
    private static final int MAX_BODY_CHARS = 2_000_000;

    record Hour(LocalDate date, int hour, int rainChance, int rainType, Integer temperature) {}
    private record Key(int nx, int ny, String base) {}

    private final String serviceKey;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json = JsonMapper.builder().build();
    private final Map<Key, List<Hour>> cache = new ConcurrentHashMap<>();

    TripWeatherService(@Value("${stog.weather.service-key:}") String serviceKey) {
        String key = serviceKey.strip();
        this.serviceKey = key.contains("%") ? URLDecoder.decode(key, StandardCharsets.UTF_8) : key;
    }

    List<String> notices(double latitude, double longitude, LocalDate start, LocalDate end) {
        if (serviceKey.isEmpty() || start == null || end == null) return List.of();
        ZonedDateTime now = ZonedDateTime.now(SEOUL);
        LocalDate today = now.toLocalDate(), last = today.plusDays(FORECAST_DAYS);
        LocalDate from = start.isAfter(today) ? start : today, to = end.isBefore(last) ? end : last;
        if (from.isAfter(to)) return List.of();
        int[] grid = grid(latitude, longitude);
        List<Hour> hours = forecast(grid[0], grid[1], now);
        List<String> lines = new ArrayList<>();
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1)) {
            String line = summary(day, hours);
            if (line != null) lines.add(line);
        }
        return lines;
    }

    /** The day's notable weather between 9 and 21 o'clock, or null when it is dry with a low chance of rain. */
    static String summary(LocalDate day, List<Hour> hours) {
        List<Hour> daytime = hours.stream().filter(h -> h.date().equals(day) && h.hour() >= DAY_FROM && h.hour() <= DAY_TO)
            .sorted(Comparator.comparingInt(Hour::hour)).toList();
        if (daytime.isEmpty()) return null;
        int highest = daytime.stream().mapToInt(Hour::rainChance).max().orElse(0);
        Hour wet = daytime.stream().filter(h -> h.rainType() > 0).findFirst().orElse(null);
        Hour likely = daytime.stream().filter(h -> h.rainChance() >= LIKELY_RAIN_PERCENT).findFirst().orElse(null);
        if (wet == null && likely == null) return null;
        Hour first = wet != null ? wet : likely;
        String kind = wet == null ? "비" : switch (wet.rainType()) { case 2 -> "비나 눈"; case 3 -> "눈"; case 4 -> "소나기"; default -> "비"; };
        String when = first.hour() > daytime.get(0).hour() ? clock(first.hour()) + "부터 " : "";
        StringBuilder line = new StringBuilder().append(day.getMonthValue()).append("월 ").append(day.getDayOfMonth()).append("일 ")
            .append(when).append(kind).append(wet == null ? " 가능성" : " 예보").append(" (강수확률 최고 ").append(highest).append("%");
        List<Integer> temperatures = daytime.stream().map(Hour::temperature).filter(t -> t != null).toList();
        if (!temperatures.isEmpty())
            line.append(", 기온 ").append(temperatures.stream().min(Integer::compare).get()).append("~").append(temperatures.stream().max(Integer::compare).get()).append("°C");
        return line.append(")").toString();
    }

    private static String clock(int hour) {
        return hour < 12 ? "오전 " + hour + "시" : hour == 12 ? "낮 12시" : "오후 " + (hour - 12) + "시";
    }

    /** KMA's Lambert conformal conic grid (5 km), as published with the forecast service. */
    static int[] grid(double latitude, double longitude) {
        double degrad = Math.PI / 180.0, re = 6371.00877 / 5.0;
        double slat1 = 30.0 * degrad, slat2 = 60.0 * degrad, olon = 126.0 * degrad, olat = 38.0 * degrad;
        double sn = Math.log(Math.cos(slat1) / Math.cos(slat2)) / Math.log(Math.tan(Math.PI * 0.25 + slat2 * 0.5) / Math.tan(Math.PI * 0.25 + slat1 * 0.5));
        double sf = Math.pow(Math.tan(Math.PI * 0.25 + slat1 * 0.5), sn) * Math.cos(slat1) / sn;
        double ro = re * sf / Math.pow(Math.tan(Math.PI * 0.25 + olat * 0.5), sn);
        double ra = re * sf / Math.pow(Math.tan(Math.PI * 0.25 + latitude * degrad * 0.5), sn);
        double theta = longitude * degrad - olon;
        if (theta > Math.PI) theta -= 2.0 * Math.PI;
        if (theta < -Math.PI) theta += 2.0 * Math.PI;
        theta *= sn;
        return new int[] {(int) Math.floor(ra * Math.sin(theta) + 43 + 0.5), (int) Math.floor(ro - ra * Math.cos(theta) + 136 + 0.5)};
    }

    private List<Hour> forecast(int nx, int ny, ZonedDateTime now) {
        ZonedDateTime released = now.minusMinutes(RELEASE_DELAY_MINUTES);
        int baseHour = -1;
        for (int hour : BASE_HOURS) if (hour <= released.getHour()) baseHour = hour;
        LocalDate baseDate = released.toLocalDate();
        if (baseHour < 0) { baseHour = 23; baseDate = baseDate.minusDays(1); }
        String date = baseDate.format(DateTimeFormatter.BASIC_ISO_DATE), time = String.format(java.util.Locale.ROOT, "%02d00", baseHour);
        Key key = new Key(nx, ny, date + time);
        List<Hour> cached = cache.get(key);
        if (cached != null) return cached;
        List<Hour> fetched = fetch(nx, ny, date, time);
        if (!fetched.isEmpty()) {
            if (cache.size() >= MAX_CACHE) cache.clear();
            cache.put(key, fetched);
        }
        return fetched;
    }

    private List<Hour> fetch(int nx, int ny, String date, String time) {
        String url = ENDPOINT + "?serviceKey=" + URLEncoder.encode(serviceKey, StandardCharsets.UTF_8) + "&pageNo=1&numOfRows=1500&dataType=JSON"
            + "&base_date=" + date + "&base_time=" + time + "&nx=" + nx + "&ny=" + ny;
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200 || response.body().length() > MAX_BODY_CHARS) return List.of();
            JsonNode root = json.readTree(response.body()).path("response");
            if (!"00".equals(root.path("header").path("resultCode").asString(""))) return List.of();
            Map<String, Hour> byTime = new TreeMap<>();
            for (JsonNode item : root.path("body").path("items").path("item")) {
                String day = item.path("fcstDate").asString(""), at = item.path("fcstTime").asString("");
                if (day.length() != 8 || at.length() != 4) continue;
                Hour hour = byTime.computeIfAbsent(day + at, ignored -> new Hour(LocalDate.parse(day, DateTimeFormatter.BASIC_ISO_DATE),
                    Integer.parseInt(at.substring(0, 2)), 0, 0, null));
                int value;
                try { value = (int) Math.round(Double.parseDouble(item.path("fcstValue").asString(""))); }
                catch (NumberFormatException notNumber) { continue; }
                switch (item.path("category").asString("")) {
                    case "POP" -> hour = new Hour(hour.date(), hour.hour(), value, hour.rainType(), hour.temperature());
                    case "PTY" -> hour = new Hour(hour.date(), hour.hour(), hour.rainChance(), value, hour.temperature());
                    case "TMP" -> hour = new Hour(hour.date(), hour.hour(), hour.rainChance(), hour.rainType(), value);
                    default -> { continue; }
                }
                byTime.put(day + at, hour);
            }
            return List.copyOf(byTime.values());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (Exception unavailable) {
            return List.of();
        }
    }
}
