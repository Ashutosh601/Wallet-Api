param([int]$Runs = 5)
$ErrorActionPreference = 'Stop'
if (-not $env:WALLET_TEST_DATABASE_URL -or -not $env:WALLET_TEST_DATABASE_USERNAME) {
    throw 'Set WALLET_TEST_DATABASE_URL and WALLET_TEST_DATABASE_USERNAME to an isolated disposable database; tests truncate tables.'
}
if ($Runs -lt 1 -or $Runs -gt 20) { throw 'Runs must be from 1 to 20.' }
$test = 'WalletDatabaseIntegrationTest#concurrentWithdrawalsNeverOverspendOrCreateMoney+opposingTransfersCompleteWithoutDeadlockAndPreserveTotal+optimisticVersionDetectsLostUpdateWhilePessimisticDepositsSerialize'
for ($run = 1; $run -le $Runs; $run++) {
    Write-Host "Concurrency verification $run/$Runs"
    .\mvnw.cmd -q "-Dtest=$test" test
    if ($LASTEXITCODE -ne 0) { throw "Concurrency verification $run failed with exit code $LASTEXITCODE" }
}
