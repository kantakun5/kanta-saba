package dev.fugu.cooking.feast;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.feast.FeastLogic.GatheringBonusOutcome;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FeastLogicTest {
    @Test
    void enforcesMaxFeastsLimitAndRaidWorldBlock() {
        assertTrue(FeastLogic.canPlaceMore(0, 4));
        assertTrue(FeastLogic.canPlaceMore(3, 4));
        assertFalse(FeastLogic.canPlaceMore(4, 4));
        assertFalse(FeastLogic.canPlaceMore(5, 4));

        assertTrue(FeastLogic.isRaidWorld("fugu_raid"));
        assertTrue(FeastLogic.isRaidWorld("FUGU_RAID_INSTANCE_2"));
        assertFalse(FeastLogic.isRaidWorld("world"));
        assertFalse(FeastLogic.isRaidWorld("world_nether"));
        assertFalse(FeastLogic.isRaidWorld(null));
    }

    @Test
    void enforcesThreeSecondEatDebounce() {
        long debounceMs = FeastLogic.DEFAULT_EAT_DEBOUNCE_MS;
        assertTrue(FeastLogic.canEatNow(-1L, 1_000L, debounceMs));
        assertFalse(FeastLogic.canEatNow(1_000L, 1_000L, debounceMs));
        assertFalse(FeastLogic.canEatNow(1_000L, 3_999L, debounceMs));
        assertTrue(FeastLogic.canEatNow(1_000L, 4_000L, debounceMs));
        assertTrue(FeastLogic.canEatNow(1_000L, 10_000L, debounceMs));
        assertEquals(1_500L, FeastLogic.remainingDebounceMs(1_000L, 2_500L, debounceMs));
        assertEquals(0L, FeastLogic.remainingDebounceMs(1_000L, 4_000L, debounceMs));
    }

    @Test
    void resolvesProgressiveFeastModelsForStandardPlattersAiPlattersAndThreeStarDishes() {
        assertEquals(
                "feast_demon_king_feast_full",
                FeastLogic.resolveFeastModelId("demon_king_feast", "", 6, 6));
        assertEquals(
                "feast_demon_king_feast_full",
                FeastLogic.resolveFeastModelId("demon_king_feast", "", 5, 6));
        assertEquals(
                "feast_demon_king_feast_mid",
                FeastLogic.resolveFeastModelId("demon_king_feast", "", 3, 6));
        assertEquals(
                "feast_demon_king_feast_low",
                FeastLogic.resolveFeastModelId("demon_king_feast", "", 2, 6));
        assertEquals(
                "feast_fugu_nabe_party_low",
                FeastLogic.resolveFeastModelId("fugu_nabe_party", "", 1, 6));

        assertEquals("vessel_platter", FeastLogic.resolveFeastModelId("ai:123456abcdef", "platter", 6, 6));
        assertEquals("vessel_platter_mid", FeastLogic.resolveFeastModelId("ai:123456abcdef", "platter", 3, 6));
        assertEquals("vessel_platter_low", FeastLogic.resolveFeastModelId("ai:123456abcdef", "platter", 1, 6));

        assertEquals("dish_fugu_sashimi", FeastLogic.resolveFeastModelId("fugu_sashimi", "", 6, 6));
        assertEquals("vessel_donabe", FeastLogic.resolveFeastModelId("ai:999999abcdef", "donabe", 6, 6));
    }

    @Test
    void activatesGatheringBonusAtTwoDistinctPlayersAndCapsAt600Seconds() {
        String p1 = UUID.randomUUID().toString();
        String p2 = UUID.randomUUID().toString();
        String p3 = UUID.randomUUID().toString();

        GatheringBonusOutcome first = FeastLogic.evaluateGathering(List.of(), p1, 120);
        assertFalse(first.active());
        assertFalse(first.newlyActivated());
        assertEquals(0, first.bonusSeconds());
        assertEquals(1, first.updatedEaters().size());

        GatheringBonusOutcome repeatFirst = FeastLogic.evaluateGathering(first.updatedEaters(), p1, 120);
        assertFalse(repeatFirst.active());
        assertFalse(repeatFirst.newlyActivated());
        assertEquals(1, repeatFirst.updatedEaters().size());

        GatheringBonusOutcome second = FeastLogic.evaluateGathering(repeatFirst.updatedEaters(), p2, 120);
        assertTrue(second.active());
        assertTrue(second.newlyActivated());
        assertEquals(120, second.bonusSeconds());
        assertEquals(2, second.updatedEaters().size());

        GatheringBonusOutcome third = FeastLogic.evaluateGathering(second.updatedEaters(), p3, 120);
        assertTrue(third.active());
        assertFalse(third.newlyActivated());
        assertEquals(120, third.bonusSeconds());
        assertEquals(3, third.updatedEaters().size());

        assertEquals(420, FeastLogic.clampBonusDurationSeconds(300, 120));
        assertEquals(600, FeastLogic.clampBonusDurationSeconds(520, 120));
        assertEquals(600, FeastLogic.clampBonusDurationSeconds(600, 120));
    }

    @Test
    void allowsReclaimOnlyByOwnerWhenUntouched() {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        assertTrue(FeastLogic.canOwnerReclaim(owner, owner, 6, 6));
        assertFalse(FeastLogic.canOwnerReclaim(owner, owner, 5, 6));
        assertFalse(FeastLogic.canOwnerReclaim(owner, owner, 0, 6));
        assertFalse(FeastLogic.canOwnerReclaim(owner, other, 6, 6));
        assertFalse(FeastLogic.canOwnerReclaim((UUID) null, owner, 6, 6));
        assertFalse(FeastLogic.canOwnerReclaim(owner, null, 6, 6));
    }
}
