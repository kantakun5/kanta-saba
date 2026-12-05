package dev.fugu.companion.client.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class CombatHudStateTest {
    @AfterEach
    void tearDown() {
        CombatHudState.get().reset();
    }

    @Test
    void interpolatesCooldownsComboAndDodgeSmoothly() {
        CombatHudState state = CombatHudState.get();
        state.reset();
        assertFalse(state.hasState());

        CombatStateSnapshot snap =
                new CombatStateSnapshot(
                        1,
                        "hunter",
                        "ハンター",
                        "CROSSBOW",
                        "COMBAT",
                        40,
                        100,
                        2,
                        1800L,
                        1800L,
                        5,
                        1,
                        1500L,
                        3000L,
                        400L,
                        List.of(
                                new CombatStateSnapshot.SkillSlotState(
                                        0, "s1", "連射", false, 1, "COMMON", "NONE", 0, 2000L, 5000L, false, false)),
                        1,
                        0,
                        CombatStateSnapshot.CombatStatsSnapshot.EMPTY,
                        CombatStateSnapshot.DummySnapshot.EMPTY,
                        "");

        CombatHudState.StateUpdate update = state.onState(snap, 10_000L);
        assertTrue(update.modeChanged());
        assertEquals("", update.previousMode());
        assertEquals("COMBAT", update.currentMode());
        assertTrue(state.hasState());
        assertTrue(state.isCombatMode());

        assertEquals(1500L, state.remainingCdMs(0, 10_500L));
        assertEquals(0L, state.remainingCdMs(0, 12_500L));
        assertEquals(1300L, state.comboRemainMs(10_500L));
        assertEquals(0L, state.comboRemainMs(12_000L));
        assertEquals(1000L, state.dodgeRemainMs(10_500L));
        assertEquals(100L, state.justDodgeRemainMs(10_300L));
        assertEquals(0L, state.justDodgeRemainMs(10_500L));
        assertEquals(0L, state.remainingCdMs(4, 10_500L));

        CombatStateSnapshot life =
                new CombatStateSnapshot(
                        1, "hunter", "ハンター", "CROSSBOW", "LIFE", 40, 100, 0, 0, 0, 5, 1, 0, 3000L, 0,
                        List.of(), 1, 0, CombatStateSnapshot.CombatStatsSnapshot.EMPTY,
                        CombatStateSnapshot.DummySnapshot.EMPTY, "");
        CombatHudState.StateUpdate second = state.onState(life, 13_000L);
        assertTrue(second.modeChanged());
        assertEquals("COMBAT", second.previousMode());
        assertEquals("LIFE", second.currentMode());
        assertFalse(state.isCombatMode());

        state.reset();
        assertFalse(state.hasState());
        assertEquals(0L, state.remainingCdMs(0, 14_000L));
    }
}
