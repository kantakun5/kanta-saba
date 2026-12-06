package dev.fugu.servershop;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class ShopGuiListener implements Listener {
    private final ShopGui gui;
    private final ShopPurchaseService purchases;

    public ShopGuiListener(ShopGui gui, ShopPurchaseService purchases) {
        this.gui = gui;
        this.purchases = purchases;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        purchases.deliverPendingReturns(event.getPlayer());
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof ShopGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            if (holder.mode == ShopGui.Mode.SELL
                    && event.getClickedInventory() == player.getInventory()) {
                ClickType click = event.getClick();
                if (click == ClickType.LEFT
                        || click == ClickType.RIGHT
                        || click == ClickType.SHIFT_LEFT
                        || click == ClickType.SHIFT_RIGHT) {
                    ItemStack stack = event.getCurrentItem();
                    if (stack != null && !stack.getType().isAir()) {
                        int qty = click.isShiftClick() ? stack.getAmount() : 1;
                        purchases.trySellPlayerSlot(player, holder, event.getSlot(), qty);
                    }
                }
            }
            return;
        }
        ItemStack clicked = event.getCurrentItem();
        String action = gui.readAction(clicked);
        if (action == null || "noop".equals(action)) {
            return;
        }
        switch (action) {
            case "close" -> {
                if (holder.view != ShopGui.View.HOME) {
                    holder.view = ShopGui.View.HOME;
                    holder.categoryId = null;
                    holder.page = 0;
                    gui.refresh(player, holder);
                    return;
                }
                player.closeInventory();
                JavaPlugin plugin = gui.plugin();
                plugin.getServer()
                        .getScheduler()
                        .runTask(
                                plugin,
                                () -> {
                                    if (player.isOnline()
                                            && plugin.getServer()
                                                    .getPluginManager()
                                                    .isPluginEnabled("FuguCommandHub")) {
                                        player.performCommand("menu");
                                    }
                                });
            }
            case "home" -> {
                holder.view = ShopGui.View.HOME;
                holder.categoryId = null;
                holder.page = 0;
                gui.refresh(player, holder);
            }
            case "mode_buy" -> gui.setMode(player, holder, ShopGui.Mode.BUY);
            case "mode_sell" -> gui.setMode(player, holder, ShopGui.Mode.SELL);
            case "qty_cycle" -> gui.cycleQtyMode(player, holder);
            case "page_prev" -> gui.openPage(player, holder, holder.page - 1);
            case "page_next" -> gui.openPage(player, holder, holder.page + 1);
            case "cat" -> {
                String cat = gui.readCategory(clicked);
                if (cat != null) {
                    gui.openCategory(player, holder, cat, 0);
                }
            }
            case "item" -> handleItem(player, holder, clicked, event.getClick());
            case "bag" -> handleBag(player, holder, clicked);
            case "ticket" -> handleTicket(player, holder, event.getClick());
            case "potion" -> handlePotion(player, holder, clicked, event.getClick());
            default -> {}
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof ShopGui.Holder) {
            event.setCancelled(true);
        }
    }

    private void handleItem(Player player, ShopGui.Holder holder, ItemStack clicked, ClickType click) {
        String raw = gui.readMaterial(clicked);
        if (raw == null) {
            return;
        }
        Material material;
        try {
            material = Material.valueOf(raw);
        } catch (IllegalArgumentException ex) {
            return;
        }
        int qty = ShopGui.resolveClickQty(holder.qtyMode, click.isShiftClick(), purchases.shiftQty());
        if (holder.mode == ShopGui.Mode.BUY) {
            purchases.tryBuy(player, holder, material, qty, clicked);
        } else {
            purchases.trySell(player, holder, material, qty, clicked);
        }
    }

    private void handleBag(Player player, ShopGui.Holder holder, ItemStack clicked) {
        String rarity = gui.readBagRarity(clicked);
        if (rarity == null) {
            return;
        }
        if (holder.mode == ShopGui.Mode.BUY) {
            purchases.tryBuyBag(player, holder, rarity, clicked);
        } else {
            purchases.trySellBagOfRarity(player, holder, rarity, clicked);
        }
    }

    private void handlePotion(Player player, ShopGui.Holder holder, ItemStack clicked, ClickType click) {
        if (holder.mode != ShopGui.Mode.BUY) {
            if (!ShopPotionRules.allowsSell()) {
                player.sendMessage(Component.text(ShopTexts.cannotSell(), NamedTextColor.RED));
            }
            return;
        }
        String kindId = gui.readPotionKind(clicked);
        if (kindId == null) {
            return;
        }
        int qty = ShopGui.resolveClickQty(holder.qtyMode, click.isShiftClick(), purchases.shiftQty());
        purchases.tryBuyPotion(player, holder, kindId, qty, clicked);
    }

    private void handleTicket(Player player, ShopGui.Holder holder, ClickType click) {
        if (holder.mode != ShopGui.Mode.BUY) {
            player.sendMessage("チケットは購入モードで買えます");
            return;
        }
        int remaining = TicketSoftDep.remainingToday(player.getUniqueId());
        if (remaining < 1) {
            player.sendMessage("今日のチケット購入上限です");
            return;
        }
        int qty = click.isShiftClick() ? remaining : 1;
        TicketSoftDep.buyCommon(player, qty, () -> gui.refresh(player, holder));
    }
}
