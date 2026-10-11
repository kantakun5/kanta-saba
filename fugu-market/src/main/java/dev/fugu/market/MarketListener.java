package dev.fugu.market;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;

public final class MarketListener implements Listener {
    private final MarketGui gui;
    private final MarketBroker broker;

    public MarketListener(MarketGui gui, MarketBroker broker) {
        this.gui = gui;
        this.broker = broker;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        broker.remember(event.getPlayer().getUniqueId());
    }

    @EventHandler(ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        if (event.getEntity() instanceof Player) {
            return;
        }
        if (!(event.getEntity().getKiller() instanceof Player killer)) {
            return;
        }
        broker.addMobKill(killer.getUniqueId());
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof MarketGui.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof MarketGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        if (event.getClick() != ClickType.LEFT) {
            return;
        }
        int slot = event.getSlot();
        switch (holder.view) {
            case LIST -> onList(player, slot);
            case DETAIL -> onDetail(player, holder, slot);
            case CONFIRM -> onConfirm(player, holder, slot);
        }
    }

    private void onList(Player player, int slot) {
        int index = -1;
        for (int i = 0; i < MarketGui.LIST_SLOTS.length; i++) {
            if (MarketGui.LIST_SLOTS[i] == slot) {
                index = i;
                break;
            }
        }
        if (index < 0 || index >= MarketCatalog.ALL.size()) {
            return;
        }
        gui.openDetail(player, MarketCatalog.ALL.get(index).id());
    }

    private void onDetail(Player player, MarketGui.Holder holder, int slot) {
        if (slot == MarketGui.BACK) {
            gui.openList(player);
            return;
        }
        Long coins = null;
        MarketBook.Side side = null;
        if (slot == MarketGui.BUY_100) {
            side = MarketBook.Side.BUY;
            coins = 100L;
        } else if (slot == MarketGui.BUY_1000) {
            side = MarketBook.Side.BUY;
            coins = 1_000L;
        } else if (slot == MarketGui.SELL_100) {
            side = MarketBook.Side.SELL;
            coins = 100L;
        } else if (slot == MarketGui.SELL_1000) {
            side = MarketBook.Side.SELL;
            coins = 1_000L;
        }
        if (side == null || holder.instrumentId == null) {
            return;
        }
        gui.openConfirm(player, holder.instrumentId, side, coins);
    }

    private void onConfirm(Player player, MarketGui.Holder holder, int slot) {
        if (slot == MarketGui.CONFIRM_NO) {
            gui.openDetail(player, holder.instrumentId);
            return;
        }
        if (slot != MarketGui.CONFIRM_YES || holder.instrumentId == null || holder.side == null) {
            return;
        }
        player.closeInventory();
        broker.trade(player, holder.instrumentId, holder.side, holder.coins, holder.generation);
    }
}
