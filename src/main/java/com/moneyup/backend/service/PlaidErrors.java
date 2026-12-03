package com.moneyup.backend.service;

import retrofit2.Response;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class PlaidErrors {
    private static final Pattern CODE = Pattern.compile("\"error_code\"\\s*:\\s*\"([A-Z_]+)\"");

    private PlaidErrors() {}

    /** The Plaid error_code of a failed response, or null. Reads the body, so call once. */
    static String code(Response<?> response) throws IOException {
        if (response.errorBody() == null) return null;
        Matcher matcher = CODE.matcher(response.errorBody().string());
        return matcher.find() ? matcher.group(1) : null;
    }
}
