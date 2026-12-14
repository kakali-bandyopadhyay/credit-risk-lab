CREATE TABLE proposal (
    proposal_id UUID PRIMARY KEY,
    breach_id TEXT NOT NULL UNIQUE,
    as_of DATE NOT NULL,
    book TEXT NOT NULL,
    measure TEXT NOT NULL,
    name TEXT NOT NULL,
    limits_version TEXT NOT NULL,
    action JSONB NOT NULL,
    rationale TEXT NOT NULL,
    agent_run_id TEXT NOT NULL,
    model TEXT NOT NULL,
    prompt_version TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'PENDING_APPROVAL' CHECK (status IN ('PENDING_APPROVAL','APPROVED','REJECTED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    decided_by TEXT,
    decided_at TIMESTAMPTZ,
    CHECK ((status = 'PENDING_APPROVAL' AND decided_by IS NULL AND decided_at IS NULL)
        OR (status IN ('APPROVED','REJECTED') AND decided_by IS NOT NULL AND decided_at IS NOT NULL))
);
CREATE INDEX proposal_asof_book_status_idx ON proposal (as_of, book, status);

CREATE TABLE agent_audit (
    audit_id BIGSERIAL PRIMARY KEY,
    agent_run_id TEXT NOT NULL,
    breach_id TEXT,
    step INTEGER NOT NULL CHECK (step >= 0),
    tool TEXT NOT NULL,
    args_sha256 CHAR(64) NOT NULL CHECK (args_sha256 ~ '^[0-9a-f]{64}$'),
    response_sha256 CHAR(64) NOT NULL CHECK (response_sha256 ~ '^[0-9a-f]{64}$'),
    model TEXT NOT NULL,
    prompt_version TEXT NOT NULL,
    input_tokens INTEGER NOT NULL CHECK (input_tokens >= 0),
    output_tokens INTEGER NOT NULL CHECK (output_tokens >= 0),
    latency_ms BIGINT NOT NULL CHECK (latency_ms >= 0),
    ts TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE FUNCTION reject_agent_audit_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'agent_audit is append-only'; END $$;
CREATE TRIGGER agent_audit_append_only BEFORE UPDATE OR DELETE ON agent_audit
    FOR EACH ROW EXECUTE FUNCTION reject_agent_audit_mutation();
