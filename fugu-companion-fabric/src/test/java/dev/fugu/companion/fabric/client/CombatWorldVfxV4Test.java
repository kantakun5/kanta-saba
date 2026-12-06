package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatActorMotionCodec;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.ActorMotionPacket;
import dev.fugu.companion.client.combat.CombatActorMotionCodec.TargetPoint;
import dev.fugu.companion.client.combat.CombatMotionCodec.MotionCommand;
import dev.fugu.companion.client.combat.motion.ActorMotionManager;
import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ImpactFlash;
import dev.fugu.companion.fabric.client.CombatMotionRuntime.WorldVfxSample;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import net.minecraft.client.Minecraft;
import org.junit.jupiter.api.Test;

class CombatWorldVfxV4Test {
    @Test
    void handleActorPacketWithFca1V2TargetsPopulatesWorldVfxSampleTargetPoints() {
        AtomicLong clockNanos = new AtomicLong(1_000_000_000L);
        ActorMotionManager actors = new ActorMotionManager(clockNanos::get);
        CombatStudioEngine studio = new CombatStudioEngine();
        CombatMotionRuntime runtime = new CombatMotionRuntime(actors, studio, () -> false);

        UUID actorId = UUID.randomUUID();
        List<TargetPoint> sentTargets =
                List.of(
                        new TargetPoint(12.5f, 64.25f, -8.75f),
                        new TargetPoint(15.0f, 65.0f, -5.5f),
                        new TargetPoint(18.25f, 64.0f, -3.0f));
        ActorMotionPacket encodedAndDecoded =
                CombatActorMotionCodec.decode(
                        CombatActorMotionCodec.encode(
                                ActorMotionPacket.playTargeted(
                                        actorId, "mage_chain_lightning", 1.0f, 3, sentTargets)));
        assertEquals(3, encodedAndDecoded.targets().size());

        runtime.handleActorPacket(null, "", encodedAndDecoded);
        WorldVfxSample sample = runtime.sampleWorldVfx(actorId, actorId);
        assertNotNull(sample);
        assertEquals("mage_chain_lightning", sample.clip().id());
        assertEquals(3, sample.targetPoints().size());
        assertEquals(12.5f, sample.targetPoints().get(0).x(), 1.0e-5f);
        assertEquals(64.25f, sample.targetPoints().get(0).y(), 1.0e-5f);
        assertEquals(-8.75f, sample.targetPoints().get(0).z(), 1.0e-5f);
        assertEquals(18.25f, sample.targetPoints().get(2).x(), 1.0e-5f);
        assertEquals(64.0f, sample.targetPoints().get(2).y(), 1.0e-5f);
        assertEquals(-3.0f, sample.targetPoints().get(2).z(), 1.0e-5f);

        // Verify 4-arg backward-compatible constructor defaults targetPoints & inHitstop
        WorldVfxSample compat =
                new WorldVfxSample(
                        sample.clip(), sample.currentFrame(), sample.frame(), sample.blendWeight());
        assertTrue(compat.targetPoints().isEmpty());
        assertFalse(compat.inHitstop());
    }

    @Test
    void localImpactFlashReturnsNonZeroOnHeavyHitboxAndHitstopAndZeroUnderReduceMotion() {
        AtomicLong clockNanos = new AtomicLong(5_000_000_000L);
        ActorMotionManager actors = new ActorMotionManager(clockNanos::get);
        CombatStudioEngine studio = new CombatStudioEngine();
        AtomicBoolean reduceMotion = new AtomicBoolean(false);
        CombatMotionRuntime runtime =
                new CombatMotionRuntime(actors, studio, reduceMotion::get);

        UUID localId = UUID.randomUUID();
        // Inactive & null client -> alpha == 0
        assertEquals(0f, runtime.localImpactFlash((Minecraft) null).alpha(), 1.0e-6f);
        assertEquals(0f, runtime.localImpactFlash(localId).alpha(), 1.0e-6f);

        // Synthetic heavy hitbox clip (frame 10..18, hitstopFrames=4) without hitstop freeze
        MotionTimeline heavyClip =
                new MotionTimeline(
                        1,
                        "warrior_heavy_test",
                        "HeavyTest",
                        "warrior",
                        60,
                        30,
                        "IRON_AXE",
                        List.of(0, 10, 20),
                        Map.of(),
                        List.of(),
                        List.of(),
                        List.of(
                                new HitboxEvent(
                                        "finisher_slam",
                                        10.0,
                                        18.0,
                                        "sphere",
                                        new Vec3f(0f, 1.0f, 2.0f),
                                        new Vec3f(2.4f, 2.4f, 2.4f),
                                        4)),
                        List.of(),
                        List.of(),
                        List.of());
        actors.play(localId, heavyClip, 1.0f, 0);

        // Advance 11 frames (inside first 3 frames of heavy hitbox)
        clockNanos.addAndGet(Math.round((11.0 / 60.0) * 1_000_000_000.0));
        ImpactFlash heavyFlash = runtime.localImpactFlash(localId);
        assertNotNull(heavyFlash);
        assertTrue(heavyFlash.alpha() > 0.005f, "Expected non-zero flash on heavy hitbox");
        assertTrue(heavyFlash.alpha() <= 0.18f, "Impact flash must stay clamped <= 0.18");

        // ReduceMotion must suppress impact flash completely
        reduceMotion.set(true);
        assertEquals(0f, runtime.localImpactFlash(localId).alpha(), 1.0e-6f);
        reduceMotion.set(false);

        // Explicit hitstop freeze also yields non-zero impact flash
        runtime.handleActorPacket(
                null, "", ActorMotionPacket.play(localId, "hunter_basic_3", 1.0f, 0));
        clockNanos.addAndGet(50_000_000L);
        runtime.handleActorPacket(null, "", ActorMotionPacket.hitstop(localId, 4));
        WorldVfxSample frozenSample = runtime.sampleWorldVfx(localId, localId);
        assertNotNull(frozenSample);
        assertTrue(frozenSample.inHitstop());
        ImpactFlash hitstopFlash = runtime.localImpactFlash(localId);
        assertTrue(hitstopFlash.alpha() > 0.005f, "Expected non-zero flash during hitstop");
        assertTrue(hitstopFlash.alpha() <= 0.18f);

        reduceMotion.set(true);
        assertEquals(0f, runtime.localImpactFlash(localId).alpha(), 1.0e-6f);
        reduceMotion.set(false);

        // Studio preview cut-in opening frame works even when Minecraft client is null
        studio.handleCommand(null, "", MotionCommand.studioOn(), CombatStudioEngine.NOOP_HOST);
        studio.handleCommand(
                null, "", MotionCommand.play("hunter_ult", 1.0f), CombatStudioEngine.NOOP_HOST);
        studio.handleCommand(null, "", MotionCommand.frame(6), CombatStudioEngine.NOOP_HOST);
        ImpactFlash studioFlash = runtime.localImpactFlash((Minecraft) null);
        assertTrue(studioFlash.alpha() <= 0.18f);
        reduceMotion.set(true);
        assertEquals(0f, runtime.localImpactFlash((Minecraft) null).alpha(), 1.0e-6f);
    }

