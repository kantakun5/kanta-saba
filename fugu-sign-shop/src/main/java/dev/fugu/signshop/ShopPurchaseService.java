package dev.fugu.signshop;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.contracts.trade.SettlementGuard;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.TileState;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

public final class ShopPurchaseService {
    static final NamespacedKey DELIVERED_TOKENS_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_sign_shop:delivered_tokens"));
    static final int MAX_PDC_TOKENS = 256;
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private static final String TAX_REASON = "sign_shop_tax";

    record Reserved(ItemStack item, boolean fromChest) {}

    enum ChestDeliveryStatus {
        DELIVERED,
        ALREADY_DELIVERED,
        CHEST_FULL,
        CHEST_UNLOADED,
        CHEST_BROKEN,
        FAILED
    }

    enum DeliveryResult {
        DELIVERED,
        DEFERRED,
        FAILED
    }

    interface ItemExchange {
        boolean canStart(Player actor, ShopRecord shop, boolean shopSellsItem);

        Reserved reserve(Player actor, ShopRecord shop, boolean shopSellsItem);

        ChestDeliveryStatus deliverToChest(ShopRecord shop, String deliveryToken, ItemStack item);

        void returnReserved(Player actorOrNull, ShopRecord shop, Reserved reserved);
    }

    private final SignShopPlugin plugin;
    private final Logger logger;
    private final ShopStore store;
    private final ShopPendingSettlementStore pendingSettlements;
    private final CurrencyId currencyId;
    private final long debounceMs;
    private final ShopPricing pricing;
    private final int taxPercent;
    private final int treasurySharePercent;
    private final UUID treasuryId;
    private final Executor mainExecutor;
    private final Supplier<Optional<CurrencyService>> currencySupplier;
    private final Supplier<Optional<ControlContext>> contextSupplier;
    private final Function<UUID, Player> playerLookup;
    private final ItemExchange exchange;
    private record StagedChest(String worldName, long epoch) {}

    private final Map<String, Long> lastClickMs = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();
    private final Set<String> retryingSettlements = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, AtomicLong> worldSaveEpochs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, StagedChest> stagedChests = new ConcurrentHashMap<>();

    public ShopPurchaseService(
            SignShopPlugin plugin,
            ShopStore store,
            CurrencyId currencyId,
            long debounceMs,
            ShopPricing pricing) {
        this(
                plugin,
                plugin.getLogger(),
                store,
                new ShopPendingSettlementStore(plugin.getDataFolder(), plugin.getLogger()),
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
                task -> {
                    if (plugin.isEnabled()) {
                        Bukkit.getScheduler().runTask(plugin, task);
                    }
                },
                () -> {
                    RegisteredServiceProvider<CurrencyService> rsp =
                            Bukkit.getServicesManager().getRegistration(CurrencyService.class);
                    return rsp == null ? Optional.empty() : Optional.of(rsp.getProvider());
                },
                () -> {
                    RegisteredServiceProvider<ControlPlaneService> rsp =
                            Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
                    if (rsp == null) {
                        return Optional.empty();
                    }
                    ControlPlaneService.StatusResult status = rsp.getProvider().status();
                    if (status.errorCode() != FuguErrorCode.OK
                            || status.localState() != CoreLocalState.ACTIVE
                            || status.adoptedContext().isEmpty()) {
                        return Optional.empty();
                    }
                    return status.adoptedContext();
                },
                Bukkit::getPlayer,
                null);
    }

    ShopPurchaseService(
            SignShopPlugin plugin,
            Logger logger,
            ShopStore store,
            ShopPendingSettlementStore pendingSettlements,
            CurrencyId currencyId,
            long debounceMs,
            ShopPricing pricing,
            int taxPercent,
            int treasurySharePercent,
            UUID treasuryId,
            Executor mainExecutor,
            Supplier<Optional<CurrencyService>> currencySupplier,
            Supplier<Optional<ControlContext>> contextSupplier,
            Function<UUID, Player> playerLookup,
            ItemExchange exchange) {
        this.plugin = plugin;
        this.logger = logger;
        this.store = store;
        this.pendingSettlements = pendingSettlements;
        this.currencyId = currencyId;
        this.debounceMs = debounceMs;
        this.pricing = pricing;
        this.taxPercent = ShopTax.clampPercent(taxPercent);
        this.treasurySharePercent = ShopTax.clampPercent(treasurySharePercent);
        this.treasuryId = treasuryId;
        this.mainExecutor = mainExecutor;
        this.currencySupplier = currencySupplier;
        this.contextSupplier = contextSupplier;
        this.playerLookup = playerLookup;
        this.exchange = exchange != null ? exchange : new DefaultItemExchange();
    }

    ShopPendingSettlementStore pendingSettlements() {
        return pendingSettlements;
    }

