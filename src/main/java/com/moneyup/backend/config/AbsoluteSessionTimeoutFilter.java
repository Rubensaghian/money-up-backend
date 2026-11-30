package com.moneyup.backend.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;

/**
 * Absolute session lifetime (OWASP): a session older than the limit is invalidated however active it is.
 * The idle timeout is server.servlet.session.timeout. Runs after Spring Session's filter (order MIN+50) and
 * before Spring Security, so protected routes answer 401 (the frontend then sends the user to login)
 * while login/signup/CSRF/webhook/static routes are unaffected.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
public class AbsoluteSessionTimeoutFilter extends OncePerRequestFilter {
    private final Duration maxAge;
    private final Clock clock;

    @Autowired
    public AbsoluteSessionTimeoutFilter(@Value("${moneyup.session.absolute-timeout:30d}") Duration maxAge) {
        this(maxAge, Clock.systemUTC());
    }

    AbsoluteSessionTimeoutFilter(Duration maxAge, Clock clock) {
        this.maxAge = maxAge;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpSession session = request.getSession(false);
        if (session != null && clock.millis() - session.getCreationTime() > maxAge.toMillis()) {
            session.invalidate();
        }
        chain.doFilter(request, response);
    }
}
