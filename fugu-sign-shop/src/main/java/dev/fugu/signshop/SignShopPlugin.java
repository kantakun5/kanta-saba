package dev.fugu.signshop;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.contracts.ids.CurrencyId;
import java.io.File;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

public final class SignShopPlugin extends JavaPlugin {
    private ShopStore store;
    private ShopPricing pricing;
    private ShopNotifier notifier;
    private ShopPurchaseService purchases;
    private SignShopHubPanelProvider hubPanelProvider;
    private int currencyScale;
    private int taxPercent;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        ShopKeys.init(this);
        JaLang.load(getResource("lang/ja_jp.json"), getLogger());
        CurrencyId currencyId = new CurrencyId(getConfig().getString("currency-id", "fugu_coin"));
        currencyScale = getConfig().getInt("currency-scale", 2);
        taxPercent =
                ShopTax.clampPercent(getConfig().getInt("tax-percent", ShopTax.DEFAULT_TAX_PERCENT));
        long debounceMs = getConfig().getLong("debounce-ms", 500L);
        pricing = new ShopPricing(this);

        store = new ShopStore(new File(getDataFolder(), "shops.yml"), getLogger());
        store.load();
        notifier = new ShopNotifier(this, store);
        if (store.readOnly()) {
            getLogger()
                    .severe(
                            "FuguSignShop is running read-only because shops.yml could not be loaded. "
                                    + "Fix or restore shops.yml (backup: shops.yml.bak), then restart.");
        }

        purchases = new ShopPurchaseService(this, store, currencyId, debounceMs, pricing);
        getServer()
                .getPluginManager()
                .registerEvents(new ShopListener(this, store, purchases), this);
        getServer().getPluginManager().registerEvents(notifier, this);
        hubPanelProvider = new SignShopHubPanelProvider(this);
        getServer().getPluginManager().registerEvents(hubPanelProvider, this);
        getServer()
                .getServicesManager()
                .register(
                        HubPanelProvider.class, hubPanelProvider, this, ServicePriority.Normal);

        getServer()
                .getScheduler()
                .runTask(
                        this,
                        () -> {
                            refreshAllVisuals();
                            purchases.processPendingSettlements();
                        });
        // Retry any pending sign-shop tax/delivery settlements automatically.
        getServer()
                .getScheduler()
                .runTaskTimer(this, purchases::processPendingSettlements, 20L * 5, 20L * 5);
        // Keep ORACLE shop signs in sync when catalog changes (light poll).
        getServer()
                .getScheduler()
                .runTaskTimer(
                        this,
                        () -> {
                            for (ShopRecord shop : store.all()) {
                                if (shop.pricingMode() == PricingMode.ORACLE) {
                                    repaintSign(shop);
                                    refreshPriceLabel(shop);
                                }
                            }
                            notifier.refreshAll();
                        },
                        20L * 30,
                        20L * 30);

