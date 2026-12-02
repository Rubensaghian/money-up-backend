package com.moneyup.backend.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import io.sentry.Sentry;
import io.sentry.SentryEvent;
import io.sentry.SentryOptions;
import io.sentry.logback.SentryAppender;
import io.sentry.protocol.Message;
import io.sentry.protocol.SentryException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import java.util.function.Consumer;

/** Sends every ERROR log to Sentry when SENTRY_DSN is set; does nothing otherwise. */
@Configuration
public class ErrorMonitoringConfig {
    private static final Logger log = LoggerFactory.getLogger(ErrorMonitoringConfig.class);
    static final String APPENDER = "sentry";

    public ErrorMonitoringConfig(@Value("${moneyup.sentry.dsn:}") String dsn) {
        if (dsn.isBlank()) return;
        try {
            start(dsn.trim(), options -> { });
        } catch (RuntimeException e) {
            // a bad DSN must not take the app down; the message would echo the DSN, so log the type only
            log.warn("Error monitoring is off: Sentry did not start ({})", e.getClass().getSimpleName());
        }
    }

    static void start(String dsn, Consumer<SentryOptions> extra) {
        Sentry.init(options -> {
            options.setDsn(dsn);
            options.setSendDefaultPii(false);
            options.setAttachServerName(false);
            options.setEnableAutoSessionTracking(false);
            options.setSendClientReports(false);
            options.setBeforeBreadcrumb((breadcrumb, hint) -> null);
            options.setBeforeSend((event, hint) -> scrub(event));
            extra.accept(options);
        });
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        SentryAppender appender = new SentryAppender();
        appender.setName(APPENDER);
        appender.setContext(context);
        appender.setMinimumEventLevel(Level.ERROR);
        appender.setMinimumBreadcrumbLevel(Level.OFF);
        appender.start();
        context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).addAppender(appender);
    }

    /**
     * Bank data: build a new event from an allowlist (types and stack frames) so nothing else can leak.
     * Exception messages and log arguments are dropped because they can hold emails, usernames or tokens.
     */
    private static SentryEvent scrub(SentryEvent event) {
        String logger = event.getLogger();
        boolean ours = logger != null && logger.startsWith("com.moneyup.");
        // a library's error with no exception is only a free-text message, so nothing safe is left to send
        if (!ours && (event.getExceptions() == null || event.getExceptions().isEmpty())) return null;

        SentryEvent safe = new SentryEvent(event.getTimestamp());
        safe.setEventId(event.getEventId());
        safe.setLevel(event.getLevel());
        safe.setLogger(logger);
        safe.setPlatform(event.getPlatform());
        safe.setSdk(event.getSdk());
        safe.setRelease(event.getRelease());
        safe.setEnvironment(event.getEnvironment());
        if (event.getExceptions() != null) {
            for (SentryException exception : event.getExceptions()) {
                exception.setValue(null);
                exception.setMechanism(null);
            }
            safe.setExceptions(event.getExceptions());
        }
        // only our own templates are constant text; libraries concatenate values into theirs
        if (ours && event.getMessage() != null) {
            Message message = new Message();
            message.setMessage(event.getMessage().getMessage());
            safe.setMessage(message);
        }
        return safe;
    }
}
