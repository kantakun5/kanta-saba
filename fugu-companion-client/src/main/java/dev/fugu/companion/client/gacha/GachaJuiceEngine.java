package dev.fugu.companion.client.gacha;

import dev.fugu.companion.client.gacha.GachaSnapshot.PullOutcome;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

/**
 * Pure-Java deterministic animation and particle physics engine for {@code FuguGachaScreen}.
 * <ul>
 *   <li>Phases: {@link Phase#IDLE}, {@link Phase#SPINNING} (~1.4s ease-out horizontal reel
 *       deceleration to target slot 12), {@link Phase#FAKEOUT_HOLD} (~0.72s dramatic
 *       shatter-upgrade hold), and {@link Phase#REVEAL} (single spotlight or 10-pull gallery)
 *   <li>2D gravity/sparkle particle fountain strictly capped at {@value #MAX_PARTICLES}
 *   <li>Damped harmonic stage shake &amp; radial spotlight pop-in
 *   <li>Full {@code reduceMotion} ({@code F9}) accessibility guard: zero shake, zero strobe flash,
 *       instant reveal
 * </ul>
 */
public final class GachaJuiceEngine {
    public static final int MAX_PARTICLES = 180;
    public static final int TARGET_REEL_INDEX = 12;
    public static final float SPIN_DURATION_SEC = 1.40f;
    public static final float FAKEOUT_DURATION_SEC = 0.72f;
    public static final float FAKEOUT_SHATTER_FRAC = 0.42f;

    private static final List<String> DEFAULT_STRIP =
            List.of(
                    "IRON_SWORD",
                    "DIAMOND_PICKAXE",
                    "GOLDEN_APPLE",
                    "BOW",
                    "DIAMOND_CHESTPLATE",
                    "TRIDENT",
                    "CROSSBOW",
                    "NETHERITE_AXE",
                    "ENCHANTED_BOOK",
                    "DIAMOND_SWORD",
                    "MACE",
                    "NETHERITE_CHESTPLATE",
                    "NETHERITE_SWORD",
                    "TOTEM_OF_UNDYING",
                    "ELYTRA",
                    "NETHER_STAR");

    public enum Phase {
        IDLE,
        SPINNING,
        FAKEOUT_HOLD,
        REVEAL
    }

    public enum ParticleKind {
        SPARKLE,
        GOLD_MOTE,
        SHARD,
        PETAL
    }

    public static final class Particle {
        public ParticleKind kind;
        public float x;
        public float y;
        public float vx;
        public float vy;
        public float gravity;
        public float size;
        public int colorArgb;
        public float ageSec;
        public float maxLifeSec;
        public float spin;

        public float alpha01() {
            if (maxLifeSec <= 0f) {
                return 0f;
            }
            float remain = 1.0f - (ageSec / maxLifeSec);
            return Math.max(0f, Math.min(1f, remain * 1.35f));
        }
    }

    private final List<Particle> particles = new ArrayList<>(MAX_PARTICLES);
    private final Random rng;

    private Phase phase = Phase.IDLE;
    private float phaseElapsedSec;
    private float reelScrollPos;
    private int lastReelTickSlot;
    private long lastEventId;

    // Event payload captured for active showcase
    private String showcaseTier = "COMMON";
    private boolean fakeoutUpgrade;
    private boolean fakeoutShattered;
    private boolean pityTriggered;
    private boolean freeSpinTriggered;
    private List<String> reelStripMaterials = List.of();
    private List<PullOutcome> outcomes = List.of();

    // Shake & flash state
    private float shakeIntensityPx;
    private float shakeDurationSec;
    private float shakeElapsedSec;
    private float currentShakeX;
    private float currentShakeY;
    private float flashAlpha;
    private int flashColorArgb = 0xFFFFD54F;
    private float revealTrickleTimer;
    private boolean lastReduceMotion;

    // One-shot audio flags polled by the screen
    private boolean reelTickSoundPending;
    private boolean fakeoutShatterSoundPending;
    private boolean revealSoundPending;

    public GachaJuiceEngine() {
        this(new Random());
    }

