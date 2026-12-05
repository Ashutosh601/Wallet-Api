package io.github.ashutosh601.wallet;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;

public interface WalletAccountRepository extends JpaRepository<WalletAccount, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select account from WalletAccount account where account.id = :id")
    Optional<WalletAccount> findByIdForUpdate(@Param("id") UUID id);
}
