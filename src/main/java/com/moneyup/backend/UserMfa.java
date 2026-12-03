package com.moneyup.backend;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** A row with enabledAt set means this user gets a code by email when they log in. */
@Entity
@Table(name = "user_mfa")
@Getter
@Setter
public class UserMfa {
    @Id
    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "enabled_at")
    private Instant enabledAt;
}
