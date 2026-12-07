package io.github.ashutosh601.wallet;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
public class PaymentReconciliationJob {
    private static final String LEASE_NAME = "wallet-payment-reconciliation";
    private static final long LEASE_SECONDS = 90;
    private static final int BATCH_SIZE = 100;

    private final JdbcTemplate jdbc;
    private final MockPaymentProvider provider;
    private final PaymentWebhookService webhooks;
    private final DatabaseLeaseService leases;
    private final TransactionTemplate transactions;
    private final UUID workerId = UUID.randomUUID();
    private final int maxAttempts;
    private final long initialBackoffSeconds;
    private final long maxBackoffSeconds;

    public PaymentReconciliationJob(JdbcTemplate jdbc,
                                   MockPaymentProvider provider,
                                   PaymentWebhookService webhooks,
                                   DatabaseLeaseService leases,
                                   PlatformTransactionManager transactionManager,
                                   @Value("${wallet.payment.reconciliation-max-attempts:8}") int maxAttempts,
                                   @Value("${wallet.payment.reconciliation-initial-backoff-seconds:5}") long initialBackoffSeconds,
                                   @Value("${wallet.payment.reconciliation-max-backoff-seconds:3600}") long maxBackoffSeconds) {
        if (maxAttempts < 1 || initialBackoffSeconds < 1 || maxBackoffSeconds < initialBackoffSeconds) {
            throw new IllegalArgumentException("Payment reconciliation retry settings are invalid");
        }
        this.jdbc = jdbc;
        this.provider = provider;
        this.webhooks = webhooks;
        this.leases = leases;
        this.transactions = new TransactionTemplate(transactionManager);
        this.maxAttempts = maxAttempts;
        this.initialBackoffSeconds = initialBackoffSeconds;
        this.maxBackoffSeconds = maxBackoffSeconds;
    }

    @Scheduled(fixedDelayString = "${wallet.payment.reconciliation-delay-ms:60000}")
    public void scheduledRun() {
        Optional<DatabaseLeaseService.Lease> lease = leases.acquireLease(LEASE_NAME, workerId, LEASE_SECONDS);
        lease.ifPresent(this::runWithLease);
    }

    /** Public cutoff makes a scheduled sweep deterministic in integration tests. */
    public int reconcilePending(Instant olderThan) {
        DatabaseLeaseService.Lease lease = leases.acquireLease(LEASE_NAME, workerId, LEASE_SECONDS).orElse(null);
        return lease == null ? 0 : runWithLease(olderThan, lease);
    }

    private void runWithLease(DatabaseLeaseService.Lease lease) {
        runWithLease(Instant.now().minusSeconds(60), lease);
    }

    private int runWithLease(Instant olderThan, DatabaseLeaseService.Lease lease) {
        int resolved = 0;
        try {
            List<ReconciliationTask> tasks = discoverDueTasks(olderThan, lease);
            for (ReconciliationTask task : tasks) {
                if (!leases.renew(lease)) {
                    break;
                }
                MockPaymentProvider.Outcome outcome;
                try {
                    outcome = task.operationType().equals("PAYMENT")
                            ? provider.lookupPayment(task.providerReference())
                            : provider.lookupRefund(task.providerReference());
                } catch (RuntimeException providerFailure) {
                    if (!recordUnknownOutcome(task, lease)) {
                        break;
                    }
                    continue;
                }

                // If a provider lookup outlived the lease, a newer owner may have taken over. Its fencing token
                // prevents this worker from recording or applying the stale result.
                if (!leases.renew(lease)) {
                    break;
                }
                if (outcome == null || outcome == MockPaymentProvider.Outcome.TIMEOUT) {
                    if (!recordUnknownOutcome(task, lease)) {
                        break;
                    }
                } else if (applyKnownOutcome(task, lease, outcome)) {
                    resolved++;
                } else {
                    break;
                }
            }
            return resolved;
        } catch (LeaseLostException ignored) {
            // A newer owner now holds the lease. Fencing makes it safe to stop this worker quietly.
            return resolved;
        } finally {
            leases.release(lease);
        }
    }

    private List<ReconciliationTask> discoverDueTasks(Instant olderThan, DatabaseLeaseService.Lease lease) {
        List<ReconciliationTask> tasks = transactions.execute(status -> {
            requireCurrentLease(lease);
            jdbc.update("""
                    INSERT INTO payment_reconciliation_tasks(task_id, operation_type, operation_id, provider_reference, max_attempts)
                    SELECT gen_random_uuid(), 'PAYMENT', p.id, p.provider_reference, ?
                    FROM payment_attempts p
                    WHERE p.status='PENDING' AND p.created_at <= ?
                    ON CONFLICT (operation_type, operation_id) DO NOTHING
                    """, maxAttempts, dbTime(olderThan));
            jdbc.update("""
                    INSERT INTO payment_reconciliation_tasks(task_id, operation_type, operation_id, provider_reference, max_attempts)
                    SELECT gen_random_uuid(), 'REFUND', r.id, r.provider_reference, ?
                    FROM payment_refunds r
                    WHERE r.status='PENDING' AND r.created_at <= ?
                    ON CONFLICT (operation_type, operation_id) DO NOTHING
                    """, maxAttempts, dbTime(olderThan));
            return jdbc.query("""
                    SELECT task_id, operation_type, operation_id, provider_reference, attempt_count, max_attempts
                    FROM payment_reconciliation_tasks
                    WHERE status='PENDING' AND next_attempt_at <= CURRENT_TIMESTAMP AND created_at <= ?
                    ORDER BY next_attempt_at, created_at, task_id
                    LIMIT ?
                    """, (rs, row) -> new ReconciliationTask(
                    rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                    rs.getString(4), rs.getInt(5), rs.getInt(6)), dbTime(olderThan), BATCH_SIZE);
        });
        return tasks == null ? List.of() : tasks;
    }

