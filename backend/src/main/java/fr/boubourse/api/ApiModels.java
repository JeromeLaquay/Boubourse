package fr.boubourse.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

public final class ApiModels {
    private ApiModels() {
    }

    public record Asset(String symbol, String name, String type, int displayOrder, String currency) {
    }

    public record Bar(String symbol, LocalDate sessionDate, BigDecimal open, BigDecimal high,
                      BigDecimal low, BigDecimal close, long volume, OffsetDateTime retrievedAt,
                      String source, UUID fetchId) {
    }

    public record Forecast(UUID id, String symbol, LocalDate forecastDate, BigDecimal predictedReturn,
                           LocalDate referenceSessionDate, BigDecimal referenceClose,
                           OffsetDateTime computedAt, String modelVersion, LocalDate trainingCutoffDate) {
    }

    public record Outcome(UUID forecastId, BigDecimal realizedReturn, BigDecimal error,
                          boolean directionCorrect, OffsetDateTime settledAt, String source) {
    }

    public record ForecastView(Forecast forecast, Outcome outcome) {
    }

    public record FetchSummary(String symbol, boolean success, String message, int barsImported,
                               boolean skipped) {
    }

    public record RefreshSummary(int requested, int completed, int failed, int skipped,
                                 int callsUsed, int dailyLimit, boolean stoppedAtQuota,
                                 java.util.List<FetchSummary> results) {
    }

    public record DashboardAsset(Asset asset, BigDecimal latestClose, LocalDate latestSessionDate,
                                String status, String message, BigDecimal predictedReturn) {
    }

    public record Quota(int callsUsed, int dailyLimit, int callsRemaining, String provider,
                        String note) {
    }

    public record Dashboard(java.util.List<DashboardAsset> assets, Quota quota,
                           LocalDate forecastDate, boolean apiKeyConfigured) {
    }

    public record MetricSummary(int observations, BigDecimal mae, BigDecimal rmse,
                                BigDecimal directionAccuracy, BigDecimal zeroBaselineMae,
                                BigDecimal zeroBaselineRmse) {
    }

    public record SettlementSummary(LocalDate throughDate, int settled, int awaitingData) {
    }

    public record MarketDashboardAsset(Asset asset, BigDecimal latestClose, LocalDate latestSessionDate,
                                       String status, String message) {
    }

    public record MarketDashboard(java.util.List<MarketDashboardAsset> assets,
                                  LocalDate nextTargetSessionDate, String provider,
                                  String scheduleZone) {
    }

    public record DataFetchResult(String symbol, boolean success, String message,
                                  int barsImported, LocalDate latestSessionDate, boolean skipped) {
    }

    public record DataRefreshSummary(int requested, int completed, int failed, int skipped,
                                     boolean stoppedEarly, String stopReason, String provider,
                                     java.util.List<DataFetchResult> results) {
    }

    public record ScoreSnapshot(UUID id, String symbol, LocalDate targetSessionDate,
                                int scoreNumber, BigDecimal returnPercent,
                                LocalDate referenceSessionDate, BigDecimal referenceClose,
                                OffsetDateTime computedAt, String modelVersion,
                                LocalDate trainingCutoffDate, BigDecimal newsAdjustment,
                                String newsStatus, String statusMessage, String source) {
    }

    public record NewsArticle(UUID id, String symbol, String articleKey, String title,
                              String summary, String publisher, String url,
                              OffsetDateTime publishedAt, OffsetDateTime fetchedAt,
                              String source, BigDecimal sentimentScore,
                              String sentimentModelVersion) {
    }

    public record ScoreRow(Asset asset, LocalDate targetSessionDate, ScoreSnapshot evening,
                           ScoreSnapshot morning, ScoreSnapshot realized,
                           BigDecimal morningError, BigDecimal eveningError,
                           BigDecimal overnightRevision, java.util.List<NewsArticle> newsArticles,
                           AiScore aiScore) {
    }

    public record AiScore(String symbol, LocalDate targetSessionDate, BigDecimal predictedScore,
                          LocalDate referenceSessionDate, BigDecimal referenceClose,
                          OffsetDateTime computedAt, OffsetDateTime newsCutoff, int newsCount,
                          String model, String explanation, BigDecimal actualReturnPercent,
                          BigDecimal actualScore, BigDecimal scoreError) {
    }

    public record DailyWorkflowResult(LocalDate closedThrough, LocalDate targetSessionDate,
                                      DataRefreshSummary refresh, int evaluated, int predicted,
                                      int alreadyPredicted, int missingPrices, int failed,
                                      String forecastStatus) {
    }

    public record HorizonMetrics(int observations, BigDecimal mae, BigDecimal rmse,
                                 BigDecimal directionAccuracy, BigDecimal zeroBaselineMae,
                                 BigDecimal zeroBaselineRmse) {
    }

    public record EvaluationSummary(HorizonMetrics evening, HorizonMetrics morning) {
    }

    public record AssetHistory(String symbol, java.util.List<Bar> bars,
                               java.util.List<ScoreRow> scores, EvaluationSummary metrics) {
    }

    public record EveningWorkflowResult(LocalDate realizedSessionDate,
                                        LocalDate eveningTargetSessionDate,
                                        DataRefreshSummary refresh, int realized,
                                        int awaitingRealizedData, int eveningScoresCreated) {
    }

    public record MorningWorkflowResult(LocalDate targetSessionDate, int adjusted,
                                        int unchanged, int skipped, int failed) {
    }
}
