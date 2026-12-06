package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** Pay + crash-atomic 3-stage reclaim (OPEN -> PAID -> CLOSED) for death escrow (D-035, BUG-008). */
public final class DeathKeepService {
    static final NamespacedKey DELIVERED_TOKENS_KEY =
            NamespacedKey.fromString("fugu_player_ux:deathkeep_delivered");
    static final NamespacedKey ESCROW_DROP_TOKEN_KEY =
            NamespacedKey.fromString("fugu_player_ux:escrow_drop_token");
    private static final int MAX_PDC_TOKENS = 256;
    private static final int STORAGE_SLOT_COUNT = 36;

    interface UnselectedDropPort {
        boolean canDropAt(DeathEscrow escrow, Location fallbackDropLoc);

        String resolveWorldName(DeathEscrow escrow, Location fallbackDropLoc);

        Set<String> findDroppedTokens(
                DeathEscrow escrow, Location fallbackDropLoc, Set<String> expectedTokens);

        boolean dropWithToken(
                DeathEscrow escrow, Location fallbackDropLoc, String token, ItemStack stack);
    }

    record StagedDrop(String worldName, long epoch) {}

    private final FuguPlayerUxPlugin plugin;
    private final DeathEscrowStore store;
    private final DeathKeepPricing pricing;
    private final DeathKeepUpgradeStore upgradeStore;
    private final UnselectedDropPort dropPort;
    private final ConcurrentHashMap<UUID, Boolean> paying = new ConcurrentHashMap<>();
    private final Set<String> inFlightRefunds = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, AtomicLong> worldSaveEpochs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, StagedDrop> stagedUnselectedDrops = new ConcurrentHashMap<>();

    public DeathKeepService(FuguPlayerUxPlugin plugin, DeathEscrowStore store, DeathKeepPricing pricing) {
        this(plugin, store, pricing, null, null);
    }

    public DeathKeepService(
            FuguPlayerUxPlugin plugin,
            DeathEscrowStore store,
            DeathKeepPricing pricing,
            DeathKeepUpgradeStore upgradeStore) {
        this(plugin, store, pricing, upgradeStore, null);
    }

    DeathKeepService(
            FuguPlayerUxPlugin plugin,
            DeathEscrowStore store,
            DeathKeepPricing pricing,
            UnselectedDropPort dropPort) {
        this(plugin, store, pricing, null, dropPort);
    }

    DeathKeepService(
            FuguPlayerUxPlugin plugin,
            DeathEscrowStore store,
            DeathKeepPricing pricing,
            DeathKeepUpgradeStore upgradeStore,
            UnselectedDropPort dropPort) {
        this.plugin = plugin;
        this.store = store;
        this.pricing = pricing;
        this.upgradeStore = upgradeStore;
        this.dropPort = dropPort != null ? dropPort : new BukkitUnselectedDropPort();
    }

    UnselectedDropPort dropPort() {
        return dropPort;
    }

    boolean isStagedUnselectedDrop(UUID escrowId) {
        return escrowId != null && stagedUnselectedDrops.containsKey(escrowId);
    }

    public boolean isPaying(UUID playerId) {
        return paying.containsKey(playerId);
    }

