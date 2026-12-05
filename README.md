# Wallet REST API

Spring Boot 3.5, Java 21, PostgreSQL, Spring Data JPA and Flyway. Money is stored as integer paise. The `advanced-wallet` branch builds on the original API with double-entry accounting, reconciliation, invoicing, simulated payments, security, and a transactional outbox.

## Run locally (Windows PowerShell)

Requirements: Java 21 and PostgreSQL 17 or compatible. Maven is supplied by the Windows Maven Wrapper. Create a dedicated application database and set local environment values; do not commit credentials or signing keys.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
$env:WALLET_DATABASE_URL = 'jdbc:postgresql://localhost:5432/wallet'
$env:WALLET_DATABASE_USERNAME = 'wallet_app'
$env:WALLET_DATABASE_PASSWORD = '<local-password>'
$env:WALLET_JWT_SECRET = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
$env:WALLET_WEBHOOK_SECRET = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
.\mvnw.cmd spring-boot:run
```

Flyway applies additive schema migrations; Hibernate validates the schema. The application listens at `http://localhost:8080`. Access tokens are signed HS256 JWTs and expire after one hour by default. Registration creates a customer, owned wallet, and billing customer. New accounts get the `CUSTOMER` role. To bootstrap an administrator, set `WALLET_SECURITY_ADMIN_EMAIL` and `WALLET_SECURITY_ADMIN_PASSWORD` before startup; startup creates or promotes that account and hashes its password with BCrypt. Keep those values in a local secret store.

## Authentication and wallet API

Register or log in to obtain a bearer token. Passwords must be 12–72 UTF-8 bytes.

```powershell
$registered = Invoke-RestMethod -Method Post http://localhost:8080/api/auth/register `
  -ContentType 'application/json' `
  -Body (@{ displayName='Example Customer'; email='customer@example.test'; password='correct-horse-battery-staple' } | ConvertTo-Json)
$headers = @{ Authorization = "Bearer $($registered.accessToken)" }
$wallet = Invoke-RestMethod -Method Post http://localhost:8080/api/wallets -Headers $headers
Invoke-RestMethod -Method Post "http://localhost:8080/api/wallets/$($wallet.id)/deposits" `
  -Headers $headers -ContentType 'application/json' -Body '{"amountPaise":1250,"providerReference":"deposit-001"}'
Invoke-RestMethod -Method Get "http://localhost:8080/api/wallets/$($wallet.id)" -Headers $headers
```

All wallet and billing resources enforce ownership; administrators can access customer resources. `POST /api/customers` and `/api/reconciliations` require `ADMIN`. Transfers use `POST /api/wallets/transfers` with `fromWalletId`, `toWalletId`, and positive `amountPaise`. Add an `Idempotency-Key` header for safe retries. A user can only transfer between wallets they own. Unauthenticated requests return 401, forbidden roles/ownership return 403, and domain conflicts return 409. Transaction history is available at `/api/wallets/{id}/transactions?page=0&size=20`.

## Billing, payments, refunds

Administrators create customer billing records at `POST /api/customers`; customers can issue invoices for their own billing customer:

```powershell
$invoice = Invoke-RestMethod -Method Post "http://localhost:8080/api/customers/$($registered.customerId)/invoices" `
  -Headers $headers -ContentType 'application/json' `
  -Body (@{ amountPaise=5000; description='Monthly service'; dueDate='2026-12-31' } | ConvertTo-Json)
$payment = Invoke-RestMethod -Method Post "http://localhost:8080/api/invoices/$($invoice.id)/payments" `
  -Headers ($headers + @{ 'Idempotency-Key'='payment-001' }) -ContentType 'application/json' -Body '{"outcome":"SUCCESS"}'
$refund = Invoke-RestMethod -Method Post "http://localhost:8080/api/payments/$($payment.id)/refunds" `
  -Headers ($headers + @{ 'Idempotency-Key'='refund-001' }) -ContentType 'application/json' `
  -Body '{"amountPaise":1000,"outcome":"SUCCESS"}'
```

