CREATE TABLE runs (
    run_id UUID PRIMARY KEY,
    company_input_json TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    state VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE steps (
    step_id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES runs(run_id) ON DELETE CASCADE,
    step_key VARCHAR(256) NOT NULL UNIQUE,
    step_type VARCHAR(64) NOT NULL,
    input_hash VARCHAR(128) NOT NULL,
    output_json TEXT NOT NULL,
    status VARCHAR(32) NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_steps_run_type_hash UNIQUE (run_id, step_type, input_hash)
);

CREATE TABLE pages (
    page_id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES runs(run_id) ON DELETE CASCADE,
    url_hash VARCHAR(128) NOT NULL,
    url TEXT NOT NULL,
    title TEXT NOT NULL,
    page_text TEXT NOT NULL,
    retrieved_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT uq_pages_run_url_hash UNIQUE (run_id, url_hash)
);

CREATE TABLE claims (
    claim_id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES runs(run_id) ON DELETE CASCADE,
    section_key VARCHAR(64) NOT NULL,
    claim_json TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE TABLE trace_events (
    event_id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES runs(run_id) ON DELETE CASCADE,
    event_type VARCHAR(64) NOT NULL,
    tool VARCHAR(128) NOT NULL,
    input_json TEXT NOT NULL,
    output_json TEXT NOT NULL,
    input_tokens BIGINT NOT NULL,
    output_tokens BIGINT NOT NULL,
    latency_ms BIGINT NOT NULL,
    status VARCHAR(32) NOT NULL,
    error TEXT,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_steps_run_id ON steps(run_id);
CREATE INDEX idx_pages_run_id ON pages(run_id);
CREATE INDEX idx_claims_run_id ON claims(run_id);
CREATE INDEX idx_trace_events_run_id ON trace_events(run_id);
