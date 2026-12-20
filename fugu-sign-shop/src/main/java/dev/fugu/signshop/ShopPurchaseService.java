package dev.fugu.signshop;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.contracts.trade.SettlementGuard;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

public final class ShopPurchaseService {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private static final String TAX_REASON = "sign_shop_tax";
    private static final String TAX_REFUND_REASON = "sign_shop_tax_refund";
    private static final NamespacedKey BINDING_TRUE_KEY =
            NamespacedKey.fromString("fugu:enchant_true_binding_curse");
    private static final NamespacedKey TRUE_KEY_KEY =
            NamespacedKey.fromString("fugu:enchant_true_key");
    private static final NamespacedKey TRUE_LEVEL_KEY =
            NamespacedKey.fromString("fugu:enchant_true_level");

    private enum MailOutcome {
        MAILED,
        DROPPED,
        WITHHELD
    }

    private final SignShopPlugin plugin;
    private final ShopStore store;
    private final CurrencyId currencyId;
    private final long debounceMs;
    private final ShopPricing pricing;
    private final int taxPercent;
    private final int treasurySharePercent;
    private final UUID treasuryId;
    private final ShopPendingStore pendingStore;
    private final Logger logger;
    private final Executor mainExecutor;
    private final Executor asyncExecutor;
    private final Supplier<Optional<OperationService>> operationSupplier;
    private final ShopSalesLedger salesLedger;
    static final int MAX_BULK_QUANTITY = 16;

    private record TradeOpts(int quantity, boolean remote, Runnable onSettled) {
        static final TradeOpts LOCAL_ONE = new TradeOpts(1, false, null);
    }

    private final Map<String, Long> lastClickMs = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();
    private final Set<UUID> shopInFlight = ConcurrentHashMap.newKeySet();
    private final Map<UUID, TradeOpts> activeTradeOpts = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> postReserveStock = new ConcurrentHashMap<>();

    public ShopPurchaseService(
            SignShopPlugin plugin,
            ShopStore store,
            CurrencyId currencyId,
            long debounceMs,
            ShopPricing pricing) {
        this(plugin, store, currencyId, debounceMs, pricing, null);
    }

    public ShopPurchaseService(
            SignShopPlugin plugin,
            ShopStore store,
            CurrencyId currencyId,
            long debounceMs,
            ShopPricing pricing,
            ShopSalesLedger salesLedger) {
        this(
                plugin,
                store,
                currencyId,
                debounceMs,
                pricing,
                ShopTax.clampPercent(
                        plugin.getConfig().getInt("tax-percent", ShopTax.DEFAULT_TAX_PERCENT)),
                ShopTax.clampPercent(
                        plugin.getConfig()
                                .getInt(
                                        "treasury-share-percent",
                                        ShopTax.DEFAULT_TREASURY_SHARE_PERCENT)),
                treasuryUuid(plugin),
                plugin.getLogger(),
                task -> Bukkit.getScheduler().runTask(plugin, task),
                new ShopPendingStore(plugin.getDataFolder(), plugin.getLogger()),
                task -> Bukkit.getScheduler().runTaskAsynchronously(plugin, task),
                ShopPurchaseService::defaultOperationService,
                salesLedger);
    }

    ShopPurchaseService(
            SignShopPlugin plugin,
            ShopStore store,
            CurrencyId currencyId,
            long debounceMs,
            ShopPricing pricing,
            int taxPercent,
            int treasurySharePercent,
            UUID treasuryId,
            Logger logger,
            Executor mainExecutor) {
        this(
                plugin,
                store,
                currencyId,
                debounceMs,
                pricing,
                taxPercent,
                treasurySharePercent,
                treasuryId,
                logger,
                mainExecutor,
                null,
                ForkJoinPool.commonPool(),
                ShopPurchaseService::defaultOperationService,
                null);
    }

    ShopPurchaseService(
            SignShopPlugin plugin,
            ShopStore store,
            CurrencyId currencyId,
            long debounceMs,
            ShopPricing pricing,
            int taxPercent,
            int treasurySharePercent,
            UUID treasuryId,
            Logger logger,
            Executor mainExecutor,
            ShopPendingStore pendingStore,
            Executor asyncExecutor,
            Supplier<Optional<OperationService>> operationSupplier) {
        this(
                plugin,
                store,
                currencyId,
                debounceMs,
                pricing,
                taxPercent,
                treasurySharePercent,
                treasuryId,
                logger,
                mainExecutor,
                pendingStore,
                asyncExecutor,
                operationSupplier,
                null);
    }

    ShopPurchaseService(
            SignShopPlugin plugin,
            ShopStore store,
            CurrencyId currencyId,
            long debounceMs,
            ShopPricing pricing,
            int taxPercent,
            int treasurySharePercent,
            UUID treasuryId,
            Logger logger,
            Executor mainExecutor,
            ShopPendingStore pendingStore,
            Executor asyncExecutor,
            Supplier<Optional<OperationService>> operationSupplier,
            ShopSalesLedger salesLedger) {
        this.plugin = plugin;
        this.store = store;
        this.currencyId = currencyId;
        this.debounceMs = debounceMs;
        this.pricing = pricing;
        this.taxPercent = ShopTax.clampPercent(taxPercent);
        this.treasurySharePercent = ShopTax.clampPercent(treasurySharePercent);
        this.treasuryId = treasuryId;
        this.logger = logger;
        this.mainExecutor = mainExecutor;
        this.pendingStore = pendingStore;
        this.asyncExecutor = asyncExecutor != null ? asyncExecutor : ForkJoinPool.commonPool();
        this.operationSupplier =
                operationSupplier != null
                        ? operationSupplier
                        : ShopPurchaseService::defaultOperationService;
        this.salesLedger = salesLedger;
    }

    private static Optional<OperationService> defaultOperationService() {
        if (Bukkit.getServer() == null) {
            return Optional.empty();
        }
        OperationService ops = Bukkit.getServicesManager().load(OperationService.class);
        return Optional.ofNullable(ops);
    }

    void deliverPending(Player player) {
        if (pendingStore == null || player == null || !player.isOnline() || player.isDead()) {
            return;
        }
        int n = pendingStore.deliver(player);
        if (n > 0) {
            player.sendMessage("未受取の看板店アイテムを " + n + " 個受け取りました");
        }
    }

    public void tryTrade(Player player, ShopRecord shop) {
        tryTradeInternal(player, shop, 1, false, null);
    }

    /**
     * Remote trade from {@code /menu} or {@link ShopBrowserGui} (uniform 2% tax, unloaded-chunk
     * safe, mail fallback when player inventory is full, optional bulk up to 16 for non-high-risk
     * items).
     */
    public void tryTradeRemote(
            Player player, ShopRecord shop, int requestedQty, Runnable onSettled) {
        int safeQty = clampQuantity(requestedQty, shop != null ? shop.template() : null);
        tryTradeInternal(player, shop, safeQty, true, onSettled);
    }

    static int clampQuantity(int requestedQty, ItemStack template) {
        if (requestedQty <= 1 || ItemNames.isHighRisk(template)) {
            return 1;
        }
        return Math.min(MAX_BULK_QUANTITY, requestedQty);
    }

    private void tryTradeInternal(
            Player player, ShopRecord shop, int requestedQty, boolean remote, Runnable onSettled) {
        if (player == null || !player.isOnline() || shop == null) {
            return;
        }
        if (player.isDead()) {
            player.sendMessage("死亡中は取引できません");
            return;
        }
        if (store != null && store.readOnly()) {
            player.sendMessage("店データが読み取り専用のため取引できません");
            return;
        }
        if (player.getUniqueId().equals(shop.ownerId())) {
            player.sendMessage("自分の店では取引できません");
            return;
        }
        String reject = rejectForMode(shop.template(), shop.mode() == ShopMode.SELL);
        if (reject != null) {
            player.sendMessage(reject);
            return;
        }
        UUID actorId = player.getUniqueId();
        UUID shopId = shop.shopId();
        String debounceKey = actorId + "|" + shopId;
        long now = System.currentTimeMillis();
        Long prev = lastClickMs.put(debounceKey, now);
        if (prev != null && now - prev < debounceMs) {
            return;
        }
        if (inFlight.putIfAbsent(actorId, Boolean.TRUE) != null) {
            player.sendMessage("取引処理中です…");
            return;
        }
        if (!shopInFlight.add(shopId)) {
            inFlight.remove(actorId);
            player.sendMessage("この店は現在取引処理中です");
            return;
        }
        activeTradeOpts.put(shopId, new TradeOpts(Math.max(1, requestedQty), remote, onSettled));
        boolean handed = false;
        try {
            RegisteredServiceProvider<CurrencyService> currencyRsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            RegisteredServiceProvider<ControlPlaneService> controlRsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (currencyRsp == null || controlRsp == null) {
                player.sendMessage("FuguCore が利用できません");
                return;
            }
            ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
            if (status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            handed =
                    startTradeLocked(
                            player,
                            shop,
                            currencyRsp.getProvider(),
                            status.adoptedContext().get(),
                            now);
        } finally {
            if (!handed) {
                releaseLocks(actorId, shopId);
            }
        }
    }

    boolean tryTradeWithServices(
            Player player, ShopRecord shop, CurrencyService currency, ControlContext ctx, long now) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        if (player.isDead()) {
            player.sendMessage("死亡中は取引できません");
            return false;
        }
        if (store != null && store.readOnly()) {
            player.sendMessage("店データが読み取り専用のため取引できません");
            return false;
        }
        String reject = rejectForMode(shop.template(), shop.mode() == ShopMode.SELL);
        if (reject != null) {
            player.sendMessage(reject);
            return false;
        }
        UUID actorId = player.getUniqueId();
        UUID shopId = shop.shopId();
        if (inFlight.putIfAbsent(actorId, Boolean.TRUE) != null) {
            player.sendMessage("取引処理中です…");
            return false;
        }
        if (!shopInFlight.add(shopId)) {
            inFlight.remove(actorId);
            player.sendMessage("この店は現在取引処理中です");
            return false;
        }
        boolean handed = false;
        try {
            handed = startTradeLocked(player, shop, currency, ctx, now);
            return handed;
        } finally {
            if (!handed) {
                releaseLocks(actorId, shopId);
            }
        }
    }

