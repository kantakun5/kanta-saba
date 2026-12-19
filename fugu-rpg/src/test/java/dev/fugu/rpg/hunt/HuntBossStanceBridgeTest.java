package dev.fugu.rpg.hunt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.combat.BossElement;
import dev.fugu.api.combat.BossStanceTracker;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class HuntBossStanceBridgeTest {

    private static HuntBossStanceBridge nikillumBridge(AtomicLong mono) {
        HuntBossStanceBridge bridge =
                new HuntBossStanceBridge("nikillum", BossElement.LIGHTNING, null);
        bridge.setClock(mono::get, () -> mono.get() * 1_000_000L);
        return bridge;
    }

    @Test
    void normalWeakJustDodgeCounterPartBreakGains() {
        AtomicLong mono = new AtomicLong(1_000L);
        HuntBossStanceBridge bridge = nikillumBridge(mono);

        assertEquals(2.0d, bridge.applyHit(false, 1.0, mono.get()).gained(), 1.0e-9d);
        assertEquals(4.0d, bridge.applyHit(true, 1.0, mono.get()).gained(), 1.0e-9d);
        assertTrue(bridge.isWeakness(BossElement.LIGHTNING));
        assertFalse(bridge.isWeakness(BossElement.FIRE));
        assertFalse(bridge.isWeakness(null));

        assertEquals(12.0d, bridge.applyJustDodge(mono.get()).gained(), 1.0e-9d);
        assertEquals(12.0d, bridge.applyCounter(mono.get()).gained(), 1.0e-9d);
        BossStanceTracker.GainResult part = bridge.applyPartBreak(mono.get());
        assertEquals(55.0d, part.gauge(), 1.0e-9d);
    }

    @Test
    void breakStartsAt100AndMultiplierAndLockFollowCore() {
        AtomicLong mono = new AtomicLong(0L);
        HuntBossStanceBridge bridge = nikillumBridge(mono);
        assertEquals(1.0d, bridge.incomingMultiplier(mono.get()), 1.0e-9d);

        for (int i = 0; i < 25; i++) {
            bridge.applyHit(true, 1.0, mono.get());
        }
        assertTrue(bridge.isBroken(mono.get()));
        assertEquals(1.5d, bridge.incomingMultiplier(mono.get()), 1.0e-9d);

        // 崩し中は蓄積ブロック。
        BossStanceTracker.GainResult blocked = bridge.applyHit(true, 1.0, mono.get());
        assertTrue(blocked.blocked());
        assertEquals(0.0d, blocked.gained(), 1.0e-9d);

        mono.set(3_000L);
        assertFalse(bridge.isBroken(mono.get()));
        assertTrue(bridge.isLocked(mono.get()));
        assertEquals(1.0d, bridge.incomingMultiplier(mono.get()), 1.0e-9d);
        assertTrue(bridge.applyHit(true, 1.0, mono.get()).blocked());

        mono.set(23_000L);
        assertFalse(bridge.isLocked(mono.get()));
        assertEquals(4.0d, bridge.applyHit(true, 1.0, mono.get()).gained(), 1.0e-9d);
    }

    @Test
    void beamBehindMultiplierOnlyWhileBeamActive() {
        AtomicLong mono = new AtomicLong(1_000L);
        HuntBossStanceBridge bridge = nikillumBridge(mono);
        assertEquals(1.0d, bridge.hitMultiplier(true), 1.0e-9d);

        bridge.beginBeam();
        assertEquals(2.0d, bridge.hitMultiplier(true), 1.0e-9d);
        assertEquals(1.0d, bridge.hitMultiplier(false), 1.0e-9d);
        // 弱点 +4 に背面×2 で 8。
        assertEquals(8.0d, bridge.applyHit(true, bridge.hitMultiplier(true), mono.get()).gained(), 1.0e-9d);

        bridge.endBeam();
        assertEquals(1.0d, bridge.hitMultiplier(true), 1.0e-9d);
    }

    @Test
    void chargedBonusIsOncePerChargedPeriodAndLightningOnly() {
        AtomicLong mono = new AtomicLong(1_000L);
        HuntBossStanceBridge bridge = nikillumBridge(mono);
        assertFalse(bridge.tryConsumeChargedBonus(BossElement.LIGHTNING));

        bridge.beginCharged();
        assertFalse(bridge.tryConsumeChargedBonus(BossElement.FIRE));
        assertFalse(bridge.tryConsumeChargedBonus(null));
        assertTrue(bridge.tryConsumeChargedBonus(BossElement.LIGHTNING));
        assertFalse(bridge.tryConsumeChargedBonus(BossElement.LIGHTNING));

        // 追加 +4 は CUSTOM で入る。
        assertEquals(
                HuntBossStanceBridge.NIKILLUM_CHARGED_BONUS,
                bridge.applyCustom(HuntBossStanceBridge.NIKILLUM_CHARGED_BONUS, mono.get()).gained(),
                1.0e-9d);

        bridge.endCharged();
        assertFalse(bridge.tryConsumeChargedBonus(BossElement.LIGHTNING));

        // 次の帯電期間で再び 1 回使える。
        bridge.beginCharged();
        assertTrue(bridge.tryConsumeChargedBonus(BossElement.LIGHTNING));
        assertFalse(bridge.tryConsumeChargedBonus(BossElement.LIGHTNING));
    }

    @Test
    void breakAndLockEndTransitionsAreRecordedExactlyOnceViaAnyEntryPoint() {
        AtomicLong mono = new AtomicLong(0L);
        HuntBossStanceBridge bridge = nikillumBridge(mono);
        for (int i = 0; i < 25; i++) {
            bridge.applyHit(true, 1.0, mono.get());
        }
        assertTrue(bridge.drainTransitionDebugLines().isEmpty());

        // tick ではなくヒット入口のリフレッシュで崩し終了を検出しても記録される。
        mono.set(3_000L);
        bridge.applyHit(true, 1.0, mono.get());
        assertEquals(
                java.util.List.of("stance boss=nikillum event=break_end gauge=0"),
                bridge.drainTransitionDebugLines());
        assertTrue(bridge.drainTransitionDebugLines().isEmpty());

        mono.set(23_000L);
        bridge.tick(mono.get());
        assertEquals(
                java.util.List.of("stance boss=nikillum event=lock_end gauge=0"),
                bridge.drainTransitionDebugLines());
    }

    @Test
    void chargedBonusIsNotConsumedWhileAccumulationIsBlocked() {
        AtomicLong mono = new AtomicLong(0L);
        HuntBossStanceBridge bridge = nikillumBridge(mono);
        for (int i = 0; i < 25; i++) {
            bridge.applyHit(true, 1.0, mono.get());
        }
        assertTrue(bridge.isBroken(mono.get()));
        bridge.beginCharged();
        // 崩し中は消費しない。
        assertFalse(bridge.canAccumulate(mono.get()));
        assertFalse(bridge.tryConsumeChargedBonus(BossElement.LIGHTNING, mono.get()));
        assertFalse(bridge.isChargedBonusUsed());
        // ロック中も消費しない。
        mono.set(3_000L);
        assertTrue(bridge.isLocked(mono.get()));
        assertFalse(bridge.tryConsumeChargedBonus(BossElement.LIGHTNING, mono.get()));
        assertFalse(bridge.isChargedBonusUsed());
        // ロック終了後は消費できる。
        mono.set(23_000L);
        assertTrue(bridge.canAccumulate(mono.get()));
        assertTrue(bridge.tryConsumeChargedBonus(BossElement.LIGHTNING, mono.get()));
        assertTrue(bridge.isChargedBonusUsed());
    }

    @Test
    void chargedEndTokenOnlyEndsMatchingGeneration() {
        AtomicLong mono = new AtomicLong(1_000L);
        HuntBossStanceBridge bridge = nikillumBridge(mono);
        long first = bridge.beginCharged();
        long second = bridge.beginCharged();
        assertTrue(second > first);
        // 旧世代の終了処理で新しい帯電を消さない。
        bridge.endChargedIf(first);
        assertTrue(bridge.isChargedActive());
        bridge.endChargedIf(second);
        assertFalse(bridge.isChargedActive());
        assertEquals(0L, bridge.chargedToken());
    }

    @Test
    void singleRefreshCrossingBreakAndLockRecordsBothEnds() {
        AtomicLong mono = new AtomicLong(0L);
        HuntBossStanceBridge bridge = nikillumBridge(mono);
        for (int i = 0; i < 25; i++) {
            bridge.applyHit(true, 1.0, mono.get());
        }
        assertTrue(bridge.isBroken(mono.get()));
        assertTrue(bridge.drainTransitionDebugLines().isEmpty());
        // 崩し(3s)＋ロック(20s)を一気に跨ぐ。
        mono.set(100_000L);
        bridge.tick(mono.get());
        assertEquals(
                java.util.List.of(
                        "stance boss=nikillum event=break_end gauge=0",
                        "stance boss=nikillum event=lock_end gauge=0"),
                bridge.drainTransitionDebugLines());
    }

    @Test
    void snapshotCarriesWeaknessAndProgress() {
        AtomicLong mono = new AtomicLong(2_000L);
        HuntBossStanceBridge bridge = nikillumBridge(mono);
        bridge.applyHit(true, 1.0, mono.get());
        var view = bridge.snapshot(mono.get(), mono.get() * 1_000_000L);
        assertEquals("nikillum", view.bossId());
        assertEquals(BossElement.LIGHTNING, view.weakness());
        assertFalse(view.displayOnly());
        assertEquals(4.0d, view.progress(), 1.0e-9d);
        assertEquals(100.0d, view.maxProgress(), 1.0e-9d);
    }
}
