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

    public ProfileService(UserRepository users, PasswordEncoder passwordEncoder, ProfilePictureRepository pictures,
                          FindByIndexNameSessionRepository<?> sessions, DataCache cache) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.pictures = pictures;
        this.sessions = sessions;
        this.cache = cache;
    }

    @Transactional(readOnly = true)
    public ProfileResponse get(String username) {
        return response(user(username));
    }

    @Transactional
    public ProfileResponse update(String username, String newUsername, String email) {
        User user = user(username);
        if (!newUsername.equals(user.getUsername()) && users.existsByUsername(newUsername)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Username is already in use.");
        }
        email = email.toLowerCase(Locale.ROOT);
        if (!email.equals(user.getEmail()) && users.existsByEmail(email)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email is already in use.");
        }
        // shortcut: the session principal is the username, so the user's OTHER sessions stop working after a rename;
        // key sessions by user id to fix.
        cache.evict(username); // cached pages are keyed by username
        user.setUsername(newUsername);
        user.setEmail(email);
        return response(user);
    }

    /** Logs out every other session, so a stolen one can't outlive the password change. */
    @Transactional
    public void changePassword(String username, String currentPassword, String newPassword, String currentSessionId) {
        User user = user(username);
        confirm(user, currentPassword);
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        sessions.findByPrincipalName(username).keySet().stream()
                .filter(id -> !id.equals(currentSessionId)).forEach(sessions::deleteById);
    }

    @Transactional
    public void setPicture(String username, String contentType, byte[] data) {
        if (contentType == null || !PICTURE_TYPES.contains(contentType) || data.length == 0 || data.length > MAX_PICTURE_BYTES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a PNG, JPEG or WebP image under 1 MB.");
        }
        ProfilePicture picture = new ProfilePicture();
        picture.setUserId(user(username).getId());
        picture.setContentType(contentType);
        picture.setData(data);
        pictures.save(picture);
    }

    @Transactional(readOnly = true)
    public Optional<ProfilePicture> picture(String username) {
        return pictures.findById(user(username).getId());
    }

    @Transactional
    public void deletePicture(String username) {
        pictures.deleteById(user(username).getId());
    }

    /**
     * Deleting the user row is enough: every table that references it (budgets, Plaid connections, accounts,
     * transactions, picture) cascades on delete (see db/schemas).
     */
    @Transactional
    public void deleteAccount(String username, String password) {
        User user = user(username);
        confirm(user, password);
        cache.evict(username);
        users.delete(user);
        sessions.findByPrincipalName(username).keySet().forEach(sessions::deleteById);
    }

    private void confirm(User user, String password) {
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That password is incorrect.");
        }
    }

    private ProfileResponse response(User user) {
        return new ProfileResponse(user.getUsername(), user.getEmail(), pictures.existsById(user.getId()));
    }

    private User user(String username) {
        return users.findByUsername(username).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please log in again."));
    }
}
