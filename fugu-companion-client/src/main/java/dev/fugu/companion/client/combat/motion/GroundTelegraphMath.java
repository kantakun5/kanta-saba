package dev.fugu.companion.client.combat.motion;

import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.MeshQuad;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java deterministic ground attack-range, forward fan-arc, and impact-circle telegraph
 * generator derived directly from {@link MotionTimeline#hitboxes()}.
 */
public final class GroundTelegraphMath {
    public static final float GROUND_Y_OFFSET = 0.055f;
    public static final double MIN_RADIUS_METERS = 0.85;
    public static final double MAX_RADIUS_METERS = 5.50;
    public static final double WINDUP_LEAD_FRAMES = 8.0;
    public static final double FADE_TRAIL_FRAMES = 14.0;
    public static final int MAX_QUADS_PER_ACTOR = 240;

    private static final float GLOW_RIM_Y_LIFT = 0.012f;
    private static final float BASE_OUTLINE_ALPHA = 0.94f;
    private static final float BASE_FILL_ALPHA = 0.30f;
    private static final double RING_THICKNESS = 0.25;
    private static final double FAN_RIM_THICKNESS = 0.26;
    private static final double FAN_DARK_BORDER_WIDTH = 0.30;
    private static final float DARK_BORDER_Y_OFFSET = -0.004f;
    private static final int DARK_BORDER_RGB = 0x180904;

    private GroundTelegraphMath() {}

    public static List<MeshQuad> buildGroundTelegraphs(
            MotionTimeline clip,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            boolean reduceMotion) {
        return buildGroundTelegraphs(
                clip, frame, actorX, actorY, actorZ, bodyYawDeg, List.of(), VfxDensity.FULL, reduceMotion);
    }

    /**
     * Generates crisp ground range &amp; impact telegraphs at {@code actorY + 0.055f} for all
     * hitboxes active or winding up at {@code frame}. Returns empty for {@link VfxDensity#LOW}
     * or mobility-only clips with no hitboxes.
     */
    public static List<MeshQuad> buildGroundTelegraphs(
            MotionTimeline clip,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            List<Vec3f> targetPoints,
            VfxDensity density,
            boolean reduceMotion) {
        if (clip == null
                || !Double.isFinite(frame)
                || frame < 0.0
                || density == VfxDensity.LOW
                || clip.hitboxes().isEmpty()) {
            return List.of();
        }
        VfxDensity effDensity = density == null ? VfxDensity.FULL : density;
        float densityAlpha = effDensity == VfxDensity.CLEAN ? 0.88f : 1.0f;

        float ax = finiteOrZero(actorX);
        float ay = finiteOrZero(actorY);
        float az = finiteOrZero(actorZ);
        float yaw = finiteOrZero(bodyYawDeg);
        float gy = ay + GROUND_Y_OFFSET;

        String job = JobVisualProfile.normalizeJobId(clip.job());
        if (job.isEmpty()) {
            job = JobVisualProfile.normalizeJobId(clip.id());
        }
        int borderRgb = PixelVfxMath.jobAccentRgb(job);
        int activeBorderRgb = brightenRgb(borderRgb, 0.25);
        int fillRgb = borderRgb;

        Vec3f sanitizedTarget = firstFiniteTarget(ax, ay, az, targetPoints);
        int cap = reduceMotion ? (MAX_QUADS_PER_ACTOR / 2) : MAX_QUADS_PER_ACTOR;
        List<MeshQuad> out = new ArrayList<>();
        int emittedBoxes = 0;

        for (HitboxEvent hb : clip.hitboxes()) {
            if (hb == null) {
                continue;
            }
            double sf = hb.startFrame();
            double ef = Math.max(sf + 1.0, hb.endFrame());
            double windupStart = Math.max(0.0, sf - WINDUP_LEAD_FRAMES);
            double fadeEnd = ef + FADE_TRAIL_FRAMES;
            if (frame < windupStart || frame > fadeEnd) {
                continue;
            }
            if (emittedBoxes >= 3 || out.size() >= cap) {
                break;
            }

            boolean isActiveWindow = frame >= sf && frame <= ef;
            double lifeMul;
            if (frame < sf) {
                double u = clamp01((frame - windupStart) / Math.max(1.0, sf - windupStart));
                double pulse = reduceMotion ? 0.92 : (0.84 + 0.16 * Math.sin(frame * 0.75));
                lifeMul = (0.45 + 0.35 * u) * pulse;
            } else if (frame <= ef) {
                lifeMul = 1.25;
            } else {
                lifeMul = Math.max(0.0, 1.0 - clamp01((frame - ef) / FADE_TRAIL_FRAMES));
            }
            if (lifeMul <= 0.01) {
                continue;
            }

            int outlineAlpha = Math.max(0, Math.min(242,
                    (int) Math.round(255.0 * BASE_OUTLINE_ALPHA * lifeMul * densityAlpha)));
            int glowOutlineAlpha = Math.max(0, Math.min(225,
                    (int) Math.round(255.0 * BASE_OUTLINE_ALPHA * lifeMul * densityAlpha)));
            int innerRingAlpha = Math.max(0, Math.min(225,
                    (int) Math.round(glowOutlineAlpha * 0.72)));
            int fillAlpha = Math.max(0, Math.min(115,
                    (int) Math.round(255.0 * BASE_FILL_ALPHA * lifeMul * densityAlpha)));
            int outlineArgb = withAlpha(isActiveWindow ? activeBorderRgb : borderRgb, outlineAlpha);
            int glowOutlineArgb = withAlpha(activeBorderRgb, glowOutlineAlpha);
            int innerRingArgb = withAlpha(activeBorderRgb, innerRingAlpha);
            int fillArgb = withAlpha(fillRgb, fillAlpha);

            double sx = Math.abs(finiteOrDefault(hb.size().x(), 1.5f));
            double sz = Math.abs(finiteOrDefault(hb.size().z(), 1.5f));
            double rawRadius = Math.max(sx, sz) * 0.5;
            double radius = clamp(rawRadius, MIN_RADIUS_METERS, MAX_RADIUS_METERS);

            double offHoriz = Math.hypot(hb.offset().x(), hb.offset().z());
            Vec3f center;
            if (sanitizedTarget != null && offHoriz >= 2.0) {
                center = new Vec3f(sanitizedTarget.x(), gy, sanitizedTarget.z());
            } else {
                Vec3f localCenter = PixelVfxMath.localToWorld(
                        ax, ay, az, yaw, hb.offset().x(), 0.0f, hb.offset().z());
                center = new Vec3f(localCenter.x(), gy, localCenter.z());
            }

            String shape = hb.shape() == null ? "box" : hb.shape().trim().toLowerCase(Locale.ROOT);
            boolean isCone =
                    shape.equals("cone")
                            || shape.equals("arc")
                            || shape.equals("fan")
                            || (shape.equals("box")
                                    && hb.offset().z() >= 0.4f
                                    && ((sx > sz * 1.35 && radius >= 1.2)
                                            || (sx >= 2.8 && hb.offset().z() >= 1.2f)));
            boolean isLane =
                    !isCone
                            && shape.equals("box")
                            && sz > sx * 1.45
                            && sz >= 2.0;

            if (isCone) {
                Vec3f casterGround = new Vec3f(ax, gy, az);
                double fanRadius =
                        clamp(
                                Math.max(radius, hb.offset().z() + sz * 0.5),
                                MIN_RADIUS_METERS,
                                MAX_RADIUS_METERS);
                double fanAngle =
                        clamp(
                                Math.atan2(sx * 0.65, Math.max(0.8, hb.offset().z() * 0.85)) * 2.0,
                                Math.toRadians(68.0),
                                Math.toRadians(138.0));
                int darkBorderAlpha =
                        Math.max(
                                0,
                                Math.min(
                                        255,
                                        (int) Math.round(0xB8 * Math.min(1.0, lifeMul) * densityAlpha)));
                int darkBorderArgb = withAlpha(DARK_BORDER_RGB, darkBorderAlpha);
                emitFanTelegraph(
                        out,
                        cap,
                        casterGround,
                        yaw,
                        fanRadius,
                        fanAngle,
                        reduceMotion,
                        darkBorderArgb,
                        outlineArgb,
                        glowOutlineArgb,
                        innerRingArgb,
                        fillArgb);
                if (sanitizedTarget != null && out.size() < cap) {
                    Vec3f targetGround = new Vec3f(sanitizedTarget.x(), gy, sanitizedTarget.z());
                    emitCircleTelegraph(
                            out,
                            cap,
                            targetGround,
                            1.05,
                            reduceMotion,
                            outlineArgb,
                            glowOutlineArgb,
                            innerRingArgb,
                            fillArgb);
                }
            } else if (isLane) {
                double halfW = clamp(sx * 0.5, 0.45, MAX_RADIUS_METERS);
                double halfL = clamp(sz * 0.5, MIN_RADIUS_METERS, MAX_RADIUS_METERS);
                emitBoxTelegraph(
                        out, cap, center, yaw, halfW, halfL, outlineArgb, glowOutlineArgb, fillArgb);
            } else {
                emitCircleTelegraph(
                        out,
                        cap,
                        center,
                        radius,
                        reduceMotion,
                        outlineArgb,
                        glowOutlineArgb,
                        innerRingArgb,
                        fillArgb);
            }
            emittedBoxes++;
        }

        return out.isEmpty() ? List.of() : Collections.unmodifiableList(out);
    }

    private static void emitCircleTelegraph(
            List<MeshQuad> out,
            int cap,
            Vec3f center,
            double radius,
            boolean reduceMotion,
            int outlineArgb,
            int glowOutlineArgb,
            int innerRingArgb,
            int fillArgb) {
        int segs = reduceMotion ? 16 : 28;
        double rInner = Math.max(0.15, radius - RING_THICKNESS);
        double rRimInner = Math.max(0.15, radius - RING_THICKNESS * 0.55);
        double cx = center.x();
        double cy = center.y();
        float glowY = (float) (cy + GLOW_RIM_Y_LIFT);
        double cz = center.z();
        for (int i = 0; i < segs; i++) {
            double a0 = (i / (double) segs) * Math.PI * 2.0;
            double a1 = ((i + 1) / (double) segs) * Math.PI * 2.0;
            double c0 = Math.cos(a0);
            double s0 = Math.sin(a0);
            double c1 = Math.cos(a1);
            double s1 = Math.sin(a1);

            Vec3f in0 = new Vec3f((float) (cx + c0 * rInner), (float) cy, (float) (cz + s0 * rInner));
            Vec3f in1 = new Vec3f((float) (cx + c1 * rInner), (float) cy, (float) (cz + s1 * rInner));
            Vec3f out1 = new Vec3f((float) (cx + c1 * radius), (float) cy, (float) (cz + s1 * radius));
            Vec3f out0 = new Vec3f((float) (cx + c0 * radius), (float) cy, (float) (cz + s0 * radius));

            // Translucent interior wedge (upward +Y normal, non-overlapping with perimeter ring)
            addMeshQuad(out, cap, new MeshQuad(center, in1, in0, center, fillArgb, false));
            // Crisp outer perimeter ring (upward +Y normal)
            addMeshQuad(out, cap, new MeshQuad(in0, in1, out1, out0, outlineArgb, false));
        }
        // Additive glowing outer rim slightly lifted to prevent z-fighting
        for (int i = 0; i < segs; i++) {
            double a0 = (i / (double) segs) * Math.PI * 2.0;
            double a1 = ((i + 1) / (double) segs) * Math.PI * 2.0;
            double c0 = Math.cos(a0);
            double s0 = Math.sin(a0);
            double c1 = Math.cos(a1);
            double s1 = Math.sin(a1);

            Vec3f rimIn0 = new Vec3f((float) (cx + c0 * rRimInner), glowY, (float) (cz + s0 * rRimInner));
            Vec3f rimIn1 = new Vec3f((float) (cx + c1 * rRimInner), glowY, (float) (cz + s1 * rRimInner));
            Vec3f rimOut1 = new Vec3f((float) (cx + c1 * radius), glowY, (float) (cz + s1 * radius));
            Vec3f rimOut0 = new Vec3f((float) (cx + c0 * radius), glowY, (float) (cz + s0 * radius));
            addMeshQuad(out, cap, new MeshQuad(rimIn0, rimIn1, rimOut1, rimOut0, glowOutlineArgb, true));
        }
        // Thinner inner concentric guide ring at 0.66 * radius for larger circles
        if (radius >= 1.5 && !reduceMotion) {
            double rGuideOut = radius * 0.66;
            double rGuideIn = Math.max(0.15, rGuideOut - RING_THICKNESS * 0.45);
            for (int i = 0; i < segs; i++) {
                double a0 = (i / (double) segs) * Math.PI * 2.0;
                double a1 = ((i + 1) / (double) segs) * Math.PI * 2.0;
                double c0 = Math.cos(a0);
                double s0 = Math.sin(a0);
                double c1 = Math.cos(a1);
                double s1 = Math.sin(a1);

                Vec3f gIn0 = new Vec3f((float) (cx + c0 * rGuideIn), glowY, (float) (cz + s0 * rGuideIn));
                Vec3f gIn1 = new Vec3f((float) (cx + c1 * rGuideIn), glowY, (float) (cz + s1 * rGuideIn));
                Vec3f gOut1 = new Vec3f((float) (cx + c1 * rGuideOut), glowY, (float) (cz + s1 * rGuideOut));
                Vec3f gOut0 = new Vec3f((float) (cx + c0 * rGuideOut), glowY, (float) (cz + s0 * rGuideOut));
                addMeshQuad(out, cap, new MeshQuad(gIn0, gIn1, gOut1, gOut0, innerRingArgb, true));
            }
        }
    }

    private static void emitFanTelegraph(
            List<MeshQuad> out,
            int cap,
            Vec3f origin,
            float bodyYawDeg,
            double radius,
            double spanRad,
            boolean reduceMotion,
            int darkBorderArgb,
            int outlineArgb,
            int glowOutlineArgb,
            int innerRingArgb,
            int fillArgb) {
        int segs = reduceMotion ? 8 : 16;
        double rInner = Math.max(0.20, radius - FAN_RIM_THICKNESS);
        double rRimInner = Math.max(0.20, radius - FAN_RIM_THICKNESS * 0.55);
        double rDarkOuter = radius + (FAN_DARK_BORDER_WIDTH - FAN_RIM_THICKNESS) * 0.5;
        double rDarkInner = Math.max(0.15, rDarkOuter - FAN_DARK_BORDER_WIDTH);
        double yawRad = Math.toRadians(bodyYawDeg);
        // Local forward (+Z) maps to (-sin(yaw), cos(yaw)) in world XZ
        double fwdAngle = Math.atan2(-Math.sin(yawRad), Math.cos(yawRad));
        double startA = fwdAngle - spanRad * 0.5;
        double ox = origin.x();
        double oy = origin.y();
        float darkY = (float) (oy + DARK_BORDER_Y_OFFSET);
        float glowY = (float) (oy + GLOW_RIM_Y_LIFT);
        double oz = origin.z();

        // Dark contrast border strip beneath outer arc & radial rails so bright cleave pops on stone
        for (int i = 0; i < segs; i++) {
            double a0 = startA + (i / (double) segs) * spanRad;
            double a1 = startA + ((i + 1) / (double) segs) * spanRad;
            Vec3f dIn0 = new Vec3f((float) (ox + Math.sin(a0) * rDarkInner), darkY, (float) (oz + Math.cos(a0) * rDarkInner));
            Vec3f dIn1 = new Vec3f((float) (ox + Math.sin(a1) * rDarkInner), darkY, (float) (oz + Math.cos(a1) * rDarkInner));
            Vec3f dOut1 = new Vec3f((float) (ox + Math.sin(a1) * rDarkOuter), darkY, (float) (oz + Math.cos(a1) * rDarkOuter));
            Vec3f dOut0 = new Vec3f((float) (ox + Math.sin(a0) * rDarkOuter), darkY, (float) (oz + Math.cos(a0) * rDarkOuter));
            addMeshQuad(out, cap, new MeshQuad(dIn0, dOut0, dOut1, dIn1, darkBorderArgb, false));
        }
        emitRadialEdge(out, cap, ox, darkY, oz, rDarkOuter, startA, FAN_DARK_BORDER_WIDTH * 0.5, darkBorderArgb, false);
        emitRadialEdge(out, cap, ox, darkY, oz, rDarkOuter, startA + spanRad, FAN_DARK_BORDER_WIDTH * 0.5, darkBorderArgb, false);

        for (int i = 0; i < segs; i++) {
            double a0 = startA + (i / (double) segs) * spanRad;
            double a1 = startA + ((i + 1) / (double) segs) * spanRad;
            Vec3f in0 = new Vec3f((float) (ox + Math.sin(a0) * rInner), (float) oy, (float) (oz + Math.cos(a0) * rInner));
            Vec3f in1 = new Vec3f((float) (ox + Math.sin(a1) * rInner), (float) oy, (float) (oz + Math.cos(a1) * rInner));
            Vec3f out1 = new Vec3f((float) (ox + Math.sin(a1) * radius), (float) oy, (float) (oz + Math.cos(a1) * radius));
            Vec3f out0 = new Vec3f((float) (ox + Math.sin(a0) * radius), (float) oy, (float) (oz + Math.cos(a0) * radius));
            addMeshQuad(out, cap, new MeshQuad(origin, in0, in1, origin, fillArgb, false));
            addMeshQuad(out, cap, new MeshQuad(in0, out0, out1, in1, outlineArgb, false));
        }

        // Side radial border rails
        emitRadialEdge(out, cap, ox, oy, oz, rInner, startA, FAN_RIM_THICKNESS * 0.5, outlineArgb, false);
        emitRadialEdge(out, cap, ox, oy, oz, rInner, startA + spanRad, FAN_RIM_THICKNESS * 0.5, outlineArgb, false);

        // Additive glowing outer rim slightly lifted to prevent z-fighting
        for (int i = 0; i < segs; i++) {
            double a0 = startA + (i / (double) segs) * spanRad;
            double a1 = startA + ((i + 1) / (double) segs) * spanRad;
            Vec3f rIn0 = new Vec3f((float) (ox + Math.sin(a0) * rRimInner), glowY, (float) (oz + Math.cos(a0) * rRimInner));
            Vec3f rIn1 = new Vec3f((float) (ox + Math.sin(a1) * rRimInner), glowY, (float) (oz + Math.cos(a1) * rRimInner));
            Vec3f rOut1 = new Vec3f((float) (ox + Math.sin(a1) * radius), glowY, (float) (oz + Math.cos(a1) * radius));
            Vec3f rOut0 = new Vec3f((float) (ox + Math.sin(a0) * radius), glowY, (float) (oz + Math.cos(a0) * radius));
            addMeshQuad(out, cap, new MeshQuad(rIn0, rOut0, rOut1, rIn1, glowOutlineArgb, true));
        }
        emitRadialEdge(out, cap, ox, glowY, oz, rRimInner, startA, FAN_RIM_THICKNESS * 0.30, glowOutlineArgb, true);
        emitRadialEdge(out, cap, ox, glowY, oz, rRimInner, startA + spanRad, FAN_RIM_THICKNESS * 0.30, glowOutlineArgb, true);

        // Inner concentric guide arc at 0.62 * fanRadius for wide cleaves
        if (radius >= 2.0 && !reduceMotion) {
            double rGuideOut = radius * 0.62;
            double rGuideIn = Math.max(0.15, rGuideOut - FAN_RIM_THICKNESS * 0.45);
            for (int i = 0; i < segs; i++) {
                double a0 = startA + (i / (double) segs) * spanRad;
                double a1 = startA + ((i + 1) / (double) segs) * spanRad;
                Vec3f gIn0 = new Vec3f((float) (ox + Math.sin(a0) * rGuideIn), glowY, (float) (oz + Math.cos(a0) * rGuideIn));
                Vec3f gIn1 = new Vec3f((float) (ox + Math.sin(a1) * rGuideIn), glowY, (float) (oz + Math.cos(a1) * rGuideIn));
                Vec3f gOut1 = new Vec3f((float) (ox + Math.sin(a1) * rGuideOut), glowY, (float) (oz + Math.cos(a1) * rGuideOut));
                Vec3f gOut0 = new Vec3f((float) (ox + Math.sin(a0) * rGuideOut), glowY, (float) (oz + Math.cos(a0) * rGuideOut));
                addMeshQuad(out, cap, new MeshQuad(gIn0, gOut0, gOut1, gIn1, innerRingArgb, true));
            }
        }
    }

    private static void emitRadialEdge(
            List<MeshQuad> out,
            int cap,
            double ox,
            double oy,
            double oz,
            double len,
            double angle,
            double halfWidth,
            int argb,
            boolean additive) {
        double dx = Math.sin(angle);
        double dz = Math.cos(angle);
        double px = dz * halfWidth;
        double pz = -dx * halfWidth;
        Vec3f a = new Vec3f((float) (ox - px), (float) oy, (float) (oz - pz));
        Vec3f b = new Vec3f((float) (ox + px), (float) oy, (float) (oz + pz));
        Vec3f c = new Vec3f((float) (ox + dx * len + px), (float) oy, (float) (oz + dz * len + pz));
        Vec3f d = new Vec3f((float) (ox + dx * len - px), (float) oy, (float) (oz + dz * len - pz));
        addMeshQuad(out, cap, new MeshQuad(a, d, c, b, argb, additive));
    }

    private static void emitBoxTelegraph(
            List<MeshQuad> out,
            int cap,
            Vec3f center,
            float bodyYawDeg,
            double halfW,
            double halfL,
            int outlineArgb,
            int glowOutlineArgb,
            int fillArgb) {
        double inW = Math.max(0.15, halfW - RING_THICKNESS);
        double inL = Math.max(0.15, halfL - RING_THICKNESS);
        Vec3f ic0 = boxWorld(center, bodyYawDeg, -inW, -inL);
        Vec3f ic1 = boxWorld(center, bodyYawDeg, inW, -inL);
        Vec3f ic2 = boxWorld(center, bodyYawDeg, inW, inL);
        Vec3f ic3 = boxWorld(center, bodyYawDeg, -inW, inL);

        Vec3f oc0 = boxWorld(center, bodyYawDeg, -halfW, -halfL);
        Vec3f oc1 = boxWorld(center, bodyYawDeg, halfW, -halfL);
        Vec3f oc2 = boxWorld(center, bodyYawDeg, halfW, halfL);
        Vec3f oc3 = boxWorld(center, bodyYawDeg, -halfW, halfL);

        addMeshQuad(out, cap, new MeshQuad(ic0, ic3, ic2, ic1, fillArgb, false));
        addMeshQuad(out, cap, new MeshQuad(oc0, ic0, ic1, oc1, outlineArgb, false));
        addMeshQuad(out, cap, new MeshQuad(oc1, ic1, ic2, oc2, outlineArgb, false));
        addMeshQuad(out, cap, new MeshQuad(oc2, ic2, ic3, oc3, outlineArgb, false));
        addMeshQuad(out, cap, new MeshQuad(oc3, ic3, ic0, oc0, outlineArgb, false));

        // Additive glowing outer rim slightly lifted to prevent z-fighting
        double rimW = Math.max(0.15, halfW - RING_THICKNESS * 0.55);
        double rimL = Math.max(0.15, halfL - RING_THICKNESS * 0.55);
        Vec3f glowCenter = new Vec3f(center.x(), center.y() + GLOW_RIM_Y_LIFT, center.z());
        Vec3f ric0 = boxWorld(glowCenter, bodyYawDeg, -rimW, -rimL);
        Vec3f ric1 = boxWorld(glowCenter, bodyYawDeg, rimW, -rimL);
        Vec3f ric2 = boxWorld(glowCenter, bodyYawDeg, rimW, rimL);
        Vec3f ric3 = boxWorld(glowCenter, bodyYawDeg, -rimW, rimL);

        Vec3f roc0 = boxWorld(glowCenter, bodyYawDeg, -halfW, -halfL);
        Vec3f roc1 = boxWorld(glowCenter, bodyYawDeg, halfW, -halfL);
        Vec3f roc2 = boxWorld(glowCenter, bodyYawDeg, halfW, halfL);
        Vec3f roc3 = boxWorld(glowCenter, bodyYawDeg, -halfW, halfL);

        addMeshQuad(out, cap, new MeshQuad(roc0, ric0, ric1, roc1, glowOutlineArgb, true));
        addMeshQuad(out, cap, new MeshQuad(roc1, ric1, ric2, roc2, glowOutlineArgb, true));
        addMeshQuad(out, cap, new MeshQuad(roc2, ric2, ric3, roc3, glowOutlineArgb, true));
        addMeshQuad(out, cap, new MeshQuad(roc3, ric3, ric0, roc0, glowOutlineArgb, true));
    }

    private static Vec3f boxWorld(Vec3f center, float yawDeg, double lx, double lz) {
        Vec3f w = PixelVfxMath.localToWorld(center.x(), center.y(), center.z(), yawDeg, (float) lx, 0.0f, (float) lz);
        return new Vec3f(w.x(), center.y(), w.z());
    }

    private static Vec3f firstFiniteTarget(float ax, float ay, float az, List<Vec3f> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        for (Vec3f tp : raw) {
            if (tp == null
                    || !Float.isFinite(tp.x())
                    || !Float.isFinite(tp.y())
                    || !Float.isFinite(tp.z())) {
                continue;
            }
            double dx = tp.x() - ax;
            double dz = tp.z() - az;
            double dist = Math.hypot(dx, dz);
            if (!Double.isFinite(dist)) {
                continue;
            }
            if (dist > PixelVfxMath.MAX_TARGET_DISTANCE) {
                double s = PixelVfxMath.MAX_TARGET_DISTANCE / dist;
                return new Vec3f((float) (ax + dx * s), ay, (float) (az + dz * s));
            }
            return new Vec3f(tp.x(), ay, tp.z());
        }
        return null;
    }

    private static void addMeshQuad(List<MeshQuad> out, int cap, MeshQuad q) {
        if (out.size() >= cap || q == null) {
            return;
        }
        if (isFiniteVec(q.v0()) && isFiniteVec(q.v1()) && isFiniteVec(q.v2()) && isFiniteVec(q.v3())) {
            out.add(ensureUpwardNormal(q));
        }
    }

    private static MeshQuad ensureUpwardNormal(MeshQuad q) {
        Vec3f v0 = q.v0();
        Vec3f v1 = q.v1();
        Vec3f v2 = q.v2();
        Vec3f v3 = q.v3();
        double e1x = v1.x() - v0.x();
        double e1z = v1.z() - v0.z();
        double e2x = v2.x() - v0.x();
        double e2z = v2.z() - v0.z();
        double ny = e1z * e2x - e1x * e2z;
        if (ny < 0.0) {
            if (v0.equals(v3)) {
                return new MeshQuad(v0, v2, v1, v0, q.argb(), q.additive());
            }
            return new MeshQuad(v0, v3, v2, v1, q.argb(), q.additive());
        }
        return q;
    }

    private static boolean isFiniteVec(Vec3f v) {
        return v != null && Float.isFinite(v.x()) && Float.isFinite(v.y()) && Float.isFinite(v.z());
    }

    private static int brightenRgb(int rgb, double mixWhite) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        int nr = (int) Math.round(r + (255 - r) * mixWhite);
        int ng = (int) Math.round(g + (255 - g) * mixWhite);
        int nb = (int) Math.round(b + (255 - b) * mixWhite);
        return (Math.min(255, nr) << 16) | (Math.min(255, ng) << 8) | Math.min(255, nb);
    }

    private static int withAlpha(int rgb, int alpha) {
        int a = Math.max(0, Math.min(255, alpha));
        return (a << 24) | (rgb & 0x00FFFFFF);
    }

    private static float finiteOrZero(float v) {
        return Float.isFinite(v) ? v : 0f;
    }

    private static float finiteOrDefault(float v, float fallback) {
        return Float.isFinite(v) ? v : fallback;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double clamp01(double v) {
        return clamp(v, 0.0, 1.0);
    }
}
