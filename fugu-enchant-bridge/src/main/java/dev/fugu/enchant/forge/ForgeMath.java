package dev.fugu.enchant.forge;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.Locale;
import java.util.SplittableRandom;

/**
 * Pure-Java deterministic math for Enchant Forge (B-202):
 * - Diminishing level fusion (normal +50% of min, great +75% of min, cap 2048)
 * - Level-tiered base success rates + multi-enchant penalty (-8% each after 1st) + Smithing bonus
 * - Progressive high-Lv coin sink curve + XP levels
 * - 4-tier outcomes (GREAT_SUCCESS / SUCCESS / FAIL / CRIT_FAIL) + curse transfer risk
 * - Deterministic AION 2-style 1-bar tug-of-war 5-strike timeline with comeback drama
 */
public final class ForgeMath {
    public static final int MAX_ENCHANT_LEVEL = 2048;
    public static final double MIN_SUCCESS_PCT = 5.0;
    public static final double MAX_SUCCESS_PCT = 98.0;
    public static final double MULTI_PENALTY_PER_EXTRA_PCT = 8.0;
    public static final double BASE_GREAT_WITHIN_SUCCESS_PCT = 10.0;
    public static final double MAX_GREAT_WITHIN_SUCCESS_PCT = 25.0;
    public static final double BASE_CRIT_FAIL_WITHIN_FAIL_PCT = 15.0;
    public static final double MIN_CRIT_FAIL_WITHIN_FAIL_PCT = 7.0;
    public static final int FAIL_DURABILITY_LOSS_PCT = 25;
    public static final double CRIT_FAIL_LEVEL_DROP_RATIO = 0.10;

    public static final double CURSE_RISK_GREAT_PCT = 0.0;
    public static final double CURSE_RISK_SUCCESS_PCT = 20.0;
    public static final double CURSE_RISK_FAIL_PCT = 40.0;
    public static final double CURSE_RISK_CRIT_FAIL_PCT = 65.0;

    public static final int FORGE_DURATION_MS = 3800;
    public static final int[] STRIKE_TIMES_MS = {420, 1020, 1620, 2240, 3250};

    public enum Outcome {
        GREAT_SUCCESS,
        SUCCESS,
        FAIL,
        CRIT_FAIL;

        public boolean isWin() {
            return this == GREAT_SUCCESS || this == SUCCESS;
        }
    }

    public record TugTimeline(String dramaPattern, int[] strikeTimesMs, int[] tugPositions) {
        public int[] strikeTimesCopy() {
            return strikeTimesMs.clone();
        }

        public int[] tugPositionsCopy() {
            return tugPositions.clone();
        }
    }

    private ForgeMath() {}

    /**
     * Computes merged level (cap 2048):
     * - Same enchant fusion ({@code baseLv > 0}): {@code max + max(1, floor(min * 0.50))} normal, {@code * 0.75} great.
     * - Pure transfer ({@code baseLv == 0}): {@code matLv} normal, {@code max(matLv + 1, ceil(matLv * 1.10))} great.
     */
    public static int computeMergeLevel(int baseLv, int matLv, boolean greatSuccess) {
        int safeBase = Math.max(0, Math.min(MAX_ENCHANT_LEVEL, baseLv));
        int safeMat = Math.max(1, Math.min(MAX_ENCHANT_LEVEL, matLv));
        if (safeBase <= 0) {
            if (!greatSuccess) {
                return safeMat;
            }
            int boosted = Math.max(safeMat + 1, (int) Math.ceil(safeMat * 1.10));
            return Math.min(MAX_ENCHANT_LEVEL, boosted);
        }
        int hi = Math.max(safeBase, safeMat);
        int lo = Math.min(safeBase, safeMat);
        double coeff = greatSuccess ? 0.75 : 0.50;
        int gain = Math.max(1, (int) Math.floor(lo * coeff));
        return Math.min(MAX_ENCHANT_LEVEL, hi + gain);
    }

    public static double baseSuccessRatePct(int maxTargetLevel) {
        int lv = Math.max(1, maxTargetLevel);
        if (lv <= 10) {
            return 95.0;
        }
        if (lv <= 50) {
            return 85.0;
        }
        if (lv <= 255) {
            return 70.0;
        }
        if (lv <= 512) {
            return 55.0;
        }
        if (lv <= 1024) {
            return 40.0;
        }
        return 25.0;
    }

    public static double multiEnchantPenaltyPct(int selectedCount) {
        return Math.max(0, selectedCount - 1) * MULTI_PENALTY_PER_EXTRA_PCT;
    }

    public static double clampSmithingSuccessBonus(double rawBonusPct) {
        if (!Double.isFinite(rawBonusPct)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(30.0, rawBonusPct));
    }

    public static double clampSmithingGreatBonus(double rawBonusPct) {
        if (!Double.isFinite(rawBonusPct)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(15.0, rawBonusPct));
    }

