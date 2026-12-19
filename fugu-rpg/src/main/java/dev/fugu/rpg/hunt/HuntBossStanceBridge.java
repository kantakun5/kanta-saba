package dev.fugu.rpg.hunt;

import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossStanceTracker;
import dev.fugu.api.combat.BossStanceTuning;
import dev.fugu.api.combat.BossStanceView;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * ハント非 Ashvald ボス向けの共通体勢ブリッジ（純 Java）。
 *
 * <p>{@link BossStanceTracker} を所有し、単調クロック（ミリ秒/ナノ秒）で判定する。
 * 壁時計の {@code nowMs} は渡さないこと。ニッキルム固有のビーム/帯電状態もここで保持する。
 * Ashvald には共通蓄積を付与しない（呼び出し側で使用しない／可視化専用ビューは
 * {@link HuntStanceMath#ashvaldView} を使う）。
 */
public final class HuntBossStanceBridge {

    /** ニッキルム帯電中に雷属性ヒットが入った時の追加蓄積（1 帯電期間につき 1 回）。 */
    public static final double NIKILLUM_CHARGED_BONUS = 4.0d;

    private BossStanceTracker tracker;
    private final String bossId;
    private final BossElement weakness;
    private LongSupplier monoMsSupplier = HuntStanceMath::monoMs;
    private LongSupplier nanoSupplier = HuntStanceMath::monoNanos;

    private boolean beamActive;
    private boolean chargedActive;
    private boolean chargedBonusUsed;
    private long chargedGeneration;
    private long chargedToken;
    private final List<String> pendingTransitionLines = new ArrayList<>();
    private boolean lastKnownBroken;
    private boolean lastKnownLocked;

    public HuntBossStanceBridge(String bossId, BossElement weakness, BossStanceTuning tuning) {
        this.bossId = bossId == null ? "" : bossId;
        this.weakness = weakness;
        this.tracker = new BossStanceTracker(tuning == null ? BossStanceTuning.defaults() : tuning);
    }

    public HuntBossStanceBridge() {
        this("", null, null);
    }

    /** テスト用に単調クロックを注入する（ミリ秒とナノ秒の両方）。 */
    void setClock(LongSupplier monoMsSupplier, LongSupplier nanoSupplier) {
        if (monoMsSupplier != null) {
            this.monoMsSupplier = monoMsSupplier;
        }
        if (nanoSupplier != null) {
            this.nanoSupplier = nanoSupplier;
        }
    }

    public long monoMsNow() {
        return monoMsSupplier.getAsLong();
    }

    public long nanoNow() {
        return nanoSupplier.getAsLong();
    }

    /** チューニングを差し替える（蓄積開始前に HuntService から渡す想定）。 */
    public void applyTuning(BossStanceTuning tuning) {
        if (tuning != null) {
            this.tracker = new BossStanceTracker(tuning);
            this.lastKnownBroken = false;
            this.lastKnownLocked = false;
            this.pendingTransitionLines.clear();
        }
    }

    public BossStanceTracker tracker() {
        return tracker;
    }

    public BossElement weakness() {
        return weakness;
    }

    public String bossId() {
        return bossId;
    }

    public boolean isWeakness(BossElement element) {
        return element != null && weakness == element;
    }

    // ---- 蓄積 ----

    // 崩し終了/ロック終了の遷移は tick 以外の入口（ヒット・倍率参照・スナップショット）の
    // リフレッシュでも発生しうるため、すべての入口で遷移を記録し drain でちょうど一度だけ返す。

    private boolean[] captureState(long nowMs) {
        // 前回呼び出し終了時点の状態（リフレッシュ前のスナップショット）。
        return new boolean[] {lastKnownBroken, lastKnownLocked};
    }

    private void noteTransitions(long nowMs, boolean[] before) {
        boolean nowBroken = tracker.isBroken(nowMs);
        boolean nowLocked = tracker.isLocked(nowMs);
        boolean breakEnded = before[0] && !nowBroken;
        if (breakEnded) {
            pendingTransitionLines.add(HuntStanceMath.breakEndDebugLine(bossId));
        }
        // 単一 refresh で崩し＋ロックを跨いだ場合は両方を記録する。
        // （通常の崩し終了直後はロック中なので nowLocked=true となり lock_end は出ない）
        if ((before[1] && !nowLocked) || (breakEnded && !nowLocked)) {
            pendingTransitionLines.add(HuntStanceMath.lockEndDebugLine(bossId));
        }
        lastKnownBroken = nowBroken;
        lastKnownLocked = nowLocked;
    }

    /**
     * 現在の状態で蓄積を受け付けるか（崩し中・ロック中・既存窓凍結中は false）。
     * 遷移記録は他の入口と同様に行う。
     */
    public boolean canAccumulate(long nowMs) {
        boolean[] before = captureState(nowMs);
        boolean result =
                !tracker.isBroken(nowMs)
                        && !tracker.isLocked(nowMs)
                        && !tracker.isExternalBreakWindow();
        noteTransitions(nowMs, before);
        return result;
    }

    /** 記録済みの崩し終了/ロック終了デバッグ行を取り出す（呼び出し側が HuntDebug.line で出す）。 */
    public List<String> drainTransitionDebugLines() {
        if (pendingTransitionLines.isEmpty()) {
            return List.of();
        }
        List<String> drained = List.copyOf(pendingTransitionLines);
        pendingTransitionLines.clear();
        return drained;
    }

    public BossStanceTracker.GainResult applyHit(boolean weaknessHit, double multiplier, long nowMs) {
        boolean[] before = captureState(nowMs);
        BossStanceTracker.GainResult result = tracker.applyHit(weaknessHit, multiplier, nowMs);
        noteTransitions(nowMs, before);
        return result;
    }

    public BossStanceTracker.GainResult applyHitNow(boolean weaknessHit, double multiplier) {
        return applyHit(weaknessHit, multiplier, monoMsNow());
    }

    public BossStanceTracker.GainResult applyJustDodge(long nowMs) {
        boolean[] before = captureState(nowMs);
        BossStanceTracker.GainResult result = tracker.applyJustDodge(nowMs);
        noteTransitions(nowMs, before);
        return result;
    }

    public BossStanceTracker.GainResult applyCounter(long nowMs) {
        boolean[] before = captureState(nowMs);
        BossStanceTracker.GainResult result = tracker.applyCounter(nowMs);
        noteTransitions(nowMs, before);
        return result;
    }

    public BossStanceTracker.GainResult applyPartBreak(long nowMs) {
        boolean[] before = captureState(nowMs);
        BossStanceTracker.GainResult result = tracker.applyPartBreak(nowMs);
        noteTransitions(nowMs, before);
        return result;
    }

    public BossStanceTracker.GainResult applyCustom(double amount, long nowMs) {
        boolean[] before = captureState(nowMs);
        BossStanceTracker.GainResult result =
                tracker.applyGain(BossStanceTracker.GainKind.CUSTOM, amount, nowMs);
        noteTransitions(nowMs, before);
        return result;
    }

    public void tick(long nowMs) {
        boolean[] before = captureState(nowMs);
        tracker.tick(nowMs);
        noteTransitions(nowMs, before);
    }

    public boolean isBroken(long nowMs) {
        boolean[] before = captureState(nowMs);
        boolean result = tracker.isBroken(nowMs);
        noteTransitions(nowMs, before);
        return result;
    }

    public boolean isLocked(long nowMs) {
        boolean[] before = captureState(nowMs);
        boolean result = tracker.isLocked(nowMs);
        noteTransitions(nowMs, before);
        return result;
    }

    public double progress(long nowMs) {
        boolean[] before = captureState(nowMs);
        double result = tracker.progress(nowMs);
        noteTransitions(nowMs, before);
        return result;
    }

    /** 崩し中ならチューニングの崩し倍率（既定 1.5）、それ以外 1.0。 */
    public double incomingMultiplier(long nowMs) {
        boolean[] before = captureState(nowMs);
        double result = tracker.damageMultiplier(nowMs);
        noteTransitions(nowMs, before);
        return result;
    }

    public BossStanceView snapshot(long nowMs, long nowNanos) {
        boolean[] before = captureState(nowMs);
        BossStanceView result = tracker.snapshot(bossId, weakness, false, nowMs, nowNanos);
        noteTransitions(nowMs, before);
        return result;
    }

    public BossStanceView snapshotNow() {
        long ms = monoMsNow();
        return snapshot(ms, nanoNow());
    }

    // ---- ニッキルム固有 ----

    public void beginBeam() {
        beamActive = true;
    }

    public void endBeam() {
        beamActive = false;
    }

    public boolean isBeamActive() {
        return beamActive;
    }

    /**
     * 鋸刃の帯電開始（slash / combo 後半）。帯電期間につき追加蓄積フラグをリセットし、
     * 世代トークンを返す。終了は {@link #endChargedIf(long)} でトークン一致時のみ行い、
     * 旧帯電の遅れた終了処理が新しい帯電を消さない。
     */
    public long beginCharged() {
        chargedActive = true;
        chargedBonusUsed = false;
        chargedToken = ++chargedGeneration;
        return chargedToken;
    }

    public void endCharged() {
        chargedActive = false;
        chargedToken = 0L;
    }

    /** トークンが現在の帯電世代と一致する場合のみ帯電を終了する。 */
    public void endChargedIf(long token) {
        if (token != 0L && token == chargedToken) {
            chargedActive = false;
            chargedToken = 0L;
        }
    }

    public long chargedToken() {
        return chargedToken;
    }

    public boolean isChargedActive() {
        return chargedActive;
    }

    public boolean isChargedBonusUsed() {
        return chargedBonusUsed;
    }

    /**
     * 帯電中に雷属性ヒットが入ったら追加蓄積の権利を 1 回だけ返す。
     * 権利を返した場合は消費済みとして記録する（呼び出し側が {@link #applyCustom} する）。
     * 現在時刻で {@link #canAccumulate(long)} を満たさない場合は消費しない。
     */
    public boolean tryConsumeChargedBonus(BossElement element) {
        return tryConsumeChargedBonus(element, monoMsNow());
    }

    public boolean tryConsumeChargedBonus(BossElement element, long nowMs) {
        if (!chargedActive || chargedBonusUsed) {
            return false;
        }
        if (element != BossElement.LIGHTNING) {
            return false;
        }
        if (!canAccumulate(nowMs)) {
            return false;
        }
        chargedBonusUsed = true;
        return true;
    }

    /** ビーム照射中かつ背面からの攻撃なら蓄積 ×2、それ以外 ×1。 */
    public double hitMultiplier(boolean attackerBehind) {
        return beamActive && attackerBehind ? 2.0d : 1.0d;
    }

    /** null 安全な比較用（テスト・ガード）。 */
    public static boolean equalWeakness(BossElement a, BossElement b) {
        return Objects.equals(a, b);
    }
}
