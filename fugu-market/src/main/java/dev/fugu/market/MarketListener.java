package dev.fugu.market;

import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.UUID;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;

public final class MarketListener implements Listener {
    private final MarketGui gui;
    private final MarketBroker broker;
    private final MarketAmountPrompt prompts;

    public MarketListener(MarketGui gui, MarketBroker broker, MarketAmountPrompt prompts) {
        this.gui = gui;
        this.broker = broker;
        this.prompts = prompts;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        broker.remember(playerId);
        MarketPerkService.hydrateFromStore(playerId, broker.store(), System.currentTimeMillis());
        MarketPerkService.stripRaidBlockedPerks(event.getPlayer(), broker.store());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        prompts.clear(event.getPlayer().getUniqueId());
        MarketPerkService.pruneStaleTracking(System.currentTimeMillis());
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
    public void onWorldChange(PlayerChangedWorldEvent event) {
        broker.addTransitEvent(event.getPlayer().getUniqueId());
        MarketPerkService.stripRaidBlockedPerks(event.getPlayer(), broker.store());
    }

    @EventHandler(ignoreCancelled = true)
    public void onVehicleEnter(VehicleEnterEvent event) {
        if (event.getEntered() instanceof Player player) {
            broker.addTransitEvent(player.getUniqueId());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEnchant(EnchantItemEvent event) {
        broker.addArcaneEvent(event.getEnchanter().getUniqueId());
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
        if (event.getClick() != ClickType.LEFT) {
            return;
        }
        int slot = event.getSlot();
        switch (holder.view) {
            case LIST -> onList(player, slot);
            case DETAIL -> onDetail(player, holder, slot);
            case CONFIRM -> onConfirm(player, holder, slot);
            case PORTFOLIO -> onPortfolio(player, holder, slot);
            case PENDING -> onPending(player, holder, slot);
            case HISTORY -> onHistory(player, slot);
            case NEWS -> onNews(player, slot);
            case PERKS -> onPerks(player, holder, slot);
            case RANKING -> onRanking(player, holder, slot);
            case EARNINGS -> onEarnings(player, slot);
        }
    }

    private void onList(Player player, int slot) {
        if (slot == MarketGui.LIST_PERKS) {
            gui.openPerks(player);
            return;
        }
        if (slot == MarketGui.LIST_RANK) {
            gui.openRanking(player);
            return;
        }
        if (slot == MarketGui.LIST_EARNINGS) {
            gui.openEarnings(player);
            return;
        }
        if (slot == MarketGui.LIST_NEWS) {
            gui.openNews(player);
            return;
        }
        if (slot == MarketGui.LIST_PORTFOLIO) {
            gui.openPortfolio(player);
            return;
        }
        if (slot == MarketGui.LIST_PENDING) {
            gui.openPending(player);
            return;
        }
        if (slot == MarketGui.LIST_HISTORY) {
            gui.openHistory(player);
            return;
        }
        if (slot == MarketGui.LIST_NOTIFY) {
            Boolean next = broker.tryToggleNewsNotify(player.getUniqueId());
            player.sendMessage(next == null ? MarketTexts.economy() : MarketTexts.newsNotifyToggled(next));
            gui.openList(player);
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

    private void onDetail(Player player, MarketGui.Holder holder, int slot) {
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
        Long coins = null;
        MarketBook.Side side = null;
        if (slot == MarketGui.BUY_100) {
            side = MarketBook.Side.BUY;
            coins = 100L;
        } else if (slot == MarketGui.BUY_1000) {
            side = MarketBook.Side.BUY;
            coins = 1_000L;
        } else if (slot == MarketGui.SELL_100) {
            side = MarketBook.Side.SELL;
            coins = 100L;
        } else if (slot == MarketGui.SELL_1000) {
            side = MarketBook.Side.SELL;
            coins = 1_000L;
        }
        if (side == null || holder.instrumentId == null) {
            return;
        }
        gui.openConfirm(player, holder.instrumentId, side, coins);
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

    private void onPortfolio(Player player, MarketGui.Holder holder, int slot) {
        if (slot == MarketGui.BACK) {
            gui.openList(player);
            return;
        }
        String instId = holder.slotInstruments.get(slot);
        if (instId != null) {
            gui.openDetail(player, instId);
        }
    }

    private void onPending(Player player, MarketGui.Holder holder, int slot) {
        if (slot == MarketGui.BACK) {
            gui.openList(player);
            return;
        }
        UUID pendingId = holder.slotPendingIds.get(slot);
        if (pendingId != null) {
            player.closeInventory();
            broker.cancelFxPending(player.getUniqueId(), pendingId);
            return;
        }
        UUID limitId = holder.slotLimitIds.get(slot);
        if (limitId != null) {
            player.closeInventory();
            broker.cancelLimitOrder(player.getUniqueId(), limitId);
        }
    }

    private void onHistory(Player player, int slot) {
        if (slot == MarketGui.BACK) {
            gui.openList(player);
        }
    }

    private void onNews(Player player, int slot) {
        if (slot == MarketGui.NEWS_BACK) {
            gui.openList(player);
            return;
        }
        if (slot == MarketGui.NEWS_TOGGLE) {
            Boolean next = broker.tryToggleNewsNotify(player.getUniqueId());
            player.sendMessage(next == null ? MarketTexts.economy() : MarketTexts.newsNotifyToggled(next));
            gui.openNews(player);
        }
    }

    private void onPerks(Player player, MarketGui.Holder holder, int slot) {
        if (slot == MarketGui.NEWS_BACK) {
            gui.openList(player);
            return;
        }
        String instId = holder.slotInstruments.get(slot);
        if (instId != null) {
            broker.claimShareholderPerk(player, instId);
            gui.openPerks(player);
        }
    }

    private void onRanking(Player player, MarketGui.Holder holder, int slot) {
        if (slot == MarketGui.RANK_BACK) {
            gui.openList(player);
            return;
        }
        String instId = holder.slotInstruments.get(slot);
        if (instId != null) {
            gui.openDetail(player, instId);
        }
    }

    private void onEarnings(Player player, int slot) {
        if (slot == MarketGui.NEWS_BACK) {
            gui.openList(player);
        }
    }
}
