package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Synthetic-fixture tests for {@link HuntDataReader}; never touches real data. */
final class HuntDataReaderTest {

    @TempDir Path tempDir;

    private static String sha256(Path file) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
        StringBuilder out = new StringBuilder();
        for (byte b : digest) {
            out.append(String.format("%02x", b));
        }
        return out.toString();
    }

    private static String dayKey(LocalDateTime tokyoLocal) {
        LocalDate date = tokyoLocal.toLocalDate();
        if (tokyoLocal.toLocalTime().isBefore(LocalTime.of(2, 0))) {
            date = date.minusDays(1);
        }
        return date.toString();
    }

    private Path writeResidue(String text) throws Exception {
        Path dir = tempDir.resolve("FuguRpg");
        Files.createDirectories(dir);
        Path file = dir.resolve("hunt-residue.yml");
        Files.writeString(file, text, StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void countsRetainedAwardsTodaysGrantsAndPendingWithoutLeakingRawValues() throws Exception {
        UUID player = UUID.randomUUID();
        String today = dayKey(LocalDateTime.now(ZoneId.of("Asia/Tokyo")));
        String yesterday = LocalDate.parse(today).minusDays(1).toString();
        Path file = writeResidue("""
                version: 1
                players:
                  "%s":
                    day: "%s"
                    granted:
                      nikillum: 2
                      chogath: 1
                    awarded:
                      "%s": ["enc-secret-1", "enc-secret-2"]
                      "%s": ["enc-secret-3"]
                    pending: ["BASE64SECRET1", "BASE64SECRET2"]
                """.formatted(player, today, today, yesterday));
        String before = sha256(file);

        Optional<PlayerDataSnapshot.HuntSummary> result =
                new HuntDataReader(tempDir.resolve("FuguRpg")).read(player);

        assertTrue(result.isPresent());
        assertEquals(3L, result.get().residueCollected());
        assertEquals("本日の付与 3 件・保留中の残滓 2 件", result.get().catalogDetail());
        assertFalse(result.get().catalogDetail().contains("nikillum"));
        assertFalse(result.get().catalogDetail().contains("chogath"));
        assertFalse(result.get().catalogDetail().contains("enc-secret"));
        assertFalse(result.get().catalogDetail().contains("BASE64SECRET"));
        assertEquals(before, sha256(file), "YAML source must be unchanged");
    }

    @Test
    void staleGrantedDayCountsAsZeroTodayButAwardsRemainCounted() throws Exception {
        UUID player = UUID.randomUUID();
        Path file = writeResidue("""
                version: 1
                players:
                  "%s":
                    day: "2000-01-01"
                    granted:
                      nikillum: 5
                    awarded_encounters: ["old-1", "old-2"]
                """.formatted(player));
        Optional<PlayerDataSnapshot.HuntSummary> result =
                new HuntDataReader(tempDir.resolve("FuguRpg")).read(player);
        assertTrue(result.isPresent());
        assertEquals(2L, result.get().residueCollected());
        assertEquals("本日の付与 0 件・保留中の残滓 0 件", result.get().catalogDetail());
    }

    @Test
    void absentPlayerInValidFileYieldsZeroSummary() throws Exception {
        writeResidue("""
                version: 1
                players:
                  "%s":
                    awarded_encounters: ["x"]
                """.formatted(UUID.randomUUID()));
        Optional<PlayerDataSnapshot.HuntSummary> result =
                new HuntDataReader(tempDir.resolve("FuguRpg")).read(UUID.randomUUID());
        assertTrue(result.isPresent());
        assertEquals(0L, result.get().residueCollected());
        assertEquals("本日の付与 0 件・保留中の残滓 0 件", result.get().catalogDetail());
    }

    @Test
    void missingCorruptAndNullYieldEmpty() throws Exception {
        UUID player = UUID.randomUUID();
        assertTrue(new HuntDataReader(tempDir.resolve("FuguRpg")).read(player).isEmpty());

        writeResidue("version: 1\nplayers:\n\tbroken: [unclosed\n");
        assertTrue(new HuntDataReader(tempDir.resolve("FuguRpg")).read(player).isEmpty());
        assertTrue(new HuntDataReader(tempDir.resolve("FuguRpg")).read(null).isEmpty());
        assertTrue(new HuntDataReader(null).read(player).isEmpty());
    }
}
