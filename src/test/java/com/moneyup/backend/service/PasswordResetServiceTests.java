package com.moneyup.backend.service;

import com.moneyup.backend.EmailNotificationSender;
import com.moneyup.backend.PasswordResetToken;
import com.moneyup.backend.Repository.PasswordResetTokenRepository;
import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PasswordResetServiceTests {
    private final Instant now = Instant.parse("2026-11-14T12:00:00Z");
    private UserRepository users;
    private PasswordResetTokenRepository tokens;
    private PasswordEncoder encoder;
    private EmailNotificationSender sender;
    private FindByIndexNameSessionRepository<Session> sessions;
    private PasswordResetService service;
    private User user;

    @BeforeEach
    void setup() {
        users = mock(UserRepository.class);
        tokens = mock(PasswordResetTokenRepository.class);
        encoder = mock(PasswordEncoder.class);
        sender = mock(EmailNotificationSender.class);
        sessions = mock(FindByIndexNameSessionRepository.class);
        service = new PasswordResetService(users, tokens, encoder, sender, sessions,
                Clock.fixed(now, ZoneOffset.UTC), "http://app");
        user = new User();
        user.setId(UUID.randomUUID());
        user.setEmail("a@example.com");
        user.setUsername("alice");
        when(users.findByEmail("a@example.com")).thenReturn(Optional.of(user));
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        when(encoder.encode("new-password")).thenReturn("hashed");
    }

    /** Requests a reset and returns the stored row plus the raw token that was emailed. */
    private record Issued(PasswordResetToken row, String token) {}

    private Issued issue() throws Exception {
        service.requestReset("a@example.com");
        var row = ArgumentCaptor.forClass(PasswordResetToken.class);
        verify(tokens).save(row.capture());
        var body = ArgumentCaptor.forClass(String.class);
        verify(sender, timeout(2000)).send(eq("a@example.com"), anyString(), body.capture()); // sent async
        Matcher m = Pattern.compile("token=([\\w-]+)").matcher(body.getValue());
        assertTrue(m.find());
        when(tokens.findByTokenHash(row.getValue().getTokenHash())).thenReturn(Optional.of(row.getValue()));
        return new Issued(row.getValue(), m.group(1));
    }

    @Test
    void unknownEmailIsSilent() throws Exception {
        service.requestReset("nobody@example.com");
        verifyNoInteractions(tokens, sender);
    }

    @Test
    void emailedTokenResetsThePasswordOnceAndOnlyItsHashIsStored() throws Exception {
        var issued = issue();
        assertNotEquals(issued.token(), issued.row().getTokenHash());
        service.reset(issued.token(), "new-password");
        assertEquals("hashed", user.getPasswordHash());
        verify(sessions).findByPrincipalName(user.getId().toString());
        assertEquals(now, issued.row().getUsedAt());
        assertStatus(() -> service.reset(issued.token(), "new-password"));
    }

    @Test
    void resetLogsOutTheUsersOtherSessionsAndANewRequestReplacesOldTokens() throws Exception {
        when(sessions.findByPrincipalName(user.getId().toString())).thenReturn(java.util.Map.of("s1", mock(Session.class), "s2", mock(Session.class)));
        var issued = issue();
        verify(tokens).deleteAllByUserId(user.getId());
        service.reset(issued.token(), "new-password");
        verify(sessions).deleteById("s1");
        verify(sessions).deleteById("s2");
    }

    @Test
    void expiredAndUnknownTokensAreRejected() throws Exception {
        var issued = issue();
        issued.row().setExpiresAt(now);
        assertStatus(() -> service.reset(issued.token(), "new-password"));
        assertStatus(() -> service.reset("bogus", "new-password"));
        assertNull(user.getPasswordHash());
    }

    private void assertStatus(org.junit.jupiter.api.function.Executable call) {
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class, call).getStatusCode());
    }
}
