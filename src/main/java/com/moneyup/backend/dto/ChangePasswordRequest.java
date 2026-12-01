package com.moneyup.backend.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.nio.charset.StandardCharsets;

public record ChangePasswordRequest(
        @NotBlank(message = "Enter your current password") String currentPassword,
        @NotBlank(message = "Must provide a password")
        @Size(min = 8, message = "Password must have at least 8 characters") String newPassword) {

    // BCrypt only accepts 72 bytes, and multibyte characters count more than one
    @AssertTrue(message = "Password is too long")
    private boolean isPasswordLengthValid() {
        return newPassword == null || newPassword.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
}
