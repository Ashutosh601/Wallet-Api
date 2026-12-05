# Wallet REST API

Spring Boot 3.5 wallet service using PostgreSQL, Spring Data JPA, Flyway, and Java 21. Balances are integer paise. This branch adds transactional idempotency, a double-entry ledger, paginated transaction history, and reconciliation reporting to the original wallet API.

## Run locally

Requirements: Java 21 and PostgreSQL 17 or compatible. Maven is not required; the Windows Maven Wrapper downloads Maven on its first run.

Create a dedicated database, then set local credentials (do not commit them):

```powershell
$env:WALLET_DATABASE_URL = 'jdbc:postgresql://localhost:5432/wallet'
$env:WALLET_DATABASE_USERNAME = 'wallet_app'
$env:WALLET_DATABASE_PASSWORD = '<local-password>'
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\mvnw.cmd spring-boot:run
```

Flyway applies additive migrations at startup. Hibernate validates the schema and does not create or update it. The API listens at `http://localhost:8080`.

## Wallet API

Create two wallets (both start at zero):

```powershell
$a = Invoke-RestMethod -Method Post http://localhost:8080/api/wallets
$b = Invoke-RestMethod -Method Post http://localhost:8080/api/wallets
```

Deposit 1,250 paise and transfer 300 paise. Idempotency keys are optional; reuse the same key for a retry of the same operation and payload:

```powershell
Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/wallets/$($a.id)/deposits" `
  -Headers @{ 'Idempotency-Key' = 'deposit-2026-001' } `
  -ContentType 'application/json' `
  -Body (@{ amountPaise = 1250; providerReference = 'bank-settlement-001' } | ConvertTo-Json)

Invoke-RestMethod -Method Post `
  -Uri http://localhost:8080/api/wallets/transfers `
  -Headers @{ 'Idempotency-Key' = 'transfer-2026-001' } `
  -ContentType 'application/json' `
  -Body (@{ fromWalletId = $a.id; toWalletId = $b.id; amountPaise = 300; providerReference = 'bank-settlement-002' } | ConvertTo-Json)
```

Read balances and a page of transaction history:

```powershell
Invoke-RestMethod -Method Get "http://localhost:8080/api/wallets/$($a.id)"
Invoke-RestMethod -Method Get "http://localhost:8080/api/wallets/$($a.id)/transactions?page=0&size=20"
```

History is ordered newest first and supports `page` (zero-based) and `size` (1–100). The response includes Spring's page metadata and transaction records with type, wallet IDs, amount, provider reference, and timestamp.

## Billing and mock payments

Create a customer connected to a wallet, then issue an invoice:

```powershell
$customer = Invoke-RestMethod -Method Post http://localhost:8080/api/customers `
  -ContentType 'application/json' `
  -Body (@{ displayName = 'Example Customer'; email = 'customer@example.test'; walletId = $a.id } | ConvertTo-Json)

$invoice = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/customers/$($customer.id)/invoices" `
  -Headers @{ 'Idempotency-Key' = 'invoice-2026-001' } `
  -ContentType 'application/json' `
  -Body (@{ amountPaise = 5000; description = 'Monthly service'; dueDate = '2026-12-31' } | ConvertTo-Json)
```

Start a simulated payment using a required idempotency key. Select `SUCCESS`, `FAILURE`, or `TIMEOUT` to exercise the provider outcome:

```powershell
$payment = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/invoices/$($invoice.id)/payments" `
  -Headers @{ 'Idempotency-Key' = 'payment-2026-001' } `
  -ContentType 'application/json' `
  -Body '{"outcome":"SUCCESS"}'

Invoke-RestMethod -Method Get "http://localhost:8080/api/payments/$($payment.id)"
Invoke-RestMethod -Method Get "http://localhost:8080/api/invoices/$($invoice.id)"
```

Successful provider outcomes are delivered as simulated webhooks and credit the customer's wallet through the existing ledger. Failures leave the invoice issued and the wallet unchanged. A timed-out attempt stays pending until the scheduled reconciliation sweep polls the mock provider or a webhook arrives. Cancel an unpaid invoice with `POST /api/invoices/{id}/cancel`.

Refund a successful payment (the key is required for safe retries):

```powershell
$refund = Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/payments/$($payment.id)/refunds" `
  -Headers @{ 'Idempotency-Key' = 'refund-2026-001' } `
  -ContentType 'application/json' `
  -Body '{"amountPaise":1000,"outcome":"SUCCESS"}'
