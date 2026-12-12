package fr.boubourse.repository;

import fr.boubourse.api.ApiModels.AiScore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

@Repository
public class AiScoreRepository {
    private static final String SCORES = """
            SELECT f.*, o.actual_return_percent, o.actual_score, o.score_error
            FROM ai_daily_forecasts f LEFT JOIN ai_daily_outcomes o USING (symbol, target_session_date)
            """;
    private static final RowMapper<AiScore> SCORE_MAPPER = (rs, row) -> new AiScore(
            rs.getString("symbol"), rs.getObject("target_session_date", LocalDate.class),
            rs.getBigDecimal("predicted_score"), rs.getObject("reference_session_date", LocalDate.class),
            rs.getBigDecimal("reference_close"), rs.getObject("computed_at", OffsetDateTime.class),
            rs.getObject("news_cutoff", OffsetDateTime.class), rs.getInt("news_count"), rs.getString("model"),
            rs.getString("explanation"), rs.getBigDecimal("actual_return_percent"),
            rs.getBigDecimal("actual_score"), rs.getBigDecimal("score_error"));

    private final JdbcTemplate jdbc;

    public AiScoreRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<AiScore> findForDate(LocalDate date) {
        return jdbc.query(SCORES + "WHERE f.target_session_date = ?", SCORE_MAPPER, date);
    }

    public List<AiScore> findHistory(String symbol) {
        return jdbc.query(SCORES + "WHERE f.symbol = ? ORDER BY f.target_session_date", SCORE_MAPPER, symbol);
    }

    public boolean savePrediction(AiScore score) {
        return jdbc.update("""
                INSERT INTO ai_daily_forecasts
                    (symbol, target_session_date, predicted_score, reference_session_date, reference_close,
                     computed_at, news_cutoff, news_count, model, explanation)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """, score.symbol(), score.targetSessionDate(), score.predictedScore(),
                score.referenceSessionDate(), score.referenceClose(), score.computedAt(), score.newsCutoff(),
                score.newsCount(), score.model(), score.explanation()) == 1;
    }

    public List<PendingEvaluation> findEvaluable(LocalDate through) {
        return jdbc.query("""
                SELECT f.symbol, f.target_session_date, f.predicted_score, f.reference_close, b.close AS actual_close
                FROM ai_daily_forecasts f
                JOIN market_bars b ON b.symbol = f.symbol AND b.session_date = f.target_session_date
                    AND b.source = 'MARKETSTACK'
                LEFT JOIN ai_daily_outcomes o ON o.symbol = f.symbol AND o.target_session_date = f.target_session_date
                WHERE f.target_session_date <= ? AND o.symbol IS NULL
                """, (rs, row) -> new PendingEvaluation(rs.getString("symbol"),
                rs.getObject("target_session_date", LocalDate.class), rs.getBigDecimal("predicted_score"),
                rs.getBigDecimal("reference_close"), rs.getBigDecimal("actual_close")), through);
    }

    public boolean saveOutcome(PendingEvaluation forecast, BigDecimal actualReturnPercent, BigDecimal actualScore,
                               OffsetDateTime settledAt) {
        return jdbc.update("""
                INSERT INTO ai_daily_outcomes
                    (symbol, target_session_date, actual_return_percent, actual_score, score_error, settled_at)
                VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, forecast.symbol(), forecast.targetDate(), actualReturnPercent, actualScore,
                actualScore.subtract(forecast.predictedScore()), settledAt) == 1;
    }

    public record PendingEvaluation(String symbol, LocalDate targetDate, BigDecimal predictedScore,
                                    BigDecimal referenceClose, BigDecimal actualClose) {
    }
}
