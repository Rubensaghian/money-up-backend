package com.moneyup.backend.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

public record EmailChangeRequest(
        @NotBlank(message = "Enter your password to confirm") String password,
        @NotBlank(message = "Email is required") @Email(message = "Invalid email format") String email) {
}
