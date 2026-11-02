package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GatewaySecretTest {
    private static final String SAMPLE = "unit-test-secret-ok";

    @Test
    void devDefaultIsRefusedUnlessExplicitlyAllowed() {
        assertEquals("EMPTY_SECRET", GatewaySecret.resolve(false, null, null).code());
        assertEquals(
                "DEV_SECRET_REFUSED",
                GatewaySecret.resolve(false, GatewaySecret.DEV, null).code());
        GatewaySecret.Decision decision = GatewaySecret.resolve(false, null, null, true);
        assertTrue(decision.ok());
        assertEquals(GatewaySecret.DEV, decision.secret());
        assertEquals(GatewaySecret.WARNING, decision.warning());
        GatewaySecret.Decision explicit =
                GatewaySecret.resolve(false, GatewaySecret.DEV, null, true);
        assertTrue(explicit.ok());
        assertEquals(GatewaySecret.WARNING, explicit.warning());
    }

    @Test
    void productionRefusesDevAndEmptyAndShort(@TempDir Path tmp) throws Exception {
        assertEquals("EMPTY_SECRET", GatewaySecret.resolve(true, null, null).code());
        assertEquals("EMPTY_SECRET", GatewaySecret.resolve(true, "   ", null).code());
        assertEquals("DEV_SECRET_REFUSED", GatewaySecret.resolve(true, GatewaySecret.DEV, null).code());
        assertEquals("SECRET_TOO_SHORT", GatewaySecret.resolve(true, "change-me", null).code());
        assertNull(GatewaySecret.resolve(true, GatewaySecret.DEV, null).secret());

        Path missing = tmp.resolve("missing.txt");
        GatewaySecret.Decision absent = GatewaySecret.resolve(true, SAMPLE, missing);
        assertEquals("SECRET_FILE_MISSING", absent.code());
        assertNull(absent.secret());
        String logged = String.valueOf(absent.code()) + String.valueOf(absent.warning());
        assertFalse(logged.contains(SAMPLE));

        Path empty = tmp.resolve("empty.txt");
        Files.writeString(empty, "\n");
        assertEquals("EMPTY_SECRET", GatewaySecret.resolve(true, null, empty).code());
    }

    @Test
    void productionReadsFirstLineWithoutEchoingIt(@TempDir Path tmp) throws Exception {
        Path file = tmp.resolve("media-gateway.secret");
        Files.writeString(file, SAMPLE + "\r\nsecond-line-not-secret\n", StandardCharsets.UTF_8);
        GatewaySecret.Decision decision = GatewaySecret.resolve(true, GatewaySecret.DEV, file);
        assertTrue(decision.ok());
        assertNull(decision.warning());
        assertNull(decision.code());
        assertTrue(MessageDigest.isEqual(sha(SAMPLE), sha(decision.secret())), "secret bytes differ");
        String logged = String.valueOf(decision.code()) + String.valueOf(decision.warning());
        assertFalse(logged.contains(SAMPLE));
        assertFalse(decision.secret().contains("second-line"));
    }

    private static byte[] sha(String value) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    }
}
