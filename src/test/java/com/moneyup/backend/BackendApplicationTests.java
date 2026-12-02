package com.moneyup.backend;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;

// Loads .env and connects to the REAL database, so it is opt-in: RUN_DB_TESTS=1 ./gradlew test
@EnabledIfEnvironmentVariable(named = "RUN_DB_TESTS", matches = ".+")
// Flyway is off so this smoke test never migrates that database.
@SpringBootTest(properties = "spring.flyway.enabled=false")
class BackendApplicationTests {

	@Test
	void contextLoads() {
	}

}
