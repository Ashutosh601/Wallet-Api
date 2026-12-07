package io.github.ashutosh601.wallet;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.data.domain.Page;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.time.LocalDate;
import java.net.URI;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties={"wallet.outbox.initial-delay-ms=3600000","wallet.payment.reconciliation-delay-ms=3600000",
        "wallet.payment.reconciliation-max-attempts=12",
        "wallet.security.jwt-secret=phase4-test-jwt-secret-0123456789-abcdef-123456",
        "wallet.security.webhook-secret=phase4-webhook-secret-0123456789-abcdef-098765"})
@AutoConfigureMockMvc
class WalletDatabaseIntegrationTest {
    private static final String EXTERNAL_DATABASE_URL = requiredTestDatabaseUrl();
    private static final String EXTERNAL_DATABASE_USERNAME = requiredTestDatabaseUsername();
    private static final String EXTERNAL_DATABASE_PASSWORD = requiredSetting("WALLET_TEST_DATABASE_PASSWORD", "wallet.test.database.password");

    @Autowired
    private WalletService walletService;

    @Autowired
    private WalletAccountRepository walletAccountRepository;

    @Autowired
    private WalletTransactionRepository walletTransactionRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MockMvc mockMvc;

    @Autowired private ApplicationContext applicationContext;
    @Autowired private TransactionHistoryController historyController;
    @Autowired private BillingService billingService;
    @Autowired private PaymentWebhookService paymentWebhookService;
    @Autowired private MockPaymentProvider mockPaymentProvider;
    @Autowired private PaymentReconciliationJob paymentReconciliationJob;
    @Autowired private AuthService authService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private TokenService tokenService;
    @Autowired private WebhookSignatureService webhookSignatureService;
    @Autowired private LoginRateLimiter loginRateLimiter;
    @Autowired private OutboxRelay outboxRelay;
    @Autowired private LocalOutboxPublisher localOutboxPublisher;
    @Autowired private DatabaseLeaseService databaseLeaseService;
    @Autowired private OutboxService outboxService;
    @Autowired private IdempotentEventReceiptService eventReceipts;
    @Autowired private PlatformTransactionManager transactionManager;

