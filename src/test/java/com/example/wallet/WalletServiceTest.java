package com.example.wallet;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class WalletServiceTest {
    private final WalletService service = new WalletService();

    @Test
    void transfersSuccessfully() {
        Wallet source = service.createWallet();
        Wallet destination = service.createWallet();
        service.deposit(source.id(), 1_000);

        WalletService.TransferResult result = service.transfer(source.id(), destination.id(), 350);

        assertEquals(650, result.from().balancePaise());
        assertEquals(350, result.to().balancePaise());
    }

    @Test
    void insufficientBalanceLeavesBothWalletsUnchanged() {
        Wallet source = service.createWallet();
        Wallet destination = service.createWallet();
        service.deposit(source.id(), 100);

        assertThrows(WalletService.InsufficientBalanceException.class,
                () -> service.transfer(source.id(), destination.id(), 101));
        assertEquals(100, service.getWallet(source.id()).balancePaise());
        assertEquals(0, service.getWallet(destination.id()).balancePaise());
    }

    @Test
    void concurrentTransfersNeverCreateOrLoseMoney() throws Exception {
        Wallet source = service.createWallet();
        Wallet destination = service.createWallet();
        int transferCount = 100;
        service.deposit(source.id(), transferCount);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(16);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < transferCount; i++) {
                results.add(executor.submit(() -> {
                    start.await();
                    try {
                        service.transfer(source.id(), destination.id(), 1);
                        return true;
                    } catch (WalletService.InsufficientBalanceException expected) {
                        return false;
                    }
                }));
            }
            start.countDown();
            long successful = 0;
            for (Future<Boolean> result : results) {
                if (result.get()) successful++;
            }
            assertEquals(transferCount, successful);
            assertEquals(0, service.getWallet(source.id()).balancePaise());
            assertEquals(transferCount, service.getWallet(destination.id()).balancePaise());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void rejectsNonPositiveAmountsAndSelfTransfer() {
        Wallet wallet = service.createWallet();
        assertThrows(WalletService.InvalidAmountException.class, () -> service.deposit(wallet.id(), 0));
        assertThrows(WalletService.InvalidAmountException.class, () -> service.transfer(wallet.id(), "other", -1));
        assertThrows(WalletService.SelfTransferException.class, () -> service.transfer(wallet.id(), wallet.id(), 1));
        assertEquals(0, service.getWallet(wallet.id()).balancePaise());
    }

    @Test
    void overflowDoesNotChangeEitherWallet() {
        Wallet source = service.createWallet();
        Wallet destination = service.createWallet();
        service.deposit(source.id(), 1);
        service.deposit(destination.id(), Long.MAX_VALUE);
        assertThrows(ArithmeticException.class, () -> service.transfer(source.id(), destination.id(), 1));
        assertEquals(1, service.getWallet(source.id()).balancePaise());
        assertEquals(Long.MAX_VALUE, service.getWallet(destination.id()).balancePaise());
    }

    @Test
    void unknownWalletIsRejected() {
        assertThrows(WalletService.WalletNotFoundException.class, () -> service.getWallet("missing"));
    }
}
