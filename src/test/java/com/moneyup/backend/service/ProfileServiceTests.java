package com.moneyup.backend.service;

import com.moneyup.backend.Repository.ProfilePictureRepository;
import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ProfileServiceTests {
    private UserRepository users;
    private PasswordEncoder encoder;
    private ProfilePictureRepository pictures;
    private FindByIndexNameSessionRepository<Session> sessions;
    private DataCache cache;
    private MfaService mfa;
    private ProfileService service;
    private User user;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setup() {
        users = mock(UserRepository.class);
        encoder = mock(PasswordEncoder.class);
        pictures = mock(ProfilePictureRepository.class);
        sessions = mock(FindByIndexNameSessionRepository.class);
        cache = mock(DataCache.class);
        mfa = mock(MfaService.class);
        service = new ProfileService(users, encoder, pictures, sessions, cache, mfa);
        user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername("alice");
        user.setEmail("a@example.com");
        user.setPasswordHash("hash");
        when(users.findByPrincipal("alice")).thenReturn(Optional.of(user));
        when(encoder.matches("right", "hash")).thenReturn(true);
        when(sessions.findByPrincipalName("alice"))
                .thenReturn(Map.of("current", mock(Session.class), "other", mock(Session.class)));
    }

    @Test
    void updateRejectsTakenUsernameAndEmailButAllowsKeepingYourOwn() {
        when(users.existsByUsername("bob")).thenReturn(true);
        when(users.existsByEmail("b@example.com")).thenReturn(true);
        assertEquals(HttpStatus.CONFLICT, status(() -> service.update("alice", "bob", "a@example.com")));
        assertEquals(HttpStatus.CONFLICT, status(() -> service.update("alice", "alice", "b@example.com")));
        assertEquals("alice", service.update("alice", "alice", "a@example.com").username());
    }

    @Test
    void emailCannotChangeWhileCodesAreSentToIt() {
        when(mfa.isEnabled("alice")).thenReturn(true);
        assertEquals(HttpStatus.CONFLICT, status(() -> service.update("alice", "alice", "new@example.com")));
        assertEquals("a@example.com", user.getEmail());
        assertEquals("alicia", service.update("alice", "alicia", "A@example.com").username()); // same address
    }

    @Test
    void changePasswordNeedsTheCurrentPasswordAndLogsOutOtherSessionsOnly() {
        when(encoder.encode("new-password")).thenReturn("newhash");
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.changePassword("alice", "wrong", "new-password", "current")));
        assertEquals("hash", user.getPasswordHash());
        verify(sessions, never()).deleteById(any());

        service.changePassword("alice", "right", "new-password", "current");
        assertEquals("newhash", user.getPasswordHash());
        verify(sessions).deleteById("other");
        verify(sessions, never()).deleteById("current");
    }

    @Test
    void pictureMustBeASmallAllowedImage() {
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.setPicture("alice", "text/html", new byte[10])));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.setPicture("alice", "image/png", new byte[1_000_001])));
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.setPicture("alice", "image/png", new byte[0])));
        service.setPicture("alice", "image/png", new byte[10]);
        verify(pictures).save(any());
    }

    @Test
    void deleteAccountNeedsThePasswordThenDeletesTheUserAndAllItsSessions() {
        assertEquals(HttpStatus.BAD_REQUEST, status(() -> service.deleteAccount("alice", "wrong")));
        verify(users, never()).delete(any());

        service.deleteAccount("alice", "right");
        verify(users).delete(user); // the database cascades the rest
        verify(cache).evict("alice");
        verify(sessions).deleteById("current");
        verify(sessions).deleteById("other");
    }

    private HttpStatus status(org.junit.jupiter.api.function.Executable call) {
        return HttpStatus.valueOf(assertThrows(ResponseStatusException.class, call).getStatusCode().value());
    }
}
