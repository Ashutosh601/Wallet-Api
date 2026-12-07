ALTER TABLE payment_reconciliation_leases
    ADD COLUMN fencing_token BIGINT NOT NULL DEFAULT 0 CHECK (fencing_token >= 0);

CREATE TABLE payment_reconciliation_tasks (
    task_id UUID PRIMARY KEY,
    operation_type VARCHAR(16) NOT NULL CHECK (operation_type IN ('PAYMENT', 'REFUND')),
    operation_id UUID NOT NULL,
    provider_reference VARCHAR(255) NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'RESOLVED', 'MANUAL_REVIEW')),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    max_attempts INTEGER NOT NULL DEFAULT 8 CHECK (max_attempts > 0),
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_attempt_at TIMESTAMPTZ,
    last_error VARCHAR(1000),
    last_fencing_token BIGINT NOT NULL DEFAULT 0 CHECK (last_fencing_token >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    resolved_at TIMESTAMPTZ,
    UNIQUE (operation_type, operation_id),
    CHECK (attempt_count <= max_attempts),
    CHECK ((status = 'RESOLVED') = (resolved_at IS NOT NULL))
);

CREATE INDEX payment_reconciliation_due_idx
    ON payment_reconciliation_tasks(next_attempt_at, created_at, task_id)
    WHERE status = 'PENDING';

CREATE INDEX payment_reconciliation_manual_review_idx
    ON payment_reconciliation_tasks(updated_at, task_id)
    WHERE status = 'MANUAL_REVIEW';
