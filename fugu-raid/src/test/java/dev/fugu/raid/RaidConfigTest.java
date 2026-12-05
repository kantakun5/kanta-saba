package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.logging.Logger;
import org.bukkit.configuration.file.FileConfiguration;
import org.junit.jupiter.api.Test;

/**
 * Contract tests for the P4 {@code raid.run.*} typed getters, including boundary, NaN/Infinity and
 * negative-value normalization (patrol P2-02 / P2-04).
 */
final class RaidConfigTest {
    private static final Logger LOGGER = Logger.getLogger("RaidConfigTest");
    private static final String DURATION = "raid.run.duration-seconds";
    private static final String EXTRACT_SECONDS = "raid.run.extract-seconds";
    private static final String EXTRACT_RADIUS = "raid.run.extract-radius";
    private static final String KEEP_RATIO = "raid.run.timeout-keep-ratio";
    private static final String SECONDARY = "raid.run.secondary-extract";
    private static final String BLOCK_OP = "raid.run.block-commands-for-op";
    private static final String ALLOWED = "raid.run.allowed-commands";

    /**
     * In-memory {@link FileConfiguration} that avoids {@code YamlConfiguration}'s snakeyaml
     * dependency; the typed getters only need {@code getInt}/{@code getDouble}/{@code getBoolean}/
     * {@code getStringList}, which {@link org.bukkit.configuration.MemoryConfiguration} provides.
     */
    private static final class TestFileConfiguration extends FileConfiguration {
        @Override
        public String saveToString() {
            return "";
        }

        @Override
        public void loadFromString(String contents) {
            throw new UnsupportedOperationException("read-only test configuration");
        }
    }

    private static RaidConfig config(FileConfiguration yaml) {
        return new RaidConfig(TestPluginSupport.plugin(yaml, LOGGER));
    }

    private static RaidConfig with(String path, Object value) {
        TestFileConfiguration yaml = new TestFileConfiguration();
        yaml.set(path, value);
        return config(yaml);
    }

    @Test
    void defaultsMatchTheP4Design() {
        RaidConfig config = config(new TestFileConfiguration());
        assertEquals(1200, config.runDurationSeconds());
        assertEquals(5, config.extractSeconds());
        assertEquals(3.0, config.extractRadius(), 1e-9);
        assertEquals(0.5, config.timeoutKeepRatio(), 1e-9);
        assertTrue(config.secondaryExtractEnabled());
        assertTrue(config.blockCommandsForOp());
        assertEquals(RaidCommandGuard.DEFAULT_ALLOWED_ROOTS, config.allowedCommands());
    }

    @Test
    void durationSecondsClampsTo30Through7200() {
        assertEquals(30, with(DURATION, 10).runDurationSeconds());
        assertEquals(30, with(DURATION, 30).runDurationSeconds());
        assertEquals(1200, with(DURATION, 1200).runDurationSeconds());
        assertEquals(7200, with(DURATION, 7200).runDurationSeconds());
        assertEquals(7200, with(DURATION, 99_999).runDurationSeconds());
        assertEquals(30, with(DURATION, -5).runDurationSeconds());
    }

    @Test
    void extractSecondsClampsTo1Through60() {
        assertEquals(1, with(EXTRACT_SECONDS, 0).extractSeconds());
        assertEquals(1, with(EXTRACT_SECONDS, 1).extractSeconds());
        assertEquals(5, with(EXTRACT_SECONDS, 5).extractSeconds());
        assertEquals(60, with(EXTRACT_SECONDS, 60).extractSeconds());
        assertEquals(60, with(EXTRACT_SECONDS, 61).extractSeconds());
        assertEquals(1, with(EXTRACT_SECONDS, -10).extractSeconds());
    }

    @Test
    void extractRadiusClampsAndRejectsNonFiniteValues() {
        assertEquals(1.0, with(EXTRACT_RADIUS, 0.5).extractRadius(), 1e-9);
        assertEquals(1.0, with(EXTRACT_RADIUS, -3.0).extractRadius(), 1e-9);
        assertEquals(1.0, with(EXTRACT_RADIUS, 1.0).extractRadius(), 1e-9);
        assertEquals(3.0, with(EXTRACT_RADIUS, 3.0).extractRadius(), 1e-9);
        assertEquals(10.0, with(EXTRACT_RADIUS, 10.0).extractRadius(), 1e-9);
        assertEquals(10.0, with(EXTRACT_RADIUS, 11.0).extractRadius(), 1e-9);
        assertEquals(3.0, with(EXTRACT_RADIUS, Double.NaN).extractRadius(), 1e-9);
        assertEquals(3.0, with(EXTRACT_RADIUS, Double.POSITIVE_INFINITY).extractRadius(), 1e-9);
        assertEquals(3.0, with(EXTRACT_RADIUS, Double.NEGATIVE_INFINITY).extractRadius(), 1e-9);
    }

    @Test
    void timeoutKeepRatioClampsAndRejectsNonFiniteValues() {
        assertEquals(0.0, with(KEEP_RATIO, 0.0).timeoutKeepRatio(), 1e-9);
        assertEquals(0.5, with(KEEP_RATIO, 0.5).timeoutKeepRatio(), 1e-9);
        assertEquals(1.0, with(KEEP_RATIO, 1.0).timeoutKeepRatio(), 1e-9);
        assertEquals(0.0, with(KEEP_RATIO, -0.1).timeoutKeepRatio(), 1e-9);
        assertEquals(1.0, with(KEEP_RATIO, 1.5).timeoutKeepRatio(), 1e-9);
        assertEquals(0.5, with(KEEP_RATIO, Double.NaN).timeoutKeepRatio(), 1e-9);
        assertEquals(0.5, with(KEEP_RATIO, Double.POSITIVE_INFINITY).timeoutKeepRatio(), 1e-9);
        assertEquals(0.5, with(KEEP_RATIO, Double.NEGATIVE_INFINITY).timeoutKeepRatio(), 1e-9);
    }

