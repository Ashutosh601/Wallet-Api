# Wallet REST API

A small Spring Boot REST API for wallet accounts. Balances and transaction amounts are stored as integer paise. The store is in memory, so all wallets are reset when the application restarts.

## Requirements

- Java 21
- Internet access on the first wrapper run to download Maven and project dependencies

No separate Maven installation is required. On Windows, the included `mvnw.cmd` downloads and runs Apache Maven 3.9.11 into `.mvn/wrapper`.

## Run

In PowerShell, select the installed Java 21 runtime (adjust the path for your machine), then run:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\mvnw.cmd spring-boot:run
```

Run the test suite with:

```powershell
.\mvnw.cmd test
```

On macOS or Linux, make the Unix wrapper executable once with `chmod +x mvnw`, then use `./mvnw spring-boot:run` or `./mvnw test`.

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

## Behavior

- `POST /api/wallets` creates a zero-balance wallet.
- `POST /api/wallets/{id}/deposits` accepts a positive `amountPaise`.
- `POST /api/wallets/transfers` accepts `fromWalletId`, `toWalletId`, and positive `amountPaise`.
- `GET /api/wallets/{id}` returns its balance in paise.
- Invalid amounts, malformed requests, and self-transfers return `400 Bad Request`; unknown wallets return `404 Not Found`; insufficient funds and balance overflow return `409 Conflict`.

The service synchronizes wallet operations on one lock. A transfer checks both wallets, sufficient funds, and destination overflow before changing either balance, so a failed transfer leaves both unchanged and concurrent transfers cannot overspend.
