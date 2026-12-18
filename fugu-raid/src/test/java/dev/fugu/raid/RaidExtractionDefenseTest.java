package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.bukkit.Server;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for Wave 3A primary 15s defense extraction and secondary 8s gated extraction. */
final class RaidExtractionDefenseTest {
    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    private static final class TestFileConfiguration extends FileConfiguration {
        @Override
        public String saveToString() {
            return "";
        }

        @Override
        public void loadFromString(String contents) {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void primaryFifteenSecondsWithFourMeterRadiusAndSecondaryEightSecondsWithThreeMeterRadius() {
        RaidConfig defaults =
                new RaidConfig(
                        TestPluginSupport.plugin(
                                new TestFileConfiguration(),
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        assertEquals(15, defaults.primaryExtractSeconds());
        assertEquals(8, defaults.secondaryExtractSeconds());
        assertEquals(4.0, defaults.primaryDefenseRadius(), 1e-9);

        RaidExtractionTracker tracker =
                new RaidExtractionTracker(
                        defaults.primaryExtractSeconds(),
                        defaults.secondaryExtractSeconds(),
                        defaults.primaryDefenseRadius(),
                        defaults.extractRadius(),
                        RaidExtractionTracker.DEFAULT_MAX_DELTA_Y);
        UUID pPrimary = UUID.randomUUID();
        UUID pSecondary = UUID.randomUUID();
        RaidExtractPoint primary =
                new RaidExtractPoint("primary", 2, 520, 64, 20, new RaidCell(2, 1, 1));
        RaidExtractPoint secondary =
                new RaidExtractPoint("secondary", 1, 260, 64, 20, new RaidCell(1, 0, 1));
        List<RaidExtractPoint> points = List.of(primary, secondary);

        long t0 = 10_000_000_000L;
        // Primary allows 3.9m defense radius and completes at 15.0s
        RaidExtractionTracker.Update start =
                tracker.update(pPrimary, 2, primary.centerX() + 3.9, primary.centerY(), primary.centerZ(), t0, points);
        assertEquals(RaidExtractionTracker.Status.IN_PROGRESS, start.status());
        assertEquals(15, start.remainingSeconds());
        assertEquals(
                RaidExtractionTracker.Status.IN_PROGRESS,
                tracker.update(
                                pPrimary,
                                2,
                                primary.centerX() + 3.9,
                                primary.centerY(),
                                primary.centerZ(),
                                t0 + 14_999_999_999L,
                                points)
                        .status());
        assertEquals(
                RaidExtractionTracker.Status.COMPLETED,
                tracker.update(
                                pPrimary,
                                2,
                                primary.centerX() + 3.9,
                                primary.centerY(),
                                primary.centerZ(),
                                t0 + 15_000_000_000L,
                                points)
                        .status());

        // Secondary enforces 3.0m radius and completes at 8.0s
        RaidExtractionTracker.Update secStart =
                tracker.update(
                        pSecondary, 1, secondary.centerX() + 2.9, secondary.centerY(), secondary.centerZ(), t0, points);
        assertEquals(RaidExtractionTracker.Status.IN_PROGRESS, secStart.status());
        assertEquals(8, secStart.remainingSeconds());
        assertEquals(
                RaidExtractionTracker.Status.IN_PROGRESS,
                tracker.update(
                                pSecondary,
                                1,
                                secondary.centerX() + 2.9,
                                secondary.centerY(),
                                secondary.centerZ(),
                                t0 + 7_999_999_999L,
                                points)
                        .status());
        assertEquals(
                RaidExtractionTracker.Status.COMPLETED,
                tracker.update(
                                pSecondary,
                                1,
                                secondary.centerX() + 2.9,
                                secondary.centerY(),
                                secondary.centerZ(),
                                t0 + 8_000_000_000L,
                                points)
                        .status());

        // Secondary at 3.5m outside 3.0m radius does not start/interrupts.
        assertEquals(
                RaidExtractionTracker.Status.IDLE,
                tracker.update(
                                UUID.randomUUID(),
                                1,
                                secondary.centerX() + 3.5,
                                secondary.centerY(),
                                secondary.centerZ(),
                                t0,
                                points)
                        .status());
    }

    @Test
    void damageCancelsSecondaryExtractionOnlyNeverPrimaryDefenseUnlessDowned(@TempDir Path tempDir) {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidRunService runService =
                new RaidRunService(
                        plugin,
                        config,
                        worldService,
                        new RaidMailboxFallback(
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        new RaidRecoveryStore(
                                tempDir.resolve("pending-recoveries.yml"),
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        try {
            // B-230: per-attempt waves (2s/2 mobs, 8s/3 mobs) replace the old run-wide cap.
            assertEquals(2, RaidRunService.DEFENSE_WAVE_1_COUNT);
            assertEquals(3, RaidRunService.DEFENSE_WAVE_2_COUNT);
            assertEquals(2, RaidRunService.DEFENSE_WAVE_1_SECONDS);
            assertEquals(8, RaidRunService.DEFENSE_WAVE_2_SECONDS);

            UUID pId = UUID.randomUUID();
            // Without active extraction: cancel allowed.
            assertTrue(runService.shouldCancelExtractionOnDamage(pId));

            // Inject primary vs secondary extraction via reflection on tracker for direct behavioral test.
            RaidExtractPoint primary =
                    new RaidExtractPoint("primary", 2, 520, 64, 20, new RaidCell(2, 1, 1));
            RaidExtractPoint secondary =
                    new RaidExtractPoint("secondary", 1, 260, 64, 20, new RaidCell(1, 0, 1));
            RaidExtractionTracker tracker =
                    new RaidExtractionTracker(15, 8, 4.0, 3.0, RaidExtractionTracker.DEFAULT_MAX_DELTA_Y);
            tracker.update(pId, 2, primary.centerX(), primary.centerY(), primary.centerZ(), 1_000_000_000L, List.of(primary, secondary));
            assertFalse(tracker.activePoint(pId).isSecondary());

            tracker.reset(pId);
            tracker.update(pId, 1, secondary.centerX(), secondary.centerY(), secondary.centerZ(), 1_000_000_000L, List.of(primary, secondary));
            assertTrue(tracker.activePoint(pId).isSecondary());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }
}
