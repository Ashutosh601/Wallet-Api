# Architecture

```mermaid
flowchart LR
  Client -->|JWT REST| API[Spring Boot API]
  Provider[Signed simulated provider webhook] --> API
  API -->|ACID wallet/billing/outbox| PG[(PostgreSQL)]
  API -->|immutable report cache + distributed login throttle| Redis[(Redis, optional)]
  PG -->|SKIP LOCKED outbox relay| Kafka[(Kafka, optional)]
  Kafka -->|at-least-once| Consumer[Idempotent receipt consumer]
  PG -->|lease + scheduled sweep| Scheduler[Payment reconciler]
  Scheduler --> PG
```

Financial write paths use PostgreSQL transactions, row locks in stable order, a checked integer-paise ledger, and DB constraints. JWTs authenticate customers/admins. Webhooks are verified before they enter the payment state machine. The outbox stores event intent in the financial transaction and publishes asynchronously. Caching is restricted to immutable reconciliation reports; wallet balances always come from PostgreSQL.

Unknown payment or refund outcomes create durable reconciliation tasks. The scheduler checks provider status outside a financial transaction, then opens a short transaction to lock and verify its lease fencing token before applying a known result. Unknown results use bounded exponential backoff; exhausted tasks move to `MANUAL_REVIEW` and leave the financial state pending. Lease rows are retained after release so fencing tokens remain monotonic across worker handoffs. See [payment reconciliation](payment-reconciliation.md) for retry and recovery behavior.
