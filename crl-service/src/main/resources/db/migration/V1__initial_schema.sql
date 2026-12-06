CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE issuer (
    issuer_id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    country_code CHAR(2),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE security (
    security_id TEXT NOT NULL,
    issuer_id TEXT NOT NULL REFERENCES issuer(issuer_id),
    name TEXT NOT NULL,
    rating TEXT NOT NULL,
    sector TEXT,
    valid_from DATE NOT NULL,
    valid_to DATE NOT NULL DEFAULT 'infinity',
    recorded_from TIMESTAMPTZ NOT NULL DEFAULT now(),
    recorded_to TIMESTAMPTZ NOT NULL DEFAULT 'infinity',
    PRIMARY KEY (security_id, valid_from, recorded_from),
    CHECK (valid_from < valid_to),
    CHECK (recorded_from < recorded_to),
    EXCLUDE USING gist (
        security_id WITH =,
        daterange(valid_from, valid_to, '[)') WITH &&,
        tstzrange(recorded_from, recorded_to, '[)') WITH &&
    )
);
CREATE INDEX security_issuer_idx ON security (issuer_id);

CREATE TABLE position (
    position_id TEXT PRIMARY KEY,
    book TEXT NOT NULL,
    security_id TEXT NOT NULL,
    side TEXT NOT NULL CHECK (side IN ('BUYER', 'SELLER')),
    notional NUMERIC(24, 4) NOT NULL CHECK (notional > 0),
    coupon_bp NUMERIC(12, 6) NOT NULL,
    as_of DATE NOT NULL
);
CREATE INDEX position_book_asof_idx ON position (book, as_of);

CREATE TABLE cds_quote (
    security_id TEXT NOT NULL,
    tenor_years INTEGER NOT NULL CHECK (tenor_years > 0),
    spread_bp NUMERIC(12, 6) NOT NULL CHECK (spread_bp >= 0),
    as_of DATE NOT NULL,
    PRIMARY KEY (security_id, tenor_years, as_of)
);

CREATE TABLE spread_history (
    series_id TEXT NOT NULL,
    date DATE NOT NULL,
    oas_bp NUMERIC(12, 6) NOT NULL,
    PRIMARY KEY (series_id, date)
);

CREATE TABLE clo_loan (
    loan_id TEXT PRIMARY KEY,
    pool_id TEXT NOT NULL,
    par NUMERIC(24, 4) NOT NULL CHECK (par >= 0),
    spread_bp NUMERIC(12, 6) NOT NULL,
    rating TEXT NOT NULL,
    maturity DATE NOT NULL
);
CREATE INDEX clo_loan_pool_idx ON clo_loan (pool_id);

CREATE TABLE cds_curve (
    curve_id CHAR(64) PRIMARY KEY,
    canonical_input JSONB NOT NULL,
    model_version TEXT NOT NULL,
    as_of DATE NOT NULL,
    hazard_rates JSONB NOT NULL,
    survival JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE run (
    run_id CHAR(64) PRIMARY KEY,
    kind TEXT NOT NULL,
    canonical_input JSONB NOT NULL,
    model_version TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED')),
    attempt INTEGER NOT NULL DEFAULT 1 CHECK (attempt > 0),
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    exec_started_at TIMESTAMPTZ,
    heartbeat_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at TIMESTAMPTZ,
    error JSONB
);
CREATE INDEX run_status_heartbeat_idx ON run (status, heartbeat_at);

CREATE TABLE risk_result (
    run_id CHAR(64) NOT NULL REFERENCES run(run_id),
    attempt INTEGER NOT NULL CHECK (attempt > 0),
    position_id TEXT NOT NULL,
    measure TEXT NOT NULL,
    bucket TEXT NOT NULL,
    value NUMERIC(28, 12) NOT NULL,
    PRIMARY KEY (run_id, attempt, position_id, measure, bucket)
);
