package com.moneyup.backend.service;

import com.moneyup.backend.MfaRecoveryCode;
import com.moneyup.backend.Repository.MfaRecoveryCodeRepository;
import com.moneyup.backend.Repository.UserMfaRepository;
import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.User;
import com.moneyup.backend.UserMfa;
import com.moneyup.backend.dto.MfaSetupResponse;
import com.moneyup.backend.dto.MfaStatusResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class MfaService {
    /** Session attribute holding a {@link PendingLogin}: the password was right, the code is still owed. */
    public static final String PENDING_LOGIN = "MFA_PENDING_LOGIN";
    public static final Duration PENDING_TTL = Duration.ofMinutes(5);
    static final int RECOVERY_CODES = 10;
    private static final Logger log = LoggerFactory.getLogger(MfaService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Not a SecurityContext, so it grants nothing. The password fingerprint voids it on a reset or change. */
    public record PendingLogin(UUID userId, String passwordFingerprint, long expiresAtMillis) implements Serializable {
    }

    private final UserRepository users;
    private final UserMfaRepository settings;
    private final MfaRecoveryCodeRepository recoveryCodes;
    private final PasswordEncoder passwordEncoder;
    private final TextEncryptor encryptor;
    private final FindByIndexNameSessionRepository<?> sessions;
    private final Clock clock;

    public MfaService(UserRepository users, UserMfaRepository settings, MfaRecoveryCodeRepository recoveryCodes,
                      PasswordEncoder passwordEncoder, TextEncryptor encryptor,
                      FindByIndexNameSessionRepository<?> sessions, Clock clock) {
        this.users = users;
        this.settings = settings;
        this.recoveryCodes = recoveryCodes;
        this.passwordEncoder = passwordEncoder;
        this.encryptor = encryptor;
        this.sessions = sessions;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public boolean isEnabled(String username) {
        return enabled(user(username).getId()).isPresent();
    }

    @Transactional(readOnly = true)
    public MfaStatusResponse status(String username) {
        UUID id = user(username).getId();
        return new MfaStatusResponse(enabled(id).isPresent(), recoveryCodes.countByUserId(id));
    }

    /** Called after the password check; empty when this user has no second factor. */
    @Transactional(readOnly = true)
    public Optional<PendingLogin> startLogin(String username) {
        User user = user(username);
        return enabled(user.getId()).map(mfa -> new PendingLogin(user.getId(), hash(user.getPasswordHash()),
                clock.millis() + PENDING_TTL.toMillis()));
    }

    /** Returns the username to sign in. 401 means start over with the password; 400 means try another code. */
    @Transactional
    public String completeLogin(PendingLogin pending, String code) {
        if (pending == null || clock.millis() >= pending.expiresAtMillis()) throw expired();
        User user = users.findById(pending.userId()).orElseThrow(this::expired);
        if (!hash(user.getPasswordHash()).equals(pending.passwordFingerprint())) throw expired();
        UserMfa mfa = enabled(user.getId()).orElseThrow(this::expired);
        requireCode(mfa, code);
        return user.getUsername();
    }

    @Transactional
    public MfaSetupResponse setup(String username, String password) {
        User user = user(username);
        confirm(user, password);
        byte[] key = new byte[20];
        RANDOM.nextBytes(key);
        if (settings.startEnrollment(user.getId(), encryptor.encrypt(HexFormat.of().formatHex(key))) == 0) {
            throw alreadyEnabled();
        }
        String secret = Totp.base32(key);
        String uri = "otpauth://totp/MoneyUp:" + UriUtils.encode(user.getUsername(), StandardCharsets.UTF_8)
                + "?secret=" + secret + "&issuer=MoneyUp";
        return new MfaSetupResponse(secret, uri);
    }

    /** Confirms the enrollment, returns the recovery codes (shown once) and logs out every other session. */
    @Transactional
    public List<String> enable(String username, String code, String currentSessionId) {
        User user = user(username);
        UserMfa pending = settings.findById(user.getId()).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.CONFLICT, "Start the setup again."));
        if (pending.getEnabledAt() != null) throw alreadyEnabled();
        long step = Totp.matchingStep(key(pending), normalize(code), now()).orElseThrow(() -> wrongCode(user.getId()));
        if (settings.enable(user.getId(), pending.getSecretEncrypted(), Instant.now(clock), step) != 1) {
            throw alreadyEnabled();
        }
        List<String> codes = replaceRecoveryCodes(user.getId());
        // Those sessions were opened with the password alone.
        sessions.findByPrincipalName(username).keySet().stream()
                .filter(id -> !id.equals(currentSessionId)).forEach(sessions::deleteById);
        log.info("MFA enabled for user {}", user.getId());
        return codes;
    }

    @Transactional
    public void disable(String username, String password, String code) {
        User user = confirmPasswordAndCode(username, password, code);
        recoveryCodes.deleteAllByUserId(user.getId());
        settings.deleteById(user.getId());
        log.info("MFA disabled for user {}", user.getId());
    }

    @Transactional
    public List<String> regenerateRecoveryCodes(String username, String password, String code) {
        User user = confirmPasswordAndCode(username, password, code);
        List<String> codes = replaceRecoveryCodes(user.getId());
        log.info("MFA recovery codes regenerated for user {}", user.getId());
        return codes;
    }

    private User confirmPasswordAndCode(String username, String password, String code) {
        User user = user(username);
        confirm(user, password); // before the code, so a wrong password never burns a recovery code
        requireCode(enabled(user.getId()).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.CONFLICT, "Two-step verification is not enabled.")), code);
        return user;
    }

    /** Accepts a current TOTP code or an unused recovery code, and spends it. */
    private void requireCode(UserMfa mfa, String code) {
        String value = normalize(code);
        if (value.matches("[0-9]{6}")) {
            var step = Totp.matchingStep(key(mfa), value, now());
            if (step.isEmpty() || settings.useStep(mfa.getUserId(), step.getAsLong()) != 1) throw wrongCode(mfa.getUserId());
        } else {
            // looked up by SHA-256, so lookup timing reveals nothing usable about an 80-bit code
            if (recoveryCodes.consume(mfa.getUserId(), hash(value)) != 1) throw wrongCode(mfa.getUserId());
            log.info("MFA recovery code used by user {}", mfa.getUserId());
        }
    }

    private List<String> replaceRecoveryCodes(UUID userId) {
        recoveryCodes.deleteAllByUserId(userId);
        List<String> shown = new ArrayList<>();
        List<MfaRecoveryCode> rows = new ArrayList<>();
        for (int i = 0; i < RECOVERY_CODES; i++) {
            byte[] raw = new byte[10]; // 80 bits, too many to brute-force from a leaked hash
            RANDOM.nextBytes(raw);
            String code = Totp.base32(raw);
            MfaRecoveryCode row = new MfaRecoveryCode();
            row.setUserId(userId);
            row.setCodeHash(hash(code));
            rows.add(row);
            shown.add(String.join("-", code.split("(?<=\\G.{4})")));
        }
        recoveryCodes.saveAll(rows);
        return shown;
    }

    private static String normalize(String code) {
        return code.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    private byte[] key(UserMfa mfa) {
        return HexFormat.of().parseHex(encryptor.decrypt(mfa.getSecretEncrypted()));
    }

    private long now() {
        return clock.millis() / 1000;
    }

    private Optional<UserMfa> enabled(UUID userId) {
        return settings.findById(userId).filter(mfa -> mfa.getEnabledAt() != null);
    }

    private void confirm(User user, String password) {
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That password is incorrect.");
        }
    }

    private User user(String username) {
        return users.findByUsername(username).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please log in again."));
    }

    private ResponseStatusException expired() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Your login expired. Enter your password again.");
    }

    // 400, not 401: the frontend treats 401 as "session gone".
    private ResponseStatusException wrongCode(UUID userId) {
        log.warn("MFA wrong or reused code for user {}", userId);
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "That code is incorrect or was already used.");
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
