package com.moneyup.backend.service;

import com.moneyup.backend.EmailNotificationSender;
import com.moneyup.backend.Repository.UserMfaRepository;
import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.User;
import com.moneyup.backend.UserMfa;
import com.moneyup.backend.dto.MfaStatusResponse;
import jakarta.mail.MessagingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class MfaService {
    /** Session attribute holding a {@link PendingLogin}: the password was right, the code is still owed. */
    public static final String PENDING_LOGIN = "MFA_PENDING_LOGIN";
    /** Session attribute holding a {@link PendingEnrollment}. */
    public static final String PENDING_ENROLLMENT = "MFA_PENDING_ENROLLMENT";
    /** Session attribute holding a {@link PendingEnrollment} for a new address. */
    public static final String PENDING_EMAIL = "MFA_PENDING_EMAIL";
    public static final Duration PENDING_TTL = Duration.ofMinutes(10);
    private static final Logger log = LoggerFactory.getLogger(MfaService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Not a SecurityContext, so it grants nothing. The password fingerprint voids it on a reset or change. */
    public record PendingLogin(UUID userId, String passwordFingerprint, long expiresAtMillis, String codeHash)
            implements Serializable {
    }

    /** A code sent to prove that this user receives mail at this address. */
    public record PendingEnrollment(UUID userId, String email, long expiresAtMillis, String codeHash)
            implements Serializable {
    }

    private final UserRepository users;
    private final UserMfaRepository settings;
    private final PasswordEncoder passwordEncoder;
    private final EmailNotificationSender sender;
    private final FindByIndexNameSessionRepository<?> sessions;
    private final Clock clock;

    public MfaService(UserRepository users, UserMfaRepository settings, PasswordEncoder passwordEncoder,
                      EmailNotificationSender sender, FindByIndexNameSessionRepository<?> sessions, Clock clock) {
        this.users = users;
        this.settings = settings;
        this.passwordEncoder = passwordEncoder;
        this.sender = sender;
        this.sessions = sessions;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public boolean isEnabled(String userId) {
        return enabled(user(userId).getId()).isPresent();
    }

    @Transactional(readOnly = true)
    public MfaStatusResponse status(String userId) {
        return new MfaStatusResponse(isEnabled(userId));
    }

    // No @Transactional on the two methods that send mail: a slow SMTP server must not hold a DB connection.
    /** Called after the password check; emails a code, or returns empty when this user has no second factor. */
    public Optional<PendingLogin> startLogin(String userId) {
        User user = user(userId);
        if (enabled(user.getId()).isEmpty()) return Optional.empty();
        String code = sendCode(user, user.getEmail());
        return Optional.of(new PendingLogin(user.getId(), hash(user.getPasswordHash()), expiry(), hash(code)));
    }

    /** Returns the username to sign in. 401 means start over with the password; 400 means try another code. */
    @Transactional(readOnly = true)
    public String completeLogin(PendingLogin pending, String code) {
        // a null hash is a pending login saved before codes were emailed
        if (pending == null || pending.codeHash() == null || clock.millis() >= pending.expiresAtMillis()) throw expired();
        User user = users.findById(pending.userId()).orElseThrow(this::expired);
        if (!hash(user.getPasswordHash()).equals(pending.passwordFingerprint())) throw expired();
        if (enabled(user.getId()).isEmpty()) throw expired();
        requireCode(user.getId(), pending.codeHash(), code);
        return user.getUsername();
    }

    /** Emails a code to prove the address receives mail before anything depends on it. */
    public PendingEnrollment setup(String userId, String password) {
        User user = user(userId);
        confirm(user, password);
        if (enabled(user.getId()).isPresent()) throw alreadyEnabled();
        String code = sendCode(user, user.getEmail());
        return new PendingEnrollment(user.getId(), user.getEmail(), expiry(), hash(code));
    }

    /** Emails a code to the new address; the account keeps the old one until the code comes back. */
    public PendingEnrollment startEmailChange(String userId, String password, String newEmail) {
        User user = user(userId);
        confirm(user, password);
        String email = newEmail.toLowerCase(Locale.ROOT);
        if (email.equals(user.getEmail()) || users.existsByEmail(email)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email is already in use.");
        }
        String code = sendCode(user, email);
        return new PendingEnrollment(user.getId(), email, expiry(), hash(code));
    }

    /** Returns the new address once its code is confirmed. */
    public String confirmEmailCode(UUID userId, PendingEnrollment pending, String code) {
        if (pending == null || !pending.userId().equals(userId) || clock.millis() >= pending.expiresAtMillis()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Start the email change again.");
        }
        requireCode(userId, pending.codeHash(), code);
        return pending.email();
    }

    /** Tells the old address, so the owner hears about a change they did not make. Never fails the change. */
    public void notifyEmailChanged(String oldEmail) {
        try {
            sender.send(oldEmail, "Your MoneyUp email was changed",
                    "<p>The email on your MoneyUp account was just changed, and login codes now go to the new address."
                            + "</p><p>If this wasn't you, contact us right away.</p>");
        } catch (MessagingException | MailException e) {
            log.error("Email-change notice failed", e);
        }
    }

    /** Confirms the enrollment and logs out every other session. */
    @Transactional
    public void enable(String userId, PendingEnrollment pending, String code, String currentSessionId) {
        User user = user(userId);
        if (pending == null || !pending.userId().equals(user.getId()) || !pending.email().equals(user.getEmail())
                || clock.millis() >= pending.expiresAtMillis()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Start the setup again.");
        }
        requireCode(user.getId(), pending.codeHash(), code);
        if (settings.enable(user.getId(), Instant.now(clock)) != 1) throw alreadyEnabled();
        // Those sessions were opened with the password alone.
        sessions.findByPrincipalName(userId).keySet().stream()
                .filter(id -> !id.equals(currentSessionId)).forEach(sessions::deleteById);
        log.info("MFA enabled for user {}", user.getId());
    }

    /** The password is enough: the session already passed MFA. */
    @Transactional
    public void disable(String userId, String password) {
        User user = user(userId);
        confirm(user, password);
        settings.deleteById(user.getId());
        log.info("MFA disabled for user {}", user.getId());
    }

    private void requireCode(UUID userId, String codeHash, String code) {
        if (!codeHash.equals(hash(code.replaceAll("[\\s-]", "")))) {
            log.warn("MFA wrong code for user {}", userId);
            // 400, not 401: the frontend treats 401 as "session gone".
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That code is incorrect.");
        }
    }

    private String sendCode(User user, String to) {
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        try {
            sender.send(to, "Your MoneyUp code", "<p>Your MoneyUp code is <strong>" + code
                    + "</strong>. It expires in " + PENDING_TTL.toMinutes()
                    + " minutes.</p><p>If you didn't ask for this, change your password.</p>");
        } catch (MessagingException | MailException e) {
            log.error("MFA code email failed for user {}", user.getId(), e);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "We couldn't email your code. Please try again in a minute.");
        }
        return code;
    }

    private long expiry() {
        return clock.millis() + PENDING_TTL.toMillis();
    }

    private Optional<UserMfa> enabled(UUID userId) {
        return settings.findById(userId).filter(mfa -> mfa.getEnabledAt() != null);
    }

    private void confirm(User user, String password) {
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That password is incorrect.");
        }
    }

    private User user(String userId) {
        return users.findByPrincipal(userId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please log in again."));
    }

    private ResponseStatusException expired() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Your login expired. Enter your password again.");
    }

    private static ResponseStatusException alreadyEnabled() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Two-step verification is already enabled.");
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