    public static double clampSmithingCritFailReduction(double rawReductionPct) {
        if (!Double.isFinite(rawReductionPct)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(8.0, rawReductionPct));
    }

    public static double clampCurseResistFactor(double rawFactor) {
        if (!Double.isFinite(rawFactor)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(0.50, rawFactor));
    }

    public static double finalSuccessRatePct(
            int maxTargetLevel, int selectedCount, double smithingSuccessBonusPct) {
        double base = baseSuccessRatePct(maxTargetLevel);
        double penalty = multiEnchantPenaltyPct(selectedCount);
        double bonus = clampSmithingSuccessBonus(smithingSuccessBonusPct);
        return Math.max(MIN_SUCCESS_PCT, Math.min(MAX_SUCCESS_PCT, base - penalty + bonus));
    }

    public static double greatSuccessWithinSuccessPct(double smithingGreatBonusPct) {
        return Math.max(
                BASE_GREAT_WITHIN_SUCCESS_PCT,
                Math.min(
                        MAX_GREAT_WITHIN_SUCCESS_PCT,
                        BASE_GREAT_WITHIN_SUCCESS_PCT + clampSmithingGreatBonus(smithingGreatBonusPct)));
    }

    public static double critFailWithinFailPct(double smithingCritFailReductionPct) {
        return Math.max(
                MIN_CRIT_FAIL_WITHIN_FAIL_PCT,
                Math.min(
                        BASE_CRIT_FAIL_WITHIN_FAIL_PCT,
                        BASE_CRIT_FAIL_WITHIN_FAIL_PCT
                                - clampSmithingCritFailReduction(smithingCritFailReductionPct)));
    }

    public static double curseRiskPct(Outcome outcome, double smithingCurseResistFactor) {
        double base =
                switch (outcome) {
                    case GREAT_SUCCESS -> CURSE_RISK_GREAT_PCT;
                    case SUCCESS -> CURSE_RISK_SUCCESS_PCT;
                    case FAIL -> CURSE_RISK_FAIL_PCT;
                    case CRIT_FAIL -> CURSE_RISK_CRIT_FAIL_PCT;
                };
        double resist = clampCurseResistFactor(smithingCurseResistFactor);
        return Math.max(0.0, base * (1.0 - resist));
    }

    /**
     * Progressive high-level coin sink curve:
     * {@code major = round(500 + lv * 18 + lv^1.35 * 1.4)}.
     */
    public static long singleEnchantCostMajor(int previewNormalLevel) {
        int lv = Math.max(1, Math.min(MAX_ENCHANT_LEVEL, previewNormalLevel));
        double major = 500.0 + (lv * 18.0) + (Math.pow(lv, 1.35) * 1.4);
        return Math.max(500L, Math.round(major));
    }

    public static long singleEnchantCostMinor(int previewNormalLevel, int currencyScale) {
        long major = singleEnchantCostMajor(previewNormalLevel);
        int scale = Math.max(0, Math.min(4, currencyScale));
        long factor = 1L;
        for (int i = 0; i < scale; i++) {
            factor *= 10L;
        }
        return Math.multiplyExact(major, factor);
    }

    public static int requiredXpLevels(int maxTargetLevel) {
        int lv = Math.max(1, maxTargetLevel);
        if (lv <= 5) {
            return 5;
        }
        if (lv <= 10) {
            return 6;
        }
        if (lv <= 50) {
            return 10;
        }
        if (lv <= 100) {
            return 14;
        }
        if (lv <= 255) {
            return 18;
        }
        if (lv <= 500) {
            return 24;
        }
        if (lv <= 1000) {
            return 30;
        }
        return 35;
    }

    /** Only Fortune and Silk Touch are mutually exclusive; all other enchants can coexist. */
    public static boolean isExclusiveConflict(String enchantKeyA, String enchantKeyB) {
        String a = EnchantBridgeContract.normalizeEnchantKey(enchantKeyA);
        String b = EnchantBridgeContract.normalizeEnchantKey(enchantKeyB);
        if (a == null || b == null) {
            return false;
        }
        return ("fortune".equals(a) && "silk_touch".equals(b))
                || ("silk_touch".equals(a) && "fortune".equals(b));
    }

    public static boolean isCurseKey(String enchantKey) {
        String norm = EnchantBridgeContract.normalizeEnchantKey(enchantKey);
        return EnchantBridgeContract.BINDING_CURSE_KEY.equals(norm)
                || EnchantBridgeContract.VANISHING_CURSE_KEY.equals(norm);
    }

    /** Critical-fail level degradation: -10% (min -1), never drops below Lv1. */
    public static int computeCritFailDegradedLevel(int currentLevel) {
        int cur = Math.max(1, currentLevel);
        if (cur <= 1) {
            return 1;
        }
        int drop = Math.max(1, (int) Math.floor(cur * CRIT_FAIL_LEVEL_DROP_RATIO));
        return Math.max(1, cur - drop);
    }

