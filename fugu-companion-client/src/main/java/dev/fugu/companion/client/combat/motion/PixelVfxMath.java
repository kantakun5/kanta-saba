package dev.fugu.companion.client.combat.motion;

import dev.fugu.companion.client.combat.CombatActorMotionCodec;
import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.ParticleEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.TrailEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Deterministic pure-Java 3D world-space VFX geometry builder (V4 AAA Engine) matching Web Studio
 * ({@code viewer3d.js} and {@code motion-eval.js}).
 */
public final class PixelVfxMath {
    public static final int REDUCE_MOTION_PARTICLE_CAP = 24;
    public static final int MAX_PARTICLES_PER_EMITTER = 120;
    public static final int MAX_TRAIL_QUADS_PER_ACTOR = 768;
    public static final int MAX_DECAL_QUADS_PER_ACTOR = 16;
    public static final int MAX_MESH_QUADS_PER_ACTOR = 256;
    public static final int MAX_BLOOM_HALOS_PER_ACTOR = 16;
    public static final double MAX_TARGET_DISTANCE = 32.0;

    public static final int DECAL_MAGIC_CIRCLE = 0;
    public static final int DECAL_CRACK_IMPACT = 1;
    public static final int DECAL_FROST_STAR = 2;
    public static final int DECAL_SANCTUM_SEAL = 3;

    private static final int NORMAL_CRESCENT_SEGMENTS = 24;
    private static final int REDUCED_CRESCENT_SEGMENTS = 12;
    private static final int NORMAL_THRUST_SEGMENTS = 12;
    private static final int REDUCED_THRUST_SEGMENTS = 6;
    private static final int NORMAL_ZIGZAG_SEGMENTS = 14;
    private static final int REDUCED_ZIGZAG_SEGMENTS = 8;
    private static final int NORMAL_HELIX_SEGMENTS = 36;
    private static final int REDUCED_HELIX_SEGMENTS = 18;
    private static final int NORMAL_DOME_LAT_SEGMENTS = 20;
    private static final int REDUCED_DOME_LAT_SEGMENTS = 10;
    private static final int NORMAL_DOME_ARCH_SEGMENTS = 8;
    private static final int REDUCED_DOME_ARCH_SEGMENTS = 4;
    private static final int NORMAL_GRID_PILLAR_SEGMENTS = 4;
    private static final int REDUCED_GRID_PILLAR_SEGMENTS = 2;
    private static final int NORMAL_GRID_RING_SEGMENTS = 24;
    private static final int REDUCED_GRID_RING_SEGMENTS = 12;
    private static final int NORMAL_GRID_NET_SEGMENTS = 6;
    private static final int REDUCED_GRID_NET_SEGMENTS = 3;
    private static final int NORMAL_RAIN_BARS = 5;
    private static final int REDUCED_RAIN_BARS = 3;
    private static final int NORMAL_RAIN_BAR_SEGMENTS = 6;
    private static final int REDUCED_RAIN_BAR_SEGMENTS = 3;
    private static final Vec3f DEFAULT_UP_DIR = new Vec3f(0f, 1f, 0f);

    private static final double CAM_CULL_DIST = 1.10;
    private static final double CAM_FADE_END_DIST = 2.30;
    private static final double CAM_MIN_ATTEN = 0.18;

    private PixelVfxMath() {}

