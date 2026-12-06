package dev.fugu.market;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class MarketListener implements Listener {
    private final JavaPlugin plugin;
    private final MarketGui gui;
    private final MarketBroker broker;
    private final MarketAmountPrompt prompts;

    public MarketListener(MarketGui gui, MarketBroker broker, MarketAmountPrompt prompts) {
        this(null, gui, broker, prompts);
    }

    public MarketListener(
            JavaPlugin plugin, MarketGui gui, MarketBroker broker, MarketAmountPrompt prompts) {
        this.plugin = plugin;
        this.gui = gui;
        this.broker = broker;
        this.prompts = prompts;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        broker.remember(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        prompts.clear(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        if (prompts.consider(event.getPlayer(), text)) {
            event.setCancelled(true);
        }
    }

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.LOWEST)
    public void onLegacyChat(AsyncPlayerChatEvent event) {
        if (prompts.consider(event.getPlayer(), event.getMessage())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        if (event.getEntity() instanceof Player) {
            return;
        }
        if (!(event.getEntity().getKiller() instanceof Player killer)) {
            return;
        }
        broker.addMobKill(killer.getUniqueId());
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof MarketGui.Holder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof MarketGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) {
            return;
        }
        ClickType click = event.getClick();
        if (click != ClickType.LEFT && click != ClickType.SHIFT_LEFT) {
            return;
        }
        int slot = event.getSlot();
        switch (holder.view) {
            case LIST -> onList(player, slot);
            case DETAIL -> onDetail(player, holder, slot, click.isShiftClick());
            case CONFIRM -> onConfirm(player, holder, slot);
        }
    }

    private void onList(Player player, int slot) {
        if (slot == MarketGui.LIST_MENU) {
            player.closeInventory();
            if (plugin != null && plugin.isEnabled()) {
                try {
                    plugin.getServer()
                            .getScheduler()
                            .runTask(
                                    plugin,
                                    () -> {
                                        if (player.isOnline()
                                                && plugin.getServer()
                                                        .getPluginManager()
                                                        .isPluginEnabled("FuguCommandHub")) {
                                            player.performCommand("menu");
                                        }
                                    });
                } catch (RuntimeException ignored) {
                    // Ignore during shutdown.
                }
            }
            return;
        }
        int index = -1;
        for (int i = 0; i < MarketGui.LIST_SLOTS.length; i++) {
            if (MarketGui.LIST_SLOTS[i] == slot) {
                index = i;
                break;
            }
        }
        if (index < 0 || index >= MarketCatalog.ALL.size()) {
            return;
        }
        gui.openDetail(player, MarketCatalog.ALL.get(index).id());
    }

    private void onDetail(Player player, MarketGui.Holder holder, int slot, boolean shiftClick) {
        if (slot == MarketGui.BACK) {
            gui.openList(player);
            return;
        }
        if (holder.instrumentId == null) {
            return;
        }
        if (slot == MarketGui.BUY_CUSTOM) {
            prompts.begin(player, holder.instrumentId, MarketBook.Side.BUY);
            return;
        }
        if (slot == MarketGui.SELL_CUSTOM) {
            prompts.begin(player, holder.instrumentId, MarketBook.Side.SELL);
            return;
        }
        long costMinor = broker.book().positionCost(player.getUniqueId(), holder.instrumentId);
        MarketGui.DetailOrder order =
                MarketGui.resolveDetailOrder(slot, shiftClick, costMinor);
        if (order == null) {
            if (slot == MarketGui.SELL_ALL) {
                player.sendMessage(MarketTexts.refuse(MarketBook.Refuse.POSITION));
            }
            return;
        }
        gui.openConfirm(player, holder.instrumentId, order.side(), order.coins());
    }

    private void onConfirm(Player player, MarketGui.Holder holder, int slot) {
        if (slot == MarketGui.CONFIRM_NO) {
            gui.openDetail(player, holder.instrumentId);
            return;
        }
        if (slot != MarketGui.CONFIRM_YES || holder.instrumentId == null || holder.side == null) {
            return;
        }
        player.closeInventory();
        broker.trade(player, holder.instrumentId, holder.side, holder.coins, holder.generation);
    }
}
