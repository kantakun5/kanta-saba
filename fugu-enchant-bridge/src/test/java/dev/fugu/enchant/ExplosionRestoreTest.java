package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** B-131 PC-02: restored blocks are cleared; failed restores are left for vanilla. */
final class ExplosionRestoreTest {
    @Test
    void successfullyRestoredBlockIsClearedWithoutVanillaDrop() {
        assertEquals(
                ExplosionRestore.Action.CLEAR_BLOCK, ExplosionRestore.decide(true));
    }

    @Test
    void failedRestoreIsLeftForVanillaSoTheItemIsNotLost() {
        assertEquals(
                ExplosionRestore.Action.LEAVE_FOR_VANILLA, ExplosionRestore.decide(false));
    }
}
