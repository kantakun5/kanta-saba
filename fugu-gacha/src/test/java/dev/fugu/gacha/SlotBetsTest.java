package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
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
        assertArrayEquals(new long[] {10_000L, 100_000L, 1_000_000L}, SlotBets.presets(null));
    }

    @Test
    void presetsFiltersBelowMinStakeAndFallsBackWhenAllFiltered() {
        YamlConfiguration legacy = new YamlConfiguration();
        legacy.set("slot-bet-presets-minor", List.of(100L, 1000L, 10_000L, 100_000L, 1_000_000L));
        assertArrayEquals(
                new long[] {10_000L, 100_000L, 1_000_000L}, SlotBets.presets(legacy));

        YamlConfiguration allTooSmall = new YamlConfiguration();
        allTooSmall.set("slot-min-stake-minor", 50_000L);
        allTooSmall.set("slot-bet-presets-minor", List.of(100L, 10_000L));
        assertArrayEquals(new long[] {50_000L}, SlotBets.presets(allTooSmall));

        YamlConfiguration emptyWithMin = new YamlConfiguration();
        emptyWithMin.set("slot-min-stake-minor", 50_000L);
        assertArrayEquals(new long[] {100_000L, 1_000_000L}, SlotBets.presets(emptyWithMin));
    }

    @Test
    void indexOfKnownStake() {
        long[] presets = {100L, 1000L, 10_000L};
        assertEquals(1, SlotBets.indexOf(presets, 1000L));
        assertEquals(0, SlotBets.indexOf(presets, 999L));
    }
}