    private boolean startTradeLocked(
            Player player, ShopRecord shop, CurrencyService currency, ControlContext ctx, long now) {
        if (shop.mode() == ShopMode.BUY) {
            return startBuyFromPlayer(player, shop, currency, ctx, now);
        }
        return startSellToPlayer(player, shop, currency, ctx, now);
    }

    /** Shop SELL: player buys qty from chest. Buyer pays total price; owner receives net. */
    private boolean startSellToPlayer(
            Player buyer, ShopRecord shop, CurrencyService currency, ControlContext ctx, long now) {
        Block chestBlock = resolveChest(shop);
        Inventory inv = ChestStock.inventoryOf(chestBlock);
        if (inv == null) {
            buyer.sendMessage("店のチェストが見つかりません");
            return false;
        }
        ItemStack template = shop.template();
        int available = ChestStock.countSimilar(inv, template);
        if (available < 1) {
            buyer.sendMessage("在庫がありません");
            return false;
        }
        TradeOpts opts = activeTradeOpts.getOrDefault(shop.shopId(), TradeOpts.LOCAL_ONE);
        int qty = Math.max(1, Math.min(opts.quantity(), available));
        activeTradeOpts.put(shop.shopId(), new TradeOpts(qty, opts.remote(), opts.onSettled()));
        return beginPricedTrade(buyer, shop, currency, ctx, now, true);
    }

    /**
     * Shop BUY (買取): player sells qty item(s) to chest. Owner pays total price; the player
     * receives net.
     */
    private boolean startBuyFromPlayer(
            Player seller, ShopRecord shop, CurrencyService currency, ControlContext ctx, long now) {
        ItemStack template = shop.template();
        int have = ChestStock.countSimilar(seller.getInventory(), template);
        if (have < 1) {
            seller.sendMessage("売却するアイテムを持っていません");
            return false;
        }
        Inventory chestInv = ChestStock.inventoryOf(resolveChest(shop));
        if (chestInv == null) {
            seller.sendMessage("店のチェストが見つかりません");
            return false;
        }
        int free = ChestStock.freeSpaceFor(chestInv, template);
        if (free < 1) {
            seller.sendMessage("店のチェストに空きがありません");
            return false;
        }
        TradeOpts opts = activeTradeOpts.getOrDefault(shop.shopId(), TradeOpts.LOCAL_ONE);
        int qty = Math.max(1, Math.min(opts.quantity(), Math.min(have, free)));
        activeTradeOpts.put(shop.shopId(), new TradeOpts(qty, opts.remote(), opts.onSettled()));
        return beginPricedTrade(seller, shop, currency, ctx, now, false);
    }

    private boolean beginPricedTrade(
            Player actor,
            ShopRecord shop,
            CurrencyService currency,
            ControlContext ctx,
            long now,
            boolean shopSellsItem) {
        if (actor.isDead() || !actor.isOnline()) {
            return false;
        }
        String reject = rejectForMode(shop.template(), shopSellsItem);
        if (reject != null) {
            actor.sendMessage(reject);
            return false;
        }
        ShopPricing.Quote quote = pricing.quoteFor(shop);
        long unitPrice = quote.amountMinor();
        if (unitPrice <= 0 || unitPrice > ShopPriceParser.MAX_PRICE_MINOR) {
            actor.sendMessage("価格が不正です");
            return false;
        }
        TradeOpts opts = activeTradeOpts.getOrDefault(shop.shopId(), TradeOpts.LOCAL_ONE);
        int qty = Math.max(1, opts.quantity());
        UUID payer = shopSellsItem ? actor.getUniqueId() : shop.ownerId();
        UUID payee = shopSellsItem ? shop.ownerId() : actor.getUniqueId();
        String shortfall = shopSellsItem ? "残高が足りません" : "店主の残高が足りません";
        if (qty > 1) {
            CurrencyService.BalanceResult balRes =
                    currency.getBalance(
                            new CurrencyService.BalanceRequest(
                                    new PlayerId(payer.toString()), currencyId, ctx));
            if (balRes.errorCode() != FuguErrorCode.OK || balRes.balance().isEmpty()) {
                actor.sendMessage("残高を確認できません");
                return false;
            }
            long bal = Math.max(0L, balRes.balance().get().amountMinor());
            long maxAffordable = bal / unitPrice;
            long maxCap = ShopPriceParser.MAX_PRICE_MINOR / unitPrice;
            long clamped = Math.min(qty, Math.min(maxAffordable, maxCap));
            if (clamped < 1L) {
                actor.sendMessage(shortfall);
                return false;
            }
            qty = (int) clamped;
            activeTradeOpts.put(shop.shopId(), new TradeOpts(qty, opts.remote(), opts.onSettled()));
        }
        final long price;
        final long tax;
        final long net;
        try {
            price = Math.multiplyExact(unitPrice, qty);
            if (price <= 0 || price > ShopPriceParser.MAX_PRICE_MINOR) {
                actor.sendMessage("価格が不正です");
                return false;
            }
            tax = ShopTax.taxMinor(price, taxPercent);
            net = Math.subtractExact(price, tax);
        } catch (ArithmeticException ex) {
            actor.sendMessage("価格が不正です");
            return false;
        }
        if (net < 0 || tax < 0 || (net == 0 && tax == 0)) {
            actor.sendMessage("価格が不正です");
            return false;
        }
        if (qty == 1 && !payerCanCover(actor, currency, ctx, payer, price, shortfall)) {
            return false;
        }
        boolean existedInStore = store != null && store.byId(shop.shopId()).isPresent();
        ItemStack template = shop.template();
        String idem =
                (shopSellsItem ? "s6f-sell-" : "s6f-kaitori-")
                        + shop.shopId()
                        + "-"
                        + actor.getUniqueId()
                        + "-"
                        + now;
        String reason = shopSellsItem ? "sign_shop_sell" : "sign_shop_buy";
        String quoteMeta = shop.shopId() + ":" + quote.source() + ":" + quote.oracleVersion();
        String totalDisplay = qty == 1 ? pricing.format(quote) : fmt(price);
        actor.sendMessage(
                (opts.remote() ? "[遠隔] " : "")
                        + (shopSellsItem ? "購入中… " : "買取中… ")
                        + ItemNames.japanese(template)
                        + " ×"
                        + qty
                        + " @ "
                        + totalDisplay
                        + " ("
                        + quote.source()
                        + ")");
        if (net > 0) {
            try {
                currency
                        .holdFundsAsync(
                                new CurrencyService.HoldRequest(
                                        new IdempotencyKey(tax > 0 ? idem + "-net" : idem),
                                        new PlayerId(payer.toString()),
                                        new PlayerId(payee.toString()),
                                        Money.ofMinor(currencyId, net),
                                        ctx,
                                        reason,
                                        Optional.of(quoteMeta)))
                        .whenComplete(
                                (netRes, netErr) ->
                                        scheduleMain(
                                                () ->
                                                        afterNetHold(
                                                                actor,
                                                                shop,
                                                                existedInStore,
                                                                currency,
                                                                ctx,
                                                                payer,
                                                                payee,
                                                                price,
                                                                tax,
                                                                net,
                                                                netRes,
                                                                netErr,
                                                                idem,
                                                                quoteMeta,
                                                                shopSellsItem),
                                                actor.getUniqueId(),
                                                shop.shopId()));
                return true;
            } catch (RuntimeException ex) {
                logger().log(Level.SEVERE, "sign-shop hold invocation failed", ex);
                actor.sendMessage("決済エラー（hold）");
                return false;
            }
        }
        holdTaxThenProceed(
                actor,
                shop,
                existedInStore,
                currency,
                ctx,
                payer,
                payee,
                price,
                tax,
                null,
                idem,
                quoteMeta,
                shopSellsItem);
        return true;
    }

    private void afterNetHold(
            Player actor,
            ShopRecord shop,
            boolean existedInStore,
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            UUID payee,
            long price,
            long tax,
            long net,
            CurrencyService.PostingResult netRes,
            Throwable netErr,
            String idem,
            String quoteMeta,
            boolean shopSellsItem) {
        boolean handed = false;
        try {
            if (!actor.isOnline() || actor.isDead()) {
                if (okHold(netRes)) {
                    release(currency, ctx, netRes.operationId().get(), payer);
                }
                return;
            }
            if (netErr != null) {
                logger().log(Level.WARNING, "sign-shop hold failed", netErr);
                actor.sendMessage("決済エラー（hold）");
                return;
            }
            if (!okHold(netRes)) {
                reportHoldFailure(actor, netRes, shopSellsItem);
                return;
            }
            OperationId netHoldId = netRes.operationId().get();
            if (tax <= 0L) {
                handed = true;
                afterBothHolds(
                        actor,
                        shop,
                        existedInStore,
                        currency,
                        ctx,
                        payer,
                        price,
                        0L,
                        netHoldId,
                        null,
                        idem,
                        shopSellsItem);
                return;
            }
            holdTaxThenProceed(
                    actor,
                    shop,
                    existedInStore,
                    currency,
                    ctx,
                    payer,
                    payee,
                    price,
                    tax,
                    netHoldId,
                    idem,
                    quoteMeta,
                    shopSellsItem);
            handed = true;
        } finally {
            if (!handed) {
                releaseLocks(actor.getUniqueId(), shop.shopId());
            }
        }
    }

