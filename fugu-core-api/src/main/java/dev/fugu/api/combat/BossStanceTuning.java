package dev.fugu.api.combat;

/**
 * 共通体勢ゲージの不変チューニング（B-275 §2.2・config 上書き用）。
 *
 * <p>不正値は既定へクランプする（正本コンストラクタでも {@link #of} でも同じ規則）。
 * 範囲は次のとおり。</p>
 * <ul>
 *   <li>蓄積量（gain 系）: 有限かつ 0 以上。0 は「蓄積なし」として有効。
 *       NaN/無限/負値は既定値へ、100 超は 100 へクランプ。</li>
 *   <li>{@code breakDurationMs}: 1..60_000。1 未満（0 以下含む）は既定 3_000 へ、
 *       上限超は 60_000 へクランプ。</li>
 *   <li>{@code lockDurationMs}: 1..600_000。1 未満は既定 20_000 へ、上限超は
 *       600_000 へクランプ。</li>
 *   <li>{@code breakDamageMultiplier}: 0.1..10.0。NaN/無限/0 以下は既定 1.5 へ、
 *       0.1 未満の正値と 10.0 超は範囲端へクランプ。</li>
 * </ul>
 * <p>ゲージ上限 100 は {@link BossStanceRules#GAUGE_MAX} で固定され、本 record には含まれない。</p>
 *
 * @param gainNormal 通常ヒット蓄積
 * @param gainWeak 弱点ヒット蓄積（総量）
 * @param gainJustDodge ジャスト回避蓄積
 * @param gainCounter カウンター蓄積
 * @param gainPartBreak 部位破壊蓄積
 * @param breakDurationMs 崩し時間（ミリ秒）
 * @param breakDamageMultiplier 崩し中の被ダメ倍率
 * @param lockDurationMs 崩し後の再蓄積停止時間（ミリ秒）
 */
public record BossStanceTuning(
        double gainNormal,
        double gainWeak,
        double gainJustDodge,
        double gainCounter,
        double gainPartBreak,
        long breakDurationMs,
        double breakDamageMultiplier,
        long lockDurationMs) {

    /** 蓄積量の上限。 */
    public static final double MAX_GAIN = 100.0;
    /** 崩し時間の上限（ミリ秒）。 */
    public static final long MAX_BREAK_DURATION_MS = 60_000L;
    /** ロック時間の上限（ミリ秒）。 */
    public static final long MAX_LOCK_DURATION_MS = 600_000L;
    /** 崩し倍率の下限。 */
    public static final double MIN_BREAK_DAMAGE_MULTIPLIER = 0.1;
    /** 崩し倍率の上限。 */
    public static final double MAX_BREAK_DAMAGE_MULTIPLIER = 10.0;

    public BossStanceTuning {
        gainNormal = clampGain(gainNormal, BossStanceRules.GAIN_NORMAL);
        gainWeak = clampGain(gainWeak, BossStanceRules.GAIN_WEAK);
        gainJustDodge = clampGain(gainJustDodge, BossStanceRules.GAIN_JUST_DODGE);
        gainCounter = clampGain(gainCounter, BossStanceRules.GAIN_COUNTER);
        gainPartBreak = clampGain(gainPartBreak, BossStanceRules.GAIN_PART_BREAK);
        breakDurationMs = clampDuration(
                breakDurationMs, BossStanceRules.BREAK_DURATION_MS, MAX_BREAK_DURATION_MS);
        breakDamageMultiplier = clampMultiplier(breakDamageMultiplier);
        lockDurationMs = clampDuration(
                lockDurationMs, BossStanceRules.LOCK_DURATION_MS, MAX_LOCK_DURATION_MS);
    }

    /** 既定チューニング（{@link BossStanceRules} の確定値）。 */
    public static BossStanceTuning defaults() {
        return new BossStanceTuning(
                BossStanceRules.GAIN_NORMAL,
                BossStanceRules.GAIN_WEAK,
                BossStanceRules.GAIN_JUST_DODGE,
                BossStanceRules.GAIN_COUNTER,
                BossStanceRules.GAIN_PART_BREAK,
                BossStanceRules.BREAK_DURATION_MS,
                BossStanceRules.BREAK_DAMAGE_MULTIPLIER,
                BossStanceRules.LOCK_DURATION_MS);
    }

    /**
     * config 上書き用ファクトリ。不正値は既定へクランプされる
     * （{@link #BossStanceTuning} の正本コンストラクタと同じ規則）。
     */
    public static BossStanceTuning of(
            double gainNormal,
            double gainWeak,
            double gainJustDodge,
            double gainCounter,
            double gainPartBreak,
            long breakDurationMs,
            double breakDamageMultiplier,
            long lockDurationMs) {
        return new BossStanceTuning(
                gainNormal, gainWeak, gainJustDodge, gainCounter, gainPartBreak,
                breakDurationMs, breakDamageMultiplier, lockDurationMs);
    }

    private static double clampGain(double value, double fallback) {
        if (!Double.isFinite(value) || value < 0.0) {
            return fallback;
        }
        return Math.min(value, MAX_GAIN);
    }

    private static long clampDuration(long value, long fallback, long max) {
        if (value < 1L) {
            return fallback;
        }
        return Math.min(value, max);
    }

    private static double clampMultiplier(double value) {
        if (!Double.isFinite(value) || value <= 0.0) {
            return BossStanceRules.BREAK_DAMAGE_MULTIPLIER;
        }
        if (value < MIN_BREAK_DAMAGE_MULTIPLIER) {
            return MIN_BREAK_DAMAGE_MULTIPLIER;
        }
        return Math.min(value, MAX_BREAK_DAMAGE_MULTIPLIER);
    }
}