The mock provider only persists simulated `SUCCESS`, `FAILURE`, and `TIMEOUT` outcomes in PostgreSQL; it never calls a real gateway or moves real money. Provider acceptance commits independently from local payment rows to model an external side effect. If local persistence fails, retrying with the same idempotency key reuses the deterministic provider reference and recovers exactly once; an integration test injects and verifies this failure.

## Signed payment webhooks

The mock webhook endpoint is public but verifies `X-Wallet-Timestamp` and `X-Wallet-Signature`. Signature is lowercase hex HMAC-SHA256 over UTF-8 fields joined by newlines in this order: event ID, payment reference, refund ID (empty when absent), event type, occurred-at ISO instant, timestamp in Unix seconds. Timestamp must be within 300 seconds. The event ID and payload hash prevent duplicate settlement and event-ID reuse with different data. Configure the same `WALLET_WEBHOOK_SECRET` at the provider. Do not expose it in logs or source control.

## Reconciliation and event delivery

Reconciliation reports are available via `POST /api/reconciliations`, `GET /api/reconciliations/{id}`, and `GET /api/reconciliations/{id}/discrepancies?page=0&size=20`; all require `ADMIN`:

```powershell
$adminHeaders = @{ Authorization = "Bearer $($admin.accessToken)" }
$report = Invoke-RestMethod -Method Post http://localhost:8080/api/reconciliations `
  -Headers $adminHeaders -ContentType 'application/json' `
  -Body '{"provider":"example-bank","statementDate":"2026-12-05","entries":[]}'
Invoke-RestMethod -Method Get "http://localhost:8080/api/reconciliations/$($report.id)" -Headers $adminHeaders
```

The scheduled pending-payment sweep uses a PostgreSQL lease so only one instance normally runs at a time. The lease expires after 90 seconds, so deployments must keep a reconciliation batch shorter than that or extend the lease policy.

Billing, authentication and payment-webhook transactions append events to `outbox_events` in the same transaction. The relay claims work with `FOR UPDATE SKIP LOCKED`, publishes outside the claim transaction, retries with capped exponential backoff, and opens a process-local circuit after repeated transport failures. Delivery is at least once: the Kafka audit consumer stores `(consumer,event UUID,payload hash)` receipts in PostgreSQL, rejecting event-ID reuse with a different payload. The default local publisher records deliveries durably in PostgreSQL. Set `WALLET_KAFKA_ENABLED=true`, `WALLET_KAFKA_BOOTSTRAP_SERVERS`, and optionally `WALLET_KAFKA_TOPIC` to publish the same event payload to Kafka. The producer uses a bounded `CompletableFuture` acknowledgement; the HTTP request does not wait for event delivery.

Login throttling defaults to an in-process fixed window (10 requests per remote address per 60 seconds), which is suitable only for a single instance. For shared throttling set `WALLET_RATE_LIMIT_REDIS_ENABLED=true` and `WALLET_REDIS_URL`; this uses Redis atomic increment and expiry. Reconciliation reports are immutable snapshots and can be cached for five minutes with `WALLET_CACHE_REDIS_ENABLED=true`; mutable wallet balances are never cached. Redis cache reads fail open to PostgreSQL. `/actuator/health` is public; metrics, Prometheus exposition, and detailed health require an `ADMIN` JWT. Financial counters are incremented after transaction commit. Logs use Spring Boot JSON Logstash format and include the validated `X-Correlation-ID` MDC value.

## Docker Compose

Docker Engine and Compose are required. Copy `.env.example` to `.env`, replace every placeholder with local-only values, then run:

```powershell
Copy-Item .env.example .env
# Edit .env with unique local passwords and two independently generated random signing secrets.
docker compose up --build
```

Compose starts PostgreSQL, Redis, single-node Kafka in KRaft mode, and the API. Flyway creates the schema. Use `docker compose down` to stop services; the named volumes retain local data. To remove that data explicitly, `docker compose down -v` deletes only this Compose project's volumes.

