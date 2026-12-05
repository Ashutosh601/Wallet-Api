# Wallet REST API

A small Spring Boot REST API for wallet accounts. Balances and transaction amounts are integer paise. PostgreSQL stores current balances and an append-only record of deposits and transfers.

## Requirements

- Java 21
- PostgreSQL 17 or compatible
- Internet access on the first Maven Wrapper run to download Maven and project dependencies
- Docker or another Testcontainers-compatible container runtime to run tests with the default PostgreSQL container

No separate Maven installation is required. On Windows, `mvnw.cmd` downloads and runs Apache Maven 3.9.11 into `.mvn/wrapper`.

## Configure a local database

Create a dedicated database and database user for the application. Keep credentials in local environment variables; do not commit them.

```powershell
$env:WALLET_DATABASE_URL = 'jdbc:postgresql://localhost:5432/wallet'
$env:WALLET_DATABASE_USERNAME = 'wallet_app'
$env:WALLET_DATABASE_PASSWORD = '<your-local-password>'
```

Flyway applies migrations from `src/main/resources/db/migration` at startup. Hibernate validates the mapped schema and does not create or update it.

Select Java 21 and run the API:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\mvnw.cmd spring-boot:run
```

On macOS or Linux, make `mvnw` executable once with `chmod +x mvnw`, configure the same `WALLET_DATABASE_*` variables, and use `./mvnw spring-boot:run`.

The API starts at `http://localhost:8080`.

## API examples

Create a wallet (returns `201 Created`):

```powershell
$wallet = Invoke-RestMethod -Method Post http://localhost:8080/api/wallets
$wallet
```

Deposit 1,250 paise (₹12.50) into a wallet:

```powershell
Invoke-RestMethod -Method Post `
  -Uri "http://localhost:8080/api/wallets/$($wallet.id)/deposits" `
  -ContentType 'application/json' `
  -Body '{"amountPaise":1250}'
```

Create a second wallet, then transfer 300 paise (₹3.00):

```powershell
$second = Invoke-RestMethod -Method Post http://localhost:8080/api/wallets
Invoke-RestMethod -Method Post `
  -Uri 'http://localhost:8080/api/wallets/transfers' `
  -ContentType 'application/json' `
  -Body (@{ fromWalletId = $wallet.id; toWalletId = $second.id; amountPaise = 300 } | ConvertTo-Json)
```

Retrieve a wallet's balance:

```powershell
Invoke-RestMethod -Method Get "http://localhost:8080/api/wallets/$($wallet.id)"
```

## Transactions and safety

- `POST /api/wallets` creates a zero-balance wallet.
- `POST /api/wallets/{id}/deposits` accepts a positive `amountPaise`.
- `POST /api/wallets/transfers` accepts `fromWalletId`, `toWalletId`, and positive `amountPaise`.
- `GET /api/wallets/{id}` returns the balance in paise.
- Existing response shapes and status behavior are preserved: invalid amounts and self-transfers return `400`; unknown wallets return `404`; insufficient balance and overflow return `409`.
- Account updates and ledger entries are written in the same database transaction. A failure rolls back the balance changes and the ledger entry together.
- Transfers acquire pessimistic write locks on both accounts in ascending UUID order. Deposits lock their account as well. The database, rather than an in-process lock, coordinates concurrent requests across application instances.
- Database constraints enforce nonnegative balances, positive transaction amounts, valid transaction types, and valid source/destination combinations.

## Tests

The integration suite uses PostgreSQL 17.9 through Testcontainers by default. Run it with Java 21 and a Docker-compatible runtime:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\mvnw.cmd test
```

For local development without Docker, point the integration suite at a **dedicated disposable test database**. Flyway creates the schema and the test suite clears its wallet tables before each test. Do not point this setting at a production or existing application database.

```powershell
$env:WALLET_TEST_DATABASE_URL = 'jdbc:postgresql://localhost:5432/wallet_test'
$env:WALLET_TEST_DATABASE_USERNAME = 'wallet_test'
$env:WALLET_TEST_DATABASE_PASSWORD = '<your-local-test-password>'
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\mvnw.cmd test
```

The suite checks successful transfers, insufficient balance, rollback after a ledger write failure, integer overflow, database constraints, concurrent overspend attempts, opposing-direction transfers, and HTTP behavior. The concurrency tests use synchronized start gates and verify both final balances and the recorded transfer count.
