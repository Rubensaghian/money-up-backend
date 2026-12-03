package com.moneyup.backend.controller;

import com.moneyup.backend.EmailNotificationSender;
import com.moneyup.backend.PasswordResetToken;
import com.moneyup.backend.Repository.*;
import com.moneyup.backend.User;
import com.moneyup.backend.UserMfa;
import com.moneyup.backend.config.AuthRateLimitFilter;
import com.moneyup.backend.config.PasswordConfig;
import com.moneyup.backend.config.SecurityConfig;
import com.moneyup.backend.service.*;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mail.MailSendException;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Real security chain, rate limiter and MfaService; repositories are in memory (the SQL is covered by MigrationTests). */
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = MfaControllerTests.Config.class)
@WebAppConfiguration
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD) // fresh limiter counts
class MfaControllerTests {
    private static final String PASSWORD = "test-password";
    private static final AtomicLong NOW = new AtomicLong(1_800_000_000_000L);

    @Autowired WebApplicationContext context;
    @Autowired UserRepository users;
    @Autowired UserMfaRepository settings;
    @Autowired EmailNotificationSender sender;
    @Autowired PasswordResetTokenRepository resetTokens;
    @Autowired FindByIndexNameSessionRepository<Session> sessions;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired PlaidService plaid;
    @Autowired MfaService mfa;
    @Autowired AuthRateLimitFilter limiter;

    private final Map<UUID, UserMfa> rows = new HashMap<>();
    private MockMvc mvc;
    private User alice;
    private String emailed; // body of the last email sent

