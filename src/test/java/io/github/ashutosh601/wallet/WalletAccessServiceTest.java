package io.github.ashutosh601.wallet;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WalletAccessServiceTest {
    @Test void administratorBypassesOwnershipQuery(){
        JdbcTemplate jdbc=mock(JdbcTemplate.class);WalletAccessService service=new WalletAccessService(jdbc,mock(WalletService.class),mock(IdempotencyStore.class));
        service.requireWallet(UUID.randomUUID(),new AppPrincipal(UUID.randomUUID(),"admin@example.test","ADMIN"));
        verifyNoInteractions(jdbc);
    }
    @Test void customerWithoutOwnershipIsDenied(){
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(),eq(Integer.class),any(),any())).thenReturn(0);
        WalletAccessService service=new WalletAccessService(jdbc,mock(WalletService.class),mock(IdempotencyStore.class));
        assertThrows(WalletAccessService.OwnershipDeniedException.class,()->service.requireWallet(UUID.randomUUID(),
                new AppPrincipal(UUID.randomUUID(),"user@example.test","CUSTOMER")));
        verify(jdbc).queryForObject(anyString(),eq(Integer.class),any(),any());
    }
}
