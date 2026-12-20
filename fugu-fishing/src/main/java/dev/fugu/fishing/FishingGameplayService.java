package dev.fugu.fishing;

import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.contracts.error.FuguErrorCode;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Shared transactional gameplay actions (catch delivery, market selling, shop buying,
 * milestone claiming, and player preferences) used by commands, Chest GUI, Companion bridge, and Hub panel.
 */
public final class FishingGameplayService {
    public record InventoryFishSlot(
            int slot,
            StoredFish fish,
            FishSpecies species,
            int amount,
            long unitSellCoins) {
        public long sellCoins() {
            return Math.multiplyExact(unitSellCoins, Math.max(1, amount));
        }
    }

    interface SellSlotItem<T> {
        int slot();

        StoredFish fish();

        FishSpecies species();

        int amount();

        long unitSellCoins();

        T rawStack();
    }

    interface SellInventoryAdapter<T> {
        List<SellSlotItem<T>> listFishSlots();

        SellSlotItem<T> readSlot(int slot);

        boolean isSlotEmpty(int slot);

        T cloneStack(T stack);

        T withAmount(T stack, int amount);

        void clearSlot(int slot);

        void setSlot(int slot, T stack);

        void restoreOrDrop(int slot, T stack);
    }

    private record RemovedBatchSlot<T>(
            int slot, T originalBackup, T takenBackup, int takenAmount, int originalAmount) {}

    public record OpResult(boolean ok, String tone, String message) {
        static OpResult ok(String message) {
            return new OpResult(true, "ok", message);
        }

        static OpResult info(String message) {
            return new OpResult(false, "info", message);
        }

        static OpResult warn(String message) {
            return new OpResult(false, "warn", message);
        }

        static OpResult danger(String message) {
            return new OpResult(false, "danger", message);
        }
    }

    private final Logger logger;
    private final FishingConfig config;
    private final FishingDatabase database;
    private final FishingEconomy economy;
    private final FishingTournamentService tourneyService;
    private final FishingLifeBridge lifeBridge;
    private final Set<UUID> inFlightPlayers = ConcurrentHashMap.newKeySet();
    private Runnable playerUpdateHook;

    public FishingGameplayService(
            JavaPlugin plugin,
            FishingConfig config,
            FishingDatabase database,
            FishingEconomy economy,
            FishingTournamentService tourneyService) {
        this(
                Objects.requireNonNull(plugin, "plugin").getLogger(),
                config,
                database,
                economy,
                Objects.requireNonNull(tourneyService, "tourneyService"),
                null);
    }

    public FishingGameplayService(
            JavaPlugin plugin,
            FishingConfig config,
            FishingDatabase database,
            FishingEconomy economy,
            FishingTournamentService tourneyService,
            FishingLifeBridge lifeBridge) {
        this(
                Objects.requireNonNull(plugin, "plugin").getLogger(),
                config,
                database,
                economy,
                tourneyService,
                lifeBridge);
    }

    FishingGameplayService(
            Logger logger,
            FishingConfig config,
            FishingDatabase database,
            FishingEconomy economy,
            FishingTournamentService tourneyService) {
        this(logger, config, database, economy, tourneyService, null);
    }

