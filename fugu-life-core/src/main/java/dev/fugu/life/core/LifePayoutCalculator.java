package dev.fugu.life.core;

import java.math.BigInteger;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.Objects;

/**
 * Integer-only coin math (spec 3.2.1-3.2.4): level/main BPS, count x unit price,
 * 60-second window segment decay with carry, work-XP carry, progressive tax,
 * Tokyo 02:00 business day, quest and milestone fixed rewards. All coin amounts
 * are {@code long minor} (1 C = 100 minor); no floating point is used for money.
 */
public final class LifePayoutCalculator {
    public static final int BPS_DENOMINATOR = 10_000;
    public static final int NON_MAIN_BPS = 10_000;
    public static final int MAIN_BPS = 12_000;
    /** Non-main work-XP multiplier (B-284): coin stays 10,000 bps, work XP is 50%. */
    public static final int NON_MAIN_XP_BPS = 5_000;
    /** 600 C in 10^-8 minor units. */
    public static final long DECAY_T1_SCALED = 6_000_000_000_000L;
    /** 1,000 C in 10^-8 minor units. */
    public static final long DECAY_T2_SCALED = 10_000_000_000_000L;
    public static final long PAYOUT_CARRY_MODULUS = 1_000_000_000_000L;
    /** 15,000 C in minor. */
    public static final long TAX_TIER1_LIMIT_MINOR = 1_500_000L;
    /** 50,000 C in minor. */
    public static final long TAX_TIER2_LIMIT_MINOR = 5_000_000L;
    public static final int TAX_RATE_MID_BPS = 500;
    public static final int TAX_RATE_HIGH_BPS = 1_000;
    public static final int TREASURY_SHARE_BPS = 5_000;

    /** Same-day second-or-later main switch fee: 1,000 C SINK. */
    public static final long PAID_MAIN_SWITCH_MINOR = 100_000L;

    public static final long QUEST_SLOT0_REWARD_MINOR = 100_000L;
    public static final long QUEST_SLOT1_REWARD_MINOR = 250_000L;
    public static final long QUEST_SLOT2_REWARD_MINOR = 400_000L;
    public static final long QUEST_BONUS_REWARD_MINOR = 250_000L;
    public static final long QUEST_SLOT0_REWARD_XP = 250L;
    public static final long QUEST_SLOT1_REWARD_XP = 600L;
    public static final long QUEST_SLOT2_REWARD_XP = 1_200L;
    public static final long QUEST_BONUS_REWARD_XP = 500L;

    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");
    private static final BigInteger T1 = BigInteger.valueOf(DECAY_T1_SCALED);
    private static final BigInteger T2 = BigInteger.valueOf(DECAY_T2_SCALED);
    private static final BigInteger CARRY_MODULUS = BigInteger.valueOf(PAYOUT_CARRY_MODULUS);

    private LifePayoutCalculator() {
    }

    public static int levelBps(int level) {
        LifeXpCurve.requireLevel(level);
        return 10_000 + (level - 1) * 120;
    }

    /** Coin multiplier: main +20%, non-main 100% (unchanged by B-284). */
    public static int mainBps(boolean isMain) {
        return isMain ? MAIN_BPS : NON_MAIN_BPS;
    }

    /** Work-XP multiplier (B-284): main +20%, non-main 50%. Quest fixed XP is not multiplied. */
    public static int xpBps(boolean isMain) {
        return isMain ? MAIN_BPS : NON_MAIN_XP_BPS;
    }

    /** Tokyo 02:00 business day of the instant (01:59:59.999 is the previous day). */
    public static LocalDate businessDay(Instant instant) {
        Objects.requireNonNull(instant, "instant");
        return instant.atZone(TOKYO).minusHours(2L).toLocalDate();
    }

    public static String dayKey(Instant instant) {
        return businessDay(instant).format(DateTimeFormatter.ISO_LOCAL_DATE);
    }

    /** Instant at which the given business day starts (02:00 Asia/Tokyo). */
    public static Instant businessDayStart(LocalDate businessDay) {
        Objects.requireNonNull(businessDay, "businessDay");
        return businessDay.atTime(2, 0).atZone(TOKYO).toInstant();
    }

    /** Next 02:00 rollover strictly after the business day containing {@code instant}. */
    public static Instant nextRollover(Instant instant) {
        return businessDayStart(businessDay(instant).plusDays(1L));
    }

