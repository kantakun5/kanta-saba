package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatActorMotionCodec.HitFeedback;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.MotionTimeline.Vec3f;
import dev.fugu.companion.client.combat.motion.PixelVfxMath;
import dev.fugu.companion.client.combat.motion.PixelVfxMath.ParticleSprite;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe client runtime storing world-space floating damage/crit/heal popups and short-lived
 * hit-spark / crit starburst bursts decoded from {@code FCA1} v3 {@code HIT_FEEDBACK} frames.
 */
public final class HitFeedbackRuntime {
    public static final int MAX_POPUPS = 32;
    public static final long POPUP_TTL_MS = 850L;
    public static final int MAX_BURSTS = 24;
    public static final long BURST_TTL_MS = 320L;
    public static final long RETICLE_MARKER_TTL_MS = 150L;
    public static final long HIT_FLASH_TTL_MS = 140L;
    public static final float PEER_ALPHA_SCALE = 0.45f;
    public static final float STAGGER_RADIUS_METERS = 1.2f;
    public static final long STAGGER_WINDOW_MS = 160L;
    public static final float POPUP_RISE_METERS = 0.65f;

    public static final int COLOR_HEAL = 0x55FF88;
    public static final int COLOR_CRIT = 0xFFD84D;
    public static final int COLOR_BACKSTAB = 0xFF7B54;
    public static final int COLOR_REACTION = 0x66EEFF;
    public static final int COLOR_NORMAL = 0xFFF8E7;

    private static final double GOLDEN_ANGLE_RAD = 2.399963229728653;
    private static final HitFeedbackRuntime INSTANCE = new HitFeedbackRuntime();

    public record PopupView(
            String text,
            int rgb,
            float scale,
            float worldX,
            float worldY,
            float worldZ,
            float alpha,
            float progress) {}

    public record ReticleMarkerView(
            int rgb,
            boolean crit,
            boolean backstab,
            boolean reaction,
            boolean heal,
            float alpha,
            float scale,
            float progress) {}

    public record CameraImpactPulse(float cameraKickMeters, float fovDeltaDeg) {
        public static final CameraImpactPulse ZERO = new CameraImpactPulse(0f, 0f);
    }

    public record HitFlashView(
            float worldX,
            float worldY,
            float worldZ,
            int rgb,
            float slashLen,
            float ringRadius,
            float angleRad,
            float alpha,
            float progress,
            boolean crit,
            boolean heal,
            boolean peer) {}

    private record ActivePopup(
            String text,
            int rgb,
            float scale,
            float baseX,
            float baseY,
            float baseZ,
            float spawnX,
            float spawnY,
            float spawnZ,
            long spawnMs) {}

    private record ActiveBurst(HitFeedback feedback, long spawnMs, boolean peer) {}

    private record ActiveReticleMarker(
            int rgb,
            boolean crit,
            boolean backstab,
            boolean reaction,
            boolean heal,
            long spawnMs) {}

    private record ActiveCameraPulse(
            float kickMeters, float fovDeltaDeg, long durationMs, long spawnMs) {}

    private record ActiveHitFlash(
            float worldX,
            float worldY,
            float worldZ,
            int rgb,
            float angleRad,
            boolean crit,
            boolean backstab,
            boolean reaction,
            boolean heal,
            boolean peer,
            long spawnMs) {}

    private final Deque<ActivePopup> popups = new ArrayDeque<>();
    private final Deque<ActiveBurst> bursts = new ArrayDeque<>();
    private final Deque<ActiveHitFlash> hitFlashes = new ArrayDeque<>();
    private ActiveReticleMarker activeReticleMarker;
    private ActiveCameraPulse activeCameraPulse;
    private long flashSequence;
    private final AtomicLong receivedCount = new AtomicLong();
    private final AtomicLong renderedPopupCount = new AtomicLong();

    private HitFeedbackRuntime() {}

    public static HitFeedbackRuntime get() {
        return INSTANCE;
    }

    public static String formatDamage(float damage) {
        if (!Float.isFinite(damage) || damage <= 0.0f) {
            return "0";
        }
        float rounded = Math.round(damage);
        if (damage >= 100.0f || Math.abs(damage - rounded) < 0.05f) {
            return Integer.toString(Math.round(damage));
        }
        return String.format(Locale.ROOT, "%.1f", damage);
    }

    public synchronized void onHitFeedback(HitFeedback fb, long nowMs) {
        onHitFeedback(null, null, fb, nowMs);
    }

