package com.moneyup.backend.Repository;

import com.moneyup.backend.PlaidConnection;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PlaidConnectionRepository extends JpaRepository<PlaidConnection, UUID> {
    List<PlaidConnection> findAllByUserId(UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<PlaidConnection> findByIdAndUserId(UUID id, UUID userId);

    Optional<PlaidConnection> findByItemId(String itemId);

    List<PlaidConnection> findByAccountsLastFetchedAtIsNullOrAccountsLastFetchedAtBefore(Instant cutoff);

    // Single-column updates: saving a whole entity here could overwrite newer values.
    @Transactional
    @Modifying
    @Query("update PlaidConnection c set c.errorCode = :code where c.id = :id")
    void setErrorCode(UUID id, String code);

    @Transactional
    @Modifying
    @Query("update PlaidConnection c set c.transactionsFailedAt = :at where c.id = :id")
    void setTransactionsFailedAt(UUID id, Instant at);
}
