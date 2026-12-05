package dev.fugu.trade;

import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.UUID;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;

final class TradeListeners implements Listener {
    private final TradeService service;
    private final TradeGui gui;
    private final TradePickerGui picker;
    private volatile String recentChatKey = "";

    TradeListeners(TradeService service, TradeGui gui, TradePickerGui picker) {
        this.service = service;
        this.gui = gui;
        this.picker = picker;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getView().getTopInventory().getHolder() instanceof TradePickerGui.Holder) {
            event.setCancelled(true);
            if (player.isDead()) {
                player.closeInventory();
                return;
            }
            if (event.getClickedInventory() == null
                    || event.getClickedInventory() != event.getView().getTopInventory()) {
                return;
            }
            String action = picker.readAction(event.getCurrentItem());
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
        if (player.isDead()) {
            event.setCancelled(true);
            player.closeInventory();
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
        switch (action) {
            case TradeGui.ACT_CONFIRM -> service.confirmOrFinal(player);
            case TradeGui.ACT_CANCEL -> service.cancelByPlayer(player);
            case TradeGui.ACT_PLUS_1 -> service.addCoins(player, plusMinor(1));
            case TradeGui.ACT_PLUS_10 -> service.addCoins(player, plusMinor(10));
            case TradeGui.ACT_PLUS_100 -> service.addCoins(player, plusMinor(100));
            case TradeGui.ACT_MINUS -> service.addCoins(player, -plusMinor(1));
            case TradeGui.ACT_CLEAR -> service.clearCoins(player);
            case TradeGui.ACT_CHAT -> service.beginChatAmount(player);
            default -> {}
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

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        service.onDeath(event);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        pluginRun(() -> service.deliverPending(event.getPlayer()));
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
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        if (handleAmountChat(event.getPlayer(), text)) {
            event.setCancelled(true);
        }
    }

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.LOWEST)
    public void onLegacyChat(AsyncPlayerChatEvent event) {
        if (handleAmountChat(event.getPlayer(), event.getMessage())) {
            event.setCancelled(true);
        }
    }

    private boolean handleAmountChat(Player player, String text) {
        if (!service.waitingForAmount(player.getUniqueId())) {
            return false;
        }
        if (markOnce(player.getUniqueId(), text)) {
            pluginRun(() -> service.handleChat(player, text));
        }
        return true;
    }

    private boolean markOnce(UUID playerId, String text) {
        String key = playerId + "|" + text + "|" + (System.currentTimeMillis() / 200L);
        if (key.equals(recentChatKey)) {
            return false;
        }
        recentChatKey = key;
        return true;
    }

    private void handleOwnSlot(
            Player player, TradeSession session, int index, InventoryClickEvent event) {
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

    private void depositFromPlayer(
            Player player, TradeSession session, ItemStack current, int playerSlot) {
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

    private long plusMinor(int major) {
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
