package fr.boubourse.service;

import fr.boubourse.api.ApiModels.AiScore;
import fr.boubourse.api.ApiModels.Asset;
import fr.boubourse.api.ApiModels.Bar;
import fr.boubourse.repository.AiScoreRepository;
import fr.boubourse.repository.AiScoreRepository.PendingEvaluation;
import fr.boubourse.repository.BoubourseRepository;
import fr.boubourse.service.MarketDataClient.ProviderArticle;
import fr.boubourse.service.MarketDataClient.ProviderResponse;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DailyMarketWorkflowTest {
    private static final LocalDate MONDAY = LocalDate.of(2026, 12, 14);
    private static final LocalDate FRIDAY = MONDAY.minusDays(3);
    private static final OffsetDateTime CUTOFF = OffsetDateTime.parse("2026-12-14T08:00:00+01:00");
    private static final OffsetDateTime CLOSE = OffsetDateTime.parse("2026-12-11T18:00:00+01:00");
    private static final Asset ASML = new Asset("ASML.AS", "ASML", "ACTION", 1, "EUR");
    private static final Asset ETF = new Asset("EXSA.DE", "Europe 600", "ETF", 2, "EUR");
    private final MarketCommandService commands = mock(MarketCommandService.class);
    private final BoubourseRepository market = mock(BoubourseRepository.class);
    private final AiScoreRepository scores = mock(AiScoreRepository.class);
    private final MarketDataClient marketData = mock(MarketDataClient.class);
    private final AiForecastClient ai = mock(AiForecastClient.class);

    @Test
    void mondayRefreshesFridayAndEvaluatesBeforeForecastingFromPricesAndCutoffNews() {
        var pending = new PendingEvaluation(ASML.symbol(), FRIDAY, new BigDecimal("55.00"),
                new BigDecimal("100"), new BigDecimal("102"));
        when(scores.findEvaluable(FRIDAY)).thenReturn(List.of(pending));
        when(scores.saveOutcome(eq(pending), eq(new BigDecimal("2.00")), eq(new BigDecimal("70.00")), any()))
                .thenReturn(true);
        when(ai.isConfigured()).thenReturn(true);
        when(market.findAssets()).thenReturn(List.of(ASML, ETF));
        var bars = List.of(bar(FRIDAY.minusDays(1)), bar(FRIDAY));
        when(market.findRecentMarketstackBars(ASML.symbol(), MONDAY, 21)).thenReturn(bars);
        when(market.findRecentMarketstackBars(ETF.symbol(), MONDAY, 21)).thenReturn(List.of(bar(FRIDAY.minusDays(1))));
        var atCutoff = article("cutoff", CUTOFF);
        when(marketData.news(ASML.symbol(), CLOSE, CUTOFF)).thenReturn(new ProviderResponse<>(
                true, ASML.symbol(), "YAHOO_FINANCE", "ok", CUTOFF,
                List.of(article("too-early", CLOSE), atCutoff, article("too-late", CUTOFF.plusSeconds(1)))));
        when(ai.predict(ASML, MONDAY, CUTOFF, bars, List.of(atCutoff))).thenReturn(
                new AiForecastClient.Prediction(new BigDecimal("62.50"), "Analyse", "test"));
        when(scores.savePrediction(any())).thenReturn(true);

        var result = workflow("2026-12-14T07:01:00Z").run();

        assertEquals(FRIDAY, result.closedThrough());
        assertEquals(MONDAY, result.targetSessionDate());
        assertEquals(1, result.evaluated());
        assertEquals(1, result.predicted());
        assertEquals(1, result.missingPrices());
        var order = inOrder(commands, scores, ai);
        order.verify(commands).refreshAll(FRIDAY);
        order.verify(scores).saveOutcome(eq(pending), any(), eq(new BigDecimal("70.00")), any());
        order.verify(ai).predict(ASML, MONDAY, CUTOFF, bars, List.of(atCutoff));
        order.verify(scores).savePrediction(argThat(row -> row.newsCount() == 1
                && row.referenceSessionDate().equals(FRIDAY) && row.predictedScore().equals(new BigDecimal("62.50"))));
    }

    @Test
    void doesNotAskForPredictionsOnAWeekendOrAtMarketOpen() {
        assertEquals("NO_WEEKDAY_SESSION", workflow("2026-12-12T07:00:00Z").run().forecastStatus());
        assertEquals("OUTSIDE_FORECAST_WINDOW", workflow("2026-12-14T08:00:00Z").run().forecastStatus());
        verifyNoInteractions(ai, marketData);
    }

    @Test
    void retryKeepsArchivedPredictionAndDoesNotInventOneWhenNewsIsUnavailable() {
        when(ai.isConfigured()).thenReturn(true);
        when(market.findAssets()).thenReturn(List.of(ASML, ETF));
        when(scores.findForDate(MONDAY)).thenReturn(List.of(new AiScore(ASML.symbol(), MONDAY,
                new BigDecimal("60"), FRIDAY, new BigDecimal("100"), CUTOFF, CUTOFF, 0,
                "test", "Analyse", null, null, null)));
        when(market.findRecentMarketstackBars(ETF.symbol(), MONDAY, 21)).thenReturn(List.of(bar(FRIDAY)));
        when(marketData.news(ETF.symbol(), CLOSE, CUTOFF)).thenReturn(
                new ProviderResponse<>(false, ETF.symbol(), "YAHOO_FINANCE", "Erreur", null, List.of()));

        var result = workflow("2026-12-14T07:05:00Z").run();

        assertEquals(1, result.alreadyPredicted());
        assertEquals(1, result.failed());
        assertEquals(0, result.predicted());
        verify(ai).isConfigured();
        org.mockito.Mockito.verifyNoMoreInteractions(ai);
    }

    @Test
    void realPerformanceIsScaledAndBounded() {
        assertEquals(new BigDecimal("50.00"), DailyMarketWorkflow.performanceScore(BigDecimal.ZERO));
        assertEquals(new BigDecimal("37.50"), DailyMarketWorkflow.performanceScore(new BigDecimal("-1.25")));
        assertEquals(new BigDecimal("0.00"), DailyMarketWorkflow.performanceScore(new BigDecimal("-12")));
        assertEquals(new BigDecimal("100.00"), DailyMarketWorkflow.performanceScore(new BigDecimal("8")));
    }

    private DailyMarketWorkflow workflow(String instant) {
        return new DailyMarketWorkflow(commands, market, scores, marketData, ai,
                Clock.fixed(Instant.parse(instant), MarketDates.MARKET_ZONE));
    }

    private static Bar bar(LocalDate date) {
        return new Bar(ASML.symbol(), date, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN,
                1000, CUTOFF, "MARKETSTACK", null);
    }

    private static ProviderArticle article(String key, OffsetDateTime publishedAt) {
        return new ProviderArticle(key, key, null, "Yahoo", null, publishedAt, "YAHOO_FINANCE", null, null);
    }
}
