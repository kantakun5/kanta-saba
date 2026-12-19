package dev.fugu.life.core;

/**
 * Pure-integer mastery constants and derivations (B-283 Wave C): M1..M10 ranks
 * at 25,000 XP per rank, the weekly-trial goal/reward, the 35-slot codex, and
 * codex decoration derivation. Invalid arguments throw
 * {@link IllegalArgumentException}; {@link #rankForXp} and {@link #xpIntoRank}
 * clamp instead (a negative total is treated as 0, an over-max total as max).
 */
public final class LifeMasteryCatalog {
    public static final int MAX_RANK = 10;
    public static final long XP_PER_RANK = 25_000L;
    public static final long MAX_XP = 250_000L;
    public static final long WEEKLY_TRIAL_REWARD_XP = 5_000L;
    public static final int WEEKLY_TRIAL_XP_GOAL = 2_000;
    public static final int MAX_WEEKLY_TRIALS = 2;
    public static final int COLLECTION_SLOTS = 5;
    public static final int COLLECTION_JOBS = 7;
    public static final int COLLECTION_TOTAL_SLOTS = 35;
    public static final int MAX_PROOF_COUNT = 1_000_000;

    private LifeMasteryCatalog() {
    }

    public static void requireRank(int rank) {
        if (rank < 0 || rank > MAX_RANK) {
            throw new IllegalArgumentException("mastery rank out of range: " + rank);
        }
    }

    /** {@code min(10, masteryXp / 25000)} with clamping; negative input counts as 0. */
    public static int rankForXp(long masteryXp) {
        if (masteryXp <= 0L) {
            return 0;
        }
        if (masteryXp >= MAX_XP) {
            return MAX_RANK;
        }
        return (int) (masteryXp / XP_PER_RANK);
    }

    /**
     * XP accumulated inside the current rank for display. At M10 the full
     * {@code MAX_XP} is shown (250000/250000), still elapsed by 0 extra XP.
     */
    public static long xpIntoRank(long masteryXp) {
        long clamped = Math.max(0L, Math.min(masteryXp, MAX_XP));
        int rank = rankForXp(clamped);
        if (rank >= MAX_RANK) {
            return MAX_XP;
        }
        return clamped - xpForRankStart(rank);
    }

    /** Total mastery XP at which {@code rank} starts ({@code rank * 25000}). */
    public static long xpForRankStart(int rank) {
        requireRank(rank);
        return (long) rank * XP_PER_RANK;
    }

    /** XP needed to reach the next rank from the total {@code masteryXp}; 0 at M10. */
    public static long xpToNextRankTotal(long masteryXp) {
        return masteryXp >= MAX_XP ? 0L : XP_PER_RANK;
    }

    /** Cooldown reduction in basis points: {@code rank * 100} (max -10%). */
    public static int cooldownReductionBps(int rank) {
        requireRank(rank);
        return rank * 100;
    }

    /** {@code baseMs - baseMs * (rank * 100) / 10000}, integer floor (never negative). */
    public static long effectiveCooldownMs(long baseMs, int rank) {
        if (baseMs < 0L) {
            throw new IllegalArgumentException("baseMs must be >= 0: " + baseMs);
        }
        requireRank(rank);
        long reduction = (baseMs * (long) rank * 100L) / 10_000L;
        return baseMs - reduction;
    }

    /** True when every bit of {@code slotMask} is inside the 5 collection slots. */
    public static boolean isValidCollectionSlotMask(int slotMask) {
        return slotMask >= 0 && slotMask < (1 << COLLECTION_SLOTS);
    }

    private static void requireSlotMask(int slotMask) {
        if (!isValidCollectionSlotMask(slotMask)) {
            throw new IllegalArgumentException("collection slot mask out of range: " + slotMask);
        }
    }

    /** Fixed collection-slot kind: 0 BOSS_POTION, 1 BOSS_DISH, 2 BOSS_TOOL, 3 MASTERY_ITEM, 4 WEEKLY_DELIVERY. */
    public static String collectionEntryKind(int slot) {
        return switch (slot) {
            case 0 -> "BOSS_POTION";
            case 1 -> "BOSS_DISH";
            case 2 -> "BOSS_TOOL";
            case 3 -> "MASTERY_ITEM";
            case 4 -> "WEEKLY_DELIVERY";
            default -> throw new IllegalArgumentException("collection slot out of range: " + slot);
        };
    }

    public static int unlockedSlotCount(int slotMask) {
        requireSlotMask(slotMask);
        return Integer.bitCount(slotMask);
    }

    /**
     * Codex decoration mask derived from the unlocked-slot count for one job:
     * bit 0 (title) at 3+, bit 1 (badge) at 4+, bit 2 (life-mode particles) at 5.
     */
    public static int decorationMaskForSlotMask(int slotMask) {
        int unlocked = unlockedSlotCount(slotMask);
        int mask = 0;
        if (unlocked >= 3) {
            mask |= 0x01;
        }
        if (unlocked >= 4) {
            mask |= 0x02;
        }
        if (unlocked >= 5) {
            mask |= 0x04;
        }
        return mask;
    }

    /** True at the mastery milestones M1/M2/M5/M8/M10; false for any other {@code milestoneM}. */
    public static boolean milestoneUnlocked(int rank, int milestoneM) {
        requireRank(rank);
        return switch (milestoneM) {
            case 1, 2, 5, 8, 10 -> rank >= milestoneM;
            default -> false;
        };
    }
}
