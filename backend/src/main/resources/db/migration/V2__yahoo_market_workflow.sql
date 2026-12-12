ALTER TABLE assets ADD COLUMN active BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE assets ADD COLUMN quote_currency VARCHAR(3) NOT NULL DEFAULT 'EUR';
ALTER TABLE assets DROP CONSTRAINT assets_display_order_key;
CREATE UNIQUE INDEX assets_active_display_order_idx ON assets(display_order) WHERE active;

UPDATE assets SET quote_currency = 'CHF' WHERE symbol = 'NESN.SW';
UPDATE assets SET quote_currency = 'GBX' WHERE symbol = 'AZN.L';
UPDATE assets
SET active = FALSE
WHERE symbol NOT IN (
    'ASML.AS', 'SAP.DE', 'SIE.DE', 'MC.PA', 'OR.PA', 'TTE.PA', 'SU.PA',
    'SAN.PA', 'AIR.PA', 'RMS.PA', 'NESN.SW', 'AZN.L', 'EXSA.DE', 'EUNK.DE',
    'EXS1.DE', 'MEUD.PA', 'EXV1.DE', 'EXV3.DE', 'EXV4.DE', 'EXV6.DE'
);

CREATE TABLE news_articles (
    id UUID PRIMARY KEY,
    symbol VARCHAR(12) NOT NULL REFERENCES assets(symbol),
    article_key TEXT NOT NULL,
    title TEXT NOT NULL,
    summary TEXT,
    publisher VARCHAR(200),
    url TEXT,
    published_at TIMESTAMPTZ NOT NULL,
    fetched_at TIMESTAMPTZ NOT NULL,
    source VARCHAR(40) NOT NULL,
    sentiment_score NUMERIC(8, 6) NOT NULL CHECK (sentiment_score BETWEEN -1 AND 1),
    sentiment_model_version VARCHAR(40) NOT NULL,
    UNIQUE (symbol, article_key)
);
CREATE INDEX news_articles_symbol_date_idx ON news_articles(symbol, published_at DESC);

CREATE TABLE score_snapshots (
    id UUID PRIMARY KEY,
    symbol VARCHAR(12) NOT NULL REFERENCES assets(symbol),
    target_session_date DATE NOT NULL,
    score_number SMALLINT NOT NULL CHECK (score_number IN (1, 2, 3)),
    return_percent NUMERIC(14, 8) NOT NULL,
    reference_session_date DATE NOT NULL,
    reference_close NUMERIC(18, 6) NOT NULL CHECK (reference_close > 0),
    computed_at TIMESTAMPTZ NOT NULL,
    model_version VARCHAR(60) NOT NULL,
    training_cutoff_date DATE,
    news_adjustment NUMERIC(14, 8) NOT NULL DEFAULT 0,
    news_status VARCHAR(24) NOT NULL DEFAULT 'NOT_APPLICABLE',
    status_message TEXT,
    source VARCHAR(40) NOT NULL,
    UNIQUE (symbol, target_session_date, score_number),
    CHECK (reference_session_date < target_session_date),
    CHECK (training_cutoff_date IS NULL OR training_cutoff_date < target_session_date),
    CHECK (score_number = 3 OR training_cutoff_date IS NOT NULL)
);
CREATE INDEX score_snapshots_target_idx
    ON score_snapshots(target_session_date DESC, score_number, symbol);

CREATE TABLE score_snapshot_news (
    score_snapshot_id UUID NOT NULL REFERENCES score_snapshots(id),
    article_id UUID NOT NULL REFERENCES news_articles(id),
    PRIMARY KEY (score_snapshot_id, article_id)
);

CREATE FUNCTION prevent_score_snapshot_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'Score snapshots are immutable';
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER immutable_score_snapshots
    BEFORE UPDATE OR DELETE ON score_snapshots
    FOR EACH ROW EXECUTE FUNCTION prevent_score_snapshot_mutation();

CREATE FUNCTION prevent_news_archive_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'Archived news metadata is immutable';
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER immutable_news_articles
    BEFORE UPDATE OR DELETE ON news_articles
    FOR EACH ROW EXECUTE FUNCTION prevent_news_archive_mutation();
CREATE TRIGGER immutable_score_snapshot_news
    BEFORE UPDATE OR DELETE ON score_snapshot_news
    FOR EACH ROW EXECUTE FUNCTION prevent_news_archive_mutation();