    @BeforeEach
    void setup() throws Exception {
        emailed = null;
        reset(users, settings, sender, resetTokens, sessions, plaid);
        when(users.findByPrincipal(any())).thenCallRealMethod();
        alice = user("alice");
        user("bob");
        fakeRepositories();
        doAnswer(i -> emailed = i.getArgument(2)).when(sender).send(any(), any(), any());
        when(plaid.createLinkToken(any())).thenReturn("link-token");
        SecurityContextHolder.clearContext();
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class), limiter).build();
    }

    // ---- login ----

    @Test
    void pendingLoginHasNoAccessToAnything() throws Exception {
        enroll();
        MockHttpSession session = session();
        String before = session.getId();

        MvcResult login = passwordLogin(session, "alice");

        assertEquals(202, status(login));
        assertTrue(json(login).get("mfaRequired").asBoolean());
        assertNull(json(login).get("username"));
        assertNull(session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY));
        assertNotEquals(before, session.getId());
        assertClosed(session);
    }

    @Test
    void passwordLoginOfAnMfaUserSignsOutWhoeverHeldTheSession() throws Exception {
        enroll();
        MockHttpSession session = session();
        assertEquals(200, status(passwordLogin(session, "bob")));

        assertEquals(202, status(passwordLogin(session, "alice")));

        assertClosed(session);
    }

    @Test
    void correctCodeCompletesTheLoginWithANewSessionIdAndCsrfToken() throws Exception {
        enroll();
        MockHttpSession session = session();
        passwordLogin(session, "alice");
        String pendingId = session.getId();
        CsrfToken pendingCsrf = csrf(session);

        MvcResult done = submitCode(session, code(), "1.1.1.1");

        assertEquals(200, status(done));
        assertEquals("alice", json(done).get("username").asString());
        assertNotEquals(pendingId, session.getId());
        assertNull(session.getAttribute(MfaService.PENDING_LOGIN));
        assertEquals(200, mvc.perform(get("/api/me").session(session)).andReturn().getResponse().getStatus());
        assertEquals(403, mvc.perform(post("/generate_link_token").session(session)
                .header(pendingCsrf.getHeaderName(), pendingCsrf.getToken())).andReturn().getResponse().getStatus());
        assertEquals(200, status(send(session, "/generate_link_token", "{}", "1.1.1.1")));
    }

    @Test
    void missingOrWrongCodeDoesNotSignIn() throws Exception {
        enroll();
        MockHttpSession session = session();
        passwordLogin(session, "alice");

        assertEquals(400, status(send(session, "/api/auth/login/mfa", "{}", "1.1.1.1")));
        assertEquals(400, status(submitCode(session, wrongCode(), "1.1.1.1")));
        assertClosed(session);
    }

    @Test
    void codeWithoutAPendingLoginOrAfterItExpiredIsRejected() throws Exception {
        enroll();
        assertEquals(401, status(submitCode(session(), code(), "1.1.1.1")));

        MockHttpSession session = session();
        passwordLogin(session, "alice");
        NOW.addAndGet(MfaService.PENDING_TTL.toMillis());
        assertEquals(401, status(submitCode(session, code(), "1.1.1.1")));
        assertClosed(session);
    }

    @Test
    void theCodeIsEmailedToTheUserAndOnlyWorksForTheLoginThatAskedForIt() throws Exception {
        enroll();
        MockHttpSession first = session();
        passwordLogin(first, "alice");
        verify(sender, atLeastOnce()).send(eq("alice@example.com"), anyString(), anyString());
        String firstCode = code();
        MockHttpSession second = session();
        do passwordLogin(second, "alice"); while (code().equals(firstCode));

        assertEquals(400, status(submitCode(second, firstCode, "1.1.1.1")));
        assertEquals(200, status(submitCode(first, firstCode, "1.1.1.1")));
        assertEquals(401, status(submitCode(first, firstCode, "1.1.1.1"))); // used up
    }

    @Test
    void anUndeliverableCodeFailsTheLogin() throws Exception {
        enroll();
        doThrow(new MailSendException("down")).when(sender).send(any(), any(), any());
        MockHttpSession session = session();

        assertEquals(503, status(passwordLogin(session, "alice")));
        assertClosed(session);
    }

    @Test
    void codeAttemptsAreLimitedPerUserAcrossRestartedLoginsAndIps() throws Exception {
        enroll();
        MockHttpSession first = session();
        passwordLogin(first, "alice");
        for (int i = 0; i < 5; i++) assertEquals(400, status(submitCode(first, wrongCode(), "1.1.1." + i)));

        MockHttpSession second = session();
        passwordLogin(second, "alice");
        MvcResult limited = submitCode(second, code(), "2.2.2.2");

        assertEquals(429, status(limited));
        assertEquals("900", limited.getResponse().getHeader("Retry-After"));
        assertClosed(second);
    }

    @Test
    void successfulCodesDoNotUseUpTheLimit() throws Exception {
        enroll();
        for (int i = 0; i < 7; i++) assertEquals(200, status(login()));
    }

    @Test
    void aStalePendingLoginCannotLockTheOwnerOut() throws Exception {
        enroll();
        MockHttpSession stale = session();
        passwordLogin(stale, "alice");
        alice.setPasswordHash(passwordEncoder.encode(PASSWORD)); // as a reset does: new hash, pending login void
        for (int i = 0; i <= 5; i++) {
            assertEquals(401, status(submitCode(stale, wrongCode(), "6.6.6." + i)));
        }
        assertEquals(200, status(login()));
    }

    @Test
    void codeAttemptsAreLimitedPerIp() throws Exception {
        for (int i = 0; i < 10; i++) assertEquals(401, status(submitCode(session(), "000000", "3.3.3.3")));
        MvcResult limited = submitCode(session(), "000000", "3.3.3.3");
        assertEquals(429, status(limited));
        assertEquals("60", limited.getResponse().getHeader("Retry-After"));
    }

    // ---- password reset ----

    @Test
    void passwordResetKeepsMfaAndVoidsAPendingLogin() throws Exception {
        enroll();
        MockHttpSession session = session();
        passwordLogin(session, "alice");
        PasswordResetToken token = new PasswordResetToken();
        token.setUserId(alice.getId());
        token.setExpiresAt(Instant.ofEpochMilli(NOW.get()).plusSeconds(60));
        when(resetTokens.findByTokenHash(anyString())).thenReturn(Optional.of(token));

        assertEquals(204, status(send(session(), "/api/auth/reset-password",
                "{\"token\":\"t\",\"password\":\"brand-new-password\"}", "4.4.4.4")));

        assertEquals(401, status(submitCode(session, code(), "1.1.1.1"))); // started with the old password
        assertClosed(session);
        MockHttpSession again = session();
        assertEquals(202, status(send(again, "/api/auth/login",
                "{\"username\":\"alice\",\"password\":\"brand-new-password\"}", "4.4.4.4")));
        assertClosed(again);
    }

    // ---- enrollment and management ----

    @Test
    void bankLinkingOpensOnlyAfterTheEmailedCodeIsConfirmed() throws Exception {
        MockHttpSession session = session();
        passwordLogin(session, "alice");
        assertEquals(428, status(send(session, "/generate_link_token", "{}", "1.1.1.1")));
        assertEquals(400, status(send(session, "/api/profile/mfa/setup", "{\"password\":\"nope\"}", "1.1.1.1")));
        assertEquals(409, status(send(session, "/api/profile/mfa/enable", body("000000"), "1.1.1.1"))); // no setup yet
        verifyNoInteractions(sender);

        JsonNode setup = json(send(session, "/api/profile/mfa/setup", password(), "1.1.1.1"));
        assertEquals("alice@example.com", setup.get("email").asString());
        assertEquals(400, status(send(session, "/api/profile/mfa/enable", body(wrongCode()), "1.1.1.1")));
        assertTrue(rows.isEmpty()); // not until the code is confirmed

        Session other = mock(Session.class);
        doReturn(Map.of("other-session", other, session.getId(), other)).when(sessions)
                .findByPrincipalName(alice.getId().toString());
        assertEquals(204, status(send(session, "/api/profile/mfa/enable", body(code()), "1.1.1.1")));

        verify(sessions).deleteById("other-session");
        verify(sessions, never()).deleteById(session.getId());
        assertEquals(200, status(send(session, "/generate_link_token", "{}", "1.1.1.1")));
        assertEquals(409, status(send(session, "/api/profile/mfa/setup", password(), "1.1.1.1")));
    }

    @Test
    void aSetupCodeIsVoidAfterItExpiresOrTheEmailChanges() throws Exception {
        MockHttpSession session = session();
        passwordLogin(session, "alice");
        send(session, "/api/profile/mfa/setup", password(), "1.1.1.1");
        alice.setEmail("elsewhere@example.com");
        assertEquals(409, status(send(session, "/api/profile/mfa/enable", body(code()), "1.1.1.1")));

        send(session, "/api/profile/mfa/setup", password(), "1.1.1.1");
        NOW.addAndGet(MfaService.PENDING_TTL.toMillis());
        assertEquals(409, status(send(session, "/api/profile/mfa/enable", body(code()), "1.1.1.1")));
        assertTrue(rows.isEmpty());
    }

    @Test
    void disableNeedsThePassword() throws Exception {
        MockHttpSession session = enrolledSession();

        assertEquals(400, status(send(session, "/api/profile/mfa/disable", "{\"password\":\"nope\"}", "1.1.1.1")));
        assertTrue(mfa.isEnabled(alice.getId().toString()));

        assertEquals(204, status(send(session, "/api/profile/mfa/disable", password(), "2.2.2.2")));
        assertFalse(mfa.isEnabled(alice.getId().toString()));
        assertEquals(200, status(passwordLogin(session(), "alice")));
    }

    @Test
    void changingTheEmailNeedsThePasswordAndACodeFromTheNewAddressAndTellsTheOldOne() throws Exception {
        MockHttpSession session = enrolledSession();
        assertEquals(409, status(send(session, "/api/profile/email/confirm", body(code()), "1.1.1.1"))); // nothing started
        assertEquals(400, status(send(session, "/api/profile/email/start",
                "{\"password\":\"nope\",\"email\":\"new@example.com\"}", "1.1.1.1")));

        assertEquals(204, status(send(session, "/api/profile/email/start",
                "{\"password\":\"" + PASSWORD + "\",\"email\":\"New@Example.com\"}", "1.1.1.1")));
        verify(sender).send(eq("new@example.com"), anyString(), anyString());
        assertEquals(400, status(send(session, "/api/profile/email/confirm", body(wrongCode()), "1.1.1.1")));
        assertEquals("alice@example.com", alice.getEmail()); // unchanged until the code comes back
        String code = code();

        JsonNode saved = json(send(session, "/api/profile/email/confirm", body(code), "1.1.1.1"));

        assertEquals("new@example.com", saved.get("email").asString());
        assertTrue(mfa.isEnabled(alice.getId().toString()));
        verify(sender).send(eq("alice@example.com"), eq("Your MoneyUp email was changed"), anyString());
        assertEquals(409, status(send(session, "/api/profile/email/confirm", body(code), "1.1.1.1"))); // used up
    }

    // ---- helpers ----

    private User user(String name) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername(name);
        user.setEmail(name + "@example.com");
        user.setPasswordHash(passwordEncoder.encode(PASSWORD));
        when(users.findByUsername(name)).thenReturn(Optional.of(user));
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        return user;
    }

    private void fakeRepositories() {
        when(settings.findById(any())).thenAnswer(i -> Optional.ofNullable(rows.get(i.<UUID>getArgument(0))));
        doAnswer(i -> rows.remove(i.<UUID>getArgument(0))).when(settings).deleteById(any());
        when(settings.enable(any(), any())).thenAnswer(i -> {
            UserMfa row = new UserMfa();
            row.setUserId(i.getArgument(0));
            row.setEnabledAt(i.getArgument(1));
            return rows.putIfAbsent(row.getUserId(), row) == null ? 1 : 0;
        });
    }

    /** Turns MFA on for alice (from a throwaway IP). */
    private MockHttpSession enrolledSession() throws Exception {
        MockHttpSession session = session();
        assertEquals(200, status(passwordLogin(session, "alice")));
        assertEquals(200, status(send(session, "/api/profile/mfa/setup", password(), "9.9.9.9")));
        assertEquals(204, status(send(session, "/api/profile/mfa/enable", body(code()), "9.9.9.9")));
        return session;
    }

    private void enroll() throws Exception {
        enrolledSession();
    }

    private MockHttpSession session() throws Exception {
        return (MockHttpSession) mvc.perform(get("/api/auth/csrf")).andReturn().getRequest().getSession(false);
    }

    private CsrfToken csrf(MockHttpSession session) throws Exception {
        return (CsrfToken) mvc.perform(get("/api/auth/csrf").session(session)).andReturn()
                .getRequest().getAttribute(CsrfToken.class.getName());
    }

    private MvcResult send(MockHttpSession session, String path, String json, String ip) throws Exception {
        CsrfToken csrf = csrf(session);
        return mvc.perform(post(path).session(session).header(csrf.getHeaderName(), csrf.getToken())
                .contentType(MediaType.APPLICATION_JSON).content(json).with(r -> {
                    r.setRemoteAddr(ip);
                    return r;
                })).andReturn();
    }

    private MvcResult passwordLogin(MockHttpSession session, String name) throws Exception {
        return send(session, "/api/auth/login", "{\"username\":\"" + name + "\",\"password\":\"" + PASSWORD + "\"}",
                "8.8.8." + name.length());
    }

    private MvcResult submitCode(MockHttpSession session, String code, String ip) throws Exception {
        return send(session, "/api/auth/login/mfa", body(code), ip);
    }

    /** A whole login with the code that was emailed for it. */
    private MvcResult login() throws Exception {
        MockHttpSession session = session();
        passwordLogin(session, "alice");
        return submitCode(session, code(), "1.1.1.1");
    }

    private void assertClosed(MockHttpSession session) throws Exception {
        for (String path : List.of("/api/me", "/api/accounts", "/api/profile", "/api/profile/mfa")) {
            assertEquals(401, mvc.perform(get(path).session(session)).andReturn().getResponse().getStatus(), path);
        }
        for (String path : List.of("/generate_link_token", "/swap_public_token", "/api/profile/mfa/disable")) {
            assertEquals(401, status(send(session, path, "{\"public_token\":\"p\"}", "7.7.7.7")), path);
        }
        verifyNoInteractions(plaid);
    }

    private static int status(MvcResult result) {
        return result.getResponse().getStatus();
    }

    private static JsonNode json(MvcResult result) throws Exception {
        return new ObjectMapper().readTree(result.getResponse().getContentAsString());
    }

    private String code() {
        var match = Pattern.compile("<strong>(\\d{6})</strong>").matcher(emailed);
        assertTrue(match.find());
        return match.group(1);
    }

    private String wrongCode() {
        return emailed != null && code().equals("000000") ? "111111" : "000000";
    }

    private static String body(String code) {
        return "{\"code\":\"" + code + "\"}";
    }

    private static String password() {
        return "{\"password\":\"" + PASSWORD + "\"}";
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, PasswordConfig.class, AuthController.class, AuthExceptionHandler.class,
            SessionController.class, MfaController.class, PlaidController.class, PlaidExceptionHandler.class,
            UserService.class, MoneyUpUserDetailsService.class, MfaService.class, PasswordResetService.class,
            AuthRateLimitFilter.class,
            ProfileController.class, ProfileService.class})
    static class Config {
        @Bean UserRepository users() { return mock(UserRepository.class); }
        @Bean UserMfaRepository settings() { return mock(UserMfaRepository.class); }
        @Bean PasswordResetTokenRepository resetTokens() { return mock(PasswordResetTokenRepository.class); }
        @SuppressWarnings("unchecked")
        @Bean FindByIndexNameSessionRepository<Session> sessions() { return mock(FindByIndexNameSessionRepository.class); }
        @Bean EmailNotificationSender sender() { return mock(EmailNotificationSender.class); }
        @Bean ProfilePictureRepository pictures() { return mock(ProfilePictureRepository.class); }
        @Bean DataCache cache() { return mock(DataCache.class); }
        @Bean PlaidService plaid() { return mock(PlaidService.class); }
        @Bean Clock clock() {
            return new Clock() {
                public ZoneId getZone() { return ZoneOffset.UTC; }
                public Clock withZone(ZoneId zone) { return this; }
                public Instant instant() { return Instant.ofEpochMilli(NOW.get()); }
            };
        }
    }
}