    FishingGameplayService(
            Logger logger,
            FishingConfig config,
            FishingDatabase database,
            FishingEconomy economy,
            FishingTournamentService tourneyService,
            FishingLifeBridge lifeBridge) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.config = Objects.requireNonNull(config, "config");
        this.database = Objects.requireNonNull(database, "database");
        this.economy = Objects.requireNonNull(economy, "economy");
        this.tourneyService = tourneyService;
        this.lifeBridge = lifeBridge;
    }

    public void setPlayerUpdateHook(Runnable hook) {
        this.playerUpdateHook = hook;
    }

    public void deliverCaughtFish(
            Player player,
            FishCatalog.RolledFish rolled,
            double sizeBonusFraction,
            boolean minigameSuccess) {
        deliverCaughtFish(player, rolled, sizeBonusFraction, minigameSuccess, null);
    }

    public void deliverCaughtFish(
            Player player,
            FishCatalog.RolledFish rolled,
            double sizeBonusFraction,
            boolean minigameSuccess,
            UUID castId) {
        if (player == null || !player.isOnline() || rolled == null) {
            return;
        }
        FishSpecies species = rolled.species();
        double finalSize =
                minigameSuccess
                        ? FishCatalog.applyMinigameSizeBonus(species, rolled.sizeCm(), sizeBonusFraction)
                        : rolled.sizeCm();
        double finalWeight = FishCatalog.calculateWeightKg(species, finalSize);
        long sellCoins = FishCatalog.calculateSellCoins(species, finalSize, minigameSuccess);
        long nowMs = System.currentTimeMillis();

        StoredFish stored =
                new StoredFish(
                        species.id(),
                        species.rarity(),
                        finalSize,
                        finalWeight,
                        player.getUniqueId(),
                        player.getName(),
                        nowMs,
                        minigameSuccess);
        FishingRodHelper.giveOrDrop(player, FishItems.createFishItem(stored));

        FishingDatabase.CatchRecordResult rec = null;
        int discovered = 0;
        Set<Integer> claimed = Set.of();
        try {
            rec =
                    database.recordCatchAndCompareRecord(
                            player.getUniqueId(),
                            player.getName(),
                            species.id(),
                            finalSize,
                            finalWeight,
                            nowMs);
            discovered = database.countDiscoveredSpecies(player.getUniqueId());
            claimed = database.getClaimedMilestones(player.getUniqueId());
        } catch (IOException ex) {
            logger.log(Level.WARNING, "Failed to record catch in fishing.db", ex);
        }

        if (tourneyService != null) {
            tourneyService.recordCatch(player, stored, species);
        }

        String bonusTag = minigameSuccess ? " §a[★引き上げ+30%]" : "";
        String naburaTag = rolled.inNabura() ? " §b[ナブラ]" : "";
        player.sendMessage(
                Component.text(
                        species.rarity().colorCode()
                                + "◆ [" + species.rarity().jaLabel() + "] §f" + species.jaName()
                                + String.format(Locale.US, " §b%.1f cm §7(%.2f kg)", finalSize, finalWeight)
                                + " §e査定:" + FishingRodHelper.formatCoins(sellCoins) + "C"
                                + bonusTag
                                + naburaTag));

        if (rec != null) {
            if (rec.firstDiscovery()) {
                player.sendMessage(
                        Component.text(
                                "§a★ 図鑑新種登録！ §f" + species.jaName()
                                        + " §7(" + discovered + "/" + FishCatalog.TOTAL_SPECIES + ")"));
                for (Integer milestone : config.milestones().keySet()) {
                    if (discovered >= milestone && !claimed.contains(milestone)) {
                        player.sendMessage(
                                Component.text(
                                        "§6◆ 図鑑マイルストーン " + milestone + "種達成！ /fish dex から報酬を受け取れます"));
                    }
                }
            }
            if (rec.worldRecord()) {
                String prevTxt =
                        rec.previousWorldRecordSizeCm() == null
                                ? "初記録"
                                : String.format(Locale.US, "旧 %.1f cm", rec.previousWorldRecordSizeCm());
                Bukkit.broadcast(
                        Component.text(
                                "§6★ [釣り世界記録更新] §f" + player.getName()
                                        + " が " + species.rarity().colorCode() + species.jaName()
                                        + String.format(Locale.US, " §b%.1f cm §7(%s)§6 を釣り上げました！", finalSize, prevTxt)));
            }
        }

        if (species.rarity() == FishRarity.EPIC || species.rarity() == FishRarity.LEGENDARY) {
            Bukkit.broadcast(
                    Component.text(
                            species.rarity().colorCode()
                                    + "★ [大物釣獲] §f" + player.getName()
                                    + " が " + species.rarity().colorCode() + species.jaName()
                                    + String.format(Locale.US, " §7(%.1f cm)§f を釣り上げた！", finalSize)));
            player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.1f);
            player.getWorld()
                    .spawnParticle(
                            species.rarity() == FishRarity.LEGENDARY ? Particle.TOTEM_OF_UNDYING : Particle.FIREWORK,
                            player.getLocation().add(0.0, 1.2, 0.0),
                            24,
                            0.5,
                            0.5,
                            0.5,
                            0.08);
        }
        notifyUpdate();
        try {
            AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH3_FISH);
        } catch (Throwable ignored) {
            // guide is optional; never affect the primary action
        }
        if (castId != null && lifeBridge != null) {
            try {
                lifeBridge.recordCustomCatch(
                        player.getUniqueId(), castId, species.id(), species.rarity(), Instant.now());
            } catch (RuntimeException | LinkageError ex) {
                logger.log(Level.FINE, "Failed to record FuguLife fishing activity", ex);
            }
        }
    }

    public List<InventoryFishSlot> listInventoryFish(Player player) {
        List<InventoryFishSlot> out = new ArrayList<>();
        if (player == null) {
            return out;
        }
        int bonusBps = currentSellBonusBps(player.getUniqueId());
        PlayerInventory inv = player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack stack = inv.getItem(i);
            Optional<StoredFish> fishOpt = FishItems.readFish(stack);
            if (fishOpt.isEmpty()) {
                continue;
            }
            StoredFish fish = fishOpt.get();
            Optional<FishSpecies> speciesOpt = FishCatalog.find(fish.fishId());
            if (speciesOpt.isEmpty()) {
                continue;
            }
            FishSpecies species = speciesOpt.get();
            int amount = Math.max(1, stack.getAmount());
            out.add(inventorySlotWithBonus(i, fish, species, amount, player.getUniqueId(), bonusBps));
        }
        return out;
    }

    static InventoryFishSlot inventorySlotWithBonus(
            int slot, StoredFish fish, FishSpecies species, int amount, UUID sellerId, int bonusBps) {
        long base = FishCatalog.calculateSellCoins(species, fish.sizeCm(), fish.minigameBonus());
        boolean selfCaught = sellerId != null && sellerId.equals(fish.catcherUuid());
        long unit;
        try {
            unit = FishingSellBonus.unitSellCoins(base, selfCaught, bonusBps);
        } catch (ArithmeticException ex) {
            unit = base;
        }
        return new InventoryFishSlot(slot, fish, species, Math.max(1, amount), unit);
    }

    private int currentSellBonusBps(UUID playerId) {
        if (lifeBridge == null || playerId == null) {
            return 0;
        }
        try {
            return lifeBridge.sellBonusBps(playerId);
        } catch (RuntimeException | LinkageError ex) {
            logger.log(Level.FINE, "Failed to resolve FuguLife sell bonus bps", ex);
            return 0;
        }
    }

    private <T> String restoreSlotOrMark(SellInventoryAdapter<T> inv, int slot, T backup) {
        try {
            inv.restoreOrDrop(slot, backup);
            return "RESTORED";
        } catch (RuntimeException | LinkageError ex) {
            logger.log(Level.WARNING, "Failed to restore sold fish slot " + slot, ex);
            return "ROLLBACK_FAILED";
        }
    }

    private <T> String restoreBatchOrMark(SellInventoryAdapter<T> inv, List<RemovedBatchSlot<T>> planned) {
        boolean failed = false;
        for (RemovedBatchSlot<T> item : planned) {
            try {
                if (item.takenAmount() >= item.originalAmount()) {
                    inv.restoreOrDrop(item.slot(), item.originalBackup());
                } else {
                    SellSlotItem<T> cur = inv.readSlot(item.slot());
                    if (cur != null && cur.amount() == item.originalAmount() - item.takenAmount()) {
                        inv.setSlot(item.slot(), item.originalBackup());
                    } else {
                        inv.restoreOrDrop(item.slot(), item.takenBackup());
                    }
                }
            } catch (RuntimeException | LinkageError ex) {
                failed = true;
                logger.log(Level.WARNING, "Failed to restore sold fish slot " + item.slot(), ex);
            }
        }
        return failed ? "ROLLBACK_FAILED" : "RESTORED";
    }

    private void updateSellAuditOutcome(
            String saleId, String status, String operationId, String errorCode, Instant now) {
        try {
            database.updateSellAuditOutcome(
                    saleId, status, operationId, errorCode, now == null ? System.currentTimeMillis() : now.toEpochMilli());
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to update fishing sell audit: saleId=" + saleId + ", status=" + status,
                    ex);
        }
    }

    private static String normalizeOperationId(String operationId) {
        return operationId == null || operationId.isBlank() ? null : operationId;
    }

    public OpResult sellSlot(Player player, int slot) {
        if (player == null || !player.isOnline() || slot < 0 || slot >= 36) {
            return OpResult.warn("売却対象のスロットが無効です");
        }
        UUID playerId = player.getUniqueId();
        if (!inFlightPlayers.add(playerId)) {
            return OpResult.warn("別の取引処理が進行中です");
        }
        try {
            return executeSellSlot(
                    playerId,
                    player.getName(),
                    slot,
                    new BukkitSellInventoryAdapter(player),
                    Instant.now(),
                    () -> player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.35f));
        } finally {
            inFlightPlayers.remove(playerId);
        }
    }

    public OpResult sellAll(Player player) {
        if (player == null || !player.isOnline()) {
            return OpResult.warn("オンライン中のみ売却できます");
        }
        UUID playerId = player.getUniqueId();
        if (!inFlightPlayers.add(playerId)) {
            return OpResult.warn("別の取引処理が進行中です");
        }
        try {
            return executeSellAll(
                    playerId,
                    player.getName(),
                    new BukkitSellInventoryAdapter(player),
                    Instant.now(),
                    () -> player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.9f, 1.4f));
        } finally {
            inFlightPlayers.remove(playerId);
        }
    }

    <T> OpResult executeSellSlot(
            UUID playerId,
            String playerName,
            int slot,
            SellInventoryAdapter<T> inv,
            Instant now,
            Runnable onSuccessEffect) {
        if (playerId == null || inv == null || slot < 0 || slot >= 36) {
            return OpResult.warn("売却対象のスロットが無効です");
        }
        int bonusBps = currentSellBonusBps(playerId);
        SellSlotItem<T> entry = inv.readSlot(slot);
        if (entry == null) {
            return inv.isSlotEmpty(slot) ? OpResult.warn("指定スロットにカスタム魚がありません") : OpResult.warn("不明な魚種データまたはカスタム魚ではありません");
        }
        int amount = Math.max(1, entry.amount());
        long baseUnit = Math.max(1L, entry.unitSellCoins());
        boolean selfCaught = entry.fish() != null && playerId.equals(entry.fish().catcherUuid());
        long bonusUnit;
        long unitCoins;
        long totalCoins;
        long totalBaseCoins;
        long totalBonusCoins;
        try {
            bonusUnit = FishingSellBonus.bonusCoins(baseUnit, selfCaught ? bonusBps : 0);
            unitCoins = Math.addExact(baseUnit, bonusUnit);
            totalCoins = Math.multiplyExact(unitCoins, amount);
            totalBaseCoins = Math.multiplyExact(baseUnit, amount);
            totalBonusCoins = Math.multiplyExact(bonusUnit, amount);
        } catch (ArithmeticException ex) {
            return OpResult.warn("売却額が不正です");
        }

        UUID operationKey = UUID.randomUUID();
        String saleId = operationKey.toString();
        long reservedMinor;
        try {
            reservedMinor = config.coinsToMinor(totalCoins);
        } catch (ArithmeticException ex) {
            logger.log(Level.WARNING, "sellSlot reserved amount overflow", ex);
            return OpResult.warn("売却額が不正です");
        }
        FishingDatabase.SellAuditItem auditItem =
                new FishingDatabase.SellAuditItem(
                        entry.fish().fishId(),
                        entry.species().jaName(),
                        entry.fish().catcherUuid(),
                        amount,
                        entry.fish().sizeCm(),
                        entry.fish().minigameBonus(),
                        baseUnit,
                        bonusUnit,
                        unitCoins,
                        selfCaught);
        long auditNowMs = now == null ? System.currentTimeMillis() : now.toEpochMilli();
        FishingDatabase.SellAuditRecord auditRecord =
                new FishingDatabase.SellAuditRecord(
                        saleId,
                        playerId,
                        playerName == null ? "" : playerName,
                        FishingDatabase.dayKey(now),
                        "SINGLE",
                        "PREPARED",
                        totalBaseCoins,
                        bonusBps,
                        totalBonusCoins,
                        totalCoins,
                        reservedMinor,
                        null,
                        null,
                        FishingDatabase.encodeSellAuditItems(List.of(auditItem)),
                        auditNowMs,
                        auditNowMs);
        try {
            database.insertSellAudit(auditRecord);
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "Failed to insert fishing sell audit before sellSlot", ex);
            return OpResult.danger("売却処理中にエラーが発生しました");
        }

        T backup = inv.cloneStack(entry.rawStack());
        // Remove fish from inventory BEFORE posting CurrencyService credit (fail-closed anti-dupe).
        inv.clearSlot(slot);

        FishingEconomy.SellOutcome outcome;
        try {
            outcome = economy.sellFishAtomic(database, operationKey, playerId, totalCoins, now);
        } catch (IOException ex) {
            String auditStatus = restoreSlotOrMark(inv, slot, backup);
            updateSellAuditOutcome(saleId, auditStatus, null, "IO_EXCEPTION", now);
            logger.log(Level.WARNING, "sellSlot SQLite failure", ex);
            notifyUpdate();
            return OpResult.danger("売却処理中にエラーが発生しました");
        }
        if (!outcome.isOk()) {
            if (outcome.errorCode() == FuguErrorCode.COMMIT_UNKNOWN) {
                logger.warning(
                        "COMMIT_UNKNOWN on fishing sellSlot (fail-closed, item NOT restored): operationKey="
                                + operationKey
                                + ", operationId="
                                + outcome.operationId()
                                + ", player="
                                + playerName
                                + " ("
                                + playerId
                                + "), fishId="
                                + entry.fish().fishId()
                                + ", amount="
                                + amount
                                + ", totalCoins="
                                + totalCoins);
                updateSellAuditOutcome(
                        saleId,
                        "COMMIT_UNKNOWN",
                        normalizeOperationId(outcome.operationId()),
                        "COMMIT_UNKNOWN",
                        now);
            } else {
                String auditStatus = restoreSlotOrMark(inv, slot, backup);
                updateSellAuditOutcome(
                        saleId,
                        auditStatus,
                        normalizeOperationId(outcome.operationId()),
                        outcome.errorCode() == null ? null : outcome.errorCode().name(),
                        now);
            }
            notifyUpdate();
            return mapSellFailure(outcome);
        }
        updateSellAuditOutcome(saleId, "SOLD", normalizeOperationId(outcome.operationId()), null, now);
        if (onSuccessEffect != null) {
            onSuccessEffect.run();
        }
        notifyUpdate();
        long remCoins = config.minorToCoins(outcome.dailyRemainingMinor());
        String countSuffix = amount > 1 ? " ×" + amount : "";
        return OpResult.ok(
                entry.species().jaName() + countSuffix + " を " + FishingRodHelper.formatCoins(totalCoins)
                        + " コインで売却しました（本日残枠: " + FishingRodHelper.formatCoins(remCoins) + "C）");
    }

    <T> OpResult executeSellAll(
            UUID playerId,
            String playerName,
            SellInventoryAdapter<T> inv,
            Instant now,
            Runnable onSuccessEffect) {
        if (playerId == null || inv == null) {
            return OpResult.warn("売却対象が無効です");
        }
        int bonusBps = currentSellBonusBps(playerId);
        List<SellSlotItem<T>> slots = inv.listFishSlots();
        if (slots.isEmpty()) {
            return OpResult.info("売却できるカスタム魚がインベントリにありません");
        }
        if (!economy.isLedgerAvailable()) {
            return OpResult.danger("経済サーバーが停止・メンテナンス中のため売却できません");
        }

        String dayKey = FishingDatabase.dayKey(now);
        long limitMinor = config.dailySellLimitMinor();
        long soldMinor;
        try {
            soldMinor = database.getDailySoldMinor(playerId, dayKey);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "sellAll SQLite read failure", ex);
            return OpResult.danger("売却処理中にエラーが発生しました");
        }
        long remainingCoins = config.minorToCoins(Math.max(0L, limitMinor - soldMinor));
        if (remainingCoins <= 0L) {
            return OpResult.warn("本日の売却上限 (" + FishingRodHelper.formatCoins(config.dailySellLimitCoins()) + " コイン) に達しているため売却できません");
        }

        List<RemovedBatchSlot<T>> planned = new ArrayList<>();
        List<FishingDatabase.SellAuditItem> auditItems = new ArrayList<>();
        long batchTotalCoins = 0L;
        long batchBaseTotalCoins = 0L;
        long batchBonusTotalCoins = 0L;
        int batchFishCount = 0;
        boolean stoppedByCap = false;
        try {
            for (SellSlotItem<T> entry : slots) {
                int amount = Math.max(1, entry.amount());
                long baseUnit = Math.max(1L, entry.unitSellCoins());
                boolean selfCaught = entry.fish() != null && playerId.equals(entry.fish().catcherUuid());
                long bonusUnit = FishingSellBonus.bonusCoins(baseUnit, selfCaught ? bonusBps : 0);
                long unitCoins = Math.addExact(baseUnit, bonusUnit);
                long maxFit = remainingCoins / unitCoins;
                int takeCount = (int) Math.min(amount, maxFit);
                if (takeCount <= 0) {
                    stoppedByCap = true;
                    continue;
                }
                if (takeCount < amount) {
                    stoppedByCap = true;
                }
                long value = Math.multiplyExact(unitCoins, takeCount);
                long baseValue = Math.multiplyExact(baseUnit, takeCount);
                long bonusValue = Math.multiplyExact(bonusUnit, takeCount);
                remainingCoins -= value;
                batchTotalCoins = Math.addExact(batchTotalCoins, value);
                batchBaseTotalCoins = Math.addExact(batchBaseTotalCoins, baseValue);
                batchBonusTotalCoins = Math.addExact(batchBonusTotalCoins, bonusValue);
                batchFishCount += takeCount;
                auditItems.add(
                        new FishingDatabase.SellAuditItem(
                                entry.fish().fishId(),
                                entry.species().jaName(),
                                entry.fish().catcherUuid(),
                                takeCount,
                                entry.fish().sizeCm(),
                                entry.fish().minigameBonus(),
                                baseUnit,
                                bonusUnit,
                                unitCoins,
                                selfCaught));
                T origBackup = inv.cloneStack(entry.rawStack());
                T takenBackup = inv.withAmount(inv.cloneStack(entry.rawStack()), takeCount);
                planned.add(new RemovedBatchSlot<>(entry.slot(), origBackup, takenBackup, takeCount, amount));
            }
        } catch (ArithmeticException ex) {
            return OpResult.warn("売却額が不正です");
        }
        if (batchFishCount == 0 || planned.isEmpty()) {
            return OpResult.warn("本日の売却上限 (" + FishingRodHelper.formatCoins(config.dailySellLimitCoins()) + " コイン) に達しているため売却できません");
        }

        UUID operationKey = UUID.randomUUID();
        String saleId = operationKey.toString();
        long reservedMinor;
        try {
            reservedMinor = config.coinsToMinor(batchTotalCoins);
        } catch (ArithmeticException ex) {
            logger.log(Level.WARNING, "sellAll reserved amount overflow", ex);
            return OpResult.warn("売却額が不正です");
        }
        long auditNowMs = now == null ? System.currentTimeMillis() : now.toEpochMilli();
        FishingDatabase.SellAuditRecord auditRecord =
                new FishingDatabase.SellAuditRecord(
                        saleId,
                        playerId,
                        playerName == null ? "" : playerName,
                        dayKey,
                        "BULK",
                        "PREPARED",
                        batchBaseTotalCoins,
                        bonusBps,
                        batchBonusTotalCoins,
                        batchTotalCoins,
                        reservedMinor,
                        null,
                        null,
                        FishingDatabase.encodeSellAuditItems(auditItems),
                        auditNowMs,
                        auditNowMs);
        try {
            database.insertSellAudit(auditRecord);
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.WARNING, "Failed to insert fishing sell audit before sellAll", ex);
            return OpResult.danger("売却処理中にエラーが発生しました");
        }

        // Remove all selected items BEFORE posting the single batched CurrencyService credit.
        for (RemovedBatchSlot<T> item : planned) {
            if (item.takenAmount() >= item.originalAmount()) {
                inv.clearSlot(item.slot());
            } else {
                inv.setSlot(
                        item.slot(),
                        inv.withAmount(inv.cloneStack(item.originalBackup()), item.originalAmount() - item.takenAmount()));
            }
        }

        FishingEconomy.SellOutcome outcome;
        try {
            outcome = economy.sellFishAtomic(database, operationKey, playerId, batchTotalCoins, now);
        } catch (IOException ex) {
            String auditStatus = restoreBatchOrMark(inv, planned);
            updateSellAuditOutcome(saleId, auditStatus, null, "IO_EXCEPTION", now);
            logger.log(Level.WARNING, "sellAll SQLite failure", ex);
            notifyUpdate();
            return OpResult.danger("売却処理中にエラーが発生しました");
        }
        if (!outcome.isOk()) {
            if (outcome.errorCode() == FuguErrorCode.COMMIT_UNKNOWN) {
                logger.warning(
                        "COMMIT_UNKNOWN on fishing sellAll (fail-closed, items NOT restored): operationKey="
                                + operationKey
                                + ", operationId="
                                + outcome.operationId()
                                + ", player="
                                + playerName
                                + " ("
                                + playerId
                                + "), fishCount="
                                + batchFishCount
                                + ", totalCoins="
                                + batchTotalCoins);
                updateSellAuditOutcome(
                        saleId,
                        "COMMIT_UNKNOWN",
                        normalizeOperationId(outcome.operationId()),
                        "COMMIT_UNKNOWN",
                        now);
            } else {
                String auditStatus = restoreBatchOrMark(inv, planned);
                updateSellAuditOutcome(
                        saleId,
                        auditStatus,
                        normalizeOperationId(outcome.operationId()),
                        outcome.errorCode() == null ? null : outcome.errorCode().name(),
                        now);
            }
            notifyUpdate();
            return mapSellFailure(outcome);
        }
        updateSellAuditOutcome(saleId, "SOLD", normalizeOperationId(outcome.operationId()), null, now);

        if (onSuccessEffect != null) {
            onSuccessEffect.run();
        }
        notifyUpdate();
        String capSuffix = stoppedByCap ? "（日次上限到達分は手元に残しました）" : "";
        return OpResult.ok(
                batchFishCount + "匹の魚を合計 " + FishingRodHelper.formatCoins(batchTotalCoins) + " コインで売却しました" + capSuffix);
    }

    public OpResult buyShopItem(Player player, String itemId) {
        Optional<FishingShopCatalog.ShopItem> opt = FishingShopCatalog.find(itemId);
        if (opt.isEmpty()) {
            return OpResult.warn("商品が見つかりません: " + itemId);
        }
        FishingShopCatalog.ShopItem item = opt.get();
        if (item.displayKitKind() != null) {
            // B-238: display kits are equipment. The legacy direct sink charge is abolished here;
            // purchases go through TraderEquipmentService (common quote + /fugu claim mail) and
            // require the blocks-trader unlock. Fail-closed: no charge, no hand-over.
            return OpResult.warn(
                    item.jaName()
                            + " は建築士『トビ』解放後の共通購入から購入できます（釣り具店からの直接購入は終了しました）");
        }
        long priceMinor = config.coinsToMinor(item.priceCoins());
        FishingEconomy.PayResult pay =
                economy.chargeSink(
                                UUID.randomUUID(),
                                "shop-" + item.id(),
                                player.getUniqueId(),
                                priceMinor,
                                "fishing-shop")
                        .join();
        if (!pay.ok()) {
            if (pay.nsf()) {
                return OpResult.warn("残高不足です（必要: " + FishingRodHelper.formatCoins(item.priceCoins()) + " コイン）");
            }
            return OpResult.danger("購入処理に失敗しました: " + pay.errorCode());
        }
        // Equipment kits returned above; only baits reach the legacy direct purchase.
        ItemStack reward = FishItems.createBaitItem(item.baitType(), item.bundleCount());
        FishingRodHelper.giveOrDrop(player, reward);
        player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_YES, 0.8f, 1.15f);
        notifyUpdate();
        return OpResult.ok(
                item.jaName() + " ×" + item.bundleCount() + " を " + FishingRodHelper.formatCoins(item.priceCoins()) + " コインで購入しました");
    }

    /**
     * B-238 equipment purchase through the common facade (quote + commit; item arrives by Core
     * mail). Fail-closed: unknown SKUs and absent services resolve to a rejected result with zero
     * charge. Used by the chest GUI click path; the Companion bridge commits client-held quotes
     * through {@link FishingEquipmentProvider#commitPurchaseAsync} directly.
     */
    public java.util.concurrent.CompletableFuture<
                    dev.fugu.api.trader.TraderEquipmentService.EquipmentPurchaseResult>
            buyEquipmentCommonAsync(Player player, String itemId, long viewEpoch) {
        if (player == null) {
            return java.util.concurrent.CompletableFuture.completedFuture(
                    dev.fugu.api.trader.TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            dev.fugu.api.trader.EquipmentRejectReason.PURCHASES_DISABLED,
                            "PURCHASES_DISABLED"));
        }
        Optional<DisplayKitKind> kind = FishingEquipmentProvider.kindFromItemId(itemId);
        if (kind.isEmpty()) {
            return java.util.concurrent.CompletableFuture.completedFuture(
                    dev.fugu.api.trader.TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            dev.fugu.api.trader.EquipmentRejectReason.PRICE_OR_GENERATION_MISMATCH,
                            "PRICE_OR_GENERATION_MISMATCH"));
        }
        try {
            return FishingEquipmentProvider.buyCommonAsync(player.getUniqueId(), kind.get(), viewEpoch)
                    .handle(
                            (result, err) ->
                                    err == null && result != null
                                            ? result
                                            : dev.fugu.api.trader.TraderEquipmentService
                                                    .EquipmentPurchaseResult.rejected(
                                                            dev.fugu.api.trader.EquipmentRejectReason
                                                                    .SERVER_CONTRACT_UNSUPPORTED,
                                                            "SERVER_CONTRACT_UNSUPPORTED"));
        } catch (RuntimeException | LinkageError ex) {
            return java.util.concurrent.CompletableFuture.completedFuture(
                    dev.fugu.api.trader.TraderEquipmentService.EquipmentPurchaseResult.rejected(
                            dev.fugu.api.trader.EquipmentRejectReason.SERVER_CONTRACT_UNSUPPORTED,
                            "SERVER_CONTRACT_UNSUPPORTED"));
        }
    }

    public OpResult claimMilestone(Player player, int milestoneCount) {
        long rewardCoins = config.milestoneRewardCoins(milestoneCount);
        if (rewardCoins <= 0L) {
            return OpResult.warn("無効なマイルストーンです: " + milestoneCount);
        }
        try {
            int discovered = database.countDiscoveredSpecies(player.getUniqueId());
            if (discovered < milestoneCount) {
                return OpResult.warn("まだ " + milestoneCount + " 種に達していません（現在 " + discovered + "/" + FishCatalog.TOTAL_SPECIES + "）");
            }
            if (!database.claimMilestone(player.getUniqueId(), milestoneCount, System.currentTimeMillis())) {
                return OpResult.info("このマイルストーン報酬はすでに受取済みです");
            }
            long rewardMinor = config.coinsToMinor(rewardCoins);
            FishingEconomy.PayResult pay =
                    economy.creditSource(
                                    UUID.randomUUID(),
                                    "milestone-" + milestoneCount,
                                    player.getUniqueId(),
                                    rewardMinor,
                                    "fishing-dex-milestone")
                            .join();
            if (!pay.ok()) {
                if (pay.errorCode() != FuguErrorCode.COMMIT_UNKNOWN) {
                    database.unclaimMilestone(player.getUniqueId(), milestoneCount);
                } else {
                    logger.warning(
                            "COMMIT_UNKNOWN on milestone claim (fail-closed): player="
                                    + player.getName()
                                    + " ("
                                    + player.getUniqueId()
                                    + "), milestone="
                                    + milestoneCount
                                    + ", coins="
                                    + rewardCoins);
                }
                return OpResult.danger("報酬付与に失敗しました: " + pay.errorCode());
            }
            String title = config.milestoneTitle(milestoneCount);
            if (!title.isEmpty()) {
                FishingDatabase.PlayerPrefs prefs =
                        database.getPlayerPrefs(player.getUniqueId(), config.minigameDefaultEnabled());
                database.upsertPlayerPrefs(
                        new FishingDatabase.PlayerPrefs(
                                player.getUniqueId(),
                                prefs.minigameEnabled(),
                                prefs.classicUi(),
                                true,
                                title));
            }
            player.playSound(player.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9f, 1.2f);
            notifyUpdate();
            String titleSuffix = title.isEmpty() ? "" : " ＋ 称号「" + title + "」獲得！";
            return OpResult.ok(
                    "図鑑 " + milestoneCount + "種報酬 +" + FishingRodHelper.formatCoins(rewardCoins) + " コイン" + titleSuffix);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "Failed milestone claim", ex);
            return OpResult.danger("報酬データの保存に失敗しました");
        }
    }

    public boolean toggleMinigame(UUID playerUuid, Boolean explicitState) {
        try {
            FishingDatabase.PlayerPrefs cur =
                    database.getPlayerPrefs(playerUuid, config.minigameDefaultEnabled());
            boolean next = explicitState != null ? explicitState : !cur.minigameEnabled();
            database.upsertPlayerPrefs(
                    new FishingDatabase.PlayerPrefs(
                            playerUuid,
                            next,
                            cur.classicUi(),
                            cur.titleUnlocked(),
                            cur.activeTitle()));
            notifyUpdate();
            return next;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "Failed to update minigame pref", ex);
            return config.minigameDefaultEnabled();
        }
    }

    public void setClassicUi(UUID playerUuid, boolean classicUi) {
        try {
            FishingDatabase.PlayerPrefs cur =
                    database.getPlayerPrefs(playerUuid, config.minigameDefaultEnabled());
            database.upsertPlayerPrefs(
                    new FishingDatabase.PlayerPrefs(
                            playerUuid,
                            cur.minigameEnabled(),
                            classicUi,
                            cur.titleUnlocked(),
                            cur.activeTitle()));
        } catch (IOException ex) {
            logger.log(Level.WARNING, "Failed to update classic_ui pref", ex);
        }
    }

    public FishingDatabase.PlayerPrefs getPrefs(UUID playerUuid) {
        try {
            return database.getPlayerPrefs(playerUuid, config.minigameDefaultEnabled());
        } catch (IOException ex) {
            return new FishingDatabase.PlayerPrefs(playerUuid, config.minigameDefaultEnabled(), false, false, null);
        }
    }

    private OpResult mapSellFailure(FishingEconomy.SellOutcome outcome) {
        return switch (outcome.status()) {
            case DAILY_LIMIT_EXCEEDED -> OpResult.warn("本日の売却上限 (" + FishingRodHelper.formatCoins(config.dailySellLimitCoins()) + "C) を超えています");
            case LEDGER_UNAVAILABLE -> OpResult.danger("経済サーバーが停止・メンテナンス中のため売却できません");
            case INVALID_AMOUNT -> OpResult.warn("売却額が不正です");
            default -> OpResult.danger("経済処理に失敗しました: " + outcome.errorCode());
        };
    }

    private void notifyUpdate() {
        if (playerUpdateHook != null) {
            playerUpdateHook.run();
        }
    }

    private static final class BukkitSellInventoryAdapter implements SellInventoryAdapter<ItemStack> {
        private final Player player;
        private final PlayerInventory inv;

        BukkitSellInventoryAdapter(Player player) {
            this.player = player;
            this.inv = player.getInventory();
        }

        @Override
        public List<SellSlotItem<ItemStack>> listFishSlots() {
            List<SellSlotItem<ItemStack>> out = new ArrayList<>();
            for (int i = 0; i < 36; i++) {
                SellSlotItem<ItemStack> item = readSlot(i);
                if (item != null) {
                    out.add(item);
                }
            }
            return out;
        }

        @Override
        public SellSlotItem<ItemStack> readSlot(int slot) {
            ItemStack stack = inv.getItem(slot);
            if (stack == null || stack.getType().isAir()) {
                return null;
            }
            Optional<StoredFish> fishOpt = FishItems.readFish(stack);
            if (fishOpt.isEmpty()) {
                return null;
            }
            StoredFish fish = fishOpt.get();
            Optional<FishSpecies> spOpt = FishCatalog.find(fish.fishId());
            if (spOpt.isEmpty()) {
                return null;
            }
            FishSpecies species = spOpt.get();
            int amount = Math.max(1, stack.getAmount());
            long unitCoins = FishCatalog.calculateSellCoins(species, fish.sizeCm(), fish.minigameBonus());
            return new BukkitSellSlotItem(slot, fish, species, amount, unitCoins, stack);
        }

        @Override
        public boolean isSlotEmpty(int slot) {
            ItemStack stack = inv.getItem(slot);
            return stack == null || stack.getType().isAir();
        }

        @Override
        public ItemStack cloneStack(ItemStack stack) {
            return stack.clone();
        }

        @Override
        public ItemStack withAmount(ItemStack stack, int amount) {
            ItemStack copy = stack.clone();
            copy.setAmount(Math.max(1, amount));
            return copy;
        }

        @Override
        public void clearSlot(int slot) {
            inv.setItem(slot, null);
        }

        @Override
        public void setSlot(int slot, ItemStack stack) {
            inv.setItem(slot, stack);
        }

        @Override
        public void restoreOrDrop(int slot, ItemStack stack) {
            ItemStack cur = inv.getItem(slot);
            if (cur == null || cur.getType().isAir()) {
                inv.setItem(slot, stack);
            } else {
                FishingRodHelper.giveOrDrop(player, stack);
            }
        }
    }

    private record BukkitSellSlotItem(
            int slot,
            StoredFish fish,
            FishSpecies species,
            int amount,
            long unitSellCoins,
            ItemStack rawStack) implements SellSlotItem<ItemStack> {}
}