Swagger UI is at `http://localhost:8080/swagger-ui/index.html`; OpenAPI JSON is at `/v3/api-docs`. Import [`postman/Wallet-API.postman_collection.json`](postman/Wallet-API.postman_collection.json) into Postman for a guided API flow. Architecture and ER diagrams are in [`docs/architecture.md`](docs/architecture.md) and [`docs/data-model.md`](docs/data-model.md).

## Tests

The PostgreSQL integration suite runs with Testcontainers when Docker is available. Alternatively set `WALLET_TEST_DATABASE_URL`, `WALLET_TEST_DATABASE_USERNAME`, and `WALLET_TEST_DATABASE_PASSWORD` to a dedicated disposable test database, then run:

```powershell
.\mvnw.cmd test
```

Test setup truncates tables in that configured database; never point it at application or production data. Tests cover wallet regressions, concurrent transfers/idempotency, ledger constraints and rollback, discrepancy detection, invoice/payment/refund lifecycle, JWT authentication and ownership, signed webhook replay/tampering, durable provider state, outbox retry, and database lease contention.

Final local verification ran 51 test executions: 48 passed, 0 failed, 0 errored, and 3 Docker-dependent Redis/Kafka Testcontainers cases skipped. The Testcontainers PostgreSQL branch was not used; tests ran on an isolated PostgreSQL 17.9 cluster. Redis/Kafka transport, Compose startup, image build, and remote CI still need a Docker-enabled environment.

`mvnw verify` also creates `target/site/jacoco/index.html`. The final local run reported 81% instruction and 58% branch coverage; raw line coverage was 686/809 (84.8%), and method coverage was 280/346 (80.9%). Set a dedicated test URL before running. [`scripts/repeat-concurrency.ps1`](scripts/repeat-concurrency.ps1) repeats the lock/race integration cases; [`scripts/load-test.py`](scripts/load-test.py) drives concurrent HTTP transfers and reports latency, throughput, and total-balance invariance. Run these only against a local/demo instance and disposable database. GitHub Actions runs the PostgreSQL-backed suite on Java 21 and builds the container image.

One local smoke-load run used 40 concurrent transfers with 32 workers against the final Java 21 app and isolated PostgreSQL 17: 40/40 succeeded, 20.45 requests/second, p50 1,352.13 ms, p95 1,570.12 ms, and wallet total remained 40 paise. This is a single same-machine sample, not a capacity target; raw summary: [`docs/load-test-sample.json`](docs/load-test-sample.json).

## Design trade-offs and limitations

- PostgreSQL transactions and ordered row locks coordinate financial updates across instances; integer arithmetic uses checked overflow behavior and database constraints.
- Wallet account rows also carry a JPA `@Version` field. A deterministic test demonstrates one optimistic concurrent update failing on stale version while pessimistic service deposits both succeed.
- BCrypt protects stored passwords. JWT signing uses an application-wide symmetric secret; rotation/revocation, refresh tokens, MFA, account recovery, and asymmetric key management are out of scope.
- The local rate limiter is per-process; use Redis for multi-instance login throttling. Redis unavailability currently fails login requests when Redis mode is enabled.
- Reconciliation snapshots are safe to cache because they are immutable. The Redis cache is optional and was not exercised without Redis infrastructure.
- The outbox provides durable at-least-once delivery, not exactly-once external effects. Downstream consumers must deduplicate. The local publisher is a development sink, and Kafka durability depends on broker/topic configuration.
- Reconciliation uses a database lease without a fencing token; a task running longer than its lease could overlap a later worker. Lease renewal and batch partitioning are follow-up hardening.
- The outbox circuit breaker is process-local while retry state is durable in PostgreSQL. There is no distributed breaker state or dead-letter UI yet.
- The simulator commits provider-operation state in an independent PostgreSQL transaction, which consumes a second pooled connection while the billing transaction holds its connection. The pool defaults to 20 (`WALLET_DB_POOL_SIZE`); size it for peak concurrent payment attempts.
- Webhook replay protection relies on the signed timestamp window plus durable provider event IDs. Secret rotation/versioned signatures and key IDs are not implemented.
- This remains a portfolio demo, not a regulated payment system: no real gateway, currency conversion, PCI data, tax-compliant invoicing, or operational key management is included.
