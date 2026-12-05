package io.github.ashutosh601.wallet;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class BillingService {
    private final JdbcTemplate jdbc;
    private final WalletAccountRepository wallets;
    private final IdempotencyStore idempotency;
    private final MockPaymentProvider provider;
    private final PaymentWebhookService webhooks;
    private final OutboxService outbox;

    public BillingService(JdbcTemplate jdbc, WalletAccountRepository wallets, IdempotencyStore idempotency,
                          MockPaymentProvider provider, PaymentWebhookService webhooks,OutboxService outbox) {
        this.jdbc=jdbc; this.wallets=wallets; this.idempotency=idempotency; this.provider=provider; this.webhooks=webhooks;this.outbox=outbox;
    }

    @Transactional
    public CustomerView createCustomer(NewCustomer request) {
        UUID walletId;
        try { walletId=UUID.fromString(request.walletId()); }
        catch (IllegalArgumentException e) { throw new WalletService.WalletNotFoundException(request.walletId()); }
        if (!wallets.existsById(walletId)) throw new WalletService.WalletNotFoundException(request.walletId());
        UUID id=UUID.randomUUID();
        try {
            jdbc.update("INSERT INTO billing_customers(id,display_name,email,wallet_account_id) VALUES (?,?,?,?)",
                    id,request.displayName().trim(),request.email().trim().toLowerCase(),walletId);
        } catch (org.springframework.dao.DuplicateKeyException e) { throw new DuplicateCustomerException(); }
        return customer(id);
    }

    @Transactional
    public InvoiceView createInvoice(UUID customerId, NewInvoice request, String key) {
        InvoiceDraft draft=new InvoiceDraft(customerId,request.amountPaise(),request.description(),request.dueDate());
        return idempotency.execute(key,"CREATE_INVOICE",draft,InvoiceView.class,201,()->createInvoiceInternal(customerId,request));
    }

    private InvoiceView createInvoiceInternal(UUID customerId, NewInvoice request) {
        if (request.amountPaise()<=0) throw new WalletService.InvalidAmountException();
        if (jdbc.query("SELECT id FROM billing_customers WHERE id=?",(rs,n)->rs.getObject(1,UUID.class),customerId).isEmpty())
            throw new CustomerNotFoundException(customerId);
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO invoices(id,customer_id,amount_paise,description,due_date,status) VALUES (?,?,?,?,?,'ISSUED')",
                id,customerId,request.amountPaise(),request.description().trim(),request.dueDate());
        outbox.record(id,"INVOICE_ISSUED",new InvoiceDraft(customerId,request.amountPaise(),request.description(),request.dueDate()));
        return invoice(id);
    }

    @Transactional(readOnly = true)
    public CustomerView customer(UUID id) {
        List<CustomerView> rows=jdbc.query("SELECT id,display_name,email,wallet_account_id,created_at FROM billing_customers WHERE id=?",
                (rs,n)->new CustomerView(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getObject(4,UUID.class),rs.getObject(5,java.time.OffsetDateTime.class).toInstant()),id);
        if(rows.isEmpty()) throw new CustomerNotFoundException(id);
        return rows.get(0);
    }

    @Transactional(readOnly = true)
    public InvoiceView invoice(UUID id) {
        List<InvoiceView> rows=jdbc.query(invoiceSelect()+" WHERE i.id=?",this::mapInvoice,id);
        if(rows.isEmpty()) throw new InvoiceNotFoundException(id);
        return rows.get(0);
    }

    @Transactional
    public InvoiceView cancelInvoice(UUID id) {
        InvoiceView invoice=lockInvoice(id);
        if(!"ISSUED".equals(invoice.status())) throw new BillingConflictException("Only an issued invoice can be cancelled");
        if(jdbc.queryForObject("SELECT count(*) FROM payment_attempts WHERE invoice_id=? AND status='PENDING'",Integer.class,id)>0)
            throw new BillingConflictException("An invoice with a pending payment cannot be cancelled");
        jdbc.update("UPDATE invoices SET status='CANCELLED' WHERE id=?",id);
        return invoice(id);
    }

    @Transactional(readOnly = true)
    public Page<InvoiceView> invoices(UUID customerId,int page,int size) {
        checkPage(page,size);
        if (jdbc.queryForObject("SELECT count(*) FROM billing_customers WHERE id=?",Integer.class,customerId)==0)
            throw new CustomerNotFoundException(customerId);
        long total=jdbc.queryForObject("SELECT count(*) FROM invoices WHERE customer_id=?",Long.class,customerId);
        List<InvoiceView> rows=jdbc.query(invoiceSelect()+" WHERE i.customer_id=? ORDER BY i.created_at DESC,i.id DESC LIMIT ? OFFSET ?",
                this::mapInvoice,customerId,size,(long)page*size);
        return new PageImpl<>(rows,PageRequest.of(page,size),total);
    }

    @Transactional
    public PaymentView initiatePayment(UUID invoiceId, MockPaymentProvider.Outcome outcome,String key) {
        PaymentRequest request=new PaymentRequest(invoiceId,outcome);
        return idempotency.execute(key,"INITIATE_PAYMENT",request,PaymentView.class,202,()->initiatePaymentInternal(invoiceId,outcome,key));
    }

    private PaymentView initiatePaymentInternal(UUID invoiceId,MockPaymentProvider.Outcome outcome,String key) {
        InvoiceView invoice=lockInvoice(invoiceId);
        if(!"ISSUED".equals(invoice.status())) throw new BillingConflictException("Invoice is not payable");
        if(jdbc.queryForObject("SELECT count(*) FROM payment_attempts WHERE invoice_id=? AND status='PENDING'",Integer.class,invoiceId)>0)
            throw new BillingConflictException("A payment attempt is already pending");
        UUID id=operationId("payment",key); String reference=provider.startPayment(id,outcome); provider.afterProviderAccepted();
        jdbc.update("INSERT INTO payment_attempts(id,invoice_id,provider_reference,amount_paise,status,requested_mock_outcome) VALUES (?,?,?,?,'PENDING',?)",
                id,invoiceId,reference,invoice.amountPaise(),outcome.name());
        outbox.record(id,"PAYMENT_INITIATED",java.util.Map.of("paymentId",id,"invoiceId",invoiceId,"providerReference",reference,"outcome",outcome));
        if(outcome!=MockPaymentProvider.Outcome.TIMEOUT) {
            PaymentWebhookService.EventType type=outcome==MockPaymentProvider.Outcome.SUCCESS
                    ?PaymentWebhookService.EventType.PAYMENT_SUCCEEDED:PaymentWebhookService.EventType.PAYMENT_FAILED;
            webhooks.handle(new PaymentWebhookService.Webhook("mock-init-"+id,reference,null,type,Instant.now()));
        }
        return payment(id);
    }

    @Transactional(readOnly = true)
    public PaymentView payment(UUID id) {
        List<PaymentView> rows=jdbc.query("SELECT id,invoice_id,provider_reference,amount_paise,status,created_at,last_event_at FROM payment_attempts WHERE id=?",
                (rs,n)->new PaymentView(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getLong(4),rs.getString(5),rs.getObject(6,java.time.OffsetDateTime.class).toInstant(),instant(rs.getObject(7,java.time.OffsetDateTime.class))),id);
        if(rows.isEmpty()) throw new PaymentNotFoundException(id);
        return rows.get(0);
    }

    @Transactional
    public RefundView refund(UUID paymentId,NewRefund request,String key) {
        RefundRequest fingerprint=new RefundRequest(paymentId,request.amountPaise(),request.outcome());
        return idempotency.execute(key,"REFUND",fingerprint,RefundView.class,202,()->refundInternal(paymentId,request,key));
    }

    private RefundView refundInternal(UUID paymentId,NewRefund request,String key) {
        PaymentView payment=lockPayment(paymentId);
        if(!"SUCCEEDED".equals(payment.status())) throw new BillingConflictException("Only a successful payment can be refunded");
        if(request.amountPaise()<=0) throw new WalletService.InvalidAmountException();
        long reserved=jdbc.queryForObject("SELECT COALESCE(sum(amount_paise),0) FROM payment_refunds WHERE payment_attempt_id=? AND status IN ('PENDING','REFUNDED')",Long.class,paymentId);
        if(Math.addExact(reserved,request.amountPaise())>payment.amountPaise()) throw new BillingConflictException("Refund amount exceeds the unrefunded payment amount");
        UUID id=operationId("refund",key); String reference=provider.startRefund(id,request.outcome()); provider.afterProviderAccepted();
        jdbc.update("INSERT INTO payment_refunds(id,payment_attempt_id,provider_reference,amount_paise,status) VALUES (?,?,?,?,'PENDING')",
                id,paymentId,reference,request.amountPaise());
        outbox.record(id,"REFUND_REQUESTED",java.util.Map.of("refundId",id,"paymentId",paymentId,"amountPaise",request.amountPaise(),"outcome",request.outcome()));
        if(request.outcome()!=MockPaymentProvider.Outcome.TIMEOUT) {
            var type=request.outcome()==MockPaymentProvider.Outcome.SUCCESS
                    ?PaymentWebhookService.EventType.REFUND_SUCCEEDED:PaymentWebhookService.EventType.REFUND_FAILED;
            webhooks.handle(new PaymentWebhookService.Webhook("mock-refund-init-"+id,payment.providerReference(),id,type,Instant.now()));
        }
        return refundView(id);
    }

    @Transactional(readOnly = true)
    public RefundView refundView(UUID id) {
        List<RefundView> rows=jdbc.query("SELECT id,payment_attempt_id,provider_reference,amount_paise,status,created_at,last_event_at FROM payment_refunds WHERE id=?",
                (rs,n)->new RefundView(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getLong(4),rs.getString(5),rs.getObject(6,java.time.OffsetDateTime.class).toInstant(),instant(rs.getObject(7,java.time.OffsetDateTime.class))),id);
        if(rows.isEmpty()) throw new RefundNotFoundException(id);
        return rows.get(0);
    }

    InvoiceView lockInvoice(UUID id) {
        List<InvoiceView> rows=jdbc.query(invoiceSelect()+" WHERE i.id=? FOR UPDATE",this::mapInvoice,id);
        if(rows.isEmpty()) throw new InvoiceNotFoundException(id);
        return rows.get(0);
    }
    PaymentView lockPayment(UUID id) {
        jdbc.query("SELECT id FROM payment_attempts WHERE id=? FOR UPDATE",(rs,n)->rs.getObject(1,UUID.class),id);
        return payment(id);
    }
    private String invoiceSelect(){return "SELECT i.id,i.customer_id,i.amount_paise,i.description,i.due_date,i.status,i.created_at,i.paid_at FROM invoices i";}
    private InvoiceView mapInvoice(java.sql.ResultSet rs,int n)throws java.sql.SQLException{return new InvoiceView(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getLong(3),rs.getString(4),rs.getObject(5,LocalDate.class),rs.getString(6),rs.getObject(7,java.time.OffsetDateTime.class).toInstant(),instant(rs.getObject(8,java.time.OffsetDateTime.class)));}
    private static Instant instant(java.time.OffsetDateTime value){return value==null?null:value.toInstant();}
    private static void checkPage(int page,int size){if(page<0||size<1||size>100)throw new TransactionHistoryController.InvalidPageException();}
    private static UUID operationId(String kind,String key){return key==null?UUID.randomUUID():UUID.nameUUIDFromBytes(("wallet-"+kind+":"+key).getBytes(java.nio.charset.StandardCharsets.UTF_8));}

    public record NewCustomer(String displayName,String email,String walletId) { }
    public record NewInvoice(long amountPaise,String description,LocalDate dueDate) { }
    public record NewRefund(long amountPaise,MockPaymentProvider.Outcome outcome) { }
    public record CustomerView(UUID id,String displayName,String email,UUID walletId,Instant createdAt) { }
    public record InvoiceView(UUID id,UUID customerId,long amountPaise,String description,LocalDate dueDate,String status,Instant createdAt,Instant paidAt) { }
    public record PaymentView(UUID id,UUID invoiceId,String providerReference,long amountPaise,String status,Instant createdAt,Instant lastEventAt) { }
    public record RefundView(UUID id,UUID paymentAttemptId,String providerReference,long amountPaise,String status,Instant createdAt,Instant lastEventAt) { }
    private record InvoiceDraft(UUID customerId,long amountPaise,String description,LocalDate dueDate) { }
    private record PaymentRequest(UUID invoiceId,MockPaymentProvider.Outcome outcome) { }
    private record RefundRequest(UUID paymentId,long amountPaise,MockPaymentProvider.Outcome outcome) { }

    public static class CustomerNotFoundException extends RuntimeException { public CustomerNotFoundException(UUID id){super("Customer not found: "+id);} }
    public static class DuplicateCustomerException extends RuntimeException { public DuplicateCustomerException(){super("A customer with this email already exists");} }
    public static class InvoiceNotFoundException extends RuntimeException { public InvoiceNotFoundException(UUID id){super("Invoice not found: "+id);} }
    public static class PaymentNotFoundException extends RuntimeException { public PaymentNotFoundException(UUID id){super("Payment not found: "+id);} }
    public static class RefundNotFoundException extends RuntimeException { public RefundNotFoundException(UUID id){super("Refund not found: "+id);} }
    public static class BillingConflictException extends RuntimeException { public BillingConflictException(String message){super(message);} }
}