    public synchronized void onHitFeedback(
            UUID attackerId, UUID localPlayerId, HitFeedback fb, long nowMs) {
        if (fb == null
                || !Float.isFinite(fb.hitX())
                || !Float.isFinite(fb.hitY())
                || !Float.isFinite(fb.hitZ())) {
            return;
        }
        pruneExpiredLocked(nowMs);
        receivedCount.incrementAndGet();
        boolean isLocal =
                attackerId == null || localPlayerId == null || attackerId.equals(localPlayerId);
        boolean peer = !isLocal;

        int clusterIdx = 0;
        float radiusSq = STAGGER_RADIUS_METERS * STAGGER_RADIUS_METERS;
        for (ActivePopup existing : popups) {
            if (Math.abs(nowMs - existing.spawnMs()) <= STAGGER_WINDOW_MS) {
                float dx = existing.baseX() - fb.hitX();
                float dy = existing.baseY() - fb.hitY();
                float dz = existing.baseZ() - fb.hitZ();
                if (dx * dx + dy * dy + dz * dz <= radiusSq) {
                    clusterIdx++;
                }
            }
        }

        float offX = 0.0f;
        float offY = 0.0f;
        float offZ = 0.0f;
        if (clusterIdx > 0) {
            double angle = clusterIdx * GOLDEN_ANGLE_RAD;
            float horizRadius = Math.min(0.62f, 0.20f + 0.07f * clusterIdx);
            offX = (float) (Math.cos(angle) * horizRadius);
            offZ = (float) (Math.sin(angle) * horizRadius);
            offY = Math.min(1.10f, (clusterIdx % 5) * 0.22f);
        }

        String dmgText = formatDamage(fb.damage());
        String text;
        int rgb;
        float scale;
        if (fb.isHeal()) {
            text = "+" + dmgText;
            rgb = COLOR_HEAL;
            scale = fb.isCrit() ? 1.20f : 1.06f;
        } else if (fb.isCrit()) {
            text = "\u2605" + dmgText;
            rgb = COLOR_CRIT;
            scale = 1.32f;
        } else if (fb.isReaction()) {
            text = dmgText;
            rgb = COLOR_REACTION;
            scale = 1.22f;
        } else if (fb.isBackstab()) {
            text = dmgText;
            rgb = COLOR_BACKSTAB;
            scale = 1.18f;
        } else {
            text = dmgText;
            rgb = COLOR_NORMAL;
            scale = 1.0f;
        }

        while (popups.size() >= MAX_POPUPS) {
            popups.pollFirst();
        }
        popups.addLast(
                new ActivePopup(
                        text,
                        rgb,
                        scale,
                        fb.hitX(),
                        fb.hitY(),
                        fb.hitZ(),
                        fb.hitX() + offX,
                        fb.hitY() + offY,
                        fb.hitZ() + offZ,
                        nowMs));

        while (bursts.size() >= MAX_BURSTS) {
            bursts.pollFirst();
        }
        bursts.addLast(new ActiveBurst(fb, nowMs, peer));

        while (hitFlashes.size() >= MAX_BURSTS) {
            hitFlashes.pollFirst();
        }
        long seq = flashSequence++;
        float slashAngleRad = (float) (((seq % 12L) * (Math.PI / 6.0)) + 0.35);
        hitFlashes.addLast(
                new ActiveHitFlash(
                        fb.hitX(),
                        fb.hitY(),
                        fb.hitZ(),
                        rgb,
                        slashAngleRad,
                        fb.isCrit(),
                        fb.isBackstab(),
                        fb.isReaction(),
                        fb.isHeal(),
                        peer,
                        nowMs));

        if (isLocal) {
            activeReticleMarker =
                    new ActiveReticleMarker(
                            rgb,
                            fb.isCrit(),
                            fb.isBackstab(),
                            fb.isReaction(),
                            fb.isHeal(),
                            nowMs);
            if (!fb.isHeal()) {
                float kick;
                float fov;
                long durMs;
                if (fb.isCrit()) {
                    kick = -0.14f;
                    fov = -3.2f;
                    durMs = 145L;
                } else if (fb.isBackstab() || fb.isReaction()) {
                    kick = -0.10f;
                    fov = -2.2f;
                    durMs = 125L;
                } else {
                    kick = -0.06f;
                    fov = -1.4f;
                    durMs = 110L;
                }
                float existingRemainingAbs =
                        activeCameraPulse == null
                                ? 0.0f
                                : Math.abs(
                                        activeCameraPulse.fovDeltaDeg()
                                                * pulseEnvelope(activeCameraPulse, nowMs));
                if (Math.abs(fov) >= existingRemainingAbs) {
                    activeCameraPulse = new ActiveCameraPulse(kick, fov, durMs, nowMs);
                }
            }
        }
    }

