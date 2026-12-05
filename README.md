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

The mock provider only persists simulated `SUCCESS`, `FAILURE`, and `TIMEOUT` outcomes in PostgreSQL; it never calls a real gateway or moves real money. Payment/refund state, wallet projection, ledger entries, and webhook event state commit or roll back together.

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

Billing and authentication transactions append events to `outbox_events` in the same transaction. The relay claims work with `FOR UPDATE SKIP LOCKED`, publishes outside the claim transaction, and retries failures. Delivery is at least once: consumers must deduplicate by event UUID. The default local publisher records deliveries durably in PostgreSQL. Set `WALLET_KAFKA_ENABLED=true`, `WALLET_KAFKA_BOOTSTRAP_SERVERS`, and optionally `WALLET_KAFKA_TOPIC` to publish the same event payload to Kafka. Kafka and Redis are optional; neither is required for the default local mode.

Login throttling defaults to an in-process fixed window (10 requests per remote address per 60 seconds), which is suitable only for a single instance. For shared throttling set `WALLET_RATE_LIMIT_REDIS_ENABLED=true` and `WALLET_REDIS_URL`; this uses Redis atomic increment and expiry. Redis/Kafka integration is opt-in and was not tested without those services.

## Tests

The PostgreSQL integration suite runs with Testcontainers when Docker is available. Alternatively set `WALLET_TEST_DATABASE_URL`, `WALLET_TEST_DATABASE_USERNAME`, and `WALLET_TEST_DATABASE_PASSWORD` to a dedicated disposable test database, then run:

```powershell
.\mvnw.cmd test
```

Test setup truncates tables in that configured database; never point it at application or production data. Tests cover wallet regressions, concurrent transfers/idempotency, ledger constraints and rollback, discrepancy detection, invoice/payment/refund lifecycle, JWT authentication and ownership, signed webhook replay/tampering, durable provider state, outbox retry, and database lease contention.

## Design trade-offs and limitations

- PostgreSQL transactions and ordered row locks coordinate financial updates across instances; integer arithmetic uses checked overflow behavior and database constraints.
- BCrypt protects stored passwords. JWT signing uses an application-wide symmetric secret; rotation/revocation, refresh tokens, MFA, account recovery, and asymmetric key management are out of scope.
- The local rate limiter is per-process; use Redis for multi-instance login throttling. Redis unavailability currently fails login requests when Redis mode is enabled.
- The outbox provides durable at-least-once delivery, not exactly-once external effects. Downstream consumers must deduplicate. The local publisher is a development sink, and Kafka durability depends on broker/topic configuration.
- Reconciliation uses a database lease without a fencing token; a task running longer than its lease could overlap a later worker. Lease renewal and batch partitioning are follow-up hardening.
- Webhook replay protection relies on the signed timestamp window plus durable provider event IDs. Secret rotation/versioned signatures and key IDs are not implemented.
- This remains a portfolio demo, not a regulated payment system: no real gateway, currency conversion, PCI data, tax-compliant invoicing, or operational key management is included.
