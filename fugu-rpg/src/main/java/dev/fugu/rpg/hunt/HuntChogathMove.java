package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

/**
 * Cho'Gath four arts. Lengths match Bedrock clips (20 ticks = 1s).
 */
public enum HuntChogathMove {
    RUPTURE(HuntPhase.ONE, 3, 25L, HuntCues.RUPTURE),
    SPIKES(HuntPhase.ONE, 2, 38L, HuntCues.SPIKES),
    SCREAM(HuntPhase.TWO, 3, 58L, HuntCues.SCREAM),
    FEAST(HuntPhase.THREE, 2, 50L, HuntCues.FEAST);

    private final HuntPhase minPhase;
    private final int weight;
    private final long clipTicks;
    private final HuntCues cue;

    HuntChogathMove(HuntPhase minPhase, int weight, long clipTicks, HuntCues cue) {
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
        return phase.ordinal() >= minPhase.ordinal();
    }

    public static HuntChogathMove pick(HuntPhase phase) {
        return pick(phase, ThreadLocalRandom.current());
    }

    static HuntChogathMove pick(HuntPhase phase, RandomGenerator rng) {
        List<HuntChogathMove> bag = new ArrayList<>();
        for (HuntChogathMove move : values()) {
            if (!move.unlocked(phase)) {
                continue;
            }
            for (int i = 0; i < move.weight; i++) {
                bag.add(move);
            }
        }
        return bag.get(rng.nextInt(bag.size()));
    }
}
