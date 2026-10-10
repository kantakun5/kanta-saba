package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class GokujoPrizePoolTest {
    @Test
    void defaultsFromEmptyConfig() {
        GokujoPrizePool pool = GokujoPrizePool.fromConfig(new YamlConfiguration());
        assertEquals(0.0001, pool.winChancePercent(), 1e-12);
        assertEquals(4, pool.prizes().size());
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
