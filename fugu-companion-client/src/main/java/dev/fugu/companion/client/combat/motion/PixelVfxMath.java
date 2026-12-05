package dev.fugu.companion.client.combat.motion;

import dev.fugu.companion.client.combat.motion.MotionTimeline.ParticleEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.TrailEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.BonePose;
import dev.fugu.companion.client.combat.motion.MotionTimelineEvaluator.EvaluatedFrame;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Deterministic pure-Java 3D world-space VFX geometry builder matching Web Studio
 * ({@code viewer3d.js} and {@code motion-eval.js}).
 */
public final class PixelVfxMath {
    public static final int REDUCE_MOTION_PARTICLE_CAP = 24;
    public static final int MAX_PARTICLES_PER_EMITTER = 120;
    public static final int MAX_TRAIL_QUADS_PER_ACTOR = 512;
    private static final int NORMAL_CRESCENT_SEGMENTS = 24;
    private static final int REDUCED_CRESCENT_SEGMENTS = 12;
    private static final int NORMAL_THRUST_SEGMENTS = 12;
    private static final int REDUCED_THRUST_SEGMENTS = 6;

    private PixelVfxMath() {}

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
            boolean additive) {}

    public record ParticleSprite(Vec3f worldPos, float size, float rotRad, int argb) {}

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
     * Generates dual-layer pixelated crescent slash quads (outer colored body {@code additive=false}
     * + bright inner glow core {@code additive=true}) in world space around the actor.
     */
    public static List<TrailQuad> buildTrailQuads(
            MotionTimeline clip,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            boolean reduceMotion) {
        if (clip == null || !Double.isFinite(frame)) {
            return List.of();
        }
        EvaluatedFrame ef = MotionTimelineEvaluator.evaluate(clip, frame);
        if (ef.activeTrails().isEmpty()) {
            return List.of();
        }

        BonePose bodyPose = ef.bone("body");
        double bodyLx = bodyPose.pos().x();
        double bodyLy = 0.75 + bodyPose.pos().y();
        // Bias crescent forward (+0.30 along actor +Z) and ~1.34Y so it shines in both 3P and 1P.
        double bodyLz = bodyPose.pos().z() + 0.30;
        double centerY = Math.max(1.20, Math.min(1.52, bodyLy + 0.59));
        double baseYaw = Math.toRadians(bodyPose.rot().y()) * 0.25;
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

            int bodyRgb = parseHexRgb(tr.color(), 0x38BDF8);
            int glowRgb = parseHexRgb(tr.glow(), 0xE0F7FF);
            int bodyAlpha = reduceMotion ? 180 : 238;
            int glowAlpha = reduceMotion ? 148 : 195;
            int bodyArgb = (bodyAlpha << 24) | bodyRgb;
            int glowArgb = (glowAlpha << 24) | glowRgb;

            String style = tr.style();
            String anchor = tr.anchor();
            boolean isLimbAnchor = "weapon".equals(anchor) || "leftArm".equals(anchor);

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
                        bodyArgb,
                        glowArgb,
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
                            bodyArgb,
                            glowArgb,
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
                            bodyArgb,
                            glowArgb,
                            reduceMotion);
                }
                continue;
            }

            if ("thrust".equals(style)) {
                double thrustSweepFrac = Math.min(1.0, 0.35 + prog * 0.85);
                double thrustLen = 2.35 * tr.radiusScale() * thrustSweepFrac;
                double baseHalfW = Math.max(0.20, width * 0.60) * tr.radiusScale();
                double tiltRad = Float.isFinite(tr.tiltDeg()) ? Math.toRadians(tr.tiltDeg()) : 0.0;
                double rollRad = Math.toRadians(tr.rollDeg());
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
                        bodyArgb,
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
                        glowArgb,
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
                        bodyArgb,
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
                        glowArgb,
                        true);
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
                    bodyArgb,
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
                    glowArgb,
                    true);
        }
        return Collections.unmodifiableList(quads);
    }

    /**
     * Deterministic particle builder matching Web Studio {@code motion-eval.js} (FNV-1a +
     * Mulberry32) across all 10 particle kinds.
     */
    public static List<ParticleSprite> buildParticles(
            MotionTimeline clip,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            boolean reduceMotion) {
        if (clip == null || !Double.isFinite(frame)) {
            return List.of();
        }
        EvaluatedFrame ef = MotionTimelineEvaluator.evaluate(clip, frame);
        if (ef.activeParticles().isEmpty()) {
            return List.of();
        }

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
            Vec3f anchorLocal = resolveAnchorLocal(ef, em.anchor());
            double ox = anchorLocal.x() + em.offset().x();
            double oy = anchorLocal.y() + em.offset().y();
            double oz = anchorLocal.z() + em.offset().z();
            String kind = em.kind();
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
                float size = (float) Math.max(0.09, scale * 1.25);
                float rotRad = (float) ((r1 + age * 2.0) * Math.PI);
                out.add(new ParticleSprite(worldPos, size, rotRad, argb));
            }
        }
        return Collections.unmodifiableList(out);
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
            int bodyArgb,
            int glowArgb,
            boolean reduceMotion) {
        List<Double> sampleFrames = sampleTrailFrames(tr.startFrame(), frame, reduceMotion);
        int n = sampleFrames.size();
        if (n < 2) {
            return;
        }

        boolean isLeftArm = "leftArm".equals(tr.anchor());
        double radiusScale = tr.radiusScale();
        Vec3f[] tipWorld = new Vec3f[n];
        Vec3f[] baseWorld = new Vec3f[n];
        for (int i = 0; i < n; i++) {
            EvaluatedFrame sEf = MotionTimelineEvaluator.evaluate(clip, sampleFrames.get(i));
            BonePose body = sEf.bone("body");
            double[] tipLocal;
            double[] baseLocal;
            if (isLeftArm) {
                BonePose leftArm = sEf.bone("leftArm");
                tipLocal =
                        transformLeftArmPoint(
                                body, leftArm, 0.0, -0.58, 0.08 + 0.74 * radiusScale);
                baseLocal = transformLeftArmPoint(body, leftArm, 0.0, -0.58, 0.08);
            } else {
                BonePose rightArm = sEf.bone("rightArm");
                BonePose weapon = sEf.bone("weapon");
                tipLocal =
                        transformWeaponPoint(
                                body, rightArm, weapon, 0.0, 0.0, 0.10 + 0.78 * radiusScale);
                baseLocal = transformWeaponPoint(body, rightArm, weapon, 0.0, 0.0, 0.10);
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
        emitRibbonLayer(quads, tipWorld, baseWorld, innerRatio, bodyArgb, false);
        emitRibbonLayer(quads, tipWorld, baseWorld, edgeRatio, glowArgb, true);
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
            int bodyArgb,
            int glowArgb,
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
            Vec3f pLocal = resolveAnchorLocal(sEf, anchor);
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
                bodyArgb,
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
                glowArgb,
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
            int argb,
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
                    new TrailQuad(
                            topWorld[i],
                            topWorld[i + 1],
                            botWorld[i + 1],
                            botWorld[i],
                            u0,
                            0f,
                            u1,
                            1f,
                            argb,
                            additive));
        }
    }

    private static void emitRibbonLayer(
            List<TrailQuad> quads,
            Vec3f[] tipWorld,
            Vec3f[] baseWorld,
            double ratio,
            int argb,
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
                    new TrailQuad(
                            tipWorld[i],
                            tipWorld[i + 1],
                            innerWorld[i + 1],
                            innerWorld[i],
                            u0,
                            0f,
                            u1,
                            1f,
                            argb,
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
            int argb,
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
                        new TrailQuad(
                                posEdge[i],
                                posEdge[i + 1],
                                negEdge[i + 1],
                                negEdge[i],
                                u0,
                                0f,
                                u1,
                                1f,
                                argb,
                                additive));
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
            int argb,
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
                    new TrailQuad(
                            outerWorld[i],
                            outerWorld[i + 1],
                            innerWorld[i + 1],
                            innerWorld[i],
                            u0,
                            0f,
                            u1,
                            1f,
                            argb,
                            additive));
        }
    }

    private static double crescentTaper(double u) {
        double raw = Math.pow(Math.max(1e-4, u), 0.85) * Math.pow(Math.max(1e-4, 1.0 - u), 0.5);
        return Math.max(0.05, Math.min(1.0, raw / 0.41));
    }

    private static Vec3f resolveAnchorLocal(EvaluatedFrame ef, String anchor) {
        BonePose body = ef.bone("body");
        if ("body".equals(anchor)) {
            return new Vec3f(body.pos().x(), 0.75f + body.pos().y() + 0.35f, body.pos().z());
        }
        if ("head".equals(anchor)) {
            BonePose head = ef.bone("head");
            double[] headPos = transformChainPoint(body, 0.0, 0.75, 0.0, head, 0.0, 0.75, 0.0);
            return new Vec3f(
                    (float) headPos[0], (float) (headPos[1] + 0.20), (float) headPos[2]);
        }
        if ("target".equals(anchor)) {
            return new Vec3f(0f, 1.15f, 3.0f);
        }
        if ("weapon".equals(anchor)) {
            BonePose rightArm = ef.bone("rightArm");
            BonePose weapon = ef.bone("weapon");
            double[] wPos = transformWeaponAnchor(body, rightArm, weapon);
            return new Vec3f((float) wPos[0], (float) wPos[1], (float) wPos[2]);
        }
        if ("leftArm".equals(anchor)) {
            BonePose leftArm = ef.bone("leftArm");
            double[] lPos = transformLeftArmPoint(body, leftArm, 0.0, -0.58, 0.08);
            return new Vec3f((float) lPos[0], (float) lPos[1], (float) lPos[2]);
        }
        if ("feet".equals(anchor)) {
            return new Vec3f(
                    body.pos().x(),
                    (float) Math.max(0.05, 0.08 + body.pos().y() * 0.2),
                    body.pos().z());
        }
        return new Vec3f(0f, 1.0f, 0f);
    }

    private static double[] transformChainPoint(
            BonePose parent,
            double px0,
            double py0,
            double pz0,
            BonePose child,
            double cx0,
            double cy0,
            double cz0) {
        double[] local = new double[] {cx0 + child.pos().x(), cy0 + child.pos().y(), cz0 + child.pos().z()};
        double[] rotated = rotateYxz(local[0], local[1], local[2], parent.rot());
        return new double[] {
            px0 + parent.pos().x() + rotated[0],
            py0 + parent.pos().y() + rotated[1],
            pz0 + parent.pos().z() + rotated[2]
        };
    }

    private static double[] transformWeaponAnchor(BonePose body, BonePose rightArm, BonePose weapon) {
        return transformWeaponPoint(body, rightArm, weapon, 0.0, 0.0, 0.0);
    }

    private static double[] transformWeaponPoint(
            BonePose body, BonePose rightArm, BonePose weapon, double px, double py, double pz) {
        double[] inWeapon = rotateYxz(px, py, pz, weapon.rot());
        double[] inArm =
                rotateYxz(
                        weapon.pos().x() + inWeapon[0],
                        -0.58 + weapon.pos().y() + inWeapon[1],
                        0.08 + weapon.pos().z() + inWeapon[2],
                        rightArm.rot());
        double[] inBody =
                rotateYxz(
                        -0.375 + rightArm.pos().x() + inArm[0],
                        0.68 + rightArm.pos().y() + inArm[1],
                        rightArm.pos().z() + inArm[2],
                        body.rot());
        return new double[] {
            body.pos().x() + inBody[0],
            0.75 + body.pos().y() + inBody[1],
            body.pos().z() + inBody[2]
        };
    }

    private static double[] transformLeftArmPoint(
            BonePose body, BonePose leftArm, double px, double py, double pz) {
        double[] inArm = rotateYxz(px, py, pz, leftArm.rot());
        double[] inBody =
                rotateYxz(
                        0.375 + leftArm.pos().x() + inArm[0],
                        0.68 + leftArm.pos().y() + inArm[1],
                        leftArm.pos().z() + inArm[2],
                        body.rot());
        return new double[] {
            body.pos().x() + inBody[0],
            0.75 + body.pos().y() + inBody[1],
            body.pos().z() + inBody[2]
        };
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

    private static float finiteOrZero(float v) {
        return Float.isFinite(v) ? v : 0f;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
