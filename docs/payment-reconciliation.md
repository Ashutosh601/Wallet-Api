# Payment reconciliation

The reconciliation job repairs local payment state only after it obtains a known provider outcome. A timeout or provider lookup error is treated as unknown; the service does not submit the financial operation again.

## Durable task lifecycle

The scheduler discovers old `PENDING` payments and refunds and inserts one row per operation into `payment_reconciliation_tasks`. The unique `(operation_type, operation_id)` key prevents duplicate jobs. Each row records the provider reference, attempt count, maximum attempts, next retry time, last attempt time, a sanitized diagnostic, and the fencing token used by its last update.

An unknown provider result increments the attempt count and schedules the next status lookup with exponential backoff. Defaults are 8 attempts, a 5-second initial delay, and a 1-hour maximum delay; environment variables can change these settings. Once the configured attempt count is exhausted, the task moves to `MANUAL_REVIEW`. The wallet, invoice, payment, and refund remain in their existing pending state until the provider outcome is known.

When a provider outcome is known, the job routes it through the existing webhook settlement handler and marks the task `RESOLVED` in the same database transaction. A database failure rolls back both effects so the task remains eligible for a later status check.

## Lease and stale-worker protection

The database lease is shared by all service instances. Acquiring a new lease increments its persistent `fencing_token`; releasing it expires the row rather than deleting it. The active worker renews before and after each provider lookup. Before it writes a provider result or retry state, a transaction locks the lease row and verifies the owner, token, and current expiry. A newer owner therefore prevents an expired worker from committing a stale result.

Provider lookups must remain bounded. If a lookup exceeds the lease lifetime, the worker stops when renewal fails; another worker can continue the durable task. The provider lookup is read-only, so a repeated status check does not create another payment or refund.

## Manual review and limitations

`MANUAL_REVIEW` is a durable stop state, not an automatic retry loop. The current API does not expose an operator review or requeue endpoint. An operator must verify the provider state through an authorized provider channel before taking a controlled recovery action; the service must not blindly replay an uncertain financial operation. A real provider adapter and an audited operator recovery workflow remain future work.

The current provider implementation is a deterministic PostgreSQL-backed simulator. Its recovery tests exercise accepted-provider/local-rollback behavior and delayed outcomes, but they do not establish a real provider's availability, latency, or delivery guarantees.

## Regression coverage

`WalletDatabaseIntegrationTest` verifies persistent retry state, the 5-second first delay, exponential increases, the configured retry bound, `MANUAL_REVIEW`, recovery after the provider later reports success, refund settlement without duplicate ledger effects, lease renewal, lease exclusion, monotonic fencing tokens, and rejection of stale renew, release, and commit attempts. These tests require a local isolated PostgreSQL database whose name ends in `_test`.

## Verification record

On 2026-12-07, `mvn clean verify` completed successfully: 47 tests were discovered, 44 passed, none failed or errored, and three optional infrastructure tests were skipped. All 39 database integration test invocations passed, including payment/refund recovery, ledger invariants, lease fencing, authentication/ownership, and HTTP endpoint checks. The skips were the two Redis tests and one Kafka test because their respective native service endpoint variables were not configured. JaCoCo 0.8.13 reported 82.9% instruction, 84.72% line, and 60.1% branch coverage across the analyzed codebase. This result does not validate real payment-provider behavior or Redis/Kafka connectivity.
