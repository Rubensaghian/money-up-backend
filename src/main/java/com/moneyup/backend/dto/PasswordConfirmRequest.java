package com.moneyup.backend.dto;

import jakarta.validation.constraints.NotBlank;

public record PasswordConfirmRequest(@NotBlank(message = "Enter your password to confirm") String password) {
}
