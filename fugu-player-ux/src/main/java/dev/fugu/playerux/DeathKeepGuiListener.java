package dev.fugu.playerux;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public final class DeathKeepGuiListener implements Listener {
    private final DeathEscrowStore store;
    private final DeathKeepGui gui;
    private final DeathKeepService service;

    public DeathKeepGuiListener(
            FuguPlayerUxPlugin plugin,
            DeathEscrowStore store,
            DeathKeepGui gui,
            DeathKeepService service) {
        this.store = store;
        this.gui = gui;
        this.service = service;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof DeathKeepGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        DeathEscrow escrow = holder.escrow();
        boolean paying = service.isPaying(player.getUniqueId()) || escrow.isPaying();
        ItemStack clicked = event.getCurrentItem();
        String action = (clicked == null || clicked.getType().isAir()) ? null : gui.readAction(clicked);
        int raw = event.getRawSlot();
        ClickDecision decision = decideTopClick(escrow.isOpen(), paying, clicked != null && !clicked.getType().isAir(), action, raw);
        switch (decision) {
            case CLOSE_VIEW -> player.closeInventory();
            case REJECT_PAYING -> player.sendMessage(Component.text("決済処理中です…", NamedTextColor.RED));
            case PAY -> {
                if (escrow.selectedItems().isEmpty()) {
                    player.sendMessage(Component.text("取り戻したいアイテムを先に選んでください", NamedTextColor.RED));
                    return;
                }
                service.beginPay(player, escrow);
            }
            case SELECT_ALL -> {
                escrow.selectAll();
                gui.refresh(player, escrow, top);
            }
            case CLEAR -> {
                escrow.clearSelection();
                gui.refresh(player, escrow, top);
            }
            case LATER -> {
                player.closeInventory();
                player.sendMessage(Component.text(
                        "保管したまま閉じました — /deathkeep で再開できます", NamedTextColor.AQUA));
            }
            case CLOSE_DROP -> {
                store.dropAllAndClose(escrow);
                player.closeInventory();
                player.sendMessage(Component.text("全アイテムを死亡地点へドロップしました", NamedTextColor.YELLOW));
            }
            case TOGGLE_SLOT -> {
                Integer slot = gui.readSlot(clicked);
                if (slot == null) {
                    slot = raw;
                }
                if (!escrow.toggleSelected(slot)) {
                    return;
                }
                gui.refresh(player, escrow, top);
            }
            case IGNORE -> {}
        }
    }

    enum ClickDecision {
        CLOSE_VIEW,
        REJECT_PAYING,
        IGNORE,
        PAY,
        SELECT_ALL,
        CLEAR,
        LATER,
        CLOSE_DROP,
        TOGGLE_SLOT
    }

    static ClickDecision decideTopClick(
            boolean escrowOpen, boolean paying, boolean hasItem, String action, int rawSlot) {
        if (!escrowOpen) {
            return ClickDecision.CLOSE_VIEW;
        }
        if (paying) {
            return ClickDecision.REJECT_PAYING;
        }
        if (!hasItem) {
            return ClickDecision.IGNORE;
        }
        if ("noop".equals(action) || "info".equals(action)) {
            return ClickDecision.IGNORE;
        }
        if (action != null) {
            return switch (action) {
                case "pay" -> ClickDecision.PAY;
                case "select_all" -> ClickDecision.SELECT_ALL;
                case "clear" -> ClickDecision.CLEAR;
                case "later" -> ClickDecision.LATER;
                case "close" -> ClickDecision.CLOSE_DROP;
                default -> ClickDecision.IGNORE;
            };
        }
        if (rawSlot < 0 || rawSlot >= DeathKeepGui.MAX_ITEMS) {
            return ClickDecision.IGNORE;
        }
        return ClickDecision.TOGGLE_SLOT;
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (!(event.getInventory().getHolder() instanceof DeathKeepGui.Holder holder)) {
            return;
        }
        DeathEscrow escrow = holder.escrow();
        if (escrow.status() != DeathEscrow.Status.OPEN) {
            return;
        }
        if (service.isPaying(player.getUniqueId())) {
            return;
        }
        player.sendMessage(Component.text(
                "アイテムは保管中です — /deathkeep で再開 /deathcoords で座標",
                NamedTextColor.GOLD));
    }
}
