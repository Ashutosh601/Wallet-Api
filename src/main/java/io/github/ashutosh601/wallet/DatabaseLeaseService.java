package io.github.ashutosh601.wallet;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.util.UUID;

@Component
public class DatabaseLeaseService {
    private final JdbcTemplate jdbc;
    public DatabaseLeaseService(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public boolean acquire(String name,UUID owner,long leaseSeconds){
        return jdbc.update("""
                INSERT INTO payment_reconciliation_leases(lease_name,owner_id,lease_until,updated_at)
                VALUES (?, ?, CURRENT_TIMESTAMP + (? * INTERVAL '1 second'), CURRENT_TIMESTAMP)
                ON CONFLICT(lease_name) DO UPDATE SET owner_id=EXCLUDED.owner_id,
                    lease_until=EXCLUDED.lease_until,updated_at=CURRENT_TIMESTAMP
                WHERE payment_reconciliation_leases.lease_until < CURRENT_TIMESTAMP
                """,name,owner,leaseSeconds)==1;
    }
    public void release(String name,UUID owner){jdbc.update("DELETE FROM payment_reconciliation_leases WHERE lease_name=? AND owner_id=?",name,owner);}
}
