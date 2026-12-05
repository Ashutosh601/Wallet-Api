package io.github.ashutosh601.wallet;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

@Component
public class TokenService {
    private static final String HEADER=Base64.getUrlEncoder().withoutPadding().encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
    private final byte[] secret;
    private final long lifetimeSeconds;
    private final ObjectMapper mapper;
    public TokenService(@Value("${wallet.security.jwt-secret:}") String secret,
                        @Value("${wallet.security.access-token-seconds:3600}") long lifetimeSeconds,ObjectMapper mapper){
        this.secret=secret.getBytes(StandardCharsets.UTF_8);this.lifetimeSeconds=lifetimeSeconds;this.mapper=mapper;
    }
    @PostConstruct void validateSecret(){if(secret.length<32)throw new IllegalStateException("WALLET_JWT_SECRET must contain at least 32 bytes");if(lifetimeSeconds<60)throw new IllegalStateException("JWT lifetime must be at least 60 seconds");}
    public IssuedToken issue(AppPrincipal principal){
        Instant now=Instant.now(),expires=now.plusSeconds(lifetimeSeconds);
        try{
            String payload=Base64.getUrlEncoder().withoutPadding().encodeToString(mapper.writeValueAsBytes(Map.of(
                    "iss","wallet-api","sub",principal.userId().toString(),"email",principal.email(),"role",principal.role(),
                    "iat",now.getEpochSecond(),"exp",expires.getEpochSecond(),"jti",UUID.randomUUID().toString())));
            String unsigned=HEADER+"."+payload;
            return new IssuedToken(unsigned+"."+Base64.getUrlEncoder().withoutPadding().encodeToString(mac(unsigned)),lifetimeSeconds);
        }catch(Exception e){throw new IllegalStateException("Could not issue access token",e);}
    }
    public AppPrincipal verify(String token){
        try{
            String[] parts=token.split("\\.");if(parts.length!=3||!HEADER.equals(parts[0]))throw new InvalidTokenException();
            String unsigned=parts[0]+"."+parts[1];
            byte[] supplied=Base64.getUrlDecoder().decode(parts[2]);
            if(!java.security.MessageDigest.isEqual(mac(unsigned),supplied))throw new InvalidTokenException();
            Map<?,?> claims=mapper.readValue(Base64.getUrlDecoder().decode(parts[1]),Map.class);
            long exp=((Number)claims.get("exp")).longValue();
            if(!"wallet-api".equals(claims.get("iss"))||exp<=Instant.now().getEpochSecond())throw new InvalidTokenException();
            String role=(String)claims.get("role");if(!"ADMIN".equals(role)&&!"CUSTOMER".equals(role))throw new InvalidTokenException();
            return new AppPrincipal(UUID.fromString((String)claims.get("sub")),(String)claims.get("email"),role);
        }catch(InvalidTokenException e){throw e;}catch(Exception e){throw new InvalidTokenException();}
    }
    private byte[] mac(String value){try{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret,"HmacSHA256"));return mac.doFinal(value.getBytes(StandardCharsets.US_ASCII));}catch(Exception e){throw new IllegalStateException("JWT signing is unavailable",e);}}
    public record IssuedToken(String value,long expiresInSeconds) { }
    public static class InvalidTokenException extends RuntimeException {public InvalidTokenException(){super("Invalid or expired bearer token");}}
}
