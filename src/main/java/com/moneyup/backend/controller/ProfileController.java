package com.moneyup.backend.controller;

import com.moneyup.backend.dto.*;
import com.moneyup.backend.service.MfaService;
import com.moneyup.backend.service.ProfileService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;

@RestController
@RequestMapping("/api/profile")
public class ProfileController {
    private final ProfileService profile;

    private final MfaService mfa;

    public ProfileController(ProfileService profile, MfaService mfa) {
        this.profile = profile;
        this.mfa = mfa;
    }

    @GetMapping
    public ResponseEntity<ProfileResponse> get(Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profile.get(authentication.getName()));
    }

    @PutMapping
    public ProfileResponse update(@Valid @RequestBody ProfileUpdateRequest request, Authentication authentication) {
        return profile.update(authentication.getName(), request.username(), request.email());
    }

    @PostMapping("/email/start")
    public ResponseEntity<Void> startEmailChange(@Valid @RequestBody EmailChangeRequest request, Authentication authentication,
                                                 HttpServletRequest httpRequest) {
        var pending = mfa.startEmailChange(authentication.getName(), request.password(), request.email());
        httpRequest.getSession().setAttribute(MfaService.PENDING_EMAIL, pending);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/email/confirm")
    public ProfileResponse confirmEmailChange(@Valid @RequestBody MfaCodeRequest request, Authentication authentication,
                                              HttpServletRequest httpRequest) {
        HttpSession session = httpRequest.getSession();
        String old = profile.changeEmail(authentication.getName(),
                (MfaService.PendingEnrollment) session.getAttribute(MfaService.PENDING_EMAIL), request.code());
        session.removeAttribute(MfaService.PENDING_EMAIL);
        mfa.notifyEmailChanged(old); // after the change has committed
        return profile.get(authentication.getName());
    }

    @PutMapping("/password")
    public ResponseEntity<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request, Authentication authentication,
                                               HttpServletRequest httpRequest) {
        profile.changePassword(authentication.getName(), request.currentPassword(), request.newPassword(),
                httpRequest.getSession().getId());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/picture")
    public ResponseEntity<byte[]> picture(Authentication authentication) {
        var picture = profile.picture(authentication.getName())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No profile picture."));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(picture.getContentType()))
                .header("X-Content-Type-Options", "nosniff")
                .cacheControl(CacheControl.noCache().cachePrivate())
                .body(picture.getData());
    }

    @PutMapping(value = "/picture", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Void> setPicture(@RequestParam("file") MultipartFile file, Authentication authentication) throws IOException {
        profile.setPicture(authentication.getName(), file.getContentType(), file.getBytes());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/picture")
    public ResponseEntity<Void> deletePicture(Authentication authentication) {
        profile.deletePicture(authentication.getName());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping
    public ResponseEntity<Void> deleteAccount(@Valid @RequestBody PasswordConfirmRequest request, Authentication authentication,
                                              HttpServletRequest httpRequest) {
        profile.deleteAccount(authentication.getName(), request.password());
        var session = httpRequest.getSession(false);
        if (session != null) session.invalidate();
        SecurityContextHolder.clearContext();
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<java.util.Map<String, String>> tooLarge() {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE)
                .body(java.util.Map.of("message", "Choose a PNG, JPEG or WebP image under 1 MB."));
    }
}
