package com.moneyup.backend.service;

import java.util.UUID;

public interface NotificationChannel {
    void send(UUID userId, String subject, String body);
}