    public boolean beginPay(Player player, DeathEscrow escrow) {
        if (escrow == null || !escrow.isOpen() || escrow.isSettled()) {
            player.sendMessage(net.kyori.adventure.text.Component.text(
                    "この escrow は既に処理済みです",
                    net.kyori.adventure.text.format.NamedTextColor.RED));
            return false;
        }
        if (store.hasPendingRefund(escrow.escrowId())) {
            player.sendMessage(net.kyori.adventure.text.Component.text(
                    "前回の決済の返金処理が完了するまでお待ちください",
                    net.kyori.adventure.text.format.NamedTextColor.RED));
            return false;
        }
        if (paying.putIfAbsent(player.getUniqueId(), Boolean.TRUE) != null) {
            return false;
        }
        java.util.Set<Integer> paidIndices = escrow.selectedIndicesSnapshot();
        List<ItemStack> selected = escrow.itemsAt(paidIndices);
        if (selected.isEmpty()) {
            paying.remove(player.getUniqueId());
            player.sendMessage(net.kyori.adventure.text.Component.text(
                    "保持するアイテムを選択してください",
                    net.kyori.adventure.text.format.NamedTextColor.RED));
            return false;
        }
        DeathKeepUpgradeProfile profile =
                upgradeStore == null ? DeathKeepUpgradeProfile.EMPTY : upgradeStore.get(player.getUniqueId());
        DeathKeepPricing.SelectionQuote quote = pricing.quoteSelection(selected, profile);
        if (!quote.valuationValid()) {
            paying.remove(player.getUniqueId());
            player.sendMessage(net.kyori.adventure.text.Component.text(
                    "料金を計算できません（Oracle停止）",
                    net.kyori.adventure.text.format.NamedTextColor.RED));
            return false;
        }
        if (escrow.hasPendingAttempt()) {
            // Never generate a second random idem while an attempt is unresolved on disk.
            if (!paidIndices.equals(escrow.pendingAttemptIndicesSnapshot())
                    || quote.totalMinor() != escrow.pendingAttemptMinor()) {
                paying.remove(player.getUniqueId());
                player.sendMessage(net.kyori.adventure.text.Component.text(
                        "前回の決済試行が未確定のため、別の選択内容では再請求できません",
                        net.kyori.adventure.text.format.NamedTextColor.RED));
                return false;
            }
            if (quote.totalMinor() <= 0L) {
                paying.remove(player.getUniqueId());
                player.sendMessage(net.kyori.adventure.text.Component.text(
                        "料金を計算できません（Oracle停止）",
                        net.kyori.adventure.text.format.NamedTextColor.RED));
                return false;
            }
            final UUID attemptId = escrow.pendingAttemptId();
            final String idem = escrow.pendingAttemptIdem();
            if (idem == null) {
                paying.remove(player.getUniqueId());
                return false;
            }
            executeChargeAttempt(
                    player,
                    player.getUniqueId(),
                    escrow,
                    attemptId,
                    quote.totalMinor(),
                    paidIndices,
                    idem,
                    selected.size(),
                    true);
            return true;
        }
        if (quote.totalMinor() <= 0L) {
            if (quote.allCoveredByFreeSlots() && quote.freeCoveredCount() > 0) {
                if (!escrow.trySettle()) {
                    paying.remove(player.getUniqueId());
                    player.sendMessage(net.kyori.adventure.text.Component.text(
                            "この escrow は既に処理済みです",
                            net.kyori.adventure.text.format.NamedTextColor.RED));
                    return false;
                }
                if (!store.markPaid(escrow, paidIndices)) {
                    escrow.resetSettledOnPrePersistFailure();
                    paying.remove(player.getUniqueId());
                    player.sendMessage(net.kyori.adventure.text.Component.text(
                            "デスキープの保存に失敗したため回収できませんでした。再度お試しください",
                            net.kyori.adventure.text.format.NamedTextColor.RED));
                    return false;
                }
                paying.remove(player.getUniqueId());
                Location fallback = player.isOnline() ? player.getLocation() : null;
                deliverPaid(escrow, player.isOnline() ? player : null, fallback);
                if (player.isOnline()) {
                    player.closeInventory();
                }
                if (escrow.isAllPaidDelivered()) {
                    FuguPlayerUxPlugin.syncMessage(
                            plugin,
                            player.getUniqueId(),
                            "§a選択した " + selected.size() + " 個を無料キープ枠で取り戻しました（0 coin）");
                }
                return true;
            }
            paying.remove(player.getUniqueId());
            player.sendMessage(net.kyori.adventure.text.Component.text(
                    "料金を計算できません（Oracle停止）",
                    net.kyori.adventure.text.format.NamedTextColor.RED));
            return false;
        }
        final UUID attemptId;
        {
            attemptId = UUID.randomUUID();
            if (!store.recordPayAttempt(escrow, attemptId, quote.totalMinor(), paidIndices)) {
                paying.remove(player.getUniqueId());
                player.sendMessage(net.kyori.adventure.text.Component.text(
                        "決済状態の保存に失敗したため決済を開始しませんでした",
                        net.kyori.adventure.text.format.NamedTextColor.RED));
                return false;
            }
        }
        final String idem = escrow.pendingAttemptIdem();
        if (idem == null) {
            paying.remove(player.getUniqueId());
            return false;
        }
        executeChargeAttempt(
                player,
                player.getUniqueId(),
                escrow,
                attemptId,
                quote.totalMinor(),
                paidIndices,
                idem,
                selected.size(),
                true);
        return true;
    }