    public GachaJuiceEngine(Random rng) {
        this.rng = rng == null ? new Random() : rng;
    }

    public void reset() {
        particles.clear();
        phase = Phase.IDLE;
        phaseElapsedSec = 0f;
        reelScrollPos = 0f;
        lastReelTickSlot = 0;
        lastEventId = 0L;
        showcaseTier = "COMMON";
        fakeoutUpgrade = false;
        fakeoutShattered = false;
        pityTriggered = false;
        freeSpinTriggered = false;
        reelStripMaterials = List.of();
        outcomes = List.of();
        clearShakeAndFlash();
        clearSoundFlags();
    }

    /** Returns stage to IDLE without forgetting lastEventId so past pulls do not replay. */
    public void clearToIdle() {
        phase = Phase.IDLE;
        phaseElapsedSec = 0f;
        reelScrollPos = 0f;
        particles.clear();
        clearShakeAndFlash();
        clearSoundFlags();
    }

    /** Seeds lastEventId on screen open so an already-finished previous pull does not replay. */
    public void primeEventId(long eventId) {
        this.lastEventId = Math.max(0L, eventId);
    }

    /**
     * Triggers a new gacha showcase whenever {@code snap.eventId() > lastEventId} and outcomes are
     * present. Returns {@code true} if a new animation/reveal was started.
     */
    public boolean triggerEvent(GachaSnapshot snap, boolean reduceMotion) {
        this.lastReduceMotion = reduceMotion;
        if (snap == null || snap.eventId() <= lastEventId || snap.outcomes().isEmpty()) {
            return false;
        }
        this.lastEventId = snap.eventId();
        startShowcase(
                snap.showcaseTier(),
                snap.fakeoutUpgrade(),
                snap.pityTriggered(),
                snap.freeSpinTriggered(),
                snap.reelStripMaterials(),
                snap.outcomes(),
                reduceMotion,
                reduceMotion);
        return true;
    }

    /**
     * Deterministic helper for Visual QA and unit tests. Starts a local showcase without altering
     * server {@code lastEventId}.
     */
    public void triggerDemo(
            String tier,
            boolean fakeout,
            List<String> strip,
            List<PullOutcome> demoOutcomes,
            boolean jumpToReveal) {
        boolean anyPity = false;
        boolean anyFree = false;
        if (demoOutcomes != null) {
            for (PullOutcome o : demoOutcomes) {
                if (o.pity()) anyPity = true;
                if (o.freeSpin()) anyFree = true;
            }
        }
        startShowcase(
                tier,
                fakeout,
                anyPity,
                anyFree,
                strip,
                demoOutcomes,
                jumpToReveal || lastReduceMotion,
                lastReduceMotion);
    }

    private void startShowcase(
            String tier,
            boolean fakeout,
            boolean pity,
            boolean freeSpin,
            List<String> strip,
            List<PullOutcome> newOutcomes,
            boolean jumpDirectlyToReveal,
            boolean reduceMotion) {
        this.showcaseTier = (tier == null || tier.isBlank()) ? "COMMON" : tier;
        this.fakeoutUpgrade = fakeout;
        this.fakeoutShattered = false;
        this.pityTriggered = pity;
        this.freeSpinTriggered = freeSpin;
        this.outcomes = newOutcomes == null ? List.of() : List.copyOf(newOutcomes);
        this.reelStripMaterials = normalizeReelStrip(strip);
        this.particles.clear();
        clearShakeAndFlash();
        clearSoundFlags();
        this.revealTrickleTimer = 0f;

        if (jumpDirectlyToReveal) {
            enterReveal(reduceMotion);
            return;
        }
        this.phase = Phase.SPINNING;
        this.phaseElapsedSec = 0f;
        this.reelScrollPos = 0f;
        this.lastReelTickSlot = 0;
    }

    public void skipAnimation() {
        if (phase == Phase.SPINNING || phase == Phase.FAKEOUT_HOLD) {
            this.fakeoutShattered = fakeoutUpgrade;
            enterReveal(lastReduceMotion);
        }
    }

