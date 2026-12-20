package dev.fugu.villager;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.delivery.PlayerdataSnapshotReader;
import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.api.operation.AuthorizedOperationToken;
import dev.fugu.api.operation.ExpectedOperationContract;
import dev.fugu.api.operation.OperationAuthScope;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.OperationContractHashes;
import dev.fugu.api.operation.OperationInspectionResult;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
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
import org.bukkit.persistence.PersistentDataType;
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

    // B-238 durable sell flow (design §7.2): wired by FuguVillagerBridgePlugin. Gate-3 P1-1:
    // with no order store wired every sell entry refuses immediately (fail-closed) — there is
    // no legacy live-take-then-pay fallback.
    private volatile EquipmentOrderStore orderStore;
    private volatile Supplier<PrincipalHandle> principalSupplier = () -> null;
    private volatile Supplier<OperationAuthorizationService> authorizationSupplier = () -> null;
    private volatile Supplier<PlayerdataSnapshotReader> snapshotReaderSupplier = () -> null;
    private volatile Supplier<OperationService> operationServiceSupplier = () -> null;
    private final ExecutorService recoveryWorker;

    static final NamespacedKey KEY_SELL_SAVE_GEN = NamespacedKey.fromString("fugu:sell_save_gen");
    private static final int MAX_SELL_PAYLOAD_STACKS = 36;
    private static final int MAX_SELL_PAYLOAD_BYTES = 512 * 1024;

    /** One PREPARING sell order in flight (design §7.2 step 1). */
    record SellGuard(
            String sellOpId,
            long beforeSaveGen,
            long expectedSaveGen,
            Map<Integer, String> beforeFingerprints,
            List<ItemStack> candidateStacks,
            long amountMinor,
            String traderId) {}

    public TraderSellService(FuguVillagerBridgePlugin plugin, TraderCatalog catalog) {
        this.plugin = plugin;
        this.catalog = catalog;
        this.pricing = new VillagerPricing(plugin);
        this.currencyId = new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
        ThreadFactory factory =
                runnable -> {
                    Thread thread = new Thread(runnable, "trader-sell-recovery");
                    thread.setDaemon(true);
                    return thread;
                };
        this.recoveryWorker = Executors.newSingleThreadExecutor(factory);
    }

    public void setOrderStore(EquipmentOrderStore orderStore) {
        this.orderStore = orderStore;
    }

    public void setPrincipalSupplier(Supplier<PrincipalHandle> principalSupplier) {
        this.principalSupplier = principalSupplier == null ? () -> null : principalSupplier;
    }

    public void setAuthorizationSupplier(
            Supplier<OperationAuthorizationService> authorizationSupplier) {
        this.authorizationSupplier =
                authorizationSupplier == null ? () -> null : authorizationSupplier;
    }

    public void setSnapshotReaderSupplier(Supplier<PlayerdataSnapshotReader> snapshotReaderSupplier) {
        this.snapshotReaderSupplier =
                snapshotReaderSupplier == null ? () -> null : snapshotReaderSupplier;
    }

    public void setOperationServiceSupplier(Supplier<OperationService> operationServiceSupplier) {
        this.operationServiceSupplier =
                operationServiceSupplier == null ? () -> null : operationServiceSupplier;
    }

    private boolean durableSellEnabled() {
        return orderStore != null;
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
            // B-238 §7.2: simulate the plain take first (no mutation), price it, persist the
            // PREPARING row with the Base64 payload, and only then remove anything.
            Map<Integer, ItemStack> slotsBefore = new LinkedHashMap<>();
            List<ItemStack> candidates = new ArrayList<>();
            {
                int leftToTake = amount;
                ItemStack[] contents = player.getInventory().getStorageContents();
                for (int i = 0; i < contents.length && leftToTake > 0; i++) {
                    ItemStack slotStack = contents[i];
                    if (!isPlain(slotStack, entry.material())) {
                        continue;
                    }
                    int take = Math.min(leftToTake, slotStack.getAmount());
                    ItemStack part = slotStack.clone();
                    part.setAmount(take);
                    candidates.add(part);
                    slotsBefore.put(i, slotStack.clone());
                    leftToTake -= take;
                }
            }
            int candidateTotal = 0;
            for (ItemStack stack : candidates) {
                candidateTotal += stack.getAmount();
            }
            long total;
            try {
                total = Math.multiplyExact(live.unitMinor(), (long) candidateTotal);
            } catch (ArithmeticException ex) {
                player.sendMessage("売却額が大きすぎます");
                return;
            }
            if (total < 1L) {
                player.sendMessage("買取できるアイテムを持っていません");
                return;
            }
            String period = TraderRestockService.dayKey(Instant.now());
            // Gate-3 P1-1: without a durable sell ledger there is no legacy fallback — refuse
            // before anything is taken (never live-take-then-pay without a saved proof).
            if (!durableSellEnabled()) {
                player.sendMessage("売却を安全に開始できませんでした");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            SellGuard guard = beginDurableSell(player, def, total, slotsBefore, candidates);
            if (guard == null) {
                player.sendMessage("売却を安全に開始できませんでした");
                plugin.tradeGui().refresh(player, holder);
                return;
            }
            String idem = guard.sellOpId();
            List<ItemStack> consumed =
                    removePlainStacks(player.getInventory(), entry.material(), amount);
            int removed = 0;
            for (ItemStack stack : consumed) {
                removed += stack.getAmount();
            }
            Location dropAt = player.getLocation().clone();
            if (consumed.isEmpty() || removed != candidateTotal) {
                boolean restored = restoreConsumedToSlots(player, slotsBefore, consumed);
                if (restored) {
                    deletePreparingSellOrder(idem);
                } else {
                    markSellManualReview(idem);
                }
                player.sendMessage(
                        consumed.isEmpty()
                                ? "買取できるアイテムを持っていません"
                                : "売却に失敗しました");
                return;
            }
            int finalRemoved = removed;
            long finalTotal = total;
            String finalIdem = idem;
            SellGuard finalGuard = guard;
            try {
                Optional<ActiveEco> eco = economy();
                if (eco.isEmpty()) {
                    boolean restored = restoreConsumedToSlots(player, slotsBefore, consumed);
                    if (restored) {
                        deletePreparingSellOrder(finalIdem);
                    } else {
                        markSellManualReview(finalIdem);
                    }
                    player.sendMessage("経済が ACTIVE ではありません");
                    return;
                }
                ControlContext ctx = eco.get().ctx();
                async = true;
                {
                    proveRemovalThen(
                            finalGuard,
                            player,
                            () -> {
                                try {
                                    postPlainSellPayment(
                                            player,
                                            holder,
                                            def,
                                            consumed,
                                            finalRemoved,
                                            finalTotal,
                                            period,
                                            dropAt,
                                            finalIdem,
                                            ctx,
                                            finalGuard);
                                } catch (RuntimeException ex) {
                                    markSellManualReview(finalIdem);
                                    plugin.getLogger()
                                            .log(
                                                    Level.WARNING,
                                                    "trader sell post failed player="
                                                            + player.getUniqueId(),
                                                    ex);
                                    if (player.isOnline()) {
                                        player.sendMessage("売却に失敗しました");
                                    }
                                    if (holder != null) {
                                        plugin.tradeGui().refresh(player, holder);
                                    }
                                    inFlight.remove(player.getUniqueId());
                                }
                            },
                            () -> {
                                if (player.isOnline()) {
                                    player.sendMessage(
                                            "売却の保存確認ができなかったため保留しました");
                                }
                                if (holder != null) {
                                    plugin.tradeGui().refresh(player, holder);
                                }
                                inFlight.remove(player.getUniqueId());
                            });
                }
            } catch (RuntimeException ex) {
                async = false;
                boolean restored = restoreConsumedToSlots(player, slotsBefore, consumed);
                if (restored) {
                    deletePreparingSellOrder(finalIdem);
                } else {
                    markSellManualReview(finalIdem);
                }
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
            if (economy().isEmpty()) {
                player.sendMessage("経済が ACTIVE ではありません");
                return;
            }
            ItemStack candidate = current.clone();
            candidate.setAmount(take);
            // Gate-3 P1-1: no durable ledger -> refuse before taking anything (no legacy path).
            if (!durableSellEnabled()) {
                player.sendMessage("売却を安全に開始できませんでした");
                return;
            }
            SellGuard guard =
                    beginDurableSell(
                            player, def, total, Map.of(slot, current.clone()), List.of(candidate));
            if (guard == null) {
                player.sendMessage("売却を安全に開始できませんでした");
                return;
            }
            ItemStack taken = InventoryFit.takeFromSlot(player.getInventory(), slot, take);
            if (taken == null || taken.getAmount() != take) {
                if (taken != null) {
                    boolean restored = restoreSyncToSlot(player, slot, List.of(taken));
                    if (restored) {
                        deletePreparingSellOrder(guard.sellOpId());
                    } else {
                        markSellManualReview(guard.sellOpId());
                    }
                } else {
                    deletePreparingSellOrder(guard.sellOpId());
                }
                player.sendMessage("売却に失敗しました");
                return;
            }
            {
                SellGuard finalGuard = guard;
                ItemStack finalTaken = taken;
                long finalTotal = total;
                int finalTake = take;
                int finalEnchantLevels = enchantLevels;
                long finalBonus = bonusTotal;
                long finalAffixBonus = affixBonusTotal;
                String finalAffixRarity = affixRarity;
                async =
                        proveRemovalThen(
                                finalGuard,
                                player,
                                () -> {
                                    boolean started =
                                            postSlotSell(
                                                    player,
                                                    holder,
                                                    def,
                                                    finalTaken,
                                                    slot,
                                                    finalTake,
                                                    finalTotal,
                                                    finalEnchantLevels,
                                                    finalBonus,
                                                    finalAffixBonus,
                                                    finalAffixRarity,
                                                    false,
                                                    null,
                                                    finalGuard);
                                    if (!started) {
                                        inFlight.remove(player.getUniqueId());
                                    }
                                },
                                () -> {
                                    player.sendMessage(
                                            "売却の保存確認ができなかったため保留しました");
                                    if (holder != null) {
                                        plugin.tradeGui().refresh(player, holder);
                                    }
                                    inFlight.remove(player.getUniqueId());
                                });
            }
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
        if (economy().isEmpty()) {
            player.sendMessage("経済が ACTIVE ではありません");
            return false;
        }
        if (!durableSellEnabled()) {
            player.sendMessage("売却を安全に開始できませんでした");
            return false;
        }
        ItemStack candidate = current.clone();
        candidate.setAmount(1);
        SellGuard guard =
                beginDurableSell(
                        player, def, total, Map.of(slot, current.clone()), List.of(candidate));
        if (guard == null) {
            player.sendMessage("売却を安全に開始できませんでした");
            return false;
        }
        ItemStack taken = InventoryFit.takeFromSlot(player.getInventory(), slot, 1);
        if (taken == null || taken.getAmount() != 1) {
            if (taken != null) {
                boolean restored = restoreSyncToSlot(player, slot, List.of(taken));
                if (restored) {
                    deletePreparingSellOrder(guard.sellOpId());
                } else {
                    markSellManualReview(guard.sellOpId());
                }
            } else {
                deletePreparingSellOrder(guard.sellOpId());
            }
            player.sendMessage("売却に失敗しました");
            return false;
        }
        {
            SellGuard finalGuard = guard;
            ItemStack finalTaken = taken;
            long finalTotal = total;
            long finalBonus = bonus;
            int finalEnchantLevels = enchantLevels;
            proveRemovalThen(
                    finalGuard,
                    player,
                    () -> {
                        boolean started =
                                postSlotSell(
                                        player,
                                        holder,
                                        def,
                                        finalTaken,
                                        slot,
                                        1,
                                        finalTotal,
                                        finalEnchantLevels,
                                        finalBonus,
                                        0L,
                                        "",
                                        true,
                                        null,
                                        finalGuard);
                        if (!started) {
                            inFlight.remove(player.getUniqueId());
                        }
                    },
                    () -> {
                        player.sendMessage("売却の保存確認ができなかったため保留しました");
                        if (holder != null) {
                            plugin.tradeGui().refresh(player, holder);
                        }
                        inFlight.remove(player.getUniqueId());
                    });
            return true;
        }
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
        if (TraderEnchantments.isEquipmentProtected(stack)) {
            return new SlotAppraisal(
                    false,
                    0L,
                    0L,
                    0L,
                    0,
                    TraderEnchantments.isGachaPrize(stack),
                    false,
                    "設備アイテムは売却できません");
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
            if (economy().isEmpty()) {
                finishSell(onDone, false, "経済が ACTIVE ではありません", itemLabel, 0L);
                return;
            }
            ItemStack candidate = current.clone();
            candidate.setAmount(take);
            if (!durableSellEnabled()) {
                finishSell(onDone, false, "売却を安全に開始できませんでした", itemLabel, 0L);
                return;
            }
            SellGuard guard =
                    beginDurableSell(
                            player, def, total, Map.of(slot, current.clone()), List.of(candidate));
            if (guard == null) {
                finishSell(onDone, false, "売却を安全に開始できませんでした", itemLabel, 0L);
                return;
            }
            ItemStack taken = InventoryFit.takeFromSlot(player.getInventory(), slot, take);
            if (taken == null || taken.getAmount() != take) {
                if (taken != null) {
                    boolean restored = restoreSyncToSlot(player, slot, List.of(taken));
                    if (restored) {
                        deletePreparingSellOrder(guard.sellOpId());
                    } else {
                        markSellManualReview(guard.sellOpId());
                    }
                } else {
                    deletePreparingSellOrder(guard.sellOpId());
                }
                finishSell(onDone, false, "売却に失敗しました", itemLabel, 0L);
                return;
            }
            {
                SellGuard finalGuard = guard;
                ItemStack finalTaken = taken;
                long finalTotal = total;
                long finalBonus = bonusTotal;
                long finalAffixBonus = affixBonusTotal;
                int finalTake = take;
                async =
                        proveRemovalThen(
                                finalGuard,
                                player,
                                () -> {
                                    boolean started =
                                            postSlotSell(
                                                    player,
                                                    null,
                                                    def,
                                                    finalTaken,
                                                    slot,
                                                    finalTake,
                                                    finalTotal,
                                                    appraisal.enchantLevels(),
                                                    finalBonus,
                                                    finalAffixBonus,
                                                    appraisal.affixRarity(),
                                                    appraisal.isBag(),
                                                    onDone,
                                                    finalGuard);
                                    if (!started) {
                                        inFlight.remove(player.getUniqueId());
                                    }
                                },
                                () -> {
                                    finishSell(
                                            onDone,
                                            false,
                                            "売却の保存確認ができなかったため保留しました",
                                            itemLabel,
                                            0L);
                                    inFlight.remove(player.getUniqueId());
                                });
            }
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
                null,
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
                companionCallback,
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
            Consumer<CompanionSellResult> companionCallback,
            SellGuard guard) {
        String period = TraderRestockService.dayKey(Instant.now());
        // Gate-3 P1-1: payment is only ever posted for a PREPARING-proven sell order. A null
        // guard (legacy delegating overloads) refuses here, restoring synchronously — it never
        // pays without proof and never drops items.
        if (guard == null) {
            boolean restored = restoreSyncToSlot(player, slot, List.of(taken));
            if (restored) {
                try {
                    player.saveData();
                } catch (RuntimeException ignored) {
                    // No durable row exists on this path; the restore attempt evidence is the .dat.
                }
            }
            player.sendMessage("売却を安全に開始できませんでした");
            finishSell(companionCallback, false, "売却を安全に開始できませんでした", taken.getType().name(), 0L);
            return false;
        }
        String idem = guard.sellOpId();
        Location dropAt = player.getLocation().clone();
        try {
            Optional<ActiveEco> eco = economy();
            if (eco.isEmpty()) {
                boolean restored = restoreSyncToSlot(player, slot, List.of(taken));
                if (restored) {
                    try {
                        player.saveData();
                    } catch (RuntimeException ignored) {
                        // Row is quarantined below either way; evidence stays in .dat + DB.
                    }
                }
                markSellManualReview(idem);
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
                                                                    companionCallback,
                                                                     guard)));
            return true;
        } catch (RuntimeException ex) {
            markSellManualReview(idem);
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
            Consumer<CompanionSellResult> companionCallback,
            SellGuard guard) {
        boolean keepInFlight = false;
        try {
            boolean paid =
                    error == null && result != null && result.errorCode() == FuguErrorCode.OK;
            if (!paid) {
                if (guard != null) {
                    // §7.2 step 4: Core was already sent. Fence with a canonical tombstone first;
                    // verified return (or MANUAL_REVIEW) only after ABORTED_FENCED is proven.
                    keepInFlight =
                            abortGuardedSellAfterPayFailure(
                                    player, holder, def, restores, slot, totalMinor, idem, ctx, guard,
                                    companionCallback, result);
                } else {
                    // Unreachable with the durable flow enforced at every entry; never mail/drop
                    // without a tombstone proof — restore synchronously to the original slot.
                    restoreSyncToSlot(player, slot, restores);
                    FuguErrorCode code = result == null ? FuguErrorCode.INTERNAL : result.errorCode();
                    if (player.isOnline()) {
                        player.sendMessage("売却のコインを受け取れませんでした: " + code.name());
                    }
                    finishSell(companionCallback, false, "売却のコインを受け取れませんでした: " + code.name(), "", 0L);
                }
                return;
            }
            if (guard != null) {
                try {
                    orderStore.updateSellOrderState(
                            guard.sellOpId(), "PAID_COMPLETED", System.currentTimeMillis());
                } catch (RuntimeException ex) {
                    plugin.getLogger()
                            .log(
                                    Level.WARNING,
                                    "trader sell PAID_COMPLETED persist failed id=" + guard.sellOpId(),
                                    ex);
                }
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
                try {
                    AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH5_SHOP);
                } catch (Throwable ignored) {
                    // guide is optional; never affect the primary action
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
            if (!keepInFlight) {
                inFlight.remove(player.getUniqueId());
            }
        }
    }

    /**
     * §7.2 step 4 abort path for a Core-sent sell whose payment did not confirm. Returns
     * {@code true} when an async tombstone/return chain now owns the in-flight slot.
     */
    private boolean abortGuardedSellAfterPayFailure(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            List<ItemStack> restores,
            int slot,
            long totalMinor,
            String idem,
            ControlContext ctx,
            SellGuard guard,
            Consumer<CompanionSellResult> companionCallback,
            CurrencyService.PostingResult failedResult) {
        OperationService operations = operationServiceOrNull();
        ExpectedOperationContract contract =
                traderSellContract(guard.sellOpId(), player.getUniqueId().toString(), totalMinor);
        AuthorizedOperationToken token = issueAbortToken(contract, ctx);
        if (operations == null || token == null) {
            markSellManualReview(idem);
            FuguErrorCode code =
                    failedResult == null ? FuguErrorCode.INTERNAL : failedResult.errorCode();
            if (player.isOnline()) {
                player.sendMessage("売却のコインを受け取れませんでした: " + code.name());
            }
            finishSell(companionCallback, false, "売却のコインを受け取れませんでした: " + code.name(), "", 0L);
            return false;
        }
        UUID playerUuid = player.getUniqueId();
        operations
                .abortUncommittedOperationAsync(
                        new OperationService.AbortOperationRequest(contract, token, ctx))
                .whenComplete(
                        (exec, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (error != null || exec == null) {
                                                        markSellManualReview(idem);
                                                        finishGuardedSellFailure(
                                                                player, holder, companionCallback, idem);
                                                        return;
                                                    }
                                                    switch (exec.status()) {
                                                        case ABORTED_FENCED, INSUFFICIENT_FUNDS_FENCED -> {
                                                            List<ItemStack> items =
                                                                    new ArrayList<>(restores);
                                                            returnOrMailVerifiedAsync(
                                                                            playerUuid, idem, items, ctx)
                                                                    .whenComplete(
                                                                            (returned, returnError) ->
                                                                                    Bukkit.getScheduler()
                                                                                            .runTask(
                                                                                                    plugin,
                                                                                                    () -> {
                                                                                                        if (Boolean.TRUE.equals(returned)
                                                                                                                && returnError == null) {
                                                                                                            try {
                                                                                                                orderStore.updateSellOrderState(
                                                                                                                        idem,
                                                                                                                        "ABORTED_FENCED",
                                                                                                                        System.currentTimeMillis());
                                                                                                            } catch (RuntimeException ex) {
                                                                                                                markSellManualReview(idem);
                                                                                                            }
                                                                                                        } else {
                                                                                                            markSellManualReview(idem);
                                                                                                        }
                                                                                                        finishGuardedSellFailure(
                                                                                                                player,
                                                                                                                holder,
                                                                                                                companionCallback,
                                                                                                                idem);
                                                                                                    }));
                                                        }
                                                        case COMMITTED_VERIFIED -> {
                                                            try {
                                                                orderStore.updateSellOrderState(
                                                                        idem,
                                                                        "PAID_COMPLETED",
                                                                        System.currentTimeMillis());
                                                            } catch (RuntimeException ex) {
                                                                markSellManualReview(idem);
                                                            }
                                                            if (player.isOnline()) {
                                                                player.sendMessage(
                                                                        "売却完了（確定を確認しました）");
                                                            }
                                                            if (holder != null) {
                                                                plugin.tradeGui().refresh(player, holder);
                                                            }
                                                            try {
                                                                AdventureGuideSignals.markStep(
                                                                        player, AdventureGuideSteps.CH5_SHOP);
                                                            } catch (Throwable ignored) {
                                                                // guide is optional; never affect the primary action
                                                            }
                                                            finishSell(
                                                                    companionCallback,
                                                                    true,
                                                                    "売却完了",
                                                                    restores.isEmpty()
                                                                            ? ""
                                                                            : restores.get(0).getType().name(),
                                                                    totalMinor);
                                                            inFlight.remove(playerUuid);
                                                        }
                                                        default -> {
                                                            markSellManualReview(idem);
                                                            finishGuardedSellFailure(
                                                                    player, holder, companionCallback, idem);
                                                        }
                                                    }
                                                }));
        return true;
    }

    private void finishGuardedSellFailure(
            Player player,
            TraderGuiHolder holder,
            Consumer<CompanionSellResult> companionCallback,
            String idem) {
        if (player != null && player.isOnline()) {
            player.sendMessage("売却のコインを受け取れませんでした。管理者が確認します");
        }
        if (holder != null && player != null) {
            plugin.tradeGui().refresh(player, holder);
        }
        finishSell(companionCallback, false, "売却のコインを受け取れませんでした", "", 0L);
        if (player != null) {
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

    // -------------------------------------------------------------------------------------------------
    // B-238 durable sell flow helpers (design §7.2)
    // -------------------------------------------------------------------------------------------------

    private static <T> T safeSupplier(Supplier<T> supplier) {
        if (supplier == null) {
            return null;
        }
        try {
            return supplier.get();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static long readSellSaveGen(Player player) {
        if (player == null || KEY_SELL_SAVE_GEN == null) {
            return 0L;
        }
        try {
            Long value =
                    player.getPersistentDataContainer().get(KEY_SELL_SAVE_GEN, PersistentDataType.LONG);
            return value == null ? 0L : value;
        } catch (RuntimeException ex) {
            return 0L;
        }
    }

    private static void writeSellSaveGen(Player player, long value) {
        if (player == null || KEY_SELL_SAVE_GEN == null) {
            return;
        }
        player.getPersistentDataContainer().set(KEY_SELL_SAVE_GEN, PersistentDataType.LONG, value);
    }

    /**
     * Canonical slot fingerprint replication (same tuple/encoding as the Core
     * {@code CanonicalSlotFingerprint}, which lives in {@code fugu-core-plugin} and cannot be a
     * direct dependency here).
     */
    static String canonicalSlotFingerprint(int slot, ItemStack stack) {
        Map<String, Object> tuple = new LinkedHashMap<>();
        if (stack == null || InventoryFit.isAir(stack.getType()) || stack.getAmount() <= 0) {
            tuple.put("slot", (long) slot);
            tuple.put("material", "");
            tuple.put("amount", 0L);
            tuple.put("claim_attempt_id", "");
            tuple.put("trader_equipment", "");
            tuple.put("board_size", "");
            tuple.put("board_instrument", "");
            tuple.put("dummy_origin_id", "");
            tuple.put("custom_pdc_sha256", Sha256.hexOfUtf8(""));
            return Sha256.hexOfUtf8(CanonicalJson.encode(tuple));
        }
        Map<String, Object> snapshot = Map.of();
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        if (meta != null) {
            snapshot = TraderEnchantments.pdcSnapshot(meta.getPersistentDataContainer());
        }
        String customSha;
        if (snapshot.isEmpty()) {
            customSha = Sha256.hexOfUtf8("");
        } else {
            StringBuilder lines = new StringBuilder();
            for (Map.Entry<String, Object> entry : new TreeMap<>(snapshot).entrySet()) {
                lines.append(entry.getKey())
                        .append('=')
                        .append(entry.getValue() == null ? "" : String.valueOf(entry.getValue()))
                        .append('\n');
            }
            customSha = Sha256.hexOfUtf8(lines.toString());
        }
        tuple.put("slot", (long) slot);
        tuple.put("material", stack.getType().getKey().toString());
        tuple.put("amount", (long) stack.getAmount());
        tuple.put("claim_attempt_id", stringPdc(snapshot, "fugu:claim_attempt_id"));
        tuple.put("trader_equipment", stringPdc(snapshot, "fugu:trader_equipment"));
        tuple.put("board_size", stringPdc(snapshot, "fugumarket:board_item_size"));
        tuple.put("board_instrument", stringPdc(snapshot, "fugumarket:board_item_instrument"));
        tuple.put("dummy_origin_id", stringPdc(snapshot, "fugucombat:dummy_origin_id"));
        tuple.put("custom_pdc_sha256", customSha);
        return Sha256.hexOfUtf8(CanonicalJson.encode(tuple));
    }

    private static String stringPdc(Map<String, Object> snapshot, String key) {
        Object value = snapshot.get(key);
        return value instanceof String s ? s : "";
    }

    static String emptySlotFingerprint(int slot) {
        return canonicalSlotFingerprint(slot, null);
    }

    static String slotFingerprintsJson(Map<Integer, String> fingerprints) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<Integer, String> entry : new TreeMap<>(fingerprints).entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(entry.getKey()).append("\":\"").append(entry.getValue()).append('"');
        }
        return sb.append('}').toString();
    }

    static Map<Integer, String> parseSlotFingerprintsJson(String json) {
        Map<Integer, String> out = new LinkedHashMap<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        String body = json.trim();
        if (body.startsWith("{")) {
            body = body.substring(1);
        }
        if (body.endsWith("}")) {
            body = body.substring(0, body.length() - 1);
        }
        if (body.isBlank()) {
            return out;
        }
        for (String pair : body.split(",")) {
            int colon = pair.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String slotRaw = pair.substring(0, colon).trim().replace("\"", "");
            String fp = pair.substring(colon + 1).trim().replace("\"", "");
            try {
                out.put(Integer.parseInt(slotRaw), fp);
            } catch (NumberFormatException ignored) {
                // Corrupt fingerprint entries simply never match (fail-closed compares).
            }
        }
        return out;
    }

    static String removedItemsBase64Json(List<ItemStack> stacks) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (ItemStack stack : stacks) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"')
                    .append(Base64.getEncoder().encodeToString(stack.serializeAsBytes()))
                    .append('"');
        }
        return sb.append(']').toString();
    }

    static List<ItemStack> parseRemovedItems(String json) {
        List<ItemStack> out = new ArrayList<>();
        if (json == null || json.isBlank()) {
            return out;
        }
        String body = json.trim();
        if (body.startsWith("[")) {
            body = body.substring(1);
        }
        if (body.endsWith("]")) {
            body = body.substring(0, body.length() - 1);
        }
        if (body.isBlank()) {
            return out;
        }
        for (String token : body.split(",")) {
            String b64 = token.trim().replace("\"", "");
            if (b64.isEmpty()) {
                continue;
            }
            out.add(ItemStack.deserializeBytes(Base64.getDecoder().decode(b64)));
        }
        return out;
    }

    /**
     * Step 1 (design §7.2): persists the PREPARING row — sell op id, save generations, slot
     * fingerprints, and the Base64 payload — before any item is taken. Returns {@code null} on
     * any failure; callers with a wired store must then refuse the sale before removal.
     */
    private SellGuard beginDurableSell(
            Player player,
            TraderDefinition def,
            long amountMinor,
            Map<Integer, ItemStack> slotsBefore,
            List<ItemStack> candidateStacks) {
        EquipmentOrderStore store = orderStore;
        if (store == null) {
            return null;
        }
        if (amountMinor <= 0L
                || candidateStacks == null
                || candidateStacks.isEmpty()
                || candidateStacks.size() > MAX_SELL_PAYLOAD_STACKS) {
            return null;
        }
        long totalBytes = 0L;
        try {
            for (ItemStack stack : candidateStacks) {
                totalBytes += stack.serializeAsBytes().length;
                if (totalBytes > MAX_SELL_PAYLOAD_BYTES) {
                    plugin.getLogger()
                            .warning(
                                    "trader sell payload too large player=" + player.getUniqueId());
                    return null;
                }
            }
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "trader sell payload serialize failed", ex);
            return null;
        }
        String period = TraderRestockService.dayKey(Instant.now());
        String sellOpId =
                "trader-sell-"
                        + period
                        + "-"
                        + player.getUniqueId()
                        + "-"
                        + def.id()
                        + "-"
                        + UUID.randomUUID();
        if (!OperationContractHashes.isTraderSellIdempotencyKey(sellOpId)) {
            plugin.getLogger()
                    .warning("trader sell op id format invalid trader=" + def.id() + " id=" + sellOpId);
            return null;
        }
        long beforeSaveGen = readSellSaveGen(player);
        Map<Integer, String> fingerprints = new LinkedHashMap<>();
        for (Map.Entry<Integer, ItemStack> entry : slotsBefore.entrySet()) {
            fingerprints.put(entry.getKey(), canonicalSlotFingerprint(entry.getKey(), entry.getValue()));
        }
        try {
            store.insertSellOrder(
                    new EquipmentOrderStore.SellOrderRow(
                            sellOpId,
                            player.getUniqueId().toString(),
                            def.id(),
                            amountMinor,
                            currencyId.value(),
                            beforeSaveGen,
                            beforeSaveGen + 1L,
                            slotFingerprintsJson(fingerprints),
                            removedItemsBase64Json(candidateStacks),
                            null,
                            "PREPARING",
                            System.currentTimeMillis(),
                            System.currentTimeMillis()));
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "trader sell PREPARING persist failed", ex);
            return null;
        }
        return new SellGuard(
                sellOpId,
                beforeSaveGen,
                beforeSaveGen + 1L,
                Map.copyOf(fingerprints),
                List.copyOf(candidateStacks),
                amountMinor,
                def.id());
    }

    private void markSellManualReview(String sellOpId) {
        EquipmentOrderStore store = orderStore;
        if (store == null || sellOpId == null) {
            return;
        }
        try {
            store.updateSellOrderState(sellOpId, "MANUAL_REVIEW", System.currentTimeMillis());
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "trader sell MANUAL_REVIEW persist failed id=" + sellOpId, ex);
        }
    }

    private void deletePreparingSellOrder(String sellOpId) {
        EquipmentOrderStore store = orderStore;
        if (store == null || sellOpId == null) {
            return;
        }
        try {
            store.deletePreparingSellOrder(sellOpId);
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "trader sell PREPARING delete failed id=" + sellOpId, ex);
        }
    }

    /** Pre-Core synchronous error path (§7.2 step 2): restore to the original slot only. */
    private boolean restoreSyncToSlot(Player player, int slot, List<ItemStack> stacks) {
        if (player == null || stacks == null || stacks.isEmpty()) {
            return true;
        }
        List<ItemStack> leftovers = new ArrayList<>();
        for (ItemStack stack : stacks) {
            leftovers.addAll(InventoryFit.restoreToSlot(player.getInventory(), slot, stack));
        }
        return leftovers.isEmpty();
    }

    private PlayerdataSnapshotReader snapshotReaderOrNull() {
        PlayerdataSnapshotReader reader = safeSupplier(snapshotReaderSupplier);
        if (reader != null) {
            return reader;
        }
        try {
            return Bukkit.getServicesManager().load(PlayerdataSnapshotReader.class);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private OperationService operationServiceOrNull() {
        OperationService operations = safeSupplier(operationServiceSupplier);
        if (operations != null) {
            return operations;
        }
        try {
            return Bukkit.getServicesManager().load(OperationService.class);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static boolean isSha256Hex(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Post-removal .dat comparison: every affected slot must match its live after-image. */
    private boolean afterFingerprintsMatch(
            Player player, SellGuard guard, PlayerdataSnapshotReader.PlayerdataSnapshot snapshot) {
        for (Integer slot : guard.beforeFingerprints().keySet()) {
            String liveFingerprint =
                    canonicalSlotFingerprint(slot, player.getInventory().getItem(slot));
            String snapshotFingerprint = snapshot.slotFingerprintOrNull(slot);
            if (snapshotFingerprint == null) {
                snapshotFingerprint = emptySlotFingerprint(slot);
            }
            if (!liveFingerprint.equals(snapshotFingerprint)) {
                return false;
            }
        }
        return true;
    }

    private ExpectedOperationContract traderSellContract(String sellOpId, String playerUuid, long amountMinor) {
        return ExpectedOperationContract.traderSellSource(
                sellOpId, playerUuid, currencyId.value(), amountMinor);
    }

    private AuthorizedOperationToken issueAbortToken(ExpectedOperationContract contract, ControlContext ctx) {
        OperationAuthorizationService auth = safeSupplier(authorizationSupplier);
        if (auth == null) {
            try {
                auth = Bukkit.getServicesManager().load(OperationAuthorizationService.class);
            } catch (RuntimeException | LinkageError ex) {
                auth = null;
            }
        }
        PrincipalHandle principal = safeSupplier(principalSupplier);
        if (auth == null || principal == null) {
            return null;
        }
        try {
            return auth.issueAuthorizedOperationToken(
                    principal,
                    OperationAuthScope.ABORT_EXISTING_CONTRACT,
                    contract,
                    null,
                    0L,
                    ctx == null ? 0L : ctx.controlEpoch(),
                    60_000L);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "trader sell ABORT token issuance failed", ex);
            return null;
        }
    }

    /**
     * §7.2 step 4 return path: restores items with a verified save proof (online) or verified
     * Core mail (offline/full) — ground drops are forbidden. Completes {@code true} only when
     * every stack is provably back; callers must not terminalize the row before that.
     */
    public CompletableFuture<Boolean> returnOrMailVerifiedAsync(
            UUID playerUuid,
            String sellOpId,
            List<ItemStack> restoredItems,
            ControlContext ctx) {
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        if (playerUuid == null || restoredItems == null || restoredItems.isEmpty()) {
            result.complete(restoredItems == null || restoredItems.isEmpty());
            return result;
        }
        List<ItemStack> items = new ArrayList<>();
        for (ItemStack stack : restoredItems) {
            if (stack != null && !InventoryFit.isAir(stack.getType()) && stack.getAmount() > 0) {
                items.add(stack.clone());
            }
        }
        if (items.isEmpty()) {
            result.complete(true);
            return result;
        }
        Bukkit.getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            Player player = Bukkit.getPlayer(playerUuid);
                            if (player != null && player.isOnline()) {
                                returnOnlineVerified(
                                        player,
                                        sellOpId,
                                        items,
                                        ctx,
                                        result);
                            } else {
                                boolean mailed =
                                        mailAllVerified(playerUuid, sellOpId, items, ctx);
                                result.complete(mailed);
                            }
                        });
        return result;
    }

    /**
     * Slots whose canonical fingerprint changed between two storage images, mapped to the
     * after-image fingerprint (pure; the inventory-restored portion of a partial return is
     * exactly this set).
     */
    static Map<Integer, String> changedSlotFingerprints(
            Map<Integer, String> before, Map<Integer, String> after) {
        if (after == null || after.isEmpty()) {
            return Map.of();
        }
        Map<Integer, String> changed = new LinkedHashMap<>();
        for (Map.Entry<Integer, String> entry : after.entrySet()) {
            String previous = before == null ? null : before.get(entry.getKey());
            if (!Objects.equals(previous, entry.getValue())) {
                changed.put(entry.getKey(), entry.getValue());
            }
        }
        return Map.copyOf(changed);
    }

    /** Pure restored-inventory .dat proof predicate (design §7.2 step 4). */
    static boolean isRestoredDatProof(
            boolean readable,
            long snapshotSellSaveGen,
            long expectedMinSellSaveGen,
            String savedDatSha256OrNull,
            boolean slotFingerprintsMatch) {
        return readable
                && snapshotSellSaveGen >= expectedMinSellSaveGen
                && isSha256Hex(savedDatSha256OrNull)
                && slotFingerprintsMatch;
    }

    private Map<Integer, String> storageFingerprints(Player player) {
        Map<Integer, String> fingerprints = new LinkedHashMap<>();
        ItemStack[] storage = player.getInventory().getStorageContents();
        if (storage == null) {
            return fingerprints;
        }
        for (int slot = 0; slot < storage.length; slot++) {
            fingerprints.put(slot, canonicalSlotFingerprint(slot, storage[slot]));
        }
        return fingerprints;
    }

    private void returnOnlineVerified(
            Player player,
            String sellOpId,
            List<ItemStack> items,
            ControlContext ctx,
            CompletableFuture<Boolean> result) {
        Map<Integer, String> beforeFingerprints = storageFingerprints(player);
        List<ItemStack> leftovers = new ArrayList<>();
        for (ItemStack stack : items) {
            leftovers.addAll(
                    InventoryFit.restoreToSlot(player.getInventory(), -1, stack));
        }
        Map<Integer, String> restoredFingerprints =
                changedSlotFingerprints(beforeFingerprints, storageFingerprints(player));
        long previousGen = readSellSaveGen(player);
        writeSellSaveGen(player, previousGen + 1L);
        player.saveData();
        if (leftovers.isEmpty()) {
            completeRestoredOnlineProof(player, previousGen, restoredFingerprints, true, result);
            return;
        }
        // Inventory could not take everything: verified mail for the remainder only, and the
        // inventory-restored portion must still pass the same .dat read-back proof
        // (sellSaveGen + slot fingerprints) as the no-remainder branch before returning true
        // (design §7.2 step 4). A mailed remainder with an unproven inventory portion is false.
        boolean mailed = mailAllVerified(player.getUniqueId(), sellOpId, leftovers, ctx);
        if (!mailed) {
            result.complete(false);
            return;
        }
        if (restoredFingerprints.isEmpty()) {
            result.complete(true);
            return;
        }
        completeRestoredOnlineProof(player, previousGen, restoredFingerprints, true, result);
    }

    private void completeRestoredOnlineProof(
            Player player,
            long previousGen,
            Map<Integer, String> expectedFingerprints,
            boolean remainderMailed,
            CompletableFuture<Boolean> result) {
        if (!remainderMailed) {
            result.complete(false);
            return;
        }
        if (expectedFingerprints == null || expectedFingerprints.isEmpty()) {
            result.complete(true);
            return;
        }
        PlayerdataSnapshotReader reader = snapshotReaderOrNull();
        if (reader == null) {
            result.complete(false);
            return;
        }
        Map<Integer, String> expected = Map.copyOf(expectedFingerprints);
        try {
            reader.readAuthoritativeSnapshotAsync(player.getUniqueId())
                    .whenComplete(
                            (snapshot, error) ->
                                    result.complete(
                                            error == null
                                                    && snapshot != null
                                                    && isRestoredDatProof(
                                                            snapshot.isReadable(),
                                                            snapshot.sellSaveGen(),
                                                            previousGen + 1L,
                                                            snapshot.savedDatSha256OrNull(),
                                                            fingerprintsMatchSnapshot(
                                                                    snapshot, expected))));
        } catch (RuntimeException ex) {
            result.complete(false);
        }
    }

    private boolean mailAllVerified(UUID playerUuid, String sellOpId, List<ItemStack> items, ControlContext ctx) {
        OperationService operations = operationServiceOrNull();
        ControlContext activeCtx = ctx;
        if (activeCtx == null) {
            activeCtx = economy().map(ActiveEco::ctx).orElse(null);
        }
        if (operations == null || activeCtx == null) {
            return false;
        }
        for (int i = 0; i < items.size(); i++) {
            if (!mailReturn(operations, activeCtx, playerUuid, items.get(i), sellOpId + "-ret-" + i)) {
                return false;
            }
        }
        return true;
    }

    /** Restores plain-take parts to their original slots (parts are in slot order). */
    private boolean restoreConsumedToSlots(
            Player player, Map<Integer, ItemStack> slotsBefore, List<ItemStack> consumed) {
        if (consumed == null || consumed.isEmpty()) {
            return true;
        }
        List<Integer> slots = new ArrayList<>(slotsBefore.keySet());
        boolean allRestored = true;
        for (int i = 0; i < consumed.size(); i++) {
            int slot = i < slots.size() ? slots.get(i) : -1;
            List<ItemStack> leftovers =
                    InventoryFit.restoreToSlot(player.getInventory(), slot, consumed.get(i));
            if (!leftovers.isEmpty()) {
                allRestored = false;
            }
        }
        return allRestored;
    }

    /**
     * §7.2 step 3: writes {@code fugu:sell_save_gen}, saves, and verifies the removal against
     * the authoritative {@code .dat} before promoting to {@code REMOVED_SAVED_PROVEN}. Returns
     * {@code true} always — the prove chain owns completion (the caller must keep its in-flight
     * slot until one of the callbacks runs on the main thread).
     */
    private boolean proveRemovalThen(SellGuard guard, Player player, Runnable onProven, Runnable onFailed) {
        writeSellSaveGen(player, guard.expectedSaveGen());
        player.saveData();
        PlayerdataSnapshotReader reader = snapshotReaderOrNull();
        if (reader == null) {
            markSellManualReview(guard.sellOpId());
            onFailed.run();
            return true;
        }
        CompletableFuture<PlayerdataSnapshotReader.PlayerdataSnapshot> future;
        try {
            future = reader.readAuthoritativeSnapshotAsync(player.getUniqueId());
        } catch (RuntimeException ex) {
            markSellManualReview(guard.sellOpId());
            onFailed.run();
            return true;
        }
        if (future == null) {
            markSellManualReview(guard.sellOpId());
            onFailed.run();
            return true;
        }
        future.whenComplete(
                (snapshot, error) ->
                        Bukkit.getScheduler()
                                .runTask(
                                        plugin,
                                        () -> {
                                            boolean proven =
                                                    error == null
                                                            && snapshot != null
                                                            && snapshot.isReadable()
                                                            && snapshot.sellSaveGen()
                                                                    >= guard.expectedSaveGen()
                                                            && isSha256Hex(snapshot.savedDatSha256OrNull())
                                                            && afterFingerprintsMatch(player, guard, snapshot);
                                            if (!proven) {
                                                markSellManualReview(guard.sellOpId());
                                                onFailed.run();
                                                return;
                                            }
                                            boolean promoted = false;
                                            try {
                                                promoted =
                                                        orderStore.promoteSellOrderToProven(
                                                                guard.sellOpId(),
                                                                snapshot.savedDatSha256OrNull(),
                                                                System.currentTimeMillis());
                                            } catch (RuntimeException ex) {
                                                plugin.getLogger()
                                                        .log(
                                                                Level.WARNING,
                                                                "trader sell promotion failed id="
                                                                        + guard.sellOpId(),
                                                                ex);
                                            }
                                            if (!promoted) {
                                                boolean alreadyProven =
                                                        orderStore
                                                                .findSellOrder(guard.sellOpId())
                                                                .map(
                                                                        row ->
                                                                                "REMOVED_SAVED_PROVEN"
                                                                                        .equals(row.state()))
                                                                .orElse(false);
                                                if (!alreadyProven) {
                                                    markSellManualReview(guard.sellOpId());
                                                    onFailed.run();
                                                    return;
                                                }
                                            }
                                            onProven.run();
                                        }));
        return true;
    }

    /** Plain-sell payment dispatch (legacy immediate or .dat-proven), completing via afterPay. */
    private void postPlainSellPayment(
            Player player,
            TraderGuiHolder holder,
            TraderDefinition def,
            List<ItemStack> consumed,
            int removed,
            long total,
            String period,
            Location dropAt,
            String idem,
            ControlContext ctx,
            SellGuard guard) {
        ActiveEco eco = economy().orElseThrow(() -> new IllegalStateException("economy unavailable"));
        eco.currency()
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
                                                                removed,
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
                                                                null,
                                                                guard)));
    }

    /**
     * §7.2 step 5 startup recovery. PREPARING rows are classified from the authoritative
     * {@code .dat} (before-image intact → tombstone-close without return; removal reflected →
     * promote with the read-back SHA and continue as proven). REMOVED_SAVED_PROVEN rows converge
     * through the Core two-axis inspection. MANUAL_REVIEW rows are never touched.
     */
    public CompletableFuture<Void> recoverPendingOnStartupAsync() {
        EquipmentOrderStore store = orderStore;
        if (store == null) {
            return CompletableFuture.completedFuture(null);
        }
        return CompletableFuture.runAsync(
                () -> {
                    List<EquipmentOrderStore.SellOrderRow> rows;
                    try {
                        rows = store.listRecoverableSellOrders();
                    } catch (RuntimeException ex) {
                        plugin.getLogger()
                                .log(Level.WARNING, "trader sell recovery listing failed", ex);
                        return;
                    }
                    for (EquipmentOrderStore.SellOrderRow row : rows) {
                        try {
                            recoverSellOrder(row);
                        } catch (Exception ex) {
                            plugin.getLogger()
                                    .log(
                                            Level.WARNING,
                                            "trader sell recovery failed id=" + row.sellOpId(),
                                            ex);
                            markSellManualReview(row.sellOpId());
                        }
                    }
                },
                recoveryWorker);
    }

    private void recoverSellOrder(EquipmentOrderStore.SellOrderRow row) throws Exception {
        PlayerdataSnapshotReader reader = snapshotReaderOrNull();
        if (reader == null) {
            markSellManualReview(row.sellOpId());
            return;
        }
        UUID playerUuid = UUID.fromString(row.playerUuid());
        PlayerdataSnapshotReader.PlayerdataSnapshot snapshot =
                reader.readAuthoritativeSnapshotAsync(playerUuid).get(15, TimeUnit.SECONDS);
        if (snapshot == null || !snapshot.isReadable()) {
            markSellManualReview(row.sellOpId());
            return;
        }
        if ("PREPARING".equals(row.state())) {
            Map<Integer, String> before = parseSlotFingerprintsJson(row.slotFingerprintsJson());
            boolean beforeIntact =
                    snapshot.sellSaveGen() == row.beforeSaveGen()
                            && fingerprintsMatchSnapshot(snapshot, before);
            boolean removalReflected =
                    snapshot.sellSaveGen() >= row.expectedSaveGen()
                            && isSha256Hex(snapshot.savedDatSha256OrNull())
                            && !fingerprintsMatchSnapshot(snapshot, before);
            if (beforeIntact) {
                recoverPreparingBeforeImageIntact(row);
                return;
            }
            if (!removalReflected) {
                markSellManualReview(row.sellOpId());
                return;
            }
            boolean promoted =
                    orderStore.promoteSellOrderToProven(
                            row.sellOpId(),
                            snapshot.savedDatSha256OrNull(),
                            System.currentTimeMillis());
            if (!promoted) {
                markSellManualReview(row.sellOpId());
                return;
            }
            recoverProvenSellOrder(
                    row.sellOpId(),
                    row.playerUuid(),
                    row.currencyId(),
                    row.amountMinor(),
                    row.removedItemsBase64Json(),
                    snapshot,
                    before,
                    row.expectedSaveGen());
            return;
        }
        if ("REMOVED_SAVED_PROVEN".equals(row.state())) {
            recoverProvenSellOrder(
                    row.sellOpId(),
                    row.playerUuid(),
                    row.currencyId(),
                    row.amountMinor(),
                    row.removedItemsBase64Json(),
                    snapshot,
                    parseSlotFingerprintsJson(row.slotFingerprintsJson()),
                    row.expectedSaveGen());
        }
    }

    private boolean fingerprintsMatchSnapshot(
            PlayerdataSnapshotReader.PlayerdataSnapshot snapshot, Map<Integer, String> expected) {
        for (Map.Entry<Integer, String> entry : expected.entrySet()) {
            String actual = snapshot.slotFingerprintOrNull(entry.getKey());
            if (actual == null) {
                actual = emptySlotFingerprint(entry.getKey());
            }
            if (!actual.equals(entry.getValue())) {
                return false;
            }
        }
        return true;
    }

    private void recoverPreparingBeforeImageIntact(EquipmentOrderStore.SellOrderRow row) throws Exception {
        ControlContext ctx = economy().map(ActiveEco::ctx).orElse(null);
        OperationService operations = operationServiceOrNull();
        if (ctx == null || operations == null) {
            markSellManualReview(row.sellOpId());
            return;
        }
        ExpectedOperationContract contract =
                ExpectedOperationContract.traderSellSource(
                        row.sellOpId(), row.playerUuid(), row.currencyId(), row.amountMinor());
        OperationInspectionResult inspection =
                operations
                        .inspectOperationByIdempotencyKeyAsync(
                                new OperationService.OperationInspectionRequest(contract, ctx))
                        .get(15, TimeUnit.SECONDS);
        if (inspection == null) {
            markSellManualReview(row.sellOpId());
            return;
        }
        switch (inspection.ledgerStatus()) {
            case ABSENT_STILL_POSSIBLE -> {
                AuthorizedOperationToken token = issueAbortToken(contract, ctx);
                if (token == null) {
                    markSellManualReview(row.sellOpId());
                    return;
                }
                OperationService.OperationExecutionResult exec =
                        operations
                                .abortUncommittedOperationAsync(
                                        new OperationService.AbortOperationRequest(contract, token, ctx))
                                .get(15, TimeUnit.SECONDS);
                if (exec != null && exec.status() == OperationService.OperationExecutionStatus.ABORTED_FENCED) {
                    orderStore.updateSellOrderState(
                            row.sellOpId(), "ABORTED_FENCED", System.currentTimeMillis());
                } else if (exec != null
                        && exec.status() == OperationService.OperationExecutionStatus.COMMITTED_VERIFIED) {
                    orderStore.updateSellOrderState(
                            row.sellOpId(), "PAID_COMPLETED", System.currentTimeMillis());
                } else {
                    markSellManualReview(row.sellOpId());
                }
            }
            case ABORTED_FENCED ->
                    orderStore.updateSellOrderState(
                            row.sellOpId(), "ABORTED_FENCED", System.currentTimeMillis());
            case COMMITTED_VERIFIED ->
                    orderStore.updateSellOrderState(
                            row.sellOpId(), "PAID_COMPLETED", System.currentTimeMillis());
            default -> markSellManualReview(row.sellOpId());
        }
    }

    private void recoverProvenSellOrder(
            String sellOpId,
            String playerUuid,
            String currencyIdValue,
            long amountMinor,
            String removedItemsJson,
            PlayerdataSnapshotReader.PlayerdataSnapshot snapshot,
            Map<Integer, String> beforeFingerprints,
            long expectedSaveGen)
            throws Exception {
        // Gate-3 P1-7: re-verify the authoritative .dat still proves this removal before any
        // Core-driven resend/terminalization. Unreadable, generation-regressed, hash-missing, or
        // before-image-intact (items present again) all quarantine to MANUAL_REVIEW — a tombstone
        // may only be finalized from the ABSENT + proven-removal path below or the
        // PREPARING before-image-intact path, never from a contradictory snapshot.
        if (snapshot == null
                || !snapshot.isReadable()
                || snapshot.sellSaveGen() < expectedSaveGen
                || !isSha256Hex(snapshot.savedDatSha256OrNull())
                || (beforeFingerprints != null
                        && !beforeFingerprints.isEmpty()
                        && fingerprintsMatchSnapshot(snapshot, beforeFingerprints))) {
            markSellManualReview(sellOpId);
            return;
        }
        ControlContext ctx = economy().map(ActiveEco::ctx).orElse(null);
        OperationService operations = operationServiceOrNull();
        CurrencyService currency = null;
        if (ctx != null) {
            try {
                currency = Bukkit.getServicesManager().load(CurrencyService.class);
            } catch (RuntimeException | LinkageError ex) {
                currency = null;
            }
        }
        if (ctx == null || operations == null) {
            markSellManualReview(sellOpId);
            return;
        }
        ExpectedOperationContract contract =
                ExpectedOperationContract.traderSellSource(
                        sellOpId, playerUuid, currencyIdValue, amountMinor);
        OperationInspectionResult inspection =
                operations
                        .inspectOperationByIdempotencyKeyAsync(
                                new OperationService.OperationInspectionRequest(contract, ctx))
                        .get(15, TimeUnit.SECONDS);
        if (inspection == null) {
            markSellManualReview(sellOpId);
            return;
        }
        switch (inspection.ledgerStatus()) {
            case COMMITTED_VERIFIED ->
                    orderStore.updateSellOrderState(
                            sellOpId, "PAID_COMPLETED", System.currentTimeMillis());
            case ABSENT_STILL_POSSIBLE -> {
                if (currency == null) {
                    markSellManualReview(sellOpId);
                    return;
                }
                CurrencyService.PostingResult posted =
                        currency
                                .postSourceRewardAsync(
                                        new CurrencyService.PostingRequest(
                                                new IdempotencyKey(sellOpId),
                                                new PlayerId(playerUuid),
                                                UNUSED_SINK,
                                                Money.ofMinor(new CurrencyId(currencyIdValue), amountMinor),
                                                ctx,
                                                "trader_sell"))
                                .get(15, TimeUnit.SECONDS);
                if (posted != null && posted.errorCode() == FuguErrorCode.OK) {
                    orderStore.updateSellOrderState(
                            sellOpId, "PAID_COMPLETED", System.currentTimeMillis());
                    return;
                }
                // Resend did not confirm: fence, then verified return, else quarantine.
                AuthorizedOperationToken token = issueAbortToken(contract, ctx);
                if (token == null) {
                    markSellManualReview(sellOpId);
                    return;
                }
                OperationService.OperationExecutionResult exec =
                        operations
                                .abortUncommittedOperationAsync(
                                        new OperationService.AbortOperationRequest(contract, token, ctx))
                                .get(15, TimeUnit.SECONDS);
                if (exec != null
                        && (exec.status() == OperationService.OperationExecutionStatus.ABORTED_FENCED
                                || exec.status()
                                        == OperationService.OperationExecutionStatus.INSUFFICIENT_FUNDS_FENCED)) {
                    returnItemsAfterFence(sellOpId, playerUuid, removedItemsJson, ctx);
                } else if (exec != null
                        && exec.status() == OperationService.OperationExecutionStatus.COMMITTED_VERIFIED) {
                    orderStore.updateSellOrderState(
                            sellOpId, "PAID_COMPLETED", System.currentTimeMillis());
                } else {
                    markSellManualReview(sellOpId);
                }
            }
            case ABORTED_FENCED -> returnItemsAfterFence(sellOpId, playerUuid, removedItemsJson, ctx);
            default -> markSellManualReview(sellOpId);
        }
    }

    private void returnItemsAfterFence(
            String sellOpId, String playerUuid, String removedItemsJson, ControlContext ctx) throws Exception {
        List<ItemStack> items;
        try {
            items = parseRemovedItems(removedItemsJson);
        } catch (RuntimeException ex) {
            markSellManualReview(sellOpId);
            return;
        }
        Boolean returned =
                returnOrMailVerifiedAsync(UUID.fromString(playerUuid), sellOpId, items, ctx)
                        .get(30, TimeUnit.SECONDS);
        if (Boolean.TRUE.equals(returned)) {
            orderStore.updateSellOrderState(sellOpId, "ABORTED_FENCED", System.currentTimeMillis());
        } else {
            markSellManualReview(sellOpId);
        }
    }

    // Gate-3 P1-1: the legacy returnOrMail path (with its ground-drop fallback) is deleted.
    // All returns now go through returnOrMailVerifiedAsync (verified inventory restore with a
    // .dat proof, or verified Core mail) after a proven ABORTED_FENCED tombstone.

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
