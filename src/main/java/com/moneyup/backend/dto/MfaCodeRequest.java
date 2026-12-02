package com.moneyup.backend.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record MfaCodeRequest(@NotBlank(message = "Enter your code.") @Size(max = 64, message = "Enter your code.") String code) {
}