    @DynamicPropertySource
    static void registerDatabaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> EXTERNAL_DATABASE_URL);
        registry.add("spring.datasource.username", () -> EXTERNAL_DATABASE_USERNAME);
        registry.add("spring.datasource.password", () -> EXTERNAL_DATABASE_PASSWORD);
    }

    @BeforeEach
    void clearDatabase() {
        jdbcTemplate.execute("TRUNCATE reconciliation_batches, payment_webhook_events, payment_refunds, payment_attempts, " +
                "invoices, billing_customers, wallet_owners, app_users, mock_provider_operations, " +
                "local_event_deliveries, event_consumer_receipts, outbox_events, payment_reconciliation_tasks, " +
                "payment_reconciliation_leases, ledger_entries, " +
                "ledger_transactions, idempotency_records, wallet_transactions, wallet_accounts CASCADE");
        jdbcTemplate.update("INSERT INTO ledger_accounts(id, wallet_id, account_type) VALUES (?, NULL, 'EXTERNAL_CLEARING') " +
                        "ON CONFLICT (id) DO NOTHING", LedgerWriter.CLEARING_ACCOUNT);
    }

    @Test
    void createsWalletsDepositsAndReturnsBalancesOverHttp() throws Exception {
        AuthService.AuthResponse user=registerUser("wallet-http-"+java.util.UUID.randomUUID()+"@example.test");
        String firstJson = mockMvc.perform(post("/api/wallets").header("Authorization",bearer(user)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.balancePaise").value(0))
                .andReturn().getResponse().getContentAsString();
        String firstId = idFrom(firstJson);

        mockMvc.perform(post("/api/wallets/{id}/deposits", firstId)
                        .header("Authorization",bearer(user))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amountPaise\":250}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(250));
        mockMvc.perform(get("/api/wallets/{id}", firstId).header("Authorization",bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(250));
        assertEquals(1, walletTransactionRepository.countByType(WalletTransactionType.DEPOSIT));
    }

    @Test
    void successfulTransferPersistsBothBalancesAndLedgerEntry() {
        Wallet source = walletService.createWallet();
        Wallet destination = walletService.createWallet();
        walletService.deposit(source.id(), 1_000);

        WalletService.TransferResult result = walletService.transfer(source.id(), destination.id(), 350);

        assertEquals(650, result.from().balancePaise());
        assertEquals(350, result.to().balancePaise());
        assertEquals(650, walletService.getWallet(source.id()).balancePaise());
        assertEquals(350, walletService.getWallet(destination.id()).balancePaise());
        assertEquals(1, walletTransactionRepository.countByType(WalletTransactionType.TRANSFER));
    }

    @Test
    void insufficientBalanceDoesNotChangeAccountsOrLedger() {
        Wallet source = walletService.createWallet();
        Wallet destination = walletService.createWallet();
        walletService.deposit(source.id(), 100);
        long transactionCount = walletTransactionRepository.count();

        assertThrows(WalletService.InsufficientBalanceException.class,
                () -> walletService.transfer(source.id(), destination.id(), 101));

        assertEquals(100, walletService.getWallet(source.id()).balancePaise());
        assertEquals(0, walletService.getWallet(destination.id()).balancePaise());
        assertEquals(transactionCount, walletTransactionRepository.count());
    }

    @Test
    void databaseConstraintFailureRollsBackBalanceAndAllFinancialRows() {
        Wallet wallet = walletService.createWallet();
        walletService.deposit(wallet.id(), 50, "unique-reference", null);
        long transactionCount = walletTransactionRepository.count();
        long ledgerCount = jdbcTemplate.queryForObject("SELECT count(*) FROM ledger_entries", Long.class);
        assertThrows(DataIntegrityViolationException.class,
                () -> walletService.deposit(wallet.id(), 20, "unique-reference", "failed-idempotency"));
        assertEquals(50, walletService.getWallet(wallet.id()).balancePaise());
        assertEquals(transactionCount, walletTransactionRepository.count());
        assertEquals(ledgerCount, jdbcTemplate.queryForObject("SELECT count(*) FROM ledger_entries", Long.class));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT count(*) FROM idempotency_records WHERE idempotency_key='failed-idempotency'", Integer.class));
        walletService.deposit(wallet.id(), 20, "retry-reference", "failed-idempotency");
        assertEquals(70, walletService.getWallet(wallet.id()).balancePaise());
    }

    @Test
    void destinationOverflowDoesNotDebitSource() {
        Wallet source = walletService.createWallet();
        Wallet destination = walletService.createWallet();
        walletService.deposit(source.id(), 1);
        walletService.deposit(destination.id(), Long.MAX_VALUE);

        assertThrows(ArithmeticException.class, () -> walletService.transfer(source.id(), destination.id(), 1));

        assertEquals(1, walletService.getWallet(source.id()).balancePaise());
        assertEquals(Long.MAX_VALUE, walletService.getWallet(destination.id()).balancePaise());
    }

    @Test
    void databaseConstraintRejectsNegativeBalance() {
        Wallet wallet = walletService.createWallet();

        assertThrows(DataAccessException.class,
                () -> jdbcTemplate.update("UPDATE wallet_accounts SET balance_paise = -1 WHERE id = ?",
                        java.util.UUID.fromString(wallet.id())));

        assertEquals(0, walletService.getWallet(wallet.id()).balancePaise());
    }

    @RepeatedTest(3)
    void concurrentWithdrawalsNeverOverspendOrCreateMoney() throws Exception {
        Wallet source = walletService.createWallet();
        Wallet destination = walletService.createWallet();
        int workerCount = 20;
        int availableTransfers = 10;
        long amountPaise = 1_000;
        walletService.deposit(source.id(), availableTransfers * amountPaise);

        CountDownLatch ready = new CountDownLatch(workerCount);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(workerCount);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int index = 0; index < workerCount; index++) {
                results.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Concurrent transfer start timed out");
                    }
                    try {
                        walletService.transfer(source.id(), destination.id(), amountPaise);
                        return true;
                    } catch (WalletService.InsufficientBalanceException expected) {
                        return false;
                    }
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS), "Workers did not reach the start gate");
            start.countDown();

            long successfulTransfers = results.stream()
                    .filter(result -> getWithin(result, Duration.ofSeconds(30)))
                    .count();
            assertEquals(availableTransfers, successfulTransfers);
            assertEquals(0, walletService.getWallet(source.id()).balancePaise());
            assertEquals(availableTransfers * amountPaise, walletService.getWallet(destination.id()).balancePaise());
            assertEquals(availableTransfers + 1, walletTransactionRepository.count());
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    @RepeatedTest(3)
    void opposingTransfersCompleteWithoutDeadlockAndPreserveTotal() throws Exception {
        Wallet first = walletService.createWallet();
        Wallet second = walletService.createWallet();
        walletService.deposit(first.id(), 10_000);
        walletService.deposit(second.id(), 10_000);
        int transfersPerWorker = 40;
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> forward = executor.submit(() -> runOpposingTransfers(
                    ready, start, first.id(), second.id(), transfersPerWorker));
            Future<?> reverse = executor.submit(() -> runOpposingTransfers(
                    ready, start, second.id(), first.id(), transfersPerWorker));
            assertTrue(ready.await(10, TimeUnit.SECONDS), "Workers did not reach the start gate");
            start.countDown();
            forward.get(30, TimeUnit.SECONDS);
            reverse.get(30, TimeUnit.SECONDS);

            assertEquals(10_000, walletService.getWallet(first.id()).balancePaise());
            assertEquals(10_000, walletService.getWallet(second.id()).balancePaise());
            assertEquals(transfersPerWorker * 2L, walletTransactionRepository.countByType(WalletTransactionType.TRANSFER));
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void httpTransferKeepsExistingResponseAndValidationBehavior() throws Exception {
        AuthService.AuthResponse user=registerUser("transfer-http-"+java.util.UUID.randomUUID()+"@example.test");
        String sourceId = idFrom(mockMvc.perform(post("/api/wallets").header("Authorization",bearer(user))).andReturn().getResponse().getContentAsString());
        String destinationId = idFrom(mockMvc.perform(post("/api/wallets").header("Authorization",bearer(user))).andReturn().getResponse().getContentAsString());

        mockMvc.perform(post("/api/wallets/{id}/deposits", sourceId).header("Authorization",bearer(user))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amountPaise\":1000}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/wallets/transfers").header("Authorization",bearer(user)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromWalletId\":\"" + sourceId + "\",\"toWalletId\":\""
                                + destinationId + "\",\"amountPaise\":300}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from.balancePaise").value(700))
                .andExpect(jsonPath("$.to.balancePaise").value(300));
        mockMvc.perform(post("/api/wallets/transfers").header("Authorization",bearer(user)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromWalletId\":\"" + sourceId + "\",\"toWalletId\":\""
                                + destinationId + "\",\"amountPaise\":701}"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/wallets/transfers").header("Authorization",bearer(user)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromWalletId\":\"" + sourceId + "\",\"toWalletId\":\""
                                + sourceId + "\",\"amountPaise\":1}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void idempotencyReplaysTheSameDepositAndRejectsKeyReuseWithDifferentPayload() {
        Wallet wallet = walletService.createWallet();
        Wallet first = walletService.deposit(wallet.id(), 75, "provider-1", "deposit-key-1");
        Wallet replay = walletService.deposit(wallet.id(), 75, "provider-1", "deposit-key-1");
        assertEquals(first, replay);
        assertEquals(75, walletService.getWallet(wallet.id()).balancePaise());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM wallet_transactions", Integer.class));
        assertThrows(IdempotencyStore.IdempotencyConflictException.class,
                () -> walletService.deposit(wallet.id(), 76, "provider-1", "deposit-key-1"));
        assertEquals(75, walletService.getWallet(wallet.id()).balancePaise());
    }

    @Test
    void concurrentSameIdempotencyKeyCreatesOneWalletAndReplaysItsResponse() throws Exception {
        int count = 12;
        CountDownLatch ready = new CountDownLatch(count), start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(count);
        try {
            List<Future<Wallet>> requests = new ArrayList<>();
            for (int i=0;i<count;i++) requests.add(executor.submit(() -> {
                ready.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("start timeout");
                return walletService.createWallet("concurrent-create-key");
            }));
            assertTrue(ready.await(10, TimeUnit.SECONDS)); start.countDown();
            List<Wallet> responses = requests.stream().map(f -> getWalletWithin(f)).toList();
            assertTrue(responses.stream().allMatch(responses.get(0)::equals));
            assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM wallet_accounts", Integer.class));
            assertEquals(1, jdbcTemplate.queryForObject("SELECT count(*) FROM idempotency_records", Integer.class));
        } finally { start.countDown(); executor.shutdownNow(); }
    }

    @Test
    void everyFinancialTransactionHasExactlyOneBalancedDebitAndCredit() {
        Wallet from = walletService.createWallet(), to = walletService.createWallet();
        walletService.deposit(from.id(), 900, "deposit-ref", null);
        walletService.transfer(from.id(), to.id(), 250, "transfer-ref", null);
        assertEquals(2, jdbcTemplate.queryForObject("SELECT count(*) FROM wallet_transactions", Integer.class));
        assertEquals(4, jdbcTemplate.queryForObject("SELECT count(*) FROM ledger_entries", Integer.class));
        assertEquals(0, jdbcTemplate.queryForObject("""
                SELECT count(*) FROM (SELECT ledger_transaction_id FROM ledger_entries GROUP BY ledger_transaction_id
                HAVING count(*)<>2 OR count(*) FILTER(WHERE entry_type='DEBIT')<>1
                   OR count(*) FILTER(WHERE entry_type='CREDIT')<>1
                   OR sum(amount_paise) FILTER(WHERE entry_type='DEBIT') <> sum(amount_paise) FILTER(WHERE entry_type='CREDIT')) bad
                """, Integer.class));
        assertEquals(650, walletService.getWallet(from.id()).balancePaise());
        assertEquals(250, walletService.getWallet(to.id()).balancePaise());
        assertEquals(900, walletService.getWallet(from.id()).balancePaise()+walletService.getWallet(to.id()).balancePaise());
    }

    @Test
    void reconciliationReportsMatchesAndDetectsControlledBalanceDiscrepancy() {
        Wallet wallet = walletService.createWallet();
        walletService.deposit(wallet.id(), 123, "settlement-123", null);
        ReconciliationService reconciler = applicationContext.getBean(ReconciliationService.class);
        LocalDate today = LocalDate.now(java.time.ZoneOffset.UTC);
        ReconciliationService.Report matched = reconciler.reconcile(new ReconciliationService.Request("demo", today,
                List.of(new ReconciliationService.StatementEntry("settlement-123", "DEPOSIT", 123))));
        assertEquals("MATCHED", matched.status());
        assertEquals(1, matched.matchedItems());
        jdbcTemplate.update("UPDATE wallet_accounts SET balance_paise=balance_paise+1 WHERE id=?", java.util.UUID.fromString(wallet.id()));
        ReconciliationService.Report discrepancy = reconciler.reconcile(new ReconciliationService.Request("demo", today, List.of()));
        assertEquals("DISCREPANCIES", discrepancy.status());
        assertTrue(discrepancy.discrepancyCount() >= 1);
        assertTrue(reconciler.discrepancies(discrepancy.id(),0,20).stream()
                .anyMatch(d -> d.type().equals("BALANCE_LEDGER_MISMATCH")));
    }

    @Test
    void historyIsPaginatedAndContainsProviderReferences() {
        Wallet wallet = walletService.createWallet();
        walletService.deposit(wallet.id(), 10, "hist-1", null);
        walletService.deposit(wallet.id(), 20, "hist-2", null);
        var firstPage = transactionsPage(wallet.id());
        assertEquals(2, firstPage.getTotalElements());
        assertEquals(1, firstPage.getSize());
        assertNotNull(firstPage.getContent().get(0).providerReference());
    }

    @Test
    void paymentFailureAndTimeoutDoNotSettleInvoiceOrCreateLedgerEntries() {
        BillingFixture fixture=billingFixture();
        BillingService.PaymentView failed=billingService.initiatePayment(fixture.invoice.id(),MockPaymentProvider.Outcome.FAILURE,"pay-fail-key");
        assertEquals("FAILED",failed.status());
        assertEquals("ISSUED",billingService.invoice(fixture.invoice.id()).status());
        BillingService.PaymentView pending=billingService.initiatePayment(fixture.invoice.id(),MockPaymentProvider.Outcome.TIMEOUT,"pay-timeout-key");
        assertEquals("PENDING",pending.status());
        assertEquals(0,walletService.getWallet(fixture.wallet.id()).balancePaise());
        assertEquals(0,jdbcTemplate.queryForObject("SELECT count(*) FROM wallet_transactions",Integer.class));
        BillingService.InvoiceView cancelled=billingService.createInvoice(fixture.customer.id(),
                new BillingService.NewInvoice(100,"Cancelled example",LocalDate.now().plusDays(3)),null);
        assertEquals("CANCELLED",billingService.cancelInvoice(cancelled.id()).status());
        assertThrows(BillingService.BillingConflictException.class,()->billingService.initiatePayment(
                cancelled.id(),MockPaymentProvider.Outcome.SUCCESS,"cancelled-invoice-payment"));
    }

    @Test
    void providerSuccessSurvivesLocalRollbackAndSameIdempotencyKeyRecoversExactlyOnce() {
        BillingFixture fixture=billingFixture();
        mockPaymentProvider.failNextLocalPersistenceAfterProviderSuccess();
        assertThrows(MockPaymentProvider.SimulatedLocalPersistenceFailure.class,()->billingService.initiatePayment(
                fixture.invoice.id(),MockPaymentProvider.Outcome.SUCCESS,"provider-accepted-local-failed"));
        assertEquals(0,jdbcTemplate.queryForObject("SELECT count(*) FROM payment_attempts",Integer.class));
        assertEquals(1,jdbcTemplate.queryForObject("SELECT count(*) FROM mock_provider_operations WHERE operation_type='PAYMENT'",Integer.class));
        assertEquals(0,walletService.getWallet(fixture.wallet.id()).balancePaise());

        BillingService.PaymentView recovered=billingService.initiatePayment(fixture.invoice.id(),MockPaymentProvider.Outcome.SUCCESS,
                "provider-accepted-local-failed");
        assertEquals("SUCCEEDED",recovered.status());
        assertEquals(1,jdbcTemplate.queryForObject("SELECT count(*) FROM payment_attempts",Integer.class));
        assertEquals(1,jdbcTemplate.queryForObject("SELECT count(*) FROM mock_provider_operations WHERE operation_type='PAYMENT'",Integer.class));
        assertEquals(500,walletService.getWallet(fixture.wallet.id()).balancePaise());
        assertEquals(2,jdbcTemplate.queryForObject("SELECT count(*) FROM ledger_entries",Integer.class));
    }

    @Test
    void webhookDuplicatesAndOutOfOrderEventsNeverSettleTwice() throws Exception {
        BillingFixture fixture=billingFixture();
        BillingService.PaymentView payment=billingService.initiatePayment(fixture.invoice.id(),MockPaymentProvider.Outcome.TIMEOUT,"pay-webhook-key");
        java.time.Instant occurred=java.time.Instant.now();
        PaymentWebhookService.Webhook success=new PaymentWebhookService.Webhook("evt-success-1",payment.providerReference(),null,
                PaymentWebhookService.EventType.PAYMENT_SUCCEEDED,occurred);
        CountDownLatch ready=new CountDownLatch(2),start=new CountDownLatch(1);
        ExecutorService executor=Executors.newFixedThreadPool(2);
        try {
            List<Future<PaymentWebhookService.WebhookResult>> deliveries=new ArrayList<>();
            for(int i=0;i<2;i++) deliveries.add(executor.submit(()->{
                ready.countDown();
                if(!start.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("webhook start timed out");
                return paymentWebhookService.handle(success);
            }));
            assertTrue(ready.await(10,TimeUnit.SECONDS)); start.countDown();
            var first=deliveries.get(0).get(20,TimeUnit.SECONDS);
            var second=deliveries.get(1).get(20,TimeUnit.SECONDS);
            assertNotEquals(first.duplicate(),second.duplicate());
            assertEquals("SUCCEEDED",first.duplicate()?second.paymentStatus():first.paymentStatus());
        } finally { start.countDown(); executor.shutdownNow(); }
        var stale=paymentWebhookService.handle(new PaymentWebhookService.Webhook("evt-old-failure",payment.providerReference(),null,
                PaymentWebhookService.EventType.PAYMENT_FAILED,occurred.minusSeconds(20)));
        assertEquals("IGNORED_STALE",stale.processingStatus());
        assertEquals(500,walletService.getWallet(fixture.wallet.id()).balancePaise());
        assertEquals("PAID",billingService.invoice(fixture.invoice.id()).status());
        assertEquals(1,jdbcTemplate.queryForObject("SELECT count(*) FROM wallet_transactions WHERE transaction_type='DEPOSIT'",Integer.class));
        assertEquals(1,jdbcTemplate.queryForObject("SELECT count(*) FROM payment_webhook_events WHERE processing_status='PROCESSED' AND event_type='PAYMENT_SUCCEEDED'",Integer.class));
    }

    @Test
    void failedAndSuccessfulRefundRetriesAreIdempotentAndKeepLedgerBalanced() {
        BillingFixture fixture=billingFixture();
        BillingService.PaymentView payment=billingService.initiatePayment(fixture.invoice.id(),MockPaymentProvider.Outcome.SUCCESS,"pay-success-key");
        BillingService.NewRefund failedRequest=new BillingService.NewRefund(100,MockPaymentProvider.Outcome.FAILURE);
        BillingService.RefundView failed=billingService.refund(payment.id(),failedRequest,"refund-failed-key");
        assertEquals("FAILED",failed.status());
        assertEquals(failed,billingService.refund(payment.id(),failedRequest,"refund-failed-key"));
        assertEquals(500,walletService.getWallet(fixture.wallet.id()).balancePaise());

        BillingService.NewRefund successfulRequest=new BillingService.NewRefund(200,MockPaymentProvider.Outcome.SUCCESS);
        BillingService.RefundView refunded=billingService.refund(payment.id(),successfulRequest,"refund-success-key");
        assertEquals("REFUNDED",refunded.status());
        assertEquals(refunded,billingService.refund(payment.id(),successfulRequest,"refund-success-key"));
        assertEquals(300,walletService.getWallet(fixture.wallet.id()).balancePaise());
        assertEquals("PARTIALLY_REFUNDED",billingService.invoice(fixture.invoice.id()).status());
        assertEquals(2,jdbcTemplate.queryForObject("SELECT count(*) FROM wallet_transactions",Integer.class));
        assertEquals(0,jdbcTemplate.queryForObject("""
                SELECT count(*) FROM (SELECT ledger_transaction_id FROM ledger_entries GROUP BY ledger_transaction_id
                HAVING count(*)<>2 OR count(*) FILTER(WHERE entry_type='DEBIT')<>1
                   OR count(*) FILTER(WHERE entry_type='CREDIT')<>1
                   OR sum(amount_paise) FILTER(WHERE entry_type='DEBIT')<>sum(amount_paise) FILTER(WHERE entry_type='CREDIT')) broken
                """,Integer.class));
        BillingService.NewRefund timedOutRequest=new BillingService.NewRefund(50,MockPaymentProvider.Outcome.TIMEOUT);
        BillingService.RefundView timedOut=billingService.refund(payment.id(),timedOutRequest,"refund-timeout-key");
        assertEquals("PENDING",timedOut.status());
        mockPaymentProvider.resolveRefund(timedOut.providerReference(),MockPaymentProvider.Outcome.SUCCESS);
        assertEquals(1,paymentReconciliationJob.reconcilePending(java.time.Instant.now().plusSeconds(5)));
        assertEquals("REFUNDED",billingService.refundView(timedOut.id()).status());
        assertEquals(250,walletService.getWallet(fixture.wallet.id()).balancePaise());
    }

    @Test
    void scheduledReconciliationResolvesTimedOutPaymentFromMockProvider() {
        BillingFixture fixture=billingFixture();
        BillingService.PaymentView pending=billingService.initiatePayment(fixture.invoice.id(),MockPaymentProvider.Outcome.TIMEOUT,"scheduled-payment-key");
        mockPaymentProvider.resolvePayment(pending.providerReference(),MockPaymentProvider.Outcome.SUCCESS);
        assertEquals(1,paymentReconciliationJob.reconcilePending(java.time.Instant.now().plusSeconds(5)));
        assertEquals("SUCCEEDED",billingService.payment(pending.id()).status());
        assertEquals("PAID",billingService.invoice(fixture.invoice.id()).status());
        assertEquals(500,walletService.getWallet(fixture.wallet.id()).balancePaise());
    }

    @Test
    void uncertainPaymentOutcomeIsPersistedRetriedWithBackoffAndSettledExactlyOnce() {
        BillingFixture fixture=billingFixture();
        BillingService.PaymentView pending=billingService.initiatePayment(fixture.invoice.id(),MockPaymentProvider.Outcome.TIMEOUT,"persistent-reconciliation-key");

        assertEquals(0,paymentReconciliationJob.reconcilePending(java.time.Instant.now().plusSeconds(5)));
        UUID taskId=jdbcTemplate.queryForObject("SELECT task_id FROM payment_reconciliation_tasks WHERE operation_type='PAYMENT' AND operation_id=?",UUID.class,pending.id());
        assertEquals(1,jdbcTemplate.queryForObject("SELECT attempt_count FROM payment_reconciliation_tasks WHERE task_id=?",Integer.class,taskId));
        assertEquals("PENDING",jdbcTemplate.queryForObject("SELECT status FROM payment_reconciliation_tasks WHERE task_id=?",String.class,taskId));
        assertTrue(jdbcTemplate.queryForObject("""
                SELECT next_attempt_at >= last_attempt_at + INTERVAL '5 seconds'
                   AND next_attempt_at <= last_attempt_at + INTERVAL '6 seconds'
                FROM payment_reconciliation_tasks WHERE task_id=?
                """,Boolean.class,taskId));
        assertEquals(0,walletService.getWallet(fixture.wallet.id()).balancePaise());

        mockPaymentProvider.resolvePayment(pending.providerReference(),MockPaymentProvider.Outcome.SUCCESS);
        jdbcTemplate.update("UPDATE payment_reconciliation_tasks SET next_attempt_at=CURRENT_TIMESTAMP WHERE task_id=?",taskId);
        assertEquals(1,paymentReconciliationJob.reconcilePending(java.time.Instant.now().plusSeconds(5)));
        assertEquals("RESOLVED",jdbcTemplate.queryForObject("SELECT status FROM payment_reconciliation_tasks WHERE task_id=?",String.class,taskId));
        assertEquals(2,jdbcTemplate.queryForObject("SELECT attempt_count FROM payment_reconciliation_tasks WHERE task_id=?",Integer.class,taskId));
        assertTrue(jdbcTemplate.queryForObject("SELECT last_fencing_token > 0 FROM payment_reconciliation_tasks WHERE task_id=?",Boolean.class,taskId));
        assertEquals("SUCCEEDED",billingService.payment(pending.id()).status());
        assertEquals(500,walletService.getWallet(fixture.wallet.id()).balancePaise());
        assertEquals(1,jdbcTemplate.queryForObject("SELECT count(*) FROM wallet_transactions WHERE transaction_type='DEPOSIT'",Integer.class));
        assertEquals(0,jdbcTemplate.queryForObject("""
                SELECT count(*) FROM (SELECT ledger_transaction_id FROM ledger_entries GROUP BY ledger_transaction_id
                HAVING count(*)<>2 OR sum(amount_paise) FILTER(WHERE entry_type='DEBIT')<>
                       sum(amount_paise) FILTER(WHERE entry_type='CREDIT')) unbalanced
                """,Integer.class));
    }

    @Test
    void unresolvedPaymentStopsAtRetryLimitAndRemainsAvailableForManualReview() {
        BillingFixture fixture=billingFixture();
        BillingService.PaymentView pending=billingService.initiatePayment(fixture.invoice.id(),MockPaymentProvider.Outcome.TIMEOUT,"bounded-reconciliation-key");
        UUID taskId=null;
        for(int attempt=1;attempt<=12;attempt++) {
            if(taskId!=null) jdbcTemplate.update("UPDATE payment_reconciliation_tasks SET next_attempt_at=CURRENT_TIMESTAMP WHERE task_id=?",taskId);
            assertEquals(0,paymentReconciliationJob.reconcilePending(java.time.Instant.now().plusSeconds(5)));
            taskId=jdbcTemplate.queryForObject("SELECT task_id FROM payment_reconciliation_tasks WHERE operation_type='PAYMENT' AND operation_id=?",UUID.class,pending.id());
            assertEquals(attempt,jdbcTemplate.queryForObject("SELECT attempt_count FROM payment_reconciliation_tasks WHERE task_id=?",Integer.class,taskId));
            if(attempt<12) {
                long expectedBackoffSeconds=Math.min(3600,5L << (attempt-1));
                assertTrue(jdbcTemplate.queryForObject("""
                        SELECT next_attempt_at >= last_attempt_at + (? * INTERVAL '1 second')
                        FROM payment_reconciliation_tasks WHERE task_id=?
                        """,Boolean.class,expectedBackoffSeconds,taskId));
            }
        }
        assertEquals("MANUAL_REVIEW",jdbcTemplate.queryForObject("SELECT status FROM payment_reconciliation_tasks WHERE task_id=?",String.class,taskId));
        assertEquals("Provider outcome could not be confirmed",jdbcTemplate.queryForObject("SELECT last_error FROM payment_reconciliation_tasks WHERE task_id=?",String.class,taskId));
        assertEquals("PENDING",billingService.payment(pending.id()).status());
        assertEquals(0,walletService.getWallet(fixture.wallet.id()).balancePaise());
        mockPaymentProvider.resolvePayment(pending.providerReference(),MockPaymentProvider.Outcome.SUCCESS);
        assertEquals(0,paymentReconciliationJob.reconcilePending(java.time.Instant.now().plusSeconds(5)));
        assertEquals("PENDING",billingService.payment(pending.id()).status());
    }

    @Test
    void uncertainRefundOutcomeIsRetriedWithoutDuplicateLedgerEffects() {
        BillingFixture fixture=billingFixture();
        BillingService.PaymentView payment=billingService.initiatePayment(fixture.invoice.id(),MockPaymentProvider.Outcome.SUCCESS,"refund-reconciliation-payment");
        BillingService.RefundView refund=billingService.refund(payment.id(),
                new BillingService.NewRefund(100,MockPaymentProvider.Outcome.TIMEOUT),"persistent-refund-reconciliation-key");
        assertEquals(0,paymentReconciliationJob.reconcilePending(java.time.Instant.now().plusSeconds(5)));
        UUID taskId=jdbcTemplate.queryForObject("SELECT task_id FROM payment_reconciliation_tasks WHERE operation_type='REFUND' AND operation_id=?",UUID.class,refund.id());
        assertEquals(1,jdbcTemplate.queryForObject("SELECT attempt_count FROM payment_reconciliation_tasks WHERE task_id=?",Integer.class,taskId));
        assertEquals("PENDING",billingService.refundView(refund.id()).status());

        mockPaymentProvider.resolveRefund(refund.providerReference(),MockPaymentProvider.Outcome.SUCCESS);
        jdbcTemplate.update("UPDATE payment_reconciliation_tasks SET next_attempt_at=CURRENT_TIMESTAMP WHERE task_id=?",taskId);
        assertEquals(1,paymentReconciliationJob.reconcilePending(java.time.Instant.now().plusSeconds(5)));
        assertEquals("RESOLVED",jdbcTemplate.queryForObject("SELECT status FROM payment_reconciliation_tasks WHERE task_id=?",String.class,taskId));
        assertEquals("REFUNDED",billingService.refundView(refund.id()).status());
        assertEquals(400,walletService.getWallet(fixture.wallet.id()).balancePaise());
        assertEquals(2,jdbcTemplate.queryForObject("SELECT count(*) FROM wallet_transactions",Integer.class));
        assertEquals(4,jdbcTemplate.queryForObject("SELECT count(*) FROM ledger_entries",Integer.class));
    }

    @Test
    void billingAndPaymentEndpointsCreateAndSettleInvoiceOverHttp() throws Exception {
        String registerJson=mockMvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Example Customer\",\"email\":\"phase4-example@example.test\",\"password\":\"valid-strong-password-42\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        com.fasterxml.jackson.databind.JsonNode registered=new com.fasterxml.jackson.databind.ObjectMapper().readTree(registerJson);
        String walletId=registered.get("walletId").asText();
        String customerId=registered.get("customerId").asText();
        String authHeader="Bearer "+registered.get("accessToken").asText();
        String invoiceJson=mockMvc.perform(post("/api/customers/{id}/invoices",customerId)
                        .header("Authorization",authHeader)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amountPaise\":500,\"description\":\"Demo invoice\",\"dueDate\":\""+java.time.LocalDate.now().plusDays(5)+"\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String invoiceId=idFrom(invoiceJson);
        String paymentJson=mockMvc.perform(post("/api/invoices/{id}/payments",invoiceId)
                        .header("Authorization",authHeader).header("Idempotency-Key","http-payment-key").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"SUCCESS\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andReturn().getResponse().getContentAsString();
        assertNotNull(idFrom(paymentJson));
        assertEquals(500,walletService.getWallet(walletId).balancePaise());
        assertEquals("PAID",billingService.invoice(java.util.UUID.fromString(invoiceId)).status());
    }

    @Test
    void jwtPasswordHashingAndOwnershipAreEnforcedOverHttp() throws Exception {
        AuthService.AuthResponse first=registerUser("security-one-"+java.util.UUID.randomUUID()+"@example.test");
        AuthService.AuthResponse second=registerUser("security-two-"+java.util.UUID.randomUUID()+"@example.test");
        assertTrue(passwordEncoder.matches("correct-horse-battery-staple",jdbcTemplate.queryForObject(
                "SELECT password_hash FROM app_users WHERE id=?",String.class,first.userId())));
        assertNotEquals("correct-horse-battery-staple",jdbcTemplate.queryForObject(
                "SELECT password_hash FROM app_users WHERE id=?",String.class,first.userId()));
        mockMvc.perform(get("/api/wallets/{id}",first.walletId())).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/wallets/{id}",first.walletId()).header("Authorization",bearer(first)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/wallets/{id}",first.walletId()).header("Authorization",bearer(second)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/customers/{id}/invoices",first.customerId()).header("Authorization",bearer(second))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amountPaise\":10,\"description\":\"x\",\"dueDate\":\""+LocalDate.now().plusDays(1)+"\"}"))
                .andExpect(status().isForbidden());
        String customerBody="{\"displayName\":\"Admin assigned\",\"email\":\"admin-created-"+java.util.UUID.randomUUID()+"@example.test\",\"walletId\":\""+first.walletId()+"\"}";
        mockMvc.perform(post("/api/customers").header("Authorization",bearer(first)).contentType(MediaType.APPLICATION_JSON).content(customerBody))
                .andExpect(status().isForbidden());
        String adminToken="Bearer "+tokenService.issue(new AppPrincipal(java.util.UUID.randomUUID(),"admin@example.test","ADMIN")).value();
        mockMvc.perform(post("/api/customers").header("Authorization",adminToken).contentType(MediaType.APPLICATION_JSON).content(customerBody))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\""+first.email()+"\",\"password\":\"wrong-password\"}"))
                .andExpect(status().isUnauthorized());
        assertEquals(first.userId(),tokenService.verify(first.accessToken()).userId());
    }

    @Test
    void hmacWebhookRejectsTamperingAndReplayAndAcceptsOneValidEvent() throws Exception {
        BillingFixture fixture=billingFixture();
        BillingService.PaymentView payment=billingService.initiatePayment(fixture.invoice.id(),MockPaymentProvider.Outcome.TIMEOUT,"signed-payment");
        long timestamp=java.time.Instant.now().getEpochSecond();
        PaymentWebhookController.WebhookRequest event=new PaymentWebhookController.WebhookRequest("signed-event",payment.providerReference(),null,
                PaymentWebhookService.EventType.PAYMENT_SUCCEEDED,java.time.Instant.now());
        String body="{\"eventId\":\"signed-event\",\"paymentReference\":\""+payment.providerReference()+"\",\"type\":\"PAYMENT_SUCCEEDED\",\"occurredAt\":\""+event.occurredAt()+"\"}";
        String signature=webhookSignatureService.sign(event,timestamp);
        mockMvc.perform(post("/api/webhooks/mock-payments").header("X-Wallet-Timestamp",timestamp).header("X-Wallet-Signature",signature)
                        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        mockMvc.perform(post("/api/webhooks/mock-payments").header("X-Wallet-Timestamp",timestamp).header("X-Wallet-Signature",signature)
                        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(true));
        mockMvc.perform(post("/api/webhooks/mock-payments").header("X-Wallet-Timestamp",timestamp).header("X-Wallet-Signature","00")
                        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        long stale=timestamp-600;String staleSignature=webhookSignatureService.sign(event,stale);
        mockMvc.perform(post("/api/webhooks/mock-payments").header("X-Wallet-Timestamp",stale).header("X-Wallet-Signature",staleSignature)
                        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        assertEquals(500,walletService.getWallet(fixture.wallet.id()).balancePaise());
        assertEquals(1,jdbcTemplate.queryForObject("SELECT count(*) FROM wallet_transactions",Integer.class));
    }

    @Test
    void loginRateLimitAndDurableProviderStateWork() {
        String client="rate-test-"+java.util.UUID.randomUUID();
        for(int i=0;i<10;i++)assertTrue(loginRateLimiter.allow(client));
        assertFalse(loginRateLimiter.allow(client));
        BillingFixture fixture=billingFixture();
        BillingService.PaymentView pending=billingService.initiatePayment(fixture.invoice.id(),MockPaymentProvider.Outcome.TIMEOUT,"durable-provider-ref");
        assertEquals(MockPaymentProvider.Outcome.TIMEOUT,mockPaymentProvider.lookupPayment(pending.providerReference()));
        mockPaymentProvider.resolvePayment(pending.providerReference(),MockPaymentProvider.Outcome.SUCCESS);
        assertEquals(MockPaymentProvider.Outcome.SUCCESS,new MockPaymentProvider(jdbcTemplate).lookupPayment(pending.providerReference()));
    }

    @RepeatedTest(3)
    void outboxRetriesAfterFailureAndDatabaseLeaseAllowsOnlyOneInstance() throws Exception {
        java.util.UUID event=outboxService.record(java.util.UUID.randomUUID(),"TEST_EVENT",java.util.Map.of("value",1));
        localOutboxPublisher.failNextPublish();
        assertEquals(0,outboxRelay.processBatch());
        assertEquals(1,jdbcTemplate.queryForObject("SELECT attempt_count FROM outbox_events WHERE event_id=?",Integer.class,event));
        assertTrue(jdbcTemplate.queryForObject("SELECT next_attempt_at>CURRENT_TIMESTAMP FROM outbox_events WHERE event_id=?",Boolean.class,event));
        assertNull(jdbcTemplate.queryForObject("SELECT published_at FROM outbox_events WHERE event_id=?",java.sql.Timestamp.class,event));
        jdbcTemplate.update("UPDATE outbox_events SET next_attempt_at=CURRENT_TIMESTAMP WHERE event_id=?",event);
        assertEquals(1,outboxRelay.processBatch());
        assertNotNull(jdbcTemplate.queryForObject("SELECT published_at FROM outbox_events WHERE event_id=?",java.sql.Timestamp.class,event));
        assertEquals(1,jdbcTemplate.queryForObject("SELECT count(*) FROM local_event_deliveries WHERE event_id=?",Integer.class,event));

        String lease="lease-"+java.util.UUID.randomUUID();java.util.UUID ownerOne=java.util.UUID.randomUUID(),ownerTwo=java.util.UUID.randomUUID();
        CountDownLatch ready=new CountDownLatch(2),start=new CountDownLatch(1);ExecutorService pool=Executors.newFixedThreadPool(2);
        try{
            Future<Boolean> a=pool.submit(()->{ready.countDown();start.await();return databaseLeaseService.acquire(lease,ownerOne,60);});
            Future<Boolean> b=pool.submit(()->{ready.countDown();start.await();return databaseLeaseService.acquire(lease,ownerTwo,60);});
            assertTrue(ready.await(5,TimeUnit.SECONDS));start.countDown();
            assertNotEquals(a.get(10,TimeUnit.SECONDS),b.get(10,TimeUnit.SECONDS));
        }finally{start.countDown();pool.shutdownNow();}
    }

    @Test
    void leaseRenewalAndFencingPreventAnExpiredOwnerFromReleasingOrUsingNewLease() {
        String leaseName="fenced-lease-"+java.util.UUID.randomUUID();
        java.util.UUID firstOwner=java.util.UUID.randomUUID(),secondOwner=java.util.UUID.randomUUID();
        DatabaseLeaseService.Lease first=databaseLeaseService.acquireLease(leaseName,firstOwner,30).orElseThrow();
        assertTrue(databaseLeaseService.renew(first));
        assertTrue(jdbcTemplate.queryForObject("SELECT lease_until>CURRENT_TIMESTAMP+INTERVAL '20 seconds' FROM payment_reconciliation_leases WHERE lease_name=?",Boolean.class,leaseName));

        jdbcTemplate.update("UPDATE payment_reconciliation_leases SET lease_until=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE lease_name=?",leaseName);
        DatabaseLeaseService.Lease second=databaseLeaseService.acquireLease(leaseName,secondOwner,30).orElseThrow();
        assertTrue(second.fencingToken()>first.fencingToken());
        assertFalse(databaseLeaseService.renew(first));
        assertFalse(databaseLeaseService.release(first));
        assertFalse(Boolean.TRUE.equals(new TransactionTemplate(transactionManager).execute(status->databaseLeaseService.lockIfCurrent(first))));
        assertFalse(databaseLeaseService.acquireLease(leaseName,java.util.UUID.randomUUID(),30).isPresent());
        assertTrue(Boolean.TRUE.equals(new TransactionTemplate(transactionManager).execute(status->databaseLeaseService.lockIfCurrent(second))));
        assertTrue(databaseLeaseService.release(second));
        DatabaseLeaseService.Lease third=databaseLeaseService.acquireLease(leaseName,firstOwner,30).orElseThrow();
        assertTrue(third.fencingToken()>second.fencingToken());
        assertTrue(databaseLeaseService.release(third));
    }

    @Test
    void databaseEventConsumerDeduplicatesAndRejectsEventIdPayloadReuse(){
        java.util.UUID id=outboxService.record(java.util.UUID.randomUUID(),"TEST_EVENT",java.util.Map.of("type","TRANSFERRED"));
        assertTrue(eventReceipts.consume(id,"{\"type\":\"TRANSFERRED\"}"));
        assertFalse(eventReceipts.consume(id,"{\"type\":\"TRANSFERRED\"}"));
        assertEquals(1,jdbcTemplate.queryForObject("SELECT count(*) FROM event_consumer_receipts WHERE event_id=?",Integer.class,id));
        assertThrows(IdempotentEventReceiptService.EventPayloadConflictException.class,
                ()->eventReceipts.consume(id,"{\"type\":\"REFUNDED\"}"));
    }

    @Test
    void apiDocumentationHealthAndMetricsEndpointsRespectAccessPolicy() throws Exception {
        mockMvc.perform(get("/actuator/health").header("X-Correlation-ID","trace-test-42"))
                .andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Correlation-ID","trace-test-42"));
        mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andExpect(jsonPath("$.info.title").value("Wallet Billing and Reconciliation API"));
        mockMvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        String admin="Bearer "+tokenService.issue(new AppPrincipal(java.util.UUID.randomUUID(),"metrics-admin@example.test","ADMIN")).value();
        mockMvc.perform(get("/actuator/prometheus").header("Authorization",admin)).andExpect(status().isOk());
    }

    @RepeatedTest(3)
    void optimisticVersionDetectsLostUpdateWhilePessimisticDepositsSerialize() throws Exception {
        Wallet optimistic=walletService.createWallet();
        CountDownLatch loaded=new CountDownLatch(2),release=new CountDownLatch(1);
        ExecutorService workers=Executors.newFixedThreadPool(2);
        try{
            List<Future<Boolean>> updates=new ArrayList<>();
            for(int i=0;i<2;i++)updates.add(workers.submit(()->{
                try{return new TransactionTemplate(transactionManager).execute(status->{
                    WalletAccount entity=walletAccountRepository.findById(java.util.UUID.fromString(optimistic.id())).orElseThrow();
                    entity.setBalancePaise(entity.getBalancePaise()+1);loaded.countDown();
                    try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("optimistic race gate timed out");}
                    catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                    return walletAccountRepository.saveAndFlush(entity).getBalancePaise()==1;
                });}catch(org.springframework.orm.ObjectOptimisticLockingFailureException expected){return false;}
            }));
            assertTrue(loaded.await(10,TimeUnit.SECONDS));release.countDown();
            long successes=updates.stream().filter(f->getWithin(f,Duration.ofSeconds(20))).count();
            assertEquals(1,successes);assertEquals(1,walletService.getWallet(optimistic.id()).balancePaise());
        }finally{release.countDown();workers.shutdownNow();}

        Wallet pessimistic=walletService.createWallet();CountDownLatch ready=new CountDownLatch(2),start=new CountDownLatch(1);
        ExecutorService deposits=Executors.newFixedThreadPool(2);
        try{
            Future<?> first=deposits.submit(()->{ready.countDown();await(start);walletService.deposit(pessimistic.id(),1);});
            Future<?> second=deposits.submit(()->{ready.countDown();await(start);walletService.deposit(pessimistic.id(),1);});
            assertTrue(ready.await(5,TimeUnit.SECONDS));start.countDown();first.get(20,TimeUnit.SECONDS);second.get(20,TimeUnit.SECONDS);
            assertEquals(2,walletService.getWallet(pessimistic.id()).balancePaise());
            assertEquals(2,jdbcTemplate.queryForObject("SELECT count(*) FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.ledger_account_id WHERE a.wallet_id=?",Integer.class,java.util.UUID.fromString(pessimistic.id())));
        }finally{start.countDown();deposits.shutdownNow();}
    }

    private AuthService.AuthResponse registerUser(String email) {
        return authService.register(new AuthService.RegisterRequest("Integration Customer",email,"correct-horse-battery-staple"));
    }
    private static void await(CountDownLatch latch){try{if(!latch.await(10,TimeUnit.SECONDS))throw new IllegalStateException("concurrency gate timed out");}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}}
    private String bearer(AuthService.AuthResponse user){return "Bearer "+user.accessToken();}

    private void runOpposingTransfers(CountDownLatch ready, CountDownLatch start,
                                      String sourceId, String destinationId, int count) {
        ready.countDown();
        try {
            if (!start.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Opposing transfer start timed out");
            }
            for (int index = 0; index < count; index++) {
                walletService.transfer(sourceId, destinationId, 1);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Opposing transfer was interrupted", exception);
        }
    }

    private boolean getWithin(Future<Boolean> future, Duration timeout) {
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (Exception exception) {
            throw new AssertionError("Concurrent transfer did not complete successfully", exception);
        }
    }

    private String idFrom(String json) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(json).get("id").asText();
        } catch (Exception exception) {
            throw new AssertionError("Could not read wallet id from API response", exception);
        }
    }

    private Wallet getWalletWithin(Future<Wallet> future) {
        try { return future.get(30, TimeUnit.SECONDS); }
        catch (Exception exception) { throw new AssertionError("Idempotent request did not finish", exception); }
    }

    private Page<TransactionHistoryController.HistoryItem> transactionsPage(String id) {
        return historyController.history(java.util.UUID.fromString(id), 0, 1);
    }

    private BillingFixture billingFixture() {
        Wallet wallet=walletService.createWallet();
        BillingService.CustomerView customer=billingService.createCustomer(new BillingService.NewCustomer(
                "Test Customer","customer-"+java.util.UUID.randomUUID()+"@example.test",wallet.id()));
        BillingService.InvoiceView invoice=billingService.createInvoice(customer.id(),new BillingService.NewInvoice(
                500,"Integration test invoice",LocalDate.now().plusDays(7)),null);
        return new BillingFixture(wallet,customer,invoice);
    }

    private record BillingFixture(Wallet wallet,BillingService.CustomerView customer,BillingService.InvoiceView invoice) { }

    private static String requiredTestDatabaseUrl() {
        String url = requiredSetting("WALLET_TEST_DATABASE_URL", "wallet.test.database.url");
        if (!url.startsWith("jdbc:postgresql://")) {
            throw new IllegalStateException("WALLET_TEST_DATABASE_URL must be a local PostgreSQL JDBC URL");
        }
        URI uri = URI.create(url.substring("jdbc:".length()));
        String host = uri.getHost();
        String database = uri.getPath() == null ? "" : uri.getPath().replaceFirst("^/", "");
        if (!("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "::1".equals(host))) {
            throw new IllegalStateException("Wallet integration tests may only connect to local PostgreSQL");
        }
        if (!database.matches("wallet_api_[a-z0-9_]+_test")) {
            throw new IllegalStateException("The PostgreSQL integration database must use a dedicated wallet_api_*_test name");
        }
        return url;
    }

    private static String requiredTestDatabaseUsername() {
        String username = requiredSetting("WALLET_TEST_DATABASE_USERNAME", "wallet.test.database.username");
        if (!username.matches("wallet_api_[a-z0-9_]+_test_role")) {
            throw new IllegalStateException("The PostgreSQL integration suite requires a dedicated wallet_api_*_test_role user");
        }
        return username;
    }

    private static String requiredSetting(String environmentName, String systemPropertyName) {
        String value = setting(environmentName, systemPropertyName);
        if (value == null) {
            throw new IllegalStateException(environmentName + " must be set for the PostgreSQL integration suite");
        }
        return value;
    }

    private static String setting(String environmentName, String systemPropertyName) {
        String value = System.getenv(environmentName);
        if (value == null || value.isBlank()) {
            value = System.getProperty(systemPropertyName);
        }
        return value == null || value.isBlank() ? null : value;
    }
}
