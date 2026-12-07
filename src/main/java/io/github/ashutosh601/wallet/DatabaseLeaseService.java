package io.github.ashutosh601.wallet;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
public class DatabaseLeaseService {
    private final JdbcTemplate jdbc;

    public DatabaseLeaseService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Atomically acquires an absent or expired lease and returns its monotonically increasing fencing token.
     * Every new lease owner receives a token greater than the previous owner, including after process restarts.
     */
    public Optional<Lease> acquireLease(String name, UUID owner, long leaseSeconds) {
        requireLeaseArguments(name, owner, leaseSeconds);
        List<Long> tokens = jdbc.query("""
                INSERT INTO payment_reconciliation_leases(lease_name, owner_id, lease_until, updated_at, fencing_token)
                VALUES (?, ?, CURRENT_TIMESTAMP + (? * INTERVAL '1 second'), CURRENT_TIMESTAMP, 1)
                ON CONFLICT(lease_name) DO UPDATE SET owner_id=EXCLUDED.owner_id,
                    lease_until=EXCLUDED.lease_until, updated_at=CURRENT_TIMESTAMP,
                    fencing_token=payment_reconciliation_leases.fencing_token + 1
                WHERE payment_reconciliation_leases.lease_until <= CURRENT_TIMESTAMP
                RETURNING fencing_token
                """, (rs, row) -> rs.getLong(1), name, owner, leaseSeconds);
        return tokens.stream().findFirst().map(token -> new Lease(name, owner, token, leaseSeconds));
    }

    /** Compatibility helper for callers that only need to know whether the lease was acquired. */
    public boolean acquire(String name, UUID owner, long leaseSeconds) {
        return acquireLease(name, owner, leaseSeconds).isPresent();
    }

    /** Renews only the current, still-live owner; an expired or superseded lease cannot be revived. */
    public boolean renew(Lease lease) {
        return jdbc.update("""
                UPDATE payment_reconciliation_leases
                SET lease_until=CURRENT_TIMESTAMP + (? * INTERVAL '1 second'), updated_at=CURRENT_TIMESTAMP
                WHERE lease_name=? AND owner_id=? AND fencing_token=? AND lease_until > CURRENT_TIMESTAMP
                """, lease.leaseSeconds(), lease.name(), lease.owner(), lease.fencingToken()) == 1;
    }

    /**
     * Must be called inside the transaction that performs fenced work. The row lock prevents another owner from
     * obtaining a newer token until that transaction commits.
     */
    public boolean lockIfCurrent(Lease lease) {
        List<Long> current = jdbc.query("""
                SELECT fencing_token FROM payment_reconciliation_leases
                WHERE lease_name=? AND owner_id=? AND fencing_token=? AND lease_until > clock_timestamp()
                FOR UPDATE
                """, (rs, row) -> rs.getLong(1), lease.name(), lease.owner(), lease.fencingToken());
        return !current.isEmpty();
    }

    /** A stale worker cannot release a newer owner's lease. The row stays to preserve token monotonicity. */
    public boolean release(Lease lease) {
        return jdbc.update("""
                UPDATE payment_reconciliation_leases
                SET lease_until=CURRENT_TIMESTAMP, updated_at=CURRENT_TIMESTAMP
                WHERE lease_name=? AND owner_id=? AND fencing_token=?
                """,
                lease.name(), lease.owner(), lease.fencingToken()) == 1;
    }

    private static void requireLeaseArguments(String name, UUID owner, long leaseSeconds) {
        if (name == null || name.isBlank() || owner == null || leaseSeconds < 1) {
            throw new IllegalArgumentException("Lease name, owner, and positive duration are required");
        }
    }

    public record Lease(String name, UUID owner, long fencingToken, long leaseSeconds) { }
}
