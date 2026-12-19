package dev.fugu.api.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossStanceTracker.GainKind;
import dev.fugu.api.combat.BossStanceTracker.GainResult;
import org.junit.jupiter.api.Test;

/** {@link BossStanceTracker} / {@link BossStanceTuning} / {@link BossStanceRules} / {@link BossStanceView} のテスト（B-275 §2.2）。 */
class BossStanceTrackerTest {

    private static final double EPS = 1e-9;

    @Test
    void Rules既定定数の確定値() {
        assertEquals(100.0, BossStanceRules.GAUGE_MAX, EPS);
        assertEquals(2.0, BossStanceRules.GAIN_NORMAL, EPS);
        assertEquals(4.0, BossStanceRules.GAIN_WEAK, EPS);
        assertEquals(12.0, BossStanceRules.GAIN_JUST_DODGE, EPS);
        assertEquals(12.0, BossStanceRules.GAIN_COUNTER, EPS);
        assertEquals(25.0, BossStanceRules.GAIN_PART_BREAK, EPS);
        assertEquals(3000L, BossStanceRules.BREAK_DURATION_MS);
        assertEquals(1.5, BossStanceRules.BREAK_DAMAGE_MULTIPLIER, EPS);
        assertEquals(20000L, BossStanceRules.LOCK_DURATION_MS);
        assertEquals(2.0, BossStanceRules.WEAK_MULTIPLIER, EPS);
        // 弱点倍率の両立: gainWeak = gainNormal × WEAK_MULTIPLIER。
        assertEquals(
                BossStanceRules.GAIN_NORMAL * BossStanceRules.WEAK_MULTIPLIER,
                BossStanceRules.GAIN_WEAK,
                EPS);
    }

    @Test
    void Tuning既定値はRulesと一致する() {
        BossStanceTuning d = BossStanceTuning.defaults();
        assertEquals(BossStanceRules.GAIN_NORMAL, d.gainNormal(), EPS);
        assertEquals(BossStanceRules.GAIN_WEAK, d.gainWeak(), EPS);
        assertEquals(BossStanceRules.GAIN_JUST_DODGE, d.gainJustDodge(), EPS);
        assertEquals(BossStanceRules.GAIN_COUNTER, d.gainCounter(), EPS);
        assertEquals(BossStanceRules.GAIN_PART_BREAK, d.gainPartBreak(), EPS);
        assertEquals(BossStanceRules.BREAK_DURATION_MS, d.breakDurationMs());
        assertEquals(BossStanceRules.BREAK_DAMAGE_MULTIPLIER, d.breakDamageMultiplier(), EPS);
        assertEquals(BossStanceRules.LOCK_DURATION_MS, d.lockDurationMs());
    }

    @Test
    void Tuning不正値は既定へ過大値は上限へクランプ() {
        BossStanceTuning t = BossStanceTuning.of(
                -1.0, Double.NaN, Double.POSITIVE_INFINITY, -5.0, 1000.0,
                0L, 0.0, -1L);
        assertEquals(2.0, t.gainNormal(), EPS);
        assertEquals(4.0, t.gainWeak(), EPS);
        assertEquals(12.0, t.gainJustDodge(), EPS);
        assertEquals(12.0, t.gainCounter(), EPS);
        assertEquals(100.0, t.gainPartBreak(), EPS);
        assertEquals(3000L, t.breakDurationMs());
        assertEquals(1.5, t.breakDamageMultiplier(), EPS);
        assertEquals(20000L, t.lockDurationMs());

        BossStanceTuning over = BossStanceTuning.of(
                200.0, 3.0, 4.0, 5.0, 6.0, 999_999L, 99.0, 9_999_999L);
        assertEquals(100.0, over.gainNormal(), EPS);
        assertEquals(60_000L, over.breakDurationMs());
        assertEquals(10.0, over.breakDamageMultiplier(), EPS);
        assertEquals(600_000L, over.lockDurationMs());

        // 0 の蓄積は「蓄積なし」として有効。倍率 0 以下は既定、0.1 未満の正値は下限へ。
        BossStanceTuning zero = BossStanceTuning.of(
                0.0, 0.0, 0.0, 0.0, 0.0, 1L, 0.05, 1L);
        assertEquals(0.0, zero.gainNormal(), EPS);
        assertEquals(0.1, zero.breakDamageMultiplier(), EPS);
        assertEquals(1L, zero.breakDurationMs());
        assertEquals(1L, zero.lockDurationMs());

        // 正本コンストラクタ直接でも同じクランプ。
        BossStanceTuning direct = new BossStanceTuning(
                Double.NaN, 1.0, 1.0, 1.0, 1.0, -10L, Double.NaN, 0L);
        assertEquals(2.0, direct.gainNormal(), EPS);
        assertEquals(3000L, direct.breakDurationMs());
        assertEquals(1.5, direct.breakDamageMultiplier(), EPS);
        assertEquals(20000L, direct.lockDurationMs());
    }

