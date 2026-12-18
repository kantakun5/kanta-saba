package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Blaze;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.PiglinBrute;
import org.bukkit.entity.Player;
import org.bukkit.entity.Stray;
import org.bukkit.entity.WitherSkeleton;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.bukkit.util.Vector;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Comprehensive JUnit 5 tests for B-197 Lane 3: tier-scaled telegraph windup math, {@link
 * RaidGroundAoE} BlockDisplay rendering &amp; dodge containment, {@link RaidBossFx} transient 3D
 * VFX props &amp; eye-height visibility safety, all 4 raid bosses' delayed dodgeable skills, and
 * orphan cleanup.
 */
final class RaidB197TelegraphAndVfxTest {
    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    @AfterEach
    void cleanupStaticRegistries() {
        RaidGroundAoE.clearAll();
        RaidBossFx.clearAll();
    }

    // ------------------------------------------------------------------ 1. Tier Windup & Config

    @Test
    void tierScaledWindupDefaultsFrenzyFloorAndConfigClamping() throws Exception {
        YamlConfiguration empty = new YamlConfiguration();
        JavaPlugin plugin =
                TestPluginSupport.plugin(empty, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig cfg = new RaidConfig(plugin);

        // Default Tier 1..4 windups (standard + T4 fast)
        assertEquals(30, RaidBossTelegraphMath.resolveWindupTicks(cfg, RaidTier.TIER_1, false, false));
        assertEquals(26, RaidBossTelegraphMath.resolveWindupTicks(cfg, RaidTier.TIER_2, false, false));
        assertEquals(22, RaidBossTelegraphMath.resolveWindupTicks(cfg, RaidTier.TIER_3, false, false));
        assertEquals(20, RaidBossTelegraphMath.resolveWindupTicks(cfg, RaidTier.TIER_4, false, false));
        assertEquals(16, RaidBossTelegraphMath.resolveWindupTicks(cfg, RaidTier.TIER_4, true, false));

        // FRENZY mutator: round(base * 0.9), clamped >= 14
        assertEquals(27, RaidBossTelegraphMath.resolveWindupTicks(cfg, RaidTier.TIER_1, false, true));
        assertEquals(23, RaidBossTelegraphMath.resolveWindupTicks(cfg, RaidTier.TIER_2, false, true));
        assertEquals(20, RaidBossTelegraphMath.resolveWindupTicks(cfg, RaidTier.TIER_3, false, true));
        assertEquals(18, RaidBossTelegraphMath.resolveWindupTicks(cfg, RaidTier.TIER_4, false, true));
        assertEquals(14, RaidBossTelegraphMath.resolveWindupTicks(cfg, RaidTier.TIER_4, true, true));
        assertEquals(
                14,
                RaidBossTelegraphMath.resolveWindupTicks(
                        cfg, RaidTier.TIER_4, true, List.of(RaidMutator.FRENZY, RaidMutator.BLOOD_MOON)));

        // Config [10, 60] clamping and FRENZY >= 14 floor on low config values
        YamlConfiguration custom = new YamlConfiguration();
        custom.set("boss.telegraph.tier1-ticks", 99);
        custom.set("boss.telegraph.tier2-ticks", 5);
        custom.set("boss.telegraph.tier3-ticks", 18);
        custom.set("boss.telegraph.tier4-ticks", 12);
        custom.set("boss.telegraph.tier4-fast-ticks", -4);
        RaidConfig customCfg =
                new RaidConfig(
                        TestPluginSupport.plugin(
                                custom, RaidLootTagVanillaTest.PaperRuntime.silentLogger()));

        assertEquals(60, customCfg.bossTelegraphTier1Ticks(), "clamped to upper bound 60");
        assertEquals(10, customCfg.bossTelegraphTier2Ticks(), "clamped to lower bound 10");
        assertEquals(18, customCfg.bossTelegraphTier3Ticks());
        assertEquals(12, customCfg.bossTelegraphTier4Ticks());
        assertEquals(10, customCfg.bossTelegraphTier4FastTicks(), "negative clamped to 10");

        assertEquals(54, RaidBossTelegraphMath.resolveWindupTicks(customCfg, RaidTier.TIER_1, false, true));
        assertEquals(14, RaidBossTelegraphMath.resolveWindupTicks(customCfg, RaidTier.TIER_2, false, true));
        assertEquals(14, RaidBossTelegraphMath.resolveWindupTicks(customCfg, RaidTier.TIER_4, false, true));
        assertEquals(14, RaidBossTelegraphMath.resolveWindupTicks(customCfg, RaidTier.TIER_4, true, true));

        // Bundled config.yml exposes boss.telegraph defaults cleanly
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("config.yml")) {
            assertNotNull(in, "config.yml resource must be present");
            YamlConfiguration bundled =
                    YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            assertEquals(30, bundled.getInt("boss.telegraph.tier1-ticks"));
            assertEquals(26, bundled.getInt("boss.telegraph.tier2-ticks"));
            assertEquals(22, bundled.getInt("boss.telegraph.tier3-ticks"));
            assertEquals(20, bundled.getInt("boss.telegraph.tier4-ticks"));
            assertEquals(16, bundled.getInt("boss.telegraph.tier4-fast-ticks"));
        }
    }

    // ------------------------------------------------------------------ 2. Transformation Math

    @Test
    void centeredSlabAndAnchoredLineTransformsMatchMinecraftMatrixOrder() {
        float[] yawAnglesDeg = {0f, 22.5f, 45f, 90f, 135f, 180f, 217f, 270f, -60f};
        float sx = 3.8f;
        float sy = 0.018f;
        float sz = 1.25f;

        for (float deg : yawAnglesDeg) {
            float yawRad = (float) Math.toRadians(deg);
            Transformation tx = RaidGroundAoE.centeredSlabTransform(sx, sy, sz, yawRad);

            // Under Minecraft T * L * S * R, bottom center (0.5, 0, 0.5) must map to (0, 0, 0).
            Vector3f centerWorld = applyMinecraftTransform(tx, new Vector3f(0.5f, 0f, 0.5f));
            assertEquals(0f, centerWorld.x, 1e-5f, "center.x at yaw=" + deg);
            assertEquals(0f, centerWorld.y, 1e-5f, "center.y at yaw=" + deg);
            assertEquals(0f, centerWorld.z, 1e-5f, "center.z at yaw=" + deg);

            // Average of all four bottom corners must also equal (0, 0, 0).
            Vector3f c00 = applyMinecraftTransform(tx, new Vector3f(0f, 0f, 0f));
            Vector3f c10 = applyMinecraftTransform(tx, new Vector3f(1f, 0f, 0f));
            Vector3f c01 = applyMinecraftTransform(tx, new Vector3f(0f, 0f, 1f));
            Vector3f c11 = applyMinecraftTransform(tx, new Vector3f(1f, 0f, 1f));
            assertEquals(0f, (c00.x + c10.x + c01.x + c11.x) * 0.25f, 1e-5f);
            assertEquals(0f, (c00.z + c10.z + c01.z + c11.z) * 0.25f, 1e-5f);

            // Top center (0.5, 1, 0.5) must sit directly at (0, sy, 0).
            Vector3f topCenter = applyMinecraftTransform(tx, new Vector3f(0.5f, 1f, 0.5f));
            assertEquals(0f, topCenter.x, 1e-5f);
            assertEquals(sy, topCenter.y, 1e-5f);
            assertEquals(0f, topCenter.z, 1e-5f);

            // Anchored corridor charge: start center (0.5, 0, 0) -> (0,0,0), tip (0.5, 0, 1) -> forward.
            Transformation lineTx = RaidGroundAoE.anchoredLineChargeTransform(sx, sy, sz, yawRad);
            Vector3f startPt = applyMinecraftTransform(lineTx, new Vector3f(0.5f, 0f, 0f));
            Vector3f tipPt = applyMinecraftTransform(lineTx, new Vector3f(0.5f, 0f, 1f));
            assertEquals(0f, startPt.x, 1e-5f);
            assertEquals(0f, startPt.z, 1e-5f);
            assertEquals((float) Math.sin(yawRad) * sz, tipPt.x, 1e-5f);
            assertEquals((float) Math.cos(yawRad) * sz, tipPt.z, 1e-5f);
        }
    }

