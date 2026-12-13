package dev.fugu.companion.client.combat.motion;

import dev.fugu.companion.client.combat.CombatActorMotionCodec;
import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.MotionTimeline.HitboxEvent;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.MeshQuad;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Deterministic pure-Java 6-job AAA 3D signature VFX generator matching Web Studio aesthetics
 * (Warrior honeycomb ward dome, Assassin spatial cuts &amp; venom coils, Mage faceted shards &amp; runes,
 * Priest cathedral sunbeams &amp; halo, Necromancer spectral chains &amp; bone ribs, Hunter wind rings
 * &amp; piercing rails).
 */
public final class SignatureVfxMath {
    public static final int MAX_MESH_QUADS_PER_ACTOR = 240;
    public static final int MAX_PARTICLES_PER_ACTOR = 72;
    public static final int CLEAN_MESH_QUADS_CAP = 148;
    public static final int CLEAN_PARTICLES_CAP = 44;
    private static final float CLEAN_ALPHA_SCALE = 0.72f;
    private static final double MAX_TARGET_DIST = PixelVfxMath.MAX_TARGET_DISTANCE;

    public record SignatureVfxResult(List<MeshQuad> meshes, List<ParticleSprite> particles) {
        public static final SignatureVfxResult EMPTY = new SignatureVfxResult(List.of(), List.of());

