package io.github.ashutosh601.wallet;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
public class PaymentReconciliationJob {
    private final JdbcTemplate jdbc;
    private final MockPaymentProvider provider;
    private final PaymentWebhookService webhooks;
    private final DatabaseLeaseService leases;
    private final UUID workerId=UUID.randomUUID();

    public PaymentReconciliationJob(JdbcTemplate jdbc,MockPaymentProvider provider,PaymentWebhookService webhooks,DatabaseLeaseService leases){
        this.jdbc=jdbc;this.provider=provider;this.webhooks=webhooks;this.leases=leases;
    }

    @Scheduled(fixedDelayString="${wallet.payment.reconciliation-delay-ms:60000}")
    public void scheduledRun(){
        if(!leases.acquire("wallet-payment-reconciliation",workerId,90))return;
        try{reconcilePending(Instant.now().minusSeconds(60));}
        finally{leases.release("wallet-payment-reconciliation",workerId);}
    }

    /** Public cutoff makes the scheduled sweep deterministic in integration tests. */
    public int reconcilePending(Instant olderThan) {
        List<PendingPayment> payments=jdbc.query("SELECT provider_reference,created_at FROM payment_attempts WHERE status='PENDING' AND created_at < ? ORDER BY created_at",
                (rs,n)->new PendingPayment(rs.getString(1),rs.getObject(2,java.time.OffsetDateTime.class).toInstant()),dbTime(olderThan));
        int resolved=0;
        for(PendingPayment payment:payments) {
            MockPaymentProvider.Outcome outcome=provider.lookupPayment(payment.reference);
            if(outcome==MockPaymentProvider.Outcome.TIMEOUT) {
                jdbc.update("UPDATE payment_attempts SET status='TIMED_OUT',last_event_at=? WHERE provider_reference=? AND status='PENDING'",dbTime(Instant.now()),payment.reference);
            } else {
                var type=outcome==MockPaymentProvider.Outcome.SUCCESS?PaymentWebhookService.EventType.PAYMENT_SUCCEEDED:PaymentWebhookService.EventType.PAYMENT_FAILED;
                webhooks.handle(new PaymentWebhookService.Webhook("scheduled-payment-"+UUID.randomUUID(),payment.reference,null,type,Instant.now()));
                resolved++;
            }
        }
        List<PendingRefund> refunds=jdbc.query("SELECT r.id,r.provider_reference,p.provider_reference FROM payment_refunds r JOIN payment_attempts p ON p.id=r.payment_attempt_id WHERE r.status='PENDING' AND r.created_at < ? ORDER BY r.created_at",
                (rs,n)->new PendingRefund(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3)),dbTime(olderThan));
        for(PendingRefund refund:refunds) {
            MockPaymentProvider.Outcome outcome=provider.lookupRefund(refund.refundReference);
            if(outcome!=MockPaymentProvider.Outcome.TIMEOUT) {
                var type=outcome==MockPaymentProvider.Outcome.SUCCESS?PaymentWebhookService.EventType.REFUND_SUCCEEDED:PaymentWebhookService.EventType.REFUND_FAILED;
                webhooks.handle(new PaymentWebhookService.Webhook("scheduled-refund-"+UUID.randomUUID(),refund.paymentReference,refund.id,type,Instant.now()));
                resolved++;
            }
        }
        return resolved;
    }
    private record PendingPayment(String reference,Instant createdAt) { }
    private record PendingRefund(UUID id,String refundReference,String paymentReference) { }
    private static java.time.OffsetDateTime dbTime(Instant value){return java.time.OffsetDateTime.ofInstant(value,java.time.ZoneOffset.UTC);}
}
