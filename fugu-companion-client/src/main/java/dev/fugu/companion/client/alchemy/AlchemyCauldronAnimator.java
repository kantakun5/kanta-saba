package dev.fugu.companion.client.alchemy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

/**
 * Pure-Java deterministic 2D boiling cauldron, swirling bubble, and warm rune-sparkle simulator
 * for {@code FuguAlchemyScreen}. Strictly respects {@code reduceMotion} ({@code F9}).
 */
public final class AlchemyCauldronAnimator {
    public static final int MAX_PARTICLES = 72;

    public enum ParticleKind {
        BUBBLE,
        STEAM,
        RUNE_SPARK
    }

    /**
     * Normalized coordinates relative to cauldron bowl center ({@code x} in [-1..1], {@code y} in
     * [0..1] rising upward from liquid surface).
     */
    public static final class Particle {
        public ParticleKind kind;
        public float normX;
        public float normY;
        public float vx;
        public float vy;
        public float radiusPx;
        public int colorArgb;
        public float ageSec;
        public float maxLifeSec;
        public float phaseOffset;

        public float alpha01() {
            if (maxLifeSec <= 0f) {
                return 0f;
            }
            float t = ageSec / maxLifeSec;
            if (t < 0.15f) {
                return t / 0.15f;
            }
            return Math.max(0f, Math.min(1f, (1.0f - t) / 0.85f));
        }
    }

    private final Random rng;
    private final List<Particle> particles = new ArrayList<>(MAX_PARTICLES);
    private float elapsedSec;
    private float swirlAngleRad;
    private float spawnAccumSec;
    private float brewPulseTimer;

    public AlchemyCauldronAnimator() {
        this(new Random(0xB187CAFEL));
    }

    public AlchemyCauldronAnimator(long seed) {
        this(new Random(seed));
    }

    public AlchemyCauldronAnimator(Random rng) {
        this.rng = rng == null ? new Random(0xB187CAFEL) : rng;
    }

    public void reset() {
        particles.clear();
        elapsedSec = 0f;
        swirlAngleRad = 0f;
        spawnAccumSec = 0f;
        brewPulseTimer = 0f;
    }

    public void triggerBrewPulse() {
        brewPulseTimer = 0.85f;
    }

    public void tick(float dtSec, int liquidRgb, boolean stirring, boolean reduceMotion) {
        float dt = Math.max(0f, Math.min(0.10f, dtSec));
        if (reduceMotion) {
            particles.clear();
            spawnAccumSec = 0f;
            brewPulseTimer = 0f;
            return;
        }
        elapsedSec += dt;
        float swirlSpeed = stirring ? 4.2f : 1.35f;
        if (brewPulseTimer > 0f) {
            brewPulseTimer = Math.max(0f, brewPulseTimer - dt);
            swirlSpeed += 2.6f * brewPulseTimer;
        }
        swirlAngleRad = (swirlAngleRad + dt * swirlSpeed) % ((float) (Math.PI * 2.0));

        Iterator<Particle> it = particles.iterator();
        while (it.hasNext()) {
            Particle p = it.next();
            p.ageSec += dt;
            if (p.ageSec >= p.maxLifeSec) {
                it.remove();
                continue;
            }
            if (p.kind == ParticleKind.RUNE_SPARK) {
                float orbitSpeed = stirring ? 2.4f : 1.0f;
                p.phaseOffset += dt * orbitSpeed;
                p.normX = (float) Math.cos(p.phaseOffset) * 0.78f;
                p.normY += p.vy * dt;
            } else {
                p.normX += p.vx * dt + (float) Math.sin(elapsedSec * 3.5f + p.phaseOffset) * 0.14f * dt;
                p.normY += p.vy * dt;
            }
        }

        float interval = stirring ? 0.045f : (brewPulseTimer > 0f ? 0.035f : 0.10f);
        spawnAccumSec += dt;
        while (spawnAccumSec >= interval) {
            spawnAccumSec -= interval;
            if (particles.size() < MAX_PARTICLES) {
                spawnParticle(liquidRgb, stirring);
            }
        }
    }

