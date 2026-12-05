package io.github.ashutosh601.wallet;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class LedgerWriter {
    public static final UUID CLEARING_ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final JdbcTemplate jdbc;

    public LedgerWriter(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void createWalletAccount(UUID walletId) {
        jdbc.update("INSERT INTO ledger_accounts(id, wallet_id, account_type) VALUES (?, ?, 'WALLET')", walletId, walletId);
    }

    public void record(WalletTransaction transaction, UUID debitAccount, UUID creditAccount) {
        jdbc.update("INSERT INTO ledger_transactions(id) VALUES (?)", transaction.getId());
        jdbc.update("INSERT INTO ledger_entries(ledger_transaction_id, ledger_account_id, entry_type, amount_paise) VALUES (?, ?, 'DEBIT', ?)",
                transaction.getId(), debitAccount, transaction.getAmountPaise());
        jdbc.update("INSERT INTO ledger_entries(ledger_transaction_id, ledger_account_id, entry_type, amount_paise) VALUES (?, ?, 'CREDIT', ?)",
                transaction.getId(), creditAccount, transaction.getAmountPaise());
    }
}
