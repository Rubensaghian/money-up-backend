package com.moneyup.backend;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

// ./gradlew migrationTest. DROPS schema app, so only a localhost database is accepted.
// Context startup is itself the check that Flyway runs and ddl-auto=validate passes on an empty database.
@Tag("migration")
@SpringBootTest
class MigrationTests {

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		String url = System.getenv("MIGRATION_TEST_DB_URL");
		if (url == null || !url.matches("jdbc:postgresql://(localhost|127\\.0\\.0\\.1)(:\\d+)?/.*")) {
			throw new IllegalStateException("Set MIGRATION_TEST_DB_URL to a throwaway localhost Postgres JDBC URL");
		}
		reset(new JdbcTemplate(new DriverManagerDataSource(url)));
		// These outrank any local .env, so no real service is configured.
		registry.add("spring.datasource.url", () -> url);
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

	@Autowired Flyway flyway;
	@Autowired JdbcTemplate jdbc;

	@Test
	void freshDatabaseRunsEveryMigration() {
		reset(jdbc);
		flyway.migrate();

		assertEquals(List.of("0", "1", "2", "3", "4", "5"), jdbc.queryForList(
				"select version from app.flyway_schema_history where type = 'SQL' order by installed_rank", String.class));
	}

	// A database set up by hand before Flyway: no history table, and only the files up to `applied` were run.
	@ParameterizedTest
	@ValueSource(strings = {"0", "2", "5"})
	void handMadeDatabaseReachesTheSameSchema(String applied) {
		reset(jdbc);
		flyway.migrate();
		List<String> fresh = schema();

		reset(jdbc);
		Flyway.configure().configuration(flyway.getConfiguration()).target(applied).load().migrate();
		jdbc.execute("drop table app.flyway_schema_history");
		jdbc.execute("insert into app.\"user\" (id, email, username, password_hash) values ('00000000-0000-0000-0000-000000000001', 'a@b.c', 'a', 'x')");
		jdbc.execute("insert into app.budget (user_id, \"interval\", amount, name) select id, 'MONTHLY', 1, n from app.\"user\", (values ('a'), ('b')) v(n)");
		if (applied.equals("5")) {
			jdbc.execute("update app.budget set is_default = true where name = 'b'"); // user's own choice
		}

		flyway.migrate();

		assertEquals(fresh, schema());
		assertEquals(applied.equals("5") ? "b" : "a",
				jdbc.queryForObject("select name from app.budget where is_default", String.class));
	}

	private static void reset(JdbcTemplate jdbc) {
		jdbc.execute("drop schema if exists app cascade");
	}

	// Columns, constraints and indexes. Column order is ignored.
	private List<String> schema() {
		return jdbc.queryForList("""
				select concat_ws(' ', table_name, column_name, data_type, is_nullable, column_default)
				  from information_schema.columns where table_schema = 'app' and table_name <> 'flyway_schema_history'
				union all
				select concat_ws(' ', conrelid::regclass, conname, pg_get_constraintdef(oid))
				  from pg_constraint where connamespace = 'app'::regnamespace and conrelid::regclass::text not like '%flyway%'
				union all
				select indexdef from pg_indexes where schemaname = 'app' and tablename <> 'flyway_schema_history'
				order by 1""", String.class);
	}
}
