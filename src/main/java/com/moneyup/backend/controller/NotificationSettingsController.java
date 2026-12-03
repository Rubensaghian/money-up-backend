package com.moneyup.backend.controller;

import com.moneyup.backend.NotificationFrequency;
import com.moneyup.backend.Repository.UserRepository;
import com.moneyup.backend.User;
import com.moneyup.backend.dto.NotificationSettingsRequest;
import com.moneyup.backend.dto.NotificationSettingsResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/settings/notifications")
public class NotificationSettingsController {
    private final UserRepository users;

    public NotificationSettingsController(UserRepository users) { this.users = users; }

    @GetMapping
    public NotificationSettingsResponse get(Authentication authentication) {
        return toResponse(user(authentication));
    }

    // Always operates on the authenticated user; no user id is accepted from the client.
    @PatchMapping
    @Transactional
    public NotificationSettingsResponse update(@Valid @RequestBody NotificationSettingsRequest request, Authentication authentication) {
        User user = user(authentication);
        if (request.notificationsEnabled() != null) user.setNotificationsEnabled(request.notificationsEnabled());
        if (request.notificationFrequency() != null) {
            user.setNotificationFrequency(NotificationFrequency.valueOf(request.notificationFrequency()));
        }
        if (request.alertThresholdPercent() != null) user.setAlertThresholdPercent(request.alertThresholdPercent());
        return toResponse(users.save(user));
    }

    private User user(Authentication authentication) {
        return users.findByPrincipal(authentication.getName()).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Please log in again."));
    }

    private NotificationSettingsResponse toResponse(User u) {
        return new NotificationSettingsResponse(u.isNotificationsEnabled(), u.getNotificationFrequency().name(), u.getAlertThresholdPercent());
    }
}
