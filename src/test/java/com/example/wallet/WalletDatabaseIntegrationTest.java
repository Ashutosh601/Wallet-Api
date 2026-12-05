package com.example.wallet;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockReset;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class WalletDatabaseIntegrationTest {
    private static final String EXTERNAL_DATABASE_URL = setting("WALLET_TEST_DATABASE_URL", "wallet.test.database.url");
    private static final String EXTERNAL_DATABASE_USERNAME = setting("WALLET_TEST_DATABASE_USERNAME", "wallet.test.database.username");
    private static final String EXTERNAL_DATABASE_PASSWORD = setting("WALLET_TEST_DATABASE_PASSWORD", "wallet.test.database.password");
    private static final PostgreSQLContainer POSTGRES = startContainerWhenNoExternalDatabaseIsConfigured();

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

    @MockitoSpyBean(reset = MockReset.AFTER)
    private WalletTransactionRepository transactionRepositorySpy;

    @DynamicPropertySource
    static void registerDatabaseProperties(DynamicPropertyRegistry registry) {
        if (EXTERNAL_DATABASE_URL != null) {
            registry.add("spring.datasource.url", () -> EXTERNAL_DATABASE_URL);
            registry.add("spring.datasource.username", () -> EXTERNAL_DATABASE_USERNAME);
            registry.add("spring.datasource.password", () -> EXTERNAL_DATABASE_PASSWORD);
        } else {
            registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
            registry.add("spring.datasource.username", POSTGRES::getUsername);
            registry.add("spring.datasource.password", POSTGRES::getPassword);
        }
    }

    @AfterAll
    static void stopContainer() {
        if (POSTGRES != null) {
            POSTGRES.stop();
        }
    }

    @BeforeEach
    void clearDatabase() {
        walletTransactionRepository.deleteAllInBatch();
        walletAccountRepository.deleteAllInBatch();
    }

    @Test
    void createsWalletsDepositsAndReturnsBalancesOverHttp() throws Exception {
        String firstJson = mockMvc.perform(post("/api/wallets"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.balancePaise").value(0))
                .andReturn().getResponse().getContentAsString();
        String firstId = idFrom(firstJson);

        mockMvc.perform(post("/api/wallets/{id}/deposits", firstId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amountPaise\":250}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(250));
        mockMvc.perform(get("/api/wallets/{id}", firstId))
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
    void ledgerFailureRollsBackBothBalanceUpdates() {
        Wallet source = walletService.createWallet();
        Wallet destination = walletService.createWallet();
        walletService.deposit(source.id(), 500);
        long transactionCount = walletTransactionRepository.count();
        doThrow(new DataIntegrityViolationException("simulated ledger insert failure"))
                .when(transactionRepositorySpy).save(any(WalletTransaction.class));

        try {
            assertThrows(DataIntegrityViolationException.class,
                    () -> walletService.transfer(source.id(), destination.id(), 200));
        } finally {
            reset(transactionRepositorySpy);
        }

        assertEquals(500, walletService.getWallet(source.id()).balancePaise());
        assertEquals(0, walletService.getWallet(destination.id()).balancePaise());
        assertEquals(transactionCount, walletTransactionRepository.count());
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

    @Test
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

    @Test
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
        String sourceId = idFrom(mockMvc.perform(post("/api/wallets")).andReturn().getResponse().getContentAsString());
        String destinationId = idFrom(mockMvc.perform(post("/api/wallets")).andReturn().getResponse().getContentAsString());

        mockMvc.perform(post("/api/wallets/{id}/deposits", sourceId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amountPaise\":1000}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/wallets/transfers").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromWalletId\":\"" + sourceId + "\",\"toWalletId\":\""
                                + destinationId + "\",\"amountPaise\":300}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from.balancePaise").value(700))
                .andExpect(jsonPath("$.to.balancePaise").value(300));
        mockMvc.perform(post("/api/wallets/transfers").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromWalletId\":\"" + sourceId + "\",\"toWalletId\":\""
                                + destinationId + "\",\"amountPaise\":701}"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/wallets/transfers").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromWalletId\":\"" + sourceId + "\",\"toWalletId\":\""
                                + sourceId + "\",\"amountPaise\":1}"))
                .andExpect(status().isBadRequest());
    }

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

    private static PostgreSQLContainer startContainerWhenNoExternalDatabaseIsConfigured() {
        if (EXTERNAL_DATABASE_URL != null) {
            return null;
        }
        PostgreSQLContainer container = new PostgreSQLContainer("postgres:17.9-alpine");
        container.start();
        return container;
    }

    private static String setting(String environmentName, String systemPropertyName) {
        String value = System.getenv(environmentName);
        if (value == null || value.isBlank()) {
            value = System.getProperty(systemPropertyName);
        }
        return value == null || value.isBlank() ? null : value;
    }
}
