CREATE TABLE assets (
    symbol VARCHAR(12) PRIMARY KEY,
    name VARCHAR(80) NOT NULL,
    asset_type VARCHAR(12) NOT NULL CHECK (asset_type IN ('ACTION', 'ETF')),
    display_order INTEGER NOT NULL UNIQUE
);

CREATE TABLE fetch_runs (
    id UUID PRIMARY KEY,
    symbol VARCHAR(12) NOT NULL REFERENCES assets(symbol),
    retrieved_at TIMESTAMPTZ NOT NULL,
    market_session_date DATE,
    source VARCHAR(40) NOT NULL,
    raw_response JSONB,
    success BOOLEAN NOT NULL,
    message TEXT
);
CREATE INDEX fetch_runs_retrieved_idx ON fetch_runs(retrieved_at);
CREATE INDEX fetch_runs_symbol_idx ON fetch_runs(symbol, retrieved_at DESC);

CREATE TABLE market_bars (
    symbol VARCHAR(12) NOT NULL REFERENCES assets(symbol),
    session_date DATE NOT NULL,
    open NUMERIC(18, 6) NOT NULL,
    high NUMERIC(18, 6) NOT NULL,
    low NUMERIC(18, 6) NOT NULL,
    close NUMERIC(18, 6) NOT NULL,
    volume BIGINT NOT NULL,
    retrieved_at TIMESTAMPTZ NOT NULL,
    source VARCHAR(40) NOT NULL,
    fetch_id UUID NOT NULL REFERENCES fetch_runs(id),
    PRIMARY KEY (symbol, session_date)
);
CREATE INDEX market_bars_date_idx ON market_bars(session_date DESC);

CREATE TABLE daily_forecasts (
    id UUID PRIMARY KEY,
    symbol VARCHAR(12) NOT NULL REFERENCES assets(symbol),
    forecast_date DATE NOT NULL,
    predicted_return NUMERIC(14, 8) NOT NULL,
    reference_session_date DATE NOT NULL,
    reference_close NUMERIC(18, 6) NOT NULL,
    computed_at TIMESTAMPTZ NOT NULL,
    model_version VARCHAR(40) NOT NULL,
    training_cutoff_date DATE,
    UNIQUE (symbol, forecast_date),
    CHECK (training_cutoff_date < forecast_date),
    CHECK (reference_session_date < forecast_date)
);
CREATE INDEX forecasts_date_idx ON daily_forecasts(forecast_date DESC);

CREATE FUNCTION prevent_forecast_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'Archived forecasts are immutable';
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER immutable_forecasts
    BEFORE UPDATE OR DELETE ON daily_forecasts
    FOR EACH ROW EXECUTE FUNCTION prevent_forecast_mutation();

CREATE TABLE daily_outcomes (
    forecast_id UUID PRIMARY KEY REFERENCES daily_forecasts(id),
    realized_return NUMERIC(14, 8) NOT NULL,
    error NUMERIC(14, 8) NOT NULL,
    direction_correct BOOLEAN NOT NULL,
    settled_at TIMESTAMPTZ NOT NULL,
    source VARCHAR(40) NOT NULL
);
