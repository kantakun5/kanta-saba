package dev.fugu.servershop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;

/** Regression test for BUG-016 (restoreToSlotWithLeftover returns unplaced overflow). */
final class InventoryFitRestoreLeftoverTest {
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
        public int getMaxStackSize() {
            return 64;
        }

        @Override
        public boolean isSimilar(ItemStack stack) {
            return stack instanceof FakeStack other && other.type == this.type;
        }

        @Override
        public ItemStack clone() {
            return new FakeStack(type, amount);
        }
    }

    @Test
    void returnsLeftoverWhenTargetSlotOccupiedAndInventoryFull() {
        FakeStack blocker = new FakeStack(Material.STONE, 64);
        FakeStack toReturn = new FakeStack(Material.DIAMOND, 10);
        PlayerInventory inv =
                (PlayerInventory)
                        Proxy.newProxyInstance(
                                InventoryFitRestoreLeftoverTest.class.getClassLoader(),
                                new Class<?>[] {PlayerInventory.class},
                                (p, m, a) -> {
                                    if (m.getName().equals("getItem")) {
                                        return blocker;
                                    }
                                    if (m.getName().equals("addItem")) {
                                        ItemStack[] args = (ItemStack[]) a[0];
                                        HashMap<Integer, ItemStack> map = new HashMap<>();
                                        map.put(0, args[0]);
                                        return map;
                                    }
                                    return null;
                                });
        List<ItemStack> leftover = InventoryFit.restoreToSlotWithLeftover(inv, 0, toReturn);
        assertEquals(1, leftover.size());
        assertSame(toReturn, leftover.get(0));
    }
}
