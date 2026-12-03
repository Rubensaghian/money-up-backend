package com.moneyup.backend.controller;

import com.moneyup.backend.dto.*;
import com.moneyup.backend.service.MfaService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/profile/mfa")
public class MfaController {
    private final MfaService mfa;

    public MfaController(MfaService mfa) {
        this.mfa = mfa;
    }

    @GetMapping
    public ResponseEntity<MfaStatusResponse> status(Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(mfa.status(authentication.getName()));
    }

    /** Emails a code; the pending enrollment stays in this session until /enable. */
    @PostMapping("/setup")
    public Map<String, String> setup(@Valid @RequestBody PasswordConfirmRequest request, Authentication authentication,
                                     HttpServletRequest httpRequest) {
        var pending = mfa.setup(authentication.getName(), request.password());
        httpRequest.getSession().setAttribute(MfaService.PENDING_ENROLLMENT, pending);
        return Map.of("email", pending.email());
    }

    @PostMapping("/enable")
    public ResponseEntity<Void> enable(@Valid @RequestBody MfaCodeRequest request, Authentication authentication,
                                       HttpServletRequest httpRequest) {
        HttpSession session = httpRequest.getSession();
        mfa.enable(authentication.getName(),
                (MfaService.PendingEnrollment) session.getAttribute(MfaService.PENDING_ENROLLMENT),
                request.code(), session.getId());
        session.removeAttribute(MfaService.PENDING_ENROLLMENT);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/disable")
    public ResponseEntity<Void> disable(@Valid @RequestBody PasswordConfirmRequest request, Authentication authentication) {
        mfa.disable(authentication.getName(), request.password());
        return ResponseEntity.noContent().build();
    }
}
