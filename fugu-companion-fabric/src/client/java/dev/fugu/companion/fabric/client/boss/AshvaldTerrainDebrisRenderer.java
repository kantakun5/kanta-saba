package dev.fugu.companion.fabric.client.boss;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.fugu.companion.client.boss.AshvaldTerrainDebrisMath.BlockFragment;
import dev.fugu.companion.client.boss.AshvaldTerrainDebrisMath.CraterDecal;
import dev.fugu.companion.client.boss.AshvaldTerrainDebrisMath.ParryCrossFlash;
import dev.fugu.companion.client.boss.AshvaldTerrainDebrisMath.SparkStreak;
import dev.fugu.companion.fabric.client.CombatWorldVfxRenderer;
import dev.fugu.companion.fabric.client.boss.AshvaldTextures.UvRect;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

/**
 * 144fps standard-RenderTypes renderer for Ashvald's physical terrain destruction VFX:
 * <ul>
 *   <li>Tumbling 3D 6-face {@link BlockFragment}s tinted with the real ground block color + molten
 *       core emissive edges.</li>
 *   <li>Velocity-aligned incandescent {@link SparkStreak} ribbons.</li>
 *   <li>Platinum + gold {@link ParryCrossFlash} star flare and expanding clang ring.</li>
 *   <li>Multi-layer scorched + incandescent radial-crack {@link CraterDecal}s.</li>
 * </ul>
 */
public final class AshvaldTerrainDebrisRenderer {
    private static final int FULLBRIGHT_LIGHT = 0x00F000F0;
    private static final int FALLBACK_GROUND_TINT = 0xFF6A625B;

    private static final Identifier WHITE_TEX = CombatWorldVfxRenderer.DECAL_ATLAS_TEX;
    // Pure-white texel centre in decal_atlas.png (matches AshvaldZoneRenderer).
    private static final float WHITE_U = 224.5f / 256.0f;
    private static final float WHITE_V = 160.5f / 256.0f;

    // Unit cube 6 faces (CCW outward winding): each row = 4 corners (x,y,z) + face normal (nx,ny,nz).
    private static final float[][] CUBE_FACES = {
        // +Y top
        {-1, 1, -1, -1, 1, 1, 1, 1, 1, 1, 1, -1, 0, 1, 0},
        // -Y bottom
        {-1, -1, 1, -1, -1, -1, 1, -1, -1, 1, -1, 1, 0, -1, 0},
        // +Z front
        {-1, -1, 1, 1, -1, 1, 1, 1, 1, -1, 1, 1, 0, 0, 1},
        // -Z back
        {1, -1, -1, -1, -1, -1, -1, 1, -1, 1, 1, -1, 0, 0, -1},
        // +X right
        {1, -1, 1, 1, -1, -1, 1, 1, -1, 1, 1, 1, 1, 0, 0},
        // -X left
        {-1, -1, -1, -1, -1, 1, -1, 1, 1, -1, 1, -1, -1, 0, 0},
    };

    private static final int PARRY_RING_SEGMENTS = 32;
    private static final int CRATER_DECAL_SEGMENTS = 16;

    private AshvaldTerrainDebrisRenderer() {}