    public synchronized List<PopupView> snapshotPopups(long nowMs) {
        pruneExpiredLocked(nowMs);
        if (popups.isEmpty()) {
            return List.of();
        }
        List<PopupView> out = new ArrayList<>(popups.size());
        for (ActivePopup p : popups) {
            long elapsed = Math.max(0L, nowMs - p.spawnMs());
            float progress = clamp01(elapsed / (float) POPUP_TTL_MS);
            float alpha = progress <= 0.70f ? 1.0f : clamp01(1.0f - (progress - 0.70f) / 0.30f);
            float wy = p.spawnY() + POPUP_RISE_METERS * progress;
            out.add(
                    new PopupView(
                            p.text(),
                            p.rgb(),
                            p.scale(),
                            p.spawnX(),
                            wy,
                            p.spawnZ(),
                            alpha,
                            progress));
        }
        return out;
    }

    public synchronized ReticleMarkerView snapshotReticleMarker(long nowMs) {
        pruneExpiredLocked(nowMs);
        if (activeReticleMarker == null) {
            return null;
        }
        long elapsed = nowMs - activeReticleMarker.spawnMs();
        if (elapsed < 0L || elapsed >= RETICLE_MARKER_TTL_MS) {
            activeReticleMarker = null;
            return null;
        }
        float progress = clamp01(elapsed / (float) RETICLE_MARKER_TTL_MS);
        float alpha = progress <= 0.25f ? 1.0f : clamp01(1.0f - (progress - 0.25f) / 0.75f);
        float peakScale =
                activeReticleMarker.crit()
                        ? 1.48f
                        : ((activeReticleMarker.backstab() || activeReticleMarker.reaction())
                                ? 1.32f
                                : 1.18f);
        float settle = 1.0f - (1.0f - progress) * (1.0f - progress);
        float scale = peakScale - (peakScale - 0.95f) * settle;
        return new ReticleMarkerView(
                activeReticleMarker.rgb(),
                activeReticleMarker.crit(),
                activeReticleMarker.backstab(),
                activeReticleMarker.reaction(),
                activeReticleMarker.heal(),
                alpha,
                scale,
                progress);
    }

    public synchronized CameraImpactPulse sampleCameraImpact(
            long nowMs, boolean reduceMotion, VfxDensity density) {
        pruneExpiredLocked(nowMs);
        if (reduceMotion || density == VfxDensity.LOW || activeCameraPulse == null) {
            return CameraImpactPulse.ZERO;
        }
        float env = pulseEnvelope(activeCameraPulse, nowMs);
        if (env <= 0.0f) {
            return CameraImpactPulse.ZERO;
        }
        return new CameraImpactPulse(
                activeCameraPulse.kickMeters() * env, activeCameraPulse.fovDeltaDeg() * env);
    }

    public synchronized List<HitFlashView> snapshotHitFlashes(
            long nowMs, VfxDensity density, boolean reduceMotion) {
        pruneExpiredLocked(nowMs);
        if (density == VfxDensity.LOW || hitFlashes.isEmpty()) {
            return List.of();
        }
        List<HitFlashView> out = new ArrayList<>(hitFlashes.size());
        float motionScale = reduceMotion ? 0.72f : 1.0f;
        for (ActiveHitFlash f : hitFlashes) {
            long elapsed = Math.max(0L, nowMs - f.spawnMs());
            if (elapsed >= HIT_FLASH_TTL_MS) {
                continue;
            }
            float progress = clamp01(elapsed / (float) HIT_FLASH_TTL_MS);
            float alpha = clamp01(1.0f - progress * progress);
            if (alpha <= 0.01f) {
                continue;
            }
            float baseLen =
                    f.crit()
                            ? 1.65f
                            : ((f.backstab() || f.reaction()) ? 1.35f : (f.heal() ? 0.90f : 1.05f));
            float slashLen =
                    baseLen * motionScale * (0.65f + 0.35f * Math.min(1.0f, progress * 2.0f));
            float maxRing = f.crit() ? 1.35f : (f.heal() ? 1.15f : 0.95f);
            float ringEase = 1.0f - (1.0f - progress) * (1.0f - progress);
            float ringRadius = maxRing * motionScale * (0.20f + 0.80f * ringEase);
            out.add(
                    new HitFlashView(
                            f.worldX(),
                            f.worldY(),
                            f.worldZ(),
                            f.rgb(),
                            slashLen,
                            ringRadius,
                            f.angleRad(),
                            alpha,
                            progress,
                            f.crit(),
                            f.heal(),
                            f.peer()));
        }
        return out;
    }

