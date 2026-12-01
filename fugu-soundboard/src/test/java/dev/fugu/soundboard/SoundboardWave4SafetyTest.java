package dev.fugu.soundboard;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W4-A fugu-soundboard fixes (BUG-054, BUG-055). */
final class SoundboardWave4SafetyTest {
    @Test
    void bug054CopyBoundedAbortsAndDeletesOversizedStream(@TempDir Path dir) throws Exception {
        Path okTarget = dir.resolve("ok.mp3");
        long written =
                DiscordSoundImporter.copyBounded(
                        new ByteArrayInputStream(new byte[1024]), okTarget, 1024);
        assertEquals(1024L, written);
        assertEquals(1024L, Files.size(okTarget));

        Path overTarget = dir.resolve("over.mp3");
        assertThrows(
                IOException.class,
                () ->
                        DiscordSoundImporter.copyBounded(
                                new ByteArrayInputStream(new byte[1025]), overTarget, 1024));
        assertFalse(Files.exists(overTarget));
    }

    @Test
    void bug055ReplaceAtomicallyReplacesOnlyOnSuccess(@TempDir Path dir) throws Exception {
        Path existing = dir.resolve("discord_123.ogg");
        byte[] orig = "valid-ogg-v1".getBytes(StandardCharsets.UTF_8);
        Files.write(existing, orig);

        Path temp = dir.resolve("discord_123.ogg.tmp");
        byte[] next = "valid-ogg-v2".getBytes(StandardCharsets.UTF_8);
        Files.write(temp, next);
        DiscordSoundImporter.replaceAtomically(temp, existing);
        assertArrayEquals(next, Files.readAllBytes(existing));
        assertFalse(Files.exists(temp));
    }
}
