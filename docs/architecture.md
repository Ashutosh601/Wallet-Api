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
