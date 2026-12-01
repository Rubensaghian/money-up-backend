package com.moneyup.backend.Repository;

import com.moneyup.backend.PasswordResetToken;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PasswordResetTokenRepository extends JpaRepository<PasswordResetToken, UUID> {
    void deleteAllByUserId(java.util.UUID userId);

    Optional<PasswordResetToken> findByTokenHash(String tokenHash);
}
