package com.moneyup.backend.controller;

import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.User;
import com.moneyup.backend.config.PasswordConfig;
import com.moneyup.backend.config.SecurityConfig;
import com.moneyup.backend.dto.ProfileResponse;
import com.moneyup.backend.service.MoneyUpUserDetailsService;
import com.moneyup.backend.service.ProfileService;
import com.moneyup.backend.service.UserService;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = ProfileControllerTests.Config.class)
@WebAppConfiguration
class ProfileControllerTests {
    @Autowired WebApplicationContext context;
    @Autowired UserRepository repository;
    @Autowired ProfileService profile;
    @Autowired PasswordEncoder passwordEncoder;

    private MockMvc mvc;
    private MockHttpSession session;
    private User alice;

    @BeforeEach
    void setup() throws Exception {
        reset(repository, profile);
        alice = new User();
        alice.setId(UUID.randomUUID());
        alice.setUsername("alice");
        alice.setEmail("alice@example.com");
        alice.setPasswordHash(passwordEncoder.encode("test-password"));
        when(repository.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(repository.findById(alice.getId())).thenReturn(Optional.of(alice));
        when(repository.findByPrincipal(any())).thenCallRealMethod();
        SecurityContextHolder.clearContext();
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();

        session = logIn();
    }

    private MockHttpSession logIn() throws Exception {
        var fresh = (MockHttpSession) mvc.perform(get("/api/auth/csrf")).andReturn().getRequest().getSession(false);
        var csrf = (CsrfToken) mvc.perform(get("/api/auth/csrf").session(fresh)).andReturn()
                .getRequest().getAttribute(CsrfToken.class.getName());
        mvc.perform(post("/api/auth/login").session(fresh).header(csrf.getHeaderName(), csrf.getToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"alice\",\"password\":\"test-password\"}")).andExpect(status().isOk());
        return fresh;
    }

    /** Fetches a fresh CSRF token for the logged-in session and attaches it. */
    private <B extends AbstractMockHttpServletRequestBuilder<B>> B withCsrf(B request) throws Exception {
        var result = mvc.perform(get("/api/auth/csrf").session(session)).andReturn();
        var csrf = (CsrfToken) result.getRequest().getAttribute(CsrfToken.class.getName());
        return request.session(session).header(csrf.getHeaderName(), csrf.getToken());
    }

    @Test
    void renamingKeepsEveryDeviceSignedInUnderTheNewName() throws Exception {
        MockHttpSession otherDevice = logIn();
        when(profile.update(alice.getId().toString(), "bob", "alice@example.com")).thenAnswer(invocation -> {
            alice.setUsername("bob");
            return new ProfileResponse("bob", "alice@example.com", false);
        });
        mvc.perform(withCsrf(put("/api/profile").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"bob\",\"email\":\"alice@example.com\"}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.username").value("bob"));
        for (MockHttpSession device : List.of(session, otherDevice)) {
            mvc.perform(get("/api/me").session(device))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.username").value("bob"));
        }
    }

    @Test
    void passwordChangePassesTheCurrentSessionSoItSurvives() throws Exception {
        mvc.perform(withCsrf(put("/api/profile/password").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"test-password\",\"newPassword\":\"new-password\"}")))
                .andExpect(status().isNoContent());
        verify(profile).changePassword(alice.getId().toString(), "test-password", "new-password", session.getId());
    }

    @Test
    void shortNewPasswordIsRejected() throws Exception {
        mvc.perform(withCsrf(put("/api/profile/password").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"test-password\",\"newPassword\":\"short\"}")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(profile);
    }

    @Test
    void pictureUploadReachesTheService() throws Exception {
        var file = new MockMultipartFile("file", "me.png", "image/png", new byte[]{1, 2, 3});
        mvc.perform(withCsrf(multipart("/api/profile/picture").file(file).with(request -> {
                    request.setMethod("PUT");
                    return request;
                }))).andExpect(status().isNoContent());
        verify(profile).setPicture(eq(alice.getId().toString()), eq("image/png"), org.mockito.AdditionalMatchers.aryEq(new byte[]{1, 2, 3}));
    }

    @Test
    void deletingTheAccountEndsTheSession() throws Exception {
        mvc.perform(withCsrf(delete("/api/profile").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"password\":\"test-password\"}")))
                .andExpect(status().isNoContent());
        verify(profile).deleteAccount(alice.getId().toString(), "test-password");
        mvc.perform(get("/api/me").session(session)).andExpect(status().isUnauthorized());
    }

    @Test
    void profileRequiresLogin() throws Exception {
        mvc.perform(get("/api/profile")).andExpect(status().isUnauthorized());
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, PasswordConfig.class, AuthController.class, AuthExceptionHandler.class,
            SessionController.class, UserService.class, MoneyUpUserDetailsService.class, ProfileController.class})
    static class Config {
        @Bean com.moneyup.backend.service.MfaService mfaService() { return mock(com.moneyup.backend.service.MfaService.class); }
        @Bean UserRepository repository() { return mock(UserRepository.class); }
        @Bean ProfileService profile() { return mock(ProfileService.class); }
        @Bean com.moneyup.backend.service.PasswordResetService passwordResetService() { return mock(com.moneyup.backend.service.PasswordResetService.class); }
    }
}
