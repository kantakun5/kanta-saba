package dev.fugu.life.placed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import dev.fugu.life.placed.LifeContainerLotModel.BrewLot;
import dev.fugu.life.placed.LifeContainerLotModel.FurnaceLot;

class LifeContainerLotModelTest {

    private static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID OTHER = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final String FURNACE = "11111111-1111-1111-1111-111111111111:10:64:-5";
    private static final String STAND = "11111111-1111-1111-1111-111111111111:1:64:2";

    @Test
    void defaultFurnaceInputsAreThe22LockedMaterials() {
        Set<String> expected = Set.of(
                "COAL_ORE", "DEEPSLATE_COAL_ORE", "COPPER_ORE", "DEEPSLATE_COPPER_ORE",
                "IRON_ORE", "DEEPSLATE_IRON_ORE", "NETHER_QUARTZ_ORE",
                "GOLD_ORE", "DEEPSLATE_GOLD_ORE", "NETHER_GOLD_ORE",
                "REDSTONE_ORE", "DEEPSLATE_REDSTONE_ORE", "LAPIS_ORE", "DEEPSLATE_LAPIS_ORE",
                "DIAMOND_ORE", "DEEPSLATE_DIAMOND_ORE", "EMERALD_ORE", "DEEPSLATE_EMERALD_ORE",
                "ANCIENT_DEBRIS", "RAW_IRON", "RAW_COPPER", "RAW_GOLD");
        assertEquals(expected, LifeContainerLotModel.DEFAULT_FURNACE_INPUTS);
        assertEquals(22, LifeContainerLotModel.DEFAULT_FURNACE_INPUTS.size());
        assertEquals(64, LifeContainerLotModel.MAX_FURNACE_INPUT_PER_LOT);
        assertEquals(3, LifeContainerLotModel.MAX_BREW_BOTTLES_PER_LOT);
        assertEquals(256, LifeContainerLotModel.MAX_LOTS_PER_MODEL);
    }

    @Test
    void registerRejectsIneligibleAndInvalidInputWithoutThrowing() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        assertNull(model.registerOrExtendFurnaceLot(OWNER, FURNACE, "STONE", 1));
        assertNull(model.registerOrExtendFurnaceLot(OWNER, FURNACE, "COAL", 1));
        assertNull(model.registerOrExtendFurnaceLot(OWNER, FURNACE, "DIAMOND", 1));
        assertNull(model.registerOrExtendFurnaceLot(null, FURNACE, "RAW_IRON", 1));
        assertNull(model.registerOrExtendFurnaceLot(OWNER, null, "RAW_IRON", 1));
        assertNull(model.registerOrExtendFurnaceLot(OWNER, "  ", "RAW_IRON", 1));
        assertNull(model.registerOrExtendFurnaceLot(OWNER, FURNACE, null, 1));
        assertNull(model.registerOrExtendFurnaceLot(OWNER, FURNACE, " ", 1));
        assertNull(model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_IRON", 0));
        assertNull(model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_IRON", -3));
        assertNull(model.registerOrExtendFurnaceLot(OWNER, "bad|id", "RAW_IRON", 1));
        assertNull(model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW|IRON", 1));
        assertNull(model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_IRON\nX", 1));
        assertTrue(model.furnaceLots().isEmpty());
    }

    @Test
    void registerNormalisesMaterialKeyAndClampsNewLotTo64() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot lot = model.registerOrExtendFurnaceLot(OWNER, FURNACE, " raw_iron ", 100);
        assertNotNull(lot);
        assertEquals("RAW_IRON", lot.inputKey());
        assertEquals(64, lot.inputCount());
        assertEquals(64, lot.availableInput());
        assertEquals(0, lot.producedCount());
        assertEquals(0, lot.claimedCount());
        assertEquals(0, lot.remainingUnclaimed());
        assertNull(lot.outputKey());
    }

    @Test
    void registerExtendsLatestLotWithinCapAndStartsNewLotBeyondCap() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot first = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "IRON_ORE", 60);
        FurnaceLot extended = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "iron_ore", 4);
        assertEquals(first.lotId(), extended.lotId());
        assertEquals(64, first.inputCount());
        assertEquals(64, first.availableInput());
        assertEquals(1, model.furnaceLots().size());

