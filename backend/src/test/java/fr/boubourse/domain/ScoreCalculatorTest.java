package fr.boubourse.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ScoreCalculatorTest {
    @Test
    void eveningUsesOnlyPriorClosesAndKeepsTheTrailingTwentyReturns() {
        List<ScoreCalculator.Close> closes = new ArrayList<>();
        LocalDate first = LocalDate.of(2026, 1, 1);
        for (int day = 0; day < 25; day++) {
            closes.add(new ScoreCalculator.Close(first.plusDays(day),
                    BigDecimal.valueOf(100 + day)));
        }
        ScoreCalculator.EveningPrediction withoutFuture = ScoreCalculator.eveningPrediction(
                closes, LocalDate.of(2026, 1, 26));
        closes.add(new ScoreCalculator.Close(LocalDate.of(2026, 2, 1), BigDecimal.valueOf(10_000)));
        ScoreCalculator.EveningPrediction prediction = ScoreCalculator.eveningPrediction(
                closes, LocalDate.of(2026, 1, 26));

        assertEquals(LocalDate.of(2026, 1, 25), prediction.referenceSessionDate());
        assertEquals(LocalDate.of(2026, 1, 25), prediction.trainingCutoffDate());
        assertEquals(withoutFuture.returnPercent(), prediction.returnPercent());
    }

    @Test
    void insufficientHistoryUsesZeroBaselineAndDoesNotInventTrainingCutoff() {
        List<ScoreCalculator.Close> closes = List.of(
                new ScoreCalculator.Close(LocalDate.of(2026, 1, 1), BigDecimal.valueOf(100)),
                new ScoreCalculator.Close(LocalDate.of(2026, 1, 2), BigDecimal.valueOf(101)),
                new ScoreCalculator.Close(LocalDate.of(2026, 1, 3), BigDecimal.valueOf(102)));

        ScoreCalculator.EveningPrediction prediction = ScoreCalculator.eveningPrediction(
                closes, LocalDate.of(2026, 1, 4));

        assertEquals(BigDecimal.ZERO, prediction.returnPercent());
        assertEquals(LocalDate.of(2026, 1, 3), prediction.referenceSessionDate());
        assertEquals(LocalDate.of(2026, 1, 3), prediction.trainingCutoffDate());
    }

    @Test
    void morningAdjustmentIsBoundedAndNoNewsLeavesEveningScoreUnchanged() {
        BigDecimal evening = new BigDecimal("0.2");
        OffsetDateTime cutoff = OffsetDateTime.of(2026, 12, 10, 8, 0, 0, 0, ZoneOffset.ofHours(1));
        assertEquals(BigDecimal.ZERO, ScoreCalculator.newsAdjustment(List.of(), cutoff));
        assertEquals(evening, ScoreCalculator.morningPrediction(evening,
                ScoreCalculator.newsAdjustment(List.of(), cutoff)));
        assertEquals(new BigDecimal("0.70000000"), ScoreCalculator.morningPrediction(evening,
                ScoreCalculator.newsAdjustment(List.of(
                        newsSignal(BigDecimal.ONE, cutoff, BigDecimal.ONE),
                        newsSignal(BigDecimal.ONE, cutoff, BigDecimal.ONE)), cutoff)));
        assertEquals(new BigDecimal("-0.30000000"), ScoreCalculator.morningPrediction(evening,
                ScoreCalculator.newsAdjustment(List.of(
                        newsSignal(BigDecimal.ONE.negate(), cutoff, BigDecimal.ONE),
                        newsSignal(BigDecimal.ONE.negate(), cutoff, BigDecimal.ONE)), cutoff)));
    }

    @Test
    void newsAdjustmentWeightsByFreshnessAndSymbolFeedRelevance() {
        OffsetDateTime cutoff = OffsetDateTime.of(2026, 12, 10, 8, 0, 0, 0, ZoneOffset.ofHours(1));

        BigDecimal freshnessWeighted = ScoreCalculator.newsAdjustment(List.of(
                newsSignal(BigDecimal.ONE, cutoff, BigDecimal.ONE),
                newsSignal(BigDecimal.ONE.negate(), cutoff.minusHours(12), BigDecimal.ONE)), cutoff);
        BigDecimal relevanceWeighted = ScoreCalculator.newsAdjustment(List.of(
                newsSignal(BigDecimal.ONE, cutoff, BigDecimal.ONE),
                newsSignal(BigDecimal.ONE.negate(), cutoff, new BigDecimal("0.25"))), cutoff);

        assertEquals(new BigDecimal("0.16666667"), freshnessWeighted);
        assertEquals(new BigDecimal("0.30000000"), relevanceWeighted);
    }

    @Test
    void newsPublishedAfterPredictionCutoffIsIgnored() {
        OffsetDateTime cutoff = OffsetDateTime.of(2026, 12, 10, 8, 0, 0, 0, ZoneOffset.ofHours(1));

        BigDecimal adjustment = ScoreCalculator.newsAdjustment(List.of(
                newsSignal(BigDecimal.ONE, cutoff.plusNanos(1), BigDecimal.ONE)), cutoff);

        assertEquals(BigDecimal.ZERO, adjustment);
    }

    @Test
    void realizedReturnAndThreeDifferencesUsePercentagePoints() {
        BigDecimal realized = ScoreCalculator.realizedReturn(
                new BigDecimal("105"), new BigDecimal("100"));
        ScoreCalculator.ScoreErrors errors = ScoreCalculator.errors(
                new BigDecimal("1"), new BigDecimal("2"), realized);

        assertEquals(new BigDecimal("5.00"), realized.setScale(2));
        assertEquals(new BigDecimal("3.00"), errors.morningError());
        assertEquals(new BigDecimal("4.00"), errors.eveningError());
        assertEquals(new BigDecimal("1"), errors.overnightRevision());
        assertThrows(IllegalArgumentException.class, () -> ScoreCalculator.realizedReturn(
                BigDecimal.ONE, BigDecimal.ZERO));
    }

    private ScoreCalculator.NewsSignal newsSignal(BigDecimal sentiment, OffsetDateTime publishedAt,
                                                  BigDecimal relevanceWeight) {
        return new ScoreCalculator.NewsSignal(sentiment, publishedAt, relevanceWeight);
    }
}
