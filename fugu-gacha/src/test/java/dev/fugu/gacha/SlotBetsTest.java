package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SlotBetsTest {
    @Test
    void cycleWraps() {
        assertEquals(0, SlotBets.cycle(3, 1, 4));
        assertEquals(3, SlotBets.cycle(0, -1, 4));
        assertEquals(1, SlotBets.cycle(0, 1, 4));
    }

    @Test
    void presetsFallbackWhenNull() {
        assertArrayEquals(new long[] {100L, 1000L, 10_000L, 100_000L, 1_000_000L}, SlotBets.presets(null));
    }

    @Test
    void indexOfKnownStake() {
        long[] presets = {100L, 1000L, 10_000L};
        assertEquals(1, SlotBets.indexOf(presets, 1000L));
        assertEquals(0, SlotBets.indexOf(presets, 999L));
    }
}
