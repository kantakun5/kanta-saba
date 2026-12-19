package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RpgDataReaderTest {

    private static final UUID PLAYER = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    @Test
    void readLifetimeXpAndAttackNodes(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("lifetime-xp.yml"), PLAYER + ": 12000\n", StandardCharsets.UTF_8);
        Files.writeString(
                dir.resolve("attack-tree.yml"),
                """
                players:
                  %s:
                  - ATK01
                  - ATK02
                  - ATK99
                  - ATK01
                """.formatted(PLAYER),
                StandardCharsets.UTF_8);

        Optional<PlayerDataSnapshot.RpgSummary> result = new RpgDataReader(dir).read(PLAYER);
        assertTrue(result.isPresent());
        assertEquals(12_000L, result.get().lifetimeXp());
        // earned(12000)=5; spent ATK01(1)+ATK02(1)=2 (unknown/duplicate ids ignored) -> available 3.
        assertEquals(3L, result.get().skillPoints());
        assertEquals(2, result.get().unlockedAttackNodes());
    }

    @Test
    void missingLifetimeFileIsEmptyMissingAttackTreeCountsZero(@TempDir Path dir) throws Exception {
        assertTrue(new RpgDataReader(dir).read(PLAYER).isEmpty());

        Files.writeString(dir.resolve("lifetime-xp.yml"), PLAYER + ": 500\n", StandardCharsets.UTF_8);
        PlayerDataSnapshot.RpgSummary summary = new RpgDataReader(dir).read(PLAYER).orElseThrow();
        assertEquals(500L, summary.lifetimeXp());
        assertEquals(1L, summary.skillPoints());
        assertEquals(0, summary.unlockedAttackNodes());
    }

    @Test
    void absentPlayerRowReadsAsZeroLifetime(@TempDir Path dir) throws Exception {
        Files.writeString(
                dir.resolve("lifetime-xp.yml"),
                "123e4567-e89b-12d3-a456-426614174999: 5000\n",
                StandardCharsets.UTF_8);
        PlayerDataSnapshot.RpgSummary summary = new RpgDataReader(dir).read(PLAYER).orElseThrow();
        assertEquals(0L, summary.lifetimeXp());
        assertEquals(0L, summary.skillPoints());
    }

    @Test
    void totalSpEarnedMatchesProductCurve() {
        assertEquals(0, RpgDataReader.totalSpEarned(499L));
        assertEquals(1, RpgDataReader.totalSpEarned(500L));
        assertEquals(5, RpgDataReader.totalSpEarned(12_000L));
        assertEquals(13, RpgDataReader.totalSpEarned(100_000L));
        assertEquals(15, RpgDataReader.totalSpEarned(150_000L));
    }
}
