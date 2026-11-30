package com.moneyup.backend.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class AbsoluteSessionTimeoutFilterTests {
    private static final Duration LIMIT = Duration.ofDays(30);

    private MockHttpSession run(Duration sessionAge, boolean withSession) throws Exception {
        MockHttpSession session = new MockHttpSession();
        Clock clock = Clock.fixed(Instant.ofEpochMilli(session.getCreationTime()).plus(sessionAge), ZoneOffset.UTC);
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (withSession) request.setSession(session);
        MockFilterChain chain = new MockFilterChain();
        new AbsoluteSessionTimeoutFilter(LIMIT, clock).doFilter(request, new MockHttpServletResponse(), chain);
        assertNotNull(chain.getRequest(), "request must continue down the chain");
        return session;
    }

    @Test
    void sessionOlderThanTheLimitIsInvalidated() throws Exception {
        assertTrue(run(LIMIT.plusMinutes(1), true).isInvalid());
    }

    @Test
    void youngerSessionIsKept() throws Exception {
        assertFalse(run(LIMIT.minusMinutes(1), true).isInvalid());
    }

    @Test
    void requestWithoutASessionDoesNotCreateOne() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        new AbsoluteSessionTimeoutFilter(LIMIT).doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        assertNull(request.getSession(false));
    }
}
