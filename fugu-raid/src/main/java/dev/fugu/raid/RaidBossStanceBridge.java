package dev.fugu.raid;

import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossStanceTracker;
import dev.fugu.api.combat.BossStanceTracker.GainResult;
import dev.fugu.api.combat.BossStanceTuning;
import dev.fugu.api.combat.BossStanceView;

/**
 * レイドボスの共通体勢ゲージ（B-275 §2.2・§2.3・§2.5）をまとめる純 Java ブリッジ。
 *
 * <p>共通状態機械 {@link BossStanceTracker} の薄い委譲に、レイド固有深化の純 Java
 * ヘルパ（ウォーデンの鉄壁シールド／アーク・リッチの詠唱中断累積／ヴォイドの反撃窓）を
 * 保持する。時刻は単調ミリ秒を引数で受け取り、Bukkit 非依存で単体テスト可能である。</p>
 *
 * <p>既存ブレイク窓との優先（§2.3）は呼び出し側が既存窓の有効性を判定して
 * {@link #setExternalBreakWindow(boolean, long)} へ同期する。凍結中の部位破壊
 * （柱破壊 +25）はコア側の追補によりゲージへ加算され、凍結解除後の最初の有効蓄積で
 * 遅延発動する。</p>
 */
public final class RaidBossStanceBridge {

    private final BossStanceTracker tracker;
    private final RaidWardenShield wardenShield = new RaidWardenShield();
    private final RaidArchLichCastTracker lichCast = new RaidArchLichCastTracker();
    private final RaidVoidPunishTracker voidPunish = new RaidVoidPunishTracker();

    public RaidBossStanceBridge() {
        this(BossStanceTuning.defaults());
    }

    public RaidBossStanceBridge(BossStanceTuning tuning) {
        this.tracker = new BossStanceTracker(tuning);
    }

    /** ボス出現／リセット時に全状態を初期化する（時刻は単調ミリ秒）。 */
    public void reset(long nowMs) {
        tracker.reset(nowMs);
        wardenShield.reset(nowMs);
        lichCast.endCast();
        voidPunish.clear();
    }

    /** 既存ブレイク窓／シールドブレイクなど外部凍結の同期（§2.3）。 */
    public void setExternalBreakWindow(boolean active, long nowMs) {
        tracker.setExternalBreakWindow(active, nowMs);
    }

    /** 外部凍結中か。 */
    public boolean isExternalBreakWindow() {
        return tracker.isExternalBreakWindow();
    }

    /** ヒット蓄積（{@code multiplier} は固有深化の ×2 等）。 */
    public GainResult applyHit(boolean weaknessHit, double multiplier, long nowMs) {
        return tracker.applyHit(weaknessHit, multiplier, nowMs);
    }

    /** ジャスト回避蓄積（+12 既定）。 */
    public GainResult applyJustDodge(long nowMs) {
        return tracker.applyJustDodge(nowMs);
    }

    /** カウンター蓄積（+12 既定）。 */
    public GainResult applyCounter(long nowMs) {
        return tracker.applyCounter(nowMs);
    }

    /**
     * 部位破壊蓄積（柱破壊 +25 既定）。既存窓凍結中もコア追補によりゲージへ加算され、
     * 崩しは発動せず、凍結解除後の最初の有効蓄積で遅延発動する。
     */
    public GainResult applyPartBreak(long nowMs) {
        return tracker.applyPartBreak(nowMs);
    }

    /** 期限遷移（崩し終了→ロック等）を進める。 */
    public void tick(long nowMs) {
        tracker.tick(nowMs);
    }

    /** 崩し中か（現在時刻で判定）。 */
    public boolean isBroken(long nowMs) {
        return tracker.isBroken(nowMs);
    }

    /** ロック中か（現在時刻で判定）。 */
    public boolean isLocked(long nowMs) {
        return tracker.isLocked(nowMs);
    }

    /** 共通崩し中の被ダメ倍率（崩し中でなければ 1.0）。 */
    public double damageMultiplier(long nowMs) {
        return tracker.damageMultiplier(nowMs);
    }

    /** 現在時刻での進捗（0..100）。 */
    public double progress(long nowMs) {
        return tracker.progress(nowMs);
    }

    /** 直近更新時点のゲージ値（0..100）。 */
    public double gauge() {
        return tracker.gauge();
    }

    /** 公開用スナップショットを生成する。 */
    public BossStanceView snapshot(
            String bossId, BossElement weakness, long nowMs, long nowNanos) {
        return tracker.snapshot(bossId, weakness, false, nowMs, nowNanos);
    }

    /** 保持する共通トラッカー（テスト・診断用）。 */
    public BossStanceTracker tracker() {
        return tracker;
    }

    /** アイアン・ウォーデンの鉄壁シールド状態機械。 */
    public RaidWardenShield wardenShield() {
        return wardenShield;
    }

    /** アーク・リッチの詠唱中断累積トラッカー。 */
    public RaidArchLichCastTracker lichCast() {
        return lichCast;
    }

    /** ヴォイド・ソヴリンの反撃窓トラッカー。 */
    public RaidVoidPunishTracker voidPunish() {
        return voidPunish;
    }

    /**
     * 共通崩し倍率の適用可否（§2.2・§2.3・§3.3-6）。既存倍率がちょうど 1.0 の通常時
     * かつ共通崩し倍率が 1.0 超のときのみ共通倍率を返し、それ以外は既存倍率をそのまま
     * 返す（0.50 / 1.35 / 1.40 / 1.45 などの既存倍率へは乗算しない）。
     */
    public static double resolveCommonStanceMultiplier(
            double existingMultiplier, double stanceMultiplier) {
        if (existingMultiplier == 1.0 && stanceMultiplier > 1.0) {
            return stanceMultiplier;
        }
        return existingMultiplier;
    }

    /**
     * シールドブレイク倍率の適用可否（§2.5 ウォーデン）。既存倍率がちょうど 1.0 の
     * ときのみ固定 1.5 倍を返し、それ以外は既存倍率をそのまま返す。
     */
    public static double resolveShieldBreakMultiplier(
            double existingMultiplier, boolean shieldBreakActive) {
        if (existingMultiplier == 1.0 && shieldBreakActive) {
            return RaidWardenShield.SHIELD_BREAK_DAMAGE_MULTIPLIER;
        }
        return existingMultiplier;
    }

    /**
     * レイド被ダメ倍率の最終解決（優先順位: 既存倍率 ＞ シールドブレイク ＞ 共通崩し）。
     * 既存倍率が 1.0 でなければ共通・シールドのいずれも適用せず、既存倍率のみを返す。
     * シールドブレイク中は共通トラッカーを外部凍結するため重複せず、固定 1.5 倍を優先する。
     */
    public static double resolveBossDamageMultiplier(
            double existingMultiplier, double stanceMultiplier, boolean shieldBreakActive) {
        if (existingMultiplier != 1.0) {
            return existingMultiplier;
        }
        if (shieldBreakActive) {
            return RaidWardenShield.SHIELD_BREAK_DAMAGE_MULTIPLIER;
        }
        return resolveCommonStanceMultiplier(existingMultiplier, stanceMultiplier);
    }
}
