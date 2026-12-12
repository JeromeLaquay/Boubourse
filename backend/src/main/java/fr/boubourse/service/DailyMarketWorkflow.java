package fr.boubourse.service;

import fr.boubourse.api.ApiModels.AiScore;
import fr.boubourse.api.ApiModels.DailyWorkflowResult;
import fr.boubourse.domain.ScoreCalculator;
import fr.boubourse.repository.AiScoreRepository;
import fr.boubourse.repository.BoubourseRepository;
import fr.boubourse.service.MarketDataClient.ProviderArticle;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;

@Service
public class DailyMarketWorkflow {
    private static final Logger log = LoggerFactory.getLogger(DailyMarketWorkflow.class);
    private static final BigDecimal FIFTY = BigDecimal.valueOf(50);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private final MarketCommandService commands;
    private final BoubourseRepository market;
    private final AiScoreRepository scores;
    private final MarketDataClient marketData;
    private final AiForecastClient ai;
    private final Clock clock;

    @Autowired
    public DailyMarketWorkflow(MarketCommandService commands, BoubourseRepository market, AiScoreRepository scores,
                               MarketDataClient marketData, AiForecastClient ai) {
        this(commands, market, scores, marketData, ai, Clock.system(MarketDates.MARKET_ZONE));
    }

    DailyMarketWorkflow(MarketCommandService commands, BoubourseRepository market, AiScoreRepository scores,
                        MarketDataClient marketData, AiForecastClient ai, Clock clock) {
        this.commands = commands;
        this.market = market;
        this.scores = scores;
        this.marketData = marketData;
        this.ai = ai;
        this.clock = clock;
    }

    public synchronized DailyWorkflowResult run() {
        LocalDate today = now().toLocalDate();
        LocalDate through = MarketDates.previousWeekday(today.minusDays(1));
        var refresh = commands.refreshAll(through);
        int evaluated = 0;
        for (var pending : scores.findEvaluable(through)) {
            BigDecimal realizedReturn = ScoreCalculator.realizedReturn(pending.actualClose(), pending.referenceClose());
            if (scores.saveOutcome(pending, realizedReturn, performanceScore(realizedReturn), now())) {
                evaluated++;
            }
        }

        if (today.getDayOfWeek().getValue() > 5) {
            return new DailyWorkflowResult(through, null, refresh, evaluated, 0, 0, 0, 0, "NO_WEEKDAY_SESSION");
        }
        OffsetDateTime cutoff = today.atTime(8, 0).atZone(MarketDates.MARKET_ZONE).toOffsetDateTime();
        OffsetDateTime open = today.atTime(9, 0).atZone(MarketDates.MARKET_ZONE).toOffsetDateTime();
        if (now().isBefore(cutoff) || !now().isBefore(open)) {
            return new DailyWorkflowResult(through, today, refresh, evaluated, 0, 0, 0, 0, "OUTSIDE_FORECAST_WINDOW");
        }
        if (!ai.isConfigured()) {
            return new DailyWorkflowResult(through, today, refresh, evaluated, 0, 0, 0, 0, "AI_NOT_CONFIGURED");
        }

        Set<String> existing = new HashSet<>();
        scores.findForDate(today).forEach(score -> existing.add(score.symbol()));
        int created = 0;
        int alreadyPredicted = 0;
        int missing = 0;
        int failed = 0;
        String forecastStatus = "PROCESSED";
        for (var asset : market.findAssets()) {
            if (existing.contains(asset.symbol())) {
                alreadyPredicted++;
                continue;
            }
            if (!now().isBefore(open)) {
                forecastStatus = "OUTSIDE_FORECAST_WINDOW";
                break;
            }
            var bars = market.findRecentMarketstackBars(asset.symbol(), today, 21);
            if (bars.isEmpty() || !bars.getLast().sessionDate().equals(through)) {
                missing++;
                continue;
            }
            var reference = bars.getLast();
            OffsetDateTime previousClose = through.atTime(18, 0).atZone(MarketDates.MARKET_ZONE).toOffsetDateTime();
            var news = marketData.news(asset.symbol(), previousClose, cutoff);
            if (!news.success()) {
                log.warn("Prévision IA {} {} : actualités indisponibles.", today, asset.symbol());
                failed++;
                continue;
            }
            var articles = news.items().stream()
                    .filter(article -> article.publishedAt() != null && article.publishedAt().isAfter(previousClose)
                            && !article.publishedAt().isAfter(cutoff) && article.title() != null
                            && !article.title().isBlank())
                    .sorted(Comparator.comparing(ProviderArticle::publishedAt).reversed()).limit(12).toList();
            if (!now().isBefore(open)) {
                forecastStatus = "OUTSIDE_FORECAST_WINDOW";
                break;
            }
            try {
                var prediction = ai.predict(asset, today, cutoff, bars, articles);
                OffsetDateTime computedAt = now();
                if (!computedAt.isBefore(open)) {
                    forecastStatus = "OUTSIDE_FORECAST_WINDOW";
                    break;
                }
                var score = new AiScore(asset.symbol(), today, prediction.score(), reference.sessionDate(),
                        reference.close(), computedAt, cutoff, articles.size(), prediction.model(),
                        prediction.explanation(), null, null, null);
                if (scores.savePrediction(score)) {
                    created++;
                } else {
                    alreadyPredicted++;
                }
            } catch (AiForecastClient.ForecastException exception) {
                log.warn("Prévision IA {} {} : {}", today, asset.symbol(), exception.getMessage());
                failed++;
            }
        }
        return new DailyWorkflowResult(through, today, refresh, evaluated, created, alreadyPredicted,
                missing, failed, forecastStatus);
    }

    static BigDecimal performanceScore(BigDecimal returnPercent) {
        return FIFTY.add(BigDecimal.TEN.multiply(returnPercent)).max(BigDecimal.ZERO).min(HUNDRED)
                .setScale(2, RoundingMode.HALF_UP);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock).atZoneSameInstant(MarketDates.MARKET_ZONE).toOffsetDateTime();
    }
}
