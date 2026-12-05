package io.github.ashutosh601.wallet;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
public class PaymentWebhookService {
    private final JdbcTemplate jdbc;
    private final WalletService wallets;
    private final ObjectMapper mapper;
    private final OutboxService outbox;
    private final FinancialMetrics metrics;

    public PaymentWebhookService(JdbcTemplate jdbc,WalletService wallets,ObjectMapper mapper,OutboxService outbox,FinancialMetrics metrics){this.jdbc=jdbc;this.wallets=wallets;this.mapper=mapper;this.outbox=outbox;this.metrics=metrics;}

    @Transactional
    public WebhookResult handle(Webhook event) {
        if(event.eventId()==null||event.eventId().isBlank()||event.eventId().length()>255||event.occurredAt()==null||event.type()==null)
            throw new InvalidWebhookException();
        Attempt attempt=attemptByReference(event.paymentReference(),true);
        Refund refund=null;
        if(event.type().name().startsWith("REFUND_")) {
            if(event.refundId()==null) throw new InvalidWebhookException();
            refund=refund(event.refundId(),true);
            if(!refund.paymentId.equals(attempt.id)) throw new InvalidWebhookException();
        } else if(event.refundId()!=null) throw new InvalidWebhookException();

        String hash=hash(event);
        List<EventRecord> existing=jdbc.query("SELECT payload_hash,processing_status FROM payment_webhook_events WHERE event_id=?",
                (rs,n)->new EventRecord(rs.getString(1),rs.getString(2)),event.eventId());
        if(!existing.isEmpty()) {
            if(!existing.get(0).hash.equals(hash)) throw new WebhookConflictException("Webhook event ID was reused with a different payload");
            return new WebhookResult(true,existing.get(0).status,attempt.status,refund==null?null:refund.status);
        }
        int inserted=jdbc.update("INSERT INTO payment_webhook_events(event_id,payment_attempt_id,refund_id,event_type,occurred_at,payload_hash,processing_status) VALUES (?,?,?,?,?,?,'PROCESSED') ON CONFLICT(event_id) DO NOTHING",
                    event.eventId(),attempt.id,event.refundId(),event.type().name(),dbTime(event.occurredAt()),hash);
        if(inserted==0) {
            EventRecord row=jdbc.queryForObject("SELECT payload_hash,processing_status FROM payment_webhook_events WHERE event_id=?",
                    (rs,n)->new EventRecord(rs.getString(1),rs.getString(2)),event.eventId());
            if(!row.hash.equals(hash)) throw new WebhookConflictException("Webhook event ID was reused with a different payload");
            return new WebhookResult(true,row.status,attempt.status,refund==null?null:refund.status);
        }

        String processing="PROCESSED";
        if(event.type().name().startsWith("PAYMENT_")) {
            if(attempt.lastEventAt!=null&&event.occurredAt().isBefore(attempt.lastEventAt)) processing="IGNORED_STALE";
            else if("SUCCEEDED".equals(attempt.status)||"SUPERSEDED".equals(attempt.status)) processing="IGNORED_TERMINAL";
            else if(event.type()==EventType.PAYMENT_FAILED) {
                jdbc.update("UPDATE payment_attempts SET status='FAILED',last_event_at=? WHERE id=?",dbTime(event.occurredAt()),attempt.id);
                attempt.status="FAILED";
            } else {
                InvoicePayment invoice=invoiceForUpdate(attempt.invoiceId);
                if(!"ISSUED".equals(invoice.status)) {
                    jdbc.update("UPDATE payment_attempts SET status='SUPERSEDED',last_event_at=? WHERE id=?",dbTime(event.occurredAt()),attempt.id);
                    attempt.status="SUPERSEDED";
                    processing="IGNORED_TERMINAL";
                } else {
                    UUID walletId=jdbc.queryForObject("SELECT wallet_account_id FROM billing_customers WHERE id=?",UUID.class,invoice.customerId);
                    wallets.deposit(walletId.toString(),attempt.amount,attempt.providerReference,"payment-settlement-"+attempt.id);
                    jdbc.update("UPDATE payment_attempts SET status='SUCCEEDED',last_event_at=? WHERE id=?",dbTime(event.occurredAt()),attempt.id);
                    jdbc.update("UPDATE invoices SET status='PAID',paid_at=? WHERE id=?",dbTime(event.occurredAt()),attempt.invoiceId);
                    attempt.status="SUCCEEDED";
                }
            }
            if(!"IGNORED_STALE".equals(processing)&&!"IGNORED_TERMINAL".equals(processing))
                jdbc.update("UPDATE payment_attempts SET last_event_at=? WHERE id=?",dbTime(event.occurredAt()),attempt.id);
        } else {
            if(refund.lastEventAt!=null&&event.occurredAt().isBefore(refund.lastEventAt)) processing="IGNORED_STALE";
            else if("REFUNDED".equals(refund.status)) processing="IGNORED_TERMINAL";
            else if(event.type()==EventType.REFUND_FAILED) {
                jdbc.update("UPDATE payment_refunds SET status='FAILED',last_event_at=? WHERE id=?",dbTime(event.occurredAt()),refund.id);
                refund.status="FAILED";
            } else {
                InvoicePayment invoice=invoiceForUpdate(attempt.invoiceId);
                UUID walletId=jdbc.queryForObject("SELECT c.wallet_account_id FROM billing_customers c JOIN invoices i ON i.customer_id=c.id WHERE i.id=?",UUID.class,attempt.invoiceId);
                boolean debited=wallets.refundFromWallet(walletId.toString(),refund.amount,refund.providerReference,"refund-settlement-"+refund.id);
                if(!debited) {
                    jdbc.update("UPDATE payment_refunds SET status='FAILED',last_event_at=? WHERE id=?",dbTime(event.occurredAt()),refund.id);
                    refund.status="FAILED";
                } else {
                    jdbc.update("UPDATE payment_refunds SET status='REFUNDED',last_event_at=? WHERE id=?",dbTime(event.occurredAt()),refund.id);
                    refund.status="REFUNDED";
                    long totalRefunded=jdbc.queryForObject("SELECT COALESCE(sum(amount_paise),0) FROM payment_refunds WHERE payment_attempt_id=? AND status='REFUNDED'",Long.class,attempt.id);
                    String invoiceStatus=totalRefunded>=invoice.amount?"REFUNDED":"PARTIALLY_REFUNDED";
                    jdbc.update("UPDATE invoices SET status=? WHERE id=?",invoiceStatus,attempt.invoiceId);
                }
            }
            if(!"IGNORED_STALE".equals(processing)&&!"IGNORED_TERMINAL".equals(processing))
                jdbc.update("UPDATE payment_refunds SET last_event_at=? WHERE id=?",dbTime(event.occurredAt()),refund.id);
        }
        jdbc.update("UPDATE payment_webhook_events SET processing_status=? WHERE event_id=?",processing,event.eventId());
        outbox.record(attempt.id,"PAYMENT_WEBHOOK_"+processing,new WebhookAudit(event.eventId(),event.type(),processing,attempt.id,refund==null?null:refund.id));
        metrics.webhookHandled(processing);
        return new WebhookResult(false,processing,attempt.status,refund==null?null:refund.status);
    }

