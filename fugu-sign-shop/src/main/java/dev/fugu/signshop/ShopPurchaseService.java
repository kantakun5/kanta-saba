package dev.fugu.signshop;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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
    private final JavaPlugin plugin;
    private final ShopStore store;
    private final CurrencyId currencyId;
    private final long debounceMs;
    private final ShopPricing pricing;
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

    /** Shop SELL: player buys 1 from chest. */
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

        ShopPricing.Quote quote = pricing.quoteFor(shop);
        long price = quote.amountMinor();
        String idem = "s6f-sell-" + shop.shopId() + "-" + buyer.getUniqueId() + "-" + now;
        buyer.sendMessage(
                "購入中… "
                        + ItemNames.japanese(template)
                        + " ×1 @ "
                        + pricing.format(quote)
                        + " ("
                        + quote.source()
                        + ")");

        currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(buyer.getUniqueId().toString()),
                                new PlayerId(shop.ownerId().toString()),
                                Money.ofMinor(currencyId, price),
                                ctx,
                                "sign_shop_sell",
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
                                                        afterSellHold(
                                                                buyer,
                                                                shop,
                                                                currency,
                                                                ctx,
                                                                price,
                                                                result,
                                                                error)));
    }

    private void afterSellHold(
            Player buyer,
            ShopRecord shop,
            CurrencyService currency,
            ControlContext ctx,
            long amountMinor,
            CurrencyService.PostingResult result,
            Throwable error) {
        try {
            if (!buyer.isOnline()) {
                if (okHold(result)) {
                    release(currency, ctx, result.operationId().get(), buyer.getUniqueId());
                }
                return;
            }
            if (error != null) {
                plugin.getLogger().log(Level.WARNING, "sell hold failed", error);
                buyer.sendMessage("決済エラー（hold）");
                return;
            }
            if (!okHold(result)) {
                FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                if (code == FuguErrorCode.VALIDATION_FAILED) {
                    buyer.sendMessage("残高が足りません");
                } else {
                    buyer.sendMessage("購入できません: " + code.name());
                }
                return;
            }
            OperationId holdId = result.operationId().get();
            Inventory inv = ChestStock.inventoryOf(resolveChest(shop));
            ItemStack template = shop.template();
            int removed = ChestStock.removeSimilar(inv, template, 1);
            if (removed < 1) {
                release(currency, ctx, holdId, buyer.getUniqueId());
                buyer.sendMessage("在庫が足りませんでした（返金）");
                return;
            }
            ItemStack give = template.clone();
            give.setAmount(1);
            Map<Integer, ItemStack> leftover = buyer.getInventory().addItem(give);
            if (!leftover.isEmpty()) {
                for (ItemStack stack : leftover.values()) {
                    inv.addItem(stack);
                }
                release(currency, ctx, holdId, buyer.getUniqueId());
                buyer.sendMessage("インベントリがいっぱいです（返金）");
                return;
            }
            capture(
                    currency,
                    ctx,
                    holdId,
                    buyer,
                    shop,
                    "buy",
                    amountMinor,
                    "購入完了: " + ItemNames.japanese(template) + " ×1");
        } finally {
            inFlight.remove(buyer.getUniqueId());
        }
    }

    /**
     * Shop BUY (買取): player sells 1 item to chest. Owner pays player.
     * hold: buyer=owner, seller=player.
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

        ShopPricing.Quote quote = pricing.quoteFor(shop);
        long price = quote.amountMinor();
        String idem = "s6f-kaitori-" + shop.shopId() + "-" + seller.getUniqueId() + "-" + now;
        seller.sendMessage(
                "買取中… "
                        + ItemNames.japanese(template)
                        + " ×1 @ "
                        + pricing.format(quote)
                        + " ("
                        + quote.source()
                        + ")");

        currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(shop.ownerId().toString()),
                                new PlayerId(seller.getUniqueId().toString()),
                                Money.ofMinor(currencyId, price),
                                ctx,
                                "sign_shop_buy",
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
                                                        afterBuyHold(
                                                                seller,
                                                                shop,
                                                                currency,
                                                                ctx,
                                                                price,
                                                                result,
                                                                error)));
    }

    private void afterBuyHold(
            Player seller,
            ShopRecord shop,
            CurrencyService currency,
            ControlContext ctx,
            long amountMinor,
            CurrencyService.PostingResult result,
            Throwable error) {
        try {
            if (!seller.isOnline()) {
                if (okHold(result)) {
                    release(currency, ctx, result.operationId().get(), shop.ownerId());
                }
                return;
            }
            if (error != null) {
                plugin.getLogger().log(Level.WARNING, "kaitori hold failed", error);
                seller.sendMessage("決済エラー（hold）");
                return;
            }
            if (!okHold(result)) {
                FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                if (code == FuguErrorCode.VALIDATION_FAILED) {
                    seller.sendMessage("店主の残高が足りません");
                } else {
                    seller.sendMessage("買取できません: " + code.name());
                }
                return;
            }
            OperationId holdId = result.operationId().get();
            ItemStack template = shop.template();
            int taken = ChestStock.removeSimilar(seller.getInventory(), template, 1);
            if (taken < 1) {
                release(currency, ctx, holdId, shop.ownerId());
                seller.sendMessage("アイテムが足りませんでした（取引取消）");
                return;
            }
            Inventory chestInv = ChestStock.inventoryOf(resolveChest(shop));
            if (!ChestStock.addOne(chestInv, template)) {
                // return item to player
                ItemStack give = template.clone();
                give.setAmount(1);
                Map<Integer, ItemStack> left = seller.getInventory().addItem(give);
                if (!left.isEmpty()) {
                    for (ItemStack stack : left.values()) {
                        seller.getWorld().dropItemNaturally(seller.getLocation(), stack);
                    }
                }
                release(currency, ctx, holdId, shop.ownerId());
                seller.sendMessage("店のチェストに入りませんでした（取引取消）");
                return;
            }
            capture(
                    currency,
                    ctx,
                    holdId,
                    seller,
                    shop,
                    "sell",
                    amountMinor,
                    "買取完了: " + ItemNames.japanese(template) + " ×1");
        } finally {
            inFlight.remove(seller.getUniqueId());
        }
    }

    private void capture(
            CurrencyService currency,
            ControlContext ctx,
            OperationId holdId,
            Player player,
            ShopRecord shop,
            String direction,
            long amountMinor,
            String okMessage) {
        String capKey = "s6f-cap-" + holdId.value();
        currency
                .captureHoldAsync(new CurrencyService.CaptureRequest(new IdempotencyKey(capKey), holdId, ctx))
                .whenComplete(
                        (cap, capErr) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    boolean captureOk =
                                                            capErr == null
                                                                    && cap != null
                                                                    && cap.errorCode() == FuguErrorCode.OK;
                                                    Optional<SignTradeLogDecision.Row> logged =
                                                            SignTradeLogDecision.afterCapture(
                                                                    captureOk,
                                                                    direction,
                                                                    ShopPricing.targetId(shop.template()),
                                                                    1,
                                                                    amountMinor);
                                                    if (!captureOk) {
                                                        plugin.getLogger()
                                                                .warning(
                                                                        "capture failed hold="
                                                                                + holdId
                                                                                + " err="
                                                                                + (capErr != null ? capErr : cap));
                                                        if (player.isOnline()) {
                                                            player.sendMessage(
                                                                    "確定に失敗しました。運営に連絡 hold="
                                                                            + holdId.value());
                                                        }
                                                        return;
                                                    }
                                                    if (player.isOnline()) {
                                                        player.sendMessage(okMessage);
                                                    }
                                                    repaintSign(shop);
                                                    logged.ifPresent(row -> ItemTradeLogHook.record(plugin, row));
                                                }));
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