        FurnaceLot second = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "IRON_ORE", 1);
        assertNotEquals(first.lotId(), second.lotId());
        assertEquals(1, second.inputCount());
        assertEquals(1, second.availableInput());
        assertEquals(List.of(first, second), model.furnaceLots());

        // a different owner or material does not extend the existing lot
        FurnaceLot otherOwner = model.registerOrExtendFurnaceLot(OTHER, FURNACE, "IRON_ORE", 2);
        assertNotEquals(second.lotId(), otherOwner.lotId());
        FurnaceLot otherMaterial = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_GOLD", 2);
        assertNotEquals(second.lotId(), otherMaterial.lotId());
    }

    @Test
    void registerExtendsEvenAfterProductionWhileWithinCap() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot lot = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_COPPER", 5);
        model.recordFurnaceProduced(FURNACE, "RAW_COPPER", "COPPER_INGOT", 2);
        assertEquals(3, lot.availableInput());
        FurnaceLot same = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_COPPER", 3);
        assertEquals(lot.lotId(), same.lotId());
        assertEquals(8, lot.inputCount());
        assertEquals(6, lot.availableInput());
        assertEquals(2, lot.producedCount());
    }

    @Test
    void registerCapCheckIsOverflowSafeForHugeCounts() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot first = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_IRON", 60);
        // 60 + Integer.MAX_VALUE would overflow int; must not extend, new clamped lot instead
        FurnaceLot second = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_IRON", Integer.MAX_VALUE);
        assertNotEquals(first.lotId(), second.lotId());
        assertEquals(60, first.inputCount());
        assertEquals(60, first.availableInput());
        assertEquals(64, second.inputCount());
        assertEquals(64, second.availableInput());
        assertNull(model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", Integer.MAX_VALUE));
        assertEquals(0, first.producedCount());
        assertEquals(0, second.producedCount());
    }

    @Test
    void recordFurnaceProducedFallsBackNewestToOldestAndSetsOutput() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot first = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "GOLD_ORE", 64);
        FurnaceLot second = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "GOLD_ORE", 10);
        FurnaceLot recorded = model.recordFurnaceProduced(FURNACE, "gold_ore", "gold_ingot", 4);
        assertEquals(second.lotId(), recorded.lotId());
        assertEquals(0, first.producedCount());
        assertEquals(4, second.producedCount());
        assertEquals(6, second.availableInput());
        assertEquals("GOLD_INGOT", second.outputKey());
        // blank output keeps the existing key
        model.recordFurnaceProduced(FURNACE, "GOLD_ORE", " ", 1);
        assertEquals("GOLD_INGOT", second.outputKey());
        assertEquals(5, second.producedCount());
        // fill the newest lot, then production falls back to the older lot
        model.recordFurnaceProduced(FURNACE, "GOLD_ORE", "GOLD_INGOT", 5);
        assertEquals(10, second.producedCount());
        assertEquals(0, second.availableInput());
        FurnaceLot fallback = model.recordFurnaceProduced(FURNACE, "GOLD_ORE", "gold_ingot", 4);
        assertEquals(first.lotId(), fallback.lotId());
        assertEquals(4, first.producedCount());
        assertEquals(60, first.availableInput());
        assertEquals("GOLD_INGOT", first.outputKey());
    }

    @Test
    void manualFurnaceRemovalLimitsProductionToStillAvailableInput() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot lot = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_IRON", 64);
        assertEquals(63, model.recordManualFurnaceRemoval(FURNACE, "raw_iron", 63));
        assertEquals(1, lot.availableInput());
        assertEquals(64, lot.inputCount());
        assertEquals(0, lot.producedCount());
        // hopper refill smelts more than the one manually left item: only 1 attributable
        assertNull(model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", 2));
        assertEquals(0, lot.producedCount());
        assertEquals(1, lot.availableInput());
        assertNotNull(model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", 1));
        assertEquals(1, lot.producedCount());
        assertEquals(0, lot.availableInput());
        assertNull(model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", 1));
    }

    @Test
    void manualFurnaceRemovalWalksNewestToOldestAndRejectsInvalid() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot first = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_GOLD", 64);
        FurnaceLot second = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_GOLD", 10);
        assertEquals(0, model.recordManualFurnaceRemoval(FURNACE, "RAW_GOLD", 0));
        assertEquals(0, model.recordManualFurnaceRemoval(FURNACE, "RAW_GOLD", -2));
        assertEquals(0, model.recordManualFurnaceRemoval(null, "RAW_GOLD", 1));
        assertEquals(0, model.recordManualFurnaceRemoval(FURNACE, null, 1));
        assertEquals(0, model.recordManualFurnaceRemoval("other", "RAW_GOLD", 1));
        assertEquals(0, model.recordManualFurnaceRemoval(FURNACE, "STONE", 1));
        assertEquals(15, model.recordManualFurnaceRemoval(FURNACE, "RAW_GOLD", 15));
        assertEquals(0, second.availableInput());
        assertEquals(59, first.availableInput());
        assertEquals(64, first.inputCount());
        assertEquals(10, second.inputCount());
        // over-removal is clamped to what is actually available, overflow-safe
        assertEquals(59, model.recordManualFurnaceRemoval(FURNACE, "RAW_GOLD", Integer.MAX_VALUE));
        assertEquals(0, first.availableInput());
        assertEquals(0, model.recordManualFurnaceRemoval(FURNACE, "RAW_GOLD", 1));
    }

    @Test
    void recordFurnaceProducedRejectsOverflowAndInvalidWithoutPartialAdd() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot lot = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_IRON", 3);
        assertNull(model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", 4));
        assertEquals(0, lot.producedCount());
        assertNull(model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", 0));
        assertNull(model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", -1));
        assertNull(model.recordFurnaceProduced(null, "RAW_IRON", "IRON_INGOT", 1));
        assertNull(model.recordFurnaceProduced(FURNACE, null, "IRON_INGOT", 1));
        assertNull(model.recordFurnaceProduced("other-furnace", "RAW_IRON", "IRON_INGOT", 1));
        assertNull(model.recordFurnaceProduced(FURNACE, "RAW_GOLD", "GOLD_INGOT", 1));
        assertNotNull(model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", 3));
        assertEquals(0, lot.availableInput());
        assertNull(model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", 1));
        assertEquals(3, lot.producedCount());
    }

    @Test
    void claimFurnaceEnforcesOwnerFurnacePartialAndClamp() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot lot = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_IRON", 10);
        assertEquals(0, model.claimFurnace(lot.lotId(), FURNACE, OWNER, 1)); // nothing produced
        model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", 7);
        assertEquals(0, model.claimFurnace(lot.lotId(), FURNACE, OTHER, 3)); // wrong owner
        assertEquals(0, model.claimFurnace(lot.lotId(), "other", OWNER, 3)); // wrong furnace
        assertEquals(0, model.claimFurnace(UUID.randomUUID(), FURNACE, OWNER, 3)); // unknown lot
        assertEquals(0, model.claimFurnace(null, FURNACE, OWNER, 3));
        assertEquals(0, model.claimFurnace(lot.lotId(), FURNACE, OWNER, 0));
        assertEquals(3, model.claimFurnace(lot.lotId(), FURNACE, OWNER, 3)); // partial
        assertEquals(4, model.claimFurnace(lot.lotId(), FURNACE, OWNER, 99)); // clamped to remainder
        assertEquals(0, model.claimFurnace(lot.lotId(), FURNACE, OWNER, 1)); // exhausted
        assertEquals(7, lot.claimedCount());
        assertEquals(0, lot.remainingUnclaimed());
    }

    @Test
    void repeatedClaimsAfterSplitAndMergeNeverExceedProduced() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot lot = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "ANCIENT_DEBRIS", 4);
        model.recordFurnaceProduced(FURNACE, "ANCIENT_DEBRIS", "NETHERITE_SCRAP", 4);
        int total = 0;
        for (int moved : new int[] {1, 1, 2, 5, 1}) {
            total += model.claimFurnace(lot.lotId(), FURNACE, OWNER, moved);
        }
        assertEquals(4, total);
        assertTrue(lot.claimedCount() <= lot.producedCount());
        assertEquals(0, model.remainingUnclaimedFor(OWNER, FURNACE));
    }

    @Test
    void brewEnsureSetsCurrentBottleCountWhileUnproducedAndClampsTo3() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        BrewLot lot = model.ensureBrewLot(OWNER, STAND, "blaze_powder", 0);
        assertNotNull(lot);
        assertEquals("BLAZE_POWDER", lot.ingredientKey());
        assertEquals(0, lot.bottleCount());
        BrewLot grown = model.ensureBrewLot(OWNER, STAND, "BLAZE_POWDER", 2);
        assertEquals(lot.lotId(), grown.lotId());
        assertEquals(2, lot.bottleCount());
        BrewLot clamped = model.ensureBrewLot(OWNER, STAND, "blaze_powder", 99);
        assertEquals(lot.lotId(), clamped.lotId());
        assertEquals(3, lot.bottleCount());
        // current count is set (not monotonic max): a manual take-out shrinks it
        model.ensureBrewLot(OWNER, STAND, "BLAZE_POWDER", 1);
        assertEquals(1, lot.bottleCount());
        assertEquals(1, model.brewLots().size());
        // negative counts are invalid and leave the lot untouched
        assertNull(model.ensureBrewLot(OWNER, STAND, "BLAZE_POWDER", -1));
        assertEquals(1, lot.bottleCount());
    }

    @Test
    void brewEnsureRejectsInvalidAndStartsNewLotAfterProduction() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        assertNull(model.ensureBrewLot(null, STAND, "SUGAR", 1));
        assertNull(model.ensureBrewLot(OWNER, null, "SUGAR", 1));
        assertNull(model.ensureBrewLot(OWNER, " ", "SUGAR", 1));
        assertNull(model.ensureBrewLot(OWNER, STAND, null, 1));
        assertNull(model.ensureBrewLot(OWNER, STAND, " ", 1));
        assertNull(model.ensureBrewLot(OWNER, STAND, "SUGAR", -1));
        assertNull(model.ensureBrewLot(OWNER, "bad|stand", "SUGAR", 1));
        assertNull(model.ensureBrewLot(OWNER, STAND, "bad|ingredient", 1));
        assertTrue(model.brewLots().isEmpty());

        BrewLot first = model.ensureBrewLot(OWNER, STAND, "SUGAR", 2);
        model.recordBrewProduced(STAND, "SUGAR", 2);
        BrewLot next = model.ensureBrewLot(OWNER, STAND, "SUGAR", 3);
        assertNotEquals(first.lotId(), next.lotId());
        assertEquals(3, next.bottleCount());
        assertEquals(0, next.producedCount());
        assertEquals(2, model.brewLots().size());
    }

    @Test
    void recordBrewProducedEnforcesCapacityWithoutPartialAdd() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        BrewLot lot = model.ensureBrewLot(OWNER, STAND, "GLISTERING_MELON", 2);
        assertNull(model.recordBrewProduced(STAND, "GLISTERING_MELON", 3));
        assertEquals(0, lot.producedCount());
        assertNull(model.recordBrewProduced(STAND, "GLISTERING_MELON", 0));
        assertNull(model.recordBrewProduced(STAND, "SUGAR", 1)); // ingredient mismatch
        assertNull(model.recordBrewProduced("other-stand", "GLISTERING_MELON", 1));
        assertNotNull(model.recordBrewProduced(STAND, "glistering_melon", 2));
        assertEquals(2, lot.producedCount());
        assertNull(model.recordBrewProduced(STAND, "GLISTERING_MELON", 1));
        assertEquals(2, lot.producedCount());

        // stand-only overload targets the same latest lot
        LifeContainerLotModel other = new LifeContainerLotModel();
        BrewLot second = other.ensureBrewLot(OWNER, STAND, "SUGAR", 3);
        assertEquals(second.lotId(), other.recordBrewProduced(STAND, 1, null).lotId());
        assertEquals(1, second.producedCount());
        assertNull(other.recordBrewProduced(STAND, 3, "POTION"));
        assertEquals(1, second.producedCount());
    }

    @Test
    void recordBrewProducedFallsBackNewestToOldest() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        BrewLot older = model.ensureBrewLot(OWNER, STAND, "SUGAR", 3);
        BrewLot newest = model.ensureBrewLot(OTHER, STAND, "SUGAR", 2);
        assertEquals(newest.lotId(), model.recordBrewProduced(STAND, "SUGAR", 2).lotId());
        assertEquals(0, older.producedCount());
        // newest is full: the next completion falls back to the older lot
        assertEquals(older.lotId(), model.recordBrewProduced(STAND, "SUGAR", 1).lotId());
        assertEquals(1, older.producedCount());
        assertNull(model.recordBrewProduced(STAND, "SUGAR", 3));
        assertEquals(1, older.producedCount());

        // stand-only overload also falls back across ingredients
        LifeContainerLotModel other = new LifeContainerLotModel();
        BrewLot first = other.ensureBrewLot(OWNER, STAND, "SUGAR", 3);
        BrewLot last = other.ensureBrewLot(OTHER, STAND, "BLAZE_POWDER", 1);
        assertEquals(last.lotId(), other.recordBrewProduced(STAND, 1, null).lotId());
        assertEquals(first.lotId(), other.recordBrewProduced(STAND, 1, "POTION").lotId());
        assertEquals(1, first.producedCount());
    }

    @Test
    void manualBrewBottleRemovalShrinksCapacityAndNeverBelowProduced() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        BrewLot lot = model.ensureBrewLot(OWNER, STAND, "SUGAR", 3);
        assertEquals(2, model.recordManualBrewBottleRemoval(STAND, 2));
        assertEquals(1, lot.bottleCount());
        // bottles staged -> taken out -> hopper refills: only 1 attributable bottle remains
        assertNull(model.recordBrewProduced(STAND, "SUGAR", 3));
        assertEquals(0, lot.producedCount());
        assertNotNull(model.recordBrewProduced(STAND, "SUGAR", 1));
        // produced capacity can no longer be removed
        assertEquals(0, model.recordManualBrewBottleRemoval(STAND, 1));
        assertEquals(1, lot.bottleCount());
        assertEquals(0, model.recordManualBrewBottleRemoval(STAND, 0));
        assertEquals(0, model.recordManualBrewBottleRemoval(null, 1));
        assertEquals(0, model.recordManualBrewBottleRemoval(STAND, -1));
    }

    @Test
    void manualBrewBottleRemovalWalksNewestToOldest() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        BrewLot older = model.ensureBrewLot(OWNER, STAND, "SUGAR", 3);
        BrewLot newest = model.ensureBrewLot(OTHER, STAND, "BLAZE_POWDER", 2);
        assertEquals(4, model.recordManualBrewBottleRemoval(STAND, 4));
        assertEquals(0, newest.bottleCount());
        assertEquals(1, older.bottleCount());
        // overflow-safe clamp to actually removable bottles
        assertEquals(1, model.recordManualBrewBottleRemoval(STAND, Integer.MAX_VALUE));
        assertEquals(0, older.bottleCount());
        assertEquals(0, model.recordManualBrewBottleRemoval(STAND, 1));
    }

    @Test
    void claimBrewEnforcesOwnerStandPartialAndClamp() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        BrewLot lot = model.ensureBrewLot(OWNER, STAND, "SUGAR", 3);
        assertEquals(0, model.claimBrew(lot.lotId(), STAND, OWNER, 1)); // nothing produced
        model.recordBrewProduced(STAND, "SUGAR", 3);
        assertEquals(0, model.claimBrew(lot.lotId(), STAND, OTHER, 1));
        assertEquals(0, model.claimBrew(lot.lotId(), "other", OWNER, 1));
        assertEquals(0, model.claimBrew(UUID.randomUUID(), STAND, OWNER, 1));
        assertEquals(0, model.claimBrew(lot.lotId(), STAND, OWNER, 0));
        assertEquals(1, model.claimBrew(lot.lotId(), STAND, OWNER, 1));
        assertEquals(2, model.claimBrew(lot.lotId(), STAND, OWNER, 99));
        assertEquals(0, model.claimBrew(lot.lotId(), STAND, OWNER, 1));
        assertEquals(3, lot.claimedCount());
        assertEquals(0, model.remainingUnclaimedBrewFor(OWNER, STAND));
    }

    @Test
    void encodeDecodeRoundTripPreservesIdsAndCounters() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot furnace = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "raw_iron", 10);
        model.recordFurnaceProduced(FURNACE, "RAW_IRON", "iron_ingot", 6);
        model.claimFurnace(furnace.lotId(), FURNACE, OWNER, 2);
        BrewLot brew = model.ensureBrewLot(OWNER, STAND, "sugar", 3);
        model.recordBrewProduced(STAND, "SUGAR", 2);
        model.claimBrew(brew.lotId(), STAND, OWNER, 1);

        LifeContainerLotModel decoded = LifeContainerLotModel.decode(model.encode());
        FurnaceLot decodedFurnace = decoded.findFurnaceLot(furnace.lotId());
        assertNotNull(decodedFurnace);
        assertEquals(OWNER, decodedFurnace.owner());
        assertEquals(FURNACE, decodedFurnace.furnaceId());
        assertEquals("RAW_IRON", decodedFurnace.inputKey());
        assertEquals("IRON_INGOT", decodedFurnace.outputKey());
        assertEquals(10, decodedFurnace.inputCount());
        assertEquals(4, decodedFurnace.availableInput());
        assertEquals(6, decodedFurnace.producedCount());
        assertEquals(2, decodedFurnace.claimedCount());
        assertEquals(4, decodedFurnace.remainingUnclaimed());

        BrewLot decodedBrew = decoded.findBrewLot(brew.lotId());
        assertNotNull(decodedBrew);
        assertEquals(STAND, decodedBrew.standId());
        assertEquals("SUGAR", decodedBrew.ingredientKey());
        assertEquals(3, decodedBrew.bottleCount());
        assertEquals(2, decodedBrew.producedCount());
        assertEquals(1, decodedBrew.claimedCount());
        assertEquals(model.encode(), decoded.encode());
    }

    @Test
    void decodeToleratesNullBlankAndSkipsBrokenLines() {
        assertEquals("", LifeContainerLotModel.decode(null).encode());
        assertTrue(LifeContainerLotModel.decode("").furnaceLots().isEmpty());
        assertTrue(LifeContainerLotModel.decode("   \n\n").brewLots().isEmpty());

        LifeContainerLotModel valid = new LifeContainerLotModel();
        FurnaceLot kept = valid.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_GOLD", 5);
        String broken = String.join("\n",
                "garbage line",
                "X|unknown|kind",
                // old 9-field furnace format: fail-closed skip
                "F|" + UUID.randomUUID() + "|" + OWNER + "|" + FURNACE + "|RAW_GOLD|-|5|0|0",
                "F|not-a-uuid|" + OWNER + "|" + FURNACE + "|RAW_GOLD|-|5|5|0|0",
                "F|" + UUID.randomUUID() + "|" + OWNER + "|" + FURNACE + "|STONE|-|5|5|0|0",
                "F|" + UUID.randomUUID() + "|" + OWNER + "|" + FURNACE + "|RAW_GOLD|-|x|5|0|0",
                // produced exceeds input
                "F|" + UUID.randomUUID() + "|" + OWNER + "|" + FURNACE + "|RAW_GOLD|-|5|0|9|0",
                // produced + available exceeds input
                "F|" + UUID.randomUUID() + "|" + OWNER + "|" + FURNACE + "|RAW_GOLD|-|5|4|2|0",
                // negative available input
                "F|" + UUID.randomUUID() + "|" + OWNER + "|" + FURNACE + "|RAW_GOLD|-|5|-1|0|0",
                "B|" + UUID.randomUUID() + "|" + OWNER + "|" + STAND + "|SUGAR|9|0|0",
                valid.encode());
        LifeContainerLotModel decoded = LifeContainerLotModel.decode(broken);
        assertEquals(1, decoded.furnaceLots().size());
        assertEquals(kept.lotId(), decoded.furnaceLots().get(0).lotId());
        assertTrue(decoded.brewLots().isEmpty());
    }

    @Test
    void lotCapRejectsNewLotsWithoutEvictingExisting() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot first = null;
        for (int i = 0; i < LifeContainerLotModel.MAX_LOTS_PER_MODEL; i++) {
            FurnaceLot lot = model.registerOrExtendFurnaceLot(OWNER, "furnace-" + i, "RAW_IRON", 1);
            assertNotNull(lot, "lot " + i);
            if (first == null) {
                first = lot;
            }
        }
        assertNull(model.registerOrExtendFurnaceLot(OWNER, "furnace-overflow", "RAW_IRON", 1));
        assertEquals(LifeContainerLotModel.MAX_LOTS_PER_MODEL, model.furnaceLots().size());
        assertEquals(first.lotId(), model.furnaceLots().get(0).lotId());
        // extending an existing lot still works at the cap
        assertNotNull(model.registerOrExtendFurnaceLot(OWNER, "furnace-0", "RAW_IRON", 1));
        assertEquals(2, first.inputCount());
        assertEquals(2, first.availableInput());

        for (int i = 0; i < LifeContainerLotModel.MAX_LOTS_PER_MODEL; i++) {
            assertNotNull(model.ensureBrewLot(OWNER, "stand-" + i, "SUGAR", 1), "brew " + i);
        }
        assertNull(model.ensureBrewLot(OWNER, "stand-overflow", "SUGAR", 1));
        assertEquals(LifeContainerLotModel.MAX_LOTS_PER_MODEL, model.brewLots().size());
    }

    @Test
    void removalByContainerClearsOnlyThatContainer() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_IRON", 4);
        model.registerOrExtendFurnaceLot(OWNER, "other-furnace", "RAW_IRON", 4);
        model.ensureBrewLot(OWNER, STAND, "SUGAR", 2);
        assertEquals(1, model.removeFurnaceLotsFor(FURNACE));
        assertEquals(0, model.removeFurnaceLotsFor(FURNACE));
        assertEquals(1, model.furnaceLots().size());
        assertEquals(1, model.removeBrewLotsFor(STAND));
        assertTrue(model.brewLots().isEmpty());
        assertEquals(0, model.removeBrewLotsFor(null));
    }

    @Test
    void invalidateFurnaceAvailableZeroesAllLotsAndBlocksLaterAttribution() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        FurnaceLot first = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_IRON", 64);
        FurnaceLot second = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_IRON", 10);
        model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", 3);
        FurnaceLot otherFurnace = model.registerOrExtendFurnaceLot(OWNER, "other-furnace", "RAW_IRON", 7);

        // conflict/automation skip path: 64 still available on first, 7 on second
        assertEquals(71, model.invalidateFurnaceAvailable(FURNACE));
        assertEquals(0, first.availableInput());
        assertEquals(0, second.availableInput());
        assertEquals(64, first.inputCount());
        assertEquals(10, second.inputCount());
        assertEquals(3, second.producedCount());
        assertEquals(7, otherFurnace.availableInput());
        assertEquals(0, model.invalidateFurnaceAvailable(FURNACE));

        // hopper refill smelting after invalidation attributes nothing
        assertNull(model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", 1));
        assertEquals(3, second.producedCount());

        // a fresh manual insertion recreates available capacity on the latest lot
        FurnaceLot restaged = model.registerOrExtendFurnaceLot(OWNER, FURNACE, "RAW_IRON", 5);
        assertEquals(second.lotId(), restaged.lotId());
        assertEquals(15, restaged.inputCount());
        assertEquals(5, restaged.availableInput());
        assertNotNull(model.recordFurnaceProduced(FURNACE, "RAW_IRON", "IRON_INGOT", 5));
        assertEquals(8, restaged.producedCount());
        assertEquals(0, restaged.availableInput());

        assertEquals(0, model.invalidateFurnaceAvailable(null));
        assertEquals(0, model.invalidateFurnaceAvailable("  "));
        assertEquals(0, model.invalidateFurnaceAvailable("bad|id"));
        assertEquals(0, model.invalidateFurnaceAvailable("unknown-furnace"));
    }

    @Test
    void invalidateBrewAvailableCutsBottleCountToProducedAndBlocksLaterAttribution() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        BrewLot produced = model.ensureBrewLot(OWNER, STAND, "SUGAR", 3);
        model.recordBrewProduced(STAND, "SUGAR", 1);
        BrewLot unproduced = model.ensureBrewLot(OTHER, STAND, "BLAZE_POWDER", 2);
        BrewLot otherStand = model.ensureBrewLot(OWNER, "other-stand", "SUGAR", 3);

        // conflict/automation skip path: (3-1) + 2 invalidated, never below produced
        assertEquals(4, model.invalidateBrewAvailable(STAND));
        assertEquals(1, produced.bottleCount());
        assertEquals(1, produced.producedCount());
        assertEquals(0, unproduced.bottleCount());
        assertEquals(0, unproduced.producedCount());
        assertEquals(3, otherStand.bottleCount());
        assertEquals(0, model.invalidateBrewAvailable(STAND));

        // hopper bottle refill + brew after invalidation attributes nothing
        assertNull(model.recordBrewProduced(STAND, "SUGAR", 1));
        assertNull(model.recordBrewProduced(STAND, "BLAZE_POWDER", 1));
        assertEquals(1, produced.producedCount());

        // fresh manual staging (produced lot exists) creates a new lot with capacity
        BrewLot restaged = model.ensureBrewLot(OWNER, STAND, "SUGAR", 2);
        assertNotEquals(produced.lotId(), restaged.lotId());
        assertEquals(2, restaged.bottleCount());
        assertNotNull(model.recordBrewProduced(STAND, "SUGAR", 1));
        assertEquals(1, restaged.producedCount());

        assertEquals(0, model.invalidateBrewAvailable(null));
        assertEquals(0, model.invalidateBrewAvailable("  "));
        assertEquals(0, model.invalidateBrewAvailable("bad|stand"));
        assertEquals(0, model.invalidateBrewAvailable("unknown-stand"));
    }

    @Test
    void queriesReturnNullsAndZerosForUnknownIds() {
        LifeContainerLotModel model = new LifeContainerLotModel();
        assertNull(model.findFurnaceLot(null));
        assertNull(model.findFurnaceLot(UUID.randomUUID()));
        assertNull(model.findBrewLot(null));
        assertNull(model.findBrewLot(UUID.randomUUID()));
        assertEquals(0, model.remainingUnclaimedFor(null, FURNACE));
        assertEquals(0, model.remainingUnclaimedFor(OWNER, null));
        assertEquals(0, model.remainingUnclaimedBrewFor(OWNER, "nope"));
    }
}