    private void executeChargeAttempt(
            Player playerOrNull,
            UUID playerId,
            DeathEscrow escrow,
            UUID attemptId,
            long chargedMinor,
            Set<Integer> paidIndices,
            String idem,
            int itemCount,
            boolean interactive) {
        final UUID treasuryUuid = plugin.treasuryUuid();
        escrow.setPaying(true);
        plugin.economy()
                .chargeWithOutcomeAsync(
                        playerId,
                        treasuryUuid,
                        chargedMinor,
                        "deathkeep",
                        idem,
                        outcome -> {
                            escrow.setPaying(false);
                            paying.remove(playerId);
                            if (outcome == EconomyClient.ChargeOutcome.DEFINITELY_REJECTED) {
                                // Uncharged proof from pre-hold rejection: safe to clear attempt.
                                store.clearPayAttempt(escrow, attemptId);
                                if (interactive) {
                                    FuguPlayerUxPlugin.syncMessage(
                                            plugin,
                                            playerId,
                                            "§cふぐコインが足りないか、決済に失敗しました");
                                }
                                return;
                            }
                            if (outcome != EconomyClient.ChargeOutcome.CHARGED) {
                                // OUTCOME_UNKNOWN: NEVER clear pendingAttempt; preserve on disk so
                                // retry/sweep replays the exact same deterministic idem.
                                if (interactive) {
                                    FuguPlayerUxPlugin.syncMessage(
                                            plugin,
                                            playerId,
                                            "§e決済結果を確認中です。しばらくしてから再試行してください");
                                }
                                return;
                            }
                            if (!escrow.trySettle()) {
                                triggerDurableRefund(
                                        playerId,
                                        treasuryUuid,
                                        chargedMinor,
                                        idem,
                                        escrow.escrowId());
                                if (interactive) {
                                    FuguPlayerUxPlugin.syncMessage(
                                            plugin,
                                            playerId,
                                            "§e対象 escrow は既に終了済みだったため返金処理を実行しました");
                                }
                                return;
                            }
                            // Stage 1: Persist OPEN -> PAID synchronously BEFORE delivering or dropping.
                            if (!store.markPaid(escrow, paidIndices)) {
                                // Keep pendingAttempt on the OPEN escrow until refund succeeds so
                                // restarts can never re-charge with another random idem.
                                triggerDurableRefund(
                                        playerId,
                                        treasuryUuid,
                                        chargedMinor,
                                        idem,
                                        escrow.escrowId());
                                if (interactive) {
                                    FuguPlayerUxPlugin.syncMessage(
                                            plugin,
                                            playerId,
                                            "§cデスキープの保存に失敗したため決済を返金しました。しばらくしてから再度お試しください");
                                }
                                return;
                            }
                            Player online =
                                    (playerOrNull != null && playerOrNull.isOnline())
                                            ? playerOrNull
                                            : Bukkit.getPlayer(playerId);
                            boolean isOnline = online != null && online.isOnline();
                            Location fallback = isOnline ? online.getLocation() : null;
                            deliverPaid(escrow, isOnline ? online : null, fallback);
                            if (interactive && isOnline) {
                                online.closeInventory();
                            }
                            if (escrow.isAllPaidDelivered()) {
                                FuguPlayerUxPlugin.syncMessage(
                                        plugin,
                                        playerId,
                                        "§a選択した "
                                                + itemCount
                                                + " 個を "
                                                + pricing.formatMinor(chargedMinor)
                                                + " coin で取り戻しました");
                            }
                        });
    }

    /** Retries all durable pending refunds using their original deterministic {@code idem}. */
    public void processPendingRefunds() {
        for (DeathEscrowStore.PendingRefund refund : store.allPendingRefunds()) {
            attemptRefund(refund);
        }
    }

    private void triggerDurableRefund(
            UUID playerId, UUID treasuryUuid, long minor, String idem, UUID escrowId) {
        DeathEscrowStore.PendingRefund refund =
                store.enqueueRefund(playerId, treasuryUuid, minor, "deathkeep", idem, escrowId);
        if (refund == null) {
            return;
        }
        attemptRefund(refund);
    }

