package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class HuntVirtualHealthPoolTest {
    @Test
    void tracksHighMaxHealthAndSyncsVanillaHealthWithFloorOneWhileAlive() {
        HuntVirtualHealthPool pool = new HuntVirtualHealthPool(60_000.0d);
        assertEquals(60_000.0d, pool.maxHealth(), 1.0e-9d);
        assertEquals(60_000.0d, pool.currentHealth(), 1.0e-9d);
        assertEquals(1.0d, pool.ratio(), 1.0e-9d);
        assertFalse(pool.isDead());
        assertEquals(1024.0d, pool.syncedVanillaHealth(1024.0d), 1.0e-9d);

        // Ignore invalid damage
        assertEquals(0.0d, pool.applyDamage(0.0d), 1.0e-9d);
        assertEquals(0.0d, pool.applyDamage(-50.0d), 1.0e-9d);
        assertEquals(0.0d, pool.applyDamage(Double.NaN), 1.0e-9d);
        assertEquals(0.0d, pool.applyDamage(Double.POSITIVE_INFINITY), 1.0e-9d);

        // Halfway damage
        assertEquals(30_000.0d, pool.applyDamage(30_000.0d), 1.0e-9d);
        assertEquals(30_000.0d, pool.currentHealth(), 1.0e-9d);
        assertEquals(0.5d, pool.ratio(), 1.0e-9d);
        assertEquals(512.0d, pool.syncedVanillaHealth(1024.0d), 1.0e-9d);

        // Leave 1 virtual HP: synced vanilla health must stay >= 1.0 while alive
        assertEquals(29_999.0d, pool.applyDamage(29_999.0d), 1.0e-9d);
        assertEquals(1.0d, pool.currentHealth(), 1.0e-9d);
        assertFalse(pool.isDead());
        assertEquals(1.0d, pool.syncedVanillaHealth(1024.0d), 1.0e-9d);

        // Lethal overkill clamps to remaining HP and marks dead
        assertEquals(1.0d, pool.applyDamage(999.0d), 1.0e-9d);
        assertEquals(0.0d, pool.currentHealth(), 1.0e-9d);
        assertEquals(0.0d, pool.ratio(), 1.0e-9d);
        assertTrue(pool.isDead());
        assertEquals(0.0d, pool.syncedVanillaHealth(1024.0d), 1.0e-9d);

        // Further damage after death is ignored
        assertEquals(0.0d, pool.applyDamage(10.0d), 1.0e-9d);
    }

    @Test
    void rejectsNonPositiveOrNonFiniteMaxHealth() {
        assertThrows(IllegalArgumentException.class, () -> new HuntVirtualHealthPool(0.0d));
        assertThrows(IllegalArgumentException.class, () -> new HuntVirtualHealthPool(-100.0d));
        assertThrows(IllegalArgumentException.class, () -> new HuntVirtualHealthPool(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new HuntVirtualHealthPool(Double.POSITIVE_INFINITY));
    }

    @Test
    void concurrentDamageIsThreadSafe() throws Exception {
        HuntVirtualHealthPool pool = new HuntVirtualHealthPool(10_000.0d);
        int threads = 8;
        int hitsPerThread = 250;
        ExecutorService exec = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        for (int t = 0; t < threads; t++) {
            exec.submit(
                    () -> {
                        try {
                            start.await();
                            for (int i = 0; i < hitsPerThread; i++) {
                                pool.applyDamage(4.0d);
                            }
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        } finally {
                            done.countDown();
                        }
                    });
        }
        start.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        exec.shutdownNow();
        // 8 * 250 * 4 = 8,000 damage -> 2,000 remaining
        assertEquals(2_000.0d, pool.currentHealth(), 1.0e-9d);
        assertFalse(pool.isDead());
    }

    @Test
    void ashvaldKitRulesGuiAndMovesConformToB209Spec() {
        assertEquals(50_000.0d, HuntRules.MAX_BOSS_HEALTH, 1.0e-9d);
        assertArrayEquals(new int[] {20, 21, 22, 23, 24}, HuntGui.BOSS_SLOTS);

        HuntKitKind ash = HuntKitKind.ASHVALD;
        assertEquals("ashvald", ash.id());
        assertEquals("灰燼の覇王・アシュヴァルド", ash.displayName());
        assertEquals("", ash.modelId());
        assertEquals(2.0d, ash.bossScale(), 1.0e-9d);
        assertEquals(1.0d, ash.hpMultiplier(), 1.0e-9d);
        assertEquals(Material.NETHERITE_SWORD, ash.icon());
        assertEquals("2〜6人（ソロ可）", ash.recommendedPlayers());
        assertEquals("★★★★★ 絶望", ash.difficulty());
        assertEquals(TextColor.color(0xD9381E), ash.difficultyColor());
        assertEquals(0, ash.initialAdds(4));
        assertTrue(ash.hasDefeatClip());
        assertTrue(ash.usesCustomCompanionRenderer());
        assertTrue(ash.usesVirtualHealthPool());
        assertFalse(HuntService.shouldShowVanillaBossBar(ash));
        assertFalse(HuntService.shouldShowLegacyHuntHud(ash));
        assertTrue(HuntService.shouldShowLegacyHuntHud(null));
        for (HuntKitKind legacy :
                new HuntKitKind[] {
                    HuntKitKind.NIKILLUM,
                    HuntKitKind.CHOGATH,
                    HuntKitKind.IGNIS_REX,
                    HuntKitKind.GLACIES_MECH
                }) {
            assertFalse(legacy.usesCustomCompanionRenderer(), legacy.id());
            assertFalse(legacy.usesVirtualHealthPool(), legacy.id());
            assertTrue(HuntService.shouldShowVanillaBossBar(legacy), legacy.id());
            assertTrue(HuntService.shouldShowLegacyHuntHud(legacy), legacy.id());
        }

        assertEquals(ash, HuntKitKind.parse("ashvald").orElseThrow());
        assertEquals(ash, HuntKitKind.parse("ash").orElseThrow());
        assertEquals(ash, HuntKitKind.parse("アシュヴァルド").orElseThrow());
        assertEquals(ash, HuntKitKind.parse("灰燼").orElseThrow());

        YamlConfiguration cfg = new YamlConfiguration();
        assertEquals(10_000.0d, HuntRules.scaledBossHealth(cfg, 1, ash), 1.0e-9d);
        assertEquals(23_500.0d, HuntRules.scaledBossHealth(cfg, 4, ash), 1.0e-9d);
        cfg.set("hunt.ashvald-health", 15_000.0d);
        assertEquals(15_000.0d, HuntRules.scaledBossHealth(cfg, 1, ash), 1.0e-9d);
        assertEquals(35_250.0d, HuntRules.scaledBossHealth(cfg, 4, ash), 1.0e-9d);
        // Legacy bosses still read hunt.boss-health
        assertEquals(400.0d, HuntRules.scaledBossHealth(cfg, 1, HuntKitKind.NIKILLUM), 1.0e-9d);

        // Two-phase move gating
        assertEquals(1, HuntAshvaldMove.phaseForRatio(0.56d));
        assertEquals(2, HuntAshvaldMove.phaseForRatio(0.55d));
        assertEquals(2, HuntAshvaldMove.phaseForRatio(0.10d));
        assertEquals(6, HuntAshvaldMove.pooledCount(1));
        assertEquals(10, HuntAshvaldMove.pooledCount(2));
        assertFalse(HuntAshvaldMove.SKY_METEOR_SLAM.unlocked(1));
        assertFalse(HuntAshvaldMove.MOLTEN_JUDGMENT.unlocked(1));
        assertTrue(HuntAshvaldMove.SKY_METEOR_SLAM.unlocked(2));
        assertTrue(HuntAshvaldMove.MOLTEN_JUDGMENT.unlocked(2));
        // V3.41 new moves: vertical cleave & stomp thrust from phase 1,
        // inferno whirlwind & cross rend are phase-2 only.
        assertTrue(HuntAshvaldMove.ASH_VERTICAL_CLEAVE.unlocked(1));
        assertTrue(HuntAshvaldMove.ASH_VERTICAL_CLEAVE.unlocked(2));
        assertTrue(HuntAshvaldMove.STOMP_THRUST.unlocked(1));
        assertTrue(HuntAshvaldMove.STOMP_THRUST.unlocked(2));
        assertFalse(HuntAshvaldMove.INFERNO_WHIRLWIND.unlocked(1));
        assertFalse(HuntAshvaldMove.CROSS_REND.unlocked(1));
        assertTrue(HuntAshvaldMove.INFERNO_WHIRLWIND.unlocked(2));
        assertTrue(HuntAshvaldMove.CROSS_REND.unlocked(2));

        Random rng = new Random(209L);
        for (int i = 0; i < 40; i++) {
            assertTrue(HuntAshvaldMove.pick(1, rng).unlocked(1));
            assertTrue(HuntAshvaldMove.pick(2, rng).unlocked(2));
        }

        // P2-2: Molten Judgment stagger window strictly follows delayed fissure eruption (tick 76)
        assertTrue(HuntBossKit.MOLTEN_JUDGMENT_STAGGER_TICK > HuntBossKit.MOLTEN_JUDGMENT_FISSURE_ERUPT_TICK);
        assertTrue(HuntAshvaldMove.MOLTEN_JUDGMENT.clipTicks() >= HuntBossKit.MOLTEN_JUDGMENT_STAGGER_TICK + 18L);
    }

    @Test
    void legacyHuntHudIsSuppressedOnlyForAshvald() {
        assertFalse(HuntService.shouldShowLegacyHuntHud(HuntKitKind.ASHVALD));
        assertTrue(HuntService.shouldShowLegacyHuntHud(HuntKitKind.NIKILLUM));
        assertTrue(HuntService.shouldShowLegacyHuntHud(HuntKitKind.CHOGATH));
        assertTrue(HuntService.shouldShowLegacyHuntHud(HuntKitKind.IGNIS_REX));
        assertTrue(HuntService.shouldShowLegacyHuntHud(HuntKitKind.GLACIES_MECH));
        assertTrue(HuntService.shouldShowLegacyHuntHud(null));
        for (HuntKitKind kind : HuntKitKind.values()) {
            assertEquals(
                    kind != HuntKitKind.ASHVALD,
                    HuntService.shouldShowLegacyHuntHud(kind),
                    kind.id());
        }
    }

    @Test
    void huntBossKitRoutesAllLegacyFlashAndWarnNearThroughAshvaldGuard() throws Exception {
        Path kitSource = Path.of("src/main/java/dev/fugu/rpg/hunt/HuntBossKit.java");
        assertTrue(Files.exists(kitSource), "Expected HuntBossKit.java at " + kitSource.toAbsolutePath());
        String src = Files.readString(kitSource);
        int directFlashCount = src.split("HuntHud\\.flash\\(", -1).length - 1;
        assertEquals(
                1,
                directFlashCount,
                "All HuntHud.flash(...) calls in HuntBossKit must go through flashLegacyHud");
        assertTrue(
                src.contains("private void flashLegacyHud(Player p, String text)"),
                "flashLegacyHud helper must exist");
        assertTrue(
                src.contains(
                        "private void warnNear(LivingEntity boss, String title, String sub) {\n"
                                + "        if (!HuntService.shouldShowLegacyHuntHud(kind)) {\n"
                                + "            return;\n"
                                + "        }")
                        || src.contains(
                                "private void warnNear(LivingEntity boss, String title, String sub) {\r\n"
                                        + "        if (!HuntService.shouldShowLegacyHuntHud(kind)) {\r\n"
                                        + "            return;\r\n"
                                        + "        }"),
                "warnNear must suppress vanilla title when legacy HUD is disabled");
    }

    @Test
    void virtualNoDamageTicksEnforceFullTenTickInvulnerabilityWindow() {
        int maxTicks = 20;
        int assigned = HuntListener.nextVirtualNoDamageTicks(maxTicks);
        assertEquals(20, assigned);
        for (int ticks = assigned; ticks >= 11; ticks--) {
            assertTrue(
                    HuntListener.isInVirtualNoDamageWindow(ticks, maxTicks),
                    "Expected invulnerable at noDamageTicks=" + ticks);
        }
        for (int ticks = 10; ticks >= 0; ticks--) {
            assertFalse(
                    HuntListener.isInVirtualNoDamageWindow(ticks, maxTicks),
                    "Expected vulnerable at noDamageTicks=" + ticks);
        }
    }
}
