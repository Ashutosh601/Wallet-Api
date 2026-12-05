package io.github.ashutosh601.wallet;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.util.UUID;
import java.time.Instant;

@Entity
@Table(name = "wallet_transactions")
public class WalletTransaction {
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "transaction_type", nullable = false, length = 16)
    private WalletTransactionType type;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "source_wallet_id")
    private WalletAccount sourceWallet;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "destination_wallet_id", nullable = false)
    private WalletAccount destinationWallet;

    @Column(name = "amount_paise", nullable = false)
    private long amountPaise;

    @Column(name = "provider_reference", length = 255)
    private String providerReference;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    protected WalletTransaction() {
    }

    private WalletTransaction(WalletTransactionType type, WalletAccount sourceWallet,
                              WalletAccount destinationWallet, long amountPaise, String providerReference) {
        this.id = UUID.randomUUID();
        this.type = type;
        this.sourceWallet = sourceWallet;
        this.destinationWallet = destinationWallet;
        this.amountPaise = amountPaise;
        this.providerReference = providerReference;
    }

    public static WalletTransaction deposit(WalletAccount destination, long amountPaise) {
        return deposit(destination, amountPaise, null);
    }

    public static WalletTransaction deposit(WalletAccount destination, long amountPaise, String providerReference) {
        return new WalletTransaction(WalletTransactionType.DEPOSIT, null, destination, amountPaise, providerReference);
    }

    public static WalletTransaction transfer(WalletAccount source, WalletAccount destination, long amountPaise) {
        return transfer(source, destination, amountPaise, null);
    }

    public static WalletTransaction transfer(WalletAccount source, WalletAccount destination, long amountPaise,
                                             String providerReference) {
        return new WalletTransaction(WalletTransactionType.TRANSFER, source, destination, amountPaise,
                providerReference);
    }

    public static WalletTransaction refund(WalletAccount wallet, long amountPaise, String providerReference) {
        return new WalletTransaction(WalletTransactionType.REFUND, wallet, wallet, amountPaise, providerReference);
    }

    public UUID getId() {
        return id;
    }

    public WalletTransactionType getType() {
        return type;
    }

    public long getAmountPaise() {
        return amountPaise;
    }

    public String getProviderReference() {
        return providerReference;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
    public UUID getSourceWalletId() { return sourceWallet == null ? null : sourceWallet.getId(); }
    public UUID getDestinationWalletId() { return destinationWallet.getId(); }
}
