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
import dev.fugu.contracts.trade.SettlementGuard;
import java.time.Instant;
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
    private final RecipeLockTable recipeLocks = new RecipeLockTable();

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
        VillagerPricing.Quote live = liveQuote(villager, player, recipe);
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
        if (!liveMatches(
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
        Optional<TraderItem> traderItem = plugin.traders().itemFor(villager, recipe);
        if (traderItem.isPresent()) {
            String traderId = plugin.traderKeys().traderId(villager);
            int tier = plugin.traders().tier(player, traderId);
            if (traderItem.get().minTier() > tier) {
                inFlight.remove(player.getUniqueId());
                player.sendMessage("この商品はまだ解放されていません");
                refreshGui(player, villager);
                return;
            }
            int limit = plugin.traders().purchaseLimit(tier);
            String period = TraderRestockService.dayKey(Instant.now());
            int bought =
                    plugin.traders()
                            .purchased(player, traderId, traderItem.get().key(), period);
            if (bought >= limit) {
                inFlight.remove(player.getUniqueId());
                player.sendMessage("本日の購入上限に達しました（" + bought + "/" + limit + "）");
                refreshGui(player, villager);
                return;
            }
        }
        ItemStack result = recipe.getResult().clone();
        if (!InventoryFit.canFit(player.getInventory(), result)) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage("インベントリに空きがありません");
            return;
        }
        RecipeLockTable.AcquireResult lock =
                recipeLocks.tryAcquire(
                        offer.villagerId(),
                        offer.recipeIndex(),
                        player.getUniqueId(),
                        live.uses(),
                        live.maxUses());
        if (lock != RecipeLockTable.AcquireResult.ACQUIRED) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(
                    lock == RecipeLockTable.AcquireResult.SOLD_OUT
                            ? "売り切れ — バニラ restock 待ち"
                            : "この取引枠は他プレイヤーが購入処理中です。少し待ってからもう一度お試しください");
            refreshGui(player, villager);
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
        RecipeLockTable.AcquireResult lock =
                recipeLocks.tryAcquire(
                        offer.villagerId(),
                        offer.recipeIndex(),
                        player.getUniqueId(),
                        live.uses(),
                        live.maxUses());
        if (lock != RecipeLockTable.AcquireResult.ACQUIRED) {
            inFlight.remove(player.getUniqueId());
            player.sendMessage(
                    lock == RecipeLockTable.AcquireResult.SOLD_OUT
                            ? "売り切れ — バニラ restock 待ち"
                            : "この取引枠は他プレイヤーが購入処理中です。少し待ってからもう一度お試しください");
            refreshGui(player, villager);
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
            SettlementGuard guard = new SettlementGuard();
            guard.reserved();
            if (!VillagerBarter.tryRemoveItems(player.getInventory(), give)) {
                player.sendMessage("交換失敗: 材料不足");
                return;
            }
            guard.captured();
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(result.clone());
            guard.delivered();
            if (!leftover.isEmpty()) {
                returnToPlayer(player, List.copyOf(leftover.values()));
            }
            VillagerTradeLogDecision.afterItemOnly(
                            true, VillagerPricing.targetId(result), result.getAmount())
                    .ifPresent(row -> ItemTradeLogHook.record(plugin, row));
            if (villager.isValid() && recipeIndex >= 0 && recipeIndex < villager.getRecipeCount()) {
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
            }
        } finally {
            finishPlayerAndRecipe(player.getUniqueId(), villager.getUniqueId(), recipeIndex);
        }
    }

    private void refreshGui(Player player, AbstractVillager villager) {
        plugin.tradeGui().refresh(player, villager);
    }

    private VillagerPricing.Quote liveQuote(
            AbstractVillager villager, Player player, MerchantRecipe recipe) {
        return plugin.traders()
                .quote(villager, player, recipe)
                .orElseGet(() -> pricing.priceOf(villager, player, recipe));
    }

    private boolean liveMatches(
            AbstractVillager villager,
            Player player,
            MerchantRecipe recipe,
            long expectedMinor,
            long expectedVersion,
            String source) {
        Optional<VillagerPricing.Quote> trader = plugin.traders().quote(villager, player, recipe);
        if (trader.isPresent()) {
            return plugin.traders().matches(trader.get(), expectedMinor, expectedVersion, source);
        }
        return pricing.matches(villager, player, recipe, expectedMinor, expectedVersion, source);
    }

    private void afterTraderPurchase(
            Player player, AbstractVillager villager, MerchantRecipe recipe, long amountMinor) {
        Optional<TraderItem> item = plugin.traders().itemFor(villager, recipe);
        if (item.isEmpty()) {
            return;
        }
        String traderId = plugin.traderKeys().traderId(villager);
        if (traderId == null) {
            return;
        }
        String period = TraderRestockService.dayKey(Instant.now());
        int tier = plugin.traders().tier(player, traderId);
        int limit = plugin.traders().purchaseLimit(tier);
        if (!plugin.traders()
                .tryRecordPurchase(player, traderId, item.get().key(), period, limit)) {
            plugin.getLogger()
                    .warning(
                            "trader purchase count not recorded player="
                                    + player.getUniqueId()
                                    + " trader="
                                    + traderId);
        }
        plugin.traders().addReputation(player, traderId, 1);
        var daily = plugin.dailyProgress();
        if (daily != null) {
            PlayerId playerId = new PlayerId(player.getUniqueId().toString());
            daily.onObjective(playerId, "trader_buy", 1);
            int coins = (int) Math.min(Integer.MAX_VALUE, amountMinor / 100L);
            if (coins > 0) {
                daily.onObjective(playerId, "trader_spend", coins);
            }
        }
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
        int recipeIndex = offer.recipeIndex();
        UUID villagerId = offer.villagerId();
        if (currencyRsp == null || controlRsp == null) {
            finishPlayerAndRecipe(player.getUniqueId(), villagerId, recipeIndex);
            player.sendMessage("FuguCore が利用できません");
            return;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            finishPlayerAndRecipe(player.getUniqueId(), villagerId, recipeIndex);
            player.sendMessage("経済が ACTIVE ではありません");
            return;
        }
        ControlContext ctx = status.adoptedContext().get();
        CurrencyService currency = currencyRsp.getProvider();
        String idem =
                "villager-"
                        + villagerId
                        + "-"
                        + recipeIndex
                        + "-"
                        + player.getUniqueId()
                        + "-"
                        + UUID.randomUUID();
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
        try {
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
                            (held, err) -> {
                                try {
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () ->
                                                            settle(
                                                                    player,
                                                                    currency,
                                                                    ctx,
                                                                    villagerId,
                                                                    recipeIndex,
                                                                    held,
                                                                    err));
                                } catch (RuntimeException ex) {
                                    finishPlayerAndRecipe(
                                            player.getUniqueId(), villagerId, recipeIndex);
                                    if (err == null && held != null && held.ok && held.holdOp != null) {
                                        releaseAsyncQuiet(currency, ctx, held.holdOp);
                                    }
                                    plugin.getLogger()
                                            .log(
                                                    java.util.logging.Level.WARNING,
                                                    "villager hold callback failed player="
                                                            + player.getUniqueId(),
                                                    ex);
                                }
                            });
        } catch (RuntimeException ex) {
            finishPlayerAndRecipe(player.getUniqueId(), villagerId, recipeIndex);
            plugin.getLogger()
                    .log(
                            java.util.logging.Level.WARNING,
                            "villager hold request failed player=" + player.getUniqueId(),
                            ex);
            player.sendMessage("失敗: 決済開始エラー");
        }
    }

    private void settle(
            Player player,
            CurrencyService currency,
            ControlContext ctx,
            UUID villagerId,
            int recipeIndex,
            Held held,
            Throwable err) {
        if (err != null || held == null || !held.ok) {
            player.sendMessage(
                    "失敗: "
                            + (err != null
                                    ? err.getMessage()
                                    : held == null ? "?" : held.message));
            finishPlayerAndRecipe(player.getUniqueId(), villagerId, recipeIndex);
            return;
        }
        Entity entity = Bukkit.getEntity(held.villagerId);
        if (!(entity instanceof AbstractVillager villager)
                || !villager.isValid()
                || held.recipeIndex < 0
                || held.recipeIndex >= villager.getRecipeCount()) {
            release(currency, ctx, held.holdOp, player, "村人消失または取引変更（残高は返却）");
            finishPlayerAndRecipe(player.getUniqueId(), villagerId, recipeIndex);
            return;
        }
        MerchantRecipe recipe = villager.getRecipes().get(held.recipeIndex);
        boolean barterTrade = !held.give.isEmpty();
        if (barterTrade) {
            VillagerBarter.Quote again = barter.priceOf(villager, player, recipe);
            if (again.soldOut()) {
                release(currency, ctx, held.holdOp, player, "売り切れ（残高は返却）");
                finishPlayerAndRecipe(player.getUniqueId(), villagerId, recipeIndex);
                return;
            }
            if (!VillagerBarter.hasItems(player.getInventory(), held.give)) {
                release(currency, ctx, held.holdOp, player, "材料不足（残高は返却）");
                finishPlayerAndRecipe(player.getUniqueId(), villagerId, recipeIndex);
                return;
            }
        } else {
            VillagerPricing.Quote again = liveQuote(villager, player, recipe);
            if (again.soldOut()) {
                release(currency, ctx, held.holdOp, player, "売り切れ（残高は返却）");
                finishPlayerAndRecipe(player.getUniqueId(), villagerId, recipeIndex);
                return;
            }
        }
        if (!InventoryFit.canFit(player.getInventory(), held.item)) {
            release(currency, ctx, held.holdOp, player, "インベントリ満杯（残高は返却）");
            finishPlayerAndRecipe(player.getUniqueId(), villagerId, recipeIndex);
            return;
        }

        // Reserve barter inputs before capture. Result items are delivered only after capture
        // succeeds, so a failed capture can never leave the player with free goods.
        SettlementGuard guard = new SettlementGuard();
        guard.reserved();
        List<ItemStack> removedBarter = List.of();
        if (barterTrade) {
            var removedOpt = VillagerBarter.tryRemoveAndCapture(player.getInventory(), held.give);
            if (removedOpt.isEmpty()) {
                release(currency, ctx, held.holdOp, player, "材料不足（残高は返却）");
                finishPlayerAndRecipe(player.getUniqueId(), villagerId, recipeIndex);
                return;
            }
            removedBarter = removedOpt.get();
        }
        final List<ItemStack> barterRollback = removedBarter;
        try {
            currency
                    .captureHoldAsync(
                            new CurrencyService.CaptureRequest(
                                    new IdempotencyKey("villager-cap-" + held.holdOp.value()),
                                    held.holdOp,
                                    ctx))
                    .whenComplete(
                            (cap, capErr) -> {
                                try {
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () -> {
                                                        try {
                                                            boolean captureOk =
                                                                    capErr == null
                                                                            && cap != null
                                                                            && cap.errorCode()
                                                                                    == FuguErrorCode.OK;
                                                            if (!captureOk) {
                                                                guard.compensated();
                                                                if (barterTrade) {
                                                                    returnToPlayer(
                                                                            player, barterRollback);
                                                                }
                                                                release(
                                                                        currency,
                                                                        ctx,
                                                                        held.holdOp,
                                                                        player,
                                                                        "決済失敗（材料は返却）");
                                                                return;
                                                            }
                                                            guard.captured();
                                                            Optional<VillagerTradeLogDecision.Row>
                                                                    logged =
                                                                            VillagerTradeLogDecision
                                                                                    .afterCapture(
                                                                                            true,
                                                                                            VillagerPricing
                                                                                                    .targetId(
                                                                                                            held.item),
                                                                                            held.item
                                                                                                    .getAmount(),
                                                                                            held.amountMinor);
                                                            logged.ifPresent(
                                                                    row ->
                                                                            ItemTradeLogHook.record(
                                                                                    plugin, row));
                                                            returnToPlayer(
                                                                    player,
                                                                    List.of(held.item.clone()));
                                                            guard.delivered();
                                                            if (villager.isValid()
                                                                    && held.recipeIndex >= 0
                                                                    && held.recipeIndex
                                                                            < villager
                                                                                    .getRecipeCount()) {
                                                                MerchantRecipe r =
                                                                        villager
                                                                                .getRecipes()
                                                                                .get(
                                                                                        held
                                                                                                .recipeIndex);
                                                                VillagerVanillaAdjust
                                                                        .afterSuccessfulTrade(
                                                                                villager,
                                                                                player,
                                                                                held.recipeIndex,
                                                                                r);
                                                                afterTraderPurchase(
                                                                        player,
                                                                        villager,
                                                                        r,
                                                                        held.amountMinor);
                                                                player.sendMessage(
                                                                        (barterTrade
                                                                                        ? "交換完了 "
                                                                                        : "購入完了 ")
                                                                                + held.item
                                                                                        .getType()
                                                                                        .name()
                                                                                + " ×"
                                                                                + held.item
                                                                                        .getAmount()
                                                                                + " uses "
                                                                                + r.getUses()
                                                                                + "/"
                                                                                + r.getMaxUses());
                                                                refreshGui(player, villager);
                                                            }
                                                        } finally {
                                                            finishPlayerAndRecipe(
                                                                    player.getUniqueId(),
                                                                    villagerId,
                                                                    recipeIndex);
                                                        }
                                                    });
                                } catch (RuntimeException ex) {
                                    finishPlayerAndRecipe(
                                            player.getUniqueId(), villagerId, recipeIndex);
                                    boolean captureOk =
                                            capErr == null
                                                    && cap != null
                                                    && cap.errorCode() == FuguErrorCode.OK;
                                    if (plugin.returnStore() != null) {
                                        boolean ok = true;
                                        if (captureOk) {
                                            ok = plugin.returnStore()
                                                    .enqueueAll(
                                                            player.getUniqueId(),
                                                            List.of(held.item.clone()));
                                        } else if (barterTrade) {
                                            ok = plugin.returnStore()
                                                    .enqueueAll(
                                                            player.getUniqueId(), barterRollback);
                                        }
                                        if (!ok) {
                                            plugin.getLogger()
                                                    .severe(
                                                            "villager purchase return enqueue failed player="
                                                                    + player.getUniqueId());
                                        }
                                    }
                                    plugin.getLogger()
                                            .log(
                                                    java.util.logging.Level.WARNING,
                                                    "villager capture callback failed player="
                                                            + player.getUniqueId(),
                                                    ex);
                                }
                            });
        } catch (RuntimeException ex) {
            if (guard.stage() == SettlementGuard.Stage.DELIVERED) {
                plugin.getLogger()
                        .log(
                                java.util.logging.Level.SEVERE,
                                "villager post-delivery failure",
                                ex);
            } else {
                guard.compensated();
                if (barterTrade) {
                    returnToPlayer(player, barterRollback);
                }
                release(currency, ctx, held.holdOp, player, "決済失敗（材料は返却）");
            }
            finishPlayerAndRecipe(player.getUniqueId(), villagerId, recipeIndex);
        }
    }

    private void finishPlayerAndRecipe(UUID playerId, UUID villagerId, int recipeIndex) {
        recipeLocks.release(villagerId, recipeIndex, playerId);
        inFlight.remove(playerId);
    }

    private void releaseAsyncQuiet(
            CurrencyService currency, ControlContext ctx, OperationId holdOp) {
        try {
            currency.releaseHoldAsync(
                    new CurrencyService.ReleaseRequest(
                            new IdempotencyKey("villager-rel-" + holdOp.value()), holdOp, ctx));
        } catch (RuntimeException ignored) {
            // hold will expire
        }
    }

    private void returnToPlayer(Player player, List<ItemStack> items) {
        VillagerReturnStore store = plugin.returnStore();
        if (store != null) {
            if (!store.returnOrStore(player, items)) {
                plugin.getLogger()
                        .severe("villager purchase returnOrStore persist failed player=" + player.getUniqueId());
            }
            return;
        }
        for (ItemStack stack : items) {
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack.clone());
            leftover.values()
                    .forEach(
                            over ->
                                    player.getWorld()
                                            .dropItemNaturally(player.getLocation(), over));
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
