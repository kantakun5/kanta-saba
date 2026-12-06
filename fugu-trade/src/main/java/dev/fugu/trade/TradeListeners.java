package dev.fugu.trade;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

final class TradeListeners implements Listener {
    private final TradeService service;
    private final TradeGui gui;
    private final TradePickerGui picker;

    TradeListeners(TradeService service, TradeGui gui, TradePickerGui picker) {
        this.service = service;
        this.gui = gui;
        this.picker = picker;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getView().getTopInventory().getHolder() instanceof TradePickerGui.Holder pickerHolder) {
            event.setCancelled(true);
            if (event.getClickedInventory() == null
                    || event.getClickedInventory() != event.getView().getTopInventory()) {
                return;
            }
            String action = picker.readAction(event.getCurrentItem());
            if (TradePickerGui.ACT_PREV.equals(action)) {
                picker.openPage(player, pickerHolder, pickerHolder.page - 1);
                return;
            }
            if (TradePickerGui.ACT_NEXT.equals(action)) {
                picker.openPage(player, pickerHolder, pickerHolder.page + 1);
                return;
            }
            if ("close".equals(action)) {
                player.closeInventory();
                picker.plugin()
                        .getServer()
                        .getScheduler()
                        .runTask(
                                picker.plugin(),
                                () -> {
                                    if (player.isOnline()
                                            && picker.plugin()
                                                    .getServer()
                                                    .getPluginManager()
                                                    .isPluginEnabled("FuguCommandHub")) {
                                        player.performCommand("menu");
                                    }
                                });
                return;
            }
            if (action != null && action.startsWith(TradePickerGui.PLAYER_PREFIX)) {
                String name = action.substring(TradePickerGui.PLAYER_PREFIX.length());
                player.closeInventory();
                player.performCommand("trade " + name);
            }
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof TradeGui.Holder holder)) {
            return;
        }
        TradeSession session = service.sessionById(holder.sessionId);
        if (session == null) {
            event.setCancelled(true);
            player.closeInventory();
            return;
        }
        boolean top =
                event.getClickedInventory() != null
                        && event.getClickedInventory() == event.getView().getTopInventory();
        if (!top
                && !event.isShiftClick()
                && event.getHotbarButton() < 0
                && event.getClick() != ClickType.DOUBLE_CLICK
                && event.getClick() != ClickType.NUMBER_KEY
                && event.getClick() != ClickType.SWAP_OFFHAND) {
            return;
        }
        event.setCancelled(true);
        if (!top && event.isShiftClick()) {
            depositFromPlayer(player, session, event.getCurrentItem(), event.getSlot());
            return;
        }
        if (!top) {
            return;
        }
        int slot = event.getRawSlot();
        if (TradeSlots.partnerIndex(slot) >= 0 || TradeSlots.isDivider(slot)) {
            player.sendMessage("相手の枠は閲覧のみです");
            return;
        }
        int own = TradeSlots.ownIndex(slot);
        if (own >= 0) {
            if (!session.offering()) {
                player.sendMessage("精算中は動かせません");
                return;
            }
            handleOwnSlot(player, session, own, event);
            return;
        }
        String action = gui.readAction(event.getCurrentItem());
        if (action == null || "noop".equals(action)) {
            return;
        }
        long deltaMajor = TradeGui.coinDeltaMajor(action, event.getClick());
        if (deltaMajor != 0L) {
            service.addCoins(player, plusMinor(deltaMajor));
            return;
        }
        switch (action) {
            case TradeGui.ACT_CONFIRM -> service.confirmOrFinal(player);
            case TradeGui.ACT_CANCEL -> service.cancelByPlayer(player);
            case TradeGui.ACT_CLEAR -> service.clearCoins(player);
            case TradeGui.ACT_CHAT -> service.beginChatAmount(player);
            default -> {
            }
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof TradeGui.Holder
                || event.getView().getTopInventory().getHolder() instanceof TradePickerGui.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof TradeGui.Holder holder)) {
            return;
        }
        TradeSession session = service.sessionById(holder.sessionId);
        if (session != null && session.offering()) {
            player.sendMessage("取引は続行中です。/trade で再開。キャンセルは GUI のボタンから。");
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        service.onQuit(event.getPlayer());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        service.onJoin(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        if (!service.waitingForAmount(player.getUniqueId())) {
            return;
        }
        event.setCancelled(true);
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        pluginRun(() -> service.handleChat(player, text));
    }

    private void handleOwnSlot(Player player, TradeSession session, int index, InventoryClickEvent event) {
        ItemStack cursor = event.getCursor();
        if (TradeSession.isEmpty(cursor)) {
            ItemStack took = session.takeSlot(player.getUniqueId(), index);
            event.getView().setCursor(took);
            if (!TradeSession.isEmpty(took)) {
                service.onOfferMutated(session);
            }
            return;
        }
        String reject = service.tryPlace(player, cursor);
        if (reject != null) {
            player.sendMessage(reject);
            return;
        }
        ItemStack incoming = cursor.clone();
        ItemStack previous = session.swapSlot(player.getUniqueId(), index, incoming);
        event.getView().setCursor(previous);
        service.onOfferMutated(session);
    }

    private void depositFromPlayer(Player player, TradeSession session, ItemStack current, int playerSlot) {
        if (!session.offering()) {
            return;
        }
        if (TradeSession.isEmpty(current)) {
            return;
        }
        String reject = service.tryPlace(player, current);
        if (reject != null) {
            player.sendMessage(reject);
            return;
        }
        int empty = session.firstEmpty(player.getUniqueId());
        if (empty < 0) {
            player.sendMessage("提示枠がいっぱいです");
            return;
        }
        ItemStack moving = current.clone();
        session.swapSlot(player.getUniqueId(), empty, moving);
        player.getInventory().setItem(playerSlot, null);
        service.onOfferMutated(session);
    }

    private long plusMinor(long major) {
        int scale = service.economy().scale();
        long mul = 1L;
        for (int i = 0; i < scale; i++) {
            mul *= 10L;
        }
        return major * mul;
    }

    private void pluginRun(Runnable task) {
        gui.plugin().getServer().getScheduler().runTask(gui.plugin(), task);
    }
}
