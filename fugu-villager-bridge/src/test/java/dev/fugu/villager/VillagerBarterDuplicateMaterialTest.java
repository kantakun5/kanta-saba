package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;

/** Regression tests for BUG-043 (duplicate-material aggregation & atomic removal rollback). */
final class VillagerBarterDuplicateMaterialTest {

    private static final class FakeStack extends ItemStack {
        private final Material type;
        private int amount;

        FakeStack(Material type, int amount) {
            this.type = type;
            this.amount = amount;
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public ItemStack clone() {
            return new FakeStack(type, amount);
        }
    }

    private static PlayerInventory fakeInventory(ItemStack[] backing) {
        ItemStack[][] ref = {backing};
        return (PlayerInventory)
                Proxy.newProxyInstance(
                        VillagerBarterDuplicateMaterialTest.class.getClassLoader(),
                        new Class<?>[] {PlayerInventory.class},
                        (p, m, a) -> {
                            if (m.getName().equals("getStorageContents")) {
                                return ref[0];
                            }
                            if (m.getName().equals("setStorageContents")) {
                                ref[0] = (ItemStack[]) a[0];
                                return null;
                            }
                            return null;
                        });
    }

    @Test
    void duplicateMaterialRequirementsAreAggregatedNotDoubleCounted() {
        List<ItemStack> give =
                List.of(new FakeStack(Material.WHEAT, 32), new FakeStack(Material.WHEAT, 32));
        Map<Material, Integer> agg = VillagerBarter.aggregateNeeds(give);
        assertEquals(64, agg.get(Material.WHEAT));

        // Player only has 32 wheat -> must fail hasItems AND tryRemoveItems with zero mutation.
        ItemStack[] slots = new ItemStack[] {new FakeStack(Material.WHEAT, 32)};
        PlayerInventory inv = fakeInventory(slots);
        assertFalse(VillagerBarter.hasItems(inv, give));
        assertFalse(VillagerBarter.tryRemoveItems(inv, give));
        assertEquals(32, inv.getStorageContents()[0].getAmount());
    }

    @Test
    void tryRemoveItemsCommitsWhenSufficientAndRollsBackAtomicallyOnPartialShortage() {
        // Partial shortage: enough WHEAT (64), short on CARROT (10 < 20) -> neither deducted!
        List<ItemStack> give =
                List.of(new FakeStack(Material.WHEAT, 64), new FakeStack(Material.CARROT, 20));
        ItemStack[] partial =
                new ItemStack[] {
                    new FakeStack(Material.WHEAT, 64), new FakeStack(Material.CARROT, 10)
                };
        PlayerInventory partialInv = fakeInventory(partial);
        assertFalse(VillagerBarter.tryRemoveItems(partialInv, give));
        assertEquals(64, partialInv.getStorageContents()[0].getAmount());
        assertEquals(10, partialInv.getStorageContents()[1].getAmount());

        // Sufficient across split stacks: 32 + 32 WHEAT and 20 CARROT -> exact deduction.
        ItemStack[] enough =
                new ItemStack[] {
                    new FakeStack(Material.WHEAT, 32),
                    new FakeStack(Material.WHEAT, 40),
                    new FakeStack(Material.CARROT, 20)
                };
        PlayerInventory enoughInv = fakeInventory(enough);
        assertTrue(VillagerBarter.hasItems(enoughInv, give));
        assertTrue(VillagerBarter.tryRemoveItems(enoughInv, give));
        assertNull(enoughInv.getStorageContents()[0]);
        assertEquals(8, enoughInv.getStorageContents()[1].getAmount());
        assertNull(enoughInv.getStorageContents()[2]);
    }
}