    /**
     * Deterministically filters and camera-front-attenuates particles for the configured
     * {@link VfxDensity}.
     */
    public static List<ParticleSprite> filterParticlesForDensity(
            List<ParticleSprite> particles,
            VfxDensity density,
            float camX,
            float camY,
            float camZ) {
        if (particles == null || particles.isEmpty()) {
            return List.of();
        }
        if (density == null || density == VfxDensity.FULL) {
            return particles;
        }
        boolean finiteCam =
                Float.isFinite(camX) && Float.isFinite(camY) && Float.isFinite(camZ);
        double cullSq = CAM_CULL_DIST * CAM_CULL_DIST;
        double fadeEndSq = CAM_FADE_END_DIST * CAM_FADE_END_DIST;
        List<ParticleSprite> out = new ArrayList<>(particles.size());
        for (int i = 0; i < particles.size(); i++) {
            boolean keep =
                    density == VfxDensity.LOW
                            ? (i % 5 == 0)
                            : ((i * 9) % 20 < 9);
            if (!keep) {
                continue;
            }
            ParticleSprite p = particles.get(i);
            if (p == null) {
                continue;
            }
            if (!finiteCam) {
                out.add(p);
                continue;
            }
            double dx = p.worldPos().x() - camX;
            double dy = p.worldPos().y() - camY;
            double dz = p.worldPos().z() - camZ;
            double distSq = dx * dx + dy * dy + dz * dz;
            if (distSq < cullSq) {
                continue;
            }
            if (distSq < fadeEndSq) {
                double dist = Math.sqrt(distSq);
                double t = (dist - CAM_CULL_DIST) / (CAM_FADE_END_DIST - CAM_CULL_DIST);
                double atten = CAM_MIN_ATTEN + (1.0 - CAM_MIN_ATTEN) * clamp(t, 0.0, 1.0);
                int oldAlpha = (p.argb() >>> 24) & 0xFF;
                int newAlpha = Math.max(0, Math.min(255, (int) Math.round(oldAlpha * atten)));
                if (newAlpha <= 0) {
                    continue;
                }
                int newArgb = (newAlpha << 24) | (p.argb() & 0x00FFFFFF);
                out.add(
                        new ParticleSprite(
                                p.worldPos(),
                                p.size(),
                                p.rotRad(),
                                newArgb,
                                p.atlasIndex(),
                                p.stretch(),
                                p.velDir()));
            } else {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * Scales the ARGB alpha channel of every {@link MeshQuad} by {@code alphaScale} (clamped to
     * {@code [0, 1]}) so volumetric meshes stay crisp without obscuring the character.
     */
    public static List<MeshQuad> scaleMeshQuadsAlpha(List<MeshQuad> quads, float alphaScale) {
        if (quads == null || quads.isEmpty()) {
            return List.of();
        }
        float scale = Float.isFinite(alphaScale) ? Math.max(0.0f, Math.min(1.0f, alphaScale)) : 1.0f;
        if (Math.abs(scale - 1.0f) <= 1.0e-4f) {
            return quads;
        }
        List<MeshQuad> out = new ArrayList<>(quads.size());
        for (MeshQuad q : quads) {
            if (q == null) {
                continue;
            }
            int oldAlpha = (q.argb() >>> 24) & 0xFF;
            int newAlpha = Math.max(0, Math.min(255, Math.round(oldAlpha * scale)));
            int newArgb = (newAlpha << 24) | (q.argb() & 0x00FFFFFF);
            out.add(new MeshQuad(q.v0(), q.v1(), q.v2(), q.v3(), newArgb, q.additive()));
        }
        return out;
    }

    /** Four horizontal texture bands in {@code trail_atlas.png} (128x128, 4x 128x32). */
    public enum TrailTextureBand {
        SLASH(0, 0.6f),
        FLAME(1, 1.8f),
        LIGHTNING(2, 2.6f),
        ARCANE_HOLY(3, 1.2f);

        private final int bandIndex;
        private final float scrollRate;

        TrailTextureBand(int bandIndex, float scrollRate) {
            this.bandIndex = bandIndex;
            this.scrollRate = scrollRate;
        }

        public int bandIndex() {
            return bandIndex;
        }

        public float scrollRate() {
            return scrollRate;
        }

        public float v0() {
            return bandIndex * 0.25f;
        }

        public float v1() {
            return (bandIndex + 1) * 0.25f;
        }
    }

    public record TrailQuad(
            Vec3f v0,
            Vec3f v1,
            Vec3f v2,
            Vec3f v3,
            float u0,
            float v0Uv,
            float u1,
            float v1Uv,
            int argb,
            boolean additive,
            int argbEnd,
            int bandIndex) {
        public TrailQuad(
                Vec3f v0,
                Vec3f v1,
                Vec3f v2,
                Vec3f v3,
                float u0,
                float v0Uv,
                float u1,
                float v1Uv,
                int argb,
                boolean additive) {
            this(v0, v1, v2, v3, u0, v0Uv, u1, v1Uv, argb, additive, argb, 0);
        }
    }

    public record ParticleSprite(
            Vec3f worldPos,
            float size,
            float rotRad,
            int argb,
            int atlasIndex,
            float stretch,
            Vec3f velDir) {
        public ParticleSprite {
            worldPos = worldPos == null ? Vec3f.ZERO : worldPos;
            size = Float.isFinite(size) ? size : 0.09f;
            rotRad = Float.isFinite(rotRad) ? rotRad : 0f;
            atlasIndex = Math.max(0, Math.min(15, atlasIndex));
            stretch = Float.isFinite(stretch) && stretch > 0f ? stretch : 1.0f;
            velDir = velDir == null ? DEFAULT_UP_DIR : velDir;
        }

        public ParticleSprite(Vec3f worldPos, float size, float rotRad, int argb) {
            this(worldPos, size, rotRad, argb, 0, 1.0f, DEFAULT_UP_DIR);
        }
    }

    public record DecalQuad(
            Vec3f v0,
            Vec3f v1,
            Vec3f v2,
            Vec3f v3,
            float u0,
            float v0Uv,
            float u1,
            float v1Uv,
            int argb,
            boolean additive) {}

    public record MeshQuad(
            Vec3f v0, Vec3f v1, Vec3f v2, Vec3f v3, int argb, boolean additive) {}

    public record AfterimageGhost(
            EvaluatedFrame pose,
            float offsetX,
            float offsetY,
            float offsetZ,
            float alpha,
            int rgb) {}

    public record BloomHalo(Vec3f worldPos, float radius, int argb) {}

    public record ImpactFlash(float alpha, int rgb) {
        public static final ImpactFlash NONE = new ImpactFlash(0f, 0xFFFFFF);

        public ImpactFlash {
            alpha = Float.isFinite(alpha) ? Math.max(0f, Math.min(0.18f, alpha)) : 0f;
            rgb = rgb & 0xFFFFFF;
        }
    }

    private record TrailStyleSpec(
            int bodyRgb,
            int glowRgb,
            int bodyAlpha,
            int glowAlpha,
            float v0Uv,
            float v1Uv,
            float uScroll,
            int bandIndex) {}

    /** Deterministically infers the V4 trail texture band for a clip &amp; trail event. */
    public static TrailTextureBand inferTrailBand(MotionTimeline clip, TrailEvent tr) {
        String clipId = clip != null && clip.id() != null ? clip.id().toLowerCase(Locale.ROOT) : "";
        String job = clip != null && clip.job() != null ? clip.job().toLowerCase(Locale.ROOT) : "";
        String trId = tr != null && tr.id() != null ? tr.id().toLowerCase(Locale.ROOT) : "";
        String style = tr != null && tr.style() != null ? tr.style().toLowerCase(Locale.ROOT) : "crescent";
        String colorHex = tr != null && tr.color() != null ? tr.color().trim().toUpperCase(Locale.ROOT) : "";
        float arcDeg = tr != null ? tr.arcDeg() : 0f;
        String combined = clipId + " " + trId;

        if ("warrior_guard".equals(clipId)) {
            return TrailTextureBand.ARCANE_HOLY;
        }
        if (combined.contains("lightning")
                || ("thrust".equals(style) && arcDeg >= 180f)
                || ("hunter".equals(job)
                        && (clipId.contains("rapid")
                                || clipId.contains("net")
                                || clipId.contains("ult")
                                || trId.contains("rapid")
                                || trId.contains("net")
                                || "rain_bars".equals(style)))
                || ("mage".equals(job) && "rain_bars".equals(style))) {
            return TrailTextureBand.LIGHTNING;
        }
        if (combined.contains("fire")
                || combined.contains("flame")
                || combined.contains("blast")
                || combined.contains("whirlwind")
                || combined.contains("charge")
                || combined.contains("slam")
                || combined.contains("meteor")
                || "#F97316".equals(colorHex)
                || "#EF4444".equals(colorHex)
                || "#FB923C".equals(colorHex)) {
            return TrailTextureBand.FLAME;
        }
        if ("priest".equals(job)
                || "necromancer".equals(job)
                || (("mage".equals(job) || "priest".equals(job) || "necromancer".equals(job))
                        && ("dome".equals(style)
                                || "grid".equals(style)
                                || "helix".equals(style)))) {
            return TrailTextureBand.ARCANE_HOLY;
        }
        if (arcDeg >= 180f) {
            return TrailTextureBand.LIGHTNING;
        }
        return TrailTextureBand.SLASH;
    }

    /** Maps all 16 particle kinds 1:1 to {@code particle_atlas.png} 4x4 grid indices (0..15). */
    public static int atlasIndexForKind(String kind) {
        if (kind == null) {
            return 0;
        }
        return switch (kind.trim().toLowerCase(Locale.ROOT)) {
            case "pixel_spark" -> 0;
            case "pixel_cross" -> 1;
            case "pixel_slash" -> 2;
            case "pixel_ring" -> 3;
            case "pixel_arrows" -> 4;
            case "pixel_chains" -> 5;
            case "pixel_petals" -> 6;
            case "pixel_skulls" -> 7;
            case "pixel_runes" -> 8;
            case "pixel_shards" -> 9;
            case "pixel_trail_dust" -> 10;
            case "pixel_charge", "pixel_burst" -> 11;
            case "pixel_pillar" -> 12;
            case "pixel_vortex" -> 13;
            case "pixel_shockwave" -> 14;
            case "soft_glow" -> 15;
            default -> 0;
        };
    }

    /** Returns velocity-aligned stretch multiplier for each particle kind. */
    public static float stretchForKind(String kind) {
        if (kind == null) {
            return 1.0f;
        }
        return switch (kind.trim().toLowerCase(Locale.ROOT)) {
            case "pixel_arrows" -> 2.6f;
            case "pixel_spark", "pixel_pillar" -> 2.2f;
            case "pixel_shards", "pixel_chains" -> 1.8f;
            default -> 1.0f;
        };
    }

    /** Inverse of {@link #localToWorld}: converts world coordinates into actor-local coordinates. */
    public static Vec3f worldToLocal(
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            Vec3f worldPos) {
        double yawRad = Math.toRadians(Float.isFinite(bodyYawDeg) ? bodyYawDeg : 0.0);
        double cos = Math.cos(yawRad);
        double sin = Math.sin(yawRad);
        float ax = finiteOrZero(actorX);
        float ay = finiteOrZero(actorY);
        float az = finiteOrZero(actorZ);
        float wx = worldPos != null ? finiteOrZero(worldPos.x()) : ax;
        float wy = worldPos != null ? finiteOrZero(worldPos.y()) : ay;
        float wz = worldPos != null ? finiteOrZero(worldPos.z()) : az;
        double dx = wx - ax;
        double dy = wy - ay;
        double dz = wz - az;
        return new Vec3f(
                (float) (cos * dx + sin * dz),
                (float) dy,
                (float) (-sin * dx + cos * dz));
    }

    /**
     * Converts JSON-local actor coordinates {@code (lx, ly, lz)} into world coordinates around
     * {@code (actorX, actorY, actorZ)} using Minecraft {@code bodyYawDeg}:
     * {@code forward = (-sin(yaw), 0, cos(yaw))}, {@code left = (cos(yaw), 0, sin(yaw))},
     * {@code up = (0, 1, 0)}.
     */
    public static Vec3f localToWorld(
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            float lx,
            float ly,
            float lz) {
        double yawRad = Math.toRadians(Float.isFinite(bodyYawDeg) ? bodyYawDeg : 0.0);
        double cos = Math.cos(yawRad);
        double sin = Math.sin(yawRad);
        float ax = finiteOrZero(actorX);
        float ay = finiteOrZero(actorY);
        float az = finiteOrZero(actorZ);
        float x = finiteOrZero(lx);
        float y = finiteOrZero(ly);
        float z = finiteOrZero(lz);
        float wx = (float) (ax + cos * x - sin * z);
        float wy = ay + y;
        float wz = (float) (az + sin * x + cos * z);
        return new Vec3f(wx, wy, wz);
    }

    /**
     * Generates dual-layer pixelated trail quads (outer colored body {@code additive=false} +
     * bright inner glow core {@code additive=true}) in world space around the actor.
     */
    public static List<TrailQuad> buildTrailQuads(
            MotionTimeline clip,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            boolean reduceMotion) {
        return buildTrailQuads(
                clip, frame, actorX, actorY, actorZ, bodyYawDeg, List.of(), reduceMotion);
    }

    /**
     * Target-aware V4 trail builder supporting band-mapped UVs, UV scroll, 3-color tip/mid/tail
     * gradients, smooth lifecycle fade, and multi-target chain lightning.
     */
    public static List<TrailQuad> buildTrailQuads(
            MotionTimeline clip,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            List<Vec3f> targetPoints,
            boolean reduceMotion) {
        if (clip == null || !Double.isFinite(frame)) {
            return List.of();
        }
        EvaluatedFrame ef = MotionTimelineEvaluator.evaluate(clip, frame);
        if (ef.activeTrails().isEmpty()) {
            return List.of();
        }

        List<Vec3f> targets = sanitizeTargetPoints(actorX, actorY, actorZ, targetPoints);
        BonePose rootPose = ef.bone("root");
        BonePose bodyPose = ef.bone("body");
        double bodyLx = rootPose.pos().x() + bodyPose.pos().x();
        double bodyLy = 0.75 + bodyPose.pos().y();
        // Bias crescent forward (+0.30 along actor +Z) and ~1.34Y so it shines in both 3P and 1P.
        double bodyLz = rootPose.pos().z() + bodyPose.pos().z() + 0.30;
        double centerY = rootPose.pos().y() + Math.max(1.20, Math.min(1.52, bodyLy + 0.59));
        double baseYaw =
                Math.toRadians(bodyPose.rot().y()) * 0.25 + Math.toRadians(rootPose.rot().y());
        int segs = reduceMotion ? REDUCED_CRESCENT_SEGMENTS : NORMAL_CRESCENT_SEGMENTS;

        List<TrailQuad> quads = new ArrayList<>();
        for (TrailEvent tr : ef.activeTrails()) {
            if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                break;
            }
            double span = Math.max(1.0, tr.endFrame() - tr.startFrame());
            double prog = clamp((frame - tr.startFrame()) / span, 0.0, 1.0);
            double sweepFrac = Math.min(1.0, 0.45 + prog * 0.95);
            double width = Math.max(0.12, tr.width());
            double arcWidth = Math.max(0.48, width);

            TrailTextureBand band = inferTrailBand(clip, tr);
            double env =
                    Math.max(0.12, smoothstep01(prog / 0.14) * smoothstep01((1.0 - prog) / 0.22));
            int bodyRgb = parseHexRgb(tr.color(), 0x38BDF8);
            int glowRgb = parseHexRgb(tr.glow(), 0xE0F7FF);
            int bodyAlpha = (int) Math.round((reduceMotion ? 180.0 : 238.0) * env);
            int glowAlpha = (int) Math.round((reduceMotion ? 148.0 : 195.0) * env);
            float uScroll = (float) (prog * band.scrollRate());
            TrailStyleSpec trailStyle =
                    new TrailStyleSpec(
                            bodyRgb,
                            glowRgb,
                            bodyAlpha,
                            glowAlpha,
                            band.v0(),
                            band.v1(),
                            uScroll,
                            band.bandIndex());

            String style = tr.style();
            String anchor = tr.anchor();
            boolean isLimbAnchor = isLimbTrailAnchor(anchor);

            if ("crescent".equals(style) && isLimbAnchor) {
                appendWeaponSweptRibbon(
                        quads,
                        clip,
                        tr,
                        frame,
                        actorX,
                        actorY,
                        actorZ,
                        bodyYawDeg,
                        width,
                        trailStyle,
                        reduceMotion);
            } else if ("ribbon".equals(style)) {
                if (isLimbAnchor) {
                    appendWeaponSweptRibbon(
                            quads,
                            clip,
                            tr,
                            frame,
                            actorX,
                            actorY,
                            actorZ,
                            bodyYawDeg,
                            width,
                            trailStyle,
                            reduceMotion);
                } else {
                    appendAnchorMotionRibbon(
                            quads,
                            clip,
                            tr,
                            frame,
                            actorX,
                            actorY,
                            actorZ,
                            bodyYawDeg,
                            width,
                            trailStyle,
                            targets,
                            reduceMotion);
                }
                continue;
            }

            if ("thrust".equals(style)) {
                double tiltRad = Float.isFinite(tr.tiltDeg()) ? Math.toRadians(tr.tiltDeg()) : 0.0;
                double rollRad = Math.toRadians(tr.rollDeg());
                if (tr.arcDeg() >= 180f) {
                    int boltSegs =
                            reduceMotion ? REDUCED_ZIGZAG_SEGMENTS : NORMAL_ZIGZAG_SEGMENTS;
                    if (!targets.isEmpty()) {
                        Vec3f startWorld;
                        if (isWeaponAnchorName(anchor)) {
                            Vec3f wLocal =
                                    resolveAnchorLocal(
                                            ef, anchor, actorX, actorY, actorZ, bodyYawDeg, targets);
                            startWorld =
                                    localToWorld(
                                            actorX,
                                            actorY,
                                            actorZ,
                                            bodyYawDeg,
                                            wLocal.x(),
                                            wLocal.y(),
                                            wLocal.z());
                        } else {
                            startWorld =
                                    localToWorld(
                                            actorX,
                                            actorY,
                                            actorZ,
                                            bodyYawDeg,
                                            (float) bodyLx,
                                            (float) centerY,
                                            (float) bodyLz);
                        }
                        int boltSeed = fnv1a32(tr.id());
                        appendWorldZigzagBolt(
                                quads,
                                boltSegs,
                                startWorld,
                                targets.get(0),
                                width,
                                tr.radiusScale(),
                                prog,
                                boltSeed,
                                trailStyle);
                        int maxChain = Math.min(5, targets.size() - 1);
                        for (int k = 1; k <= maxChain; k++) {
                            if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                                break;
                            }
                            appendWorldZigzagBolt(
                                    quads,
                                    boltSegs,
                                    targets.get(k - 1),
                                    targets.get(k),
                                    width * 0.88,
                                    tr.radiusScale(),
                                    prog,
                                    boltSeed + k * 37,
                                    trailStyle);
                        }
                    } else {
                        appendZigzagLightningRibbons(
                                quads,
                                boltSegs,
                                actorX,
                                actorY,
                                actorZ,
                                bodyYawDeg,
                                bodyLx,
                                centerY,
                                bodyLz,
                                baseYaw,
                                width,
                                tr.radiusScale(),
                                prog,
                                tiltRad,
                                rollRad,
                                trailStyle);
                    }
                    continue;
                }
                double thrustSweepFrac = Math.min(1.0, 0.35 + prog * 0.85);
                double thrustLen = 2.35 * tr.radiusScale() * thrustSweepFrac;
                double baseHalfW = Math.max(0.20, width * 0.60) * tr.radiusScale();
                int thrustSegs = reduceMotion ? REDUCED_THRUST_SEGMENTS : NORMAL_THRUST_SEGMENTS;
                appendThrustRibbons(
                        quads,
                        thrustSegs,
                        actorX,
                        actorY,
                        actorZ,
                        bodyYawDeg,
                        bodyLx,
                        centerY,
                        bodyLz,
                        baseYaw,
                        thrustLen,
                        baseHalfW,
                        tiltRad,
                        rollRad,
                        trailStyle,
                        false);
                appendThrustRibbons(
                        quads,
                        thrustSegs,
                        actorX,
                        actorY,
                        actorZ,
                        bodyYawDeg,
                        bodyLx,
                        centerY,
                        bodyLz,
                        baseYaw,
                        thrustLen,
                        baseHalfW * 0.42,
                        tiltRad,
                        rollRad,
                        trailStyle,
                        true);
                continue;
            }

            if ("ring".equals(style)) {
                double activeArc = Math.PI * 2.0 * sweepFrac;
                double outerRadius = clamp((1.55 + arcWidth * 0.65) * tr.radiusScale(), 1.0, 3.0);
                float tiltDeg = Float.isFinite(tr.tiltDeg()) ? tr.tiltDeg() : 0f;
                float rollDeg = tr.rollDeg();
                double minTaper = sweepFrac >= 0.98 ? 0.75 : 0.05;
                appendCrescentLayer(
                        quads,
                        segs,
                        actorX,
                        actorY,
                        actorZ,
                        bodyYawDeg,
                        bodyLx,
                        centerY,
                        bodyLz,
                        baseYaw,
                        activeArc,
                        outerRadius,
                        tr.radiusScale(),
                        0.0,
                        arcWidth,
                        0.0,
                        0.0,
                        1.0,
                        tiltDeg,
                        rollDeg,
                        minTaper,
                        trailStyle,
                        false);
                appendCrescentLayer(
                        quads,
                        segs,
                        actorX,
                        actorY,
                        actorZ,
                        bodyYawDeg,
                        bodyLx,
                        centerY,
                        bodyLz,
                        baseYaw,
                        activeArc,
                        outerRadius,
                        tr.radiusScale(),
                        0.03,
                        arcWidth * 0.38,
                        0.0,
                        0.0,
                        0.55,
                        tiltDeg,
                        rollDeg,
                        minTaper,
                        trailStyle,
                        true);
                continue;
            }

            if ("helix".equals(style)) {
                double tiltRad = Float.isFinite(tr.tiltDeg()) ? Math.toRadians(tr.tiltDeg()) : 0.0;
                double rollRad = Math.toRadians(tr.rollDeg());
                appendHelixTrails(
                        quads,
                        reduceMotion ? REDUCED_HELIX_SEGMENTS : NORMAL_HELIX_SEGMENTS,
                        actorX,
                        actorY,
                        actorZ,
                        bodyYawDeg,
                        bodyLx,
                        centerY,
                        bodyLz,
                        baseYaw,
                        tiltRad,
                        rollRad,
                        tr.arcDeg(),
                        width,
                        tr.radiusScale(),
                        prog,
                        sweepFrac,
                        trailStyle);
                continue;
            }

            if ("dome".equals(style)) {
                double tiltRad = Float.isFinite(tr.tiltDeg()) ? Math.toRadians(tr.tiltDeg()) : 0.0;
                double rollRad = Math.toRadians(tr.rollDeg());
                appendDomeTrails(
                        quads,
                        reduceMotion,
                        actorX,
                        actorY,
                        actorZ,
                        bodyYawDeg,
                        bodyLx,
                        centerY,
                        bodyLz,
                        baseYaw,
                        tiltRad,
                        rollRad,
                        anchor,
                        width,
                        tr.radiusScale(),
                        sweepFrac,
                        trailStyle,
                        targets);
                continue;
            }

            if ("grid".equals(style)) {
                boolean hasTilt = Float.isFinite(tr.tiltDeg());
                double tiltDeg = hasTilt ? tr.tiltDeg() : 0.0;
                double tiltRad = hasTilt ? Math.toRadians(tiltDeg) : 0.0;
                double rollRad = Math.toRadians(tr.rollDeg());
                appendGridTrails(
                        quads,
                        reduceMotion,
                        actorX,
                        actorY,
                        actorZ,
                        bodyYawDeg,
                        bodyLx,
                        centerY,
                        bodyLz,
                        baseYaw,
                        tiltDeg,
                        tiltRad,
                        rollRad,
                        anchor,
                        width,
                        tr.radiusScale(),
                        sweepFrac,
                        trailStyle,
                        targets);
                continue;
            }

            if ("rain_bars".equals(style)) {
                double tiltRad = Float.isFinite(tr.tiltDeg()) ? Math.toRadians(tr.tiltDeg()) : 0.0;
                double rollRad = Math.toRadians(tr.rollDeg());
                appendRainBarsTrails(
                        quads,
                        reduceMotion,
                        actorX,
                        actorY,
                        actorZ,
                        bodyYawDeg,
                        bodyLx,
                        centerY,
                        bodyLz,
                        baseYaw,
                        tiltRad,
                        rollRad,
                        anchor,
                        width,
                        tr.radiusScale(),
                        prog,
                        trailStyle,
                        targets);
                continue;
            }

            if (tr.arcDeg() <= 0f) {
                continue;
            }
            double arcRad = Math.toRadians(tr.arcDeg());
            double activeArc = arcRad * sweepFrac;
            double rawOuterRadius = (1.48 + arcWidth * 0.68) * tr.radiusScale();
            double outerRadius =
                    Math.abs(tr.radiusScale() - 1.0f) < 1e-5f
                            ? clamp(rawOuterRadius, 1.50, 1.95)
                            : clamp(rawOuterRadius, 0.95, 2.85);

            double tiltSpan = 0.0;
            double bankY = 0.0;
            if (!Float.isFinite(tr.tiltDeg())) {
                EvaluatedFrame prevEf =
                        MotionTimelineEvaluator.evaluate(
                                clip, Math.max(tr.startFrame(), frame - 4.0));
                double swingDy =
                        (ef.bone("rightArm").pos().y() - prevEf.bone("rightArm").pos().y())
                                + (ef.bone("weapon").rot().x() - prevEf.bone("weapon").rot().x())
                                        * 0.01;
                double tiltSign = Math.abs(swingDy) > 0.02 ? Math.signum(swingDy) : 1.0;
                tiltSpan = 0.28 * tiltSign;
                bankY = 0.14 * tiltSign;
            }

            appendCrescentLayer(
                    quads,
                    segs,
                    actorX,
                    actorY,
                    actorZ,
                    bodyYawDeg,
                    bodyLx,
                    centerY,
                    bodyLz,
                    baseYaw,
                    activeArc,
                    outerRadius,
                    tr.radiusScale(),
                    0.0,
                    arcWidth,
                    tiltSpan,
                    bankY,
                    1.0,
                    tr.tiltDeg(),
                    tr.rollDeg(),
                    0.05,
                    trailStyle,
                    false);
            appendCrescentLayer(
                    quads,
                    segs,
                    actorX,
                    actorY,
                    actorZ,
                    bodyYawDeg,
                    bodyLx,
                    centerY,
                    bodyLz,
                    baseYaw,
                    activeArc,
                    outerRadius,
                    tr.radiusScale(),
                    0.03,
                    arcWidth * 0.38,
                    tiltSpan,
                    bankY,
                    0.55,
                    tr.tiltDeg(),
                    tr.rollDeg(),
                    0.05,
                    trailStyle,
                    true);
        }
        return Collections.unmodifiableList(quads);
    }

    /**
     * Deterministic particle builder matching Web Studio {@code motion-eval.js} (FNV-1a +
     * Mulberry32) across all 16 particle kinds.
     */
    public static List<ParticleSprite> buildParticles(
            MotionTimeline clip,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            boolean reduceMotion) {
        return buildParticles(
                clip, frame, actorX, actorY, actorZ, bodyYawDeg, List.of(), reduceMotion);
    }

    /**
     * Target-aware V4 particle builder populating {@code atlasIndex}, velocity {@code velDir},
     * and {@code stretch} for all 16 particle kinds.
     */
    public static List<ParticleSprite> buildParticles(
            MotionTimeline clip,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            List<Vec3f> targetPoints,
            boolean reduceMotion) {
        if (clip == null || !Double.isFinite(frame)) {
            return List.of();
        }
        EvaluatedFrame ef = MotionTimelineEvaluator.evaluate(clip, frame);
        if (ef.activeParticles().isEmpty()) {
            return List.of();
        }

        List<Vec3f> targets = sanitizeTargetPoints(actorX, actorY, actorZ, targetPoints);
        int fps = clip.fps() > 0 ? clip.fps() : MotionTimeline.DEFAULT_FPS;
        List<ParticleSprite> out = new ArrayList<>();

        for (ParticleEvent em : ef.activeParticles()) {
            if (em.count() <= 0) {
                continue;
            }
            double duration = Math.max(1.0, em.endFrame() - em.startFrame());
            double age = clamp((frame - em.startFrame()) / duration, 0.0, 1.0);
            double dt = Math.max(0.0, (frame - em.startFrame()) / fps);
            int rawCount = Math.max(1, Math.min(MAX_PARTICLES_PER_EMITTER, em.count()));
            int count =
                    reduceMotion
                            ? Math.min(REDUCE_MOTION_PARTICLE_CAP, Math.max(1, rawCount / 2))
                            : rawCount;
            double speed = em.speed() > 0f ? em.speed() : 1.5;
            double baseSize = em.size() > 0f ? em.size() : 0.12;
            double gravity = em.gravity();
            Vec3f anchorLocal =
                    resolveAnchorLocal(
                            ef, em.anchor(), actorX, actorY, actorZ, bodyYawDeg, targets);
            double ox = anchorLocal.x() + em.offset().x();
            double oy = anchorLocal.y() + em.offset().y();
            double oz = anchorLocal.z() + em.offset().z();
            String kind = em.kind();
            int atlasIndex = atlasIndexForKind(kind);
            float stretch = stretchForKind(kind);
            String idPrefix = em.id().isEmpty() ? "p" : em.id();
            int rgb = parseHexRgb(em.color(), 0xFFFFFF);
            int alpha = (int) Math.round(255.0 * Math.max(0.25, 1.0 - age * 0.65));
            int argb = (alpha << 24) | rgb;

            for (int i = 0; i < count; i++) {
                Mulberry32 rng = new Mulberry32(fnv1a32(idPrefix + "_" + i));
                double r1 = rng.nextDouble();
                double r2 = rng.nextDouble();
                double r3 = rng.nextDouble();
                double r4 = rng.nextDouble();

                double[] cur =
                        computeParticleLocalAndScale(
                                kind,
                                i,
                                count,
                                r1,
                                r2,
                                r3,
                                r4,
                                ox,
                                oy,
                                oz,
                                speed,
                                baseSize,
                                gravity,
                                age,
                                dt);
                double px = cur[0];
                double py = cur[1];
                double pz = cur[2];
                double scale = cur[3];

                if (!Double.isFinite(px)
                        || !Double.isFinite(py)
                        || !Double.isFinite(pz)
                        || !Double.isFinite(scale)) {
                    continue;
                }
                Vec3f worldPos =
                        localToWorld(
                                actorX,
                                actorY,
                                actorZ,
                                bodyYawDeg,
                                (float) px,
                                (float) py,
                                (float) pz);
                if (!isFiniteVec(worldPos)) {
                    continue;
                }
                Vec3f velDir =
                        computeParticleWorldVelDir(
                                kind,
                                i,
                                count,
                                r1,
                                r2,
                                r3,
                                r4,
                                ox,
                                oy,
                                oz,
                                speed,
                                baseSize,
                                gravity,
                                age,
                                dt,
                                duration,
                                fps,
                                bodyYawDeg,
                                cur);
                float size = (float) Math.max(0.09, scale * 1.25);
                float rotRad = (float) ((r1 + age * 2.0) * Math.PI);
                out.add(new ParticleSprite(worldPos, size, rotRad, argb, atlasIndex, stretch, velDir));
            }
        }
        return Collections.unmodifiableList(out);
    }

    private static double[] computeParticleLocalAndScale(
            String kind,
            int i,
            int count,
            double r1,
            double r2,
            double r3,
            double r4,
            double ox,
            double oy,
            double oz,
            double speed,
            double baseSize,
            double gravity,
            double age,
            double dt) {
        double px = ox;
        double py = oy;
        double pz = oz;
        double scale = baseSize * (1.0 - age * 0.55) * (0.75 + r4 * 0.5);

        switch (kind) {
            case "pixel_ring" -> {
                double angle = (i / (double) count) * Math.PI * 2.0 + r1 * 0.2;
                double radius = 0.25 + speed * dt * 1.1;
                px += Math.cos(angle) * radius;
                py += Math.sin(angle) * radius * 0.45 + (r2 - 0.5) * 0.12;
                pz += Math.sin(angle) * radius * 0.35;
            }
            case "pixel_slash" -> {
                double arc = ((i / (double) Math.max(1, count - 1)) - 0.5) * 2.2;
                double radius = 0.45 + speed * dt * 0.65;
                px += Math.sin(arc) * radius;
                py += (arc * 0.55 + (r1 - 0.5) * 0.25) * radius * 0.7;
                pz += Math.cos(arc) * radius * 0.6;
            }
            case "pixel_cross" -> {
                int arm = i % 4;
                double dirAngle = (arm * Math.PI) / 2.0;
                double dist = (0.15 + r1 * 0.85) * speed * dt * 1.2;
                px += Math.cos(dirAngle) * dist + (r2 - 0.5) * 0.08;
                py +=
                        Math.sin(dirAngle) * dist
                                + (r3 - 0.5) * 0.08
                                - 0.5 * gravity * dt * dt * 9.8;
                pz += (r4 - 0.5) * 0.25;
            }
            case "pixel_charge" -> {
                double theta = r1 * Math.PI * 2.0;
                double phi = (r2 - 0.5) * Math.PI;
                double startR = 0.65 + speed * 0.65;
                double curR = startR * (1.0 - age * 0.92);
                px += Math.cos(theta) * Math.cos(phi) * curR;
                py += Math.sin(phi) * curR;
                pz += Math.sin(theta) * Math.cos(phi) * curR;
                scale = baseSize * (0.4 + age * 0.75);
            }
            case "pixel_burst" -> {
                double theta = r1 * Math.PI * 2.0;
                double phi = (r2 - 0.5) * Math.PI;
                double spd = speed * (0.65 + r3 * 0.85);
                double dist = spd * dt;
                px += Math.cos(theta) * Math.cos(phi) * dist;
                py += Math.sin(phi) * dist - 0.5 * gravity * dt * dt * 9.8;
                pz += Math.sin(theta) * Math.cos(phi) * dist;
                scale = baseSize * (1.15 - age * 0.65) * (0.8 + r4 * 0.4);
            }
            case "pixel_shockwave" -> {
                double angle = (i / (double) count) * Math.PI * 2.0 + r1 * 0.18;
                double radius = 0.30 + speed * dt * (1.35 - age * 0.35);
                px += Math.cos(angle) * radius;
                py += (r2 - 0.5) * 0.10 + age * 0.12;
                pz += Math.sin(angle) * radius;
                scale = baseSize * (1.15 - age * 0.60) * (0.8 + r4 * 0.4);
            }
            case "pixel_pillar" -> {
                double angle = r1 * Math.PI * 2.0;
                double r = (0.12 + r2 * 0.45) * (1.0 - age * 0.3);
                double heightSpan = Math.max(1.8, speed * 1.15);
                double hProg = ((i / (double) count) + dt * 1.6) % 1.0;
                double dir = gravity >= 0.0 ? 1.0 : -1.0;
                px += Math.cos(angle) * r;
                py += (dir > 0.0 ? hProg * heightSpan : (1.0 - hProg) * heightSpan);
                pz += Math.sin(angle) * r;
                scale = baseSize * (0.95 + r3 * 0.45) * (1.0 - age * 0.45);
            }
            case "pixel_vortex" -> {
                double baseAngle = (i / (double) count) * Math.PI * 2.0;
                double spin = baseAngle + dt * speed * 3.4 + r1 * 0.3;
                double radius =
                        (0.35 + r2 * 0.55) * (1.0 - age * 0.25)
                                + 0.15 * Math.sin(age * Math.PI);
                px += Math.cos(spin) * radius;
                py +=
                        (age * (0.9 + speed * 0.45) + (r3 - 0.5) * 0.35)
                                - 0.5 * gravity * dt * dt * 2.0;
                pz += Math.sin(spin) * radius;
                scale =
                        baseSize
                                * (0.85 + 0.4 * Math.sin(age * Math.PI))
                                * (0.75 + r4 * 0.5);
            }
            case "pixel_trail_dust" -> {
                px += (r1 - 0.5) * (0.55 + speed * dt * 0.45);
                py +=
                        Math.max(
                                0.0,
                                r2 * 0.45 + age * 0.35 - 0.5 * gravity * dt * dt * 4.0);
                pz += -(0.2 + r3 * 0.9) * speed * dt;
                scale = baseSize * (1.05 - age * 0.65) * (0.7 + r4 * 0.5);
            }
            case "pixel_arrows" -> {
                if (gravity < 0.0) {
                    px += (r1 - 0.5) * 2.2;
                    pz += (r2 - 0.5) * 2.2 + age * speed * 0.45;
                    py += (3.0 + r3 * 1.4) * (1.0 - age);
                } else {
                    px += (r1 - 0.5) * 0.55;
                    py += (r2 - 0.5) * 0.45;
                    pz += 0.25 + r3 * 0.8 + dt * speed * 2.2;
                }
                scale = baseSize * (1.1 - age * 0.4) * (0.8 + r4 * 0.4);
            }
            case "pixel_chains" -> {
                double t = i / (double) Math.max(1, count - 1);
                double len = 1.85 + speed * dt * 1.8;
                double zig =
                        ((i % 2 == 0 ? 1.0 : -1.0) * (0.28 + r1 * 0.28))
                                * Math.sin(t * Math.PI);
                px += zig;
                py += (r2 - 0.5) * 0.30 * Math.sin(t * Math.PI);
                pz += t * len;
                scale = baseSize * (1.15 - age * 0.45) * (0.85 + r4 * 0.3);
            }
            case "pixel_petals" -> {
                double angle = r1 * Math.PI * 2.0 + dt * 1.8;
                double radius = 0.35 + r2 * 1.25 + age * 0.35;
                px += Math.cos(angle) * radius + Math.sin(dt * 4.5 + i) * 0.18;
                py +=
                        gravity >= 0.0
                                ? (age * (1.2 + speed * 0.5) + r3 * 0.6)
                                : (2.2 * (1.0 - age) + r3 * 0.5);
                pz += Math.sin(angle) * radius + Math.cos(dt * 4.0 + i) * 0.18;
                scale =
                        baseSize
                                * (0.85 + 0.35 * Math.sin(age * Math.PI))
                                * (0.75 + r4 * 0.5);
            }
            case "pixel_skulls" -> {
                double angle = (i / (double) count) * Math.PI * 2.0 + dt * 1.2 + r1 * 0.4;
                double radius = 0.55 + r2 * 0.95;
                px += Math.cos(angle) * radius;
                py +=
                        0.2
                                + age * (1.3 + speed * 0.4)
                                + Math.sin(dt * 5.0 + r3 * 6.28) * 0.22;
                pz += Math.sin(angle) * radius;
                scale = baseSize * (1.25 - age * 0.35) * (0.85 + r4 * 0.4);
            }
            case "pixel_runes" -> {
                double r = (0.85 + speed * 0.25) * Math.min(1.0, 0.35 + age * 1.4);
                double angle = (i / (double) count) * Math.PI * 2.0 + dt * 0.9;
                double rad = (i % 2 == 0) ? r : r * 0.55;
                if (gravity >= 0.0) {
                    px += Math.cos(angle) * rad;
                    py += 0.06 + (r2 - 0.5) * 0.04;
                    pz += Math.sin(angle) * rad;
                } else {
                    px += Math.cos(angle) * rad;
                    py += Math.sin(angle) * rad;
                    pz += (r2 - 0.5) * 0.06;
                }
                scale =
                        baseSize
                                * (0.95 + 0.3 * Math.sin(age * Math.PI))
                                * (0.85 + r4 * 0.3);
            }
            case "pixel_shards" -> {
                double theta = (i / (double) count) * Math.PI * 2.0 + (r1 - 0.5) * 0.35;
                double elev = 0.2 + r2 * 0.95;
                double spd = speed * (0.85 + r3 * 0.75);
                px += Math.cos(theta) * Math.cos(elev) * spd * dt;
                py +=
                        Math.max(
                                0.0,
                                Math.sin(elev) * spd * dt
                                        - 0.5
                                                * Math.max(0.2, Math.abs(gravity))
                                                * dt
                                                * dt
                                                * 8.5);
                pz += Math.sin(theta) * Math.cos(elev) * spd * dt;
                scale = baseSize * (1.3 - age * 0.55) * (0.8 + r4 * 0.5);
            }
            default -> {
                // pixel_spark
                double theta = r1 * Math.PI * 2.0;
                double elev = (r2 - 0.35) * Math.PI * 0.8;
                double spd = speed * (0.55 + r3 * 0.9);
                px += Math.cos(theta) * Math.cos(elev) * spd * dt;
                py += Math.sin(elev) * spd * dt - 0.5 * gravity * dt * dt * 9.8;
                pz += (Math.sin(theta) * Math.cos(elev) * 0.7 + 0.4) * spd * dt;
            }
        }
        return new double[] {px, py, pz, scale};
    }

    private static Vec3f computeParticleWorldVelDir(
            String kind,
            int i,
            int count,
            double r1,
            double r2,
            double r3,
            double r4,
            double ox,
            double oy,
            double oz,
            double speed,
            double baseSize,
            double gravity,
            double age,
            double dt,
            double duration,
            int fps,
            float bodyYawDeg,
            double[] cur) {
        double dx;
        double dy;
        double dz;
        if ("pixel_pillar".equals(kind)) {
            dx = 0.0;
            dy = gravity >= 0.0 ? 1.0 : -1.0;
            dz = 0.0;
        } else {
            double epsDt = 1.0 / 60.0;
            double ageStep = (fps * epsDt) / Math.max(1.0, duration);
            double[] next =
                    computeParticleLocalAndScale(
                            kind,
                            i,
                            count,
                            r1,
                            r2,
                            r3,
                            r4,
                            ox,
                            oy,
                            oz,
                            speed,
                            baseSize,
                            gravity,
                            age + ageStep,
                            dt + epsDt);
            dx = next[0] - cur[0];
            dy = next[1] - cur[1];
            dz = next[2] - cur[2];
        }
        if (!Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)) {
            return DEFAULT_UP_DIR;
        }
        double yawRad = Math.toRadians(Float.isFinite(bodyYawDeg) ? bodyYawDeg : 0.0);
        double cos = Math.cos(yawRad);
        double sin = Math.sin(yawRad);
        double wx = cos * dx - sin * dz;
        double wy = dy;
        double wz = sin * dx + cos * dz;
        double len = Math.hypot(Math.hypot(wx, wy), wz);
        if (!Double.isFinite(len) || len < 1e-6) {
            return DEFAULT_UP_DIR;
        }
        return new Vec3f((float) (wx / len), (float) (wy / len), (float) (wz / len));
    }

