package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * B-248 SILK counting-point controls: FuguGacha is invoked only after the existing silk
 * probability passes (one minted attempt id per proc); every non-proc break mints nothing.
 * {@code onBreakSilk} never consults this gate (independent paths by construction).
 */
final class SilkChestProcGateTest {

    private static boolean attempt(
            boolean enabled,
            boolean reentry,
            boolean creativeOrSpectator,
            boolean eligibleBlock,
            int silk,
            double chance,
            double roll) {
        return ToolEnchantListener.isSilkChestProcAttempt(
                enabled, reentry, creativeOrSpectator, eligibleBlock, silk, chance, roll);
    }

    @Test
    void passedProbabilityMintsExactlyOneAttemptId() {
        assertTrue(attempt(true, false, false, true, 100, 0.005, 0.0049));
        Optional<UUID> minted = ToolEnchantListener.mintSilkAttemptId(true);
        assertTrue(minted.isPresent());
    }

    @Test
    void eachProcMintsADistinctId() {
        UUID first = ToolEnchantListener.mintSilkAttemptId(true).orElseThrow();
        UUID second = ToolEnchantListener.mintSilkAttemptId(true).orElseThrow();
        assertFalse(first.equals(second));
    }

    @Test
    void failedOrBoundaryRollMintsNothing() {
        // Legacy semantics: nextDouble() >= chance rejects (boundary roll == chance fails).
        assertFalse(attempt(true, false, false, true, 100, 0.005, 0.005));
        assertFalse(attempt(true, false, false, true, 100, 0.005, 0.9));
        assertEquals(Optional.empty(), ToolEnchantListener.mintSilkAttemptId(false));
    }

    @Test
    void zeroChanceNeverProcs() {
        assertFalse(attempt(true, false, false, true, 100, 0.0, 0.0));
    }

    @Test
    void nonProcBreaksAreRejectedAtEveryGate() {
        // Disabled bridge.
        assertFalse(attempt(false, false, false, true, 100, 0.005, 0.0));
        // AoE / forceBreak re-entry (same BlockBreakEvent must not count twice).
        assertFalse(attempt(true, true, false, true, 100, 0.005, 0.0));
        // Creative / spectator.
        assertFalse(attempt(true, false, true, true, 100, 0.005, 0.0));
        // Ineligible or player-placed blocks.
        assertFalse(attempt(true, false, false, false, 100, 0.005, 0.0));
        // No silk touch level.
        assertFalse(attempt(true, false, false, true, 0, 0.005, 0.0));
    }
}
