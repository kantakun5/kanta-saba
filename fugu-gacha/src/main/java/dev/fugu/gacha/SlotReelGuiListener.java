package dev.fugu.gacha;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;

/** Clicks inside {@link SlotReelGui}. */
public final class SlotReelGuiListener implements Listener {
    private final SlotService slotService;

    public SlotReelGuiListener(SlotService slotService) {
        this.slotService = slotService;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof SlotReelGui.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof SlotReelGui.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (!(event.getInventory().getHolder() instanceof SlotReelGui.Holder holder)) {
            return;
        }
        if (holder.spinTask != null) {
            holder.spinTask.cancel();
            holder.spinTask = null;
        }
        slotService.onGuiClosed(holder.playerId);
    }
}
