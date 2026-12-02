package com.moneyup.backend;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PropertiesLoaderUtils;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;

// Guards the production database: a run without a profile must never migrate. Plain file reads, so .env is not loaded.
class FlywayProfileTests {

	@Test
	void onlyTheProdProfileEnablesFlyway() throws IOException {
		assertEquals("false", flywayEnabled("application.properties"));
		assertEquals("true", flywayEnabled("application-prod.properties"));
	}

	private static String flywayEnabled(String file) throws IOException {
		return PropertiesLoaderUtils.loadAllProperties(file).getProperty("spring.flyway.enabled");
	}
}
