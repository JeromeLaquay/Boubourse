package fr.boubourse.service;

import fr.boubourse.api.ApiModels.AiScore;
import fr.boubourse.api.ApiModels.Asset;
import fr.boubourse.api.ApiModels.AssetHistory;
import fr.boubourse.api.ApiModels.Bar;
import fr.boubourse.api.ApiModels.EvaluationSummary;
import fr.boubourse.api.ApiModels.HorizonMetrics;
import fr.boubourse.api.ApiModels.MarketDashboard;
import fr.boubourse.api.ApiModels.MarketDashboardAsset;
import fr.boubourse.api.ApiModels.ScoreRow;
import fr.boubourse.api.ApiModels.ScoreSnapshot;
import fr.boubourse.repository.AiScoreRepository;
import fr.boubourse.repository.BoubourseRepository;
import fr.boubourse.repository.ScoreRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

@Service
public class MarketQueryService {
    private static final String PROVIDER = "Marketstack (cours) et Yahoo Finance (actualités)";
    private static final ZoneId MARKET_ZONE = ZoneId.of("Europe/Paris");
    private final BoubourseRepository marketRepository;
    private final ScoreRepository scoreRepository;
    private final AiScoreRepository aiScores;

    public MarketQueryService(BoubourseRepository marketRepository, ScoreRepository scoreRepository,
                              AiScoreRepository aiScores) {
        this.marketRepository = marketRepository;
        this.scoreRepository = scoreRepository;
        this.aiScores = aiScores;
    }

    public MarketDashboard dashboard() {
        LocalDate latestCompleted = MarketDates.latestCompletedSessionDate();
        List<MarketDashboardAsset> assets = marketRepository.findAssets().stream()
                .map(asset -> dashboardAsset(asset, latestCompleted))
                .toList();
        return new MarketDashboard(assets, MarketDates.currentTargetDate(),
                PROVIDER, MARKET_ZONE.getId());
    }

    private MarketDashboardAsset dashboardAsset(Asset asset, LocalDate latestCompleted) {
        Bar latest = marketRepository.findLatestBar(asset.symbol());
        String latestError = marketRepository.latestFetchError(asset.symbol());
        if (latest == null) {
            return new MarketDashboardAsset(asset, null, null,
                    latestError == null ? "MANQUANT" : "ERREUR",
                    latestError == null ? "Aucune donnée OHLCV reçue." : latestError);
        }
        String status = latestError != null ? "ERREUR"
                : latest.sessionDate().isBefore(latestCompleted) ? "EN CACHE" : "À JOUR";
        String message = latestError != null ? "Dernier échec : " + latestError
                : "Source : " + latest.source();
        return new MarketDashboardAsset(asset, latest.close(), latest.sessionDate(), status, message);
    }

    public List<ScoreRow> scores(LocalDate targetDate) {
        Map<String, AiScore> aiBySymbol = new HashMap<>();
        aiScores.findForDate(targetDate).forEach(score -> aiBySymbol.put(score.symbol(), score));
        return buildScoreRows(marketRepository.findAssets(),
                scoreRepository.findSnapshots(targetDate, null), aiBySymbol, targetDate);
    }

    public EvaluationSummary metrics(String symbol) {
        if (symbol != null && !symbol.isBlank()) {
            requireKnownSymbol(symbol.toUpperCase());
        }
        Set<String> activeSymbols = marketRepository.findAssets().stream()
                .map(Asset::symbol).collect(java.util.stream.Collectors.toSet());
        List<ScoreSnapshot> snapshots = scoreRepository.findAllSnapshots(
                symbol == null || symbol.isBlank() ? null : symbol.toUpperCase()).stream()
                .filter(row -> activeSymbols.contains(row.symbol()))
                .toList();
        return summarize(snapshots);
    }

    public AssetHistory history(String symbol) {
        String normalized = symbol.toUpperCase();
        requireKnownSymbol(normalized);
        List<ScoreSnapshot> snapshots = scoreRepository.findAllSnapshots(normalized);
        Map<LocalDate, List<ScoreSnapshot>> byDate = new TreeMap<>();
        snapshots.forEach(row -> byDate.computeIfAbsent(row.targetSessionDate(), ignored -> new ArrayList<>())
                .add(row));
        Map<LocalDate, AiScore> aiByDate = new HashMap<>();
        aiScores.findHistory(normalized).forEach(score -> {
            aiByDate.put(score.targetSessionDate(), score);
            byDate.putIfAbsent(score.targetSessionDate(), List.of());
        });
        Asset asset = marketRepository.findAssets().stream()
                .filter(row -> row.symbol().equals(normalized)).findFirst().orElseThrow();
        List<ScoreRow> history = byDate.entrySet().stream()
                .map(entry -> buildScoreRow(asset, entry.getKey(), entry.getValue(), aiByDate.get(entry.getKey())))
                .sorted(Comparator.comparing(ScoreRow::targetSessionDate))
                .toList();
        return new AssetHistory(normalized, marketRepository.findBars(normalized),
                history, summarize(snapshots));
    }