```

The mock webhook endpoint can also be used to exercise duplicate and out-of-order delivery. It accepts `eventId`, `paymentReference`, `type`, `occurredAt`, and an optional `refundId`:

```powershell
Invoke-RestMethod -Method Post http://localhost:8080/api/webhooks/mock-payments `
  -ContentType 'application/json' `
  -Body (@{ eventId = 'provider-event-001'; paymentReference = $payment.providerReference;
    type = 'PAYMENT_SUCCEEDED'; occurredAt = (Get-Date).ToUniversalTime().ToString('o') } | ConvertTo-Json)
```

The payment and refund APIs record provider state, event IDs, event timestamps, and processing outcomes. Repeated event IDs with the same payload are acknowledged as duplicates; reusing an ID with a different payload returns `409`. Older events are stored as stale and do not reverse a newer payment state. Payment/refund settlement updates the wallet, transaction record, ledger, invoice/payment/refund state, and webhook event in one database transaction.

## Reconciliation API

Submit a provider statement. Each reference is matched to the internal transaction reference, amount, and type. The service also checks wallet projection balances against ledger balances and flags internal referenced transactions absent from that day's statement.

```powershell
$report = Invoke-RestMethod -Method Post `
  -Uri http://localhost:8080/api/reconciliations `
  -ContentType 'application/json' `
  -Body (@{
    provider = 'example-bank'
    statementDate = '2026-12-05'
    entries = @(
      @{ providerReference = 'bank-settlement-001'; transactionType = 'DEPOSIT'; amountPaise = 1250 }
      @{ providerReference = 'bank-settlement-002'; transactionType = 'TRANSFER'; amountPaise = 300 }
    )
  } | ConvertTo-Json -Depth 5)

Invoke-RestMethod -Method Get "http://localhost:8080/api/reconciliations/$($report.id)"
Invoke-RestMethod -Method Get "http://localhost:8080/api/reconciliations/$($report.id)/discrepancies?page=0&size=20"
```

Reports show the batch ID, statement date, item and match counts, statement and matched totals in paise, discrepancy count, and `MATCHED` or `DISCREPANCIES` status. Discrepancy records classify missing internal transactions, amount/type mismatches, duplicate external rows, internal transactions missing from the statement, and wallet-versus-ledger balance drift.

## Design decisions and trade-offs

- Each request's wallet changes, wallet transaction, ledger transaction/entries, and idempotency response share one PostgreSQL transaction. A failure rolls all of them back.
- Idempotency uses a unique key row and PostgreSQL conflict handling. Concurrent retries serialize on that key; matching requests replay the stored response, while a different operation or payload receives `409 Conflict`. Keys are retained for 24 hours; an expired key can be reused. Failed business operations roll back their key claim, allowing a corrected retry.
- The ledger posts exactly one debit and one equal credit to distinct accounts. Deposits debit a fixed external clearing account; transfers debit the source wallet and credit the destination. Deferred PostgreSQL constraint triggers validate the completed pair at commit. Existing wallet transactions are backfilled by V2; V1 remains unchanged.
- Wallet rows are locked pessimistically in ascending UUID order for transfers, so separate app instances coordinate through PostgreSQL without in-process locks. Database checks protect nonnegative balances and positive amounts.
- Provider references are globally unique when present. Reconciliation is a batch snapshot; rerunning a statement creates a new batch. It currently assumes the statement date is UTC and that a provider reference uniquely identifies a financial event.
- The mock payment provider is in-process, has no network access or credentials, and loses its simulated provider state on restart. The scheduled reconciliation interval defaults to 60 seconds and can be set with `wallet.payment.reconciliation-delay-ms`.
- Payment settlement uses the wallet as the customer's balance projection and credits it when an invoice is paid. Refunds debit that wallet and post the matching ledger entry to the external clearing account. This demo does not integrate a real gateway, create tax-compliant invoices, or send invoice email.
- There is no authentication/authorization, mock webhook signature verification, archival/purge job, or multi-currency model. Protect billing and reconciliation endpoints and verify provider signatures before using a real gateway.

## Tests

The integration suite uses PostgreSQL Testcontainers by default and requires Docker. With no Docker runtime, use an isolated disposable PostgreSQL test database:

```powershell
$env:WALLET_TEST_DATABASE_URL = 'jdbc:postgresql://localhost:5432/wallet_test'
$env:WALLET_TEST_DATABASE_USERNAME = 'wallet_test'
$env:WALLET_TEST_DATABASE_PASSWORD = '<local-test-password>'
.\mvnw.cmd test
```

Do not point the test setting at an application or production database: test setup truncates tables. Tests cover wallet regressions, concurrent transfers and idempotency, ledger balance and rollback, reconciliation discrepancy detection, invoice lifecycle, payment failure/timeout, webhook duplicate and ordering behavior, idempotent refunds, scheduled recovery, HTTP billing flow, and database consistency. Docker/Testcontainers is an alternative execution path; the verified run used the existing local PostgreSQL installation.
