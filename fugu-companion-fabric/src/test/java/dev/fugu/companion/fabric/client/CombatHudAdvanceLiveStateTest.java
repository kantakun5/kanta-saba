package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.CombatStatsSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.DummySnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.SkillSlotState;
import dev.fugu.companion.client.combat.CombatStateSnapshot.TargetSnapshot;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * B-296 L3: combat live state advances only via the tick-side {@code advanceLiveState};
 * rendering/preview paths peek without mutating, and a ready transition consumed while
 * suppressed never replays.
 */
class CombatHudAdvanceLiveStateTest {

    @BeforeEach
    void resetAll() {
        CombatHudOverlay.resetSessionState();
        CombatHudState.get().reset();
    }

    @AfterEach
    void cleanup() {
        CombatHudOverlay.resetSessionState();
        CombatHudState.get().reset();
    }

    private static CombatStateSnapshot snapshot(
            String mode, List<SkillSlotState> slots, TargetSnapshot target) {
        return new CombatStateSnapshot(
                1,
                "warrior",
                "戦士",
                "SWORD",
                mode,
                50,
                100,
                0,
                0L,
                0L,
                0,
                0,
                0L,
                0L,
                0L,
                slots,
                0,
                0,
                CombatStatsSnapshot.EMPTY,
                DummySnapshot.EMPTY,
                "",
                target,
                List.of());
    }

    private static SkillSlotState slot0(long cdMs) {
        return new SkillSlotState(
                0,
                "warrior_cleave",
                "なぎ払い",
                false,
                1,
                "COMMON",
                "PHYSICAL",
                0,
                cdMs,
                Math.max(1L, cdMs),
                false,
                cdMs <= 0L);
    }

    @Test
    void advanceRecordsReadyTransitionOnceEvenWhenAudioSuppressed() {
        CombatHudState state = CombatHudState.get();
        CombatStateSnapshot snap = snapshot("COMBAT", List.of(slot0(1800L)), TargetSnapshot.EMPTY);
        state.onState(snap, 1000L);

        CombatHudOverlay.advanceLiveState(snap, state, 1000L, false, false); // rem 1800 (seed)
        CombatHudOverlay.advanceLiveState(snap, state, 1500L, false, false); // rem 1300

        // Transition lands while suppressed: consumed now, sound judged skipped.
        CombatHudOverlay.advanceLiveState(snap, state, 2800L, false, false); // rem 0 -> ready

        assertEquals(150L, CombatHudOverlay.peekCooldownTransition(0, 0L, 2950L).readyElapsedMs());
        assertFalse(CombatHudOverlay.peekCooldownTransition(0, 0L, 2950L).justBecameReady());

        // Suppression lifting later must not restamp/replay the old transition.
        CombatHudOverlay.advanceLiveState(snap, state, 2900L, true, false);
        assertEquals(150L, CombatHudOverlay.peekCooldownTransition(0, 0L, 2950L).readyElapsedMs());

        // Blocked consumption never touched the audio debounce either.
        assertTrue(CombatHudOverlay.tryConsumeCdReadyAudioDebounce(3000L));
    }

    @Test
    void peekDoesNotMutateTransitionState() {
        CombatHudState state = CombatHudState.get();
        CombatStateSnapshot snap = snapshot("COMBAT", List.of(slot0(1800L)), TargetSnapshot.EMPTY);
        state.onState(snap, 1000L);
        CombatHudOverlay.advanceLiveState(snap, state, 1000L, false, false);

        for (int i = 0; i < 5; i++) {
            assertFalse(CombatHudOverlay.peekCooldownTransition(0, 1800L, 1100L).justBecameReady());
        }
        // Still cooling from the tick record; reaching zero now fires exactly here.
        CombatHudOverlay.advanceLiveState(snap, state, 2800L, false, false);
        assertEquals(0L, CombatHudOverlay.peekCooldownTransition(0, 0L, 2800L).readyElapsedMs());
    }

