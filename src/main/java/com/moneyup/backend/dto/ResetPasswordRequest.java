package com.moneyup.backend.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.nio.charset.StandardCharsets;

public record ResetPasswordRequest(
        @NotBlank(message = "Reset token is required") String token,
        @NotBlank(message = "Must provide a password")
        @Size(min = 8, message = "Password must have at least 8 characters") String password) {

    // BCrypt only accepts 72 bytes, and multibyte characters count more than one
    @AssertTrue(message = "Password is too long")
    private boolean isPasswordLengthValid() {
        return password == null || password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
}