    /** Standard/crit fail durability wear: +25% max damage, always leaves at least 1 durability. */
    public static int computeFailDurabilityDamage(int maxDurability, int currentDamage) {
        int max = Math.max(1, maxDurability);
        int cur = Math.max(0, Math.min(max - 1, currentDamage));
        long wear = Math.max(1L, (long) Math.ceil(max * (FAIL_DURABILITY_LOSS_PCT / 100.0)));
        return (int) Math.min((long) max - 1L, (long) cur + wear);
    }

    public static Outcome rollOutcome(
            double finalSuccessPct,
            double greatWithinSuccessPct,
            double critFailWithinFailPct,
            double roll0To100,
            double subRoll0To100) {
        if (roll0To100 < finalSuccessPct) {
            return subRoll0To100 < greatWithinSuccessPct ? Outcome.GREAT_SUCCESS : Outcome.SUCCESS;
        }
        return subRoll0To100 < critFailWithinFailPct ? Outcome.CRIT_FAIL : Outcome.FAIL;
    }

    /**
     * Generates a dramatic 5-strike AION 2-style 1-bar tug-of-war timeline matching the
     * server-authoritative {@code outcome}.
     */
    public static TugTimeline buildTugTimeline(Outcome outcome, long seed) {
        SplittableRandom rng = new SplittableRandom(seed);
        int[] strikes = STRIKE_TIMES_MS.clone();
        if (outcome.isWin()) {
            int style = rng.nextInt(100);
            if (style < 42 || (outcome == Outcome.GREAT_SUCCESS && style < 60)) {
                // Dramatic comeback win: pushed deep into red zone at strike 4, then explodes to 100!
                int p1 = 55 + rng.nextInt(10); // 55..64
                int p2 = 38 + rng.nextInt(10); // 38..47
                int p3 = 22 + rng.nextInt(10); // 22..31
                int p4 = 10 + rng.nextInt(9);  // 10..18 (danger cracks!)
                return new TugTimeline("COMEBACK_WIN", strikes, new int[] {50, p1, p2, p3, p4, 100});
            } else if (style < 78) {
                // Back-and-forth seesaw struggle
                int p1 = 62 + rng.nextInt(9);
                int p2 = 36 + rng.nextInt(10);
                int p3 = 68 + rng.nextInt(10);
                int p4 = 42 + rng.nextInt(11);
                return new TugTimeline("BACK_AND_FORTH", strikes, new int[] {50, p1, p2, p3, p4, 100});
            } else {
                // Steady smithing dominance
                int p1 = 60 + rng.nextInt(8);
                int p2 = 70 + rng.nextInt(8);
                int p3 = 62 + rng.nextInt(8);
                int p4 = 78 + rng.nextInt(9);
                return new TugTimeline("STEADY", strikes, new int[] {50, p1, p2, p3, p4, 100});
            }
        } else {
            int style = rng.nextInt(100);
            if (style < 40) {
                // Heartbreak fakeout: looks close to winning at strike 4, then shatters to 0!
                int p1 = 44 + rng.nextInt(10);
                int p2 = 62 + rng.nextInt(10);
                int p3 = 72 + rng.nextInt(10);
                int p4 = 80 + rng.nextInt(9); // 80..88 (so close!)
                return new TugTimeline("HEARTBREAK_FAIL", strikes, new int[] {50, p1, p2, p3, p4, 0});
            } else if (style < 78) {
                int p1 = 38 + rng.nextInt(10);
                int p2 = 58 + rng.nextInt(10);
                int p3 = 30 + rng.nextInt(10);
                int p4 = 52 + rng.nextInt(10);
                return new TugTimeline("BACK_AND_FORTH", strikes, new int[] {50, p1, p2, p3, p4, 0});
            } else {
                int p1 = 40 + rng.nextInt(8);
                int p2 = 30 + rng.nextInt(8);
                int p3 = 36 + rng.nextInt(8);
                int p4 = 18 + rng.nextInt(9);
                return new TugTimeline("STEADY", strikes, new int[] {50, p1, p2, p3, p4, 0});
            }
        }
    }

    public static String formatCoinsJa(long minor, int scale) {
        long safe = Math.max(0L, minor);
        int s = Math.max(0, Math.min(4, scale));
        if (s == 0) {
            return String.format(Locale.US, "%,dC", safe);
        }
        long divisor = 1L;
        for (int i = 0; i < s; i++) {
            divisor *= 10L;
        }
        long whole = safe / divisor;
        long frac = safe % divisor;
        if (frac == 0L) {
            return String.format(Locale.US, "%,dC", whole);
        }
        return String.format(Locale.US, "%,d.%0" + s + "dC", whole, frac);
    }
}