    private void holdTaxThenProceed(
            Player actor,
            ShopRecord shop,
            boolean existedInStore,
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            UUID payee,
            long price,
            long tax,
            OperationId netHoldId,
            String idem,
            String quoteMeta,
            boolean shopSellsItem) {
        UUID taxHoldSeller = !payer.equals(treasuryId) ? treasuryId : payee;
        try {
            currency
                    .holdFundsAsync(
                            new CurrencyService.HoldRequest(
                                    new IdempotencyKey(idem + "-tax"),
                                    new PlayerId(payer.toString()),
                                    new PlayerId(taxHoldSeller.toString()),
                                    Money.ofMinor(currencyId, tax),
                                    ctx,
                                    TAX_REASON,
                                    Optional.of(quoteMeta)))
                    .whenComplete(
                            (taxRes, taxErr) ->
                                    scheduleMain(
                                            () -> {
                                                boolean handed = false;
                                                try {
                                                    if (!actor.isOnline() || actor.isDead()) {
                                                        if (netHoldId != null) {
                                                            release(
                                                                    currency,
                                                                    ctx,
                                                                    netHoldId,
                                                                    payer);
                                                        }
                                                        if (okHold(taxRes)) {
                                                            release(
                                                                    currency,
                                                                    ctx,
                                                                    taxRes.operationId().get(),
                                                                    payer);
                                                        }
                                                        return;
                                                    }
                                                    if (taxErr != null) {
                                                        logger().log(
                                                                Level.WARNING,
                                                                "sign-shop tax hold failed",
                                                                taxErr);
                                                        if (netHoldId != null) {
                                                            release(
                                                                    currency,
                                                                    ctx,
                                                                    netHoldId,
                                                                    payer);
                                                        }
                                                        actor.sendMessage("決済エラー（tax hold）");
                                                        return;
                                                    }
                                                    if (!okHold(taxRes)) {
                                                        if (netHoldId != null) {
                                                            release(
                                                                    currency,
                                                                    ctx,
                                                                    netHoldId,
                                                                    payer);
                                                        }
                                                        reportHoldFailure(
                                                                actor, taxRes, shopSellsItem);
                                                        return;
                                                    }
                                                    OperationId taxHoldId =
                                                            taxRes.operationId().get();
                                                    handed = true;
                                                    afterBothHolds(
                                                            actor,
                                                            shop,
                                                            existedInStore,
                                                            currency,
                                                            ctx,
                                                            payer,
                                                            price,
                                                            tax,
                                                            netHoldId,
                                                            taxHoldId,
                                                            idem,
                                                            shopSellsItem);
                                                } finally {
                                                    if (!handed) {
                                                        releaseLocks(
                                                                actor.getUniqueId(),
                                                                shop.shopId());
                                                    }
                                                }
                                            },
                                            actor.getUniqueId(),
                                            shop.shopId()));
        } catch (RuntimeException ex) {
            logger().log(Level.SEVERE, "sign-shop tax hold invocation failed", ex);
            if (netHoldId != null) {
                release(currency, ctx, netHoldId, payer);
            }
            releaseLocks(actor.getUniqueId(), shop.shopId());
        }
    }

    private void afterBothHolds(
            Player actor,
            ShopRecord shop,
            boolean existedInStore,
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            long price,
            long tax,
            OperationId netHoldId,
            OperationId taxHoldId,
            String idem,
            boolean shopSellsItem) {
        boolean handed = false;
        try {
            if (!actor.isOnline() || actor.isDead()) {
                releaseBoth(currency, ctx, netHoldId, taxHoldId, payer);
                return;
            }
            ShopRecord current = verifyShopUnchanged(shop, existedInStore);
            if (current == null) {
                releaseBoth(currency, ctx, netHoldId, taxHoldId, payer);
                actor.sendMessage("店の設定が変更されたため取引を中止しました");
                return;
            }
            String reject = rejectForMode(current.template(), shopSellsItem);
            if (reject != null) {
                releaseBoth(currency, ctx, netHoldId, taxHoldId, payer);
                actor.sendMessage(reject);
                return;
            }
            SettlementGuard guard = new SettlementGuard();
            Reserved reserved = reserveItem(actor, current, shopSellsItem);
            if (reserved == null) {
                releaseBoth(currency, ctx, netHoldId, taxHoldId, payer);
                return;
            }
            guard.reserved();
            collectTaxThenCapture(
                    actor,
                    current,
                    currency,
                    ctx,
                    payer,
                    price,
                    tax,
                    shopSellsItem,
                    reserved,
                    netHoldId,
                    taxHoldId,
                    idem,
                    guard);
            handed = true;
        } finally {
            if (!handed) {
                releaseLocks(actor.getUniqueId(), shop.shopId());
            }
        }
    }

    private ShopRecord verifyShopUnchanged(ShopRecord original, boolean existedInStore) {
        if (store == null || (!existedInStore && plugin == null)) {
            return original;
        }
        Optional<ShopRecord> latestOpt = store.byId(original.shopId());
        if (latestOpt.isEmpty()) {
            return null;
        }
        ShopRecord latest = latestOpt.get();
        if (latest.mode() != original.mode()
                || latest.pricingMode() != original.pricingMode()
                || latest.unitPriceMinor() != original.unitPriceMinor()
                || !Objects.equals(latest.template(), original.template())) {
            return null;
        }
        return latest;
    }

    private Reserved reserveItem(Player actor, ShopRecord shop, boolean shopSellsItem) {
        Inventory chestInv = ChestStock.inventoryOf(resolveChest(shop));
        TradeOpts opts = activeTradeOpts.getOrDefault(shop.shopId(), TradeOpts.LOCAL_ONE);
        Reserved reserved =
                reserveFromInventories(
                        actor, chestInv, shop.template(), shopSellsItem, opts.quantity(), opts.remote());
        if (reserved != null && chestInv != null) {
            int afterStock =
                    shopSellsItem
                            ? ChestStock.countSimilar(chestInv, shop.template())
                            : Math.max(0, ChestStock.freeSpaceFor(chestInv, shop.template()) - reserved.quantity());
            postReserveStock.put(shop.shopId(), afterStock);
        }
        return reserved;
    }

    Reserved reserveFromInventories(
            Player actor, Inventory chestInv, ItemStack template, boolean shopSellsItem) {
        return reserveFromInventories(actor, chestInv, template, shopSellsItem, 1, false);
    }

    Reserved reserveFromInventories(
            Player actor,
            Inventory chestInv,
            ItemStack template,
            boolean shopSellsItem,
            int quantity,
            boolean allowMailOverflow) {
        int qty = Math.max(1, quantity);
        String reject = rejectForMode(template, shopSellsItem);
        if (reject != null) {
            actor.sendMessage(reject);
            return null;
        }
        if (shopSellsItem) {
            if (chestInv == null) {
                actor.sendMessage("店のチェストが見つかりません");
                return null;
            }
            java.util.List<ItemStack> pulledList = new java.util.ArrayList<>(qty);
            for (int i = 0; i < qty; i++) {
                ItemStack pulled = ChestStock.removeOneMatching(chestInv, template);
                if (pulled == null) {
                    for (ItemStack back : pulledList) {
                        ChestStock.addOne(chestInv, back);
                    }
                    actor.sendMessage("在庫が足りませんでした");
                    return null;
                }
                String pulledReject = safeRejectReason(pulled);
                if (pulledReject != null) {
                    ChestStock.addOne(chestInv, pulled);
                    for (ItemStack back : pulledList) {
                        ChestStock.addOne(chestInv, back);
                    }
                    actor.sendMessage(pulledReject);
                    return null;
                }
                pulledList.add(pulled);
            }
            if (!allowMailOverflow
                    && ChestStock.freeSpaceFor(actor.getInventory(), pulledList.get(0)) < qty) {
                for (ItemStack back : pulledList) {
                    ChestStock.addOne(chestInv, back);
                }
                actor.sendMessage("インベントリがいっぱいです");
                return null;
            }
            return Reserved.of(pulledList, true);
        }
        if (chestInv == null || ChestStock.freeSpaceFor(chestInv, template) < qty) {
            actor.sendMessage("店のチェストに入りませんでした");
            return null;
        }
        java.util.List<ItemStack> pulledList = new java.util.ArrayList<>(qty);
        for (int i = 0; i < qty; i++) {
            ItemStack pulled = ChestStock.removeOneMatching(actor.getInventory(), template);
            if (pulled == null) {
                for (ItemStack back : pulledList) {
                    refundPulledToActor(actor, back, "buy-short");
                }
                actor.sendMessage("アイテムが足りませんでした");
                return null;
            }
            String pulledReject = rejectForMode(pulled, false);
            if (pulledReject != null) {
                refundPulledToActor(actor, pulled, "buy-reject");
                for (ItemStack back : pulledList) {
                    refundPulledToActor(actor, back, "buy-reject");
                }
                actor.sendMessage(pulledReject);
                return null;
            }
            pulledList.add(pulled);
        }
        if (ChestStock.freeSpaceFor(chestInv, pulledList.get(0)) < qty) {
            for (ItemStack back : pulledList) {
                refundPulledToActor(actor, back, "buy-chest-full");
            }
            actor.sendMessage("店のチェストに入りませんでした");
            return null;
        }
        return Reserved.of(pulledList, false);
    }

