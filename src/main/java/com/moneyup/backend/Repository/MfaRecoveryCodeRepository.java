package com.moneyup.backend.Repository;

import com.moneyup.backend.MfaRecoveryCode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.UUID;

public interface MfaRecoveryCodeRepository extends JpaRepository<MfaRecoveryCode, UUID> {
    /** Consumes a code: 1 for the single request that deleted it, otherwise 0. */
    @Modifying
    @Query("delete from MfaRecoveryCode c where c.userId = :userId and c.codeHash = :codeHash")
    int consume(UUID userId, String codeHash);

    @Modifying
    @Query("delete from MfaRecoveryCode c where c.userId = :userId")
    void deleteAllByUserId(UUID userId);

    int countByUserId(UUID userId);
}