    @Test
    void 既定蓄積量の固定() {
        BossStanceTracker tracker = new BossStanceTracker();
        GainResult r = tracker.applyNormalHit(false, 0L);
        assertEquals(2.0, r.requested(), EPS);
        assertEquals(2.0, r.gained(), EPS);
        assertEquals(2.0, r.gauge(), EPS);
        assertFalse(r.breakStarted());
        assertFalse(r.blocked());

        r = tracker.applyNormalHit(true, 0L);
        assertEquals(4.0, r.gained(), EPS);
        assertEquals(6.0, r.gauge(), EPS);

        r = tracker.applyJustDodge(0L);
        assertEquals(12.0, r.gained(), EPS);
        assertEquals(18.0, r.gauge(), EPS);

        r = tracker.applyCounter(0L);
        assertEquals(12.0, r.gained(), EPS);
        assertEquals(30.0, r.gauge(), EPS);

        r = tracker.applyPartBreak(0L);
        assertEquals(25.0, r.gained(), EPS);
        assertEquals(55.0, r.gauge(), EPS);
    }

    @Test
    void applyHitのmultiplierは弱点と通常の両方へ乗算される() {
        BossStanceTracker tracker = new BossStanceTracker();
        GainResult r = tracker.applyHit(false, 2.0, 0L);
        assertEquals(4.0, r.gained(), EPS); // 2 × 2
        r = tracker.applyHit(true, 2.0, 0L);
        assertEquals(8.0, r.gained(), EPS); // 4 × 2（深化の蓄積2倍）
        assertEquals(12.0, r.gauge(), EPS);
    }

    @Test
    void applyHitの不正multiplierは無効化されgained0() {
        BossStanceTracker tracker = new BossStanceTracker();
        tracker.applyNormalHit(false, 0L); // gauge 2
        for (double bad : new double[] {-1.0, Double.NaN, Double.POSITIVE_INFINITY}) {
            GainResult r = tracker.applyHit(true, bad, 0L);
            assertEquals(0.0, r.requested(), EPS);
            assertEquals(0.0, r.gained(), EPS);
            assertEquals(2.0, r.gauge(), EPS);
            assertTrue(r.blocked());
            assertFalse(r.breakStarted());
        }
        // multiplier 0 は有効だが加算なし。
        GainResult zero = tracker.applyHit(true, 0.0, 0L);
        assertEquals(0.0, zero.gained(), EPS);
        assertFalse(zero.blocked());
        assertEquals(2.0, tracker.gauge(), EPS);
    }

    @Test
    void applyGainの不正amountとnull_kindは無効化() {
        BossStanceTracker tracker = new BossStanceTracker();
        assertEquals(0.0, tracker.applyGain(GainKind.CUSTOM, -1.0, 0L).gained(), EPS);
        assertTrue(tracker.applyGain(GainKind.CUSTOM, Double.NaN, 0L).blocked());
        assertTrue(tracker.applyGain(null, 10.0, 0L).blocked());
        assertEquals(0.0, tracker.gauge(), EPS);
        GainResult ok = tracker.applyGain(GainKind.CUSTOM, 10.0, 0L);
        assertEquals(10.0, ok.gained(), EPS);
        assertFalse(ok.blocked());
    }

