package com.moneyup.backend.dto;

public record MfaSetupResponse(String secret, String otpauthUri) {
}
