package com.moneyup.backend;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

// Needs the local database (docker compose up -d --wait), so it is opt-in: RUN_DB_TESTS=1 ./gradlew test
@EnabledIfEnvironmentVariable(named = "RUN_DB_TESTS", matches = ".+")
// The URL is pinned here so no environment variable can repoint it; the dev profile ignores .env.
@SpringBootTest(properties = "spring.datasource.url=jdbc:postgresql://localhost:55433/moneyup")
@ActiveProfiles("dev")
class BackendApplicationTests {

	@Test
	void contextLoads() {
	}

}
