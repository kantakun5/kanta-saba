package dev.fugu.life.core;

/**
 * Mastery passive determination table (B-283 spec 2.1): tier I at M2, tier II
 * at M5 (tier II replaces tier I, never adds). Pure value judgement only; no
 * external skill effect wiring happens here.
 */
public final class LifeMasteryPassives {
    public enum Tier {
        NONE, I, II
    }

    /**
     * One job's passive definition. {@code tierOneValue}/{@code tierTwoValue}
     * are in the unit named by {@code unit} (ms, bp, or m).
     */
    public record Passive(int jobId, String name, String unit, long tierOneValue, long tierTwoValue) {
    }

    private LifeMasteryPassives() {
    }

    public static Tier tierForRank(int rank) {
        LifeMasteryCatalog.requireRank(rank);
        if (rank >= 5) {
            return Tier.II;
        }
        if (rank >= 2) {
            return Tier.I;
        }
        return Tier.NONE;
    }

    /** The passive definition table; jobId is the wire ordinal 0..6. */
    public static Passive passiveForJob(int jobId) {
        return switch (jobId) {
            case 0 -> new Passive(0, "鉱脈ソナー持続", "ms", 1_000L, 2_000L);
            case 1 -> new Passive(1, "料理★率", "bp", 50L, 100L);
            case 2 -> new Passive(2, "撒き餌・ナブラ持続", "ms", 5_000L, 10_000L);
            case 3 -> new Passive(3, "砥石持続", "ms", 150_000L, 300_000L);
            case 4 -> new Passive(4, "ボス霊薬持続", "ms", 15_000L, 30_000L);
            case 5 -> new Passive(5, "空中足場持続", "ms", 1_000L, 2_000L);
            case 6 -> new Passive(6, "秘宝コンパス範囲", "m", 2L, 4L);
            default -> throw new IllegalArgumentException("jobId out of range: " + jobId);
        };
    }

    /** Active passive value for {@code jobId} at mastery {@code rank}; 0 at NONE. */
    public static long activePassiveValue(int jobId, int rank) {
        Passive passive = passiveForJob(jobId);
        return switch (tierForRank(rank)) {
            case NONE -> 0L;
            case I -> passive.tierOneValue();
            case II -> passive.tierTwoValue();
        };
    }
}
