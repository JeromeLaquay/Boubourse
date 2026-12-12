package fr.boubourse.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ForecastCalculatorTest {
    @Test
    void excludesForecastDateFromTrainingData() {
        LocalDate first = LocalDate.parse("2026-01-05");
        List<ForecastCalculator.ObservedReturn> points = List.of(
                new ForecastCalculator.ObservedReturn(first, new BigDecimal("10")),
                new ForecastCalculator.ObservedReturn(first.plusDays(1), BigDecimal.ZERO),
                new ForecastCalculator.ObservedReturn(first.plusDays(2), BigDecimal.ZERO),
                new ForecastCalculator.ObservedReturn(first.plusDays(3), BigDecimal.ZERO),
                new ForecastCalculator.ObservedReturn(first.plusDays(4), BigDecimal.ZERO),
                new ForecastCalculator.ObservedReturn(first.plusDays(5), new BigDecimal("10000"))
        );

        ForecastCalculator.Prediction prediction =
                ForecastCalculator.predict(points, first.plusDays(5));

        assertEquals(0, prediction.predictedReturn().compareTo(new BigDecimal("2")));
        assertEquals(first.plusDays(4), prediction.trainingCutoffDate());
    }

    @Test
    void usesZeroBaselineUntilMinimumHistoryIsAvailable() {
        LocalDate first = LocalDate.parse("2026-01-05");
        List<ForecastCalculator.ObservedReturn> points = List.of(
                new ForecastCalculator.ObservedReturn(first, BigDecimal.ONE),
                new ForecastCalculator.ObservedReturn(first.plusDays(1), BigDecimal.ONE),
                new ForecastCalculator.ObservedReturn(first.plusDays(2), BigDecimal.ONE),
                new ForecastCalculator.ObservedReturn(first.plusDays(3), BigDecimal.ONE)
        );
        assertEquals(0, ForecastCalculator.predict(points, first.plusDays(4))
                .predictedReturn().compareTo(BigDecimal.ZERO));
    }
}
