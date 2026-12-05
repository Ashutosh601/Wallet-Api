ALTER TABLE wallet_accounts ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

ALTER TABLE outbox_events ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP;
CREATE INDEX outbox_due_idx ON outbox_events(next_attempt_at,created_at,event_id)
    WHERE published_at IS NULL;

CREATE TABLE event_consumer_receipts (
    consumer_name VARCHAR(100) NOT NULL,
    event_id UUID NOT NULL REFERENCES outbox_events(event_id) ON DELETE RESTRICT,
    payload_hash CHAR(64) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (consumer_name,event_id)
);
