package com.moneyup.backend.config;

import ch.qos.logback.classic.LoggerContext;
import com.moneyup.backend.controller.PlaidExceptionHandler;
import io.sentry.Breadcrumb;
import io.sentry.Hint;
import io.sentry.Sentry;
import io.sentry.SentryEnvelope;
import io.sentry.SentryOptions;
import io.sentry.protocol.Request;
import io.sentry.protocol.User;
import io.sentry.transport.ITransport;
import io.sentry.transport.RateLimiter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ErrorMonitoringConfigTests {
    /** The exact bytes that would go over the network. */
    private final List<String> sent = new ArrayList<>();

    @AfterEach
    void stop() {
        root().detachAppender(ErrorMonitoringConfig.APPENDER);
        Sentry.close();
        MDC.clear();
    }

    private static ch.qos.logback.classic.Logger root() {
        return ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(Logger.ROOT_LOGGER_NAME);
    }

    private void startCapturing() {
        ErrorMonitoringConfig.start("https://key@example.invalid/1",
                options -> options.setTransportFactory((o, details) -> transport(o)));
    }

    private ITransport transport(SentryOptions options) {
        return new ITransport() {
            public void send(SentryEnvelope envelope, Hint hint) throws IOException {
                var out = new ByteArrayOutputStream();
                try {
                    options.getSerializer().serialize(envelope, out);
                } catch (Exception e) {
                    throw new IOException(e);
                }
                sent.add(out.toString(StandardCharsets.UTF_8));
            }
            public void flush(long timeoutMillis) { }
            public RateLimiter getRateLimiter() { return null; }
            public void close() { }
            public void close(boolean isRestarting) { }
        };
    }

    @Test
    void withoutDsnNothingStarts() {
        new ErrorMonitoringConfig("");
        assertFalse(Sentry.isEnabled());
        assertNull(root().getAppender(ErrorMonitoringConfig.APPENDER));
    }

    @Test
    void malformedDsnDoesNotStopStartup() {
        assertDoesNotThrow(() -> new ErrorMonitoringConfig("not a dsn"));
        assertNull(root().getAppender(ErrorMonitoringConfig.APPENDER));
    }

    @Test
    void sendsTypesAndStackButNoUserData() {
        startCapturing();
        Sentry.configureScope(scope -> {
            User user = new User();
            user.setUsername("SECRET-username");
            scope.setUser(user);
            Request request = new Request();
            request.setData(Map.of("password", "SECRET-body"));
            request.setCookies("SESSION=SECRET-cookie");
            request.setHeaders(Map.of("Authorization", "SECRET-header"));
            scope.setRequest(request);
            scope.setExtra("extra", "SECRET-extra");
            scope.setTag("tag", "SECRET-tag");
        });
        Sentry.addBreadcrumb(new Breadcrumb("SECRET-breadcrumb"));
        MDC.put("user", "SECRET-mdc");
        Logger log = LoggerFactory.getLogger("com.moneyup.backend.Example");
        log.info("SECRET-info");

        log.error("Sync failed for {}", "SECRET-argument",
                new IllegalStateException("SECRET-message", new IOException("SECRET-cause")));
        LoggerFactory.getLogger("org.apache.Library")
                .error("threw exception [SECRET-template]", new IllegalArgumentException("SECRET-library"));
        LoggerFactory.getLogger("org.hibernate.Library").error("Key (email)=(SECRET-sql) already exists");

        assertEquals(2, sent.size());
        String all = String.join("\n", sent);
        assertFalse(all.contains("SECRET"), all);
        assertTrue(all.contains("Sync failed for {}"));
        assertTrue(all.contains("IllegalStateException") && all.contains("IOException"));
        assertTrue(all.contains("sendsTypesAndStackButNoUserData"), "stack frames are kept");
    }

    @Test
    void handledPlaidFailuresAreSentButClientErrorsAreNot() {
        startCapturing();
        var handler = new PlaidExceptionHandler();
        handler.requestFailed(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        assertEquals(0, sent.size());
        handler.requestFailed(new ResponseStatusException(HttpStatus.BAD_GATEWAY));
        handler.plaidUnavailable(new IOException("down"));
        assertEquals(2, sent.size());
    }
}
