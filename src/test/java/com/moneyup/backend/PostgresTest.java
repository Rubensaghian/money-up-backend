package com.moneyup.backend;

import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

// ./gradlew dbTest (needs Docker). Flyway builds the schema in a throwaway Postgres; ddl-auto=validate checks the entities.
@Tag("db")
@SpringBootTest
abstract class PostgresTest {

	// One container for the whole run; Testcontainers removes it when the JVM exits.
	private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17");

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		POSTGRES.start(); // no-op once running
		// These outrank any local .env, so no real service is configured.
		registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
		registry.add("spring.datasource.username", POSTGRES::getUsername);
		registry.add("spring.datasource.password", POSTGRES::getPassword);
		registry.add("spring.flyway.enabled", () -> "true");
		registry.add("plaid.client-id", () -> "test");
		registry.add("plaid.secret", () -> "test");
		registry.add("plaid.environment", () -> "SANDBOX");
		registry.add("plaid.webhook", () -> "http://localhost/webhook");
		registry.add("moneyup.token-encryption.secret", () -> "test");
		registry.add("moneyup.token-encryption.salt", () -> "0123456789abcdef");
		registry.add("spring.mail.host", () -> "localhost");
		registry.add("spring.mail.username", () -> "test");
		registry.add("NOTIFICATION_EMAIL", () -> "test@example.com");
		registry.add("spring.mail.password", () -> "test");
		registry.add("moneyup.sync-all", () -> "false");
	}
}
