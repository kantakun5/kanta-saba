package dev.fugu.companion.client.casino;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

/**
 * Pure-Java 2D dopamine physics & animation engine for {@code FuguCasinoScreen}:
 * <ul>
 *   <li>Ballistic gravity particle bursts (Gold Coins, Neon Sparks, Rainbow Confetti, Embers)
 *   <li>Damped harmonic screen shake on big hits & crashes
 *   <li>Ease-out rolling payout counter
 *   <li>Spring-animated celebration banner & flash vignette
 *   <li>Full {@code reduceMotion} ({@code F9}) accessibility guard
 * </ul>
 */
public final class CasinoJuiceEngine {
    public static final int MAX_PARTICLES = 160;

    public enum ParticleKind {
        COIN,
        SPARK,
        CONFETTI,
        EMBER
    }

    public static final class Particle {
        public ParticleKind kind;
        public float x;
        public float y;
        public float vx;
        public float vy;
        public float gravity;
        public float size;
        public int color;
        public float ageSec;
        public float maxLifeSec;
        public float spin;

        public float alpha01() {
            if (maxLifeSec <= 0f) return 0f;
            float remain = 1.0f - (ageSec / maxLifeSec);
            return Math.max(0f, Math.min(1f, remain * 1.4f));
        }
    }

    private final List<Particle> particles = new ArrayList<>(MAX_PARTICLES);
    private final Random rng;
    private long lastProcessedEventId = -1L;

    // Shake state
    private float shakeIntensityPx;
    private float shakeDurationSec;
    private float shakeElapsedSec;

    // Banner & Flash state
    private String bannerTier = "NONE";
    private String bannerTitle = "";
    private String bannerSubtitle = "";
    private long bannerTargetPayoutMinor;
    private long bannerJackpotMinor;
    private float bannerAgeSec;
    private float bannerDurationSec;
    private float flashAlpha;
    private int flashColor;

    public CasinoJuiceEngine() {
        this(new Random());
    }

    public CasinoJuiceEngine(Random rng) {
        this.rng = rng == null ? new Random() : rng;
    }

    public void reset() {
        particles.clear();
        lastProcessedEventId = -1L;
        shakeIntensityPx = 0f;
        shakeDurationSec = 0f;
        shakeElapsedSec = 0f;
        clearBanner();
    }

    /** Dismisses any active toast/banner & flash (e.g. on game tab switch) without resetting eventId. */
    public void clearBanner() {
        bannerTier = "NONE";
        bannerTitle = "";
        bannerSubtitle = "";
        bannerTargetPayoutMinor = 0L;
        bannerJackpotMinor = 0L;
        bannerAgeSec = 0f;
        bannerDurationSec = 0f;
        flashAlpha = 0f;
    }

    /**
     * Processes a snapshot's {@link CasinoSnapshot.JuiceEvent} exactly once per monotonic eventId.
     * Returns the triggered tier name (e.g. "JACKPOT", "MEGA_WIN", "WIN") or null if already seen.
     */
    public String onSnapshot(
            CasinoSnapshot snap, float centerX, float centerY, boolean reduceMotion) {
        if (snap == null || snap.lastEvent() == null) {
            return null;
        }
        CasinoSnapshot.JuiceEvent ev = snap.lastEvent();
        if (ev.eventId() <= 0L || ev.eventId() == lastProcessedEventId) {
            return null;
        }
        // On very first snapshot after opening screen, seed eventId silently so stale wins don't replay.
        if (lastProcessedEventId < 0L) {
            lastProcessedEventId = ev.eventId();
            return null;
        }
        lastProcessedEventId = ev.eventId();
        trigger(ev, centerX, centerY, reduceMotion);
        return ev.tier();
    }

    /** Primes the engine with an initial eventId so older events won't replay on screen open. */
    public void primeEventId(long eventId) {
        this.lastProcessedEventId = Math.max(0L, eventId);
    }

