package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class GachaLevelBandsTest {
    private final GachaLevelBands bands = new GachaLevelBands(90, 10, 2048);

    @Test
    void lowTierCapExactly() {
        assertEquals(List.of(1, 2, 3, 4), bands.mainLevels(GachaTicketItems.Rarity.DIRT));
        assertEquals(List.of(5), bands.upsideLevels(GachaTicketItems.Rarity.DIRT));

        assertEquals(List.of(1, 2, 3, 4, 5, 6), bands.mainLevels(GachaTicketItems.Rarity.POTETO));
        assertEquals(List.of(7), bands.upsideLevels(GachaTicketItems.Rarity.POTETO));

        assertEquals(
                List.of(1, 2, 3, 4, 5, 6, 7, 8, 9), bands.mainLevels(GachaTicketItems.Rarity.COMMON));
        assertEquals(List.of(10), bands.upsideLevels(GachaTicketItems.Rarity.COMMON));
    }

    @Test
    void morimoriUpsideReachesMax() {
        List<Integer> up = bands.upsideLevels(GachaTicketItems.Rarity.MORIMORI);
        assertEquals(1851, up.get(0));
        assertEquals(2048, up.get(up.size() - 1));
    }

    @Test
    void jCurveRisesAcrossRarities() {
        int prevHi = bandHi(GachaTicketItems.Rarity.COMMON);
        for (GachaTicketItems.Rarity rarity :
                List.of(
                        GachaTicketItems.Rarity.UNCOMMON,
                        GachaTicketItems.Rarity.RARE,
                        GachaTicketItems.Rarity.EPIC,
                        GachaTicketItems.Rarity.ULTIMATE,
                        GachaTicketItems.Rarity.LEGENDARY,
                        GachaTicketItems.Rarity.GODLIKE,
                        GachaTicketItems.Rarity.MORIMORI)) {
            int hi = bandHi(rarity);
            assertTrue(hi > prevHi, rarity + " hi=" + hi + " prev=" + prevHi);
            prevHi = hi;
        }
        assertEquals(2048, bandHi(GachaTicketItems.Rarity.MORIMORI));
    }

    @Test
    void forceUpsideAlwaysInUpsideBand() {
        for (int i = 0; i < 50; i++) {
            var roll = bands.roll(GachaTicketItems.Rarity.RARE, true);
            assertTrue(roll.upside());
            assertTrue(bands.upsideLevels(GachaTicketItems.Rarity.RARE).contains(roll.level()));
        }
    }

    @Test
    void approximateNinetyTen() {
        Map<Boolean, Integer> counts = new HashMap<>();
        counts.put(true, 0);
        counts.put(false, 0);
        for (int i = 0; i < 10_000; i++) {
            var roll = bands.roll(GachaTicketItems.Rarity.COMMON, false);
            counts.merge(roll.upside(), 1, Integer::sum);
        }
        int upside = counts.get(true);
        assertTrue(upside > 700 && upside < 1300, "upside count=" + upside);
    }

    @Test
    void allRaritiesHaveNonEmptyDisjointBands() {
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            assertTrue(!bands.mainLevels(rarity).isEmpty(), rarity.name());
            assertTrue(!bands.upsideLevels(rarity).isEmpty(), rarity.name());
            Set<Integer> overlap = new HashSet<>(bands.mainLevels(rarity));
            overlap.retainAll(bands.upsideLevels(rarity));
            assertTrue(overlap.isEmpty(), rarity + " overlap=" + overlap);
        }
    }

    @Test
    void oddsLinesNonEmpty() {
        assertTrue(bands.oddsLines().size() >= 6);
    }

    @Test
    void zeroSideWeightRejected() {
        // B-279 D-8 (EC396): a zero main or upside weight is a config error, not a silent mode.
        assertThrows(IllegalArgumentException.class, () -> new GachaLevelBands(0, 10, 2048));
        assertThrows(IllegalArgumentException.class, () -> new GachaLevelBands(90, 0, 2048));
        assertThrows(IllegalArgumentException.class, () -> new GachaLevelBands(-1, 10, 2048));
        assertThrows(IllegalArgumentException.class, () -> new GachaLevelBands(90, -5, 2048));
    }

    @Test
    void nonIntegerWeightFromConfigRejected() {
        YamlConfiguration textWeight = new YamlConfiguration();
        textWeight.set("level-band-main-weight", "ninety");
        assertThrows(IllegalArgumentException.class, () -> GachaLevelBands.fromConfig(textWeight));

        YamlConfiguration fractional = new YamlConfiguration();
        fractional.set("level-band-upside-weight", 10.5);
        assertThrows(IllegalArgumentException.class, () -> GachaLevelBands.fromConfig(fractional));

        YamlConfiguration zeroSide = new YamlConfiguration();
        zeroSide.set("level-band-main-weight", 0);
        assertThrows(IllegalArgumentException.class, () -> GachaLevelBands.fromConfig(zeroSide));

        // Defaults remain valid (shipped config values are in range).
        assertEquals(90, GachaLevelBands.fromConfig(new YamlConfiguration()).mainWeight());
    }

    @Test
    void oddsLinesExcludeGokujo() {
        // B-279 D-2 (EC84): the gokujo explanation is owned by GokujoPrizePool.oddsLines only.
        for (String line : bands.oddsLines()) {
            assertFalse(line.contains("極上"), line);
        }
    }

    private int bandHi(GachaTicketItems.Rarity rarity) {
        List<Integer> up = bands.upsideLevels(rarity);
        return up.get(up.size() - 1);
    }
}
