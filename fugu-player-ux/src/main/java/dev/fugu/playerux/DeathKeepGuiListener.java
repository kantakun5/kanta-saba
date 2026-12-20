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
        boolean writeBlocked = store != null && store.isWriteBlocked();
        ItemStack clicked = event.getCurrentItem();
        String action = (clicked == null || clicked.getType().isAir()) ? null : gui.readAction(clicked);
        int raw = event.getRawSlot();
        ClickDecision decision = decideTopClick(escrow.isOpen(), paying, clicked != null && !clicked.getType().isAir(), action, raw, writeBlocked);
        switch (decision) {
            case CLOSE_VIEW -> player.closeInventory();
            case REJECT_BLOCKED -> player.sendMessage(Component.text(
                    DeathKeepService.blockedMessageFor(store), NamedTextColor.RED));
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
                if (writeBlocked) {
                    // Defence in depth: the store drop below is also refused while blocked/held,
                    // and no success message may be sent for a drop that did not happen.
                    player.sendMessage(Component.text(
                            DeathKeepService.blockedMessageFor(store), NamedTextColor.RED));
                    return;
                }
                // B-271 §8.5: the "dropped" success text is shown only after the close-drop
                // operation is CONFIRMED (drops + sync save journaled); failure keeps the view
                // open with a held/blocked message instead.
                if (store.dropAllAndClose(escrow)) {
                    player.closeInventory();
                    player.sendMessage(Component.text("全アイテムを死亡地点へドロップしました", NamedTextColor.YELLOW));
                } else {
                    player.sendMessage(Component.text(
                            DeathKeepService.blockedMessageFor(store), NamedTextColor.RED));
                }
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
        REJECT_BLOCKED,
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
        return decideTopClick(escrowOpen, paying, hasItem, action, rawSlot, false);
    }

    static ClickDecision decideTopClick(
            boolean escrowOpen,
            boolean paying,
            boolean hasItem,
            String action,
            int rawSlot,
            boolean writeBlocked) {
        if (!escrowOpen) {
            return ClickDecision.CLOSE_VIEW;
        }
        if (writeBlocked) {
            // Read-only while blocked: inspecting filler/info and merely closing the view
            // stay available; every ledger/economy-affecting click is refused.
            if (!hasItem || "noop".equals(action) || "info".equals(action)) {
                return ClickDecision.IGNORE;
            }
            if ("later".equals(action)) {
                return ClickDecision.LATER;
            }
            return ClickDecision.REJECT_BLOCKED;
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
        if (store != null && store.isWriteBlocked()) {
            player.sendMessage(Component.text(
                    DeathKeepService.blockedMessageFor(store) + "（表示のみ可能です）", NamedTextColor.RED));
            return;
        }
        player.sendMessage(Component.text(
                "アイテムは保管中です — /deathkeep で再開 /deathcoords で座標",
                NamedTextColor.GOLD));
    }
}
