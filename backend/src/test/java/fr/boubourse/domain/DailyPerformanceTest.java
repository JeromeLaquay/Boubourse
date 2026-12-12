package fr.boubourse.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DailyPerformanceTest {
    @Test
    void computesDailyReturnInPercentagePoints() {
        assertEquals(0, DailyPerformance.dailyReturn(new BigDecimal("110"),
                new BigDecimal("100")).compareTo(new BigDecimal("10")));
    }

    @Test
    void errorIsPredictionMinusObservedReturn() {
        assertEquals(new BigDecimal("-1.5"), DailyPerformance.error(
                new BigDecimal("2.0"), new BigDecimal("3.5")));
        assertTrue(DailyPerformance.directionCorrect(new BigDecimal("2"), new BigDecimal("3.5")));
        assertFalse(DailyPerformance.directionCorrect(new BigDecimal("-2"), new BigDecimal("3.5")));
        assertFalse(DailyPerformance.directionCorrect(BigDecimal.ZERO, new BigDecimal("3.5")));
    }

    @Test
    void rejectsInvalidPreviousClose() {
        assertThrows(IllegalArgumentException.class,
                () -> DailyPerformance.dailyReturn(BigDecimal.ONE, BigDecimal.ZERO));
    }
}