    public void trigger(
            CasinoSnapshot.JuiceEvent ev, float centerX, float centerY, boolean reduceMotion) {
        if (ev == null || ev.tier() == null || "NONE".equals(ev.tier())) {
            return;
        }
        bannerTier = ev.tier();
        bannerTitle = ev.title() == null ? "" : ev.title();
        bannerSubtitle = ev.subtitle() == null ? "" : ev.subtitle();
        bannerTargetPayoutMinor = Math.max(0L, ev.payoutMinor());
        bannerJackpotMinor = Math.max(0L, ev.jackpotBonusMinor());
        bannerAgeSec = 0f;

        switch (bannerTier) {
            case "JACKPOT" -> {
                bannerDurationSec = 3.4f;
                if (!reduceMotion) {
                    startShake(9.5f, 0.75f);
                    flash(CasinoThemePalette.GOLD, 0.55f);
                    spawnBurst(centerX, centerY, 55, ParticleKind.COIN, 210f);
                    spawnBurst(centerX, centerY, 65, ParticleKind.CONFETTI, 240f);
                    spawnBurst(centerX, centerY, 35, ParticleKind.SPARK, 280f);
                }
            }
            case "MEGA_WIN" -> {
                bannerDurationSec = 2.6f;
                if (!reduceMotion) {
                    startShake(6.5f, 0.55f);
                    flash(CasinoThemePalette.NEON_MAGENTA, 0.42f);
                    spawnBurst(centerX, centerY, 38, ParticleKind.COIN, 190f);
                    spawnBurst(centerX, centerY, 42, ParticleKind.CONFETTI, 210f);
                }
            }
            case "BIG_WIN" -> {
                bannerDurationSec = 2.1f;
                if (!reduceMotion) {
                    startShake(4.0f, 0.38f);
                    flash(CasinoThemePalette.GOLD, 0.28f);
                    spawnBurst(centerX, centerY, 26, ParticleKind.COIN, 160f);
                    spawnBurst(centerX, centerY, 20, ParticleKind.SPARK, 180f);
                }
            }
            case "WIN" -> {
                bannerDurationSec = 1.45f;
                if (!reduceMotion) {
                    startShake(1.8f, 0.22f);
                    flash(CasinoThemePalette.NEON_EMERALD, 0.16f);
                    spawnBurst(centerX, centerY, 14, ParticleKind.COIN, 130f);
                }
            }
            case "CRASH_BUST" -> {
                bannerDurationSec = 1.65f;
                if (!reduceMotion) {
                    startShake(7.5f, 0.48f);
                    flash(CasinoThemePalette.NEON_CRIMSON, 0.38f);
                    spawnBurst(centerX, centerY, 40, ParticleKind.EMBER, 220f);
                }
            }
            default -> {
                bannerDurationSec = 1.0f;
            }
        }
    }

    public void step(float dtSec, boolean reduceMotion) {
        float dt = Math.max(0f, Math.min(0.08f, dtSec));
        if (bannerDurationSec > 0f) {
            bannerAgeSec += dt;
            if (bannerAgeSec >= bannerDurationSec) {
                bannerDurationSec = 0f;
                bannerTier = "NONE";
            }
        }
        if (reduceMotion) {
            particles.clear();
            shakeIntensityPx = 0f;
            shakeDurationSec = 0f;
            flashAlpha = 0f;
            return;
        }
        if (shakeDurationSec > 0f) {
            shakeElapsedSec += dt;
            if (shakeElapsedSec >= shakeDurationSec) {
                shakeDurationSec = 0f;
                shakeIntensityPx = 0f;
            }
        }
        if (flashAlpha > 0f) {
            flashAlpha = Math.max(0f, flashAlpha - dt * 1.6f);
        }
        Iterator<Particle> it = particles.iterator();
        while (it.hasNext()) {
            Particle p = it.next();
            p.ageSec += dt;
            if (p.ageSec >= p.maxLifeSec) {
                it.remove();
                continue;
            }
            p.vy += p.gravity * dt;
            p.vx *= (1.0f - Math.min(0.25f, dt * 0.9f));
            p.x += p.vx * dt;
            p.y += p.vy * dt;
            p.spin += dt * 9.0f;
        }
    }

    public float shakeOffsetX(boolean reduceMotion) {
        if (reduceMotion || shakeDurationSec <= 0f || shakeIntensityPx <= 0f) {
            return 0f;
        }
        float decay = Math.max(0f, 1.0f - (shakeElapsedSec / shakeDurationSec));
        return (float) (Math.sin(shakeElapsedSec * 78.0) * shakeIntensityPx * decay);
    }

