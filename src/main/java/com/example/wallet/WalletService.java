package com.example.wallet;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class WalletService {
    private final WalletAccountRepository walletAccountRepository;
    private final WalletTransactionRepository walletTransactionRepository;

    public WalletService(WalletAccountRepository walletAccountRepository,
                         WalletTransactionRepository walletTransactionRepository) {
        this.walletAccountRepository = walletAccountRepository;
        this.walletTransactionRepository = walletTransactionRepository;
    }

    @Transactional
    public Wallet createWallet() {
        WalletAccount account = walletAccountRepository.save(new WalletAccount(UUID.randomUUID()));
        return toWallet(account);
    }

    @Transactional(readOnly = true)
    public Wallet getWallet(String id) {
        WalletAccount account = findWallet(parseId(id));
        return toWallet(account);
    }

    @Transactional
    public Wallet deposit(String id, long amountPaise) {
        requirePositiveAmount(amountPaise);
        WalletAccount account = lockWallet(parseId(id));
        long updatedBalance = Math.addExact(account.getBalancePaise(), amountPaise);
        account.setBalancePaise(updatedBalance);
        walletAccountRepository.save(account);
        walletTransactionRepository.save(WalletTransaction.deposit(account, amountPaise));
        return toWallet(account);
    }

    @Transactional
    public TransferResult transfer(String fromId, String toId, long amountPaise) {
        requirePositiveAmount(amountPaise);
        UUID sourceId = parseId(fromId);
        UUID destinationId = parseId(toId);

        if (sourceId.equals(destinationId)) {
            lockWallet(sourceId);
            throw new SelfTransferException();
        }

        // Lock each row separately in the same UUID order, independent of transfer direction.
        UUID firstId = sourceId.compareTo(destinationId) < 0 ? sourceId : destinationId;
        UUID secondId = sourceId.compareTo(destinationId) < 0 ? destinationId : sourceId;
        WalletAccount first = lockWallet(firstId);
        WalletAccount second = lockWallet(secondId);
        WalletAccount source = first.getId().equals(sourceId) ? first : second;
        WalletAccount destination = first.getId().equals(destinationId) ? first : second;

        if (source.getBalancePaise() < amountPaise) {
            throw new InsufficientBalanceException();
        }

        long sourceBalance = source.getBalancePaise() - amountPaise;
        long destinationBalance = Math.addExact(destination.getBalancePaise(), amountPaise);
        source.setBalancePaise(sourceBalance);
        destination.setBalancePaise(destinationBalance);
        walletAccountRepository.save(source);
        walletAccountRepository.save(destination);
        walletTransactionRepository.save(WalletTransaction.transfer(source, destination, amountPaise));

        return new TransferResult(toWallet(source), toWallet(destination));
    }

    private WalletAccount findWallet(UUID id) {
        return walletAccountRepository.findById(id).orElseThrow(() -> new WalletNotFoundException(id.toString()));
    }

    private WalletAccount lockWallet(UUID id) {
        return walletAccountRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new WalletNotFoundException(id.toString()));
    }

    private UUID parseId(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException exception) {
            throw new WalletNotFoundException(id);
        }
    }

    private Wallet toWallet(WalletAccount account) {
        return new Wallet(account.getId().toString(), account.getBalancePaise());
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
