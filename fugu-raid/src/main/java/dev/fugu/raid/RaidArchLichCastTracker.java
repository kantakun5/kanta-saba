package dev.fugu.raid;

/**
 * アーク・リッチの呪縛詠唱中断判定の純 Java ヘルパ（B-275 §2.5）。
 *
 * <p>詠唱開始時に {@link #beginCast(double)} で累積を 0 へ戻し、プレイヤー由来の有効
 * ダメージを {@link #addDamage(double)} で加算する。累積が最大 HP の 8% 以上に
 * 到達した時点で中断成立（{@code true}）を返す。詠唱終了時は {@link #endCast()} で
 * 状態を破棄する。</p>
 *
 * <p>スレッド安全ではない（呼び出し側が直列化する）。</p>
 */
public final class RaidArchLichCastTracker {

    /** 中断に必要な累積ダメージ率（最大 HP 比）。 */
    public static final double INTERRUPT_FRACTION = 0.08;

    private boolean active;
    private double maxHp;
    private double accumulated;

    /** 詠唱開始。最大 HP が不正な場合は中断不可（{@link #addDamage} は常時 false）になる。 */
    public void beginCast(double maxHp) {
        this.active = true;
        this.maxHp = Double.isFinite(maxHp) && maxHp > 0.0 ? maxHp : 0.0;
        this.accumulated = 0.0;
    }

    /**
     * 有効ダメージを加算し、中断条件（最大 HP の 8% 以上）を満たしたら {@code true} を返す。
     * 詠唱中でない・不正な加算量・最大 HP 不正の場合は {@code false}。
     */
    public boolean addDamage(double damage) {
        if (!active || maxHp <= 0.0 || !Double.isFinite(damage) || damage <= 0.0) {
            return false;
        }
        accumulated += damage;
        return accumulated >= threshold();
    }

    /** 詠唱終了（解決・取消・中断のいずれでも破棄する）。 */
    public void endCast() {
        active = false;
        maxHp = 0.0;
        accumulated = 0.0;
    }

    /** 詠唱中か。 */
    public boolean isActive() {
        return active;
    }

    /** 現在の累積ダメージ。 */
    public double accumulated() {
        return accumulated;
    }

    /** 中断に必要な累積ダメージ（最大 HP × 8%）。最大 HP 不正時は 0。 */
    public double threshold() {
        return maxHp * INTERRUPT_FRACTION;
    }
}
