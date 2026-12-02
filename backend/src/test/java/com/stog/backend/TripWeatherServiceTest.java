package com.stog.backend;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

class TripWeatherServiceTest {
    private static final LocalDate DAY = LocalDate.of(2026, 12, 5);

    @Test
    void convertsToKmaGrid() {
        assertArrayEquals(new int[] {60, 127}, TripWeatherService.grid(37.5665, 126.9780));
    }

    @Test
    void describesRainStartingInTheAfternoon() {
        List<TripWeatherService.Hour> hours = List.of(hour(9, 20, 0, 8), hour(12, 30, 0, 11), hour(15, 80, 1, 12), hour(18, 70, 1, 10));
        assertEquals("12월 5일 오후 3시부터 비 예보 (강수확률 최고 80%, 기온 8~12°C)", TripWeatherService.summary(DAY, hours));
    }

    @Test
    void staysSilentOnADryDay() {
        assertNull(TripWeatherService.summary(DAY, List.of(hour(9, 10, 0, 5), hour(15, 30, 0, 9), hour(6, 90, 1, 3))));
    }

    private static TripWeatherService.Hour hour(int hour, int chance, int type, int temperature) {
        return new TripWeatherService.Hour(DAY, hour, chance, type, temperature);
    }
}
