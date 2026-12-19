package dev.fugu.villager;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.plugin.RegisteredServiceProvider;

public final class VillagerPurchaseService {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");

    private final FuguVillagerBridgePlugin plugin;
    private final VillagerPricing pricing;
    private final VillagerBarter barter;
    private final CurrencyId currencyId;
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();

    public VillagerPurchaseService(FuguVillagerBridgePlugin plugin) {
        this.plugin = plugin;
        this.pricing = new VillagerPricing(plugin);
        this.barter = new VillagerBarter(pricing);
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
    }

    public VillagerPricing pricing() {
        return pricing;
    }

    public VillagerBarter barter() {
        return barter;
    }

    public void tryBuy(Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (VillagerTradeGui.KIND_FIXED.equals(offer.kind())) {
            tryFixedOffer(player, holder, offer);
        } else if (VillagerTradeGui.KIND_FUGU_POTION.equals(offer.kind())) {
            tryFuguPotionOffer(player, holder, offer);
        } else if (VillagerTradeGui.KIND_FUGU_COOKING.equals(offer.kind())) {
            tryFuguCookingOffer(player, holder, offer);
        } else if (VillagerTradeGui.KIND_EQUIPMENT.equals(offer.kind())) {
            tryEquipmentOffer(player, holder, offer);
        } else if (VillagerTradeGui.KIND_BARTER.equals(offer.kind())) {
            tryBarter(player, holder, offer);
        } else {
            tryVanillaEmeraldBuy(player, holder, offer);
        }
    }