    public void tick(float dtSec, boolean reduceMotion) {
        this.lastReduceMotion = reduceMotion;
        float dt = Math.max(0f, Math.min(0.10f, dtSec));

        if (reduceMotion) {
            clearShakeAndFlash();
            particles.clear();
            if (phase == Phase.SPINNING || phase == Phase.FAKEOUT_HOLD) {
                enterReveal(true);
            } else if (phase == Phase.REVEAL) {
                phaseElapsedSec += dt;
            }
            return;
        }

        updateShake(dt);
        if (flashAlpha > 0f) {
            flashAlpha = Math.max(0f, flashAlpha - dt * 1.95f);
        }
        updateParticles(dt);

        switch (phase) {
            case IDLE -> {}
            case SPINNING -> {
                phaseElapsedSec += dt;
                float t = Math.min(1.0f, phaseElapsedSec / SPIN_DURATION_SEC);
                float inv = 1.0f - t;
                float eased = 1.0f - (inv * inv * inv);
                reelScrollPos = TARGET_REEL_INDEX * eased;

                int curSlot = (int) Math.floor(reelScrollPos);
                if (curSlot > lastReelTickSlot) {
                    lastReelTickSlot = curSlot;
                    reelTickSoundPending = true;
                    spawnReelTickSpark(2);
                }
                if (phaseElapsedSec >= SPIN_DURATION_SEC) {
                    reelScrollPos = TARGET_REEL_INDEX;
                    if (fakeoutUpgrade) {
                        phase = Phase.FAKEOUT_HOLD;
                        phaseElapsedSec = 0f;
                        fakeoutShattered = false;
                        startShake(1.8f, 0.28f);
                    } else {
                        enterReveal(false);
                    }
                }
            }
            case FAKEOUT_HOLD -> {
                phaseElapsedSec += dt;
                reelScrollPos = TARGET_REEL_INDEX;
                if (!fakeoutShattered && phaseElapsedSec >= FAKEOUT_DURATION_SEC * FAKEOUT_SHATTER_FRAC) {
                    fakeoutShattered = true;
                    fakeoutShatterSoundPending = true;
                    startShake(5.5f, 0.36f);
                    triggerFlash(GachaSnapshot.tierColorArgb(showcaseTier), 0.42f);
                    spawnBurst(32, ParticleKind.SHARD, 185f, GachaSnapshot.tierColorArgb(showcaseTier));
                    spawnBurst(18, ParticleKind.SPARKLE, 160f, 0xFFFFD54F);
                }
                if (phaseElapsedSec >= FAKEOUT_DURATION_SEC) {
                    enterReveal(false);
                }
            }
            case REVEAL -> {
                phaseElapsedSec += dt;
                reelScrollPos = TARGET_REEL_INDEX;
                int rank = GachaSnapshot.tierRank(showcaseTier);
                if (rank >= 3 && phaseElapsedSec < 1.8f) {
                    revealTrickleTimer += dt;
                    if (revealTrickleTimer >= 0.11f) {
                        revealTrickleTimer = 0f;
                        spawnAmbientSparkle(rank >= 4 ? 3 : 2, GachaSnapshot.tierColorArgb(showcaseTier));
                    }
                }
            }
        }
    }

