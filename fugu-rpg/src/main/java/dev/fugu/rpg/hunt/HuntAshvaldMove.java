package dev.fugu.rpg.hunt;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;

/**
 * Ashvald two-phase boss moves with Souls-like delayed timings and gotcha follow-ups.
 */
public enum HuntAshvaldMove {
    DELAYED_CLEAVE(1, 3, 58L, AshvaldCompanionBridge.MOTION_DELAYED_CLEAVE),
    DRAG_LUNGE(1, 3, 52L, AshvaldCompanionBridge.MOTION_DRAG_LUNGE),
    FEINT_COUNTER(1, 2, 54L, AshvaldCompanionBridge.MOTION_FEINT_COUNTER),
    DELAYED_ASH_PILLARS(1, 2, 68L, AshvaldCompanionBridge.MOTION_DELAYED_ASH_PILLARS),
    SKY_METEOR_SLAM(2, 3, 66L, AshvaldCompanionBridge.MOTION_SKY_METEOR_SLAM),
    MOLTEN_JUDGMENT(2, 3, 96L, AshvaldCompanionBridge.MOTION_MOLTEN_JUDGMENT),
    ASH_VERTICAL_CLEAVE(1, 2, 56L, AshvaldCompanionBridge.MOTION_ASH_VERTICAL_CLEAVE),
    STOMP_THRUST(1, 2, 60L, AshvaldCompanionBridge.MOTION_STOMP_THRUST),
    INFERNO_WHIRLWIND(2, 2, 74L, AshvaldCompanionBridge.MOTION_INFERNO_WHIRLWIND),
    CROSS_REND(2, 2, 78L, AshvaldCompanionBridge.MOTION_CROSS_REND);

    public static final double PHASE2_THRESHOLD = 0.55d;

    private final int minPhase;
    private final int weight;
    private final long clipTicks;
    private final byte motionId;

    HuntAshvaldMove(int minPhase, int weight, long clipTicks, byte motionId) {
        this.minPhase = minPhase;
        this.weight = weight;
        this.clipTicks = clipTicks;
        this.motionId = motionId;
    }

    public int minPhase() {
        return minPhase;
    }

    public long clipTicks() {
        return clipTicks;
    }

    public int durationMs() {
        return (int) (clipTicks * 50L);
    }

    public byte motionId() {
        return motionId;
    }

    public boolean unlocked(int ashvaldPhase) {
        return ashvaldPhase >= minPhase;
    }

    public static int phaseForRatio(double hpRatio) {
        if (!Double.isFinite(hpRatio)) {
            return 1;
        }
        return hpRatio <= PHASE2_THRESHOLD ? 2 : 1;
    }

    public static HuntAshvaldMove pick(int ashvaldPhase) {
        return pick(ashvaldPhase, ThreadLocalRandom.current());
    }

    static HuntAshvaldMove pick(int ashvaldPhase, RandomGenerator rng) {
        int safePhase = ashvaldPhase >= 2 ? 2 : 1;
        List<HuntAshvaldMove> bag = new ArrayList<>();
        for (HuntAshvaldMove move : values()) {
            if (!move.unlocked(safePhase)) {
                continue;
            }
            for (int i = 0; i < move.weight; i++) {
                bag.add(move);
            }
        }
        return bag.get(rng.nextInt(bag.size()));
    }

    public static int pooledCount(int ashvaldPhase) {
        int safePhase = ashvaldPhase >= 2 ? 2 : 1;
        int n = 0;
        for (HuntAshvaldMove move : values()) {
            if (move.unlocked(safePhase)) {
                n++;
            }
        }
        return n;
    }
}
