param(
    [string]$DatabaseName = 'wallet_api_codex_20261207_test',
    [string]$DatabaseUser = 'wallet_api_codex_20261207_test_role',
    [string]$HostName = '127.0.0.1',
    [int]$Port = 5432
)

$ErrorActionPreference = 'Stop'

if ($DatabaseName -notmatch '_test$') {
    throw 'DatabaseName must end in _test; integration tests truncate their isolated database.'
}
if ($HostName -notin @('127.0.0.1', 'localhost', '::1')) {
    throw 'The integration suite may only connect to local PostgreSQL.'
}
if ($Port -lt 1 -or $Port -gt 65535) {
    throw 'Port must be between 1 and 65535.'
}

$jdbcHost = if ($HostName -eq '::1') { '[::1]' } else { $HostName }
$env:WALLET_TEST_DATABASE_URL = "jdbc:postgresql://${jdbcHost}:${Port}/${DatabaseName}"
$env:WALLET_TEST_DATABASE_USERNAME = $DatabaseUser
$securePassword = Read-Host 'Enter the dedicated PostgreSQL test-role password' -AsSecureString
$passwordPointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($securePassword)
$exitCode = 1

try {
    $env:WALLET_TEST_DATABASE_PASSWORD = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($passwordPointer)
    $mavenWrapper = Join-Path $PSScriptRoot '..\mvnw.cmd'
    & $mavenWrapper --batch-mode --no-transfer-progress clean verify
    $exitCode = $LASTEXITCODE
}
finally {
    Remove-Item Env:WALLET_TEST_DATABASE_PASSWORD -ErrorAction SilentlyContinue
    Remove-Item Env:WALLET_TEST_DATABASE_USERNAME -ErrorAction SilentlyContinue
    Remove-Item Env:WALLET_TEST_DATABASE_URL -ErrorAction SilentlyContinue
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($passwordPointer)
    $securePassword.Dispose()
}

exit $exitCode
