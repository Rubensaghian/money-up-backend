package com.moneyup.backend.controller;

import com.moneyup.backend.dto.*;
import com.moneyup.backend.service.ProfileService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;

@RestController
@RequestMapping("/api/profile")
public class ProfileController {
    private final ProfileService profile;
    private final SecurityContextRepository securityContextRepository;

    public ProfileController(ProfileService profile, SecurityContextRepository securityContextRepository) {
        this.profile = profile;
        this.securityContextRepository = securityContextRepository;
    }

    @GetMapping
    public ResponseEntity<ProfileResponse> get(Authentication authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(profile.get(authentication.getName()));
    }

    @PutMapping
    public ProfileResponse update(@Valid @RequestBody ProfileUpdateRequest request, Authentication authentication,
                                  HttpServletRequest httpRequest, HttpServletResponse response) {
        ProfileResponse updated = profile.update(authentication.getName(), request.username(), request.email());
        if (!updated.username().equals(authentication.getName())) {
            // The session's principal is the username, so re-point it or the next request would 401.
            var renamed = UsernamePasswordAuthenticationToken.authenticated(
                    updated.username(), authentication.getCredentials(), authentication.getAuthorities());
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(renamed);
            SecurityContextHolder.setContext(context);
            securityContextRepository.saveContext(context, httpRequest, response);
        }
        return updated;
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
