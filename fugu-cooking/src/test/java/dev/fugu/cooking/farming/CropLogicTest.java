package dev.fugu.cooking.farming;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.catalog.IngredientId;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CropLogicTest {
    @Test
    void stageProgressionBoneMealAndHarvestRanges() {
        assertEquals(1, CropLogic.advanceStage(0, 1));
        assertEquals(2, CropLogic.advanceStage(0, 2));
        assertEquals(3, CropLogic.advanceStage(2, 2));
        assertEquals(3, CropLogic.advanceStage(3, 1));
        assertFalse(CropLogic.isMature(2));
        assertTrue(CropLogic.isMature(3));

        Random rng = new Random(42L);
        boolean saw1 = false;
        boolean saw2 = false;
        for (int i = 0; i < 64; i++) {
            int bm = CropLogic.boneMealSteps(rng);
            assertTrue(bm >= 1 && bm <= 2);
            if (bm == 1) saw1 = true;
            if (bm == 2) saw2 = true;

            int ing = CropLogic.harvestIngredientCount(rng);
            int seed = CropLogic.harvestSeedCount(rng);
            assertTrue(ing >= 1 && ing <= 2);
            assertTrue(seed >= 1 && seed <= 2);
        }
        assertTrue(saw1 && saw2);
    }

    @Test
    void catchUpStagesAndNextGrowTiming() {
        long now = 1_000_000L;
        long next = CropLogic.nextGrowAtMs(now, 0, 180);
        assertEquals(now + 180_000L, next);
        assertEquals(Long.MAX_VALUE, CropLogic.nextGrowAtMs(now, 3, 180));

        assertEquals(0, CropLogic.catchUpStages(0, next, now + 100_000L, 180));
        assertEquals(1, CropLogic.catchUpStages(0, next, next, 180));
        assertEquals(2, CropLogic.catchUpStages(0, next, next + 180_000L, 180));
        assertEquals(2, CropLogic.catchUpStages(1, next, next + 500_000L, 180));
    }

    @Test
    void limitAndRaidWorldGuards() {
        assertTrue(CropLogic.canPlantMore(0, 64));
        assertTrue(CropLogic.canPlantMore(63, 64));
        assertFalse(CropLogic.canPlantMore(64, 64));

        assertTrue(CropLogic.isRaidWorld("fugu_raid"));
        assertTrue(CropLogic.isRaidWorld("FUGU_RAID_INSTANCE_1"));
        assertFalse(CropLogic.isRaidWorld("world"));
        assertFalse(CropLogic.isRaidWorld("world_nether"));
    }

    @Test
    void wildSeedDropsCoverAllTwelveCropsAndRespectSilkTouch() {
        Random rng = new Random(123L);
        Set<CropType> seen = EnumSet.noneOf(CropType.class);
        for (int i = 0; i < 4000; i++) {
            CropLogic.rollWildSeedDrop("SHORT_GRASS", false, false, rng).ifPresent(seen::add);
        }
        assertEquals(12, seen.size());

        for (int i = 0; i < 200; i++) {
            assertTrue(CropLogic.rollWildSeedDrop("SHORT_GRASS", false, true, rng).isEmpty());
            assertTrue(CropLogic.rollWildSeedDrop("WHEAT", false, false, rng).isEmpty());
        }

        int matureHits = 0;
        for (int i = 0; i < 400; i++) {
            if (CropLogic.rollWildSeedDrop("WHEAT", true, false, rng).isPresent()) {
                matureHits++;
            }
        }
        assertTrue(matureHits > 20);
    }

    @Test
    void entityAndBlockIngredientDropsMatchDesignTable() {
        Random rng = new Random(99L);
        int cowDrops = 0;
        int pigDrops = 0;
        for (int i = 0; i < 500; i++) {
            Optional<CropLogic.DropRoll> cow = CropLogic.rollEntityDrop("COW", 3, rng);
            if (cow.isPresent()) {
                assertEquals(IngredientId.WAGYU_SIRLOIN, cow.get().ingredient());
                cowDrops++;
            }
            Optional<CropLogic.DropRoll> pig = CropLogic.rollEntityDrop("HOGLIN", 3, rng);
            if (pig.isPresent()) {
                assertEquals(IngredientId.TONKOTSU_BACON, pig.get().ingredient());
                pigDrops++;
            }
            assertTrue(CropLogic.rollEntityDrop("CREEPER", 3, rng).isEmpty());
        }
        assertTrue(cowDrops > 30);
        assertTrue(pigDrops > 40);

        int saltHits = 0;
        int kombuHits = 0;
        int truffleHits = 0;
        for (int i = 0; i < 400; i++) {
            assertTrue(CropLogic.rollBlockIngredientDrop("COPPER_ORE", true, 3, rng).isEmpty());
            assertTrue(CropLogic.rollBlockIngredientDrop("PODZOL", true, 0, rng).isEmpty());

            Optional<CropLogic.DropRoll> salt = CropLogic.rollBlockIngredientDrop("COPPER_ORE", false, 2, rng);
            if (salt.isPresent()) {
                assertEquals(IngredientId.ROCK_SALT, salt.get().ingredient());
                saltHits++;
            }
            Optional<CropLogic.DropRoll> kombu = CropLogic.rollBlockIngredientDrop("KELP", false, 0, rng);
            if (kombu.isPresent()) {
                assertEquals(IngredientId.DASHI_KOMBU, kombu.get().ingredient());
                kombuHits++;
            }
            Optional<CropLogic.DropRoll> truffle = CropLogic.rollBlockIngredientDrop("BROWN_MUSHROOM", false, 0, rng);
            if (truffle.isPresent()) {
                assertEquals(IngredientId.TRUFFLE, truffle.get().ingredient());
                truffleHits++;
            }
        }
        assertTrue(saltHits > 20);
        assertTrue(kombuHits > 20);
        assertTrue(truffleHits > 20);
    }
}
