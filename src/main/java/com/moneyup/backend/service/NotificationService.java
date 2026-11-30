package com.moneyup.backend.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.UUID;

@Service
public class NotificationService {
    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private final List<NotificationChannel> channels;

    public NotificationService(List<NotificationChannel> channels) {
        this.channels = channels;
    }

    /** Published inside a transaction; delivered only after it commits. */
    public record Alert(UUID userId, String subject, String body) {}

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAlert(Alert alert) {
        notify(alert.userId(), alert.subject(), alert.body());
    }

    public void notify(UUID userId, String subject, String body) {
        for (NotificationChannel channel : channels) {
            try {
                channel.send(userId, subject, body);
            } catch (Exception e) {
                // Log only the class and message; never the body.
                log.warn("Notification channel {} failed for user {}: {}", channel.getClass().getSimpleName(), userId, e.toString());
            }
        }
    }
}