    public void requireKnownSymbol(String symbol) {
        boolean known = marketRepository.findAssets().stream()
                .anyMatch(asset -> asset.symbol().equals(symbol));
        if (!known) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Actif inconnu.");
        }
    }

    private List<ScoreRow> buildScoreRows(List<Asset> assets, List<ScoreSnapshot> snapshots,
                                          Map<String, AiScore> aiBySymbol, LocalDate targetDate) {
        Map<String, List<ScoreSnapshot>> bySymbol = new HashMap<>();
        snapshots.forEach(row -> bySymbol.computeIfAbsent(row.symbol(), ignored -> new ArrayList<>())
                .add(row));
        return assets.stream().map(asset -> buildScoreRow(asset, targetDate,
                        bySymbol.getOrDefault(asset.symbol(), List.of()), aiBySymbol.get(asset.symbol())))
                .toList();
    }

    private ScoreRow buildScoreRow(Asset asset, LocalDate targetDate, List<ScoreSnapshot> snapshots, AiScore aiScore) {
        Map<Integer, ScoreSnapshot> byNumber = new HashMap<>();
        snapshots.stream().filter(row -> row.targetSessionDate().equals(targetDate))
                .forEach(row -> byNumber.put(row.scoreNumber(), row));
        ScoreSnapshot evening = byNumber.get(1);
        ScoreSnapshot morning = byNumber.get(2);
        ScoreSnapshot realized = byNumber.get(3);
        BigDecimal morningError = realized == null || morning == null ? null
                : realized.returnPercent().subtract(morning.returnPercent());
        BigDecimal eveningError = realized == null || evening == null ? null
                : realized.returnPercent().subtract(evening.returnPercent());
        BigDecimal revision = evening == null || morning == null ? null
                : morning.returnPercent().subtract(evening.returnPercent());
        List<fr.boubourse.api.ApiModels.NewsArticle> articles = morning == null ? List.of()
                : scoreRepository.findNewsArticles(morning.id());
        return new ScoreRow(asset, targetDate, evening, morning, realized,
                morningError, eveningError, revision, articles, aiScore);
    }

    private EvaluationSummary summarize(List<ScoreSnapshot> snapshots) {
        Map<LocalDate, Map<String, Map<Integer, ScoreSnapshot>>> grouped = new HashMap<>();
        for (ScoreSnapshot snapshot : snapshots) {
            grouped.computeIfAbsent(snapshot.targetSessionDate(), ignored -> new HashMap<>())
                    .computeIfAbsent(snapshot.symbol(), ignored -> new HashMap<>())
                    .put(snapshot.scoreNumber(), snapshot);
        }
        List<ObservedPair> evening = new ArrayList<>();
        List<ObservedPair> morning = new ArrayList<>();
        for (Map.Entry<LocalDate, Map<String, Map<Integer, ScoreSnapshot>>> target : grouped.entrySet()) {
            for (Map<Integer, ScoreSnapshot> scores : target.getValue().values()) {
                ScoreSnapshot realized = scores.get(3);
                if (realized == null) {
                    continue;
                }
                addWalkForwardPair(evening, scores.get(1), realized, target.getKey());
                addWalkForwardPair(morning, scores.get(2), realized, target.getKey());
            }
        }
        return new EvaluationSummary(summarizePairs(evening), summarizePairs(morning));
    }

    private void addWalkForwardPair(List<ObservedPair> pairs, ScoreSnapshot prediction,
                                    ScoreSnapshot realized, LocalDate targetDate) {
        if (prediction == null || prediction.trainingCutoffDate() == null
                || !prediction.trainingCutoffDate().isBefore(targetDate)) {
            return;
        }
        OffsetDateTime marketOpen = targetDate.atTime(LocalTime.of(9, 0))
                .atZone(MARKET_ZONE).toOffsetDateTime();
        if (prediction.computedAt().isBefore(marketOpen)) {
            pairs.add(new ObservedPair(prediction.returnPercent(), realized.returnPercent()));
        }
    }

    private HorizonMetrics summarizePairs(List<ObservedPair> rows) {
        if (rows.isEmpty()) {
            return new HorizonMetrics(0, null, null, null, null, null);
        }
        double absoluteError = 0;
        double squaredError = 0;
        double baselineAbsolute = 0;
        double baselineSquared = 0;
        int directional = 0;
        int correct = 0;
        for (ObservedPair row : rows) {
            double predicted = row.predicted().doubleValue();
            double actual = row.realized().doubleValue();
            double error = actual - predicted;
            absoluteError += Math.abs(error);
            squaredError += error * error;
            baselineAbsolute += Math.abs(actual);
            baselineSquared += actual * actual;
            if (predicted != 0) {
                directional++;
                if (Double.compare(Math.signum(predicted), Math.signum(actual)) == 0) {
                    correct++;
                }
            }
        }
        int count = rows.size();
        return new HorizonMetrics(count, decimal(absoluteError / count),
                decimal(Math.sqrt(squaredError / count)),
                directional == 0 ? null : decimal(100.0 * correct / directional),
                decimal(baselineAbsolute / count), decimal(Math.sqrt(baselineSquared / count)));
    }

    private BigDecimal decimal(double value) {
        return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP);
    }

    private record ObservedPair(BigDecimal predicted, BigDecimal realized) {
    }
}
