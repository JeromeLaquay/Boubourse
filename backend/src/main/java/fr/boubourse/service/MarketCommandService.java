package fr.boubourse.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import fr.boubourse.api.ApiModels.Asset;
import fr.boubourse.api.ApiModels.Bar;
import fr.boubourse.api.ApiModels.DataFetchResult;
import fr.boubourse.api.ApiModels.DataRefreshSummary;
import fr.boubourse.api.ApiModels.EveningWorkflowResult;
import fr.boubourse.api.ApiModels.MorningWorkflowResult;
import fr.boubourse.api.ApiModels.ScoreSnapshot;
import fr.boubourse.domain.ScoreCalculator;
import fr.boubourse.repository.BoubourseRepository;
import fr.boubourse.repository.ScoreRepository;
import fr.boubourse.service.MarketDataClient.OhlcvBar;
import fr.boubourse.service.MarketDataClient.ProviderArticle;
import fr.boubourse.service.MarketDataClient.ProviderResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class MarketCommandService {
    private static final Logger log = LoggerFactory.getLogger(MarketCommandService.class);
    private static final String SOURCE = "MARKETSTACK";
    private static final ZoneId MARKET_ZONE = ZoneId.of("Europe/Paris");
    private static final String NEWS_MODEL_NOTE = "Flux Yahoo propre au symbole (pertinence 1), demi-vie 12 h; "
            + "lexique anglais uniquement, autres langues non évaluées.";

    private final BoubourseRepository marketRepository;
    private final ScoreRepository scoreRepository;
    private final MarketDataClient marketData;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactions;

    public MarketCommandService(BoubourseRepository marketRepository,
                                ScoreRepository scoreRepository,
                                MarketDataClient marketData,
                                ObjectMapper objectMapper,
                                PlatformTransactionManager transactionManager) {
        this.marketRepository = marketRepository;
        this.scoreRepository = scoreRepository;
        this.marketData = marketData;
        this.objectMapper = objectMapper;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Bean
    CommandLineRunner seedUniverse(@Value("${boubourse.market-data.history-start:}") String historyStart) {
        return args -> {
            LocalDate start = historyStart.isBlank() ? null : LocalDate.parse(historyStart.trim());
            marketRepository.seedAssets();
            if (start != null) {
                var result = bootstrapHistory(start, MarketDates.latestCompletedSessionDate());
                if (result != null) {
                    log.info("Import Marketstack depuis {} : {} traités, {} en échec, {} ignorés. {}",
                            start, result.completed(), result.failed(), result.skipped(),
                            result.stopReason() == null ? "" : result.stopReason());
                }
            }
        };
    }

    synchronized DataRefreshSummary bootstrapHistory(LocalDate from, LocalDate through) {
        if (from.isAfter(through)) {
            log.warn("Import Marketstack non démarré : {} est postérieur à la dernière séance complète {}.",
                    from, through);
            return null;
        }
        return refreshAll(from, marketRepository.bootstrapTarget(from, through));
    }

    public synchronized DataRefreshSummary refreshAll() {
        return refreshAll(null, MarketDates.latestCompletedSessionDate());
    }

    public synchronized DataRefreshSummary refreshAll(LocalDate throughDate) {
        return refreshAll(null, throughDate);
    }

    public synchronized DataRefreshSummary refreshAll(LocalDate fromDate, LocalDate throughDate) {
        List<Asset> assets = marketRepository.findAssets();
        List<DataFetchResult> results = new ArrayList<>();
        int completed = 0;
        int failed = 0;
        int skipped = 0;
        boolean stoppedEarly = false;
        String stopReason = null;

        for (int index = 0; index < assets.size(); index++) {
            Asset asset = assets.get(index);
            Bar latestCachedBar = marketRepository.findLatestMarketstackBar(asset.symbol());
            LocalDate cachedSessionDate = latestCachedBar == null ? null : latestCachedBar.sessionDate();
            LocalDate progress = fromDate == null ? cachedSessionDate
                    : marketRepository.importedThrough(asset.symbol(), fromDate);
            LocalDate startDate = progress == null ? (fromDate == null ? throughDate : fromDate)
                    : progress.plusDays(1);
            if (startDate.isAfter(throughDate)) {
                results.add(new DataFetchResult(asset.symbol(), true,
                        "Période déjà traitée jusqu’au " + progress + ".", 0,
                        cachedSessionDate, true));
                skipped++;
                continue;
            }
            int imported = 0;
            ImportChunk chunk;
            do {
                LocalDate end = startDate.plusDays(999);
                if (end.isAfter(throughDate)) {
                    end = throughDate;
                }
                boolean allowEmpty = fromDate != null && end.isBefore(throughDate);
                chunk = importChunk(asset.symbol(), fromDate, startDate, end, allowEmpty);
                imported += chunk.bars();
                if (chunk.latestDate() != null
                        && (cachedSessionDate == null || chunk.latestDate().isAfter(cachedSessionDate))) {
                    cachedSessionDate = chunk.latestDate();
                }
                startDate = end.plusDays(1);
            } while (chunk.success() && !chunk.shouldStop() && !startDate.isAfter(throughDate));
            results.add(new DataFetchResult(asset.symbol(), chunk.success(), chunk.message(), imported,
                    cachedSessionDate, false));
            if (chunk.success()) {
                completed++;
            } else {
                failed++;
            }
            if (chunk.shouldStop()) {
                stoppedEarly = true;
                stopReason = chunk.message();
                for (int remaining = index + 1; remaining < assets.size(); remaining++) {
                    Asset notAttempted = assets.get(remaining);
                    Bar cachedBar = marketRepository.findLatestMarketstackBar(notAttempted.symbol());
                    LocalDate knownDate = cachedBar == null ? null : cachedBar.sessionDate();
                    LocalDate knownProgress = fromDate == null ? knownDate
                            : marketRepository.importedThrough(notAttempted.symbol(), fromDate);
                    boolean alreadyCurrent = knownProgress != null && !knownProgress.isBefore(throughDate);
                    results.add(new DataFetchResult(notAttempted.symbol(), alreadyCurrent,
                            alreadyCurrent ? "Déjà à jour; non interrogé après l’arrêt de collecte."
                                    : "Non interrogé : arrêt après l’erreur Marketstack précédente.",
                            0, knownDate, true));
                    skipped++;
                }
                break;
            }
        }
        return new DataRefreshSummary(assets.size(), completed, failed, skipped,
                stoppedEarly, stopReason, SOURCE, results);
    }

    private ImportChunk importChunk(String symbol, LocalDate historyStart, LocalDate start, LocalDate end,
                                    boolean allowEmpty) {
        UUID fetchId = UUID.randomUUID();
        ProviderResponse<OhlcvBar> response = marketData.history(symbol, start, end);
        OffsetDateTime retrievedAt = response.retrievedAt() == null
                ? OffsetDateTime.now(MARKET_ZONE) : response.retrievedAt();
        boolean valid = response.success() && !response.rateLimited() && SOURCE.equals(response.source());
        List<Bar> bars = valid ? response.items().stream()
                .filter(item -> !item.sessionDate().isBefore(start) && !item.sessionDate().isAfter(end))
                .map(item -> new Bar(symbol, item.sessionDate(), item.open(), item.high(),
                        item.low(), item.close(), item.volume(), retrievedAt, SOURCE, fetchId))
                .toList() : List.of();
        LocalDate latestDate = bars.stream().map(Bar::sessionDate).max(LocalDate::compareTo).orElse(null);
        boolean success = valid && (!bars.isEmpty() || (allowEmpty && response.items().isEmpty()));
        String message = valid && !success
                ? "Aucune clôture Marketstack disponible entre " + start + " et " + end + "."
                : response.message();
        String rawResponse = serialize(response);
        transactions.executeWithoutResult(status -> {
            marketRepository.saveFetch(fetchId, symbol, retrievedAt, latestDate, SOURCE,
                    rawResponse, success, message);
            if (success) {
                marketRepository.saveBars(bars);
                if (historyStart != null) {
                    marketRepository.markImportedThrough(symbol, historyStart, end);
                }
            }
        });
        return new ImportChunk(success, response.shouldStop(), bars.size(), latestDate, message);
    }

    private record ImportChunk(boolean success, boolean shouldStop, int bars, LocalDate latestDate,
                               String message) {
    }

    public int generateEveningScores(LocalDate targetDate) {
        int created = 0;
        OffsetDateTime computedAt = OffsetDateTime.now(MARKET_ZONE);
        for (Asset asset : marketRepository.findAssets()) {
            if (scoreRepository.findSnapshot(asset.symbol(), targetDate, 1) != null) {
                continue;
            }
            List<ScoreCalculator.Close> closes = marketRepository.findBars(asset.symbol()).stream()
                    .map(bar -> new ScoreCalculator.Close(bar.sessionDate(), bar.close()))
                    .toList();
            ScoreCalculator.EveningPrediction prediction =
                    ScoreCalculator.eveningPrediction(closes, targetDate);
            if (prediction == null) {
                continue;
            }
            ScoreSnapshot snapshot = new ScoreSnapshot(UUID.randomUUID(), asset.symbol(), targetDate,
                    1, prediction.returnPercent(), prediction.referenceSessionDate(),
                    prediction.referenceClose(), computedAt, ScoreCalculator.EVENING_MODEL_VERSION,
                    prediction.trainingCutoffDate(), BigDecimal.ZERO, "NOT_APPLICABLE",
                    "Score du soir basé uniquement sur les séances antérieures à la cible.", SOURCE);
            if (scoreRepository.saveSnapshot(snapshot)) {
                created++;
            }
        }
        return created;
    }

    public MorningWorkflowResult generateMorningScores(LocalDate targetDate) {
        int adjusted = 0;
        int unchanged = 0;
        int skipped = 0;
        int failed = 0;
        for (Asset asset : marketRepository.findAssets()) {
            ScoreSnapshot evening = scoreRepository.findSnapshot(asset.symbol(), targetDate, 1);
            if (evening == null) {
                skipped++;
                continue;
            }
            if (scoreRepository.findSnapshot(asset.symbol(), targetDate, 2) != null) {
                unchanged++;
                continue;
            }

            OffsetDateTime cutoff = evening.referenceSessionDate().atTime(18, 0)
                    .atZone(MARKET_ZONE).toOffsetDateTime();
            OffsetDateTime predictionCutoff = targetDate.atTime(8, 0)
                    .atZone(MARKET_ZONE).toOffsetDateTime();
            ProviderResponse<ProviderArticle> response =
                    marketData.news(asset.symbol(), cutoff, predictionCutoff);
            OffsetDateTime fetchedAt = response.retrievedAt() == null
                    ? OffsetDateTime.now(MARKET_ZONE) : response.retrievedAt();
            UUID fetchId = UUID.randomUUID();
            String message = response.message();
            transactions.executeWithoutResult(status -> marketRepository.saveFetch(fetchId,
                    asset.symbol(), fetchedAt, targetDate, response.source(), serialize(response),
                    response.success(), message));

            List<ProviderArticle> articles = response.success()
                    ? response.items().stream()
                    .filter(article -> article.publishedAt() != null
                            && article.publishedAt().isAfter(cutoff)
                            && !article.publishedAt().isAfter(predictionCutoff))
                    .toList()
                    : List.of();
            List<ScoreCalculator.NewsSignal> signals = articles.stream()
                    .filter(article -> article.sentimentScore() != null)
                    .map(article -> new ScoreCalculator.NewsSignal(article.sentimentScore(),
                            article.publishedAt(), ScoreCalculator.SYMBOL_FEED_RELEVANCE))
                    .toList();
            BigDecimal adjustment = ScoreCalculator.newsAdjustment(signals, predictionCutoff);
            String newsStatus;
            String statusMessage;
            if (!response.success()) {
                newsStatus = "UNAVAILABLE";
                statusMessage = "Score inchangé : actualités indisponibles. " + message
                        + " " + NEWS_MODEL_NOTE;
                failed++;
            } else if (articles.isEmpty() || signals.isEmpty()) {
                newsStatus = "NO_NEWS";
                statusMessage = "Aucun article exploitable entre la clôture précédente et 08:00; "
                        + "score inchangé. " + NEWS_MODEL_NOTE;
            } else if (adjustment.signum() == 0) {
                newsStatus = "NO_ADJUSTMENT";
                statusMessage = "Articles analysés localement; sentiment pondéré neutre, "
                        + NEWS_MODEL_NOTE;
            } else {
                newsStatus = "ADJUSTED";
                statusMessage = "Ajustement borné et pondéré par pertinence et fraîcheur, "
                        + "calculé localement. " + NEWS_MODEL_NOTE;
            }

            ScoreSnapshot morning = new ScoreSnapshot(UUID.randomUUID(), asset.symbol(), targetDate,
                    2, ScoreCalculator.morningPrediction(evening.returnPercent(), adjustment),
                    evening.referenceSessionDate(), evening.referenceClose(),
                    OffsetDateTime.now(MARKET_ZONE), ScoreCalculator.MORNING_MODEL_VERSION,
                    evening.trainingCutoffDate(), adjustment, newsStatus, statusMessage, SOURCE);
            boolean inserted = Boolean.TRUE.equals(transactions.execute(status -> {
                if (!scoreRepository.saveSnapshot(morning)) {
                    return false;
                }
                List<UUID> persistedArticleIds = articles.stream()
                        .map(article -> scoreRepository.saveArticle(asset.symbol(), article, fetchedAt))
                        .toList();
                scoreRepository.attachArticles(morning.id(), persistedArticleIds);
                return true;
            }));
            if (inserted) {
                if (adjustment.signum() == 0) {
                    unchanged++;
                } else {
                    adjusted++;
                }
            } else {
                unchanged++;
            }
        }
        return new MorningWorkflowResult(targetDate, adjusted, unchanged, skipped, failed);
    }

    public int realize(LocalDate targetDate) {
        int realized = 0;
        OffsetDateTime computedAt = OffsetDateTime.now(MARKET_ZONE);
        for (Asset asset : marketRepository.findAssets()) {
            if (scoreRepository.findSnapshot(asset.symbol(), targetDate, 3) != null) {
                continue;
            }
            Bar actual = marketRepository.findBar(asset.symbol(), targetDate);
            Bar previous = marketRepository.findPreviousBar(asset.symbol(), targetDate);
            if (actual == null || previous == null || previous.close().signum() <= 0) {
                continue;
            }
            BigDecimal realizedReturn = ScoreCalculator.realizedReturn(
                    actual.close(), previous.close());
            ScoreSnapshot snapshot = new ScoreSnapshot(UUID.randomUUID(), asset.symbol(), targetDate,
                    3, realizedReturn, previous.sessionDate(), previous.close(), computedAt,
                    "observed-close-v1", null, BigDecimal.ZERO, "OBSERVED",
                    "Rendement réalisé à partir des clôtures Marketstack de la cible et de la séance précédente.",
                    actual.source());
            if (scoreRepository.saveSnapshot(snapshot)) {
                realized++;
            }
        }
        return realized;
    }

    public EveningWorkflowResult eveningWorkflow(LocalDate currentSessionDate) {
        DataRefreshSummary refresh = refreshAll(currentSessionDate);
        int realized = realize(currentSessionDate);
        int awaiting = (int) marketRepository.findAssets().stream()
                .filter(asset -> scoreRepository.findSnapshot(asset.symbol(), currentSessionDate, 3) == null)
                .count();
        LocalDate nextTarget = MarketDates.nextWeekday(currentSessionDate.plusDays(1));
        int eveningCreated = generateEveningScores(nextTarget);
        return new EveningWorkflowResult(currentSessionDate, nextTarget, refresh,
                realized, Math.max(0, awaiting), eveningCreated);
    }

    private String serialize(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Impossible de sérialiser la réponse du fournisseur.", exception);
        }
    }
}
