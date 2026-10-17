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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

public final class ShopPurchaseService {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private static final String TAX_REASON = "sign_shop_tax";

    private final JavaPlugin plugin;
    private final ShopStore store;
    private final CurrencyId currencyId;
    private final long debounceMs;
    private final ShopPricing pricing;
    private final int taxPercent;
    private final int treasurySharePercent;
    private final UUID treasuryId;
    private final Map<String, Long> lastClickMs = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();

    public ShopPurchaseService(
            JavaPlugin plugin,
            ShopStore store,
            CurrencyId currencyId,
            long debounceMs,
            ShopPricing pricing) {
        this.plugin = plugin;
        this.store = store;
        this.currencyId = currencyId;
        this.debounceMs = debounceMs;
        this.pricing = pricing;
        this.taxPercent =
                ShopTax.clampPercent(
                        plugin.getConfig().getInt("tax-percent", ShopTax.DEFAULT_TAX_PERCENT));
        this.treasurySharePercent =
                ShopTax.clampPercent(
                        plugin.getConfig()
                                .getInt(
                                        "treasury-share-percent",
                                        ShopTax.DEFAULT_TREASURY_SHARE_PERCENT));
        this.treasuryId = treasuryUuid(plugin);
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

        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("FuguCore が利用できません");
            return;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("経済が ACTIVE ではありません");
            return;
        }
        ControlContext ctx = status.adoptedContext().get();
        if (shop.mode() == ShopMode.BUY) {
            startBuyFromPlayer(player, shop, currencyRsp.getProvider(), ctx, now);
        } else {
            startSellToPlayer(player, shop, currencyRsp.getProvider(), ctx, now);
        }
    }

    /** Shop SELL: player buys 1 from chest. Buyer pays the displayed price; owner receives net. */
    private void startSellToPlayer(
            Player buyer, ShopRecord shop, CurrencyService currency, ControlContext ctx, long now) {
        Block chestBlock = resolveChest(shop);
        Inventory inv = ChestStock.inventoryOf(chestBlock);
        ItemStack template = shop.template();
        if (ChestStock.countSimilar(inv, template) < 1) {
            inFlight.remove(buyer.getUniqueId());
            buyer.sendMessage("在庫がありません");
            return;
        }
        beginPricedTrade(buyer, shop, currency, ctx, now, true);
    }

    /**
     * Shop BUY (買取): player sells 1 item to chest. Owner pays the displayed price; the player
     * receives net.
     */
    private void startBuyFromPlayer(
            Player seller, ShopRecord shop, CurrencyService currency, ControlContext ctx, long now) {
        ItemStack template = shop.template();
        if (ChestStock.countSimilar(seller.getInventory(), template) < 1) {
            inFlight.remove(seller.getUniqueId());
            seller.sendMessage("売却するアイテムを持っていません");
            return;
        }
        Inventory chestInv = ChestStock.inventoryOf(resolveChest(shop));
        if (!ChestStock.canAddOne(chestInv, template)) {
            inFlight.remove(seller.getUniqueId());
            seller.sendMessage("店のチェストに空きがありません");
            return;
        }
        beginPricedTrade(seller, shop, currency, ctx, now, false);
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
        long net = price - tax;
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
        if (net <= 0) {
            afterNetHeld(actor, shop, currency, ctx, payer, price, tax, null, null, idem, shopSellsItem);
            return;
        }
        currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(payer.toString()),
                                new PlayerId(payee.toString()),
                                Money.ofMinor(currencyId, net),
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
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () ->
                                                        afterNetHeld(
                                                                actor,
                                                                shop,
                                                                currency,
                                                                ctx,
                                                                payer,
                                                                price,
                                                                tax,
                                                                result,
                                                                error,
                                                                idem,
                                                                shopSellsItem)));
    }

    private void afterNetHeld(
            Player actor,
            ShopRecord shop,
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            long price,
            long tax,
            CurrencyService.PostingResult result,
            Throwable error,
            String idem,
            boolean shopSellsItem) {
        boolean handed = false;
        OperationId holdId = null;
        try {
            boolean netHeld = price - tax > 0;
            if (!actor.isOnline()) {
                if (netHeld && okHold(result)) {
                    release(currency, ctx, result.operationId().get(), payer);
                }
                return;
            }
            if (netHeld && error != null) {
                plugin.getLogger().log(Level.WARNING, "sign-shop hold failed", error);
                actor.sendMessage("決済エラー（hold）");
                return;
            }
            if (netHeld && !okHold(result)) {
                FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                if (code == FuguErrorCode.VALIDATION_FAILED) {
                    actor.sendMessage(shopSellsItem ? "残高が足りません" : "店主の残高が足りません");
                } else {
                    actor.sendMessage((shopSellsItem ? "購入できません: " : "買取できません: ") + code.name());
                }
                return;
            }
            if (netHeld) {
                holdId = result.operationId().get();
            }
            if (!reserveItem(actor, shop, shopSellsItem)) {
                if (holdId != null) {
                    release(currency, ctx, holdId, payer);
                }
                return;
            }
            handed = true;
            OperationId held = holdId;
            String keyBase = "s6f-tax-" + (held != null ? held.value() : idem);
            long treasuryShare = ShopTax.Shares.of(tax, treasurySharePercent).treasuryMinor();
            ShopTax.route(
                            tax,
                            treasurySharePercent,
                            minor -> payTreasury(currency, ctx, payer, keyBase + "-treasury", minor),
                            (step, minor) -> sink(currency, ctx, payer, minor, keyBase + "-" + step),
                            ShopTax.FallbackMark.memory())
                    .thenApply(routed -> logTreasury(routed, treasuryShare, shop.shopId()))
                    .whenComplete(
                            (routed, err) ->
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () ->
                                                            afterTax(
                                                                    actor,
                                                                    shop,
                                                                    currency,
                                                                    ctx,
                                                                    payer,
                                                                    price,
                                                                    tax,
                                                                    held,
                                                                    shopSellsItem,
                                                                    routed,
                                                                    err)));
        } finally {
            if (!handed) {
                inFlight.remove(actor.getUniqueId());
            }
        }
    }

    private void afterTax(
            Player actor,
            ShopRecord shop,
            CurrencyService currency,
            ControlContext ctx,
            UUID payer,
            long price,
            long tax,
            OperationId holdId,
            boolean shopSellsItem,
            ShopTax.RouteResult routed,
            Throwable err) {
        boolean capturing = false;
        try {
            boolean taxOk = err == null && routed != null && routed.ok();
            if (!taxOk) {
                undoItem(actor, shop, shopSellsItem);
                if (holdId != null) {
                    release(currency, ctx, holdId, payer);
                }
                if (actor.isOnline()) {
                    actor.sendMessage(shopSellsItem ? "決済エラー（hold）" : "売却に失敗しました");
                }
                return;
            }
            if (holdId == null) {
                finish(actor, shop, shopSellsItem, price, tax);
                return;
            }
            capturing = true;
            capture(currency, ctx, holdId, actor, shop, shopSellsItem, price, tax);
        } finally {
            if (!capturing) {
                inFlight.remove(actor.getUniqueId());
            }
        }
    }

    private boolean reserveItem(Player actor, ShopRecord shop, boolean shopSellsItem) {
        ItemStack template = shop.template();
        if (shopSellsItem) {
            Inventory inv = ChestStock.inventoryOf(resolveChest(shop));
            int removed = ChestStock.removeSimilar(inv, template, 1);
            if (removed < 1) {
                actor.sendMessage("在庫が足りませんでした（返金）");
                return false;
            }
            ItemStack give = template.clone();
            give.setAmount(1);
            Map<Integer, ItemStack> leftover = actor.getInventory().addItem(give);
            if (!leftover.isEmpty()) {
                for (ItemStack stack : leftover.values()) {
                    inv.addItem(stack);
                }
                actor.sendMessage("インベントリがいっぱいです（返金）");
                return false;
            }
            return true;
        }
        int taken = ChestStock.removeSimilar(actor.getInventory(), template, 1);
        if (taken < 1) {
            actor.sendMessage("アイテムが足りませんでした（取引取消）");
            return false;
        }
        Inventory chestInv = ChestStock.inventoryOf(resolveChest(shop));
        if (!ChestStock.addOne(chestInv, template)) {
            ItemStack give = template.clone();
            give.setAmount(1);
            Map<Integer, ItemStack> left = actor.getInventory().addItem(give);
            if (!left.isEmpty()) {
                for (ItemStack stack : left.values()) {
                    actor.getWorld().dropItemNaturally(actor.getLocation(), stack);
                }
            }
            actor.sendMessage("店のチェストに入りませんでした（取引取消）");
            return false;
        }
        return true;
    }

    private void undoItem(Player actor, ShopRecord shop, boolean shopSellsItem) {
        ItemStack template = shop.template();
        if (shopSellsItem) {
            if (!actor.isOnline()) {
                plugin.getLogger()
                        .warning("sign-shop tax failure; buyer offline shop=" + shop.shopId());
                return;
            }
            int taken = ChestStock.removeSimilar(actor.getInventory(), template, 1);
            if (taken < 1) {
                plugin.getLogger()
                        .warning("sign-shop could not take item back after tax failure shop=" + shop.shopId());
                return;
            }
            Inventory chest = ChestStock.inventoryOf(resolveChest(shop));
            if (!ChestStock.addOne(chest, template)) {
                ItemStack give = template.clone();
                give.setAmount(1);
                actor.getWorld().dropItemNaturally(actor.getLocation(), give);
            }
            return;
        }
        Inventory chest = ChestStock.inventoryOf(resolveChest(shop));
        int taken = ChestStock.removeSimilar(chest, template, 1);
        if (taken < 1) {
            plugin.getLogger()
                    .warning("sign-shop could not return item from chest after tax failure shop=" + shop.shopId());
            return;
        }
        if (!actor.isOnline()) {
            ItemStack give = template.clone();
            give.setAmount(1);
            Block block = resolveChest(shop);
            if (block != null) {
                block.getWorld().dropItemNaturally(block.getLocation(), give);
            }
            return;
        }
        ItemStack give = template.clone();
        give.setAmount(1);
        Map<Integer, ItemStack> left = actor.getInventory().addItem(give);
        if (!left.isEmpty()) {
            for (ItemStack stack : left.values()) {
                actor.getWorld().dropItemNaturally(actor.getLocation(), stack);
            }
        }
    }

    private void capture(
            CurrencyService currency,
            ControlContext ctx,
            OperationId holdId,
            Player actor,
            ShopRecord shop,
            boolean shopSellsItem,
            long price,
            long tax) {
        String capKey = "s6f-cap-" + holdId.value();
        currency
                .captureHoldAsync(new CurrencyService.CaptureRequest(new IdempotencyKey(capKey), holdId, ctx))
                .whenComplete(
                        (cap, capErr) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    try {
                                                        boolean captureOk =
                                                                capErr == null
                                                                        && cap != null
                                                                        && cap.errorCode() == FuguErrorCode.OK;
                                                        if (!captureOk) {
                                                            plugin.getLogger()
                                                                    .warning(
                                                                            "capture failed hold="
                                                                                    + holdId
                                                                                    + " err="
                                                                                    + (capErr != null ? capErr : cap));
                                                            if (actor.isOnline()) {
                                                                actor.sendMessage(
                                                                        "確定に失敗しました。運営に連絡 hold="
                                                                                + holdId.value());
                                                            }
                                                            return;
                                                        }
                                                        finish(actor, shop, shopSellsItem, price, tax);
                                                    } finally {
                                                        inFlight.remove(actor.getUniqueId());
                                                    }
                                                }));
    }

    private void finish(Player actor, ShopRecord shop, boolean shopSellsItem, long price, long tax) {
        String item = ItemNames.japanese(shop.template());
        String paid = fmt(price);
        String taxText = fmt(tax);
        String netText = fmt(price - tax);
        String direction = shopSellsItem ? "buy" : "sell";
        if (actor.isOnline()) {
            if (shopSellsItem) {
                actor.sendMessage(ShopTexts.bought(item, 1, paid));
            } else {
                actor.sendMessage(ShopTexts.sold(item, 1, netText, taxText, taxPercent));
                actor.sendMessage(ShopTexts.taxDestination());
            }
        }
        if (shopSellsItem) {
            tellOwner(shop, actor.getUniqueId(), ShopTexts.ownerSold(item, 1, netText, taxText, taxPercent));
            tellOwner(shop, actor.getUniqueId(), ShopTexts.taxDestination());
        }
        repaintSign(shop);
        Optional<SignTradeLogDecision.Row> logged =
                SignTradeLogDecision.afterCapture(
                        true, direction, ShopPricing.targetId(shop.template()), 1, price);
        logged.ifPresent(row -> ItemTradeLogHook.record(plugin, row));
    }

    private void tellOwner(ShopRecord shop, UUID actorId, String message) {
        if (shop.ownerId().equals(actorId)) {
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

    private ShopTax.RouteResult logTreasury(ShopTax.RouteResult routed, long treasuryShare, UUID shopId) {
        if (routed != null && routed.treasuryFellBack()) {
            if (routed.treasuryStuck()) {
                plugin.getLogger()
                        .warning(
                                "sign-shop treasury leg failed; share left in escrow minor="
                                        + treasuryShare
                                        + " shop="
                                        + shopId);
            } else if (routed.ok()) {
                plugin.getLogger()
                        .warning(
                                "sign-shop treasury leg failed; burning minor="
                                        + treasuryShare
                                        + " shop="
                                        + shopId);
            } else {
                plugin.getLogger()
                        .warning(
                                "sign-shop treasury fallback burn failed minor="
                                        + treasuryShare
                                        + " shop="
                                        + shopId);
            }
        }
        return routed;
    }

    private CompletableFuture<ShopTax.TreasuryAttempt> payTreasury(
            CurrencyService currency, ControlContext ctx, UUID payer, String keyBase, long minor) {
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
                .handle((hold, err) -> err == null && okHold(hold) ? hold.operationId().orElse(null) : null)
                .thenCompose(
                        op -> {
                            if (op == null) {
                                return CompletableFuture.completedFuture(ShopTax.TreasuryAttempt.FAILED_SAFE);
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
                                                                        new IdempotencyKey(keyBase + "-rel"),
                                                                        op,
                                                                        ctx))
                                                        .handle(
                                                                (rel, err) ->
                                                                        err == null
                                                                                        && rel != null
                                                                                        && rel.errorCode()
                                                                                                == FuguErrorCode.OK
                                                                                ? ShopTax.TreasuryAttempt.FAILED_SAFE
                                                                                : ShopTax.TreasuryAttempt
                                                                                        .FAILED_HELD);
                                            });
                        });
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
        if (!(plugin instanceof SignShopPlugin signShop)) {
            return;
        }
        var loc = shop.signLocation();
        if (loc == null || !ShopVisuals.isSignMaterial(loc.getBlock().getType())) {
            return;
        }
        ShopVisuals.paintSign(loc.getBlock(), shop, signShop.pricing());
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
                                plugin.getLogger()
                                        .warning(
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
        var loc = shop.chestLocation();
        return loc == null ? null : loc.getBlock();
    }
}
