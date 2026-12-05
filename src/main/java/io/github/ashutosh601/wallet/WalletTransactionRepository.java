package io.github.ashutosh601.wallet;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.UUID;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface WalletTransactionRepository extends JpaRepository<WalletTransaction, UUID> {
    long countByType(WalletTransactionType type);

    Optional<WalletTransaction> findByProviderReference(String providerReference);

    @Query(value = """
            select transaction from WalletTransaction transaction
            where transaction.sourceWallet.id = :walletId
               or transaction.destinationWallet.id = :walletId
            """,
            countQuery = """
            select count(transaction) from WalletTransaction transaction
            where transaction.sourceWallet.id = :walletId
               or transaction.destinationWallet.id = :walletId
            """)
    Page<WalletTransaction> findHistoryForWallet(@Param("walletId") UUID walletId, Pageable pageable);

    @Query("""
            select transaction from WalletTransaction transaction
            where transaction.providerReference is not null
              and transaction.createdAt >= :fromTime and transaction.createdAt < :toTime
            order by transaction.createdAt, transaction.id
            """)
    List<WalletTransaction> findReferencedTransactionsBetween(@Param("fromTime") Instant fromTime,
                                                                @Param("toTime") Instant toTime);
}
