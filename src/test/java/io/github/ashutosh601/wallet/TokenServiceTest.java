package io.github.ashutosh601.wallet;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class TokenServiceTest {
    private final TokenService tokens=new TokenService("unit-test-jwt-secret-longer-than-32-bytes",3600,new ObjectMapper());
    @Test void issuedTokenRoundTripsPrincipal(){
        AppPrincipal expected=new AppPrincipal(UUID.randomUUID(),"person@example.test","CUSTOMER");
        TokenService.IssuedToken issued=tokens.issue(expected);
        assertEquals(expected,tokens.verify(issued.value()));
        assertEquals(3600,issued.expiresInSeconds());
    }
    @Test void alteredTokenIsRejected(){
        String token=tokens.issue(new AppPrincipal(UUID.randomUUID(),"person@example.test","CUSTOMER")).value();
        String altered=token.substring(0,token.length()-1)+(token.endsWith("a")?"b":"a");
        assertThrows(TokenService.InvalidTokenException.class,()->tokens.verify(altered));
    }
}
