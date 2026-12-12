CREATE TABLE marketstack_bootstraps (
    history_start DATE PRIMARY KEY,
    target_through DATE NOT NULL CHECK (target_through >= history_start)
);

CREATE TABLE marketstack_import_progress (
    symbol VARCHAR(12) NOT NULL REFERENCES assets(symbol),
    history_start DATE NOT NULL,
    imported_through DATE NOT NULL CHECK (imported_through >= history_start),
    PRIMARY KEY (symbol, history_start)
);

CREATE TABLE ai_daily_forecasts (
    symbol VARCHAR(12) NOT NULL REFERENCES assets(symbol),
    target_session_date DATE NOT NULL,
    predicted_score NUMERIC(5, 2) NOT NULL CHECK (predicted_score BETWEEN 0 AND 100),
    reference_session_date DATE NOT NULL CHECK (reference_session_date < target_session_date),
    reference_close NUMERIC(18, 6) NOT NULL CHECK (reference_close > 0),
    computed_at TIMESTAMPTZ NOT NULL,
    news_cutoff TIMESTAMPTZ NOT NULL CHECK (news_cutoff <= computed_at),
    news_count INTEGER NOT NULL CHECK (news_count >= 0),
    model TEXT NOT NULL,
    explanation TEXT NOT NULL,
    PRIMARY KEY (symbol, target_session_date)
);

CREATE TABLE ai_daily_outcomes (
    symbol VARCHAR(12) NOT NULL,
    target_session_date DATE NOT NULL,
    actual_return_percent NUMERIC(14, 8) NOT NULL,
    actual_score NUMERIC(5, 2) NOT NULL CHECK (actual_score BETWEEN 0 AND 100),
    score_error NUMERIC(5, 2) NOT NULL CHECK (score_error BETWEEN -100 AND 100),
    settled_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (symbol, target_session_date),
    FOREIGN KEY (symbol, target_session_date) REFERENCES ai_daily_forecasts(symbol, target_session_date)
);
