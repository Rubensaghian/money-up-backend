package com.moneyup.backend.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;

/** PATCH body: null fields are left unchanged. */
public record NotificationSettingsRequest(
        Boolean notificationsEnabled,
        @Pattern(regexp = "EVERY_TRANSACTION|ONCE|DAILY_DIGEST", message = "Choose a valid notification frequency.")
        String notificationFrequency,
        @Min(value = 1, message = "Alert threshold must be between 1 and 100.")
        @Max(value = 100, message = "Alert threshold must be between 1 and 100.")
        Integer alertThresholdPercent
) {}
