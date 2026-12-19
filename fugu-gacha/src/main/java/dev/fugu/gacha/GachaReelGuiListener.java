package dev.fugu.gacha;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;

/** Clicks inside {@link GachaReelGui}. */
public final class GachaReelGuiListener implements Listener {
    private final GachaPullService pullService;
    private final GachaReelGui reelGui;

    public GachaReelGuiListener(GachaPullService pullService, GachaReelGui reelGui) {
        this.pullService = pullService;
        this.reelGui = reelGui;
    }

    // B-279 A-2 (GUX01): ignore already-cancelled clicks; only plain LEFT/RIGHT clicks on the
    // top inventory act. Shift/number-key/DROP/SWAP etc. are cancelled without handling.
    @EventHandler(ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof GachaReelGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        ClickType click = event.getClick();
        if (click != ClickType.LEFT && click != ClickType.RIGHT) {
            return;
        }
        if (holder.phase == GachaReelGui.Phase.SPINNING
                || pullService.isRerolling(player.getUniqueId())) {
            return;
        }
        int slot = event.getSlot();
        if (holder.phase == GachaReelGui.Phase.REROLL_PICK) {
            handleRerollPick(player, slot);
            return;
        }
        if (holder.phase == GachaReelGui.Phase.REVEALED) {
            if (slot == GachaReelGui.SLOT_CLAIM) {
                pullService.finalizeSession(player);
                player.closeInventory();
            } else if (slot == GachaReelGui.SLOT_REROLL) {
                reelGui.showRerollMenu(player);
            }
        }
    }

    private void handleRerollPick(Player player, int slot) {
        GachaRerollMode mode =
                switch (slot) {
                    case GachaReelGui.SLOT_REROLL_FULL -> GachaRerollMode.FULL;
                    case GachaReelGui.SLOT_REROLL_ITEM -> GachaRerollMode.ITEM;
                    case GachaReelGui.SLOT_REROLL_ENCHANT -> GachaRerollMode.ENCHANT;
                    case GachaReelGui.SLOT_REROLL_LEVEL -> GachaRerollMode.LEVEL;
                    case GachaReelGui.SLOT_REROLL_CANCEL -> {
                        reelGui.backToReveal(player);
                        yield null;
                    }
                    default -> null;
                };
        if (mode != null) {
            pullService.requestReroll(player, mode);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof GachaReelGui.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (!(event.getInventory().getHolder() instanceof GachaReelGui.Holder holder)) {
            return;
        }
        // B-290: one cleanup path — spin task cancel, boss-bar hide (and the
        // interruption message while SPINNING) all live in GachaReelGui.
        boolean spinning = holder.phase == GachaReelGui.Phase.SPINNING;
        reelGui.onInventoryClosed(player, holder);
        if (spinning) {
            return;
        }
        if (pullService.isRerolling(player.getUniqueId())) {
            return;
        }
        GachaSessionStore.Session session = pullService.sessions().get(player.getUniqueId());
        if (session != null && session.revealed()) {
            // Closing after reveal (or idle reroll pick) locks in current result.
            pullService.finalizeSession(player);
        }
    }
}