    private void enterReveal(boolean reduceMotion) {
        this.phase = Phase.REVEAL;
        this.phaseElapsedSec = 0f;
        this.reelScrollPos = TARGET_REEL_INDEX;
        this.revealSoundPending = true;
        this.revealTrickleTimer = 0f;

        if (reduceMotion) {
            clearShakeAndFlash();
            particles.clear();
            return;
        }

        int tierColor = GachaSnapshot.tierColorArgb(showcaseTier);
        int rank = GachaSnapshot.tierRank(showcaseTier);
        switch (rank) {
            case 6 -> { // GOKUJO
                startShake(7.5f, 0.55f);
                triggerFlash(0xFFFFD54F, 0.45f);
                spawnBurst(48, ParticleKind.GOLD_MOTE, 185f, 0xFFFFD54F);
                spawnBurst(44, ParticleKind.SPARKLE, 210f, tierColor);
                spawnBurst(28, ParticleKind.PETAL, 160f, tierColor);
            }
            case 5 -> { // MYTHIC
                startShake(6.0f, 0.48f);
                triggerFlash(tierColor, 0.38f);
                spawnBurst(38, ParticleKind.GOLD_MOTE, 175f, 0xFFFFD54F);
                spawnBurst(38, ParticleKind.SPARKLE, 195f, tierColor);
                spawnBurst(24, ParticleKind.PETAL, 150f, tierColor);
            }
            case 4 -> { // LEGENDARY
                startShake(4.5f, 0.40f);
                triggerFlash(0xFFFFD54F, 0.30f);
                spawnBurst(34, ParticleKind.GOLD_MOTE, 165f, 0xFFFFD54F);
                spawnBurst(28, ParticleKind.SPARKLE, 180f, tierColor);
                spawnBurst(16, ParticleKind.PETAL, 140f, 0xFFFFE58A);
            }
            case 3 -> { // EPIC
                startShake(3.0f, 0.30f);
                triggerFlash(tierColor, 0.22f);
                spawnBurst(28, ParticleKind.SPARKLE, 155f, tierColor);
                spawnBurst(20, ParticleKind.GOLD_MOTE, 140f, 0xFFFFD54F);
            }
            case 2 -> { // RARE
                startShake(1.6f, 0.20f);
                triggerFlash(tierColor, 0.14f);
                spawnBurst(24, ParticleKind.SPARKLE, 130f, tierColor);
            }
            case 1 -> { // UNCOMMON
                startShake(0.8f, 0.14f);
                triggerFlash(tierColor, 0.08f);
                spawnBurst(16, ParticleKind.SPARKLE, 110f, tierColor);
            }
            default -> { // COMMON
                spawnBurst(10, ParticleKind.SPARKLE, 95f, tierColor);
            }
        }
    }

    private void updateShake(float dt) {
        if (shakeDurationSec <= 0f || shakeIntensityPx <= 0f) {
            currentShakeX = 0f;
            currentShakeY = 0f;
            return;
        }
        shakeElapsedSec += dt;
        if (shakeElapsedSec >= shakeDurationSec) {
            shakeIntensityPx = 0f;
            shakeDurationSec = 0f;
            shakeElapsedSec = 0f;
            currentShakeX = 0f;
            currentShakeY = 0f;
            return;
        }
        float decay = Math.max(0f, 1.0f - (shakeElapsedSec / shakeDurationSec));
        float damped = shakeIntensityPx * decay * decay;
        currentShakeX = (float) (Math.sin(shakeElapsedSec * 72.0) * damped);
        currentShakeY = (float) (Math.cos(shakeElapsedSec * 58.0) * damped * 0.72);
    }

    private void updateParticles(float dt) {
        Iterator<Particle> it = particles.iterator();
        while (it.hasNext()) {
            Particle p = it.next();
            p.ageSec += dt;
            if (p.ageSec >= p.maxLifeSec) {
                it.remove();
                continue;
            }
            p.vy += p.gravity * dt;
            p.x += p.vx * dt;
            p.y += p.vy * dt;
            p.spin += dt * 7.5f;
        }
    }

    private void startShake(float intensityPx, float durationSec) {
        this.shakeIntensityPx = Math.max(this.shakeIntensityPx, intensityPx);
        this.shakeDurationSec = Math.max(this.shakeDurationSec, durationSec);
        this.shakeElapsedSec = 0f;
        updateShake(0f);
    }

    private void triggerFlash(int colorArgb, float alpha) {
        this.flashColorArgb = colorArgb;
        this.flashAlpha = Math.max(this.flashAlpha, alpha);
    }

    private static List<String> normalizeReelStrip(List<String> strip) {
        if (strip == null || strip.isEmpty()) {
            return DEFAULT_STRIP;
        }
        int minSize = Math.max(DEFAULT_STRIP.size(), TARGET_REEL_INDEX + 4);
        if (strip.size() >= minSize) {
            return List.copyOf(strip);
        }
        List<String> padded = new ArrayList<>(minSize);
        for (int i = 0; i < minSize; i++) {
            String m = strip.get(i % strip.size());
            padded.add((m == null || m.isBlank()) ? DEFAULT_STRIP.get(i % DEFAULT_STRIP.size()) : m);
        }
        return List.copyOf(padded);
    }

