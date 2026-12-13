package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.PixelVfxMath;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.MeshQuad;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

final class PixelVfxDensityTest {
    @Test
    void filterParticlesForDensityRespectsBudgetsAndCameraProximityAttenuation() {
        List<ParticleSprite> far = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            far.add(new ParticleSprite(new Vec3f(10.0f, 64.0f, 10.0f), 0.12f, 0.0f, 0xCC38BDF8));
        }

        // FULL returns exact input list unchanged
        assertSame(far, PixelVfxMath.filterParticlesForDensity(far, VfxDensity.FULL, 0f, 64f, 0f));

        // CLEAN keeps ~45% and LOW keeps ~20% deterministically
        List<ParticleSprite> cleanFar =
                PixelVfxMath.filterParticlesForDensity(far, VfxDensity.CLEAN, 0f, 64f, 0f);
        List<ParticleSprite> lowFar =
                PixelVfxMath.filterParticlesForDensity(far, VfxDensity.LOW, 0f, 64f, 0f);
        assertEquals(45, cleanFar.size());
        assertEquals(20, lowFar.size());
        for (ParticleSprite p : cleanFar) {
            assertEquals(0xCC, (p.argb() >>> 24) & 0xFF);
        }

        // Camera proximity culling (< 1.10m) and smooth alpha attenuation (1.10m..2.30m)
        List<ParticleSprite> nearCam =
                List.of(
                        new ParticleSprite(new Vec3f(0.5f, 64.0f, 0.0f), 0.12f, 0f, 0xFF38BDF8), // 0.5m -> culled
                        new ParticleSprite(new Vec3f(1.2f, 64.0f, 0.0f), 0.12f, 0f, 0xFF38BDF8), // 1.2m -> faded
                        new ParticleSprite(new Vec3f(2.0f, 64.0f, 0.0f), 0.12f, 0f, 0xFF38BDF8), // 2.0m -> lightly faded
                        new ParticleSprite(new Vec3f(3.0f, 64.0f, 0.0f), 0.12f, 0f, 0xFF38BDF8)); // 3.0m -> full
        // Use a single-element list per distance check so stride always keeps index 0
        assertTrue(
                PixelVfxMath.filterParticlesForDensity(
                                List.of(nearCam.get(0)), VfxDensity.CLEAN, 0f, 64f, 0f)
                        .isEmpty());
        assertTrue(
                PixelVfxMath.filterParticlesForDensity(
                                List.of(nearCam.get(0)), VfxDensity.LOW, 0f, 64f, 0f)
                        .isEmpty());

        int alpha12 =
                (PixelVfxMath.filterParticlesForDensity(
                                        List.of(nearCam.get(1)), VfxDensity.CLEAN, 0f, 64f, 0f)
                                .get(0)
                                .argb()
                        >>> 24)
                        & 0xFF;
        int alpha20 =
                (PixelVfxMath.filterParticlesForDensity(
                                        List.of(nearCam.get(2)), VfxDensity.CLEAN, 0f, 64f, 0f)
                                .get(0)
                                .argb()
                        >>> 24)
                        & 0xFF;
        int alpha30 =
                (PixelVfxMath.filterParticlesForDensity(
                                        List.of(nearCam.get(3)), VfxDensity.CLEAN, 0f, 64f, 0f)
                                .get(0)
                                .argb()
                        & 0xFF000000)
                        >>> 24;
        assertTrue(alpha12 >= 40 && alpha12 < alpha20, "alpha12=" + alpha12);
        assertTrue(alpha20 < alpha30, "alpha20=" + alpha20 + " alpha30=" + alpha30);
        assertEquals(255, alpha30);
    }

    @Test
    void scaleMeshQuadsAlphaScalesAlphaCleanlyAndPreservesRgb() {
        MeshQuad q1 =
                new MeshQuad(
                        Vec3f.ZERO,
                        new Vec3f(1f, 0f, 0f),
                        new Vec3f(1f, 1f, 0f),
                        new Vec3f(0f, 1f, 0f),
                        0xC838BDF8,
                        false);
        List<MeshQuad> scaled = PixelVfxMath.scaleMeshQuadsAlpha(List.of(q1), 0.78f);
        assertEquals(1, scaled.size());
        assertEquals(0x38BDF8, scaled.get(0).argb() & 0x00FFFFFF);
        assertEquals(Math.round(0xC8 * 0.78f), (scaled.get(0).argb() >>> 24) & 0xFF);
        assertTrue(PixelVfxMath.scaleMeshQuadsAlpha(List.of(), 0.5f).isEmpty());
    }
}