    private void refundPulledToActor(Player actor, ItemStack pulled, String reason) {
        if (actor == null || pulled == null) {
            return;
        }
        Map<Integer, ItemStack> leftover = actor.getInventory().addItem(pulled);
        if (leftover == null || leftover.isEmpty()) {
            return;
        }
        ControlContext ctx = activeContextOrNull();
        int idx = 0;
        for (ItemStack extra : leftover.values()) {
            mailOrDrop(
                    actor.getUniqueId(),
                    ctx,
                    actor.getLocation(),
                    extra,
                    "s6f-pull-refund-" + reason + "-" + UUID.randomUUID() + "-" + (idx++),
                    true);
        }
    }

    /**
     * ECO-C15: Release the pre-held tax hold, collect tax (burn + treasury), and only then capture
     * net and deliver items. If tax collection fails, abort with zero item delivery.
     */
    private void collectTaxThenCapture(
            Player actor,
            ShopRecord shop,
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            long price,
            long tax,
            boolean shopSellsItem,
            Reserved reserved,
            OperationId netHoldId,
            OperationId taxHoldId,
            String idem,
            SettlementGuard guard) {
        if (tax <= 0L) {
            captureNetAndDeliver(
                    actor,
                    shop,
                    currency,
                    ctx,
                    payer,
                    price,
                    0L,
                    shopSellsItem,
                    reserved,
                    netHoldId,
                    null,
                    idem,
                    null,
                    null,
                    guard);
            return;
        }
        CompletableFuture<Boolean> relTaxFut;
        if (taxHoldId == null) {
            relTaxFut = CompletableFuture.completedFuture(true);
        } else {
            relTaxFut =
                    currency.releaseHoldAsync(
                                    new CurrencyService.ReleaseRequest(
                                            new IdempotencyKey("s6f-rel-tax-" + taxHoldId.value()),
                                            taxHoldId,
                                            ctx))
                            .handle(
                                    (res, err) ->
                                            err == null
                                                    && res != null
                                                    && res.errorCode() == FuguErrorCode.OK);
        }
        String keyBase =
                "s6f-tax-" + (taxHoldId != null ? taxHoldId.value() : idem);
        AtomicReference<String> stuckTreasuryOp = new AtomicReference<>();
        try {
            relTaxFut.whenComplete(
                    (relOk, relErr) ->
                            scheduleMain(
                                    () -> {
                                        boolean handed = false;
                                        try {
                                            if (relErr != null || !Boolean.TRUE.equals(relOk)) {
                                                guard.compensated();
                                                returnReserved(actor, shop, reserved, ctx, idem);
                                                if (netHoldId != null) {
                                                    release(currency, ctx, netHoldId, payer);
                                                }
                                                if (taxHoldId != null) {
                                                    releaseWithKey(
                                                            currency,
                                                            ctx,
                                                            taxHoldId,
                                                            payer,
                                                            "s6f-rel-tax-" + taxHoldId.value());
                                                }
                                                if (actor.isOnline()) {
                                                    actor.sendMessage(
                                                            "税決済の仮押さえ解除に失敗しました。取引を中止しました");
                                                }
                                                return;
                                            }
                                            long treasuryShare =
                                                    ShopTax.Shares.of(tax, treasurySharePercent)
                                                            .treasuryMinor();
                                            try {
                                                ShopTax.route(
                                                                tax,
                                                                treasurySharePercent,
                                                                minor ->
                                                                        payTreasury(
                                                                                currency,
                                                                                ctx,
                                                                                payer,
                                                                                keyBase + "-treasury",
                                                                                minor,
                                                                                stuckTreasuryOp),
                                                                (step, minor) ->
                                                                        sink(
                                                                                currency,
                                                                                ctx,
                                                                                payer,
                                                                                minor,
                                                                                keyBase + "-" + step),
                                                                ShopTax.FallbackMark.memory())
                                                        .thenApply(
                                                                routed ->
                                                                        logTreasury(
                                                                                routed,
                                                                                treasuryShare,
                                                                                shop.shopId()))
                                                        .whenComplete(
                                                                (routed, taxErr) ->
                                                                        scheduleMain(
                                                                                () ->
                                                                                        afterTaxRouted(
                                                                                                actor,
                                                                                                shop,
                                                                                                currency,
                                                                                                ctx,
                                                                                                payer,
                                                                                                price,
                                                                                                tax,
                                                                                                shopSellsItem,
                                                                                                reserved,
                                                                                                netHoldId,
                                                                                                routed,
                                                                                                taxErr,
                                                                                                idem,
                                                                                                keyBase,
                                                                                                stuckTreasuryOp.get(),
                                                                                                guard),
                                                                                actor.getUniqueId(),
                                                                                shop.shopId()));
                                                handed = true;
                                            } catch (RuntimeException routeEx) {
                                                logger().log(
                                                        Level.SEVERE,
                                                        "sign-shop tax route invocation failed",
                                                        routeEx);
                                                guard.compensated();
                                                returnReserved(actor, shop, reserved, ctx, idem);
                                                if (netHoldId != null) {
                                                    release(currency, ctx, netHoldId, payer);
                                                }
                                                releaseStuckTreasury(
                                                        currency,
                                                        ctx,
                                                        payer,
                                                        keyBase,
                                                        stuckTreasuryOp.get());
                                                if (actor.isOnline()) {
                                                    actor.sendMessage(
                                                            "税の決済開始に失敗したため取引を中止しました。アイテムと代金は戻しました");
                                                }
                                            }
                                        } finally {
                                            if (!handed) {
                                                releaseLocks(actor.getUniqueId(), shop.shopId());
                                            }
                                        }
                                    },
                                    actor.getUniqueId(),
                                    shop.shopId()));
        } catch (RuntimeException ex) {
            logger().log(Level.SEVERE, "sign-shop tax release invocation failed", ex);
            guard.compensated();
            returnReserved(actor, shop, reserved, ctx, idem);
            release(currency, ctx, netHoldId, payer);
            if (taxHoldId != null) {
                releaseWithKey(
                        currency, ctx, taxHoldId, payer, "s6f-rel-tax-" + taxHoldId.value());
            }
            releaseLocks(actor.getUniqueId(), shop.shopId());
        }
    }

    private void afterTaxRouted(
            Player actor,
            ShopRecord shop,
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            long price,
            long tax,
            boolean shopSellsItem,
            Reserved reserved,
            OperationId netHoldId,
            ShopTax.RouteResult routed,
            Throwable taxErr,
            String idem,
            String taxKeyBase,
            String stuckTreasuryHoldId,
            SettlementGuard guard) {
        boolean handed = false;
        try {
            if (taxErr != null || routed == null || !routed.ok()) {
                logger().warning(
                        "sign-shop pre-delivery tax failed shop="
                                + shop.shopId()
                                + " err="
                                + (taxErr != null ? taxErr : routed));
                guard.compensated();
                returnReserved(actor, shop, reserved, ctx, idem);
                if (netHoldId != null) {
                    release(currency, ctx, netHoldId, payer);
                }
                releaseStuckTreasury(currency, ctx, payer, taxKeyBase, stuckTreasuryHoldId);
                if (routed != null) {
                    refundTax(currency, ctx, payer, idem, routed.treasuryPaid(), routed.burned());
                }
                if (actor.isOnline()) {
                    actor.sendMessage("税の決済に失敗したため取引を中止しました。アイテムと代金は戻しました");
                }
                return;
            }
            captureNetAndDeliver(
                    actor,
                    shop,
                    currency,
                    ctx,
                    payer,
                    price,
                    tax,
                    shopSellsItem,
                    reserved,
                    netHoldId,
                    routed,
                    idem,
                    taxKeyBase,
                    stuckTreasuryHoldId,
                    guard);
            handed = true;
        } finally {
            if (!handed) {
                releaseLocks(actor.getUniqueId(), shop.shopId());
            }
        }
    }

