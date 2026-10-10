package dev.fugu.villager;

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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.plugin.RegisteredServiceProvider;

public final class VillagerPurchaseService {
    private final FuguVillagerBridgePlugin plugin;
    private final VillagerPricing pricing;
    private final VillagerBarter barter;
    private final CurrencyId currencyId;
    private final UUID treasury;
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();

    public VillagerPurchaseService(FuguVillagerBridgePlugin plugin) {
        this.plugin = plugin;
        this.pricing = new VillagerPricing(plugin);
        this.barter = new VillagerBarter(pricing);
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        this.treasury =
                UUID.fromString(
                        plugin.getConfig()
                                .getString(
                                        "treasury-player-uuid",
                                        "00000000-0000-0000-0000-000000000001"));
    }

    public VillagerPricing pricing() {
        return pricing;
    }

    public VillagerBarter barter() {
        return barter;
    }

    public void tryBuy(Player player, VillagerTradeGui.OfferMeta offer) {
        if (VillagerTradeGui.KIND_BARTER.equals(offer.kind())) {
            tryBarter(player, offer);
        } else {
            tryEmeraldBuy(player, offer);
        }
    }

    private void tryEmeraldBuy(Player player, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("購入処理中です…");
            return;
        }
        Entity entity = Bukkit.getEntity(offer.villagerId());
        if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("村人が見つかりません");
            player.closeInventory();
            return;
        }
        if (offer.recipeIndex() < 0 || offer.recipeIndex() >= villager.getRecipeCount()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("取引枠が無効です");
            return;
        }
        MerchantRecipe recipe = villager.getRecipes().get(offer.recipeIndex());
        if (!VillagerPricing.isEmeraldBuy(recipe)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("この枠はコイン購入対象外です");
            return;
        }
        VillagerPricing.Quote live = pricing.priceOf(villager, player, recipe);
        if (live.soldOut()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(
                    "売り切れ — バニラ restock 待ち（uses "
                            + live.uses()
                            + "/"
                            + live.maxUses()
                            + "）");
            refreshGui(player, villager);
            return;
        }
        if (!pricing.matches(
                villager,
                player,
                recipe,
                offer.priceMinor(),
                offer.oracleVersion(),
                offer.source())) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("価格が更新されました");
            refreshGui(player, villager);
            return;
        }
        ItemStack result = recipe.getResult().clone();
        if (!InventoryFit.canFit(player.getInventory(), result)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("インベントリに空きがありません");
            return;
        }
        beginHoldAndSettle(
                player,
                offer,
                result,
                List.of(),
                offer.priceMinor(),
                "villager_oracle_buy");
    }

    private void tryBarter(Player player, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("交換処理中です…");
            return;
        }
        Entity entity = Bukkit.getEntity(offer.villagerId());
        if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("村人が見つかりません");
            player.closeInventory();
            return;
        }
        if (offer.recipeIndex() < 0 || offer.recipeIndex() >= villager.getRecipeCount()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("取引枠が無効です");
            return;
        }
        MerchantRecipe recipe = villager.getRecipes().get(offer.recipeIndex());
        if (!VillagerBarter.isBarter(recipe)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("この枠はぶつぶつ対象外です");
            return;
        }
        VillagerBarter.Quote live = barter.priceOf(villager, player, recipe);
        if (live.soldOut()) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("売り切れ — バニラ restock 待ち");
            refreshGui(player, villager);
            return;
        }
        if (!barter.matches(live, offer.priceMinor(), offer.oracleVersion(), offer.source())) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("条件が更新されました");
            refreshGui(player, villager);
            return;
        }
        // Prefer live give (recomputed) over PDC snapshot
        List<ItemStack> give = live.give();
        if (!VillagerBarter.hasItems(player.getInventory(), give)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("材料不足: " + VillagerBarter.formatGive(give));
            return;
        }
        ItemStack result = recipe.getResult().clone();
        if (!InventoryFit.canFit(player.getInventory(), result)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("インベントリに空きがありません");
            return;
        }
        long coin = live.coinMinor();
        if (coin <= 0) {
            // item-only settle on main thread (already on it)
            settleItemOnly(player, villager, offer.recipeIndex(), give, result);
            return;
        }
        beginHoldAndSettle(
                player, offer, result, give, coin, "villager_barter");
    }

    private void settleItemOnly(
            Player player,
            AbstractVillager villager,
            int recipeIndex,
            List<ItemStack> give,
            ItemStack result) {
        try {
            if (!VillagerBarter.hasItems(player.getInventory(), give)
                    || !InventoryFit.canFit(player.getInventory(), result)) {
                player.sendMessage("交換失敗: 材料または空き不足");
                return;
            }
            VillagerBarter.removeItems(player.getInventory(), give);
            player.getInventory().addItem(result);
            VillagerTradeLogDecision.afterItemOnly(
                            true, VillagerPricing.targetId(result), result.getAmount())
                    .ifPresent(row -> ItemTradeLogHook.record(plugin, row));
            MerchantRecipe r = villager.getRecipes().get(recipeIndex);
            VillagerVanillaAdjust.afterSuccessfulTrade(villager, player, recipeIndex, r);
            player.sendMessage(
                    "交換完了 "
                            + result.getType().name()
                            + " ×"
                            + result.getAmount()
                            + "（コインなし） uses "
                            + r.getUses()
                            + "/"
                            + r.getMaxUses());
            refreshGui(player, villager);
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private void refreshGui(Player player, AbstractVillager villager) {
        plugin.tradeGui().refresh(player, villager);
    }

    private void beginHoldAndSettle(
            Player player,
            VillagerTradeGui.OfferMeta offer,
            ItemStack result,
            List<ItemStack> give,
            long price,
            String reason) {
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
        CurrencyService currency = currencyRsp.getProvider();
        int recipeIndex = offer.recipeIndex();
        UUID villagerId = offer.villagerId();
        String idem =
                "villager-"
                        + villagerId
                        + "-"
                        + recipeIndex
                        + "-"
                        + player.getUniqueId()
                        + "-"
                        + System.currentTimeMillis();
        String msg =
                give.isEmpty()
                        ? ("購入中… "
                                + result.getType().name()
                                + " @"
                                + pricing.formatMajor(price)
                                + " ("
                                + offer.source()
                                + ")")
                        : ("交換中… 渡す "
                                + VillagerBarter.formatGive(give)
                                + " +コイン "
                                + pricing.formatMajor(price));
        player.sendMessage(msg);

        List<ItemStack> giveCopy = give.stream().map(ItemStack::clone).toList();
        currency
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                new IdempotencyKey(idem),
                                new PlayerId(player.getUniqueId().toString()),
                                new PlayerId(treasury.toString()),
                                Money.ofMinor(currencyId, price),
                                ctx,
                                reason,
                                java.util.Optional.of(
                                        offer.source() + ":" + offer.oracleVersion())))
                .thenCompose(
                        hold -> {
                            if (hold == null
                                    || hold.errorCode() != FuguErrorCode.OK
                                    || hold.operationId().isEmpty()) {
                                return CompletableFuture.completedFuture(
                                        Held.fail("残高不足または hold 失敗"));
                            }
                            return CompletableFuture.completedFuture(
                                    Held.ok(
                                            hold.operationId().get(),
                                            result,
                                            giveCopy,
                                            villagerId,
                                            recipeIndex,
                                            price));
                        })
                .whenComplete(
                        (held, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> settle(player, currency, ctx, held, err)));
    }

    private void settle(
            Player player, CurrencyService currency, ControlContext ctx, Held held, Throwable err) {
        try {
            if (err != null || held == null || !held.ok) {
                player.sendMessage(
                        "失敗: "
                                + (err != null
                                        ? err.getMessage()
                                        : held == null ? "?" : held.message));
                return;
            }
            Entity entity = Bukkit.getEntity(held.villagerId);
            if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
                release(currency, ctx, held.holdOp, player, "村人消失（残高は返却）");
                return;
            }
            MerchantRecipe recipe = villager.getRecipes().get(held.recipeIndex);
            boolean barterTrade = !held.give.isEmpty();
            if (barterTrade) {
                VillagerBarter.Quote again = barter.priceOf(villager, player, recipe);
                if (again.soldOut()) {
                    release(currency, ctx, held.holdOp, player, "売り切れ（残高は返却）");
                    return;
                }
                if (!VillagerBarter.hasItems(player.getInventory(), held.give)) {
                    release(currency, ctx, held.holdOp, player, "材料不足（残高は返却）");
                    return;
                }
            } else {
                VillagerPricing.Quote again = pricing.priceOf(villager, player, recipe);
                if (again.soldOut()) {
                    release(currency, ctx, held.holdOp, player, "売り切れ（残高は返却）");
                    return;
                }
            }
            if (!InventoryFit.canFit(player.getInventory(), held.item)) {
                release(currency, ctx, held.holdOp, player, "インベントリ満杯（残高は返却）");
                return;
            }
            if (barterTrade) {
                VillagerBarter.removeItems(player.getInventory(), held.give);
            }
            player.getInventory().addItem(held.item);
            currency
                    .captureHoldAsync(
                            new CurrencyService.CaptureRequest(
                                    new IdempotencyKey("villager-cap-" + held.holdOp.value()),
                                    held.holdOp,
                                    ctx))
                    .whenComplete(
                            (cap, capErr) ->
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () -> {
                                                        boolean captureOk =
                                                                capErr == null
                                                                        && cap != null
                                                                        && cap.errorCode()
                                                                                == FuguErrorCode.OK;
                                                        Optional<VillagerTradeLogDecision.Row> logged =
                                                                VillagerTradeLogDecision.afterCapture(
                                                                        captureOk,
                                                                        VillagerPricing.targetId(held.item),
                                                                        held.item.getAmount(),
                                                                        held.amountMinor);
                                                        if (!captureOk) {
                                                            player.sendMessage(
                                                                    "capture 失敗（アイテムは付与済み・要確認）");
                                                            return;
                                                        }
                                                        logged.ifPresent(
                                                                row -> ItemTradeLogHook.record(plugin, row));
                                                        MerchantRecipe r =
                                                                villager
                                                                        .getRecipes()
                                                                        .get(held.recipeIndex);
                                                        VillagerVanillaAdjust.afterSuccessfulTrade(
                                                                villager,
                                                                player,
                                                                held.recipeIndex,
                                                                r);
                                                        player.sendMessage(
                                                                (barterTrade ? "交換完了 " : "購入完了 ")
                                                                        + held.item
                                                                                .getType()
                                                                                .name()
                                                                        + " ×"
                                                                        + held.item.getAmount()
                                                                        + " uses "
                                                                        + r.getUses()
                                                                        + "/"
                                                                        + r.getMaxUses());
                                                        refreshGui(player, villager);
                                                    }));
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private void release(
            CurrencyService currency,
            ControlContext ctx,
            OperationId holdOp,
            Player player,
            String msg) {
        currency
                .releaseHoldAsync(
                        new CurrencyService.ReleaseRequest(
                                new IdempotencyKey("villager-rel-" + holdOp.value()), holdOp, ctx))
                .whenComplete(
                        (ignored, releaseErr) ->
                                Bukkit.getScheduler()
                                        .runTask(plugin, () -> player.sendMessage("失敗: " + msg)));
    }

    private record Held(
            boolean ok,
            String message,
            OperationId holdOp,
            ItemStack item,
            List<ItemStack> give,
            UUID villagerId,
            int recipeIndex,
            long amountMinor) {
        static Held ok(
                OperationId op,
                ItemStack item,
                List<ItemStack> give,
                UUID villagerId,
                int recipeIndex,
                long amountMinor) {
            return new Held(true, "", op, item, give, villagerId, recipeIndex, amountMinor);
        }

        static Held fail(String msg) {
            return new Held(false, msg, null, null, List.of(), null, -1, 0L);
        }
    }
}
