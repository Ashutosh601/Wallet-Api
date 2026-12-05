CREATE TABLE wallet_accounts (
    id UUID PRIMARY KEY,
    balance_paise BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT wallet_accounts_balance_nonnegative CHECK (balance_paise >= 0)
);

CREATE TABLE wallet_transactions (
    id UUID PRIMARY KEY,
    transaction_type VARCHAR(16) NOT NULL,
    source_wallet_id UUID REFERENCES wallet_accounts (id) ON DELETE RESTRICT,
    destination_wallet_id UUID NOT NULL REFERENCES wallet_accounts (id) ON DELETE RESTRICT,
    amount_paise BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT wallet_transactions_type_valid CHECK (transaction_type IN ('DEPOSIT', 'TRANSFER')),
    CONSTRAINT wallet_transactions_amount_positive CHECK (amount_paise > 0),
    CONSTRAINT wallet_transactions_shape_valid CHECK (
        (transaction_type = 'DEPOSIT' AND source_wallet_id IS NULL)
        OR
        (transaction_type = 'TRANSFER' AND source_wallet_id IS NOT NULL
            AND source_wallet_id <> destination_wallet_id)
    )
);

CREATE INDEX wallet_transactions_source_idx ON wallet_transactions (source_wallet_id, created_at);
CREATE INDEX wallet_transactions_destination_idx ON wallet_transactions (destination_wallet_id, created_at);
