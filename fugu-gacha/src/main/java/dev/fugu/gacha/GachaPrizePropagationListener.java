package dev.fugu.gacha;

import org.bukkit.block.BlockState;
import org.bukkit.block.Crafter;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.FurnaceSmeltEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.GrindstoneInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.SmithingInventory;

/**
 * B-133 P1-01: keeps {@code fugu:gacha_prize} alive through crafting, repairing and material
 * conversion.
 *
 * <p>Without this, a tagged prize could be turned into a plain item (diamond sword → diamond
 * block, grindstone re-polish, furnace smelt…) and then sold to the server shop / minion / trader,
 * bypassing the whole gacha buyback ruling. Every handler runs at {@link EventPriority#HIGHEST} so
 * it sees the final result produced by other enchant/craft plugins.
 */
public final class GachaPrizePropagationListener implements Listener {
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareItemCraft(PrepareItemCraftEvent event) {
        CraftingInventory inventory = event.getInventory();
        ItemStack result = inventory.getResult();
        if (propagate(result, inventory.getMatrix())) {
            inventory.setResult(result);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        AnvilInventory inventory = event.getInventory();
        ItemStack result = event.getResult();
        if (propagate(result, inventory.getItem(0), inventory.getItem(1))) {
            event.setResult(result);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareGrindstone(PrepareGrindstoneEvent event) {
        GrindstoneInventory inventory = event.getInventory();
        ItemStack result = event.getResult();
        if (propagate(result, inventory.getItem(0), inventory.getItem(1))) {
            event.setResult(result);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareSmithing(PrepareSmithingEvent event) {
        SmithingInventory inventory = event.getInventory();
        ItemStack result = event.getResult();
        if (propagate(result, inventory.getItem(0), inventory.getItem(1), inventory.getItem(2))) {
            event.setResult(result);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onFurnaceSmelt(FurnaceSmeltEvent event) {
        ItemStack result = event.getResult();
        if (propagate(result, event.getSource())) {
            event.setResult(result);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCrafterCraft(CrafterCraftEvent event) {
        ItemStack result = event.getResult();
        if (result == null) {
            return;
        }
        BlockState state = event.getBlock().getState();
        if (!(state instanceof Crafter crafter)) {
            return;
        }
        if (propagate(result, crafter.getInventory().getContents())) {
            event.setResult(result);
        }
    }

    /**
     * Applies the gacha tag to {@code result} when any input is a tagged or legacy gacha prize.
     *
     * @return {@code true} when the result was modified and must be written back to the event
     */
    static boolean propagate(ItemStack result, ItemStack... inputs) {
        if (result == null || inputs == null) {
            return false;
        }
        for (ItemStack input : inputs) {
            if (GachaPrizePool.isGachaPrize(input)) {
                GachaPrizePool.markGachaPrize(result);
                return true;
            }
        }
        return false;
    }
}