    private static Vector3f applyMinecraftTransform(Transformation tx, Vector3f local) {
        Vector3f v = new Vector3f(local);
        tx.getRightRotation().transform(v);
        v.mul(tx.getScale());
        tx.getLeftRotation().transform(v);
        v.add(tx.getTranslation());
        return v;
    }

    // ------------------------------------------------------------------ 3. RaidGroundAoE Behavior

    @Test
    void groundAoEEnforcesBudgetPdcTagsInterpolationDodgeContainmentAndHeadlessSafety() {
        try (RichHarness h = new RichHarness()) {
            Location center = new Location(h.world, 100.0, 64.0, 100.0);
            RaidGroundAoE.Handle circle = RaidGroundAoE.spawnCircle(h.world, "run-A", center, 7.5);

            assertEquals(RaidGroundAoE.Shape.CIRCLE, circle.shape());
            assertTrue(circle.displayCount() > 0, "circle must spawn BlockDisplay layers");
            assertTrue(
                    circle.displayCount() <= RaidGroundAoE.MAX_DISPLAYS_PER_AOE,
                    "display count must stay within <= 64 budget cap");
            assertEquals(circle.displayCount(), h.displays.size());

            for (MockDisplayState d : h.displays) {
                assertFalse(d.persistent, "telegraph BlockDisplay must be non-persistent");
                assertEquals(0f, d.shadowRadius, 1e-6f);
                assertEquals(1.5f, d.viewRange, 1e-6f);
                assertNotNull(d.brightness);
                assertEquals(15, d.brightness.getBlockLight());
                assertEquals(15, d.brightness.getSkyLight());
                assertTrue(RaidGroundAoE.isTelegraphDisplay(d.entity));
                assertEquals("run-A", RaidGroundAoE.telegraphRunId(d.entity));
            }

            // Update progress -> charge fill displays receive interpolation delay=0, duration=2
            circle.updateProgress(0.5);
            assertEquals(0.5, circle.lastProgress(), 1e-6);
            long interpolated =
                    h.displays.stream()
                            .filter(d -> d.interpDelay == 0 && d.interpDuration == 2)
                            .count();
            assertTrue(interpolated >= 8, "inner charge strips must use 2-tick interpolation");

            // Circle dodge containment
            assertTrue(circle.contains(new Location(h.world, 100.0, 64.0, 100.0)));
            assertTrue(circle.contains(new Location(h.world, 107.4, 65.0, 100.0)));
            assertFalse(circle.contains(new Location(h.world, 107.6, 64.0, 100.0)));
            assertFalse(circle.contains(new Location(h.world, 100.0, 72.0, 100.0)), "far Y excluded");

            // LINE_AND_CIRCLE geometry & budget
            Location origin = new Location(h.world, 100.0, 64.0, 100.0);
            Location dest = new Location(h.world, 110.0, 64.0, 100.0);
            RaidGroundAoE.Handle lineCircle =
                    RaidGroundAoE.spawnLineAndCircle(h.world, "run-B", origin, dest, 1.8, 3.5);
            assertEquals(RaidGroundAoE.Shape.LINE_AND_CIRCLE, lineCircle.shape());
            assertTrue(lineCircle.displayCount() > 0);
            assertTrue(lineCircle.displayCount() <= RaidGroundAoE.MAX_DISPLAYS_PER_AOE);
            lineCircle.updateProgress(0.75);

            assertTrue(lineCircle.contains(new Location(h.world, 105.0, 64.0, 101.7)), "inside corridor");
            assertFalse(lineCircle.contains(new Location(h.world, 105.0, 64.0, 102.0)), "outside corridor");
            assertTrue(lineCircle.contains(new Location(h.world, 113.4, 64.0, 100.0)), "inside impact circle");
            assertFalse(lineCircle.contains(new Location(h.world, 113.6, 64.0, 100.0)), "outside impact circle");
            assertFalse(lineCircle.contains(new Location(h.world, 98.5, 64.0, 100.0)), "behind origin");

            // Per-run clearRun only clears target run
            int clearedA = RaidGroundAoE.clearRun("run-A");
            assertEquals(circle.displayCount(), clearedA);
            assertTrue(circle.isCleared());
            assertFalse(lineCircle.isCleared());
            assertEquals(1, RaidGroundAoE.activeHandleCount());

            RaidGroundAoE.clearAll();
            assertEquals(0, RaidGroundAoE.activeHandleCount());
            assertEquals(0, RaidGroundAoE.activeDisplayCount());
        }

        // Headless/null-spawn & throwing World safety
        World nullSpawnWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) -> "spawn".equals(m.getName()) ? null : null);
        World throwingWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) -> {
                            if ("spawn".equals(m.getName())) {
                                throw new IllegalStateException("headless world");
                            }
                            return null;
                        });
        assertDoesNotThrow(
                () -> {
                    RaidGroundAoE.Handle h1 =
                            RaidGroundAoE.spawnCircle(
                                    nullSpawnWorld, "r-null", new Location(nullSpawnWorld, 0, 64, 0), 5.0);
                    assertEquals(0, h1.displayCount());
                    h1.updateProgress(0.5);
                    h1.clear();

                    RaidGroundAoE.Handle h2 =
                            RaidGroundAoE.spawnLineAndCircle(
                                    throwingWorld,
                                    "r-throw",
                                    new Location(throwingWorld, 0, 64, 0),
                                    new Location(throwingWorld, 6, 64, 0),
                                    1.8,
                                    3.0);
                    assertEquals(0, h2.displayCount());
                    h2.updateProgress(1.0);
                    h2.clear();
                });
    }

    // ------------------------------------------------------------------ 4. All 4 Bosses Telegraph + Dodge + VFX

    @Test
    void allFourBossesDeliverTierScaledDodgeableHeavyTelegraphsAndEyeSafeVfx() {
        try (RichHarness h = new RichHarness()) {
            RaidBossSpawn sp = h.plan.bossSpawn();
            Location center = new Location(h.world, sp.centerX(), sp.centerY(), sp.centerZ());
            long t0 = System.nanoTime() + 200_000_000_000L;

            // ---------- Tier 1: Iron Warden (30t windup, r=7.5) ----------
            MockPlayer stayIn = new MockPlayer(h.world, center.clone().add(3.0, 0.0, 0.0));
            MockPlayer dodger = new MockPlayer(h.world, center.clone().add(3.0, 0.0, 0.0));
            h.players.add(stayIn.player);
            h.players.add(dodger.player);

            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-b197-t1", RaidTier.TIER_1, 2));
            MockBossState warden = h.bosses.get(0);
            h.service.tickBossStep(warden.entity, t0);

            assertTrue(h.service.hasActiveTelegraph());
            assertEquals(30, h.service.activeTelegraph().windupTicks);
            assertEquals(RaidBossArchetype.CLIP_SLAM, h.service.activeTelegraph().clip);
            assertEquals(0, stayIn.damageHits.get(), "no damage during windup");
            assertEquals(0, dodger.damageHits.get(), "no damage during windup");
            assertTrue(RaidGroundAoE.activeDisplayCount() > 0);

            // Mid-windup (15t): dodger walks inside arena corner outside r=7.5 (hypot(6,6)=8.49)
            dodger.location = center.clone().add(6.0, 0.0, 6.0);
            assertTrue(h.service.isInsideArena(dodger.location));
            h.service.tickBossStep(warden.entity, t0 + RaidBossTelegraphMath.ticksToNanos(15));
            assertTrue(h.service.hasActiveTelegraph(), "still winding up at 15/30t");
            assertEquals(0, stayIn.damageHits.get());

            // Impact at 30t: only stayIn hit, dodger cleanly dodged, AoE cleared, VFX fissure props spawned
            h.service.tickBossStep(warden.entity, t0 + RaidBossTelegraphMath.ticksToNanos(30));
            assertFalse(h.service.hasActiveTelegraph());
            assertEquals(0, RaidGroundAoE.activeDisplayCount(), "AoE must clear on impact");
            assertEquals(1, stayIn.damageHits.get(), "player inside red circle must be hit");
            assertEquals(0, dodger.damageHits.get(), "player who left red circle must cleanly dodge");
            assertTrue(RaidBossFx.activePropCount() > 0, "warden fissure BlockDisplay props must spawn");

            // ---------- Tier 2: Arch Lich (26t windup, r=8.5) ----------
            h.resetForNextBoss();
            stayIn = new MockPlayer(h.world, center.clone().add(4.0, 0.0, 0.0));
            dodger = new MockPlayer(h.world, center.clone().add(4.0, 0.0, 0.0));
            h.players.add(stayIn.player);
            h.players.add(dodger.player);

            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-b197-t2", RaidTier.TIER_2, 1));
            MockBossState lich = h.bosses.get(0);
            h.service.tickBossStep(lich.entity, t0);
            assertTrue(h.service.hasActiveTelegraph());
            assertEquals(26, h.service.activeTelegraph().windupTicks);
            assertEquals(RaidBossArchetype.CLIP_CAST, h.service.activeTelegraph().clip);

            dodger.location = center.clone().add(6.5, 0.0, 6.5);
            assertTrue(h.service.isInsideArena(dodger.location));
            h.service.tickBossStep(lich.entity, t0 + RaidBossTelegraphMath.ticksToNanos(26));
            assertFalse(h.service.hasActiveTelegraph());
            assertEquals(1, stayIn.damageHits.get());
            assertEquals(0, dodger.damageHits.get());
            assertTrue(RaidBossFx.activePropCount() > 0, "lich curse column props must spawn");

            // ---------- Tier 3: Forge Titan (22t windup, CLIP_SLAM r=6.5 & CLIP_OVERHEAT r=8.5) ----------
            h.resetForNextBoss();
            stayIn = new MockPlayer(h.world, center.clone().add(2.5, 0.0, 0.0));
            dodger = new MockPlayer(h.world, center.clone().add(2.5, 0.0, 0.0));
            h.players.add(stayIn.player);
            h.players.add(dodger.player);

            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-b197-t3", RaidTier.TIER_3, 1));
            MockBossState titan = h.bosses.get(0);
            // Phase 1 active Molten Hammer Slam (CLIP_SLAM)
            h.service.tickBossStep(titan.entity, t0);
            assertTrue(h.service.hasActiveTelegraph());
            assertEquals(22, h.service.activeTelegraph().windupTicks);
            assertEquals(RaidBossArchetype.CLIP_SLAM, h.service.activeTelegraph().clip);
            assertEquals(RaidBossService.TITAN_SLAM_RADIUS, h.service.activeTelegraph().aoe.radius(), 1e-6);
            assertTrue(h.bridge.clips.contains(RaidBossArchetype.CLIP_SLAM));

            dodger.location = center.clone().add(-6.0, 0.0, 0.0);
            assertTrue(h.service.isInsideArena(dodger.location));
            h.service.tickBossStep(titan.entity, t0 + RaidBossTelegraphMath.ticksToNanos(22));
            assertFalse(h.service.hasActiveTelegraph());
            assertEquals(1, stayIn.damageHits.get(), "Molten Hammer Slam hits inside r=6.5");
            assertEquals(0, dodger.damageHits.get(), "Molten Hammer Slam cleanly dodged outside");

            // Phase 2 transition -> periodic Overheat Burst (CLIP_OVERHEAT, r=8.5, 22t)
            titan.health = h.service.activeBossPhysicalMaxHp() * 0.45;
            long tPhase2 = t0 + 5_000_000_000L;
            h.service.tickBossStep(titan.entity, tPhase2);
            assertEquals(2, h.service.bossPhase());

            stayIn.damageHits.set(0);
            dodger.location = center.clone().add(3.0, 0.0, 0.0);
            long tOverheat = tPhase2 + 11_000_000_000L;
            h.service.tickBossStep(titan.entity, tOverheat);
            assertTrue(h.service.hasActiveTelegraph());
            assertEquals(22, h.service.activeTelegraph().windupTicks);
            assertEquals(RaidBossArchetype.CLIP_OVERHEAT, h.service.activeTelegraph().clip);
            assertEquals(RaidBossService.TITAN_OVERHEAT_RADIUS, h.service.activeTelegraph().aoe.radius(), 1e-6);

            dodger.location = center.clone().add(6.5, 0.0, 6.5);
            assertTrue(h.service.isInsideArena(dodger.location));
            h.service.tickBossStep(titan.entity, tOverheat + RaidBossTelegraphMath.ticksToNanos(22));
            assertFalse(h.service.hasActiveTelegraph());
            assertEquals(1, stayIn.damageHits.get(), "Overheat Burst hits inside r=8.5");
            assertEquals(0, dodger.damageHits.get(), "Overheat Burst cleanly dodged outside");

            // ---------- Tier 4: Void Sovereign (16t blink_slash LINE_AND_CIRCLE, 20t void_pull CIRCLE) ----------
            h.resetForNextBoss();
            stayIn = new MockPlayer(h.world, center.clone().add(5.0, 0.0, 0.0));
            dodger = new MockPlayer(h.world, center.clone().add(5.0, 0.0, 0.0));
            h.players.add(stayIn.player);
            h.players.add(dodger.player);

            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-b197-t4", RaidTier.TIER_4, 1));
            MockBossState voidBoss = h.bosses.get(0);
            int teleportsBefore = voidBoss.teleportCount;
            h.service.tickBossStep(voidBoss.entity, t0);
            assertTrue(h.service.hasActiveTelegraph());
            assertEquals(16, h.service.activeTelegraph().windupTicks);
            assertEquals(RaidBossArchetype.CLIP_BLINK_SLASH, h.service.activeTelegraph().clip);
            assertEquals(RaidGroundAoE.Shape.LINE_AND_CIRCLE, h.service.activeTelegraph().aoe.shape());
            assertEquals(teleportsBefore, voidBoss.teleportCount, "must NOT blink before impact");

            // Dodger sidesteps out of corridor & impact circle
            dodger.location = center.clone().add(2.0, 0.0, 8.0);
            h.service.tickBossStep(voidBoss.entity, t0 + RaidBossTelegraphMath.ticksToNanos(16));
            assertFalse(h.service.hasActiveTelegraph());
            assertEquals(teleportsBefore + 1, voidBoss.teleportCount, "must blink at 16t impact");
            assertEquals(1, stayIn.damageHits.get(), "blink_slash hits player in red zone");
            assertEquals(0, dodger.damageHits.get(), "blink_slash cleanly dodged outside red zone");

            // Void Pull (20t windup, r=10.5) while blink is on 7s cooldown
            stayIn.damageHits.set(0);
            dodger.location = voidBoss.location.clone().add(4.0, 0.0, 0.0);
            long tPull = t0 + 4_000_000_000L;
            h.service.tickBossStep(voidBoss.entity, tPull);
            assertTrue(h.service.hasActiveTelegraph());
            assertEquals(20, h.service.activeTelegraph().windupTicks);
            assertEquals(RaidBossArchetype.CLIP_VOID_PULL, h.service.activeTelegraph().clip);
            assertEquals(RaidGroundAoE.Shape.CIRCLE, h.service.activeTelegraph().aoe.shape());
            assertEquals(RaidBossService.VOID_PULL_RADIUS, h.service.activeTelegraph().aoe.radius(), 1e-6);

            dodger.location = center.clone().add(-8.0, 0.0, -8.0);
            assertTrue(h.service.isInsideArena(dodger.location));
            h.service.tickBossStep(voidBoss.entity, tPull + RaidBossTelegraphMath.ticksToNanos(20));
            assertFalse(h.service.hasActiveTelegraph());
            assertEquals(1, stayIn.damageHits.get(), "void_pull hits inside r=10.5");
            assertEquals(0, dodger.damageHits.get(), "void_pull cleanly dodged outside r=10.5");

            // FRENZY mutator tightens T4 windups to 14t (fast) and 18t (standard)
            h.service.setRunMutators(true, false, false);
            assertEquals(14, h.service.resolveWindupTicks(true));
            assertEquals(18, h.service.resolveWindupTicks(false));

            // Camera visibility rule: NO particle spawned in player eye-height band [y+1.3, y+1.9]
            assertFalse(h.particleYOffsets.isEmpty(), "VFX must emit sculpted particles");
            for (double dy : h.particleYOffsets) {
                assertFalse(
                        dy >= 1.3 && dy <= 1.9,
                        "VFX particle violated eye-height visibility rule at y+" + dy);
            }
        }
    }

    // ------------------------------------------------------------------ 4b. B-230 Boss Skill Fixes

    @Test
    void titanOverheatGrantsOnlyAfterImpactAndPhase2MultiplierAppliesOnceToSkillDamage() {
        try (RichHarness h = new RichHarness()) {
            RaidBossSpawn sp = h.plan.bossSpawn();
            Location center = new Location(h.world, sp.centerX(), sp.centerY(), sp.centerZ());
            MockPlayer stayIn = new MockPlayer(h.world, center.clone().add(2.5, 0.0, 0.0));
            h.players.add(stayIn.player);
            long t0 = System.nanoTime() + 200_000_000_000L;
            double baseAtk = RaidDifficultyMath.bossAttackDamage(RaidTier.TIER_3, 1);

            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-b230-titan", RaidTier.TIER_3, 1));
            MockBossState titan = h.bosses.get(0);

            // Phase 1 slam: no phase multiplier.
            h.service.tickBossStep(titan.entity, t0);
            assertTrue(h.service.hasActiveTelegraph());
            h.service.tickBossStep(titan.entity, t0 + RaidBossTelegraphMath.ticksToNanos(22));
            assertEquals(1, stayIn.damageHits.get());
            assertEquals(Math.max(6.0, baseAtk * 0.85), stayIn.lastDamageAmount, 1e-6, "phase 1 slam uses base attack");

            // Phase 2 transition (instant overheat window from the transition itself).
            titan.health = h.service.activeBossPhysicalMaxHp() * 0.45;
            long tPhase2 = t0 + 5_000_000_000L;
            h.service.tickBossStep(titan.entity, tPhase2);
            assertEquals(2, h.service.bossPhase());
            assertEquals(1.40, h.service.currentDamageMultiplier(tPhase2 + 1_000_000_000L), 1e-9);

            // Overheat Burst cast after cooldown: NO overheat during the windup.
            stayIn.damageHits.set(0);
            long tBurst = tPhase2 + 11_000_000_000L;
            h.service.tickBossStep(titan.entity, tBurst);
            assertTrue(h.service.hasActiveTelegraph());
            assertEquals(RaidBossArchetype.CLIP_OVERHEAT, h.service.activeTelegraph().clip);
            assertEquals(1.0, h.service.currentDamageMultiplier(tBurst + 500_000_000L), 1e-9, "no overheat during windup");
            assertEquals(
                    1.0,
                    h.service.currentDamageMultiplier(tBurst + RaidBossTelegraphMath.ticksToNanos(21)),
                    1e-9,
                    "no overheat before impact");

            // Impact: damage carries the Phase 2 x1.15 exactly once; overheat starts now.
            long tImpact = tBurst + RaidBossTelegraphMath.ticksToNanos(22);
            h.service.tickBossStep(titan.entity, tImpact);
            assertFalse(h.service.hasActiveTelegraph());
            assertEquals(1, stayIn.damageHits.get());
            assertEquals(
                    Math.max(5.5, baseAtk * 1.15 * 0.75),
                    stayIn.lastDamageAmount,
                    1e-6,
                    "Titan Phase 2 multiplier must apply once to skill damage");
            assertEquals(1.40, h.service.currentDamageMultiplier(tImpact + 1_000_000_000L), 1e-9, "overheat starts at impact");
            assertEquals(1.40, h.service.currentDamageMultiplier(tImpact + 3_900_000_000L), 1e-9);
            assertEquals(1.0, h.service.currentDamageMultiplier(tImpact + 4_100_000_000L), 1e-9, "overheat lasts 4s from impact");

            // Cancelled burst: no overheat at all.
            h.resetForNextBoss();
            stayIn = new MockPlayer(h.world, center.clone().add(2.5, 0.0, 0.0));
            h.players.add(stayIn.player);
            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-b230-titan-cancel", RaidTier.TIER_3, 1));
            MockBossState titan2 = h.bosses.get(0);
            titan2.health = h.service.activeBossPhysicalMaxHp() * 0.45;
            long tP2 = t0 + 5_000_000_000L;
            h.service.tickBossStep(titan2.entity, tP2);
            assertEquals(2, h.service.bossPhase());
            long tBurst2 = tP2 + 11_000_000_000L;
            h.service.tickBossStep(titan2.entity, tBurst2);
            assertTrue(h.service.hasActiveTelegraph());
            assertEquals(RaidBossArchetype.CLIP_OVERHEAT, h.service.activeTelegraph().clip);
            h.service.cancelActiveTelegraph();
            assertFalse(h.service.hasActiveTelegraph());
            assertEquals(0, stayIn.damageHits.get());
            assertEquals(1.0, h.service.currentDamageMultiplier(tBurst2 + 500_000_000L), 1e-9, "cancelled burst must not grant overheat");
            assertEquals(1.0, h.service.currentDamageMultiplier(tBurst2 + 6_000_000_000L), 1e-9);
        }
    }

    @Test
    void voidBlinkTargetsNearestPlayerWithDeterministicUuidTieBreak() {
        try (RichHarness h = new RichHarness()) {
            RaidBossSpawn sp = h.plan.bossSpawn();
            Location center = new Location(h.world, sp.centerX(), sp.centerY(), sp.centerZ());
            MockPlayer far = new MockPlayer(h.world, center.clone().add(8.0, 0.0, 0.0));
            MockPlayer near = new MockPlayer(h.world, center.clone().add(3.0, 0.0, 0.0));
            // Far player first in iteration order: the old targets.get(0) would pick them.
            h.players.add(far.player);
            h.players.add(near.player);
            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-b230-void", RaidTier.TIER_4, 1));
            MockBossState voidBoss = h.bosses.get(0);
            long t0 = System.nanoTime() + 200_000_000_000L;
            h.service.tickBossStep(voidBoss.entity, t0);
            assertTrue(h.service.hasActiveTelegraph());
            assertEquals(RaidBossArchetype.CLIP_BLINK_SLASH, h.service.activeTelegraph().clip);
            Location dest = h.service.activeTelegraph().aoe.dest();
            assertNotNull(dest);
            assertTrue(
                    dest.distanceSquared(near.location) < dest.distanceSquared(far.location),
                    "blink must target the nearest player, not list element 0");
            assertEquals(near.location.getX(), dest.getX(), 1e-6, "blink lands behind the nearest player");
            int teleportsBefore = voidBoss.teleportCount;
            h.service.tickBossStep(voidBoss.entity, t0 + RaidBossTelegraphMath.ticksToNanos(16));
            assertEquals(teleportsBefore + 1, voidBoss.teleportCount, "boss blinks to the locked destination at impact");

            // Deterministic tie-break: equidistant players resolve by UUID order.
            UUID loUuid = UUID.fromString("00000000-0000-0000-0000-000000000001");
            UUID hiUuid = UUID.fromString("00000000-0000-0000-0000-000000000002");
            Player loPlayer =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> loUuid;
                                        case "getLocation" -> center.clone().add(-3.0, 0.0, 0.0);
                                        default -> null;
                                    });
            Player hiPlayer =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> hiUuid;
                                        case "getLocation" -> center.clone().add(3.0, 0.0, 0.0);
                                        default -> null;
                                    });
            Player picked =
                    RaidBossService.nearestPlayerDeterministic(List.of(hiPlayer, loPlayer), center);
            assertTrue(picked == loPlayer, "equal distances must resolve by UUID order");
            Player pickedReversed =
                    RaidBossService.nearestPlayerDeterministic(List.of(loPlayer, hiPlayer), center);
            assertTrue(pickedReversed == loPlayer, "tie-break must not depend on list order");
        }
    }

    // ------------------------------------------------------------------ 5. Death, Purge & Orphan Sweep

    @Test
    void bossDeathPurgeAndEntitiesLoadSweepRemoveAllTelegraphAndVfxDisplays() {
        try (RichHarness h = new RichHarness()) {
            RaidBossSpawn sp = h.plan.bossSpawn();
            Location center = new Location(h.world, sp.centerX(), sp.centerY(), sp.centerZ());
            MockPlayer target = new MockPlayer(h.world, center.clone().add(2.0, 0.0, 0.0));
            h.players.add(target.player);
            long t0 = System.nanoTime() + 300_000_000_000L;

            // Boss death mid-windup immediately cancels telegraph and removes all AoE displays
            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-clean-1", RaidTier.TIER_1, 1));
            MockBossState warden = h.bosses.get(0);
            h.service.tickBossStep(warden.entity, t0);
            assertTrue(h.service.hasActiveTelegraph());
            assertTrue(RaidGroundAoE.activeDisplayCount() > 0);

            DamageSource dummySrc = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
            h.service.onEntityDeath(new EntityDeathEvent(warden.entity, dummySrc, new ArrayList<>(), 0));
            assertFalse(h.service.hasActiveTelegraph());
            assertEquals(0, RaidGroundAoE.activeDisplayCount());
            assertTrue(h.displays.stream().allMatch(d -> d.removed));

            // Purge clears both live telegraphs and transient VFX props
            h.resetForNextBoss();
            h.players.add(target.player);
            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-clean-2", RaidTier.TIER_3, 1));
            MockBossState titan = h.bosses.get(0);
            h.service.tickBossStep(titan.entity, t0);
            RaidBossFx.forgeTitanSlamImpact(h.plugin, h.world, "R-clean-2", center, 6.5);
            assertTrue(RaidGroundAoE.activeDisplayCount() > 0);
            assertTrue(RaidBossFx.activePropCount() > 0);

            h.service.purgeOwnedEntities(h.world);
            assertFalse(h.service.hasActiveTelegraph());
            assertEquals(0, RaidGroundAoE.activeDisplayCount());
            assertEquals(0, RaidBossFx.activePropCount());
            assertTrue(h.displays.stream().allMatch(d -> d.removed));

            // EntitiesLoadEvent orphan sweep in RaidProtectionListener removes untracked telegraph & VFX
            // displays while preserving foreign untagged displays
            MockDisplayState orphanTelegraph = new MockDisplayState(center);
            orphanTelegraph.pdc.set(
                    RaidGroundAoE.TELEGRAPH_DISPLAY_KEY, PersistentDataType.BYTE, (byte) 1);
            orphanTelegraph.pdc.set(
                    RaidBossService.MOB_RUN_ID_KEY, PersistentDataType.STRING, "R-stale");

            MockDisplayState orphanVfx = new MockDisplayState(center);
            orphanVfx.pdc.set(RaidBossFx.VFX_DISPLAY_KEY, PersistentDataType.BYTE, (byte) 1);
            orphanVfx.pdc.set(RaidBossService.MOB_RUN_ID_KEY, PersistentDataType.STRING, "R-stale");

            MockDisplayState foreignDisplay = new MockDisplayState(center);

            Chunk mockChunk =
                    BukkitServerTestSupport.proxy(
                            Chunk.class, (m, a) -> "getWorld".equals(m.getName()) ? h.world : null);
            EntitiesLoadEvent loadEvent =
                    new EntitiesLoadEvent(
                            mockChunk,
                            List.of(orphanTelegraph.entity, orphanVfx.entity, foreignDisplay.entity));
            RaidProtectionListener protectionListener = new RaidProtectionListener("fugu_raid");
            protectionListener.onEntitiesLoad(loadEvent);

            assertTrue(orphanTelegraph.removed, "orphan telegraph BlockDisplay must be swept");
            assertTrue(orphanVfx.removed, "orphan VFX BlockDisplay must be swept");
            assertFalse(foreignDisplay.removed, "foreign BlockDisplay must never be touched");
        }
    }

    // ------------------------------------------------------------------ 6. Patrol R1 Regressions

    @Test
    void patrolR1P1_1_schedulerDrivenTelegraphIgnoresWallClockJumpsAndDoesNotDoubleAdvance() {
        try (RichHarness h = new RichHarness()) {
            RaidBossSpawn sp = h.plan.bossSpawn();
            Location center = new Location(h.world, sp.centerX(), sp.centerY(), sp.centerZ());
            MockPlayer stayIn = new MockPlayer(h.world, center.clone().add(3.0, 0.0, 0.0));
            h.players.add(stayIn.player);
            long t0 = System.nanoTime() + 400_000_000_000L;

            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-p1-1", RaidTier.TIER_1, 1));
            MockBossState warden = h.bosses.get(0);
            int tasksBefore = h.timerTasks.size();
            h.service.tickBossStep(warden.entity, t0);

            assertTrue(h.service.hasActiveTelegraph());
            assertEquals(30, h.service.activeTelegraph().windupTicks);
            assertTrue(h.timerTasks.size() > tasksBefore, "startTelegraph must schedule 2-tick task");
            Runnable telegraphTick = h.timerTasks.get(h.timerTasks.size() - 1);

            // First 2-tick scheduler callback marks telegraph schedulerDriven and advances to 2/30
            telegraphTick.run();
            assertTrue(h.service.activeTelegraph().schedulerDriven);
            assertEquals(2.0 / 30.0, h.service.activeTelegraph().aoe.lastProgress(), 1e-6);
            assertEquals(0, stayIn.damageHits.get());

            // Wall-clock jumps (even well past impactAtNanos) must NOT mutate progress or complete early
            h.service.tickBossStep(warden.entity, t0 + RaidBossTelegraphMath.ticksToNanos(15));
            h.service.tickBossStep(warden.entity, t0 + RaidBossTelegraphMath.ticksToNanos(120));
            assertTrue(
                    h.service.hasActiveTelegraph(),
                    "scheduler-driven telegraph must ignore wall-clock jumps in tickBossStep");
            assertEquals(0, stayIn.damageHits.get(), "must not impact early on wall-clock jump");
            assertEquals(
                    2.0 / 30.0,
                    h.service.activeTelegraph().aoe.lastProgress(),
                    1e-6,
                    "tickBossStep must not overwrite/double-advance scheduler-driven progress");

            // Remaining 13 callbacks reach 28/30 ticks without early impact
            for (int i = 0; i < 13; i++) {
                telegraphTick.run();
            }
            assertTrue(h.service.hasActiveTelegraph());
            assertEquals(28.0 / 30.0, h.service.activeTelegraph().aoe.lastProgress(), 1e-6);
            assertEquals(0, stayIn.damageHits.get());

            // 15th callback (30/30 ticks) completes cleanly
            telegraphTick.run();
            assertFalse(h.service.hasActiveTelegraph());
            assertEquals(1, stayIn.damageHits.get());
            assertEquals(0, RaidGroundAoE.activeDisplayCount());
        }
    }

    @Test
    void patrolR1P1_2_longWindupBlocksMeleeClipAndFreezesAndRestoresBossMovement() {
        YamlConfiguration longWindupCfg = new YamlConfiguration();
        longWindupCfg.set("boss.telegraph.tier1-ticks", 60);
        try (RichHarness h = new RichHarness(longWindupCfg)) {
            RaidBossSpawn sp = h.plan.bossSpawn();
            Location center = new Location(h.world, sp.centerX(), sp.centerY(), sp.centerZ());
            MockPlayer target = new MockPlayer(h.world, center.clone().add(3.0, 0.0, 0.0));
            h.players.add(target.player);
            long t0 = System.nanoTime() + 500_000_000_000L;

            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-p1-2", RaidTier.TIER_1, 1));
            MockBossState warden = h.bosses.get(0);
            assertTrue(warden.aiEnabled, "boss AI starts enabled");
            warden.velocity = new Vector(0.6, -0.08, -0.5);

            long wallBeforeStart = System.nanoTime();
            h.service.tickBossStep(warden.entity, t0);

            assertTrue(h.service.hasActiveTelegraph());
            assertEquals(60, h.service.activeTelegraph().windupTicks);
            assertFalse(warden.aiEnabled, "boss AI must be frozen during active telegraph windup");
            assertEquals(0.0, warden.velocity.getX(), 1e-6, "horizontal X velocity must be zeroed");
            assertEquals(0.0, warden.velocity.getZ(), 1e-6, "horizontal Z velocity must be zeroed");
            assertTrue(
                    h.service.meleeSuppressedUntilWallNanos()
                            >= wallBeforeStart + RaidBossTelegraphMath.ticksToNanos(60),
                    "melee suppression window must cover full 60-tick configured windup");

            // Melee clip must be blocked during active 60t windup even past 1.5s slam clip duration
            h.service.maybePlayBossMeleeClip(
                    warden.entity, t0 + RaidBossTelegraphMath.ticksToNanos(40));
            h.service.maybePlayBossMeleeClip(warden.entity, Long.MAX_VALUE / 2);
            assertEquals(
                    List.of(RaidBossArchetype.CLIP_SLAM),
                    h.bridge.clips,
                    "melee clip must never override active heavy windup");

            // Completing telegraph cleanly restores boss AI
            h.service.tickBossStep(warden.entity, t0 + RaidBossTelegraphMath.ticksToNanos(60));
            assertFalse(h.service.hasActiveTelegraph());
            assertTrue(warden.aiEnabled, "boss AI must be restored on completeTelegraph");

            // Boss death mid-windup cleanly cancels telegraph and restores boss AI
            long t1 = t0 + 15_000_000_000L;
            h.service.tickBossStep(warden.entity, t1);
            assertTrue(h.service.hasActiveTelegraph());
            assertFalse(warden.aiEnabled);

            DamageSource dummySrc = BukkitServerTestSupport.proxy(DamageSource.class, (m, a) -> null);
            h.service.onEntityDeath(new EntityDeathEvent(warden.entity, dummySrc, new ArrayList<>(), 0));
            assertFalse(h.service.hasActiveTelegraph());
            assertTrue(warden.aiEnabled, "boss AI must be restored on death/cancelActiveTelegraph");

            // Shutdown mid-windup also restores boss AI cleanly
            h.resetForNextBoss();
            h.players.add(target.player);
            assertTrue(h.service.spawnBossForRun(h.world, h.plan, "R-p1-2-shut", RaidTier.TIER_1, 1));
            MockBossState warden2 = h.bosses.get(0);
            h.service.tickBossStep(warden2.entity, t0);
            assertFalse(warden2.aiEnabled);
            h.service.shutdown(h.world);
            assertTrue(warden2.aiEnabled, "boss AI must be restored on shutdown");
        }
    }

    @Test
    void patrolR1P2_1_resolveGroundYSnapsToSolidFloorAndFallsBackCleanlyOnMocks() {
        World solidWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) -> {
                            if ("getBlockAt".equals(m.getName()) && a.length == 3) {
                                int bx = ((Number) a[0]).intValue();
                                int by = ((Number) a[1]).intValue();
                                Material mat;
                                if (by <= 63) {
                                    mat = Material.DEEPSLATE_BRICKS;
                                } else if (bx == 20 && by == 65) {
                                    mat = Material.BARRIER;
                                } else {
                                    mat = Material.AIR;
                                }
                                return BukkitServerTestSupport.proxy(
                                        Block.class,
                                        (bm, ba) ->
                                                switch (bm.getName()) {
                                                    case "getType" -> mat;
                                                    case "getY" -> by;
                                                    case "isPassable" -> mat == Material.AIR;
                                                    case "isLiquid" -> false;
                                                    default -> null;
                                                });
                            }
                            return null;
                        });

        // Mid-jump boss (y=65.4) and knockup (y=66.8) snap flush onto y=64.0 solid floor
        assertEquals(
                64.0,
                RaidGroundAoE.resolveGroundY(new Location(solidWorld, 10.5, 65.4, 10.5), 65.4),
                1e-6);
        assertEquals(
                64.0,
                RaidGroundAoE.resolveGroundY(new Location(solidWorld, 10.5, 66.8, 10.5), 66.8),
                1e-6);
        // Barrier blocks are ignored when probing downward for real arena floor
        assertEquals(
                64.0,
                RaidGroundAoE.resolveGroundY(new Location(solidWorld, 20.5, 66.2, 10.5), 66.2),
                1e-6);
        // Beyond 3-block probe range falls back cleanly to fallbackY
        assertEquals(
                68.5,
                RaidGroundAoE.resolveGroundY(new Location(solidWorld, 10.5, 68.5, 10.5), 68.5),
                1e-6);

        // spawnCircle and spawnLineAndCircle apply floor snapping to stored anchors
        RaidGroundAoE.Handle circle =
                RaidGroundAoE.spawnCircle(
                        solidWorld, "r-snap-1", new Location(solidWorld, 10.5, 65.4, 10.5), 5.0);
        assertEquals(64.0, circle.center().getY(), 1e-6);
        RaidGroundAoE.Handle lineCircle =
                RaidGroundAoE.spawnLineAndCircle(
                        solidWorld,
                        "r-snap-2",
                        new Location(solidWorld, 10.5, 65.8, 10.5),
                        new Location(solidWorld, 16.5, 65.4, 10.5),
                        1.8,
                        3.5);
        assertEquals(64.0, lineCircle.dest().getY(), 1e-6);
        assertEquals(64.0, lineCircle.origin().getY(), 1e-6);

        // Headless null-block world, throwing world, and null inputs fall back cleanly
        World nullBlockWorld = BukkitServerTestSupport.proxy(World.class, (m, a) -> null);
        World throwingWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) -> {
                            if ("getBlockAt".equals(m.getName())) {
                                throw new IllegalStateException("headless");
                            }
                            return null;
                        });
        assertEquals(
                65.2,
                RaidGroundAoE.resolveGroundY(new Location(nullBlockWorld, 0, 65.2, 0), 65.2),
                1e-6);
        assertEquals(
                64.0,
                RaidGroundAoE.resolveGroundY(new Location(throwingWorld, 0, 65.5, 0), 64.0),
                1e-6);
        assertEquals(64.0, RaidGroundAoE.resolveGroundY(new Location(null, 0, 65.5, 0), 64.0), 1e-6);
        assertEquals(63.0, RaidGroundAoE.resolveGroundY(null, 63.0), 1e-6);
    }

    // ------------------------------------------------------------------ Test Doubles

    private static final class RecordingBridge implements RaidBetterModel.Bridge {
        final List<String> clips = new ArrayList<>();

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public void attach(Plugin plugin, LivingEntity boss, String modelId, float scale) {}

        @Override
        public void play(
                Plugin plugin, LivingEntity boss, String modelId, String clip, boolean holdLast) {
            clips.add(clip);
        }

        @Override
        public void stop(LivingEntity boss, String clip) {}

        @Override
        public void snap(LivingEntity boss) {}

        @Override
        public void resync(LivingEntity boss) {}

        @Override
        public void detach(UUID bossId) {}
    }

    private static final class MockDisplayState {
        final UUID uuid = UUID.randomUUID();
        final Set<String> tags = new HashSet<>();
        final PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
        Location location;
        boolean persistent = true;
        float shadowRadius = 1f;
        float viewRange = 1f;
        Display.Brightness brightness;
        int interpDelay = -1;
        int interpDuration = -1;
        Transformation transformation;
        BlockData blockData;
        boolean removed = false;
        final BlockDisplay entity;

        MockDisplayState(Location loc) {
            this.location = loc.clone();
            this.entity =
                    BukkitServerTestSupport.proxy(
                            BlockDisplay.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> uuid;
                                        case "getScoreboardTags" -> tags;
                                        case "addScoreboardTag" -> tags.add((String) a[0]);
                                        case "getPersistentDataContainer" -> pdc;
                                        case "getWorld" -> location.getWorld();
                                        case "getLocation" -> location.clone();
                                        case "isValid" -> !removed;
                                        case "isDead" -> removed;
                                        case "remove" -> {
                                            removed = true;
                                            yield null;
                                        }
                                        case "setPersistent" -> {
                                            persistent = (Boolean) a[0];
                                            yield null;
                                        }
                                        case "isPersistent" -> persistent;
                                        case "setShadowRadius" -> {
                                            shadowRadius = ((Number) a[0]).floatValue();
                                            yield null;
                                        }
                                        case "setViewRange" -> {
                                            viewRange = ((Number) a[0]).floatValue();
                                            yield null;
                                        }
                                        case "setBrightness" -> {
                                            brightness = (Display.Brightness) a[0];
                                            yield null;
                                        }
                                        case "setInterpolationDelay" -> {
                                            interpDelay = ((Number) a[0]).intValue();
                                            yield null;
                                        }
                                        case "setInterpolationDuration" -> {
                                            interpDuration = ((Number) a[0]).intValue();
                                            yield null;
                                        }
                                        case "setTransformation" -> {
                                            transformation = (Transformation) a[0];
                                            yield null;
                                        }
                                        case "getTransformation" -> transformation;
                                        case "setBlock" -> {
                                            blockData = (BlockData) a[0];
                                            yield null;
                                        }
                                        default -> null;
                                    });
        }
    }

    private static final class MockPlayer {
        final UUID uuid = UUID.randomUUID();
        final AtomicInteger damageHits = new AtomicInteger();
        double lastDamageAmount;
        Location location;
        int fireTicks;
        Vector velocity = new Vector();
        final Player player;

        MockPlayer(World world, Location initialLoc) {
            this.location = initialLoc.clone();
            this.player =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> uuid;
                                        case "getName" -> "Tester";
                                        case "isOnline" -> true;
                                        case "isDead" -> false;
                                        case "getWorld" -> world;
                                        case "getLocation" -> location.clone();
                                        case "damage" -> {
                                            damageHits.incrementAndGet();
                                            if (a != null && a.length > 0 && a[0] instanceof Number n) {
                                                lastDamageAmount = n.doubleValue();
                                            }
                                            yield null;
                                        }
                                        case "setVelocity" -> {
                                            if (a.length > 0 && a[0] instanceof Vector v) {
                                                velocity = v.clone();
                                            }
                                            yield null;
                                        }
                                        case "getFireTicks" -> fireTicks;
                                        case "setFireTicks" -> {
                                            fireTicks = ((Number) a[0]).intValue();
                                            yield null;
                                        }
                                        default -> null;
                                    });
        }
    }

    private static final class MockBossState {
        final UUID uuid = UUID.randomUUID();
        final Set<String> tags = new HashSet<>();
        final PersistentDataContainer pdc = RaidLootTagVanillaTest.PaperRuntime.newPdc();
        final Map<Attribute, Double> attrs = new HashMap<>();
        Location location;
        double health = 100.0;
        boolean valid = true;
        boolean dead = false;
        boolean aiEnabled = true;
        Vector velocity = new Vector();
        Float lastRotationYaw;
        int teleportCount;
        final LivingEntity entity;

        MockBossState(Class<? extends LivingEntity> iface, Location initialLoc) {
            this.location = initialLoc.clone();
            this.attrs.put(Attribute.MAX_HEALTH, 100.0);
            this.attrs.put(Attribute.ATTACK_DAMAGE, 12.0);
            this.attrs.put(Attribute.KNOCKBACK_RESISTANCE, 0.0);
            EntityEquipment eq = BukkitServerTestSupport.proxy(EntityEquipment.class, (m, a) -> null);
            this.entity =
                    iface.cast(
                            Proxy.newProxyInstance(
                                    iface.getClassLoader(),
                                    new Class<?>[] {iface},
                                    (proxy, m, a) ->
                                            switch (m.getName()) {
                                                case "getUniqueId" -> uuid;
                                                case "getScoreboardTags" -> tags;
                                                case "addScoreboardTag" -> tags.add((String) a[0]);
                                                case "getPersistentDataContainer" -> pdc;
                                                case "getWorld" -> location.getWorld();
                                                case "getLocation" -> location.clone();
                                                case "teleport" -> {
                                                    if (a != null && a.length > 0 && a[0] instanceof Location l) {
                                                        location = l.clone();
                                                        teleportCount++;
                                                    }
                                                    yield true;
                                                }
                                                case "getAttribute" -> {
                                                    Attribute attr = (Attribute) a[0];
                                                    yield attr == null
                                                            ? null
                                                            : BukkitServerTestSupport.proxy(
                                                                    AttributeInstance.class,
                                                                    (am, aa) ->
                                                                            switch (am.getName()) {
                                                                                case "getAttribute" -> attr;
                                                                                case "getBaseValue", "getValue" ->
                                                                                        attrs.getOrDefault(attr, 0.0);
                                                                                case "setBaseValue" -> {
                                                                                    attrs.put(
                                                                                            attr,
                                                                                            ((Number) aa[0]).doubleValue());
                                                                                    yield null;
                                                                                }
                                                                                default -> null;
                                                                            });
                                                }
                                                case "getHealth" -> health;
                                                case "setHealth" -> {
                                                    health = ((Number) a[0]).doubleValue();
                                                    yield null;
                                                }
                                                case "isValid" -> valid;
                                                case "isDead" -> dead;
                                                case "hasAI" -> aiEnabled;
                                                case "setAI" -> {
                                                    aiEnabled = (Boolean) a[0];
                                                    yield null;
                                                }
                                                case "getVelocity" -> velocity.clone();
                                                case "setVelocity" -> {
                                                    if (a != null && a.length > 0 && a[0] instanceof Vector v) {
                                                        velocity = v.clone();
                                                    }
                                                    yield null;
                                                }
                                                case "setRotation" -> {
                                                    if (a != null && a.length > 0 && a[0] instanceof Number n) {
                                                        lastRotationYaw = n.floatValue();
                                                    }
                                                    yield null;
                                                }
                                                case "remove" -> {
                                                    valid = false;
                                                    yield null;
                                                }
                                                case "getEquipment" -> eq;
                                                case "toString" -> "MockBoss[" + iface.getSimpleName() + "]";
                                                case "hashCode" -> System.identityHashCode(proxy);
                                                case "equals" -> proxy == a[0];
                                                default -> defaultPrimitive(m.getReturnType());
                                            }));
        }
    }

    private static Object defaultPrimitive(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0;
        if (type == float.class) return 0.0f;
        return null;
    }

    private static final class RichHarness implements AutoCloseable {
        final RecordingBridge bridge = new RecordingBridge();
        final List<MockBossState> bosses = new ArrayList<>();
        final List<MockDisplayState> displays = new ArrayList<>();
        final List<Player> players = new ArrayList<>();
        final List<Double> particleYOffsets = new ArrayList<>();
        final List<Runnable> timerTasks = new ArrayList<>();
        final World world;
        final JavaPlugin plugin;
        final RaidBossService service;
        final RaidBuildPlan plan;
        private final Server previousServer;
        private final double baseFloorY;

        RichHarness() {
            this(new YamlConfiguration());
        }

        @SuppressWarnings("unchecked")
        RichHarness(YamlConfiguration configYaml) {
            this.plan =
                    RaidModuleSynthesizer.synthesize(
                            3, 4, 4, 8, 25, 256, 63, 9, 4242L, null, 12, 1);
            this.baseFloorY = plan.bossSpawn().centerY();
            Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
            AtomicReference<World> worldRef = new AtomicReference<>();
            this.world =
                    BukkitServerTestSupport.proxy(
                            World.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getName" -> "fugu_raid";
                                        case "getPlayers" -> players;
                                        case "getEntities" -> {
                                            List<Entity> out = new ArrayList<>();
                                            for (MockBossState b : bosses) {
                                                if (b.valid) out.add(b.entity);
                                            }
                                            for (MockDisplayState d : displays) {
                                                if (!d.removed) out.add(d.entity);
                                            }
                                            yield out;
                                        }
                                        case "spawnParticle" -> {
                                            if (a.length >= 2 && a[1] instanceof Location pLoc) {
                                                particleYOffsets.add(pLoc.getY() - baseFloorY);
                                            }
                                            yield null;
                                        }
                                        case "spawn" -> {
                                            Location loc = (Location) a[0];
                                            Class<?> cls = (Class<?>) a[1];
                                            if (cls == BlockDisplay.class) {
                                                MockDisplayState d = new MockDisplayState(loc);
                                                for (Object arg : a) {
                                                    if (arg instanceof java.util.function.Consumer c) {
                                                        c.accept(d.entity);
                                                    }
                                                }
                                                displays.add(d);
                                                yield d.entity;
                                            }
                                            Class<? extends LivingEntity> iface =
                                                    cls == Blaze.class
                                                            ? Blaze.class
                                                            : (cls == PiglinBrute.class
                                                                    ? PiglinBrute.class
                                                                    : (cls == Stray.class
                                                                            ? Stray.class
                                                                            : WitherSkeleton.class));
                                            MockBossState b = new MockBossState(iface, loc);
                                            for (Object arg : a) {
                                                if (arg instanceof java.util.function.Consumer c) {
                                                    c.accept(b.entity);
                                                }
                                            }
                                            bosses.add(b);
                                            yield b.entity;
                                        }
                                        default -> null;
                                    });
            worldRef.set(this.world);

            BukkitTask dummyTask = BukkitServerTestSupport.proxy(BukkitTask.class, (m, a) -> null);
            BukkitScheduler scheduler =
                    BukkitServerTestSupport.proxy(
                            BukkitScheduler.class,
                            (m, a) -> {
                                if ("runTaskTimer".equals(m.getName())) {
                                    if (a != null && a.length >= 2 && a[1] instanceof Runnable r) {
                                        timerTasks.add(r);
                                    }
                                    return dummyTask;
                                }
                                if ("runTaskLater".equals(m.getName())) {
                                    return dummyTask;
                                }
                                return null;
                            });
            Server server =
                    BukkitServerTestSupport.server(
                            (m, a) -> {
                                if ("getScheduler".equals(m.getName())) return scheduler;
                                if ("getWorld".equals(m.getName()) && a.length > 0 && "fugu_raid".equals(a[0])) {
                                    return world;
                                }
                                if ("getEntity".equals(m.getName()) && a.length > 0 && a[0] instanceof UUID id) {
                                    for (MockBossState b : bosses) {
                                        if (b.uuid.equals(id) && b.valid) return b.entity;
                                    }
                                    return null;
                                }
                                if ("createBlockData".equals(m.getName()) && a.length > 0 && a[0] instanceof Material mat) {
                                    return BukkitServerTestSupport.proxy(
                                            BlockData.class, (bm, ba) -> "getMaterial".equals(bm.getName()) ? mat : null);
                                }
                                try {
                                    return m.invoke(delegate, a);
                                } catch (Exception ex) {
                                    return null;
                                }
                            });
            this.previousServer = BukkitServerTestSupport.install(server);
            this.plugin =
                    TestPluginSupport.enabledPlugin(
                            configYaml != null ? configYaml : new YamlConfiguration(),
                            RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            this.service = new RaidBossService(plugin, new RaidConfig(plugin));
            this.service.bindModelBridge(bridge);
        }

        void resetForNextBoss() {
            service.purgeOwnedEntities(world);
            bosses.clear();
            displays.clear();
            players.clear();
            bridge.clips.clear();
            RaidGroundAoE.clearAll();
            RaidBossFx.clearAll();
        }

        @Override
        public void close() {
            service.shutdown(world);
            RaidGroundAoE.clearAll();
            RaidBossFx.clearAll();
            BukkitServerTestSupport.restore(previousServer);
        }
    }
}
