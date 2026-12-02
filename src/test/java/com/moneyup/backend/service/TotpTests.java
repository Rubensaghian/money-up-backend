package com.moneyup.backend.service;

import org.junit.jupiter.api.Test;

import java.util.OptionalLong;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.assertEquals;

class TotpTests {
    private static final byte[] KEY = "12345678901234567890".getBytes(US_ASCII);

    @Test
    void matchesTheRfc6238Sha1Vectors() {
        long[] times = {59, 1111111109, 1111111111, 1234567890, 2000000000, 20000000000L};
        String[] codes = {"94287082", "07081804", "14050471", "89005924", "69279037", "65353130"};
        for (int i = 0; i < times.length; i++) assertEquals(codes[i], Totp.code(KEY, times[i] / 30, 8));
    }

    @Test
    void acceptsOneStepOfDriftAndNoMore() {
        long now = 1111111111;
        long step = now / 30;
        for (long drift = -1; drift <= 1; drift++) {
            assertEquals(OptionalLong.of(step + drift), Totp.matchingStep(KEY, Totp.code(KEY, step + drift, 6), now));
        }
        assertEquals(OptionalLong.empty(), Totp.matchingStep(KEY, Totp.code(KEY, step - 2, 6), now));
        assertEquals(OptionalLong.empty(), Totp.matchingStep(KEY, Totp.code(KEY, step + 2, 6), now));
    }

    @Test
    void base32MatchesTheRfc4648VectorsWithoutPadding() {
        String[] plain = {"", "f", "fo", "foo", "foob", "fooba", "foobar"};
        String[] encoded = {"", "MY", "MZXQ", "MZXW6", "MZXW6YQ", "MZXW6YTB", "MZXW6YTBOI"};
        for (int i = 0; i < plain.length; i++) assertEquals(encoded[i], Totp.base32(plain[i].getBytes(US_ASCII)));
    }
}
