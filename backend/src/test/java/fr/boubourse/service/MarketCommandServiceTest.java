package fr.boubourse.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import fr.boubourse.api.ApiModels.Asset;
import fr.boubourse.api.ApiModels.Bar;
import fr.boubourse.api.ApiModels.DataRefreshSummary;
import fr.boubourse.api.ApiModels.MorningWorkflowResult;
import fr.boubourse.api.ApiModels.ScoreSnapshot;
import fr.boubourse.repository.BoubourseRepository;
import fr.boubourse.repository.ScoreRepository;
import fr.boubourse.service.MarketDataClient.OhlcvBar;
import fr.boubourse.service.MarketDataClient.ProviderArticle;
import fr.boubourse.service.MarketDataClient.ProviderResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MarketCommandServiceTest {
    private static final LocalDate TARGET = LocalDate.of(2026, 12, 10);
    private static final Asset ASSET = new Asset("ASML.AS", "ASML", "ACTION", 0, "EUR");

    private BoubourseRepository marketRepository;
    private ScoreRepository scoreRepository;
    private MarketDataClient marketData;
    private MarketCommandService commands;

    @BeforeEach
    void setUp() {
        marketRepository = mock(BoubourseRepository.class);
        scoreRepository = mock(ScoreRepository.class);
        marketData = mock(MarketDataClient.class);
        PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        doNothing().when(transactionManager).commit(any());
        doNothing().when(transactionManager).rollback(any());
        commands = new MarketCommandService(marketRepository, scoreRepository, marketData,
                new ObjectMapper().registerModule(new JavaTimeModule()), transactionManager);
        when(marketRepository.findAssets()).thenReturn(List.of(ASSET));
    }

    @Test
    void anArchivedEveningSnapshotIsNotReplaced() {
        when(scoreRepository.findSnapshot(ASSET.symbol(), TARGET, 1)).thenReturn(snapshot(1));

        assertEquals(0, commands.generateEveningScores(TARGET));

        verify(marketRepository, never()).findBars(ASSET.symbol());
        verify(scoreRepository, never()).saveSnapshot(any());
    }

    @Test
    void anArchivedMorningSnapshotIsNotFetchedOrReplaced() {
        when(scoreRepository.findSnapshot(ASSET.symbol(), TARGET, 1)).thenReturn(snapshot(1));
        when(scoreRepository.findSnapshot(ASSET.symbol(), TARGET, 2)).thenReturn(snapshot(2));

        MorningWorkflowResult result = commands.generateMorningScores(TARGET);

        assertEquals(1, result.unchanged());
        verify(marketData, never()).news(any(), any(), any());
        verify(scoreRepository, never()).saveSnapshot(any());
    }

    @Test
    void noUsableNewsArchivesTheUnchangedMorningScoreAndExplicitStatus() {
        when(scoreRepository.findSnapshot(ASSET.symbol(), TARGET, 1)).thenReturn(snapshot(1));
        when(marketData.news(any(), any(), any())).thenReturn(new ProviderResponse<>(
                true, ASSET.symbol(), "YAHOO_FINANCE",
                "Aucun article Yahoo exploitable depuis la clôture précédente.",
                OffsetDateTime.now(), List.<ProviderArticle>of()));
        when(scoreRepository.saveSnapshot(any())).thenReturn(true);

        MorningWorkflowResult result = commands.generateMorningScores(TARGET);

        assertEquals(1, result.unchanged());
        verify(scoreRepository).saveSnapshot(org.mockito.ArgumentMatchers.argThat(
                score -> score.scoreNumber() == 2
                        && score.returnPercent().compareTo(new BigDecimal("0.25")) == 0
                        && score.newsAdjustment().signum() == 0
                        && score.newsStatus().equals("NO_NEWS")));
    }

    @Test
    void dataOnlyRefreshPersistsOnlyNewBarsWithoutCreatingScoreSnapshots() {
        LocalDate throughDate = TARGET.minusDays(1);
        LocalDate cachedDate = throughDate.minusDays(1);
        OffsetDateTime retrievedAt = OffsetDateTime.now();
        when(marketRepository.findLatestMarketstackBar(ASSET.symbol())).thenReturn(bar(cachedDate, "100"));
        when(marketData.history(ASSET.symbol(), throughDate, throughDate)).thenReturn(new ProviderResponse<>(
                true, ASSET.symbol(), "MARKETSTACK", "1 séance reçue.",
                retrievedAt, List.of(new OhlcvBar(throughDate, new BigDecimal("100"),
                        new BigDecimal("102"), new BigDecimal("99"), new BigDecimal("101"), 1000))));

        DataRefreshSummary result = commands.refreshAll(throughDate);

        assertEquals(1, result.completed());
        assertEquals(0, result.failed());
        assertEquals(0, result.skipped());
        assertEquals("MARKETSTACK", result.provider());
        verify(marketRepository).saveBars(org.mockito.ArgumentMatchers.argThat(
                bars -> bars.size() == 1 && bars.getFirst().sessionDate().equals(throughDate)
                        && bars.getFirst().source().equals("MARKETSTACK")));
        verify(scoreRepository, never()).saveSnapshot(any());
        verify(marketData, never()).news(any(), any(), any());
    }

    @Test
    void rateLimitStopsTheRefreshBeforeCallingTheNextSymbol() {
        Asset second = new Asset("SAP.DE", "SAP", "ACTION", 1, "EUR");
        Asset third = new Asset("SIE.DE", "Siemens", "ACTION", 2, "EUR");
        when(marketRepository.findAssets()).thenReturn(List.of(ASSET, second, third));
        when(marketData.history(ASSET.symbol(), TARGET, TARGET))
                .thenReturn(new ProviderResponse<>(false, ASSET.symbol(), "MARKETSTACK",
                        "Marketstack a renvoyé HTTP 429.", null, List.of(), true));

        DataRefreshSummary result = commands.refreshAll(TARGET);

        assertEquals(1, result.failed());
        assertEquals(2, result.skipped());
        assertEquals(true, result.stoppedEarly());
        assertEquals("Marketstack a renvoyé HTTP 429.", result.stopReason());
        verify(marketData).history(ASSET.symbol(), TARGET, TARGET);
        verify(marketData, never()).history(eq(second.symbol()), any(), any());
        verify(marketData, never()).history(eq(third.symbol()), any(), any());
        verify(scoreRepository, never()).saveSnapshot(any());
    }

    @Test
    void startupBackfillsOlderBarsEvenIfANewerBarExistsAndResumesAfterAQuotaStop() {
        LocalDate start = TARGET.minusDays(1200);
        LocalDate firstEnd = start.plusDays(999);
        when(marketRepository.bootstrapTarget(eq(start), any())).thenReturn(TARGET);
        when(marketRepository.findLatestMarketstackBar(ASSET.symbol())).thenReturn(bar(TARGET, "105"));
        when(marketData.history(ASSET.symbol(), start, firstEnd)).thenReturn(history(firstEnd));
        when(marketData.history(ASSET.symbol(), firstEnd.plusDays(1), TARGET)).thenReturn(
                new ProviderResponse<>(false, ASSET.symbol(), "MARKETSTACK", "Quota atteint", null, List.of(), true),
                history(TARGET));

        assertEquals(1, commands.bootstrapHistory(start, TARGET).results().getFirst().barsImported());
        verify(marketRepository).markImportedThrough(ASSET.symbol(), start, firstEnd);
        verify(marketRepository, never()).markImportedThrough(ASSET.symbol(), start, TARGET);

        when(marketRepository.importedThrough(ASSET.symbol(), start)).thenReturn(firstEnd);
        assertEquals(1, commands.bootstrapHistory(start, TARGET.plusDays(1)).completed());
        verify(marketRepository).markImportedThrough(ASSET.symbol(), start, TARGET);
        verify(marketData, times(1)).history(ASSET.symbol(), start, firstEnd);

        when(marketRepository.importedThrough(ASSET.symbol(), start)).thenReturn(TARGET);
        assertEquals(1, commands.bootstrapHistory(start, TARGET.plusDays(2)).skipped());
        verify(marketData, times(2)).history(ASSET.symbol(), firstEnd.plusDays(1), TARGET);
    }

    @Test
    void dailyRefreshDoesNotAdvanceOnAnEmptyProviderResponse() {
        when(marketRepository.findLatestMarketstackBar(ASSET.symbol())).thenReturn(bar(TARGET.minusDays(1), "105"));
        when(marketData.history(ASSET.symbol(), TARGET, TARGET)).thenReturn(
                new ProviderResponse<>(true, ASSET.symbol(), "MARKETSTACK", "Aucune séance", null, List.of()));

        assertEquals(1, commands.refreshAll(TARGET).failed());
        verify(marketRepository, never()).saveBars(any());
        verify(marketRepository, never()).markImportedThrough(any(), any(), any());
    }

    @Test
    void eveningScoringUsesCachedBarsWithoutCallingYahoo() {
        List<Bar> cachedBars = List.of(
                bar(TARGET.minusDays(6), "100"),
                bar(TARGET.minusDays(5), "101"),
                bar(TARGET.minusDays(4), "102"),
                bar(TARGET.minusDays(3), "103"),
                bar(TARGET.minusDays(2), "104"),
                bar(TARGET.minusDays(1), "105"));
        when(marketRepository.findBars(ASSET.symbol())).thenReturn(cachedBars);
        when(scoreRepository.saveSnapshot(any())).thenReturn(true);

        assertEquals(1, commands.generateEveningScores(TARGET));

        verify(scoreRepository).saveSnapshot(org.mockito.ArgumentMatchers.argThat(
                snapshot -> snapshot.scoreNumber() == 1
                        && snapshot.referenceSessionDate().equals(TARGET.minusDays(1))));
        verify(marketData, never()).history(any(), any(), any());
        verify(marketData, never()).news(any(), any(), any());
    }

    @Test
    void morningNewsIncludesTheExactEightOclockCutoffAndExcludesLaterArticles() {
        OffsetDateTime previousClose = OffsetDateTime.of(
                2026, 12, 9, 18, 0, 0, 0, ZoneOffset.ofHours(1));
        OffsetDateTime morningCutoff = OffsetDateTime.of(
                2026, 12, 10, 8, 0, 0, 0, ZoneOffset.ofHours(1));
        ProviderArticle beforeCutoff = article("before-cutoff", morningCutoff.minusMinutes(1),
                BigDecimal.ONE);
        ProviderArticle atCutoff = article("at-cutoff", morningCutoff, BigDecimal.ONE.negate());
        ProviderArticle afterCutoff = article("after-cutoff", morningCutoff.plusMinutes(1),
                BigDecimal.ONE);
        when(scoreRepository.findSnapshot(ASSET.symbol(), TARGET, 1)).thenReturn(snapshot(1));
        when(marketData.news(ASSET.symbol(), previousClose, morningCutoff))
                .thenReturn(new ProviderResponse<>(true, ASSET.symbol(), "YAHOO_FINANCE",
                        "Articles de test.", OffsetDateTime.now(),
                        List.of(beforeCutoff, atCutoff, afterCutoff)));
        when(scoreRepository.saveSnapshot(any())).thenReturn(true);
        when(scoreRepository.saveArticle(any(), any(), any())).thenReturn(UUID.randomUUID());

        commands.generateMorningScores(TARGET);

        ArgumentCaptor<ProviderArticle> articles = ArgumentCaptor.forClass(ProviderArticle.class);
        verify(scoreRepository, times(2))
                .saveArticle(eq(ASSET.symbol()), articles.capture(), any());
        assertEquals(List.of("before-cutoff", "at-cutoff"),
                articles.getAllValues().stream().map(ProviderArticle::articleKey).toList());
        verify(scoreRepository).saveSnapshot(org.mockito.ArgumentMatchers.argThat(
                score -> score.scoreNumber() == 2 && score.newsAdjustment().signum() < 0));
    }

    private ProviderArticle article(String key, OffsetDateTime publishedAt, BigDecimal sentiment) {
        return new ProviderArticle(key, key, null, "Yahoo Finance", null, publishedAt,
                "YAHOO_FINANCE", sentiment, "local-headline-lexicon-en-only-v2");
    }

    private Bar bar(LocalDate sessionDate, String close) {
        BigDecimal value = new BigDecimal(close);
        return new Bar(ASSET.symbol(), sessionDate, value, value, value, value, 1000,
                OffsetDateTime.now(), "MARKETSTACK", UUID.randomUUID());
    }

    private ProviderResponse<OhlcvBar> history(LocalDate date) {
        return new ProviderResponse<>(true, ASSET.symbol(), "MARKETSTACK", "Une clôture", null,
                List.of(new OhlcvBar(date, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, 1000)));
    }

    private ScoreSnapshot snapshot(int scoreNumber) {
        return new ScoreSnapshot(UUID.randomUUID(), ASSET.symbol(), TARGET, scoreNumber,
                new BigDecimal("0.25"), TARGET.minusDays(1), new BigDecimal("100"),
                OffsetDateTime.now(), "test-model", TARGET.minusDays(1),
                BigDecimal.ZERO, scoreNumber == 2 ? "NO_NEWS" : "NOT_APPLICABLE",
                "test", "YAHOO_FINANCE");
    }
}