    long currentWorldSaveEpoch(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return 0L;
        }
        AtomicLong counter = worldSaveEpochs.get(worldName);
        return counter == null ? 0L : counter.get();
    }

    public void onWorldSaved(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return;
        }
        long newEpoch =
                worldSaveEpochs.computeIfAbsent(worldName, ignored -> new AtomicLong()).incrementAndGet();
        if (stagedChests.isEmpty()) {
            return;
        }
        boolean anyReady = false;
        for (StagedChest staged : stagedChests.values()) {
            if (worldName.equals(staged.worldName()) && newEpoch > staged.epoch()) {
                anyReady = true;
                break;
            }
        }
        if (!anyReady) {
            return;
        }
        for (ShopPendingSettlementStore.PendingSettlement s : pendingSettlements.all()) {
            StagedChest staged = stagedChests.get(s.id());
            if (staged == null || !worldName.equals(staged.worldName()) || newEpoch <= staged.epoch()) {
                continue;
            }
            if (!retryingSettlements.add(s.id())) {
                continue;
            }
            ShopRecord shop = store.byId(s.shopId()).orElse(null);
            Player actor = playerLookup.apply(s.actorId());
            if (taxesReady(s)) {
                try {
                    finalizeAfterTaxesPaid(s, shop, actor, null, false);
                } finally {
                    retryingSettlements.remove(s.id());
                }
            } else {
                Optional<CurrencyService> currencyOpt = currencySupplier.get();
                Optional<ControlContext> ctxOpt = contextSupplier.get();
                if (currencyOpt.isEmpty() || ctxOpt.isEmpty()) {
                    retryingSettlements.remove(s.id());
                    continue;
                }
                completeSettlement(s, shop, actor, null, currencyOpt.get(), ctxOpt.get(), false)
                        .whenComplete((ignored, err) -> retryingSettlements.remove(s.id()));
            }
        }
    }

    public void flushStagedChestWorld(String worldName) {
        flushStagedChestWorld(
                worldName, name -> Bukkit.getServer() != null ? Bukkit.getWorld(name) : null);
    }

    void flushStagedChestWorld(String worldName, Function<String, World> worldLookup) {
        if (worldName == null || worldName.isBlank()) {
            return;
        }
        World world = worldLookup == null ? null : worldLookup.apply(worldName);
        if (world == null) {
            logger.warning(
                    "sign-shop cannot flush staged chest world because world is unavailable; "
                            + "keeping pending world="
                            + worldName);
            return;
        }
        try {
            world.save();
        } catch (RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "sign-shop world.save() failed during chest flush; keeping pending world="
                            + worldName,
                    ex);
            return;
        }
        onWorldSaved(worldName);
    }

    public void flushPendingChestWorldsOnShutdown() {
        Set<String> worlds = new LinkedHashSet<>();
        for (StagedChest staged : stagedChests.values()) {
            if (staged.worldName() != null && !staged.worldName().isBlank()) {
                worlds.add(staged.worldName());
            }
        }
        for (ShopPendingSettlementStore.PendingSettlement s : pendingSettlements.all()) {
            if (!s.shopSellsItem() && !s.itemDelivered() && s.chestWorldName() != null) {
                worlds.add(s.chestWorldName());
            }
        }
        for (String worldName : worlds) {
            flushStagedChestWorld(worldName);
        }
    }

    public void processPendingSettlements() {
        processPendingSettlementsFor(null);
    }

    public void processPendingSettlementsFor(Player joinedOrNull) {
        if (pendingSettlements.isEmpty()) {
            return;
        }
        Optional<CurrencyService> currencyOpt = currencySupplier.get();
        Optional<ControlContext> ctxOpt = contextSupplier.get();
        if (currencyOpt.isEmpty() || ctxOpt.isEmpty()) {
            return;
        }
        CurrencyService currency = currencyOpt.get();
        ControlContext ctx = ctxOpt.get();
        UUID joinedId = joinedOrNull == null ? null : joinedOrNull.getUniqueId();
        for (ShopPendingSettlementStore.PendingSettlement s : pendingSettlements.all()) {
            if (joinedId != null
                    && !joinedId.equals(s.actorId())
                    && !joinedId.equals(s.payerId())
                    && !joinedId.equals(s.payeeId())) {
                continue;
            }
            if (!retryingSettlements.add(s.id())) {
                continue;
            }
            ShopRecord shop = store.byId(s.shopId()).orElse(null);
            Player actor =
                    joinedOrNull != null && joinedId.equals(s.actorId())
                            ? joinedOrNull
                            : playerLookup.apply(s.actorId());
            Player owner =
                    joinedOrNull != null && !joinedId.equals(s.actorId())
                            ? joinedOrNull
                            : null;
            completeSettlement(s, shop, actor, owner, currency, ctx, false)
                    .whenComplete((ignored, err) -> retryingSettlements.remove(s.id()));
        }
    }

    public void tryTrade(Player player, ShopRecord shop) {
        if (player.getUniqueId().equals(shop.ownerId())) {
            player.sendMessage("自分の店では取引できません");
            return;
        }
        String debounceKey = player.getUniqueId() + "|" + shop.shopId();
        long now = System.currentTimeMillis();
        Long prev = lastClickMs.put(debounceKey, now);
        if (prev != null && now - prev < debounceMs) {
            return;
        }
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("取引処理中です…");
            return;
        }
        try {
            Optional<CurrencyService> currencyOpt = currencySupplier.get();
            Optional<ControlContext> ctxOpt = contextSupplier.get();
            if (currencyOpt.isEmpty() || ctxOpt.isEmpty()) {
                inFlight.remove(player.getUniqueId());
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            boolean shopSellsItem = shop.mode() != ShopMode.BUY;
            if (!exchange.canStart(player, shop, shopSellsItem)) {
                inFlight.remove(player.getUniqueId());
                return;
            }
            beginPricedTrade(player, shop, currencyOpt.get(), ctxOpt.get(), now, shopSellsItem);
        } catch (RuntimeException ex) {
            inFlight.remove(player.getUniqueId());
            throw ex;
        }
    }

    private void beginPricedTrade(
            Player actor,
            ShopRecord shop,
            CurrencyService currency,
            ControlContext ctx,
            long now,
            boolean shopSellsItem) {
        ShopPricing.Quote quote = pricing.quoteFor(shop);
        long price = quote.amountMinor();
        if (price <= 0) {
            inFlight.remove(actor.getUniqueId());
            actor.sendMessage("価格が不正です");
            return;
        }
        long tax = ShopTax.taxMinor(price, taxPercent);
        UUID payer = shopSellsItem ? actor.getUniqueId() : shop.ownerId();
        UUID payee = shopSellsItem ? shop.ownerId() : actor.getUniqueId();
        String shortfall = shopSellsItem ? "残高が足りません" : "店主の残高が足りません";
        if (!payerCanCover(actor, currency, ctx, payer, price, shortfall)) {
            return;
        }
        ItemStack template = shop.template();
        String idem =
                (shopSellsItem ? "s6f-sell-" : "s6f-kaitori-")
                        + shop.shopId()
                        + "-"
                        + actor.getUniqueId()
                        + "-"
                        + now;
        String reason = shopSellsItem ? "sign_shop_sell" : "sign_shop_buy";
        actor.sendMessage(
                (shopSellsItem ? "購入中… " : "買取中… ")
                        + ItemNames.japanese(template)
                        + " ×1 @ "
                        + pricing.format(quote)
                        + " ("
                        + quote.source()
                        + ")");
        // Single full-price hold up front prevents tax evasion by balance shortfall (BUG-018).
        currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(payer.toString()),
                                new PlayerId(payee.toString()),
                                Money.ofMinor(currencyId, price),
                                ctx,
                                reason,
                                Optional.of(
                                        shop.shopId()
                                                + ":"
                                                + quote.source()
                                                + ":"
                                                + quote.oracleVersion())))
                .whenComplete(
                        (result, error) ->
                                mainExecutor.execute(
                                        () ->
                                                afterFullHeld(
                                                        actor,
                                                        shop,
                                                        currency,
                                                        ctx,
                                                        payer,
                                                        payee,
                                                        price,
                                                        tax,
                                                        result,
                                                        error,
                                                        idem,
                                                        shopSellsItem,
                                                        now)));
    }

    private void afterFullHeld(
            Player actor,
            ShopRecord shop,
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            UUID payee,
            long price,
            long tax,
            CurrencyService.PostingResult result,
            Throwable error,
            String idem,
            boolean shopSellsItem,
            long now) {
        boolean handed = false;
        try {
            if (!actor.isOnline()) {
                if (okHold(result)) {
                    release(currency, ctx, result.operationId().get(), payer);
                }
                return;
            }
            if (error != null) {
                logger.log(Level.WARNING, "sign-shop hold failed", error);
                actor.sendMessage("決済エラー（hold）");
                return;
            }
            if (!okHold(result)) {
                FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                if (code == FuguErrorCode.VALIDATION_FAILED) {
                    actor.sendMessage(shopSellsItem ? "残高が足りません" : "店主の残高が足りません");
                } else {
                    actor.sendMessage((shopSellsItem ? "購入できません: " : "買取できません: ") + code.name());
                }
                return;
            }
            OperationId holdId = result.operationId().get();

            SettlementGuard guard = new SettlementGuard();
            Reserved reserved = exchange.reserve(actor, shop, shopSellsItem);
            if (reserved == null) {
                release(currency, ctx, holdId, payer);
                return;
            }
            guard.reserved();

            String itemB64;
            try {
                itemB64 = pendingSettlements.encodeItem(reserved.item());
                if (itemB64 == null || itemB64.isBlank()) {
                    throw new IllegalStateException("blank encoded item");
                }
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "sign-shop item encode failed", ex);
                guard.compensated();
                exchange.returnReserved(actor, shop, reserved);
                release(currency, ctx, holdId, payer);
                actor.sendMessage("決済エラー（商品保存）");
                return;
            }
            ShopTax.Shares shares = ShopTax.Shares.of(tax, treasurySharePercent);
            long net = price - tax;
            ShopPendingSettlementStore.PendingSettlement settlement =
                    new ShopPendingSettlementStore.PendingSettlement(
                            idem,
                            shop.shopId(),
                            actor.getUniqueId(),
                            payer,
                            payee,
                            shopSellsItem,
                            price,
                            tax,
                            net,
                            shares.treasuryMinor(),
                            shares.burnMinor(),
                            holdId.value(),
                            null,
                            false,
                            shares.burnMinor() <= 0,
                            shares.treasuryMinor() <= 0,
                            false,
                            false,
                            itemB64,
                            now);
            if (!pendingSettlements.put(settlement)) {
                guard.compensated();
                exchange.returnReserved(actor, shop, reserved);
                release(currency, ctx, holdId, payer);
                actor.sendMessage("決済状態の保存に失敗したため中止しました");
                return;
            }
            handed = true;
            capture(
                    currency,
                    ctx,
                    holdId,
                    actor,
                    shop,
                    payer,
                    reserved,
                    settlement,
                    guard);
        } finally {
            if (!handed) {
                inFlight.remove(actor.getUniqueId());
            }
        }
    }

    private void capture(
            CurrencyService currency,
            ControlContext ctx,
            OperationId holdId,
            Player actor,
            ShopRecord shop,
            UUID payer,
            Reserved reserved,
            ShopPendingSettlementStore.PendingSettlement settlement,
            SettlementGuard guard) {
        String capKey = "s6f-cap-" + holdId.value();
        currency
                .captureHoldAsync(new CurrencyService.CaptureRequest(new IdempotencyKey(capKey), holdId, ctx))
                .whenComplete(
                        (cap, capErr) ->
                                mainExecutor.execute(
                                        () -> {
                                            boolean captureOk =
                                                    capErr == null
                                                            && cap != null
                                                            && cap.errorCode() == FuguErrorCode.OK;
                                            if (!captureOk) {
                                                logger.warning(
                                                        "capture failed hold="
                                                                + holdId
                                                                + " err="
                                                                + (capErr != null ? capErr : cap));
                                                guard.compensated();
                                                exchange.returnReserved(actor, shop, reserved);
                                                release(currency, ctx, holdId, payer);
                                                pendingSettlements.remove(settlement.id());
                                                if (actor.isOnline()) {
                                                    actor.sendMessage(
                                                            "決済に失敗しました。アイテムと代金は戻しました");
                                                }
                                                inFlight.remove(actor.getUniqueId());
                                                return;
                                            }
                                            guard.captured();
                                            settlement.setCaptured(true);
                                            pendingSettlements.save(settlement);
                                            completeSettlement(settlement, shop, actor, null, currency, ctx, true)
                                                    .whenComplete(
                                                            (done, err) ->
                                                                    mainExecutor.execute(
                                                                            () -> inFlight.remove(actor.getUniqueId())));
                                        }));
    }

    private static boolean taxesReady(ShopPendingSettlementStore.PendingSettlement s) {
        return s.captured()
                && (s.burnMinor() <= 0 || s.burnDone())
                && (s.treasuryMinor() <= 0 || s.treasuryDone());
    }

    private CompletableFuture<Boolean> completeSettlement(
            ShopPendingSettlementStore.PendingSettlement s,
            ShopRecord shop,
            Player actorOrNull,
            Player ownerOrNull,
            CurrencyService currency,
            ControlContext ctx,
            boolean interactive) {
        if (taxesReady(s)) {
            return CompletableFuture.completedFuture(
                    finalizeAfterTaxesPaid(s, shop, actorOrNull, ownerOrNull, interactive));
        }
        CompletableFuture<Boolean> ready;
        if (s.captured()) {
            ready = CompletableFuture.completedFuture(true);
        } else {
            OperationId holdId = new OperationId(s.holdId());
            ready =
                    currency
                            .captureHoldAsync(
                                    new CurrencyService.CaptureRequest(
                                            new IdempotencyKey("s6f-cap-" + s.holdId()), holdId, ctx))
                            .handle((cap, err) -> Pair.of(cap, err))
                            .thenApplyAsync(
                                    pair -> {
                                        CurrencyService.PostingResult cap = pair.first();
                                        Throwable err = pair.second();
                                        if (err == null && cap != null && cap.errorCode() == FuguErrorCode.OK) {
                                            s.setCaptured(true);
                                            pendingSettlements.save(s);
                                            return true;
                                        }
                                        FuguErrorCode code = cap == null ? null : cap.errorCode();
                                        if (code == FuguErrorCode.NOT_FOUND || code == FuguErrorCode.VALIDATION_FAILED) {
                                            Reserved reserved = decodeReserved(s);
                                            if (reserved != null) {
                                                exchange.returnReserved(actorOrNull, shop, reserved);
                                            }
                                            pendingSettlements.remove(s.id());
                                        }
                                        return false;
                                    },
                                    mainExecutor);
        }

        String keyBase = "s6f-tax-" + s.holdId();
        return ready
                .thenCompose(
                        captured -> {
                            if (!Boolean.TRUE.equals(captured)) {
                                return CompletableFuture.completedFuture(false);
                            }
                            if (s.burnMinor() <= 0 || s.burnDone()) {
                                return CompletableFuture.completedFuture(true);
                            }
                            return sink(currency, ctx, s.payeeId(), s.burnMinor(), keyBase + "-burn")
                                    .thenApplyAsync(
                                            burnOk -> {
                                                if (!Boolean.TRUE.equals(burnOk)) {
                                                    return false;
                                                }
                                                s.setBurnDone(true);
                                                pendingSettlements.save(s);
                                                return true;
                                            },
                                            mainExecutor);
                        })
                .thenCompose(
                        burnOk -> {
                            if (!Boolean.TRUE.equals(burnOk)) {
                                return CompletableFuture.completedFuture(false);
                            }
                            if (s.treasuryMinor() <= 0 || s.treasuryDone()) {
                                return CompletableFuture.completedFuture(true);
                            }
                            return settleTreasuryLeg(s, currency, ctx, keyBase);
                        })
                .thenApplyAsync(
                        allPaid -> {
                            if (!Boolean.TRUE.equals(allPaid)) {
                                if (interactive && actorOrNull != null && actorOrNull.isOnline()) {
                                    actorOrNull.sendMessage("税精算の再試行待ちです。完了後に商品をお届けします");
                                }
                                logger.warning(
                                        "sign-shop tax legs incomplete; deferred to pending retry id="
                                                + s.id()
                                                + " shop="
                                                + s.shopId());
                                return false;
                            }
                            return finalizeAfterTaxesPaid(s, shop, actorOrNull, ownerOrNull, interactive);
                        },
                        mainExecutor);
    }

    private boolean finalizeAfterTaxesPaid(
            ShopPendingSettlementStore.PendingSettlement s,
            ShopRecord shop,
            Player actorOrNull,
            Player ownerOrNull,
            boolean interactive) {
        if (!s.itemDelivered()) {
            Reserved reserved = decodeReserved(s);
            if (reserved == null) {
                logger.severe(
                        "sign-shop cannot decode reserved item; keeping pending id="
                                + s.id()
                                + " shop="
                                + s.shopId());
                return false;
            }
            DeliveryResult delivery =
                    deliverSettlementItem(s, shop, actorOrNull, ownerOrNull, reserved, interactive);
            if (delivery != DeliveryResult.DELIVERED) {
                if (delivery == DeliveryResult.DEFERRED
                        && interactive
                        && actorOrNull != null
                        && actorOrNull.isOnline()
                        && s.shopSellsItem()) {
                    actorOrNull.sendMessage("商品を受け取れませんでした。空きを作って再ログインすると自動交付されます");
                }
                return false;
            }
            s.setItemDelivered(true);
            if (!pendingSettlements.save(s)) {
                s.setItemDelivered(false);
                logger.warning(
                        "sign-shop failed to persist itemDelivered=true; keeping pending id="
                                + s.id());
                return false;
            }
        }
        if (!pendingSettlements.remove(s.id())) {
            logger.warning(
                    "sign-shop failed to remove completed settlement; will retry cleanup id="
                            + s.id());
            return false;
        }
        stagedChests.remove(s.id());
        finish(actorOrNull, s.actorId(), shop, s.shopSellsItem(), s.priceMinor(), s.taxMinor());
        return true;
    }

    private DeliveryResult deliverSettlementItem(
            ShopPendingSettlementStore.PendingSettlement s,
            ShopRecord shop,
            Player actorOrNull,
            Player ownerOrNull,
            Reserved reserved,
            boolean interactive) {
        String token = "signshop:" + s.holdId();
        if (s.shopSellsItem()) {
            return deliverToPlayerWithToken(actorOrNull, s.actorId(), token, reserved.item(), interactive);
        }
        StagedChest staged = stagedChests.get(s.id());
        if (staged != null) {
            if (currentWorldSaveEpoch(staged.worldName()) > staged.epoch()) {
                return DeliveryResult.DELIVERED;
            }
            return DeliveryResult.DEFERRED;
        }
        ChestDeliveryStatus chestStatus = exchange.deliverToChest(shop, token, reserved.item());
        if (chestStatus == ChestDeliveryStatus.ALREADY_DELIVERED) {
            return DeliveryResult.DELIVERED;
        }
        if (chestStatus == ChestDeliveryStatus.DELIVERED) {
            String worldName = shop != null ? shop.worldName() : null;
            if (worldName == null || worldName.isBlank()) {
                return DeliveryResult.DEFERRED;
            }
            long stagedEpoch = currentWorldSaveEpoch(worldName);
            stagedChests.put(s.id(), new StagedChest(worldName, stagedEpoch));
            String prevWorld = s.chestWorldName();
            long prevEpoch = s.chestStagedEpoch();
            s.setChestWorldName(worldName);
            s.setChestStagedEpoch(stagedEpoch);
            if (!pendingSettlements.save(s)) {
                s.setChestWorldName(prevWorld);
                s.setChestStagedEpoch(prevEpoch);
            }
            return DeliveryResult.DEFERRED;
        }
        if (chestStatus == ChestDeliveryStatus.CHEST_FULL
                || chestStatus == ChestDeliveryStatus.CHEST_BROKEN) {
            UUID ownerId = shop != null ? shop.ownerId() : s.payerId();
            return deliverToPlayerWithToken(ownerOrNull, ownerId, token, reserved.item(), false);
        }
        return chestStatus == ChestDeliveryStatus.CHEST_UNLOADED
                ? DeliveryResult.DEFERRED
                : DeliveryResult.FAILED;
    }

    private DeliveryResult deliverToPlayerWithToken(
            Player targetOrNull,
            UUID targetId,
            String token,
            ItemStack item,
            boolean interactive) {
        if (targetId == null || item == null || item.getAmount() <= 0) {
            return DeliveryResult.FAILED;
        }
        Player target =
                targetOrNull != null && targetId.equals(targetOrNull.getUniqueId())
                        ? targetOrNull
                        : playerLookup.apply(targetId);
        if (target == null || !target.isOnline()) {
            return DeliveryResult.DEFERRED;
        }
        PersistentDataContainer pdc = target.getPersistentDataContainer();
        if (pdc == null) {
            logger.warning("sign-shop deliver skipped: player PDC unavailable uuid=" + targetId);
            return DeliveryResult.FAILED;
        }
        int origAmount = Math.max(1, item.getAmount());
        int priorDelivered = getDeliveredAmount(pdc, token);
        if (priorDelivered >= origAmount) {
            return savePlayerData(target) ? DeliveryResult.DELIVERED : DeliveryResult.FAILED;
        }
        int remaining = origAmount - priorDelivered;
        ItemStack toAdd = item.clone();
        toAdd.setAmount(remaining);
        PlayerInventory inv = target.getInventory();
        String prevPdcRaw = pdc.get(DELIVERED_TOKENS_KEY, PersistentDataType.STRING);
        ItemStack[] prevStorage = snapshotStorage(inv);
        Map<Integer, ItemStack> leftover = inv.addItem(toAdd);
        int leftoverAmount = sumAmounts(leftover);
        int addedNow = remaining - leftoverAmount;
        if (addedNow <= 0) {
            if (interactive) {
                target.sendMessage("インベントリがいっぱいのため、空きを作って再ログインすると受け取れます");
            }
            return DeliveryResult.DEFERRED;
        }
        int totalDelivered = priorDelivered + addedNow;
        recordDeliveredAmount(pdc, token, totalDelivered);
        if (!savePlayerData(target)) {
            restorePdcRaw(pdc, prevPdcRaw);
            restoreStorage(inv, prevStorage, toAdd, addedNow);
            return DeliveryResult.FAILED;
        }
        if (totalDelivered < origAmount) {
            if (interactive) {
                target.sendMessage("インベントリがいっぱいのため一部のみ受け取りました。残りは再ログイン時に受け取れます");
            }
            return DeliveryResult.DEFERRED;
        }
        return DeliveryResult.DELIVERED;
    }

    private static ItemStack[] snapshotStorage(PlayerInventory inv) {
        ItemStack[] contents = inv.getStorageContents();
        if (contents == null) {
            return null;
        }
        ItemStack[] copy = new ItemStack[contents.length];
        for (int i = 0; i < contents.length; i++) {
            copy[i] = contents[i] == null ? null : contents[i].clone();
        }
        return copy;
    }

    private static void restoreStorage(
            PlayerInventory inv, ItemStack[] prevStorage, ItemStack addedTemplate, int addedNow) {
        if (prevStorage != null) {
            inv.setStorageContents(prevStorage);
            return;
        }
        if (addedNow > 0) {
            ItemStack toRemove = addedTemplate.clone();
            toRemove.setAmount(addedNow);
            inv.removeItem(toRemove);
        }
    }

    private boolean savePlayerData(Player player) {
        try {
            player.saveData();
            return true;
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "sign-shop player.saveData failed uuid=" + player.getUniqueId(), ex);
            return false;
        }
    }

    private static int sumAmounts(Map<Integer, ItemStack> leftover) {
        if (leftover == null || leftover.isEmpty()) {
            return 0;
        }
        int sum = 0;
        for (ItemStack stack : leftover.values()) {
            if (stack != null && stack.getAmount() > 0 && (stack.getType() == null || !stack.getType().isAir())) {
                sum += stack.getAmount();
            }
        }
        return sum;
    }

    static int getDeliveredAmount(PersistentDataContainer pdc, String token) {
        if (pdc == null || token == null || token.isBlank()) {
            return 0;
        }
        String raw = pdc.get(DELIVERED_TOKENS_KEY, PersistentDataType.STRING);
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        for (String line : raw.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (token.equals(trimmed)) {
                return Integer.MAX_VALUE;
            }
            int eq = trimmed.lastIndexOf('=');
            if (eq > 0 && token.equals(trimmed.substring(0, eq))) {
                try {
                    return Math.max(0, Integer.parseInt(trimmed.substring(eq + 1)));
                } catch (NumberFormatException ignored) {
                    return 0;
                }
            }
        }
        return 0;
    }

    static void recordDeliveredAmount(PersistentDataContainer pdc, String token, int amount) {
        if (pdc == null || token == null || token.isBlank() || amount <= 0) {
            return;
        }
        LinkedHashMap<String, Integer> entries = new LinkedHashMap<>();
        String raw = pdc.get(DELIVERED_TOKENS_KEY, PersistentDataType.STRING);
        if (raw != null && !raw.isBlank()) {
            for (String line : raw.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                int eq = trimmed.lastIndexOf('=');
                if (eq > 0) {
                    try {
                        entries.put(trimmed.substring(0, eq), Math.max(1, Integer.parseInt(trimmed.substring(eq + 1))));
                    } catch (NumberFormatException ignored) {
                        // skip malformed
                    }
                } else {
                    entries.put(trimmed, Integer.MAX_VALUE);
                }
            }
        }
        entries.remove(token);
        entries.put(token, amount);
        while (entries.size() > MAX_PDC_TOKENS) {
            String eldest = entries.keySet().iterator().next();
            entries.remove(eldest);
        }
        List<String> lines = new ArrayList<>(entries.size());
        for (Map.Entry<String, Integer> entry : entries.entrySet()) {
            lines.add(entry.getKey() + "=" + entry.getValue());
        }
        pdc.set(DELIVERED_TOKENS_KEY, PersistentDataType.STRING, String.join("\n", lines));
    }

    private static void restorePdcRaw(PersistentDataContainer pdc, String prevRaw) {
        if (prevRaw == null) {
            pdc.remove(DELIVERED_TOKENS_KEY);
        } else {
            pdc.set(DELIVERED_TOKENS_KEY, PersistentDataType.STRING, prevRaw);
        }
    }

    private CompletableFuture<Boolean> settleTreasuryLeg(
            ShopPendingSettlementStore.PendingSettlement s,
            CurrencyService currency,
            ControlContext ctx,
            String keyBase) {
        if (s.payeeId().equals(treasuryId)) {
            return CompletableFuture.supplyAsync(
                    () -> {
                        s.setTreasuryDone(true);
                        pendingSettlements.save(s);
                        return true;
                    },
                    mainExecutor);
        }
        if (s.taxFallback()) {
            return sink(currency, ctx, s.payeeId(), s.treasuryMinor(), keyBase + "-fallback")
                    .thenApplyAsync(
                            sunk -> {
                                if (Boolean.TRUE.equals(sunk)) {
                                    s.setTreasuryDone(true);
                                    pendingSettlements.save(s);
                                    return true;
                                }
                                return false;
                            },
                            mainExecutor);
        }
        if (s.treasuryHoldId() != null && !s.treasuryHoldId().isBlank()) {
            OperationId existingHold = new OperationId(s.treasuryHoldId());
            return currency
                    .captureHoldAsync(
                            new CurrencyService.CaptureRequest(
                                    new IdempotencyKey(keyBase + "-treasury-cap"), existingHold, ctx))
                    .handle((cap, err) -> err == null && cap != null && cap.errorCode() == FuguErrorCode.OK)
                    .thenApplyAsync(
                            captured -> {
                                if (Boolean.TRUE.equals(captured)) {
                                    s.setTreasuryDone(true);
                                    pendingSettlements.save(s);
                                    return true;
                                }
                                return false;
                            },
                            mainExecutor);
        }
        return currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(keyBase + "-treasury-hold"),
                                new PlayerId(s.payeeId().toString()),
                                new PlayerId(treasuryId.toString()),
                                Money.ofMinor(currencyId, s.treasuryMinor()),
                                ctx,
                                TAX_REASON,
                                Optional.empty()))
                .handle((hold, err) -> Pair.of(hold, err))
                .thenCompose(
                        pair -> {
                            CurrencyService.PostingResult hold = pair.first();
                            Throwable err = pair.second();
                            if (err == null && okHold(hold)) {
                                OperationId op = hold.operationId().get();
                                return CompletableFuture.supplyAsync(
                                                () -> {
                                                    s.setTreasuryHoldId(op.value());
                                                    pendingSettlements.save(s);
                                                    return op;
                                                },
                                                mainExecutor)
                                        .thenCompose(
                                                savedOp ->
                                                        currency
                                                                .captureHoldAsync(
                                                                        new CurrencyService.CaptureRequest(
                                                                                new IdempotencyKey(
                                                                                        keyBase + "-treasury-cap"),
                                                                                savedOp,
                                                                                ctx))
                                                                .handle(
                                                                        (cap, capErr) ->
                                                                                capErr == null
                                                                                        && cap != null
                                                                                        && cap.errorCode()
                                                                                                == FuguErrorCode.OK)
                                                                .thenApplyAsync(
                                                                        captured -> {
                                                                            if (Boolean.TRUE.equals(captured)) {
                                                                                s.setTreasuryDone(true);
                                                                                pendingSettlements.save(s);
                                                                                return true;
                                                                            }
                                                                            return false;
                                                                        },
                                                                        mainExecutor));
                            }
                            FuguErrorCode code = hold == null ? null : hold.errorCode();
                            if (err == null && code == FuguErrorCode.INVALID_ARGUMENT) {
                                return CompletableFuture.supplyAsync(
                                                () -> {
                                                    s.setTaxFallback(true);
                                                    pendingSettlements.save(s);
                                                    return true;
                                                },
                                                mainExecutor)
                                        .thenCompose(
                                                ignored ->
                                                        sink(
                                                                        currency,
                                                                        ctx,
                                                                        s.payeeId(),
                                                                        s.treasuryMinor(),
                                                                        keyBase + "-fallback")
                                                                .thenApplyAsync(
                                                                        sunk -> {
                                                                            if (Boolean.TRUE.equals(sunk)) {
                                                                                s.setTreasuryDone(true);
                                                                                pendingSettlements.save(s);
                                                                                return true;
                                                                            }
                                                                            return false;
                                                                        },
                                                                        mainExecutor));
                            }
                            return CompletableFuture.completedFuture(false);
                        });
    }

    private Reserved decodeReserved(ShopPendingSettlementStore.PendingSettlement s) {
        if (s.itemB64() == null || s.itemB64().isBlank()) {
            return null;
        }
        try {
            ItemStack stack = pendingSettlements.decodeItem(s.itemB64());
            if (stack == null || stack.getAmount() <= 0) {
                return null;
            }
            return new Reserved(stack, s.shopSellsItem());
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "sign-shop failed to decode reserved item id=" + s.id(), ex);
            return null;
        }
    }

    private void finish(
            Player actorOrNull,
            UUID actorId,
            ShopRecord shop,
            boolean shopSellsItem,
            long price,
            long tax) {
        String paid = fmt(price);
        String taxText = fmt(tax);
        String netText = fmt(price - tax);
        String direction = shopSellsItem ? "buy" : "sell";
        if (shop != null) {
            String item = ItemNames.japanese(shop.template());
            Player actor = actorOrNull != null ? actorOrNull : playerLookup.apply(actorId);
            if (actor != null && actor.isOnline()) {
                if (shopSellsItem) {
                    actor.sendMessage(ShopTexts.bought(item, 1, paid));
                } else {
                    actor.sendMessage(ShopTexts.sold(item, 1, netText, taxText, taxPercent));
                    actor.sendMessage(ShopTexts.taxDestination());
                }
            }
            if (shopSellsItem) {
                tellOwner(shop, actorId, ShopTexts.ownerSold(item, 1, netText, taxText, taxPercent));
                tellOwner(shop, actorId, ShopTexts.taxDestination());
            }
            repaintSign(shop);
            if (plugin != null) {
                plugin.notifier().checkAfterTrade(shop);
                Optional<SignTradeLogDecision.Row> logged =
                        SignTradeLogDecision.afterCapture(
                                true, direction, ShopPricing.targetId(shop.template()), 1, price);
                logged.ifPresent(row -> ItemTradeLogHook.record(plugin, row));
            }
        }
    }

    private void tellOwner(ShopRecord shop, UUID actorId, String message) {
        if (shop.ownerId().equals(actorId)) {
            return;
        }
        Player owner = playerLookup.apply(shop.ownerId());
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
            inFlight.remove(actor.getUniqueId());
            actor.sendMessage("残高を確認できません");
            return false;
        }
        if (result.balance().get().amountMinor() < price) {
            inFlight.remove(actor.getUniqueId());
            actor.sendMessage(shortfall);
            return false;
        }
        return true;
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
                .handle((res, err) -> err == null && res != null && res.errorCode() == FuguErrorCode.OK);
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
        if (plugin == null) {
            return;
        }
        var loc = shop.signLocation();
        if (loc == null || !ShopVisuals.isSignMaterial(loc.getBlock().getType())) {
            return;
        }
        ShopVisuals.paintSign(loc.getBlock(), shop, plugin.pricing());
    }

    private static boolean okHold(CurrencyService.PostingResult result) {
        return result != null
                && result.errorCode() == FuguErrorCode.OK
                && result.operationId().isPresent();
    }

    private void release(CurrencyService currency, ControlContext ctx, OperationId holdId, UUID party) {
        String key = "s6f-rel-" + holdId.value();
        currency
                .releaseHoldAsync(new CurrencyService.ReleaseRequest(new IdempotencyKey(key), holdId, ctx))
                .whenComplete(
                        (res, err) -> {
                            if (err != null || res == null || res.errorCode() != FuguErrorCode.OK) {
                                logger.warning(
                                        "release failed hold="
                                                + holdId
                                                + " party="
                                                + party
                                                + " err="
                                                + (err != null ? err : res));
                            }
                        });
    }

    private static Block resolveChest(ShopRecord shop) {
        if (shop == null) {
            return null;
        }
        var loc = shop.chestLocation();
        return loc == null ? null : loc.getBlock();
    }

    private record Pair<A, B>(A first, B second) {
        static <A, B> Pair<A, B> of(A first, B second) {
            return new Pair<>(first, second);
        }
    }

    private final class DefaultItemExchange implements ItemExchange {
        @Override
        public boolean canStart(Player actor, ShopRecord shop, boolean shopSellsItem) {
            ItemStack template = shop.template();
            if (shopSellsItem) {
                Inventory inv = ChestStock.inventoryOf(resolveChest(shop));
                if (ChestStock.countSimilar(inv, template) < 1) {
                    actor.sendMessage("在庫がありません");
                    return false;
                }
                return true;
            }
            if (ChestStock.countSimilar(actor.getInventory(), template) < 1) {
                actor.sendMessage("売却するアイテムを持っていません");
                return false;
            }
            Inventory chestInv = ChestStock.inventoryOf(resolveChest(shop));
            if (!ChestStock.canAddOne(chestInv, template)) {
                actor.sendMessage("店のチェストに空きがありません");
                return false;
            }
            return true;
        }

        @Override
        public Reserved reserve(Player actor, ShopRecord shop, boolean shopSellsItem) {
            ItemStack template = shop.template();
            ItemStack one = template.clone();
            one.setAmount(1);
            if (shopSellsItem) {
                Inventory inv = ChestStock.inventoryOf(resolveChest(shop));
                int removed = ChestStock.removeSimilar(inv, template, 1);
                if (removed < 1) {
                    actor.sendMessage("在庫が足りませんでした");
                    return null;
                }
                if (ChestStock.freeSpaceFor(actor.getInventory(), one) < 1) {
                    ChestStock.addOne(inv, one);
                    actor.sendMessage("インベントリがいっぱいです");
                    return null;
                }
                return new Reserved(one, true);
            }
            int taken = ChestStock.removeSimilar(actor.getInventory(), template, 1);
            if (taken < 1) {
                actor.sendMessage("アイテムが足りませんでした");
                return null;
            }
            Inventory chestInv = ChestStock.inventoryOf(resolveChest(shop));
            if (!ChestStock.canAddOne(chestInv, template)) {
                returnToActor(actor, one);
                actor.sendMessage("店のチェストに入りませんでした");
                return null;
            }
            return new Reserved(one, false);
        }

        @Override
        public ChestDeliveryStatus deliverToChest(ShopRecord shop, String deliveryToken, ItemStack item) {
            if (shop == null) {
                return ChestDeliveryStatus.CHEST_BROKEN;
            }
            World world = Bukkit.getServer() != null ? Bukkit.getWorld(shop.worldName()) : null;
            if (world == null || !world.isChunkLoaded(shop.chestX() >> 4, shop.chestZ() >> 4)) {
                return ChestDeliveryStatus.CHEST_UNLOADED;
            }
            Block chestBlock = world.getBlockAt(shop.chestX(), shop.chestY(), shop.chestZ());
            BlockState state = chestBlock.getState();
            if (!(state instanceof Container container) || !(state instanceof TileState tileState)) {
                return ChestDeliveryStatus.CHEST_BROKEN;
            }
            PersistentDataContainer pdc = tileState.getPersistentDataContainer();
            if (getDeliveredAmount(pdc, deliveryToken) >= 1) {
                return ChestDeliveryStatus.ALREADY_DELIVERED;
            }
            ItemStack one = item.clone();
            one.setAmount(1);
            if (!ChestStock.addOne(container.getInventory(), one)) {
                return ChestDeliveryStatus.CHEST_FULL;
            }
            recordDeliveredAmount(pdc, deliveryToken, 1);
            if (!tileState.update(true, false)) {
                ChestStock.removeSimilar(container.getInventory(), one, 1);
                return ChestDeliveryStatus.FAILED;
            }
            return ChestDeliveryStatus.DELIVERED;
        }

        @Override
        public void returnReserved(Player actorOrNull, ShopRecord shop, Reserved reserved) {
            ItemStack one = reserved.item().clone();
            one.setAmount(1);
            if (reserved.fromChest()) {
                Inventory chest = ChestStock.inventoryOf(resolveChest(shop));
                if (!ChestStock.addOne(chest, one)) {
                    dropAtChest(shop, one);
                }
                return;
            }
            if (actorOrNull != null && actorOrNull.isOnline()) {
                returnToActor(actorOrNull, one);
                return;
            }
            dropAtChest(shop, one);
        }

        private void returnToActor(Player actor, ItemStack one) {
            Map<Integer, ItemStack> leftover = actor.getInventory().addItem(one.clone());
            if (!leftover.isEmpty()) {
                leftover.values()
                        .forEach(stack -> actor.getWorld().dropItemNaturally(actor.getLocation(), stack));
            }
        }

        private boolean dropAtChest(ShopRecord shop, ItemStack one) {
            Block block = resolveChest(shop);
            if (block == null) {
                return false;
            }
            block.getWorld().dropItemNaturally(block.getLocation().add(0.5, 1.0, 0.5), one.clone());
            return true;
        }
    }
}
