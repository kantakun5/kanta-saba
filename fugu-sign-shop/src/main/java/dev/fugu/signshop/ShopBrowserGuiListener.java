package dev.fugu.signshop;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Click/drag handler for {@link ShopBrowserGui}; cancels all item movement and supports remote
 * buy/sell (Left-Click ×1, Shift+Left-Click bulk ×16), own-shop remote management, and Right-Click
 * coordinate lookup.
 */
public final class ShopBrowserGuiListener implements Listener {
    interface RemoteActionPort {
        ShopRecord latestShop(ShopRecord fallback);

        ShopPricing.Quote quoteFor(ShopRecord shop);

        String formatQuote(ShopPricing.Quote quote);

        void openManage(Player player, ShopRecord shop);

        void executeRemoteTrade(Player player, ShopRecord shop, int qty, Runnable onSettled);
    }

    private record ConfirmKey(UUID playerId, UUID shopId) {}

    private record PendingConfirm(
            long atMs,
            ShopMode mode,
            PricingMode pricingMode,
            long quotedMinor,
            ItemStack template) {}

    private final SignShopPlugin plugin;
    private final ShopBrowserGui gui;
    private final RemoteActionPort actionPort;
    private final LongSupplier clockMs;
    private final Map<ConfirmKey, PendingConfirm> pendingConfirmations = new ConcurrentHashMap<>();

    public ShopBrowserGuiListener(SignShopPlugin plugin, ShopBrowserGui gui) {
        this(plugin, gui, plugin != null ? new PluginActionPort(plugin) : null, System::currentTimeMillis);
    }

