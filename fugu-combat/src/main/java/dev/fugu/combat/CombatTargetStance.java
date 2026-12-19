package dev.fugu.combat;

import dev.fugu.api.combat.BossStanceView;

/**
 * {@link BossStanceView} から {@code CombatProtocolCodec.TargetSnapshot} の体勢任意フィールドへ
 * 写像するための正規化済み値（B-275 §2.6）。
 *
 * <p>残り時間は単調ナノ秒基準の {@code nowNanos}（{@code System.nanoTime()}）から算出する。
 * {@code CombatTargetTracker} のミリ秒壁時計とは混同しないこと。</p>
 */
public final class CombatTargetStance {

    /** {@code stanceMax} の上限（§2.6 の正規化範囲）。 */
    public static final double MAX_STANCE_MAX = 1000.0;

    private CombatTargetStance() {}

    /**
     * 体勢任意フィールド群。
     *
     * @param weakness 弱点コード（不明は空文字）
     * @param stance 現在ゲージ（0..{@code stanceMax}）
     * @param stanceMax ゲージ上限（0 または有限正値。0..{@link #MAX_STANCE_MAX}）
     * @param stanceBroken 崩し中か
     * @param staggerRemainMs 崩し残り時間（ミリ秒。0 以上）
     * @param stanceLockedMs ロック残り時間（ミリ秒。0 以上）
     */
    public record Fields(
            String weakness,
            double stance,
            double stanceMax,
            boolean stanceBroken,
            long staggerRemainMs,
            long stanceLockedMs) {}

    /**
     * ビューを写像する。view が null の場合は null。
     *
     * @param view 体勢ビュー（null 可）
     * @param nowNanos 現在の単調ナノ秒（{@code System.nanoTime()} 基準）
     */
    public static Fields from(BossStanceView view, long nowNanos) {
        if (view == null) {
            return null;
        }
        double stanceMax = sanitizeStanceMax(view.maxProgress());
        double stance = sanitizeStance(view.progress(), stanceMax);
        String weakness = view.weakness() == null ? "" : view.weakness().id();
        long staggerRemainMs = Math.max(0L, view.remainingBrokenMs(nowNanos));
        long stanceLockedMs = Math.max(0L, view.remainingLockMs(nowNanos));
        return new Fields(weakness, stance, stanceMax, view.broken(), staggerRemainMs, stanceLockedMs);
    }

    /** 上限を正規化する: 有限正値のみ有効で 0..{@link #MAX_STANCE_MAX} へクランプ、それ以外は 0。 */
    public static double sanitizeStanceMax(double stanceMax) {
        if (!Double.isFinite(stanceMax) || stanceMax <= 0.0) {
            return 0.0;
        }
        return Math.min(stanceMax, MAX_STANCE_MAX);
    }

    /** ゲージ値を 0..{@code stanceMax} へ正規化する。 */
    public static double sanitizeStance(double stance, double stanceMax) {
        double max = sanitizeStanceMax(stanceMax);
        if (!Double.isFinite(stance) || stance <= 0.0 || max <= 0.0) {
            return 0.0;
        }
        return Math.min(stance, max);
    }
}
