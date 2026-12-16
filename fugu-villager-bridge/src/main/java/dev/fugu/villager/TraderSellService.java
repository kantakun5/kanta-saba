package dev.fugu.villager;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BannerMeta;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.CrossbowMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Sells plain buyback items (all fixed traders) or custom-appraised / enchanted items and empty
 * backpacks (blackmarket / bag trader) for coins and tiny reputation.
 */
public final class TraderSellService {
    private static final AccountId UNUSED_SINK = new AccountId("unused:source");
    static final String NON_BLACKMARKET_AFFIX_MESSAGE =
            "付加効果付き装備は闇市ザンで査定売却できます";
    static final String BOSS_RESIDUE_REJECT_MESSAGE = "ボス残滓は買い取れません";

    private final FuguVillagerBridgePlugin plugin;
    private final TraderCatalog catalog;
    private final VillagerPricing pricing;
    private final CurrencyId currencyId;
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();

    public TraderSellService(FuguVillagerBridgePlugin plugin, TraderCatalog catalog) {
        this.plugin = plugin;
        this.catalog = catalog;
        this.pricing = new VillagerPricing(plugin);
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
    }

    public void sell(
            Player player,
            TraderGuiHolder holder,
            VillagerTradeGui.SellMeta offer,
            int requestedAmount) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("売却処理中です…");
            return;
        }
        boolean async = false;
        try {
            TraderDefinition def = catalog.get(offer.traderId()).orElse(null);
            if (def == null) {
                player.sendMessage("トレーダーが見つかりません");
                return;
            }
            TraderBuyback entry;
            if (def.buybackAll()) {
                entry = new TraderBuyback(offer.material());
            } else {
                entry = def.findBuyback(offer.material());
                if (entry == null) {
                    player.sendMessage("このアイテムは買取対象外です");
                    return;
                }
            }
            TraderCatalog.SellQuote live = catalog.sellQuote(player, def, entry).orElse(null);
            if (live == null || live.unitMinor() <= 0L) {
                player.sendMessage("このアイテムは買取できません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            if (!catalog.matchesSell(
                    live, offer.unitMinor(), offer.oracleVersion(), offer.source())) {
                player.sendMessage("買取価格が更新されました");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            int owned = countPlain(player.getInventory(), entry.material());
            int amount = Math.min(Math.max(1, requestedAmount), owned);
            if (amount <= 0) {
                player.sendMessage("買取できるアイテムを持っていません");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            List<ItemStack> consumed =
                    removePlainStacks(player.getInventory(), entry.material(), amount);
            if (consumed.isEmpty()) {
                player.sendMessage("買取できるアイテムを持っていません");
                return;
            }
            int removed = 0;
            for (ItemStack stack : consumed) {
                removed += stack.getAmount();
            }
            Location dropAt = player.getLocation().clone();
            String period = TraderRestockService.dayKey(Instant.now());
            String idem =
                    "trader-sell-"
                            + period
                            + "-"
                            + player.getUniqueId()
                            + "-"
                            + def.id()
                            + "-"
                            + UUID.randomUUID();
            try {
                long total;
                try {
                    total = Math.multiplyExact(live.unitMinor(), (long) removed);
                } catch (ArithmeticException ex) {
                    returnOrMail(player, dropAt, -1, consumed, idem, null);
                    player.sendMessage("売却額が大きすぎます");
                    return;
                }
                Optional<ActiveEco> eco = economy();
                if (eco.isEmpty()) {
                    returnOrMail(player, dropAt, -1, consumed, idem, null);
                    player.sendMessage("経済が ACTIVE ではありません");
                    return;
                }
                ControlContext ctx = eco.get().ctx();
                int finalRemoved = removed;
                async = true;
                eco.get()
                        .currency()
                        .postSourceRewardAsync(
                                new CurrencyService.PostingRequest(
                                        new IdempotencyKey(idem),
                                        new PlayerId(player.getUniqueId().toString()),
                                        UNUSED_SINK,
                                        Money.ofMinor(currencyId, total),
                                        ctx,
                                        "trader_sell"))
                        .whenComplete(
                                (result, error) ->
                                        Bukkit.getScheduler()
                                                .runTask(
                                                        plugin,
                                                        () ->
                                                                afterPay(
                                                                        player,
                                                                        holder,
                                                                        def,
                                                                        consumed,
                                                                        -1,
                                                                        finalRemoved,
                                                                        total,
                                                                        0,
                                                                        0L,
                                                                        0L,
                                                                        "",
                                                                        false,
                                                                        period,
                                                                        dropAt,
                                                                        idem,
                                                                        ctx,
                                                                        result,
                                                                        error,
                                                                        null)));
            } catch (RuntimeException ex) {
                async = false;
                returnOrMail(player, dropAt, -1, consumed, idem, null);
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "trader sell post failed player=" + player.getUniqueId(),
                                ex);
                player.sendMessage("売却に失敗しました");
            }
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    /**
     * Sells items directly from the player's bottom inventory while a fixed-trader SELL tab is
     * open. Blackmarket supports all Oracle-priced items with enchant appraisal + empty bags;
     * bag-selling traders accept empty bags directly.
     */
    public void sellPlayerSlot(
            Player player, TraderGuiHolder holder, int slot, int requestedQty) {
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            player.sendMessage("売却処理中です…");
            return;
        }
        boolean async = false;
        try {
            if (holder == null
                    || !holder.isFixedTrader()
                    || holder.tab() != VillagerTradeGui.Tab.SELL
                    || slot < 0
                    || slot >= 36) {
                return;
            }
            TraderDefinition def = catalog.get(holder.traderId()).orElse(null);
            if (def == null) {
                player.sendMessage("トレーダーが見つかりません");
                return;
            }
            ItemStack current = player.getInventory().getItem(slot);
            if (current == null || InventoryFit.isAir(current.getType()) || requestedQty < 1) {
                return;
            }
            if (TraderEnchantments.hasBindingCurse(current)) {
                player.sendMessage("束縛の呪い付きアイテムは売却できません");
                return;
            }
            if (TraderEnchantments.hasBossLifePdc(current)) {
                player.sendMessage(BOSS_RESIDUE_REJECT_MESSAGE);
                return;
            }
            if (TraderPotionRules.refusesSell(PotionSoftDep.isFuguPotion(current))
                    || TraderCookingRules.refusesSell(CookingSoftDep.isCookingEquipment(current))
                    || TraderEnchantments.hasBlockedCustomPdc(current, BagSoftDep.available())) {
                player.sendMessage("この品は買い取れません");
                return;
            }
            if (!def.buybackAll()) {
                if (def.hasBags() && BagSoftDep.isBag(current)) {
                    async = sellEmptyBagSlot(player, holder, def, slot, current);
                    return;
                }
                if (TraderEnchantments.hasCraftAffix(current)) {
                    player.sendMessage(NON_BLACKMARKET_AFFIX_MESSAGE);
                    return;
                }
                player.sendMessage("このトレーダーでは上の買取一覧から売却してください");
                return;
            }
            if (TraderEnchantments.isNonEmptyContainer(current)) {
                player.sendMessage("中身のあるコンテナは買い取れません。空にしてから売ってください");
                return;
            }
            if (BagSoftDep.isFilledBag(current)) {
                player.sendMessage("中身入りバッグは買い取れません（空なら可）");
                return;
            }
            if (BagSoftDep.isBag(current)) {
                async = sellEmptyBagSlot(player, holder, def, slot, current);
                return;
            }
            if (TraderEnchantments.hasBagInstancePdc(current)) {
                player.sendMessage("この品は買い取れません");
                return;
            }
            int take = Math.min(requestedQty, current.getAmount());
            int enchantLevels = 0;
            long total;
            long bonusTotal = 0L;
            long affixBonusTotal = 0L;
            String affixRarity = "";
            ItemMeta currentMeta = current.hasItemMeta() ? current.getItemMeta() : null;
            PersistentDataContainerView currentPdc =
                    currentMeta == null ? null : currentMeta.getPersistentDataContainer();
            Optional<SlotAppraisal> raidArtifact = appraiseRaidArtifact(currentPdc);
            if (raidArtifact.isPresent()) {
                SlotAppraisal appraisal = raidArtifact.get();
                if (!appraisal.sellable()) {
                    player.sendMessage("この鑑定品は買い取れません");
                    return;
                }
                try {
                    total = Math.multiplyExact(appraisal.unitSellMinor(), (long) take);
                } catch (ArithmeticException ex) {
                    player.sendMessage("金額が大きすぎます");
                    return;
                }
            } else {
                VillagerPricing.ValueRecv oracle = pricing.valueOfUnit(current.getType());
                if ("fallback".equals(oracle.source())) {
                    player.sendMessage("このアイテムは値段が決まっていないので売れません");
                    return;
                }
                int[] levels = TraderEnchantments.nonCurseLevels(current);
                String detectedAffixRarity = TraderEnchantments.craftAffixRarity(currentPdc);
                boolean affixEligible =
                        catalog.craftAffixBonusEnabled()
                                && !TraderEnchantments.hasAnyCurse(current);
                int affixBps = catalog.craftAffixBonusBps(detectedAffixRarity);
                int affixCapMajor = catalog.craftAffixCapMajor(detectedAffixRarity);
                long affixMinBaseMinor = catalog.craftAffixMinBaseMinor();
                SlotAppraisal appraisal =
                        appraiseBlackmarketNonBag(
                                currentPdc,
                                current.getType(),
                                PotionSoftDep.isFuguPotion(current),
                                BagSoftDep.available(),
                                false,
                                false,
                                oracle.unitMinor(),
                                catalog.progression().sellRateBps(),
                                levels,
                                catalog.enchantBaseMajor(),
                                catalog.enchantCapMajor(),
                                catalog.scale(),
                                affixEligible,
                                affixBps,
                                affixCapMajor,
                                affixMinBaseMinor,
                                CookingSoftDep.isCookingEquipment(current));
                if (!appraisal.sellable()) {
                    player.sendMessage(
                            "金額が大きすぎます".equals(appraisal.rejectReason())
                                    ? "金額が大きすぎます"
                                    : "この品は買い取れません");
                    return;
                }
                try {
                    enchantLevels = appraisal.enchantLevels();
                    total = Math.multiplyExact(appraisal.unitSellMinor(), (long) take);
                    bonusTotal = Math.multiplyExact(appraisal.enchantBonusMinor(), (long) take);
                    affixBonusTotal = Math.multiplyExact(appraisal.affixBonusMinor(), (long) take);
                    affixRarity = appraisal.affixRarity();
                } catch (ArithmeticException ex) {
                    player.sendMessage("金額が大きすぎます");
                    return;
                }
            }
            if (total < 1L) {
                player.sendMessage("この品は買い取れません");
                return;
            }
            ItemStack taken = InventoryFit.takeFromSlot(player.getInventory(), slot, take);
            if (taken == null || taken.getAmount() != take) {
                if (taken != null) {
                    returnOrMail(
                            player,
                            player.getLocation(),
                            slot,
                            List.of(taken),
                            "trader-sell-abort-" + UUID.randomUUID(),
                            null);
                }
                player.sendMessage("売却に失敗しました");
                return;
            }
            async =
                    postSlotSell(
                            player,
                            holder,
                            def,
                            taken,
                            slot,
                            take,
                            total,
                            enchantLevels,
                            bonusTotal,
                            affixBonusTotal,
                            affixRarity,
                            false);
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    private boolean sellEmptyBagSlot(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            int slot,
            ItemStack current) {
        if (TraderEnchantments.hasBossLifePdc(current)) {
            player.sendMessage(BOSS_RESIDUE_REJECT_MESSAGE);
            return false;
        }
        if (TraderEnchantments.hasBlockedCustomPdc(current, BagSoftDep.available())) {
            player.sendMessage("この品は買い取れません");
            return false;
        }
        if (!BagSoftDep.isEmptyBag(current)) {
            player.sendMessage("中身入りバッグは買い取れません（空なら可）");
            return false;
        }
        String rarity = BagSoftDep.rarityName(current);
        long buyMinor = catalog.bagPriceMinor(rarity);
        long baseSell =
                TraderBuybackMath.listedSellMinor(
                        buyMinor, catalog.progression().sellRateBps());
        if (baseSell < 1L) {
            player.sendMessage("このバッグは買い取れません");
            return false;
        }
        int enchantLevels = 0;
        long bonus = 0L;
        long total;
        try {
            // Empty FuguBag shells never receive enchant appraisal bonus.
            total = TraderBuybackMath.totalSellMinor(baseSell, 1, bonus);
        } catch (ArithmeticException ex) {
            player.sendMessage("金額が大きすぎます");
            return false;
        }
        if (total < 1L) {
            player.sendMessage("このバッグは買い取れません");
            return false;
        }
        ItemStack taken = InventoryFit.takeFromSlot(player.getInventory(), slot, 1);
        if (taken == null || taken.getAmount() != 1) {
            if (taken != null) {
                returnOrMail(
                        player,
                        player.getLocation(),
                        slot,
                        List.of(taken),
                        "trader-sell-abort-" + UUID.randomUUID(),
                        null);
            }
            player.sendMessage("売却に失敗しました");
            return false;
        }
        return postSlotSell(
                player, holder, def, taken, slot, 1, total, enchantLevels, bonus, 0L, "", true);
    }

    public record SlotAppraisal(
            boolean sellable,
            long unitSellMinor,
            long baseMinor,
            long enchantBonusMinor,
            int enchantLevels,
            boolean gachaPrize,
            boolean isBag,
            String rejectReason,
            long affixBonusMinor,
            String affixRarity) {
        public SlotAppraisal {
            rejectReason = rejectReason == null ? "" : rejectReason;
            affixBonusMinor = Math.max(0L, affixBonusMinor);
            affixRarity = affixRarity == null ? "" : affixRarity;
        }

        public SlotAppraisal(
                boolean sellable,
                long unitSellMinor,
                long baseMinor,
                long enchantBonusMinor,
                int enchantLevels,
                boolean gachaPrize,
                boolean isBag,
                String rejectReason) {
            this(
                    sellable,
                    unitSellMinor,
                    baseMinor,
                    enchantBonusMinor,
                    enchantLevels,
                    gachaPrize,
                    isBag,
                    rejectReason,
                    0L,
                    "");
        }
    }

    public record CompanionSellResult(boolean ok, String message, String itemName, long totalMinor) {}

    static Optional<SlotAppraisal> rejectNonBlackmarketAffix(
            TraderDefinition def, PersistentDataContainerView pdc) {
        if (def == null || def.buybackAll() || !TraderEnchantments.hasCraftAffix(pdc)) {
            return Optional.empty();
        }
        return Optional.of(
                new SlotAppraisal(
                        false,
                        0L,
                        0L,
                        0L,
                        0,
                        TraderEnchantments.isGachaPrize(pdc),
                        false,
                        NON_BLACKMARKET_AFFIX_MESSAGE,
                        0L,
                        TraderEnchantments.craftAffixRarity(pdc)));
    }

    static SlotAppraisal checkSellPreconditions(ItemStack stack) {
        if (stack == null || InventoryFit.isAir(stack.getType()) || stack.getAmount() < 1) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, false, false, "空きスロット");
        }
        if (TraderEnchantments.hasBindingCurse(stack)) {
            return new SlotAppraisal(
                    false,
                    0L,
                    0L,
                    0L,
                    0,
                    TraderEnchantments.isGachaPrize(stack),
                    false,
                    "束縛の呪い付きアイテムは売却できません");
        }
        return null;
    }

    /** Appraises an inventory slot for Companion SELL view and authoritative Companion selling. */
    public SlotAppraisal appraiseSlot(Player player, TraderDefinition def, ItemStack stack) {
        if (player == null || def == null) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, false, false, "空きスロット");
        }
        SlotAppraisal rejected = checkSellPreconditions(stack);
        if (rejected != null) {
            return rejected;
        }
        boolean gacha = TraderEnchantments.isGachaPrize(stack);
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        PersistentDataContainerView pdc = meta == null ? null : meta.getPersistentDataContainer();
        if (TraderEnchantments.hasBossLifePdc(pdc)) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, false, BOSS_RESIDUE_REJECT_MESSAGE);
        }
        if (TraderPotionRules.refusesSell(PotionSoftDep.isFuguPotion(stack))
                || TraderCookingRules.refusesSell(CookingSoftDep.isCookingEquipment(stack))
                || TraderEnchantments.hasBlockedCustomPdc(pdc, BagSoftDep.available())) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, false, "特殊品のため買取不可");
        }
        if (!def.buybackAll()) {
            if (def.hasBags() && BagSoftDep.isBag(stack)) {
                return appraiseBagSlot(
                        pdc,
                        BagSoftDep.available(),
                        BagSoftDep.isEmptyBag(stack),
                        catalog.bagPriceMinor(BagSoftDep.rarityName(stack)),
                        catalog.progression().sellRateBps(),
                        false,
                        null,
                        0,
                        0,
                        0);
            }
            Optional<SlotAppraisal> affixReject = rejectNonBlackmarketAffix(def, pdc);
            if (affixReject.isPresent()) {
                return affixReject.get();
            }
            TraderBuyback entry = def.findBuyback(stack.getType());
            if (entry == null) {
                return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, false, "この商人の買取対象外");
            }
            if (!isPlain(stack, stack.getType())) {
                return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, false, "プレーン品のみ買取可");
            }
            TraderCatalog.SellQuote quote = catalog.sellQuote(player, def, entry).orElse(null);
            if (quote == null || quote.unitMinor() < 1L) {
                return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, false, "価格未設定");
            }
            return new SlotAppraisal(true, quote.unitMinor(), quote.unitMinor(), 0L, 0, gacha, false, "");
        }
        if (TraderEnchantments.isNonEmptyContainer(stack)) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, false, "中身入りコンテナは不可");
        }
        if (BagSoftDep.isFilledBag(stack)) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, true, "中身入りバッグは不可");
        }
        if (BagSoftDep.isBag(stack)) {
            return appraiseBagSlot(
                    pdc,
                    BagSoftDep.available(),
                    BagSoftDep.isEmptyBag(stack),
                    catalog.bagPriceMinor(BagSoftDep.rarityName(stack)),
                    catalog.progression().sellRateBps(),
                    false,
                    null,
                    catalog.enchantBaseMajor(),
                    catalog.enchantCapMajor(),
                    catalog.scale());
        }
        VillagerPricing.ValueRecv oracle =
                TraderEnchantments.hasAnyRaidArtifactPdc(pdc)
                        ? null
                        : pricing.valueOfUnit(stack.getType());
        Long oracleMinor =
                oracle == null || "fallback".equals(oracle.source()) ? null : oracle.unitMinor();
        int[] enchantLevels =
                TraderEnchantments.hasAnyRaidArtifactPdc(pdc)
                                || TraderEnchantments.hasBagInstancePdc(stack)
                        ? new int[0]
                        : TraderEnchantments.nonCurseLevels(stack);
        String detectedAffixRarity = TraderEnchantments.craftAffixRarity(pdc);
        boolean affixEligible =
                catalog.craftAffixBonusEnabled()
                        && !TraderEnchantments.hasAnyCurse(stack);
        int affixBps = catalog.craftAffixBonusBps(detectedAffixRarity);
        int affixCapMajor = catalog.craftAffixCapMajor(detectedAffixRarity);
        long affixMinBaseMinor = catalog.craftAffixMinBaseMinor();
        return appraiseBlackmarketNonBag(
                pdc,
                stack.getType(),
                PotionSoftDep.isFuguPotion(stack),
                BagSoftDep.available(),
                TraderEnchantments.isNonEmptyContainer(stack),
                TraderEnchantments.hasBagInstancePdc(stack),
                oracleMinor,
                catalog.progression().sellRateBps(),
                enchantLevels,
                catalog.enchantBaseMajor(),
                catalog.enchantCapMajor(),
                catalog.scale(),
                affixEligible,
                affixBps,
                affixCapMajor,
                affixMinBaseMinor,
                CookingSoftDep.isCookingEquipment(stack));
    }

    static SlotAppraisal appraiseBagSlot(
            PersistentDataContainerView pdc,
            boolean bagServiceAvailable,
            boolean isEmptyBag,
            long buyMinor,
            int sellRateBps,
            boolean allowEnchantBonus,
            int[] enchantLevels,
            int enchantBaseMajor,
            int enchantCapMajor,
            int scale) {
        boolean gacha = TraderEnchantments.isGachaPrize(pdc);
        if (TraderEnchantments.hasBossLifePdc(pdc)) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, true, BOSS_RESIDUE_REJECT_MESSAGE);
        }
        if (TraderEnchantments.hasBlockedCustomPdc(pdc, bagServiceAvailable)) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, true, "特殊品のため買取不可");
        }
        if (!isEmptyBag) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, true, "中身入りバッグは不可");
        }
        long baseSell = TraderBuybackMath.listedSellMinor(buyMinor, sellRateBps);
        if (baseSell < 1L) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, true, "買取不可バッグ");
        }
        try {
            // Empty FuguBag shells never receive enchant appraisal bonus.
            long total = TraderBuybackMath.totalSellMinor(baseSell, 1, 0L);
            return new SlotAppraisal(
                    total >= 1L,
                    total,
                    baseSell,
                    0L,
                    0,
                    gacha,
                    true,
                    total >= 1L ? "" : "買取不可");
        } catch (ArithmeticException ex) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, true, "金額が大きすぎます");
        }
    }

    static Optional<SlotAppraisal> appraiseRaidArtifact(PersistentDataContainerView pdc) {
        if (pdc == null || !TraderEnchantments.hasAnyRaidArtifactPdc(pdc)) {
            return Optional.empty();
        }
        if (TraderEnchantments.hasBossLifePdc(pdc)) {
            return Optional.of(
                    new SlotAppraisal(false, 0L, 0L, 0L, 0, false, false, BOSS_RESIDUE_REJECT_MESSAGE));
        }
        if (TraderEnchantments.hasBlockedCustomPdc(pdc, false)) {
            return Optional.of(
                    new SlotAppraisal(false, 0L, 0L, 0L, 0, false, false, "特殊品のため買取不可"));
        }
        long unitMinor = TraderEnchantments.raidArtifactValueMinor(pdc);
        if (unitMinor < 1L) {
            return Optional.of(
                    new SlotAppraisal(
                            false, 0L, 0L, 0L, 0, false, false, "鑑定価値が無効なため買取不可"));
        }
        return Optional.of(
                new SlotAppraisal(true, unitMinor, unitMinor, 0L, 0, false, false, ""));
    }

    static SlotAppraisal appraiseBlackmarketNonBag(
            PersistentDataContainerView pdc,
            boolean isFuguPotion,
            boolean bagServiceAvailable,
            boolean isNonEmptyContainer,
            boolean hasBagInstancePdc,
            Long oracleUnitMinor,
            int sellRateBps,
            int[] enchantLevels,
            int enchantBaseMajor,
            int enchantCapMajor,
            int scale) {
        return appraiseBlackmarketNonBag(
                pdc,
                isFuguPotion,
                bagServiceAvailable,
                isNonEmptyContainer,
                hasBagInstancePdc,
                oracleUnitMinor,
                sellRateBps,
                enchantLevels,
                enchantBaseMajor,
                enchantCapMajor,
                scale,
                false,
                0,
                0);
    }

    static SlotAppraisal appraiseBlackmarketNonBag(
            PersistentDataContainerView pdc,
            boolean isFuguPotion,
            boolean bagServiceAvailable,
            boolean isNonEmptyContainer,
            boolean hasBagInstancePdc,
            Long oracleUnitMinor,
            int sellRateBps,
            int[] enchantLevels,
            int enchantBaseMajor,
            int enchantCapMajor,
            int scale,
            boolean affixEligible,
            int affixBps,
            int affixCapMajor) {
        return appraiseBlackmarketNonBag(
                pdc,
                null,
                isFuguPotion,
                bagServiceAvailable,
                isNonEmptyContainer,
                hasBagInstancePdc,
                oracleUnitMinor,
                sellRateBps,
                enchantLevels,
                enchantBaseMajor,
                enchantCapMajor,
                scale,
                affixEligible,
                affixBps,
                affixCapMajor,
                TraderBuybackMath.minBaseMajorToMinor(
                        TraderBuybackMath.DEFAULT_CRAFT_AFFIX_MIN_BASE_MAJOR, scale));
    }

    static SlotAppraisal appraiseBlackmarketNonBag(
            PersistentDataContainerView pdc,
            Material material,
            boolean isFuguPotion,
            boolean bagServiceAvailable,
            boolean isNonEmptyContainer,
            boolean hasBagInstancePdc,
            Long oracleUnitMinor,
            int sellRateBps,
            int[] enchantLevels,
            int enchantBaseMajor,
            int enchantCapMajor,
            int scale,
            boolean affixEligible,
            int affixBps,
            int affixCapMajor,
            long affixMinBaseMinor) {
        return appraiseBlackmarketNonBag(
                pdc,
                material,
                isFuguPotion,
                bagServiceAvailable,
                isNonEmptyContainer,
                hasBagInstancePdc,
                oracleUnitMinor,
                sellRateBps,
                enchantLevels,
                enchantBaseMajor,
                enchantCapMajor,
                scale,
                affixEligible,
                affixBps,
                affixCapMajor,
                affixMinBaseMinor,
                false);
    }

    static SlotAppraisal appraiseBlackmarketNonBag(
            PersistentDataContainerView pdc,
            Material material,
            boolean isFuguPotion,
            boolean bagServiceAvailable,
            boolean isNonEmptyContainer,
            boolean hasBagInstancePdc,
            Long oracleUnitMinor,
            int sellRateBps,
            int[] enchantLevels,
            int enchantBaseMajor,
            int enchantCapMajor,
            int scale,
            boolean affixEligible,
            int affixBps,
            int affixCapMajor,
            long affixMinBaseMinor,
            boolean isCookingEquipment) {
        boolean gacha = TraderEnchantments.isGachaPrize(pdc);
        if (TraderEnchantments.hasBindingCurse(Map.of(), pdc)) {
            return new SlotAppraisal(
                    false, 0L, 0L, 0L, 0, gacha, false, "束縛の呪い付きアイテムは売却できません");
        }
        if (TraderEnchantments.hasBossLifePdc(pdc)) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, false, BOSS_RESIDUE_REJECT_MESSAGE);
        }
        if (TraderPotionRules.refusesSell(isFuguPotion)
                || TraderCookingRules.refusesSell(isCookingEquipment)
                || TraderEnchantments.hasBlockedCustomPdc(pdc, bagServiceAvailable)) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, false, "特殊品のため買取不可");
        }
        if (isNonEmptyContainer) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, false, "中身入りコンテナは不可");
        }
        if (hasBagInstancePdc) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, false, "特殊バッグは買取不可");
        }
        Optional<SlotAppraisal> raidArtifact = appraiseRaidArtifact(pdc);
        if (raidArtifact.isPresent()) {
            return raidArtifact.get();
        }
        if (oracleUnitMinor == null || oracleUnitMinor < 1L) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, false, "Oracle価格未設定");
        }
        long unitBase = TraderCatalog.sellMinor(oracleUnitMinor, sellRateBps);
        int totalEnchantLevels = 0;
        try {
            if (enchantLevels != null) {
                for (int lv : enchantLevels) {
                    totalEnchantLevels = Math.addExact(totalEnchantLevels, lv);
                }
            }
            long enchantBonusPerItem =
                    TraderBuybackMath.enchantBonusMinor(
                            enchantLevels, enchantBaseMajor, enchantCapMajor, scale);
            String affixRarity = TraderEnchantments.craftAffixRarity(pdc);
            boolean canGrantAffix =
                    affixEligible
                            && !gacha
                            && !TraderEnchantments.isTraderBought(pdc)
                            && !TraderEnchantments.hasAnyCurse(Map.of(), pdc)
                            && !affixRarity.isEmpty()
                            && TraderBuybackMath.isEligibleForAffixBonus(
                                    material, unitBase, affixMinBaseMinor);
            long affixBonusPerItem =
                    canGrantAffix
                            ? TraderBuybackMath.craftAffixBonusMinor(
                                    material,
                                    unitBase,
                                    affixRarity,
                                    affixBps,
                                    affixCapMajor,
                                    affixMinBaseMinor,
                                    scale)
                            : 0L;
            long totalBonusPerItem = Math.addExact(enchantBonusPerItem, affixBonusPerItem);
            long each = TraderBuybackMath.totalSellMinor(unitBase, 1, totalBonusPerItem);
            if (each < 1L) {
                return new SlotAppraisal(
                        false, 0L, 0L, 0L, totalEnchantLevels, gacha, false, "買取不可", 0L, "");
            }
            return new SlotAppraisal(
                    true,
                    each,
                    unitBase,
                    enchantBonusPerItem,
                    totalEnchantLevels,
                    gacha,
                    false,
                    "",
                    affixBonusPerItem,
                    affixRarity);
        } catch (ArithmeticException ex) {
            return new SlotAppraisal(false, 0L, 0L, 0L, 0, gacha, false, "金額が大きすぎます");
        }
    }

    public void sellCompanionSlot(
            Player player,
            TraderDefinition def,
            int slot,
            int requestedQty,
            Consumer<CompanionSellResult> onDone) {
        if (player == null || def == null || slot < 0 || slot >= 36 || requestedQty < 1) {
            if (onDone != null) {
                onDone.accept(new CompanionSellResult(false, "売却対象が無効です", "", 0L));
            }
            return;
        }
        if (inFlight.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            if (onDone != null) {
                onDone.accept(new CompanionSellResult(false, "売却処理中です…", "", 0L));
            }
            return;
        }
        boolean async = false;
        try {
            ItemStack current = player.getInventory().getItem(slot);
            if (TraderEnchantments.hasBindingCurse(current)) {
                finishSell(
                        onDone,
                        false,
                        "束縛の呪い付きアイテムは売却できません",
                        current == null ? "" : current.getType().name(),
                        0L);
                return;
            }
            SlotAppraisal appraisal = appraiseSlot(player, def, current);
            if (!appraisal.sellable()) {
                finishSell(onDone, false, appraisal.rejectReason(), current == null ? "" : current.getType().name(), 0L);
                return;
            }
            int take = appraisal.isBag() ? 1 : Math.min(requestedQty, current.getAmount());
            long total;
            long bonusTotal;
            long affixBonusTotal;
            try {
                total = Math.multiplyExact(appraisal.unitSellMinor(), (long) take);
                bonusTotal = Math.multiplyExact(appraisal.enchantBonusMinor(), (long) take);
                affixBonusTotal = Math.multiplyExact(appraisal.affixBonusMinor(), (long) take);
            } catch (ArithmeticException ex) {
                finishSell(onDone, false, "金額が大きすぎます", current.getType().name(), 0L);
                return;
            }
            String itemLabel = current.getType().name();
            ItemStack taken = InventoryFit.takeFromSlot(player.getInventory(), slot, take);
            if (taken == null || taken.getAmount() != take) {
                if (taken != null) {
                    returnOrMail(player, player.getLocation(), slot, List.of(taken), "trader-sell-abort-" + UUID.randomUUID(), null);
                }
                finishSell(onDone, false, "売却に失敗しました", itemLabel, 0L);
                return;
            }
            async =
                    postSlotSell(
                            player,
                            null,
                            def,
                            taken,
                            slot,
                            take,
                            total,
                            appraisal.enchantLevels(),
                            bonusTotal,
                            affixBonusTotal,
                            appraisal.affixRarity(),
                            appraisal.isBag(),
                            onDone);
        } finally {
            if (!async) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    private boolean postSlotSell(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            ItemStack taken,
            int slot,
            int quantity,
            long totalMinor,
            int enchantLevels,
            long enchantBonusTotal,
            long affixBonusTotal,
            String affixRarity,
            boolean isBag) {
        return postSlotSell(
                player,
                holder,
                def,
                taken,
                slot,
                quantity,
                totalMinor,
                enchantLevels,
                enchantBonusTotal,
                affixBonusTotal,
                affixRarity,
                isBag,
                null);
    }

    private boolean postSlotSell(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            ItemStack taken,
            int slot,
            int quantity,
            long totalMinor,
            int enchantLevels,
            long enchantBonusTotal,
            long affixBonusTotal,
            String affixRarity,
            boolean isBag,
            Consumer<CompanionSellResult> companionCallback) {
        String period = TraderRestockService.dayKey(Instant.now());
        String idem =
                "trader-sell-"
                        + period
                        + "-"
                        + player.getUniqueId()
                        + "-"
                        + def.id()
                        + "-"
                        + UUID.randomUUID();
        Location dropAt = player.getLocation().clone();
        try {
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                returnOrMail(player, dropAt, slot, List.of(taken), idem, null);
                player.sendMessage("経済が ACTIVE ではありません");
                finishSell(companionCallback, false, "経済が ACTIVE ではありません", taken.getType().name(), 0L);
                return false;
            }
            ControlContext ctx = eco.get().ctx();
            eco.get()
                    .currency()
                    .postSourceRewardAsync(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(player.getUniqueId().toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, totalMinor),
                                    ctx,
                                    "trader_sell"))
                    .whenComplete(
                            (result, error) ->
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    plugin,
                                                    () ->
                                                            afterPay(
                                                                    player,
                                                                    holder,
                                                                    def,
                                                                    List.of(taken),
                                                                    slot,
                                                                    quantity,
                                                                    totalMinor,
                                                                    enchantLevels,
                                                                    enchantBonusTotal,
                                                                    affixBonusTotal,
                                                                    affixRarity,
                                                                    isBag,
                                                                    period,
                                                                    dropAt,
                                                                    idem,
                                                                    ctx,
                                                                    result,
                                                                    error,
                                                                    companionCallback)));
            return true;
        } catch (RuntimeException ex) {
            returnOrMail(player, dropAt, slot, List.of(taken), idem, null);
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "trader slot sell post failed player=" + player.getUniqueId(),
                            ex);
            player.sendMessage("売却に失敗しました");
            finishSell(companionCallback, false, "売却に失敗しました", taken.getType().name(), 0L);
            return false;
        }
    }

    private void afterPay(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            List<ItemStack> restores,
            int slot,
            int quantity,
            long totalMinor,
            int enchantLevels,
            long enchantBonusTotal,
            long affixBonusTotal,
            String affixRarity,
            boolean isBag,
            String period,
            Location dropAt,
            String idem,
            ControlContext ctx,
            CurrencyService.PostingResult result,
            Throwable error,
            Consumer<CompanionSellResult> companionCallback) {
        try {
            boolean paid =
                    error == null && result != null && result.errorCode() == FuguErrorCode.OK;
            if (!paid) {
                returnOrMail(player, dropAt, slot, restores, idem, ctx);
                FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                if (player.isOnline()) {
                    player.sendMessage("売却のコインを受け取れませんでした: " + code.name());
                }
                finishSell(companionCallback, false, "売却のコインを受け取れませんでした: " + code.name(), "", 0L);
                return;
            }
            ItemStack primary = restores.get(0);
            if (isBag) {
                if (!BagSoftDep.retireIfEmpty(primary)) {
                    plugin.getLogger()
                            .warning(
                                    "BagSoftDep.retireIfEmpty returned false player="
                                            + player.getUniqueId()
                                            + " trader="
                                            + def.id()
                                            + " rarity="
                                            + BagSoftDep.rarityName(primary));
                }
            } else if (shouldRecordVanillaSaleLog(
                    false, primary, enchantBonusTotal, affixBonusTotal)) {
                VillagerTradeLogDecision.afterSale(
                                primary.getType().getKey().toString(), quantity, totalMinor)
                        .ifPresent(row -> ItemTradeLogHook.record(plugin, row));
            }
            int cap = catalog.progression().sellRepDailyCap();
            int repBefore = catalog.saleRepCount(player, def.id(), period);
            boolean gained = catalog.tryRecordSaleRep(player, def.id(), period, cap);
            int repPoints = 0;
            if (gained) {
                repPoints = catalog.progression().sellRepPerSale();
                if (repPoints > 0) {
                    catalog.addReputation(player, def.id(), repPoints);
                }
            }
            if (player.isOnline()) {
                String repText =
                        repPoints > 0
                                ? " / なじみ度 +"
                                        + repPoints
                                        + "（本日 "
                                        + Math.min(cap, repBefore + 1)
                                        + "/"
                                        + cap
                                        + "）"
                                : " / 本日の売却評価は上限（"
                                        + repBefore
                                        + "/"
                                        + cap
                                        + "）";
                Component line =
                        Component.text("売却: ", NamedTextColor.RED)
                                .append(itemName(primary))
                                .append(
                                        Component.text(
                                                " ×"
                                                        + quantity
                                                        + " / +"
                                                        + pricing.formatMajor(totalMinor)
                                                        + " ふぐコイン"));
                if (enchantLevels > 0 && enchantBonusTotal > 0L) {
                    line =
                            line.append(
                                    Component.text(
                                            "（エンチャント +"
                                                    + pricing.formatMajor(enchantBonusTotal)
                                                    + "）",
                                            NamedTextColor.GOLD));
                }
                if (affixBonusTotal > 0L) {
                    line =
                            line.append(
                                    Component.text(
                                            formatAffixBonusSegment(
                                                    affixBonusTotal,
                                                    affixRarity,
                                                    pricing.formatMajor(affixBonusTotal)),
                                            NamedTextColor.GOLD));
                }
                line = line.append(Component.text(repText, NamedTextColor.GRAY));
                player.sendMessage(line);
                player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_YES, 0.7f, 1.1f);
                if (holder != null) {
                    plugin.tradeGui().refresh(player, holder);
                }
                finishSell(
                        companionCallback,
                        true,
                        "売却完了 " + primary.getType().name() + " ×" + quantity + " +" + pricing.formatMajor(totalMinor) + " ふぐコイン",
                        primary.getType().name(),
                        totalMinor);
            }
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "trader sell completion failed player=" + player.getUniqueId(),
                            ex);
            finishSell(companionCallback, false, "売却完了処理に失敗しました", "", 0L);
        } finally {
            inFlight.remove(player.getUniqueId());
        }
    }

    static String formatAffixBonusSegment(
            long affixBonusTotal, String affixRarity, String formattedMajor) {
        if (affixBonusTotal <= 0L) {
            return "";
        }
        String rarityJa = TraderEnchantments.craftAffixRarityJa(affixRarity);
        String prefix = rarityJa.isEmpty() ? "（付加効果 +" : "（付加効果[" + rarityJa + "] +";
        return prefix + (formattedMajor == null ? "" : formattedMajor) + "）";
    }

    static boolean shouldRecordVanillaSaleLog(boolean isBag, ItemStack stack) {
        return shouldRecordVanillaSaleLog(isBag, stack, 0L, 0L);
    }

    static boolean shouldRecordVanillaSaleLog(
            boolean isBag, ItemStack stack, long enchantBonusMinor) {
        return shouldRecordVanillaSaleLog(isBag, stack, enchantBonusMinor, 0L);
    }

    static boolean shouldRecordVanillaSaleLog(
            boolean isBag, ItemStack stack, long enchantBonusMinor, long affixBonusMinor) {
        if (isBag
                || enchantBonusMinor > 0L
                || affixBonusMinor > 0L
                || stack == null
                || InventoryFit.isAir(stack.getType())) {
            return false;
        }
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        return shouldRecordVanillaSaleLog(
                false,
                meta == null ? null : meta.getPersistentDataContainer(),
                enchantBonusMinor,
                affixBonusMinor);
    }

    static boolean shouldRecordVanillaSaleLog(boolean isBag, PersistentDataContainerView pdc) {
        return shouldRecordVanillaSaleLog(isBag, pdc, 0L, 0L);
    }

    static boolean shouldRecordVanillaSaleLog(
            boolean isBag, PersistentDataContainerView pdc, long enchantBonusMinor) {
        return shouldRecordVanillaSaleLog(isBag, pdc, enchantBonusMinor, 0L);
    }

    static boolean shouldRecordVanillaSaleLog(
            boolean isBag,
            PersistentDataContainerView pdc,
            long enchantBonusMinor,
            long affixBonusMinor) {
        if (isBag || enchantBonusMinor > 0L || affixBonusMinor > 0L) {
            return false;
        }
        if (TraderEnchantments.hasAnyRaidArtifactPdc(pdc)
                || TraderEnchantments.hasBlockedCustomPdc(pdc, true)
                || TraderEnchantments.hasCraftAffix(pdc)) {
            return false;
        }
        return true;
    }

    private static void finishSell(
            Consumer<CompanionSellResult> cb, boolean ok, String msg, String itemName, long totalMinor) {
        if (cb != null) {
            cb.accept(new CompanionSellResult(ok, msg, itemName, totalMinor));
        }
    }

    private static Component itemName(ItemStack stack) {
        if (stack != null && stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
                return meta.displayName();
            }
        }
        return Component.translatable(stack.getType().translationKey());
    }

    static boolean isPlain(ItemStack stack, Material material) {
        if (stack == null || stack.getType() != material || stack.getAmount() <= 0) {
            return false;
        }
        return isPlainMeta(stack.getItemMeta());
    }

    static boolean isPlainMeta(ItemMeta meta) {
        if (meta == null) {
            return true;
        }
        if (meta.hasDisplayName()
                || meta.hasLore()
                || !meta.getEnchants().isEmpty()
                || (meta instanceof EnchantmentStorageMeta storage
                        && !storage.getStoredEnchants().isEmpty())
                || !meta.getPersistentDataContainer().isEmpty()
                || meta instanceof PotionMeta
                || meta instanceof BlockStateMeta
                || meta instanceof BundleMeta
                || (meta instanceof CrossbowMeta crossbow && crossbow.hasChargedProjectiles())
                || meta instanceof BannerMeta
                || meta instanceof FireworkMeta
                || meta instanceof MapMeta
                || meta instanceof BookMeta) {
            return false;
        }
        return true;
    }

    static int countPlain(PlayerInventory inv, Material material) {
        int count = 0;
        for (ItemStack slot : inv.getStorageContents()) {
            if (isPlain(slot, material)) {
                count += slot.getAmount();
            }
        }
        return count;
    }

    static int removePlain(PlayerInventory inv, Material material, int amount) {
        int total = 0;
        for (ItemStack stack : removePlainStacks(inv, material, amount)) {
            total += stack.getAmount();
        }
        return total;
    }

    static List<ItemStack> removePlainStacks(PlayerInventory inv, Material material, int amount) {
        int left = Math.max(0, amount);
        if (inv == null || material == null || left <= 0) {
            return List.of();
        }
        List<ItemStack> consumed = new ArrayList<>();
        ItemStack[] contents = inv.getStorageContents();
        for (int i = 0; i < contents.length && left > 0; i++) {
            ItemStack slot = contents[i];
            if (!isPlain(slot, material)) {
                continue;
            }
            int take = Math.min(left, slot.getAmount());
            ItemStack part = slot.clone();
            part.setAmount(take);
            consumed.add(part);
            slot.setAmount(slot.getAmount() - take);
            if (slot.getAmount() <= 0) {
                contents[i] = null;
            }
            left -= take;
        }
        inv.setStorageContents(contents);
        return List.copyOf(consumed);
    }

    private void returnOrMail(
            Player player,
            Location dropAt,
            int slot,
            List<ItemStack> items,
            String mailIdemPrefix,
            ControlContext ctx) {
        if (items == null || items.isEmpty()) {
            return;
        }
        List<ItemStack> toMail = new ArrayList<>();
        boolean online = player != null && player.isOnline();
        if (online) {
            for (ItemStack stack : items) {
                toMail.addAll(InventoryFit.restoreToSlot(player.getInventory(), slot, stack));
            }
        } else {
            for (ItemStack stack : items) {
                if (stack != null && !InventoryFit.isAir(stack.getType()) && stack.getAmount() > 0) {
                    toMail.add(stack.clone());
                }
            }
        }
        if (toMail.isEmpty()) {
            return;
        }
        ControlContext activeCtx = ctx != null ? ctx : economy().map(ActiveEco::ctx).orElse(null);
        OperationService operations = Bukkit.getServicesManager().load(OperationService.class);
        Location fallbackLoc = online ? player.getLocation() : dropAt;
        UUID playerId = player != null ? player.getUniqueId() : null;
        int mailedCount = 0;
        int droppedCount = 0;
        for (int i = 0; i < toMail.size(); i++) {
            ItemStack left = toMail.get(i);
            if (playerId != null
                    && mailReturn(operations, activeCtx, playerId, left, mailIdemPrefix + "-ret-" + i)) {
                mailedCount++;
            } else if (fallbackLoc != null && fallbackLoc.getWorld() != null) {
                fallbackLoc.getWorld().dropItemNaturally(fallbackLoc, left.clone());
                droppedCount++;
            }
        }
        if (online) {
            if (mailedCount > 0) {
                player.sendMessage("インベントリが満杯のため、返却アイテムを郵便に送りました: /fugu claim");
            }
            if (droppedCount > 0) {
                player.sendMessage("インベントリが満杯のため、返却アイテムを足元に落としました");
            }
        }
    }

    private boolean mailReturn(
            OperationService operations,
            ControlContext ctx,
            UUID playerId,
            ItemStack stack,
            String idem) {
        if (operations == null || ctx == null) {
            return false;
        }
        try {
            String encoded = Base64.getEncoder().encodeToString(stack.serializeAsBytes());
            String payload = buildMailReturnPayload(stack.getAmount(), encoded);
            OperationService.OperationResult mailed =
                    operations.executeReward(
                            new OperationService.RewardOperationRequest(
                                    new IdempotencyKey(idem),
                                    new PlayerId(playerId.toString()),
                                    Money.ofMinor(currencyId, 0),
                                    "item",
                                    payload,
                                    ctx));
            if (mailed.errorCode() == FuguErrorCode.OK) {
                return true;
            }
            plugin.getLogger()
                    .warning(
                            "sell return mail failed player="
                                    + playerId
                                    + " code="
                                    + mailed.errorCode());
            return false;
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "sell return mail threw player=" + playerId, ex);
            return false;
        }
    }

    static String buildMailReturnPayload(int amount, String encodedB64) {
        String safeB64 = encodedB64 == null ? "" : encodedB64;
        return "{\"id\":\"fugu:trader_sell_return\",\"count\":"
                + Math.max(1, amount)
                + ",\"item_b64\":\""
                + safeB64
                + "\"}";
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