    @Test
    void ゲージ上限で崩し開始し残量は切り捨てられる() {
        BossStanceTracker tracker = new BossStanceTracker();
        tracker.applyGain(GainKind.CUSTOM, 99.9, 0L);
        assertEquals(99.9, tracker.gauge(), EPS);
        GainResult r = tracker.applyGain(GainKind.CUSTOM, 0.2, 1000L);
        assertTrue(r.breakStarted());
        assertEquals(100.0, r.gauge(), EPS);
        assertEquals(0.1, r.gained(), 1e-9);
        assertTrue(tracker.isBroken(1000L));
        assertEquals(100.0, tracker.progress(1000L), EPS);
        assertEquals(1.5, tracker.damageMultiplier(1000L), EPS);
    }

    @Test
    void 崩し中蓄積無視と終了後ロックと再開() {
        BossStanceTracker tracker = new BossStanceTracker();
        tracker.applyPartBreak(1000L); // 25
        tracker.applyPartBreak(1000L); // 50
        tracker.applyPartBreak(1000L); // 75
        GainResult start = tracker.applyPartBreak(1000L); // 100 → 崩し開始 @1000、終了 4000
        assertTrue(start.breakStarted());

        // 崩し中
        GainResult blocked = tracker.applyNormalHit(true, 2000L);
        assertEquals(4.0, blocked.requested(), EPS);
        assertEquals(0.0, blocked.gained(), EPS);
        assertEquals(100.0, blocked.gauge(), EPS);
        assertTrue(blocked.blocked());
        assertTrue(tracker.isBroken(3999L));
        assertEquals(1.5, tracker.damageMultiplier(3999L), EPS);
        assertEquals(100.0, tracker.progress(3999L), EPS);

        // ちょうど終了時刻: ロックへ移行（4000..24000）、ゲージ 0
        assertFalse(tracker.isBroken(4000L));
        assertTrue(tracker.isLocked(4000L));
        assertEquals(0.0, tracker.progress(4000L), EPS);
        assertEquals(1.0, tracker.damageMultiplier(4000L), EPS);
        assertEquals(24000L, tracker.lockedUntilMs());

        // ロック中蓄積無視
        GainResult lockedHit = tracker.applyJustDodge(10000L);
        assertEquals(0.0, lockedHit.gained(), EPS);
        assertTrue(lockedHit.blocked());
        assertTrue(tracker.isLocked(23999L));

        // ロック終了後に再開
        assertFalse(tracker.isLocked(24000L));
        GainResult resumed = tracker.applyNormalHit(false, 24000L);
        assertEquals(2.0, resumed.gained(), EPS);
        assertFalse(resumed.blocked());
    }

    @Test
    void tickが崩しとロックの両期間を跨いでも正しく遷移する() {
        BossStanceTracker tracker = new BossStanceTracker();
        tracker.applyGain(GainKind.CUSTOM, 100.0, 1000L);
        tracker.tick(999_999L);
        assertFalse(tracker.isBroken(999_999L));
        assertFalse(tracker.isLocked(999_999L));
        assertEquals(0.0, tracker.progress(999_999L), EPS);
        GainResult r = tracker.applyNormalHit(false, 999_999L);
        assertEquals(2.0, r.gained(), EPS);
    }

    @Test
    void 既存窓凍結中は蓄積無視だがタイマーは進む() {
        BossStanceTracker tracker = new BossStanceTracker();
        tracker.applyGain(GainKind.CUSTOM, 50.0, 0L);
        tracker.setExternalBreakWindow(true, 0L);
        assertTrue(tracker.isExternalBreakWindow());
        GainResult frozen = tracker.applyJustDodge(100L);
        assertEquals(12.0, frozen.requested(), EPS);
        assertEquals(0.0, frozen.gained(), EPS);
        assertTrue(frozen.blocked());
        assertEquals(50.0, tracker.gauge(), EPS);

        tracker.setExternalBreakWindow(false, 200L);
        assertFalse(tracker.isExternalBreakWindow());
        assertEquals(2.0, tracker.applyNormalHit(false, 200L).gained(), EPS);

        // 凍結中でも崩し/ロックの時間は進む。
        BossStanceTracker broken = new BossStanceTracker();
        broken.applyGain(GainKind.CUSTOM, 100.0, 0L);
        broken.setExternalBreakWindow(true, 0L);
        assertFalse(broken.isBroken(3000L));
        assertTrue(broken.isLocked(3000L));
        assertFalse(broken.isLocked(23000L));
        assertTrue(broken.isExternalBreakWindow());
    }

