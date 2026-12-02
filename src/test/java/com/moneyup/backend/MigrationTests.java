package com.moneyup.backend;

import com.moneyup.backend.dto.SignupRequest;
import com.moneyup.backend.service.MfaService;
import com.moneyup.backend.service.ProfileService;
import com.moneyup.backend.service.Totp;
import com.moneyup.backend.service.UserService;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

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
	@Autowired MfaService mfa;
	@Autowired UserService users;
	@Autowired ProfileService profile;
	@Autowired TextEncryptor encryptor;

	@Test
	void freshDatabaseRunsEveryMigration() {
		reset(jdbc);
		flyway.migrate();

		assertEquals(List.of("0", "1", "2", "3", "4", "5", "6"), jdbc.queryForList(
				"select version from app.flyway_schema_history where type = 'SQL' order by installed_rank", String.class));
	}

	// A database set up by hand before Flyway: no history table, and only the files up to `applied` were run.
	@ParameterizedTest
	@ValueSource(strings = {"0", "2", "5", "6"})
	void handMadeDatabaseReachesTheSameSchema(String applied) {
		reset(jdbc);
		flyway.migrate();
		List<String> fresh = schema();

		reset(jdbc);
		Flyway.configure().configuration(flyway.getConfiguration()).target(applied).load().migrate();
		jdbc.execute("drop table app.flyway_schema_history");
		jdbc.execute("insert into app.\"user\" (id, email, username, password_hash) values ('00000000-0000-0000-0000-000000000001', 'a@b.c', 'a', 'x')");
		jdbc.execute("insert into app.budget (user_id, \"interval\", amount, name) select id, 'MONTHLY', 1, n from app.\"user\", (values ('a'), ('b')) v(n)");
		if (applied.equals("5") || applied.equals("6")) {
			jdbc.execute("update app.budget set is_default = true where name = 'b'"); // user's own choice
		}

		flyway.migrate();

		assertEquals(fresh, schema());
		assertEquals(applied.equals("5") || applied.equals("6") ? "b" : "a",
				jdbc.queryForObject("select name from app.budget where is_default", String.class));
	}

	// The atomic SQL behind MfaService, which mocked repositories cannot prove.
	@Test
	void mfaCodesAreSpentExactlyOnceEvenConcurrently() throws Exception {
		reset(jdbc);
		flyway.migrate();
		users.registerUser(signup());

		String secret = mfa.setup("carol", "test-password").secret();
		assertFalse(mfa.isEnabled("carol"));
		mfa.setup("carol", "test-password"); // restarting an unconfirmed enrollment replaces the secret
		byte[] key = java.util.HexFormat.of().parseHex(encryptor.decrypt(
				jdbc.queryForObject("select secret_encrypted from app.user_mfa", String.class)));
		assertNotEquals(secret, Totp.base32(key));

		long step = System.currentTimeMillis() / 30_000;
		List<String> codes = mfa.enable("carol", Totp.code(key, step - 1, 6), "current");
		assertEquals(409, assertThrows(ResponseStatusException.class,
				() -> mfa.setup("carol", "test-password")).getStatusCode().value());
		assertEquals(10, mfa.status("carol").recoveryCodesRemaining());

		var pending = mfa.startLogin("carol").orElseThrow();
		assertEquals(1, successes(pending, Totp.code(key, System.currentTimeMillis() / 30_000, 6)));
		assertEquals(1, successes(pending, codes.getFirst()));
		assertEquals(9, mfa.status("carol").recoveryCodesRemaining());

		String rows = "select (select count(*) from app.user_mfa) + (select count(*) from app.mfa_recovery_code)";
		assertEquals(10, jdbc.queryForObject(rows, Integer.class)); // 1 secret + 9 unused codes
		profile.deleteAccount("carol", "test-password");
		assertEquals(0, jdbc.queryForObject("select count(*) from app.\"user\"", Integer.class));
		assertEquals(0, jdbc.queryForObject(rows, Integer.class));
	}

	private int successes(MfaService.PendingLogin pending, String code) throws Exception {
		try (var pool = Executors.newFixedThreadPool(8)) {
			Callable<Integer> attempt = () -> {
				try {
					mfa.completeLogin(pending, code);
					return 1;
				} catch (ResponseStatusException e) {
					return 0;
				}
			};
			int total = 0;
			for (var result : pool.invokeAll(Collections.nCopies(8, attempt))) total += result.get();
			return total;
		}
	}

	private static SignupRequest signup() {
		return new ObjectMapper().readValue(
				"{\"username\":\"carol\",\"email\":\"carol@example.com\",\"password\":\"test-password\"}", SignupRequest.class);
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