    /** Strict {@code #RRGGBB} / {@code RRGGBB} parser returning 24-bit RGB or {@code fallbackRgb}. */
    public static int parseHexRgb(String hex, int fallbackRgb) {
        int safeFallback = fallbackRgb & 0xFFFFFF;
        if (hex == null) {
            return safeFallback;
        }
        String trimmed = hex.trim();
        if (trimmed.startsWith("#")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.length() != 6) {
            return safeFallback;
        }
        for (int i = 0; i < 6; i++) {
            char c = trimmed.charAt(i);
            boolean isHex =
                    (c >= '0' && c <= '9')
                            || (c >= 'a' && c <= 'f')
                            || (c >= 'A' && c <= 'F');
            if (!isHex) {
                return safeFallback;
            }
        }
        return Integer.parseInt(trimmed, 16) & 0xFFFFFF;
    }

    /** FNV-1a 32-bit hash matching {@code motion-eval.js#hashString}. */
    public static int fnv1a32(String str) {
        int h = 0x811c9dc5;
        if (str != null) {
            for (int i = 0; i < str.length(); i++) {
                h ^= str.charAt(i);
                h *= 0x01000193;
            }
        }
        return h;
    }

    private static List<Double> sampleTrailFrames(
            double startFrame, double frame, boolean reduceMotion) {
        double fStart = Math.max(startFrame, frame - 8.0);
        if (frame < fStart) {
            return List.of();
        }
        double step = reduceMotion ? 1.0 : 0.5;
        List<Double> sampleFrames = new ArrayList<>();
        for (double f = fStart; f < frame - 1e-6; f += step) {
            sampleFrames.add(f);
        }
        sampleFrames.add(frame);
        return sampleFrames;
    }

    private static void appendWeaponSweptRibbon(
            List<TrailQuad> quads,
            MotionTimeline clip,
            TrailEvent tr,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            double width,
            TrailStyleSpec trailStyle,
            boolean reduceMotion) {
        List<Double> sampleFrames = sampleTrailFrames(tr.startFrame(), frame, reduceMotion);
        int n = sampleFrames.size();
        if (n < 2) {
            return;
        }

        String normAnchor =
                tr.anchor() == null ? "weapon" : tr.anchor().trim().toLowerCase(Locale.ROOT);
        boolean isLeftWeapon = "leftweapon".equals(normAnchor) || "left_weapon".equals(normAnchor);
        boolean isLeftArm =
                "leftarm".equals(normAnchor)
                        || "left_arm".equals(normAnchor)
                        || "leftforearm".equals(normAnchor)
                        || "left_forearm".equals(normAnchor)
                        || "lefthand".equals(normAnchor)
                        || "left_hand".equals(normAnchor);
        boolean isRightArmOnly =
                "rightforearm".equals(normAnchor)
                        || "right_forearm".equals(normAnchor)
                        || "righthand".equals(normAnchor)
                        || "right_hand".equals(normAnchor)
                        || "hand".equals(normAnchor);
        double radiusScale = tr.radiusScale();
        Vec3f[] tipWorld = new Vec3f[n];
        Vec3f[] baseWorld = new Vec3f[n];
        for (int i = 0; i < n; i++) {
            EvaluatedFrame sEf = MotionTimelineEvaluator.evaluate(clip, sampleFrames.get(i));
            boolean clipHasRootPos = sEf.hasAnyRootPos();
            BonePose root = sEf.bone("root");
            BonePose body = sEf.bone("body");
            double[] tipLocal;
            double[] baseLocal;
            if (isLeftWeapon) {
                BonePose leftArm = sEf.bone("leftArm");
                BonePose leftForearm = sEf.bone("leftForearm");
                BonePose leftWeapon = sEf.bone("leftWeapon");
                tipLocal =
                        transformWeaponPoint(
                                clipHasRootPos,
                                root,
                                body,
                                leftArm,
                                leftForearm,
                                leftWeapon,
                                false,
                                0.0,
                                0.0,
                                0.10 + 0.74 * radiusScale);
                baseLocal =
                        transformWeaponPoint(
                                clipHasRootPos,
                                root,
                                body,
                                leftArm,
                                leftForearm,
                                leftWeapon,
                                false,
                                0.0,
                                0.0,
                                0.10);
            } else if (isLeftArm) {
                BonePose leftArm = sEf.bone("leftArm");
                BonePose leftForearm = sEf.bone("leftForearm");
                tipLocal =
                        transformWristPoint(
                                clipHasRootPos,
                                root,
                                body,
                                leftArm,
                                leftForearm,
                                false,
                                0.0,
                                0.0,
                                0.74 * radiusScale);
                baseLocal =
                        transformWristPoint(
                                clipHasRootPos, root, body, leftArm, leftForearm, false, 0.0, 0.0, 0.0);
            } else if (isRightArmOnly) {
                BonePose rightArm = sEf.bone("rightArm");
                BonePose rightForearm = sEf.bone("rightForearm");
                tipLocal =
                        transformWristPoint(
                                clipHasRootPos,
                                root,
                                body,
                                rightArm,
                                rightForearm,
                                true,
                                0.0,
                                0.0,
                                0.74 * radiusScale);
                baseLocal =
                        transformWristPoint(
                                clipHasRootPos, root, body, rightArm, rightForearm, true, 0.0, 0.0, 0.0);
            } else {
                BonePose rightArm = sEf.bone("rightArm");
                BonePose rightForearm = sEf.bone("rightForearm");
                BonePose weapon = sEf.bone("weapon");
                tipLocal =
                        transformWeaponPoint(
                                clipHasRootPos,
                                root,
                                body,
                                rightArm,
                                rightForearm,
                                weapon,
                                true,
                                0.0,
                                0.0,
                                0.10 + 0.78 * radiusScale);
                baseLocal =
                        transformWeaponPoint(
                                clipHasRootPos,
                                root,
                                body,
                                rightArm,
                                rightForearm,
                                weapon,
                                true,
                                0.0,
                                0.0,
                                0.10);
            }
            tipWorld[i] =
                    localToWorld(
                            actorX,
                            actorY,
                            actorZ,
                            bodyYawDeg,
                            (float) tipLocal[0],
                            (float) tipLocal[1],
                            (float) tipLocal[2]);
            baseWorld[i] =
                    localToWorld(
                            actorX,
                            actorY,
                            actorZ,
                            bodyYawDeg,
                            (float) baseLocal[0],
                            (float) baseLocal[1],
                            (float) baseLocal[2]);
        }

        double innerRatio = clamp(width * 1.55, 0.42, 0.95);
        double edgeRatio = clamp(width * 0.55, 0.18, 0.45);
        emitRibbonLayer(quads, tipWorld, baseWorld, innerRatio, trailStyle, false);
        emitRibbonLayer(quads, tipWorld, baseWorld, edgeRatio, trailStyle, true);
    }

    private static void appendAnchorMotionRibbon(
            List<TrailQuad> quads,
            MotionTimeline clip,
            TrailEvent tr,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            double width,
            TrailStyleSpec trailStyle,
            List<Vec3f> targets,
            boolean reduceMotion) {
        List<Double> sampleFrames = sampleTrailFrames(tr.startFrame(), frame, reduceMotion);
        int n = sampleFrames.size();
        if (n < 2) {
            return;
        }

        String anchor = tr.anchor();
        Vec3f[] localCenters = new Vec3f[n];
        Vec3f[] worldCenters = new Vec3f[n];
        for (int i = 0; i < n; i++) {
            EvaluatedFrame sEf = MotionTimelineEvaluator.evaluate(clip, sampleFrames.get(i));
            Vec3f pLocal =
                    resolveAnchorLocal(sEf, anchor, actorX, actorY, actorZ, bodyYawDeg, targets);
            localCenters[i] = pLocal;
            worldCenters[i] =
                    localToWorld(
                            actorX,
                            actorY,
                            actorZ,
                            bodyYawDeg,
                            pLocal.x(),
                            pLocal.y(),
                            pLocal.z());
        }

        double halfH = Math.max(0.18, width * 0.55) * tr.radiusScale();
        emitAnchorRibbonLayer(
                quads,
                localCenters,
                worldCenters,
                actorX,
                actorY,
                actorZ,
                bodyYawDeg,
                halfH,
                trailStyle,
                false);
        emitAnchorRibbonLayer(
                quads,
                localCenters,
                worldCenters,
                actorX,
                actorY,
                actorZ,
                bodyYawDeg,
                0.42 * halfH,
                trailStyle,
                true);
    }

