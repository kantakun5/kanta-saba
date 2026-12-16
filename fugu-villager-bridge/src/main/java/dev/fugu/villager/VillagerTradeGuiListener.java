package dev.fugu.villager;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public final class VillagerTradeGuiListener implements Listener {
    private final FuguVillagerBridgePlugin plugin;

    public VillagerTradeGuiListener(FuguVillagerBridgePlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof ShopHubHolder hubHolder) {
            handleHubClick(event, player, top, hubHolder);
            return;
        }
        if (top.getHolder() instanceof TraderGuiHolder holder) {
            handleTraderClick(event, player, top, holder);
        }
    }

    private void handleHubClick(
            InventoryClickEvent event, Player player, Inventory top, ShopHubHolder hubHolder) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            return;
        }
        ItemStack current = event.getCurrentItem();
        String action = plugin.shopHubGui().readAction(current);
        if (action == null || ShopHubGui.ACTION_NOOP.equals(action)) {
            return;
        }
        switch (action) {
            case ShopHubGui.ACTION_CLOSE -> player.closeInventory();
            case ShopHubGui.ACTION_HUB ->
                    Bukkit.getScheduler()
                            .runTask(plugin, () -> plugin.shopHubGui().openHub(player));
            case ShopHubGui.ACTION_PREV ->
                    Bukkit.getScheduler()
                            .runTask(
                                    plugin,
                                    () ->
                                            plugin.shopHubGui()
                                                    .openSearch(
                                                            player,
                                                            hubHolder.query(),
                                                            hubHolder.page() - 1));
            case ShopHubGui.ACTION_NEXT ->
                    Bukkit.getScheduler()
                            .runTask(
                                    plugin,
                                    () ->
                                            plugin.shopHubGui()
                                                    .openSearch(
                                                            player,
                                                            hubHolder.query(),
                                                            hubHolder.page() + 1));
            case ShopHubGui.ACTION_OPEN_BLACKMARKET_SELL -> {
                TraderDefinition bm = plugin.traders().get("blackmarket").orElse(null);
                if (bm == null) {
                    return;
                }
                // B-238 §5.3: unlock verdict resolves async; GUI opens on the main thread only
                // when unlocked (fail-closed on error/absent Core).
                plugin.traders()
                        .isUnlockedAsync(player, bm.id())
                        .whenComplete(
                                (unlocked, error) ->
                                        Bukkit.getScheduler()
                                                .runTask(
                                                        plugin,
                                                        () -> {
                                                            if (!player.isOnline()) {
                                                                return;
                                                            }
                                                            if (error != null
                                                                    || !Boolean.TRUE.equals(unlocked)) {
                                                                player.sendMessage(
                                                                        Component.text(
                                                                                bm.displayName()
                                                                                        + " は未解放です。拠点の闇市NPCに話しかけて解放してください",
                                                                                NamedTextColor.RED));
                                                                return;
                                                            }
                                                            plugin.tradeGui()
                                                                    .openTrader(
                                                                            player,
                                                                            bm,
                                                                            VillagerTradeGui.Tab.SELL,
                                                                            0);
                                                        }));
            }
            case ShopHubGui.ACTION_OPEN_TRADER -> {
                String traderId = plugin.shopHubGui().readTraderId(current);
                int targetPage = plugin.shopHubGui().readTargetPage(current);
                TraderDefinition def = plugin.traders().get(traderId).orElse(null);
                if (def == null) {
                    return;
                }
                plugin.traders()
                        .isUnlockedAsync(player, def.id())
                        .whenComplete(
                                (unlocked, error) ->
                                        Bukkit.getScheduler()
                                                .runTask(
                                                        plugin,
                                                        () -> {
                                                            if (!player.isOnline()) {
                                                                return;
                                                            }
                                                            if (error != null
                                                                    || !Boolean.TRUE.equals(unlocked)) {
                                                                player.sendMessage(
                                                                        Component.text(
                                                                                def.displayName()
                                                                                        + " は未解放です。拠点のNPCに話しかけると /shop から遠隔利用できます",
                                                                                NamedTextColor.RED));
                                                                return;
                                                            }
                                                            plugin.tradeGui()
                                                                    .openTrader(
                                                                            player,
                                                                            def,
                                                                            VillagerTradeGui.Tab.BUY,
                                                                            targetPage);
                                                        }));
            }
            default -> {}
        }
    }

    private void handleTraderClick(
            InventoryClickEvent event, Player player, Inventory top, TraderGuiHolder holder) {
        event.setCancelled(true);
        if (event.getClickedInventory() != top) {
            if (holder.isFixedTrader()
                    && holder.tab() == VillagerTradeGui.Tab.SELL
                    && event.getClickedInventory() == player.getInventory()) {
                ClickType click = event.getClick();
                if (click == ClickType.LEFT
                        || click == ClickType.RIGHT
                        || click == ClickType.SHIFT_LEFT
                        || click == ClickType.SHIFT_RIGHT) {
                    ItemStack stack = event.getCurrentItem();
                    if (stack != null && !stack.getType().isAir()) {
                        if (!player.hasPermission("fugu.villager.sell")) {
                            player.sendMessage("permission fugu.villager.sell が必要");
                            return;
                        }
                        int qty = click.isShiftClick() ? stack.getAmount() : 1;
                        plugin.traderSell().sellPlayerSlot(player, holder, event.getSlot(), qty);
                    }
                }
            }
            return;
        }
        ItemStack current = event.getCurrentItem();
        String action = plugin.tradeGui().readAction(current);
        if (action == null || VillagerTradeGui.ACTION_NOOP.equals(action)) {
            return;
        }
        switch (action) {
            case VillagerTradeGui.ACTION_CLOSE -> player.closeInventory();
            case VillagerTradeGui.ACTION_HUB -> {
                if (holder.isFixedTrader()) {
                    Bukkit.getScheduler()
                            .runTask(plugin, () -> plugin.shopHubGui().openHub(player));
                }
            }
            case VillagerTradeGui.ACTION_PREV, VillagerTradeGui.ACTION_NEXT -> {
                int targetPage =
                        VillagerTradeGui.ACTION_PREV.equals(action)
                                ? holder.page() - 1
                                : holder.page() + 1;
                Bukkit.getScheduler()
                        .runTask(
                                plugin,
                                () -> {
                                    if (holder.isFixedTrader()) {
                                        plugin.traders()
                                                .get(holder.traderId())
                                                .ifPresentOrElse(
                                                        def ->
                                                                plugin.tradeGui()
                                                                        .openTrader(
                                                                                player,
                                                                                holder.villagerId(),
                                                                                def,
                                                                                holder.tab(),
                                                                                targetPage),
                                                        player::closeInventory);
                                    } else {
                                        Entity entity =
                                                holder.villagerId() == null
                                                        ? null
                                                        : Bukkit.getEntity(holder.villagerId());
                                        if (entity instanceof AbstractVillager villager
                                                && villager.isValid()) {
                                            plugin.tradeGui()
                                                    .openVanilla(player, villager, targetPage);
                                        } else {
                                            player.closeInventory();
                                        }
                                    }
                                });
            }
            case VillagerTradeGui.ACTION_TAB_BUY, VillagerTradeGui.ACTION_TAB_SELL -> {
                if (!holder.isFixedTrader()) {
                    return;
                }
                VillagerTradeGui.Tab nextTab =
                        VillagerTradeGui.ACTION_TAB_BUY.equals(action)
                                ? VillagerTradeGui.Tab.BUY
                                : VillagerTradeGui.Tab.SELL;
                Bukkit.getScheduler()
                        .runTask(
                                plugin,
                                () ->
                                        plugin.traders()
                                                .get(holder.traderId())
                                                .ifPresentOrElse(
                                                        def ->
                                                                plugin.tradeGui()
                                                                        .openTrader(
                                                                                player,
                                                                                holder.villagerId(),
                                                                                def,
                                                                                nextTab,
                                                                                0),
                                                        player::closeInventory));
            }
            case VillagerTradeGui.ACTION_DELIVERY -> {
                if (holder.isFixedTrader()) {
                    plugin.traderDelivery().deliver(player, holder, holder.traderId());
                }
            }
            case VillagerTradeGui.ACTION_SELL -> {
                var sell = plugin.tradeGui().readSell(current);
                if (sell.isEmpty()) {
                    return;
                }
                if (!player.hasPermission("fugu.villager.sell")) {
                    player.sendMessage("permission fugu.villager.sell が必要");
                    return;
                }
                int amount =
                        event.isShiftClick()
                                ? Math.max(1, plugin.getConfig().getInt("sell-shift-qty", 16))
                                : 1;
                plugin.traderSell().sell(player, holder, sell.get(), amount);
            }
            case VillagerTradeGui.ACTION_OFFER -> {
                VillagerTradeGui.OptionalOffer offer = plugin.tradeGui().readOffer(current);
                if (!offer.isPresent()) {
                    return;
                }
                if (!player.hasPermission("fugu.villager.buy")) {
                    player.sendMessage("permission fugu.villager.buy が必要");
                    return;
                }
                plugin.purchaseService().tryBuy(player, holder, offer.value());
            }
            default -> {}
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        var holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof TraderGuiHolder || holder instanceof ShopHubHolder) {
            event.setCancelled(true);
        }
    }
}