    private void clearShakeAndFlash() {
        shakeIntensityPx = 0f;
        shakeDurationSec = 0f;
        shakeElapsedSec = 0f;
        currentShakeX = 0f;
        currentShakeY = 0f;
        flashAlpha = 0f;
    }

    private void clearSoundFlags() {
        reelTickSoundPending = false;
        fakeoutShatterSoundPending = false;
        revealSoundPending = false;
    }

    private void spawnBurst(int count, ParticleKind kind, float maxSpeed, int primaryColorArgb) {
        for (int i = 0; i < count; i++) {
            enforceParticleCap();
            Particle p = new Particle();
            p.kind = kind;
            p.x = (rng.nextFloat() - 0.5f) * 24f;
            p.y = (rng.nextFloat() - 0.5f) * 16f - 6f;
            double angle = rng.nextDouble() * Math.PI * 2.0;
            float spd = (0.30f + rng.nextFloat() * 0.70f) * maxSpeed;
            p.vx = (float) Math.cos(angle) * spd;
            p.vy = (float) Math.sin(angle) * spd - (kind == ParticleKind.GOLD_MOTE ? 75f : 50f);
            p.gravity =
                    switch (kind) {
                        case GOLD_MOTE -> 240f;
                        case SHARD -> 290f;
                        case PETAL -> 95f;
                        case SPARKLE -> 115f;
                    };
            p.size =
                    switch (kind) {
                        case GOLD_MOTE -> 3.4f;
                        case SHARD -> 3.0f;
                        case PETAL -> 3.6f;
                        case SPARKLE -> 2.6f;
                    };
            p.maxLifeSec = 0.75f + rng.nextFloat() * 0.85f;
            p.spin = rng.nextFloat() * 6.283f;
            p.colorArgb = pickParticleColor(kind, primaryColorArgb);
            particles.add(p);
        }
    }

    private void spawnReelTickSpark(int count) {
        for (int i = 0; i < count; i++) {
            enforceParticleCap();
            Particle p = new Particle();
            p.kind = ParticleKind.SPARKLE;
            p.x = (rng.nextFloat() - 0.5f) * 10f;
            p.y = -24f + (rng.nextFloat() - 0.5f) * 6f;
            p.vx = (rng.nextFloat() - 0.5f) * 45f;
            p.vy = -35f - rng.nextFloat() * 35f;
            p.gravity = 150f;
            p.size = 2.0f;
            p.maxLifeSec = 0.30f + rng.nextFloat() * 0.25f;
            p.spin = rng.nextFloat() * 6.283f;
            p.colorArgb = 0xFFFFD54F;
            particles.add(p);
        }
    }

    private void spawnAmbientSparkle(int count, int primaryColorArgb) {
        for (int i = 0; i < count; i++) {
            enforceParticleCap();
            Particle p = new Particle();
            p.kind = ParticleKind.SPARKLE;
            p.x = (rng.nextFloat() - 0.5f) * 150f;
            p.y = 48f + (rng.nextFloat() - 0.5f) * 16f;
            p.vx = (rng.nextFloat() - 0.5f) * 18f;
            p.vy = -35f - rng.nextFloat() * 40f;
            p.gravity = 12f;
            p.size = 2.4f;
            p.maxLifeSec = 0.90f + rng.nextFloat() * 0.65f;
            p.spin = rng.nextFloat() * 6.283f;
            p.colorArgb = rng.nextBoolean() ? primaryColorArgb : 0xFFFFE58A;
            particles.add(p);
        }
    }

    private int pickParticleColor(ParticleKind kind, int primaryColorArgb) {
        return switch (kind) {
            case GOLD_MOTE -> rng.nextBoolean() ? 0xFFFFD54F : 0xFFE0A838;
            case SHARD -> rng.nextInt(3) == 0 ? 0xFFFFF8DC : primaryColorArgb;
            case PETAL -> rng.nextBoolean() ? primaryColorArgb : 0xFFFFE58A;
            case SPARKLE -> rng.nextInt(3) == 0 ? 0xFFFFFFFF : primaryColorArgb;
        };
    }

