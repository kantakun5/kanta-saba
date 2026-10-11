package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CraftLevelTest {
    private final int[] thresholds = CraftTables.defaults().thresholds();

    @Test
    void thresholdsFollowThePlan() {
        assertEquals(1, CraftLevel.level(0, thresholds));
        assertEquals(1, CraftLevel.level(19, thresholds));
        assertEquals(2, CraftLevel.level(20, thresholds));
        assertEquals(2, CraftLevel.level(59, thresholds));
        assertEquals(3, CraftLevel.level(60, thresholds));
        assertEquals(3, CraftLevel.level(149, thresholds));
        assertEquals(4, CraftLevel.level(150, thresholds));
        assertEquals(4, CraftLevel.level(299, thresholds));
        assertEquals(5, CraftLevel.level(300, thresholds));
        assertEquals(5, CraftLevel.level(10_000, thresholds));
        assertEquals(1, CraftLevel.level(-3, thresholds));
    }

    @Test
    void craftsToNextUsesTheFollowingThreshold() {
        assertEquals(20, CraftLevel.craftsToNext(0, thresholds));
        assertEquals(1, CraftLevel.craftsToNext(19, thresholds));
        assertEquals(40, CraftLevel.craftsToNext(20, thresholds));
        assertEquals(90, CraftLevel.craftsToNext(60, thresholds));
        assertEquals(150, CraftLevel.craftsToNext(150, thresholds));
        assertEquals(1, CraftLevel.craftsToNext(299, thresholds));
        assertEquals(0, CraftLevel.craftsToNext(300, thresholds));
        assertEquals(0, CraftLevel.craftsToNext(301, thresholds));
    }

    @Test
    void levelOneIsNeverAnnouncedAndEachNewLevelIsOnce() {
        assertEquals(List.of(), CraftLevel.levelsToAnnounce(0, 1));
        assertEquals(List.of(), CraftLevel.levelsToAnnounce(1, 1));
        assertEquals(List.of(2), CraftLevel.levelsToAnnounce(1, 2));
        assertEquals(List.of(2, 3, 4, 5), CraftLevel.levelsToAnnounce(1, 5));
        assertEquals(List.of(), CraftLevel.levelsToAnnounce(4, 4));
        assertEquals(List.of(5), CraftLevel.levelsToAnnounce(4, 5));
    }

    @Test
    void theCraftThatReachesLevelTwoWasRolledAtLevelOne() {
        int count = 19;
        assertEquals(1, CraftLevel.level(count, thresholds));
        count++;
        assertEquals(2, CraftLevel.level(count, thresholds));
        assertEquals(List.of(2), CraftLevel.levelsToAnnounce(1, CraftLevel.level(count, thresholds)));
        assertTrue(CraftLevel.level(20, thresholds) > CraftLevel.level(19, thresholds));
    }
}