    public synchronized void collectHitParticles(
            long nowMs,
            VfxDensity density,
            boolean reduceMotion,
            List<ParticleSprite> out,
            int maxOut) {
        collectHitParticles(
                nowMs,
                density,
                reduceMotion,
                CombatClientSettings.get().peerVfxDimming(),
                out,
                maxOut);
    }

    public synchronized void collectHitParticles(
            long nowMs,
            VfxDensity density,
            boolean reduceMotion,
            boolean peerVfxDimming,
            List<ParticleSprite> out,
            int maxOut) {
        pruneExpiredLocked(nowMs);
        if (out == null || maxOut <= 0 || out.size() >= maxOut || density == VfxDensity.LOW) {
            return;
        }
        if (bursts.isEmpty()) {
            return;
        }
        VfxDensity effDensity = density == null ? VfxDensity.FULL : density;
        boolean clean = effDensity == VfxDensity.CLEAN;
        int sparkAtlas = PixelVfxMath.atlasIndexForKind("pixel_spark");
        int holyAtlas = PixelVfxMath.atlasIndexForKind("pixel_holy");
        int glowAtlas = PixelVfxMath.atlasIndexForKind("pixel_glow");

        for (ActiveBurst burst : bursts) {
            if (out.size() >= maxOut) {
                break;
            }
            long elapsed = Math.max(0L, nowMs - burst.spawnMs());
            float prog = clamp01(elapsed / (float) BURST_TTL_MS);
            float fade = 1.0f - prog * prog;
            if (fade <= 0.02f) {
                continue;
            }
            float peerAlphaFactor = (burst.peer() && peerVfxDimming) ? PEER_ALPHA_SCALE : 1.0f;

            HitFeedback fb = burst.feedback();
            float hx = fb.hitX();
            float hy = fb.hitY();
            float hz = fb.hitZ();
            String job = fb.jobId();
            int jobRgb =
                    (job == null || job.isEmpty() || "none".equals(job))
                            ? COLOR_NORMAL
                            : PixelVfxMath.jobAccentRgb(job);

            if (fb.isHeal()) {
                int moteCount = reduceMotion ? 3 : (clean ? 5 : 8);
                int alpha = clampByte(Math.round(220.0f * fade * peerAlphaFactor));
                for (int i = 0; i < moteCount && out.size() < maxOut; i++) {
                    double ang = (i / (double) moteCount) * Math.PI * 2.0 + prog * 1.4;
                    float rad = 0.22f + 0.25f * prog;
                    float wx = hx + (float) (Math.cos(ang) * rad);
                    float wy = hy + 0.08f + prog * 0.72f + (i % 3) * 0.09f;
                    float wz = hz + (float) (Math.sin(ang) * rad);
                    int rgb = (i % 3 == 0) ? 0xCCFFEE : COLOR_HEAL;
                    out.add(
                            new ParticleSprite(
                                    new Vec3f(wx, wy, wz),
                                    0.068f,
                                    (float) ang,
                                    (alpha << 24) | (rgb & 0x00FFFFFF),
                                    holyAtlas,
                                    1.20f,
                                    new Vec3f(0.0f, 1.0f, 0.0f)));
                }
                continue;
            }

            int sparkCount = reduceMotion ? 3 : (clean ? 5 : 9);
            int sparkAlpha = clampByte(Math.round(235.0f * fade * peerAlphaFactor));
            float burstRad = (reduceMotion ? 0.35f : 0.78f) * (0.20f + 0.80f * prog);
            for (int i = 0; i < sparkCount && out.size() < maxOut; i++) {
                double az = (i / (double) sparkCount) * Math.PI * 2.0 + (burst.spawnMs() % 17) * 0.37;
                double el = ((i % 3) - 1) * 0.42;
                float dx = (float) (Math.cos(az) * Math.cos(el));
                float dy = (float) Math.sin(el) + 0.15f;
                float dz = (float) (Math.sin(az) * Math.cos(el));
                Vec3f wp = new Vec3f(hx + dx * burstRad, hy + dy * burstRad, hz + dz * burstRad);
                int rgb = (i % 3 == 0) ? COLOR_NORMAL : jobRgb;
                out.add(
                        new ParticleSprite(
                                wp,
                                0.062f,
                                (float) az,
                                (sparkAlpha << 24) | (rgb & 0x00FFFFFF),
                                sparkAtlas,
                                reduceMotion ? 1.15f : 1.75f,
                                new Vec3f(dx, dy, dz)));
            }

            if (fb.isCrit() || fb.isReaction()) {
                int rayCount = reduceMotion ? 2 : (clean ? 4 : 6);
                int rayRgb = fb.isCrit() ? COLOR_CRIT : COLOR_REACTION;
                int rayAlpha = clampByte(Math.round(245.0f * fade * peerAlphaFactor));
                float rayRad = (reduceMotion ? 0.40f : 0.95f) * (0.15f + 0.85f * prog);
                for (int r = 0; r < rayCount && out.size() < maxOut; r++) {
                    double az = (r / (double) rayCount) * Math.PI * 2.0 + 0.35;
                    double el = (r % 2 == 0 ? 0.25 : -0.22);
                    float dx = (float) (Math.cos(az) * Math.cos(el));
                    float dy = (float) Math.sin(el);
                    float dz = (float) (Math.sin(az) * Math.cos(el));
                    Vec3f wp = new Vec3f(hx + dx * rayRad, hy + dy * rayRad, hz + dz * rayRad);
                    out.add(
                            new ParticleSprite(
                                    wp,
                                    0.088f,
                                    (float) az,
                                    (rayAlpha << 24) | (rayRgb & 0x00FFFFFF),
                                    r % 2 == 0 ? sparkAtlas : glowAtlas,
                                    reduceMotion ? 1.25f : 2.15f,
                                    new Vec3f(dx, dy, dz)));
                }
            }
        }
    }

