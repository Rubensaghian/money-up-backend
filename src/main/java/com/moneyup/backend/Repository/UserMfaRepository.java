package com.moneyup.backend.Repository;

import com.moneyup.backend.UserMfa;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.UUID;

public interface UserMfaRepository extends JpaRepository<UserMfa, UUID> {
    /** One statement, so concurrent requests cannot both win. Returns 0 when MFA is already enabled. */
    @Modifying
    @Query(value = """
            insert into app.user_mfa (user_id, enabled_at) values (:userId, :now)
            on conflict (user_id) do update set enabled_at = excluded.enabled_at
            where user_mfa.enabled_at is null""", nativeQuery = true)
    int enable(UUID userId, Instant now);
}
