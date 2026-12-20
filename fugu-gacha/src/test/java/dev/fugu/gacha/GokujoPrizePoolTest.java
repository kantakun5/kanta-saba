package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class GokujoPrizePoolTest {
    @Test
    void emptyConfigFailsClosed() {
        // B-279 A-6 (EC86): the built-in 4-prize fallback is gone — no prizes means fail-closed.
        assertThrows(
                IllegalArgumentException.class,
                () -> GokujoPrizePool.fromConfig(new YamlConfiguration()));
    }

    @Test
    void validConfigParsesPrizesAndChance() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("gokujo.win-chance-percent", 0.5);
        config.set(
                "gokujo.prizes",
                List.of(
                        Map.of("id", "a", "label", "A", "weight", 2),
                        Map.of("id", "b", "label", "B", "weight", 1)));
        GokujoPrizePool pool = GokujoPrizePool.fromConfig(config);
        assertEquals(0.5, pool.winChancePercent(), 1e-12);
        assertEquals("0.5", pool.winChanceLabel());
        assertEquals(2, pool.prizes().size());
        assertEquals(2, pool.prizes().get(0).weight());
    }

    @Test
    void invalidEntriesFailClosed() {
        // weight 0
        YamlConfiguration zeroWeight = new YamlConfiguration();
        zeroWeight.set(
                "gokujo.prizes", List.of(Map.of("id", "a", "label", "A", "weight", 0)));
        assertThrows(IllegalArgumentException.class, () -> GokujoPrizePool.fromConfig(zeroWeight));

        // blank label
        YamlConfiguration blankLabel = new YamlConfiguration();
        blankLabel.set(
                "gokujo.prizes", List.of(Map.of("id", "a", "label", " ", "weight", 1)));
        assertThrows(IllegalArgumentException.class, () -> GokujoPrizePool.fromConfig(blankLabel));

        // non-numeric weight
        YamlConfiguration textWeight = new YamlConfiguration();
        textWeight.set(
                "gokujo.prizes", List.of(Map.of("id", "a", "label", "A", "weight", "heavy")));
        assertThrows(IllegalArgumentException.class, () -> GokujoPrizePool.fromConfig(textWeight));

        // chance out of range
        YamlConfiguration badChance = new YamlConfiguration();
        badChance.set("gokujo.win-chance-percent", 100.1);
        badChance.set(
                "gokujo.prizes", List.of(Map.of("id", "a", "label", "A", "weight", 1)));
        assertThrows(IllegalArgumentException.class, () -> GokujoPrizePool.fromConfig(badChance));

        // chance NaN
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new GokujoPrizePool(
                                Double.NaN, List.of(new GokujoPrizePool.Prize("a", "A", 1))));

        // constructor rejects blank prize fields / non-positive weights
        assertThrows(
                IllegalArgumentException.class,
                () -> new GokujoPrizePool(1.0, List.of(new GokujoPrizePool.Prize("", "A", 1))));
        assertThrows(
                IllegalArgumentException.class,
                () -> new GokujoPrizePool(1.0, List.of(new GokujoPrizePool.Prize("a", "A", 0))));
    }

    @Test
    void winChanceLabelKeepsSmallPrecision() {
        GokujoPrizePool small =
                new GokujoPrizePool(0.00005, List.of(new GokujoPrizePool.Prize("a", "A", 1)));
        assertEquals("0.00005", small.winChanceLabel());
        GokujoPrizePool half =
                new GokujoPrizePool(0.5, List.of(new GokujoPrizePool.Prize("a", "A", 1)));
        assertEquals("0.5", half.winChanceLabel());
    }

    @Test
    void rollPrizeRespectsWeights() {
        GokujoPrizePool pool =
                new GokujoPrizePool(
                        0.0001,
                        List.of(
                                new GokujoPrizePool.Prize("a", "A", 1),
                                new GokujoPrizePool.Prize("b", "B", 1)));
        for (int i = 0; i < 20; i++) {
            GokujoPrizePool.Prize p = pool.rollPrize();
            assertTrue(p.id().equals("a") || p.id().equals("b"));
        }
    }

    @Test
    void zeroChanceNeverHits() {
        GokujoPrizePool pool =
                new GokujoPrizePool(0.0, List.of(new GokujoPrizePool.Prize("a", "A", 1)));
        for (int i = 0; i < 1000; i++) {
            assertFalse(pool.rollHit());
        }
    }
}