    private void tryFixedOffer(
            Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("購入処理中です…");
            return;
        }
        boolean async = false;
        String period = TraderRestockService.dayKey(Instant.now());
        String reservedTraderId = null;
        String reservedItemKey = null;
        boolean globalReserved = false;
        boolean playerReserved = false;
        try {
            TraderDefinition def = plugin.traders().get(offer.traderId()).orElse(null);
            if (def == null
                    || offer.recipeIndex() < 0
                    || offer.recipeIndex() >= def.items().size()) {
                player.sendMessage("トレーダー商品が無効です");
                return;
            }
            TraderItem item = def.items().get(offer.recipeIndex());
            if (!item.key().equals(offer.itemKey())) {
                player.sendMessage("商品構成が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (item.isBag() && !BagSoftDep.available()) {
                player.sendMessage("バックパック機能が有効ではありません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            Optional<TraderCatalog.TraderQuote> quoted =
                    plugin.traders().quoteFixed(player, def, item);
            if (quoted.isEmpty()) {
                player.sendMessage("この商品は現在購入できません（未解放または価格未設定）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            TraderCatalog.TraderQuote live = quoted.get();
            if (!plugin.traders()
                    .matchesFixed(
                            live, offer.priceMinor(), offer.oracleVersion(), offer.source())) {
                player.sendMessage("価格が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            ItemStack fitProbe =
                    item.isBag() ? new ItemStack(Material.BUNDLE, 1) : item.createStack();
            if (!InventoryFit.canFit(player.getInventory(), fitProbe)) {
                player.sendMessage("インベントリに空きがありません");
                return;
            }
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            int maxStock = Math.max(1, item.stock());
            int playerLimit = plugin.traders().purchaseLimit(live.tier(), item.basic());
            if (!plugin.traders()
                    .tryReserveGlobalStock(def.id(), item.key(), period, maxStock)) {
                player.sendMessage("売り切れ — restock 待ち（在庫 0/" + maxStock + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            globalReserved = true;
            reservedTraderId = def.id();
            reservedItemKey = item.key();
            if (!plugin.traders()
                    .tryRecordPurchase(player, def.id(), item.key(), period, playerLimit)) {
                plugin.traders().releaseGlobalStock(def.id(), item.key(), period);
                globalReserved = false;
                int bought = plugin.traders().purchased(player, def.id(), item.key(), period);
                player.sendMessage("本日の購入上限に達しました（" + bought + "/" + playerLimit + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            playerReserved = true;

            long price = live.amountMinor();
            String idem =
                    "trader-buy-"
                            + def.id()
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + offer.recipeIndex()
                            + "-"
                            + System.currentTimeMillis()
                            + "-"
                            + UUID.randomUUID();
            player.sendMessage(
                    "購入中… "
                            + (item.isBag()
                                    ? "バックパック[" + item.normalizedBagRarity() + "]"
                                    : item.material().name())
                            + " @"
                            + pricing.formatMajor(price));
            async = true;
            eco.get()
                    .currency()
                    .postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(player.getUniqueId().toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, price),
                                    eco.get().ctx(),
                                    "trader_buy"))
                    .whenComplete(
                            (result, error) ->
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () ->
                                                            afterFixedBuy(
                                                                    player,
                                                                    holder,
                                                                    def,
                                                                    item,
                                                                    period,
                                                                    price,
                                                                    result,
                                                                    error)));
        } catch (RuntimeException ex) {
            async = false;
            if (playerReserved) {
                plugin.traders().releasePurchase(player, reservedTraderId, reservedItemKey, period);
            }
            if (globalReserved) {
                plugin.traders().releaseGlobalStock(reservedTraderId, reservedItemKey, period);
            }
            plugin.getLogger().log(Level.WARNING, "fixed trader purchase failed", ex);
            player.sendMessage("購入処理に失敗しました");
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    private void afterFixedBuy(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            TraderItem item,
            String period,
            long priceMinor,
            CurrencyService.PostingResult result,
            Throwable error) {
        try {
            boolean chargeOk =
                    error == null && result != null && result.errorCode() == FuguErrorCode.OK;
            if (!chargeOk) {
                plugin.traders().releasePurchase(player, def.id(), item.key(), period);
                plugin.traders().releaseGlobalStock(def.id(), item.key(), period);
                if (player.isOnline()) {
                    FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                    player.sendMessage(
                            code == FuguErrorCode.VALIDATION_FAILED
                                    ? "残高が足りません"
                                    : "購入できません: " + code.name());
                    plugin.tradeGui().refresh(player, holder);
                }
                return;
            }
            if (!player.isOnline()) {
                plugin.traders().releasePurchase(player, def.id(), item.key(), period);
                plugin.traders().releaseGlobalStock(def.id(), item.key(), period);
                refund(player.getUniqueId(), priceMinor, "trader_buy_refund");
                return;
            }
            ItemStack give =
                    item.isBag()
                            ? BagSoftDep.createEmptyBag(item.normalizedBagRarity())
                            : item.createStack();
            if (give == null) {
                plugin.traders().releasePurchase(player, def.id(), item.key(), period);
                plugin.traders().releaseGlobalStock(def.id(), item.key(), period);
                refund(player.getUniqueId(), priceMinor, "trader_buy_refund");
                player.sendMessage("商品を生成できなかったため返金しました");
                return;
            }
            if (!item.isBag() && item.enchantment() != null) {
                give = TraderEnchantments.stampTraderBought(give);
            }
            deliverItem(player, give);
            if (shouldRecordBuyTradeLog(item)) {
                VillagerTradeLogDecision.afterCapture(
                                true,
                                VillagerPricing.targetId(give),
                                give.getAmount(),
                                priceMinor)
                        .ifPresent(row -> ItemTradeLogHook.record(plugin, row));
            }
            plugin.traders().addReputation(player, def.id(), 1);
            recordDailyProgress(player, priceMinor);
            if (item.isBag()) {
                player.sendMessage(
                        Component.text("購入完了 ")
                                .append(BagSoftDep.displayName(item.normalizedBagRarity()))
                                .append(Component.text(" ×1  -" + pricing.formatMajor(priceMinor))));
            } else {
                player.sendMessage(
                        "購入完了 "
                                + give.getType().name()
                                + " ×"
                                + give.getAmount()
                                + "  -"
                                + pricing.formatMajor(priceMinor)
                                + " ふぐコイン");
            }
            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.2f);
            try {
                AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH5_SHOP);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action
            }
            plugin.tradeGui().refresh(player, holder);
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private void tryFuguPotionOffer(
            Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("購入処理中です…");
            return;
        }
        boolean async = false;
        String period = TraderRestockService.dayKey(Instant.now());
        String traderId = offer.traderId();
        String kindId = offer.potionKind();
        String itemKey = TraderPotionRules.itemKey(kindId);
        boolean globalReserved = false;
        boolean playerReserved = false;
        try {
            TraderDefinition def = plugin.traders().get(traderId).orElse(null);
            if (def == null || !def.includeFuguPotions() || !PotionSoftDep.available()) {
                player.sendMessage("このポーションは現在購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            int tier = plugin.traders().tier(player, def.id());
            long currentBuyMinor = plugin.traders().quoteFuguPotionMinor(player, def, kindId);
            if (!TraderPotionRules.priceMatches(offer.priceMinor(), currentBuyMinor)) {
                player.sendMessage("価格が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            ItemStack probe = PotionSoftDep.create(kindId, 1);
            if (probe == null) {
                player.sendMessage("このポーションは購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (!InventoryFit.canFit(player.getInventory(), probe)) {
                player.sendMessage("インベントリに空きがありません");
                return;
            }
            if (PotionSoftDep.isAlchemyCauldronKind(kindId)) {
                // B-238: alchemy furnace is equipment — coordinator quote/commit + Core mail only.
                async =
                        buyEquipmentClassic(
                                player,
                                holder,
                                def,
                                "fugu-potions",
                                "EQ:fugu-potions:alchemy_cauldron",
                                PotionSoftDep.displayName(kindId),
                                "");
                return;
            }
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            int maxStock = TraderPotionRules.DEFAULT_STOCK;
            int playerLimit =
                    plugin.traders().purchaseLimit(tier, TraderPotionRules.DEFAULT_BASIC);
            if (!plugin.traders().tryReserveGlobalStock(def.id(), itemKey, period, maxStock)) {
                player.sendMessage("売り切れ — restock 待ち（在庫 0/" + maxStock + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            globalReserved = true;
            if (!plugin.traders()
                    .tryRecordPurchase(player, def.id(), itemKey, period, playerLimit)) {
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                globalReserved = false;
                int bought = plugin.traders().purchased(player, def.id(), itemKey, period);
                player.sendMessage("本日の購入上限に達しました（" + bought + "/" + playerLimit + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            playerReserved = true;

            String idem =
                    "trader-potion-buy-"
                            + def.id()
                            + "-"
                            + kindId
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + System.currentTimeMillis()
                            + "-"
                            + UUID.randomUUID();
            player.sendMessage(
                    "購入中… "
                            + PotionSoftDep.displayName(kindId)
                            + " @"
                            + pricing.formatMajor(currentBuyMinor));
            async = true;
            eco.get()
                    .currency()
                    .postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(player.getUniqueId().toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, currentBuyMinor),
                                    eco.get().ctx(),
                                    "trader_buy"))
                    .whenComplete(
                            (result, error) ->
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () ->
                                                            afterFuguPotionBuy(
                                                                    player,
                                                                    holder,
                                                                    def,
                                                                    kindId,
                                                                    itemKey,
                                                                    period,
                                                                    currentBuyMinor,
                                                                    result,
                                                                    error)));
        } catch (RuntimeException ex) {
            async = false;
            if (playerReserved) {
                plugin.traders().releasePurchase(player, traderId, itemKey, period);
            }
            if (globalReserved) {
                plugin.traders().releaseGlobalStock(traderId, itemKey, period);
            }
            plugin.getLogger().log(Level.WARNING, "potion purchase failed", ex);
            player.sendMessage("購入処理に失敗しました");
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    private void afterFuguPotionBuy(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            String kindId,
            String itemKey,
            String period,
            long priceMinor,
            CurrencyService.PostingResult result,
            Throwable error) {
        try {
            boolean chargeOk =
                    error == null && result != null && result.errorCode() == FuguErrorCode.OK;
            if (!chargeOk) {
                plugin.traders().releasePurchase(player, def.id(), itemKey, period);
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                if (player.isOnline()) {
                    FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                    player.sendMessage(
                            code == FuguErrorCode.VALIDATION_FAILED
                                    ? "残高が足りません"
                                    : "購入できません: " + code.name());
                    plugin.tradeGui().refresh(player, holder);
                }
                return;
            }
            if (!player.isOnline()) {
                plugin.traders().releasePurchase(player, def.id(), itemKey, period);
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                refund(player.getUniqueId(), priceMinor, "trader_buy_refund");
                return;
            }
            ItemStack give = PotionSoftDep.create(kindId, 1);
            if (give == null) {
                plugin.traders().releasePurchase(player, def.id(), itemKey, period);
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                refund(player.getUniqueId(), priceMinor, "trader_buy_refund");
                player.sendMessage("ポーションを生成できなかったため返金しました");
                return;
            }
            deliverItem(player, give);
            plugin.traders().addReputation(player, def.id(), 1);
            recordDailyProgress(player, priceMinor);
            player.sendMessage(
                    "購入完了 "
                            + PotionSoftDep.displayName(kindId)
                            + " ×1  -"
                            + pricing.formatMajor(priceMinor)
                            + " ふぐコイン");
            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.2f);
            try {
                AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH5_SHOP);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action
            }
            plugin.tradeGui().refresh(player, holder);
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private void tryFuguCookingOffer(
            Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("購入処理中です…");
            return;
        }
        boolean async = false;
        String period = TraderRestockService.dayKey(Instant.now());
        String traderId = offer.traderId();
        String utensilId = offer.cookingUtensil();
        String itemKey = TraderCookingRules.itemKey(utensilId);
        boolean globalReserved = false;
        boolean playerReserved = false;
        try {
            TraderDefinition def = plugin.traders().get(traderId).orElse(null);
            if (def == null || !def.includeFuguCooking() || !CookingSoftDep.available()) {
                player.sendMessage("この調理器具は現在購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            int tier = plugin.traders().tier(player, def.id());
            // Fixed list price only: no tier discount, no AI haggle discount (0% by design).
            long currentBuyMinor = plugin.traders().quoteFuguCookingMinor(player, def, utensilId);
            if (!TraderCookingRules.priceMatches(offer.priceMinor(), currentBuyMinor)) {
                player.sendMessage("価格が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            ItemStack probe = CookingSoftDep.createUtensil(utensilId);
            if (probe == null) {
                player.sendMessage("この調理器具は購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (!InventoryFit.canFit(player.getInventory(), probe)) {
                player.sendMessage("インベントリに空きがありません");
                return;
            }
            if (CookingSoftDep.isEquipmentUtensil(utensilId)) {
                // B-238: utensils are equipment — coordinator quote/commit + Core mail only
                // (no direct charge, no direct delivery, fail-closed without a provider).
                async =
                        buyEquipmentClassic(
                                player,
                                holder,
                                def,
                                "fugu-cooking",
                                CookingSoftDep.equipmentStableKey(utensilId),
                                CookingSoftDep.displayName(utensilId),
                                "");
                return;
            }
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            int maxStock = TraderCookingRules.DEFAULT_STOCK;
            int playerLimit =
                    plugin.traders().purchaseLimit(tier, TraderCookingRules.DEFAULT_BASIC);
            if (!plugin.traders().tryReserveGlobalStock(def.id(), itemKey, period, maxStock)) {
                player.sendMessage("売り切れ — restock 待ち（在庫 0/" + maxStock + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            globalReserved = true;
            if (!plugin.traders()
                    .tryRecordPurchase(player, def.id(), itemKey, period, playerLimit)) {
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                globalReserved = false;
                int bought = plugin.traders().purchased(player, def.id(), itemKey, period);
                player.sendMessage("本日の購入上限に達しました（" + bought + "/" + playerLimit + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            playerReserved = true;

            String idem =
                    "trader-cooking-buy-"
                            + def.id()
                            + "-"
                            + utensilId
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + System.currentTimeMillis()
                            + "-"
                            + UUID.randomUUID();
            player.sendMessage(
                    "購入中… "
                            + CookingSoftDep.displayName(utensilId)
                            + " @"
                            + pricing.formatMajor(currentBuyMinor));
            async = true;
            eco.get()
                    .currency()
                    .postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(player.getUniqueId().toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, currentBuyMinor),
                                    eco.get().ctx(),
                                    "trader_buy"))
                    .whenComplete(
                            (result, error) ->
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () ->
                                                            afterFuguCookingBuy(
                                                                    player,
                                                                    holder,
                                                                    def,
                                                                    utensilId,
                                                                    itemKey,
                                                                    period,
                                                                    currentBuyMinor,
                                                                    result,
                                                                    error)));
        } catch (RuntimeException ex) {
            async = false;
            if (playerReserved) {
                plugin.traders().releasePurchase(player, traderId, itemKey, period);
            }
            if (globalReserved) {
                plugin.traders().releaseGlobalStock(traderId, itemKey, period);
            }
            plugin.getLogger().log(Level.WARNING, "cooking utensil purchase failed", ex);
            player.sendMessage("購入処理に失敗しました");
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    private void afterFuguCookingBuy(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            String utensilId,
            String itemKey,
            String period,
            long priceMinor,
            CurrencyService.PostingResult result,
            Throwable error) {
        try {
            boolean chargeOk =
                    error == null && result != null && result.errorCode() == FuguErrorCode.OK;
            if (!chargeOk) {
                plugin.traders().releasePurchase(player, def.id(), itemKey, period);
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                if (player.isOnline()) {
                    FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                    player.sendMessage(
                            code == FuguErrorCode.VALIDATION_FAILED
                                    ? "残高が足りません"
                                    : "購入できません: " + code.name());
                    plugin.tradeGui().refresh(player, holder);
                }
                return;
            }
            if (!player.isOnline()) {
                plugin.traders().releasePurchase(player, def.id(), itemKey, period);
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                refund(player.getUniqueId(), priceMinor, "trader_buy_refund");
                return;
            }
            ItemStack give = CookingSoftDep.createUtensil(utensilId);
            if (give == null) {
                plugin.traders().releasePurchase(player, def.id(), itemKey, period);
                plugin.traders().releaseGlobalStock(def.id(), itemKey, period);
                refund(player.getUniqueId(), priceMinor, "trader_buy_refund");
                player.sendMessage("調理器具を生成できなかったため返金しました");
                return;
            }
            // No Oracle trade log for fixed-price SINK utensils (mirrors extreme potions).
            deliverItem(player, give);
            plugin.traders().addReputation(player, def.id(), 1);
            recordDailyProgress(player, priceMinor);
            player.sendMessage(
                    "購入完了 "
                            + CookingSoftDep.displayName(utensilId)
                            + " ×1  -"
                            + pricing.formatMajor(priceMinor)
                            + " ふぐコイン");
            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.2f);
            try {
                AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH5_SHOP);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action
            }
            plugin.tradeGui().refresh(player, holder);
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private void tryVanillaEmeraldBuy(
            Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("購入処理中です…");
            return;
        }
        boolean async = false;
        try {
            Entity entity =
                    offer.villagerId() == null ? null : Bukkit.getEntity(offer.villagerId());
            if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
                player.sendMessage("村人が見つかりません");
                player.closeInventory();
                return;
            }
            if (plugin.traders().definition(villager).isPresent()) {
                player.sendMessage("固定トレーダーの取引形式が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (offer.recipeIndex() < 0 || offer.recipeIndex() >= villager.getRecipeCount()) {
                player.sendMessage("取引枠が無効です");
                return;
            }
            MerchantRecipe recipe = villager.getRecipes().get(offer.recipeIndex());
            if (!VillagerPricing.isEmeraldBuy(recipe)) {
                player.sendMessage("この枠はコイン購入対象外です");
                return;
            }
            VillagerPricing.Quote live = pricing.priceOf(villager, player, recipe);
            if (live.soldOut()) {
                player.sendMessage(
                        "売り切れ — バニラ restock 待ち（uses "
                                + live.uses()
                                + "/"
                                + live.maxUses()
                                + "）");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (!pricing.matches(
                    villager,
                    player,
                    recipe,
                    offer.priceMinor(),
                    offer.oracleVersion(),
                    offer.source())) {
                player.sendMessage("価格が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            ItemStack result = recipe.getResult().clone();
            if (!InventoryFit.canFit(player.getInventory(), result)) {
                player.sendMessage("インベントリに空きがありません");
                return;
            }
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            String idem =
                    "villager-"
                            + offer.villagerId()
                            + "-"
                            + offer.recipeIndex()
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + System.currentTimeMillis()
                            + "-"
                            + UUID.randomUUID();
            player.sendMessage(
                    "購入中… "
                            + result.getType().name()
                            + " @"
                            + pricing.formatMajor(offer.priceMinor())
                            + " ("
                            + offer.source()
                            + ")");
            async = true;
            eco.get()
                    .currency()
                    .postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(player.getUniqueId().toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, offer.priceMinor()),
                                    eco.get().ctx(),
                                    "villager_oracle_buy"))
                    .whenComplete(
                            (posting, error) ->
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () ->
                                                            afterVanillaEmeraldBuy(
                                                                    player,
                                                                    holder,
                                                                    offer,
                                                                    result,
                                                                    posting,
                                                                    error)));
        } catch (RuntimeException ex) {
            async = false;
            plugin.getLogger().log(Level.WARNING, "vanilla villager buy failed", ex);
            player.sendMessage("購入処理に失敗しました");
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    private void afterVanillaEmeraldBuy(
            Player player,
            TraderGuiHolder holder,
            VillagerTradeGui.OfferMeta offer,
            ItemStack result,
            CurrencyService.PostingResult posting,
            Throwable error) {
        try {
            boolean chargeOk =
                    error == null && posting != null && posting.errorCode() == FuguErrorCode.OK;
            if (!chargeOk) {
                if (player.isOnline()) {
                    FuguErrorCode code =
                            posting == null ? FuguErrorCode.INTERNAL : posting.errorCode();
                    player.sendMessage(
                            code == FuguErrorCode.VALIDATION_FAILED
                                    ? "残高が足りません"
                                    : "失敗: " + code.name());
                }
                return;
            }
            if (!player.isOnline()) {
                refund(player.getUniqueId(), offer.priceMinor(), "villager_oracle_buy_refund");
                return;
            }
            Entity entity =
                    offer.villagerId() == null ? null : Bukkit.getEntity(offer.villagerId());
            if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
                refund(player.getUniqueId(), offer.priceMinor(), "villager_oracle_buy_refund");
                player.sendMessage("失敗: 村人消失（返金しました）");
                return;
            }
            if (offer.recipeIndex() < 0 || offer.recipeIndex() >= villager.getRecipeCount()) {
                refund(player.getUniqueId(), offer.priceMinor(), "villager_oracle_buy_refund");
                player.sendMessage("失敗: 取引枠が変更されたため返金しました");
                return;
            }
            if (shouldRecordBuyTradeLog(pricing, result)) {
                VillagerTradeLogDecision.afterCapture(
                                true,
                                VillagerPricing.targetId(result),
                                result.getAmount(),
                                offer.priceMinor())
                        .ifPresent(row -> ItemTradeLogHook.record(plugin, row));
            }
            ItemStack delivered = TraderEnchantments.stampTraderBought(result);
            deliverItem(player, delivered);
            MerchantRecipe r = villager.getRecipes().get(offer.recipeIndex());
            VillagerVanillaAdjust.afterSuccessfulTrade(villager, player, offer.recipeIndex(), r);
            player.sendMessage(
                    "購入完了 "
                            + result.getType().name()
                            + " ×"
                            + result.getAmount()
                            + " uses "
                            + r.getUses()
                            + "/"
                            + r.getMaxUses());
            try {
                AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH5_SHOP);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action
            }
            plugin.tradeGui().refresh(player, holder);
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private void tryBarter(
            Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("交換処理中です…");
            return;
        }
        boolean async = false;
        List<ItemStack> consumed = List.of();
        Location dropAt = player.getLocation().clone();
        try {
            Entity entity =
                    offer.villagerId() == null ? null : Bukkit.getEntity(offer.villagerId());
            if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
                player.sendMessage("村人が見つかりません");
                player.closeInventory();
                return;
            }
            if (offer.recipeIndex() < 0 || offer.recipeIndex() >= villager.getRecipeCount()) {
                player.sendMessage("取引枠が無効です");
                return;
            }
            MerchantRecipe recipe = villager.getRecipes().get(offer.recipeIndex());
            if (!VillagerBarter.isBarter(recipe)) {
                player.sendMessage("この枠はぶつぶつ対象外です");
                return;
            }
            VillagerBarter.Quote live = barter.priceOf(villager, player, recipe);
            if (live.soldOut()) {
                player.sendMessage("売り切れ — バニラ restock 待ち");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (!barter.matches(live, offer.priceMinor(), offer.oracleVersion(), offer.source())) {
                player.sendMessage("条件が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            List<ItemStack> give = live.give();
            if (!VillagerBarter.hasItems(player.getInventory(), give)) {
                player.sendMessage("材料不足: " + VillagerBarter.formatGive(give));
                return;
            }
            ItemStack result = recipe.getResult().clone();
            if (!InventoryFit.canFit(player.getInventory(), result)) {
                player.sendMessage("インベントリに空きがありません");
                return;
            }
            long coin = live.coinMinor();
            if (coin <= 0) {
                settleItemOnly(player, holder, villager, offer.recipeIndex(), give, result);
                return;
            }
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            consumed = VillagerBarter.removeItems(player.getInventory(), give);
            if (consumed.isEmpty()) {
                player.sendMessage("材料不足: " + VillagerBarter.formatGive(give));
                return;
            }
            String idem =
                    "villager-barter-"
                            + offer.villagerId()
                            + "-"
                            + offer.recipeIndex()
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + System.currentTimeMillis()
                            + "-"
                            + UUID.randomUUID();
            player.sendMessage(
                    "交換中… 渡す "
                            + VillagerBarter.formatGive(give)
                            + " +コイン "
                            + pricing.formatMajor(coin));
            List<ItemStack> consumedCopy = consumed;
            async = true;
            eco.get()
                    .currency()
                    .postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(player.getUniqueId().toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, coin),
                                    eco.get().ctx(),
                                    "villager_barter"))
                    .whenComplete(
                            (posting, error) ->
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () ->
                                                            afterBarter(
                                                                    player,
                                                                    holder,
                                                                    offer,
                                                                    result,
                                                                    consumedCopy,
                                                                    coin,
                                                                    dropAt,
                                                                    posting,
                                                                    error)));
        } catch (RuntimeException ex) {
            async = false;
            if (!consumed.isEmpty()) {
                returnToPlayer(player, dropAt, consumed);
            }
            plugin.getLogger().log(Level.WARNING, "barter failed", ex);
            player.sendMessage("交換処理に失敗しました");
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    private void settleItemOnly(
            Player player,
            TraderGuiHolder holder,
            AbstractVillager villager,
            int recipeIndex,
            List<ItemStack> give,
            ItemStack result) {
        List<ItemStack> consumed = VillagerBarter.removeItems(player.getInventory(), give);
        if (consumed.isEmpty()) {
            player.sendMessage("交換失敗: 材料不足");
            return;
        }
        ItemStack delivered = TraderEnchantments.stampTraderBought(result);
        deliverItem(player, delivered);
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
        try {
            AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH5_SHOP);
        } catch (Throwable ignored) {
            // guide is optional; never affect the primary action
        }
        plugin.tradeGui().refresh(player, holder);
    }

    private void afterBarter(
            Player player,
            TraderGuiHolder holder,
            VillagerTradeGui.OfferMeta offer,
            ItemStack result,
            List<ItemStack> consumed,
            long coinMinor,
            Location dropAt,
            CurrencyService.PostingResult posting,
            Throwable error) {
        try {
            boolean chargeOk =
                    error == null && posting != null && posting.errorCode() == FuguErrorCode.OK;
            if (!chargeOk) {
                returnToPlayer(player, dropAt, consumed);
                if (player.isOnline()) {
                    FuguErrorCode code =
                            posting == null ? FuguErrorCode.INTERNAL : posting.errorCode();
                    player.sendMessage(
                            code == FuguErrorCode.VALIDATION_FAILED
                                    ? "失敗: 残高不足（材料は返却）"
                                    : "失敗: 決済失敗（材料は返却） " + code.name());
                }
                return;
            }
            if (!player.isOnline()) {
                returnToPlayer(player, dropAt, consumed);
                refund(player.getUniqueId(), coinMinor, "villager_barter_refund");
                return;
            }
            Entity entity =
                    offer.villagerId() == null ? null : Bukkit.getEntity(offer.villagerId());
            if (!(entity instanceof AbstractVillager villager) || !villager.isValid()) {
                returnToPlayer(player, dropAt, consumed);
                refund(player.getUniqueId(), coinMinor, "villager_barter_refund");
                player.sendMessage("失敗: 村人消失（コインと材料は返却）");
                return;
            }
            if (offer.recipeIndex() < 0 || offer.recipeIndex() >= villager.getRecipeCount()) {
                returnToPlayer(player, dropAt, consumed);
                refund(player.getUniqueId(), coinMinor, "villager_barter_refund");
                player.sendMessage("失敗: 取引枠が変更されたため返金・返却しました");
                return;
            }
            if (shouldRecordBuyTradeLog(pricing, result)) {
                VillagerTradeLogDecision.afterCapture(
                                true, VillagerPricing.targetId(result), result.getAmount(), coinMinor)
                        .ifPresent(row -> ItemTradeLogHook.record(plugin, row));
            }
            ItemStack delivered = TraderEnchantments.stampTraderBought(result);
            deliverItem(player, delivered);
            MerchantRecipe r = villager.getRecipes().get(offer.recipeIndex());
            VillagerVanillaAdjust.afterSuccessfulTrade(villager, player, offer.recipeIndex(), r);
            player.sendMessage(
                    "交換完了 "
                            + result.getType().name()
                            + " ×"
                            + result.getAmount()
                            + " uses "
                            + r.getUses()
                            + "/"
                            + r.getMaxUses());
            try {
                AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH5_SHOP);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action
            }
            plugin.tradeGui().refresh(player, holder);
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    private void deliverItem(Player player, ItemStack item) {
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(item.clone());
        if (!leftover.isEmpty()) {
            leftover.values()
                    .forEach(
                            stack ->
                                    player.getWorld()
                                            .dropItemNaturally(player.getLocation(), stack));
            player.sendMessage("インベントリがいっぱいのため、はみ出した分を足元に落としました");
        }
    }

    private void returnToPlayer(Player player, Location dropAt, List<ItemStack> items) {
        for (ItemStack stack : items) {
            if (player.isOnline()) {
                Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack.clone());
                leftover.values()
                        .forEach(
                                over ->
                                        player.getWorld()
                                                .dropItemNaturally(player.getLocation(), over));
            } else if (dropAt != null && dropAt.getWorld() != null) {
                dropAt.getWorld().dropItemNaturally(dropAt, stack.clone());
            }
        }
    }

    private void recordDailyProgress(Player player, long amountMinor) {
        var daily = plugin.dailyProgress();
        if (daily == null) {
            return;
        }
        PlayerId playerId = new PlayerId(player.getUniqueId().toString());
        daily.onObjective(playerId, "trader_buy", 1);
        long divisor = TraderBuybackMath.pow10(plugin.traders().scale());
        int coins = (int) Math.min(Integer.MAX_VALUE, amountMinor / Math.max(1L, divisor));
        if (coins > 0) {
            daily.onObjective(playerId, "trader_spend", coins);
        }
    }

    private void refund(UUID playerId, long totalMinor, String reason) {
        if (totalMinor <= 0L) {
            return;
        }
        Optional<ActiveEco> eco = economy();
        if (eco.isEmpty()) {
            plugin.getLogger()
                    .warning(
                            "refund skipped because economy is unavailable player="
                                    + playerId
                                    + " minor="
                                    + totalMinor
                                    + " reason="
                                    + reason);
            return;
        }
        try {
            eco.get()
                    .currency()
                    .postSourceRewardAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(
                                            "villager-refund-"
                                                    + System.nanoTime()
                                                    + "-"
                                                    + UUID.randomUUID()),
                                    new PlayerId(playerId.toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, totalMinor),
                                    eco.get().ctx(),
                                    reason))
                    .whenComplete(
                            (res, err) -> {
                                if (err != null) {
                                    plugin.getLogger()
                                            .log(
                                                    Level.WARNING,
                                                    "refund failed player="
                                                            + playerId
                                                            + " minor="
                                                            + totalMinor
                                                            + " reason="
                                                            + reason,
                                                    err);
                                } else if (res == null || res.errorCode() != FuguErrorCode.OK) {
                                    plugin.getLogger()
                                            .warning(
                                                    "refund rejected player="
                                                            + playerId
                                                            + " minor="
                                                            + totalMinor
                                                            + " reason="
                                                            + reason
                                                            + " code="
                                                            + (res == null
                                                                    ? "null"
                                                                    : res.errorCode()));
                                }
                            });
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "refund post threw player="
                                    + playerId
                                    + " minor="
                                    + totalMinor
                                    + " reason="
                                    + reason,
                            ex);
        }
    }

    public record CompanionBuyResult(boolean ok, String message, String itemName, long priceMinor) {}

    public long playerBalanceMinor(Player player) {
        if (player == null) {
            return 0L;
        }
        Optional<ActiveEco> eco = economy();
        if (eco.isEmpty()) {
            return 0L;
        }
        try {
            CurrencyService.BalanceResult res =
                    eco.get()
                            .currency()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(player.getUniqueId().toString()),
                                            currencyId,
                                            eco.get().ctx()));
            if (res != null && res.errorCode() == FuguErrorCode.OK && res.balance().isPresent()) {
                return res.balance().get().amountMinor();
            }
        } catch (RuntimeException ignored) {
            // fall through
        }
        return 0L;
    }

    public void tryCompanionBuy(
            Player player,
            TraderDefinition def,
            int index,
            int quantity,
            Consumer<CompanionBuyResult> onDone) {
        if (player == null || def == null) {
            if (onDone != null) {
                onDone.accept(new CompanionBuyResult(false, "トレーダーが無効です", "", 0L));
            }
            return;
        }
        int qty = Math.max(1, Math.min(16, quantity));
        List<TraderItem> items = def.items();
        List<String> potions =
                def.includeFuguPotions() && PotionSoftDep.available()
                        ? PotionSoftDep.pricedKinds()
                        : List.of();
        // Dedup: utensils supplied by the registry are represented once as equipment entries
        // (handled by itemKey in ShopCompanionBridge), never in this legacy cooking section.
        TraderEquipmentRegistry registry = plugin.equipmentRegistry();
        List<String> cooking =
                TraderEquipmentRegistry.displayedCookingUtensils(
                        def.includeFuguCooking(),
                        CookingSoftDep.available(),
                        CookingSoftDep.available() ? CookingSoftDep.utensilIds() : List.of(),
                        registry == null ? List.of() : registry.offersForTrader(def.id()));
        if (index < 0 || index >= items.size() + potions.size() + cooking.size()) {
            if (onDone != null) {
                onDone.accept(new CompanionBuyResult(false, "商品が見つかりません", "", 0L));
            }
            return;
        }
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            if (onDone != null) {
                onDone.accept(new CompanionBuyResult(false, "購入処理中です…", "", 0L));
            }
            return;
        }
        boolean async = false;
        String period = TraderRestockService.dayKey(Instant.now());
        boolean isPotion = index >= items.size() && index < items.size() + potions.size();
        boolean isCooking = index >= items.size() + potions.size();
        TraderItem fixedItem = (isPotion || isCooking) ? null : items.get(index);
        String potionKindId = isPotion ? potions.get(index - items.size()) : null;
        String cookingUtensilId =
                isCooking ? cooking.get(index - items.size() - potions.size()) : null;
        String itemKey =
                isPotion
                        ? TraderPotionRules.itemKey(potionKindId)
                        : isCooking
                                ? TraderCookingRules.itemKey(cookingUtensilId)
                                : fixedItem.key();
        String itemName =
                isPotion
                        ? PotionSoftDep.displayName(potionKindId)
                        : isCooking
                                ? CookingSoftDep.displayName(cookingUtensilId)
                                : (fixedItem.isBag()
                                        ? "バックパック[" + fixedItem.normalizedBagRarity() + "]"
                                        : fixedItem.material().name());
        int reservedGlobal = 0;
        int reservedPlayer = 0;
        try {
            long unitPrice;
            int tier = plugin.traders().tier(player, def.id());
            boolean basic;
            int maxStock;
            ItemStack fitProbe;
            if (isPotion) {
                unitPrice = plugin.traders().quoteFuguPotionMinor(player, def, potionKindId);
                if (unitPrice < 1L) {
                    finishBuy(onDone, false, "このポーションは現在購入できません", itemName, 0L);
                    return;
                }
                basic = TraderPotionRules.DEFAULT_BASIC;
                maxStock = TraderPotionRules.DEFAULT_STOCK;
                fitProbe = PotionSoftDep.create(potionKindId, 1);
                if (fitProbe == null) {
                    finishBuy(onDone, false, "このポーションは購入できません", itemName, 0L);
                    return;
                }
            } else if (isCooking) {
                // Fixed list price only: no tier discount, no AI haggle discount (0% by design).
                unitPrice = plugin.traders().quoteFuguCookingMinor(player, def, cookingUtensilId);
                if (unitPrice < 1L) {
                    finishBuy(onDone, false, "この調理器具は現在購入できません", itemName, 0L);
                    return;
                }
                basic = TraderCookingRules.DEFAULT_BASIC;
                maxStock = TraderCookingRules.DEFAULT_STOCK;
                fitProbe = CookingSoftDep.createUtensil(cookingUtensilId);
                if (fitProbe == null) {
                    finishBuy(onDone, false, "この調理器具は購入できません", itemName, 0L);
                    return;
                }
            } else {
                if (fixedItem.isBag() && !BagSoftDep.available()) {
                    finishBuy(onDone, false, "バックパック機能が有効ではありません", itemName, 0L);
                    return;
                }
                Optional<TraderCatalog.TraderQuote> quoted =
                        plugin.traders().quoteFixed(player, def, fixedItem);
                if (quoted.isEmpty()) {
                    finishBuy(onDone, false, "この商品は現在購入できません（未解放または価格未設定）", itemName, 0L);
                    return;
                }
                unitPrice = quoted.get().amountMinor();
                basic = fixedItem.basic();
                maxStock = Math.max(1, fixedItem.stock());
                fitProbe = fixedItem.isBag() ? new ItemStack(Material.BUNDLE, 1) : fixedItem.createStack();
            }
            if (!InventoryFit.canFit(player.getInventory(), fitProbe, qty)) {
                finishBuy(onDone, false, "インベントリに空きがありません", itemName, 0L);
                return;
            }
            if (isCooking && CookingSoftDep.isEquipmentUtensil(cookingUtensilId)) {
                if (qty != 1) {
                    finishBuy(onDone, false, "設備は1個ずつ購入してください", itemName, 0L);
                    return;
                }
                async =
                        buyEquipmentCompanion(
                                player,
                                def,
                                "fugu-cooking",
                                CookingSoftDep.equipmentStableKey(cookingUtensilId),
                                itemName,
                                onDone);
                return;
            }
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                finishBuy(onDone, false, "経済が ACTIVE ではありません", itemName, 0L);
                return;
            }
            int playerLimit = plugin.traders().purchaseLimit(tier, basic);
            for (int i = 0; i < qty; i++) {
                if (!plugin.traders().tryReserveGlobalStock(def.id(), itemKey, period, maxStock)) {
                    rollbackReservations(player, def.id(), itemKey, period, reservedGlobal, reservedPlayer);
                    finishBuy(
                            onDone,
                            false,
                            reservedGlobal == 0
                                    ? "売り切れ — restock 待ち（在庫 0/" + maxStock + "）"
                                    : "全体在庫が足りません",
                            itemName,
                            0L);
                    return;
                }
                reservedGlobal++;
                if (!plugin.traders().tryRecordPurchase(player, def.id(), itemKey, period, playerLimit)) {
                    rollbackReservations(player, def.id(), itemKey, period, reservedGlobal, reservedPlayer);
                    int bought = plugin.traders().purchased(player, def.id(), itemKey, period);
                    finishBuy(
                            onDone,
                            false,
                            "本日の購入上限に達しました（" + bought + "/" + playerLimit + "）",
                            itemName,
                            0L);
                    return;
                }
                reservedPlayer++;
            }
            long totalPrice;
            try {
                totalPrice = Math.multiplyExact(unitPrice, (long) qty);
            } catch (ArithmeticException ex) {
                rollbackReservations(player, def.id(), itemKey, period, reservedGlobal, reservedPlayer);
                finishBuy(onDone, false, "価格計算が上限を超えました", itemName, 0L);
                return;
            }
            String idem =
                    "trader-companion-buy-"
                            + def.id()
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + index
                            + "-"
                            + System.currentTimeMillis()
                            + "-"
                            + UUID.randomUUID();
            int finalReservedGlobal = reservedGlobal;
            int finalReservedPlayer = reservedPlayer;
            async = true;
            eco.get()
                    .currency()
                    .postSinkChargeAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(player.getUniqueId().toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, totalPrice),
                                    eco.get().ctx(),
                                    "trader_buy"))
                    .whenComplete(
                            (result, error) ->
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () -> {
                                                        try {
                                                            boolean chargeOk =
                                                                    error == null
                                                                            && result != null
                                                                            && result.errorCode()
                                                                                    == FuguErrorCode.OK;
                                                            if (!chargeOk) {
                                                                rollbackReservations(
                                                                        player,
                                                                        def.id(),
                                                                        itemKey,
                                                                        period,
                                                                        finalReservedGlobal,
                                                                        finalReservedPlayer);
                                                                FuguErrorCode code =
                                                                        result == null
                                                                                ? FuguErrorCode.INTERNAL
                                                                                : result.errorCode();
                                                                String msg =
                                                                        code == FuguErrorCode.VALIDATION_FAILED
                                                                                ? "残高が足りません"
                                                                                : "購入できません: " + code.name();
                                                                finishBuy(onDone, false, msg, itemName, totalPrice);
                                                                return;
                                                            }
                                                            if (!player.isOnline()) {
                                                                rollbackReservations(
                                                                        player,
                                                                        def.id(),
                                                                        itemKey,
                                                                        period,
                                                                        finalReservedGlobal,
                                                                        finalReservedPlayer);
                                                                refund(player.getUniqueId(), totalPrice, "trader_buy_refund");
                                                                return;
                                                            }
                                                            for (int i = 0; i < qty; i++) {
                                                                ItemStack give =
                                                                        isPotion
                                                                                ? PotionSoftDep.create(potionKindId, 1)
                                                                                : isCooking
                                                                                        ? CookingSoftDep.createUtensil(cookingUtensilId)
                                                                                        : (fixedItem.isBag()
                                                                                        ? BagSoftDep.createEmptyBag(
                                                                                                fixedItem.normalizedBagRarity())
                                                                                        : fixedItem.createStack());
                                                                if (give == null) {
                                                                    rollbackReservations(
                                                                            player,
                                                                            def.id(),
                                                                            itemKey,
                                                                            period,
                                                                            finalReservedGlobal - i,
                                                                            finalReservedPlayer - i);
                                                                    long refundAmt = unitPrice * (qty - i);
                                                                    refund(player.getUniqueId(), refundAmt, "trader_buy_refund");
                                                                    finishBuy(onDone, false, "商品を生成できなかったため返金しました", itemName, totalPrice);
                                                                    return;
                                                                }
                                                                if (!isPotion
                                                                        && !isCooking
                                                                        && !fixedItem.isBag()
                                                                        && fixedItem.enchantment() != null) {
                                                                    give = TraderEnchantments.stampTraderBought(give);
                                                                }
                                                                deliverItem(player, give);
                                                                if (!isPotion && !isCooking && shouldRecordBuyTradeLog(fixedItem)) {
                                                                    VillagerTradeLogDecision.afterCapture(
                                                                                    true,
                                                                                    VillagerPricing.targetId(give),
                                                                                    give.getAmount(),
                                                                                    unitPrice)
                                                                            .ifPresent(row -> ItemTradeLogHook.record(plugin, row));
                                                                }
                                                            }
                                                            plugin.traders().addReputation(player, def.id(), qty);
                                                            recordDailyProgress(player, totalPrice);
                                                            player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.2f);
                                                            String okMsg =
                                                                    "購入完了 "
                                                                            + itemName
                                                                            + (qty > 1 ? " ×" + qty : "")
                                                                            + " -"
                                                                            + pricing.formatMajor(totalPrice)
                                                                            + " ふぐコイン";
                                                            try {
                                                                AdventureGuideSignals.markStep(
                                                                        player, AdventureGuideSteps.CH5_SHOP);
                                                            } catch (Throwable ignored) {
                                                                // guide is optional; never affect the primary action
                                                            }
                                                            finishBuy(onDone, true, okMsg, itemName, totalPrice);
                                                        } finally {
                                                            inFlight.remove(player.getUniqueId());
                                                        }
                                                    }));
        } catch (RuntimeException ex) {
            async = false;
            rollbackReservations(player, def.id(), itemKey, period, reservedGlobal, reservedPlayer);
            plugin.getLogger().log(Level.WARNING, "companion buy failed", ex);
            finishBuy(onDone, false, "購入処理に失敗しました", itemName, 0L);
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    private void rollbackReservations(
            Player player, String traderId, String itemKey, String period, int globalCount, int playerCount) {
        for (int i = 0; i < playerCount; i++) {
            plugin.traders().releasePurchase(player, traderId, itemKey, period);
        }
        for (int i = 0; i < globalCount; i++) {
            plugin.traders().releaseGlobalStock(traderId, itemKey, period);
        }
    }

    static boolean shouldRecordBuyTradeLog(TraderItem item) {
        return item != null && !item.isBag() && item.enchantment() == null;
    }

    static boolean shouldRecordBuyTradeLog(VillagerPricing pricing, ItemStack result) {
        if (result == null || InventoryFit.isAir(result.getType())) {
            return false;
        }
        long bonus = pricing == null ? 0L : pricing.enchantBonusMinor(result, result.getAmount());
        return bonus <= 0L && TraderEnchantments.effectiveEnchants(result).isEmpty();
    }

    private static void finishBuy(
            Consumer<CompanionBuyResult> onDone, boolean ok, String msg, String itemName, long priceMinor) {
        if (onDone != null) {
            onDone.accept(new CompanionBuyResult(ok, msg, itemName, priceMinor));
        }
    }

    /**
     * Classic-GUI equipment purchase (B-238 aggregation): re-resolves the registry offer,
     * pre-checks price/inventory fit, then runs the coordinator two-step quote→commit→mail
     * flow at the fixed list price with quantity 1.
     */
    private void tryEquipmentOffer(
            Player player, TraderGuiHolder holder, VillagerTradeGui.OfferMeta offer) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("購入処理中です…");
            return;
        }
        boolean async = false;
        try {
            TraderDefinition def = plugin.traders().get(offer.traderId()).orElse(null);
            String stableKey = offer.itemKey();
            String providerId = offer.equipmentProviderId();
            TraderEquipmentRegistry registry = plugin.equipmentRegistry();
            var registryOffer =
                    def == null || registry == null || providerId == null
                            ? null
                            : registry.findOffer(providerId, stableKey).orElse(null);
            if (def == null
                    || stableKey == null
                    || !stableKey.startsWith("EQ:")
                    || providerId == null
                    || !providerId.equals(offer.source())
                    || registryOffer == null) {
                player.sendMessage("この設備は現在購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (offer.priceMinor() > 0L && offer.priceMinor() != registryOffer.priceMinor()) {
                player.sendMessage("価格が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            Material probeMaterial = null;
            try {
                String rawMaterial = registryOffer.materialKey();
                int colon = rawMaterial == null ? -1 : rawMaterial.indexOf(':');
                String enumName =
                        (colon >= 0 ? rawMaterial.substring(colon + 1) : rawMaterial)
                                .toUpperCase(java.util.Locale.ROOT);
                probeMaterial = Material.matchMaterial(enumName);
            } catch (RuntimeException ignored) {
                probeMaterial = null;
            }
            ItemStack probe =
                    probeMaterial == null || probeMaterial.isAir()
                            ? null
                            : new ItemStack(probeMaterial);
            if (probe == null) {
                player.sendMessage("この設備は現在購入できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (!InventoryFit.canFit(player.getInventory(), probe)) {
                player.sendMessage("インベントリに空きがありません");
                return;
            }
            async =
                    buyEquipmentClassic(
                            player,
                            holder,
                            def,
                            providerId,
                            stableKey,
                            TraderEquipmentRegistry.equipmentDisplayName(stableKey),
                            offer.equipmentOptionArg() == null ? "" : offer.equipmentOptionArg());
        } catch (RuntimeException ex) {
            async = false;
            plugin.getLogger().log(Level.WARNING, "equipment purchase failed", ex);
            player.sendMessage("購入処理に失敗しました");
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    /**
     * B-238 two-step equipment purchase for the classic GUI: durable quote, then commit with the
     * quote id as the stable client request id. Returns {@code true} when the async chain owns
     * the in-flight slot (the finish handler releases it on the main thread).
     */
    private boolean buyEquipmentClassic(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            String providerId,
            String stableKey,
            String displayName,
            String optionArg) {
        EquipmentOrderCoordinator coordinator = plugin.equipmentCoordinator();
        var ctxOpt = plugin.activeControlContext();
        var epochOpt = plugin.currentConnectionEpoch(player.getUniqueId());
        if (coordinator == null || ctxOpt.isEmpty() || epochOpt.isEmpty()) {
            player.sendMessage("この設備は現在購入できません");
            if (holder != null) {
                plugin.tradeGui().refresh(player, holder);
            }
            return false;
        }
        ControlContext ctx = ctxOpt.get();
        long connectionEpoch = epochOpt.getAsLong();
        UUID playerUuid = player.getUniqueId();
        java.util.concurrent.atomic.AtomicLong quotedPrice = new java.util.concurrent.atomic.AtomicLong();
        coordinator
                .createEquipmentQuoteAsync(
                        new TraderEquipmentService.EquipmentQuoteRequest(
                                playerUuid,
                                providerId,
                                stableKey,
                                optionArg == null ? "" : optionArg,
                                "classic",
                                connectionEpoch,
                                0L,
                                ctx))
                .thenCompose(
                        quote -> {
                            if (quote == null || !quote.ok()) {
                                return java.util.concurrent.CompletableFuture.completedFuture(
                                        TraderEquipmentService.EquipmentPurchaseResult.rejected(
                                                quote != null && quote.rejectReasonOrNull() != null
                                                        ? quote.rejectReasonOrNull()
                                                        : dev.fugu.api.trader.EquipmentRejectReason
                                                                .QUOTE_REQUIRED_OR_EXPIRED,
                                                "QUOTE_REJECTED"));
                            }
                            quotedPrice.set(quote.priceMinor());
                            return coordinator.commitEquipmentPurchaseAsync(
                                    new TraderEquipmentService.EquipmentPurchaseRequest(
                                            playerUuid,
                                            quote.quoteIdOrNull(),
                                            quote.quoteIdOrNull(),
                                            optionArg == null ? "" : optionArg,
                                            "classic",
                                            quote.priceMinor(),
                                            quote.catalogGeneration(),
                                            quote.viewEpoch(),
                                            connectionEpoch,
                                            ctx));
                        })
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    try {
                                                        if (error == null
                                                                && result != null
                                                                && result.ok()) {
                                                            if (player.isOnline()) {
                                                                plugin.traders()
                                                                        .addReputation(player, def.id(), 1);
                                                                recordDailyProgress(
                                                                        player, quotedPrice.get());
                                                                player.sendMessage(
                                                                        "購入完了 "
                                                                                + displayName
                                                                                + " は郵便で届きます（/fugu claim）");
                                                                player.playSound(
                                                                        player.getLocation(),
                                                                        Sound.ENTITY_EXPERIENCE_ORB_PICKUP,
                                                                        0.6f,
                                                                        1.2f);
                                                            }
                                                            try {
                                                                AdventureGuideSignals.markStep(
                                                                        playerUuid, AdventureGuideSteps.CH5_SHOP);
                                                            } catch (Throwable ignored) {
                                                                // guide is optional; never affect the primary action
                                                            }
                                                        } else if (player.isOnline()) {
                                                            String code =
                                                                    error != null || result == null
                                                                            ? "RECONCILING"
                                                                            : result.rejectReasonOrNull()
                                                                                    + " / "
                                                                                    + result.outcomeCode();
                                                            player.sendMessage(
                                                                    "購入できませんでした (" + code + ")");
                                                        }
                                                        if (player.isOnline() && holder != null) {
                                                            plugin.tradeGui().refresh(player, holder);
                                                        }
                                                    } finally {
                                                        inFlight.remove(playerUuid);
                                                    }
                                                }));
        return true;
    }

    /** Companion twin of {@link #buyEquipmentClassic} reporting through the buy callback. */
    private boolean buyEquipmentCompanion(
            Player player,
            TraderDefinition def,
            String providerId,
            String stableKey,
            String itemName,
            Consumer<CompanionBuyResult> onDone) {
        EquipmentOrderCoordinator coordinator = plugin.equipmentCoordinator();
        var ctxOpt = plugin.activeControlContext();
        var epochOpt = plugin.currentConnectionEpoch(player.getUniqueId());
        if (coordinator == null || ctxOpt.isEmpty() || epochOpt.isEmpty()) {
            finishBuy(onDone, false, "この設備は現在購入できません", itemName, 0L);
            return false;
        }
        ControlContext ctx = ctxOpt.get();
        long connectionEpoch = epochOpt.getAsLong();
        UUID playerUuid = player.getUniqueId();
        java.util.concurrent.atomic.AtomicLong quotedPrice = new java.util.concurrent.atomic.AtomicLong();
        coordinator
                .createEquipmentQuoteAsync(
                        new TraderEquipmentService.EquipmentQuoteRequest(
                                playerUuid, providerId, stableKey, "", "shop", connectionEpoch, 0L, ctx))
                .thenCompose(
                        quote -> {
                            if (quote == null || !quote.ok()) {
                                return java.util.concurrent.CompletableFuture.completedFuture(
                                        TraderEquipmentService.EquipmentPurchaseResult.rejected(
                                                quote != null && quote.rejectReasonOrNull() != null
                                                        ? quote.rejectReasonOrNull()
                                                        : dev.fugu.api.trader.EquipmentRejectReason
                                                                .QUOTE_REQUIRED_OR_EXPIRED,
                                                "QUOTE_REJECTED"));
                            }
                            quotedPrice.set(quote.priceMinor());
                            return coordinator.commitEquipmentPurchaseAsync(
                                    new TraderEquipmentService.EquipmentPurchaseRequest(
                                            playerUuid,
                                            quote.quoteIdOrNull(),
                                            quote.quoteIdOrNull(),
                                            "",
                                            "shop",
                                            quote.priceMinor(),
                                            quote.catalogGeneration(),
                                            quote.viewEpoch(),
                                            connectionEpoch,
                                            ctx));
                        })
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    try {
                                                        if (error == null
                                                                && result != null
                                                                && result.ok()) {
                                                            if (player.isOnline()) {
                                                                plugin.traders()
                                                                        .addReputation(player, def.id(), 1);
                                                                recordDailyProgress(
                                                                        player, quotedPrice.get());
                                                            }
                                                            try {
                                                                AdventureGuideSignals.markStep(
                                                                        player, AdventureGuideSteps.CH5_SHOP);
                                                            } catch (Throwable ignored) {
                                                                // guide is optional; never affect the primary action
                                                            }
                                                            finishBuy(
                                                                    onDone,
                                                                    true,
                                                                    "購入完了 "
                                                                            + itemName
                                                                            + " は郵便で届きます（/fugu claim）",
                                                                    itemName,
                                                                    quotedPrice.get());
                                                        } else {
                                                            String code =
                                                                    error != null || result == null
                                                                            ? "RECONCILING"
                                                                            : result.rejectReasonOrNull()
                                                                                    + " / "
                                                                                    + result.outcomeCode();
                                                            finishBuy(
                                                                    onDone,
                                                                    false,
                                                                    "購入できませんでした (" + code + ")",
                                                                    itemName,
                                                                    0L);
                                                        }
                                                    } finally {
                                                        inFlight.remove(playerUuid);
                                                    }
                                                }));
        return true;
    }

    private Optional<ActiveEco> economy() {
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            return Optional.empty();
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new ActiveEco(currencyRsp.getProvider(), status.adoptedContext().get()));
    }

    private record ActiveEco(CurrencyService currency, ControlContext ctx) {}
}
