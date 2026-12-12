package fr.boubourse.repository;

import fr.boubourse.api.ApiModels.Asset;
import fr.boubourse.api.ApiModels.Bar;
import fr.boubourse.api.ApiModels.Forecast;
import fr.boubourse.api.ApiModels.ForecastView;
import fr.boubourse.api.ApiModels.Outcome;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

@Repository
public class BoubourseRepository {
    private static final ZoneId MARKET_ZONE = ZoneId.of("Europe/Paris");
    private final JdbcTemplate jdbc;

    private final RowMapper<Asset> assetMapper = (rs, row) ->
            new Asset(rs.getString("symbol"), rs.getString("name"),
                    rs.getString("asset_type"), rs.getInt("display_order"),
                    rs.getString("quote_currency"));

    private final RowMapper<Bar> barMapper = (rs, row) ->
            new Bar(rs.getString("symbol"), rs.getObject("session_date", LocalDate.class),
                    rs.getBigDecimal("open"), rs.getBigDecimal("high"), rs.getBigDecimal("low"),
                    rs.getBigDecimal("close"), rs.getLong("volume"),
                    rs.getObject("retrieved_at", OffsetDateTime.class), rs.getString("source"),
                    rs.getObject("fetch_id", UUID.class));

    private final RowMapper<Forecast> forecastMapper = (rs, row) ->
            new Forecast(rs.getObject("id", UUID.class), rs.getString("symbol"),
                    rs.getObject("forecast_date", LocalDate.class), rs.getBigDecimal("predicted_return"),
                    rs.getObject("reference_session_date", LocalDate.class),
                    rs.getBigDecimal("reference_close"), rs.getObject("computed_at", OffsetDateTime.class),
                    rs.getString("model_version"), rs.getObject("training_cutoff_date", LocalDate.class));

    public BoubourseRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void seedAssets() {
        String[][] stocks = {
                {"ASML.AS", "ASML", "EUR"}, {"SAP.DE", "SAP", "EUR"},
                {"SIE.DE", "Siemens", "EUR"}, {"MC.PA", "LVMH", "EUR"},
                {"OR.PA", "L'Oréal", "EUR"}, {"TTE.PA", "TotalEnergies", "EUR"},
                {"SU.PA", "Schneider Electric", "EUR"}, {"SAN.PA", "Sanofi", "EUR"},
                {"AIR.PA", "Airbus", "EUR"}, {"RMS.PA", "Hermès", "EUR"},
                {"NESN.SW", "Nestlé", "CHF"}, {"AZN.L", "AstraZeneca", "GBX"}
        };
        String[][] etfs = {
                {"EXSA.DE", "iShares STOXX Europe 600", "EUR"},
                {"EUNK.DE", "iShares Core MSCI Europe", "EUR"},
                {"EXS1.DE", "iShares Core DAX", "EUR"},
                {"MEUD.PA", "Amundi MSCI Europe", "EUR"},
                {"EXV1.DE", "iShares STOXX Europe 600 sector ETF", "EUR"},
                {"EXV3.DE", "iShares STOXX Europe 600 sector ETF", "EUR"},
                {"EXV4.DE", "iShares STOXX Europe 600 sector ETF", "EUR"},
                {"EXV6.DE", "iShares STOXX Europe 600 sector ETF", "EUR"}
        };
        int order = 0;
        for (String[] asset : stocks) {
            insertAsset(asset[0], asset[1], "ACTION", order++, asset[2]);
        }
        for (String[] asset : etfs) {
            insertAsset(asset[0], asset[1], "ETF", order++, asset[2]);
        }
    }

    private void insertAsset(String symbol, String name, String type, int order, String currency) {
        jdbc.update("""
                INSERT INTO assets (symbol, name, asset_type, display_order, active, quote_currency)
                VALUES (?, ?, ?, ?, TRUE, ?)
                ON CONFLICT (symbol) DO UPDATE SET
                    name = EXCLUDED.name, asset_type = EXCLUDED.asset_type,
                    display_order = EXCLUDED.display_order, active = TRUE,
                    quote_currency = EXCLUDED.quote_currency
                """, symbol, name, type, order, currency);
    }

    public List<Asset> findAssets() {
        return jdbc.query("SELECT * FROM assets WHERE active = TRUE ORDER BY display_order", assetMapper);
    }

