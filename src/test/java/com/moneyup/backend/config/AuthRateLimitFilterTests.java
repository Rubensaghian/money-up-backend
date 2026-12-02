package com.moneyup.backend.config;

import com.moneyup.backend.Repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

class AuthRateLimitFilterTests {
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final AuthRateLimitFilter filter = new AuthRateLimitFilter(mock(UserRepository.class), new Clock() {
        public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(java.time.ZoneId zone) { return this; }
        public Instant instant() { return Instant.ofEpochMilli(now.get()); }
    });

    private int post(String path, String ip, String username) throws Exception {
        var request = new MockHttpServletRequest("POST", path);
        request.setRemoteAddr(ip);
        request.setContent(("{\"username\":\"" + username + "\",\"password\":\"x\"}").getBytes());
        var response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }

    @Test
    void throttlesPerIpAndRecoversAfterWindow() throws Exception {
        for (int i = 0; i < AuthRateLimitFilter.LIMIT; i++) assertEquals(200, post("/api/auth/login", "1.1.1.1", "u" + i));
        assertEquals(429, post("/api/auth/login", "1.1.1.1", "fresh"));
        assertEquals(200, post("/api/auth/login", "2.2.2.2", "other"));
        now.addAndGet(60_000);
        assertEquals(200, post("/api/auth/login", "1.1.1.1", "fresh"));
    }

    @Test
    void throttlesPerUsernameAcrossIps() throws Exception {
        for (int i = 0; i < AuthRateLimitFilter.LIMIT; i++) assertEquals(200, post("/api/auth/signup", "9.9.9." + i, "Alice"));
        assertEquals(429, post("/api/auth/signup", "8.8.8.8", "alice"));
    }

    @Test
    void nonTextUsernamesCountTowardTheSameUser() throws Exception {
        for (int i = 0; i < AuthRateLimitFilter.LIMIT; i++) {
            var request = new MockHttpServletRequest("POST", "/api/auth/login");
            request.setRemoteAddr("9.9.9." + i);
            request.setContent("{\"username\":12345,\"password\":\"x\"}".getBytes());
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, new MockFilterChain());
            assertEquals(200, response.getStatus());
        }
        assertEquals(429, post("/api/auth/login", "8.8.8.8", "12345"));
    }

    @Test
    void encodedPathsAreStillLimited() throws Exception {
        for (int i = 0; i < AuthRateLimitFilter.LIMIT; i++) assertEquals(200, post("/api/auth/%6Cogin", "1.1.1.1", "u" + i));
        assertEquals(429, post("/api/auth/login", "1.1.1.1", "fresh"));
    }

    @Test
    void codeCountOutlivesTheSweepOfShorterWindows() throws Exception {
        var session = new org.springframework.mock.web.MockHttpSession();
        session.setAttribute(com.moneyup.backend.service.MfaService.PENDING_LOGIN,
                new com.moneyup.backend.service.MfaService.PendingLogin(java.util.UUID.randomUUID(), "x", 0));
        java.util.concurrent.Callable<Integer> attempt = () -> {
            var request = new MockHttpServletRequest("POST", "/api/auth/login/mfa");
            request.setSession(session);
            request.setRemoteAddr("5.5.5.5");
            var response = new MockHttpServletResponse();
            // a wrong code: only failures stay counted
            filter.doFilter(request, response, (req, res) -> ((MockHttpServletResponse) res).setStatus(400));
            return response.getStatus();
        };
        for (int i = 0; i < AuthRateLimitFilter.CODE_LIMIT; i++) assertEquals(400, attempt.call());
        now.addAndGet(61_000);
        for (int i = 0; i <= 10_001; i++) post("/api/auth/login", "ip" + i, "user" + i); // triggers the sweep
        assertEquals(429, attempt.call());
        now.addAndGet(15 * 60_000);
        assertEquals(400, attempt.call());
    }

    @Test
    void ignoresOtherPaths() throws Exception {
        for (int i = 0; i < 20; i++) assertEquals(200, post("/api/budgets", "1.1.1.1", "alice"));
    }
}
