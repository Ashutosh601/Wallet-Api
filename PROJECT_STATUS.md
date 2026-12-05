# Project status

## Verified

- The `advanced-wallet` branch contains the original wallet features plus PostgreSQL/Flyway migrations V1–V5, JPA persistence, ordered pessimistic locks, an optimistic entity version, integer-paise accounting, idempotency, rollback, double-entry ledger and reconciliation.
- Billing, invoice lifecycle, durable simulated provider outcomes, payment/refund webhook state and recovery from provider success followed by local rollback are covered by PostgreSQL integration tests.
- JWT/BCrypt, customer/admin authorization, wallet ownership, HMAC webhook validation, event replay/payload checks, local outbox retry, database lease contention and outbox consumer deduplication have automated coverage.
- Swagger/OpenAPI generation, health/metrics access control, correlation ID propagation, structured JSON logs and financial metric recording have PostgreSQL-backed MockMvc coverage.
- Docker Compose, GitHub Actions, Postman, Mermaid architecture/data diagrams, a repeat-concurrency script, a standard-library HTTP load script and interview documentation are present. The HTTP load script was executed once; Docker deployment has not been run locally.

## Infrastructure and verification record

Final local run: `mvnw verify` on Java 21. **51 test executions reported: 48 passed, 0 failed, 0 errored, 3 skipped.** The 3 skips were Redis (2) and Kafka (1) Testcontainers tests because Docker is unavailable. PostgreSQL V1–V5 migrations, REST tests, and regression/integration tests ran against an isolated PostgreSQL 17.9 cluster. Concurrency scenarios were repeated three times in the suite. JaCoCo reported **81% instruction and 58% branch coverage**; raw counts show **686/809 lines (84.8%)** and **280/346 methods (80.9%)** (`target/site/jacoco/index.html`).

The local HTTP load script was also executed once against the final packaged app: 40 concurrent transfers (32 workers), 40 successes, 0 failures, 20.45 requests/second, p50 1,352.13 ms, p95 1,570.12 ms, and total balance preserved at 40 paise. This single same-machine sample is not a production capacity benchmark; see `docs/load-test-sample.json`.

Docker, Redis and Kafka are not available in the local environment. Testcontainers-based Redis/Kafka tests (3 cases) were skipped, and the Testcontainers PostgreSQL boot path was not used because the suite was pointed at isolated local PostgreSQL. Redis-backed cache/rate limiting, Kafka producer/consumer transport, Docker Compose startup, container build and GitHub Actions are not locally verified. Compose and workflow YAML could not be parsed locally because Docker Compose and a YAML parser are absent. No automated CVE database scan was run; dependency versions and application code were reviewed, and Dependabot is configured for follow-up updates.

`main` and `safeai-submission-v1` remain at `01a8ebf8e917f928a1023de71590a086cce6bdb4`; this project work belongs on `advanced-wallet` only.

## Known limitations

- The simulated provider uses the same PostgreSQL server but an independent transaction to model an external side effect. It is not a real gateway.
- The provider simulation uses a second pooled PostgreSQL connection for its independent transaction; the pool defaults to 20 and should be sized for peak payment concurrency.
- Scheduled reconciliation uses an expiring database lease without fencing or renewal; very long work could overlap after lease expiry.
- Outbox retries are durable and exponentially delayed, but the circuit breaker is per process and there is no dead-letter administration UI.
- Redis is optional. Login throttling is per process unless Redis mode is enabled; immutable reconciliation reports may use Redis cache, while wallet balances never do.
- Kafka/Redis failure modes and deployment secrets need operational configuration and are not certified by local tests.
- No refresh-token/revocation service, key rotation, MFA, PCI data, tax treatment, currencies, or regulated payment controls are implemented.
