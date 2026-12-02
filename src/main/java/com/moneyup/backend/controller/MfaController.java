package com.moneyup.backend.controller;

import com.moneyup.backend.dto.*;
import com.moneyup.backend.service.MfaService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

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

    @PostMapping("/setup")
    public MfaSetupResponse setup(@Valid @RequestBody PasswordConfirmRequest request, Authentication authentication) {
        return mfa.setup(authentication.getName(), request.password());
    }

    @PostMapping("/enable")
    public RecoveryCodesResponse enable(@Valid @RequestBody MfaCodeRequest request, Authentication authentication,
                                        HttpServletRequest httpRequest) {
        return new RecoveryCodesResponse(
                mfa.enable(authentication.getName(), request.code(), httpRequest.getSession().getId()));
    }

    @PostMapping("/disable")
    public ResponseEntity<Void> disable(@Valid @RequestBody MfaConfirmRequest request, Authentication authentication) {
        mfa.disable(authentication.getName(), request.password(), request.code());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/recovery-codes")
    public RecoveryCodesResponse regenerate(@Valid @RequestBody MfaConfirmRequest request, Authentication authentication) {
        return new RecoveryCodesResponse(
                mfa.regenerateRecoveryCodes(authentication.getName(), request.password(), request.code()));
    }
}
