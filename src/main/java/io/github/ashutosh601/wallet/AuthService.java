package io.github.ashutosh601.wallet;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class AuthService {
    private final JdbcTemplate jdbc;private final PasswordEncoder passwords;private final TokenService tokens;private final WalletService wallets;private final OutboxService outbox;
    public AuthService(JdbcTemplate jdbc,PasswordEncoder passwords,TokenService tokens,WalletService wallets,OutboxService outbox){this.jdbc=jdbc;this.passwords=passwords;this.tokens=tokens;this.wallets=wallets;this.outbox=outbox;}

    @Transactional
    public AuthResponse register(RegisterRequest request){
        String email=normalize(request.email());validatePassword(request.password());UUID userId=UUID.randomUUID();
        try{jdbc.update("INSERT INTO app_users(id,email,password_hash,role) VALUES (?,?,?,'CUSTOMER')",userId,email,passwords.encode(request.password()));}
        catch(DuplicateKeyException duplicate){throw new AuthConflictException("An account with this email already exists");}
        Wallet wallet=wallets.createWallet();UUID customerId=UUID.randomUUID();
        jdbc.update("INSERT INTO billing_customers(id,display_name,email,wallet_account_id,owner_user_id) VALUES (?,?,?,?,?)",
                customerId,request.displayName().trim(),email,UUID.fromString(wallet.id()),userId);
        jdbc.update("INSERT INTO wallet_owners(wallet_id,user_id) VALUES (?,?)",UUID.fromString(wallet.id()),userId);
        outbox.record(userId,"USER_REGISTERED",java.util.Map.of("userId",userId,"customerId",customerId,"walletId",wallet.id()));
        AppPrincipal principal=new AppPrincipal(userId,email,"CUSTOMER");
        return response(principal,customerId,wallet.id());
    }

    @Transactional(readOnly=true)
    public AuthResponse login(String email,String password){
        List<UserRow> rows=jdbc.query("SELECT id,email,password_hash,role FROM app_users WHERE email=?",
                (rs,n)->new UserRow(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getString(4)),normalize(email));
        if(rows.isEmpty()||!passwords.matches(password,rows.get(0).passwordHash))throw new InvalidCredentialsException();
        UserRow user=rows.get(0);UUID customerId=null,walletId=null;
        if("CUSTOMER".equals(user.role)){
            List<CustomerRow> customers=jdbc.query("SELECT id,wallet_account_id FROM billing_customers WHERE owner_user_id=?",
                    (rs,n)->new CustomerRow(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)),user.id);
            if(!customers.isEmpty()){customerId=customers.get(0).id;walletId=customers.get(0).walletId;}
        }
        return response(new AppPrincipal(user.id,user.email,user.role),customerId,walletId==null?null:walletId.toString());
    }

    private AuthResponse response(AppPrincipal principal,UUID customerId,String walletId){
        TokenService.IssuedToken token=tokens.issue(principal);
        return new AuthResponse(principal.userId(),principal.email(),principal.role(),token.value(),token.expiresInSeconds(),customerId,walletId);
    }
    private void validatePassword(String password){if(password==null||password.length()<12||password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72)throw new WeakPasswordException();}
    private String normalize(String email){return email==null?"":email.trim().toLowerCase(java.util.Locale.ROOT);}
    private record UserRow(UUID id,String email,String passwordHash,String role) { }
    private record CustomerRow(UUID id,UUID walletId) { }
    public record RegisterRequest(String displayName,String email,String password) { }
    public record AuthResponse(UUID userId,String email,String role,String accessToken,long expiresInSeconds,UUID customerId,String walletId) { }
    public static class InvalidCredentialsException extends RuntimeException {public InvalidCredentialsException(){super("Email or password is invalid");}}
    public static class WeakPasswordException extends RuntimeException {public WeakPasswordException(){super("Password must be at least 12 characters and at most 72 UTF-8 bytes");}}
    public static class AuthConflictException extends RuntimeException {public AuthConflictException(String message){super(message);}}
}
