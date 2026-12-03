package com.moneyup.backend.service;

import com.moneyup.backend.ProfilePicture;
import com.moneyup.backend.Repository.ProfilePictureRepository;
import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.User;
import com.moneyup.backend.dto.ProfileResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

@Service
public class ProfileService {
    static final int MAX_PICTURE_BYTES = 1_000_000;
    static final Set<String> PICTURE_TYPES = Set.of("image/png", "image/jpeg", "image/webp");

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final ProfilePictureRepository pictures;
    private final FindByIndexNameSessionRepository<?> sessions;
    private final DataCache cache;
    private final MfaService mfa;

    public ProfileService(UserRepository users, PasswordEncoder passwordEncoder, ProfilePictureRepository pictures,
                          FindByIndexNameSessionRepository<?> sessions, DataCache cache, MfaService mfa) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.pictures = pictures;
        this.sessions = sessions;
        this.cache = cache;
        this.mfa = mfa;
    }

    @Transactional(readOnly = true)
    public ProfileResponse get(String userId) {
        return response(user(userId));
    }

    @Transactional
    public ProfileResponse update(String userId, String newUsername, String email) {
        User user = user(userId);
        if (!newUsername.equals(user.getUsername()) && users.existsByUsername(newUsername)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Username is already in use.");
        }
        email = email.toLowerCase(Locale.ROOT);
        if (!email.equals(user.getEmail()) && users.existsByEmail(email)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email is already in use.");
        }
        // Login codes go to this address: a typo or a borrowed session must not redirect them.
        if (!email.equals(user.getEmail()) && mfa.isEnabled(userId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Confirm your new email with a code to change it.");
        }
        user.setUsername(newUsername);
        user.setEmail(email);
        return response(user);
    }

    /** Applies an email change confirmed by a code sent to the new address; returns the old address. */
    @Transactional
    public String changeEmail(String userId, MfaService.PendingEnrollment pending, String code) {
        User user = user(userId);
        String email = mfa.confirmEmailCode(user.getId(), pending, code);
        if (users.existsByEmail(email)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email is already in use.");
        }
        String old = user.getEmail();
        user.setEmail(email);
        return old;
    }

    /** Logs out every other session, so a stolen one can't outlive the password change. */
    @Transactional
    public void changePassword(String userId, String currentPassword, String newPassword, String currentSessionId) {
        User user = user(userId);
        confirm(user, currentPassword);
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        sessions.findByPrincipalName(userId).keySet().stream()
                .filter(id -> !id.equals(currentSessionId)).forEach(sessions::deleteById);
    }

    @Transactional
    public void setPicture(String userId, String contentType, byte[] data) {
        if (contentType == null || !PICTURE_TYPES.contains(contentType) || data.length == 0 || data.length > MAX_PICTURE_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a PNG, JPEG or WebP image under 1 MB.");
        }
        ProfilePicture picture = new ProfilePicture();
        picture.setUserId(user(userId).getId());
        picture.setContentType(contentType);
        picture.setData(data);
        pictures.save(picture);
    }

    @Transactional(readOnly = true)
    public Optional<ProfilePicture> picture(String userId) {
        return pictures.findById(user(userId).getId());
    }

    @Transactional
    public void deletePicture(String userId) {
        pictures.deleteById(user(userId).getId());
    }

    /**
     * Deleting the user row is enough: every table that references it (budgets, Plaid connections, accounts,
     * transactions, picture) cascades on delete (see db/schemas).
     */
    @Transactional
    public void deleteAccount(String userId, String password) {
        User user = user(userId);
        confirm(user, password);
        cache.evict(userId);
        users.delete(user);
        sessions.findByPrincipalName(userId).keySet().forEach(sessions::deleteById);
    }

    private void confirm(User user, String password) {
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That password is incorrect.");
        }
    }

    private ProfileResponse response(User user) {
        return new ProfileResponse(user.getUsername(), user.getEmail(), pictures.existsById(user.getId()));
    }

    private User user(String userId) {
        return users.findByPrincipal(userId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please log in again."));
    }
}
