package io.github.ashutosh601.wallet;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

@Service
public class WalletService {
    private final WalletAccountRepository walletAccountRepository;
    private final WalletTransactionRepository walletTransactionRepository;
    private final LedgerWriter ledgerWriter;
    private final IdempotencyStore idempotencyStore;
    private final FinancialMetrics metrics;

    public WalletService(WalletAccountRepository walletAccountRepository,
                         WalletTransactionRepository walletTransactionRepository,
                         LedgerWriter ledgerWriter, IdempotencyStore idempotencyStore,FinancialMetrics metrics) {
        this.walletAccountRepository = walletAccountRepository;
        this.walletTransactionRepository = walletTransactionRepository;
        this.ledgerWriter = ledgerWriter;
        this.idempotencyStore = idempotencyStore;
        this.metrics=metrics;
    }

    @Transactional
    public Wallet createWallet() {
        WalletAccount account = walletAccountRepository.saveAndFlush(new WalletAccount(UUID.randomUUID()));
        ledgerWriter.createWalletAccount(account.getId());
        return toWallet(account);
    }

    @Transactional
    public Wallet createWallet(String idempotencyKey) {
        return idempotencyStore.execute(idempotencyKey, "CREATE_WALLET", "create-wallet", Wallet.class, 201,
                this::createWallet);
    }

    @Transactional(readOnly = true)
    public Wallet getWallet(String id) {
        WalletAccount account = findWallet(parseId(id));
        return toWallet(account);
    }

    @Transactional
    public Wallet deposit(String id, long amountPaise) {
        return depositInternal(id, amountPaise, null);
    }

    @Transactional
    public Wallet deposit(String id, long amountPaise, String providerReference, String idempotencyKey) {
        DepositRequest request = new DepositRequest(id, amountPaise, providerReference);
        return idempotencyStore.execute(idempotencyKey, "DEPOSIT", request, Wallet.class, 200,
                () -> depositInternal(id, amountPaise, providerReference));
    }

    @Transactional
    public boolean refundFromWallet(String id, long amountPaise, String providerReference, String idempotencyKey) {
        RefundRequest request = new RefundRequest(id, amountPaise, providerReference);
        return idempotencyStore.execute(idempotencyKey, "WALLET_REFUND", request, Boolean.class, 200,
                () -> refundInternal(id, amountPaise, providerReference));
    }

    private boolean refundInternal(String id, long amountPaise, String providerReference) {
        requirePositiveAmount(amountPaise);
        WalletAccount account = lockWallet(parseId(id));
        if (account.getBalancePaise() < amountPaise) return false;
        account.setBalancePaise(account.getBalancePaise() - amountPaise);
        walletAccountRepository.save(account);
        WalletTransaction transaction = walletTransactionRepository.saveAndFlush(
                WalletTransaction.refund(account, amountPaise, providerReference));
        ledgerWriter.record(transaction, account.getId(), LedgerWriter.CLEARING_ACCOUNT);
        metrics.transactionPosted("REFUND",amountPaise);
        return true;
    }

    private Wallet depositInternal(String id, long amountPaise, String providerReference) {
        requirePositiveAmount(amountPaise);
        WalletAccount account = lockWallet(parseId(id));
        long updatedBalance = Math.addExact(account.getBalancePaise(), amountPaise);
        account.setBalancePaise(updatedBalance);
        walletAccountRepository.save(account);
        WalletTransaction transaction = walletTransactionRepository.saveAndFlush(
                WalletTransaction.deposit(account, amountPaise, providerReference));
        ledgerWriter.record(transaction, LedgerWriter.CLEARING_ACCOUNT, account.getId());
        metrics.transactionPosted("DEPOSIT",amountPaise);
        return toWallet(account);
    }

    @Transactional
    public TransferResult transfer(String fromId, String toId, long amountPaise) {
        return transferInternal(fromId, toId, amountPaise, null);
    }

    @Transactional
    public TransferResult transfer(String fromId, String toId, long amountPaise, String providerReference,
                                   String idempotencyKey) {
        TransferRequest request = new TransferRequest(fromId, toId, amountPaise, providerReference);
        return idempotencyStore.execute(idempotencyKey, "TRANSFER", request, TransferResult.class, 200,
                () -> transferInternal(fromId, toId, amountPaise, providerReference));
    }

    private TransferResult transferInternal(String fromId, String toId, long amountPaise, String providerReference) {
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
        WalletTransaction transaction = walletTransactionRepository.saveAndFlush(
                WalletTransaction.transfer(source, destination, amountPaise, providerReference));
        ledgerWriter.record(transaction, source.getId(), destination.getId());
        metrics.transactionPosted("TRANSFER",amountPaise);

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
    private record DepositRequest(String walletId, long amountPaise, String providerReference) { }
    private record RefundRequest(String walletId, long amountPaise, String providerReference) { }
    private record TransferRequest(String fromWalletId, String toWalletId, long amountPaise, String providerReference) { }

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