    private static void emitAnchorRibbonLayer(
            List<TrailQuad> quads,
            Vec3f[] localCenters,
            Vec3f[] worldCenters,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            double baseHalfH,
            TrailStyleSpec trailStyle,
            boolean additive) {
        int n = localCenters.length;
        Vec3f[] topWorld = new Vec3f[n];
        Vec3f[] botWorld = new Vec3f[n];
        for (int i = 0; i < n; i++) {
            double u = i / (double) (n - 1);
            double h = baseHalfH * (0.25 + 0.75 * u);
            Vec3f c = localCenters[i];
            topWorld[i] =
                    localToWorld(
                            actorX,
                            actorY,
                            actorZ,
                            bodyYawDeg,
                            c.x(),
                            (float) (c.y() + h),
                            c.z());
            botWorld[i] =
                    localToWorld(
                            actorX,
                            actorY,
                            actorZ,
                            bodyYawDeg,
                            c.x(),
                            (float) (c.y() - h),
                            c.z());
        }
        for (int i = 0; i < n - 1; i++) {
            if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                return;
            }
            if (distanceSq(worldCenters[i], worldCenters[i + 1]) < 1e-8) {
                continue;
            }
            float u0 = i / (float) (n - 1);
            float u1 = (i + 1) / (float) (n - 1);
            addTrailQuad(
                    quads,
                    buildStyledTrailQuad(
                            topWorld[i],
                            topWorld[i + 1],
                            botWorld[i + 1],
                            botWorld[i],
                            u0,
                            u1,
                            trailStyle,
                            additive));
        }
    }

    private static void emitRibbonLayer(
            List<TrailQuad> quads,
            Vec3f[] tipWorld,
            Vec3f[] baseWorld,
            double ratio,
            TrailStyleSpec trailStyle,
            boolean additive) {
        int n = tipWorld.length;
        Vec3f[] innerWorld = new Vec3f[n];
        for (int i = 0; i < n; i++) {
            double u = i / (double) (n - 1);
            double r = ratio * (0.25 + 0.75 * u);
            innerWorld[i] = Vec3f.lerp(tipWorld[i], baseWorld[i], r);
        }
        for (int i = 0; i < n - 1; i++) {
            if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                return;
            }
            if (distanceSq(tipWorld[i], tipWorld[i + 1]) < 1e-8) {
                continue;
            }
            float u0 = i / (float) (n - 1);
            float u1 = (i + 1) / (float) (n - 1);
            addTrailQuad(
                    quads,
                    buildStyledTrailQuad(
                            tipWorld[i],
                            tipWorld[i + 1],
                            innerWorld[i + 1],
                            innerWorld[i],
                            u0,
                            u1,
                            trailStyle,
                            additive));
        }
    }

    private static void appendThrustRibbons(
            List<TrailQuad> quads,
            int segs,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            double pivotX,
            double pivotY,
            double pivotZ,
            double baseYawRad,
            double thrustLen,
            double halfWidth,
            double tiltRad,
            double rollRad,
            TrailStyleSpec trailStyle,
            boolean additive) {
        if (thrustLen < 1e-4) {
            return;
        }
        for (int plane = 0; plane < 2; plane++) {
            Vec3f[] posEdge = new Vec3f[segs + 1];
            Vec3f[] negEdge = new Vec3f[segs + 1];
            for (int i = 0; i <= segs; i++) {
                double u = i / (double) segs;
                double z = 0.25 + u * thrustLen;
                double taper =
                        Math.max(
                                0.03,
                                Math.sin(Math.pow(u, 0.7) * Math.PI) * (1.0 - u * 0.22));
                double w = halfWidth * taper;
                double dx = plane == 0 ? w : 0.0;
                double dy = plane == 1 ? w : 0.0;
                double[] pPos = rotateZxy(dx, dy, z, tiltRad, rollRad, baseYawRad);
                double[] pNeg = rotateZxy(-dx, -dy, z, tiltRad, rollRad, baseYawRad);
                posEdge[i] =
                        localToWorld(
                                actorX,
                                actorY,
                                actorZ,
                                bodyYawDeg,
                                (float) (pivotX + pPos[0]),
                                (float) (pivotY + pPos[1]),
                                (float) (pivotZ + pPos[2]));
                negEdge[i] =
                        localToWorld(
                                actorX,
                                actorY,
                                actorZ,
                                bodyYawDeg,
                                (float) (pivotX + pNeg[0]),
                                (float) (pivotY + pNeg[1]),
                                (float) (pivotZ + pNeg[2]));
            }
            for (int i = 0; i < segs; i++) {
                if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                    return;
                }
                float u0 = i / (float) segs;
                float u1 = (i + 1) / (float) segs;
                addTrailQuad(
                        quads,
                        buildStyledTrailQuad(
                                posEdge[i],
                                posEdge[i + 1],
                                negEdge[i + 1],
                                negEdge[i],
                                u0,
                                u1,
                                trailStyle,
                                additive));
            }
        }
    }

    private static void appendZigzagLightningRibbons(
            List<TrailQuad> quads,
            int segs,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            double pivotX,
            double pivotY,
            double pivotZ,
            double baseYawRad,
            double width,
            double radiusScale,
            double prog,
            double tiltRad,
            double rollRad,
            TrailStyleSpec trailStyle) {
        double boltLen = 2.55 * radiusScale * Math.min(1.0, 0.55 + prog * 0.65);
        if (boltLen < 1e-4) {
            return;
        }
        double halfW = Math.max(0.065, width * 0.24) * radiusScale;
        double coreHalfW = halfW * 0.45;
        for (int layer = 0; layer < 2; layer++) {
            boolean additive = layer == 1;
            double hw = additive ? coreHalfW : halfW;
            for (int plane = 0; plane < 2; plane++) {
                if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                    return;
                }
                double dx = plane == 0 ? hw : 0.0;
                double dy = plane == 1 ? hw : 0.0;
                Vec3f[] posEdge = new Vec3f[segs + 1];
                Vec3f[] negEdge = new Vec3f[segs + 1];
                for (int i = 0; i <= segs; i++) {
                    double u = i / (double) segs;
                    double z = 0.25 + u * boltLen;
                    double env = Math.sin(u * Math.PI);
                    double kinkX =
                            (i == 0 || i == segs)
                                    ? 0.0
                                    : ((i % 2 == 0 ? 1.0 : -1.0)
                                            * (0.28 + 0.12 * Math.sin(i * 2.3 + prog * 14.0))
                                            * env);
                    double kinkY =
                            (i == 0 || i == segs)
                                    ? 0.0
                                    : ((i % 3 == 0 ? 1.0 : -0.65) * 0.18 * env);
                    posEdge[i] =
                            toSlashWorld(
                                    actorX,
                                    actorY,
                                    actorZ,
                                    bodyYawDeg,
                                    pivotX,
                                    pivotY,
                                    pivotZ,
                                    kinkX + dx,
                                    kinkY + dy,
                                    z,
                                    tiltRad,
                                    rollRad,
                                    baseYawRad);
                    negEdge[i] =
                            toSlashWorld(
                                    actorX,
                                    actorY,
                                    actorZ,
                                    bodyYawDeg,
                                    pivotX,
                                    pivotY,
                                    pivotZ,
                                    kinkX - dx,
                                    kinkY - dy,
                                    z,
                                    tiltRad,
                                    rollRad,
                                    baseYawRad);
                }
                emitEdgeStrip(quads, posEdge, negEdge, segs, trailStyle, additive);
            }
        }
    }

    private static void appendWorldZigzagBolt(
            List<TrailQuad> quads,
            int segs,
            Vec3f startWorld,
            Vec3f endWorld,
            double width,
            double radiusScale,
            double prog,
            int boltSeed,
            TrailStyleSpec trailStyle) {
        if (!isFiniteVec(startWorld) || !isFiniteVec(endWorld)) {
            return;
        }
        double dx = endWorld.x() - startWorld.x();
        double dy = endWorld.y() - startWorld.y();
        double dz = endWorld.z() - startWorld.z();
        double len = Math.hypot(Math.hypot(dx, dy), dz);
        if (!Double.isFinite(len) || len < 1e-4) {
            return;
        }
        double dirX = dx / len;
        double dirY = dy / len;
        double dirZ = dz / len;

        double refX = Math.abs(dirY) > 0.92 ? 1.0 : 0.0;
        double refY = Math.abs(dirY) > 0.92 ? 0.0 : 1.0;
        double refZ = 0.0;
        double rX = dirY * refZ - dirZ * refY;
        double rY = dirZ * refX - dirX * refZ;
        double rZ = dirX * refY - dirY * refX;
        double rLen = Math.hypot(Math.hypot(rX, rY), rZ);
        if (rLen < 1e-6) {
            return;
        }
        rX /= rLen;
        rY /= rLen;
        rZ /= rLen;
        double uX = rY * dirZ - rZ * dirY;
        double uY = rZ * dirX - rX * dirZ;
        double uZ = rX * dirY - rY * dirX;

        double halfW = Math.max(0.065, width * 0.24) * radiusScale;
        double coreHalfW = halfW * 0.45;
        double kinkAmp = clamp(len * 0.08, 0.14, 0.48);
        double phase = (boltSeed & 0xFF) * 0.13;

        for (int layer = 0; layer < 2; layer++) {
            boolean additive = layer == 1;
            double hw = additive ? coreHalfW : halfW;
            for (int plane = 0; plane < 2; plane++) {
                if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                    return;
                }
                double wX = (plane == 0 ? rX : uX) * hw;
                double wY = (plane == 0 ? rY : uY) * hw;
                double wZ = (plane == 0 ? rZ : uZ) * hw;
                Vec3f[] posEdge = new Vec3f[segs + 1];
                Vec3f[] negEdge = new Vec3f[segs + 1];
                for (int i = 0; i <= segs; i++) {
                    double u = i / (double) segs;
                    double env = Math.sin(u * Math.PI);
                    double kinkR =
                            (i == 0 || i == segs)
                                    ? 0.0
                                    : ((i % 2 == 0 ? 1.0 : -1.0)
                                            * (kinkAmp + 0.10 * Math.sin(i * 2.3 + prog * 14.0 + phase))
                                            * env);
                    double kinkU =
                            (i == 0 || i == segs)
                                    ? 0.0
                                    : ((i % 3 == 0 ? 1.0 : -0.65) * kinkAmp * 0.65 * env);
                    double cx = startWorld.x() + dx * u + rX * kinkR + uX * kinkU;
                    double cy = startWorld.y() + dy * u + rY * kinkR + uY * kinkU;
                    double cz = startWorld.z() + dz * u + rZ * kinkR + uZ * kinkU;
                    posEdge[i] = new Vec3f((float) (cx + wX), (float) (cy + wY), (float) (cz + wZ));
                    negEdge[i] = new Vec3f((float) (cx - wX), (float) (cy - wY), (float) (cz - wZ));
                }
                emitEdgeStrip(quads, posEdge, negEdge, segs, trailStyle, additive);
            }
        }
    }

    private static Vec3f toSlashWorld(
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            double pivotX,
            double pivotY,
            double pivotZ,
            double lx,
            double ly,
            double lz,
            double tiltRad,
            double rollRad,
            double baseYawRad) {
        if (!Double.isFinite(lx) || !Double.isFinite(ly) || !Double.isFinite(lz)) {
            return null;
        }
        double[] rot = rotateZxy(lx, ly, lz, tiltRad, rollRad, baseYawRad);
        double wx = pivotX + rot[0];
        double wy = pivotY + rot[1];
        double wz = pivotZ + rot[2];
        if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)) {
            return null;
        }
        return localToWorld(actorX, actorY, actorZ, bodyYawDeg, (float) wx, (float) wy, (float) wz);
    }

    private static void emitEdgeStrip(
            List<TrailQuad> quads,
            Vec3f[] posEdge,
            Vec3f[] negEdge,
            int segs,
            TrailStyleSpec trailStyle,
            boolean additive) {
        for (int i = 0; i < segs; i++) {
            if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                return;
            }
            Vec3f p0 = posEdge[i];
            Vec3f p1 = posEdge[i + 1];
            Vec3f n1 = negEdge[i + 1];
            Vec3f n0 = negEdge[i];
            if (p0 == null || p1 == null || n1 == null || n0 == null) {
                continue;
            }
            float u0 = i / (float) segs;
            float u1 = (i + 1) / (float) segs;
            addTrailQuad(
                    quads, buildStyledTrailQuad(p0, p1, n1, n0, u0, u1, trailStyle, additive));
        }
    }

    private static TrailQuad buildStyledTrailQuad(
            Vec3f v0,
            Vec3f v1,
            Vec3f v2,
            Vec3f v3,
            float rawU0,
            float rawU1,
            TrailStyleSpec style,
            boolean additive) {
        int baseAlpha = additive ? style.glowAlpha() : style.bodyAlpha();
        int argb0 =
                sampleTrailGradientArgb(rawU0, style.bodyRgb(), style.glowRgb(), baseAlpha, additive);
        int argb1 =
                sampleTrailGradientArgb(rawU1, style.bodyRgb(), style.glowRgb(), baseAlpha, additive);
        return new TrailQuad(
                v0,
                v1,
                v2,
                v3,
                rawU0 - style.uScroll(),
                style.v0Uv(),
                rawU1 - style.uScroll(),
                style.v1Uv(),
                argb0,
                additive,
                argb1,
                style.bandIndex());
    }

    private static void appendHelixTrails(
            List<TrailQuad> quads,
            int segs,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            double pivotX,
            double pivotY,
            double pivotZ,
            double baseYawRad,
            double tiltRad,
            double rollRad,
            double arcDeg,
            double width,
            double radiusScale,
            double prog,
            double sweepFrac,
            TrailStyleSpec trailStyle) {
        boolean verticalMode = arcDeg > 90.0;
        double outerHalfW = Math.max(0.14, width * 0.48) * 0.5;
        double coreHalfW = outerHalfW * 0.42;
        double span = verticalMode ? 2.4 * radiusScale * sweepFrac : 2.6 * radiusScale * sweepFrac;
        double rad =
                verticalMode
                        ? (0.85 + width * 0.55) * radiusScale
                        : (0.38 + width * 0.45) * radiusScale;
        double turns = verticalMode ? 2.5 : 2.2;

        for (int strand = 0; strand < 2; strand++) {
            double phase = strand * Math.PI + prog * Math.PI * 1.5;
            for (int layer = 0; layer < 2; layer++) {
                if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                    return;
                }
                boolean additive = layer == 1;
                double layerHalfW = additive ? coreHalfW : outerHalfW;
                Vec3f[] posEdge = new Vec3f[segs + 1];
                Vec3f[] negEdge = new Vec3f[segs + 1];
                for (int i = 0; i <= segs; i++) {
                    double u = i / (double) segs;
                    double theta = phase + u * turns * Math.PI * 2.0;
                    double ct = Math.cos(theta);
                    double st = Math.sin(theta);
                    double taper = 0.30 + 0.70 * Math.sin(u * Math.PI);
                    double hw = layerHalfW * taper;
                    double cx;
                    double cy;
                    double cz;
                    double wx;
                    double wy;
                    double wz;
                    if (verticalMode) {
                        cx = ct * rad;
                        cy = -0.7 + u * span;
                        cz = st * rad;
                        wx = ct * 0.6 * hw;
                        wy = 0.8 * hw;
                        wz = st * 0.6 * hw;
                    } else {
                        cx = ct * rad;
                        cy = st * rad;
                        cz = 0.20 + u * span;
                        wx = ct * 0.8 * hw;
                        wy = st * 0.8 * hw;
                        wz = 0.6 * hw;
                    }
                    posEdge[i] =
                            toSlashWorld(
                                    actorX,
                                    actorY,
                                    actorZ,
                                    bodyYawDeg,
                                    pivotX,
                                    pivotY,
                                    pivotZ,
                                    cx + wx,
                                    cy + wy,
                                    cz + wz,
                                    tiltRad,
                                    rollRad,
                                    baseYawRad);
                    negEdge[i] =
                            toSlashWorld(
                                    actorX,
                                    actorY,
                                    actorZ,
                                    bodyYawDeg,
                                    pivotX,
                                    pivotY,
                                    pivotZ,
                                    cx - wx,
                                    cy - wy,
                                    cz - wz,
                                    tiltRad,
                                    rollRad,
                                    baseYawRad);
                }
                emitEdgeStrip(quads, posEdge, negEdge, segs, trailStyle, additive);
            }
        }
    }

    private static void appendDomeTrails(
            List<TrailQuad> quads,
            boolean reduceMotion,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            double pivotX,
            double pivotY,
            double pivotZ,
            double baseYawRad,
            double tiltRad,
            double rollRad,
            String anchor,
            double width,
            double radiusScale,
            double sweepFrac,
            TrailStyleSpec trailStyle,
            List<Vec3f> targets) {
        double r = clamp((1.15 + width * 0.75) * radiusScale, 0.9, 2.8);
        double effPivotX = pivotX;
        double effPivotY = pivotY;
        double effPivotZ = pivotZ;
        double centerZ = "target".equals(anchor) ? 2.4 : 0.0;
        if ("target".equals(anchor) && !targets.isEmpty()) {
            Vec3f tLocal = worldToLocal(actorX, actorY, actorZ, bodyYawDeg, targets.get(0));
            effPivotX = tLocal.x();
            effPivotY = tLocal.y();
            effPivotZ = tLocal.z();
            centerZ = 0.0;
        }
        double yBase = -Math.min(0.95, r * 0.55);
        double outerHalfW = Math.max(0.10, width * 0.34) * 0.5;
        double coreHalfW = outerHalfW * 0.42;
        int latSegs = reduceMotion ? REDUCED_DOME_LAT_SEGMENTS : NORMAL_DOME_LAT_SEGMENTS;
        int archSegs = reduceMotion ? REDUCED_DOME_ARCH_SEGMENTS : NORMAL_DOME_ARCH_SEGMENTS;

        double[] latDegs = new double[] {18.0, 48.0, 74.0};
        double activeAz = Math.PI * 2.0 * sweepFrac;
        for (double latDeg : latDegs) {
            double latRad = Math.toRadians(latDeg);
            double cosL = Math.cos(latRad);
            double sinL = Math.sin(latRad);
            for (int layer = 0; layer < 2; layer++) {
                if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                    return;
                }
                boolean additive = layer == 1;
                double rLayer = additive ? Math.max(0.4, r - 0.02) : r;
                double hw = additive ? coreHalfW : outerHalfW;
                Vec3f[] posEdge = new Vec3f[latSegs + 1];
                Vec3f[] negEdge = new Vec3f[latSegs + 1];
                for (int i = 0; i <= latSegs; i++) {
                    double u = i / (double) latSegs;
                    double az = u * activeAz;
                    double sa = Math.sin(az);
                    double ca = Math.cos(az);
                    double cx = rLayer * cosL * sa;
                    double cy = yBase + rLayer * sinL;
                    double cz = centerZ + rLayer * cosL * ca;
                    double wx = -sinL * sa * hw;
                    double wy = cosL * hw;
                    double wz = -sinL * ca * hw;
                    posEdge[i] =
                            toSlashWorld(
                                    actorX,
                                    actorY,
                                    actorZ,
                                    bodyYawDeg,
                                    effPivotX,
                                    effPivotY,
                                    effPivotZ,
                                    cx + wx,
                                    cy + wy,
                                    cz + wz,
                                    tiltRad,
                                    rollRad,
                                    baseYawRad);
                    negEdge[i] =
                            toSlashWorld(
                                    actorX,
                                    actorY,
                                    actorZ,
                                    bodyYawDeg,
                                    effPivotX,
                                    effPivotY,
                                    effPivotZ,
                                    cx - wx,
                                    cy - wy,
                                    cz - wz,
                                    tiltRad,
                                    rollRad,
                                    baseYawRad);
                }
                emitEdgeStrip(quads, posEdge, negEdge, latSegs, trailStyle, additive);
            }
        }

        double[] lonDegs = new double[] {0.0, 45.0, 90.0, 135.0};
        double maxElevRad = Math.toRadians(88.0 * sweepFrac);
        for (double lonDeg : lonDegs) {
            for (int side = 0; side < 2; side++) {
                double azRad = Math.toRadians(lonDeg + side * 180.0);
                double sa = Math.sin(azRad);
                double ca = Math.cos(azRad);
                double tx = ca;
                double tz = -sa;
                for (int layer = 0; layer < 2; layer++) {
                    if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                        return;
                    }
                    boolean additive = layer == 1;
                    double rLayer = additive ? Math.max(0.4, r - 0.02) : r;
                    double hw = additive ? coreHalfW : outerHalfW;
                    Vec3f[] posEdge = new Vec3f[archSegs + 1];
                    Vec3f[] negEdge = new Vec3f[archSegs + 1];
                    for (int i = 0; i <= archSegs; i++) {
                        double u = i / (double) archSegs;
                        double elev = u * maxElevRad;
                        double ce = Math.cos(elev);
                        double se = Math.sin(elev);
                        double cx = rLayer * ce * sa;
                        double cy = yBase + rLayer * se;
                        double cz = centerZ + rLayer * ce * ca;
                        double wx = tx * hw;
                        double wz = tz * hw;
                        posEdge[i] =
                                toSlashWorld(
                                        actorX,
                                        actorY,
                                        actorZ,
                                        bodyYawDeg,
                                        effPivotX,
                                        effPivotY,
                                        effPivotZ,
                                        cx + wx,
                                        cy,
                                        cz + wz,
                                        tiltRad,
                                        rollRad,
                                        baseYawRad);
                        negEdge[i] =
                                toSlashWorld(
                                        actorX,
                                        actorY,
                                        actorZ,
                                        bodyYawDeg,
                                        effPivotX,
                                        effPivotY,
                                        effPivotZ,
                                        cx - wx,
                                        cy,
                                        cz - wz,
                                        tiltRad,
                                        rollRad,
                                        baseYawRad);
                    }
                    emitEdgeStrip(quads, posEdge, negEdge, archSegs, trailStyle, additive);
                }
            }
        }
    }

    private static void appendGridTrails(
            List<TrailQuad> quads,
            boolean reduceMotion,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            double pivotX,
            double pivotY,
            double pivotZ,
            double baseYawRad,
            double tiltDeg,
            double tiltRad,
            double rollRad,
            String anchor,
            double width,
            double radiusScale,
            double sweepFrac,
            TrailStyleSpec trailStyle,
            List<Vec3f> targets) {
        boolean cageMode = "feet".equals(anchor) || Math.abs(tiltDeg) >= 60.0;
        if (cageMode) {
            double r = 1.1 * radiusScale;
            double h = 2.1 * radiusScale * sweepFrac;
            double effPivotX = pivotX;
            double effPivotY = pivotY;
            double effPivotZ = pivotZ;
            double centerZ = "target".equals(anchor) ? 2.4 : 0.0;
            if ("target".equals(anchor) && !targets.isEmpty()) {
                Vec3f tLocal = worldToLocal(actorX, actorY, actorZ, bodyYawDeg, targets.get(0));
                effPivotX = tLocal.x();
                effPivotY = tLocal.y();
                effPivotZ = tLocal.z();
                centerZ = 0.0;
            }
            double yBase = -0.95;
            double outerHalfW = Math.max(0.08, width * 0.24) * 0.5;
            double coreHalfW = outerHalfW * 0.42;
            int pillarSegs =
                    reduceMotion ? REDUCED_GRID_PILLAR_SEGMENTS : NORMAL_GRID_PILLAR_SEGMENTS;
            int ringSegs = reduceMotion ? REDUCED_GRID_RING_SEGMENTS : NORMAL_GRID_RING_SEGMENTS;

            for (int k = 0; k < 6; k++) {
                double az = (k / 6.0) * Math.PI * 2.0;
                double sa = Math.sin(az);
                double ca = Math.cos(az);
                double px = r * sa;
                double pz = centerZ + r * ca;
                for (int plane = 0; plane < 2; plane++) {
                    double dirX = plane == 0 ? ca : sa;
                    double dirZ = plane == 0 ? -sa : ca;
                    for (int layer = 0; layer < 2; layer++) {
                        if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                            return;
                        }
                        boolean additive = layer == 1;
                        double hw = additive ? coreHalfW : outerHalfW;
                        Vec3f[] posEdge = new Vec3f[pillarSegs + 1];
                        Vec3f[] negEdge = new Vec3f[pillarSegs + 1];
                        for (int i = 0; i <= pillarSegs; i++) {
                            double u = i / (double) pillarSegs;
                            double ly = yBase + u * h;
                            double dx = dirX * hw;
                            double dz = dirZ * hw;
                            posEdge[i] =
                                    toSlashWorld(
                                            actorX,
                                            actorY,
                                            actorZ,
                                            bodyYawDeg,
                                            effPivotX,
                                            effPivotY,
                                            effPivotZ,
                                            px + dx,
                                            ly,
                                            pz + dz,
                                            0.0,
                                            rollRad,
                                            baseYawRad);
                            negEdge[i] =
                                    toSlashWorld(
                                            actorX,
                                            actorY,
                                            actorZ,
                                            bodyYawDeg,
                                            effPivotX,
                                            effPivotY,
                                            effPivotZ,
                                            px - dx,
                                            ly,
                                            pz - dz,
                                            0.0,
                                            rollRad,
                                            baseYawRad);
                        }
                        emitEdgeStrip(quads, posEdge, negEdge, pillarSegs, trailStyle, additive);
                    }
                }
            }

            double[] ringFracs = new double[] {0.30, 0.85};
            for (double rf : ringFracs) {
                double ly = yBase + h * rf;
                for (int layer = 0; layer < 2; layer++) {
                    if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                        return;
                    }
                    boolean additive = layer == 1;
                    double rLayer = additive ? Math.max(0.4, r - 0.02) : r;
                    double hw = (additive ? coreHalfW : outerHalfW) * 1.15;
                    Vec3f[] posEdge = new Vec3f[ringSegs + 1];
                    Vec3f[] negEdge = new Vec3f[ringSegs + 1];
                    for (int i = 0; i <= ringSegs; i++) {
                        double u = i / (double) ringSegs;
                        double az = u * Math.PI * 2.0;
                        double lx = rLayer * Math.sin(az);
                        double lz = centerZ + rLayer * Math.cos(az);
                        posEdge[i] =
                                toSlashWorld(
                                        actorX,
                                        actorY,
                                        actorZ,
                                        bodyYawDeg,
                                        effPivotX,
                                        effPivotY,
                                        effPivotZ,
                                        lx,
                                        ly + hw,
                                        lz,
                                        0.0,
                                        rollRad,
                                        baseYawRad);
                        negEdge[i] =
                                toSlashWorld(
                                        actorX,
                                        actorY,
                                        actorZ,
                                        bodyYawDeg,
                                        effPivotX,
                                        effPivotY,
                                        effPivotZ,
                                        lx,
                                        ly - hw,
                                        lz,
                                        0.0,
                                        rollRad,
                                        baseYawRad);
                    }
                    emitEdgeStrip(quads, posEdge, negEdge, ringSegs, trailStyle, additive);
                }
            }
            return;
        }

        double zFront = 0.7 + 1.4 * sweepFrac;
        double netW = 2.2 * radiusScale;
        double netH = 1.6 * radiusScale;
        double outerHalfW = Math.max(0.08, width * 0.26) * 0.5;
        double coreHalfW = outerHalfW * 0.42;
        int barSegs = reduceMotion ? REDUCED_GRID_NET_SEGMENTS : NORMAL_GRID_NET_SEGMENTS;

        for (int k = 0; k < 4; k++) {
            double nx = -1.0 + (2.0 * k) / 3.0;
            double bx = nx * (netW * 0.5);
            for (int plane = 0; plane < 2; plane++) {
                for (int layer = 0; layer < 2; layer++) {
                    if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                        return;
                    }
                    boolean additive = layer == 1;
                    double hw = additive ? coreHalfW : outerHalfW;
                    double dx = plane == 0 ? hw : 0.0;
                    double dz = plane == 1 ? hw : 0.0;
                    Vec3f[] posEdge = new Vec3f[barSegs + 1];
                    Vec3f[] negEdge = new Vec3f[barSegs + 1];
                    for (int i = 0; i <= barSegs; i++) {
                        double u = i / (double) barSegs;
                        double ny = -1.0 + 2.0 * u;
                        double by = ny * (netH * 0.5);
                        double bz = zFront - 0.16 * radiusScale * (nx * nx + ny * ny);
                        posEdge[i] =
                                toSlashWorld(
                                        actorX,
                                        actorY,
                                        actorZ,
                                        bodyYawDeg,
                                        pivotX,
                                        pivotY,
                                        pivotZ,
                                        bx + dx,
                                        by,
                                        bz + dz,
                                        tiltRad,
                                        rollRad,
                                        baseYawRad);
                        negEdge[i] =
                                toSlashWorld(
                                        actorX,
                                        actorY,
                                        actorZ,
                                        bodyYawDeg,
                                        pivotX,
                                        pivotY,
                                        pivotZ,
                                        bx - dx,
                                        by,
                                        bz - dz,
                                        tiltRad,
                                        rollRad,
                                        baseYawRad);
                    }
                    emitEdgeStrip(quads, posEdge, negEdge, barSegs, trailStyle, additive);
                }
            }
        }

        for (int k = 0; k < 4; k++) {
            double ny = -1.0 + (2.0 * k) / 3.0;
            double by = ny * (netH * 0.5);
            for (int plane = 0; plane < 2; plane++) {
                for (int layer = 0; layer < 2; layer++) {
                    if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                        return;
                    }
                    boolean additive = layer == 1;
                    double hw = additive ? coreHalfW : outerHalfW;
                    double dy = plane == 0 ? hw : 0.0;
                    double dz = plane == 1 ? hw : 0.0;
                    Vec3f[] posEdge = new Vec3f[barSegs + 1];
                    Vec3f[] negEdge = new Vec3f[barSegs + 1];
                    for (int i = 0; i <= barSegs; i++) {
                        double u = i / (double) barSegs;
                        double nx = -1.0 + 2.0 * u;
                        double bx = nx * (netW * 0.5);
                        double bz = zFront - 0.16 * radiusScale * (nx * nx + ny * ny);
                        posEdge[i] =
                                toSlashWorld(
                                        actorX,
                                        actorY,
                                        actorZ,
                                        bodyYawDeg,
                                        pivotX,
                                        pivotY,
                                        pivotZ,
                                        bx,
                                        by + dy,
                                        bz + dz,
                                        tiltRad,
                                        rollRad,
                                        baseYawRad);
                        negEdge[i] =
                                toSlashWorld(
                                        actorX,
                                        actorY,
                                        actorZ,
                                        bodyYawDeg,
                                        pivotX,
                                        pivotY,
                                        pivotZ,
                                        bx,
                                        by - dy,
                                        bz - dz,
                                        tiltRad,
                                        rollRad,
                                        baseYawRad);
                    }
                    emitEdgeStrip(quads, posEdge, negEdge, barSegs, trailStyle, additive);
                }
            }
        }
    }

    private static void appendRainBarsTrails(
            List<TrailQuad> quads,
            boolean reduceMotion,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            double pivotX,
            double pivotY,
            double pivotZ,
            double baseYawRad,
            double tiltRad,
            double rollRad,
            String anchor,
            double width,
            double radiusScale,
            double prog,
            TrailStyleSpec trailStyle,
            List<Vec3f> targets) {
        int barCount = reduceMotion ? REDUCED_RAIN_BARS : NORMAL_RAIN_BARS;
        int barSegs = reduceMotion ? REDUCED_RAIN_BAR_SEGMENTS : NORMAL_RAIN_BAR_SEGMENTS;
        double barLen = 2.05 * radiusScale;
        double outerHalfW = Math.max(0.12, width * 0.38) * 0.5;
        double coreHalfW = outerHalfW * 0.42;
        boolean surroundMode = "feet".equals(anchor) || "body".equals(anchor);
        boolean useRealTarget = !surroundMode && "target".equals(anchor) && !targets.isEmpty();
        double effPivotX = pivotX;
        double effPivotY = pivotY;
        double effPivotZ = pivotZ;
        if (useRealTarget) {
            Vec3f tLocal = worldToLocal(actorX, actorY, actorZ, bodyYawDeg, targets.get(0));
            effPivotX = tLocal.x();
            effPivotY = tLocal.y();
            effPivotZ = tLocal.z();
        }

        for (int b = 0; b < barCount; b++) {
            double baseX;
            double baseZ;
            if (surroundMode) {
                double az = (b / (double) barCount) * Math.PI * 2.0 + 0.35;
                double ringR = (0.85 + 0.65 * (b % 2 == 0 ? 1.0 : 0.65)) * radiusScale;
                baseX = Math.cos(az) * ringR;
                baseZ = Math.sin(az) * ringR;
            } else {
                double frac = barCount <= 1 ? 0.5 : (b / (double) (barCount - 1));
                baseX = (frac - 0.5) * 2.2 * radiusScale;
                double zOrder = ((b * 2) % barCount) / (double) Math.max(1, barCount - 1);
                baseZ = useRealTarget ? ((zOrder - 0.5) * 1.6) : (1.6 + zOrder * 1.6);
            }

            double stagger = ((b * 2) % barCount) * 0.05;
            double barProg = clamp((prog - stagger * 0.5) / (1.0 - stagger * 0.5), 0.0, 1.0);
            double yHead = 1.65 - barProg * 2.90;
            double dropLeadX = -(1.0 - barProg) * 1.6 * Math.sin(tiltRad);
            double dropLeadZ = (1.0 - barProg) * 1.0 * Math.sin(rollRad);
            double originX = baseX + dropLeadX;
            double originZ = baseZ + dropLeadZ;

            for (int plane = 0; plane < 2; plane++) {
                for (int layer = 0; layer < 2; layer++) {
                    if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                        return;
                    }
                    boolean additive = layer == 1;
                    double layerHalfW = additive ? coreHalfW : outerHalfW;
                    Vec3f[] posEdge = new Vec3f[barSegs + 1];
                    Vec3f[] negEdge = new Vec3f[barSegs + 1];
                    for (int i = 0; i <= barSegs; i++) {
                        double s = i / (double) barSegs;
                        double taper = Math.max(0.08, Math.sin(Math.pow(s, 0.65) * Math.PI));
                        double hw = layerHalfW * taper;
                        double localY = s * barLen;
                        double dx = plane == 0 ? hw : 0.0;
                        double dz = plane == 1 ? hw : 0.0;
                        double[] pRot = rotateZxy(dx, localY, dz, tiltRad, rollRad, 0.0);
                        double[] nRot = rotateZxy(-dx, localY, -dz, tiltRad, rollRad, 0.0);
                        posEdge[i] =
                                toSlashWorld(
                                        actorX,
                                        actorY,
                                        actorZ,
                                        bodyYawDeg,
                                        effPivotX,
                                        effPivotY,
                                        effPivotZ,
                                        originX + pRot[0],
                                        yHead + pRot[1],
                                        originZ + pRot[2],
                                        0.0,
                                        0.0,
                                        baseYawRad);
                        negEdge[i] =
                                toSlashWorld(
                                        actorX,
                                        actorY,
                                        actorZ,
                                        bodyYawDeg,
                                        effPivotX,
                                        effPivotY,
                                        effPivotZ,
                                        originX + nRot[0],
                                        yHead + nRot[1],
                                        originZ + nRot[2],
                                        0.0,
                                        0.0,
                                        baseYawRad);
                    }
                    emitEdgeStrip(quads, posEdge, negEdge, barSegs, trailStyle, additive);
                }
            }
        }
    }

    private static void appendCrescentLayer(
            List<TrailQuad> quads,
            int segs,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            double bodyLx,
            double centerY,
            double bodyLz,
            double baseYaw,
            double activeArc,
            double outerRadius,
            double radiusScale,
            double offsetFromOuter,
            double radialThick,
            double tiltSpan,
            double bankY,
            double bankScale,
            float tiltDeg,
            float rollDeg,
            double minTaper,
            TrailStyleSpec trailStyle,
            boolean additive) {
        boolean explicitTilt = Float.isFinite(tiltDeg);
        double tiltRad = explicitTilt ? Math.toRadians(tiltDeg) : 0.0;
        double rollRad = Math.toRadians(rollDeg);

        Vec3f[] outerWorld = new Vec3f[segs + 1];
        Vec3f[] innerWorld = new Vec3f[segs + 1];
        for (int i = 0; i <= segs; i++) {
            double u = i / (double) segs;
            double ang = (-0.5 + u) * activeArc;
            double sx = Math.sin(ang);
            double cz = Math.cos(ang);
            double taper = Math.max(minTaper, crescentTaper(u));
            double rOut = outerRadius - offsetFromOuter * taper;
            double rIn = Math.max(0.45 * radiusScale, rOut - radialThick * taper);

            double ox = sx * rOut;
            double ix = sx * rIn;
            double oz = cz * rOut;
            double iz = cz * rIn;
            double oy = 0.0;
            double iy = 0.0;
            if (!explicitTilt) {
                double yOff = (u - 0.5) * tiltSpan;
                double bankOff = bankY * (0.5 + 0.5 * taper) * bankScale;
                oy = yOff + bankOff;
                iy = yOff - bankOff;
            }
            double[] ro = rotateZxy(ox, oy, oz, tiltRad, rollRad, baseYaw);
            double[] ri = rotateZxy(ix, iy, iz, tiltRad, rollRad, baseYaw);
            ox = ro[0];
            oy = ro[1];
            oz = ro[2];
            ix = ri[0];
            iy = ri[1];
            iz = ri[2];

            outerWorld[i] =
                    localToWorld(
                            actorX,
                            actorY,
                            actorZ,
                            bodyYawDeg,
                            (float) (bodyLx + ox),
                            (float) (centerY + oy),
                            (float) (bodyLz + oz));
            innerWorld[i] =
                    localToWorld(
                            actorX,
                            actorY,
                            actorZ,
                            bodyYawDeg,
                            (float) (bodyLx + ix),
                            (float) (centerY + iy),
                            (float) (bodyLz + iz));
        }
        for (int i = 0; i < segs; i++) {
            if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
                return;
            }
            float u0 = i / (float) segs;
            float u1 = (i + 1) / (float) segs;
            addTrailQuad(
                    quads,
                    buildStyledTrailQuad(
                            outerWorld[i],
                            outerWorld[i + 1],
                            innerWorld[i + 1],
                            innerWorld[i],
                            u0,
                            u1,
                            trailStyle,
                            additive));
        }
    }

    private static double crescentTaper(double u) {
        double raw = Math.pow(Math.max(1e-4, u), 0.85) * Math.pow(Math.max(1e-4, 1.0 - u), 0.5);
        return Math.max(0.05, Math.min(1.0, raw / 0.41));
    }

    private static boolean isLimbTrailAnchor(String anchor) {
        if (anchor == null) {
            return false;
        }
        return switch (anchor.trim().toLowerCase(Locale.ROOT)) {
            case "weapon",
                    "leftarm",
                    "left_arm",
                    "leftforearm",
                    "left_forearm",
                    "lefthand",
                    "left_hand",
                    "rightforearm",
                    "right_forearm",
                    "righthand",
                    "right_hand",
                    "hand",
                    "leftweapon",
                    "left_weapon" ->
                    true;
            default -> false;
        };
    }

    private static boolean isWeaponAnchorName(String anchor) {
        if (anchor == null) {
            return false;
        }
        return switch (anchor.trim().toLowerCase(Locale.ROOT)) {
            case "weapon", "leftweapon", "left_weapon" -> true;
            default -> false;
        };
    }

    private static Vec3f resolveAnchorLocal(
            EvaluatedFrame ef,
            String anchor,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            List<Vec3f> targets) {
        if (anchor != null
                && "target".equalsIgnoreCase(anchor.trim())
                && targets != null
                && !targets.isEmpty()) {
            return worldToLocal(actorX, actorY, actorZ, bodyYawDeg, targets.get(0));
        }
        return resolveLocalAnchor(ef, anchor);
    }

    /**
     * Resolves an actor-local 3D VFX anchor position (in blocks, {@code +Y} up, {@code +Z} forward,
     * {@code +X} actor-left) using full V2 13-bone forward kinematics ({@code root}, {@code body}
     * torso FK, split forearms/shins, and {@code hand}/{@code root}-space weapons).
     */
    public static Vec3f resolveLocalAnchor(EvaluatedFrame ef, String anchor) {
        if (ef == null) {
            return new Vec3f(0f, 1.0f, 0f);
        }
        String norm = anchor == null ? "" : anchor.trim().toLowerCase(Locale.ROOT);
        boolean clipHasRootPos = ef.hasAnyRootPos();
        BonePose root = ef.bone("root");
        BonePose body = ef.bone("body");
        Vec3f effRoot = effectiveRootPos(clipHasRootPos, root, body);
        Vec3f localBody = useBodyAsRootFallback(clipHasRootPos, root) ? Vec3f.ZERO : body.pos();
        return switch (norm) {
            case "body", "chest", "torso" -> {
                double[] inBody = rotateYxz(0.0, 0.35, 0.0, body.rot());
                double[] out =
                        applyRootTransform(
                                effRoot,
                                root,
                                localBody.x() + inBody[0],
                                0.75 + localBody.y() + inBody[1],
                                localBody.z() + inBody[2]);
                yield toVec3f(out);
            }
            case "head" -> {
                BonePose head = ef.bone("head");
                double[] inHead = rotateYxz(0.0, 0.20, 0.0, head.rot());
                double[] inBody =
                        rotateYxz(
                                head.pos().x() + inHead[0],
                                0.75 + head.pos().y() + inHead[1],
                                head.pos().z() + inHead[2],
                                body.rot());
                double[] out =
                        applyRootTransform(
                                effRoot,
                                root,
                                localBody.x() + inBody[0],
                                0.75 + localBody.y() + inBody[1],
                                localBody.z() + inBody[2]);
                yield toVec3f(out);
            }
            case "target" -> new Vec3f(0f, 1.15f, 3.0f);
            case "weapon" -> {
                BonePose rightArm = ef.bone("rightArm");
                BonePose rightForearm = ef.bone("rightForearm");
                BonePose weapon = ef.bone("weapon");
                yield toVec3f(
                        transformWeaponAnchor(
                                clipHasRootPos, root, body, rightArm, rightForearm, weapon, true));
            }
            case "left_weapon", "leftweapon" -> {
                BonePose leftArm = ef.bone("leftArm");
                BonePose leftForearm = ef.bone("leftForearm");
                BonePose leftWeapon = ef.bone("leftWeapon");
                yield toVec3f(
                        transformWeaponAnchor(
                                clipHasRootPos, root, body, leftArm, leftForearm, leftWeapon, false));
            }
            case "hand",
                    "right_hand",
                    "righthand",
                    "rightarm",
                    "right_arm",
                    "rightforearm",
                    "right_forearm" -> {
                BonePose rightArm = ef.bone("rightArm");
                BonePose rightForearm = ef.bone("rightForearm");
                yield toVec3f(
                        transformWristPoint(
                                clipHasRootPos,
                                root,
                                body,
                                rightArm,
                                rightForearm,
                                true,
                                0.0,
                                0.0,
                                0.0));
            }
            case "left_hand",
                    "lefthand",
                    "leftarm",
                    "left_arm",
                    "leftforearm",
                    "left_forearm" -> {
                BonePose leftArm = ef.bone("leftArm");
                BonePose leftForearm = ef.bone("leftForearm");
                yield toVec3f(
                        transformWristPoint(
                                clipHasRootPos,
                                root,
                                body,
                                leftArm,
                                leftForearm,
                                false,
                                0.0,
                                0.0,
                                0.0));
            }
            case "right_foot", "rightfoot", "rightshin", "right_shin" -> {
                BonePose rightLeg = ef.bone("rightLeg");
                BonePose rightShin = ef.bone("rightShin");
                yield toVec3f(
                        transformLegFootPoint(clipHasRootPos, root, body, rightLeg, rightShin, -0.125));
            }
            case "left_foot", "leftfoot", "leftshin", "left_shin" -> {
                BonePose leftLeg = ef.bone("leftLeg");
                BonePose leftShin = ef.bone("leftShin");
                yield toVec3f(
                        transformLegFootPoint(clipHasRootPos, root, body, leftLeg, leftShin, 0.125));
            }
            case "rightleg", "right_leg" -> {
                BonePose rightLeg = ef.bone("rightLeg");
                BonePose rightShin = ef.bone("rightShin");
                yield toVec3f(
                        transformLegKneePoint(clipHasRootPos, root, body, rightLeg, rightShin, -0.125));
            }
            case "leftleg", "left_leg" -> {
                BonePose leftLeg = ef.bone("leftLeg");
                BonePose leftShin = ef.bone("leftShin");
                yield toVec3f(
                        transformLegKneePoint(clipHasRootPos, root, body, leftLeg, leftShin, 0.125));
            }
            case "feet" -> {
                if (!useBodyAsRootFallback(clipHasRootPos, root)) {
                    yield toVec3f(applyRootTransform(effRoot, root, 0.0, 0.08, 0.0));
                }
                double fy = Math.max(0.05, 0.08 + body.pos().y() * 0.2);
                Vec3f horizRoot =
                        new Vec3f(
                                (float) clamp(body.pos().x(), -RigPoseMapper.MAX_ROOT_WORLD_OFFSET, RigPoseMapper.MAX_ROOT_WORLD_OFFSET),
                                0f,
                                (float) clamp(body.pos().z(), -RigPoseMapper.MAX_ROOT_WORLD_OFFSET, RigPoseMapper.MAX_ROOT_WORLD_OFFSET));
                yield toVec3f(applyRootTransform(horizRoot, root, 0.0, fy, 0.0));
            }
            case "root", "actorroot", "actor_root" ->
                    new Vec3f(
                            effRoot.x(),
                            effRoot.y() + RigPoseMapper.ROOT_ROTATION_PIVOT_Y,
                            effRoot.z());
            default -> new Vec3f(0f, 1.0f, 0f);
        };
    }

    private static boolean useBodyAsRootFallback(boolean clipHasRootPos, BonePose root) {
        return !clipHasRootPos && !isNonZeroVec(root.pos());
    }

    private static Vec3f effectiveRootPos(boolean clipHasRootPos, BonePose root, BonePose body) {
        Vec3f src = useBodyAsRootFallback(clipHasRootPos, root) ? body.pos() : root.pos();
        return new Vec3f(
                (float) clamp(src.x(), -RigPoseMapper.MAX_ROOT_WORLD_OFFSET, RigPoseMapper.MAX_ROOT_WORLD_OFFSET),
                (float) clamp(src.y(), -RigPoseMapper.MAX_ROOT_WORLD_OFFSET, RigPoseMapper.MAX_ROOT_WORLD_OFFSET),
                (float) clamp(src.z(), -RigPoseMapper.MAX_ROOT_WORLD_OFFSET, RigPoseMapper.MAX_ROOT_WORLD_OFFSET));
    }

    private static double[] applyRootTransform(
            Vec3f effRootPos, BonePose root, double x, double y, double z) {
        double pivotY = RigPoseMapper.ROOT_ROTATION_PIVOT_Y;
        Vec3f s = root.scale();
        double sx = clamp(s.x(), RigPoseMapper.MIN_ROOT_SCALE, RigPoseMapper.MAX_ROOT_SCALE);
        double sy = clamp(s.y(), RigPoseMapper.MIN_ROOT_SCALE, RigPoseMapper.MAX_ROOT_SCALE);
        double sz = clamp(s.z(), RigPoseMapper.MIN_ROOT_SCALE, RigPoseMapper.MAX_ROOT_SCALE);
        double[] rot = rotateYxz(x * sx, (y - pivotY) * sy, z * sz, root.rot());
        return new double[] {
            effRootPos.x() + rot[0],
            pivotY + effRootPos.y() + rot[1],
            effRootPos.z() + rot[2]
        };
    }

    private static double[] transformWeaponAnchor(
            boolean clipHasRootPos,
            BonePose root,
            BonePose body,
            BonePose arm,
            BonePose forearm,
            BonePose weapon,
            boolean rightSide) {
        double sz = weapon.scale().z();
        double extraZ = sz > 1.0 ? ((sz - 1.0) * 0.45) / sz : 0.0;
        return transformWeaponPoint(
                clipHasRootPos, root, body, arm, forearm, weapon, rightSide, 0.0, 0.0, extraZ);
    }

    private static double[] transformWeaponPoint(
            boolean clipHasRootPos,
            BonePose root,
            BonePose body,
            BonePose arm,
            BonePose forearm,
            BonePose weapon,
            boolean rightSide,
            double px,
            double py,
            double pz) {
        Vec3f ws = weapon.scale();
        double[] inWeapon = rotateYxz(px * ws.x(), py * ws.y(), pz * ws.z(), weapon.rot());
        if (MotionTimeline.SPACE_ROOT.equals(weapon.space())) {
            // Detached space="root" attaches to actorRoot (effRootPos ONLY), staying upright and
            // unscaled independently of root.rot somersaults and root.scale, matching viewer3d.js.
            Vec3f effRoot = effectiveRootPos(clipHasRootPos, root, body);
            return new double[] {
                effRoot.x() + weapon.pos().x() + inWeapon[0],
                effRoot.y() + weapon.pos().y() + inWeapon[1],
                effRoot.z() + weapon.pos().z() + inWeapon[2]
            };
        }
        return transformWristPoint(
                clipHasRootPos,
                root,
                body,
                arm,
                forearm,
                rightSide,
                weapon.pos().x() + inWeapon[0],
                weapon.pos().y() + inWeapon[1],
                weapon.pos().z() + inWeapon[2]);
    }

    private static double[] transformWristPoint(
            boolean clipHasRootPos,
            BonePose root,
            BonePose body,
            BonePose arm,
            BonePose forearm,
            boolean rightSide,
            double px,
            double py,
            double pz) {
        double shoulderX = rightSide ? -0.375 : 0.375;
        double[] inForearm = rotateYxz(px, -0.3125 + py, 0.08 + pz, forearm.rot());
        double[] inArm =
                rotateYxz(
                        forearm.pos().x() + inForearm[0],
                        -0.25 + forearm.pos().y() + inForearm[1],
                        forearm.pos().z() + inForearm[2],
                        arm.rot());
        double[] inBody =
                rotateYxz(
                        shoulderX + arm.pos().x() + inArm[0],
                        0.625 + arm.pos().y() + inArm[1],
                        arm.pos().z() + inArm[2],
                        body.rot());
        Vec3f effRoot = effectiveRootPos(clipHasRootPos, root, body);
        Vec3f localBody = useBodyAsRootFallback(clipHasRootPos, root) ? Vec3f.ZERO : body.pos();
        return applyRootTransform(
                effRoot,
                root,
                localBody.x() + inBody[0],
                0.75 + localBody.y() + inBody[1],
                localBody.z() + inBody[2]);
    }

    private static double[] transformLegFootPoint(
            boolean clipHasRootPos,
            BonePose root,
            BonePose body,
            BonePose thigh,
            BonePose shin,
            double hipX) {
        double[] inShin = rotateYxz(0.0, -0.375, 0.0, shin.rot());
        double[] inThigh =
                rotateYxz(
                        shin.pos().x() + inShin[0],
                        -0.375 + shin.pos().y() + inShin[1],
                        shin.pos().z() + inShin[2],
                        thigh.rot());
        Vec3f effRoot = effectiveRootPos(clipHasRootPos, root, body);
        double lx = hipX + thigh.pos().x() + inThigh[0];
        double ly = 0.75 + thigh.pos().y() + inThigh[1];
        double lz = thigh.pos().z() + inThigh[2];
        return applyRootTransform(effRoot, root, lx, ly, lz);
    }

    private static double[] transformLegKneePoint(
            boolean clipHasRootPos,
            BonePose root,
            BonePose body,
            BonePose thigh,
            BonePose shin,
            double hipX) {
        double[] inThigh =
                rotateYxz(shin.pos().x(), -0.375 + shin.pos().y(), shin.pos().z(), thigh.rot());
        Vec3f effRoot = effectiveRootPos(clipHasRootPos, root, body);
        double lx = hipX + thigh.pos().x() + inThigh[0];
        double ly = 0.75 + thigh.pos().y() + inThigh[1];
        double lz = thigh.pos().z() + inThigh[2];
        return applyRootTransform(effRoot, root, lx, ly, lz);
    }

    private static Vec3f toVec3f(double[] coords) {
        return new Vec3f((float) coords[0], (float) coords[1], (float) coords[2]);
    }

    private static boolean isNonZeroVec(Vec3f v) {
        if (v == null) {
            return false;
        }
        return Math.abs(v.x()) + Math.abs(v.y()) + Math.abs(v.z()) > 1e-5f;
    }

    /** Applies {@code R_y(yawYRad) * R_x(rollXRad) * R_z(tiltZRad)}. */
    private static double[] rotateZxy(
            double x, double y, double z, double tiltZRad, double rollXRad, double yawYRad) {
        double cz = Math.cos(tiltZRad);
        double sz = Math.sin(tiltZRad);
        double x1 = x * cz - y * sz;
        double y1 = x * sz + y * cz;
        double cx = Math.cos(rollXRad);
        double sx = Math.sin(rollXRad);
        double y2 = y1 * cx - z * sx;
        double z2 = y1 * sx + z * cx;
        double cy = Math.cos(yawYRad);
        double sy = Math.sin(yawYRad);
        double x3 = x1 * cy + z2 * sy;
        double z3 = -x1 * sy + z2 * cy;
        return new double[] {x3, y2, z3};
    }

    private static void addTrailQuad(List<TrailQuad> quads, TrailQuad q) {
        if (quads.size() >= MAX_TRAIL_QUADS_PER_ACTOR) {
            return;
        }
        if (isFiniteVec(q.v0())
                && isFiniteVec(q.v1())
                && isFiniteVec(q.v2())
                && isFiniteVec(q.v3())) {
            quads.add(q);
        }
    }

    private static boolean isFiniteVec(Vec3f v) {
        return v != null
                && Float.isFinite(v.x())
                && Float.isFinite(v.y())
                && Float.isFinite(v.z());
    }

    private static double distanceSq(Vec3f a, Vec3f b) {
        double dx = a.x() - b.x();
        double dy = a.y() - b.y();
        double dz = a.z() - b.z();
        return dx * dx + dy * dy + dz * dz;
    }

    /** Applies Three.js {@code Euler(..., 'YXZ')} rotation in degrees: {@code R_y * R_x * R_z}. */
    private static double[] rotateYxz(double x, double y, double z, Vec3f rotDeg) {
        double rx = Math.toRadians(rotDeg.x());
        double ry = Math.toRadians(rotDeg.y());
        double rz = Math.toRadians(rotDeg.z());

        double cz = Math.cos(rz);
        double sz = Math.sin(rz);
        double x1 = x * cz - y * sz;
        double y1 = x * sz + y * cz;
        double z1 = z;

        double cx = Math.cos(rx);
        double sx = Math.sin(rx);
        double x2 = x1;
        double y2 = y1 * cx - z1 * sx;
        double z2 = y1 * sx + z1 * cx;

        double cy = Math.cos(ry);
        double sy = Math.sin(ry);
        double x3 = x2 * cy + z2 * sy;
        double y3 = y2;
        double z3 = -x2 * sy + z2 * cy;
        return new double[] {x3, y3, z3};
    }

    private static final class Mulberry32 {
        private int state;

        Mulberry32(int seed) {
            this.state = seed;
        }

        double nextDouble() {
            state += 0x6d2b79f5;
            int t = (state ^ (state >>> 15)) * (1 | state);
            t = (t + ((t ^ (t >>> 7)) * (61 | t))) ^ t;
            return Integer.toUnsignedLong(t ^ (t >>> 14)) / 4294967296.0;
        }
    }

    // =========================================================================
    // V4 Lv2: Ground Decals (2x2 decal_atlas.png)
    // =========================================================================

    private record DecalSpec(
            int tile,
            double radius,
            double rotSpeed,
            String anchor,
            int rgb,
            double startFrame,
            double endFrame) {}

    /**
     * Generates dual-layer ground decal quads (body {@code additive=false} at {@code actorY+0.03}
     * + counter-rotated glowing core {@code additive=true} at {@code actorY+0.04}) using the 2x2
     * {@code decal_atlas.png} tile grid across all 6 jobs' signature skills.
     */
    public static List<DecalQuad> buildGroundDecals(
            MotionTimeline clip,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            List<Vec3f> targetPoints,
            boolean reduceMotion) {
        if (clip == null || !Double.isFinite(frame)) {
            return List.of();
        }
        List<DecalSpec> specs = resolveDecalSpecs(clip);
        if (specs.isEmpty()) {
            return List.of();
        }
        List<Vec3f> targets = sanitizeTargetPoints(actorX, actorY, actorZ, targetPoints);
        float ax = finiteOrZero(actorX);
        float ay = finiteOrZero(actorY);
        float az = finiteOrZero(actorZ);
        double yawRad = Math.toRadians(finiteOrZero(bodyYawDeg));

        List<DecalQuad> out = new ArrayList<>(specs.size() * 2);
        for (DecalSpec spec : specs) {
            if (out.size() >= MAX_DECAL_QUADS_PER_ACTOR) {
                break;
            }
            if (frame < spec.startFrame() || frame > spec.endFrame()) {
                continue;
            }
            double span = Math.max(1.0, spec.endFrame() - spec.startFrame());
            double prog = clamp((frame - spec.startFrame()) / span, 0.0, 1.0);
            double grow = 0.35 + 0.65 * smoothstep01(prog / 0.22);
            double env =
                    Math.max(0.12, smoothstep01(prog / 0.16) * smoothstep01((1.0 - prog) / 0.24));

            Vec3f centerWorld;
            if ("target".equals(spec.anchor())) {
                if (!targets.isEmpty()) {
                    centerWorld = targets.get(0);
                } else {
                    centerWorld = localToWorld(ax, ay, az, bodyYawDeg, 0f, 0f, 2.6f);
                }
            } else {
                centerWorld = new Vec3f(ax, ay, az);
            }
            double cx = centerWorld.x();
            double cz = centerWorld.z();

            int tile = spec.tile() & 3;
            int col = tile & 1;
            int row = (tile >>> 1) & 1;
            float u0 = col * 0.5f;
            float u1 = u0 + 0.5f;
            float v0Uv = row * 0.5f;
            float v1Uv = v0Uv + 0.5f;

            double rBody = spec.radius() * grow;
            double rCore = rBody * 0.72;
            double bodyAngle = yawRad + (reduceMotion ? 0.0 : prog * spec.rotSpeed() * Math.PI);
            double coreAngle =
                    bodyAngle
                            - (reduceMotion
                                    ? Math.PI * 0.25
                                    : prog * spec.rotSpeed() * Math.PI * 0.65 + Math.PI * 0.25);

            int bodyAlpha = (int) Math.round((reduceMotion ? 150.0 : 210.0) * env);
            int coreAlpha = (int) Math.round((reduceMotion ? 120.0 : 185.0) * env);
            int bodyArgb = (clampByte(bodyAlpha) << 24) | (spec.rgb() & 0xFFFFFF);
            int coreRgb = lerpRgb(spec.rgb(), 0xFFFFFF, 0.45);
            int coreArgb = (clampByte(coreAlpha) << 24) | coreRgb;

            addDecalQuad(
                    out,
                    createHorizontalDecalQuad(
                            cx, ay + 0.03f, cz, rBody, bodyAngle, u0, v0Uv, u1, v1Uv, bodyArgb,
                            false));
            addDecalQuad(
                    out,
                    createHorizontalDecalQuad(
                            cx, ay + 0.04f, cz, rCore, coreAngle, u0, v0Uv, u1, v1Uv, coreArgb,
                            true));
        }
        return Collections.unmodifiableList(out);
    }

    private static List<DecalSpec> resolveDecalSpecs(MotionTimeline clip) {
        String id = clip.id().toLowerCase(Locale.ROOT);
        double tf = clip.totalFrames();
        return switch (id) {
            case "warrior_guard" ->
                    List.of(new DecalSpec(DECAL_SANCTUM_SEAL, 1.75, 0.55, "feet", 0xF59E0B, 5.0, Math.min(36.0, tf)));
            case "warrior_slam" ->
                    List.of(new DecalSpec(DECAL_CRACK_IMPACT, 2.20, 0.20, "target", 0xF97316, 14.0, Math.max(15.0, tf - 2.0)));
            case "warrior_whirlwind" ->
                    List.of(new DecalSpec(DECAL_CRACK_IMPACT, 2.10, 1.45, "feet", 0xF97316, 8.0, Math.max(9.0, tf - 4.0)));
            case "warrior_warcry" ->
                    List.of(new DecalSpec(DECAL_SANCTUM_SEAL, 2.15, 0.70, "feet", 0xFACC15, 6.0, Math.max(7.0, tf - 4.0)));
            case "warrior_counter" ->
                    List.of(new DecalSpec(DECAL_SANCTUM_SEAL, 1.60, 0.90, "feet", 0xFBBF24, 4.0, Math.max(5.0, tf - 2.0)));
            case "warrior_ult", "warrior_ult_evolved" ->
                    List.of(new DecalSpec(DECAL_CRACK_IMPACT, 2.40, 0.30, "target", 0xEF4444, 16.0, Math.max(17.0, tf - 4.0)));

            case "hunter_rapid" ->
                    List.of(new DecalSpec(DECAL_CRACK_IMPACT, 1.55, 0.35, "target", 0xFDE047, 30.0, 40.0));
            case "hunter_trap" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 1.65, 0.85, "feet", 0x38BDF8, 10.0, Math.max(11.0, tf - 2.0)));
            case "hunter_mark" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 1.50, 1.10, "target", 0xF43F5E, 8.0, Math.max(9.0, tf - 2.0)));
            case "hunter_rain" ->
                    List.of(new DecalSpec(DECAL_CRACK_IMPACT, 2.15, 0.25, "target", 0x10B981, 12.0, Math.max(13.0, tf - 2.0)));
            case "hunter_net" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 1.85, 0.65, "target", 0x22D3EE, 10.0, Math.max(11.0, tf - 2.0)));
            case "hunter_blast" ->
                    List.of(new DecalSpec(DECAL_CRACK_IMPACT, 2.05, 0.25, "target", 0xF97316, 13.0, Math.max(14.0, tf - 2.0)));
            case "hunter_ult" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 2.30, 0.90, "feet", 0xF59E0B, 6.0, Math.max(7.0, tf - 4.0)));
            case "hunter_ult_evolved" ->
                    List.of(
                            new DecalSpec(DECAL_MAGIC_CIRCLE, 2.35, 0.95, "feet", 0xF59E0B, 6.0, Math.max(7.0, tf - 4.0)),
                            new DecalSpec(DECAL_CRACK_IMPACT, 2.25, 0.30, "target", 0xEF4444, 28.0, Math.min(68.0, tf)));

            case "mage_frost_nova" ->
                    List.of(new DecalSpec(DECAL_FROST_STAR, 2.25, 0.65, "feet", 0x7DD3FC, 14.0, Math.min(39.0, tf)));
            case "mage_sanctuary" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 2.30, 0.70, "feet", 0x60A5FA, 6.0, Math.max(7.0, tf - 4.0)));
            case "mage_gravity" ->
                    List.of(new DecalSpec(DECAL_FROST_STAR, 2.10, -1.15, "target", 0xA855F7, 10.0, Math.max(11.0, tf - 4.0)));
            case "mage_fireball" ->
                    List.of(new DecalSpec(DECAL_CRACK_IMPACT, 1.75, 0.25, "target", 0xF97316, 16.0, Math.min(34.0, tf)));
            case "mage_chain_lightning" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 1.65, 1.40, "target", 0x38E8FF, 12.0, Math.min(33.0, tf)));
            case "mage_arcane_orb" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 1.80, 0.95, "target", 0xC084FC, 10.0, Math.max(11.0, tf - 4.0)));
            case "mage_ult", "mage_ult_evolved" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 2.40, 0.90, "target", 0xA855F7, 10.0, Math.max(11.0, tf - 4.0)));

            case "assassin_smoke" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 1.95, 0.50, "feet", 0x94A3B8, 6.0, Math.max(7.0, tf - 4.0)));
            case "assassin_detonate" ->
                    List.of(new DecalSpec(DECAL_CRACK_IMPACT, 1.90, 0.30, "target", 0xF43F5E, 12.0, Math.max(13.0, tf - 2.0)));
            case "assassin_ult", "assassin_ult_evolved" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 2.20, 1.35, "target", 0xA855F7, 10.0, Math.max(11.0, tf - 4.0)));

            case "priest_smite" ->
                    List.of(new DecalSpec(DECAL_CRACK_IMPACT, 2.05, 0.25, "target", 0xFDE047, 14.0, Math.min(34.0, tf)));
            case "priest_aegis" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 1.90, 0.65, "feet", 0xFACC15, 6.0, Math.max(7.0, tf - 4.0)));
            case "priest_heal" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 2.10, 0.75, "feet", 0x86EFAC, 6.0, Math.max(7.0, tf - 4.0)));
            case "priest_bloom" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 2.15, 0.85, "feet", 0xFBCFE8, 6.0, Math.max(7.0, tf - 4.0)));
            case "priest_purify", "priest_blessing" ->
                    List.of(new DecalSpec(DECAL_SANCTUM_SEAL, 1.85, 0.65, "feet", 0xFDE047, 6.0, Math.max(7.0, tf - 4.0)));
            case "priest_ult", "priest_ult_evolved" ->
                    List.of(new DecalSpec(DECAL_SANCTUM_SEAL, 2.40, 0.75, "target", 0xFDE047, 12.0, Math.max(13.0, tf - 4.0)));

            case "necromancer_summon" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 2.05, 0.85, "feet", 0x34D399, 6.0, Math.max(7.0, tf - 4.0)));
            case "necromancer_curse" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 1.75, -0.90, "target", 0xA855F7, 8.0, Math.max(9.0, tf - 4.0)));
            case "necromancer_frost_scythe" ->
                    List.of(new DecalSpec(DECAL_FROST_STAR, 1.95, 0.80, "target", 0x38BDF8, 10.0, Math.max(11.0, tf - 4.0)));
            case "necromancer_bone_prison" ->
                    List.of(new DecalSpec(DECAL_CRACK_IMPACT, 1.90, 0.20, "target", 0xCBD5E1, 10.0, Math.max(11.0, tf - 4.0)));
            case "necromancer_corpse_burst" ->
                    List.of(new DecalSpec(DECAL_CRACK_IMPACT, 2.15, 0.25, "target", 0x34D399, 12.0, Math.max(13.0, tf - 4.0)));
            case "necromancer_wraith_armor" ->
                    List.of(new DecalSpec(DECAL_SANCTUM_SEAL, 1.70, -0.65, "feet", 0x34D399, 6.0, Math.max(7.0, tf - 4.0)));
            case "necromancer_ult", "necromancer_ult_evolved" ->
                    List.of(new DecalSpec(DECAL_MAGIC_CIRCLE, 2.40, -0.95, "feet", 0x10B981, 8.0, Math.max(9.0, tf - 4.0)));
            default -> List.of();
        };
    }

    private static DecalQuad createHorizontalDecalQuad(
            double cx,
            float y,
            double cz,
            double radius,
            double angleRad,
            float u0,
            float v0Uv,
            float u1,
            float v1Uv,
            int argb,
            boolean additive) {
        double c = Math.cos(angleRad) * radius;
        double s = Math.sin(angleRad) * radius;
        // Local corners (-1,-1), (+1,-1), (+1,+1), (-1,+1) rotated around Y
        Vec3f v0 = new Vec3f((float) (cx - c + s), y, (float) (cz - s - c));
        Vec3f v1 = new Vec3f((float) (cx + c + s), y, (float) (cz + s - c));
        Vec3f v2 = new Vec3f((float) (cx + c - s), y, (float) (cz + s + c));
        Vec3f v3 = new Vec3f((float) (cx - c - s), y, (float) (cz - s + c));
        return new DecalQuad(v0, v1, v2, v3, u0, v0Uv, u1, v1Uv, argb, additive);
    }

    private static void addDecalQuad(List<DecalQuad> out, DecalQuad q) {
        if (out.size() >= MAX_DECAL_QUADS_PER_ACTOR) {
            return;
        }
        if (isFiniteVec(q.v0())
                && isFiniteVec(q.v1())
                && isFiniteVec(q.v2())
                && isFiniteVec(q.v3())) {
            out.add(q);
        }
    }

    // =========================================================================
    // V4 Lv2: 3D Volumetric Primitive Meshes
    // =========================================================================

    /**
     * Generates 3D faceted volumetric primitive meshes ({@code CRYSTAL_SPIKES}, {@code SHOCK_SPHERE},
     * {@code JUDGMENT_BEAM}, {@code SHIELD_PRISM}) capped at {@value #MAX_MESH_QUADS_PER_ACTOR}
     * (and halved/simplified under {@code reduceMotion}).
     */
    public static List<MeshQuad> buildVolumetricMeshes(
            MotionTimeline clip,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            List<Vec3f> targetPoints,
            boolean reduceMotion) {
        if (clip == null || !Double.isFinite(frame)) {
            return List.of();
        }
        String id = clip.id().toLowerCase(Locale.ROOT);
        double tf = clip.totalFrames();
        List<Vec3f> targets = sanitizeTargetPoints(actorX, actorY, actorZ, targetPoints);
        float ax = finiteOrZero(actorX);
        float ay = finiteOrZero(actorY);
        float az = finiteOrZero(actorZ);
        float yaw = finiteOrZero(bodyYawDeg);
        int cap = reduceMotion ? (MAX_MESH_QUADS_PER_ACTOR / 2) : MAX_MESH_QUADS_PER_ACTOR;
        List<MeshQuad> out = new ArrayList<>();

        switch (id) {
            // 1. CRYSTAL_SPIKES
            case "mage_frost_nova" ->
                    appendCrystalSpikes(
                            out, cap, frame, 15.0, Math.min(38.0, tf),
                            ax, ay, az, yaw, targets, false, 1.65, 1.85, 0.28,
                            0x7DD3FC, 0xE0F2FE, reduceMotion);
            case "warrior_slam" ->
                    appendCrystalSpikes(
                            out, cap, frame, 14.0, Math.max(15.0, tf - 2.0),
                            ax, ay, az, yaw, targets, true, 1.55, 1.65, 0.32,
                            0xF97316, 0xFEF08A, reduceMotion);
            case "necromancer_bone_prison" ->
                    appendCrystalSpikes(
                            out, cap, frame, 10.0, Math.max(11.0, tf - 2.0),
                            ax, ay, az, yaw, targets, true, 1.35, 2.10, -0.14,
                            0xCBD5E1, 0x6EE7B7, reduceMotion);
            case "hunter_trap" ->
                    appendCrystalSpikes(
                            out, cap, frame, 10.0, Math.max(11.0, tf - 2.0),
                            ax, ay, az, yaw, targets, false, 1.20, 1.25, 0.24,
                            0x38BDF8, 0xFEF08A, reduceMotion);

            // 2. SHOCK_SPHERE
            case "mage_arcane_orb" ->
                    appendShockSphere(
                            out, cap, frame, 8.0, Math.max(9.0, tf - 2.0),
                            ax, ay, az, yaw, targets, true, 1.55, 1.10,
                            0xC084FC, 0xE0C3FF, reduceMotion);
            case "mage_gravity" ->
                    appendShockSphere(
                            out, cap, frame, 10.0, Math.max(11.0, tf - 2.0),
                            ax, ay, az, yaw, targets, true, 1.85, 1.05,
                            0x7C3AED, 0xC4B5FD, reduceMotion);
            case "priest_aegis" ->
                    appendShockSphere(
                            out, cap, frame, 6.0, Math.max(7.0, tf - 2.0),
                            ax, ay, az, yaw, targets, false, 1.55, 1.05,
                            0xFACC15, 0xFDE68A, reduceMotion);
            case "hunter_blast" ->
                    appendShockSphere(
                            out, cap, frame, 13.0, Math.max(14.0, tf - 2.0),
                            ax, ay, az, yaw, targets, true, 1.85, 1.00,
                            0xF97316, 0xFDBA74, reduceMotion);
            case "necromancer_corpse_burst" ->
                    appendShockSphere(
                            out, cap, frame, 12.0, Math.max(13.0, tf - 2.0),
                            ax, ay, az, yaw, targets, true, 1.80, 0.95,
                            0x10B981, 0x6EE7B7, reduceMotion);
            case "assassin_smoke" ->
                    appendShockSphere(
                            out, cap, frame, 6.0, Math.max(7.0, tf - 2.0),
                            ax, ay, az, yaw, targets, false, 1.65, 0.90,
                            0x64748B, 0x94A3B8, reduceMotion);

            // 3. JUDGMENT_BEAM
            case "priest_smite" ->
                    appendJudgmentBeam(
                            out, cap, frame, 12.0, Math.min(33.0, tf),
                            ax, ay, az, yaw, targets, 0.85, 7.5,
                            0xFDE047, 0xFFF0A8, reduceMotion);
            case "priest_ult_evolved" ->
                    appendJudgmentBeam(
                            out, cap, frame, 16.0, Math.max(17.0, tf - 4.0),
                            ax, ay, az, yaw, targets, 1.25, 9.0,
                            0xFDE047, 0xFFF0A8, reduceMotion);
            case "hunter_ult_evolved" ->
                    appendJudgmentBeam(
                            out, cap, frame, 28.0, Math.min(68.0, tf),
                            ax, ay, az, yaw, targets, 1.15, 8.5,
                            0xF59E0B, 0xFEF3C7, reduceMotion);
            case "mage_ult" ->
                    appendJudgmentBeam(
                            out, cap, frame, 16.0, Math.max(17.0, tf - 4.0),
                            ax, ay, az, yaw, targets, 1.10, 8.5,
                            0xA855F7, 0xE0C3FF, reduceMotion);
            case "mage_ult_evolved" ->
                    appendJudgmentBeam(
                            out, cap, frame, 18.0, Math.max(19.0, tf - 4.0),
                            ax, ay, az, yaw, targets, 1.30, 9.5,
                            0x38BDF8, 0xBAE6FD, reduceMotion);

            // 4. SHIELD_PRISM
            case "warrior_guard" ->
                    appendShieldPrisms(
                            out, cap, frame, 5.0, Math.min(36.0, tf),
                            ax, ay, az, yaw, 0xF59E0B, 0xFEF08A, reduceMotion);
            default -> {
                // No volumetric mesh for non-signature motion
            }
        }
        return Collections.unmodifiableList(out);
    }

    private static Vec3f resolveVolumeCenter(
            float ax,
            float ay,
            float az,
            float yaw,
            List<Vec3f> targets,
            boolean targetAnchored,
            double defaultForward) {
        if (targetAnchored) {
            if (!targets.isEmpty()) {
                Vec3f t = targets.get(0);
                return new Vec3f(t.x(), ay, t.z());
            }
            return localToWorld(ax, ay, az, yaw, 0f, 0f, (float) defaultForward);
        }
        return new Vec3f(ax, ay, az);
    }

    private static void appendCrystalSpikes(
            List<MeshQuad> out,
            int cap,
            double frame,
            double startFrame,
            double endFrame,
            float ax,
            float ay,
            float az,
            float yaw,
            List<Vec3f> targets,
            boolean targetAnchored,
            double ringRadius,
            double maxHeight,
            double outwardLean,
            int bodyRgb,
            int specRgb,
            boolean reduceMotion) {
        if (frame < startFrame || frame > endFrame) {
            return;
        }
        double span = Math.max(1.0, endFrame - startFrame);
        double prog = clamp((frame - startFrame) / span, 0.0, 1.0);
        double grow = 0.25 + 0.75 * smoothstep01(prog / 0.20);
        double env = Math.max(0.15, smoothstep01(prog / 0.14) * smoothstep01((1.0 - prog) / 0.24));

        Vec3f center = resolveVolumeCenter(ax, ay, az, yaw, targets, targetAnchored, 2.6);
        double yawRad = Math.toRadians(yaw);
        int spikeCount = reduceMotion ? 3 : 6;
        int bodyAlpha = clampByte((int) Math.round((reduceMotion ? 165.0 : 210.0) * env));
        int specAlpha = clampByte((int) Math.round((reduceMotion ? 140.0 : 195.0) * env));

        for (int s = 0; s < spikeCount; s++) {
            if (out.size() >= cap) {
                return;
            }
            double azim = yawRad + (s / (double) spikeCount) * Math.PI * 2.0 + 0.25;
            double dirX = Math.sin(azim);
            double dirZ = Math.cos(azim);
            double tanX = Math.cos(azim);
            double tanZ = -Math.sin(azim);

            double bx = center.x() + dirX * ringRadius;
            double by = center.y();
            double bz = center.z() + dirZ * ringRadius;

            double h = maxHeight * (0.82 + 0.30 * (s % 2)) * grow;
            double lean = outwardLean * (1.0 + 0.25 * (s % 2));
            double midH = h * 0.65;
            double mx = bx + dirX * (midH * lean);
            double my = by + midH;
            double mz = bz + dirZ * (midH * lean);
            double tx = bx + dirX * (h * lean);
            double ty = by + h;
            double tz = bz + dirZ * (h * lean);

            double rBase = 0.24;
            double rMid = 0.15;
            double rTip = 0.025;

            Vec3f[] ringBase = new Vec3f[4];
            Vec3f[] ringMid = new Vec3f[4];
            Vec3f[] ringTip = new Vec3f[4];
            for (int f = 0; f < 4; f++) {
                double a = (f / 4.0) * Math.PI * 2.0 + Math.PI * 0.25;
                double ca = Math.cos(a);
                double sa = Math.sin(a);
                double ox = dirX * ca + tanX * sa;
                double oz = dirZ * ca + tanZ * sa;
                ringBase[f] = new Vec3f((float) (bx + ox * rBase), (float) by, (float) (bz + oz * rBase));
                ringMid[f] = new Vec3f((float) (mx + ox * rMid), (float) my, (float) (mz + oz * rMid));
                ringTip[f] = new Vec3f((float) (tx + ox * rTip), (float) ty, (float) (tz + oz * rTip));
            }
            for (int f = 0; f < 4; f++) {
                int fn = (f + 1) & 3;
                double shade = 0.84 + 0.10 * (f % 3);
                int faceBodyArgb = (bodyAlpha << 24) | scaleRgb(bodyRgb, shade);
                int faceSpecArgb = (specAlpha << 24) | lerpRgb(bodyRgb, specRgb, 0.70);
                addMeshQuad(
                        out, cap, new MeshQuad(ringBase[f], ringBase[fn], ringMid[fn], ringMid[f], faceBodyArgb, false));
                addMeshQuad(
                        out, cap, new MeshQuad(ringMid[f], ringMid[fn], ringTip[fn], ringTip[f], faceSpecArgb, true));
            }
        }
    }

    private static void appendShockSphere(
            List<MeshQuad> out,
            int cap,
            double frame,
            double startFrame,
            double endFrame,
            float ax,
            float ay,
            float az,
            float yaw,
            List<Vec3f> targets,
            boolean targetAnchored,
            double maxRadius,
            double yOffset,
            int bodyRgb,
            int coreRgb,
            boolean reduceMotion) {
        if (frame < startFrame || frame > endFrame) {
            return;
        }
        double span = Math.max(1.0, endFrame - startFrame);
        double prog = clamp((frame - startFrame) / span, 0.0, 1.0);
        double env = Math.max(0.15, smoothstep01(prog / 0.16) * smoothstep01((1.0 - prog) / 0.25));
        double pulse = 1.0 + 0.08 * Math.sin(prog * Math.PI * 4.0);
        double radius = maxRadius * (0.35 + 0.65 * smoothstep01(prog / 0.25)) * pulse;

        Vec3f base = resolveVolumeCenter(ax, ay, az, yaw, targets, targetAnchored, 2.5);
        double cx = base.x();
        double cy = base.y() + yOffset;
        double cz = base.z();
        double spin = reduceMotion ? 0.0 : prog * Math.PI * 1.2;

        int outerLat = reduceMotion ? 4 : 6;
        int outerLon = reduceMotion ? 6 : 10;
        int outerAlpha = clampByte((int) Math.round((reduceMotion ? 58.0 : 72.0) * env));
        emitFacetedSphereShell(
                out, cap, cx, cy, cz, radius, outerLat, outerLon, spin, bodyRgb, outerAlpha, false);

        int innerLat = reduceMotion ? 3 : 4;
        int innerLon = reduceMotion ? 4 : 8;
        int innerAlpha = clampByte((int) Math.round((reduceMotion ? 64.0 : 82.0) * env));
        emitFacetedSphereShell(
                out,
                cap,
                cx,
                cy,
                cz,
                radius * 0.36,
                innerLat,
                innerLon,
                -spin * 1.3,
                coreRgb,
                innerAlpha,
                true);
    }

    private static void emitFacetedSphereShell(
            List<MeshQuad> out,
            int cap,
            double cx,
            double cy,
            double cz,
            double radius,
            int latBands,
            int lonSlices,
            double spinRad,
            int rgb,
            int alpha,
            boolean additive) {
        for (int lat = 0; lat < latBands; lat++) {
            double p0 = -Math.PI * 0.5 + (lat / (double) latBands) * Math.PI;
            double p1 = -Math.PI * 0.5 + ((lat + 1) / (double) latBands) * Math.PI;
            double c0 = Math.cos(p0);
            double s0 = Math.sin(p0);
            double c1 = Math.cos(p1);
            double s1 = Math.sin(p1);
            double latShade = 0.80 + 0.25 * (lat / (double) Math.max(1, latBands - 1));
            int argb = (alpha << 24) | scaleRgb(rgb, latShade);
            for (int lon = 0; lon < lonSlices; lon++) {
                if (out.size() >= cap) {
                    return;
                }
                double t0 = spinRad + (lon / (double) lonSlices) * Math.PI * 2.0;
                double t1 = spinRad + ((lon + 1) / (double) lonSlices) * Math.PI * 2.0;
                Vec3f v0 =
                        new Vec3f(
                                (float) (cx + radius * c0 * Math.cos(t0)),
                                (float) (cy + radius * s0),
                                (float) (cz + radius * c0 * Math.sin(t0)));
                Vec3f v1 =
                        new Vec3f(
                                (float) (cx + radius * c0 * Math.cos(t1)),
                                (float) (cy + radius * s0),
                                (float) (cz + radius * c0 * Math.sin(t1)));
                Vec3f v2 =
                        new Vec3f(
                                (float) (cx + radius * c1 * Math.cos(t1)),
                                (float) (cy + radius * s1),
                                (float) (cz + radius * c1 * Math.sin(t1)));
                Vec3f v3 =
                        new Vec3f(
                                (float) (cx + radius * c1 * Math.cos(t0)),
                                (float) (cy + radius * s1),
                                (float) (cz + radius * c1 * Math.sin(t0)));
                addMeshQuad(out, cap, new MeshQuad(v0, v1, v2, v3, argb, additive));
            }
        }
    }

    private static void appendJudgmentBeam(
            List<MeshQuad> out,
            int cap,
            double frame,
            double startFrame,
            double endFrame,
            float ax,
            float ay,
            float az,
            float yaw,
            List<Vec3f> targets,
            double outerRadius,
            double height,
            int bodyRgb,
            int coreRgb,
            boolean reduceMotion) {
        if (frame < startFrame || frame > endFrame) {
            return;
        }
        double span = Math.max(1.0, endFrame - startFrame);
        double prog = clamp((frame - startFrame) / span, 0.0, 1.0);
        double slam = smoothstep01(prog / 0.10);
        double env = Math.max(0.15, smoothstep01(prog / 0.12) * smoothstep01((1.0 - prog) / 0.24));
        double radiusScale = 0.55 + 0.45 * env;

        Vec3f base = resolveVolumeCenter(ax, ay, az, yaw, targets, true, 2.5);
        double cx = base.x();
        double cz = base.z();
        double yTop = base.y() + height;
        double yBot = base.y() + 0.04 + (1.0 - slam) * height * 0.85;
        double spin = reduceMotion ? 0.0 : prog * Math.PI * 1.4;

        int sides = reduceMotion ? 4 : 8;
        int vSlices = reduceMotion ? 2 : 3;
        int outerAlpha = clampByte((int) Math.round((reduceMotion ? 68.0 : 88.0) * env));
        int coreAlpha = clampByte((int) Math.round((reduceMotion ? 82.0 : 108.0) * env));

        emitOctagonalColumn(
                out,
                cap,
                cx,
                cz,
                yBot,
                yTop,
                outerRadius * radiusScale,
                sides,
                vSlices,
                spin,
                bodyRgb,
                outerAlpha,
                false);
        emitOctagonalColumn(
                out,
                cap,
                cx,
                cz,
                yBot,
                yTop,
                outerRadius * 0.22 * radiusScale,
                sides,
                vSlices,
                -spin * 1.5,
                coreRgb,
                coreAlpha,
                true);
    }

    private static void emitOctagonalColumn(
            List<MeshQuad> out,
            int cap,
            double cx,
            double cz,
            double yBot,
            double yTop,
            double radius,
            int sides,
            int vSlices,
            double spinRad,
            int rgb,
            int alpha,
            boolean additive) {
        double spanY = Math.max(0.1, yTop - yBot);
        for (int v = 0; v < vSlices; v++) {
            double t0 = v / (double) vSlices;
            double t1 = (v + 1) / (double) vSlices;
            double y0 = yBot + t0 * spanY;
            double y1 = yBot + t1 * spanY;
            double r0 = radius * (1.22 - 0.30 * t0);
            double r1 = radius * (1.22 - 0.30 * t1);
            int argb = (alpha << 24) | (rgb & 0xFFFFFF);
            for (int s = 0; s < sides; s++) {
                if (out.size() >= cap) {
                    return;
                }
                double a0 = spinRad + (s / (double) sides) * Math.PI * 2.0;
                double a1 = spinRad + ((s + 1) / (double) sides) * Math.PI * 2.0;
                Vec3f p0 = new Vec3f((float) (cx + r0 * Math.cos(a0)), (float) y0, (float) (cz + r0 * Math.sin(a0)));
                Vec3f p1 = new Vec3f((float) (cx + r0 * Math.cos(a1)), (float) y0, (float) (cz + r0 * Math.sin(a1)));
                Vec3f p2 = new Vec3f((float) (cx + r1 * Math.cos(a1)), (float) y1, (float) (cz + r1 * Math.sin(a1)));
                Vec3f p3 = new Vec3f((float) (cx + r1 * Math.cos(a0)), (float) y1, (float) (cz + r1 * Math.sin(a0)));
                addMeshQuad(out, cap, new MeshQuad(p0, p1, p2, p3, argb, additive));
            }
        }
    }

    private static void appendShieldPrisms(
            List<MeshQuad> out,
            int cap,
            double frame,
            double startFrame,
            double endFrame,
            float ax,
            float ay,
            float az,
            float yaw,
            int bodyRgb,
            int coreRgb,
            boolean reduceMotion) {
        if (frame < startFrame || frame > endFrame) {
            return;
        }
        double span = Math.max(1.0, endFrame - startFrame);
        double prog = clamp((frame - startFrame) / span, 0.0, 1.0);
        double grow = 0.45 + 0.55 * smoothstep01(prog / 0.16);
        double env = Math.max(0.18, smoothstep01(prog / 0.12) * smoothstep01((1.0 - prog) / 0.22));

        double[] azimDegs = new double[] {-54.0, 0.0, 54.0};
        double arcR = 1.12;
        // Center at chest/mid-torso height (0.92), halfH=0.34 -> max Y <= ay + 1.26 (strictly below head!)
        double plateY = 0.92;
        double hexW = 0.36 * grow;
        double hexH = 0.34 * grow;
        double bevelDepth = 0.075;

        int bodyAlpha = clampByte((int) Math.round((reduceMotion ? 155.0 : 195.0) * env));
        int bevelAlpha = clampByte((int) Math.round((reduceMotion ? 165.0 : 215.0) * env));
        int coreAlpha = clampByte((int) Math.round((reduceMotion ? 140.0 : 190.0) * env));
        int bodyArgb = (bodyAlpha << 24) | (bodyRgb & 0xFFFFFF);
        int bevelArgb = (bevelAlpha << 24) | lerpRgb(bodyRgb, coreRgb, 0.45);
        int coreArgb = (coreAlpha << 24) | (coreRgb & 0xFFFFFF);

        // Regular hexagon offsets in plate-local (px, py), strictly within [-hexH, +hexH]
        double[] hx = {0.0, 0.866, 0.866, 0.0, -0.866, -0.866};
        double[] hy = {1.0, 0.5, -0.5, -1.0, -0.5, 0.5};

        for (double azDeg : azimDegs) {
            if (out.size() >= cap) {
                return;
            }
            double azRad = Math.toRadians(azDeg);
            double nx = Math.sin(azRad);
            double nz = Math.cos(azRad);
            double tx = Math.cos(azRad);
            double tz = -Math.sin(azRad);
            double cx = nx * arcR;
            double cz = nz * arcR;

            Vec3f[] front = new Vec3f[6];
            Vec3f[] back = new Vec3f[6];
            Vec3f[] inner = new Vec3f[6];
            for (int i = 0; i < 6; i++) {
                double lx = cx + tx * (hx[i] * hexW);
                double ly = plateY + hy[i] * hexH;
                double lz = cz + tz * (hx[i] * hexW);
                front[i] = localToWorld(ax, ay, az, yaw, (float) lx, (float) ly, (float) lz);
                back[i] =
                        localToWorld(
                                ax,
                                ay,
                                az,
                                yaw,
                                (float) (lx - nx * bevelDepth),
                                (float) ly,
                                (float) (lz - nz * bevelDepth));
                double ilx = cx + tx * (hx[i] * hexW * 0.62) + nx * 0.02;
                double ily = plateY + hy[i] * hexH * 0.62;
                double ilz = cz + tz * (hx[i] * hexW * 0.62) + nz * 0.02;
                inner[i] = localToWorld(ax, ay, az, yaw, (float) ilx, (float) ily, (float) ilz);
            }
            // Front hex covered by 2 trapezoid quads: (5,0,1,2) & (5,2,3,4)
            addMeshQuad(out, cap, new MeshQuad(front[5], front[0], front[1], front[2], bodyArgb, false));
            addMeshQuad(out, cap, new MeshQuad(front[5], front[2], front[3], front[4], bodyArgb, false));
            // Glowing inner sigil core
            addMeshQuad(out, cap, new MeshQuad(inner[5], inner[0], inner[1], inner[2], coreArgb, true));
            addMeshQuad(out, cap, new MeshQuad(inner[5], inner[2], inner[3], inner[4], coreArgb, true));
            if (!reduceMotion) {
                for (int i = 0; i < 6; i++) {
                    int next = (i + 1) % 6;
                    addMeshQuad(
                            out,
                            cap,
                            new MeshQuad(front[i], front[next], back[next], back[i], bevelArgb, false));
                }
            }
        }
    }

    private static void addMeshQuad(List<MeshQuad> out, int cap, MeshQuad q) {
        if (out.size() >= cap) {
            return;
        }
        if (isFiniteVec(q.v0())
                && isFiniteVec(q.v1())
                && isFiniteVec(q.v2())
                && isFiniteVec(q.v3())) {
            out.add(q);
        }
    }

    // =========================================================================
    // V4 Lv3: Afterimage Ghost Clones
    // =========================================================================

    /** Returns {@code true} for high-mobility dash/dodge/blink/flurry/charge/plunge motions. */
    public static boolean supportsAfterimage(MotionTimeline clip) {
        if (clip == null || clip.id() == null) {
            return false;
        }
        String id = clip.id().toLowerCase(Locale.ROOT);
        return id.endsWith("_dodge")
                || id.endsWith("_just_dodge")
                || id.endsWith("_dash_attack")
                || id.endsWith("_plunge")
                || "hunter_backstep".equals(id)
                || "assassin_shadow_step".equals(id)
                || "assassin_flurry".equals(id)
                || id.startsWith("assassin_ult")
                || "mage_blink".equals(id)
                || "warrior_charge".equals(id);
    }

    /**
     * Generates up to 3 fading afterimage ghost poses at {@code frame - 3}, {@code frame - 6},
     * {@code frame - 9} ({@code >= 0}) staggered backward along the actor's dash/facing axis
     * (or upward along the plunge trajectory for {@code *_plunge} clips).
     * Returns empty when {@code reduceMotion} is true or clip does not support afterimages.
     */
    public static List<AfterimageGhost> buildAfterimages(
            MotionTimeline clip, double frame, float bodyYawDeg, boolean reduceMotion) {
        if (reduceMotion
                || clip == null
                || !Double.isFinite(frame)
                || frame <= 0.0
                || !supportsAfterimage(clip)) {
            return List.of();
        }
        String id = clip.id().toLowerCase(Locale.ROOT);
        String normJob = JobVisualProfile.normalizeJobId(clip.job());
        int rgb =
                !normJob.isEmpty()
                        ? jobAccentRgb(normJob)
                        : (!clip.trails().isEmpty()
                                ? parseHexRgb(clip.trails().get(0).color(), defaultJobRgb(clip.job()))
                                : defaultJobRgb(clip.job()));
        if ("assassin_ult".equals(id)
                || "assassin_ult_evolved".equals(id)
                || "assassin_flurry".equals(id)) {
            double[] flankLags = {3.0, 6.0};
            float[] flankX = {-1.15f, 1.15f};
            float[] flankAlphas = {0.38f, 0.30f};
            List<AfterimageGhost> out = new ArrayList<>(2);
            for (int i = 0; i < flankLags.length; i++) {
                double ghostFrame = frame - flankLags[i];
                if (ghostFrame < 0.0) {
                    continue;
                }
                EvaluatedFrame pose =
                        stabilizeAfterimagePose(MotionTimelineEvaluator.evaluate(clip, ghostFrame));
                Vec3f off = localToWorld(0f, 0f, 0f, bodyYawDeg, flankX[i], 0f, -0.15f);
                if (!isFiniteVec(off)) {
                    continue;
                }
                out.add(new AfterimageGhost(pose, off.x(), off.y(), off.z(), flankAlphas[i], rgb));
            }
            return Collections.unmodifiableList(out);
        }
        double[] lags = {3.0, 6.0, 9.0};
        float[] alphas = {0.52f, 0.36f, 0.20f};
        if (id.endsWith("_plunge")) {
            double[] riseY = {0.75, 1.50, 2.25};
            double[] backZ = {-0.25, -0.50, -0.75};
            List<AfterimageGhost> out = new ArrayList<>(3);
            for (int i = 0; i < lags.length; i++) {
                double ghostFrame = frame - lags[i];
                if (ghostFrame < 0.0) {
                    continue;
                }
                EvaluatedFrame pose =
                        stabilizeAfterimagePose(MotionTimelineEvaluator.evaluate(clip, ghostFrame));
                Vec3f off =
                        localToWorld(
                                0f, 0f, 0f, bodyYawDeg, 0f, (float) riseY[i], (float) backZ[i]);
                if (!isFiniteVec(off)) {
                    continue;
                }
                out.add(new AfterimageGhost(pose, off.x(), off.y(), off.z(), alphas[i], rgb));
            }
            return Collections.unmodifiableList(out);
        }
        double axisSign = "hunter_backstep".equals(id) ? 1.0 : -1.0;
        double[] dists = {0.85, 1.70, 2.55};

        List<AfterimageGhost> out = new ArrayList<>(3);
        for (int i = 0; i < lags.length; i++) {
            double ghostFrame = frame - lags[i];
            if (ghostFrame < 0.0) {
                continue;
            }
            EvaluatedFrame pose =
                    stabilizeAfterimagePose(MotionTimelineEvaluator.evaluate(clip, ghostFrame));
            Vec3f off = localToWorld(0f, 0f, 0f, bodyYawDeg, 0f, 0f, (float) (axisSign * dists[i]));
            if (!isFiniteVec(off)) {
                continue;
            }
            out.add(new AfterimageGhost(pose, off.x(), off.y(), off.z(), alphas[i], rgb));
        }
        return Collections.unmodifiableList(out);
    }

    private static EvaluatedFrame stabilizeAfterimagePose(EvaluatedFrame raw) {
        if (raw == null) {
            return null;
        }
        Map<String, BonePose> bones = new LinkedHashMap<>(raw.bones());
        bones.put("root", dampenAfterimageBone(raw.bone("root"), 0.85f, 0.55f));
        bones.put("body", dampenAfterimageBone(raw.bone("body"), 0.45f, 0.15f));
        bones.put("head", dampenAfterimageBone(raw.bone("head"), 0.55f, 0.0f));
        bones.put("rightArm", dampenAfterimageBone(raw.bone("rightArm"), 0.60f, 0.0f));
        bones.put("rightForearm", dampenAfterimageBone(raw.bone("rightForearm"), 0.75f, 0.0f));
        bones.put("leftArm", dampenAfterimageBone(raw.bone("leftArm"), 0.60f, 0.0f));
        bones.put("leftForearm", dampenAfterimageBone(raw.bone("leftForearm"), 0.75f, 0.0f));
        bones.put("rightLeg", dampenAfterimageBone(raw.bone("rightLeg"), 0.60f, 0.0f));
        bones.put("rightShin", dampenAfterimageBone(raw.bone("rightShin"), 0.75f, 0.0f));
        bones.put("leftLeg", dampenAfterimageBone(raw.bone("leftLeg"), 0.60f, 0.0f));
        bones.put("leftShin", dampenAfterimageBone(raw.bone("leftShin"), 0.75f, 0.0f));
        bones.put("weapon", dampenAfterimageBone(raw.bone("weapon"), 0.85f, 0.85f));
        bones.put("leftWeapon", dampenAfterimageBone(raw.bone("leftWeapon"), 0.85f, 0.85f));
        return new EvaluatedFrame(
                raw.frame(),
                Collections.unmodifiableMap(bones),
                raw.activeTrails(),
                raw.activeParticles(),
                raw.activeHitboxes(),
                raw.camera(),
                raw.hasCameraEffect(),
                raw.activeCutins(),
                raw.clipHasRootPos(),
                raw.clipHasLeftWeapon());
    }

    private static BonePose dampenAfterimageBone(BonePose bone, float rotScale, float posScale) {
        if (bone == null) {
            return BonePose.ZERO;
        }
        Vec3f p = bone.pos();
        Vec3f r = bone.rot();
        Vec3f pos =
                posScale == 0.0f
                        ? Vec3f.ZERO
                        : new Vec3f(p.x() * posScale, p.y() * posScale, p.z() * posScale);
        return new BonePose(
                pos,
                new Vec3f(r.x() * rotScale, r.y() * rotScale, r.z() * rotScale),
                bone.scale(),
                bone.space());
    }

    // =========================================================================
    // V4 Lv4-Safe: Soft Bloom Halos & Screen Impact Flash
    // =========================================================================

    /**
     * Emits Iris/Sodium-safe additive radial bloom halos at active energy centers (rapid 5th
     * gold finisher, lightning chain nodes, active trail midpoint/tip, target impact, and decal
     * centers), capped at {@value #MAX_BLOOM_HALOS_PER_ACTOR} ({@code 4} under {@code reduceMotion}).
     */
    public static List<BloomHalo> buildBloomHalos(
            MotionTimeline clip,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            List<Vec3f> targetPoints,
            boolean reduceMotion) {
        if (clip == null || !Double.isFinite(frame)) {
            return List.of();
        }
        EvaluatedFrame ef = MotionTimelineEvaluator.evaluate(clip, frame);
        List<Vec3f> targets = sanitizeTargetPoints(actorX, actorY, actorZ, targetPoints);
        int cap = reduceMotion ? 4 : MAX_BLOOM_HALOS_PER_ACTOR;
        float ax = finiteOrZero(actorX);
        float ay = finiteOrZero(actorY);
        float az = finiteOrZero(actorZ);
        float yaw = finiteOrZero(bodyYawDeg);
        String clipId = clip.id().toLowerCase(Locale.ROOT);
        boolean isSelfDodge =
                clipId.endsWith("_dodge")
                        || clipId.endsWith("_just_dodge")
                        || "hunter_backstep".equals(clipId);
        if (isSelfDodge) {
            return List.of();
        }
        boolean isAssassinUlt =
                "assassin_ult".equals(clipId) || "assassin_ult_evolved".equals(clipId);
        boolean isPriestSmite = "priest_smite".equals(clipId);
        boolean isArcaneOrb = "mage_arcane_orb".equals(clipId);
        double rmScale = reduceMotion ? 0.65 : 1.0;
        double clipHaloScale =
                isPriestSmite ? 0.52 : (isArcaneOrb ? 0.58 : (isAssassinUlt ? 0.78 : 1.0));

        List<BloomHalo> out = new ArrayList<>();
        boolean emittedChainNodes = false;

        BonePose rootPose = ef.bone("root");
        BonePose bodyPose = ef.bone("body");
        double bodyLx = rootPose.pos().x() + bodyPose.pos().x();
        double bodyLy = 0.75 + bodyPose.pos().y();
        double bodyLz = rootPose.pos().z() + bodyPose.pos().z() + 0.30;
        double centerY = rootPose.pos().y() + Math.max(1.20, Math.min(1.52, bodyLy + 0.59));

        for (TrailEvent tr : ef.activeTrails()) {
            if (out.size() >= cap) {
                break;
            }
            double span = Math.max(1.0, tr.endFrame() - tr.startFrame());
            double prog = clamp((frame - tr.startFrame()) / span, 0.0, 1.0);
            double env =
                    Math.max(0.15, smoothstep01(prog / 0.14) * smoothstep01((1.0 - prog) / 0.22));
            int bodyRgb = parseHexRgb(tr.color(), defaultJobRgb(clip.job()));
            int glowRgb = parseHexRgb(tr.glow(), bodyRgb);

            // Rapid 5th gold finisher burst
            if ("hunter_rapid".equals(clipId) && tr.id().toLowerCase(Locale.ROOT).contains("5")) {
                Vec3f wLocal =
                        resolveAnchorLocal(ef, "weapon", ax, ay, az, yaw, targets);
                Vec3f muzzle =
                        localToWorld(ax, ay, az, yaw, wLocal.x(), wLocal.y(), wLocal.z() + 0.45f);
                addBloomHalo(
                        out, cap, muzzle, 1.15f, 0xFEF08A, (int) Math.round(210.0 * env * rmScale));
                Vec3f impact =
                        !targets.isEmpty()
                                ? targets.get(0)
                                : localToWorld(ax, ay, az, yaw, 0f, 1.15f, 2.8f);
                addBloomHalo(
                        out, cap, impact, 1.45f, 0xFDE047, (int) Math.round(220.0 * env * rmScale));
                continue;
            }

            // Lightning chain nodes (emit once per frame even when multiple lightning trails overlap)
            if ("thrust".equals(tr.style())
                    && tr.arcDeg() >= 180f
                    && !targets.isEmpty()
                    && !emittedChainNodes) {
                emittedChainNodes = true;
                int chainRgb = "mage_chain_lightning".equals(clipId) ? 0x38E8FF : glowRgb;
                for (int k = 0; k < targets.size() && out.size() < cap; k++) {
                    addBloomHalo(
                            out,
                            cap,
                            targets.get(k),
                            0.72f,
                            chainRgb,
                            (int) Math.round(229.0 * env * rmScale));
                }
            }

            Vec3f trailPos;
            if ("target".equals(tr.anchor()) && !targets.isEmpty()) {
                trailPos = targets.get(0);
            } else if (isLimbTrailAnchor(tr.anchor())) {
                Vec3f local = resolveAnchorLocal(ef, tr.anchor(), ax, ay, az, yaw, targets);
                trailPos = localToWorld(ax, ay, az, yaw, local.x(), local.y(), local.z());
            } else {
                double fwd = "thrust".equals(tr.style()) ? 1.4 : 0.75;
                trailPos =
                        localToWorld(
                                ax, ay, az, yaw, (float) bodyLx, (float) centerY, (float) (bodyLz + fwd));
            }
            float radius = (float) clamp((0.55 + tr.width() * 0.90) * tr.radiusScale(), 0.55, 1.85);
            int trailRgb =
                    isAssassinUlt
                            ? 0xF43F5E
                            : (isPriestSmite ? 0xFDE047 : (isArcaneOrb ? 0xC084FC : glowRgb));
            int alpha = (int) Math.round((reduceMotion ? 115.0 : 165.0) * env * clipHaloScale);
            addBloomHalo(out, cap, trailPos, radius, trailRgb, alpha);
        }

        int accentRgb =
                isAssassinUlt
                        ? 0xF43F5E
                        : (!ef.activeTrails().isEmpty()
                                ? parseHexRgb(ef.activeTrails().get(0).glow(), defaultJobRgb(clip.job()))
                                : defaultJobRgb(clip.job()));
        for (HitboxEvent hb : ef.activeHitboxes()) {
            if (out.size() >= cap) {
                break;
            }
            Vec3f impactPos =
                    !targets.isEmpty()
                            ? targets.get(0)
                            : localToWorld(
                                    ax,
                                    ay,
                                    az,
                                    yaw,
                                    hb.offset().x(),
                                    hb.offset().y(),
                                    hb.offset().z());
            float radius = (float) clamp(0.75 + hb.hitstopFrames() * 0.14, 0.75, 1.65);
            int hbRgb =
                    isAssassinUlt
                            ? 0xF43F5E
                            : (isPriestSmite
                                    ? 0xFDE047
                                    : (isArcaneOrb ? 0xC084FC : lerpRgb(accentRgb, 0xFFFFFF, 0.35)));
            int alpha = (int) Math.round((reduceMotion ? 115.0 : 175.0) * clipHaloScale);
            addBloomHalo(out, cap, impactPos, radius, hbRgb, alpha);
        }

        for (DecalSpec spec : resolveDecalSpecs(clip)) {
            if (out.size() >= cap) {
                break;
            }
            if (frame < spec.startFrame() || frame > spec.endFrame()) {
                continue;
            }
            Vec3f center =
                    "target".equals(spec.anchor())
                            ? (!targets.isEmpty()
                                    ? new Vec3f(targets.get(0).x(), ay + 0.12f, targets.get(0).z())
                                    : localToWorld(ax, ay, az, yaw, 0f, 0.12f, 2.6f))
                            : new Vec3f(ax, ay + 0.12f, az);
            float radius = (float) clamp(spec.radius() * 0.55, 0.70, 1.50);
            int decalRgb =
                    isAssassinUlt
                            ? 0xF43F5E
                            : (isPriestSmite
                                    ? 0xFDE047
                                    : (isArcaneOrb ? 0xC084FC : lerpRgb(spec.rgb(), 0xFFFFFF, 0.30)));
            int alpha = (int) Math.round((reduceMotion ? 95.0 : 140.0) * clipHaloScale);
            addBloomHalo(out, cap, center, radius, decalRgb, alpha);
        }

        if (!emittedChainNodes && targets.size() > 1 && out.size() < cap) {
            for (int k = 1; k < targets.size() && out.size() < cap; k++) {
                addBloomHalo(out, cap, targets.get(k), 0.70f, accentRgb, reduceMotion ? 90 : 140);
            }
        }

        return Collections.unmodifiableList(out);
    }

    private static void addBloomHalo(
            List<BloomHalo> out, int cap, Vec3f pos, float radius, int rgb, int alpha) {
        if (out.size() >= cap || !isFiniteVec(pos) || !Float.isFinite(radius) || radius <= 0f) {
            return;
        }
        int a = clampByte(alpha);
        if (a <= 0) {
            return;
        }
        out.add(new BloomHalo(pos, radius, (a << 24) | (rgb & 0xFFFFFF)));
    }

    /**
     * Evaluates subtle screen-space impact flash ({@code 0.08..0.18} alpha max) during hitstop
     * or the first 3 frames of a heavy hitbox or cut-in. Always {@code alpha = 0} under
     * {@code reduceMotion}.
     */
    public static ImpactFlash evaluateImpactFlash(
            MotionTimeline clip, double frame, boolean inHitstop, boolean reduceMotion) {
        if (reduceMotion || clip == null || !Double.isFinite(frame)) {
            return ImpactFlash.NONE;
        }
        EvaluatedFrame ef = MotionTimelineEvaluator.evaluate(clip, frame);
        int accentRgb;
        if (!ef.activeCutins().isEmpty()) {
            accentRgb = parseHexRgb(ef.activeCutins().get(0).accentColor(), 0xFFB830);
        } else if (!ef.activeTrails().isEmpty()) {
            TrailEvent tr = ef.activeTrails().get(0);
            accentRgb = parseHexRgb(tr.glow(), parseHexRgb(tr.color(), defaultJobRgb(clip.job())));
        } else if (!clip.trails().isEmpty()) {
            accentRgb = parseHexRgb(clip.trails().get(0).color(), defaultJobRgb(clip.job()));
        } else {
            accentRgb = defaultJobRgb(clip.job());
        }

        float maxAlpha = 0f;
        if (inHitstop) {
            int hs = ef.hitstopFrames();
            maxAlpha = hs >= 4 ? 0.18f : (hs >= 2 ? 0.14f : 0.11f);
        }

        String clipId = clip.id().toLowerCase(Locale.ROOT);
        boolean heavyClip = clipId.contains("heavy") || clipId.contains("ult");
        for (HitboxEvent hb : ef.activeHitboxes()) {
            double dt = frame - hb.startFrame();
            if (dt < 0.0 || dt >= 3.0) {
                continue;
            }
            boolean heavyHit =
                    hb.hitstopFrames() >= 3
                            || heavyClip
                            || hb.id().toLowerCase(Locale.ROOT).contains("finisher");
            if (!heavyHit) {
                continue;
            }
            float peak = hb.hitstopFrames() >= 4 ? 0.17f : 0.13f;
            float decay = (float) (1.0 - (dt / 3.0) * 0.50);
            float a = Math.max(0.08f, peak * decay);
            if (a > maxAlpha) {
                maxAlpha = a;
            }
        }

        for (CutinEvent cutin : ef.activeCutins()) {
            double dt = frame - cutin.startFrame();
            if (dt < 0.0 || dt >= 3.0) {
                continue;
            }
            float decay = (float) (1.0 - (dt / 3.0) * 0.45);
            float a = Math.max(0.09f, 0.16f * decay);
            if (a > maxAlpha) {
                maxAlpha = a;
            }
        }

        if (maxAlpha <= 0f) {
            return new ImpactFlash(0f, accentRgb);
        }
        return new ImpactFlash(Math.max(0.08f, Math.min(0.18f, maxAlpha)), accentRgb);
    }

    // =========================================================================
    // V4 Color, Target Sanitization, and Math Helpers
    // =========================================================================

    private static int sampleTrailGradientArgb(
            double u, int bodyRgb, int glowRgb, int baseAlpha, boolean additive) {
        double clampedU = clamp(u, 0.0, 1.0);
        int rgb;
        double alphaFactor;
        if (!additive) {
            if (clampedU < 0.5) {
                double t = clampedU / 0.5;
                int tailRgb = scaleRgb(bodyRgb, 0.65);
                rgb = lerpRgb(tailRgb, bodyRgb, t);
                alphaFactor = 0.45 + 0.55 * t;
            } else {
                double t = (clampedU - 0.5) / 0.5;
                int tipRgb = lerpRgb(bodyRgb, glowRgb, 0.75);
                rgb = lerpRgb(bodyRgb, tipRgb, t);
                alphaFactor = 1.0;
            }
        } else {
            if (clampedU < 0.5) {
                double t = clampedU / 0.5;
                int tailRgb = lerpRgb(scaleRgb(bodyRgb, 0.70), glowRgb, 0.45);
                rgb = lerpRgb(tailRgb, glowRgb, t);
                alphaFactor = 0.45 + 0.55 * t;
            } else {
                double t = (clampedU - 0.5) / 0.5;
                int tipRgb = lerpRgb(glowRgb, 0xFFFFFF, 0.55);
                rgb = lerpRgb(glowRgb, tipRgb, t);
                alphaFactor = 1.0;
            }
        }
        int a = clampByte((int) Math.round(baseAlpha * alphaFactor));
        return (a << 24) | (rgb & 0xFFFFFF);
    }

    private static int lerpRgb(int rgbA, int rgbB, double t) {
        double k = clamp(t, 0.0, 1.0);
        int rA = (rgbA >>> 16) & 0xFF;
        int gA = (rgbA >>> 8) & 0xFF;
        int bA = rgbA & 0xFF;
        int rB = (rgbB >>> 16) & 0xFF;
        int gB = (rgbB >>> 8) & 0xFF;
        int bB = rgbB & 0xFF;
        int r = clampByte((int) Math.round(rA + (rB - rA) * k));
        int g = clampByte((int) Math.round(gA + (gB - gA) * k));
        int b = clampByte((int) Math.round(bA + (bB - bA) * k));
        return (r << 16) | (g << 8) | b;
    }

    private static int scaleRgb(int rgb, double factor) {
        int r = clampByte((int) Math.round(((rgb >>> 16) & 0xFF) * factor));
        int g = clampByte((int) Math.round(((rgb >>> 8) & 0xFF) * factor));
        int b = clampByte((int) Math.round((rgb & 0xFF) * factor));
        return (r << 16) | (g << 8) | b;
    }

    private static int clampByte(int v) {
        return Math.max(0, Math.min(255, v));
    }

    private static double smoothstep01(double t) {
        double x = clamp(Double.isFinite(t) ? t : 0.0, 0.0, 1.0);
        return x * x * (3.0 - 2.0 * x);
    }

    private static List<Vec3f> sanitizeTargetPoints(
            float actorX, float actorY, float actorZ, List<Vec3f> rawTargets) {
        if (rawTargets == null || rawTargets.isEmpty()) {
            return List.of();
        }
        double ax = finiteOrZero(actorX);
        double ay = finiteOrZero(actorY);
        double az = finiteOrZero(actorZ);
        List<Vec3f> out = new ArrayList<>(Math.min(rawTargets.size(), CombatActorMotionCodec.MAX_TARGETS));
        for (Vec3f tp : rawTargets) {
            if (!isFiniteVec(tp)) {
                continue;
            }
            double dx = tp.x() - ax;
            double dy = tp.y() - ay;
            double dz = tp.z() - az;
            double dist = Math.hypot(Math.hypot(dx, dy), dz);
            if (!Double.isFinite(dist)) {
                continue;
            }
            if (dist > MAX_TARGET_DISTANCE) {
                double scale = MAX_TARGET_DISTANCE / dist;
                out.add(
                        new Vec3f(
                                (float) (ax + dx * scale),
                                (float) (ay + dy * scale),
                                (float) (az + dz * scale)));
            } else {
                out.add(tp);
            }
            if (out.size() >= CombatActorMotionCodec.MAX_TARGETS) {
                break;
            }
        }
        return out.isEmpty() ? List.of() : Collections.unmodifiableList(out);
    }

    /** Vivid canonical accent RGB color for each of the 6 combat jobs (24-bit {@code 0xRRGGBB}). */
    public static int jobAccentRgb(String jobId) {
        String norm = JobVisualProfile.normalizeJobId(jobId);
        return switch (norm) {
            case "warrior" -> 0xF97316;
            case "assassin" -> 0xC084FC;
            case "hunter" -> 0x22D3EE;
            case "mage" -> 0x60A5FA;
            case "priest" -> 0xFDE047;
            case "necromancer" -> 0x2DD4BF;
            default -> 0x38BDF8;
        };
    }

    private static int defaultJobRgb(String job) {
        return jobAccentRgb(job);
    }

    private static float finiteOrZero(float v) {
        return Float.isFinite(v) ? v : 0f;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
