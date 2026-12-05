# Interview guide: Wallet, Billing and Reconciliation

Keep answers short and explain the trade-off in plain language. Every example below points to implementation evidence. Final local `mvnw verify` reported **51 executions: 48 passed, 0 failed, 0 errored, 3 Docker-dependent skips**, including the provider/local-failure recovery test. JaCoCo reported 81% instruction and 58% branch coverage; measured lines were 686/809 and methods 280/346. The exact environment is recorded in `PROJECT_STATUS.md`.

## Architecture and boundaries

**Q: Walk me through the system.**
“The REST controllers authenticate requests and check resource ownership. Services own transaction boundaries. PostgreSQL stores wallet projections, the ledger, billing state, provider simulation, idempotency records and the outbox. A scheduled relay publishes committed events.”
Evidence: `WalletController.java`, `BillingController.java`, `WalletService.java`, `BillingService.java`, `OutboxRelay.java`; HTTP tests `createsWalletsDepositsAndReturnsBalancesOverHttp` and `billingAndPaymentEndpointsCreateAndSettleInvoiceOverHttp`.

**Q: Why keep wallet balances in integer paise?**
“Integer paise avoids binary floating-point rounding. I use checked addition for overflow, database checks for positive amounts and nonnegative balances, and a double-entry ledger to independently verify the projection.”
Evidence: `WalletService.java`, `V1__create_wallet_schema.sql`, `LedgerWriter.java`; `destinationOverflowDoesNotDebitSource`, `databaseConstraintRejectsNegativeBalance`, `everyFinancialTransactionHasExactlyOneBalancedDebitAndCredit`.

## Java concurrency and database behavior

**Q: How do transfers avoid deadlocks and partial transfers?**
“Both account rows are locked in UUID order, regardless of transfer direction. Debit, credit, transaction record and ledger entries share one PostgreSQL transaction, so an exception rolls them all back.”
Evidence: `WalletService.transferInternal`; `opposingTransfersCompleteWithoutDeadlockAndPreserveTotal`, `insufficientBalanceDoesNotChangeAccountsOrLedger`, `databaseConstraintFailureRollsBackBalanceAndAllFinancialRows`.

**Q: When would you choose optimistic over pessimistic locking?**
“Optimistic locking works when collisions are uncommon and a caller can retry a stale write. Financial transfers have contention-sensitive invariants, so I keep pessimistic locks there. The account version is still useful for accidental concurrent entity writes.”
Evidence: `WalletAccount.java` `@Version`, `WalletAccountRepository.java` lock query, `optimisticVersionDetectsLostUpdateWhilePessimisticDepositsSerialize`.

**Q: How did you reproduce a race?**
“The test uses latches so two transactions both read the same version before either writes. Exactly one optimistic update commits. Then two service deposits start together; ordered database locking serializes them and both credits appear in the ledger.”
Evidence: `optimisticVersionDetectsLostUpdateWhilePessimisticDepositsSerialize`; `scripts/repeat-concurrency.ps1`. The final suite repeated the race, opposing-transfer, and outbox/lease cases three times each; all repetitions passed. The script can repeat the three wallet locking cases in separate Maven runs.

**Q: How do retries remain idempotent?**
“A unique database key stores a request hash and response. A matching retry replays the response; using that key for a different request conflicts. The row is in the same transaction as the operation, so failed work does not reserve the key.”
Evidence: `IdempotencyStore.java`; `idempotencyReplaysTheSameDepositAndRejectsKeyReuseWithDifferentPayload`, `concurrentSameIdempotencyKeyCreatesOneWalletAndReplaysItsResponse`.

## Payments, billing and reconciliation

**Q: What happens if a provider accepts a payment but local storage fails?**
“The simulator commits provider state independently, just like an external gateway cannot be rolled back with my database. A stable provider reference derived from the idempotency key lets a retry attach the successful provider result to a new local attempt. The test injects a failure after provider acceptance and proves retry settles once.”
Evidence: `MockPaymentProvider.startPayment`, `BillingService.initiatePaymentInternal`; `providerSuccessSurvivesLocalRollbackAndSameIdempotencyKeyRecoversExactlyOnce`.

