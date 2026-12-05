package com.example.wallet;

import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class WalletService {
    private final Map<String, Long> balances = new ConcurrentHashMap<>();

    public synchronized Wallet createWallet() {
        String id = UUID.randomUUID().toString();
        balances.put(id, 0L);
        return new Wallet(id, 0L);
    }

    public synchronized Wallet getWallet(String id) {
        return new Wallet(id, requireWallet(id));
    }

    public synchronized Wallet deposit(String id, long amountPaise) {
        requirePositiveAmount(amountPaise);
        long updatedBalance = Math.addExact(requireWallet(id), amountPaise);
        balances.put(id, updatedBalance);
        return new Wallet(id, updatedBalance);
    }

    public synchronized TransferResult transfer(String fromId, String toId, long amountPaise) {
        requirePositiveAmount(amountPaise);
        long fromBalance = requireWallet(fromId);
        long toBalance = requireWallet(toId);
        if (fromId.equals(toId)) {
            throw new SelfTransferException();
        }

        if (fromBalance < amountPaise) {
            throw new InsufficientBalanceException();
        }

        // Calculate both values before either write, so validation and overflow failures leave both unchanged.
        long updatedFromBalance = fromBalance - amountPaise;
        long updatedToBalance = Math.addExact(toBalance, amountPaise);
        balances.put(fromId, updatedFromBalance);
        balances.put(toId, updatedToBalance);
        return new TransferResult(new Wallet(fromId, updatedFromBalance), new Wallet(toId, updatedToBalance));
    }

    private long requireWallet(String id) {
        Long balance = balances.get(id);
        if (balance == null) {
            throw new WalletNotFoundException(id);
        }
        return balance;
    }

    private void requirePositiveAmount(long amountPaise) {
        if (amountPaise <= 0) {
            throw new InvalidAmountException();
        }
    }

    public record TransferResult(Wallet from, Wallet to) { }

    public static class WalletNotFoundException extends RuntimeException {
        public WalletNotFoundException(String id) { super("Wallet not found: " + id); }
    }
    public static class InvalidAmountException extends RuntimeException {
        public InvalidAmountException() { super("Amount must be greater than zero paise"); }
    }
    public static class InsufficientBalanceException extends RuntimeException {
        public InsufficientBalanceException() { super("Insufficient balance"); }
    }
    public static class SelfTransferException extends RuntimeException {
        public SelfTransferException() { super("A wallet cannot transfer to itself"); }
    }
}
