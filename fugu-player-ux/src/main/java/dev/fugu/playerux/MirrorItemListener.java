package dev.fugu.playerux;

import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class MirrorItemListener implements Listener {
    private final FuguPlayerUxPlugin plugin;

    public MirrorItemListener(FuguPlayerUxPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(ignoreCancelled = true)
    public void onUse(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        ItemStack item = event.getItem();
        if (!isMirror(item)) {
            return;
        }
        event.setCancelled(true);
        MirrorService.run(plugin, event.getPlayer());
    }

    static boolean isMirror(ItemStack item) {
        if (item == null || item.getType() != Material.ENDER_EYE) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        return meta != null && meta.hasDisplayName() && meta.getDisplayName().contains("魔法の鏡");
    }
}
