package com.moneyup.backend.config;

import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.service.MoneyUpUserDetailsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Answers.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// Real application.properties and real actuator/mail auto-configuration, mocked database.
// Loaded as a plain property source so its spring.config.import never reads a developer's .env.
@TestPropertySource(locations = "classpath:application.properties")
@SpringBootTest(classes = HealthEndpointTests.Config.class, properties = {
        "spring.config.name=none", "spring.flyway.enabled=false",
        "SUPABASE_URL=jdbc:postgresql://localhost:1/unused", "NOTIFICATION_EMAIL=x", "NOTIFICATION_PASS=x",
        "spring.mail.host=localhost", "spring.mail.port=1",
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration,"
                + "org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration,"
                + "org.springframework.boot.session.jdbc.autoconfigure.JdbcSessionAutoConfiguration"})
@AutoConfigureMockMvc
class HealthEndpointTests {
    @Autowired MockMvc mvc;
    @Autowired HealthContributorRegistry registry;
    @MockitoBean DataSource dataSource;

    @BeforeEach
    void databaseUp() throws SQLException {
        reset(dataSource);
        Connection connection = mock(Connection.class, RETURNS_DEEP_STUBS); // the indicator also reads metadata
        when(connection.isValid(anyInt())).thenReturn(true);
        when(connection.getMetaData().getDatabaseProductName()).thenReturn("PostgreSQL");
        when(dataSource.getConnection()).thenReturn(connection);
    }

    @Test
    void onlyTheDatabaseCanFailTheCheck() {
        assertEquals(List.of("db"), registry.stream().map(entry -> entry.name()).toList());
    }

    @Test
    void upIsPublicWithoutDetailsOrSession() throws Exception {
        var result = mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"status\":\"UP\"}", JsonCompareMode.STRICT))
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andReturn();
        assertNull(result.getRequest().getSession(false));
    }

    @Test
    void databaseFailureReturns503WithoutDetails() throws Exception {
        when(dataSource.getConnection()).thenThrow(new SQLException("secret host unreachable"));
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().json("{\"status\":\"DOWN\"}", JsonCompareMode.STRICT));
    }

    @Test
    void onlyGetOfTheExactPathIsPublic() throws Exception {
        for (String path : new String[]{"/actuator", "/actuator/env", "/actuator/health/db", "/actuator/health/liveness"}) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        mvc.perform(head("/actuator/health")).andExpect(status().isUnauthorized());
        mvc.perform(post("/actuator/health")).andExpect(status().isForbidden()); // CSRF
    }

    @Configuration
    @EnableAutoConfiguration
    @Import({SecurityConfig.class, PasswordConfig.class, MoneyUpUserDetailsService.class})
    static class Config {
        @Bean UserRepository repository() { return mock(UserRepository.class); }
    }
}
