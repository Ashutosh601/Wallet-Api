# Data model

```mermaid
erDiagram
  APP_USERS ||--o{ WALLET_OWNERS : owns
  WALLET_ACCOUNTS ||--o{ WALLET_OWNERS : assigned
  APP_USERS ||--o| BILLING_CUSTOMERS : identity
  WALLET_ACCOUNTS ||--o{ BILLING_CUSTOMERS : billed_to
  BILLING_CUSTOMERS ||--o{ INVOICES : receives
  INVOICES ||--o{ PAYMENT_ATTEMPTS : paid_by
  PAYMENT_ATTEMPTS ||--o{ PAYMENT_REFUNDS : refunded
  WALLET_ACCOUNTS ||--o{ WALLET_TRANSACTIONS : balance_projection
  WALLET_TRANSACTIONS ||--|| LEDGER_TRANSACTIONS : posted_as
  LEDGER_TRANSACTIONS ||--|{ LEDGER_ENTRIES : balances
  RECONCILIATION_BATCHES ||--|{ RECONCILIATION_ITEMS : contains
  RECONCILIATION_BATCHES ||--o{ RECONCILIATION_DISCREPANCIES : reports
  PAYMENT_RECONCILIATION_TASKS }o--|| PAYMENT_ATTEMPTS : checks
  PAYMENT_RECONCILIATION_TASKS }o--|| PAYMENT_REFUNDS : checks
  OUTBOX_EVENTS ||--o{ EVENT_CONSUMER_RECEIPTS : deduplicated_by
  MOCK_PROVIDER_OPERATIONS }o--|| PAYMENT_ATTEMPTS : simulates
```

V1–V6 are additive Flyway migrations. Reconciliation tasks use a unique `(operation_type, operation_id)` identity because they cover either a payment attempt or a refund. Tasks persist attempt counts, next-attempt time, the last diagnostic, the observed lease fencing token, and terminal `RESOLVED` or `MANUAL_REVIEW` state. Wallet account `version` enables optimistic entity updates; transfer/deposit service paths still use pessimistic row locks. Double-entry rows and deferred checks are the accounting source of truth; wallet balances are a query-efficient projection checked by reconciliation.
