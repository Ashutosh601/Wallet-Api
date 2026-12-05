package io.github.ashutosh601.wallet;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.util.UUID;

@Configuration
public class AdminBootstrap {
    @Bean ApplicationRunner bootstrapAdmin(JdbcTemplate jdbc,PasswordEncoder encoder,
            @Value("${wallet.security.admin.email:}")String email,@Value("${wallet.security.admin.password:}")String password){
        return args->{
            if(email.isBlank()&&password.isBlank())return;
            if(email.isBlank()||password.isBlank()||password.length()<12)throw new IllegalStateException("Configure both WALLET_SECURITY_ADMIN_EMAIL and a 12+ character WALLET_SECURITY_ADMIN_PASSWORD");
            jdbc.update("INSERT INTO app_users(id,email,password_hash,role) VALUES (?,?,?,'ADMIN') ON CONFLICT(email) DO UPDATE SET role='ADMIN',password_hash=EXCLUDED.password_hash",
                    UUID.randomUUID(),email.trim().toLowerCase(java.util.Locale.ROOT),encoder.encode(password));
        };
    }
}
