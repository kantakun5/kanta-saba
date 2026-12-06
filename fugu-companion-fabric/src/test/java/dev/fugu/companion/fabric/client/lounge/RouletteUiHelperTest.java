package dev.fugu.companion.fabric.client.lounge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RouletteUiHelperTest {

    @Test
    void furnitureTitleJpSupportsRoulette() {
        assertEquals("ルーレットテーブル", LoungeCardRenderer.furnitureTitleJp("ROULETTE_TABLE"));
        assertEquals("ルーレットテーブル", LoungeCardRenderer.furnitureTitleJp("ROULETTE"));
    }

    @Test
    void chipLabelFormattingMatchesExpectedDenominations() {
        assertEquals("100", FuguRouletteScreen.formatChipLabel(100L));
        assertEquals("500", FuguRouletteScreen.formatChipLabel(500L));
        assertEquals("1k", FuguRouletteScreen.formatChipLabel(1_000L));
        assertEquals("1.5k", FuguRouletteScreen.formatChipLabel(1_500L));
        assertEquals("5k", FuguRouletteScreen.formatChipLabel(5_000L));
        assertEquals("10k", FuguRouletteScreen.formatChipLabel(10_000L));
        assertEquals("50k", FuguRouletteScreen.formatChipLabel(50_000L));
    }

    @Test
    void chipColorTiersAreDistinctAndNonZero() {
        long[] denoms = {100L, 500L, 1_000L, 5_000L, 10_000L};
        Set<Integer> colors = new HashSet<>();
        for (long d : denoms) {
            int argb = FuguRouletteScreen.chipColorForAmount(d);
            assertNotEquals(0, argb);
            assertEquals(0xFF000000, argb & 0xFF000000);
            colors.add(argb);
        }
        assertEquals(denoms.length, colors.size());
    }
}