    private void captureNetAndDeliver(
            Player actor,
            ShopRecord shop,
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            long price,
            long tax,
            boolean shopSellsItem,
            Reserved reserved,
            OperationId netHoldId,
            ShopTax.RouteResult routedTax,
            String idem,
            String taxKeyBase,
            String stuckTreasuryHoldId,
            SettlementGuard guard) {
        if (netHoldId == null) {
            try {
                guard.captured();
                deliverAndFinishPostCapture(actor, shop, shopSellsItem, price, tax, reserved, ctx, idem, guard);
            } finally {
                releaseLocks(actor.getUniqueId(), shop.shopId());
            }
            return;
        }
        String capKey = "s6f-cap-" + netHoldId.value();
        try {
            currency
                    .captureHoldAsync(
                            new CurrencyService.CaptureRequest(
                                    new IdempotencyKey(capKey), netHoldId, ctx))
                    .whenComplete(
                            (cap, capErr) ->
                                    scheduleMain(
                                            () -> {
                                                try {
                                                    boolean captureOk =
                                                            capErr == null
                                                                    && cap != null
                                                                    && cap.errorCode()
                                                                            == FuguErrorCode.OK;
                                                    if (!captureOk) {
                                                        logger().warning(
                                                                "capture failed hold="
                                                                        + netHoldId
                                                                        + " err="
                                                                        + (capErr != null
                                                                                ? capErr
                                                                                : cap));
                                                        guard.compensated();
                                                        returnReserved(
                                                                actor, shop, reserved, ctx, idem);
                                                        release(currency, ctx, netHoldId, payer);
                                                        releaseStuckTreasury(
                                                                currency,
                                                                ctx,
                                                                payer,
                                                                taxKeyBase,
                                                                stuckTreasuryHoldId);
                                                        if (routedTax != null) {
                                                            refundTax(
                                                                    currency,
                                                                    ctx,
                                                                    payer,
                                                                    idem,
                                                                    routedTax.treasuryPaid(),
                                                                    routedTax.burned());
                                                        }
                                                        if (actor.isOnline()) {
                                                            actor.sendMessage(
                                                                    "決済に失敗しました。アイテムと代金は戻しました");
                                                        }
                                                        return;
                                                    }
                                                    guard.captured();
                                                    deliverAndFinishPostCapture(
                                                            actor,
                                                            shop,
                                                            shopSellsItem,
                                                            price,
                                                            tax,
                                                            reserved,
                                                            ctx,
                                                            idem,
                                                            guard);
                                                } finally {
                                                    releaseLocks(
                                                            actor.getUniqueId(), shop.shopId());
                                                }
                                            },
                                            actor.getUniqueId(),
                                            shop.shopId()));
        } catch (RuntimeException ex) {
            logger().log(Level.SEVERE, "sign-shop capture invocation failed", ex);
            guard.compensated();
            returnReserved(actor, shop, reserved, ctx, idem);
            release(currency, ctx, netHoldId, payer);
            releaseStuckTreasury(currency, ctx, payer, taxKeyBase, stuckTreasuryHoldId);
            if (routedTax != null) {
                refundTax(currency, ctx, payer, idem, routedTax.treasuryPaid(), routedTax.burned());
            }
            releaseLocks(actor.getUniqueId(), shop.shopId());
        }
    }

    private void deliverAndFinishPostCapture(
            Player actor,
            ShopRecord shop,
            boolean shopSellsItem,
            long price,
            long tax,
            Reserved reserved,
            ControlContext ctx,
            String idem,
            SettlementGuard guard) {
        try {
            if (!deliverReserved(actor, shop, reserved, ctx, idem)) {
                logger().severe(
                        "sign-shop could not deliver reserved item shop="
                                + shop.shopId()
                                + " actor="
                                + actor.getUniqueId());
            }
            guard.delivered();
            finish(actor, shop, shopSellsItem, Math.max(1, reserved.quantity()), price, tax);
        } catch (RuntimeException ex) {
            logger().log(Level.SEVERE, "sign-shop settlement failed after capture", ex);
            if (guard.stage() != SettlementGuard.Stage.DELIVERED) {
                preservePaidItemOnPostCaptureError(actor, shop, reserved, ctx, idem);
                guard.delivered();
            }
        }
    }

    private void preservePaidItemOnPostCaptureError(
            Player actor, ShopRecord shop, Reserved reserved, ControlContext ctx, String idem) {
        if (reserved == null || reserved.items().isEmpty()) {
            return;
        }
        UUID recipient = reserved.fromChest() ? actor.getUniqueId() : shop.ownerId();
        int idx = 0;
        for (ItemStack raw : reserved.items()) {
            if (raw == null) {
                continue;
            }
            ItemStack one = raw.clone();
            one.setAmount(1);
            String suffix = idx == 0 ? "-postcap-recover" : "-postcap-recover-" + idx;
            mailOrDrop(recipient, ctx, null, one, idem + suffix, false);
            idx++;
        }
    }

    boolean deliverReserved(Player actor, ShopRecord shop, Reserved reserved) {
        return deliverReserved(actor, shop, reserved, null, "direct");
    }

    boolean deliverReserved(
            Player actor, ShopRecord shop, Reserved reserved, ControlContext ctx, String idem) {
        List<ItemStack> batch = reserved == null ? List.of() : reserved.items();
        if (reserved != null && reserved.fromChest()) {
            if (batch.isEmpty()) {
                return false;
            }
            if (actor == null || !actor.isOnline() || actor.isDead()) {
                boolean allOk = true;
                int idx = 0;
                for (ItemStack raw : batch) {
                    ItemStack one = raw.clone();
                    one.setAmount(1);
                    String suffix = idx == 0 ? "-deliver-off" : "-deliver-off-" + idx;
                    MailOutcome out =
                            mailOrDrop(
                                    actor == null ? null : actor.getUniqueId(),
                                    ctx,
                                    null,
                                    one,
                                    idem + suffix,
                                    false);
                    if (out == MailOutcome.WITHHELD) {
                        allOk = false;
                    }
                    idx++;
                }
                return allOk;
            }
            int mailed = 0;
            int dropped = 0;
            int idx = 0;
            for (ItemStack raw : batch) {
                ItemStack one = raw.clone();
                one.setAmount(1);
                Map<Integer, ItemStack> leftover = actor.getInventory().addItem(one);
                for (ItemStack extra : leftover.values()) {
                    MailOutcome out =
                            mailOrDrop(
                                    actor.getUniqueId(),
                                    ctx,
                                    actor.getLocation(),
                                    extra,
                                    idem + "-deliver-full-" + (idx++),
                                    true);
                    if (out == MailOutcome.MAILED) {
                        mailed++;
                    } else if (out == MailOutcome.DROPPED) {
                        dropped++;
                    }
                }
            }
            if (mailed > 0) {
                actor.sendMessage("インベントリがいっぱいのため、はみ出した分を郵便へ送りました: /fugu claim");
            }
            if (dropped > 0) {
                actor.sendMessage("インベントリがいっぱいのため、はみ出した分を足元に落としました");
            }
            return true;
        }
        Inventory chest = ChestStock.inventoryOf(resolveChest(shop));
        if (batch.isEmpty()) {
            return handleBuyChestFull(shop, null, ctx, idem);
        }
        boolean allOk = true;
        int idx = 0;
        for (ItemStack raw : batch) {
            ItemStack one = raw == null ? null : raw.clone();
            if (one != null) {
                one.setAmount(1);
            }
            if (ChestStock.addOne(chest, one)) {
                idx++;
                continue;
            }
            // The shop bought the item and the player was already paid. Never drop it at the chest.
            String itemIdem = idx == 0 ? idem : idem + "-u" + idx;
            if (!handleBuyChestFull(shop, one, ctx, itemIdem)) {
                allOk = false;
            }
            idx++;
        }
        return allOk;
    }

    boolean handleBuyChestFull(ShopRecord shop, ItemStack one) {
        return handleBuyChestFull(shop, one, null, "direct");
    }

    boolean handleBuyChestFull(
            ShopRecord shop, ItemStack one, ControlContext ctx, String idem) {
        Player owner = Bukkit.getServer() == null ? null : Bukkit.getPlayer(shop.ownerId());
        if (one != null
                && owner != null
                && owner.isOnline()
                && !owner.isDead()
                && ChestStock.freeSpaceFor(owner.getInventory(), one) >= 1) {
            Map<Integer, ItemStack> leftover = owner.getInventory().addItem(one.clone());
            if (leftover.isEmpty()) {
                owner.sendMessage(
                        "買取チェストが満杯のため、買い取った "
                                + ItemNames.japanese(one)
                                + " を手持ちに直接入れました");
                logger().warning(
                        "sign-shop buy chest full after capture; delivered to online owner shop="
                                + shop.shopId()
                                + " owner="
                                + shop.ownerId());
                return true;
            }
        }
        if (one != null) {
            MailOutcome mailed =
                    mailOrDrop(
                            shop.ownerId(), ctx, null, one.clone(), idem + "-owner-mail", false);
            if (mailed == MailOutcome.MAILED) {
                if (owner != null && owner.isOnline()) {
                    owner.sendMessage(
                            "買取チェストが満杯のため、買い取った品物を郵便に送りました: /fugu claim");
                }
                return true;
            }
        }
        logger().severe(
                "sign-shop buy chest full after capture; withheld item without ground drop shop="
                        + shop.shopId()
                        + " item="
                        + (one == null ? "unknown" : one.getType()));
        return false;
    }

    private void returnReserved(
            Player actor, ShopRecord shop, Reserved reserved, ControlContext ctx, String idem) {
        if (reserved == null || reserved.items().isEmpty()) {
            return;
        }
        if (reserved.fromChest()) {
            Inventory chest = ChestStock.inventoryOf(resolveChest(shop));
            int idx = 0;
            for (ItemStack raw : reserved.items()) {
                if (raw == null) {
                    continue;
                }
                ItemStack one = raw.clone();
                one.setAmount(1);
                if (!ChestStock.addOne(chest, one)) {
                    String suffix = idx == 0 ? "-ret-chest" : "-ret-chest-" + idx;
                    mailOrDrop(shop.ownerId(), ctx, null, one, idem + suffix, false);
                }
                idx++;
            }
            return;
        }
        if (actor != null && actor.isOnline() && !actor.isDead()) {
            int idx = 0;
            int mailed = 0;
            for (ItemStack raw : reserved.items()) {
                if (raw == null) {
                    continue;
                }
                ItemStack one = raw.clone();
                one.setAmount(1);
                Map<Integer, ItemStack> leftover = actor.getInventory().addItem(one);
                for (ItemStack extra : leftover.values()) {
                    MailOutcome out =
                            mailOrDrop(
                                    actor.getUniqueId(),
                                    ctx,
                                    actor.getLocation(),
                                    extra,
                                    idem + "-ret-actor-" + (idx++),
                                    true);
                    if (out == MailOutcome.MAILED) {
                        mailed++;
                    }
                }
            }
            if (mailed > 0) {
                actor.sendMessage("返却アイテムを郵便に送りました: /fugu claim");
            }
            return;
        }
        int idx = 0;
        for (ItemStack raw : reserved.items()) {
            if (raw == null) {
                continue;
            }
            ItemStack one = raw.clone();
            one.setAmount(1);
            String suffix = idx == 0 ? "-ret-off" : "-ret-off-" + idx;
            mailOrDrop(actor == null ? null : actor.getUniqueId(), ctx, null, one, idem + suffix, false);
            idx++;
        }
    }

