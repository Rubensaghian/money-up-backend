package com.moneyup.backend.controller;

import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.User;
import com.moneyup.backend.config.AuthRateLimitFilter;
import com.moneyup.backend.config.PasswordConfig;
import com.moneyup.backend.config.SecurityConfig;
import com.moneyup.backend.service.MoneyUpUserDetailsService;
import com.moneyup.backend.service.PasswordResetService;
import com.moneyup.backend.service.ProfileService;
import com.moneyup.backend.service.UserService;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.security.autoconfigure.web.servlet.SecurityFilterProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.OrderUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.net.URI;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** The real security chain followed by the rate limiter, with the user coming from a real login session. */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = PasswordConfirmRateLimitTests.Config.class)
@WebAppConfiguration
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD) // fresh limiter counts
class PasswordConfirmRateLimitTests {
    @Autowired WebApplicationContext context;
    @Autowired UserRepository repository;
    @Autowired ProfileService profile;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired AuthRateLimitFilter limiter;

    private final UUID aliceId = UUID.randomUUID();
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        reset(repository, profile);
        user("alice", aliceId);
        user("bob", UUID.randomUUID());
        var wrong = new ResponseStatusException(HttpStatus.BAD_REQUEST, "That password is incorrect.");
        doThrow(wrong).when(profile).changePassword(any(), any(), any(), any());
        doThrow(wrong).when(profile).deleteAccount(any(), any());
        SecurityContextHolder.clearContext();
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class), limiter).build();
    }

    private void user(String name, UUID id) {
        User user = new User();
        user.setId(id);
        user.setUsername(name);
        user.setPasswordHash(passwordEncoder.encode("test-password"));
        when(repository.findByUsername(name)).thenReturn(Optional.of(user));
    }

    private MockHttpSession login(String name) throws Exception {
        var session = (MockHttpSession) mvc.perform(get("/api/auth/csrf")).andReturn().getRequest().getSession(false);
        assertEquals(200, send(session, "10.0.0." + name.length(), post("/api/auth/login")
                .content("{\"username\":\"" + name + "\",\"password\":\"test-password\"}")));
        return session;
    }

    private int send(MockHttpSession session, String ip, MockHttpServletRequestBuilder request) throws Exception {
        var csrf = (CsrfToken) mvc.perform(get("/api/auth/csrf").session(session)).andReturn()
                .getRequest().getAttribute(CsrfToken.class.getName());
        return mvc.perform(request.session(session).header(csrf.getHeaderName(), csrf.getToken())
                .contentType(MediaType.APPLICATION_JSON).with(r -> {
                    r.setRemoteAddr(ip);
                    return r;
                })).andReturn().getResponse().getStatus();
    }

    private static MockHttpServletRequestBuilder changePassword() {
        return put("/api/profile/password").content("{\"currentPassword\":\"guess\",\"newPassword\":\"new-password\"}");
    }

    private static MockHttpServletRequestBuilder deleteAccount() {
        return delete("/api/profile").content("{\"password\":\"guess\"}");
    }

    private void assertLimitedPerUser(Supplier<MockHttpServletRequestBuilder> request) throws Exception {
        var alice = login("alice");
        for (int i = 0; i < 10; i++) assertEquals(400, send(alice, "1.1.1." + i, request.get()));
        assertEquals(429, send(alice, "2.2.2.2", request.get()));
        // a second session of the same user shares the count; another user does not
        assertEquals(429, send(login("alice"), "3.3.3.3", request.get()));
        assertEquals(400, send(login("bob"), "4.4.4.4", request.get()));
    }

    private void assertLimitedPerIp(Supplier<MockHttpServletRequestBuilder> request) throws Exception {
        var alice = login("alice");
        for (int i = 0; i < 10; i++) assertEquals(400, send(alice, "1.1.1.1", request.get()));
        assertEquals(429, send(alice, "1.1.1.1", request.get()));
        var bob = login("bob");
        assertEquals(429, send(bob, "1.1.1.1", request.get()));
        assertEquals(400, send(bob, "2.2.2.2", request.get()));
    }

    @Test
    void passwordChangeIsLimitedPerUser() throws Exception {
        assertLimitedPerUser(PasswordConfirmRateLimitTests::changePassword);
        verify(profile, times(11)).changePassword(any(), any(), any(), any()); // 10 alice + 1 bob
    }

    @Test
    void accountDeletionIsLimitedPerUser() throws Exception {
        assertLimitedPerUser(PasswordConfirmRateLimitTests::deleteAccount);
        verify(profile, times(11)).deleteAccount(any(), any());
    }

    @Test
    void passwordChangeIsLimitedPerIp() throws Exception {
        assertLimitedPerIp(PasswordConfirmRateLimitTests::changePassword);
    }

    @Test
    void accountDeletionIsLimitedPerIp() throws Exception {
        assertLimitedPerIp(PasswordConfirmRateLimitTests::deleteAccount);
    }

    @Test
    void bothEndpointsShareOneCountAndRenamingDoesNotResetIt() throws Exception {
        var alice = login("alice");
        for (int i = 0; i < 5; i++) assertEquals(400, send(alice, "1.1.1." + i, changePassword()));
        for (int i = 0; i < 5; i++) assertEquals(400, send(alice, "1.1.2." + i, deleteAccount()));
        user("alicia", aliceId);
        when(profile.update(any(), any(), any()))
                .thenReturn(new com.moneyup.backend.dto.ProfileResponse("alicia", "a@example.com", false));
        assertEquals(200, send(alice, "2.2.2.2",
                put("/api/profile").content("{\"username\":\"alicia\",\"email\":\"a@example.com\"}")));
        assertEquals(429, send(alice, "3.3.3.3", changePassword()));
        assertEquals(429, send(alice, "4.4.4.4", deleteAccount()));
    }

    @Test
    void pathVariantsCannotBypassTheLimit() throws Exception {
        var alice = login("alice");
        for (int i = 0; i < 10; i++) assertEquals(400, send(alice, "1.1.1.1", changePassword()));
        String body = "{\"currentPassword\":\"guess\",\"newPassword\":\"new-password\"}";
        assertEquals(429, send(alice, "1.1.1.1", put(URI.create("/api/profile/%70assword")).content(body)));
        // trailing slash is not mapped; matrix params are rejected by the security firewall
        assertEquals(404, send(alice, "1.1.1.1", put("/api/profile/password/").content(body)));
        assertEquals(400, mvc.perform(put(URI.create("/api/profile/password;x=1")).session(alice))
                .andReturn().getResponse().getStatus());
        verify(profile, times(10)).changePassword(any(), any(), any(), any());
    }

    @Test
    void limiterIsRegisteredAfterTheSecurityChain() {
        assertTrue(OrderUtils.getOrder(AuthRateLimitFilter.class) > SecurityFilterProperties.DEFAULT_FILTER_ORDER);
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, PasswordConfig.class, AuthController.class, AuthExceptionHandler.class,
            UserService.class, MoneyUpUserDetailsService.class, ProfileController.class, AuthRateLimitFilter.class})
    static class Config {
        @Bean UserRepository repository() { return mock(UserRepository.class); }
        @Bean ProfileService profile() { return mock(ProfileService.class); }
        @Bean com.moneyup.backend.service.MfaService mfaService() { return mock(com.moneyup.backend.service.MfaService.class); }
        @Bean PasswordResetService passwordResetService() { return mock(PasswordResetService.class); }
    }
}
