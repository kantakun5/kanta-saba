package dev.fugu.villager;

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
