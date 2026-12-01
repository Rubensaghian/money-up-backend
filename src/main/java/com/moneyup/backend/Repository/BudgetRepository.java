package com.moneyup.backend.Repository;

import com.moneyup.backend.Budget;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BudgetRepository extends JpaRepository<Budget, UUID> {
    List<Budget> findAllByUserIdOrderByNameAsc(UUID userId);

    @Query("select distinct b from Budget b join b.accountIds a where a in :accountIds")
    List<Budget> findAllByAccountIds(Collection<UUID> accountIds);

    boolean existsByUserId(UUID userId);

    /** Makes {@code id} the user's only default in one statement (the unique index forbids two at once). */
    @Modifying
    @Query("update Budget b set b.defaultBudget = case when b.id = :id then true else false end where b.userId = :userId")
    void setOnlyDefault(UUID userId, UUID id);

    Optional<Budget> findByIdAndUserId(UUID id, UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Budget b where b.id = :id and b.userId = :userId")
    Optional<Budget> findOwnedForUpdate(UUID id, UUID userId);
}
