package io.github.ashutosh601.wallet;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.util.UUID;

@Entity
@Table(name = "wallet_accounts")
public class WalletAccount {
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "balance_paise", nullable = false)
    private long balancePaise;

    @Version
    @Column(name="version",nullable=false)
    private long version;

    protected WalletAccount() {
    }

    public WalletAccount(UUID id) {
        this.id = id;
    }

    public UUID getId() {
        return id;
    }

    public long getBalancePaise() {
        return balancePaise;
    }

    public void setBalancePaise(long balancePaise) {
        this.balancePaise = balancePaise;
    }
    public long getVersion(){return version;}
}