    private void enforceParticleCap() {
        while (particles.size() >= MAX_PARTICLES) {
            particles.remove(0);
        }
    }

    // ======================== Accessors ========================

    public Phase phase() {
        return phase;
    }

    public boolean isAnimating() {
        return phase == Phase.SPINNING || phase == Phase.FAKEOUT_HOLD;
    }

    public float phaseElapsedSec() {
        return phaseElapsedSec;
    }

    public float reelScrollPos() {
        return reelScrollPos;
    }

    public long lastEventId() {
        return lastEventId;
    }

    public String showcaseTier() {
        return showcaseTier;
    }

    public boolean fakeoutUpgrade() {
        return fakeoutUpgrade;
    }

    public boolean isFakeoutCracked() {
        return phase == Phase.FAKEOUT_HOLD && fakeoutShattered;
    }

    public float fakeoutProgress01() {
        if (phase != Phase.FAKEOUT_HOLD) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, phaseElapsedSec / FAKEOUT_DURATION_SEC));
    }

    /** Returns downgraded fake tier before shatter crack, then true showcaseTier after crack. */
    public String fakeoutDisplayTier() {
        if (phase == Phase.FAKEOUT_HOLD && !fakeoutShattered) {
            int rank = GachaSnapshot.tierRank(showcaseTier);
            return rank >= 4 ? "RARE" : "COMMON";
        }
        return showcaseTier;
    }

    public boolean pityTriggered() {
        return pityTriggered;
    }

    public boolean freeSpinTriggered() {
        return freeSpinTriggered;
    }

    public List<String> reelStripMaterials() {
        return reelStripMaterials;
    }

    public List<PullOutcome> outcomes() {
        return outcomes;
    }

    public boolean isMultiReveal() {
        return outcomes.size() > 1;
    }

    public float shakeX() {
        return lastReduceMotion ? 0f : currentShakeX;
    }

    public float shakeY() {
        return lastReduceMotion ? 0f : currentShakeY;
    }

    public float shakeX(boolean reduceMotion) {
        return reduceMotion ? 0f : currentShakeX;
    }

    public float shakeY(boolean reduceMotion) {
        return reduceMotion ? 0f : currentShakeY;
    }

    public float flashAlpha() {
        return lastReduceMotion ? 0f : flashAlpha;
    }

    public int flashColorArgb() {
        return flashColorArgb;
    }

    /** Spring pop-in scale in REVEAL (instant 1.0 in reduceMotion). */
    public float revealScale() {
        if (phase != Phase.REVEAL || lastReduceMotion) {
            return 1.0f;
        }
        float t = Math.max(0f, Math.min(1.0f, phaseElapsedSec / 0.34f));
        if (t >= 1.0f) {
            return 1.0f;
        }
        // Overshoot ease-out back curve peaking gently around 1.12x
        float s = 1.70158f;
        float u = t - 1.0f;
        return 0.45f + 0.55f * (1.0f + (s + 1.0f) * u * u * u + s * u * u);
    }

    /** Gentle spotlight glow intensity [0, 1] during REVEAL (static gentle glow in reduceMotion). */
    public float revealGlow01() {
        if (phase != Phase.REVEAL) {
            return 0f;
        }
        if (lastReduceMotion) {
            return 0.45f;
        }
        float fadeIn = Math.min(1.0f, phaseElapsedSec / 0.22f);
        float pulse = 0.78f + 0.22f * (float) Math.sin(phaseElapsedSec * 3.8);
        return fadeIn * pulse;
    }

    public List<Particle> particles() {
        return particles;
    }

    public boolean consumeReelTickSound() {
        boolean v = reelTickSoundPending;
        reelTickSoundPending = false;
        return v;
    }

    public boolean consumeFakeoutShatterSound() {
        boolean v = fakeoutShatterSoundPending;
        fakeoutShatterSoundPending = false;
        return v;
    }

    public boolean consumeRevealSound() {
        boolean v = revealSoundPending;
        revealSoundPending = false;
        return v;
    }
}