    /**
     * Samples the representative ground block color beneath {@code (x, y, z)} so flying terrain
     * debris inherits the arena's actual floor material (grass, stone, deepslate, sand, basalt...).
     */
    public static int sampleGroundBlockTint(ClientLevel level, double x, double y, double z) {
        if (level == null || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return FALLBACK_GROUND_TINT;
        }
        int bx = (int) Math.floor(x);
        int by = (int) Math.floor(y - 0.15);
        int bz = (int) Math.floor(z);
        for (int dy = 0; dy <= 2; dy++) {
            BlockPos pos = new BlockPos(bx, by - dy, bz);
            BlockState state = level.getBlockState(pos);
            if (state == null || state.isAir()) {
                continue;
            }
            MapColor mapColor = state.getMapColor(level, pos);
            if (mapColor != null && mapColor != MapColor.NONE && mapColor.col != 0) {
                int rgb = mapColor.col & 0x00FFFFFF;
                int r = Math.min(255, ((rgb >>> 16) & 0xFF) + 18);
                int g = Math.min(255, ((rgb >>> 8) & 0xFF) + 18);
                int b = Math.min(255, (rgb & 0xFF) + 18);
                return 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        return FALLBACK_GROUND_TINT;
    }

    /**
     * Combines the sampled ground block tint with each fragment's per-chunk variation tint so
     * shattered terrain reflects the real floor while retaining chunky shading variety.
     */
    public static int combineTint(int groundArgb, int fragmentArgb) {
        int gr = (groundArgb >>> 16) & 0xFF;
        int gg = (groundArgb >>> 8) & 0xFF;
        int gb = groundArgb & 0xFF;
        int fr = (fragmentArgb >>> 16) & 0xFF;
        int fg = (fragmentArgb >>> 8) & 0xFF;
        int fb = fragmentArgb & 0xFF;
        float lum = (0.299f * fr + 0.587f * fg + 0.114f * fb) / 255.0f;
        float shade = 0.72f + lum * 0.65f;
        int r = Math.clamp(Math.round((gr * 0.78f + fr * 0.22f) * shade), 0, 255);
        int g = Math.clamp(Math.round((gg * 0.78f + fg * 0.22f) * shade), 0, 255);
        int b = Math.clamp(Math.round((gb * 0.78f + fb * 0.22f) * shade), 0, 255);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** Submits all live terrain debris, crater decals, spark streaks, and parry flash into MC. */
    public static void render(
            SubmitNodeCollector collector,
            PoseStack poseStack,
            List<BlockFragment> fragments,
            List<SparkStreak> sparks,
            List<CraterDecal> decals,
            ParryCrossFlash crossFlash,
            double camX,
            double camY,
            double camZ,
            int packedLight,
            int groundBlockTint,
            long nowMs) {
        if (collector == null) {
            return;
        }
        PoseStack stack = poseStack != null ? poseStack : new PoseStack();

        // 1. Multi-layer crater scorch & radial molten crack decals.
        if (decals != null && !decals.isEmpty()) {
            collector.submitCustomGeometry(
                    stack,
                    RenderTypes.entityTranslucent(AshvaldTextures.ARMOR_TEX_ID),
                    (pose, vc) -> emitCraterDecalsBase(pose, vc, decals, camX, camY, camZ, nowMs));
            collector.submitCustomGeometry(
                    stack,
                    RenderTypes.eyes(WHITE_TEX),
                    (pose, vc) -> emitCraterCracksEmissive(pose, vc, decals, camX, camY, camZ, nowMs));
        }

        // 2. Tumbling 3D 6-face terrain block fragments (real floor color + molten core edges).
        if (fragments != null && !fragments.isEmpty()) {
            collector.submitCustomGeometry(
                    stack,
                    RenderTypes.entityCutout(AshvaldTextures.ARMOR_TEX_ID),
                    (pose, vc) ->
                            emitBlockFragments(
                                    pose, vc, fragments, camX, camY, camZ, packedLight, groundBlockTint, false));
            collector.submitCustomGeometry(
                    stack,
                    RenderTypes.eyes(AshvaldTextures.EMISSIVE_TEX_ID),
                    (pose, vc) ->
                            emitBlockFragments(
                                    pose, vc, fragments, camX, camY, camZ, FULLBRIGHT_LIGHT, groundBlockTint, true));
        }

        // 3. Velocity-aligned spark streaks & platinum/gold parry cross flash.
        boolean hasSparks = sparks != null && !sparks.isEmpty();
        boolean hasFlash = crossFlash != null && crossFlash.alpha() > 0.01f;
        if (hasSparks || hasFlash) {
            collector.submitCustomGeometry(
                    stack,
                    RenderTypes.eyes(WHITE_TEX),
                    (pose, vc) -> {
                        if (hasSparks) {
                            emitSparkStreaks(pose, vc, sparks, camX, camY, camZ);
                        }
                        if (hasFlash) {
                            emitParryCrossFlash(pose, vc, crossFlash, camX, camY, camZ);
                        }
                    });
        }
    }

    /** Emits 6-face rotated 3D cubes for each active {@link BlockFragment}. */
    public static int emitBlockFragments(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<BlockFragment> fragments,
            double camX,
            double camY,
            double camZ,
            int packedLight,
            int groundBlockTint,
            boolean emissivePass) {
        if (pose == null || vc == null || fragments == null || fragments.isEmpty()) {
            return 0;
        }
        UvRect uv = AshvaldTextures.UV_ROCK_DEBRIS;
        int quads = 0;
        for (BlockFragment f : fragments) {
            float alpha = f.alpha();
            if (alpha <= 0.02f) {
                continue;
            }
            if (emissivePass && f.emissiveCore() <= 0.08f) {
                continue;
            }
            float half = f.halfSize();
            if (!Float.isFinite(half) || half <= 1e-4f) {
                continue;
            }
            float cx = (float) (f.x() - camX);
            float cy = (float) (f.y() - camY);
            float cz = (float) (f.z() - camZ);
            if (!Float.isFinite(cx) || !Float.isFinite(cy) || !Float.isFinite(cz)) {
                continue;
            }
            // Hard camera-proximity cull (4.5m) so flying stone shards never occlude the viewport.
            if (cx * cx + cy * cy + cz * cz < 20.25f) {
                continue;
            }

            // Build 3x3 rotation matrix from Euler (rx, ry, rz) in YXZ order.
            float sx = (float) Math.sin(f.rx());
            float cxr = (float) Math.cos(f.rx());
            float sy = (float) Math.sin(f.ry());
            float cyr = (float) Math.cos(f.ry());
            float sz = (float) Math.sin(f.rz());
            float czr = (float) Math.cos(f.rz());

            float r00 = cyr * czr + sy * sx * sz;
            float r01 = -cyr * sz + sy * sx * czr;
            float r02 = sy * cxr;
            float r10 = cxr * sz;
            float r11 = cxr * czr;
            float r12 = -sx;
            float r20 = -sy * czr + cyr * sx * sz;
            float r21 = sy * sz + cyr * sx * czr;
            float r22 = cyr * cxr;

            int baseTint = emissivePass ? 0xFFFFD8A8 : combineTint(groundBlockTint, f.argbTint());
            int baseR = (baseTint >>> 16) & 0xFF;
            int baseG = (baseTint >>> 8) & 0xFF;
            int baseB = baseTint & 0xFF;
            // Molten crater chunks (emissiveCore > 0.4) must read as red-hot
            // rock, not dark mud: warm the albedo tint toward hot basalt.
            if (!emissivePass && f.emissiveCore() > 0.4f) {
                float hotMix = Math.clamp((f.emissiveCore() - 0.4f) / 0.6f, 0.0f, 1.0f) * 0.55f;
                baseR = Math.clamp(Math.round(baseR * (1.0f - hotMix) + 198.0f * hotMix), 0, 255);
                baseG = Math.clamp(Math.round(baseG * (1.0f - hotMix) + 96.0f * hotMix), 0, 255);
                baseB = Math.clamp(Math.round(baseB * (1.0f - hotMix) + 44.0f * hotMix), 0, 255);
            }
            int vertA;
            if (emissivePass) {
                // V3.16: faint basalt-crack glow only (peak 95). Stronger
                // values stamp a solid orange cube under TRANSLUCENT eyes.
                float coreGlow = Math.clamp(f.emissiveCore(), 0.0f, 1.0f);
                float glowScale = 62.0f + Math.max(0.0f, coreGlow - 0.4f) * 55.0f;
                vertA = Math.clamp(Math.round(alpha * coreGlow * glowScale), 0, 95);
            } else {
                vertA = 255;
            }
            if (vertA <= 2) {
                continue;
            }
            // Irregular rubble proportions: deterministic per-fragment aspect
            // from life-stable fields (tint/half-size/lifetime/core). rx/ry
            // rotate every frame, so seeding from them would pulse the shape.
            int aspectSeed = f.argbTint();
            aspectSeed ^= Float.floatToRawIntBits(f.halfSize()) * 31;
            aspectSeed ^= Float.floatToRawIntBits(f.lifetimeSec()) * 17;
            aspectSeed ^= Float.floatToRawIntBits(f.emissiveCore()) * 131;
            aspectSeed ^= aspectSeed >>> 16;
            aspectSeed *= 0x7FEB352D;
            aspectSeed ^= aspectSeed >>> 15;
            aspectSeed *= 0x846CA68B;
            aspectSeed ^= aspectSeed >>> 16;
            int aspectSeedB = aspectSeed ^ (aspectSeed >>> 11);
            aspectSeedB *= 0x27D4EB2D;
            aspectSeedB ^= aspectSeedB >>> 15;
            float aspectH1 = (aspectSeed & 0xFFFF) / 65535.0f;
            float aspectH2 = ((aspectSeed >>> 16) & 0xFFFF) / 65535.0f;
            float aspectH3 = (aspectSeedB & 0xFFFF) / 65535.0f;
            float aspectX = 0.55f + 0.75f * aspectH1;
            float aspectZ = 0.55f + 0.75f * aspectH2;
            float aspectY = 0.55f + 0.45f * aspectH3; // Y kept thin: flat shards, not cubes
            // Volumetric lava rock chunk: chunky proportions + natural top chamfer (never flat spikes).
            float s = emissivePass ? half * 1.02f : half;
            float sxS = s * 0.72f * aspectX;
            float syS = s * 0.84f * aspectY;
            float szS = s * 0.64f * aspectZ;
            float topTaper = 0.58f + 0.30f * aspectH2; // per-shard wedge taper of the top face

            for (float[] face : CUBE_FACES) {
                float fnx = r00 * face[12] + r01 * face[13] + r02 * face[14];
                float fny = r10 * face[12] + r11 * face[13] + r12 * face[14];
                float fnz = r20 * face[12] + r21 * face[13] + r22 * face[14];

                int r;
                int g;
                int b;
                if (emissivePass) {
                    // Molten core glow toward lava orange (0xFFFF7A26), strongest on downward faces.
                    float core = Math.clamp(f.emissiveCore(), 0.0f, 1.0f);
                    float downShade = Math.clamp(0.5f - fny * 0.5f, 0.0f, 1.0f);
                    float lavaMix = Math.clamp(core * (0.45f + 0.55f * downShade), 0.0f, 1.0f);
                    if (core > 0.4f) {
                        lavaMix = Math.max(lavaMix, Math.clamp(0.25f + core * 0.55f, 0.0f, 1.0f));
                    }
                    r = Math.clamp(Math.round(baseR * (1.0f - lavaMix) + 255.0f * lavaMix), 0, 255);
                    g = Math.clamp(Math.round(baseG * (1.0f - lavaMix) + 122.0f * lavaMix), 0, 255);
                    b = Math.clamp(Math.round(baseB * (1.0f - lavaMix) + 38.0f * lavaMix), 0, 255);
                } else {
                    float dirShade = 0.68f + 0.42f * Math.clamp(fny * 0.5f + 0.5f, 0.0f, 1.0f);
                    r = Math.clamp(Math.round(baseR * dirShade), 0, 255);
                    g = Math.clamp(Math.round(baseG * dirShade), 0, 255);
                    b = Math.clamp(Math.round(baseB * dirShade), 0, 255);
                }

                float t0 = face[1] > 0.0f ? topTaper : 1.0f;
                float t1 = face[4] > 0.0f ? topTaper : 1.0f;
                float t2 = face[7] > 0.0f ? topTaper : 1.0f;
                float t3 = face[10] > 0.0f ? topTaper : 1.0f;
                float x0 = cx + r00 * (face[0] * t0 * sxS) + r01 * (face[1] * syS) + r02 * (face[2] * t0 * szS);
                float y0 = cy + r10 * (face[0] * t0 * sxS) + r11 * (face[1] * syS) + r12 * (face[2] * t0 * szS);
                float z0 = cz + r20 * (face[0] * t0 * sxS) + r21 * (face[1] * syS) + r22 * (face[2] * t0 * szS);
                float x1 = cx + r00 * (face[3] * t1 * sxS) + r01 * (face[4] * syS) + r02 * (face[5] * t1 * szS);
                float y1 = cy + r10 * (face[3] * t1 * sxS) + r11 * (face[4] * syS) + r12 * (face[5] * t1 * szS);
                float z1 = cz + r20 * (face[3] * t1 * sxS) + r21 * (face[4] * syS) + r22 * (face[5] * t1 * szS);
                float x2 = cx + r00 * (face[6] * t2 * sxS) + r01 * (face[7] * syS) + r02 * (face[8] * t2 * szS);
                float y2 = cy + r10 * (face[6] * t2 * sxS) + r11 * (face[7] * syS) + r12 * (face[8] * t2 * szS);
                float z2 = cz + r20 * (face[6] * t2 * sxS) + r21 * (face[7] * syS) + r22 * (face[8] * t2 * szS);
                float x3 = cx + r00 * (face[9] * t3 * sxS) + r01 * (face[10] * syS) + r02 * (face[11] * t3 * szS);
                float y3 = cy + r10 * (face[9] * t3 * sxS) + r11 * (face[10] * syS) + r12 * (face[11] * t3 * szS);
                float z3 = cz + r20 * (face[9] * t3 * sxS) + r21 * (face[10] * syS) + r22 * (face[11] * t3 * szS);

                emitVertex(pose, vc, x0, y0, z0, r, g, b, vertA, uv.u0(), uv.v0(), fnx, fny, fnz, packedLight);
                emitVertex(pose, vc, x1, y1, z1, r, g, b, vertA, uv.u1(), uv.v0(), fnx, fny, fnz, packedLight);
                emitVertex(pose, vc, x2, y2, z2, r, g, b, vertA, uv.u1(), uv.v1(), fnx, fny, fnz, packedLight);
                emitVertex(pose, vc, x3, y3, z3, r, g, b, vertA, uv.u0(), uv.v1(), fnx, fny, fnz, packedLight);
                quads++;
            }
        }
        return quads;
    }

    /** Emits velocity-aligned incandescent spark streak ribbons (white-hot head tapering to molten tail). */
    public static int emitSparkStreaks(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<SparkStreak> sparks,
            double camX,
            double camY,
            double camZ) {
        if (pose == null || vc == null || sparks == null || sparks.isEmpty()) {
            return 0;
        }
        int quads = 0;
        for (SparkStreak s : sparks) {
            // V3.18 finite guard: a single NaN/Inf spark must never poison
            // the whole streak batch (or stamp a full-screen strip).
            if (!Double.isFinite(s.x()) || !Double.isFinite(s.y()) || !Double.isFinite(s.z())
                    || !Double.isFinite(s.tailX()) || !Double.isFinite(s.tailY()) || !Double.isFinite(s.tailZ())
                    || !Float.isFinite(s.width())) {
                continue;
            }
            float alpha = s.alpha();
            if (!Float.isFinite(alpha) || alpha <= 0.02f) {
                continue;
            }
            float hx = (float) (s.x() - camX);
            float hy = (float) (s.y() - camY);
            float hz = (float) (s.z() - camZ);
            float tx = (float) (s.tailX() - camX);
            float ty = (float) (s.tailY() - camY);
            float tz = (float) (s.tailZ() - camZ);

            float dx = hx - tx;
            float dy = hy - ty;
            float dz = hz - tz;
            float dLenSq = dx * dx + dy * dy + dz * dz;
            if (dLenSq < 1e-6f) {
                continue;
            }
            float invD = 1.0f / (float) Math.sqrt(dLenSq);
            dx *= invD;
            dy *= invD;
            dz *= invD;

            // Camera-facing ribbon axis = normalize(streakDir x viewToCam).
            float mx = (hx + tx) * 0.5f;
            float my = (hy + ty) * 0.5f;
            float mz = (hz + tz) * 0.5f;
            // Near-camera cull (1.8m): a streak crossing the lens reads as a
            // giant paper strip, so drop it instead of tapering it down.
            if (mx * mx + my * my + mz * mz < 3.24f) {
                continue;
            }
            float sx = dy * (-mz) - dz * (-my);
            float sy = dz * (-mx) - dx * (-mz);
            float sz = dx * (-my) - dy * (-mx);
            float sLenSq = sx * sx + sy * sy + sz * sz;
            if (sLenSq < 1e-8f) {
                sx = 0.0f;
                sy = 1.0f;
                sz = 0.0f;
            } else {
                float invS = 1.0f / (float) Math.sqrt(sLenSq);
                sx *= invS;
                sy *= invS;
                sz *= invS;
            }

            // V3.18 extreme needle: head half-width hard-capped at 0.015m
            // (spawn widths are now 0.006..0.014m) with a fixed 0.001m
            // point tail at alpha 0, so a spark can physically never render
            // as a wedge / paper slip (TRANSLUCENT). Head alpha runs the
            // full 255 so the white-hot core stays razor sharp.
            float hwHead = Math.clamp(s.width(), 0.005f, 0.015f);
            float hwTail = 0.001f;

            int headR = (s.argbCore() >>> 16) & 0xFF;
            int headG = (s.argbCore() >>> 8) & 0xFF;
            int headB = s.argbCore() & 0xFF;
            int headA = Math.clamp(Math.round(alpha * 255.0f), 0, 255);

            int tailR = (s.argbTail() >>> 16) & 0xFF;
            int tailG = (s.argbTail() >>> 8) & 0xFF;
            int tailB = s.argbTail() & 0xFF;
            int tailA = 0;

            emitQuadFacingCamera(
                    pose, vc,
                    hx - sx * hwHead, hy - sy * hwHead, hz - sz * hwHead, headR, headG, headB, headA,
                    hx + sx * hwHead, hy + sy * hwHead, hz + sz * hwHead, headR, headG, headB, headA,
                    tx + sx * hwTail, ty + sy * hwTail, tz + sz * hwTail, tailR, tailG, tailB, tailA,
                    tx - sx * hwTail, ty - sy * hwTail, tz - sz * hwTail, tailR, tailG, tailB, tailA);
            quads++;
        }
        return quads;
    }

    /** Emits a huge platinum + gold cross star flare and expanding clang ring for a parry impact. */
    public static int emitParryCrossFlash(
            PoseStack.Pose pose,
            VertexConsumer vc,
            ParryCrossFlash flash,
            double camX,
            double camY,
            double camZ) {
        if (pose == null || vc == null || flash == null) {
            return 0;
        }
        // V3.18 finite guard: reject NaN/Inf flashes outright.
        if (!Double.isFinite(flash.x()) || !Double.isFinite(flash.y()) || !Double.isFinite(flash.z())
                || !Float.isFinite(flash.size())) {
            return 0;
        }
        float alpha = flash.alpha();
        if (alpha <= 0.01f) {
            return 0;
        }
        float cx = (float) (flash.x() - camX);
        float cy = (float) (flash.y() - camY);
        float cz = (float) (flash.z() - camZ);
        float distSq = cx * cx + cy * cy + cz * cz;
        if (distSq < 1e-4f) {
            return 0;
        }
        float invDist = 1.0f / (float) Math.sqrt(distSq);
        float vx = -cx * invDist;
        float vy = -cy * invDist;
        float vz = -cz * invDist;

        // Orthonormal camera-facing right (rx,ry,rz) and up (ux,uy,uz) basis.
        float rx = -vz;
        float ry = 0.0f;
        float rz = vx;
        float rLenSq = rx * rx + rz * rz;
        if (rLenSq < 1e-6f) {
            rx = 1.0f;
            ry = 0.0f;
            rz = 0.0f;
        } else {
            float invR = 1.0f / (float) Math.sqrt(rLenSq);
            rx *= invR;
            rz *= invR;
        }
        float ux = vy * rz - vz * ry;
        float uy = vz * rx - vx * rz;
        float uz = vx * ry - vy * rx;

        float progress =
                flash.lifetimeSec() > 0.0f
                        ? Math.clamp(flash.ageSec() / flash.lifetimeSec(), 0.0f, 1.0f)
                        : 0.0f;
        float size = Math.max(0.5f, flash.size()) * (0.90f + 0.75f * progress);
        // V3.18: centre alpha 255 (tips fade to 0 in emitFlareArm) -- a
        // blinding pure-white platinum core inside a bright gold halo, so a
        // parry / punish hit detonates at a glance.
        int coreA = Math.clamp(Math.round(alpha * 255.0f), 0, 255);
        int goldA = Math.clamp(Math.round(alpha * 255.0f), 0, 255);
        int quads = 0;

        // V3.18 arms: half-thickness pinned independently of the expanding
        // length (outer 0.095m / inner 0.045m), so the cross stays a sharp
        // platinum-gold glint instead of fat paper triangles.
        float thickOuter = 0.095f;
        float thickDiag = 0.055f;
        float thickInner = 0.045f;

        // Primary golden outer cross (horizontal + vertical), 255,224,118.
        quads += emitFlareArm(pose, vc, cx, cy, cz, rx, ry, rz, ux, uy, uz, size * 1.45f, thickOuter, 255, 224, 118, goldA);
        quads += emitFlareArm(pose, vc, cx, cy, cz, ux, uy, uz, rx, ry, rz, size * 1.15f, thickOuter, 255, 224, 118, goldA);

        // Secondary diagonal gold rays (45 deg).
        float d1x = (rx + ux) * 0.7071f;
        float d1y = (ry + uy) * 0.7071f;
        float d1z = (rz + uz) * 0.7071f;
        float d2x = (rx - ux) * 0.7071f;
        float d2y = (ry - uy) * 0.7071f;
        float d2z = (rz - uz) * 0.7071f;
        int diagA = Math.clamp(Math.round(alpha * 165.0f), 0, 255);
        quads += emitFlareArm(pose, vc, cx, cy, cz, d1x, d1y, d1z, d2x, d2y, d2z, size * 0.80f, thickDiag, 255, 224, 118, diagA);
        quads += emitFlareArm(pose, vc, cx, cy, cz, d2x, d2y, d2z, d1x, d1y, d1z, size * 0.80f, thickDiag, 255, 224, 118, diagA);

        // Blinding pure-white platinum inner cross core (255,255,252).
        quads += emitFlareArm(pose, vc, cx, cy, cz, rx, ry, rz, ux, uy, uz, size * 0.95f, thickInner, 255, 255, 252, coreA);
        quads += emitFlareArm(pose, vc, cx, cy, cz, ux, uy, uz, rx, ry, rz, size * 0.78f, thickInner, 255, 255, 252, coreA);

        // Expanding platinum-gold parry clang ring.
        float rOuter = size * (0.28f + 0.95f * progress);
        float rInner = Math.max(0.02f, rOuter - size * 0.12f * (1.0f - 0.5f * progress));
        int ringA = Math.clamp(Math.round(alpha * 195.0f), 0, 255);
        for (int i = 0; i < PARRY_RING_SEGMENTS; i++) {
            double a0 = (2.0 * Math.PI * i) / PARRY_RING_SEGMENTS;
            double a1 = (2.0 * Math.PI * (i + 1)) / PARRY_RING_SEGMENTS;
            float c0 = (float) Math.cos(a0);
            float s0 = (float) Math.sin(a0);
            float c1 = (float) Math.cos(a1);
            float s1 = (float) Math.sin(a1);
            float ox0 = cx + (rx * c0 + ux * s0) * rOuter;
            float oy0 = cy + (ry * c0 + uy * s0) * rOuter;
            float oz0 = cz + (rz * c0 + uz * s0) * rOuter;
            float ox1 = cx + (rx * c1 + ux * s1) * rOuter;
            float oy1 = cy + (ry * c1 + uy * s1) * rOuter;
            float oz1 = cz + (rz * c1 + uz * s1) * rOuter;
            float ix1 = cx + (rx * c1 + ux * s1) * rInner;
            float iy1 = cy + (ry * c1 + uy * s1) * rInner;
            float iz1 = cz + (rz * c1 + uz * s1) * rInner;
            float ix0 = cx + (rx * c0 + ux * s0) * rInner;
            float iy0 = cy + (ry * c0 + uy * s0) * rInner;
            float iz0 = cz + (rz * c0 + uz * s0) * rInner;
            emitQuadFacingCamera(
                    pose, vc,
                    ix0, iy0, iz0, 255, 255, 252, ringA,
                    ix1, iy1, iz1, 255, 255, 252, ringA,
                    ox1, oy1, oz1, 255, 224, 118, 0,
                    ox0, oy0, oz0, 255, 224, 118, 0);
            quads++;
        }
        return quads;
    }

    private static int emitFlareArm(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float cx,
            float cy,
            float cz,
            float ax,
            float ay,
            float az,
            float px,
            float py,
            float pz,
            float halfLen,
            float halfThick,
            int r,
            int g,
            int b,
            int centerA) {
        // Two diamond halves meeting at the hot centre, fading smoothly to alpha=0 at each tip.
        float lx = cx - ax * halfLen;
        float ly = cy - ay * halfLen;
        float lz = cz - az * halfLen;
        float rxp = cx + ax * halfLen;
        float ryp = cy + ay * halfLen;
        float rzp = cz + az * halfLen;
        float tx = cx + px * halfThick;
        float ty = cy + py * halfThick;
        float tz = cz + pz * halfThick;
        float bx = cx - px * halfThick;
        float by = cy - py * halfThick;
        float bz = cz - pz * halfThick;

        emitQuadFacingCamera(
                pose, vc,
                cx, cy, cz, r, g, b, centerA,
                tx, ty, tz, r, g, b, centerA / 2,
                rxp, ryp, rzp, r, g, b, 0,
                bx, by, bz, r, g, b, centerA / 2);
        emitQuadFacingCamera(
                pose, vc,
                cx, cy, cz, r, g, b, centerA,
                bx, by, bz, r, g, b, centerA / 2,
                lx, ly, lz, r, g, b, 0,
                tx, ty, tz, r, g, b, centerA / 2);
        return 2;
    }

    /**
     * Emits dark scorched ground crater base decals as a 16-segment radial disc fading smoothly
     * from the centre (alpha*195) through a mid ring at 0.58*rad (alpha*120) to alpha=0 at the
     * rim (1.0*rad), so no square quad edge is visible on the stone floor.
     */
    public static int emitCraterDecalsBase(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<CraterDecal> decals,
            double camX,
            double camY,
            double camZ,
            long nowMs) {
        if (pose == null || vc == null || decals == null || decals.isEmpty()) {
            return 0;
        }
        UvRect uv = AshvaldTextures.UV_FISSURE_DECAL;
        int quads = 0;
        for (CraterDecal d : decals) {
            float alpha = d.alphaAt(nowMs);
            if (alpha <= 0.01f) {
                continue;
            }
            int centerA = Math.clamp(Math.round(alpha * 195.0f), 0, 255);
            int midA = Math.clamp(Math.round(alpha * 120.0f), 0, 255);
            if (centerA <= 2) {
                continue;
            }
            float rad = d.radius();
            if (!Float.isFinite(rad) || rad <= 0.0f) {
                continue;
            }
            float cx = (float) (d.x() - camX);
            float cy = (float) (d.y() - camY);
            float cz = (float) (d.z() - camZ);
            // V3.17: deep charcoal scorch base (26, 20, 18). The old pale
            // peach-brown tint floated on bright stone-brick floors; molten
            // glow still comes from the separate emissive crack pass.
            int r = 26;
            int g = 20;
            int b = 18;

            float centerU = (uv.u0() + uv.u1()) * 0.5f;
            float centerV = (uv.v0() + uv.v1()) * 0.5f;
            float midRad = rad * 0.58f;
            float du = uv.u1() - uv.u0();
            float dv = uv.v1() - uv.v0();
            for (int i = 0; i < CRATER_DECAL_SEGMENTS; i++) {
                double a0 = (2.0 * Math.PI * i) / CRATER_DECAL_SEGMENTS;
                double a1 = (2.0 * Math.PI * (i + 1)) / CRATER_DECAL_SEGMENTS;
                float c0 = (float) Math.cos(a0);
                float s0 = (float) Math.sin(a0);
                float c1 = (float) Math.cos(a1);
                float s1 = (float) Math.sin(a1);

                float mx0 = cx + c0 * midRad;
                float mz0 = cz + s0 * midRad;
                float mx1 = cx + c1 * midRad;
                float mz1 = cz + s1 * midRad;
                float ox0 = cx + c0 * rad;
                float oz0 = cz + s0 * rad;
                float ox1 = cx + c1 * rad;
                float oz1 = cz + s1 * rad;

                float midU0 = uv.u0() + (c0 * 0.29f + 0.5f) * du;
                float midV0 = uv.v0() + (s0 * 0.29f + 0.5f) * dv;
                float midU1 = uv.u0() + (c1 * 0.29f + 0.5f) * du;
                float midV1 = uv.v0() + (s1 * 0.29f + 0.5f) * dv;
                float outerU0 = uv.u0() + (c0 * 0.5f + 0.5f) * du;
                float outerV0 = uv.v0() + (s0 * 0.5f + 0.5f) * dv;
                float outerU1 = uv.u0() + (c1 * 0.5f + 0.5f) * du;
                float outerV1 = uv.v0() + (s1 * 0.5f + 0.5f) * dv;

                // Inner degenerate fan quad (MC 26.2 QUADS: centre repeated, +Y winding):
                // centre -> mid1 -> mid0 -> centre.
                emitVertex(pose, vc, cx, cy, cz, r, g, b, centerA, centerU, centerV, 0, 1, 0, FULLBRIGHT_LIGHT);
                emitVertex(pose, vc, mx1, cy, mz1, r, g, b, midA, midU1, midV1, 0, 1, 0, FULLBRIGHT_LIGHT);
                emitVertex(pose, vc, mx0, cy, mz0, r, g, b, midA, midU0, midV0, 0, 1, 0, FULLBRIGHT_LIGHT);
                emitVertex(pose, vc, cx, cy, cz, r, g, b, centerA, centerU, centerV, 0, 1, 0, FULLBRIGHT_LIGHT);
                quads++;

                // Outer trapezoid quad fading to alpha=0 at the rim (+Y winding):
                // mid0 -> mid1 -> outer1 -> outer0.
                emitVertex(pose, vc, mx0, cy, mz0, r, g, b, midA, midU0, midV0, 0, 1, 0, FULLBRIGHT_LIGHT);
                emitVertex(pose, vc, mx1, cy, mz1, r, g, b, midA, midU1, midV1, 0, 1, 0, FULLBRIGHT_LIGHT);
                emitVertex(pose, vc, ox1, cy, oz1, r, g, b, 0, outerU1, outerV1, 0, 1, 0, FULLBRIGHT_LIGHT);
                emitVertex(pose, vc, ox0, cy, oz0, r, g, b, 0, outerU0, outerV0, 0, 1, 0, FULLBRIGHT_LIGHT);
                quads++;
            }
        }
        return quads;
    }

    /** Emits a soft 16-segment 2-ring radial volcanic ember core nested inside the crater. */
    public static int emitCraterCracksEmissive(
            PoseStack.Pose pose,
            VertexConsumer vc,
            List<CraterDecal> decals,
            double camX,
            double camY,
            double camZ,
            long nowMs) {
        if (pose == null || vc == null || decals == null || decals.isEmpty()) {
            return 0;
        }
        int quads = 0;
        for (CraterDecal d : decals) {
            float alpha = d.alphaAt(nowMs);
            if (alpha <= 0.01f) {
                continue;
            }
            float glowScale = d.molten() ? 1.0f : 0.45f;
            int coreA = Math.clamp(Math.round(alpha * glowScale * 135.0f), 0, 255);
            if (coreA <= 2) {
                continue;
            }
            int centerR = d.molten() ? 255 : 220;
            int centerG = d.molten() ? 128 : 74;
            int centerB = d.molten() ? 22 : 14;
            int midA = Math.clamp(Math.round(alpha * glowScale * 72.0f), 0, 255);
            int midR = d.molten() ? 228 : 190;
            int midG = d.molten() ? 42 : 38;
            int midB = d.molten() ? 6 : 8;

            float cx = (float) (d.x() - camX);
            float cy = (float) (d.y() - camY) + 0.007f;
            float cz = (float) (d.z() - camZ);
            float radius = d.radius();
            if (!Float.isFinite(radius) || radius <= 0.0f) {
                continue;
            }
            float rMid = radius * 0.30f;
            float rOut = radius * 0.56f;
            for (int i = 0; i < CRATER_DECAL_SEGMENTS; i++) {
                double a0 = (2.0 * Math.PI * i) / CRATER_DECAL_SEGMENTS;
                double a1 = (2.0 * Math.PI * (i + 1)) / CRATER_DECAL_SEGMENTS;
                float c0 = (float) Math.cos(a0);
                float s0 = (float) Math.sin(a0);
                float c1 = (float) Math.cos(a1);
                float s1 = (float) Math.sin(a1);
                float mx0 = cx + c0 * rMid;
                float mz0 = cz + s0 * rMid;
                float mx1 = cx + c1 * rMid;
                float mz1 = cz + s1 * rMid;
                float ox0 = cx + c0 * rOut;
                float oz0 = cz + s0 * rOut;
                float ox1 = cx + c1 * rOut;
                float oz1 = cz + s1 * rOut;

                // Inner degenerate fan quad (+Y winding): centre -> mid1 -> mid0 -> centre.
                emitVertex(pose, vc, cx, cy, cz, centerR, centerG, centerB, coreA, WHITE_U, WHITE_V, 0, 1, 0, FULLBRIGHT_LIGHT);
                emitVertex(pose, vc, mx1, cy, mz1, midR, midG, midB, midA, WHITE_U, WHITE_V, 0, 1, 0, FULLBRIGHT_LIGHT);
                emitVertex(pose, vc, mx0, cy, mz0, midR, midG, midB, midA, WHITE_U, WHITE_V, 0, 1, 0, FULLBRIGHT_LIGHT);
                emitVertex(pose, vc, cx, cy, cz, centerR, centerG, centerB, coreA, WHITE_U, WHITE_V, 0, 1, 0, FULLBRIGHT_LIGHT);
                quads++;

                // Outer trapezoid quad fading to alpha=0 at the rim (+Y winding):
                // mid0 -> mid1 -> out1 -> out0.
                emitVertex(pose, vc, mx0, cy, mz0, midR, midG, midB, midA, WHITE_U, WHITE_V, 0, 1, 0, FULLBRIGHT_LIGHT);
                emitVertex(pose, vc, mx1, cy, mz1, midR, midG, midB, midA, WHITE_U, WHITE_V, 0, 1, 0, FULLBRIGHT_LIGHT);
                emitVertex(pose, vc, ox1, cy, oz1, 180, 18, 4, 0, WHITE_U, WHITE_V, 0, 1, 0, FULLBRIGHT_LIGHT);
                emitVertex(pose, vc, ox0, cy, oz0, 180, 18, 4, 0, WHITE_U, WHITE_V, 0, 1, 0, FULLBRIGHT_LIGHT);
                quads++;
            }
        }
        return quads;
    }

    private static void emitQuadFacingCamera(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float x0, float y0, float z0, int r0, int g0, int b0, int a0,
            float x1, float y1, float z1, int r1, int g1, int b1, int a1,
            float x2, float y2, float z2, int r2, int g2, int b2, int a2,
            float x3, float y3, float z3, int r3, int g3, int b3, int a3) {
        float e1x = x1 - x0;
        float e1y = y1 - y0;
        float e1z = z1 - z0;
        float e2x = x2 - x0;
        float e2y = y2 - y0;
        float e2z = z2 - z0;
        float nx = e1y * e2z - e1z * e2y;
        float ny = e1z * e2x - e1x * e2z;
        float nz = e1x * e2y - e1y * e2x;
        float cx = 0.25f * (x0 + x1 + x2 + x3);
        float cy = 0.25f * (y0 + y1 + y2 + y3);
        float cz = 0.25f * (z0 + z1 + z2 + z3);
        float dot = nx * (-cx) + ny * (-cy) + nz * (-cz);
        float nLen = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        float fnx = 0.0f;
        float fny = 1.0f;
        float fnz = 0.0f;
        if (nLen > 1e-6f) {
            float inv = 1.0f / nLen;
            fnx = nx * inv;
            fny = ny * inv;
            fnz = nz * inv;
        }
        if (dot >= 0.0f) {
            emitVertex(pose, vc, x0, y0, z0, r0, g0, b0, a0, WHITE_U, WHITE_V, fnx, fny, fnz, FULLBRIGHT_LIGHT);
            emitVertex(pose, vc, x1, y1, z1, r1, g1, b1, a1, WHITE_U, WHITE_V, fnx, fny, fnz, FULLBRIGHT_LIGHT);
            emitVertex(pose, vc, x2, y2, z2, r2, g2, b2, a2, WHITE_U, WHITE_V, fnx, fny, fnz, FULLBRIGHT_LIGHT);
            emitVertex(pose, vc, x3, y3, z3, r3, g3, b3, a3, WHITE_U, WHITE_V, fnx, fny, fnz, FULLBRIGHT_LIGHT);
        } else {
            emitVertex(pose, vc, x0, y0, z0, r0, g0, b0, a0, WHITE_U, WHITE_V, -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
            emitVertex(pose, vc, x3, y3, z3, r3, g3, b3, a3, WHITE_U, WHITE_V, -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
            emitVertex(pose, vc, x2, y2, z2, r2, g2, b2, a2, WHITE_U, WHITE_V, -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
            emitVertex(pose, vc, x1, y1, z1, r1, g1, b1, a1, WHITE_U, WHITE_V, -fnx, -fny, -fnz, FULLBRIGHT_LIGHT);
        }
    }

    private static void emitVertex(
            PoseStack.Pose pose,
            VertexConsumer vc,
            float x,
            float y,
            float z,
            int r,
            int g,
            int b,
            int a,
            float u,
            float v,
            float nx,
            float ny,
            float nz,
            int packedLight) {
        vc.addVertex(pose, x, y, z)
                .setColor(r, g, b, a)
                .setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(packedLight)
                .setNormal(pose, nx, ny, nz);
    }
}