        public SignatureVfxResult {
            meshes = meshes == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(meshes));
            particles =
                    particles == null
                            ? List.of()
                            : Collections.unmodifiableList(new ArrayList<>(particles));
        }
    }

    private record CutWindow(double startFrame, double dur, int cutCount, boolean finisher) {}

    private SignatureVfxMath() {}

    public static SignatureVfxResult buildSignatureVfx(
            MotionTimeline clip,
            double frame,
            float actorX,
            float actorY,
            float actorZ,
            float bodyYawDeg,
            boolean reduceMotion) {
        return buildSignatureVfx(
                clip, frame, actorX, actorY, actorZ, bodyYawDeg, List.of(), VfxDensity.FULL, reduceMotion);
    }

    /**
     * Builds deterministic world-space 3D signature meshes and particles for the active clip.
     * Returns {@link SignatureVfxResult#EMPTY} when {@code density == VfxDensity.LOW} or inputs are invalid.
     */
    public static SignatureVfxResult buildSignatureVfx(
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
                || density == VfxDensity.LOW) {
            return SignatureVfxResult.EMPTY;
        }
        VfxDensity effDensity = density == null ? VfxDensity.FULL : density;
        boolean clean = effDensity == VfxDensity.CLEAN;
        int meshCap = clean ? CLEAN_MESH_QUADS_CAP : MAX_MESH_QUADS_PER_ACTOR;
        int particleCap = clean ? CLEAN_PARTICLES_CAP : MAX_PARTICLES_PER_ACTOR;
        if (reduceMotion) {
            meshCap = Math.max(16, meshCap / 2);
            particleCap = Math.max(8, particleCap / 2);
        }
        float alphaScale = clean ? CLEAN_ALPHA_SCALE : 1.0f;

        float ax = finiteOrZero(actorX);
        float ay = finiteOrZero(actorY);
        float az = finiteOrZero(actorZ);
        float yaw = finiteOrZero(bodyYawDeg);
        String clipId = clip.id() == null ? "" : clip.id().trim().toLowerCase(Locale.ROOT);
        String job = JobVisualProfile.normalizeJobId(clip.job());
        if (job.isEmpty()) {
            job = JobVisualProfile.normalizeJobId(clipId);
        }
        if (job.isEmpty()) {
            return SignatureVfxResult.EMPTY;
        }

        List<Vec3f> targets = sanitizeTargets(ax, ay, az, targetPoints);
        double tf = Math.max(8.0, clip.totalFrames());
        double firstHit = firstHitStart(clip, tf);
        Vec3f primaryTarget =
                !targets.isEmpty()
                        ? targets.get(0)
                        : PixelVfxMath.localToWorld(ax, ay, az, yaw, 0.0f, 1.05f, 2.25f);

        List<MeshQuad> meshes = new ArrayList<>();
        List<ParticleSprite> particles = new ArrayList<>();

        switch (job) {
            case "warrior" ->
                    buildWarriorSignature(
                            clip, clipId, frame, tf, firstHit, ax, ay, az, yaw, primaryTarget,
                            meshes, particles, meshCap, particleCap, alphaScale, reduceMotion);
            case "assassin" ->
                    buildAssassinSignature(
                            clip, clipId, frame, tf, firstHit, ax, ay, az, yaw, primaryTarget,
                            meshes, particles, meshCap, particleCap, alphaScale, reduceMotion);
            case "mage" ->
                    buildMageSignature(
                            clip, clipId, frame, tf, firstHit, ax, ay, az, yaw, targets, primaryTarget,
                            meshes, particles, meshCap, particleCap, alphaScale, reduceMotion);
            case "priest" ->
                    buildPriestSignature(
                            clip, clipId, frame, tf, firstHit, ax, ay, az, yaw, primaryTarget,
                            meshes, particles, meshCap, particleCap, alphaScale, reduceMotion);
            case "necromancer" ->
                    buildNecromancerSignature(
                            clip, clipId, frame, tf, firstHit, ax, ay, az, yaw, primaryTarget,
                            meshes, particles, meshCap, particleCap, alphaScale, reduceMotion);
            case "hunter" ->
                    buildHunterSignature(
                            clip, clipId, frame, tf, firstHit, ax, ay, az, yaw, targets, primaryTarget,
                            meshes, particles, meshCap, particleCap, alphaScale, reduceMotion);
            default -> {}
        }

        if (meshes.isEmpty() && particles.isEmpty()) {
            return SignatureVfxResult.EMPTY;
        }
        return new SignatureVfxResult(meshes, particles);
    }

    // =========================================================================
    // 1. WARRIOR: Hexagonal Honeycomb Ward Dome & Outward Ricochet Sparks
    // =========================================================================
    private static void buildWarriorSignature(
            MotionTimeline clip,
            String clipId,
            double frame,
            double tf,
            double firstHit,
            float ax,
            float ay,
            float az,
            float yaw,
            Vec3f primaryTarget,
            List<MeshQuad> meshes,
            List<ParticleSprite> particles,
            int meshCap,
            int particleCap,
            float alphaScale,
            boolean reduceMotion) {
        boolean isWard = clipId.equals("warrior_guard") || clipId.equals("warrior_counter");
        boolean isArena =
                clipId.equals("warrior_warcry")
                        || clipId.equals("warrior_cleave")
                        || clipId.startsWith("warrior_ult");
        if (!isWard && !isArena) {
            return;
        }
        double start = isWard ? 2.0 : Math.max(2.0, firstHit - 4.0);
        double end =
                clipId.equals("warrior_counter")
                        ? Math.max(start + 8.0, Math.min(18.0, firstHit + 4.0))
                        : Math.max(start + 10.0, tf - 2.0);
        if (frame < start || frame > end) {
            return;
        }
        double prog = clamp01((frame - start) / Math.max(1.0, end - start));
        double env = smoothstep(prog / 0.14) * smoothstep((1.0 - prog) / 0.18);
        double pop = 0.74 + 0.26 * easeOutBack(clamp01(prog / 0.18));
        if (env <= 0.01) {
            return;
        }

        int[][] hexCells =
                reduceMotion
                        ? new int[][] {
                            {0, 0}, {1, 0}, {-1, 0}, {0, 1}, {-1, 1}, {0, -1}, {1, -1}
                        }
                        : new int[][] {
                            {0, 0}, {1, 0}, {-1, 0}, {0, 1}, {-1, 1}, {0, -1}, {1, -1},
                            {2, 0}, {-2, 0}, {1, 1}, {-2, 1}, {-1, -1}, {2, -1}
                        };

        float domeRadius = isArena ? 1.38f : 1.12f;
        float hexR = (isArena ? 0.24f : 0.22f) * (float) pop;
        float centerY = 1.06f;
        float forwardZ = isWard ? 0.42f : 0.18f;

        int ironArgb = withAlpha(0x161B24, (int) Math.round(215 * env * alphaScale));
        int goldArgb = withAlpha(0xF8D57A, (int) Math.round(225 * env * alphaScale));
        int rimCoreArgb = withAlpha(0xFFF0BD, (int) Math.round(165 * env * alphaScale));

        // Curved faceted hexagonal honeycomb plates & warm-gold ribs around torso/front
        for (int[] cell : hexCells) {
            int q = cell[0];
            int r = cell[1];
            double sArc = hexR * Math.sqrt(3.0) * (q + r * 0.5);
            double yLoc = hexR * 1.5 * r;
            double radialDist = Math.hypot(sArc, yLoc);
            if (radialDist > 0.96) {
                continue;
            }
            double azAngle = sArc / domeRadius;
            if (isArena) {
                azAngle *= 1.45;
            }
            double elev = clamp((yLoc / (domeRadius * 1.42)) * 0.36, -0.45, 0.45);
            double cEl = Math.cos(elev);
            double sEl = Math.sin(elev);
            double sAz = Math.sin(azAngle);
            double cAz = Math.cos(azAngle);

            double nx = sAz * cEl;
            double ny = sEl;
            double nz = cAz * cEl;
            double ux = cAz;
            double uz = -sAz;
            double vx = -sAz * sEl;
            double vy = cEl;
            double vz = -cAz * sEl;

            double cx = nx * domeRadius;
            double cy = centerY + yLoc * 0.94;
            double cz = forwardZ + nz * domeRadius;

            appendHexCell(meshes, meshCap, ax, ay, az, yaw, cx, cy, cz, ux, 0.0, uz, vx, vy, vz,
                    hexR * 0.88, ironArgb, false);
            if (!reduceMotion || radialDist < 0.5) {
                appendHexBorderRibs(meshes, meshCap, ax, ay, az, yaw, cx + nx * 0.015,
                        cy + ny * 0.015, cz + nz * 0.015, ux, 0.0, uz, vx, vy, vz,
                        hexR * 0.92, 0.016, goldArgb, true);
            }
        }

        // Outer golden ward silhouette ring
        int rimSegs = reduceMotion ? 10 : 20;
        double rimR = (isArena ? 1.12 : 0.94) * pop;
        double arcSpan = isArena ? Math.PI * 2.0 : Math.PI * 1.35;
        double arcStart = isArena ? prog * 0.6 : -arcSpan * 0.5;
        for (int i = 0; i < rimSegs; i++) {
            double a0 = arcStart + (i / (double) rimSegs) * arcSpan;
            double a1 = arcStart + ((i + 1) / (double) rimSegs) * arcSpan;
            Vec3f p0 = wardRimPoint(ax, ay, az, yaw, domeRadius + 0.03, forwardZ, centerY, rimR, a0);
            Vec3f p1 = wardRimPoint(ax, ay, az, yaw, domeRadius + 0.03, forwardZ, centerY, rimR, a1);
            appendThickBeam(meshes, meshCap, p0, p1, 0.022, rimCoreArgb, true);
        }

        // Outward-flying ricochet spark needles (strictly outside dome perimeter, never inward into helmet)
        int sparkNeedles = reduceMotion ? 6 : 12;
        double impZ = forwardZ + domeRadius + 0.06;
        for (int s = 0; s < sparkNeedles; s++) {
            double th = Math.toRadians(-45.0 + s * (270.0 / sparkNeedles));
            double phase = (prog * 1.6 + s * 0.17) % 1.0;
            double ux = Math.cos(th) * 0.72;
            double uy = Math.sin(th) * 0.75;
            double uz = 0.58 + 0.30 * ((s % 3) * 0.33);
            double uLen = Math.hypot(ux, Math.hypot(uy, uz));
            ux /= uLen;
            uy /= uLen;
            uz /= uLen;

            double tailDist = 0.25 + phase * 0.65;
            double headDist = tailDist + 0.38 + (s % 3) * 0.10;
            double dropY = 0.09 * phase * phase;
            Vec3f tail = PixelVfxMath.localToWorld(ax, ay, az, yaw,
                    (float) (ux * tailDist),
                    (float) Math.max(0.15, centerY + uy * tailDist - dropY * 0.5),
                    (float) (impZ + uz * tailDist));
            Vec3f head = PixelVfxMath.localToWorld(ax, ay, az, yaw,
                    (float) (ux * headDist),
                    (float) Math.max(0.15, centerY + uy * headDist - dropY),
                    (float) (impZ + uz * headDist));
            int needleArgb = withAlpha(s % 2 == 0 ? 0xFFF3C4 : 0xF97316, (int) Math.round(235 * env * alphaScale));
            appendThickBeam(meshes, meshCap, tail, head, 0.014, needleArgb, true);
        }

        // Outward spark motes
        int moteCount = reduceMotion ? 4 : 8;
        int sparkAtlas = PixelVfxMath.atlasIndexForKind("pixel_spark");
        for (int m = 0; m < moteCount && particles.size() < particleCap; m++) {
            double mTh = Math.toRadians(-35 + m * 36.0 + prog * 40.0);
            double cycle = (prog * 1.8 + m * 0.21) % 1.0;
            double rad = 1.15 + cycle * 0.65;
            Vec3f pos = PixelVfxMath.localToWorld(ax, ay, az, yaw,
                    (float) (Math.cos(mTh) * rad * 0.85),
                    (float) clamp(centerY + Math.sin(mTh) * rad * 0.75, 0.25, 2.25),
                    (float) (impZ + 0.15 + cycle * 0.35));
            int pArgb = withAlpha(m % 2 == 0 ? 0xFFE082 : 0xF97316, (int) Math.round(220 * env * alphaScale));
            particles.add(new ParticleSprite(
                    pos, 0.065f + (m % 3) * 0.015f, (float) mTh, pArgb, sparkAtlas, 1.35f,
                    new Vec3f((float) Math.cos(mTh), (float) Math.sin(mTh), 0.5f)));
        }
    }

    // =========================================================================
    // 2. ASSASSIN: Spatial X-Slit Cuts & Coiling Venom Ribbon
    // =========================================================================
    private static void buildAssassinSignature(
            MotionTimeline clip,
            String clipId,
            double frame,
            double tf,
            double firstHit,
            float ax,
            float ay,
            float az,
            float yaw,
            Vec3f primaryTarget,
            List<MeshQuad> meshes,
            List<ParticleSprite> particles,
            int meshCap,
            int particleCap,
            float alphaScale,
            boolean reduceMotion) {
        boolean isVenom = clipId.equals("assassin_venom") || clipId.equals("assassin_detonate") || clipId.equals("assassin_smoke");
        boolean isSpatial =
                clipId.equals("assassin_flurry")
                        || clipId.equals("assassin_cull")
                        || clipId.equals("assassin_shadow_step")
                        || clipId.startsWith("assassin_ult")
                        || clipId.equals("assassin_heavy")
                        || clipId.equals("assassin_heavy_combo");
        if (!isVenom && !isSpatial) {
            return;
        }

        if (isVenom) {
            double start = clipId.equals("assassin_smoke") ? 4.0 : Math.max(3.0, firstHit - 2.0);
            double dur = Math.max(18.0, tf - start + 1.0);
            double dt = frame - start;
            if (dt < 0.0 || dt > dur) {
                return;
            }
            double u = clamp01(dt / dur);
            double env = smoothstep(dt / 3.0) * smoothstep((dur - dt) / 5.5);
            Vec3f center =
                    clipId.equals("assassin_smoke")
                            ? new Vec3f(ax, ay, az)
                            : new Vec3f(primaryTarget.x(), ay, primaryTarget.z());
            int ribbonCount = reduceMotion ? 2 : 3;
            int segs = reduceMotion ? 8 : 16;
            for (int r = 0; r < ribbonCount; r++) {
                double phase = (r / (double) ribbonCount) * Math.PI * 2.0 + u * Math.PI * 1.9;
                double rBase = 0.42 + r * 0.14 + u * 0.32;
                double rTop = rBase + 0.40;
                double h = (1.30 + r * 0.22) * smoothstep(dt / 6.0);
                int col = r == 1 ? 0x3B6E5B : (r == 2 ? 0xA855F7 : 0x1A211F);
                appendCoilRibbon(meshes, meshCap, center.x(), center.y() + 0.08f, center.z(),
                        rBase, rTop, h, 1.4, phase, 0.13, segs,
                        withAlpha(col, (int) Math.round(175 * env * alphaScale)), r == 2);
            }
            int dropCount = reduceMotion ? 6 : 12;
            int dropAtlas = PixelVfxMath.atlasIndexForKind("pixel_smoke");
            for (int b = 0; b < dropCount && particles.size() < particleCap; b++) {
                double bPhase = (u * 1.35 + (b / (double) dropCount)) % 1.0;
                double ang = b * 2.39996;
                double rad = 0.28 + (b % 4) * 0.22;
                Vec3f wp = new Vec3f(
                        (float) (center.x() + Math.sin(ang) * rad),
                        (float) (center.y() + 0.14 + bPhase * 1.35),
                        (float) (center.z() + Math.cos(ang) * rad));
                int rgb = b % 3 == 0 ? 0xC084FC : 0x3A6E5B;
                particles.add(new ParticleSprite(
                        wp, 0.075f, (float) (bPhase * 2.0),
                        withAlpha(rgb, (int) Math.round(200 * Math.sin(bPhase * Math.PI) * env * alphaScale)),
                        dropAtlas, 1.0f, new Vec3f(0f, 1f, 0f)));
            }
            return;
        }

        // Spatial X-slit cuts
        boolean isShadowStep = clipId.equals("assassin_shadow_step");
        Vec3f zone =
                isShadowStep
                        ? PixelVfxMath.localToWorld(ax, ay, az, yaw, 0.0f, 1.08f, 1.10f)
                        : new Vec3f(primaryTarget.x(), ay + 1.12f, primaryTarget.z());

        List<CutWindow> windows = collectCutWindows(clip, clipId, tf, reduceMotion);
        double[][] templates = {
            {24, -18, 0.0, 0.06, 0.0, 1.24},
            {-26, 20, 0.04, 0.04, 0.03, 1.22},
            {10, -10, -0.06, 0.14, -0.04, 1.02},
            {-32, -22, 0.08, 0.02, 0.06, 0.98},
            {30, 22, -0.08, -0.04, -0.05, 0.98},
            {-16, 14, 0.05, 0.18, 0.04, 0.96},
            {18, -14, -0.04, -0.08, 0.02, 0.94}
        };
        int crossAtlas = PixelVfxMath.atlasIndexForKind("pixel_cross");
        int sparkAtlas = PixelVfxMath.atlasIndexForKind("pixel_spark");

        for (int wi = 0; wi < windows.size(); wi++) {
            CutWindow cw = windows.get(wi);
            double wDt = frame - cw.startFrame();
            if (wDt < 0.0 || wDt > cw.dur()) {
                continue;
            }
            for (int c = 0; c < cw.cutCount(); c++) {
                double stagger = c * (cw.finisher() ? 0.55 : 0.85);
                double lDt = wDt - stagger;
                double lDur = cw.dur() - stagger * 0.35;
                if (lDt < 0.0 || lDt > lDur) {
                    continue;
                }
                double snap = easeOutExpo(clamp01((lDt + 0.6) / 1.8));
                double dissolve = smoothstep((lDur - lDt) / 4.5);
                double[] tpl = templates[(c + wi * 2) % templates.length];
                double len = (1.52 + (c % 3) * 0.20) * (cw.finisher() ? 1.10 : 0.95) * tpl[5];
                double azAngle = Math.toRadians(tpl[0]);
                double ayAngle = Math.toRadians(tpl[1] + yaw);

                double ox = zone.x() + tpl[2];
                double oy = zone.y() + tpl[3];
                double oz = zone.z() + tpl[4];
                double dx = Math.cos(azAngle) * Math.cos(ayAngle) * len * 0.5 * snap;
                double dy = Math.sin(azAngle) * len * 0.5 * snap;
                double dz = Math.cos(azAngle) * Math.sin(ayAngle) * len * 0.5 * snap;

                Vec3f p0 = new Vec3f((float) (ox - dx), (float) (oy - dy), (float) (oz - dz));
                Vec3f p1 = new Vec3f((float) (ox + dx), (float) (oy + dy), (float) (oz + dz));
                int backArgb = withAlpha(0x1E0B36, (int) Math.round(220 * dissolve * alphaScale));
                int coreRgb = (c % 3 == 0) ? 0x22D3EE : (c % 2 == 0 ? 0xC084FC : 0xF43F5E);
                int coreArgb = withAlpha(coreRgb, (int) Math.round(240 * dissolve * alphaScale));
                int flashArgb = withAlpha(0xFFF0F4, (int) Math.round(245 * dissolve * alphaScale));
                appendCrossedRibbon(meshes, meshCap, p0, p1, 0.042 * dissolve, backArgb, false);
                appendCrossedRibbon(meshes, meshCap, p0, p1, 0.016 * dissolve, coreArgb, true);
                appendThickBeam(meshes, meshCap, p0, p1, 0.007 * dissolve, flashArgb, true);

                if (particles.size() < particleCap && lDt <= 6.5) {
                    double gFade = Math.pow(1.0 - clamp01(lDt / 6.5), 1.3);
                    int gArgb = withAlpha(coreRgb, (int) Math.round(225 * gFade * alphaScale));
                    particles.add(new ParticleSprite(
                            p1, 0.085f, (float) azAngle, gArgb,
                            c % 2 == 0 ? crossAtlas : sparkAtlas, 1.45f,
                            new Vec3f((float) dx, (float) dy, (float) dz)));
                }
            }
        }
    }

    // =========================================================================
    // 3. MAGE: Orbiting 3D Octahedron Crystals & Etched Rotating Rune Rings
    // =========================================================================
    private static void buildMageSignature(
            MotionTimeline clip,
            String clipId,
            double frame,
            double tf,
            double firstHit,
            float ax,
            float ay,
            float az,
            float yaw,
            List<Vec3f> targets,
            Vec3f primaryTarget,
            List<MeshQuad> meshes,
            List<ParticleSprite> particles,
            int meshCap,
            int particleCap,
            float alphaScale,
            boolean reduceMotion) {
        double start = clipId.contains("dodge") ? 2.0 : Math.max(2.0, firstHit - 8.0);
        double end = Math.max(start + 10.0, tf - 2.0);
        if (frame < start || frame > end) {
            return;
        }
        double prog = clamp01((frame - start) / Math.max(1.0, end - start));
        double env = smoothstep(prog / 0.14) * smoothstep((1.0 - prog) / 0.18);
        if (env <= 0.01) {
            return;
        }

        boolean isFrost = clipId.contains("frost");
        boolean isFire = clipId.contains("fire") || clipId.contains("heavy");
        boolean isLightning = clipId.contains("lightning");

        int topRgb;
        int botRgb;
        int runeRgb;
        if (isFrost) {
            topRgb = 0xE6F7FF;
            botRgb = 0x5BA4D4;
            runeRgb = 0x98D4FA;
        } else if (isFire) {
            topRgb = 0xFDE047;
            botRgb = 0xEA580C;
            runeRgb = 0xFB923C;
        } else if (isLightning) {
            topRgb = 0xFFF6DC;
            botRgb = 0x60A5FA;
            runeRgb = 0xFDE047;
        } else {
            topRgb = 0xC4B5FD;
            botRgb = 0x4F46E5;
            runeRgb = 0x60A5FA;
        }

        boolean targetCentered =
                clipId.equals("mage_gravity")
                        || clipId.equals("mage_arcane_orb")
                        || clipId.equals("mage_fireball")
                        || clipId.startsWith("mage_ult");
        Vec3f center =
                targetCentered
                        ? new Vec3f(primaryTarget.x(), ay, primaryTarget.z())
                        : new Vec3f(ax, ay, az);

        // 4-6 orbiting faceted 3D octahedron crystals
        int crystalCount = reduceMotion ? 4 : (clipId.startsWith("mage_ult") || isFrost ? 6 : 5);
        int topArgb = withAlpha(topRgb, (int) Math.round(230 * env * alphaScale));
        int botArgb = withAlpha(botRgb, (int) Math.round(215 * env * alphaScale));
        for (int s = 0; s < crystalCount; s++) {
            double orbitAz = (s / (double) crystalCount) * Math.PI * 2.0 + prog * 3.1;
            double orbitR = (clipId.contains("dodge") ? 0.72 : 1.05) + (s % 2) * 0.26;
            double cx = center.x() + Math.sin(orbitAz) * orbitR;
            double cy = center.y() + 0.85 + (s % 3) * 0.30 + Math.sin(prog * 5.2 + s) * 0.09;
            double cz = center.z() + Math.cos(orbitAz) * orbitR;
            double sc = (0.16 + (s % 3) * 0.035) * env;
            appendOctahedron(
                    meshes, meshCap, cx, cy, cz, sc, sc * 2.2, orbitAz + prog * 2.2, topArgb, botArgb, isFrost);
        }

        // Etched horizontal rotating rune segments around caster/target
        int outerSegs = reduceMotion ? 8 : 16;
        int innerSegs = reduceMotion ? 6 : 12;
        double runeR = (isFrost ? 1.85 : (clipId.startsWith("mage_ult") ? 1.60 : 1.18)) * (0.78 + 0.22 * env);
        int outerArgb = withAlpha(runeRgb, (int) Math.round(210 * env * alphaScale));
        int innerArgb = withAlpha(topRgb, (int) Math.round(180 * env * alphaScale));
        appendHorizontalRuneRing(
                meshes, meshCap, center.x(), center.y() + 0.045f, center.z(),
                runeR, 0.055, outerSegs, prog * 1.4, outerArgb, false);
        appendHorizontalRuneRing(
                meshes, meshCap, center.x(), center.y() + 0.050f, center.z(),
                runeR * 0.64, 0.042, innerSegs, -prog * 2.1, innerArgb, false);

        // Chain lightning / arcane spark links & orbiting rune motes
        int runeAtlas = PixelVfxMath.atlasIndexForKind(isFrost ? "pixel_frost" : "pixel_runes");
        int sparkAtlas = PixelVfxMath.atlasIndexForKind("pixel_spark");
        if (isLightning && !targets.isEmpty()) {
            for (int t = 0; t < targets.size(); t++) {
                Vec3f tp = targets.get(t);
                Vec3f from = t == 0 ? new Vec3f(ax, ay + 1.15f, az) : targets.get(t - 1);
                Vec3f mid = new Vec3f(
                        (from.x() + tp.x()) * 0.5f,
                        (from.y() + tp.y()) * 0.5f + 0.25f,
                        (from.z() + tp.z()) * 0.5f);
                int arcArgb = withAlpha(0xFDE047, (int) Math.round(235 * env * alphaScale));
                appendThickBeam(meshes, meshCap, from, mid, 0.024, arcArgb, true);
                appendThickBeam(meshes, meshCap, mid, tp, 0.024, arcArgb, true);
            }
        }
        int moteCount = reduceMotion ? 5 : 10;
        for (int m = 0; m < moteCount && particles.size() < particleCap; m++) {
            double th = (m / (double) moteCount) * Math.PI * 2.0 + prog * 3.8;
            double rad = runeR * (0.45 + 0.45 * ((m % 3) / 2.0));
            Vec3f wp = new Vec3f(
                    (float) (center.x() + Math.sin(th) * rad),
                    (float) (center.y() + 0.25 + (m % 4) * 0.34),
                    (float) (center.z() + Math.cos(th) * rad));
            int rgb = m % 2 == 0 ? topRgb : runeRgb;
            particles.add(new ParticleSprite(
                    wp, 0.068f, (float) th,
                    withAlpha(rgb, (int) Math.round(215 * env * alphaScale)),
                    m % 3 == 0 ? sparkAtlas : runeAtlas, 1.1f, new Vec3f(0f, 1f, 0f)));
        }
    }

    // =========================================================================
    // 4. PRIEST: Angled Cathedral Sunbeams, Sanctuary Halo & Rising Motes
    // =========================================================================
    private static void buildPriestSignature(
            MotionTimeline clip,
            String clipId,
            double frame,
            double tf,
            double firstHit,
            float ax,
            float ay,
            float az,
            float yaw,
            Vec3f primaryTarget,
            List<MeshQuad> meshes,
            List<ParticleSprite> particles,
            int meshCap,
            int particleCap,
            float alphaScale,
            boolean reduceMotion) {
        boolean selfSanctuary =
                clipId.equals("priest_heal")
                        || clipId.equals("priest_bloom")
                        || clipId.equals("priest_aegis")
                        || clipId.equals("priest_blessing")
                        || clipId.equals("priest_purify")
                        || clipId.contains("dodge");
        double start = selfSanctuary ? 2.0 : Math.max(2.0, firstHit - 3.0);
        double end = Math.max(start + 12.0, tf - 2.0);
        if (frame < start || frame > end) {
            return;
        }
        double prog = clamp01((frame - start) / Math.max(1.0, end - start));
        double env = smoothstep(prog / 0.16) * smoothstep((1.0 - prog) / 0.22);
        if (env <= 0.01) {
            return;
        }

        Vec3f center = selfSanctuary ? new Vec3f(ax, ay, az) : new Vec3f(primaryTarget.x(), ay, primaryTarget.z());
        int shaftCount = reduceMotion ? 4 : (clipId.contains("basic_") ? 4 : 6);
        double horizX = 0.56;
        double horizZ = 0.83;
        double yBot = center.y() + 0.05;
        double yTop = center.y() + 5.20;

        int beamNormArgb = withAlpha(0xF6E6BE, (int) Math.round(78 * env * alphaScale));
        int beamAddArgb = withAlpha(0xFFF8E4, (int) Math.round(44 * env * alphaScale));

        // 4-6 angled cathedral sunbeam shafts descending from y=5.2 -> 0.05
        for (int b = 0; b < shaftCount; b++) {
            double normIdx = b - (shaftCount - 1) * 0.5;
            double slant = Math.toRadians(22.0 + normIdx * 0.9);
            double spread = normIdx * 0.34;
            double perp = ((b % 2) * 2 - 1) * 0.20;
            double footX = center.x() + horizX * spread - horizZ * perp;
            double footZ = center.z() + horizZ * spread + horizX * perp;
            double topShift = (yTop - yBot) * Math.tan(slant);
            Vec3f bot = new Vec3f((float) footX, (float) yBot, (float) footZ);
            Vec3f top = new Vec3f(
                    (float) (footX + horizX * topShift),
                    (float) yTop,
                    (float) (footZ + horizZ * topShift));
            double hw = (Math.abs(normIdx) <= 0.6 ? 0.38 : 0.28);
            appendCrossedRibbon(meshes, meshCap, bot, top, hw, beamNormArgb, false);
            appendThickBeam(meshes, meshCap, bot, top, hw * 0.52, beamAddArgb, true);
        }

        // Octagonal golden sanctuary halo ring on courtyard floor
        double haloR = clipId.startsWith("priest_ult") ? 1.72 : (clipId.equals("priest_aegis") ? 1.32 : 1.44);
        int octSegs = reduceMotion ? 8 : 16;
        int outerGold = withAlpha(0xD4AD52, (int) Math.round(205 * env * alphaScale));
        int innerGold = withAlpha(0xFFF0C8, (int) Math.round(165 * env * alphaScale));
        appendHorizontalRuneRing(
                meshes, meshCap, center.x(), center.y() + 0.04f, center.z(),
                haloR, 0.065, octSegs, prog * 0.65, outerGold, false);
        appendHorizontalRuneRing(
                meshes, meshCap, center.x(), center.y() + 0.045f, center.z(),
                haloR * 0.66, 0.045, 8, -prog * 0.95, innerGold, true);

        // Rising tiny warm-gold twinkling motes inside the sunbeams
        int moteCount = reduceMotion ? 7 : 14;
        int holyAtlas = PixelVfxMath.atlasIndexForKind("pixel_holy");
        for (int m = 0; m < moteCount && particles.size() < particleCap; m++) {
            double mCycle = (prog * 1.1 + (m / (double) moteCount)) % 1.0;
            double ang = m * 2.39996;
            double rad = 0.16 + (m % 5) * (haloR * 0.15);
            double climb = 0.15 + mCycle * 3.2;
            double slantOffset = climb * 0.38;
            Vec3f wp = new Vec3f(
                    (float) (center.x() + Math.sin(ang) * rad + horizX * slantOffset),
                    (float) (center.y() + 0.08 + climb),
                    (float) (center.z() + Math.cos(ang) * rad + horizZ * slantOffset));
            double twinkle = 0.55 + 0.45 * Math.sin(prog * 15.0 + m * 2.0);
            int alpha = (int) Math.round(210 * Math.sin(mCycle * Math.PI) * env * twinkle * alphaScale);
            int rgb = m % 2 == 0 ? 0xFFF3C8 : 0xFDE047;
            particles.add(new ParticleSprite(
                    wp, 0.046f + (m % 3) * 0.012f, (float) (mCycle * 3.0),
                    withAlpha(rgb, alpha), holyAtlas, 1.0f, new Vec3f(0f, 1f, 0f)));
        }
    }

    // =========================================================================
    // 5. NECROMANCER: 3 Spiraling Dark-Iron Chain Pillars, Bone Ribs & Teal Wisps
    // =========================================================================
    private static void buildNecromancerSignature(
            MotionTimeline clip,
            String clipId,
            double frame,
            double tf,
            double firstHit,
            float ax,
            float ay,
            float az,
            float yaw,
            Vec3f primaryTarget,
            List<MeshQuad> meshes,
            List<ParticleSprite> particles,
            int meshCap,
            int particleCap,
            float alphaScale,
            boolean reduceMotion) {
        boolean selfCast = clipId.equals("necromancer_summon") || clipId.equals("necromancer_wraith_armor") || clipId.contains("dodge");
        double start = selfCast ? 2.0 : Math.max(2.0, firstHit - 4.0);
        double end = Math.max(start + 12.0, tf - 2.0);
        if (frame < start || frame > end) {
            return;
        }
        double prog = clamp01((frame - start) / Math.max(1.0, end - start));
        double env = smoothstep((prog + 0.05) / 0.14) * smoothstep((1.0 - prog) / 0.18);
        double lift = easeOutBack(clamp01((prog + 0.08) / 0.22)) * smoothstep((1.0 - prog) / 0.16);
        if (env <= 0.01) {
            return;
        }

        Vec3f center = selfCast ? new Vec3f(ax, ay, az) : new Vec3f(primaryTarget.x(), ay, primaryTarget.z());
        int ironArgb = withAlpha(0x262930, (int) Math.round(235 * env * alphaScale));
        int steelArgb = withAlpha(0x6E7D8C, (int) Math.round(220 * env * alphaScale));
        int boneArgb = withAlpha(0xEBE5D5, (int) Math.round(235 * env * alphaScale));
        int tealSpineArgb = withAlpha(0x2DD4BF, (int) Math.round(180 * env * alphaScale));

        // 3 spiraling dark-iron chain pillars with alternating orthogonal link quads
        int strandCount = 3;
        int linksPerStrand = reduceMotion ? 6 : 11;
        for (int st = 0; st < strandCount; st++) {
            double baseAz = (st / (double) strandCount) * Math.PI * 2.0 + 0.42 + prog * 0.25;
            for (int lk = 0; lk < linksPerStrand; lk++) {
                double u = (lk + 0.5) / linksPerStrand;
                double th = baseAz + u * 0.58 * Math.PI * 2.0;
                double rCur = (1.14 - 0.30 * Math.pow(u, 1.35));
                double yCur = center.y() + (0.14 + u * 1.48) * Math.max(0.08, lift);
                double px = center.x() + Math.sin(th) * rCur;
                double pz = center.z() + Math.cos(th) * rCur;
                double linkH = 0.16 * Math.min(1.0, lift);
                double linkW = 0.075 * Math.min(1.0, lift);
                double ang = th + (lk % 2 == 0 ? 0.0 : Math.PI * 0.5);
                double ux = Math.cos(ang) * linkW;
                double uz = -Math.sin(ang) * linkW;
                Vec3f v0 = new Vec3f((float) (px - ux), (float) (yCur - linkH * 0.5), (float) (pz - uz));
                Vec3f v1 = new Vec3f((float) (px + ux), (float) (yCur - linkH * 0.5), (float) (pz + uz));
                Vec3f v2 = new Vec3f((float) (px + ux), (float) (yCur + linkH * 0.5), (float) (pz + uz));
                Vec3f v3 = new Vec3f((float) (px - ux), (float) (yCur + linkH * 0.5), (float) (pz - uz));
                addMeshQuad(meshes, meshCap, new MeshQuad(v0, v1, v2, v3, lk % 2 == 0 ? ironArgb : steelArgb, false));
            }
        }

        // Curving bone-white / spectral-teal rib arcs encircling target point
        int ribCount = reduceMotion ? 4 : 7;
        int ribSegs = reduceMotion ? 2 : 3;
        for (int rIdx = 0; rIdx < ribCount; rIdx++) {
            double ribAz = (rIdx / (double) ribCount) * Math.PI * 2.0 + 0.25;
            double rBase = 1.02 + (rIdx % 2) * 0.08;
            double maxH = (1.38 + (rIdx % 3) * 0.14) * Math.max(0.08, lift);
            for (int s = 0; s < ribSegs; s++) {
                double t0 = s / (double) ribSegs;
                double t1 = (s + 1) / (double) ribSegs;
                Vec3f p0 = ribPoint(center, ribAz, rBase, maxH, t0);
                Vec3f p1 = ribPoint(center, ribAz, rBase, maxH, t1);
                double thick = 0.068 * (1.0 - t0 * 0.45) * Math.min(1.0, lift);
                appendThickBeam(meshes, meshCap, p0, p1, thick, boneArgb, false);
                appendThickBeam(meshes, meshCap, p0, p1, thick * 0.42, tealSpineArgb, true);
            }
        }

        // Eerie rising teal graveyard wisps
        int wispCount = reduceMotion ? 5 : 10;
        int soulAtlas = PixelVfxMath.atlasIndexForKind("pixel_soul");
        for (int w = 0; w < wispCount && particles.size() < particleCap; w++) {
            double wCycle = (prog * 1.25 + (w / (double) wispCount)) % 1.0;
            double th = (w / (double) wispCount) * Math.PI * 2.0 + wCycle * Math.PI * 2.4;
            double rad = 0.46 + (1.0 - wCycle * 0.42) * 0.78;
            Vec3f wp = new Vec3f(
                    (float) (center.x() + Math.sin(th) * rad),
                    (float) (center.y() + 0.20 + wCycle * 1.85),
                    (float) (center.z() + Math.cos(th) * rad));
            int rgb = w % 2 == 0 ? 0x2DD4BF : 0xB8D4CA;
            particles.add(new ParticleSprite(
                    wp, 0.072f, (float) (wCycle * 2.4),
                    withAlpha(rgb, (int) Math.round(200 * Math.sin(wCycle * Math.PI) * env * alphaScale)),
                    soulAtlas, 1.2f, new Vec3f(0f, 1f, 0f)));
        }
    }

    // =========================================================================
    // 6. HUNTER: Expanding Emerald/Cyan Wind Rings & Piercing Arrow Rail Streaks
    // =========================================================================
    private static void buildHunterSignature(
            MotionTimeline clip,
            String clipId,
            double frame,
            double tf,
            double firstHit,
            float ax,
            float ay,
            float az,
            float yaw,
            List<Vec3f> targets,
            Vec3f primaryTarget,
            List<MeshQuad> meshes,
            List<ParticleSprite> particles,
            int meshCap,
            int particleCap,
            float alphaScale,
            boolean reduceMotion) {
        double start = Math.max(1.0, Math.min(firstHit - 5.0, tf * 0.12));
        double end = Math.max(start + 12.0, tf - 1.5);
        if (frame < start || frame > end) {
            return;
        }
        double prog = clamp01((frame - start) / Math.max(1.0, end - start));
        double env = smoothstep(prog / 0.14) * smoothstep((1.0 - prog) / 0.18);
        if (env <= 0.01) {
            return;
        }

        boolean isRain = clipId.equals("hunter_rain");
        boolean isDash = clipId.equals("hunter_backstep") || clipId.contains("dodge");
        Vec3f origin = PixelVfxMath.localToWorld(ax, ay, az, yaw, 0.0f, 1.18f, 0.55f);
        Vec3f dest =
                isRain
                        ? new Vec3f(primaryTarget.x(), ay + 0.25f, primaryTarget.z())
                        : (isDash
                                ? PixelVfxMath.localToWorld(ax, ay, az, yaw, 0.0f, 1.05f, -1.85f)
                                : primaryTarget);

        double dx = dest.x() - origin.x();
        double dy = dest.y() - origin.y();
        double dz = dest.z() - origin.z();
        double dLen = Math.hypot(dx, Math.hypot(dy, dz));
        if (dLen < 0.25) {
            Vec3f fwd = PixelVfxMath.localToWorld(0f, 0f, 0f, yaw, 0f, 0f, 1f);
            dx = fwd.x();
            dy = 0.0;
            dz = fwd.z();
            dLen = 1.0;
        }
        double dirX = dx / dLen;
        double dirY = dy / dLen;
        double dirZ = dz / dLen;

        // Orthonormal basis perpendicular to travel/shot direction
        double refX = Math.abs(dirY) > 0.9 ? 1.0 : 0.0;
        double refY = Math.abs(dirY) > 0.9 ? 0.0 : 1.0;
        double ux = refY * dirZ;
        double uy = -refX * dirZ;
        double uz = refX * dirY - refY * dirX;
        double uLen = Math.hypot(ux, Math.hypot(uy, uz));
        ux /= uLen;
        uy /= uLen;
        uz /= uLen;
        double vx = dirY * uz - dirZ * uy;
        double vy = dirZ * ux - dirX * uz;
        double vz = dirX * uy - dirY * ux;

        // Expanding crisp emerald/cyan wind-pressure torus ribbon rings
        int ringCount = reduceMotion ? 2 : 4;
        int ringSegs = reduceMotion ? 8 : 14;
        for (int m = 0; m < ringCount; m++) {
            double frac = (m + 0.4) / ringCount;
            double rGrow = 0.55 + 0.45 * Math.sin(clamp01(prog * 1.4 - m * 0.15) * Math.PI * 0.5);
            double rad = (0.34 + frac * 0.36) * rGrow;
            double cx = isRain ? (dest.x() + (m - 1.5) * 0.35) : (origin.x() + dx * frac * 0.78);
            double cy = isRain ? (ay + 0.5 + m * 0.85) : (origin.y() + dy * frac * 0.78);
            double cz = isRain ? (dest.z() + (m % 2 == 0 ? 0.25 : -0.25)) : (origin.z() + dz * frac * 0.78);
            int rgb = m % 2 == 0 ? 0x22D3EE : 0x10B981;
            int argb = withAlpha(rgb, (int) Math.round(205 * env * alphaScale));
            appendOrientedRing(
                    meshes, meshCap, cx, cy, cz, ux, uy, uz, vx, vy, vz, rad, 0.042, ringSegs, argb, true);
        }

        // Slender stretched arrow piercing-rail streak planes along forward/target vectors
        int railCount = reduceMotion ? 3 : (clipId.equals("hunter_rapid") || clipId.startsWith("hunter_ult") ? 6 : 4);
        int railArgb = withAlpha(0x22D3EE, (int) Math.round(220 * env * alphaScale));
        int coreArgb = withAlpha(0xFFF8D6, (int) Math.round(235 * env * alphaScale));
        for (int r = 0; r < railCount; r++) {
            double ang = (r / (double) railCount) * Math.PI * 2.0;
            double spread = r == 0 ? 0.0 : (0.14 + (r % 2) * 0.08);
            double offX = (ux * Math.cos(ang) + vx * Math.sin(ang)) * spread;
            double offY = (uy * Math.cos(ang) + vy * Math.sin(ang)) * spread;
            double offZ = (uz * Math.cos(ang) + vz * Math.sin(ang)) * spread;
            Vec3f p0 =
                    isRain
                            ? new Vec3f((float) (dest.x() + offX * 3.5), (float) (ay + 4.4), (float) (dest.z() + offZ * 3.5))
                            : new Vec3f((float) (origin.x() + offX), (float) (origin.y() + offY), (float) (origin.z() + offZ));
            Vec3f p1 =
                    isRain
                            ? new Vec3f((float) (dest.x() + offX * 3.5), (float) (ay + 0.08), (float) (dest.z() + offZ * 3.5))
                            : new Vec3f((float) (dest.x() + offX * 0.4), (float) (dest.y() + offY * 0.4), (float) (dest.z() + offZ * 0.4));
            appendCrossedRibbon(meshes, meshCap, p0, p1, 0.022, railArgb, true);
            appendThickBeam(meshes, meshCap, p0, p1, 0.009, coreArgb, true);
        }

        int windAtlas = PixelVfxMath.atlasIndexForKind("pixel_wind");
        int arrowAtlas = PixelVfxMath.atlasIndexForKind("pixel_arrows");
        int moteCount = reduceMotion ? 4 : 9;
        for (int k = 0; k < moteCount && particles.size() < particleCap; k++) {
            double t = (prog * 1.4 + k / (double) moteCount) % 1.0;
            Vec3f wp = new Vec3f(
                    (float) (origin.x() + dx * t + ux * Math.sin(k * 2.1) * 0.25),
                    (float) (origin.y() + dy * t + 0.12 * Math.cos(k * 1.7)),
                    (float) (origin.z() + dz * t + uz * Math.sin(k * 2.1) * 0.25));
            int rgb = k % 2 == 0 ? 0xA7F3D0 : 0x22D3EE;
            particles.add(new ParticleSprite(
                    wp, 0.064f, (float) (t * 2.0),
                    withAlpha(rgb, (int) Math.round(210 * env * alphaScale)),
                    k % 3 == 0 ? arrowAtlas : windAtlas, 1.55f,
                    new Vec3f((float) dirX, (float) dirY, (float) dirZ)));
        }
    }

    // =========================================================================
    // Shared Geometry Primitives
    // =========================================================================
    private static void appendHexCell(
            List<MeshQuad> out,
            int cap,
            float ax,
            float ay,
            float az,
            float yaw,
            double cx,
            double cy,
            double cz,
            double ux,
            double uy,
            double uz,
            double vx,
            double vy,
            double vz,
            double r,
            int argb,
            boolean additive) {
        Vec3f[] pts = new Vec3f[6];
        for (int i = 0; i < 6; i++) {
            double a = i * (Math.PI / 3.0);
            double ca = Math.cos(a) * r;
            double sa = Math.sin(a) * r;
            pts[i] = PixelVfxMath.localToWorld(ax, ay, az, yaw,
                    (float) (cx + ux * ca + vx * sa),
                    (float) (cy + uy * ca + vy * sa),
                    (float) (cz + uz * ca + vz * sa));
        }
        // 2 quads cover the regular hexagon cleanly: (0,1,2,3) and (3,4,5,0)
        addMeshQuad(out, cap, new MeshQuad(pts[0], pts[1], pts[2], pts[3], argb, additive));
        addMeshQuad(out, cap, new MeshQuad(pts[3], pts[4], pts[5], pts[0], argb, additive));
    }

    private static void appendHexBorderRibs(
            List<MeshQuad> out,
            int cap,
            float ax,
            float ay,
            float az,
            float yaw,
            double cx,
            double cy,
            double cz,
            double ux,
            double uy,
            double uz,
            double vx,
            double vy,
            double vz,
            double r,
            double halfThick,
            int argb,
            boolean additive) {
        for (int i = 0; i < 6; i++) {
            double a0 = i * (Math.PI / 3.0);
            double a1 = (i + 1) * (Math.PI / 3.0);
            double rIn = r - halfThick;
            double rOut = r + halfThick;
            Vec3f i0 = PixelVfxMath.localToWorld(ax, ay, az, yaw,
                    (float) (cx + ux * Math.cos(a0) * rIn + vx * Math.sin(a0) * rIn),
                    (float) (cy + uy * Math.cos(a0) * rIn + vy * Math.sin(a0) * rIn),
                    (float) (cz + uz * Math.cos(a0) * rIn + vz * Math.sin(a0) * rIn));
            Vec3f i1 = PixelVfxMath.localToWorld(ax, ay, az, yaw,
                    (float) (cx + ux * Math.cos(a1) * rIn + vx * Math.sin(a1) * rIn),
                    (float) (cy + uy * Math.cos(a1) * rIn + vy * Math.sin(a1) * rIn),
                    (float) (cz + uz * Math.cos(a1) * rIn + vz * Math.sin(a1) * rIn));
            Vec3f o1 = PixelVfxMath.localToWorld(ax, ay, az, yaw,
                    (float) (cx + ux * Math.cos(a1) * rOut + vx * Math.sin(a1) * rOut),
                    (float) (cy + uy * Math.cos(a1) * rOut + vy * Math.sin(a1) * rOut),
                    (float) (cz + uz * Math.cos(a1) * rOut + vz * Math.sin(a1) * rOut));
            Vec3f o0 = PixelVfxMath.localToWorld(ax, ay, az, yaw,
                    (float) (cx + ux * Math.cos(a0) * rOut + vx * Math.sin(a0) * rOut),
                    (float) (cy + uy * Math.cos(a0) * rOut + vy * Math.sin(a0) * rOut),
                    (float) (cz + uz * Math.cos(a0) * rOut + vz * Math.sin(a0) * rOut));
            addMeshQuad(out, cap, new MeshQuad(i0, i1, o1, o0, argb, additive));
        }
    }

    private static Vec3f wardRimPoint(
            float ax,
            float ay,
            float az,
            float yaw,
            double domeR,
            double forwardZ,
            double centerY,
            double rimR,
            double th) {
        double sArc = Math.cos(th) * rimR;
        double yLoc = Math.sin(th) * rimR * 0.96;
        double azAngle = sArc / domeR;
        double elev = clamp((yLoc / (domeR * 1.42)) * 0.36, -0.45, 0.45);
        double lx = Math.sin(azAngle) * Math.cos(elev) * domeR;
        double ly = centerY + yLoc * 0.94;
        double lz = forwardZ + Math.cos(azAngle) * Math.cos(elev) * domeR;
        return PixelVfxMath.localToWorld(ax, ay, az, yaw, (float) lx, (float) ly, (float) lz);
    }

    private static void appendOctahedron(
            List<MeshQuad> out,
            int cap,
            double cx,
            double cy,
            double cz,
            double r,
            double h,
            double spin,
            int topArgb,
            int botArgb,
            boolean additive) {
        Vec3f top = new Vec3f((float) cx, (float) (cy + h * 0.55), (float) cz);
        Vec3f bot = new Vec3f((float) cx, (float) (cy - h * 0.45), (float) cz);
        Vec3f[] mid = new Vec3f[4];
        for (int i = 0; i < 4; i++) {
            double a = spin + i * (Math.PI * 0.5);
            mid[i] = new Vec3f((float) (cx + Math.cos(a) * r), (float) cy, (float) (cz + Math.sin(a) * r));
        }
        for (int i = 0; i < 4; i++) {
            int next = (i + 1) % 4;
            addMeshQuad(out, cap, new MeshQuad(top, mid[i], mid[next], top, topArgb, additive));
            addMeshQuad(out, cap, new MeshQuad(bot, mid[next], mid[i], bot, botArgb, additive));
        }
    }

    private static void appendHorizontalRuneRing(
            List<MeshQuad> out,
            int cap,
            double cx,
            double cy,
            double cz,
            double r,
            double width,
            int segs,
            double rot,
            int argb,
            boolean additive) {
        double rIn = Math.max(0.05, r - width * 0.5);
        double rOut = r + width * 0.5;
        for (int i = 0; i < segs; i++) {
            if (i % 4 == 3 && segs >= 12) {
                continue; // Etched calligraphic gap between rune arcs
            }
            double a0 = rot + (i / (double) segs) * Math.PI * 2.0;
            double a1 = rot + ((i + 1) / (double) segs) * Math.PI * 2.0;
            Vec3f i0 = new Vec3f((float) (cx + Math.cos(a0) * rIn), (float) cy, (float) (cz + Math.sin(a0) * rIn));
            Vec3f i1 = new Vec3f((float) (cx + Math.cos(a1) * rIn), (float) cy, (float) (cz + Math.sin(a1) * rIn));
            Vec3f o1 = new Vec3f((float) (cx + Math.cos(a1) * rOut), (float) cy, (float) (cz + Math.sin(a1) * rOut));
            Vec3f o0 = new Vec3f((float) (cx + Math.cos(a0) * rOut), (float) cy, (float) (cz + Math.sin(a0) * rOut));
            addMeshQuad(out, cap, new MeshQuad(i0, i1, o1, o0, argb, additive));
        }
    }

    private static void appendOrientedRing(
            List<MeshQuad> out,
            int cap,
            double cx,
            double cy,
            double cz,
            double ux,
            double uy,
            double uz,
            double vx,
            double vy,
            double vz,
            double r,
            double width,
            int segs,
            int argb,
            boolean additive) {
        double rIn = Math.max(0.05, r - width * 0.5);
        double rOut = r + width * 0.5;
        for (int i = 0; i < segs; i++) {
            double a0 = (i / (double) segs) * Math.PI * 2.0;
            double a1 = ((i + 1) / (double) segs) * Math.PI * 2.0;
            double c0 = Math.cos(a0);
            double s0 = Math.sin(a0);
            double c1 = Math.cos(a1);
            double s1 = Math.sin(a1);
            Vec3f i0 = new Vec3f(
                    (float) (cx + (ux * c0 + vx * s0) * rIn),
                    (float) (cy + (uy * c0 + vy * s0) * rIn),
                    (float) (cz + (uz * c0 + vz * s0) * rIn));
            Vec3f i1 = new Vec3f(
                    (float) (cx + (ux * c1 + vx * s1) * rIn),
                    (float) (cy + (uy * c1 + vy * s1) * rIn),
                    (float) (cz + (uz * c1 + vz * s1) * rIn));
            Vec3f o1 = new Vec3f(
                    (float) (cx + (ux * c1 + vx * s1) * rOut),
                    (float) (cy + (uy * c1 + vy * s1) * rOut),
                    (float) (cz + (uz * c1 + vz * s1) * rOut));
            Vec3f o0 = new Vec3f(
                    (float) (cx + (ux * c0 + vx * s0) * rOut),
                    (float) (cy + (uy * c0 + vy * s0) * rOut),
                    (float) (cz + (uz * c0 + vz * s0) * rOut));
            addMeshQuad(out, cap, new MeshQuad(i0, i1, o1, o0, argb, additive));
        }
    }

    private static void appendCoilRibbon(
            List<MeshQuad> out,
            int cap,
            double cx,
            double cy,
            double cz,
            double rBot,
            double rTop,
            double h,
            double turns,
            double phase,
            double halfWidth,
            int segs,
            int argb,
            boolean additive) {
        Vec3f prevA = null;
        Vec3f prevB = null;
        for (int i = 0; i <= segs; i++) {
            double u = i / (double) segs;
            double ang = phase + u * turns * Math.PI * 2.0;
            double r = rBot + (rTop - rBot) * u;
            double px = cx + Math.sin(ang) * r;
            double pz = cz + Math.cos(ang) * r;
            double py = cy + u * h;
            double taper = Math.sin(u * Math.PI);
            double hw = halfWidth * (0.25 + 0.75 * taper);
            Vec3f a = new Vec3f((float) px, (float) (py - hw), (float) pz);
            Vec3f b = new Vec3f((float) px, (float) (py + hw), (float) pz);
            if (prevA != null) {
                addMeshQuad(out, cap, new MeshQuad(prevA, a, b, prevB, argb, additive));
            }
            prevA = a;
            prevB = b;
        }
    }

    private static void appendCrossedRibbon(
            List<MeshQuad> out,
            int cap,
            Vec3f p0,
            Vec3f p1,
            double halfW,
            int argb,
            boolean additive) {
        double dx = p1.x() - p0.x();
        double dy = p1.y() - p0.y();
        double dz = p1.z() - p0.z();
        double len = Math.hypot(dx, Math.hypot(dy, dz));
        if (len < 1.0e-5 || halfW <= 1.0e-5) {
            return;
        }
        dx /= len;
        dy /= len;
        dz /= len;
        double rx = Math.abs(dy) > 0.9 ? 1.0 : 0.0;
        double ry = Math.abs(dy) > 0.9 ? 0.0 : 1.0;
        double ux = ry * dz;
        double uy = -rx * dz;
        double uz = rx * dy - ry * dx;
        double uLen = Math.hypot(ux, Math.hypot(uy, uz));
        if (uLen < 1.0e-5) {
            return;
        }
        ux = (ux / uLen) * halfW;
        uy = (uy / uLen) * halfW;
        uz = (uz / uLen) * halfW;
        double vx = (dy * (uz / halfW) - dz * (uy / halfW)) * halfW;
        double vy = (dz * (ux / halfW) - dx * (uz / halfW)) * halfW;
        double vz = (dx * (uy / halfW) - dy * (ux / halfW)) * halfW;

        addMeshQuad(out, cap, new MeshQuad(
                new Vec3f((float) (p0.x() - ux), (float) (p0.y() - uy), (float) (p0.z() - uz)),
                new Vec3f((float) (p1.x() - ux), (float) (p1.y() - uy), (float) (p1.z() - uz)),
                new Vec3f((float) (p1.x() + ux), (float) (p1.y() + uy), (float) (p1.z() + uz)),
                new Vec3f((float) (p0.x() + ux), (float) (p0.y() + uy), (float) (p0.z() + uz)),
                argb, additive));
        addMeshQuad(out, cap, new MeshQuad(
                new Vec3f((float) (p0.x() - vx), (float) (p0.y() - vy), (float) (p0.z() - vz)),
                new Vec3f((float) (p1.x() - vx), (float) (p1.y() - vy), (float) (p1.z() - vz)),
                new Vec3f((float) (p1.x() + vx), (float) (p1.y() + vy), (float) (p1.z() + vz)),
                new Vec3f((float) (p0.x() + vx), (float) (p0.y() + vy), (float) (p0.z() + vz)),
                argb, additive));
    }

    private static void appendThickBeam(
            List<MeshQuad> out,
            int cap,
            Vec3f p0,
            Vec3f p1,
            double halfW,
            int argb,
            boolean additive) {
        double dx = p1.x() - p0.x();
        double dy = p1.y() - p0.y();
        double dz = p1.z() - p0.z();
        double len = Math.hypot(dx, Math.hypot(dy, dz));
        if (len < 1.0e-5 || halfW <= 1.0e-5) {
            return;
        }
        dx /= len;
        dy /= len;
        dz /= len;
        double rx = Math.abs(dy) > 0.9 ? 1.0 : 0.0;
        double ry = Math.abs(dy) > 0.9 ? 0.0 : 1.0;
        double ux = ry * dz;
        double uy = -rx * dz;
        double uz = rx * dy - ry * dx;
        double uLen = Math.hypot(ux, Math.hypot(uy, uz));
        if (uLen < 1.0e-5) {
            return;
        }
        ux = (ux / uLen) * halfW;
        uy = (uy / uLen) * halfW;
        uz = (uz / uLen) * halfW;
        addMeshQuad(out, cap, new MeshQuad(
                new Vec3f((float) (p0.x() - ux), (float) (p0.y() - uy), (float) (p0.z() - uz)),
                new Vec3f((float) (p1.x() - ux), (float) (p1.y() - uy), (float) (p1.z() - uz)),
                new Vec3f((float) (p1.x() + ux), (float) (p1.y() + uy), (float) (p1.z() + uz)),
                new Vec3f((float) (p0.x() + ux), (float) (p0.y() + uy), (float) (p0.z() + uz)),
                argb, additive));
    }

    private static Vec3f ribPoint(Vec3f center, double az, double rBase, double maxH, double t) {
        double rCurve = rBase * (1.0 + 0.14 * Math.sin(t * Math.PI * 0.85) - 0.56 * Math.pow(t, 1.78));
        double yCurve = maxH * Math.pow(t, 0.88);
        return new Vec3f(
                (float) (center.x() + Math.sin(az) * rCurve),
                (float) (center.y() + 0.03 + yCurve),
                (float) (center.z() + Math.cos(az) * rCurve));
    }

    private static List<CutWindow> collectCutWindows(
            MotionTimeline clip, String clipId, double tf, boolean reduceMotion) {
        List<CutWindow> windows = new ArrayList<>();
        for (HitboxEvent hb : clip.hitboxes()) {
            double sf = Math.max(2.0, hb.startFrame() - 1.0);
            boolean farEnough = true;
            for (CutWindow prev : windows) {
                if (Math.abs(prev.startFrame() - sf) < 5.0) {
                    farEnough = false;
                    break;
                }
            }
            if (farEnough) {
                boolean fin = hb.hitstopFrames() >= 6 || windows.size() == clip.hitboxes().size() - 1;
                int count = clipId.startsWith("assassin_ult") ? 6 : (fin ? 5 : 4);
                if (reduceMotion) {
                    count = Math.max(2, count / 2);
                }
                windows.add(new CutWindow(sf, fin ? 15.0 : 12.0, count, fin));
                if (windows.size() >= 3) {
                    break;
                }
            }
        }
        if (windows.isEmpty()) {
            windows.add(new CutWindow(Math.max(2.0, Math.round(tf * 0.24)), 16.0, reduceMotion ? 3 : 5, true));
        }
        return windows;
    }

    private static List<Vec3f> sanitizeTargets(float ax, float ay, float az, List<Vec3f> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<Vec3f> out = new ArrayList<>(Math.min(raw.size(), CombatActorMotionCodec.MAX_TARGETS));
        for (Vec3f tp : raw) {
            if (tp == null
                    || !Float.isFinite(tp.x())
                    || !Float.isFinite(tp.y())
                    || !Float.isFinite(tp.z())) {
                continue;
            }
            double dx = tp.x() - ax;
            double dy = tp.y() - ay;
            double dz = tp.z() - az;
            double dist = Math.hypot(dx, Math.hypot(dy, dz));
            if (!Double.isFinite(dist)) {
                continue;
            }
            if (dist > MAX_TARGET_DIST) {
                double s = MAX_TARGET_DIST / dist;
                out.add(new Vec3f((float) (ax + dx * s), (float) (ay + dy * s), (float) (az + dz * s)));
            } else {
                out.add(tp);
            }
            if (out.size() >= CombatActorMotionCodec.MAX_TARGETS) {
                break;
            }
        }
        return out;
    }

    private static double firstHitStart(MotionTimeline clip, double tf) {
        double min = tf * 0.35;
        if (!clip.hitboxes().isEmpty()) {
            min = clip.hitboxes().get(0).startFrame();
            for (HitboxEvent hb : clip.hitboxes()) {
                if (hb.startFrame() < min) {
                    min = hb.startFrame();
                }
            }
        }
        return min;
    }

    private static void addMeshQuad(List<MeshQuad> out, int cap, MeshQuad q) {
        if (out.size() >= cap || q == null) {
            return;
        }
        if (isFiniteVec(q.v0()) && isFiniteVec(q.v1()) && isFiniteVec(q.v2()) && isFiniteVec(q.v3())) {
            out.add(q);
        }
    }

    private static boolean isFiniteVec(Vec3f v) {
        return v != null && Float.isFinite(v.x()) && Float.isFinite(v.y()) && Float.isFinite(v.z());
    }

    private static int withAlpha(int rgb, int alpha) {
        int a = Math.max(0, Math.min(255, alpha));
        if (a <= 0) {
            return 0;
        }
        return (a << 24) | (rgb & 0x00FFFFFF);
    }

    private static float finiteOrZero(float v) {
        return Float.isFinite(v) ? v : 0f;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double clamp01(double v) {
        return clamp(v, 0.0, 1.0);
    }

    private static double smoothstep(double x) {
        double t = clamp01(x);
        return t * t * (3.0 - 2.0 * t);
    }

    private static double easeOutExpo(double t) {
        double x = clamp01(t);
        return x >= 1.0 ? 1.0 : 1.0 - Math.pow(2.0, -10.0 * x);
    }

    private static double easeOutBack(double t) {
        double x = clamp01(t);
        double c1 = 1.70158;
        double c3 = c1 + 1.0;
        return 1.0 + c3 * Math.pow(x - 1.0, 3.0) + c1 * Math.pow(x - 1.0, 2.0);
    }
}
