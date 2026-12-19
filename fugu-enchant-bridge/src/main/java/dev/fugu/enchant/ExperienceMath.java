package dev.fugu.enchant;

/**
 * Integer-exact vanilla experience curve (B-243a section 2.1).
 *
 * <p>Total XP required to reach level {@code L} uses the closed forms from the spec: {@code
 * L <= 16: L^2 + 6L}; {@code 17..31: floor(2.5*L^2 - 40.5*L + 360)}; {@code L >= 32:
 * floor(4.5*L^2 - 162.5*L + 2220)}. All arithmetic is integer ({@code long}) so the level
 * boundaries are exact; the per-level step {@link #xpToNextLevel(int)} is the difference of two
 * consecutive totals and matches the vanilla {@code 2L+7 / 5L-38 / 9L-158} table.
 */
public final class ExperienceMath {
    private ExperienceMath() {}

    /** Level/progress decomposition of a total XP amount. */
    public record LevelProgress(int level, long remainderXp, long xpToNextLevel, double progress) {}

    /** Total XP needed to reach {@code level} from level 0. Negative levels clamp to 0. */
    public static long totalToReachLevel(int level) {
        long l = Math.max(0, level);
        if (l <= 16) {
            return l * l + 6L * l;
        }
        if (l <= 31) {
            // floor(2.5L^2 - 40.5L + 360) == (5L^2 - 81L + 720) / 2 (numerator is even here).
            return (5L * l * l - 81L * l + 720L) / 2L;
        }
        // floor(4.5L^2 - 162.5L + 2220) == (9L^2 - 325L + 4440) / 2.
        return (9L * l * l - 325L * l + 4440L) / 2L;
    }

    /** XP needed to go from {@code level} to {@code level + 1} (vanilla per-level table). */
    public static long xpToNextLevel(int level) {
        long l = Math.max(0, level);
        if (l < 16) {
            return 2L * l + 7L;
        }
        if (l < 31) {
            return 5L * l - 38L;
        }
        return 9L * l - 158L;
    }

    /** Total XP from a level plus a fractional progress (0..1), rounded like Paper. */
    public static long fromLevelAndProgress(int level, double progress) {
        int lvl = Math.max(0, level);
        double p = Double.isFinite(progress) ? Math.max(0.0, progress) : 0.0;
        if (p > 1.0) {
            p = 1.0;
        }
        long total = totalToReachLevel(lvl) + Math.round(p * (double) xpToNextLevel(lvl));
        return Math.max(0L, total);
    }

    /** Total XP from a level plus a fractional progress (Paper {@code Player#getExp()} float). */
    public static long fromLevelAndProgress(int level, float progress) {
        return fromLevelAndProgress(level, (double) progress);
    }

    /** Highest level whose total requirement does not exceed {@code totalXp}. */
    public static int levelOf(long totalXp) {
        long total = Math.max(0L, totalXp);
        long lo = 0L;
        long hi = 1L;
        while (totalToReachLevel((int) hi) <= total) {
            lo = hi;
            if (hi >= Integer.MAX_VALUE) {
                break;
            }
            hi = Math.min(hi * 2L, (long) Integer.MAX_VALUE);
        }
        while (lo + 1L < hi) {
            long mid = lo + (hi - lo) / 2L;
            if (totalToReachLevel((int) mid) <= total) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return (int) lo;
    }

    /** Decompose {@code totalXp} into level + remainder + progress fraction. */
    public static LevelProgress toLevelAndProgress(long totalXp) {
        long total = Math.max(0L, totalXp);
        int level = levelOf(total);
        long remainder = total - totalToReachLevel(level);
        long next = xpToNextLevel(level);
        double progress = next <= 0 ? 0.0 : (double) remainder / (double) next;
        return new LevelProgress(level, remainder, next, progress);
    }

    /** XP remaining after spending {@code usedXp} from {@code totalXp} (never negative). */
    public static long afterSpend(long totalXp, long usedXp) {
        if (totalXp <= 0 || usedXp <= 0) {
            return Math.max(0L, totalXp);
        }
        return Math.max(0L, totalXp - usedXp);
    }
}
