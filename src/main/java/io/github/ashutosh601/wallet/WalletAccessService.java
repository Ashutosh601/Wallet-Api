package io.github.ashutosh601.wallet;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Service
public class WalletAccessService {
    private final JdbcTemplate jdbc;private final WalletService wallets;private final IdempotencyStore idempotency;
    public WalletAccessService(JdbcTemplate jdbc,WalletService wallets,IdempotencyStore idempotency){this.jdbc=jdbc;this.wallets=wallets;this.idempotency=idempotency;}

    @Transactional
    public Wallet createFor(AppPrincipal principal,String key){
        return idempotency.execute(key,"CREATE_OWNED_WALLET",principal.userId(),Wallet.class,201,()->{
            Wallet wallet=wallets.createWallet();
            jdbc.update("INSERT INTO wallet_owners(wallet_id,user_id) VALUES (?,?)",UUID.fromString(wallet.id()),principal.userId());
            return wallet;
        });
    }
    public void requireWallet(UUID walletId,AppPrincipal principal){
        if(isAdmin(principal))return;
        if(jdbc.queryForObject("SELECT count(*) FROM wallet_owners WHERE wallet_id=? AND user_id=?",Integer.class,walletId,principal.userId())==0)
            throw new OwnershipDeniedException();
    }
    public void requireCustomer(UUID customerId,AppPrincipal principal){
        if(isAdmin(principal))return;
        if(jdbc.queryForObject("SELECT count(*) FROM billing_customers WHERE id=? AND owner_user_id=?",Integer.class,customerId,principal.userId())==0)
            throw new OwnershipDeniedException();
    }
    public void requireInvoice(UUID invoiceId,AppPrincipal principal){
        if(isAdmin(principal))return;
        if(jdbc.queryForObject("SELECT count(*) FROM invoices i JOIN billing_customers c ON c.id=i.customer_id WHERE i.id=? AND c.owner_user_id=?",Integer.class,invoiceId,principal.userId())==0)
            throw new OwnershipDeniedException();
    }
    public void requirePayment(UUID paymentId,AppPrincipal principal){
        if(isAdmin(principal))return;
        if(jdbc.queryForObject("SELECT count(*) FROM payment_attempts p JOIN invoices i ON i.id=p.invoice_id JOIN billing_customers c ON c.id=i.customer_id WHERE p.id=? AND c.owner_user_id=?",Integer.class,paymentId,principal.userId())==0)
            throw new OwnershipDeniedException();
    }
    private boolean isAdmin(AppPrincipal principal){return "ADMIN".equals(principal.role());}
    public static class OwnershipDeniedException extends RuntimeException {public OwnershipDeniedException(){super("The authenticated user does not own this resource");}}
}