    private boolean recordUnknownOutcome(ReconciliationTask task, DatabaseLeaseService.Lease lease) {
        int nextAttempt = task.attemptCount() + 1;
        boolean exhausted = nextAttempt >= task.maxAttempts();
        long backoffSeconds = backoffSeconds(nextAttempt);
        Boolean recorded = transactions.execute(status -> {
            requireCurrentLease(lease);
            int updated = jdbc.update("""
                    UPDATE payment_reconciliation_tasks
                    SET attempt_count=?,
                        status=?,
                        next_attempt_at=CASE WHEN ? THEN CURRENT_TIMESTAMP
                            ELSE CURRENT_TIMESTAMP + (? * INTERVAL '1 second') END,
                        last_attempt_at=CURRENT_TIMESTAMP,
                        last_error='Provider outcome could not be confirmed',
                        last_fencing_token=?,
                        updated_at=CURRENT_TIMESTAMP
                    WHERE task_id=? AND status='PENDING' AND attempt_count=?
                    """, nextAttempt, exhausted ? "MANUAL_REVIEW" : "PENDING", exhausted,
                    backoffSeconds, lease.fencingToken(), task.id(), task.attemptCount());
            return updated == 1;
        });
        return Boolean.TRUE.equals(recorded);
    }

    private boolean applyKnownOutcome(ReconciliationTask task,
                                      DatabaseLeaseService.Lease lease,
                                      MockPaymentProvider.Outcome outcome) {
        PaymentWebhookService.EventType eventType;
        if (task.operationType().equals("PAYMENT")) {
            eventType = outcome == MockPaymentProvider.Outcome.SUCCESS
                    ? PaymentWebhookService.EventType.PAYMENT_SUCCEEDED
                    : PaymentWebhookService.EventType.PAYMENT_FAILED;
        } else {
            eventType = outcome == MockPaymentProvider.Outcome.SUCCESS
                    ? PaymentWebhookService.EventType.REFUND_SUCCEEDED
                    : PaymentWebhookService.EventType.REFUND_FAILED;
        }

        Boolean resolved = transactions.execute(status -> {
            requireCurrentLease(lease);
            String eventId = "reconcile-" + task.id() + "-" + (task.attemptCount() + 1);
            UUID refundId = task.operationType().equals("REFUND") ? task.operationId() : null;
            webhooks.handle(new PaymentWebhookService.Webhook(eventId, paymentReference(task), refundId,
                    eventType, Instant.now()));
            int updated = jdbc.update("""
                    UPDATE payment_reconciliation_tasks
                    SET status='RESOLVED', attempt_count=?, last_attempt_at=CURRENT_TIMESTAMP,
                        next_attempt_at=CURRENT_TIMESTAMP, last_error=NULL, last_fencing_token=?,
                        updated_at=CURRENT_TIMESTAMP, resolved_at=CURRENT_TIMESTAMP
                    WHERE task_id=? AND status='PENDING' AND attempt_count=?
                    """, task.attemptCount() + 1, lease.fencingToken(), task.id(), task.attemptCount());
            return updated == 1;
        });
        return Boolean.TRUE.equals(resolved);
    }

    private String paymentReference(ReconciliationTask task) {
        if (task.operationType().equals("PAYMENT")) {
            return task.providerReference();
        }
        return jdbc.queryForObject("""
                SELECT p.provider_reference
                FROM payment_refunds r
                JOIN payment_attempts p ON p.id=r.payment_attempt_id
                WHERE r.id=?
                """, String.class, task.operationId());
    }

    private void requireCurrentLease(DatabaseLeaseService.Lease lease) {
        if (!leases.lockIfCurrent(lease)) {
            throw new LeaseLostException();
        }
    }

    private long backoffSeconds(int attemptNumber) {
        long delay = initialBackoffSeconds;
        for (int attempt = 1; attempt < attemptNumber && delay < maxBackoffSeconds; attempt++) {
            delay = Math.min(maxBackoffSeconds, delay > maxBackoffSeconds / 2 ? maxBackoffSeconds : delay * 2);
        }
        return Math.min(delay, maxBackoffSeconds);
    }

    private static java.time.OffsetDateTime dbTime(Instant value) {
        return java.time.OffsetDateTime.ofInstant(value, java.time.ZoneOffset.UTC);
    }

    private record ReconciliationTask(UUID id, String operationType, UUID operationId,
                                      String providerReference, int attemptCount, int maxAttempts) { }

    private static class LeaseLostException extends RuntimeException {
        LeaseLostException() {
            super("Payment reconciliation lease was lost before the result could be committed");
        }
    }
}