    private static boolean isAir(Material material) {
        return ChestStock.isAir(material);
    }

    static String rejectForMode(ItemStack stack, boolean shopSellsItem) {
        String base = safeRejectReason(stack);
        if (base != null) {
            return base;
        }
        if (!shopSellsItem && hasBindingCurse(stack)) {
            return "束縛の呪いが付いたアイテムは買取店で売却できません";
        }
        return null;
    }

    static boolean hasBindingCurse(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        var meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        if (containsBindingEnchant(meta.getEnchants())) {
            return true;
        }
        if (meta instanceof EnchantmentStorageMeta storage
                && containsBindingEnchant(storage.getStoredEnchants())) {
            return true;
        }
        return hasBindingCursePdc(meta.getPersistentDataContainer());
    }

    static boolean hasBindingCurseParts(
            Map<String, Integer> enchants,
            Map<String, Integer> storedEnchants,
            PersistentDataContainerView pdc) {
        return containsBindingKey(enchants)
                || containsBindingKey(storedEnchants)
                || hasBindingCursePdc(pdc);
    }

    private static boolean containsBindingEnchant(Map<Enchantment, Integer> enchants) {
        if (enchants == null || enchants.isEmpty()) {
            return false;
        }
        for (Map.Entry<Enchantment, Integer> e : enchants.entrySet()) {
            if (e.getKey() != null
                    && e.getKey().getKey() != null
                    && e.getValue() != null
                    && e.getValue() > 0
                    && "binding_curse".equalsIgnoreCase(e.getKey().getKey().getKey())) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsBindingKey(Map<String, Integer> enchants) {
        if (enchants == null || enchants.isEmpty()) {
            return false;
        }
        for (Map.Entry<String, Integer> e : enchants.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) {
                continue;
            }
            String raw = e.getKey().trim();
            int colon = raw.indexOf(':');
            String bare = (colon >= 0 ? raw.substring(colon + 1) : raw).trim().toLowerCase(Locale.ROOT);
            if ("binding_curse".equals(bare)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasBindingCursePdc(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        if (BINDING_TRUE_KEY != null) {
            if (pdc.has(BINDING_TRUE_KEY, PersistentDataType.INTEGER)) {
                Integer lv = pdc.get(BINDING_TRUE_KEY, PersistentDataType.INTEGER);
                if (lv != null && lv > 0) {
                    return true;
                }
            } else if (pdc.has(BINDING_TRUE_KEY)) {
                return true;
            }
        }
        if (TRUE_KEY_KEY != null && pdc.has(TRUE_KEY_KEY, PersistentDataType.STRING)) {
            String legacyKey = pdc.get(TRUE_KEY_KEY, PersistentDataType.STRING);
            if (legacyKey != null) {
                String trimmed = legacyKey.trim();
                int colon = trimmed.indexOf(':');
                String bare =
                        (colon >= 0 ? trimmed.substring(colon + 1) : trimmed)
                                .trim()
                                .toLowerCase(Locale.ROOT);
                if ("binding_curse".equals(bare)) {
                    if (TRUE_LEVEL_KEY == null
                            || !pdc.has(TRUE_LEVEL_KEY, PersistentDataType.INTEGER)) {
                        return true;
                    }
                    Integer lv = pdc.get(TRUE_LEVEL_KEY, PersistentDataType.INTEGER);
                    return lv == null || lv > 0;
                }
            }
        }
        return false;
    }

    private static String safeRejectReason(ItemStack stack) {
        if (Bukkit.getServer() != null) {
            return ShopItemRules.rejectReason(stack);
        }
        if (stack == null || isAir(stack.getType())) {
            return null;
        }
        boolean bag = false;
        boolean bossLife = false;
        if (stack.hasItemMeta()) {
            var meta = stack.getItemMeta();
            if (meta != null) {
                var pdc = meta.getPersistentDataContainer();
                bag = ShopItemRules.hasBagPdc(pdc);
                bossLife = ShopItemRules.hasBossLifePdc(pdc);
            }
        }
        boolean trialKitItem = ShopItemRules.hasTrialKitItem(stack);
        return ShopItemRules.rejectReason(
                bag, ShopItemRules.hasContainerContents(stack), bossLife, trialKitItem);
    }

    private MailOutcome mailOrDrop(
            UUID recipientId,
            ControlContext ctx,
            Location fallbackLoc,
            ItemStack stack,
            String idem,
            boolean allowGroundDrop) {
        if (stack == null || isAir(stack.getType()) || stack.getAmount() <= 0) {
            return MailOutcome.WITHHELD;
        }
        if (recipientId != null) {
            OperationService operations = operationSupplier.get().orElse(null);
            ControlContext activeCtx = ctx != null ? ctx : activeContextOrNull();
            if (operations != null && activeCtx != null) {
                byte[] itemBytes = stack.clone().serializeAsBytes();
                String b64 = Base64.getEncoder().encodeToString(itemBytes);
                String payload =
                        buildMailPayloadJson("fugu:sign_shop_return", stack.getAmount(), b64);
                if (dispatchMailPayloadAsync(
                        operations,
                        recipientId,
                        activeCtx,
                        fallbackLoc,
                        itemBytes,
                        b64,
                        payload,
                        idem,
                        allowGroundDrop) != null) {
                    return MailOutcome.MAILED;
                }
            }
            if (pendingStore != null && pendingStore.enqueue(recipientId, stack)) {
                return MailOutcome.MAILED;
            }
        }
        if (allowGroundDrop && isLiveRecipientOnMain(recipientId) && fallbackLoc != null && fallbackLoc.getWorld() != null) {
            fallbackLoc.getWorld().dropItemNaturally(fallbackLoc, stack.clone());
            return MailOutcome.DROPPED;
        }
        return MailOutcome.WITHHELD;
    }

    CompletableFuture<Void> dispatchMailPayloadAsyncForTest(
            OperationService operations,
            UUID recipientId,
            ControlContext activeCtx,
            byte[] itemBytes,
            String b64,
            String payload,
            String idem,
            boolean allowGroundDrop) {
        return dispatchMailPayloadAsync(
                operations,
                recipientId,
                activeCtx,
                null,
                itemBytes,
                b64,
                payload,
                idem,
                allowGroundDrop);
    }

    private CompletableFuture<Void> dispatchMailPayloadAsync(
            OperationService operations,
            UUID recipientId,
            ControlContext activeCtx,
            Location fallbackLoc,
            byte[] itemBytes,
            String b64,
            String payload,
            String idem,
            boolean allowGroundDrop) {
        try {
            return CompletableFuture.supplyAsync(
                            () ->
                                    operations.executeReward(
                                            new OperationService.RewardOperationRequest(
                                                    new IdempotencyKey(idem),
                                                    new PlayerId(recipientId.toString()),
                                                    Money.ofMinor(currencyId, 0L),
                                                    "item",
                                                    payload,
                                                    activeCtx)),
                            asyncExecutor)
                    .handle(
                            (res, err) -> {
                                boolean ok =
                                        err == null
                                                && res != null
                                                && res.errorCode() == FuguErrorCode.OK;
                                if (ok) {
                                    return CompletableFuture.<Void>completedFuture(null);
                                }
                                logger().warning(
                                        "sign-shop async mail fallback rejected recipient="
                                                + recipientId
                                                + " err="
                                                + (err != null
                                                        ? err.getMessage()
                                                        : (res == null
                                                                ? "null"
                                                                : res.errorCode())));
                                CompletableFuture<Void> done = new CompletableFuture<>();
                                if (!runOnMainIfAvailable(
                                        () -> {
                                            try {
                                                preserveFailedMailOnMain(
                                                        recipientId,
                                                        itemBytes,
                                                        b64,
                                                        fallbackLoc,
                                                        allowGroundDrop);
                                            } finally {
                                                done.complete(null);
                                            }
                                        })) {
                                    try {
                                        preserveFailedMailWithoutMain(recipientId, b64);
                                    } finally {
                                        done.complete(null);
                                    }
                                }
                                return done;
                            })
                    .thenCompose(f -> f);
        } catch (RuntimeException ex) {
            logger().log(Level.WARNING, "sign-shop async mail dispatch failed", ex);
            return null;
        }
    }

    private void preserveFailedMailOnMain(
            UUID recipientId,
            byte[] itemBytes,
            String b64,
            Location fallbackLoc,
            boolean allowGroundDrop) {
        if (enqueueFailedMailToPendingStore(recipientId, b64)) {
            Player p = Bukkit.getServer() == null ? null : Bukkit.getPlayer(recipientId);
            if (p != null && p.isOnline()) {
                p.sendMessage("郵便登録が一時的に利用できなかったため受取待ち箱に保管しました");
            }
            return;
        }
        if (allowGroundDrop
                && itemBytes != null
                && isLiveRecipientOnMain(recipientId)
                && fallbackLoc != null
                && fallbackLoc.getWorld() != null) {
            try {
                ItemStack stack = ItemStack.deserializeBytes(itemBytes);
                fallbackLoc.getWorld().dropItemNaturally(fallbackLoc, stack.clone());
                Player p = Bukkit.getPlayer(recipientId);
                if (p != null && p.isOnline()) {
                    p.sendMessage("郵便送信に失敗したため足元に落としました");
                }
                return;
            } catch (RuntimeException ex) {
                logger().log(Level.SEVERE, "sign-shop failed mail decode error b64=" + b64, ex);
            }
        }
        logger().severe(
                "sign-shop withheld unmailed item safely (no ground drop) recipient="
                        + recipientId
                        + " b64="
                        + b64);
    }

    private static boolean isLiveRecipientOnMain(UUID recipientId) {
        if (recipientId == null || Bukkit.getServer() == null) {
            return false;
        }
        Player p = Bukkit.getPlayer(recipientId);
        return p != null && p.isOnline() && !p.isDead();
    }

    private boolean enqueueFailedMailToPendingStore(UUID recipientId, String b64) {
        return pendingStore != null
                && b64 != null
                && !b64.isBlank()
                && pendingStore.enqueueRawBatch(Map.of(recipientId, List.of(b64)));
    }

    private void preserveFailedMailWithoutMain(UUID recipientId, String b64) {
        if (enqueueFailedMailToPendingStore(recipientId, b64)) {
            return;
        }
        logger().severe(
                "sign-shop withheld unmailed item safely (main unavailable) recipient="
                        + recipientId
                        + " b64="
                        + b64);
    }

    private boolean runOnMainIfAvailable(Runnable task) {
        if (plugin != null && !plugin.isEnabled()) {
            return false;
        }
        try {
            mainExecutor.execute(task);
            return true;
        } catch (RuntimeException ex) {
            logger().log(Level.WARNING, "sign-shop main callback scheduling failed", ex);
            return false;
        }
    }

    static String buildMailPayloadJson(String itemId, int count, String itemB64) {
        return "{\"id\":\""
                + itemId
                + "\",\"count\":"
                + Math.max(1, count)
                + ",\"item_b64\":\""
                + itemB64
                + "\"}";
    }

    private static ControlContext activeContextOrNull() {
        if (Bukkit.getServer() == null) {
            return null;
        }
        RegisteredServiceProvider<ControlPlaneService> rsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (rsp == null) {
            return null;
        }
        ControlPlaneService.StatusResult status = rsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return null;
        }
        return status.adoptedContext().get();
    }

    private void finish(
            Player actor,
            ShopRecord shop,
            boolean shopSellsItem,
            int quantity,
            long price,
            long tax) {
        int qty = Math.max(1, quantity);
        String item = ItemNames.japanese(shop.template());
        String paid = fmt(price);
        String taxText = fmt(tax);
        String netText = fmt(price - tax);
        String direction = shopSellsItem ? "buy" : "sell";
        if (actor.isOnline()) {
            if (shopSellsItem) {
                actor.sendMessage(ShopTexts.bought(item, qty, paid));
            } else {
                actor.sendMessage(ShopTexts.sold(item, qty, netText, taxText, taxPercent));
                actor.sendMessage(ShopTexts.taxDestination());
            }
        }
        if (shopSellsItem) {
            tellOwner(
                    shop,
                    actor.getUniqueId(),
                    ShopTexts.ownerSold(item, qty, netText, taxText, taxPercent));
            tellOwner(shop, actor.getUniqueId(), ShopTexts.taxDestination());
        }
        int resolvedStock =
                ShopVisuals.stockIfLoaded(shop)
                        .orElseGet(
                                () -> {
                                    Integer captured = postReserveStock.get(shop.shopId());
                                    if (captured != null) {
                                        return captured;
                                    }
                                    return Math.max(0, shop.cachedStock() - qty);
                                });
        ShopVisuals.recordStock(shop.shopId(), resolvedStock);
        if (store != null) {
            store.updateCachedStock(shop.shopId(), resolvedStock, true);
        }
        repaintSign(shop);
        if (plugin != null) {
            plugin.notifier().checkAfterTrade(shop);
        }
        OptionalLong oracleUnitMinor = pricing.liveOracleQuoteMinor(shop.template());
        Optional<SignTradeLogDecision.Row> logged =
                SignTradeLogDecision.afterCapture(
                        true,
                        direction,
                        ShopPricing.targetId(shop.template()),
                        qty,
                        price,
                        shop.pricingMode(),
                        oracleUnitMinor);
        if (plugin != null) {
            logged.ifPresent(row -> ItemTradeLogHook.record(plugin, row));
        }
        recordSaleLedger(actor, shop, shopSellsItem, item, qty, price, tax);
    }

    private void recordSaleLedger(
            Player actor,
            ShopRecord shop,
            boolean shopSellsItem,
            String itemNameJa,
            int quantity,
            long price,
            long tax) {
        if (salesLedger == null || actor == null || shop == null) {
            return;
        }
        try {
            Player owner = Bukkit.getServer() == null ? null : Bukkit.getPlayer(shop.ownerId());
            boolean online = owner != null && owner.isOnline();
            String actorName =
                    actor.getName() != null ? actor.getName() : actor.getUniqueId().toString();
            String material = shop.template() != null ? shop.template().getType().name() : "AIR";
            ShopMode mode = shopSellsItem ? ShopMode.SELL : ShopMode.BUY;
            long netMinor = Math.max(0L, price - tax);
            salesLedger.record(
                    new ShopSalesLedger.SaleRecord(
                            UUID.randomUUID().toString(),
                            shop.shopId(),
                            shop.ownerId(),
                            shop.ownerName(),
                            actor.getUniqueId(),
                            actorName,
                            mode,
                            material,
                            itemNameJa,
                            Math.max(1, quantity),
                            price,
                            tax,
                            netMinor,
                            System.currentTimeMillis(),
                            !online));
        } catch (RuntimeException ex) {
            logger().log(
                    Level.WARNING,
                    "sign-shop sales ledger record failed shop=" + shop.shopId(),
                    ex);
        }
    }

    private void tellOwner(ShopRecord shop, UUID actorId, String message) {
        if (shop.ownerId().equals(actorId) || Bukkit.getServer() == null) {
            return;
        }
        Player owner = Bukkit.getPlayer(shop.ownerId());
        if (owner != null && owner.isOnline()) {
            owner.sendMessage(message);
        }
    }

    private boolean payerCanCover(
            Player actor,
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            long price,
            String shortfall) {
        CurrencyService.BalanceResult result =
                currency.getBalance(
                        new CurrencyService.BalanceRequest(
                                new PlayerId(payer.toString()), currencyId, ctx));
        if (result.errorCode() != FuguErrorCode.OK || result.balance().isEmpty()) {
            actor.sendMessage("残高を確認できません");
            return false;
        }
        if (result.balance().get().amountMinor() < price) {
            actor.sendMessage(shortfall);
            return false;
        }
        return true;
    }

    private void reportHoldFailure(
            Player actor, CurrencyService.PostingResult result, boolean shopSellsItem) {
        FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
        if (code == FuguErrorCode.VALIDATION_FAILED) {
            actor.sendMessage(shopSellsItem ? "残高が足りません" : "店主の残高が足りません");
        } else {
            actor.sendMessage((shopSellsItem ? "購入できません: " : "買取できません: ") + code.name());
        }
    }

    private void refundTax(
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            String idem,
            long treasuryPaid,
            long burned) {
        if (treasuryPaid > 0L && !payer.equals(treasuryId)) {
            currency.transferAsync(
                            new CurrencyService.TransferRequest(
                                    new IdempotencyKey(idem + "-refund-treasury"),
                                    new PlayerId(treasuryId.toString()),
                                    new PlayerId(payer.toString()),
                                    Money.ofMinor(currencyId, treasuryPaid),
                                    ctx,
                                    TAX_REFUND_REASON))
                    .whenComplete(
                            (res, err) -> {
                                if (err != null
                                        || res == null
                                        || res.errorCode() != FuguErrorCode.OK) {
                                    logger().warning(
                                            "sign-shop treasury refund failed payer="
                                                    + payer
                                                    + " minor="
                                                    + treasuryPaid);
                                }
                            });
        }
        if (burned > 0L) {
            currency.postSourceRewardAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem + "-refund-burn"),
                                    new PlayerId(payer.toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, burned),
                                    ctx,
                                    TAX_REFUND_REASON))
                    .whenComplete(
                            (res, err) -> {
                                if (err != null
                                        || res == null
                                        || res.errorCode() != FuguErrorCode.OK) {
                                    logger().warning(
                                            "sign-shop burn refund failed payer="
                                                    + payer
                                                    + " minor="
                                                    + burned);
                                }
                            });
        }
    }

