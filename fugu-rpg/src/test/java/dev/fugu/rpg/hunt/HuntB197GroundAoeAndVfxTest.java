package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.util.Transformation;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class HuntB197GroundAoeAndVfxTest {
    @AfterEach
    void cleanRegistries() {
        HuntGroundAoE.clearAll();
        HuntFx.clearAll();
    }

    @Test
    void circleContainmentHandlesInsideBoundaryOutsideAndInvalidInputs() {
        assertTrue(HuntGroundAoE.containsCircle(10.0, -5.0, 4.0, 10.0, -5.0));
        assertTrue(HuntGroundAoE.containsCircle(10.0, -5.0, 4.0, 14.0, -5.0));
        assertTrue(HuntGroundAoE.containsCircle(10.0, -5.0, 4.0, 12.0, -3.0));
        assertFalse(HuntGroundAoE.containsCircle(10.0, -5.0, 4.0, 14.05, -5.0));
        assertFalse(HuntGroundAoE.containsCircle(10.0, -5.0, 0.0, 10.0, -5.0));
        assertFalse(HuntGroundAoE.containsCircle(10.0, -5.0, -2.0, 10.0, -5.0));
        assertFalse(HuntGroundAoE.containsCircle(Double.NaN, 0.0, 4.0, 0.0, 0.0));
    }

    @Test
    void coneContainmentHandlesForwardApexEdgesBehindAndDiagonalDirection() {
        // Facing +Z, length 10, half-angle 45 deg
        assertTrue(HuntGroundAoE.containsCone(0.0, 0.0, 0.0, 1.0, 10.0, 45.0, 0.0, 0.0));
        assertTrue(HuntGroundAoE.containsCone(0.0, 0.0, 0.0, 1.0, 10.0, 45.0, 0.0, 10.0));
        assertTrue(HuntGroundAoE.containsCone(0.0, 0.0, 0.0, 1.0, 10.0, 45.0, 5.0, 5.1));
        assertFalse(HuntGroundAoE.containsCone(0.0, 0.0, 0.0, 1.0, 10.0, 45.0, 5.5, 5.0));
        assertFalse(HuntGroundAoE.containsCone(0.0, 0.0, 0.0, 1.0, 10.0, 45.0, 0.0, -1.0));
        assertFalse(HuntGroundAoE.containsCone(0.0, 0.0, 0.0, 1.0, 10.0, 45.0, 0.0, 10.2));

        // Diagonal direction (1, 1), length 12, half-angle 30 deg
        assertTrue(HuntGroundAoE.containsCone(2.0, 3.0, 1.0, 1.0, 12.0, 30.0, 8.0, 9.0));
        assertFalse(HuntGroundAoE.containsCone(2.0, 3.0, 1.0, 1.0, 12.0, 30.0, 8.0, 3.0));
        assertFalse(HuntGroundAoE.containsCone(0.0, 0.0, 0.0, 0.0, 10.0, 45.0, 1.0, 1.0));
    }

    @Test
    void lineContainmentHandlesLengthWidthEdgesAndRotatedDirections() {
        // Facing +X, length 16.5, half-width 1.9
        assertTrue(HuntGroundAoE.containsLine(0.0, 0.0, 1.0, 0.0, 16.5, 1.9, 0.0, 0.0));
        assertTrue(HuntGroundAoE.containsLine(0.0, 0.0, 1.0, 0.0, 16.5, 1.9, 8.0, 1.9));
        assertTrue(HuntGroundAoE.containsLine(0.0, 0.0, 1.0, 0.0, 16.5, 1.9, 16.5, -1.9));
        assertFalse(HuntGroundAoE.containsLine(0.0, 0.0, 1.0, 0.0, 16.5, 1.9, 8.0, 2.05));
        assertFalse(HuntGroundAoE.containsLine(0.0, 0.0, 1.0, 0.0, 16.5, 1.9, -0.2, 0.0));
        assertFalse(HuntGroundAoE.containsLine(0.0, 0.0, 1.0, 0.0, 16.5, 1.9, 16.7, 0.0));

        // Diagonal (3, 4) normalized = (0.6, 0.8), perp = (-0.8, 0.6)
        assertTrue(HuntGroundAoE.containsLine(1.0, 2.0, 3.0, 4.0, 10.0, 2.0, 1.0 + 3.0 - 1.2, 2.0 + 4.0 + 0.9));
        assertFalse(HuntGroundAoE.containsLine(1.0, 2.0, 3.0, 4.0, 10.0, 2.0, 1.0 + 3.0 - 2.0, 2.0 + 4.0 + 1.5));
    }

    @Test
    void donutAndSafeBandDonutContainmentAreMutuallyExclusiveAndExact() {
        // Glacies Mech Blizzard Ring: safe <= 6.5, danger (6.5, 18.0]
        assertTrue(HuntGroundAoE.containsDonutSafe(0.0, 0.0, 6.5, 0.0, 0.0));
        assertTrue(HuntGroundAoE.containsDonutSafe(0.0, 0.0, 6.5, 6.5, 0.0));
        assertFalse(HuntGroundAoE.containsDonutDanger(0.0, 0.0, 6.5, 18.0, 6.5, 0.0));
        assertFalse(HuntGroundAoE.containsDonutSafe(0.0, 0.0, 6.5, 6.6, 0.0));
        assertTrue(HuntGroundAoE.containsDonutDanger(0.0, 0.0, 6.5, 18.0, 6.6, 0.0));
        assertTrue(HuntGroundAoE.containsDonutDanger(0.0, 0.0, 6.5, 18.0, 0.0, 18.0));
        assertFalse(HuntGroundAoE.containsDonutDanger(0.0, 0.0, 6.5, 18.0, 0.0, 18.1));

        // Ignis Rex Inferno Nova: safe band [7.0, 12.0], inner danger [0, 7.0), outer danger (12.0, 24.0]
        assertTrue(HuntGroundAoE.containsSafeBandDonutDanger(0.0, 0.0, 7.0, 12.0, 24.0, 0.0, 0.0));
        assertTrue(HuntGroundAoE.containsSafeBandDonutDanger(0.0, 0.0, 7.0, 12.0, 24.0, 6.9, 0.0));
        assertFalse(HuntGroundAoE.containsSafeBandDonutSafe(0.0, 0.0, 7.0, 12.0, 6.9, 0.0));
        assertTrue(HuntGroundAoE.containsSafeBandDonutSafe(0.0, 0.0, 7.0, 12.0, 7.0, 0.0));
        assertFalse(HuntGroundAoE.containsSafeBandDonutDanger(0.0, 0.0, 7.0, 12.0, 24.0, 7.0, 0.0));
        assertTrue(HuntGroundAoE.containsSafeBandDonutSafe(0.0, 0.0, 7.0, 12.0, 9.5, 0.0));
        assertTrue(HuntGroundAoE.containsSafeBandDonutSafe(0.0, 0.0, 7.0, 12.0, 12.0, 0.0));
        assertFalse(HuntGroundAoE.containsSafeBandDonutDanger(0.0, 0.0, 7.0, 12.0, 24.0, 12.0, 0.0));
        assertTrue(HuntGroundAoE.containsSafeBandDonutDanger(0.0, 0.0, 7.0, 12.0, 24.0, 12.2, 0.0));
        assertTrue(HuntGroundAoE.containsSafeBandDonutDanger(0.0, 0.0, 7.0, 12.0, 24.0, 24.0, 0.0));
        assertFalse(HuntGroundAoE.containsSafeBandDonutDanger(0.0, 0.0, 7.0, 12.0, 24.0, 24.2, 0.0));
    }

    @Test
    void centeredAndAnchoredTransformationAlgebraPlacesRotatedSlabsExactly() {
        float[] yawsDeg = {0f, 37f, 90f, 135f, -60f, 180f};
        float sx = 3.2f;
        float sy = 0.025f;
        float sz = 7.4f;
        for (float deg : yawsDeg) {
            float yawRad = (float) Math.toRadians(deg);
            Transformation centered = HuntGroundAoE.centeredSlabTransformation(sx, sy, sz, yawRad);
            Matrix4f m = matrixOf(centered);

            // Local bottom center (0.5, 0, 0.5) must map to exact origin (0, 0, 0)
            Vector3f bottomCenter = m.transformPosition(new Vector3f(0.5f, 0.0f, 0.5f));
            assertEquals(0.0f, bottomCenter.x, 1.0e-4f, "x mismatch at deg=" + deg);
            assertEquals(0.0f, bottomCenter.y, 1.0e-4f, "y mismatch at deg=" + deg);
            assertEquals(0.0f, bottomCenter.z, 1.0e-4f, "z mismatch at deg=" + deg);

            // Local top center (0.5, 1, 0.5) must map to (0, sy, 0)
            Vector3f topCenter = m.transformPosition(new Vector3f(0.5f, 1.0f, 0.5f));
            assertEquals(0.0f, topCenter.x, 1.0e-4f);
            assertEquals(sy, topCenter.y, 1.0e-5f);
            assertEquals(0.0f, topCenter.z, 1.0e-4f);

            // Local +Z front edge (0.5, 0, 1.0) must point along (sin(yaw), 0, cos(yaw)) * (sz/2)
            Vector3f frontEdge = m.transformPosition(new Vector3f(0.5f, 0.0f, 1.0f));
            assertEquals((float) (Math.sin(yawRad) * sz * 0.5f), frontEdge.x, 1.0e-4f);
            assertEquals((float) (Math.cos(yawRad) * sz * 0.5f), frontEdge.z, 1.0e-4f);

            // Anchored slab starting at localOffsetZ = 6.5 must place local (0.5, 0, 0) at r=6.5 along yaw
            float offsetZ = 6.5f;
            Transformation anchored = HuntGroundAoE.anchoredSlabTransformation(sx, sy, sz, offsetZ, yawRad);
            Matrix4f ma = matrixOf(anchored);
            Vector3f innerMid = ma.transformPosition(new Vector3f(0.5f, 0.0f, 0.0f));
            Vector3f outerMid = ma.transformPosition(new Vector3f(0.5f, 0.0f, 1.0f));
            assertEquals((float) (Math.sin(yawRad) * offsetZ), innerMid.x, 1.0e-4f);
            assertEquals((float) (Math.cos(yawRad) * offsetZ), innerMid.z, 1.0e-4f);
            assertEquals((float) (Math.sin(yawRad) * (offsetZ + sz)), outerMid.x, 1.0e-4f);
            assertEquals((float) (Math.cos(yawRad) * (offsetZ + sz)), outerMid.z, 1.0e-4f);
        }
    }

    @Test
    void layoutPlansRespectPerZoneCapLayersMaterialsAndZSeparation() {
        List<HuntGroundAoE.LayoutPlan> plans =
                List.of(
                        HuntGroundAoE.planCircle(3.6),
                        HuntGroundAoE.planCircle(15.0),
                        HuntGroundAoE.planCone(1.0, 0.5, 12.5, 42.0),
                        HuntGroundAoE.planLine(0.0, 1.0, 18.0, 2.2),
                        HuntGroundAoE.planDonut(6.5, 18.0),
                        HuntGroundAoE.planSafeBandDonut(7.0, 12.0, 24.0));

        for (HuntGroundAoE.LayoutPlan plan : plans) {
            assertFalse(plan.slabs().isEmpty(), "Plan should not be empty for " + plan.shape());
            assertTrue(
                    plan.slabs().size() <= HuntGroundAoE.MAX_DISPLAYS_PER_ZONE,
                    "Plan exceeded 72 cap: " + plan.slabs().size() + " for " + plan.shape());
            assertTrue(plan.slabs().stream().anyMatch(s -> s.layer() == HuntGroundAoE.Layer.BED));
            assertTrue(plan.slabs().stream().anyMatch(s -> s.layer() == HuntGroundAoE.Layer.CHARGE));
            assertTrue(plan.slabs().stream().anyMatch(s -> s.layer() == HuntGroundAoE.Layer.RIM));
            for (HuntGroundAoE.SlabSpec slab : plan.slabs()) {
                if (slab.layer() == HuntGroundAoE.Layer.BED) {
                    assertEquals(Material.RED_STAINED_GLASS, slab.material());
                    assertTrue(slab.offsetY() >= HuntGroundAoE.LAYER_BED_Y);
                } else if (slab.layer() == HuntGroundAoE.Layer.CHARGE) {
                    assertEquals(Material.RED_CONCRETE, slab.material());
                    assertTrue(slab.offsetY() >= HuntGroundAoE.LAYER_CHARGE_Y);
                } else if (slab.layer() == HuntGroundAoE.Layer.RIM) {
                    assertEquals(Material.RED_CONCRETE, slab.material());
                    assertTrue(slab.offsetY() >= HuntGroundAoE.LAYER_RIM_Y);
                } else if (slab.layer() == HuntGroundAoE.Layer.SAFE_BED) {
                    assertEquals(Material.LIME_STAINED_GLASS, slab.material());
                } else if (slab.layer() == HuntGroundAoE.Layer.SAFE_RIM) {
                    assertEquals(Material.LIME_CONCRETE, slab.material());
                }
            }
        }

        // Donut plans must include vivid green safe layers
        HuntGroundAoE.LayoutPlan donut = HuntGroundAoE.planDonut(6.5, 18.0);
        assertTrue(donut.slabs().stream().anyMatch(s -> s.layer() == HuntGroundAoE.Layer.SAFE_BED));
        assertTrue(donut.slabs().stream().anyMatch(s -> s.layer() == HuntGroundAoE.Layer.SAFE_RIM));
        HuntGroundAoE.LayoutPlan safeBand = HuntGroundAoE.planSafeBandDonut(7.0, 12.0, 24.0);
        assertTrue(safeBand.slabs().stream().anyMatch(s -> s.layer() == HuntGroundAoE.Layer.SAFE_BED));
        assertTrue(safeBand.slabs().stream().anyMatch(s -> s.layer() == HuntGroundAoE.Layer.SAFE_RIM));
    }

    @Test
    void progressClampingAndChargeScalingAreMonotonicAcrossAllModes() {
        assertEquals(0.0d, HuntGroundAoE.clampProgress(-1.0d), 1.0e-9d);
        assertEquals(0.0d, HuntGroundAoE.clampProgress(Double.NaN), 1.0e-9d);
        assertEquals(0.0d, HuntGroundAoE.clampProgress(Double.NEGATIVE_INFINITY), 1.0e-9d);
        assertEquals(0.0d, HuntGroundAoE.clampProgress(0.0d), 1.0e-9d);
        assertEquals(0.5d, HuntGroundAoE.clampProgress(0.5d), 1.0e-9d);
        assertEquals(1.0d, HuntGroundAoE.clampProgress(1.0d), 1.0e-9d);
        assertEquals(1.0d, HuntGroundAoE.clampProgress(2.5d), 1.0e-9d);
        assertEquals(0.05f, HuntGroundAoE.chargeScaleFactor(0.0d), 1.0e-5f);
        assertEquals(1.00f, HuntGroundAoE.chargeScaleFactor(1.0d), 1.0e-5f);
        assertEquals(0.525f, HuntGroundAoE.chargeScaleFactor(0.5d), 1.0e-5f);
        assertEquals(0.0d, HuntTelegraph.progressForTicks(0L, 20L), 1.0e-9d);
        assertEquals(0.5d, HuntTelegraph.progressForTicks(10L, 20L), 1.0e-9d);
        assertEquals(1.0d, HuntTelegraph.progressForTicks(24L, 20L), 1.0e-9d);

        for (HuntGroundAoE.LayoutPlan plan :
                List.of(
                        HuntGroundAoE.planCircle(6.0),
                        HuntGroundAoE.planCone(0.0, 1.0, 10.0, 40.0),
                        HuntGroundAoE.planLine(1.0, 0.0, 15.0, 2.0),
                        HuntGroundAoE.planDonut(6.5, 18.0))) {
            for (HuntGroundAoE.SlabSpec slab : plan.slabs()) {
                Transformation t0 = slab.transformationAt(0.0d);
                Transformation t1 = slab.transformationAt(1.0d);
                if (slab.chargeMode() == HuntGroundAoE.ChargeMode.NONE) {
                    assertEquals(t0.getScale(), t1.getScale());
                } else {
                    assertTrue(
                            t1.getScale().z > t0.getScale().z,
                            "Charge slab must expand from 0% to 100% for mode=" + slab.chargeMode());
                }
            }
        }
    }

    @Test
    void globalDisplayCapCleanupAndOrphanSweepWorkBulletproofly() {
        MockWorldHarness harness = new MockWorldHarness();
        Location origin = new Location(harness.world, 0.0, 64.0, 0.0);

        List<HuntGroundAoE.Zone> zones = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            zones.add(HuntGroundAoE.spawn(HuntGroundAoE.ZoneSpec.donut(origin, 6.5, 18.0)));
        }
        assertTrue(
                HuntGroundAoE.activeDisplayCount() <= HuntGroundAoE.MAX_GLOBAL_DISPLAYS,
                "Global active displays exceeded 160: " + HuntGroundAoE.activeDisplayCount());
        assertTrue(HuntGroundAoE.activeDisplayCount() > 0);

        // Verify display properties applied on every spawned BlockDisplay
        for (FakeDisplayState state : harness.displays) {
            assertFalse(state.persistent, "Telegraph display must be non-persistent");
            assertNotNull(state.brightness);
            assertEquals(15, state.brightness.getBlockLight());
            assertEquals(15, state.brightness.getSkyLight());
            assertEquals(0.0f, state.shadowRadius, 1.0e-5f);
            assertEquals(0.0f, state.shadowStrength, 1.0e-5f);
            assertEquals(HuntGroundAoE.VIEW_RANGE, state.viewRange, 1.0e-5f);
            assertTrue(state.pdc.containsKey(HuntGroundAoE.TELEGRAPH_DISPLAY_KEY));
        }

        // Progress updates clamp and update charge displays
        HuntGroundAoE.Zone first = zones.get(0);
        first.updateProgress(0.65d);
        assertEquals(0.65d, first.lastProgress(), 1.0e-9d);
        first.updateProgress(5.0d);
        assertEquals(1.0d, first.lastProgress(), 1.0e-9d);

        // Create an orphaned tagged telegraph display and an untagged unrelated display
        FakeDisplayState orphanTelegraph = harness.createStandaloneDisplay(HuntGroundAoE.TELEGRAPH_DISPLAY_KEY);
        FakeDisplayState unrelated = harness.createStandaloneDisplay(null);
        FakeDisplayState activeDisplay = harness.displays.get(0);

        int swept = HuntGroundAoE.sweepOrphanDisplays(List.of(orphanTelegraph.proxy, unrelated.proxy, activeDisplay.proxy));
        assertEquals(1, swept);
        assertTrue(orphanTelegraph.removed.get(), "Orphan telegraph display must be swept");
        assertFalse(unrelated.removed.get(), "Untagged display must not be swept");
        assertFalse(activeDisplay.removed.get(), "Active live telegraph display must not be swept");

        // Close one zone and verify its displays are removed
        int beforeClose = HuntGroundAoE.activeDisplayCount();
        int firstCount = first.displayCount();
        first.close();
        first.close(); // idempotent
        assertTrue(first.isClosed());
        assertEquals(0, first.displayCount());
        assertEquals(beforeClose - firstCount, HuntGroundAoE.activeDisplayCount());

        // clearAll removes everything
        HuntGroundAoE.clearAll();
        assertEquals(0, HuntGroundAoE.activeZoneCount());
        assertEquals(0, HuntGroundAoE.activeDisplayCount());
        for (FakeDisplayState state : harness.displays) {
            assertTrue(state.removed.get(), "All spawned displays must be removed on clearAll");
        }
    }

    @Test
    void nullOrThrowingWorldSpawnGracefullyNoOpsWithoutThrowing() {
        Location nullWorldLoc = new Location(null, 0.0, 64.0, 0.0);
        HuntGroundAoE.Zone nullZone = HuntGroundAoE.spawn(HuntGroundAoE.ZoneSpec.circle(nullWorldLoc, 5.0));
        assertEquals(0, nullZone.displayCount());
        assertDoesNotThrow(() -> nullZone.updateProgress(0.5));
        assertDoesNotThrow(nullZone::close);

        World throwingWorld =
                (World) Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) -> {
                            if ("spawn".equals(method.getName())) {
                                throw new UnsupportedOperationException("mock spawn failure");
                            }
                            return defaultReturn(method.getReturnType());
                        });
        Location badLoc = new Location(throwingWorld, 5.0, 64.0, 5.0);
        HuntGroundAoE.Zone fallbackZone = assertDoesNotThrow(() -> HuntGroundAoE.spawn(HuntGroundAoE.ZoneSpec.line(badLoc, 1.0, 0.0, 12.0, 2.0)));
        assertEquals(0, fallbackZone.displayCount());
        assertDoesNotThrow(() -> fallbackZone.updateProgress(1.0));
        assertDoesNotThrow(fallbackZone::close);
    }

    @Test
    void huntFxLifetimeClampOrphanSweepAndCameraSafeParticleRuleHold() {
        assertEquals(HuntFx.MIN_VFX_TICKS, HuntFx.clampVfxLifetimeTicks(1));
        assertEquals(HuntFx.MIN_VFX_TICKS, HuntFx.clampVfxLifetimeTicks(-5));
        assertEquals(14, HuntFx.clampVfxLifetimeTicks(14));
        assertEquals(HuntFx.MAX_VFX_TICKS, HuntFx.clampVfxLifetimeTicks(60));

        MockWorldHarness harness = new MockWorldHarness();
        FakeDisplayState orphanVfx = harness.createStandaloneDisplay(HuntFx.VFX_DISPLAY_KEY);
        FakeDisplayState unrelated = harness.createStandaloneDisplay(null);
        int swept = HuntFx.sweepOrphanDisplays(List.of(orphanVfx.proxy, unrelated.proxy));
        assertEquals(1, swept);
        assertTrue(orphanVfx.removed.get());
        assertFalse(unrelated.removed.get());

        // Verify camera visibility rule: impact & infernoNovaImpact & cryoImpact never spawn EXPLOSION_EMITTER
        // and never emit dense FLAME/SNOWFLAKE clouds in player eye-level band [y+1.3 .. y+1.9].
        Location origin = new Location(harness.world, 0.0, 64.0, 0.0);
        HuntFx.impact(origin, 8.0, true);
        HuntFx.infernoNovaImpact(origin, 7.0, 12.0);
        HuntFx.cryoImpact(origin, 6.0);
        assertFalse(harness.spawnedParticles.isEmpty());
        for (ParticleRecord rec : harness.spawnedParticles) {
            assertFalse(
                    rec.particle == Particle.EXPLOSION_EMITTER,
                    "EXPLOSION_EMITTER blinds player camera and must never be used");
            double relY = rec.y - 64.0;
            boolean eyeLevel = relY >= 1.3 && relY <= 1.9;
            if (eyeLevel) {
                assertFalse(
                        rec.particle == Particle.FLAME || rec.particle == Particle.SNOWFLAKE,
                        "Blinding particle " + rec.particle + " spawned at eye level y+" + relY);
            }
        }
    }

    private static Matrix4f matrixOf(Transformation t) {
        return new Matrix4f()
                .translation(t.getTranslation())
                .rotate(t.getLeftRotation())
                .scale(t.getScale())
                .rotate(t.getRightRotation());
    }

    private record ParticleRecord(Particle particle, double y, int count) {}

    private static final class FakeDisplayState {
        final UUID uuid = UUID.randomUUID();
        final Map<NamespacedKey, Object> pdc = new HashMap<>();
        final AtomicBoolean removed = new AtomicBoolean(false);
        final AtomicInteger transformUpdates = new AtomicInteger(0);
        boolean persistent = true;
        Display.Brightness brightness;
        float shadowRadius = 1.0f;
        float shadowStrength = 1.0f;
        float viewRange = 1.0f;
        BlockDisplay proxy;
    }

    private static final class MockWorldHarness {
        final List<FakeDisplayState> displays = new ArrayList<>();
        final List<ParticleRecord> spawnedParticles = new ArrayList<>();
        final World world;

        MockWorldHarness() {
            this.world =
                    (World) Proxy.newProxyInstance(
                            World.class.getClassLoader(),
                            new Class<?>[] {World.class},
                            (proxy, method, args) -> {
                                String name = method.getName();
                                if ("equals".equals(name)) {
                                    return proxy == args[0];
                                }
                                if ("hashCode".equals(name)) {
                                    return System.identityHashCode(proxy);
                                }
                                if ("spawn".equals(name) && args != null && args.length >= 2 && args[1] == BlockDisplay.class) {
                                    FakeDisplayState state = createDisplayProxy();
                                    displays.add(state);
                                    if (args.length >= 3 && args[2] instanceof Consumer<?> consumer) {
                                        @SuppressWarnings("unchecked")
                                        Consumer<BlockDisplay> c = (Consumer<BlockDisplay>) consumer;
                                        c.accept(state.proxy);
                                    }
                                    return state.proxy;
                                }
                                if ("spawnParticle".equals(name) && args != null && args.length >= 4 && args[0] instanceof Particle p) {
                                    double y = 0.0;
                                    int count = 1;
                                    if (args[1] instanceof Location loc) {
                                        y = loc.getY();
                                        if (args.length >= 3 && args[2] instanceof Integer n) {
                                            count = n;
                                        }
                                    } else if (args[2] instanceof Number ny) {
                                        y = ny.doubleValue();
                                        if (args.length >= 5 && args[4] instanceof Integer n) {
                                            count = n;
                                        }
                                    }
                                    spawnedParticles.add(new ParticleRecord(p, y, count));
                                    return null;
                                }
                                if ("getEntitiesByClass".equals(name) || "getEntities".equals(name)) {
                                    List<Entity> out = new ArrayList<>();
                                    for (FakeDisplayState d : displays) {
                                        if (!d.removed.get()) {
                                            out.add(d.proxy);
                                        }
                                    }
                                    return out;
                                }
                                return defaultReturn(method.getReturnType());
                            });
        }

        FakeDisplayState createStandaloneDisplay(NamespacedKey tagKey) {
            FakeDisplayState state = createDisplayProxy();
            if (tagKey != null) {
                state.pdc.put(tagKey, (byte) 1);
            }
            return state;
        }

        private FakeDisplayState createDisplayProxy() {
            FakeDisplayState state = new FakeDisplayState();
            PersistentDataContainer pdcProxy =
                    (PersistentDataContainer) Proxy.newProxyInstance(
                            PersistentDataContainer.class.getClassLoader(),
                            new Class<?>[] {PersistentDataContainer.class},
                            (p, m, a) -> {
                                String mn = m.getName();
                                if ("set".equals(mn) && a != null && a.length == 3 && a[0] instanceof NamespacedKey k) {
                                    state.pdc.put(k, a[2]);
                                    return null;
                                }
                                if ("has".equals(mn) && a != null && a.length >= 1 && a[0] instanceof NamespacedKey k) {
                                    return state.pdc.containsKey(k);
                                }
                                if ("get".equals(mn) && a != null && a.length >= 1 && a[0] instanceof NamespacedKey k) {
                                    return state.pdc.get(k);
                                }
                                return defaultReturn(m.getReturnType());
                            });
            state.proxy =
                    (BlockDisplay) Proxy.newProxyInstance(
                            BlockDisplay.class.getClassLoader(),
                            new Class<?>[] {BlockDisplay.class},
                            (p, m, a) -> {
                                String mn = m.getName();
                                return switch (mn) {
                                    case "equals" -> p == a[0];
                                    case "hashCode" -> System.identityHashCode(p);
                                    case "getUniqueId" -> state.uuid;
                                    case "getPersistentDataContainer" -> pdcProxy;
                                    case "isValid" -> !state.removed.get();
                                    case "remove" -> {
                                        state.removed.set(true);
                                        yield null;
                                    }
                                    case "setPersistent" -> {
                                        if (a != null && a.length == 1 && a[0] instanceof Boolean b) {
                                            state.persistent = b;
                                        }
                                        yield null;
                                    }
                                    case "setBrightness" -> {
                                        if (a != null && a.length == 1 && a[0] instanceof Display.Brightness b) {
                                            state.brightness = b;
                                        }
                                        yield null;
                                    }
                                    case "setShadowRadius" -> {
                                        if (a != null && a.length == 1 && a[0] instanceof Float f) {
                                            state.shadowRadius = f;
                                        }
                                        yield null;
                                    }
                                    case "setShadowStrength" -> {
                                        if (a != null && a.length == 1 && a[0] instanceof Float f) {
                                            state.shadowStrength = f;
                                        }
                                        yield null;
                                    }
                                    case "setViewRange" -> {
                                        if (a != null && a.length == 1 && a[0] instanceof Float f) {
                                            state.viewRange = f;
                                        }
                                        yield null;
                                    }
                                    case "setTransformation" -> {
                                        state.transformUpdates.incrementAndGet();
                                        yield null;
                                    }
                                    default -> defaultReturn(m.getReturnType());
                                };
                            });
            return state;
        }
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == double.class) {
            return 0.0d;
        }
        return null;
    }
}
