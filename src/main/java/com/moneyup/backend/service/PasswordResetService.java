package com.moneyup.backend.service;

import com.moneyup.backend.EmailNotificationSender;
import com.moneyup.backend.PasswordResetToken;
import com.moneyup.backend.Repository.PasswordResetTokenRepository;
import com.moneyup.backend.Repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

@Service
public class PasswordResetService {
    static final Duration TTL = Duration.ofMinutes(30);
    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final PasswordResetTokenRepository tokens;
    private final PasswordEncoder passwordEncoder;
    private final EmailNotificationSender sender;
    private final FindByIndexNameSessionRepository<?> sessions;
    private final Clock clock;
    private final String frontendUrl;

    public PasswordResetService(UserRepository users, PasswordResetTokenRepository tokens, PasswordEncoder passwordEncoder,
                                EmailNotificationSender sender, FindByIndexNameSessionRepository<?> sessions, Clock clock,
                                @Value("${moneyup.frontend-url}") String frontendUrl) {
        this.users = users;
        this.tokens = tokens;
        this.passwordEncoder = passwordEncoder;
        this.sender = sender;
        this.sessions = sessions;
        this.clock = clock;
        this.frontendUrl = frontendUrl;
    }

    /** Silent for unknown emails so the endpoint can't be used to discover accounts. */
    @Transactional
    public void requestReset(String email) {
        users.findByEmail(email.toLowerCase(Locale.ROOT)).ifPresent(user -> {
            byte[] raw = new byte[32];
            RANDOM.nextBytes(raw);
            tokens.deleteAllByUserId(user.getId()); // one live link per user; also stops old rows piling up
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            PasswordResetToken row = new PasswordResetToken();
            row.setUserId(user.getId());
            row.setTokenHash(hash(token));
            row.setExpiresAt(Instant.now(clock).plus(TTL));
            tokens.save(row);
            String link = HtmlUtils.htmlEscape(frontendUrl + "/reset-password?token=" + token);
            sendAfterCommit(user.getEmail(), "Reset your MoneyUp password",
                    "<p>Use this link to choose a new password. It expires in 30 minutes.</p><p><a href=\""
                            + link + "\">Reset password</a></p><p>If you didn't ask for this, ignore this email.</p>");
        });
    }

    /**
     * Sends off the request thread and only after the token row is committed. A slow SMTP call would otherwise make
     * "email exists" answer slower than "unknown email", and would hold a DB connection while it waits.
     */
    private void sendAfterCommit(String to, String subject, String body) {
        Runnable send = () -> CompletableFuture.runAsync(() -> {
            try {
                sender.send(to, subject, body);
            } catch (Exception e) {
                log.error("Password reset email failed", e);
            }
        });
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { send.run(); }
            });
        } else {
            send.run();
        }
    }

    @Transactional
    public void reset(String token, String newPassword) {
        PasswordResetToken row = tokens.findByTokenHash(hash(token)).orElseThrow(this::invalid);
        if (row.getUsedAt() != null || !row.getExpiresAt().isAfter(Instant.now(clock))) throw invalid();
        var user = users.findById(row.getUserId()).orElseThrow(this::invalid);
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        row.setUsedAt(Instant.now(clock));
        // Whoever held an old session (possibly the reason for the reset) is logged out.
        sessions.findByPrincipalName(user.getId().toString()).keySet().forEach(sessions::deleteById);
    }

    private ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "This reset link is invalid or has expired.");
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
