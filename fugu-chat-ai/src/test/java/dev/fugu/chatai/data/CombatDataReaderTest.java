package dev.fugu.chatai.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CombatDataReaderTest {

    private static final UUID PLAYER = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    @Test
    void readCombatAndHunter(@TempDir Path dir) throws Exception {
        Path yml = writePlayersYml(dir);
        CombatDataReader reader = new CombatDataReader(yml);

        Optional<PlayerDataSnapshot.CombatSummary> combat = reader.readCombat(PLAYER);
        assertTrue(combat.isPresent());
        assertEquals("ハンター", combat.get().jobCatalogName());
        assertEquals(Map.of("ハンター", 1600L, "ウォーリアー", 450L), combat.get().jobXpByCatalogName());
        assertEquals(600L, combat.get().combatXp());
        assertEquals(900L, combat.get().lifeXp());
        // jobPoolTotalSp(1600) = base5 + 4 thresholds; combatSp(600)=2; lifetimeSp(5000)=3.
        assertEquals(9L, combat.get().jobSp());
        assertEquals(2L, combat.get().combatSp());
        assertEquals(3L, combat.get().lifetimeSp());
        assertEquals(1, combat.get().unlockedSkillCount());

        Optional<PlayerDataSnapshot.JobLevel> hunter = reader.readHunter(PLAYER);
        assertTrue(hunter.isPresent());
        assertEquals("ハンター", hunter.get().catalogName());
        assertEquals(1600L, hunter.get().xpInLevel());
        assertEquals(null, hunter.get().xpToNext(), "combat hunter remaining must stay unconfirmed");
    }

    @Test
    void missingFileAndUnknownPlayerYieldEmpty(@TempDir Path dir) throws Exception {
        CombatDataReader missing = new CombatDataReader(dir.resolve("players.yml"));
        assertTrue(missing.readCombat(PLAYER).isEmpty());
        assertTrue(missing.readHunter(PLAYER).isEmpty());

        Path yml = writePlayersYml(dir);
        CombatDataReader reader = new CombatDataReader(yml);
        UUID stranger = UUID.fromString("123e4567-e89b-12d3-a456-426614174999");
        assertTrue(reader.readCombat(stranger).isEmpty());
        assertTrue(reader.readHunter(stranger).isEmpty());
        assertTrue(reader.readCombat(null).isEmpty());
    }

    @Test
    void unknownJobIdIsNeverGuessed(@TempDir Path dir) throws Exception {
        Path yml =
                dir.resolve("players.yml");
        Files.writeString(
                yml,
                """
                players:
                  %s:
                    job: mysterious
                    combat-xp: 10
                    job-xp:
                      mysterious: 100
                """.formatted(PLAYER),
                StandardCharsets.UTF_8);
        CombatDataReader reader = new CombatDataReader(yml);
        PlayerDataSnapshot.CombatSummary summary = reader.readCombat(PLAYER).orElseThrow();
        assertEquals("", summary.jobCatalogName());
        assertEquals(0L, summary.jobSp());
        assertTrue(summary.jobXpByCatalogName().isEmpty());
        assertTrue(reader.readHunter(PLAYER).isEmpty());
    }

    @Test
    void curvesMatchProductFormulas() {
        assertEquals(5L, CombatDataReader.jobPoolTotalSp(0L));
        assertEquals(6L, CombatDataReader.jobPoolTotalSp(150L));
        assertEquals(60L, CombatDataReader.jobPoolTotalSp(1_000_000L));
        assertEquals(40L, CombatDataReader.combatSp(1_000_000L));
        assertEquals(0L, CombatDataReader.combatSp(199L));
        assertEquals(13L, CombatDataReader.lifetimeSp(100_000L));
        assertEquals(15L, CombatDataReader.lifetimeSp(150_000L));
    }

    private static Path writePlayersYml(Path dir) throws Exception {
        Path yml = dir.resolve("players.yml");
        Files.writeString(
                yml,
                """
                players:
                  %s:
                    job: hunter
                    combat-xp: 600
                    life-xp: 900
                    migrated-lifetime-xp: 5000
                    job-xp:
                      hunter: 1600
                      warrior: 450
                    skills:
                      uid-one:
                        skill-id: hunter_shot
                      uid-two:
                        skill-id: ""
                """.formatted(PLAYER),
                StandardCharsets.UTF_8);
        return yml;
    }
}