    public Bar findLatestBar(String symbol) {
        List<Bar> rows = jdbc.query("""
                SELECT * FROM market_bars WHERE symbol = ?
                ORDER BY session_date DESC LIMIT 1
                """, barMapper, symbol);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public Bar findLatestMarketstackBar(String symbol) {
        List<Bar> rows = jdbc.query("""
                SELECT * FROM market_bars WHERE symbol = ? AND source = 'MARKETSTACK'
                ORDER BY session_date DESC LIMIT 1
                """, barMapper, symbol);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public List<Bar> findRecentMarketstackBars(String symbol, LocalDate before, int limit) {
        return jdbc.query("""
                SELECT * FROM (
                    SELECT * FROM market_bars WHERE symbol = ? AND source = 'MARKETSTACK' AND session_date < ?
                    ORDER BY session_date DESC LIMIT ?
                ) recent ORDER BY session_date
                """, barMapper, symbol, before, limit);
    }

    public LocalDate bootstrapTarget(LocalDate start, LocalDate through) {
        jdbc.update("""
                INSERT INTO marketstack_bootstraps (history_start, target_through)
                VALUES (?, ?) ON CONFLICT DO NOTHING
                """, start, through);
        return jdbc.queryForObject("""
                SELECT target_through FROM marketstack_bootstraps WHERE history_start = ?
                """, LocalDate.class, start);
    }

    public LocalDate importedThrough(String symbol, LocalDate start) {
        List<LocalDate> rows = jdbc.query("""
                SELECT imported_through FROM marketstack_import_progress WHERE symbol = ? AND history_start = ?
                """, (rs, row) -> rs.getObject(1, LocalDate.class), symbol, start);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public void markImportedThrough(String symbol, LocalDate start, LocalDate through) {
        jdbc.update("""
                INSERT INTO marketstack_import_progress (symbol, history_start, imported_through)
                VALUES (?, ?, ?)
                ON CONFLICT (symbol, history_start) DO UPDATE SET imported_through =
                    GREATEST(marketstack_import_progress.imported_through, EXCLUDED.imported_through)
                """, symbol, start, through);
    }

    public List<Bar> findBars(String symbol) {
        return jdbc.query("""
                SELECT * FROM market_bars WHERE symbol = ?
                ORDER BY session_date
                """, barMapper, symbol);
    }

    public Bar findBar(String symbol, LocalDate sessionDate) {
        List<Bar> rows = jdbc.query("""
                SELECT * FROM market_bars WHERE symbol = ? AND session_date = ?
                """, barMapper, symbol, sessionDate);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public Bar findPreviousBar(String symbol, LocalDate sessionDate) {
        List<Bar> rows = jdbc.query("""
                SELECT * FROM market_bars WHERE symbol = ? AND session_date < ?
                ORDER BY session_date DESC LIMIT 1
                """, barMapper, symbol, sessionDate);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public void saveFetch(UUID id, String symbol, OffsetDateTime retrievedAt, LocalDate sessionDate,
                          String source, String rawResponse, boolean success, String message) {
        jdbc.update("""
                INSERT INTO fetch_runs (id, symbol, retrieved_at, market_session_date, source,
                                        raw_response, success, message)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), ?, ?)
                ON CONFLICT (id) DO UPDATE SET
                    retrieved_at = EXCLUDED.retrieved_at,
                    market_session_date = EXCLUDED.market_session_date,
                    source = EXCLUDED.source,
                    raw_response = EXCLUDED.raw_response,
                    success = EXCLUDED.success,
                    message = EXCLUDED.message
                """, id, symbol, retrievedAt, sessionDate, source, rawResponse, success, message);
    }

    public void saveBars(List<Bar> bars) {
        for (Bar bar : bars) {
            jdbc.update("""
                    INSERT INTO market_bars (symbol, session_date, open, high, low, close, volume,
                                             retrieved_at, source, fetch_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (symbol, session_date) DO UPDATE SET
                        open = EXCLUDED.open, high = EXCLUDED.high, low = EXCLUDED.low,
                        close = EXCLUDED.close, volume = EXCLUDED.volume,
                        retrieved_at = EXCLUDED.retrieved_at, source = EXCLUDED.source,
                        fetch_id = EXCLUDED.fetch_id
                    """, bar.symbol(), bar.sessionDate(), bar.open(), bar.high(), bar.low(),
                    bar.close(), bar.volume(), bar.retrievedAt(), bar.source(), bar.fetchId());
        }
    }

    public int countCalls(LocalDate marketDate) {
        OffsetDateTime start = marketDate.atStartOfDay(MARKET_ZONE).toOffsetDateTime();
        OffsetDateTime end = marketDate.plusDays(1).atStartOfDay(MARKET_ZONE).toOffsetDateTime();
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM fetch_runs WHERE source = 'ALPHA_VANTAGE'
                  AND retrieved_at >= ? AND retrieved_at < ?
                """, Integer.class, start, end);
    }

    public boolean successfullyFetchedToday(String symbol, LocalDate marketDate) {
        OffsetDateTime start = marketDate.atStartOfDay(MARKET_ZONE).toOffsetDateTime();
        OffsetDateTime end = marketDate.plusDays(1).atStartOfDay(MARKET_ZONE).toOffsetDateTime();
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM fetch_runs WHERE symbol = ? AND source = 'ALPHA_VANTAGE'
                  AND success = TRUE AND retrieved_at >= ? AND retrieved_at < ?
                """, Integer.class, symbol, start, end);
        return count != null && count > 0;
    }

    public String latestFetchError(String symbol) {
        List<String> rows = jdbc.query("""
                SELECT CASE WHEN success THEN NULL ELSE message END
                FROM fetch_runs WHERE symbol = ? AND source = 'MARKETSTACK'
                ORDER BY retrieved_at DESC LIMIT 1
                """, (rs, row) -> rs.getString(1), symbol);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public boolean saveForecast(Forecast forecast) {
        return jdbc.update("""
                INSERT INTO daily_forecasts
                    (id, symbol, forecast_date, predicted_return, reference_session_date,
                     reference_close, computed_at, model_version, training_cutoff_date)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (symbol, forecast_date) DO NOTHING
                """, forecast.id(), forecast.symbol(), forecast.forecastDate(),
                forecast.predictedReturn(), forecast.referenceSessionDate(), forecast.referenceClose(),
                forecast.computedAt(), forecast.modelVersion(), forecast.trainingCutoffDate()) > 0;
    }

    public List<Forecast> findForecasts(LocalDate date) {
        return jdbc.query("""
                SELECT * FROM daily_forecasts WHERE forecast_date = ? ORDER BY symbol
                """, forecastMapper, date);
    }

    public List<Forecast> findUnsettledForecasts(LocalDate throughDate) {
        return jdbc.query("""
                SELECT f.* FROM daily_forecasts f
                LEFT JOIN daily_outcomes o ON o.forecast_id = f.id
                WHERE o.forecast_id IS NULL AND f.forecast_date <= ?
                ORDER BY f.forecast_date, f.symbol
                """, forecastMapper, throughDate);
    }

    public List<ForecastView> findForecastViews(LocalDate date) {
        return jdbc.query("""
                SELECT f.*, o.forecast_id AS outcome_id, o.realized_return, o.error,
                       o.direction_correct, o.settled_at, o.source AS outcome_source
                FROM daily_forecasts f LEFT JOIN daily_outcomes o ON o.forecast_id = f.id
                WHERE f.forecast_date = ? ORDER BY f.symbol
                """, (rs, row) -> {
            Forecast forecast = forecastMapper.mapRow(rs, row);
            UUID outcomeId = rs.getObject("outcome_id", UUID.class);
            Outcome outcome = outcomeId == null ? null : new Outcome(outcomeId,
                    rs.getBigDecimal("realized_return"), rs.getBigDecimal("error"),
                    rs.getBoolean("direction_correct"),
                    rs.getObject("settled_at", OffsetDateTime.class), rs.getString("outcome_source"));
            return new ForecastView(forecast, outcome);
        }, date);
    }

    public void saveOutcome(Outcome outcome) {
        jdbc.update("""
                INSERT INTO daily_outcomes
                    (forecast_id, realized_return, error, direction_correct, settled_at, source)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (forecast_id) DO NOTHING
                """, outcome.forecastId(), outcome.realizedReturn(), outcome.error(),
                outcome.directionCorrect(), outcome.settledAt(), outcome.source());
    }

    public boolean hasOutcome(UUID forecastId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM daily_outcomes WHERE forecast_id = ?
                """, Integer.class, forecastId);
        return count != null && count > 0;
    }

    public List<ForecastView> findSettledForecasts() {
        return jdbc.query("""
                SELECT f.*, o.forecast_id AS outcome_id, o.realized_return, o.error,
                       o.direction_correct, o.settled_at, o.source AS outcome_source
                FROM daily_forecasts f JOIN daily_outcomes o ON o.forecast_id = f.id
                ORDER BY f.forecast_date
                """, (rs, row) -> {
            Forecast forecast = forecastMapper.mapRow(rs, row);
            Outcome outcome = new Outcome(rs.getObject("outcome_id", UUID.class),
                    rs.getBigDecimal("realized_return"), rs.getBigDecimal("error"),
                    rs.getBoolean("direction_correct"), rs.getObject("settled_at", OffsetDateTime.class),
                    rs.getString("outcome_source"));
            return new ForecastView(forecast, outcome);
        });
    }

    public List<ForecastView> findSettledForecasts(String symbol) {
        return jdbc.query("""
                SELECT f.*, o.forecast_id AS outcome_id, o.realized_return, o.error,
                       o.direction_correct, o.settled_at, o.source AS outcome_source
                FROM daily_forecasts f JOIN daily_outcomes o ON o.forecast_id = f.id
                WHERE f.symbol = ? ORDER BY f.forecast_date DESC
                """, (rs, row) -> {
            Forecast forecast = forecastMapper.mapRow(rs, row);
            Outcome outcome = new Outcome(rs.getObject("outcome_id", UUID.class),
                    rs.getBigDecimal("realized_return"), rs.getBigDecimal("error"),
                    rs.getBoolean("direction_correct"), rs.getObject("settled_at", OffsetDateTime.class),
                    rs.getString("outcome_source"));
            return new ForecastView(forecast, outcome);
        }, symbol);
    }
}
