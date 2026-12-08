package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

/**
 * Glacies Mech four arts gated by HP phase. Lengths match BetterModel clips (20 ticks = 1s).
 */
public enum HuntGlaciesMove {
    FROST_LANCE(HuntPhase.ONE, 3, 42L, HuntCues.FROST_LANCE),
    CRYO_PRISON(HuntPhase.ONE, 2, 40L, HuntCues.CRYO_PRISON),
    BLIZZARD_RING(HuntPhase.TWO, 3, 54L, HuntCues.BLIZZARD_RING),
    ABSOLUTE_ZERO(HuntPhase.THREE, 2, 66L, HuntCues.ABSOLUTE_ZERO);

    private final HuntPhase minPhase;
    private final int weight;
    private final long clipTicks;
    private final HuntCues cue;

    HuntGlaciesMove(HuntPhase minPhase, int weight, long clipTicks, HuntCues cue) {
        this.minPhase = minPhase;
        this.weight = weight;
        this.clipTicks = clipTicks;
        this.cue = cue;
    }

    public HuntPhase minPhase() {
        return minPhase;
    }

    public HuntCues cue() {
        return cue;
    }

    public long clipTicks() {
        return clipTicks;
    }

    public boolean unlocked(HuntPhase phase) {
        return phase != null && phase.ordinal() >= minPhase.ordinal();
    }

    public static HuntGlaciesMove pick(HuntPhase phase) {
        return pick(phase, ThreadLocalRandom.current());
    }

    static HuntGlaciesMove pick(HuntPhase phase, RandomGenerator rng) {
        HuntPhase safe = phase == null ? HuntPhase.ONE : phase;
        List<HuntGlaciesMove> bag = new ArrayList<>();
        for (HuntGlaciesMove move : values()) {
            if (!move.unlocked(safe)) {
                continue;
            }
            for (int i = 0; i < move.weight; i++) {
                bag.add(move);
            }
        }
        return bag.get(rng.nextInt(bag.size()));
    }

    public static int pooledCount(HuntPhase phase) {
        int n = 0;
        for (HuntGlaciesMove move : values()) {
            if (move.unlocked(phase)) {
                n++;
            }
        }
        return n;
    }
}
