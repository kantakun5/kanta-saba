package dev.fugu.map.gateway.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SessionCookieSignerTest {

    private static final byte[] KEY_A = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    private static final byte[] KEY_B = "fedcba9876543210fedcba9876543210".getBytes(StandardCharsets.UTF_8);

    @Test
    void rejectsShortSigningKey() {
        assertThrows(IllegalArgumentException.class, () -> new SessionCookieSigner(new byte[31]));
    }

    @Test
    void signAndVerifyRoundTripAndTamperRejection() {
        SessionCookieSigner signer = new SessionCookieSigner(KEY_A);
        SessionCookieSigner otherSigner = new SessionCookieSigner(KEY_B);
        String sid = "AbCdEfGhIjKlMnOpQrStUvWxYz012345";

        String signed = signer.sign(sid);
        assertEquals(Optional.of(sid), signer.verifyAndExtract(signed));
        assertTrue(otherSigner.verifyAndExtract(signed).isEmpty());

        assertTrue(signer.verifyAndExtract("X" + signed.substring(1)).isEmpty());
        int dot = signed.indexOf('.');
        char flipped = signed.charAt(dot + 1) == 'A' ? 'B' : 'A';
        assertTrue(signer.verifyAndExtract(signed.substring(0, dot + 1) + flipped + signed.substring(dot + 2)).isEmpty());
        assertTrue(signer.verifyAndExtract(sid).isEmpty());
        assertTrue(signer.verifyAndExtract(signed + ".extra").isEmpty());
        assertTrue(signer.verifyAndExtract(null).isEmpty());
        assertTrue(signer.verifyAndExtract("").isEmpty());
    }

    @Test
    void buildsCookieHeadersAndParsesCookies() {
        SessionCookieSigner signer = new SessionCookieSigner(KEY_A);
        String signed = signer.sign("AbCdEfGhIjKlMnOpQrStUvWxYz012345");

        String secureHeader = signer.buildSetCookieHeader(signed, true, 3600);
        assertTrue(secureHeader.startsWith("fugu_map_sid=" + signed));
        assertTrue(secureHeader.contains("Path=/map"));
        assertTrue(secureHeader.contains("HttpOnly"));
        assertTrue(secureHeader.contains("SameSite=Lax"));
        assertTrue(secureHeader.contains("Max-Age=3600"));
        assertTrue(secureHeader.contains("; Secure"));

        String insecureHeader = signer.buildSetCookieHeader(signed, false, 60);
        assertFalse(insecureHeader.contains("Secure"));

        String cleared = signer.buildClearCookieHeader(true);
        assertTrue(cleared.startsWith("fugu_map_sid=;"));
        assertTrue(cleared.contains("Max-Age=0"));
        assertTrue(cleared.contains("; Secure"));

        Map<String, String> parsed = SessionCookieSigner.parseCookies(
                "other=1; fugu_map_sid=\"" + signed + "\"; malformed; empty=");
        assertEquals(signed, parsed.get(SessionCookieSigner.COOKIE_NAME));
        assertEquals("1", parsed.get("other"));
    }
}
