ALTER TABLE wallet_transactions ADD COLUMN provider_reference VARCHAR(255);
CREATE UNIQUE INDEX wallet_transactions_provider_reference_uq
    ON wallet_transactions (provider_reference) WHERE provider_reference IS NOT NULL;

CREATE TABLE ledger_accounts (
    id UUID PRIMARY KEY,
    wallet_id UUID UNIQUE REFERENCES wallet_accounts(id) ON DELETE RESTRICT,
    account_type VARCHAR(24) NOT NULL CHECK (account_type IN ('WALLET', 'EXTERNAL_CLEARING')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK ((account_type = 'WALLET' AND wallet_id IS NOT NULL) OR
           (account_type = 'EXTERNAL_CLEARING' AND wallet_id IS NULL))
);
INSERT INTO ledger_accounts(id, wallet_id, account_type)
SELECT id, id, 'WALLET' FROM wallet_accounts;
INSERT INTO ledger_accounts(id, wallet_id, account_type)
VALUES ('00000000-0000-0000-0000-000000000001', NULL, 'EXTERNAL_CLEARING');

CREATE TABLE ledger_transactions (
    id UUID PRIMARY KEY REFERENCES wallet_transactions(id) ON DELETE RESTRICT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT INTO ledger_transactions(id, created_at)
SELECT id, created_at FROM wallet_transactions;

CREATE TABLE ledger_entries (
    id BIGSERIAL PRIMARY KEY,
    ledger_transaction_id UUID NOT NULL REFERENCES ledger_transactions(id) ON DELETE RESTRICT,
    ledger_account_id UUID NOT NULL REFERENCES ledger_accounts(id) ON DELETE RESTRICT,
    entry_type VARCHAR(6) NOT NULL CHECK(entry_type IN ('DEBIT', 'CREDIT')),
    amount_paise BIGINT NOT NULL CHECK(amount_paise > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE UNIQUE INDEX ledger_entries_one_debit_uq ON ledger_entries(ledger_transaction_id) WHERE entry_type='DEBIT';
CREATE UNIQUE INDEX ledger_entries_one_credit_uq ON ledger_entries(ledger_transaction_id) WHERE entry_type='CREDIT';
CREATE INDEX ledger_entries_account_idx ON ledger_entries(ledger_account_id, created_at);

INSERT INTO ledger_entries(ledger_transaction_id, ledger_account_id, entry_type, amount_paise, created_at)
SELECT t.id, CASE WHEN t.transaction_type='DEPOSIT' THEN '00000000-0000-0000-0000-000000000001'::uuid
                  ELSE t.source_wallet_id END,
       'DEBIT', t.amount_paise, t.created_at FROM wallet_transactions t;
INSERT INTO ledger_entries(ledger_transaction_id, ledger_account_id, entry_type, amount_paise, created_at)
SELECT t.id, t.destination_wallet_id, 'CREDIT', t.amount_paise, t.created_at FROM wallet_transactions t;

CREATE FUNCTION assert_ledger_transaction_balanced() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE target_id UUID; entry_count INTEGER; debit_count INTEGER; credit_count INTEGER; account_count INTEGER;
        debit_total NUMERIC; credit_total NUMERIC;
BEGIN
    IF TG_TABLE_NAME = 'ledger_transactions' THEN
        IF TG_OP = 'DELETE' THEN target_id := OLD.id; ELSE target_id := NEW.id; END IF;
    ELSE
        IF TG_OP = 'DELETE' THEN target_id := OLD.ledger_transaction_id;
        ELSE target_id := NEW.ledger_transaction_id; END IF;
    END IF;
    SELECT count(*), count(*) FILTER (WHERE entry_type='DEBIT'),
           count(*) FILTER (WHERE entry_type='CREDIT'),
           COALESCE(sum(amount_paise) FILTER (WHERE entry_type='DEBIT'),0),
           COALESCE(sum(amount_paise) FILTER (WHERE entry_type='CREDIT'),0), count(DISTINCT ledger_account_id)
      INTO entry_count, debit_count, credit_count, debit_total, credit_total, account_count
      FROM ledger_entries WHERE ledger_transaction_id=target_id;
    IF TG_OP = 'DELETE' AND TG_TABLE_NAME = 'ledger_transactions' THEN RETURN OLD; END IF;
    IF entry_count <> 2 OR debit_count <> 1 OR credit_count <> 1 OR debit_total <> credit_total OR account_count <> 2 THEN
        RAISE EXCEPTION 'ledger transaction % must have exactly one balanced debit and credit', target_id
          USING ERRCODE='23514';
    END IF;
    IF TG_OP = 'DELETE' THEN RETURN OLD; ELSE RETURN NEW; END IF;
END $$;
CREATE CONSTRAINT TRIGGER ledger_transaction_balanced_tx
AFTER INSERT OR UPDATE ON ledger_transactions DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION assert_ledger_transaction_balanced();
CREATE CONSTRAINT TRIGGER ledger_transaction_balanced_entry
AFTER INSERT OR UPDATE OR DELETE ON ledger_entries DEFERRABLE INITIALLY DEFERRED
FOR EACH ROW EXECUTE FUNCTION assert_ledger_transaction_balanced();

CREATE TABLE idempotency_records (
    idempotency_key VARCHAR(255) PRIMARY KEY,
    operation VARCHAR(64) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    response_status INTEGER,
    response_body TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL,
    CHECK ((response_status IS NULL) = (response_body IS NULL)),
    CHECK (response_status IS NULL OR response_status BETWEEN 200 AND 299)
);
CREATE INDEX idempotency_records_expiry_idx ON idempotency_records(expires_at);

CREATE TABLE reconciliation_batches (
    id UUID PRIMARY KEY,
    provider VARCHAR(100) NOT NULL,
    statement_date DATE NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    total_items INTEGER NOT NULL DEFAULT 0 CHECK(total_items >= 0),
    matched_items INTEGER NOT NULL DEFAULT 0 CHECK(matched_items >= 0),
    discrepancy_count INTEGER NOT NULL DEFAULT 0 CHECK(discrepancy_count >= 0),
    statement_total_paise BIGINT NOT NULL DEFAULT 0 CHECK(statement_total_paise >= 0),
    matched_total_paise BIGINT NOT NULL DEFAULT 0 CHECK(matched_total_paise >= 0),
    status VARCHAR(24) NOT NULL CHECK(status IN ('MATCHED', 'DISCREPANCIES'))
);
CREATE TABLE reconciliation_items (
    id BIGSERIAL PRIMARY KEY,
    batch_id UUID NOT NULL REFERENCES reconciliation_batches(id) ON DELETE CASCADE,
    provider_reference VARCHAR(255) NOT NULL,
    transaction_type VARCHAR(16) NOT NULL CHECK(transaction_type IN ('DEPOSIT','TRANSFER')),
    amount_paise BIGINT NOT NULL CHECK(amount_paise > 0),
    status VARCHAR(32) NOT NULL CHECK(status IN ('MATCHED','MISSING_INTERNAL','AMOUNT_MISMATCH','TYPE_MISMATCH','DUPLICATE_EXTERNAL')),
    internal_transaction_id UUID REFERENCES wallet_transactions(id)
);
CREATE TABLE reconciliation_discrepancies (
    id BIGSERIAL PRIMARY KEY,
    batch_id UUID NOT NULL REFERENCES reconciliation_batches(id) ON DELETE CASCADE,
    discrepancy_type VARCHAR(40) NOT NULL,
    provider_reference VARCHAR(255),
    transaction_id UUID REFERENCES wallet_transactions(id),
    details VARCHAR(1000) NOT NULL
);
CREATE INDEX reconciliation_discrepancies_batch_idx ON reconciliation_discrepancies(batch_id, id);
