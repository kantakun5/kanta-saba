package dev.fugu.crafting;

import java.util.Locale;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Handles clicks, drags, closes, and quits for the /craftlevel 54-slot chest GUI. */
final class CraftGuiListener implements Listener {
    private final AffixItems items;
    private final RerollService rerollService;
    private final CraftGui craftGui;

    CraftGuiListener(AffixItems items, RerollService rerollService, CraftGui craftGui) {
        this.items = Objects.requireNonNull(items, "items");
        this.rerollService = Objects.requireNonNull(rerollService, "rerollService");
        this.craftGui = Objects.requireNonNull(craftGui, "craftGui");
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof CraftGuiHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (rejectIfRaidWorld(player)) {
            return;
        }
        if (!isActionClick(event.getClick().name())) {
            return;
        }
        Inventory clicked = event.getClickedInventory();
        if (clicked == null) {
            return;
        }
        if (clicked.equals(top)) {
            String action = craftGui.readAction(event.getCurrentItem());
            if (action == null || action.isBlank()) {
                return;
            }
            player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
            handleAction(player, holder, action);
            return;
        }
        if (clicked.equals(player.getInventory()) && holder.view() == CraftGuiHolder.View.MAIN) {
            int slot = event.getSlot();
            int storageSize = player.getInventory().getStorageContents().length;
            if (!CraftGui.isStorageSlot(slot, storageSize)) {
                return;
            }
            ItemStack clickedItem = player.getInventory().getItem(slot);
            if (clickedItem == null || clickedItem.getType().isAir()) {
                return;
            }
            if (RerollService.isSelectableTarget(clickedItem, items)) {
                player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
                rerollService.clearConfirmIfSlotChanged(player.getUniqueId(), slot);
                holder.setSelectedPlayerSlot(slot);
                craftGui.refreshCached(player);
            } else {
                player.sendMessage(
                        Component.text("付加効果が付いた装備品のみリロール対象に選択できます", NamedTextColor.GRAY));
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof CraftGuiHolder) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
                rejectIfRaidWorld(player);
            }
        }
    }

    /**
     * Fail-closed raid boundary (B-257 / B222-D260): a GUI opened before entering
     * {@code fugu_raid*} must not stay operable there. Sends the reason in Japanese and
     * closes the inventory; returns {@code true} when the click/drag was rejected.
     */
    static boolean rejectIfRaidWorld(Player player) {
        if (player == null) {
            return true;
        }
        Location location;
        try {
            location = player.getLocation();
        } catch (RuntimeException ignored) {
            location = null;
        }
        if (!isBlockedLocation(location)) {
            return false;
        }
        player.sendMessage(
                Component.text(
                        "レイド内では作業台熟練度GUIを操作できません", NamedTextColor.RED));
        player.closeInventory();
        return true;
    }

    /** Fail-closed: null location/world/name counts as blocked (cannot judge = deny). */
    static boolean isBlockedLocation(Location location) {
        if (location == null || location.getWorld() == null) {
            return true;
        }
        return isRaidWorldName(location.getWorld().getName());
    }

    static boolean isRaidWorldName(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return true;
        }
        return worldName.toLowerCase(Locale.ROOT).startsWith("fugu_raid");
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof CraftGuiHolder) {
            rerollService.clearConfirm(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        rerollService.clearConfirm(event.getPlayer().getUniqueId());
    }

    static boolean isActionClick(String clickTypeName) {
        return "LEFT".equals(clickTypeName) || "RIGHT".equals(clickTypeName);
    }

    private void handleAction(Player player, CraftGuiHolder holder, String action) {
        switch (action) {
            case CraftGui.ACTION_CLOSE -> player.closeInventory();
            case CraftGui.ACTION_OPEN_MAIN -> craftGui.openMain(player, holder);
            case CraftGui.ACTION_OPEN_CATALOG -> craftGui.openCatalog(player, holder);
            case CraftGui.ACTION_OPEN_ODDS -> craftGui.openOdds(player, holder);
            case CraftGui.ACTION_SEND_HELP -> {
                for (String line : CraftTexts.help()) {
                    player.sendMessage(line);
                }
            }
            case CraftGui.ACTION_SELECT_MAINHAND -> {
                int heldSlot = player.getInventory().getHeldItemSlot();
                rerollService.clearConfirmIfSlotChanged(player.getUniqueId(), heldSlot);
                holder.setSelectedPlayerSlot(heldSlot);
                craftGui.refreshCached(player);
            }
            case CraftGui.ACTION_REROLL_FULL -> rerollService.attemptReroll(
                    player,
                    holder.selectedPlayerSlot(),
                    RerollMode.FULL,
                    () -> craftGui.refreshWithBalance(player));
            case CraftGui.ACTION_REROLL_KEEP -> rerollService.attemptReroll(
                    player,
                    holder.selectedPlayerSlot(),
                    RerollMode.KEEP_RARITY,
                    () -> craftGui.refreshWithBalance(player));
            default -> {}
        }
    }
}
