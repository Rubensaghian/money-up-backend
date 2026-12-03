package com.moneyup.backend.controller;

import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.dto.AuthResponse;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class SessionController {
    private final UserRepository users;

    public SessionController(UserRepository users) {
        this.users = users;
    }

    @GetMapping("/api/me")
    public ResponseEntity<AuthResponse> currentUser(Authentication authentication) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new AuthResponse(users.findByPrincipal(authentication.getName()).orElseThrow(() ->
                        new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please log in again.")).getUsername()));
    }
}
