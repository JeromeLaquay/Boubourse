package fr.boubourse.service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;

public final class MarketDates {
    public static final ZoneId MARKET_ZONE = ZoneId.of("Europe/Paris");

    private MarketDates() {
    }

    public static LocalDate today() {
        return LocalDate.now(MARKET_ZONE);
    }

    public static LocalDate latestCompletedSessionDate() {
        LocalDate today = today();
        if (LocalTime.now(MARKET_ZONE).isBefore(LocalTime.of(18, 0))) {
            return previousWeekday(today.minusDays(1));
        }
        return previousWeekday(today);
    }

    public static LocalDate currentTargetDate() {
        LocalDate today = today();
        return previousWeekday(today);
    }

    public static LocalDate nextWeekday(LocalDate date) {
        LocalDate candidate = date;
        while (candidate.getDayOfWeek().getValue() > 5) {
            candidate = candidate.plusDays(1);
        }
        return candidate;
    }

    public static LocalDate previousWeekday(LocalDate date) {
        LocalDate candidate = date;
        while (candidate.getDayOfWeek().getValue() > 5) {
            candidate = candidate.minusDays(1);
        }
        return candidate;
    }
}
