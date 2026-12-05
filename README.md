# Wallet Billing and Reconciliation Service

A Java 21 REST service for paise-denominated wallets, double-entry accounting, customer billing, simulated payments, and payment reconciliation. Financial state is stored in PostgreSQL and schema changes are managed by Flyway.

## Capabilities

- Create wallets, deposit funds, transfer between owned wallets, and retrieve balances.
- Persist wallet transactions and double-entry ledger postings in the same database transaction.
- Prevent overspending with pessimistic row locks in stable UUID order; use an optimistic entity version to detect stale writes outside locked service paths.
- Support idempotent wallet operations, invoice creation, payment initiation, refunds, and retries after simulated provider success followed by local persistence failure.
- Verify HMAC-signed payment webhooks, enforce a timestamp window, and safely handle duplicate and out-of-order events.
- Reconcile provider statements against transactions and ledger balances; persist discrepancy reports.
- Authenticate with HS256 JWTs, hash passwords with BCrypt, enforce roles and resource ownership, and rate-limit login attempts.
- Store business events in a transactional outbox and publish with retry/backoff. Redis and Kafka adapters are optional.

## Architecture

```mermaid
flowchart LR
  Client -->|JWT REST| API[Spring Boot service]
  Provider[Signed simulated provider webhook] --> API
  API -->|ACID wallet billing ledger outbox| PG[(PostgreSQL)]
  API -->|rate limiting and report cache optional| Redis[(Redis)]
  PG -->|SKIP LOCKED relay| Kafka[(Kafka optional)]
  Kafka -->|at least once| Consumer[Idempotent receipt consumer]
  PG -->|lease and scheduled sweep| Reconciler[Payment reconciler]
```

The wallet balance is a query-friendly projection. Every financial write posts matching debit and credit ledger entries in the same transaction. Wallet transfer locks are acquired in UUID order. Database constraints and reconciliation provide independent consistency checks.

## Technology

- Java 21, Spring Boot 3.5, Spring MVC, Spring Security, Spring Data JPA
- PostgreSQL 17+, Flyway migrations V1–V5
- JUnit 5, Mockito, PostgreSQL integration tests, Testcontainers for optional infrastructure tests
- Springdoc OpenAPI, Actuator, Micrometer/Prometheus
- Optional Redis for shared login throttling and immutable reconciliation report caching
- Optional Kafka publisher and idempotent event receipt consumer

## Quick start with Docker Compose

Install Docker Engine and Docker Compose, then create and edit a local environment file. Replace all placeholders with unique local values before starting services.

```powershell
Copy-Item .env.example .env
# Edit .env: set local database/admin passwords and two independent signing secrets.
docker compose up --build
```

Compose starts the API, PostgreSQL, Redis and a single-node Kafka broker. Flyway creates the schema on startup. The API is available at `http://localhost:8080`. Stop the services with `docker compose down`; named volumes preserve local data. `docker compose down -v` removes this Compose project's database and Redis volumes.

## Run the application without Compose

Requirements: Java 21 and PostgreSQL 17 or later. The Maven Wrapper supplies Maven. Create a dedicated application database, then set the local environment values and start the service:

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

For administrator access, set both `WALLET_SECURITY_ADMIN_EMAIL` and `WALLET_SECURITY_ADMIN_PASSWORD` before startup. The configured account is created or promoted to `ADMIN`; its password is BCrypt-hashed. Do not commit environment files or real credentials.

Flyway applies additive migrations. Hibernate validates the schema and does not create or update tables. The Hikari connection pool defaults to 20 (`WALLET_DB_POOL_SIZE`); the simulated provider uses a separate transaction and therefore another pooled connection during payment initiation.

## Configuration

| Variable | Purpose | Default |
| --- | --- | --- |
| `WALLET_DATABASE_URL` | JDBC URL | `jdbc:postgresql://localhost:5432/wallet` |
| `WALLET_DATABASE_USERNAME` / `WALLET_DATABASE_PASSWORD` | Database credentials | `postgres` / empty |
| `WALLET_JWT_SECRET` | HS256 signing key; at least 32 bytes | Required at startup |
| `WALLET_WEBHOOK_SECRET` | HMAC-SHA256 webhook key; at least 32 bytes | Required at startup |
| `WALLET_ACCESS_TOKEN_SECONDS` | JWT lifetime | `3600` |
| `WALLET_SECURITY_ADMIN_EMAIL` / `WALLET_SECURITY_ADMIN_PASSWORD` | Bootstrap an administrator | Disabled when unset |
| `WALLET_RATE_LIMIT_REDIS_ENABLED` | Use shared Redis login throttling | `false` |
| `WALLET_CACHE_REDIS_ENABLED` | Cache immutable reconciliation reports | `false` |
| `WALLET_REDIS_URL` | Redis connection URL | `redis://localhost:6379` |
| `WALLET_KAFKA_ENABLED` | Publish and consume outbox events through Kafka | `false` |
| `WALLET_KAFKA_BOOTSTRAP_SERVERS` | Kafka broker list | `localhost:9092` |
| `WALLET_KAFKA_TOPIC` | Outbox topic | `wallet-events` |
| `WALLET_DB_POOL_SIZE` | Maximum JDBC pool size | `20` |

