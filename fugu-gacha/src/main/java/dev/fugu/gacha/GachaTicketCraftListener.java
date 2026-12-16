package dev.fugu.gacha;

import java.util.Optional;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.FurnaceBurnEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import io.papermc.paper.event.player.PlayerPurchaseEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.plugin.java.JavaPlugin;

/** Workbench: 9 same tickets → 1 up; 1 ticket alone → 9 down. */
public final class GachaTicketCraftListener implements Listener {
    private final JavaPlugin plugin;
    private final NamespacedKey upgradeKey;
    private final NamespacedKey downgradeKey;

    public GachaTicketCraftListener(JavaPlugin plugin, NamespacedKey upgradeKey, NamespacedKey downgradeKey) {
        this.plugin = plugin;
        this.upgradeKey = upgradeKey;
        this.downgradeKey = downgradeKey;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPrepare(PrepareItemCraftEvent event) {
        Recipe recipe = event.getRecipe();
        if (isUpgrade(recipe)) {
            prepareUpgrade(event);
        } else if (isDowngrade(recipe)) {
            prepareDowngrade(event);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCraft(CraftItemEvent event) {
        Recipe recipe = event.getRecipe();
        if (isUpgrade(recipe)) {
            craftUpgrade(event);
        } else if (isDowngrade(recipe)) {
            craftDowngrade(event);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCrafterCraft(CrafterCraftEvent event) {
        // Physical inventory scan first: any ticket candidate in the crafter blocks the craft,
        // regardless of which recipe would have matched.
        boolean blocked = shouldCancelCrafter(event.getRecipe());
        if (!blocked && event.getBlock() != null
                && event.getBlock().getState() instanceof org.bukkit.block.Crafter crafter) {
            for (ItemStack stack : crafter.getInventory().getContents()) {
                if (GachaTicketProtection.isTicketCandidate(stack)) {
                    blocked = true;
                    break;
                }
            }
        }
        if (blocked) {
            event.setCancelled(true);
        }
    }

    /** Prepare-stage guards for anvil/smithing/grindstone: physical inputs holding tickets block. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPrepareStationGuard(org.bukkit.event.inventory.PrepareAnvilEvent event) {
        if (containsTicket(event.getInventory().getContents())) {
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPrepareGrindstoneGuard(
            org.bukkit.event.inventory.PrepareGrindstoneEvent event) {
        if (containsTicket(event.getInventory().getContents())) {
            event.getInventory().setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPrepareSmithingGuard(org.bukkit.event.inventory.PrepareSmithingEvent event) {
        if (containsTicket(event.getInventory().getContents())) {
            event.getInventory().setResult(null);
        }
    }

    private static boolean containsTicket(ItemStack[] stacks) {
        if (stacks == null) {
            return false;
        }
        for (ItemStack stack : stacks) {
            if (GachaTicketProtection.isTicketCandidate(stack)) {
                return true;
            }
        }
        return false;
    }

    /**
     * B-248 final guard: a workbench matrix holding any ticket candidate may only complete as a
     * confirmed 9-to-1 upgrade or 1-to-9 downgrade. Rejection happens at HIGHEST before any
     * message/FX/LifeNotes side effect (those fire only after validation in craftUpgrade/Downgrade).
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCraftFinalGuard(CraftItemEvent event) {
        ItemStack[] matrix = event.getInventory().getMatrix();
        if (GachaTicketProtection.shouldBlockWorkbenchMatrix(matrix)) {
            event.setCancelled(true);
            event.getInventory().setResult(null);
            return;
        }
        // 9<=>1 side effects fire only after this final validation has passed.
        Recipe recipe = event.getRecipe();
        if (event.isCancelled() || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (isUpgrade(recipe)) {
            Optional<GachaTicketItems.Rarity> next = GachaTicketUpgrade.resultFromMatrix(matrix);
            if (next.isEmpty()) {
                return;
            }
            ItemStack resultProto = GachaTicketItems.create(next.get(), 1);
            int crafted =
                    computeCraftCount(event, player, GachaTicketUpgrade.maxUpgradeCrafts(matrix), resultProto);
            if (crafted <= 0) {
                return;
            }
            player.sendMessage("§aクラフト: §r" + next.get().rarityLabel() + "§a チケット ×" + crafted);
            GachaFx.ticketAcquired(player, next.get(), plugin);
            LifeNotes.ticket(player.getUniqueId(), player.getName(), next.get());
        } else if (isDowngrade(recipe)) {
            Optional<GachaTicketItems.Rarity> lower = GachaTicketUpgrade.downgradeFromMatrix(matrix);
            if (lower.isEmpty()) {
                return;
            }
            ItemStack resultProto =
                    GachaTicketItems.create(lower.get(), GachaTicketUpgrade.INPUT_COUNT);
            int crafted =
                    computeCraftCount(event, player, GachaTicketUpgrade.maxDowngradeCrafts(matrix), resultProto);
            if (crafted <= 0) {
                return;
            }
            long totalProduced = (long) crafted * GachaTicketUpgrade.INPUT_COUNT;
            player.sendMessage("§a分解: §r" + lower.get().rarityLabel() + "§a チケット ×" + totalProduced);
            LifeNotes.ticket(player.getUniqueId(), player.getName(), lower.get());
        }
    }

    /** Protected stations (anvil/cartography/grindstone/loom/smithing/stonecutter/merchant/furnace/crafter). */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onProtectedStationClick(InventoryClickEvent event) {
        InventoryType top = event.getView().getTopInventory().getType();
        Integer hotbar = event.getClick() == ClickType.NUMBER_KEY ? event.getHotbarButton() : null;
        ItemStack hotbarStack =
                hotbar != null && hotbar >= 0 && hotbar < 9 && event.getWhoClicked() instanceof Player p
                        ? p.getInventory().getItem(hotbar)
                        : null;
        ItemStack offhandStack =
                event.getClick() == ClickType.SWAP_OFFHAND && event.getWhoClicked() instanceof Player p
                        ? p.getInventory().getItemInOffHand()
                        : null;
        boolean offhandSwapIntoTop =
                offhandStack != null
                        && GachaTicketProtection.isTicketCandidate(offhandStack)
                        && GachaTicketProtection.isProtectedTopType(top)
                        && event.getRawSlot() >= 0
                        && event.getRawSlot() < event.getView().getTopInventory().getSize();
        if (offhandSwapIntoTop
                || GachaTicketProtection.shouldBlockTopInventoryInteraction(
                        top, event.getCursor(), event.getCurrentItem())
                || (GachaTicketProtection.isProtectedTopType(top)
                        && GachaTicketProtection.isTicketCandidate(hotbarStack)
                        && event.getRawSlot() >= 0
                        && event.getRawSlot() < event.getView().getTopInventory().getSize())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onProtectedStationDrag(InventoryDragEvent event) {
        InventoryType top = event.getView().getTopInventory().getType();
        if (!GachaTicketProtection.isProtectedTopType(top)) {
            return;
        }
        for (ItemStack stack : event.getNewItems().values()) {
            if (GachaTicketProtection.isTicketCandidate(stack)) {
                event.setCancelled(true);
                return;
            }
        }
        if (GachaTicketProtection.isTicketCandidate(event.getOldCursor())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFurnaceFuelGuard(FurnaceBurnEvent event) {
        if (GachaTicketProtection.shouldBlockFurnaceFuel(event.getFuel())) {
            event.setCancelled(true);
            event.setBurnTime(0);
        }
    }

    /** Merchant purchase: physical inputs are MerchantInventory slots 0/1. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMerchantPurchaseGuard(PlayerPurchaseEvent event) {
        ItemStack first = null;
        ItemStack second = null;
        boolean readable = false;
        if (event.getPlayer() != null
                && event.getPlayer().getOpenInventory().getTopInventory()
                        instanceof org.bukkit.inventory.MerchantInventory merchantInv) {
            first = merchantInv.getItem(0);
            second = merchantInv.getItem(1);
            readable = true;
        }
        if (!readable) {
            // Physical inputs unreadable: refuse instead of falling back to the trade prototype.
            event.setCancelled(true);
            return;
        }
        if (GachaTicketProtection.shouldBlockMerchantTrade(first, second)) {
            event.setCancelled(true);
        }
    }

    /** Hopper/dropper/dispenser transport into or out of a protected station never moves tickets. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAutomationTransferGuard(InventoryMoveItemEvent event) {
        if (GachaTicketProtection.shouldBlockTransfer(
                event.getSource().getType(), event.getDestination().getType(), event.getItem())) {
            event.setCancelled(true);
        }
    }

    boolean shouldCancelCrafter(Recipe recipe) {
        return recipe instanceof ShapedRecipe shaped
                && matchesTicketRecipeKey(shaped.getKey(), upgradeKey, downgradeKey);
    }

    static boolean matchesTicketRecipeKey(
            NamespacedKey recipeKey, NamespacedKey upgradeKey, NamespacedKey downgradeKey) {
        if (recipeKey == null) {
            return false;
        }
        return recipeKey.equals(upgradeKey) || recipeKey.equals(downgradeKey);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        event.getPlayer().discoverRecipe(upgradeKey);
        event.getPlayer().discoverRecipe(downgradeKey);
    }

    private void prepareUpgrade(PrepareItemCraftEvent event) {
        Optional<GachaTicketItems.Rarity> next =
                GachaTicketUpgrade.resultFromMatrix(event.getInventory().getMatrix());
        if (next.isEmpty()) {
            event.getInventory().setResult(null);
            return;
        }
        event.getInventory().setResult(GachaTicketItems.create(next.get(), 1));
    }

    private void prepareDowngrade(PrepareItemCraftEvent event) {
        Optional<GachaTicketItems.Rarity> lower =
                GachaTicketUpgrade.downgradeFromMatrix(event.getInventory().getMatrix());
        if (lower.isEmpty()) {
            event.getInventory().setResult(null);
            return;
        }
        event.getInventory().setResult(GachaTicketItems.create(lower.get(), GachaTicketUpgrade.INPUT_COUNT));
    }

    private void craftUpgrade(CraftItemEvent event) {
        ItemStack[] matrix = event.getInventory().getMatrix();
        Optional<GachaTicketItems.Rarity> next = GachaTicketUpgrade.resultFromMatrix(matrix);
        if (next.isEmpty()) {
            event.setCancelled(true);
            event.getInventory().setResult(null);
            return;
        }
        ItemStack resultProto = GachaTicketItems.create(next.get(), 1);
        event.getInventory().setResult(resultProto);
        if (!(event.getWhoClicked() instanceof Player player)) {
            event.setCancelled(true);
            return;
        }
        int crafted = computeCraftCount(event, player, GachaTicketUpgrade.maxUpgradeCrafts(matrix), resultProto);
        if (crafted <= 0) {
            event.setCancelled(true);
            return;
        }
        // No message/FX/LifeNotes here: side effects fire at HIGHEST after final validation.
    }

    private void craftDowngrade(CraftItemEvent event) {
        ItemStack[] matrix = event.getInventory().getMatrix();
        Optional<GachaTicketItems.Rarity> lower = GachaTicketUpgrade.downgradeFromMatrix(matrix);
        if (lower.isEmpty()) {
            event.setCancelled(true);
            event.getInventory().setResult(null);
            return;
        }
        ItemStack resultProto =
                GachaTicketItems.create(lower.get(), GachaTicketUpgrade.INPUT_COUNT);
        event.getInventory().setResult(resultProto);
        if (!(event.getWhoClicked() instanceof Player player)) {
            event.setCancelled(true);
            return;
        }
        int crafted =
                computeCraftCount(event, player, GachaTicketUpgrade.maxDowngradeCrafts(matrix), resultProto);
        if (crafted <= 0) {
            event.setCancelled(true);
            return;
        }
        // No message/LifeNotes here: side effects fire at HIGHEST after final validation.
    }

    private static int computeCraftCount(
            CraftItemEvent event, Player player, int maxMatrixCrafts, ItemStack resultProto) {
        boolean shift = event.isShiftClick();
        if (shift) {
            int capacity = InventoryFit.availableOutputCapacity(player.getInventory(), resultProto);
            return GachaTicketUpgrade.actualCraftCount(
                    maxMatrixCrafts, resultProto.getAmount(), capacity, true, false);
        }
        ItemStack cursor = event.getCursor();
        boolean cursorEmpty = isAirOrNull(cursor);
        boolean cursorFits =
                !cursorEmpty
                        && cursor.isSimilar(resultProto)
                        && cursor.getAmount() + resultProto.getAmount() <= resultProto.getMaxStackSize();
        ItemStack targetSlot = resolveSwapTargetSlot(event, player);
        boolean targetEmpty = isAirOrNull(targetSlot);
        boolean canSingle =
                canPlaceSingleOutput(
                        event.getClick(), event.getAction(), cursorEmpty, cursorFits, targetEmpty);
        return GachaTicketUpgrade.actualCraftCount(
                maxMatrixCrafts, resultProto.getAmount(), 0, false, canSingle);
    }

    private static ItemStack resolveSwapTargetSlot(CraftItemEvent event, Player player) {
        ClickType click = event.getClick();
        if (click == ClickType.NUMBER_KEY) {
            int button = event.getHotbarButton();
            if (button >= 0 && button < 9) {
                return player.getInventory().getItem(button);
            }
            return new ItemStack(Material.BARRIER);
        }
        if (click == ClickType.SWAP_OFFHAND) {
            return player.getInventory().getItemInOffHand();
        }
        return null;
    }

    static boolean canPlaceSingleOutput(
            ClickType click,
            InventoryAction action,
            boolean cursorEmpty,
            boolean cursorMatchesAndFits,
            boolean targetSlotEmpty) {
        if (click == null || action == null || action == InventoryAction.NOTHING) {
            return false;
        }
        return switch (click) {
            case LEFT, RIGHT, SHIFT_LEFT, SHIFT_RIGHT -> cursorEmpty || cursorMatchesAndFits;
            case NUMBER_KEY, SWAP_OFFHAND -> targetSlotEmpty;
            case DROP, CONTROL_DROP -> cursorEmpty;
            default -> false;
        };
    }

    private static boolean isAirOrNull(ItemStack stack) {
        return stack == null || stack.getType().isAir();
    }

    private boolean isUpgrade(Recipe recipe) {
        return recipe instanceof ShapedRecipe shaped && upgradeKey.equals(shaped.getKey());
    }

    private boolean isDowngrade(Recipe recipe) {
        return recipe instanceof ShapedRecipe shaped && downgradeKey.equals(shaped.getKey());
    }

    public static NamespacedKey registerUpgradeRecipe(JavaPlugin plugin) {
        NamespacedKey key = new NamespacedKey(plugin, "gacha_ticket_upgrade");
        ShapedRecipe recipe = new ShapedRecipe(key, new ItemStack(Material.PAPER));
        recipe.shape("AAA", "AAA", "AAA");
        recipe.setIngredient('A', Material.PAPER);
        plugin.getServer().addRecipe(recipe);
        return key;
    }

    public static NamespacedKey registerDowngradeRecipe(JavaPlugin plugin) {
        NamespacedKey key = new NamespacedKey(plugin, "gacha_ticket_downgrade");
        ShapedRecipe recipe = new ShapedRecipe(key, new ItemStack(Material.PAPER, GachaTicketUpgrade.INPUT_COUNT));
        recipe.shape("   ", " A ", "   ");
        recipe.setIngredient('A', Material.PAPER);
        plugin.getServer().addRecipe(recipe);
        return key;
    }
}
