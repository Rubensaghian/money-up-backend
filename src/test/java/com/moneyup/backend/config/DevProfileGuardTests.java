package com.moneyup.backend.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DevProfileGuardTests {

    private static MockEnvironment local() {
        return new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://localhost:55433/moneyup")
                .withProperty("plaid.environment", "SANDBOX");
    }

    @Test
    void allowsLocalDatabaseAndSandbox() {
        assertDoesNotThrow(() -> DevProfileGuard.check(local()));
    }

    // Loads the real property files: the shared settings must apply to dev, and the .env import must not.
    @Test
    void devProfileKeepsSharedSettingsAndSkipsDotEnv() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        ConfigDataEnvironmentPostProcessor.applyTo(environment, null, null, "dev");

        assertEquals("app", environment.getProperty("spring.flyway.schemas"));
        assertEquals("true", environment.getProperty("spring.flyway.enabled"));
        assertNull(environment.getProperty("spring.config.import"));
        assertEquals("", environment.getProperty("moneyup.sentry.dsn"));
        assertDoesNotThrow(() -> DevProfileGuard.check(environment));
    }

    @ParameterizedTest
    @CsvSource({
            "spring.datasource.url, jdbc:postgresql://db.example.supabase.co:5432/postgres",
            "spring.datasource.url, jdbc:postgresql://localhost.example.com/postgres",
            "spring.datasource.url, 'jdbc:postgresql://localhost,db.example.com/postgres'",
            "spring.datasource.url, jdbc:postgresql://localhost/postgres?host=db.example.com",
            "spring.datasource.hikari.jdbc-url, jdbc:postgresql://db.example.com/postgres",
            "spring.flyway.url, jdbc:postgresql://db.example.com/postgres",
            "plaid.environment, PRODUCTION",
            "SENTRY_DSN, https://key@sentry.example.com/1",
            "moneyup.sentry.dsn, https://key@sentry.example.com/1"
    })
    void refusesRealServices(String key, String value) {
        MockEnvironment environment = local().withProperty(key, value);
        assertThrows(IllegalStateException.class, () -> DevProfileGuard.check(environment));
    }
}
