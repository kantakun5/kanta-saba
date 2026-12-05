package dev.fugu.villager;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;

public final class VillagerInteractListener implements Listener {
    private final FuguVillagerBridgePlugin plugin;

    public VillagerInteractListener(FuguVillagerBridgePlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteract(PlayerInteractEntityEvent event) {
        if (!plugin.getConfig().getBoolean("enabled", true)) {
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (!(event.getRightClicked() instanceof AbstractVillager villager)) {
            return;
        }
        Player player = event.getPlayer();
        event.setCancelled(true);
        var fixed = plugin.traders().definition(villager);
        if (fixed.isPresent()) {
            TraderDefinition def = fixed.get();
            if (plugin.traders().unlockTrader(player, def.id())) {
                player.sendMessage(
                        Component.text(
                                def.displayName() + " を /shop から遠隔利用できるようになりました！",
                                NamedTextColor.GREEN));
            }
            if (plugin.shopBridge() != null && plugin.shopBridge().isCompanionCapable(player)) {
                plugin.shopBridge().openTrader(player, def, "BUY", 0);
                return;
            }
            plugin.tradeGui()
                    .openTrader(player, villager.getUniqueId(), def, VillagerTradeGui.Tab.BUY, 0);
            return;
        }
        plugin.tradeGui().openVanilla(player, villager, 0);
    }
}