**Q: How are duplicate webhooks handled?**
“I verify an HMAC over the payload and timestamp first. A short timestamp window rejects old signed requests. A unique event ID and payload hash make exact duplicates harmless and reject ID reuse with different content.”
Evidence: `WebhookSignatureService.java`, `PaymentWebhookService.java`, V3 migration; `hmacWebhookRejectsTamperingAndReplayAndAcceptsOneValidEvent`, `webhookDuplicatesAndOutOfOrderEventsNeverSettleTwice`.

**Q: What does reconciliation compare?**
“It matches provider statement references, types and paise amounts to internal transactions, finds internal references missing from the statement, and compares wallet projections with ledger balances. The report keeps each mismatch so it can be investigated.”
Evidence: `ReconciliationService.java`; `reconciliationReportsMatchesAndDetectsControlledBalanceDiscrepancy`.

**Q: How does an outbox avoid losing an event?**
“The business transaction inserts an outbox row. A relay claims rows with `SKIP LOCKED`, publishes after commit, then marks the row delivered. Failed delivery stays in PostgreSQL with exponential backoff. Since a crash can happen after broker delivery but before the mark, the consumer deduplicates event IDs.”
Evidence: `OutboxService.java`, `OutboxRelay.java`, `IdempotentEventReceiptService.java`; `outboxRetriesAfterFailureAndDatabaseLeaseAllowsOnlyOneInstance`, `databaseEventConsumerDeduplicatesAndRejectsEventIdPayloadReuse`.

## Security, debugging and testing

**Q: How do you protect wallet data?**
“Passwords are BCrypt hashes, JWTs have a fixed issuer and expiration, roles guard administrative routes, and the service checks ownership for each wallet, invoice and payment ID. The webhook endpoint uses a separate HMAC secret.”
Evidence: `AuthService.java`, `TokenService.java`, `WalletAccessService.java`, `SecurityConfiguration.java`; `jwtPasswordHashingAndOwnershipAreEnforcedOverHttp`, `TokenServiceTest`, `WalletAccessServiceTest`.

**Q: How would you debug a request across services?**
“The API accepts a bounded safe correlation ID or generates one, returns it in the response and puts it in MDC. Logstash JSON includes MDC fields. Actuator metrics include committed transaction counts and webhook outcomes.”
Evidence: `CorrelationIdFilter.java`, `FinancialMetrics.java`, `application.properties`; `apiDocumentationHealthAndMetricsEndpointsRespectAccessPolicy`.

**Q: What did you automate?**
“JUnit covers unit boundaries and PostgreSQL integration behavior. Latches control concurrent starts, while Testcontainers is available when Docker exists. The CI workflow uses PostgreSQL, and the load script checks HTTP latency, throughput and total balance conservation. One local 40-transfer run reached 20.45 requests per second; I treat that as a smoke result, not a capacity claim.”
Evidence: `src/test/java/com/example/wallet`, `.github/workflows/ci.yml`, `scripts/load-test.py`, `docs/load-test-sample.json`.

**Q: Why no asynchronous wallet transfer?**
“The caller needs a committed balance result, and the wallet/ledger rows must move atomically. Making that write asynchronous would complicate the API contract. I use asynchronous delivery only after commit; Kafka’s `CompletableFuture` is bounded by a timeout before the outbox row is marked delivered.”
Evidence: `WalletService.java`, `OutboxRelay.java`, `KafkaOutboxPublisher.java`.

**Q: What are the main trade-offs left?**
“This is a portfolio system, not a regulated payment service. JWT revocation and key rotation, lease fencing, dead-letter operations, real gateway contracts, multi-currency, and Redis/Kafka production hardening remain. I also avoid caching balances because a stale financial read is worse than a database read.”
Evidence: limitations in `PROJECT_STATUS.md`; `DatabaseLeaseService.java`, `RedisReconciliationReportCache.java`, `WalletService.java`.