The checked-in `.env.example` contains placeholders only. Use a secret manager and managed services for production deployments.

## API overview

All money fields are integer paise. Register or log in to obtain a bearer token. Registration creates an initial wallet with a zero balance and a customer billing profile. Passwords must be 12–72 UTF-8 bytes.

```powershell
$registered = Invoke-RestMethod -Method Post http://localhost:8080/api/auth/register `
  -ContentType 'application/json' `
  -Body (@{ displayName='Example Customer'; email='customer@example.test'; password='correct-horse-battery-staple' } | ConvertTo-Json)
$headers = @{ Authorization = "Bearer $($registered.accessToken)" }
$wallet = Invoke-RestMethod -Method Post http://localhost:8080/api/wallets -Headers $headers
Invoke-RestMethod -Method Post "http://localhost:8080/api/wallets/$($wallet.id)/deposits" `
  -Headers ($headers + @{ 'Idempotency-Key'='deposit-001' }) -ContentType 'application/json' `
  -Body '{"amountPaise":1250,"providerReference":"deposit-001"}'
Invoke-RestMethod -Method Get "http://localhost:8080/api/wallets/$($wallet.id)" -Headers $headers
```

Transfers use `POST /api/wallets/transfers` with `fromWalletId`, `toWalletId`, and positive `amountPaise`. A customer must own both wallets. Include an `Idempotency-Key` for safe retries. Transaction history is available at `/api/wallets/{id}/transactions?page=0&size=20`.

### Billing and payments

Customers can create invoices for their own billing profile. Start a simulated payment using `SUCCESS`, `FAILURE`, or `TIMEOUT`; refund requests use an idempotency key.

```powershell
$invoice = Invoke-RestMethod -Method Post "http://localhost:8080/api/customers/$($registered.customerId)/invoices" `
  -Headers ($headers + @{ 'Idempotency-Key'='invoice-001' }) -ContentType 'application/json' `
  -Body (@{ amountPaise=5000; description='Example service'; dueDate='2030-12-31' } | ConvertTo-Json)
$payment = Invoke-RestMethod -Method Post "http://localhost:8080/api/invoices/$($invoice.id)/payments" `
  -Headers ($headers + @{ 'Idempotency-Key'='payment-001' }) -ContentType 'application/json' `
  -Body '{"outcome":"SUCCESS"}'
$refund = Invoke-RestMethod -Method Post "http://localhost:8080/api/payments/$($payment.id)/refunds" `
  -Headers ($headers + @{ 'Idempotency-Key'='refund-001' }) -ContentType 'application/json' `
  -Body '{"amountPaise":1000,"outcome":"SUCCESS"}'
```

The mock provider never contacts a real gateway or moves real money. It stores simulated provider acceptance in an independent PostgreSQL transaction. If local persistence rolls back, retrying with the same idempotency key reuses the provider reference; an integration test verifies the operation settles once.

### Webhooks and reconciliation

The public mock webhook endpoint requires `X-Wallet-Timestamp` and `X-Wallet-Signature`. The signature is lowercase hex HMAC-SHA256 over newline-separated UTF-8 fields: event ID, payment reference, refund ID (empty if absent), event type, occurred-at ISO instant, and Unix timestamp. Timestamps outside the five-minute window are rejected. Durable event IDs and payload hashes prevent duplicate settlement and event-ID reuse with a different payload.

Administrators can submit statements to `POST /api/reconciliations`, retrieve reports at `/api/reconciliations/{id}`, and page through discrepancies at `/api/reconciliations/{id}/discrepancies?page=0&size=20`. Reconciliation matches provider references, transaction type and amount, reports missing entries, and checks wallet projections against ledger balances.

### Authorization and observability

Wallet, invoice and payment endpoints require JWT authentication and ownership checks. `POST /api/customers` and reconciliation endpoints require `ADMIN`. Unauthenticated requests return 401, authorization/ownership failures return 403, and domain conflicts return 409.