    private void spawnParticle(int liquidRgb, boolean stirring) {
        Particle p = new Particle();
        float roll = rng.nextFloat();
        int rgb = liquidRgb & 0x00FFFFFF;
        if (roll < 0.56f) {
            p.kind = ParticleKind.BUBBLE;
            p.normX = (rng.nextFloat() * 1.5f - 0.75f);
            p.normY = 0.02f;
            p.vx = (rng.nextFloat() - 0.5f) * (stirring ? 0.30f : 0.10f);
            p.vy = (stirring ? 0.52f : 0.32f) + rng.nextFloat() * 0.25f;
            p.radiusPx = 1.2f + rng.nextFloat() * 1.4f;
            p.colorArgb = 0xFF000000 | lightenRgb(rgb, 0.38f);
            p.maxLifeSec = 0.65f + rng.nextFloat() * 0.55f;
            p.phaseOffset = rng.nextFloat() * 6.283f;
        } else if (roll < 0.84f) {
            p.kind = ParticleKind.STEAM;
            p.normX = (rng.nextFloat() * 1.3f - 0.65f);
            p.normY = 0.12f;
            p.vx = (rng.nextFloat() - 0.5f) * 0.18f;
            p.vy = 0.28f + rng.nextFloat() * 0.20f;
            p.radiusPx = 1.6f + rng.nextFloat() * 1.5f;
            p.colorArgb = 0xFFEAE4D6;
            p.maxLifeSec = 0.85f + rng.nextFloat() * 0.65f;
            p.phaseOffset = rng.nextFloat() * 6.283f;
        } else {
            p.kind = ParticleKind.RUNE_SPARK;
            p.phaseOffset = rng.nextFloat() * 6.283f;
            p.normX = (float) Math.cos(p.phaseOffset) * 0.78f;
            p.normY = 0.18f + rng.nextFloat() * 0.12f;
            p.vx = 0f;
            p.vy = 0.30f + rng.nextFloat() * 0.22f;
            p.radiusPx = 1.4f;
            p.colorArgb = 0xFFFFD26A;
            p.maxLifeSec = 0.75f + rng.nextFloat() * 0.45f;
        }
        particles.add(p);
    }

    /**
     * Computes vertical liquid wave offset in pixels for horizontal sample {@code colIndex}.
     * Always returns {@code 0f} when {@code reduceMotion} is true.
     */
    public float liquidWavePx(int colIndex, boolean stirring, boolean reduceMotion) {
        if (reduceMotion) {
            return 0f;
        }
        float freq = stirring ? 0.55f : 0.35f;
        float speed = stirring ? 5.5f : 2.6f;
        float amp = stirring ? 1.55f : 0.85f;
        return (float) Math.sin(elapsedSec * speed + colIndex * freq) * amp;
    }

    public float bobOffsetPx(boolean reduceMotion) {
        if (reduceMotion) {
            return 0f;
        }
        return (float) Math.sin(elapsedSec * 2.4f) * 1.5f;
    }

    public float swirlAngleRad() {
        return swirlAngleRad;
    }

    public float elapsedSec() {
        return elapsedSec;
    }

    public List<Particle> particles() {
        return Collections.unmodifiableList(particles);
    }

    public static int lightenRgb(int rgb, float factor) {
        int r = (rgb >>> 16) & 0xFF;
        int g = (rgb >>> 8) & 0xFF;
        int b = rgb & 0xFF;
        int nr = Math.min(255, Math.round(r + (255 - r) * factor));
        int ng = Math.min(255, Math.round(g + (255 - g) * factor));
        int nb = Math.min(255, Math.round(b + (255 - b) * factor));
        return (nr << 16) | (ng << 8) | nb;
    }
}
