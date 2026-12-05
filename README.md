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
- There is no authentication/authorization, external payment gateway integration, automated scheduled reconciliation, archival/purge job, or multi-currency model. Reconciliation endpoints should be protected before deployment in a real financial service.

## Tests

The integration suite uses PostgreSQL Testcontainers by default and requires Docker. With no Docker runtime, use an isolated disposable PostgreSQL test database:

```powershell
$env:WALLET_TEST_DATABASE_URL = 'jdbc:postgresql://localhost:5432/wallet_test'
$env:WALLET_TEST_DATABASE_USERNAME = 'wallet_test'
$env:WALLET_TEST_DATABASE_PASSWORD = '<local-test-password>'
.\mvnw.cmd test
```

Do not point the test setting at an application or production database: test setup truncates tables. Tests cover the original wallet behavior, concurrent transfers, concurrent idempotent requests, duplicate payload rejection, double-entry invariants, database rollback, paginated history, and detection of a deliberately introduced balance discrepancy.
