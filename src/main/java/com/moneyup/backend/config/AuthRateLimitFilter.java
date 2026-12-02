package com.moneyup.backend.config;

import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.service.MfaService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.Principal;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// shortcut: in-memory fixed limits (10/min per IP, 10/min per username or user; MFA codes 5 failures per 15 min per user),
// single instance and reset by a restart; move to a shared store (Redis) if scaled out.
@Component
// Runs just AFTER the Spring Security chain: the password-confirm endpoints need the session's authenticated user.
@Order(SecurityFilterProperties.DEFAULT_FILTER_ORDER + 1)
public class AuthRateLimitFilter extends OncePerRequestFilter {
    static final int LIMIT = 10;
    private static final long WINDOW_MS = 60_000;
    // Much stricter: at 10/min a password holder gets ~14,000 six-digit guesses a day.
    static final int CODE_LIMIT = 5;
    private static final long CODE_WINDOW_MS = 15 * 60_000;
    private static final int MAX_BODY = 4096;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    // Matched like MVC matches (decoded path), so e.g. /api/auth/%6Cogin can't slip past.
    private static final RequestMatcher PUBLIC_AUTH = new OrRequestMatcher(
            matcher(HttpMethod.POST, "/api/auth/login"), matcher(HttpMethod.POST, "/api/auth/signup"),
            matcher(HttpMethod.POST, "/api/auth/forgot-password"), matcher(HttpMethod.POST, "/api/auth/reset-password"));
    private static final RequestMatcher PASSWORD_CONFIRM = new OrRequestMatcher(
            matcher(HttpMethod.PUT, "/api/profile/password"), matcher(HttpMethod.DELETE, "/api/profile"),
            matcher(HttpMethod.POST, "/api/profile/mfa/setup"));
    private static final RequestMatcher LOGIN_CODE = matcher(HttpMethod.POST, "/api/auth/login/mfa");
    // Every place a code can be guessed shares one per-user count.
    private static final RequestMatcher CODE = new OrRequestMatcher(LOGIN_CODE,
            matcher(HttpMethod.POST, "/api/profile/mfa/enable"), matcher(HttpMethod.POST, "/api/profile/mfa/disable"),
            matcher(HttpMethod.POST, "/api/profile/mfa/recovery-codes"));

    private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();
    private final UserRepository users;
    private final Clock clock;

    @Autowired
    public AuthRateLimitFilter(UserRepository users) {
        this(users, Clock.systemUTC());
    }

    AuthRateLimitFilter(UserRepository users, Clock clock) {
        this.users = users;
        this.clock = clock;
    }

    private static RequestMatcher matcher(HttpMethod method, String path) {
        return PathPatternRequestMatcher.withDefaults().matcher(method, path);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !PUBLIC_AUTH.matches(request) && !PASSWORD_CONFIRM.matches(request) && !CODE.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (CODE.matches(request)) {
            limitCode(request, response, chain);
            return;
        }
        if (PASSWORD_CONFIRM.matches(request)) {
            if (allowPasswordConfirm(request)) chain.doFilter(request, response);
            else tooManyAttempts(response, WINDOW_MS);
            return;
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        boolean tooBig = body.length > MAX_BODY;
        String username = tooBig ? null : usernameOf(body);

        // getRemoteAddr is the real client IP only when the container's forwarded-header handling (native) trusts the proxy
        boolean limited = !allow("ip:" + request.getRemoteAddr())
                | (username != null && !allow("user:" + username.toLowerCase()));
        if (limited) {
            tooManyAttempts(response, WINDOW_MS);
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

    // Own buckets, so anonymous login attempts naming a user can't block that user's password change.
    private boolean allowPasswordConfirm(HttpServletRequest request) {
        boolean allowed = allow("confirm-ip:" + request.getRemoteAddr());
        Principal principal = request.getUserPrincipal();
        if (principal == null) return allowed;
        return allow("confirm-user:" + userKey(principal)) & allowed;
    }

    // The slot is taken before the code is checked (parallel guesses stay bounded) and given back unless it failed.
    private void limitCode(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String user = codeUser(request); // read first: a successful login removes the pending state
        String key = user == null ? null : "mfa-user:" + user; // no user means the request is rejected anyway
        if (!allow("mfa-ip:" + request.getRemoteAddr())) {
            tooManyAttempts(response, WINDOW_MS);
            return;
        }
        if (key != null && !allow(key, CODE_LIMIT, CODE_WINDOW_MS)) {
            tooManyAttempts(response, CODE_WINDOW_MS);
            return;
        }
        chain.doFilter(request, response);
        // 401 is a stale pending login: no code was checked, and counting it would let one lock the owner out.
        if (key != null && (response.getStatus() < 400 || response.getStatus() == 401)) {
            Deque<Long> times = hits.get(key);
            if (times != null) {
                synchronized (times) { times.pollLast(); }
            }
        }
    }

    // The user id held server side, so restarting the login or using a new session resets nothing.
    private String codeUser(HttpServletRequest request) {
        String user = null;
        if (LOGIN_CODE.matches(request)) {
            var session = request.getSession(false);
            if (session != null && session.getAttribute(MfaService.PENDING_LOGIN) instanceof MfaService.PendingLogin pending) {
                user = String.valueOf(pending.userId());
            }
        } else if (request.getUserPrincipal() != null) {
            user = userKey(request.getUserPrincipal());
        }
        return user;
    }

    // Keyed by id, not name: renaming needs no password and must not reset the count.
    private String userKey(Principal principal) {
        return users.findByUsername(principal.getName())
                .map(found -> String.valueOf(found.getId())).orElse(principal.getName());
    }

    private static void tooManyAttempts(HttpServletResponse response, long windowMs) throws IOException {
        response.setStatus(429);
        response.setHeader("Retry-After", String.valueOf(windowMs / 1000));
        response.setContentType("application/json");
        response.getWriter().write("{\"message\":\"Too many attempts. Please try again later.\"}");
    }

    private static String usernameOf(byte[] body) {
        try {
            JsonNode name = MAPPER.readTree(body).get("username");
            // any scalar: the app binds {"username":12345} to the string "12345"
            return name != null && name.isValueNode() && !name.isNull() ? name.asText() : null;
        } catch (RuntimeException e) {
            return null; // controller will reject malformed JSON
        }
    }

    private boolean allow(String key) {
        return allow(key, LIMIT, WINDOW_MS);
    }

    private boolean allow(String key, int limit, long windowMs) {
        long now = clock.millis();
        if (hits.size() > 10_000) { // bound memory against random-username floods
            hits.entrySet().removeIf(e -> {
                long keep = e.getKey().startsWith("mfa-user:") ? CODE_WINDOW_MS : WINDOW_MS;
                synchronized (e.getValue()) { return e.getValue().isEmpty() || now - e.getValue().peekLast() >= keep; }
            });
        }
        Deque<Long> times = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && now - times.peekFirst() >= windowMs) times.pollFirst();
            if (times.size() >= limit) return false;
            times.addLast(now);
            return true;
        }
    }
}
