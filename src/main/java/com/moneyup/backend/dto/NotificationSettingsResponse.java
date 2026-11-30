package com.moneyup.backend.dto;

public record NotificationSettingsResponse(boolean notificationsEnabled, String notificationFrequency, int alertThresholdPercent) {}
