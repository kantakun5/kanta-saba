package dev.fugu.villager;

import org.bukkit.Bukkit;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;

public final class VillagerTradeGuiListener implements Listener {
    private final FuguVillagerBridgePlugin plugin;

    public VillagerTradeGuiListener(FuguVillagerBridgePlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getView().title() == null || !VillagerTradeGui.isOurTitle(event.getView().title())) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        ItemStack current = event.getCurrentItem();
        var tab = plugin.tradeGui().readTab(current);
        if (tab.isPresent()) {
            var clicked = tab.get();
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                var entity = Bukkit.getEntity(clicked.villagerId());
                                if (entity instanceof AbstractVillager villager
                                        && villager.isValid()) {
                                    plugin.tradeGui().open(player, villager, clicked.tab());
                                } else {
                                    player.closeInventory();
                                }
                            });
            return;
        }
        if (plugin.tradeGui().readDelivery(current).isPresent()) {
            var villagerId = plugin.tradeGui().readVillagerId(current);
            if (villagerId.isPresent()) {
                plugin.traderDelivery().deliver(player, villagerId.get());
            }
            return;
        }
        var sell = plugin.tradeGui().readSell(current);
        if (sell.isPresent()) {
            if (!player.hasPermission("fugu.villager.sell") && !player.isOp()) {
                player.sendMessage("permission fugu.villager.sell が必要");
                return;
            }
            int amount =
                    event.isShiftClick()
                            ? Math.max(
                                    1,
                                    plugin.getConfig().getInt("sell-shift-qty", 16))
                            : 1;
            plugin.traderSell().sell(player, sell.get(), amount);
            return;
        }
        VillagerTradeGui.OptionalOffer offer = plugin.tradeGui().readOffer(current);
        if (!offer.isPresent()) {
            return;
        }
        if (!player.hasPermission("fugu.villager.buy") && !player.isOp()) {
            player.sendMessage("permission fugu.villager.buy が必要");
            return;
        }
        plugin.purchaseService().tryBuy(player, offer.value());
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().title() != null && VillagerTradeGui.isOurTitle(event.getView().title())) {
            event.setCancelled(true);
        }
    }
}