Swagger UI is available at `/swagger-ui/index.html`; the OpenAPI document is `/v3/api-docs`. Import [`postman/Wallet-API.postman_collection.json`](postman/Wallet-API.postman_collection.json) for example requests. `/actuator/health` is public; metrics, Prometheus output, and detailed health require `ADMIN`. Logs use JSON format and include the validated `X-Correlation-ID` value.

## Transactions and event delivery

- Wallet projection updates, transaction rows, ledger entries and idempotency responses commit or roll back together.
- Transfers lock accounts in ascending UUID order. `wallet_accounts.version` provides optimistic stale-write detection on entity updates.
- Ledger postings contain balanced debit/credit entries; checked arithmetic and PostgreSQL constraints prevent invalid amounts, negative balances and overflow.
- The provider simulator persists acceptance separately to exercise the external-side-effect/local-rollback case. The same idempotency key makes retry recovery deterministic.
- Business transactions append to `outbox_events`. The relay claims with `FOR UPDATE SKIP LOCKED`, publishes after commit, and retries with capped exponential backoff. A process-local circuit breaker pauses repeated transport failures.
- Outbox delivery is at least once. The Kafka receipt consumer deduplicates by event UUID and payload hash. `CompletableFuture` producer acknowledgements have a bounded timeout.
- Scheduled payment reconciliation uses a PostgreSQL lease. Redis can share login rate limits across instances and cache immutable reconciliation reports; wallet balances are always read from PostgreSQL.

## Build and tests

Use Java 21 and a dedicated disposable PostgreSQL test database. Test setup truncates tables; never point the test configuration at application or production data.

```powershell
$env:WALLET_TEST_DATABASE_URL = 'jdbc:postgresql://localhost:5432/wallet_test'
$env:WALLET_TEST_DATABASE_USERNAME = 'wallet_test'
$env:WALLET_TEST_DATABASE_PASSWORD = '<test-password>'
.\mvnw.cmd verify
```

When Docker is available, Testcontainers supplies PostgreSQL, Redis and Kafka test dependencies. Without Docker, set the test database variables to run the PostgreSQL suite locally. GitHub Actions runs Java 21 verification against PostgreSQL and builds the Docker image.

The final clean verification on 2026-12-05 reported **43 test executions: 40 passed, 0 failed, 0 errored, 3 skipped**. The skipped cases were Redis (2) and Kafka (1) Testcontainers tests because Docker was unavailable. The PostgreSQL migrations and database integration scenarios ran against a fresh isolated PostgreSQL 17.9 cluster. The report is generated at `target/site/jacoco/index.html`.

The standard-library load script is [`scripts/load-test.py`](scripts/load-test.py). One local run against the packaged service used 40 concurrent transfers with 32 workers: 40 succeeded, throughput was 20.45 requests/second, p50 1,352.13 ms, p95 1,570.12 ms, and the total remained 40 paise. This single-machine sample is not a capacity benchmark; see [`docs/load-test-sample.json`](docs/load-test-sample.json). [`scripts/repeat-concurrency.ps1`](scripts/repeat-concurrency.ps1) runs the deterministic locking tests repeatedly.

## Operations and limitations

- Docker Compose provides a single-node local stack. It was not run in the development environment used for the recorded tests.
- Redis cache/rate limiting and Kafka transport have Testcontainers tests but those tests were skipped locally because Docker was unavailable. Broker/cache production failure modes need infrastructure-specific validation.
- The simulated payment provider shares the PostgreSQL server and is not a real gateway. The independent provider transaction needs a second pooled connection; the pool defaults to 20 and should be sized for payment concurrency.
- Reconciliation leases expire after 90 seconds without renewal or a fencing token. A job exceeding the lease duration could overlap a later instance.
- Outbox retries are durable, but the circuit breaker is process-local and there is no dead-letter administration interface. Consumers must remain idempotent.
- JWT revocation/rotation, MFA, multi-currency, PCI data, tax compliance and operational key management are outside the implementation.
- No automated CVE database scan has been run. Maven and GitHub Actions dependency updates are configured through Dependabot.

## Authorship, license and acknowledgments

Maintained by **Ashutosh Verma** (`@Ashutosh601`). Git commit authorship is preserved.

No `LICENSE` file is included, so this repository does not grant reuse rights by default. Add an explicit license before redistributing or incorporating the code elsewhere.

Acknowledgments: the project builds on Spring Boot, PostgreSQL, Flyway, Spring Security, Spring Kafka, Spring Data Redis, Springdoc, Micrometer and Testcontainers. Their names and trademarks belong to their respective owners; dependency versions are listed in `pom.xml`.