        getLogger()
                .info(
                        "FuguSignShop enabled currency="
                                + currencyId.value()
                                + " tax="
                                + taxPercent
                                + "% shops="
                                + store.all().size()
                                + " oracle="
                                + getConfig().getBoolean("oracle-enabled", true));
    }

    @Override
    public void onDisable() {
        if (hubPanelProvider != null) {
            getServer()
                    .getServicesManager()
                    .unregister(HubPanelProvider.class, hubPanelProvider);
            hubPanelProvider.clearState();
            hubPanelProvider = null;
        }
        if (purchases != null) {
            purchases.flushPendingChestWorldsOnShutdown();
        }
        if (store != null) {
            store.save();
        }
    }

    public ShopStore store() {
        return store;
    }

    public ShopPricing pricing() {
        return pricing;
    }

    public ShopNotifier notifier() {
        return notifier;
    }

    public int currencyScale() {
        return currencyScale;
    }

    public int taxPercent() {
        return taxPercent;
    }

    public void repaintSign(ShopRecord shop) {
        var loc = shop.signLocation();
        if (loc == null || !ShopVisuals.isSignMaterial(loc.getBlock().getType())) {
            return;
        }
        ShopVisuals.paintSign(loc.getBlock(), shop, pricing);
    }

    /** Update floating price TextDisplay text without respawning entities. */
    public void refreshPriceLabel(ShopRecord shop) {
        shop.priceLabelEntityId()
                .ifPresent(
                        id -> {
                            var entity = getServer().getEntity(id);
                            if (entity instanceof org.bukkit.entity.TextDisplay text) {
                                ShopPricing.Quote q = pricing.quoteFor(shop);
                                text.text(
                                        net.kyori.adventure.text.Component.text(pricing.format(q))
                                                .color(shop.mode().color())
                                                .decorate(
                                                        net.kyori.adventure.text.format.TextDecoration
                                                                .BOLD));
                            }
                        });
    }

    public void destroyShop(ShopRecord shop) {
        ShopVisuals.teardown(shop);
        if (!store.remove(shop.shopId())) {
            getLogger().warning("Failed to persist removal of shop " + shop.shopId());
        }
    }

    public void refreshAllVisuals() {
        for (ShopRecord shop : List.copyOf(store.all())) {
            refreshVisuals(shop);
        }
    }

    public ShopRecord refreshVisuals(ShopRecord shop) {
        ShopRecord updated = shop;
        Block chest = shop.chestLocation() == null ? null : shop.chestLocation().getBlock();
        if (chest == null) {
            return shop;
        }

        boolean needSign =
                !shop.hasDistinctSign()
                        || shop.signLocation() == null
                        || !ShopVisuals.isSignMaterial(shop.signLocation().getBlock().getType());
        if (needSign) {
            Block signBlock =
                    ShopVisuals.placeWallSign(chest, org.bukkit.block.BlockFace.NORTH);
            if (signBlock != null) {
                updated = updated.withSign(signBlock.getX(), signBlock.getY(), signBlock.getZ());
                ShopVisuals.paintSign(signBlock, updated, pricing);
            }
        } else {
            ShopVisuals.paintSign(shop.signLocation().getBlock(), updated, pricing);
        }

        ShopVisuals.FloatingVisuals floating = ShopVisuals.spawnFloating(updated, pricing);
        if (floating != null) {
            updated =
                    updated.withFloatingEntities(
                            floating.item().getUniqueId(), floating.priceLabel().getUniqueId());
        }
        if (!store.readOnly() && !store.put(updated)) {
            getLogger().warning("Failed to persist refreshed shop " + updated.shopId());
        }
        return updated;
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!command.getName().equalsIgnoreCase("fugushop")) {
            return false;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("プレイヤー専用");
            return true;
        }
        if (args.length == 0) {
            player.sendMessage("/fugushop <create|mode|change|remove|info|list|browse|search|refresh>");
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "create" -> create(player, args);
            case "mode", "モード" -> changeMode(player, args);
            case "change", "変更" -> changeOffer(player, args);
            case "remove" -> removeLooking(player);
            case "info" -> infoLooking(player);
            case "list" -> listOwn(player);
            case "browse", "一覧" -> browse(player, args);
            case "search", "検索" -> search(player, args);
            case "refresh" -> {
                if (!canRefresh(player)) {
                    player.sendMessage("権限がありません");
                    return true;
                }
                refreshAllVisuals();
                notifier.refreshAll();
                player.sendMessage("看板と商品表示を再配置しました");
            }
            default -> player.sendMessage("/fugushop <create|mode|change|remove|info|list|browse|search|refresh>");
        }
        return true;
    }

    private OptionalShop lookingShop(Player player) {
        Block target = player.getTargetBlockExact(5);
        if (target == null) {
            return OptionalShop.empty("チェストか看板を見てください");
        }
        var shop = ShopChestLookup.findByBlock(store, target);
        if (shop.isEmpty()) {
            return OptionalShop.empty("店が見つかりません");
        }
        return OptionalShop.of(shop.get());
    }

    private record OptionalShop(ShopRecord shop, String error) {
        static OptionalShop empty(String error) {
            return new OptionalShop(null, error);
        }

        static OptionalShop of(ShopRecord shop) {
            return new OptionalShop(shop, null);
        }

        boolean isEmpty() {
            return shop == null;
        }
    }

    record ActionOutcome(boolean ok, String message, UUID shopId) {}

    static boolean canRefresh(CommandSender sender) {
        return sender != null && (sender.hasPermission("fugu.signshop.admin") || sender.isOp());
    }

    ActionOutcome toggleModeById(Player player, UUID shopId) {
        Optional<ShopRecord> found = store.byId(shopId);
        if (found.isEmpty()) {
            return new ActionOutcome(false, "店が見つかりません", null);
        }
        ShopRecord record = found.get();
        if (!record.ownerId().equals(player.getUniqueId())
                && !player.hasPermission("fugu.signshop.admin")) {
            return new ActionOutcome(false, "自分の店だけ変更できます", null);
        }
        ShopMode next = record.mode() == ShopMode.SELL ? ShopMode.BUY : ShopMode.SELL;
        ShopRecord updated = record.withMode(next);
        if (!store.put(updated)) {
            return new ActionOutcome(false, "保存できませんでした。店データを確認してください", shopId);
        }
        refreshVisuals(updated);
        return new ActionOutcome(true, "モードを " + next.label() + " に変更しました", shopId);
    }

    ActionOutcome setPriceById(Player player, UUID shopId, String priceToken) {
        if (priceToken == null || priceToken.isBlank()) {
            return new ActionOutcome(false, "価格または oracle を入力してください", shopId);
        }
        Optional<ShopRecord> found = store.byId(shopId);
        if (found.isEmpty()) {
            return new ActionOutcome(false, "店が見つかりません", null);
        }
        ShopRecord record = found.get();
        if (!record.ownerId().equals(player.getUniqueId())
                && !player.hasPermission("fugu.signshop.admin")) {
            return new ActionOutcome(false, "自分の店だけ変更できます", null);
        }
        final PricingMode pricingMode;
        final long minor;
        String trimmed = priceToken.trim();
        if (PricingMode.isOracleToken(trimmed)) {
            pricingMode = PricingMode.ORACLE;
            minor = 0L;
        } else {
            try {
                minor = ShopPriceParser.toMinorExact(trimmed, currencyScale);
            } catch (RuntimeException ex) {
                return new ActionOutcome(false, "価格が不正: " + trimmed + " (" + ex.getMessage() + ")", shopId);
            }
            pricingMode = PricingMode.MANUAL;
        }
        ShopRecord updated = record.withOffer(record.template(), minor, pricingMode);
        if (!store.put(updated)) {
            return new ActionOutcome(false, "保存できませんでした。店データを確認してください", shopId);
        }
        refreshVisuals(updated);
        ShopPricing.Quote q = pricing.quoteFor(updated);
        return new ActionOutcome(
                true,
                "価格を更新しました: " + pricing.format(q) + " (" + q.source() + ")",
                shopId);
    }

    ActionOutcome removeShopById(Player player, UUID shopId) {
        Optional<ShopRecord> found = store.byId(shopId);
        if (found.isEmpty()) {
            return new ActionOutcome(false, "店が見つかりません", null);
        }
        ShopRecord record = found.get();
        if (!record.ownerId().equals(player.getUniqueId())
                && !player.hasPermission("fugu.signshop.admin")) {
            return new ActionOutcome(false, "自分の店だけ削除できます", null);
        }
        destroyShop(record);
        return new ActionOutcome(true, "店を削除しました: " + ItemNames.japanese(record.template()), null);
    }

    ActionOutcome createShopFromUi(Player player, String priceToken, ShopMode mode) {
        if (priceToken == null || priceToken.isBlank()) {
            return new ActionOutcome(false, "入力欄に価格または oracle を入力してください", null);
        }
        final PricingMode pricingMode;
        final long minor;
        String trimmed = priceToken.trim();
        if (PricingMode.isOracleToken(trimmed)) {
            pricingMode = PricingMode.ORACLE;
            minor = 0L;
        } else {
            try {
                minor = ShopPriceParser.toMinorExact(trimmed, currencyScale);
            } catch (RuntimeException ex) {
                return new ActionOutcome(false, "価格が不正: " + trimmed + " (" + ex.getMessage() + ")", null);
            }
            pricingMode = PricingMode.MANUAL;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() == Material.AIR) {
            return new ActionOutcome(false, "対象アイテムを手に持ってください", null);
        }
        Block target = player.getTargetBlockExact(5);
        if (target == null || !(target.getState() instanceof org.bukkit.block.Container)) {
            return new ActionOutcome(false, "チェスト（コンテナ）を見てください", null);
        }
        if (ShopChestLookup.findByChestBlock(store, target).isPresent()) {
            return new ActionOutcome(false, "このチェストには既に店があります", null);
        }
        ItemStack template = hand.clone();
        template.setAmount(1);
        Block signBlock = ShopVisuals.placeWallSign(target, ShopVisuals.preferredFace(player));
        if (signBlock == null) {
            return new ActionOutcome(false, "チェストの周囲に看板を置く空きがありません", null);
        }
        ShopRecord record =
                new ShopRecord(
                        UUID.randomUUID(),
                        player.getUniqueId(),
                        player.getName(),
                        target.getWorld().getName(),
                        target.getX(),
                        target.getY(),
                        target.getZ(),
                        signBlock.getX(),
                        signBlock.getY(),
                        signBlock.getZ(),
                        template,
                        minor,
                        mode == null ? ShopMode.SELL : mode,
                        pricingMode,
                        null,
                        null,
                        false);
        ShopVisuals.paintSign(signBlock, record, pricing);
        ShopVisuals.FloatingVisuals floating = ShopVisuals.spawnFloating(record, pricing);
        if (floating != null) {
            record =
                    record.withFloatingEntities(
                            floating.item().getUniqueId(), floating.priceLabel().getUniqueId());
        }
        if (!store.put(record)) {
            ShopVisuals.teardown(record);
            return new ActionOutcome(false, "保存できませんでした。店データを確認してください", null);
        }
        ShopPricing.Quote q = pricing.quoteFor(record);
        return new ActionOutcome(
                true,
                "店を作成しました: " + ItemNames.japanese(template) + " @ " + pricing.format(q),
                record.shopId());
    }

    private void changeMode(Player player, String[] args) {
        OptionalShop looked = lookingShop(player);
        if (looked.isEmpty()) {
            player.sendMessage(looked.error());
            return;
        }
        ShopRecord record = looked.shop();
        if (!record.ownerId().equals(player.getUniqueId())
                && !player.hasPermission("fugu.signshop.admin")) {
            player.sendMessage("自分の店だけ変更できます");
            return;
        }

        final ShopMode next;
        if (args.length < 2) {
            next = record.mode() == ShopMode.SELL ? ShopMode.BUY : ShopMode.SELL;
        } else {
            try {
                next = ShopMode.fromArg(args[1]);
            } catch (IllegalArgumentException ex) {
                player.sendMessage("使い方: /fugushop mode [販売|買取]（省略で切替）");
                return;
            }
        }
        if (next == record.mode()) {
            player.sendMessage("すでに " + next.label() + " です");
            return;
        }

        ShopRecord updated = record.withMode(next);
        if (!store.put(updated)) {
            player.sendMessage("保存できませんでした。店データを確認してください");
            return;
        }
        refreshVisuals(updated);
        player.sendMessage("モードを " + next.label() + " に変更しました");
    }

    private void changeOffer(Player player, String[] args) {
        if (args.length < 2) {
            player.sendMessage("使い方: 新商品を手に持ち、店を見て /fugushop change <価格|oracle>");
            return;
        }
        OptionalShop looked = lookingShop(player);
        if (looked.isEmpty()) {
            player.sendMessage(looked.error());
            return;
        }
        ShopRecord record = looked.shop();
        if (!record.ownerId().equals(player.getUniqueId())
                && !player.hasPermission("fugu.signshop.admin")) {
            player.sendMessage("自分の店だけ変更できます");
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() == Material.AIR) {
            player.sendMessage("新しい商品を手に持ってください");
            return;
        }
        ItemStack template = hand.clone();
        template.setAmount(1);

        final PricingMode pricingMode;
        final long minor;
        if (PricingMode.isOracleToken(args[1])) {
            pricingMode = PricingMode.ORACLE;
            minor = 0L;
        } else {
            try {
                minor = ShopPriceParser.toMinorExact(args[1], currencyScale);
            } catch (RuntimeException ex) {
                player.sendMessage("価格が不正: " + args[1] + " (" + ex.getMessage() + ")");
                return;
            }
            pricingMode = PricingMode.MANUAL;
        }
        ShopRecord updated = record.withOffer(template, minor, pricingMode);
        if (!store.put(updated)) {
            player.sendMessage("保存できませんでした。店データを確認してください");
            return;
        }
        refreshVisuals(updated);
        ShopPricing.Quote q = pricing.quoteFor(updated);
        player.sendMessage(
                "商品・価格を更新しました: "
                        + ItemNames.japanese(template)
                        + " @ "
                        + pricing.format(q)
                        + " ("
                        + q.source()
                        + ")（"
                        + updated.mode().label()
                        + "）");
    }

    private void create(Player player, String[] args) {
        if (args.length < 2) {
            player.sendMessage("使い方: /fugushop create <価格|oracle> [販売|買取]");
            return;
        }
        final PricingMode pricingMode;
        final long minor;
        if (PricingMode.isOracleToken(args[1])) {
            pricingMode = PricingMode.ORACLE;
            minor = 0L;
        } else {
            try {
                minor = ShopPriceParser.toMinorExact(args[1], currencyScale);
            } catch (RuntimeException ex) {
                player.sendMessage("価格が不正: " + args[1] + " (" + ex.getMessage() + ")");
                return;
            }
            pricingMode = PricingMode.MANUAL;
        }
        final ShopMode mode;
        try {
            mode = args.length >= 3 ? ShopMode.fromArg(args[2]) : ShopMode.SELL;
        } catch (IllegalArgumentException ex) {
            player.sendMessage("モードは 販売 か 買取（sell/buy）");
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() == Material.AIR) {
            player.sendMessage("対象アイテムを手に持ってください");
            return;
        }
        Block target = player.getTargetBlockExact(5);
        if (target == null || !(target.getState() instanceof org.bukkit.block.Container)) {
            player.sendMessage("チェスト（コンテナ）を見てください");
            return;
        }
        if (ShopChestLookup.findByChestBlock(store, target).isPresent()) {
            player.sendMessage("このチェストには既に店があります");
            return;
        }
        ItemStack template = hand.clone();
        template.setAmount(1);

        Block signBlock = ShopVisuals.placeWallSign(target, ShopVisuals.preferredFace(player));
        if (signBlock == null) {
            player.sendMessage("チェストの周囲に看板を置く空きがありません");
            return;
        }

        ShopRecord record =
                new ShopRecord(
                        UUID.randomUUID(),
                        player.getUniqueId(),
                        player.getName(),
                        target.getWorld().getName(),
                        target.getX(),
                        target.getY(),
                        target.getZ(),
                        signBlock.getX(),
                        signBlock.getY(),
                        signBlock.getZ(),
                        template,
                        minor,
                        mode,
                        pricingMode,
                        null,
                        null,
                        false);
        ShopVisuals.paintSign(signBlock, record, pricing);
        ShopVisuals.FloatingVisuals floating = ShopVisuals.spawnFloating(record, pricing);
        if (floating != null) {
            record =
                    record.withFloatingEntities(
                            floating.item().getUniqueId(), floating.priceLabel().getUniqueId());
        }
        if (!store.put(record)) {
            ShopVisuals.teardown(record);
            player.sendMessage("保存できませんでした。店データを確認してください");
            return;
        }
        ShopPricing.Quote q = pricing.quoteFor(record);
        player.sendMessage(
                "店を作成しました（"
                        + mode.label()
                        + " / "
                        + pricingMode.name()
                        + "）。左クリックで取引。"
                        + " 価格="
                        + pricing.format(q)
                        + " ("
                        + q.source()
                        + ") 商品="
                        + ItemNames.japanese(template));
    }

    private void removeLooking(Player player) {
        Block target = player.getTargetBlockExact(5);
        if (target == null) {
            player.sendMessage("チェストか看板を見てください");
            return;
        }
        var shop = ShopChestLookup.findByBlock(store, target);
        if (shop.isEmpty()) {
            player.sendMessage("店が見つかりません");
            return;
        }
        ShopRecord record = shop.get();
        if (!record.ownerId().equals(player.getUniqueId())
                && !player.hasPermission("fugu.signshop.admin")) {
            player.sendMessage("自分の店だけ削除できます");
            return;
        }
        destroyShop(record);
        player.sendMessage("店を削除しました id=" + record.shopId());
    }

    private void infoLooking(Player player) {
        Block target = player.getTargetBlockExact(5);
        if (target == null) {
            player.sendMessage("チェストか看板を見てください");
            return;
        }
        var shop = ShopChestLookup.findByBlock(store, target);
        if (shop.isEmpty()) {
            player.sendMessage("店が見つかりません");
            return;
        }
        ShopRecord r = shop.get();
        var inv = ChestStock.inventoryOf(r.chestLocation() == null ? null : r.chestLocation().getBlock());
        int stock = ChestStock.countSimilar(inv, r.template());
        ShopPricing.Quote q = pricing.quoteFor(r);
        player.sendMessage(
                "id="
                        + r.shopId()
                        + " owner="
                        + r.ownerName()
                        + " item="
                        + r.template().getType()
                        + " price="
                        + pricing.format(q)
                        + " ("
                        + q.source()
                        + (q.oracleVersion() > 0 ? " v" + q.oracleVersion() : "")
                        + ")"
                        + " mode="
                        + r.mode().label()
                        + " pricing="
                        + r.pricingMode()
                        + " stock="
                        + stock);
    }

    private void browse(Player player, String[] args) {
        List<ShopBrowser.Entry> entries = ShopBrowser.browse(store, ShopVisuals::stockForSign);
        if (entries.isEmpty()) {
            player.sendMessage("看板店がありません");
            return;
        }
        int pageSize = 8;
        int pages = Math.max(1, (entries.size() + pageSize - 1) / pageSize);
        int page = 1;
        if (args.length >= 2) {
            try {
                page = Integer.parseInt(args[1]);
            } catch (NumberFormatException ex) {
                player.sendMessage("ページが不正です: " + args[1]);
                return;
            }
        }
        page = Math.max(1, Math.min(page, pages));
        player.sendMessage("看板店一覧 " + entries.size() + "件 " + page + "/" + pages);
        int from = (page - 1) * pageSize;
        int to = Math.min(entries.size(), from + pageSize);
        for (int i = from; i < to; i++) {
            player.sendMessage((i + 1) + ". " + ShopBrowser.line(entries.get(i), pricing));
        }
        if (pages > 1) {
            player.sendMessage("ページ: /fugushop browse <1-" + pages + ">");
        }
    }

    private void search(Player player, String[] args) {
        String query = join(args, 1);
        if (query.isBlank()) {
            player.sendMessage("使い方: /fugushop search <商品名|店主名>");
            return;
        }
        List<ShopBrowser.Entry> entries =
                ShopBrowser.search(store, query, ShopVisuals::stockForSign);
        if (entries.isEmpty()) {
            player.sendMessage("見つかりません: " + query);
            return;
        }
        player.sendMessage("検索: " + query + " " + entries.size() + "件");
        int limit = Math.min(20, entries.size());
        for (int i = 0; i < limit; i++) {
            player.sendMessage((i + 1) + ". " + ShopBrowser.line(entries.get(i), pricing));
        }
        if (entries.size() > limit) {
            player.sendMessage("残りは /fugushop browse で確認してください");
        }
    }

    private static String join(String[] args, int from) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(args[i]);
        }
        return sb.toString().trim();
    }

    private void listOwn(Player player) {
        List<ShopRecord> list = store.byOwner(player.getUniqueId());
        if (list.isEmpty()) {
            player.sendMessage("店がありません");
            return;
        }
        for (ShopRecord r : list) {
            ShopPricing.Quote q = pricing.quoteFor(r);
            player.sendMessage(
                    r.shopId()
                            + " "
                            + r.template().getType()
                            + " @"
                            + pricing.format(q)
                            + " ["
                            + r.pricingMode()
                            + "]");
        }
    }
}