    public synchronized void clear() {
        popups.clear();
        bursts.clear();
        hitFlashes.clear();
        activeReticleMarker = null;
        activeCameraPulse = null;
        flashSequence = 0L;
        receivedCount.set(0L);
        renderedPopupCount.set(0L);
    }

    public long receivedCount() {
        return receivedCount.get();
    }

    public synchronized int activePopupCount() {
        return popups.size();
    }

    public synchronized int activeBurstCount() {
        return bursts.size();
    }

    public long renderedPopupCount() {
        return renderedPopupCount.get();
    }

    public void recordRenderedPopups(int count) {
        if (count > 0) {
            renderedPopupCount.addAndGet(count);
        }
    }

    private void pruneExpiredLocked(long nowMs) {
        Iterator<ActivePopup> pit = popups.iterator();
        while (pit.hasNext()) {
            ActivePopup p = pit.next();
            long age = nowMs - p.spawnMs();
            if (age > POPUP_TTL_MS || age < -60_000L) {
                pit.remove();
            }
        }
        Iterator<ActiveBurst> bit = bursts.iterator();
        while (bit.hasNext()) {
            ActiveBurst b = bit.next();
            long age = nowMs - b.spawnMs();
            if (age > BURST_TTL_MS || age < -60_000L) {
                bit.remove();
            }
        }
        Iterator<ActiveHitFlash> fit = hitFlashes.iterator();
        while (fit.hasNext()) {
            ActiveHitFlash f = fit.next();
            long age = nowMs - f.spawnMs();
            if (age >= HIT_FLASH_TTL_MS || age < -60_000L) {
                fit.remove();
            }
        }
        if (activeReticleMarker != null) {
            long age = nowMs - activeReticleMarker.spawnMs();
            if (age >= RETICLE_MARKER_TTL_MS || age < -60_000L) {
                activeReticleMarker = null;
            }
        }
        if (activeCameraPulse != null) {
            long age = nowMs - activeCameraPulse.spawnMs();
            if (age >= activeCameraPulse.durationMs() || age < -60_000L) {
                activeCameraPulse = null;
            }
        }
    }

    private static float pulseEnvelope(ActiveCameraPulse pulse, long nowMs) {
        if (pulse == null || pulse.durationMs() <= 0L) {
            return 0.0f;
        }
        long elapsed = nowMs - pulse.spawnMs();
        if (elapsed < 0L || elapsed >= pulse.durationMs()) {
            return 0.0f;
        }
        float p = clamp01(elapsed / (float) pulse.durationMs());
        if (p <= 0.20f) {
            float u = p / 0.20f;
            return 1.0f - (1.0f - u) * (1.0f - u);
        }
        float u = (p - 0.20f) / 0.80f;
        float inv = 1.0f - u;
        return inv * inv;
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, v));
    }

    private static int clampByte(int v) {
        return Math.max(0, Math.min(255, v));
    }
}
