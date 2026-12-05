package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class VillagerBarterTest {
    @Test
    void duplicateMaterialRequirementsMergeBeforeChecking() {
        Map<Material, Integer> merged =
                VillagerBarter.mergeRequirements(
                        List.of(
                                new TraderRequirement(Material.IRON_INGOT, 4),
                                new TraderRequirement(Material.IRON_INGOT, 4),
                                new TraderRequirement(Material.COAL, 2)));
        assertEquals(8, merged.get(Material.IRON_INGOT));
        assertEquals(2, merged.get(Material.COAL));

        // Only 6 plain iron ingots: 4 would pass per-row, but merged 8 must fail!
        List<VillagerBarter.PlainSlot> insufficient =
                List.of(
                        new VillagerBarter.PlainSlot(Material.IRON_INGOT, 6, true),
                        new VillagerBarter.PlainSlot(Material.COAL, 2, true));
        assertFalse(VillagerBarter.hasPlainSlots(insufficient, merged));
        assertTrue(VillagerBarter.consumePlainSlots(insufficient, merged).isEmpty());
        assertEquals(6, insufficient.get(0).amount);
        assertEquals(2, insufficient.get(1).amount);
    }

    @Test
    void nonPlainCustomItemsAreProtectedFromConsumption() {
        Map<Material, Integer> merged =
                VillagerBarter.mergeRequirements(
                        List.of(new TraderRequirement(Material.DIAMOND, 2)));
        List<VillagerBarter.PlainSlot> slots =
                List.of(
                        new VillagerBarter.PlainSlot(Material.DIAMOND, 10, false),
                        new VillagerBarter.PlainSlot(Material.DIAMOND, 1, true));
        assertFalse(VillagerBarter.hasPlainSlots(slots, merged));
        assertTrue(VillagerBarter.consumePlainSlots(slots, merged).isEmpty());
        assertEquals(10, slots.get(0).amount);
        assertEquals(1, slots.get(1).amount);
    }

    @Test
    void consumesExactPlainStacksAndLeavesCustomStacksUntouched() {
        Map<Material, Integer> merged =
                VillagerBarter.mergeRequirements(
                        List.of(
                                new TraderRequirement(Material.IRON_INGOT, 3),
                                new TraderRequirement(Material.IRON_INGOT, 2)));
        List<VillagerBarter.PlainSlot> slots =
                List.of(
                        new VillagerBarter.PlainSlot(Material.IRON_INGOT, 10, false),
                        new VillagerBarter.PlainSlot(Material.IRON_INGOT, 2, true),
                        new VillagerBarter.PlainSlot(Material.IRON_INGOT, 5, true));
        assertTrue(VillagerBarter.hasPlainSlots(slots, merged));
        List<VillagerBarter.PlainSlot> consumed = VillagerBarter.consumePlainSlots(slots, merged);
        assertEquals(2, consumed.size());
        assertEquals(2, consumed.get(0).amount);
        assertEquals(3, consumed.get(1).amount);
        assertEquals(10, slots.get(0).amount);
        assertEquals(0, slots.get(1).amount);
        assertEquals(2, slots.get(2).amount);
    }
}
