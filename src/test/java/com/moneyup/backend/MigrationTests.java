package com.moneyup.backend;

import com.moneyup.backend.dto.SignupRequest;
import com.moneyup.backend.service.MfaService;
import com.moneyup.backend.service.ProfileService;
import com.moneyup.backend.service.UserService;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

// Context startup is itself the check that Flyway runs and ddl-auto=validate passes on an empty database.
class MigrationTests extends PostgresTest {

	@Autowired Flyway flyway;
	@Autowired JdbcTemplate jdbc;
	@Autowired MfaService mfa;
	@Autowired UserService users;
	@Autowired ProfileService profile;

	@Test
	void freshDatabaseRunsEveryMigration() {
		reset(jdbc);
		flyway.migrate();

		assertEquals(List.of("0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10"), jdbc.queryForList(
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

	@Test
	void emailsAreLowerCasedUnlessTwoAccountsWouldCollide() {
		reset(jdbc);
		Flyway.configure().configuration(flyway.getConfiguration()).target("7").load().migrate();
		String insert = "insert into app.\"user\" (email, username, password_hash) values (?, ?, 'x')";
		jdbc.update(insert, "Alice@X.com", "a");
		jdbc.update(insert, "alice@x.com", "b");
		assertThrows(FlywayException.class, flyway::migrate);

		jdbc.update("delete from app.\"user\" where username = 'b'");
		flyway.migrate();

		assertEquals("alice@x.com", jdbc.queryForObject("select email from app.\"user\"", String.class));
		assertThrows(DuplicateKeyException.class, () -> jdbc.update(insert, "ALICE@x.com", "c"));
	}

	// The SQL behind MfaService, which mocked repositories cannot prove.
	@Test
	void mfaEnrollmentTurnsOnOnceAndIsDeletedWithTheAccount() {
		reset(jdbc);
		Flyway.configure().configuration(flyway.getConfiguration()).target("9").load().migrate();
		users.registerUser(signup());
		String carol = jdbc.queryForObject("select id::text from app.\"user\"", String.class);
		// an authenticator setup that was started but never confirmed
		jdbc.update("insert into app.user_mfa (user_id, secret_encrypted) values (?::uuid, 'old')", carol);
		flyway.migrate();
		assertFalse(mfa.isEnabled(carol));

		var pending = new MfaService.PendingEnrollment(java.util.UUID.fromString(carol), "carol@example.com",
				Long.MAX_VALUE, sha256("123456"));
		mfa.enable(carol, pending, "123456", "current");
		assertTrue(mfa.isEnabled(carol));
		assertEquals(409, assertThrows(ResponseStatusException.class,
				() -> mfa.enable(carol, pending, "123456", "current")).getStatusCode().value());

		mfa.disable(carol, "test-password");
		mfa.enable(carol, pending, "123456", "current"); // a fresh row has no secret
		profile.deleteAccount(carol, "test-password");
		assertEquals(0, jdbc.queryForObject("select count(*) from app.user_mfa", Integer.class));
	}

	private static String sha256(String value) {
		try {
			return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
					.digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
		} catch (java.security.NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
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
