package dev.fugu.combat.prep;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.api.combat.BossPrepService.Snapshot;
import dev.fugu.combat.prep.BossPrepDamageMath.Element;
import org.junit.jupiter.api.Test;

/** {@link BossPrepDamageMath} の純関数テスト（非ボスでは無変化）。 */
class BossPrepDamageMathTest {

    private static final double EPS = 1.0e-9;
    private static final Snapshot PREPPED = new Snapshot(1.08, 0.92, 0.90, 0.85, 0.70, 0.50);

    @Test
    void 与ダメはボスのときだけ1回乗算() {
        assertEquals(108.0, BossPrepDamageMath.applyOutgoing(100.0, PREPPED, true), EPS);
        assertEquals(100.0, BossPrepDamageMath.applyOutgoing(100.0, PREPPED, false), EPS);
        assertEquals(100.0, BossPrepDamageMath.applyOutgoing(100.0, Snapshot.NEUTRAL, true), EPS);
        assertEquals(100.0, BossPrepDamageMath.applyOutgoing(100.0, null, true), EPS);
    }

    @Test
    void 被ダメと属性軽減の合成() {
        assertEquals(0.92, BossPrepDamageMath.incomingMultiplier(PREPPED, true, Element.OTHER), EPS);
        assertEquals(0.92 * 0.90,
                BossPrepDamageMath.incomingMultiplier(PREPPED, true, Element.FIRE), EPS);
        assertEquals(0.92 * 0.85,
                BossPrepDamageMath.incomingMultiplier(PREPPED, true, Element.ICE), EPS);
        assertEquals(1.0, BossPrepDamageMath.incomingMultiplier(PREPPED, false, Element.FIRE), EPS);
        assertEquals(1.0, BossPrepDamageMath.incomingMultiplier(null, true, Element.FIRE), EPS);
    }

    @Test
    void 属性倍率だけの取得() {
        assertEquals(0.90, BossPrepDamageMath.elementMultiplier(PREPPED, Element.FIRE), EPS);
        assertEquals(0.85, BossPrepDamageMath.elementMultiplier(PREPPED, Element.ICE), EPS);
        assertEquals(1.0, BossPrepDamageMath.elementMultiplier(PREPPED, Element.OTHER), EPS);
        assertEquals(1.0, BossPrepDamageMath.elementMultiplier(PREPPED, null), EPS);
    }

    @Test
    void 耐久消費はボス戦闘中のみ縮小() {
        assertEquals(5, BossPrepDamageMath.scaledWear(10, 0.50, true));
        assertEquals(0, BossPrepDamageMath.scaledWear(1, 0.50, true));
        assertEquals(1, BossPrepDamageMath.scaledWear(3, 0.50, true));
        assertEquals(10, BossPrepDamageMath.scaledWear(10, 0.50, false));
        assertEquals(10, BossPrepDamageMath.scaledWear(10, 1.0, true));
        assertEquals(0, BossPrepDamageMath.scaledWear(0, 0.50, true));
        assertEquals(-1, BossPrepDamageMath.scaledWear(-1, 0.50, true));
    }

    @Test
    void 与ダメ倍率だけの取得() {
        assertEquals(1.08, BossPrepDamageMath.outgoingMultiplier(PREPPED, true), EPS);
        assertEquals(1.0, BossPrepDamageMath.outgoingMultiplier(PREPPED, false), EPS);
        assertEquals(1.0, BossPrepDamageMath.outgoingMultiplier(null, true), EPS);
    }

    @Test
    void 状態異常時間倍率の合成() {
        // CC耐性なし + ボス補正0.70 のみ
        assertEquals(0.70, BossPrepDamageMath.statusDurationFactor(0, 0.70), EPS);
        // CC耐性30% とボス補正0.70 の合成（0.70 * 0.70）
        assertEquals(0.49, BossPrepDamageMath.statusDurationFactor(30, 0.70), EPS);
        // 負の耐性は無効扱いで既存挙動を変えない
        assertEquals(0.70, BossPrepDamageMath.statusDurationFactor(-10, 0.70), EPS);
        // どちらも無効なら1.0（既存経路は早期returnする）
        assertEquals(1.0, BossPrepDamageMath.statusDurationFactor(0, 1.0), EPS);
        assertEquals(1.0, BossPrepDamageMath.statusDurationFactor(0, Double.NaN), EPS);
        // 合成結果でティック換算しても1未満にならない
        assertEquals(49, BossPrepDamageMath.scaledDurationTicks(
                100, BossPrepDamageMath.statusDurationFactor(30, 0.70)));
    }

    @Test
    void 状態異常時間は最低1ティック() {
        assertEquals(70, BossPrepDamageMath.scaledDurationTicks(100, 0.70));
        assertEquals(1, BossPrepDamageMath.scaledDurationTicks(1, 0.70));
        assertEquals(100, BossPrepDamageMath.scaledDurationTicks(100, 1.0));
        assertEquals(0, BossPrepDamageMath.scaledDurationTicks(0, 0.70));
    }
}
