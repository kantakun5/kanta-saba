package dev.fugu.potions;

import java.util.List;
import org.bukkit.block.BrewingStand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.BrewerInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * Fugu potions stay Fugu potions in a brewing stand.
 *
 * <p>Insertion of a vanilla modifier (gunpowder, dragon's breath, redstone, glowstone dust, fermented spider eye)
 * next to a Fugu potion is rejected on click, drag, and hopper move, using {@link PotionBrewRules}. BrewEvent is
 * the backstop: the original bottle is written back into the result list so splash, lingering, length, strength,
 * and corruption cannot replace it. When that was the only change, the brew is cancelled so the ingredient is not
 * consumed, and the brew clock is restored so the stand does not spend another fuel point restarting. No chat:
 * the bottle simply does not change.
 */
final class PotionBrewListener implements Listener {
    private static final int BOTTLE_SLOTS = 3;
    private static final int INGREDIENT_SLOT = 3;

    private final Plugin plugin;
    private final PotionItems items;
    private boolean warnedImmutable;

    PotionBrewListener(Plugin plugin, PotionItems items) {
        this.plugin = plugin;
        this.items = items;
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.LOWEST)
    public void onBrew(BrewEvent event) {
        BrewerInventory inv = event.getContents();
        if (inv == null) {
            return;
        }
        String ingredient = ingredientName(inv);
        List<ItemStack> results = event.getResults();
        boolean realChange = false;
        boolean blocked = false;
        for (int slot = 0; slot < BOTTLE_SLOTS; slot++) {
            ItemStack original = inv.getItem(slot);
            if (PotionBrewRules.blocksVanillaModifier(isFugu(original), ingredient)) {
                blocked = true;
                if (results == null || slot >= results.size()) {
                    event.setCancelled(true);
                    hold(inv);
                    return;
                }
                if (!restore(event, inv, results, slot, original)) {
                    return;
                }
                continue;
            }
            if (results != null && slot < results.size() && changed(original, results.get(slot))) {
                realChange = true;
            }
        }
        if (blocked && !realChange) {
            event.setCancelled(true);
            hold(inv);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top instanceof BrewerInventory brewer)) {
            return;
        }
        if (event.getClickedInventory() == top) {
            if (event.getAction() == InventoryAction.MOVE_TO_OTHER_INVENTORY) {
                return;
            }
            ItemStack incoming = incoming(event);
            if (incoming == null || incoming.getType().isAir()) {
                return;
            }
            int slot = event.getSlot();
            boolean block = false;
            if (slot == INGREDIENT_SLOT) {
                block = PotionBrewRules.blocksVanillaModifier(standHasFugu(brewer), incoming.getType().name());
            } else if (slot >= 0 && slot < BOTTLE_SLOTS) {
                block = PotionBrewRules.blocksVanillaModifier(isFugu(incoming), ingredientName(brewer));
            }
            if (block) {
                event.setCancelled(true);
            }
            return;
        }
        if (event.getClickedInventory() != event.getView().getBottomInventory()) {
            return;
        }
        if (event.getAction() != InventoryAction.MOVE_TO_OTHER_INVENTORY) {
            return;
        }
        ItemStack moving = event.getCurrentItem();
        if (moving == null || moving.getType().isAir()) {
            return;
        }
        if (blocksShift(brewer, moving)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getView().getTopInventory() instanceof BrewerInventory brewer)) {
            return;
        }
        ItemStack cursor = event.getOldCursor();
        if (cursor == null || cursor.getType().isAir()) {
            return;
        }
        boolean touchesBottle = false;
        boolean touchesIngredient = false;
        for (int raw : event.getRawSlots()) {
            if (raw >= 0 && raw < BOTTLE_SLOTS) {
                touchesBottle = true;
            } else if (raw == INGREDIENT_SLOT) {
                touchesIngredient = true;
            }
        }
        boolean block = false;
        if (touchesIngredient) {
            block = PotionBrewRules.blocksVanillaModifier(standHasFugu(brewer), cursor.getType().name());
        }
        if (!block && touchesBottle) {
            block = PotionBrewRules.blocksVanillaModifier(isFugu(cursor), ingredientName(brewer));
        }
        if (block) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(InventoryMoveItemEvent event) {
        if (!(event.getDestination() instanceof BrewerInventory brewer)) {
            return;
        }
        ItemStack moving = event.getItem();
        if (moving == null || moving.getType().isAir()) {
            return;
        }
        if (blocksShift(brewer, moving)) {
            event.setCancelled(true);
        }
    }

    private boolean blocksShift(BrewerInventory brewer, ItemStack moving) {
        return PotionBrewRules.blocksVanillaModifier(standHasFugu(brewer), moving.getType().name())
                || PotionBrewRules.blocksVanillaModifier(isFugu(moving), ingredientName(brewer));
    }

    private boolean restore(BrewEvent event, BrewerInventory inv, List<ItemStack> results, int slot, ItemStack original) {
        try {
            results.set(slot, original.clone());
            return true;
        } catch (RuntimeException ex) {
            if (!warnedImmutable) {
                warnedImmutable = true;
                plugin.getLogger().warning("BrewEvent results are not mutable; cancelling the brew");
            }
            event.setCancelled(true);
            hold(inv);
            return false;
        }
    }

    private void hold(BrewerInventory inv) {
        BrewingStand stand = inv.getHolder();
        if (stand == null) {
            return;
        }
        int time = stand.getRecipeBrewTime();
        if (time < 1) {
            time = 400;
        }
        stand.setBrewingTime(time);
    }

    private ItemStack incoming(InventoryClickEvent event) {
        InventoryAction action = event.getAction();
        if (action == InventoryAction.HOTBAR_SWAP) {
            if (!(event.getWhoClicked() instanceof Player player)) {
                return null;
            }
            if (event.getClick() == ClickType.SWAP_OFFHAND) {
                return player.getInventory().getItemInOffHand();
            }
            int button = event.getHotbarButton();
            if (button < 0) {
                return null;
            }
            return player.getInventory().getItem(button);
        }
        if (action == InventoryAction.PLACE_ALL
                || action == InventoryAction.PLACE_ONE
                || action == InventoryAction.PLACE_SOME
                || action == InventoryAction.SWAP_WITH_CURSOR) {
            return event.getCursor();
        }
        return null;
    }

    private boolean standHasFugu(BrewerInventory inv) {
        for (int slot = 0; slot < BOTTLE_SLOTS; slot++) {
            if (isFugu(inv.getItem(slot))) {
                return true;
            }
        }
        return false;
    }

    private boolean isFugu(ItemStack stack) {
        return items.kindOf(stack) != null;
    }

    private static String ingredientName(BrewerInventory inv) {
        ItemStack ingredient = inv.getIngredient();
        if (ingredient == null || ingredient.getType().isAir()) {
            return null;
        }
        return ingredient.getType().name();
    }

    private static boolean changed(ItemStack before, ItemStack after) {
        boolean beforeEmpty = before == null || before.getType().isAir();
        boolean afterEmpty = after == null || after.getType().isAir();
        if (beforeEmpty || afterEmpty) {
            return beforeEmpty != afterEmpty;
        }
        return before.getAmount() != after.getAmount() || !before.isSimilar(after);
    }
}