    @Test
    void 凍結中の部位破壊だけが加算され上限100でも崩しは未発動() {
        BossStanceTracker tracker = new BossStanceTracker();
        tracker.applyNormalHit(false, 0L); // gauge 2
        tracker.setExternalBreakWindow(true, 0L);

        // 部位破壊 (+25) は凍結中も加算される。
        GainResult part = tracker.applyPartBreak(100L);
        assertEquals(25.0, part.requested(), EPS);
        assertEquals(25.0, part.gained(), EPS);
        assertEquals(27.0, part.gauge(), EPS);
        assertFalse(part.blocked());
        assertFalse(part.breakStarted());

        // applyGain(PART_BREAK) も同様（上限 100 でクランプ、実加算量 73）。
        GainResult viaGain = tracker.applyGain(GainKind.PART_BREAK, 100.0, 100L);
        assertEquals(73.0, viaGain.gained(), EPS);
        assertEquals(100.0, viaGain.gauge(), EPS);
        assertFalse(viaGain.blocked());
        assertFalse(viaGain.breakStarted());
        assertFalse(tracker.isBroken(100L));
        assertEquals(1.0, tracker.damageMultiplier(100L), EPS);

        // 他種別は凍結中も従来どおり無視される。
        GainResult dodge = tracker.applyJustDodge(100L);
        assertEquals(0.0, dodge.gained(), EPS);
        assertTrue(dodge.blocked());
        assertFalse(dodge.breakStarted());
        GainResult counter = tracker.applyCounter(100L);
        assertEquals(0.0, counter.gained(), EPS);
        assertTrue(counter.blocked());
        GainResult hit = tracker.applyNormalHit(true, 100L);
        assertEquals(0.0, hit.gained(), EPS);
        assertTrue(hit.blocked());
        GainResult custom = tracker.applyGain(GainKind.CUSTOM, 10.0, 100L);
        assertEquals(0.0, custom.gained(), EPS);
        assertTrue(custom.blocked());
        assertEquals(100.0, tracker.gauge(), EPS);
        assertFalse(tracker.isBroken(100L));
    }

    @Test
    void 凍結解除後の次ヒットで遅延発動し3秒崩し20秒ロックへ遷移する() {
        BossStanceTracker tracker = new BossStanceTracker();
        tracker.applyGain(GainKind.CUSTOM, 90.0, 0L); // gauge 90
        tracker.setExternalBreakWindow(true, 0L);
        GainResult filled = tracker.applyPartBreak(0L); // +10 で上限 100（未発動）
        assertEquals(10.0, filled.gained(), EPS);
        assertFalse(filled.breakStarted());

        // 解除時に自動発動しない。
        tracker.setExternalBreakWindow(false, 1000L);
        assertFalse(tracker.isBroken(1000L));
        assertEquals(100.0, tracker.progress(1000L), EPS);
        assertEquals(1.0, tracker.damageMultiplier(1000L), EPS);

        // 不正入力は発動の契機にならない（有効な蓄積呼び出しのみ）。
        GainResult invalid = tracker.applyHit(true, Double.NaN, 1000L);
        assertEquals(0.0, invalid.gained(), EPS);
        assertTrue(invalid.blocked());
        assertFalse(invalid.breakStarted());
        assertFalse(tracker.isBroken(1000L));

        // 次の有効ヒットで発動する（上限済みのため gained は 0）。
        GainResult trigger = tracker.applyNormalHit(false, 1000L);
        assertEquals(2.0, trigger.requested(), EPS);
        assertEquals(0.0, trigger.gained(), EPS);
        assertEquals(100.0, trigger.gauge(), EPS);
        assertTrue(trigger.breakStarted());
        assertFalse(trigger.blocked());
        assertTrue(tracker.isBroken(1000L));
        assertEquals(1.5, tracker.damageMultiplier(1000L), EPS);

        // 3 秒崩し → 20 秒ロックへ従来どおり遷移する。
        assertTrue(tracker.isBroken(3999L));
        assertFalse(tracker.isBroken(4000L));
        assertTrue(tracker.isLocked(4000L));
        assertEquals(24000L, tracker.lockedUntilMs());
        assertFalse(tracker.isLocked(24000L));
    }

