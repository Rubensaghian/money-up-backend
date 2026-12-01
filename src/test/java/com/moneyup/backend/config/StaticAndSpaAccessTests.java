package com.moneyup.backend.config;

import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.service.MoneyUpUserDetailsService;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = StaticAndSpaAccessTests.Config.class)
@WebAppConfiguration
class StaticAndSpaAccessTests {
    @Autowired WebApplicationContext context;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test
    void clientRoutesForwardToIndexWithoutLogin() throws Exception {
        for (String path : new String[]{"/login", "/signup", "/accounts", "/budget", "/cashflow", "/settings", "/transactions", "/profile", "/reset-password"}) {
            mvc.perform(get(path)).andExpect(status().isOk()).andExpect(forwardedUrl("/index.html"));
        }
    }

    @Test
    void staticFilesAreNotBlockedByAuth() throws Exception {
        // no static resources in the test context, so "not 401" (404) proves security let it through
        for (String path : new String[]{"/index.html", "/assets/app.js", "/favicon.ico", "/vite.svg"}) {
            mvc.perform(get(path)).andExpect(status().isNotFound());
        }
    }

    @Test
    void apiAndUnknownPathsStayProtected() throws Exception {
        for (String path : new String[]{"/api/me", "/api/accounts", "/api/budgets", "/api/transactions", "/api/budget", "/unknown", "/actuator/health"}) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/generate_link_token")).andExpect(status().isForbidden());
        mvc.perform(post("/swap_public_token")).andExpect(status().isForbidden());
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, PasswordConfig.class, SpaRoutes.class, MoneyUpUserDetailsService.class})
    static class Config {
        @Bean UserRepository repository() { return mock(UserRepository.class); }
    }
}
