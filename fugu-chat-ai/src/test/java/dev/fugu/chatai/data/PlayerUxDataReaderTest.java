package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Synthetic-fixture tests for {@link PlayerUxDataReader}; never touches real data. */
final class PlayerUxDataReaderTest {

    @TempDir Path tempDir;

    private static String sha256(Path file) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
        StringBuilder out = new StringBuilder();
        for (byte b : digest) {
            out.append(String.format("%02x", b));
        }
        return out.toString();
    }

    private Path writeDeaths(String text) throws Exception {
        Path file = tempDir.resolve("last-deaths.yml");
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void readsNewestHistoryEntryWithDisplayWorldName() throws Exception {
        UUID player = UUID.randomUUID();
        Path file = writeDeaths("""
                deaths:
                  "%s":
                    history:
                      - world: "world"
                        display: "メインワールド"
                        x: 100.5
                        y: 64.0
                        z: -200.25
                        at: 2000
                      - world: "world"
                        display: "古い表示"
                        x: 1.0
                        y: 2.0
                        z: 3.0
                        at: 1000
                """.formatted(player));
        String before = sha256(file);

        Optional<PlayerUxDataReader.DeathLocation> result =
                new PlayerUxDataReader(file).read(player);

        assertTrue(result.isPresent());
        assertEquals("メインワールド", result.get().worldCatalogName());
        assertEquals(100.5d, result.get().x(), 0.0d);
        assertEquals(64.0d, result.get().y(), 0.0d);
        assertEquals(-200.25d, result.get().z(), 0.0d);
        assertEquals(before, sha256(file), "YAML source must be unchanged");
    }

    @Test
    void readsLegacySingleEntryFormat() throws Exception {
        UUID player = UUID.randomUUID();
        Path file = writeDeaths("""
                deaths:
                  "%s":
                    world: "world_nether"
                    display: "ネザー"
                    x: 10
                    y: 70
                    z: -5
                    at: 1234
                """.formatted(player));
        Optional<PlayerUxDataReader.DeathLocation> result =
                new PlayerUxDataReader(file).read(player);
        assertTrue(result.isPresent());
        assertEquals("ネザー", result.get().worldCatalogName());
        assertEquals(10.0d, result.get().x(), 0.0d);
        assertEquals(-5.0d, result.get().z(), 0.0d);
    }

    @Test
    void skipsEntriesWithNonFiniteCoordinates() throws Exception {
        UUID player = UUID.randomUUID();
        Path file = writeDeaths("""
                deaths:
                  "%s":
                    history:
                      - world: "world"
                        display: "壊れた記録"
                        x: .nan
                        y: 64.0
                        z: 0.0
                        at: 3000
                      - world: "world"
                        display: "有効な記録"
                        x: 7.0
                        y: 8.0
                        z: 9.0
                        at: 2000
                """.formatted(player));
        Optional<PlayerUxDataReader.DeathLocation> result =
                new PlayerUxDataReader(file).read(player);
        assertTrue(result.isPresent());
        assertEquals("有効な記録", result.get().worldCatalogName());
        assertEquals(7.0d, result.get().x(), 0.0d);
    }

    @Test
    void missingAbsentCorruptAndNullYieldEmpty() throws Exception {
        UUID player = UUID.randomUUID();
        assertTrue(new PlayerUxDataReader(tempDir.resolve("missing.yml")).read(player).isEmpty());

        Path otherOnly = writeDeaths("""
                deaths:
                  "%s":
                    history:
                      - world: "world"
                        x: 1.0
                        y: 2.0
                        z: 3.0
                """.formatted(UUID.randomUUID()));
        assertTrue(new PlayerUxDataReader(otherOnly).read(player).isEmpty());

        Path corrupt = writeDeaths("deaths:\n\tbroken: [unclosed\n");
        assertTrue(new PlayerUxDataReader(corrupt).read(player).isEmpty());

        Path valid = writeDeaths("""
                deaths:
                  "%s":
                    history:
                      - world: "world"
                        x: 1.0
                        y: 2.0
                        z: 3.0
                """.formatted(player));
        assertTrue(new PlayerUxDataReader(valid).read(null).isEmpty());
        assertTrue(new PlayerUxDataReader(null).read(player).isEmpty());
    }
}