    @Transactional(readOnly=true)
    public long pendingPaymentCount(){return jdbc.queryForObject("SELECT count(*) FROM payment_attempts WHERE status='PENDING'",Long.class);}

    private Attempt attemptByReference(String reference,boolean lock){
        List<Attempt> rows=jdbc.query("SELECT id,invoice_id,provider_reference,amount_paise,status,last_event_at FROM payment_attempts WHERE provider_reference=?"+(lock?" FOR UPDATE":""),
                (rs,n)->new Attempt(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getLong(4),rs.getString(5),toInstant(rs.getObject(6,java.time.OffsetDateTime.class))),reference);
        if(rows.isEmpty()) throw new BillingService.PaymentNotFoundException(UUID.nameUUIDFromBytes(String.valueOf(reference).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return rows.get(0);
    }
    private Refund refund(UUID id,boolean lock){
        List<Refund> rows=jdbc.query("SELECT id,payment_attempt_id,provider_reference,amount_paise,status,last_event_at FROM payment_refunds WHERE id=?"+(lock?" FOR UPDATE":""),
                (rs,n)->new Refund(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getLong(4),rs.getString(5),toInstant(rs.getObject(6,java.time.OffsetDateTime.class))),id);
        if(rows.isEmpty()) throw new BillingService.RefundNotFoundException(id);
        return rows.get(0);
    }
    private InvoicePayment invoiceForUpdate(UUID id){return jdbc.queryForObject("SELECT id,customer_id,amount_paise,status FROM invoices WHERE id=? FOR UPDATE",
            (rs,n)->new InvoicePayment(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getLong(3),rs.getString(4)),id);}
    private String hash(Webhook event){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(event)));}catch(Exception e){throw new IllegalStateException("Could not fingerprint webhook",e);}}
    private static Instant toInstant(java.time.OffsetDateTime value){return value==null?null:value.toInstant();}
    private static java.time.OffsetDateTime dbTime(Instant value){return java.time.OffsetDateTime.ofInstant(value,java.time.ZoneOffset.UTC);}

    public record Webhook(String eventId,String paymentReference,UUID refundId,EventType type,Instant occurredAt) { }
    public record WebhookResult(boolean duplicate,String processingStatus,String paymentStatus,String refundStatus) { }
    private record WebhookAudit(String eventId,EventType type,String processingStatus,UUID paymentAttemptId,UUID refundId) { }
    public enum EventType { PAYMENT_SUCCEEDED,PAYMENT_FAILED,REFUND_SUCCEEDED,REFUND_FAILED }
    private record EventRecord(String hash,String status) { }
    private static class Attempt {final UUID id,invoiceId;final String providerReference;final long amount;String status;final Instant lastEventAt;Attempt(UUID id,UUID invoiceId,String ref,long amount,String status,Instant at){this.id=id;this.invoiceId=invoiceId;this.providerReference=ref;this.amount=amount;this.status=status;this.lastEventAt=at;}}
    private static class Refund {final UUID id,paymentId;final String providerReference;final long amount;String status;final Instant lastEventAt;Refund(UUID id,UUID payment,String ref,long amount,String status,Instant at){this.id=id;this.paymentId=payment;this.providerReference=ref;this.amount=amount;this.status=status;this.lastEventAt=at;}}
    private record InvoicePayment(UUID id,UUID customerId,long amount,String status) { }
    public static class InvalidWebhookException extends RuntimeException {public InvalidWebhookException(){super("Webhook payload is invalid");}}
    public static class WebhookConflictException extends RuntimeException {public WebhookConflictException(String message){super(message);}}
}
