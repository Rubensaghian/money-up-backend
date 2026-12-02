package com.moneyup.backend;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

// Separate from User so that a Hibernate full-row update of the user can never rewind lastUsedStep.
@Entity
@Table(name = "user_mfa")
@Getter
@Setter
public class UserMfa {
    @Id
    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "secret_encrypted", nullable = false, columnDefinition = "text")
    private String secretEncrypted;

    @Column(name = "enabled_at")
    private Instant enabledAt;

    @Column(name = "last_used_step", nullable = false)
    private long lastUsedStep;
}
