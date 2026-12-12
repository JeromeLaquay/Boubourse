package fr.boubourse.domain;

import java.math.BigDecimal;
import java.math.MathContext;

public final class DailyPerformance {
    private static final MathContext MATH = MathContext.DECIMAL128;

    private DailyPerformance() {
    }

    public static BigDecimal dailyReturn(BigDecimal close, BigDecimal previousClose) {
        if (previousClose.signum() <= 0) {
            throw new IllegalArgumentException("La clôture précédente doit être positive.");
        }
        return close.divide(previousClose, MATH).subtract(BigDecimal.ONE)
                .multiply(BigDecimal.valueOf(100));
    }

    public static BigDecimal error(BigDecimal predictedReturn, BigDecimal realizedReturn) {
        return predictedReturn.subtract(realizedReturn);
    }

    public static boolean directionCorrect(BigDecimal predictedReturn, BigDecimal realizedReturn) {
        return predictedReturn.signum() != 0
                && predictedReturn.signum() == realizedReturn.signum();
    }
}
