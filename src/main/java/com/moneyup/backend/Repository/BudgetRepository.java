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

    // Two statements, in this order: Postgres checks the one-default-per-user unique index row by row,
    // so a single UPDATE that sets the new default before clearing the old one fails.
    @Modifying
    @Query("update Budget b set b.defaultBudget = false where b.userId = :userId and b.defaultBudget = true")
    void clearDefault(UUID userId);

    @Modifying
    @Query("update Budget b set b.defaultBudget = true where b.id = :id")
    void markDefault(UUID id);

    Optional<Budget> findByIdAndUserId(UUID id, UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Budget b where b.id = :id and b.userId = :userId")
    Optional<Budget> findOwnedForUpdate(UUID id, UUID userId);
}
