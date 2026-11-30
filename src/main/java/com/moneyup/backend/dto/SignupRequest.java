package com.moneyup.backend.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

public class SignupRequest {
    @Getter
    @Setter
    @NotBlank(message = "Username cannot be blank")
    @Size(min = 3, max = 20, message = "Username must be between 3 and 20")
    private String username;
    @Getter
    @Setter
    @NotBlank(message = "Email is required")
    @Email(message = "Invalid email format")
    private String email;
    @Getter
    @Setter
    @NotBlank(message = "Must provide a password")
    @Size(min = 8, message = "Password must have at least 8 characters")
    private String password;

    // BCrypt only accepts 72 bytes, and multibyte characters count more than one
    @AssertTrue(message = "Password is too long")
    private boolean isPasswordLengthValid() {
        return password == null || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 72;
    }


}
