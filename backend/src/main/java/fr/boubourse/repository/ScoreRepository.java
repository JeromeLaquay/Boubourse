package fr.boubourse.repository;

import fr.boubourse.api.ApiModels.NewsArticle;
import fr.boubourse.api.ApiModels.ScoreSnapshot;
import fr.boubourse.service.MarketDataClient.ProviderArticle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Repository
public class ScoreRepository {
    private final JdbcTemplate jdbc;

    private final RowMapper<ScoreSnapshot> snapshotMapper = (rs, row) ->
            new ScoreSnapshot(rs.getObject("id", UUID.class), rs.getString("symbol"),
                    rs.getObject("target_session_date", LocalDate.class),
                    rs.getInt("score_number"), rs.getBigDecimal("return_percent"),
                    rs.getObject("reference_session_date", LocalDate.class),
                    rs.getBigDecimal("reference_close"),
                    rs.getObject("computed_at", OffsetDateTime.class),
                    rs.getString("model_version"),
                    rs.getObject("training_cutoff_date", LocalDate.class),
                    rs.getBigDecimal("news_adjustment"), rs.getString("news_status"),
                    rs.getString("status_message"), rs.getString("source"));

    public ScoreRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean saveSnapshot(ScoreSnapshot snapshot) {
        return jdbc.update("""
                INSERT INTO score_snapshots
                    (id, symbol, target_session_date, score_number, return_percent,
                     reference_session_date, reference_close, computed_at, model_version,
                     training_cutoff_date, news_adjustment, news_status, status_message, source)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (symbol, target_session_date, score_number) DO NOTHING
                """, snapshot.id(), snapshot.symbol(), snapshot.targetSessionDate(),
                snapshot.scoreNumber(), snapshot.returnPercent(), snapshot.referenceSessionDate(),
                snapshot.referenceClose(), snapshot.computedAt(), snapshot.modelVersion(),
                snapshot.trainingCutoffDate(), snapshot.newsAdjustment(), snapshot.newsStatus(),
                snapshot.statusMessage(), snapshot.source()) > 0;
    }

    public ScoreSnapshot findSnapshot(String symbol, LocalDate targetDate, int scoreNumber) {
        List<ScoreSnapshot> snapshots = jdbc.query("""
                SELECT * FROM score_snapshots
                WHERE symbol = ? AND target_session_date = ? AND score_number = ?
                """, snapshotMapper, symbol, targetDate, scoreNumber);
        return snapshots.isEmpty() ? null : snapshots.getFirst();
    }

    public List<ScoreSnapshot> findSnapshots(LocalDate targetDate, String symbol) {
        if (symbol == null) {
            return jdbc.query("""
                    SELECT * FROM score_snapshots WHERE target_session_date = ?
                    ORDER BY symbol, score_number
                    """, snapshotMapper, targetDate);
        }
        return jdbc.query("""
                SELECT * FROM score_snapshots
                WHERE target_session_date = ? AND symbol = ?
                ORDER BY symbol, score_number
                """, snapshotMapper, targetDate, symbol);
    }

    public List<ScoreSnapshot> findAllSnapshots(String symbol) {
        if (symbol == null) {
            return jdbc.query("""
                    SELECT * FROM score_snapshots ORDER BY target_session_date, symbol, score_number
                    """, snapshotMapper);
        }
        return jdbc.query("""
                SELECT * FROM score_snapshots WHERE symbol = ?
                ORDER BY target_session_date, score_number
                """, snapshotMapper, symbol);
    }

    public UUID saveArticle(String symbol, ProviderArticle article, OffsetDateTime fetchedAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO news_articles
                    (id, symbol, article_key, title, summary, publisher, url, published_at,
                     fetched_at, source, sentiment_score, sentiment_model_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (symbol, article_key) DO NOTHING
                """, id, symbol, article.articleKey(), article.title(), article.summary(),
                article.publisher(), article.url(), article.publishedAt(), fetchedAt,
                article.source(), article.sentimentScore(), article.sentimentModelVersion());
        return jdbc.queryForObject("""
                SELECT id FROM news_articles WHERE symbol = ? AND article_key = ?
                """, UUID.class, symbol, article.articleKey());
    }

    public void attachArticles(UUID snapshotId, List<UUID> articleIds) {
        for (UUID articleId : articleIds) {
            jdbc.update("""
                    INSERT INTO score_snapshot_news (score_snapshot_id, article_id)
                    VALUES (?, ?) ON CONFLICT DO NOTHING
                    """, snapshotId, articleId);
        }
    }

    public List<NewsArticle> findNewsArticles(UUID snapshotId) {
        return jdbc.query("""
                SELECT n.* FROM news_articles n
                JOIN score_snapshot_news link ON link.article_id = n.id
                WHERE link.score_snapshot_id = ?
                ORDER BY n.published_at DESC, n.id
                """, (rs, row) -> new NewsArticle(rs.getObject("id", UUID.class),
                rs.getString("symbol"), rs.getString("article_key"), rs.getString("title"),
                rs.getString("summary"), rs.getString("publisher"), rs.getString("url"),
                rs.getObject("published_at", OffsetDateTime.class),
                rs.getObject("fetched_at", OffsetDateTime.class), rs.getString("source"),
                rs.getBigDecimal("sentiment_score"), rs.getString("sentiment_model_version")),
                snapshotId);
    }
}
