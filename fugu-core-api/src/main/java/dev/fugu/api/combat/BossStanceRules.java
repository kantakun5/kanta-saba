package dev.fugu.api.combat;

/**
 * 共通体勢ゲージの既定定数（B-275 §2.2・変更不可な確定値）。
 *
 * <p>config 上書き値の保持は {@link BossStanceTuning} が担い、本クラスは既定値の正本の
 * 1 つとして参照される。ゲージ上限 {@link #GAUGE_MAX} は固定。</p>
 */
public final class BossStanceRules {

    /** ゲージ上限（固定）。 */
    public static final double GAUGE_MAX = 100.0;
    /** 通常攻撃／非弱点スキル命中での蓄積。 */
    public static final double GAIN_NORMAL = 2.0;
    /** 弱点属性命中での蓄積（{@link #GAIN_NORMAL} × {@link #WEAK_MULTIPLIER}）。 */
    public static final double GAIN_WEAK = 4.0;
    /** ジャスト回避での蓄積。 */
    public static final double GAIN_JUST_DODGE = 12.0;
    /** カウンター成功での蓄積。 */
    public static final double GAIN_COUNTER = 12.0;
    /** 破壊可能部位の破壊での蓄積。 */
    public static final double GAIN_PART_BREAK = 25.0;
    /** 崩し時間（ミリ秒）。 */
    public static final long BREAK_DURATION_MS = 3000L;
    /** 崩し中の被ダメージ倍率。 */
    public static final double BREAK_DAMAGE_MULTIPLIER = 1.5;
    /** 崩し終了後の再蓄積停止時間（ミリ秒）。 */
    public static final long LOCK_DURATION_MS = 20000L;
    /** 弱点蓄積の倍率（通常ヒット基本値 × 2）。 */
    public static final double WEAK_MULTIPLIER = 2.0;

    private BossStanceRules() {
    }
}