    ShopBrowserGuiListener(
            SignShopPlugin plugin,
            ShopBrowserGui gui,
            RemoteActionPort actionPort,
            LongSupplier clockMs) {
        this.plugin = plugin;
        this.gui = gui;
        this.actionPort = actionPort;
        this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            UUID id = event.getPlayer().getUniqueId();
            pendingConfirmations.keySet().removeIf(k -> id.equals(k.playerId()));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof ShopBrowserGui.Holder holder)) {
            return;
        }
        event.setCancelled(true);
        ClickType click = event.getClick();
        boolean isLeft = click == ClickType.LEFT;
        boolean isRight = click == ClickType.RIGHT;
        boolean isShiftLeft = click == ClickType.SHIFT_LEFT;
        if (!isLeft && !isRight && !isShiftLeft) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null
                || !event.getClickedInventory().equals(event.getView().getTopInventory())) {
            return;
        }
        int slot = event.getSlot();
        if (isShiftLeft && !holder.slotShops.containsKey(slot)) {
            return;
        }
        switch (slot) {
            case ShopBrowserGui.SLOT_FILTER_ALL -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(
                        player,
                        () ->
                                gui.open(
                                        player,
                                        ShopBrowser.FilterMode.ALL,
                                        holder.sort,
                                        holder.query,
                                        0));
            }
            case ShopBrowserGui.SLOT_FILTER_SELL -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(
                        player,
                        () ->
                                gui.open(
                                        player,
                                        ShopBrowser.FilterMode.SELL,
                                        holder.sort,
                                        holder.query,
                                        0));
            }
            case ShopBrowserGui.SLOT_FILTER_BUY -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(
                        player,
                        () ->
                                gui.open(
                                        player,
                                        ShopBrowser.FilterMode.BUY,
                                        holder.sort,
                                        holder.query,
                                        0));
            }
            case ShopBrowserGui.SLOT_FILTER_IN_STOCK -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(
                        player,
                        () ->
                                gui.open(
                                        player,
                                        ShopBrowser.FilterMode.IN_STOCK,
                                        holder.sort,
                                        holder.query,
                                        0));
            }
            case ShopBrowserGui.SLOT_HELP -> {
                ShopBrowserGui.clickSound(player);
                player.sendMessage(
                        "§6[看板店] §f出品: 商品を持ってチェストを Shift+左クリック / 売買: 現地・遠隔とも一律 税 2%（半額国庫/半額焼却）");
            }
            case ShopBrowserGui.SLOT_SORT -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(
                        player,
                        () -> gui.open(player, holder.filter, holder.sort.next(), holder.query, 0));
            }
            case ShopBrowserGui.SLOT_MY_SALES -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(
                        player,
                        () -> {
                            player.closeInventory();
                            if (plugin != null) {
                                plugin.showSales(player, 10);
                            }
                        });
            }
            case ShopBrowserGui.SLOT_CLOSE -> {
                ShopBrowserGui.clickSound(player);
                runNextTick(player, player::closeInventory);
            }
            case ShopBrowserGui.SLOT_PREV -> {
                if (holder.page > 0) {
                    ShopBrowserGui.clickSound(player);
                    runNextTick(
                            player,
                            () ->
                                    gui.open(
                                            player,
                                            holder.filter,
                                            holder.sort,
                                            holder.query,
                                            holder.page - 1));
                }
            }
            case ShopBrowserGui.SLOT_NEXT -> {
                if (holder.page + 1 < holder.totalPages) {
                    ShopBrowserGui.clickSound(player);
                    runNextTick(
                            player,
                            () ->
                                    gui.open(
                                            player,
                                            holder.filter,
                                            holder.sort,
                                            holder.query,
                                            holder.page + 1));
                }
            }
            case ShopBrowserGui.SLOT_SEARCH_BADGE -> {
                if (holder.query != null && !holder.query.isBlank()) {
                    ShopBrowserGui.clickSound(player);
                    runNextTick(
                            player, () -> gui.open(player, holder.filter, holder.sort, "", 0));
                }
            }
            default -> {
                ShopBrowser.Entry entry = holder.slotShops.get(slot);
                if (entry == null) {
                    return;
                }
                ShopBrowserGui.clickSound(player);
                if (isRight || actionPort == null) {
                    ShopRecord live = actionPort != null ? actionPort.latestShop(entry.shop()) : entry.shop();
                    if (live == null) {
                        player.sendMessage("この看板店はすでに削除されています");
                        runNextTick(player, () -> reopenSame(player, holder));
                        return;
                    }
                    player.sendMessage(gui.formatShopClickMessage(live, ShopVisuals.stockForSign(live), player));
                    return;
                }
                if (player.isDead()) {
                    player.sendMessage("死亡中は操作できません");
                    return;
                }
                ShopRecord latest = actionPort.latestShop(entry.shop());
                if (latest == null) {
                    player.sendMessage("この看板店はすでに削除されています");
                    runNextTick(player, () -> reopenSame(player, holder));
                    return;
                }
                if (player.getUniqueId().equals(latest.ownerId())) {
                    runNextTick(player, () -> actionPort.openManage(player, latest));
                    return;
                }
                long displayedMinor =
                        holder.slotQuotedMinor.getOrDefault(slot, entry.shop().unitPriceMinor());
                ShopPricing.Quote quote = actionPort.quoteFor(latest);
                if (!matchesDisplayedTerms(entry, displayedMinor, latest, quote)) {
                    player.sendMessage(
                            Component.text(
                                    "この店の価格または内容が更新されたため取引を中止しました。最新の一覧を開き直します",
                                    NamedTextColor.YELLOW));
                    runNextTick(player, () -> reopenSame(player, holder));
                    return;
                }
                if (!confirmRemoteCustomerTrade(player, latest, quote, clockMs.getAsLong())) {
                    return;
                }
                int qty =
                        (isShiftLeft && !ItemNames.isHighRisk(latest.template()))
                                ? ShopPurchaseService.MAX_BULK_QUANTITY
                                : 1;
                runNextTick(
                        player,
                        () -> {
                            if (player.isDead()) {
                                return;
                            }
                            ShopRecord fresh = actionPort.latestShop(latest);
                            ShopPricing.Quote freshQuote = fresh == null ? null : actionPort.quoteFor(fresh);
                            if (fresh == null || !matchesDisplayedTerms(entry, displayedMinor, fresh, freshQuote)) {
                                player.sendMessage(
                                        Component.text(
                                                "この店の価格または内容が更新されたため取引を中止しました。最新の一覧を開き直します",
                                                NamedTextColor.YELLOW));
                                if (isViewingBrowser(player)) {
                                    reopenCurrentOr(player, holder);
                                }
                                return;
                            }
                            actionPort.executeRemoteTrade(
                                    player,
                                    fresh,
                                    qty,
                                    () ->
                                            runNextTick(
                                                    player,
                                                    () -> {
                                                        if (isViewingBrowser(player)) {
                                                            reopenCurrentOr(player, holder);
                                                        }
                                                    }));
                        });
            }
        }
    }

    boolean confirmRemoteCustomerTrade(
            Player player, ShopRecord shop, ShopPricing.Quote quote, long nowMs) {
        pendingConfirmations
                .entrySet()
                .removeIf(
                        e ->
                                nowMs - e.getValue().atMs() < 0L
                                        || nowMs - e.getValue().atMs() > ShopListener.CONFIRM_WINDOW_MS);
        ItemStack currentTemplate = shop.template();
        ConfirmKey key = new ConfirmKey(player.getUniqueId(), shop.shopId());
        PendingConfirm prev = pendingConfirmations.remove(key);
        boolean withinWindow =
                prev != null
                        && nowMs - prev.atMs() >= 0L
                        && nowMs - prev.atMs() <= ShopListener.CONFIRM_WINDOW_MS;
        if (!ItemNames.isHighRisk(currentTemplate)) {
            if (withinWindow) {
                player.sendMessage(
                        Component.text("店の内容または価格が変更されたため、再度確認してください", NamedTextColor.RED));
                return false;
            }
            return true;
        }
        PricingMode currentPricingMode = quote != null ? quote.mode() : shop.pricingMode();
        long currentQuotedMinor = quote != null ? quote.amountMinor() : shop.unitPriceMinor();
        boolean sameTerms =
                prev != null
                        && prev.mode() == shop.mode()
                        && prev.pricingMode() == currentPricingMode
                        && prev.quotedMinor() == currentQuotedMinor
                        && ChestStock.matches(currentTemplate, prev.template())
                        && Objects.equals(currentTemplate, prev.template());
        if (withinWindow && sameTerms) {
            return true;
        }
        if (withinWindow) {
            player.sendMessage(
                    Component.text("店の内容または価格が変更されたため、再度確認してください", NamedTextColor.RED));
        }
        pendingConfirmations.put(
                key,
                new PendingConfirm(
                        nowMs, shop.mode(), currentPricingMode, currentQuotedMinor, currentTemplate));
        String priceText = actionPort != null && quote != null ? actionPort.formatQuote(quote) : "";
        String tag = shop.mode() == ShopMode.BUY ? "[遠隔売却確認] " : "[遠隔購入確認] ";
        String prompt =
                shop.mode() == ShopMode.BUY
                        ? " — 5秒以内にもう一度左クリックで遠隔売却確定"
                        : " — 5秒以内にもう一度左クリックで遠隔購入確定";
        player.sendMessage(
                Component.text(tag, NamedTextColor.GOLD, TextDecoration.BOLD)
                        .append(ItemNames.itemPreviewComponent(currentTemplate))
                        .append(Component.text(" @ " + priceText, NamedTextColor.WHITE))
                        .append(Component.text(prompt, NamedTextColor.YELLOW)));
        for (Component detail : ItemNames.itemDetailLines(currentTemplate)) {
            player.sendMessage(detail);
        }
        return false;
    }

    static boolean matchesDisplayedTerms(
            ShopBrowser.Entry displayed,
            long displayedMinor,
            ShopRecord live,
            ShopPricing.Quote liveQuote) {
        if (displayed == null || live == null) {
            return false;
        }
        ShopRecord shown = displayed.shop();
        if (shown.mode() != live.mode() || shown.pricingMode() != live.pricingMode()) {
            return false;
        }
        if (!ChestStock.matches(live.template(), shown.template())
                || live.template().getAmount() != shown.template().getAmount()) {
            return false;
        }
        if (liveQuote != null && displayedMinor > 0L && liveQuote.amountMinor() != displayedMinor) {
            return false;
        }
        if (liveQuote == null && displayedMinor > 0L && live.unitPriceMinor() > 0L && live.unitPriceMinor() != displayedMinor) {
            return false;
        }
        return true;
    }

    private void reopenCurrentOr(Player player, ShopBrowserGui.Holder fallback) {
        var view = player.getOpenInventory();
        ShopBrowserGui.Holder target = fallback;
        if (view != null
                && view.getTopInventory() != null
                && view.getTopInventory().getHolder() instanceof ShopBrowserGui.Holder current) {
            target = current;
        }
        reopenSame(player, target);
    }

    private boolean isViewingBrowser(Player player) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        var view = player.getOpenInventory();
        return view != null
                && view.getTopInventory() != null
                && view.getTopInventory().getHolder() instanceof ShopBrowserGui.Holder;
    }

    private void reopenSame(Player player, ShopBrowserGui.Holder holder) {
        gui.open(player, holder.filter, holder.sort, holder.query, holder.page);
    }

    private void runNextTick(Player player, Runnable action) {
        if (plugin == null) {
            if (player.isOnline()) {
                action.run();
            }
            return;
        }
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (player.isOnline()) {
                                action.run();
                            }
                        });
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof ShopBrowserGui.Holder) {
            event.setCancelled(true);
        }
    }

    private static final class PluginActionPort implements RemoteActionPort {
        private final SignShopPlugin plugin;

        private PluginActionPort(SignShopPlugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public ShopRecord latestShop(ShopRecord fallback) {
            if (fallback == null || plugin.store() == null) {
                return null;
            }
            return plugin.store().byId(fallback.shopId()).orElse(null);
        }

        @Override
        public ShopPricing.Quote quoteFor(ShopRecord shop) {
            return plugin.pricing() != null ? plugin.pricing().quoteFor(shop) : null;
        }

        @Override
        public String formatQuote(ShopPricing.Quote quote) {
            return plugin.pricing() != null && quote != null ? plugin.pricing().format(quote) : "";
        }

        @Override
        public void openManage(Player player, ShopRecord shop) {
            if (plugin.quickCreateGui() != null) {
                plugin.quickCreateGui().openManage(player, shop);
            }
        }

        @Override
        public void executeRemoteTrade(
                Player player, ShopRecord shop, int qty, Runnable onSettled) {
            if (plugin.purchases() != null) {
                plugin.purchases().tryTradeRemote(player, shop, qty, onSettled);
            }
        }
    }
}
