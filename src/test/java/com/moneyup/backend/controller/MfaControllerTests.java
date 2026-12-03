package com.moneyup.backend.controller;

import com.moneyup.backend.EmailNotificationSender;
import com.moneyup.backend.MfaRecoveryCode;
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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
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
    @Autowired MfaRecoveryCodeRepository recovery;
    @Autowired PasswordResetTokenRepository resetTokens;
    @Autowired FindByIndexNameSessionRepository<Session> sessions;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired PlaidService plaid;
    @Autowired MfaService mfa;
    @Autowired AuthRateLimitFilter limiter;

    private final Map<UUID, UserMfa> rows = new HashMap<>();
    private final List<MfaRecoveryCode> codes = new ArrayList<>();
    private MockMvc mvc;
    private User alice;
    private byte[] key;
    private List<String> recoveryCodes;

    @BeforeEach
    void setup() throws Exception {
        reset(users, settings, recovery, resetTokens, sessions, plaid);
        when(users.findByPrincipal(any())).thenCallRealMethod();
        alice = user("alice");
        user("bob");
        fakeRepositories();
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
        assertEquals(400, status(submitCode(session, "AAAA-AAAA-AAAA-AAAA", "1.1.1.1")));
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
    void aTotpCodeCannotBeReplayed() throws Exception {
        enroll();
        String code = code();
        assertEquals(200, status(login(code)));

        assertEquals(400, status(login(code)));
        // the previous step is inside the drift window but older than the one already used
        assertEquals(400, status(login(Totp.code(key, step() - 1, 6))));
        NOW.addAndGet(30_000);
        assertEquals(200, status(login(code())));
    }

    @Test
    void aRecoveryCodeWorksExactlyOnce() throws Exception {
        enroll();
        String recoveryCode = recoveryCodes.getFirst();

        assertEquals(200, status(login(recoveryCode.toLowerCase().replace("-", " "))));
        assertEquals(400, status(login(recoveryCode)));
        assertEquals(9, codes.size());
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
        for (int i = 0; i < 7; i++, NOW.addAndGet(30_000)) assertEquals(200, status(login(code())));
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
        assertEquals(200, status(login(code())));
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
    void bankLinkingOpensOnlyAfterEnrollmentAndTheSecretIsStoredEncrypted() throws Exception {
        MockHttpSession session = session();
        passwordLogin(session, "alice");
        assertEquals(428, status(send(session, "/generate_link_token", "{}", "1.1.1.1")));
        assertEquals(400, status(send(session, "/api/profile/mfa/setup", "{\"password\":\"nope\"}", "1.1.1.1")));
        assertTrue(rows.isEmpty());

        JsonNode setup = json(send(session, "/api/profile/mfa/setup", password(), "1.1.1.1"));
        String secret = setup.get("secret").asString();
        assertEquals("otpauth://totp/MoneyUp:alice?secret=" + secret + "&issuer=MoneyUp",
                setup.get("otpauthUri").asString());
        key = HexFormat.of().parseHex(Encryptors.delux("test", "0123456789abcdef")
                .decrypt(rows.get(alice.getId()).getSecretEncrypted()));
        assertEquals(secret, Totp.base32(key));
        assertFalse(mfa.isEnabled(alice.getId().toString())); // not until a code is confirmed
        assertEquals(400, status(send(session, "/api/profile/mfa/enable", body(wrongCode()), "1.1.1.1")));
        assertFalse(mfa.isEnabled(alice.getId().toString()));

        Session other = mock(Session.class);
        doReturn(Map.of("other-session", other, session.getId(), other)).when(sessions).findByPrincipalName(alice.getId().toString());
        JsonNode enabled = json(send(session, "/api/profile/mfa/enable", body(code()), "1.1.1.1"));

        assertEquals(10, enabled.get("recoveryCodes").size());
        assertEquals(10, codes.size());
        String plain = enabled.get("recoveryCodes").get(0).asString().replace("-", "");
        assertTrue(codes.stream().noneMatch(c -> c.getCodeHash().contains(plain)));
        verify(sessions).deleteById("other-session");
        verify(sessions, never()).deleteById(session.getId());
        assertEquals(200, status(send(session, "/generate_link_token", "{}", "1.1.1.1")));
        // setting up again would replace the secret without password + code
        assertEquals(409, status(send(session, "/api/profile/mfa/setup", password(), "1.1.1.1")));
    }

    @Test
    void disableNeedsThePasswordAndAValidCode() throws Exception {
        MockHttpSession session = enrolledSession();

        assertEquals(400, status(send(session, "/api/profile/mfa/disable",
                "{\"password\":\"nope\",\"code\":\"" + recoveryCodes.getFirst() + "\"}", "1.1.1.1")));
        assertEquals(10, codes.size()); // a wrong password burns nothing
        assertEquals(400, status(send(session, "/api/profile/mfa/disable", confirm(wrongCode()), "1.1.1.1")));
        assertEquals(400, status(send(session, "/api/profile/mfa/disable", password(), "1.1.1.1")));
        assertTrue(mfa.isEnabled(alice.getId().toString()));

        assertEquals(204, status(send(session, "/api/profile/mfa/disable", confirm(recoveryCodes.getFirst()), "2.2.2.2")));
        assertFalse(mfa.isEnabled(alice.getId().toString()));
        assertTrue(codes.isEmpty());
        assertEquals(200, status(passwordLogin(session(), "alice")));
    }

    @Test
    void regeneratingReplacesTheRecoveryCodes() throws Exception {
        MockHttpSession session = enrolledSession();
        String old = recoveryCodes.getFirst();
        assertEquals(400, status(send(session, "/api/profile/mfa/recovery-codes", confirm(wrongCode()), "1.1.1.1")));
        NOW.addAndGet(30_000);

        JsonNode fresh = json(send(session, "/api/profile/mfa/recovery-codes", confirm(code()), "1.1.1.1"));

        assertEquals(10, fresh.get("recoveryCodes").size());
        assertEquals(400, status(login(old)));
        assertEquals(200, status(login(fresh.get("recoveryCodes").get(0).asString())));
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
        when(settings.startEnrollment(any(), any())).thenAnswer(i -> {
            UserMfa row = rows.get(i.<UUID>getArgument(0));
            if (row != null && row.getEnabledAt() != null) return 0;
            row = new UserMfa();
            row.setUserId(i.getArgument(0));
            row.setSecretEncrypted(i.getArgument(1));
            rows.put(row.getUserId(), row);
            return 1;
        });
        when(settings.enable(any(), any(), any(), anyLong())).thenAnswer(i -> {
            UserMfa row = rows.get(i.<UUID>getArgument(0));
            row.setEnabledAt(i.getArgument(2));
            row.setLastUsedStep(i.getArgument(3));
            return 1;
        });
        when(settings.useStep(any(), anyLong())).thenAnswer(i -> {
            UserMfa row = rows.get(i.<UUID>getArgument(0));
            if (row.getLastUsedStep() >= i.<Long>getArgument(1)) return 0;
            row.setLastUsedStep(i.getArgument(1));
            return 1;
        });
        when(recovery.consume(any(), any())).thenAnswer(i -> codes.removeIf(c -> c.getUserId().equals(i.getArgument(0))
                && c.getCodeHash().equals(i.getArgument(1))) ? 1 : 0);
        when(recovery.saveAll(any())).thenAnswer(i -> {
            i.<Iterable<MfaRecoveryCode>>getArgument(0).forEach(codes::add);
            return List.of();
        });
        doAnswer(i -> codes.removeIf(c -> c.getUserId().equals(i.getArgument(0))))
                .when(recovery).deleteAllByUserId(any());
    }

    /** Turns MFA on for alice (from a throwaway IP) and moves to the next time step. */
    private MockHttpSession enrolledSession() throws Exception {
        MockHttpSession session = session();
        assertEquals(200, status(passwordLogin(session, "alice")));
        String secret = json(send(session, "/api/profile/mfa/setup", password(), "9.9.9.9")).get("secret").asString();
        key = HexFormat.of().parseHex(Encryptors.delux("test", "0123456789abcdef")
                .decrypt(rows.get(alice.getId()).getSecretEncrypted()));
        assertEquals(secret, Totp.base32(key));
        recoveryCodes = new ArrayList<>();
        json(send(session, "/api/profile/mfa/enable", body(code()), "9.9.9.9")).get("recoveryCodes")
                .forEach(node -> recoveryCodes.add(node.asString()));
        NOW.addAndGet(30_000);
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

    private MvcResult login(String code) throws Exception {
        MockHttpSession session = session();
        passwordLogin(session, "alice");
        return submitCode(session, code, "1.1.1.1");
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

    private static long step() {
        return NOW.get() / 30_000;
    }

    private String code() {
        return Totp.code(key, step(), 6);
    }

    private String wrongCode() {
        Set<String> valid = Set.of(Totp.code(key, step() - 1, 6), code(), Totp.code(key, step() + 1, 6));
        return List.of("000000", "111111", "222222", "333333").stream().filter(c -> !valid.contains(c)).findFirst().orElseThrow();
    }

    private static String body(String code) {
        return "{\"code\":\"" + code + "\"}";
    }

    private static String password() {
        return "{\"password\":\"" + PASSWORD + "\"}";
    }

    private static String confirm(String code) {
        return "{\"password\":\"" + PASSWORD + "\",\"code\":\"" + code + "\"}";
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({SecurityConfig.class, PasswordConfig.class, AuthController.class, AuthExceptionHandler.class,
            SessionController.class, MfaController.class, PlaidController.class, PlaidExceptionHandler.class,
            UserService.class, MoneyUpUserDetailsService.class, MfaService.class, PasswordResetService.class,
            AuthRateLimitFilter.class})
    static class Config {
        @Bean UserRepository users() { return mock(UserRepository.class); }
        @Bean UserMfaRepository settings() { return mock(UserMfaRepository.class); }
        @Bean MfaRecoveryCodeRepository recovery() { return mock(MfaRecoveryCodeRepository.class); }
        @Bean PasswordResetTokenRepository resetTokens() { return mock(PasswordResetTokenRepository.class); }
        @SuppressWarnings("unchecked")
        @Bean FindByIndexNameSessionRepository<Session> sessions() { return mock(FindByIndexNameSessionRepository.class); }
        @Bean EmailNotificationSender sender() { return mock(EmailNotificationSender.class); }
        @Bean PlaidService plaid() { return mock(PlaidService.class); }
        @Bean TextEncryptor encryptor() { return Encryptors.delux("test", "0123456789abcdef"); }
        @Bean Clock clock() {
            return new Clock() {
                public ZoneId getZone() { return ZoneOffset.UTC; }
                public Clock withZone(ZoneId zone) { return this; }
                public Instant instant() { return Instant.ofEpochMilli(NOW.get()); }
            };
        }
    }
}
