package fr.boubourse.domain;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class ScoreCalculator {
    public static final String EVENING_MODEL_VERSION = "trailing-mean-20-v1";
    public static final String MORNING_MODEL_VERSION = "trailing-mean-20+local-news-weighted-12h-en-v2";
    public static final BigDecimal MAX_NEWS_ADJUSTMENT = new BigDecimal("0.5");
    public static final BigDecimal SYMBOL_FEED_RELEVANCE = BigDecimal.ONE;
    private static final int RETURN_WINDOW = 20;
    private static final int MINIMUM_RETURNS = 5;
    private static final double NEWS_FRESHNESS_HALF_LIFE_MINUTES = 12 * 60.0;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final MathContext MATH = MathContext.DECIMAL128;

    private ScoreCalculator() {
    }

    public record Close(LocalDate sessionDate, BigDecimal close) {
    }

    public record EveningPrediction(BigDecimal returnPercent, LocalDate referenceSessionDate,
                                   BigDecimal referenceClose, LocalDate trainingCutoffDate) {
    }

    public record ScoreErrors(BigDecimal morningError, BigDecimal eveningError,
                              BigDecimal overnightRevision) {
    }

    public record NewsSignal(BigDecimal sentiment, OffsetDateTime publishedAt,
                             BigDecimal relevanceWeight) {
    }

    public static EveningPrediction eveningPrediction(List<Close> closes, LocalDate targetDate) {
        List<Close> eligible = closes.stream()
                .filter(row -> row.sessionDate().isBefore(targetDate))
                .sorted(Comparator.comparing(Close::sessionDate))
                .toList();
        if (eligible.isEmpty()) {
            return null;
        }

        List<BigDecimal> returns = new ArrayList<>();
        for (int index = 1; index < eligible.size(); index++) {
            BigDecimal previous = eligible.get(index - 1).close();
            if (previous.signum() > 0) {
                returns.add(eligible.get(index).close().divide(previous, MATH)
                        .subtract(BigDecimal.ONE).multiply(HUNDRED));
            }
        }
        int start = Math.max(0, returns.size() - RETURN_WINDOW);
        List<BigDecimal> window = returns.subList(start, returns.size());
        BigDecimal prediction = BigDecimal.ZERO;
        LocalDate cutoff = eligible.get(eligible.size() - 1).sessionDate();
        if (window.size() >= MINIMUM_RETURNS) {
            prediction = window.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                    .divide(BigDecimal.valueOf(window.size()), MATH);
        }
        Close reference = eligible.get(eligible.size() - 1);
        return new EveningPrediction(prediction, reference.sessionDate(), reference.close(), cutoff);
    }

    public static BigDecimal newsAdjustment(List<NewsSignal> signals, OffsetDateTime predictionCutoff) {
        BigDecimal weightedSentiment = BigDecimal.ZERO;
        BigDecimal totalWeight = BigDecimal.ZERO;
        for (NewsSignal signal : signals) {
            if (signal.sentiment() == null || signal.publishedAt() == null
                    || signal.publishedAt().isAfter(predictionCutoff)
                    || signal.relevanceWeight() == null || signal.relevanceWeight().signum() <= 0) {
                continue;
            }
            double ageMinutes = Duration.between(signal.publishedAt(), predictionCutoff)
                    .toNanos() / 60_000_000_000.0;
            if (ageMinutes < 0) {
                continue;
            }
            double freshness = Math.pow(0.5, ageMinutes / NEWS_FRESHNESS_HALF_LIFE_MINUTES);
            BigDecimal weight = signal.relevanceWeight()
                    .multiply(BigDecimal.valueOf(freshness), MATH);
            weightedSentiment = weightedSentiment.add(signal.sentiment().multiply(weight, MATH));
            totalWeight = totalWeight.add(weight);
        }
        if (totalWeight.signum() == 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal average = weightedSentiment.divide(totalWeight, MATH);
        BigDecimal adjustment = average.multiply(MAX_NEWS_ADJUSTMENT);
        return adjustment.max(MAX_NEWS_ADJUSTMENT.negate()).min(MAX_NEWS_ADJUSTMENT)
                .setScale(8, RoundingMode.HALF_UP);
    }

    public static BigDecimal morningPrediction(BigDecimal eveningPrediction, BigDecimal newsAdjustment) {
        return eveningPrediction.add(newsAdjustment);
    }

    public static BigDecimal realizedReturn(BigDecimal targetClose, BigDecimal previousClose) {
        if (previousClose.signum() <= 0) {
            throw new IllegalArgumentException("La clôture précédente doit être positive.");
        }
        return targetClose.divide(previousClose, MATH).subtract(BigDecimal.ONE)
                .multiply(HUNDRED);
    }

    public static ScoreErrors errors(BigDecimal evening, BigDecimal morning, BigDecimal realized) {
        return new ScoreErrors(realized.subtract(morning), realized.subtract(evening),
                morning.subtract(evening));
    }
}