    private ShopTax.RouteResult logTreasury(
            ShopTax.RouteResult routed, long treasuryShare, UUID shopId) {
        if (routed != null && routed.treasuryFellBack()) {
            if (routed.treasuryStuck()) {
                logger().warning(
                        "sign-shop treasury leg failed; share left in escrow minor="
                                + treasuryShare
                                + " shop="
                                + shopId);
            } else if (routed.ok()) {
                logger().warning(
                        "sign-shop treasury leg failed; burning minor="
                                + treasuryShare
                                + " shop="
                                + shopId);
            } else {
                logger().warning(
                        "sign-shop treasury fallback burn failed minor="
                                + treasuryShare
                                + " shop="
                                + shopId);
            }
        }
        return routed;
    }

    private CompletableFuture<ShopTax.TreasuryAttempt> payTreasury(
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            String keyBase,
            long minor,
            AtomicReference<String> stuckTreasuryOp) {
        if (minor <= 0 || payer.equals(treasuryId)) {
            return CompletableFuture.completedFuture(ShopTax.TreasuryAttempt.FAILED_SAFE);
        }
        return currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(keyBase + "-hold"),
                                new PlayerId(payer.toString()),
                                new PlayerId(treasuryId.toString()),
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                TAX_REASON,
                                Optional.empty()))
                .handle(
                        (hold, err) ->
                                err == null && okHold(hold) ? hold.operationId().orElse(null) : null)
                .thenCompose(
                        op -> {
                            if (op == null) {
                                return CompletableFuture.completedFuture(
                                        ShopTax.TreasuryAttempt.FAILED_SAFE);
                            }
                            return currency
                                    .captureHoldAsync(
                                            new CurrencyService.CaptureRequest(
                                                    new IdempotencyKey(keyBase + "-cap"), op, ctx))
                                    .handle(
                                            (cap, err) ->
                                                    err == null
                                                            && cap != null
                                                            && cap.errorCode() == FuguErrorCode.OK)
                                    .thenCompose(
                                            captured -> {
                                                if (Boolean.TRUE.equals(captured)) {
                                                    return CompletableFuture.completedFuture(
                                                            ShopTax.TreasuryAttempt.PAID);
                                                }
                                                return currency
                                                        .releaseHoldAsync(
                                                                new CurrencyService.ReleaseRequest(
                                                                        new IdempotencyKey(
                                                                                keyBase + "-rel"),
                                                                        op,
                                                                        ctx))
                                                        .handle(
                                                                (rel, err) -> {
                                                                    if (err == null
                                                                            && rel != null
                                                                            && rel.errorCode()
                                                                                    == FuguErrorCode
                                                                                            .OK) {
                                                                        return ShopTax
                                                                                .TreasuryAttempt
                                                                                .FAILED_SAFE;
                                                                    }
                                                                    if (stuckTreasuryOp != null) {
                                                                        stuckTreasuryOp.set(
                                                                                op.value());
                                                                    }
                                                                    return ShopTax.TreasuryAttempt
                                                                            .FAILED_HELD;
                                                                });
                                            });
                        });
    }

    private void releaseStuckTreasury(
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            String taxKeyBase,
            String stuckTreasuryHoldId) {
        if (stuckTreasuryHoldId == null || stuckTreasuryHoldId.isBlank()) {
            return;
        }
        String key =
                (taxKeyBase != null && !taxKeyBase.isBlank())
                        ? taxKeyBase + "-treasury-rel"
                        : "s6f-treasury-rel-" + stuckTreasuryHoldId;
        releaseWithKey(currency, ctx, new OperationId(stuckTreasuryHoldId), payer, key);
    }

    private CompletableFuture<Boolean> sink(
            CurrencyService currency, ControlContext ctx, UUID payer, long minor, String idem) {
        if (minor <= 0) {
            return CompletableFuture.completedFuture(true);
        }
        return currency
                .postSinkChargeAsync(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(payer.toString()),
                                UNUSED_SINK,
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                TAX_REASON))
                .handle(
                        (res, err) ->
                                err == null && res != null && res.errorCode() == FuguErrorCode.OK);
    }

    private String fmt(long minor) {
        return ShopPriceParser.formatMinor(minor, pricing.scale());
    }

    private static UUID treasuryUuid(JavaPlugin plugin) {
        String raw =
                plugin.getConfig().getString("treasury-player-uuid", ShopTax.DEFAULT_TREASURY_UUID);
        try {
            return UUID.fromString(raw == null ? ShopTax.DEFAULT_TREASURY_UUID : raw.trim());
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("bad treasury-player-uuid; using default");
            return UUID.fromString(ShopTax.DEFAULT_TREASURY_UUID);
        }
    }

    private void repaintSign(ShopRecord shop) {
        if (plugin != null) {
            plugin.repaintSign(shop);
        }
    }

    record Reserved(ItemStack item, List<ItemStack> items, boolean fromChest) {
        Reserved(ItemStack item, boolean fromChest) {
            this(item, item == null ? List.of() : List.of(item), fromChest);
        }

        static Reserved of(List<ItemStack> items, boolean fromChest) {
            List<ItemStack> copy = items == null ? List.of() : List.copyOf(items);
            return new Reserved(copy.isEmpty() ? null : copy.get(0), copy, fromChest);
        }

        int quantity() {
            return items != null && !items.isEmpty() ? items.size() : (item != null ? 1 : 0);
        }
    }

    private static boolean okHold(CurrencyService.PostingResult result) {
        return result != null
                && result.errorCode() == FuguErrorCode.OK
                && result.operationId().isPresent()
                && result.status().orElse(null) == OperationStatus.HELD;
    }

    private void releaseBoth(
            CurrencyService currency,
            ControlContext ctx,
            OperationId netHoldId,
            OperationId taxHoldId,
            UUID party) {
        if (netHoldId != null) {
            release(currency, ctx, netHoldId, party);
        }
        if (taxHoldId != null) {
            release(currency, ctx, taxHoldId, party);
        }
    }

    private void release(
            CurrencyService currency, ControlContext ctx, OperationId holdId, UUID party) {
        releaseWithKey(currency, ctx, holdId, party, "s6f-rel-" + holdId.value());
    }

    private void releaseWithKey(
            CurrencyService currency,
            ControlContext ctx,
            OperationId holdId,
            UUID party,
            String key) {
        if (holdId == null) {
            return;
        }
        currency
                .releaseHoldAsync(
                        new CurrencyService.ReleaseRequest(new IdempotencyKey(key), holdId, ctx))
                .whenComplete(
                        (res, err) -> {
                            if (err != null || res == null || res.errorCode() != FuguErrorCode.OK) {
                                logger().warning(
                                        "release failed hold="
                                                + holdId
                                                + " party="
                                                + party
                                                + " err="
                                                + (err != null ? err : res));
                            }
                        });
    }

    void releaseLocks(UUID actorId, UUID shopId) {
        TradeOpts opts = shopId != null ? activeTradeOpts.remove(shopId) : null;
        if (actorId != null) {
            inFlight.remove(actorId);
        }
        if (shopId != null) {
            shopInFlight.remove(shopId);
            postReserveStock.remove(shopId);
        }
        if (opts != null && opts.onSettled() != null) {
            try {
                opts.onSettled().run();
            } catch (RuntimeException ex) {
                logger().log(Level.FINE, "sign-shop onSettled callback failed", ex);
            }
        }
    }

    boolean isPlayerInFlight(UUID actorId) {
        return actorId != null && Boolean.TRUE.equals(inFlight.get(actorId));
    }

    boolean isShopInFlight(UUID shopId) {
        return shopId != null && shopInFlight.contains(shopId);
    }

    boolean beginPricedTradeForTest(
            Player actor,
            ShopRecord shop,
            CurrencyService currency,
            ControlContext ctx,
            long now,
            boolean shopSellsItem) {
        UUID actorId = actor.getUniqueId();
        UUID shopId = shop.shopId();
        if (inFlight.putIfAbsent(actorId, Boolean.TRUE) != null) {
            return false;
        }
        if (!shopInFlight.add(shopId)) {
            inFlight.remove(actorId);
            return false;
        }
        boolean handed = false;
        try {
            handed = beginPricedTrade(actor, shop, currency, ctx, now, shopSellsItem);
            return handed;
        } finally {
            if (!handed) {
                releaseLocks(actorId, shopId);
            }
        }
    }

    void collectTaxThenCaptureForTest(
            Player actor,
            ShopRecord shop,
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            long price,
            long tax,
            boolean shopSellsItem,
            OperationId netHoldId,
            OperationId taxHoldId,
            String idem,
            SettlementGuard guard) {
        UUID actorId = actor.getUniqueId();
        UUID shopId = shop.shopId();
        if (inFlight.putIfAbsent(actorId, Boolean.TRUE) != null || !shopInFlight.add(shopId)) {
            releaseLocks(actorId, shopId);
            return;
        }
        collectTaxThenCapture(
                actor,
                shop,
                currency,
                ctx,
                payer,
                price,
                tax,
                shopSellsItem,
                new Reserved(null, false),
                netHoldId,
                taxHoldId,
                idem,
                guard);
    }

    private void scheduleMain(Runnable task, UUID actorId, UUID shopId) {
        if (plugin != null && !plugin.isEnabled()) {
            releaseLocks(actorId, shopId);
            return;
        }
        try {
            mainExecutor.execute(task);
        } catch (RuntimeException ex) {
            logger().log(Level.SEVERE, "sign-shop failed to schedule main task", ex);
            releaseLocks(actorId, shopId);
        }
    }

    private Logger logger() {
        return logger != null ? logger : Logger.getLogger(ShopPurchaseService.class.getName());
    }

    private static Location chestLocationOrNull(ShopRecord shop) {
        return shop == null ? null : shop.chestLocation();
    }

    private static Block resolveChest(ShopRecord shop) {
        var loc = shop == null ? null : shop.chestLocation();
        if (loc == null || loc.getWorld() == null) {
            return null;
        }
        int cx = loc.getBlockX() >> 4;
        int cz = loc.getBlockZ() >> 4;
        if (!loc.getWorld().isChunkLoaded(cx, cz)) {
            // Main-thread safe load for existing shop chunk during remote /menu purchase (never generate).
            if (!loc.getWorld().loadChunk(cx, cz, false)) {
                return null;
            }
        }
        return loc.getBlock();
    }
}
