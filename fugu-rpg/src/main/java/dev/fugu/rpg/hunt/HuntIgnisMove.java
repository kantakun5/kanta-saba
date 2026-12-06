package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

/**
 * Ignis Rex four arts gated by HP phase. Lengths match BetterModel clips (20 ticks = 1s).
 */
public enum HuntIgnisMove {
    FLAME_SWEEP(HuntPhase.ONE, 3, 44L, HuntCues.FLAME_SWEEP),
    TAIL_WHIP(HuntPhase.ONE, 2, 36L, HuntCues.TAIL_WHIP),
    METEOR_STOMP(HuntPhase.TWO, 3, 56L, HuntCues.METEOR_STOMP),
    INFERNO_NOVA(HuntPhase.THREE, 2, 64L, HuntCues.INFERNO_NOVA);

    private final HuntPhase minPhase;
    private final int weight;
    private final long clipTicks;
    private final HuntCues cue;

    HuntIgnisMove(HuntPhase minPhase, int weight, long clipTicks, HuntCues cue) {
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

    public static HuntIgnisMove pick(HuntPhase phase) {
        return pick(phase, ThreadLocalRandom.current());
    }

    static HuntIgnisMove pick(HuntPhase phase, RandomGenerator rng) {
        HuntPhase safe = phase == null ? HuntPhase.ONE : phase;
        List<HuntIgnisMove> bag = new ArrayList<>();
        for (HuntIgnisMove move : values()) {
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
        for (HuntIgnisMove move : values()) {
            if (move.unlocked(phase)) {
                n++;
            }
        }
        return n;
    }
}
