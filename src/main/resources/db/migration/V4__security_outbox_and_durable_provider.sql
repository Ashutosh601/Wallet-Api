CREATE TABLE app_users (
    id UUID PRIMARY KEY,
    email VARCHAR(254) NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    role VARCHAR(16) NOT NULL CHECK(role IN ('ADMIN','CUSTOMER')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE billing_customers ADD COLUMN owner_user_id UUID UNIQUE REFERENCES app_users(id) ON DELETE RESTRICT;
CREATE INDEX billing_customers_owner_idx ON billing_customers(owner_user_id);

CREATE TABLE wallet_owners (
    wallet_id UUID PRIMARY KEY REFERENCES wallet_accounts(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES app_users(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(wallet_id,user_id)
);
CREATE INDEX wallet_owners_user_idx ON wallet_owners(user_id,wallet_id);

CREATE TABLE mock_provider_operations (
    provider_reference VARCHAR(255) PRIMARY KEY,
    operation_type VARCHAR(16) NOT NULL CHECK(operation_type IN ('PAYMENT','REFUND')),
    outcome VARCHAR(16) NOT NULL CHECK(outcome IN ('SUCCESS','FAILURE','TIMEOUT')),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE outbox_events (
    event_id UUID PRIMARY KEY,
    aggregate_id UUID NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    payload TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMPTZ,
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK(attempt_count >= 0),
    lock_owner UUID,
    locked_until TIMESTAMPTZ,
    last_error VARCHAR(1000),
    CHECK ((lock_owner IS NULL) = (locked_until IS NULL))
);
CREATE INDEX outbox_pending_idx ON outbox_events(created_at,event_id) WHERE published_at IS NULL;

CREATE TABLE payment_reconciliation_leases (
    lease_name VARCHAR(100) PRIMARY KEY,
    owner_id UUID NOT NULL,
    lease_until TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE local_event_deliveries (
    event_id UUID PRIMARY KEY REFERENCES outbox_events(event_id) ON DELETE RESTRICT,
    event_type VARCHAR(100) NOT NULL,
    payload TEXT NOT NULL,
    delivered_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