    public static boolean isValidDayKey(String dayKey) {
        if (dayKey == null || dayKey.length() != 10) {
            return false;
        }
        if (dayKey.charAt(4) != '-' || dayKey.charAt(7) != '-') {
            return false;
        }
        for (int i = 0; i < 10; i++) {
            if (i == 4 || i == 7) {
                continue;
            }
            char c = dayKey.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        try {
            int y = Integer.parseInt(dayKey.substring(0, 4));
            int m = Integer.parseInt(dayKey.substring(5, 7));
            int d = Integer.parseInt(dayKey.substring(8, 10));
            LocalDate.of(y, m, d);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * ISO {@code YYYY-MM-DD} of the Monday of the week containing the business
     * day of {@code instant}; a new week starts at Monday 02:00 Asia/Tokyo
     * because the business-day boundary already rolls at 02:00.
     */
    public static String weekKey(Instant instant) {
        LocalDate monday = businessDay(instant)
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return monday.format(DateTimeFormatter.ISO_LOCAL_DATE);
    }

    /** True when {@code weekKey} is a real calendar date and a Monday. */
    public static boolean isValidWeekKey(String weekKey) {
        if (!isValidDayKey(weekKey)) {
            return false;
        }
        int y = Integer.parseInt(weekKey.substring(0, 4));
        int m = Integer.parseInt(weekKey.substring(5, 7));
        int d = Integer.parseInt(weekKey.substring(8, 10));
        return LocalDate.of(y, m, d).getDayOfWeek() == DayOfWeek.MONDAY;
    }

    public static long questRewardMinor(int slot) {
        return switch (slot) {
            case 0 -> QUEST_SLOT0_REWARD_MINOR;
            case 1 -> QUEST_SLOT1_REWARD_MINOR;
            case 2 -> QUEST_SLOT2_REWARD_MINOR;
            default -> throw new IllegalArgumentException("quest slot: " + slot);
        };
    }

    public static long questRewardXp(int slot) {
        return switch (slot) {
            case 0 -> QUEST_SLOT0_REWARD_XP;
            case 1 -> QUEST_SLOT1_REWARD_XP;
            case 2 -> QUEST_SLOT2_REWARD_XP;
            default -> throw new IllegalArgumentException("quest slot: " + slot);
        };
    }

    /** First-time milestone rewards in minor (spec 3.2.3); rejects other levels. */
    public static long milestoneRewardMinor(int level) {
        return switch (level) {
            case 10 -> 150_000L;
            case 25 -> 350_000L;
            case 40 -> 700_000L;
            case 60 -> 1_200_000L;
            case 80 -> 2_000_000L;
            case 100 -> 3_500_000L;
            default -> throw new IllegalArgumentException("milestone level: " + level);
        };
    }

    public static boolean isMilestoneLevel(int level) {
        return level == 10 || level == 25 || level == 40 || level == 60 || level == 80 || level == 100;
    }

    /** Lv60/80/100 milestone rewards are main-job only (B-284); never throws. */
    public static boolean isMainOnlyMilestoneLevel(int level) {
        return level == 60 || level == 80 || level == 100;
    }

    /**
     * Whether {@code level} is a milestone reward allowed for a job with the
     * given main status: non-milestone levels are never allowed, main-only
     * levels (60/80/100) require a main job, Lv10/25/40 allow every job.
     */
    public static boolean isMilestoneAllowedForJob(int level, boolean isMain) {
        if (!isMilestoneLevel(level)) {
            return false;
        }
        if (isMainOnlyMilestoneLevel(level)) {
            return isMain;
        }
        return true;
    }

    public record PayoutResult(long payoutMinor, long payoutCarryRem) {
    }

    public record WorkXpResult(long gainedXp, long xpCarryRem) {
    }

    public record WorkEventResult(long payoutMinor, long payoutCarryRem, long gainedXp, long xpCarryRem,
                                  long totalBaseMinor, long totalBaseXp) {
    }

    /**
     * Segment decay: the pre-multiplier amount {@code D} (scaled by 10^8) from
     * window head {@code windowBeforeScaled} is split over [0,T1] at 10000bps,
     * (T1,T2] at 5000bps, (T2,inf) at 2000bps, then
     * {@code (10000*x1 + 5000*x2 + 2000*x3 + carry) divmod 10^12}.
     */
    public static PayoutResult calculatePayout(long totalBaseMinor, int levelStart, boolean isMain,
                                                long windowBeforeScaled, long payoutCarryRem) {
        if (totalBaseMinor < 0L) {
            throw new IllegalArgumentException("totalBaseMinor");
        }
        if (windowBeforeScaled < 0L) {
            throw new IllegalArgumentException("windowBeforeScaled");
        }
        if (payoutCarryRem < 0L || payoutCarryRem >= PAYOUT_CARRY_MODULUS) {
            throw new IllegalArgumentException("payoutCarryRem");
        }
        BigInteger d = BigInteger.valueOf(totalBaseMinor)
                .multiply(BigInteger.valueOf(levelBps(levelStart)))
                .multiply(BigInteger.valueOf(mainBps(isMain)));
        BigInteger w = BigInteger.valueOf(windowBeforeScaled);
        BigInteger end = w.add(d);
        BigInteger x1 = segment(w, end, BigInteger.ZERO, T1);
        BigInteger x2 = segment(w, end, T1, T2);
        BigInteger x3 = end.subtract(w).subtract(x1).subtract(x2);
        BigInteger weighted = x1.multiply(BigInteger.valueOf(10_000L))
                .add(x2.multiply(BigInteger.valueOf(5_000L)))
                .add(x3.multiply(BigInteger.valueOf(2_000L)))
                .add(BigInteger.valueOf(payoutCarryRem));
        BigInteger[] qr = weighted.divideAndRemainder(CARRY_MODULUS);
        return new PayoutResult(qr[0].longValueExact(), qr[1].longValueExact());
    }

    private static BigInteger segment(BigInteger w, BigInteger end, BigInteger lo, BigInteger hi) {
        BigInteger from = w.max(lo);
        BigInteger to = end.min(hi);
        if (to.compareTo(from) <= 0) {
            return BigInteger.ZERO;
        }
        return to.subtract(from);
    }

    /** Work XP carry: {@code (totalBaseXp * xpBps + xpCarryRem) divmod 10000}. */
    public static WorkXpResult calculateWorkXp(long totalBaseXp, boolean isMain, long xpCarryRem) {
        if (totalBaseXp < 0L) {
            throw new IllegalArgumentException("totalBaseXp");
        }
        if (xpCarryRem < 0L || xpCarryRem > 9_999L) {
            throw new IllegalArgumentException("xpCarryRem");
        }
        long raw = Math.addExact(Math.multiplyExact(totalBaseXp, (long) xpBps(isMain)), xpCarryRem);
        return new WorkXpResult(raw / 10_000L, raw % 10_000L);
    }

    /**
     * One activity event at the snapshot {@code (lvStart, mainBps)} taken at
     * acceptance start. {@code count} must satisfy {@code 1 <= count <= maxCount}.
     */
    public static WorkEventResult calculateWorkEvent(long unitBaseMinor, long unitBaseXp, int count, int maxCount,
                                                      int levelStart, boolean isMain, long windowBeforeScaled,
                                                      long payoutCarryRem, long xpCarryRem) {
        if (unitBaseMinor < 0L || unitBaseXp < 0L) {
            throw new IllegalArgumentException("negative unit base");
        }
        if (maxCount < 1) {
            throw new IllegalArgumentException("maxCount");
        }
        if (count < 1 || count > maxCount) {
            throw new IllegalArgumentException("count out of range: " + count);
        }
        long totalBaseMinor = Math.multiplyExact(unitBaseMinor, (long) count);
        long totalBaseXp = Math.multiplyExact(unitBaseXp, (long) count);
        PayoutResult payout = calculatePayout(totalBaseMinor, levelStart, isMain, windowBeforeScaled, payoutCarryRem);
        WorkXpResult xp = calculateWorkXp(totalBaseXp, isMain, xpCarryRem);
        return new WorkEventResult(payout.payoutMinor(), payout.payoutCarryRem(),
                xp.gainedXp(), xp.xpCarryRem(), totalBaseMinor, totalBaseXp);
    }

    // ---- Progressive tax (spec 3.2.4 item 2, mirroring JobsBracketTax brackets) ----

    private static long floorBps(long amountMinor, int rateBps) {
        if (amountMinor <= 0L || rateBps <= 0) {
            return 0L;
        }
        return BigInteger.valueOf(amountMinor)
                .multiply(BigInteger.valueOf((long) rateBps))
                .divide(BigInteger.valueOf((long) BPS_DENOMINATOR))
                .longValueExact();
    }

    /** Cumulative marginal tax: 0% to 15,000C, 5% to 50,000C, 10% above; floor per bracket. */
    public static long cumulativeTaxMinor(long cumulativeGrossMinor) {
        if (cumulativeGrossMinor < 0L) {
            throw new IllegalArgumentException("cumulativeGrossMinor");
        }
        long tax = 0L;
        long midSlice = Math.min(cumulativeGrossMinor, TAX_TIER2_LIMIT_MINOR) - TAX_TIER1_LIMIT_MINOR;
        if (midSlice > 0L) {
            tax = Math.addExact(tax, floorBps(midSlice, TAX_RATE_MID_BPS));
        }
        long highSlice = cumulativeGrossMinor - TAX_TIER2_LIMIT_MINOR;
        if (highSlice > 0L) {
            tax = Math.addExact(tax, floorBps(highSlice, TAX_RATE_HIGH_BPS));
        }
        if (tax > cumulativeGrossMinor) {
            throw new IllegalArgumentException("tax exceeds gross");
        }
        return tax;
    }

    public static long taxOnPayoutMinor(long grossBeforeMinor, long payoutGrossMinor) {
        if (grossBeforeMinor < 0L || payoutGrossMinor < 0L) {
            throw new IllegalArgumentException("negative amount");
        }
        if (payoutGrossMinor == 0L) {
            return 0L;
        }
        long tax = Math.subtractExact(
                cumulativeTaxMinor(Math.addExact(grossBeforeMinor, payoutGrossMinor)),
                cumulativeTaxMinor(grossBeforeMinor));
        if (tax > payoutGrossMinor) {
            throw new IllegalArgumentException("tax exceeds payout");
        }
        return tax;
    }

    /** {@code floor(cumulativeTax * shareBps / 10000)}. */
    public static long treasuryMinor(long cumulativeTaxMinor, int shareBps) {
        if (cumulativeTaxMinor < 0L || shareBps < 0 || shareBps > BPS_DENOMINATOR) {
            throw new IllegalArgumentException("treasury args");
        }
        return floorBps(cumulativeTaxMinor, shareBps);
    }

    /** Cumulative-delta treasury allocation so repeated 1-minor taxes converge to the share. */
    public static long treasuryOnDeltaMinor(long cumulativeTaxBeforeMinor, long taxDeltaMinor, int shareBps) {
        if (cumulativeTaxBeforeMinor < 0L || taxDeltaMinor < 0L
                || shareBps < 0 || shareBps > BPS_DENOMINATOR) {
            throw new IllegalArgumentException("treasury delta args");
        }
        if (taxDeltaMinor == 0L) {
            return 0L;
        }
        return treasuryMinor(Math.addExact(cumulativeTaxBeforeMinor, taxDeltaMinor), shareBps)
                - treasuryMinor(cumulativeTaxBeforeMinor, shareBps);
    }

    /** Tax tier for PROFILE_HEADER: 0 = 0%, 1 = 5%, 2 = 10% by cumulative daily gross. */
    public static int taxTier(long cumulativeGrossMinor) {
        if (cumulativeGrossMinor < 0L) {
            throw new IllegalArgumentException("cumulativeGrossMinor");
        }
        if (cumulativeGrossMinor <= TAX_TIER1_LIMIT_MINOR) {
            return 0;
        }
        if (cumulativeGrossMinor <= TAX_TIER2_LIMIT_MINOR) {
            return 1;
        }
        return 2;
    }

    public record TaxBreakdown(long grossMinor, long netMinor, long taxDeltaMinor,
                               long treasuryMinor, long burnMinor) {
        public TaxBreakdown {
            if (grossMinor < 0L || netMinor < 0L || taxDeltaMinor < 0L || treasuryMinor < 0L || burnMinor < 0L) {
                throw new IllegalArgumentException("negative tax breakdown");
            }
            if (grossMinor != Math.addExact(Math.addExact(netMinor, treasuryMinor), burnMinor)
                    || taxDeltaMinor != Math.addExact(treasuryMinor, burnMinor)) {
                throw new IllegalArgumentException("gross must equal net + treasury + burn");
            }
        }

        public boolean isZeroNet() {
            return netMinor == 0L && taxDeltaMinor > 0L;
        }
    }

    /** Splits one gross payout using cumulative tax and cumulative treasury deltas (50% treasury). */
    public static TaxBreakdown applyTax(long grossBeforeMinor, long payoutGrossMinor) {
        if (grossBeforeMinor < 0L || payoutGrossMinor < 0L) {
            throw new IllegalArgumentException("negative amount");
        }
        long taxBefore = cumulativeTaxMinor(grossBeforeMinor);
        long taxDelta = taxOnPayoutMinor(grossBeforeMinor, payoutGrossMinor);
        long treasury = treasuryOnDeltaMinor(taxBefore, taxDelta, TREASURY_SHARE_BPS);
        long burn = Math.subtractExact(taxDelta, treasury);
        long net = Math.subtractExact(payoutGrossMinor, taxDelta);
        return new TaxBreakdown(payoutGrossMinor, net, taxDelta, treasury, burn);
    }
}