    public float shakeOffsetY(boolean reduceMotion) {
        if (reduceMotion || shakeDurationSec <= 0f || shakeIntensityPx <= 0f) {
            return 0f;
        }
        float decay = Math.max(0f, 1.0f - (shakeElapsedSec / shakeDurationSec));
        return (float) (Math.cos(shakeElapsedSec * 63.0) * shakeIntensityPx * decay * 0.75);
    }

    public boolean isBannerActive() {
        return bannerDurationSec > 0f && !"NONE".equals(bannerTier) && !bannerTitle.isBlank();
    }

    public String bannerTier() { return bannerTier; }
    public String bannerTitle() { return bannerTitle; }
    public String bannerSubtitle() { return bannerSubtitle; }
    public long bannerJackpotMinor() { return bannerJackpotMinor; }
    public float flashAlpha() { return flashAlpha; }
    public int flashColor() { return flashColor; }
    public List<Particle> particles() { return particles; }

    /** Ease-out animated rolling payout value during win celebration (instant in reduceMotion). */
    public long displayedWinMinor(boolean reduceMotion) {
        if (bannerTargetPayoutMinor <= 0L) {
            return 0L;
        }
        if (reduceMotion || bannerDurationSec <= 0f) {
            return bannerTargetPayoutMinor;
        }
        float rollDur = Math.min(1.25f, bannerDurationSec * 0.52f);
        float t = Math.max(0f, Math.min(1f, bannerAgeSec / Math.max(0.1f, rollDur)));
        float eased = 1.0f - (float) Math.pow(1.0 - t, 3.0);
        return Math.round(bannerTargetPayoutMinor * eased);
    }

    public float bannerAlpha01() {
        if (!isBannerActive()) return 0f;
        float fadeIn = Math.min(1f, bannerAgeSec / 0.14f);
        float remain = bannerDurationSec - bannerAgeSec;
        float fadeOut = Math.min(1f, remain / 0.35f);
        return Math.max(0f, Math.min(fadeIn, fadeOut));
    }

    private void startShake(float intensityPx, float durationSec) {
        this.shakeIntensityPx = Math.max(this.shakeIntensityPx, intensityPx);
        this.shakeDurationSec = Math.max(this.shakeDurationSec, durationSec);
        this.shakeElapsedSec = 0f;
    }

    private void flash(int color, float alpha) {
        this.flashColor = color;
        this.flashAlpha = Math.max(this.flashAlpha, alpha);
    }

    private void spawnBurst(float cx, float cy, int count, ParticleKind kind, float maxSpeed) {
        for (int i = 0; i < count; i++) {
            if (particles.size() >= MAX_PARTICLES) {
                particles.remove(0);
            }
            Particle p = new Particle();
            p.kind = kind;
            p.x = cx + (rng.nextFloat() - 0.5f) * 26f;
            p.y = cy + (rng.nextFloat() - 0.5f) * 14f;
            double angle = rng.nextDouble() * Math.PI * 2.0;
            float spd = (0.35f + rng.nextFloat() * 0.65f) * maxSpeed;
            p.vx = (float) Math.cos(angle) * spd;
            p.vy = (float) Math.sin(angle) * spd - (kind == ParticleKind.COIN ? 90f : 55f);
            p.gravity = kind == ParticleKind.SPARK ? 120f : (kind == ParticleKind.CONFETTI ? 165f : 310f);
            p.size = kind == ParticleKind.COIN ? 4.5f : (kind == ParticleKind.CONFETTI ? 4.0f : 2.8f);
            p.maxLifeSec = 0.85f + rng.nextFloat() * 0.95f;
            p.spin = rng.nextFloat() * 6.28f;
            p.color =
                    switch (kind) {
                        case COIN -> rng.nextBoolean() ? CasinoThemePalette.GOLD : CasinoThemePalette.GOLD_BRIGHT;
                        case CONFETTI -> CasinoThemePalette.rainbowArgb(rng.nextFloat(), 0.95f, 1.0f, 255);
                        case SPARK -> rng.nextBoolean() ? CasinoThemePalette.NEON_CYAN : CasinoThemePalette.NEON_MAGENTA;
                        case EMBER -> rng.nextBoolean() ? CasinoThemePalette.NEON_CRIMSON : CasinoThemePalette.GOLD_DEEP;
                    };
            particles.add(p);
        }
    }
}
