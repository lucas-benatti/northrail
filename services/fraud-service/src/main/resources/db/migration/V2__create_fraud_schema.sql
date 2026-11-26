CREATE TABLE processed_events (
    event_id UUID PRIMARY KEY,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE transfer_evaluations (
    id UUID PRIMARY KEY,
    transfer_id UUID NOT NULL UNIQUE,
    source_account_id UUID NOT NULL,
    amount NUMERIC(19, 4) NOT NULL,
    decision VARCHAR(20) NOT NULL,
    reason VARCHAR(255),
    evaluated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_evaluations_account_window ON transfer_evaluations(source_account_id, evaluated_at);