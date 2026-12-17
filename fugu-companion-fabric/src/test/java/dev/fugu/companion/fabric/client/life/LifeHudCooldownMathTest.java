package dev.fugu.companion.fabric.client.life;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.life.LifeHudClientState;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class LifeHudCooldownMathTest {
    private static LifeHudClientState.CooldownView cd(int jobId, int slot, int remainingMs) {
        return LifeHudClientState.CooldownView.at(jobId, slot, remainingMs, 45_000, 1_000L);
    }

    private static LifeHudClientState.MainJobView main(int jobId) {
        return new LifeHudClientState.MainJobView(jobId, 10, 100L, 475L);
    }

    @Test
    void exactJobAndSlotIsFound() {
        LifeHudClientState.CooldownView target = cd(0, 1, 15_000);
        var found =
                LifeHudCooldownMath.findExactForMain(
                        List.of(cd(0, 2, 5_000), target, cd(3, 1, 9_000)), main(0), 1);
        assertTrue(found.isPresent());
        assertEquals(target, found.get());
    }

    @Test
    void otherJobSameSlotCooldownIsNeverShownOnThisSlot() {
        // Regression shape of D-P2-5: a fallback to any same-slot cooldown of
        // another job must not happen, with or without a second main job present.
        List<LifeHudClientState.CooldownView> cooldowns = List.of(cd(3, 1, 15_000), cd(3, 2, 8_000));
        assertTrue(LifeHudCooldownMath.findExactForMain(cooldowns, main(0), 1).isEmpty());
        assertTrue(LifeHudCooldownMath.findExactForMain(cooldowns, main(0), 2).isEmpty());
        assertTrue(LifeHudCooldownMath.findExact(cooldowns, 0, 1).isEmpty());
        // The owning job still finds its own exact cooldown.
        assertEquals(15_000, LifeHudCooldownMath.findExact(cooldowns, 3, 1).orElseThrow().remainingMs());
    }

    @Test
    void sameJobOtherSlotIsNotAnExactMatch() {
        List<LifeHudClientState.CooldownView> cooldowns = List.of(cd(0, 2, 15_000));
        assertTrue(LifeHudCooldownMath.findExactForMain(cooldowns, main(0), 1).isEmpty());
        assertTrue(LifeHudCooldownMath.findExactForMain(cooldowns, main(0), 2).isPresent());
    }

    @Test
    void noMainJobMeansNoCooldownShown() {
        List<LifeHudClientState.CooldownView> cooldowns = List.of(cd(0, 1, 15_000));
        assertTrue(LifeHudCooldownMath.findExactForMain(cooldowns, null, 1).isEmpty());
    }

    @Test
    void nullAndEmptyInputsYieldEmptyWithoutThrowing() {
        assertTrue(LifeHudCooldownMath.findExact(null, 0, 1).isEmpty());
        assertTrue(LifeHudCooldownMath.findExact(List.of(), 0, 1).isEmpty());
        assertTrue(LifeHudCooldownMath.findExactForMain(null, main(0), 1).isEmpty());
        // Null entries are skipped; an exact entry after them is still found.
        LifeHudClientState.CooldownView target = cd(1, 2, 7_000);
        var found =
                LifeHudCooldownMath.findExactForMain(Arrays.asList(null, target), main(1), 2);
        assertTrue(found.isPresent());
        assertEquals(target, found.get());
    }
}
