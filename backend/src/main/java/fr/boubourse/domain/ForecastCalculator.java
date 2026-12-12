package fr.boubourse.domain;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

public final class ForecastCalculator {
    public static final String MODEL_VERSION = "rolling-mean-v1";
    private static final int WINDOW_SIZE = 20;
    private static final int MINIMUM_RETURNS = 5;
    private static final MathContext MATH = MathContext.DECIMAL128;

    private ForecastCalculator() {
    }

    public record ObservedReturn(LocalDate sessionDate, BigDecimal realizedReturn) {
    }

    public record Prediction(BigDecimal predictedReturn, LocalDate trainingCutoffDate) {
    }

    public static Prediction predict(List<ObservedReturn> observations, LocalDate forecastDate) {
        List<ObservedReturn> eligible = observations.stream()
                .filter(point -> point.sessionDate().isBefore(forecastDate))
                .sorted(Comparator.comparing(ObservedReturn::sessionDate))
                .toList();
        LocalDate cutoff = eligible.isEmpty() ? null
                : eligible.get(eligible.size() - 1).sessionDate();
        if (eligible.size() < MINIMUM_RETURNS) {
            return new Prediction(BigDecimal.ZERO, cutoff);
        }

        int start = Math.max(0, eligible.size() - WINDOW_SIZE);
        List<BigDecimal> window = eligible.subList(start, eligible.size()).stream()
                .map(ObservedReturn::realizedReturn).toList();
        BigDecimal sum = window.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Prediction(sum.divide(BigDecimal.valueOf(window.size()), MATH), cutoff);
    }
}
