package dev.fugu.media.bridge;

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

class MediaSecretTest {
    private static final String SAMPLE = "unit-test-secret-ok";

    @Test
    void devDefaultIsRefusedUnlessExplicitlyAllowed(@TempDir Path tmp) {
        assertEquals("DEV_SECRET_REFUSED", MediaSecret.fromConfig(false, MediaSecret.DEV, "", tmp).code());
        assertEquals(
                "EMPTY_SECRET",
                MediaSecret.fromConfig(false, "", "", tmp).code());
        MediaSecret.Decision decision =
                MediaSecret.fromConfig(false, MediaSecret.DEV, "", tmp, true);
        assertTrue(decision.ok());
        assertEquals(MediaSecret.DEV, decision.secret());
        assertEquals(MediaSecret.WARNING, decision.warning());
        MediaSecret.Decision blank =
                MediaSecret.fromConfig(false, "", "", tmp, true);
        assertTrue(blank.ok());
        assertEquals(MediaSecret.WARNING, blank.warning());
    }

    @Test
    void productionRefusesDevEmptyAndMissingFile(@TempDir Path tmp) {
        assertEquals("DEV_SECRET_REFUSED", MediaSecret.fromConfig(true, MediaSecret.DEV, "", tmp).code());
        assertEquals("EMPTY_SECRET", MediaSecret.fromConfig(true, "  ", "", tmp).code());
        assertEquals("SECRET_TOO_SHORT", MediaSecret.fromConfig(true, "change-me", "", tmp).code());
        assertNull(MediaSecret.fromConfig(true, MediaSecret.DEV, "", tmp).secret());
        MediaSecret.Decision missing = MediaSecret.fromConfig(true, SAMPLE, "no-such.txt", tmp);
        assertEquals("SECRET_FILE_MISSING", missing.code());
        String logged = String.valueOf(missing.code()) + String.valueOf(missing.warning());
        assertFalse(logged.contains(SAMPLE));
        assertEquals("SECRET_PATH", MediaSecret.fromConfig(true, "", "../outside.txt", tmp).code());
    }

    @Test
    void productionReadsFileWithoutPuttingItInTheCode(@TempDir Path tmp) throws Exception {
        Path file = tmp.resolve("media-gateway.secret");
        Files.writeString(file, SAMPLE + "\nignored\n", StandardCharsets.UTF_8);
        MediaSecret.Decision decision = MediaSecret.fromConfig(true, MediaSecret.DEV, "media-gateway.secret", tmp);
        assertTrue(decision.ok());
        assertNull(decision.warning());
        assertTrue(MessageDigest.isEqual(sha(SAMPLE), sha(decision.secret())), "secret bytes differ");
        String logged = String.valueOf(decision.code()) + String.valueOf(decision.warning());
        assertFalse(logged.contains(SAMPLE));
        assertFalse(decision.secret().contains("ignored"));
    }

    private static byte[] sha(String value) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
    }
}
