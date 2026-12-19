package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Synthetic-fixture tests for {@link RaidDataReader}; never touches real data. */
final class RaidDataReaderTest {

    @TempDir Path tempDir;

    private static String sha256(Path file) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
        StringBuilder out = new StringBuilder();
        for (byte b : digest) {
            out.append(String.format("%02x", b));
        }
        return out.toString();
    }

    private Path writeStats(String text) throws Exception {
        Path file = tempDir.resolve("raid-stats.yml");
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void readsLifetimeStatsAndMinimumPositiveFastestClear() throws Exception {
        UUID player = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        Path file = writeStats("""
                version: 1
                players:
                  "%s":
                    name: "SomePlayer"
                    runsStarted: 12
                    extractions: 9
                    deaths: 2
                    timeouts: 1
                    bossKills: 5
                    totalLootCoins: 450000
                    bestRunCoins: 98000
                    fastestClearSecT1: 600
                    fastestClearSecT2: 300
                    fastestClearSecT3: 0
                    fastestClearSecT4: 450
                    cooldownUntilEpochMsT1: 9999999999999
                  "%s":
                    runsStarted: 777
                """.formatted(player, other));
        String before = sha256(file);

        Optional<PlayerDataSnapshot.RaidSummary> result = new RaidDataReader(file).read(player);

        assertTrue(result.isPresent());
        PlayerDataSnapshot.RaidSummary summary = result.get();
        assertEquals(12L, summary.runsStarted());
        assertEquals(9L, summary.extractions());
        assertEquals(2L, summary.deaths());
        assertEquals(5L, summary.bossKills());
        assertEquals(450000L, summary.totalLootCoins());
        assertEquals(98000L, summary.bestRunCoins());
        assertEquals(300000L, summary.fastestClearMs());
        assertEquals(before, sha256(file), "YAML source must be unchanged");
    }

    @Test
    void absentPlayerInValidFileYieldsZeroSummaryWithoutFastestClear() throws Exception {
        Path file = writeStats("""
                version: 1
                players:
                  "%s":
                    runsStarted: 3
                """.formatted(UUID.randomUUID()));
        Optional<PlayerDataSnapshot.RaidSummary> result =
                new RaidDataReader(file).read(UUID.randomUUID());
        assertTrue(result.isPresent());
        assertEquals(0L, result.get().runsStarted());
        assertEquals(0L, result.get().totalLootCoins());
        assertNull(result.get().fastestClearMs());
    }

    @Test
    void negativeValuesClampToZeroAndNoFastestRecordStaysNull() throws Exception {
        UUID player = UUID.randomUUID();
        Path file = writeStats("""
                version: 1
                players:
                  "%s":
                    runsStarted: -4
                    totalLootCoins: -100
                    fastestClearSecT1: 0
                    fastestClearSecT2: -20
                """.formatted(player));
        Optional<PlayerDataSnapshot.RaidSummary> result = new RaidDataReader(file).read(player);
        assertTrue(result.isPresent());
        assertEquals(0L, result.get().runsStarted());
        assertEquals(0L, result.get().totalLootCoins());
        assertNull(result.get().fastestClearMs());
    }

    @Test
    void missingUnsupportedVersionCorruptAndNullYieldEmpty() throws Exception {
        UUID player = UUID.randomUUID();
        assertTrue(new RaidDataReader(tempDir.resolve("missing.yml")).read(player).isEmpty());

        Path wrongVersion = writeStats("version: 2\nplayers: {}\n");
        assertTrue(new RaidDataReader(wrongVersion).read(player).isEmpty());

        Path corrupt = writeStats("version: 1\nplayers:\n\tbroken: [unclosed\n");
        assertTrue(new RaidDataReader(corrupt).read(player).isEmpty());

        Path valid = writeStats("version: 1\nplayers: {}\n");
        assertTrue(new RaidDataReader(valid).read(null).isEmpty());
        assertTrue(new RaidDataReader(null).read(player).isEmpty());
    }
}
