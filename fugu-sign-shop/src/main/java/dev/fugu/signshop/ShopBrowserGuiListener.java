package dev.fugu.signshop;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;

/** Click/drag handler for {@link ShopBrowserGui}; cancels all item movement. */
public final class ShopBrowserGuiListener implements Listener {
    private final SignShopPlugin plugin;
    private final ShopBrowserGui gui;

    public ShopBrowserGuiListener(SignShopPlugin plugin, ShopBrowserGui gui) {
        this.plugin = plugin;
        this.gui = gui;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof ShopBrowserGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
            return;
        }
        int slot = event.getSlot();
        switch (slot) {
            case ShopBrowserGui.SLOT_FILTER_ALL -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(
                        player,
                        () ->
                                gui.open(
                                        player,
                                        ShopBrowser.FilterMode.ALL,
                                        holder.sort,
                                        holder.query,
                                        0));
            }
            case ShopBrowserGui.SLOT_FILTER_SELL -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(
                        player,
                        () ->
                                gui.open(
                                        player,
                                        ShopBrowser.FilterMode.SELL,
                                        holder.sort,
                                        holder.query,
                                        0));
            }
            case ShopBrowserGui.SLOT_FILTER_BUY -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(
                        player,
                        () ->
                                gui.open(
                                        player,
                                        ShopBrowser.FilterMode.BUY,
                                        holder.sort,
                                        holder.query,
                                        0));
            }
            case ShopBrowserGui.SLOT_FILTER_IN_STOCK -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(
                        player,
                        () ->
                                gui.open(
                                        player,
                                        ShopBrowser.FilterMode.IN_STOCK,
                                        holder.sort,
                                        holder.query,
                                        0));
            }
            case ShopBrowserGui.SLOT_SORT -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(
                        player,
                        () -> gui.open(player, holder.filter, holder.sort.next(), holder.query, 0));
            }
            case ShopBrowserGui.SLOT_MY_SALES -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(
                        player,
                        () -> {
                            player.closeInventory();
                            if (plugin != null) {
                                plugin.showSales(player, 10);
                            }
                        });
            }
            case ShopBrowserGui.SLOT_CLOSE -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(player, player::closeInventory);
            }
            case ShopBrowserGui.SLOT_PREV -> {
                if (holder.page > 0) {
                    ShopBrowserGui.clickSound(player);
                    runNextTick(
                            player,
                            () ->
                                    gui.open(
                                            player,
                                            holder.filter,
                                            holder.sort,
                                            holder.query,
                                            holder.page - 1));
                }
            }
            case ShopBrowserGui.SLOT_NEXT -> {
                if (holder.page + 1 < holder.totalPages) {
                    ShopBrowserGui.clickSound(player);
                    runNextTick(
                            player,
                            () ->
                                    gui.open(
                                            player,
                                            holder.filter,
                                            holder.sort,
                                            holder.query,
                                            holder.page + 1));
                }
            }
            case ShopBrowserGui.SLOT_SEARCH_BADGE -> {
                if (holder.query != null && !holder.query.isBlank()) {
                    ShopBrowserGui.clickSound(player);
                    runNextTick(
                            player, () -> gui.open(player, holder.filter, holder.sort, "", 0));
                }
            }
            default -> {
                ShopBrowser.Entry entry = holder.slotShops.get(slot);
                if (entry != null) {
                    ShopBrowserGui.clickSound(player);
                    player.sendMessage(gui.formatShopClickMessage(entry, player));
                }
            }
        }
    }

    private void runNextTick(Player player, Runnable action) {
        if (plugin == null) {
            if (player.isOnline()) {
                action.run();
            }
            return;
        }
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (player.isOnline()) {
                                action.run();
                            }
                        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof ShopBrowserGui.Holder) {
            event.setCancelled(true);
        }
    }
}
