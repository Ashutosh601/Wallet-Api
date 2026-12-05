ALTER TABLE wallet_transactions DROP CONSTRAINT wallet_transactions_type_valid;
ALTER TABLE wallet_transactions ADD CONSTRAINT wallet_transactions_type_valid
    CHECK (transaction_type IN ('DEPOSIT', 'TRANSFER', 'REFUND'));
ALTER TABLE wallet_transactions DROP CONSTRAINT wallet_transactions_shape_valid;
ALTER TABLE wallet_transactions ADD CONSTRAINT wallet_transactions_shape_valid CHECK (
    (transaction_type = 'DEPOSIT' AND source_wallet_id IS NULL)
    OR (transaction_type = 'TRANSFER' AND source_wallet_id IS NOT NULL
        AND source_wallet_id <> destination_wallet_id)
    OR (transaction_type = 'REFUND' AND source_wallet_id IS NOT NULL
        AND source_wallet_id = destination_wallet_id)
);

CREATE TABLE billing_customers (
    id UUID PRIMARY KEY,
    display_name VARCHAR(160) NOT NULL,
    email VARCHAR(254) NOT NULL UNIQUE,
    wallet_account_id UUID NOT NULL REFERENCES wallet_accounts(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE invoices (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL REFERENCES billing_customers(id) ON DELETE RESTRICT,
    amount_paise BIGINT NOT NULL CHECK (amount_paise > 0),
    description VARCHAR(500) NOT NULL,
    due_date DATE NOT NULL,
    status VARCHAR(24) NOT NULL CHECK (status IN ('ISSUED','PAID','PARTIALLY_REFUNDED','REFUNDED','CANCELLED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    paid_at TIMESTAMPTZ
);
CREATE INDEX invoices_customer_idx ON invoices(customer_id, created_at DESC, id DESC);

CREATE TABLE payment_attempts (
    id UUID PRIMARY KEY,
    invoice_id UUID NOT NULL REFERENCES invoices(id) ON DELETE RESTRICT,
    provider_reference VARCHAR(255) NOT NULL UNIQUE,
    amount_paise BIGINT NOT NULL CHECK (amount_paise > 0),
    status VARCHAR(24) NOT NULL CHECK (status IN ('PENDING','SUCCEEDED','FAILED','TIMED_OUT','SUPERSEDED')),
    requested_mock_outcome VARCHAR(16) NOT NULL CHECK (requested_mock_outcome IN ('SUCCESS','FAILURE','TIMEOUT')),
    last_event_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX payment_attempts_invoice_idx ON payment_attempts(invoice_id, created_at DESC);
CREATE INDEX payment_attempts_pending_idx ON payment_attempts(created_at) WHERE status='PENDING';

CREATE TABLE payment_refunds (
    id UUID PRIMARY KEY,
    payment_attempt_id UUID NOT NULL REFERENCES payment_attempts(id) ON DELETE RESTRICT,
    provider_reference VARCHAR(255) NOT NULL UNIQUE,
    amount_paise BIGINT NOT NULL CHECK(amount_paise > 0),
    status VARCHAR(16) NOT NULL CHECK(status IN ('PENDING','REFUNDED','FAILED')),
    last_event_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX payment_refunds_payment_idx ON payment_refunds(payment_attempt_id, created_at);

CREATE TABLE payment_webhook_events (
    event_id VARCHAR(255) PRIMARY KEY,
    payment_attempt_id UUID NOT NULL REFERENCES payment_attempts(id) ON DELETE RESTRICT,
    refund_id UUID REFERENCES payment_refunds(id) ON DELETE RESTRICT,
    event_type VARCHAR(32) NOT NULL CHECK(event_type IN ('PAYMENT_SUCCEEDED','PAYMENT_FAILED','REFUND_SUCCEEDED','REFUND_FAILED')),
    occurred_at TIMESTAMPTZ NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    processing_status VARCHAR(24) NOT NULL CHECK(processing_status IN ('PROCESSED','IGNORED_STALE','IGNORED_TERMINAL')),
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX payment_webhook_events_attempt_idx ON payment_webhook_events(payment_attempt_id, occurred_at);
