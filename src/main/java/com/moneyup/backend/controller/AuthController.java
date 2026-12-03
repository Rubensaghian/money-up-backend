package com.moneyup.backend.controller;

import com.moneyup.backend.dto.AuthResponse;
import com.moneyup.backend.dto.ForgotPasswordRequest;
import com.moneyup.backend.dto.ResetPasswordRequest;
import com.moneyup.backend.service.PasswordResetService;
import com.moneyup.backend.dto.LoginRequest;
import com.moneyup.backend.dto.MfaCodeRequest;
import com.moneyup.backend.service.MfaService;
import com.moneyup.backend.dto.SignupRequest;
import com.moneyup.backend.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.CredentialsContainer;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final UserService userService;
    private final PasswordResetService passwordResetService;
    private final AuthenticationManager authenticationManager;
    private final SecurityContextRepository securityContextRepository;
    private final SessionAuthenticationStrategy sessionAuthenticationStrategy;
    private final MfaService mfaService;
    private final UserDetailsService userDetailsService;

    public AuthController(
            UserService userService,
            PasswordResetService passwordResetService,
            AuthenticationManager authenticationManager,
            SecurityContextRepository securityContextRepository,
            SessionAuthenticationStrategy sessionAuthenticationStrategy,
            MfaService mfaService,
            UserDetailsService userDetailsService) {
        this.mfaService = mfaService;
        this.userDetailsService = userDetailsService;
        this.userService = userService;
        this.passwordResetService = passwordResetService;
        this.authenticationManager = authenticationManager;
        this.securityContextRepository = securityContextRepository;
        this.sessionAuthenticationStrategy = sessionAuthenticationStrategy;
    }

    @PostMapping(value = "/signup", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AuthResponse> signup(
            @Valid @RequestBody SignupRequest signup,
            HttpServletRequest request,
            HttpServletResponse response) {
        userService.registerUser(signup);

        AuthResponse user = signIn(checkPassword(signup.getUsername(), signup.getPassword()), signup.getUsername(),
                request, response);
        return ResponseEntity.status(HttpStatus.CREATED).body(user);
    }

    /** 200 signs in. 202 {"mfaRequired":true} signs nothing in until /login/mfa succeeds. */
    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> login(
            @Valid @RequestBody LoginRequest login,
            HttpServletRequest request,
            HttpServletResponse response) {
        Authentication authentication = checkPassword(login.username(), login.password());
        var pending = mfaService.startLogin(authentication.getName());
        if (pending.isEmpty()) {
            return ResponseEntity.ok(signIn(authentication, login.username(), request, response));
        }
        HttpSession session = request.getSession();
        request.changeSessionId();
        // Whoever was signed in on this session is signed out; the pending state grants nothing.
        session.removeAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        SecurityContextHolder.clearContext();
        session.setAttribute(MfaService.PENDING_LOGIN, pending.get());
        return ResponseEntity.accepted().body(Map.of("mfaRequired", true));
    }

    @PostMapping(value = "/login/mfa", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AuthResponse loginWithCode(
            @Valid @RequestBody MfaCodeRequest code,
            HttpServletRequest request,
            HttpServletResponse response) {
        HttpSession session = request.getSession(false);
        var pending = session == null ? null
                : (MfaService.PendingLogin) session.getAttribute(MfaService.PENDING_LOGIN);
        String username = mfaService.completeLogin(pending, code.code());
        UserDetails user = userDetailsService.loadUserByUsername(username);
        if (user instanceof CredentialsContainer credentials) credentials.eraseCredentials();
        return signIn(UsernamePasswordAuthenticationToken.authenticated(user, null, user.getAuthorities()), username,
                request, response);
    }

    @PostMapping(value = "/forgot-password", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        passwordResetService.requestReset(request.email());
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value = "/reset-password", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        passwordResetService.reset(request.token(), request.password());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/csrf")
    public CsrfToken csrf(CsrfToken csrfToken) {
        return csrfToken;
    }

    private Authentication checkPassword(String username, String password) {
        return authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(username, password));
    }

    private AuthResponse signIn(
            Authentication authentication, String username, HttpServletRequest request, HttpServletResponse response) {
        HttpSession session = request.getSession(false);
        if (session != null) session.removeAttribute(MfaService.PENDING_LOGIN);
        sessionAuthenticationStrategy.onAuthentication(authentication, request, response);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        securityContextRepository.saveContext(context, request, response);

        return new AuthResponse(username);
    }
}
