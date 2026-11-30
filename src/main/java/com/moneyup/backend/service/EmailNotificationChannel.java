package com.moneyup.backend.service;

import com.moneyup.backend.EmailNotificationSender;
import com.moneyup.backend.Repository.UserRepository;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class EmailNotificationChannel implements NotificationChannel {
    private final UserRepository users;
    private final EmailNotificationSender sender;

    public EmailNotificationChannel(UserRepository users, EmailNotificationSender sender) {
        this.users = users;
        this.sender = sender;
    }

    @Override
    public void send(UUID userId, String subject, String body) {
        String email = users.findById(userId).orElseThrow(() -> new IllegalStateException("User not found")).getEmail();
        try {
            sender.send(email, subject, body); // body is HTML
        } catch (Exception e) {
            throw new IllegalStateException("Email send failed", e);
        }
    }
}
