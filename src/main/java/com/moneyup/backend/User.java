package com.moneyup.backend;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "user")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Getter
    @Setter
    private UUID id;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    @Getter
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    @Getter
    private Instant updatedAt;

    @Column(unique = true,  nullable = false)
    @Getter
    @Setter
    private String username;

    @Column(nullable = false)
    @Getter
    @Setter
    private String passwordHash;

    @Column(nullable = false,  unique = true)
    @Getter
    @Setter
    private String email;

    @Column(name = "notifications_enabled", nullable = false)
    @Getter
    @Setter
    private boolean notificationsEnabled = true;

    @Enumerated(EnumType.STRING)
    @Column(name = "notification_frequency", nullable = false, columnDefinition = "text")
    @Getter
    @Setter
    private NotificationFrequency notificationFrequency = NotificationFrequency.EVERY_TRANSACTION;

    @Column(name = "alert_threshold_percent", nullable = false)
    @Getter
    @Setter
    private int alertThresholdPercent = 90;
}