    @Test
    void 遅延発動は加算量0の呼び出しでも部位破壊でも発動する() {
        // 加算量 0 の CUSTOM でも発動する。
        BossStanceTracker byZero = new BossStanceTracker();
        byZero.setExternalBreakWindow(true, 0L);
        byZero.applyGain(GainKind.PART_BREAK, 100.0, 0L);
        assertEquals(100.0, byZero.gauge(), EPS);
        byZero.setExternalBreakWindow(false, 500L);
        GainResult zeroTrigger = byZero.applyGain(GainKind.CUSTOM, 0.0, 500L);
        assertEquals(0.0, zeroTrigger.gained(), EPS);
        assertTrue(zeroTrigger.breakStarted());
        assertTrue(byZero.isBroken(500L));

        // 解除後の部位破壊でも発動する。
        BossStanceTracker byPart = new BossStanceTracker();
        byPart.setExternalBreakWindow(true, 0L);
        byPart.applyPartBreak(0L); // 25
        byPart.applyPartBreak(0L); // 50
        byPart.applyPartBreak(0L); // 75
        byPart.applyPartBreak(0L); // 100（未発動）
        assertFalse(byPart.isBroken(0L));
        byPart.setExternalBreakWindow(false, 0L);
        GainResult partTrigger = byPart.applyPartBreak(0L);
        assertEquals(0.0, partTrigger.gained(), EPS);
        assertTrue(partTrigger.breakStarted());
        assertTrue(byPart.isBroken(0L));
    }

    @Test
    void 崩し中とロック中の部位破壊は無視される() {
        BossStanceTracker tracker = new BossStanceTracker();
        tracker.applyGain(GainKind.CUSTOM, 100.0, 0L); // 崩し 0..3000
        GainResult duringBreak = tracker.applyPartBreak(1000L);
        assertEquals(25.0, duringBreak.requested(), EPS);
        assertEquals(0.0, duringBreak.gained(), EPS);
        assertEquals(100.0, duringBreak.gauge(), EPS);
        assertTrue(duringBreak.blocked());
        assertFalse(duringBreak.breakStarted());
        GainResult duringBreakGain = tracker.applyGain(GainKind.PART_BREAK, 25.0, 1000L);
        assertEquals(0.0, duringBreakGain.gained(), EPS);
        assertTrue(duringBreakGain.blocked());

        // ロック中（3000..23000）も部位破壊は無視される。
        GainResult duringLock = tracker.applyPartBreak(3000L);
        assertEquals(0.0, duringLock.gained(), EPS);
        assertEquals(0.0, duringLock.gauge(), EPS);
        assertTrue(duringLock.blocked());
        assertFalse(duringLock.breakStarted());
        GainResult duringLockGain = tracker.applyGain(GainKind.PART_BREAK, 25.0, 4000L);
        assertEquals(0.0, duringLockGain.gained(), EPS);
        assertTrue(duringLockGain.blocked());
    }

    @Test
    void config上書きチューニングが反映される() {
        BossStanceTuning tuning = BossStanceTuning.of(
                5.0, 10.0, 20.0, 30.0, 40.0, 1000L, 2.0, 5000L);
        BossStanceTracker tracker = new BossStanceTracker(tuning);
        tracker.applyNormalHit(true, 0L); // 10
        tracker.applyJustDodge(0L); // 20 → 30
        tracker.applyCounter(0L); // 30 → 60
        GainResult r = tracker.applyPartBreak(0L); // 40 → 100 崩し @0..1000
        assertTrue(r.breakStarted());
        assertEquals(2.0, tracker.damageMultiplier(0L), EPS);
        assertTrue(tracker.isLocked(1000L));
        assertEquals(6000L, tracker.lockedUntilMs());
        assertEquals(5.0, tracker.applyNormalHit(false, 6000L).gained(), EPS);
    }

