package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

/**
 * nikillum four arts. Lengths match Bedrock clips (20 ticks = 1s).
 * Combo occupies the busy lock for the whole string.
 */
public enum HuntMove {
    SLASH(HuntPhase.ONE, 3, 34L),
    SPIN(HuntPhase.ONE, 2, 60L),
    BEAM(HuntPhase.TWO, 3, 53L),
    COMBO(HuntPhase.THREE, 2, 75L);

    private final HuntPhase minPhase;
    private final int weight;
    private final long clipTicks;

    HuntMove(HuntPhase minPhase, int weight, long clipTicks) {
        this.minPhase = minPhase;
        this.weight = weight;
        this.clipTicks = clipTicks;
    }

    public HuntPhase minPhase() {
        return minPhase;
    }

    public HuntCues cue() {
        return HuntCues.valueOf(name());
    }

    public long clipTicks() {
        return clipTicks;
    }

    public boolean unlocked(HuntPhase phase) {
        return phase.ordinal() >= minPhase.ordinal();
    }

    public static HuntMove pick(HuntPhase phase) {
        return pick(phase, ThreadLocalRandom.current());
    }

    static HuntMove pick(HuntPhase phase, RandomGenerator rng) {
        List<HuntMove> bag = new ArrayList<>();
        for (HuntMove move : values()) {
            if (!move.unlocked(phase)) {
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
        for (HuntMove move : values()) {
            if (move.unlocked(phase)) {
                n++;
            }
        }
        return n;
    }
}