    @Test
    void allFourVfxAtlasTexturesExistOnClasspathWithExpectedDimensions() throws Exception {
        assertAtlasPng("/assets/fugu-companion/textures/vfx/particle_atlas.png", 64, 64);
        assertAtlasPng("/assets/fugu-companion/textures/vfx/trail_atlas.png", 128, 128);
        assertAtlasPng("/assets/fugu-companion/textures/vfx/decal_atlas.png", 256, 256);
        assertAtlasPng("/assets/fugu-companion/textures/vfx/glow_halo.png", 64, 64);

        // Verify exact RGBA [255,255,255,255] center pixels (55..56, 39..40) at UV (0.875, 0.625) of tile 11 ORB
        try (InputStream in =
                CombatWorldVfxRenderer.class.getResourceAsStream(
                        "/assets/fugu-companion/textures/vfx/particle_atlas.png")) {
            assertNotNull(in);
            BufferedImage img = ImageIO.read(in);
            assertNotNull(img);
            for (int y = 39; y <= 40; y++) {
                for (int x = 55; x <= 56; x++) {
                    int argb = img.getRGB(x, y);
                    int a = (argb >>> 24) & 0xFF;
                    int r = (argb >>> 16) & 0xFF;
                    int g = (argb >>> 8) & 0xFF;
                    int b = argb & 0xFF;
                    assertEquals(255, a, "Tile 11 ORB center alpha at (" + x + "," + y + ")");
                    assertEquals(255, r, "Tile 11 ORB center red at (" + x + "," + y + ")");
                    assertEquals(255, g, "Tile 11 ORB center green at (" + x + "," + y + ")");
                    assertEquals(255, b, "Tile 11 ORB center blue at (" + x + "," + y + ")");
                }
            }
        }
    }

    @Test
    void rendererConstantsAndOverlayFlashGuardsAreIntact() {
        assertNotNull(CombatWorldVfxRenderer.TRAIL_TEX);
        assertNotNull(CombatWorldVfxRenderer.PARTICLE_TEX);
        assertEquals(
                "fugu-companion:textures/vfx/trail_atlas.png",
                CombatWorldVfxRenderer.TRAIL_ATLAS_TEX.toString());
        assertEquals(
                "fugu-companion:textures/vfx/particle_atlas.png",
                CombatWorldVfxRenderer.PARTICLE_ATLAS_TEX.toString());
        assertEquals(
                "fugu-companion:textures/vfx/decal_atlas.png",
                CombatWorldVfxRenderer.DECAL_ATLAS_TEX.toString());
        assertEquals(
                "fugu-companion:textures/vfx/glow_halo.png",
                CombatWorldVfxRenderer.GLOW_HALO_TEX.toString());
        assertEquals(128, CombatWorldVfxRenderer.MAX_FRAME_DECAL_QUADS);
        assertEquals(1024, CombatWorldVfxRenderer.MAX_FRAME_MESH_QUADS);
        assertEquals(96, CombatWorldVfxRenderer.MAX_FRAME_BLOOM_HALOS);
        assertEquals(18, CombatWorldVfxRenderer.MAX_FRAME_AFTERIMAGES);

        // Null graphics & reduceMotion no-op guards
        CombatStudioOverlay.renderImpactFlash(
                null, new ImpactFlash(0.16f, 0xF59E0B), 640, 360, false);
        CombatStudioOverlay.renderImpactFlash(null, ImpactFlash.NONE, 640, 360, true);
    }

    private static void assertAtlasPng(String resourcePath, int expectedW, int expectedH)
            throws Exception {
        try (InputStream in = CombatWorldVfxRenderer.class.getResourceAsStream(resourcePath)) {
            assertNotNull(in, "Missing atlas resource on classpath: " + resourcePath);
            BufferedImage img = ImageIO.read(in);
            assertNotNull(img, "Unreadable PNG resource: " + resourcePath);
            assertEquals(expectedW, img.getWidth(), resourcePath + " width");
            assertEquals(expectedH, img.getHeight(), resourcePath + " height");
        }
    }
}