    @Test
    void resetで全状態が初期化される() {
        BossStanceTracker tracker = new BossStanceTracker();
        tracker.applyGain(GainKind.CUSTOM, 100.0, 0L);
        tracker.setExternalBreakWindow(true, 0L);
        tracker.reset(5000L);
        assertEquals(0.0, tracker.gauge(), EPS);
        assertFalse(tracker.isBroken(5000L));
        assertFalse(tracker.isLocked(5000L));
        assertFalse(tracker.isExternalBreakWindow());
        assertEquals(2.0, tracker.applyNormalHit(false, 5000L).gained(), EPS);
    }

    @Test
    void snapshotとView残り時間計算() {
        BossStanceTracker tracker = new BossStanceTracker();
        tracker.applyGain(GainKind.CUSTOM, 42.0, 1000L);
        BossStanceView view = tracker.snapshot(
                "nikillum", BossElement.LIGHTNING, false, 1000L, 1_000_000_000L);
        assertEquals("nikillum", view.bossId());
        assertEquals(BossElement.LIGHTNING, view.weakness());
        assertEquals(42.0, view.progress(), EPS);
        assertEquals(100.0, view.maxProgress(), EPS);
        assertFalse(view.broken());
        assertFalse(view.displayOnly());
        assertEquals(1_000_000_000L, view.publishedAtNanos());
        assertEquals(0L, view.remainingBrokenMs(1_000_000_000L));
        assertEquals(0L, view.remainingLockMs(1_000_000_000L));

        tracker.applyGain(GainKind.CUSTOM, 100.0, 1000L); // 崩し 1000..4000ms
        BossStanceView brokenView = tracker.snapshot(
                BossElement.LIGHTNING, false, 1000L, 1_000_000_000L);
        assertTrue(brokenView.broken());
        assertEquals(100.0, brokenView.progress(), EPS);
        // 締切 = 4000ms → 4_000_000_000ns。2500ms時点で残り 1500ms。
        assertEquals(1500L, brokenView.remainingBrokenMs(2_500_000_000L));
        assertEquals(1_500_000_000L, brokenView.remainingBrokenNanos(2_500_000_000L));
        assertEquals(0L, brokenView.remainingBrokenMs(9_000_000_000L));

        // ロック中のビュー（ミリ秒 4000 で遷移）。
        BossStanceView lockedView = tracker.snapshot("nikillum", 4000L, 4_000_000_000L);
        assertEquals(BossElement.LIGHTNING, lockedView.weakness());
        assertFalse(lockedView.broken());
        assertEquals(0.0, lockedView.progress(), EPS);
        // ロック締切 = 24000ms → 24_000_000_000ns。
        assertEquals(20000L, lockedView.remainingLockMs(4_000_000_000L));
        assertEquals(0L, lockedView.remainingLockMs(99_000_000_000L));
    }

    @Test
    void snapshotのボスID解決とView正規化() {
        BossStanceTracker tracker = new BossStanceTracker();
        BossStanceView unknown = tracker.snapshot("unknown_boss", 0L, 0L);
        assertEquals("unknown_boss", unknown.bossId());
        assertEquals(null, unknown.weakness());

        BossStanceView display = BossStanceView.displayOnly(
                null, BossElement.FIRE, 150.0, false, 123L, 0L);
        assertEquals("", display.bossId());
        assertEquals(100.0, display.progress(), EPS);
        assertTrue(display.displayOnly());
        assertEquals(100.0, display.maxProgress(), EPS);

        BossStanceView nan = new BossStanceView(
                "x", null, Double.NaN, 0.0, false, false, 0L, 0L, 0L);
        assertEquals(0.0, nan.progress(), EPS);
        assertEquals(100.0, nan.maxProgress(), EPS);
    }
}
