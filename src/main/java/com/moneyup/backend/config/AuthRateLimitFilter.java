package com.moneyup.backend.config;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// shortcut: in-memory fixed limits (10/min per IP, 10/min per username), single instance only; move to a shared store (Redis) if scaled out.
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AuthRateLimitFilter extends OncePerRequestFilter {
    static final int LIMIT = 10;
    private static final long WINDOW_MS = 60_000;
    private static final int MAX_BODY = 4096;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();
    private final Clock clock;

    public AuthRateLimitFilter() {
        this(Clock.systemUTC());
    }

    AuthRateLimitFilter(Clock clock) {
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !"POST".equals(request.getMethod())
                || !(path.equals("/api/auth/login") || path.equals("/api/auth/signup")
                || path.equals("/api/auth/forgot-password") || path.equals("/api/auth/reset-password"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        boolean tooBig = body.length > MAX_BODY;
        String username = tooBig ? null : usernameOf(body);

        // getRemoteAddr is the real client IP only when the container's forwarded-header handling (native) trusts the proxy
        boolean limited = !allow("ip:" + request.getRemoteAddr())
                | (username != null && !allow("user:" + username.toLowerCase()));
        if (limited) {
            response.setStatus(429);
            response.setHeader("Retry-After", "60");
            response.setContentType("application/json");
            response.getWriter().write("{\"message\":\"Too many attempts. Please try again later.\"}");
            return;
        }
        if (tooBig) {
            response.sendError(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            return;
        }
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override
            public ServletInputStream getInputStream() {
                var in = new ByteArrayInputStream(body);
                return new ServletInputStream() {
                    public boolean isFinished() { return in.available() == 0; }
                    public boolean isReady() { return true; }
                    public void setReadListener(ReadListener listener) { }
                    public int read() { return in.read(); }
                };
            }
        }, response);
    }

    private static String usernameOf(byte[] body) {
        try {
            JsonNode name = MAPPER.readTree(body).get("username");
            return name != null && name.isTextual() ? name.asText() : null;
        } catch (RuntimeException e) {
            return null; // controller will reject malformed JSON
        }
    }

    private boolean allow(String key) {
        long now = clock.millis();
        if (hits.size() > 10_000) { // bound memory against random-username floods
            hits.entrySet().removeIf(e -> {
                synchronized (e.getValue()) { return e.getValue().isEmpty() || now - e.getValue().peekLast() >= WINDOW_MS; }
            });
        }
        Deque<Long> times = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && now - times.peekFirst() >= WINDOW_MS) times.pollFirst();
            if (times.size() >= LIMIT) return false;
            times.addLast(now);
            return true;
        }
    }
}
