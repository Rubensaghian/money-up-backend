package com.moneyup.backend.Repository;

import com.moneyup.backend.UserMfa;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.UUID;

/** Each write is a single conditional statement, so concurrent requests cannot both win. */
public interface UserMfaRepository extends JpaRepository<UserMfa, UUID> {
    /** Starts or restarts an enrollment. Returns 0, changing nothing, when MFA is already enabled. */
    @Modifying
    @Query(value = """
            insert into app.user_mfa (user_id, secret_encrypted) values (:userId, :secret)
            on conflict (user_id) do update set secret_encrypted = excluded.secret_encrypted
            where user_mfa.enabled_at is null""", nativeQuery = true)
    int startEnrollment(UUID userId, String secret);

    @Modifying
    @Query("""
            update UserMfa m set m.enabledAt = :now, m.lastUsedStep = :step
            where m.userId = :userId and m.enabledAt is null and m.secretEncrypted = :secret""")
    int enable(UUID userId, String secret, Instant now, long step);

    /** Returns 0 for a code from a time step that was already used (replay). */
    @Modifying
    @Query("""
            update UserMfa m set m.lastUsedStep = :step
            where m.userId = :userId and m.enabledAt is not null and m.lastUsedStep < :step""")
    int useStep(UUID userId, long step);
}
