package com.moneyup.backend.dto;

public record MfaStatusResponse(boolean enabled, int recoveryCodesRemaining) {
}