    @Test
    void booleanFlagsHonourExplicitFalse() {
        assertFalse(with(SECONDARY, false).secondaryExtractEnabled());
        assertTrue(with(SECONDARY, true).secondaryExtractEnabled());
        assertFalse(with(BLOCK_OP, false).blockCommandsForOp());
        assertTrue(with(BLOCK_OP, true).blockCommandsForOp());
    }

    @Test
    void allowedCommandsAreNormalizedAndFallBackToTheDefaults() {
        TestFileConfiguration yaml = new TestFileConfiguration();
        yaml.set(ALLOWED, List.of(" /Raid ", "MSG", "fugubags:bag", "fugu:list", "", "   "));
        assertEquals(
                Set.of("raid", "msg", "bag", "list"), config(yaml).allowedCommands());

        TestFileConfiguration blanks = new TestFileConfiguration();
        blanks.set(ALLOWED, List.of("", "  "));
        assertEquals(
                RaidCommandGuard.DEFAULT_ALLOWED_ROOTS, config(blanks).allowedCommands());

        TestFileConfiguration empty = new TestFileConfiguration();
        empty.set(ALLOWED, List.of());
        assertEquals(RaidCommandGuard.DEFAULT_ALLOWED_ROOTS, config(empty).allowedCommands());
    }

    @Test
    void roomSizeKeysClampAndNeverInvert() {
        assertEquals(16, config(new TestFileConfiguration()).moduleSize());
        assertEquals(8, with("raid.module.size", 1).moduleSize());
        assertEquals(25, with("raid.module.size", 99).moduleSize());

        TestFileConfiguration inverted = new TestFileConfiguration();
        inverted.set("raid.module.min-size", 20);
        inverted.set("raid.module.max-size", 10);
        RaidConfig config = config(inverted);
        assertEquals(20, config.minRoomSize());
        assertEquals(20, config.maxRoomSize(), "maxRoomSize must never fall below minRoomSize");

        TestFileConfiguration narrow = new TestFileConfiguration();
        narrow.set("raid.module.min-size", 12);
        narrow.set("raid.module.max-size", 16);
        RaidConfig narrowConfig = config(narrow);
        assertEquals(12, narrowConfig.minRoomSize());
        assertEquals(16, narrowConfig.maxRoomSize());
    }

    @Test
    void blankWorldNameFallsBackToTheRaidWorld() {
        assertEquals("fugu_raid", with("raid.world", "   ").worldName());
        assertEquals("custom_world", with("raid.world", "custom_world").worldName());
    }

    @Test
    void p5LootAndMobConfigKeysHonorDefaultsOverridesAndClamps() {
        RaidConfig defaults = config(new TestFileConfiguration());
        assertTrue(defaults.customTreasureEnabled());
        assertEquals(1.0, defaults.lootRollsMultiplier(), 1e-9);
        assertTrue(defaults.mobsEnabled());
        assertFalse(defaults.mobsSpawnInTest());
        assertEquals(12, defaults.maxMobsPerFloor());

        assertFalse(with("raid.loot.custom-treasure", false).customTreasureEnabled());
        assertTrue(with("raid.loot.custom-treasure", true).customTreasureEnabled());
        assertFalse(with("raid.mobs.enabled", false).mobsEnabled());
        assertTrue(with("raid.mobs.spawn-in-test", true).mobsSpawnInTest());

        assertEquals(0.25, with("raid.loot.rolls-multiplier", 0.0).lootRollsMultiplier(), 1e-9);
        assertEquals(0.25, with("raid.loot.rolls-multiplier", -2.0).lootRollsMultiplier(), 1e-9);
        assertEquals(0.25, with("raid.loot.rolls-multiplier", 0.25).lootRollsMultiplier(), 1e-9);
        assertEquals(1.5, with("raid.loot.rolls-multiplier", 1.5).lootRollsMultiplier(), 1e-9);
        assertEquals(3.0, with("raid.loot.rolls-multiplier", 3.0).lootRollsMultiplier(), 1e-9);
        assertEquals(3.0, with("raid.loot.rolls-multiplier", 100.0).lootRollsMultiplier(), 1e-9);
        assertEquals(
                1.0, with("raid.loot.rolls-multiplier", Double.NaN).lootRollsMultiplier(), 1e-9);
        assertEquals(
                1.0,
                with("raid.loot.rolls-multiplier", Double.POSITIVE_INFINITY).lootRollsMultiplier(),
                1e-9);
        assertEquals(
                1.0,
                with("raid.loot.rolls-multiplier", Double.NEGATIVE_INFINITY).lootRollsMultiplier(),
                1e-9);

        assertEquals(0, with("raid.mobs.max-per-floor", -5).maxMobsPerFloor());
        assertEquals(0, with("raid.mobs.max-per-floor", 0).maxMobsPerFloor());
        assertEquals(12, with("raid.mobs.max-per-floor", 12).maxMobsPerFloor());
        assertEquals(32, with("raid.mobs.max-per-floor", 32).maxMobsPerFloor());
        assertEquals(32, with("raid.mobs.max-per-floor", 99).maxMobsPerFloor());
    }
}