    private void attemptRefund(DeathEscrowStore.PendingRefund refund) {
        if (refund == null || !inFlightRefunds.add(refund.idem())) {
            return;
        }
        plugin.economy()
                .refundAsync(
                        refund.playerId(),
                        refund.treasuryUuid(),
                        refund.minor(),
                        refund.reason(),
                        refund.idem(),
                        refunded -> {
                            inFlightRefunds.remove(refund.idem());
                            if (Boolean.TRUE.equals(refunded)) {
                                store.completeRefund(refund);
                            }
                        });
    }

    /** Resumes any PAID escrows and pending refunds for {@code player} on login or explicit retry. */
    public void resumePendingDeliveries(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        for (DeathEscrowStore.PendingRefund refund : store.allPendingRefunds()) {
            if (player.getUniqueId().equals(refund.playerId())) {
                attemptRefund(refund);
            }
        }
        for (DeathEscrow escrow : store.paidFor(player.getUniqueId())) {
            deliverPaid(escrow, player, player.getLocation());
        }
    }

    long currentWorldSaveEpoch(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return 0L;
        }
        AtomicLong counter = worldSaveEpochs.get(worldName);
        return counter == null ? 0L : counter.get();
    }

    /**
     * WorldSaveEvent barrier: advances the save epoch for {@code worldName} and finalizes
     * any staged unselected-drop escrows whose drop entities are now flushed to disk.
     */
    public void onWorldSaved(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return;
        }
        long newEpoch =
                worldSaveEpochs.computeIfAbsent(worldName, ignored -> new AtomicLong()).incrementAndGet();
        if (stagedUnselectedDrops.isEmpty()) {
            return;
        }
        for (DeathEscrow escrow : store.allPaid()) {
            StagedDrop staged = stagedUnselectedDrops.get(escrow.escrowId());
            if (staged == null
                    || !worldName.equals(staged.worldName())
                    || newEpoch <= staged.epoch()) {
                continue;
            }
            Player online = Bukkit.getPlayer(escrow.playerId());
            deliverPaid(escrow, (online != null && online.isOnline()) ? online : null, null);
        }
    }

    /**
     * Flushes staged unselected-drop worlds on shutdown ONLY when {@code Bukkit.getWorld(worldName)}
     * resolves to a live world and {@code world.save()} completes without throwing. Never advances
     * epochs for null/unloaded worlds.
     */
    public void flushStagedUnselectedWorldsOnShutdown() {
        if (stagedUnselectedDrops.isEmpty()) {
            return;
        }
        Set<String> worlds = new LinkedHashSet<>();
        for (StagedDrop staged : stagedUnselectedDrops.values()) {
            if (staged.worldName() != null && !staged.worldName().isBlank()) {
                worlds.add(staged.worldName());
            }
        }
        for (String worldName : worlds) {
            World world = Bukkit.getServer() != null ? Bukkit.getWorld(worldName) : null;
            if (world == null) {
                continue;
            }
            try {
                world.save();
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "Failed saving world " + worldName + " during DeathKeep shutdown",
                                ex);
                continue;
            }
            onWorldSaved(worldName);
        }
    }

    private void reconcilePendingAttempts() {
        for (DeathEscrow escrow : store.allOpenWithPendingAttempt()) {
            if (escrow.isSettled()
                    || escrow.isPaying()
                    || store.hasPendingRefund(escrow.escrowId())) {
                continue;
            }
            UUID attemptId = escrow.pendingAttemptId();
            String idem = escrow.pendingAttemptIdem();
            long minor = escrow.pendingAttemptMinor();
            Set<Integer> indices = escrow.pendingAttemptIndicesSnapshot();
            if (attemptId == null || idem == null || minor <= 0L || indices.isEmpty()) {
                continue;
            }
            if (paying.putIfAbsent(escrow.playerId(), Boolean.TRUE) != null) {
                continue;
            }
            Player online = Bukkit.getPlayer(escrow.playerId());
            executeChargeAttempt(
                    (online != null && online.isOnline()) ? online : null,
                    escrow.playerId(),
                    escrow,
                    attemptId,
                    minor,
                    indices,
                    idem,
                    escrow.itemsAt(indices).size(),
                    false);
        }
    }

    /** Periodic sweep to complete pending refunds, pending attempts, PAID deliveries, and drops. */
    public void sweepPendingDeliveries() {
        processPendingRefunds();
        reconcilePendingAttempts();
        for (DeathEscrow escrow : store.allPaid()) {
            Player online = Bukkit.getPlayer(escrow.playerId());
            if (online != null && online.isOnline()) {
                deliverPaid(escrow, online, online.getLocation());
            } else if (!escrow.isUnselectedDropped()) {
                deliverPaid(escrow, null, null);
            }
        }
    }

    /**
     * Delivers remaining paid items for a {@link DeathEscrow.Status#PAID} escrow using per-item
     * PDC tokens and {@code player.saveData()}, unlocks/drops unselected items once, and
     * transitions {@code PAID -> CLOSED} only when every leg is confirmed.
     */
    public synchronized void deliverPaid(
            DeathEscrow escrow, Player player, Location fallbackDropLoc) {
        if (escrow == null || escrow.status() != DeathEscrow.Status.PAID) {
            return;
        }
        if (!Bukkit.isPrimaryThread()) {
            PluginTasks.runSync(plugin, () -> deliverPaid(escrow, player, fallbackDropLoc));
            return;
        }
        boolean progressed = false;
        if (player != null && player.isOnline()) {
            List<ItemStack> items = escrow.items();
            boolean anyPendingSpace = false;
            for (Integer idx : escrow.paidIndicesSnapshot()) {
                if (idx == null || escrow.isItemDelivered(idx)) {
                    continue;
                }
                ItemStack stack = (idx >= 0 && idx < items.size()) ? items.get(idx) : null;
                if (DeathKeepPricing.isEmpty(stack)) {
                    if (escrow.markItemDelivered(idx)) {
                        progressed = true;
                    }
                    continue;
                }
                String token = escrow.deliveryToken(idx);
                if (hasDeliveryToken(player, token)) {
                    if (escrow.markItemDelivered(idx)) {
                        progressed = true;
                    }
                    continue;
                }
                PersistentDataContainer pdc = player.getPersistentDataContainer();
                PlayerInventory inv = player.getInventory();
                if (pdc == null || inv == null) {
                    continue;
                }
                ItemStack[] before = snapshotStorage(inv);
                ItemStack toGive = stack.clone();
                BagSoftDep.unlockEscrow(List.of(toGive));
                Map<Integer, ItemStack> leftover = inv.addItem(toGive);
                if (leftover != null && !leftover.isEmpty()) {
                    restoreStorage(inv, before);
                    anyPendingSpace = true;
                    continue;
                }
                String prevRaw = readRawTokens(pdc);
                appendDeliveryToken(pdc, token);
                try {
                    player.saveData();
                } catch (RuntimeException ex) {
                    plugin.getLogger()
                            .log(
                                    Level.WARNING,
                                    "Failed saving playerdata during DeathKeep delivery; rolling back",
                                    ex);
                    restoreStorage(inv, before);
                    restoreRawTokens(pdc, prevRaw);
                    continue;
                }
                if (escrow.markItemDelivered(idx)) {
                    progressed = true;
                }
            }
            if (anyPendingSpace) {
                player.sendMessage(
                        "§eインベントリに空きがないため一部の購入品を安全保留しました。空きを作って再ログインしてください");
            }
        }

        boolean unselectedSaveAttempted = false;
        if (!escrow.isUnselectedDropped()) {
            unselectedSaveAttempted = dropUnselectedOnMainThread(escrow, fallbackDropLoc);
        }

        if (progressed && !unselectedSaveAttempted) {
            store.saveSync();
        }
        if (escrow.isReadyToClose()) {
            store.closePaidIfComplete(escrow);
        }
    }

    /**
     * Drops unselected items via a 2-phase {@code WorldSaveEvent} barrier and entity PDC tokens.
     *
     * <p>Design rationale:
     * <ul>
     *   <li>Unselected items are abandoned items the player chose not to pay for; routing them to a
     *       player claim box would create a free full-recovery exploit.</li>
     *   <li>Setting {@code unselected-dropped=true} before dropping loses items on crash between
     *       save and drop, while dropping without a world-save barrier duplicates on crash before
     *       save. Therefore we tag each dropped {@link Item} entity with
     *       {@code fugu_player_ux:escrow_drop_token = escrowId + ":" + index}, stage the escrow at
     *       the current world save epoch, and only persist {@code unselected-dropped=true} once
     *       {@code WorldSaveEvent} advances the epoch (or existing PDC tokens are found on disk).
     *       </li>
     * </ul>
     */
    private synchronized boolean dropUnselectedOnMainThread(
            DeathEscrow escrow, Location fallbackDropLoc) {
        if (!Bukkit.isPrimaryThread()) {
            PluginTasks.runSync(plugin, () -> dropUnselectedOnMainThread(escrow, fallbackDropLoc));
            return false;
        }
        if (escrow == null
                || escrow.status() != DeathEscrow.Status.PAID
                || escrow.isUnselectedDropped()) {
            return false;
        }
        List<DeathEscrow.IndexedItem> unselected =
                escrow.unselectedIndexedItems(escrow.paidIndicesSnapshot());
        if (unselected.isEmpty()) {
            if (!escrow.markUnselectedDropped()) {
                return false;
            }
            if (!store.saveSync()) {
                escrow.revertUnselectedDropped();
                return true;
            }
            stagedUnselectedDrops.remove(escrow.escrowId());
            return true;
        }
        Set<String> expectedTokens = new LinkedHashSet<>();
        for (DeathEscrow.IndexedItem entry : unselected) {
            expectedTokens.add(escrow.deliveryToken(entry.index()));
        }
        StagedDrop staged = stagedUnselectedDrops.get(escrow.escrowId());
        if (staged != null) {
            if (currentWorldSaveEpoch(staged.worldName()) <= staged.epoch()) {
                return false;
            }
            // Re-verify all expected entity PDC tokens are durably present before marking dropped.
            Set<String> verifiedTokens =
                    dropPort.findDroppedTokens(escrow, fallbackDropLoc, expectedTokens);
            if (!verifiedTokens.containsAll(expectedTokens)) {
                stagedUnselectedDrops.remove(escrow.escrowId());
                return false;
            }
            if (!escrow.markUnselectedDropped()) {
                return false;
            }
            if (!store.saveSync()) {
                escrow.revertUnselectedDropped();
                return true;
            }
            stagedUnselectedDrops.remove(escrow.escrowId());
            return true;
        }
        if (!dropPort.canDropAt(escrow, fallbackDropLoc)) {
            return false;
        }
        String worldName = dropPort.resolveWorldName(escrow, fallbackDropLoc);
        if (worldName == null || worldName.isBlank()) {
            return false;
        }
        Set<String> existingTokens =
                dropPort.findDroppedTokens(escrow, fallbackDropLoc, expectedTokens);
        if (existingTokens.containsAll(expectedTokens)) {
            if (!escrow.markUnselectedDropped()) {
                return false;
            }
            if (!store.saveSync()) {
                escrow.revertUnselectedDropped();
                return true;
            }
            stagedUnselectedDrops.remove(escrow.escrowId());
            return true;
        }
        long epoch = currentWorldSaveEpoch(worldName);
        boolean allSucceeded = true;
        for (DeathEscrow.IndexedItem entry : unselected) {
            String token = escrow.deliveryToken(entry.index());
            if (existingTokens.contains(token)) {
                continue;
            }
            BagSoftDep.unlockEscrow(List.of(entry.item()));
            if (!dropPort.dropWithToken(escrow, fallbackDropLoc, token, entry.item())) {
                allSucceeded = false;
            }
        }
        if (allSucceeded) {
            stagedUnselectedDrops.put(escrow.escrowId(), new StagedDrop(worldName, epoch));
        } else {
            stagedUnselectedDrops.remove(escrow.escrowId());
        }
        return false;
    }

    private final class BukkitUnselectedDropPort implements UnselectedDropPort {
        @Override
        public boolean canDropAt(DeathEscrow escrow, Location fallbackDropLoc) {
            return store.canDropAt(escrow, fallbackDropLoc);
        }

        @Override
        public String resolveWorldName(DeathEscrow escrow, Location fallbackDropLoc) {
            World world = store.resolveDropWorld(escrow, fallbackDropLoc);
            return world == null ? null : world.getName();
        }

        @Override
        public Set<String> findDroppedTokens(
                DeathEscrow escrow, Location fallbackDropLoc, Set<String> expectedTokens) {
            if (expectedTokens == null
                    || expectedTokens.isEmpty()
                    || ESCROW_DROP_TOKEN_KEY == null) {
                return Set.of();
            }
            World world = store.resolveDropWorld(escrow, fallbackDropLoc);
            if (world == null) {
                return Set.of();
            }
            Collection<Item> entities = world.getEntitiesByClass(Item.class);
            if (entities == null || entities.isEmpty()) {
                return Set.of();
            }
            Set<String> found = new LinkedHashSet<>();
            for (Item entity : entities) {
                if (entity == null || entity.isDead()) {
                    continue;
                }
                PersistentDataContainer pdc = entity.getPersistentDataContainer();
                if (pdc == null) {
                    continue;
                }
                String tok = pdc.get(ESCROW_DROP_TOKEN_KEY, PersistentDataType.STRING);
                if (tok != null && expectedTokens.contains(tok)) {
                    found.add(tok);
                }
            }
            return found;
        }

        @Override
        public boolean dropWithToken(
                DeathEscrow escrow, Location fallbackDropLoc, String token, ItemStack stack) {
            if (ESCROW_DROP_TOKEN_KEY == null || token == null || token.isBlank()) {
                return false;
            }
            if (!store.canDropAt(escrow, fallbackDropLoc)) {
                return false;
            }
            Item dropped = store.dropSingleItemSync(escrow, stack, fallbackDropLoc);
            if (dropped == null) {
                return false;
            }
            PersistentDataContainer pdc = dropped.getPersistentDataContainer();
            if (pdc == null) {
                safeRemoveEntity(dropped);
                return false;
            }
            try {
                pdc.set(ESCROW_DROP_TOKEN_KEY, PersistentDataType.STRING, token);
                String verified = pdc.get(ESCROW_DROP_TOKEN_KEY, PersistentDataType.STRING);
                if (!token.equals(verified)) {
                    safeRemoveEntity(dropped);
                    return false;
                }
            } catch (RuntimeException ex) {
                safeRemoveEntity(dropped);
                return false;
            }
            return true;
        }

        private static void safeRemoveEntity(Item entity) {
            try {
                entity.remove();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static ItemStack[] snapshotStorage(PlayerInventory inv) {
        ItemStack[] snap = new ItemStack[STORAGE_SLOT_COUNT];
        for (int i = 0; i < STORAGE_SLOT_COUNT; i++) {
            ItemStack cur = inv.getItem(i);
            snap[i] = cur == null ? null : cur.clone();
        }
        return snap;
    }

    private static void restoreStorage(PlayerInventory inv, ItemStack[] snap) {
        for (int i = 0; i < STORAGE_SLOT_COUNT; i++) {
            ItemStack cur = snap[i];
            inv.setItem(i, cur == null ? null : cur.clone());
        }
    }

    static boolean hasDeliveryToken(Player player, String token) {
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        if (pdc == null || token == null || token.isBlank()) {
            return false;
        }
        return parseTokens(readRawTokens(pdc)).contains(token);
    }

    private static String readRawTokens(PersistentDataContainer pdc) {
        return DELIVERED_TOKENS_KEY == null
                ? null
                : pdc.get(DELIVERED_TOKENS_KEY, PersistentDataType.STRING);
    }

    private static void restoreRawTokens(PersistentDataContainer pdc, String prevRaw) {
        if (DELIVERED_TOKENS_KEY == null) {
            return;
        }
        if (prevRaw == null) {
            pdc.remove(DELIVERED_TOKENS_KEY);
        } else {
            pdc.set(DELIVERED_TOKENS_KEY, PersistentDataType.STRING, prevRaw);
        }
    }

    private static void appendDeliveryToken(PersistentDataContainer pdc, String token) {
        if (DELIVERED_TOKENS_KEY == null || token == null || token.isBlank()) {
            return;
        }
        Set<String> ordered = new LinkedHashSet<>(parseTokens(readRawTokens(pdc)));
        if (ordered.contains(token)) {
            return;
        }
        ordered.add(token);
        List<String> list = new ArrayList<>(ordered);
        while (list.size() > MAX_PDC_TOKENS) {
            list.remove(0);
        }
        pdc.set(DELIVERED_TOKENS_KEY, PersistentDataType.STRING, String.join(",", list));
    }

    private static List<String> parseTokens(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }
}
