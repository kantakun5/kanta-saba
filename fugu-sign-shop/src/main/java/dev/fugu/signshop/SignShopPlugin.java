package dev.fugu.signshop;

import dev.fugu.api.onboarding.SignShopSalesProbe;
import dev.fugu.contracts.ids.CurrencyId;
import java.io.File;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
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
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private static final DateTimeFormatter SALES_TIME_FMT =
            DateTimeFormatter.ofPattern("MM/dd HH:mm");
    private static final List<String> SUBCOMMANDS =
            List.of(
                    "create",
                    "manage",
                    "mode",
                    "change",
                    "remove",
                    "info",
                    "list",
                    "browse",
                    "search",
                    "sales",
                    "gui",
                    "classic",
                    "refresh");
    private static final String USAGE_TEXT =
            "/fugushop <gui|classic|create|manage|mode|change|remove|info|list|browse|search|sales|refresh>";

    private ShopStore store;
    private ShopPricing pricing;
    private ShopSalesLedger salesLedger;
    private ShopNotifier notifier;
    private ShopPurchaseService purchases;
    private ShopBrowserGui browserGui;
    private ShopQuickCreateGui quickCreateGui;
    private SignShopCompanionBridge companionBridge;
    private SignShopQolQueryBridge qolBridge;
    private long qolRegistrationGeneration;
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
        salesLedger =
                new ShopSalesLedger(new File(getDataFolder(), "sales-ledger.yml"), getLogger());
        getServer()
                .getServicesManager()
                .register(
                        SignShopSalesProbe.class, salesProbe(salesLedger), this, ServicePriority.Normal);
        notifier = new ShopNotifier(this, store, salesLedger, pricing);
        if (store.readOnly()) {
            getLogger()
                    .severe(
                            "FuguSignShop is running read-only because shops.yml could not be loaded. "
                                    + "Fix or restore shops.yml (backup: shops.yml.bak), then restart.");
        }

        purchases =
                new ShopPurchaseService(this, store, currencyId, debounceMs, pricing, salesLedger);
        browserGui = new ShopBrowserGui(store, pricing, salesLedger);
        quickCreateGui = new ShopQuickCreateGui(store, pricing, salesLedger, taxPercent);
        companionBridge =
                new SignShopCompanionBridge(
                        this, store, pricing, salesLedger, currencyId, browserGui, quickCreateGui);
        companionBridge.start();
        getServer().getPluginManager().registerEvents(companionBridge, this);
        getServer()
                .getPluginManager()
                .registerEvents(new ShopListener(this, store, purchases), this);
        getServer().getPluginManager().registerEvents(notifier, this);
        getServer()
                .getPluginManager()
                .registerEvents(new ShopBrowserGuiListener(this, browserGui), this);
        getServer()
                .getPluginManager()
                .registerEvents(new ShopQuickCreateGuiListener(this, quickCreateGui), this);

        getServer().getScheduler().runTask(this, this::refreshAllVisuals);
        // Keep ORACLE shop signs in sync when catalog changes (light poll, loaded chunks only).
        getServer()
                .getScheduler()
                .runTaskTimer(
                        this,
                        () -> {
                            for (ShopRecord shop : store.all()) {
                                if (shop.pricingMode() == PricingMode.ORACLE
                                        && ShopVisuals.isChunkLoaded(shop.chestLocation())) {
                                    repaintSign(shop);
                                    refreshPriceLabel(shop);
                                }
                            }
                            notifier.refreshAll();
                        },
                        20L * 30,
                        20L * 30);

        registerQolSpi();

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

    private void registerQolSpi() {
        unregisterQolSpi();
        if (store == null) {
            return;
        }
        try {
            qolBridge = new SignShopQolQueryBridge(store, ++qolRegistrationGeneration);
            getServer()
                    .getServicesManager()
                    .register(
                            dev.fugu.api.qol.ProtectedBlockQuerySpi.class,
                            qolBridge,
                            this,
                            org.bukkit.plugin.ServicePriority.Normal);
        } catch (LinkageError ex) {
            qolBridge = null;
            getLogger().warning("QoL SPI registration unavailable: " + ex.getMessage());
        }
    }

    private void unregisterQolSpi() {
        if (qolBridge == null) {
            return;
        }
        try {
            getServer()
                    .getServicesManager()
                    .unregister(dev.fugu.api.qol.ProtectedBlockQuerySpi.class, qolBridge);
        } catch (LinkageError | RuntimeException ignored) {
            // FuguCore API unavailable during shutdown; nothing left to unregister.
        } finally {
            qolBridge = null;
        }
    }

    @Override
    public void onDisable() {
        unregisterQolSpi();
        if (companionBridge != null) {
            companionBridge.stop();
            companionBridge = null;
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

    public ShopSalesLedger salesLedger() {
        return salesLedger;
    }

    /** B-239 return-digest probe over the sales ledger: peek now, consume only on digest send. */
    static SignShopSalesProbe salesProbe(ShopSalesLedger ledger) {
        return new SignShopSalesProbe() {
            @Override
            public boolean hasUnreadOfflineSales(UUID playerId) {
                return ledger != null && ledger.hasUnreadOffline(playerId);
            }

            @Override
            public int consumeUnreadForDigest(UUID playerId) {
                if (ledger == null || playerId == null) {
                    return 0;
                }
                return ledger.consumeOfflineSummary(playerId).totalTrades();
            }
        };
    }

    public ShopNotifier notifier() {
        return notifier;
    }

    public ShopPurchaseService purchases() {
        return purchases;
    }

    public ShopQuickCreateGui quickCreateGui() {
        return quickCreateGui;
    }

    SignShopCompanionBridge companionBridge() {
        return companionBridge;
    }

    public int currencyScale() {
        return currencyScale;
    }

    public int taxPercent() {
        return taxPercent;
    }

    public void repaintSign(ShopRecord shop) {
        var loc = shop.signLocation();
        if (!ShopVisuals.isChunkLoaded(loc)
                || !ShopVisuals.isChunkLoaded(shop.chestLocation())
                || !ShopVisuals.isSignMaterial(loc.getBlock().getType())) {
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

    public boolean destroyShop(ShopRecord shop) {
        if (store.readOnly()) {
            getLogger()
                    .warning(
                            "Refused destroyShop while store is read-only shop=" + shop.shopId());
            return false;
        }
        if (!store.remove(shop.shopId())) {
            getLogger().warning("Failed to persist removal of shop " + shop.shopId());
            return false;
        }
        loadShopChunks(shop);
        ShopVisuals.teardown(shop);
        ShopVisuals.evictStockCache(shop.shopId());
        return true;
    }

    private static void loadShopChunks(ShopRecord shop) {
        if (shop == null) {
            return;
        }
        var chestLoc = shop.chestLocation();
        if (chestLoc != null && chestLoc.getWorld() != null) {
            int cx = chestLoc.getBlockX() >> 4;
            int cz = chestLoc.getBlockZ() >> 4;
            if (!chestLoc.getWorld().isChunkLoaded(cx, cz)) {
                chestLoc.getWorld().loadChunk(cx, cz, false);
            }
        }
        if (shop.hasDistinctSign()) {
            var signLoc = shop.signLocation();
            if (signLoc != null && signLoc.getWorld() != null) {
                int sx = signLoc.getBlockX() >> 4;
                int sz = signLoc.getBlockZ() >> 4;
                if (!signLoc.getWorld().isChunkLoaded(sx, sz)) {
                    signLoc.getWorld().loadChunk(sx, sz, false);
                }
            }
        }
    }

    public void refreshAllVisuals() {
        for (ShopRecord shop : List.copyOf(store.all())) {
            if (ShopVisuals.isChunkLoaded(shop.chestLocation())) {
                refreshVisuals(shop);
            }
        }
    }

    public ShopRecord refreshVisuals(ShopRecord shop) {
        if (!ShopVisuals.isChunkLoaded(shop.chestLocation())) {
            return shop;
        }
        ShopRecord updated = shop;
        Block chest = shop.chestLocation().getBlock();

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
            openGui(player, args);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "create" -> create(player, args);
            case "manage", "管理" -> manageLooking(player);
            case "mode", "モード" -> changeMode(player, args);
            case "change", "変更" -> changeOffer(player, args);
            case "remove" -> removeLooking(player);
            case "info" -> infoLooking(player);
            case "list" -> listOwn(player);
            case "browse", "一覧" -> browse(player, args);
            case "search", "検索" -> search(player, args);
            case "sales", "売上", "履歴" -> sales(player, args);
            case "gui", "menu", "画面" -> openGui(player, args);
            case "classic", "旧gui", "旧画面" -> toggleClassicGui(player, args);
            case "help", "?" -> player.sendMessage(USAGE_TEXT);
            case "refresh" -> {
                refreshAllVisuals();
                notifier.refreshAll();
                player.sendMessage("看板と商品表示を再配置しました");
            }
            default -> player.sendMessage(USAGE_TEXT);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (!command.getName().equalsIgnoreCase("fugushop")) {
            return List.of();
        }
        return tabCompleteArgs(args);
    }

    static List<String> tabCompleteArgs(String[] args) {
        if (args == null || args.length == 0) {
            return SUBCOMMANDS;
        }
        if (args.length == 1) {
            return filterPrefix(SUBCOMMANDS, args[0]);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            return switch (sub) {
                case "create", "change", "変更" ->
                        filterPrefix(List.of("oracle", "10", "100"), args[1]);
                case "mode", "モード" ->
                        filterPrefix(List.of("販売", "買取", "sell", "buy"), args[1]);
                case "sales", "売上", "履歴" -> filterPrefix(List.of("5", "10", "25"), args[1]);
                case "browse", "一覧" -> filterPrefix(List.of("1", "2"), args[1]);
                default -> List.of();
            };
        }
        if (args.length == 3 && "create".equals(sub)) {
            return filterPrefix(List.of("販売", "買取", "sell", "buy"), args[2]);
        }
        return List.of();
    }

    private static List<String> filterPrefix(List<String> candidates, String prefix) {
        String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (c.toLowerCase(Locale.ROOT).startsWith(p)) {
                out.add(c);
            }
        }
        return out;
    }

    private OptionalShop lookingShop(Player player) {
        Block target = player.getTargetBlockExact(5);
        if (target == null) {
            return OptionalShop.empty("チェストか看板を見てください");
        }
        var shop = store.byBlock(target);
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

    private void changeMode(Player player, String[] args) {
        if (player.isDead()) {
            player.sendMessage("死亡中は操作できません");
            return;
        }
        if (store.readOnly()) {
            player.sendMessage("店データが読み取り専用のため変更できません");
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
        if (player.isDead()) {
            player.sendMessage("死亡中は操作できません");
            return;
        }
        if (store.readOnly()) {
            player.sendMessage("店データが読み取り専用のため変更できません");
            return;
        }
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
        String reject = ShopItemRules.rejectReason(hand);
        if (reject != null) {
            player.sendMessage(reject);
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
        if (player.isDead()) {
            player.sendMessage("死亡中は操作できません");
            return;
        }
        if (store.readOnly()) {
            player.sendMessage("店データが読み取り専用のため作成できません");
            return;
        }
        if (args.length < 2) {
            openQuickCreateLooking(player);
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
        String reject = ShopItemRules.rejectReason(hand);
        if (reject != null) {
            player.sendMessage(reject);
            return;
        }
        Block target = player.getTargetBlockExact(5);
        if (target == null || !ChestStock.isAllowedShopContainer(target.getState())) {
            player.sendMessage("チェストまたは樽（タル）を見てください");
            return;
        }
        if (store.byChestBlock(target).isPresent()) {
            player.sendMessage("このチェストには既に店があります");
            return;
        }
        ItemStack template = hand.clone();
        template.setAmount(1);

        ShopVisuals.SignSpot signSpot = findAvailableSignSpot(target, ShopVisuals.preferredFace(player));
        if (signSpot == null) {
            player.sendMessage("チェストの周囲に看板を置く空きがありません");
            return;
        }
        if (!canPlaceShopSign(player, target, signSpot.block())) {
            player.sendMessage("保護エリア内のため、ここには看板店を作成できません");
            return;
        }
        Block signBlock = ShopVisuals.placeWallSignAt(signSpot);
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
        int initialStock = ShopVisuals.stockIfLoaded(record).orElse(0);
        record = record.withCachedStock(initialStock);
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
        if (player.isDead()) {
            player.sendMessage("死亡中は操作できません");
            return;
        }
        if (store.readOnly()) {
            player.sendMessage("店データが読み取り専用のため削除できません");
            return;
        }
        Block target = player.getTargetBlockExact(5);
        if (target == null) {
            player.sendMessage("チェストか看板を見てください");
            return;
        }
        var shop = store.byBlock(target);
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
        if (!destroyShop(record)) {
            player.sendMessage("店データを削除できませんでした");
            return;
        }
        player.sendMessage("店を削除しました id=" + record.shopId());
    }

    private void infoLooking(Player player) {
        Block target = player.getTargetBlockExact(5);
        if (target == null) {
            player.sendMessage("チェストか看板を見てください");
            return;
        }
        var shop = store.byBlock(target);
        if (shop.isEmpty()) {
            player.sendMessage("店が見つかりません");
            return;
        }
        ShopRecord r = shop.get();
        var inv = ChestStock.inventoryOf(r.chestLocation() == null ? null : r.chestLocation().getBlock());
        int stock = ChestStock.countSimilar(inv, r.template());
        for (Component line : buildShopInfoMessages(r, pricing, stock)) {
            player.sendMessage(line);
        }
    }

    static List<Component> buildShopInfoMessages(
            ShopRecord r, ShopPricing pricing, int stock) {
        List<Component> lines = new ArrayList<>();
        ShopPricing.Quote q = pricing.quoteFor(r);
        String materialName = r.template() == null ? "AIR" : r.template().getType().name();
        lines.add(
                Component.text(
                        "id="
                                + r.shopId()
                                + " owner="
                                + r.ownerName()
                                + " item="
                                + materialName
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
                                + stock,
                        NamedTextColor.WHITE));
        lines.add(
                Component.text("商品プレビュー: ", NamedTextColor.GRAY)
                        .append(ItemNames.itemPreviewComponent(r.template())));
        lines.addAll(ItemNames.itemDetailLines(r.template()));
        return lines;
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

    private void sales(Player player, String[] args) {
        int limit = 10;
        if (args.length >= 2) {
            try {
                limit = Integer.parseInt(args[1]);
            } catch (NumberFormatException ex) {
                player.sendMessage("件数が不正です: " + args[1]);
                return;
            }
        }
        showSales(player, limit);
    }

    void showSales(Player player, int requestedLimit) {
        if (salesLedger == null) {
            player.sendMessage("看板店の取引履歴はまだありません");
            return;
        }
        int limit = Math.max(1, Math.min(25, requestedLimit));
        ShopSalesLedger.OwnerTotals totals = salesLedger.totalsForOwner(player.getUniqueId());
        List<ShopSalesLedger.SaleRecord> recent =
                salesLedger.recentForOwner(player.getUniqueId(), limit);
        int scale = pricing != null ? pricing.scale() : currencyScale;
        for (String line : buildSalesLines(totals, recent, scale)) {
            player.sendMessage(line);
        }
    }

    static List<String> buildSalesLines(
            ShopSalesLedger.OwnerTotals totals,
            List<ShopSalesLedger.SaleRecord> recent,
            int scale) {
        if (totals == null || totals.totalTrades() == 0) {
            return List.of("看板店の取引履歴はまだありません");
        }
        List<String> lines = new ArrayList<>();
        lines.add(
                "看板店 売上・買取履歴（累計: 販売 "
                        + totals.sellCount()
                        + "件 +"
                        + ShopPriceParser.formatMinor(totals.sellNetMinor(), scale)
                        + " コイン / 買取 "
                        + totals.buyCount()
                        + "件 -"
                        + ShopPriceParser.formatMinor(totals.buyGrossMinor(), scale)
                        + " コイン）");
        if (recent != null) {
            for (ShopSalesLedger.SaleRecord rec : recent) {
                String time =
                        Instant.ofEpochMilli(rec.timestampMs()).atZone(JST).format(SALES_TIME_FMT);
                if (rec.mode() == ShopMode.SELL) {
                    lines.add(
                            "["
                                    + time
                                    + "] [販売] "
                                    + rec.itemNameJa()
                                    + " \u00d7"
                                    + rec.quantity()
                                    + " +"
                                    + ShopPriceParser.formatMinor(rec.netMinor(), scale)
                                    + " コイン（税 "
                                    + ShopPriceParser.formatMinor(rec.taxMinor(), scale)
                                    + "） — 購入: "
                                    + rec.actorName());
                } else {
                    lines.add(
                            "["
                                    + time
                                    + "] [買取] "
                                    + rec.itemNameJa()
                                    + " \u00d7"
                                    + rec.quantity()
                                    + " -"
                                    + ShopPriceParser.formatMinor(rec.grossMinor(), scale)
                                    + " コイン — 売却: "
                                    + rec.actorName());
                }
            }
        }
        return lines;
    }

    private void openQuickCreateLooking(Player player) {
        if (quickCreateGui == null) {
            player.sendMessage("使い方: /fugushop create <価格|oracle> [販売|買取]");
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (hand == null || hand.getType() == Material.AIR) {
            player.sendMessage("対象アイテムを手に持ってください（または /fugushop create <価格|oracle> [販売|買取]）");
            return;
        }
        String reject = ShopItemRules.rejectReason(hand);
        if (reject != null) {
            player.sendMessage(reject);
            return;
        }
        Block target = player.getTargetBlockExact(5);
        if (target == null || !ChestStock.isAllowedShopContainer(target.getState())) {
            player.sendMessage("チェストまたは樽（タル）を見て実行してください（Shift+左クリックでも起動できます）");
            return;
        }
        if (store.byChestBlock(target).isPresent()) {
            player.sendMessage("このチェストには既に店があります");
            return;
        }
        openQuickCreateFor(player, target, hand);
    }

    void openQuickCreateFor(Player player, Block target, ItemStack hand) {
        if (companionBridge != null && companionBridge.isCompanionCapable(player)) {
            companionBridge.openQuickCreate(player, target, hand);
            return;
        }
        if (quickCreateGui != null) {
            quickCreateGui.openCreate(player, target, hand);
        }
    }

    void openManageFor(Player player, ShopRecord record) {
        if (companionBridge != null && companionBridge.isCompanionCapable(player)) {
            companionBridge.openManage(player, record);
            return;
        }
        if (quickCreateGui != null) {
            quickCreateGui.openManage(player, record);
        }
    }

    private void manageLooking(Player player) {
        if (player.isDead()) {
            player.sendMessage("死亡中は操作できません");
            return;
        }
        if (quickCreateGui == null && companionBridge == null) {
            player.sendMessage("管理GUIが利用できません");
            return;
        }
        OptionalShop looked = lookingShop(player);
        if (looked.isEmpty()) {
            if (companionBridge != null && companionBridge.isCompanionCapable(player)) {
                companionBridge.openManage(player, null);
                return;
            }
            player.sendMessage(looked.error());
            return;
        }
        ShopRecord record = looked.shop();
        if (!record.ownerId().equals(player.getUniqueId())
                && !player.hasPermission("fugu.signshop.admin")) {
            player.sendMessage("自分の店だけ管理できます");
            return;
        }
        openManageFor(player, record);
    }

    boolean createShopFromGui(Player player, ShopQuickCreateGui.SessionState state) {
        if (player == null || state == null || player.isDead()) {
            return false;
        }
        if (!player.hasPermission("fugu.signshop.use")) {
            player.sendMessage("看板店を作成する権限がありません");
            return false;
        }
        if (store.readOnly()) {
            player.sendMessage("店データが読み取り専用のため作成できません");
            return false;
        }
        if (state.template == null || ItemNames.isAir(state.template.getType())) {
            player.sendMessage("対象アイテムが無効です");
            return false;
        }
        String reject = ShopItemRules.rejectReason(state.template);
        if (reject != null) {
            player.sendMessage(reject);
            return false;
        }
        org.bukkit.World world = getServer().getWorld(state.worldName);
        if (world == null || !world.equals(player.getWorld())) {
            player.sendMessage("対象のチェストから離れすぎています");
            return false;
        }
        if (!world.isChunkLoaded(state.chestX >> 4, state.chestZ >> 4)) {
            player.sendMessage("対象のチェストから離れすぎています");
            return false;
        }
        Block target = world.getBlockAt(state.chestX, state.chestY, state.chestZ);
        if (player.getLocation().distanceSquared(target.getLocation().add(0.5, 0.5, 0.5)) > 36.0) {
            player.sendMessage("対象のチェストの近く（6ブロック以内）で出店してください");
            return false;
        }
        if (!ChestStock.isAllowedShopContainer(target.getState())) {
            player.sendMessage("チェストまたは樽（タル）が見つかりません");
            return false;
        }
        if (store.byChestBlock(target).isPresent()) {
            player.sendMessage("このチェストには既に店があります");
            return false;
        }
        ShopVisuals.SignSpot signSpot = findAvailableSignSpot(target, ShopVisuals.preferredFace(player));
        if (signSpot == null) {
            player.sendMessage("チェストの周囲に看板を置く空きがありません");
            return false;
        }
        if (!canPlaceShopSign(player, target, signSpot.block())) {
            player.sendMessage("保護エリア内のため、ここには看板店を作成できません");
            return false;
        }
        Block signBlock = ShopVisuals.placeWallSignAt(signSpot);
        if (signBlock == null) {
            player.sendMessage("チェストの周囲に看板を置く空きがありません");
            return false;
        }
        long minor = state.pricingMode == PricingMode.ORACLE ? 0L : state.manualPriceMinor;
        ItemStack template = state.template.clone();
        template.setAmount(1);
        ShopRecord record =
                new ShopRecord(
                        UUID.randomUUID(),
                        player.getUniqueId(),
                        player.getName(),
                        world.getName(),
                        target.getX(),
                        target.getY(),
                        target.getZ(),
                        signBlock.getX(),
                        signBlock.getY(),
                        signBlock.getZ(),
                        template,
                        minor,
                        state.shopMode,
                        state.pricingMode,
                        null,
                        null,
                        false,
                        0);
        int initialStock = ShopVisuals.stockIfLoaded(record).orElse(0);
        record = record.withCachedStock(initialStock);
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
            return false;
        }
        ShopPricing.Quote q = pricing.quoteFor(record);
        player.sendMessage(
                "店を作成しました（"
                        + record.mode().label()
                        + " / "
                        + record.pricingMode().name()
                        + "）。現地でも /menu（遠隔）でも売買OK（一律税"
                        + taxPercent
                        + "%）。 価格="
                        + pricing.format(q)
                        + " ("
                        + q.source()
                        + ") 商品="
                        + ItemNames.japanese(template));
        return true;
    }

    boolean updateShopFromGui(Player player, ShopQuickCreateGui.SessionState state) {
        if (player == null || state == null || state.existingShopId == null || player.isDead()) {
            return false;
        }
        if (store.readOnly()) {
            player.sendMessage("店データが読み取り専用のため変更できません");
            return false;
        }
        var opt = store.byId(state.existingShopId);
        if (opt.isEmpty()) {
            player.sendMessage("対象の看板店が見つかりません");
            return false;
        }
        ShopRecord current = opt.get();
        if (!current.ownerId().equals(player.getUniqueId())
                && !player.hasPermission("fugu.signshop.admin")) {
            player.sendMessage("自分の店だけ変更できます");
            return false;
        }
        if (state.template == null || ItemNames.isAir(state.template.getType())) {
            player.sendMessage("対象アイテムが無効です");
            return false;
        }
        String reject = ShopItemRules.rejectReason(state.template);
        if (reject != null) {
            player.sendMessage(reject);
            return false;
        }
        long minor = state.pricingMode == PricingMode.ORACLE ? 0L : state.manualPriceMinor;
        ShopRecord updated =
                current.withMode(state.shopMode).withOffer(state.template, minor, state.pricingMode);
        loadShopChunks(updated);
        int stock = ShopVisuals.stockIfLoaded(updated).orElse(0);
        updated = updated.withCachedStock(stock);
        ShopVisuals.recordStock(updated.shopId(), stock);
        if (!store.put(updated)) {
            player.sendMessage("保存できませんでした。店データを確認してください");
            return false;
        }
        if (ShopVisuals.isChunkLoaded(updated.chestLocation())) {
            refreshVisuals(updated);
        }
        ShopPricing.Quote q = pricing.quoteFor(updated);
        player.sendMessage(
                "看板店を更新しました: "
                        + ItemNames.japanese(updated.template())
                        + " @ "
                        + pricing.format(q)
                        + " ("
                        + q.source()
                        + ")（"
                        + updated.mode().label()
                        + "）");
        return true;
    }

    boolean deleteShopFromGui(Player player, UUID shopId) {
        if (player == null || shopId == null || player.isDead()) {
            return false;
        }
        if (store.readOnly()) {
            player.sendMessage("店データが読み取り専用のため削除できません");
            return false;
        }
        var opt = store.byId(shopId);
        if (opt.isEmpty()) {
            player.sendMessage("対象の看板店が見つかりません");
            return false;
        }
        ShopRecord record = opt.get();
        if (!record.ownerId().equals(player.getUniqueId())
                && !player.hasPermission("fugu.signshop.admin")) {
            player.sendMessage("自分の店だけ削除できます");
            return false;
        }
        if (!destroyShop(record)) {
            player.sendMessage("店データを削除できませんでした");
            return false;
        }
        player.sendMessage("看板店を削除しました（チェスト内のアイテムはそのまま残っています）");
        return true;
    }

    private ShopVisuals.SignSpot findAvailableSignSpot(Block chest, org.bukkit.block.BlockFace preferred) {
        org.bukkit.block.BlockFace[] order = {
            preferred,
            preferred.getOppositeFace(),
            preferred == org.bukkit.block.BlockFace.NORTH
                    ? org.bukkit.block.BlockFace.EAST
                    : preferred == org.bukkit.block.BlockFace.EAST
                            ? org.bukkit.block.BlockFace.SOUTH
                            : preferred == org.bukkit.block.BlockFace.SOUTH
                                    ? org.bukkit.block.BlockFace.WEST
                                    : org.bukkit.block.BlockFace.NORTH,
            preferred == org.bukkit.block.BlockFace.NORTH
                    ? org.bukkit.block.BlockFace.WEST
                    : preferred == org.bukkit.block.BlockFace.EAST
                            ? org.bukkit.block.BlockFace.NORTH
                            : preferred == org.bukkit.block.BlockFace.SOUTH
                                    ? org.bukkit.block.BlockFace.EAST
                                    : org.bukkit.block.BlockFace.SOUTH
        };
        for (org.bukkit.block.BlockFace face : order) {
            Block candidate = chest.getRelative(face);
            if (!candidate.getType().isAir()) {
                continue;
            }
            if (store.bySign(
                            candidate.getWorld().getName(),
                            candidate.getX(),
                            candidate.getY(),
                            candidate.getZ())
                    .isPresent()) {
                continue;
            }
            return new ShopVisuals.SignSpot(candidate, face);
        }
        return null;
    }

    private boolean canPlaceShopSign(Player player, Block chest, Block signSpot) {
        if (getServer() == null || getServer().getPluginManager() == null) {
            return true;
        }
        org.bukkit.event.block.BlockPlaceEvent placeEvent =
                new org.bukkit.event.block.BlockPlaceEvent(
                        signSpot,
                        signSpot.getState(),
                        chest,
                        new ItemStack(Material.OAK_SIGN),
                        player,
                        true,
                        org.bukkit.inventory.EquipmentSlot.HAND);
        getServer().getPluginManager().callEvent(placeEvent);
        return !placeEvent.isCancelled() && placeEvent.canBuild();
    }

    private void openGui(Player player, String[] args) {
        String query = args != null && args.length >= 2 ? join(args, 1) : "";
        if (companionBridge != null && companionBridge.isCompanionCapable(player)) {
            companionBridge.openBrowse(
                    player, ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.DEFAULT, query, 0);
            return;
        }
        if (browserGui == null) {
            player.sendMessage("看板店ブラウザーが利用できません");
            return;
        }
        browserGui.open(
                player, ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.DEFAULT, query, 0);
    }

    private void toggleClassicGui(Player player, String[] args) {
        String query = args != null && args.length >= 2 ? join(args, 1) : "";
        if (companionBridge != null) {
            boolean classicNow = companionBridge.toggleClassic(player);
            if (classicNow) {
                player.sendMessage("看板店を旧チェストGUIモードに切り替えました（もう一度 /fugushop classic で専用UIに戻せます）");
                if (browserGui != null) {
                    browserGui.open(
                            player,
                            ShopBrowser.FilterMode.ALL,
                            ShopBrowser.SortMode.DEFAULT,
                            query,
                            0);
                }
            } else {
                player.sendMessage("看板店を Companion 専用UIモードに戻しました");
                if (companionBridge.isCompanionCapable(player)) {
                    companionBridge.openBrowse(
                            player,
                            ShopBrowser.FilterMode.ALL,
                            ShopBrowser.SortMode.DEFAULT,
                            query,
                            0);
                }
            }
            return;
        }
        if (browserGui != null) {
            browserGui.open(
                    player, ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.DEFAULT, query, 0);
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