    @Test
    void advanceWithNullOrNonCombatSnapshotResetsSession() {
        CombatHudState state = CombatHudState.get();
        CombatStateSnapshot snap = snapshot("COMBAT", List.of(slot0(1800L)), TargetSnapshot.EMPTY);
        state.onState(snap, 1000L);
        CombatHudOverlay.advanceLiveState(snap, state, 1000L, false, false);
        CombatHudOverlay.advanceLiveState(snap, state, 2800L, false, false);
        assertEquals(0L, CombatHudOverlay.peekCooldownTransition(0, 0L, 2800L).readyElapsedMs());

        CombatHudOverlay.advanceLiveState(null, state, 2900L, false, false);
        assertEquals(
                Long.MAX_VALUE, CombatHudOverlay.peekCooldownTransition(0, 0L, 2900L).readyElapsedMs());

        CombatStateSnapshot exitSnap = snapshot("LIFE", List.of(slot0(1800L)), TargetSnapshot.EMPTY);
        state.onState(snap, 3000L);
        CombatHudOverlay.advanceLiveState(snap, state, 3000L, false, false);
        CombatHudOverlay.advanceLiveState(exitSnap, state, 3100L, false, false);
        assertEquals(
                Long.MAX_VALUE, CombatHudOverlay.peekCooldownTransition(0, 0L, 3100L).readyElapsedMs());
    }

    @Test
    void emptySlotAdvanceClearsTracking() {
        CombatStateSnapshot snap = snapshot("COMBAT", List.of(slot0(1800L)), TargetSnapshot.EMPTY);
        CombatHudState state = CombatHudState.get();
        state.onState(snap, 1000L);
        CombatHudOverlay.advanceLiveState(snap, state, 1000L, false, false);
        CombatHudOverlay.advanceLiveState(snap, state, 2800L, false, false);
        assertEquals(0L, CombatHudOverlay.peekCooldownTransition(0, 0L, 2800L).readyElapsedMs());

        CombatStateSnapshot noSlot = snapshot("COMBAT", List.of(), TargetSnapshot.EMPTY);
        state.onState(noSlot, 2900L);
        CombatHudOverlay.advanceLiveState(noSlot, state, 2900L, false, false);
        assertEquals(
                Long.MAX_VALUE, CombatHudOverlay.peekCooldownTransition(0, 0L, 2900L).readyElapsedMs());
    }

    @Test
    void debuffPeekIsReadOnlyAndAdvanceTracksFirstSeen() {
        CombatHudOverlay.updateTargetDebuffPopIns("dummy|200|false", true, List.of("BURN"), 5000L);

        Map<String, Long> peeked =
                CombatHudOverlay.peekTargetDebuffAges("dummy|200|false", List.of("BURN", "MARK"), 5100L);
        assertEquals(100L, peeked.get("BURN"));
        assertFalse(peeked.containsKey("MARK"), "peek must not insert first-seen stamps");

        Map<String, Long> updated =
                CombatHudOverlay.updateTargetDebuffPopIns("dummy|200|false", true, List.of("BURN", "MARK"), 5200L);
        assertEquals(200L, updated.get("BURN"));
        assertEquals(0L, updated.get("MARK"), "MARK first seen at update time, not peek time");

        // Tick-side advance drives the same stamps from the snapshot target.
        CombatHudState state = CombatHudState.get();
        TargetSnapshot target =
                new TargetSnapshot(true, "訓練かかし", 20.0, 20.0, 1.0, false, List.of("BURN"));
        CombatStateSnapshot snap = snapshot("COMBAT", List.of(), target);
        state.onState(snap, 6000L);
        CombatHudOverlay.advanceLiveState(snap, state, 6000L, false, false);
        CombatHudOverlay.advanceLiveState(snap, state, 6100L, false, false);
        Map<String, Long> ages =
                CombatHudOverlay.peekTargetDebuffAges(
                        "訓練かかし|200|false", List.of("BURN"), 6100L);
        assertEquals(100L, ages.get("BURN"));

        // Inactive target on tick resets tracking; peek sees nothing.
        CombatStateSnapshot idle = snapshot("COMBAT", List.of(), TargetSnapshot.EMPTY);
        state.onState(idle, 6200L);
        CombatHudOverlay.advanceLiveState(idle, state, 6200L, false, false);
        assertTrue(
                CombatHudOverlay.peekTargetDebuffAges("訓練かかし|200|false", List.of("BURN"), 6200L)
                        .isEmpty());
    }
}
