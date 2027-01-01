package com.weepwood.imgapi.utils;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IdCardUrlTokenUtilTest {

    private static final String SYNTHETIC_ID = "00000020000101002X";
    private static final String SECRET = "test-secret-for-id-card-url-token";

    @Test
    void shouldRoundTripIdCardWithoutExposingPlaintext() {
        String idCard = SYNTHETIC_ID;

        String token = IdCardUrlTokenUtil.encrypt(idCard, SECRET, "session-a", 1000);

        assertFalse(token.contains(idCard));
        assertEquals(idCard, IdCardUrlTokenUtil.decrypt(token, SECRET, "session-a", 1000));
    }

    @Test
    void shouldUseRandomIvForRepeatedEncryption() {
        String idCard = SYNTHETIC_ID;

        String first = IdCardUrlTokenUtil.encrypt(idCard, SECRET, "session-a", 1000);
        String second = IdCardUrlTokenUtil.encrypt(idCard, SECRET, "session-a", 1000);

        assertFalse(first.equals(second));
        assertEquals(idCard, IdCardUrlTokenUtil.decrypt(first, SECRET, "session-a", 1000));
        assertEquals(idCard, IdCardUrlTokenUtil.decrypt(second, SECRET, "session-a", 1000));
    }

    @Test
    void shouldRejectTamperedToken() {
        String token = IdCardUrlTokenUtil.encrypt(SYNTHETIC_ID, SECRET, "session-a", 1000);
        int changedIndex = token.length() / 2;
        char replacement = token.charAt(changedIndex) == 'A' ? 'B' : 'A';
        String tampered = token.substring(0, changedIndex)
                + replacement
                + token.substring(changedIndex + 1);

        assertThrows(IllegalArgumentException.class,
                () -> IdCardUrlTokenUtil.decrypt(tampered, SECRET, "session-a", 1000));
    }

    @Test
    void limitsLifetimeAndRejectsOtherSessionsAndLegacyLinks() {
        String id = "000000000000000000";
        String token = IdCardUrlTokenUtil.encrypt(id, SECRET, "session-a", 1000);
        for (long now : new long[]{970, 1599}) {
            assertEquals(id, IdCardUrlTokenUtil.decrypt(token, SECRET, "session-a", now));
        }
        for (long now : new long[]{969, 1600, 1601}) {
            assertThrows(IllegalArgumentException.class,
                    () -> IdCardUrlTokenUtil.decrypt(token, SECRET, "session-a", now));
        }
        assertThrows(IllegalArgumentException.class,
                () -> IdCardUrlTokenUtil.decrypt(token, SECRET, "session-b", 1000));
        byte[] legacy = java.util.Base64.getUrlDecoder().decode(token);
        legacy[0] = 1;
        String old = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(legacy);
        for (String invalid : new String[]{old, token + "=", "external-ticket", "a".repeat(129)}) {
            assertThrows(IllegalArgumentException.class,
                    () -> IdCardUrlTokenUtil.decrypt(invalid, SECRET, "session-a", 1000));
        }
    }

    @Test
    void shouldMaskIdCard() {
        assertEquals("0000**********002X", IdCardUrlTokenUtil.mask(SYNTHETIC_ID));
        assertEquals("1101*******1234", IdCardUrlTokenUtil.mask("110105491231234"));
    }
}
