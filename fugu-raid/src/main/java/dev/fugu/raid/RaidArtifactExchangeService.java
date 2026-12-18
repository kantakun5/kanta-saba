package dev.fugu.raid;

import java.io.File;
import java.nio.file.Path;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * One-click Lobby exchange service for extracted Raid Appraised Artifacts (B-230 G7-M40-02,
 * write-ahead).
 *
 * <p>Before any inventory slot is removed, the target snapshots, total minor amount, currency id,
 * currency unit ({@code minorPerCoin} at intent time) and operation id are persisted to {@link
 * RaidExchangeJournal}. Removal confirmation, the Core settlement outcome and the return/mail
 * result are then recorded as separate journal phases. {@code OUTCOME_UNKNOWN} (including a
 * removal whose confirmation was never persisted) is never resolved by guessing: no payment is
 * re-issued under a new id and no items are returned until the same operation id is replayed
 * against Core (or an authoritative caller resolves the removal via {@link
 * #resolveUnknownRemoval}). An explicit rejection is returned through file-backed paths only
 * (mailbox / recovery store) when the plugin is disabled or the callback arrives off-thread, so
 * items are never silently lost on shutdown.
 */
public final class RaidArtifactExchangeService {
    public enum RewardOutcome {
        OK,
        EXPLICIT_REJECTED,
        OUTCOME_UNKNOWN
    }

    public record AppraisalSummary(int itemCount, long totalMinor, long totalCoins, boolean overflow) {
        public AppraisalSummary(int itemCount, long totalMinor, long totalCoins) {
            this(itemCount, totalMinor, totalCoins, false);
        }
    }

    private enum ReturnResult {
        RETURNED,
        HELD
    }

    private record PendingRecoveryUpdate(int index, RaidExchangeJournal.ReturnState state) {}

    private static final org.bukkit.NamespacedKey RETURN_MARKER_KEY =
            Objects.requireNonNull(
                    org.bukkit.NamespacedKey.fromString("fugu_raid:exchange_return_marker"),
                    "return marker key");

    private record PlannedSlot(int storageIndex, boolean offHand, ItemStack snapshot) {}

    interface ExchangeGateway {
        CompletableFuture<RewardOutcome> postSourceRewardAsync(
                UUID playerId, String currencyId, long minorAmount, String idempotencyKey);
    }

    private final JavaPlugin plugin;
    private final RaidConfig config;
    private final RaidWorldService worldService;
    private final RaidRunService runService;
    private final RaidMailboxFallback mailboxFallback;
    private final ExchangeGateway gateway;
    private final RaidExchangeJournal journal;
    private final Logger logger;
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();

    public RaidArtifactExchangeService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidRunService runService,
            RaidMailboxFallback mailboxFallback) {
        this(plugin, config, worldService, runService, mailboxFallback, null, defaultJournal(plugin));
    }

    RaidArtifactExchangeService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidRunService runService,
            RaidMailboxFallback mailboxFallback,
            ExchangeGateway gateway) {
        this(
                plugin,
                config,
                worldService,
                runService,
                mailboxFallback,
                gateway,
                defaultJournal(plugin));
    }

    RaidArtifactExchangeService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidRunService runService,
            RaidMailboxFallback mailboxFallback,
            ExchangeGateway gateway,
            RaidExchangeJournal journal) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.runService = Objects.requireNonNull(runService, "runService");
        this.mailboxFallback = Objects.requireNonNull(mailboxFallback, "mailboxFallback");
        this.gateway = gateway;
        this.journal = Objects.requireNonNull(journal, "journal");
        this.logger = plugin.getLogger();
    }

    private static RaidExchangeJournal defaultJournal(JavaPlugin plugin) {
        Path file = null;
        try {
            File folder = plugin.getDataFolder();
            if (folder != null) {
                file = folder.toPath().resolve("exchange-journal.yml");
            }
        } catch (Throwable ignored) {
            file = null;
        }
        if (file == null) {
            // Uninitialised plugin instances (unit tests) have no data folder; fall back to the
            // system temp dir so the write-ahead path stays exercised instead of being skipped.
            String tmp = System.getProperty("java.io.tmpdir");
            Path base = tmp == null || tmp.isBlank() ? Path.of(".") : Path.of(tmp);
            file = base.resolve("fugu-raid-exchange-journal.yml");
        }
        Logger log;
        try {
            log = plugin.getLogger();
        } catch (Throwable ignored) {
            log = null;
        }
        if (log == null) {
            log = Logger.getLogger(RaidExchangeJournal.class.getName());
        }
        return new RaidExchangeJournal(file, log);
    }

    RaidExchangeJournal journal() {
        return journal;
    }

    /** Snapshot of all not-yet-terminal journal entries (diagnostics / L6 wiring). */
    public List<RaidExchangeJournal.Entry> pendingJournalEntries() {
        return journal.listEntries();
    }

    /**
     * Flushes the exchange journal on plugin disable (L6: call from {@code onDisable}). Every
     * phase transition is already persisted synchronously, so this only re-saves the pending
     * snapshot and reports how many unresolved exchanges are retained for the next start.
     */
    public boolean flushJournalOnDisable() {
        boolean ok = journal.flush();
        if (!ok) {
            logger.severe(
                    "CRITICAL: Failed flushing raid exchange journal on disable; pending entries remain"
                            + " on disk only where previously persisted");
            return false;
        }
        int pending = journal.listEntries().size();
        if (pending > 0) {
            logger.warning(
                    "Raid exchange journal retained "
                            + pending
                            + " unresolved exchange(s) on disable; they will be replayed/reconciled on"
                            + " next enable or player login (no automatic return for unknown outcomes)");
        }
        return true;
    }

    public AppraisalSummary summarizeCarriedExtracted(Player player) {
        if (player == null || player.getInventory() == null) {
            return new AppraisalSummary(0, 0L, 0L, false);
        }
        int count = 0;
        long totalMinor = 0L;
        boolean overflow = false;
        PlayerInventory inv = player.getInventory();
        ItemStack[] storage = inv.getStorageContents();
        if (storage != null) {
            for (ItemStack s : storage) {
                long unit = RaidArtifactItems.appraiseExtractedUnitMinor(s);
                if (unit > 0L) {
                    int amt = Math.max(1, s.getAmount());
                    count += amt;
                    try {
                        totalMinor = Math.addExact(totalMinor, Math.multiplyExact(unit, (long) amt));
                    } catch (ArithmeticException ex) {
                        overflow = true;
                        totalMinor = Long.MAX_VALUE;
                    }
                }
            }
        }
        ItemStack off = inv.getItemInOffHand();
        long offUnit = RaidArtifactItems.appraiseExtractedUnitMinor(off);
        if (offUnit > 0L) {
            int amt = Math.max(1, off.getAmount());
            count += amt;
            try {
                totalMinor = Math.addExact(totalMinor, Math.multiplyExact(offUnit, (long) amt));
            } catch (ArithmeticException ex) {
                overflow = true;
                totalMinor = Long.MAX_VALUE;
            }
        }
        long minorPerCoin = Math.max(1L, config.minorPerCoin());
        long coins = overflow ? Long.MAX_VALUE : (totalMinor / minorPerCoin);
        return new AppraisalSummary(count, totalMinor, coins, overflow);
    }

    public boolean isInFlight(UUID playerId) {
        return playerId != null && inFlight.containsKey(playerId);
    }

    public void exchangeAllExtracted(Player player) {
        exchangeAllExtracted(player, null);
    }

    public void exchangeAllExtracted(Player player, Runnable onComplete) {
        if (player == null) {
            runOnMainSafe(onComplete);
            return;
        }
        UUID uuid = player.getUniqueId();
        if (worldService.isInRaid(player)
                || (runService != null && runService.isActiveParticipant(uuid))) {
            player.sendMessage("§cレイド内では鑑定換金できません（脱出後にロビーからご利用ください）。");
            runOnMainSafe(onComplete);
            return;
        }
        // B-230 patrol P2+R3: block new exchanges while this player has any unresolved entry
        // whose items may re-enter the inventory or be re-consumed: removal-unconfirmed
        // (INTENT / OUTCOME_UNKNOWN without confirmed removal) and return-unresolved
        // (RETURN_PENDING / RETURN_HELD — includes ATTEMPTED / PLACED / PARTIAL held items,
        // whose marked stacks must first be resolved exactly once at login). Starting a new
        // exchange meanwhile could re-consume a returned/held item and pay twice. Settlement-
        // unknown entries with confirmed removal (OUTCOME_UNKNOWN) and in-flight REMOVED entries
        // do not block: their items are already out of the inventory (inFlight/replay covers
        // REMOVED), so a new exchange cannot re-consume them.
        Optional<RaidExchangeJournal.Entry> blockingEntry =
                journal.listForPlayer(uuid).stream()
                        .filter(
                                e ->
                                        e.phase() == RaidExchangeJournal.Phase.INTENT
                                                || e.phase() == RaidExchangeJournal.Phase.RETURN_PENDING
                                                || e.phase() == RaidExchangeJournal.Phase.RETURN_HELD
                                                || (e.phase() == RaidExchangeJournal.Phase.OUTCOME_UNKNOWN
                                                        && !e.removalConfirmed()))
                        .findFirst();
        if (blockingEntry.isPresent()) {
            player.sendMessage(
                    "§c以前の換金で未解決の取引があるため、新規換金を停止しています。取引ID: §f"
                            + blockingEntry.get().idem()
                            + " §eを管理者へお伝えください。");
            runOnMainSafe(onComplete);
            return;
        }
        // B-230 §2/§3.3 currency gate for NEW exchanges: stop before touching inventory or the
        // journal when the Core effective unit cannot be verified as canonical. Already-journaled
        // operations are unaffected (replay/reconcile keeps their stored amount/unit/id).
        boolean canStartNewTransaction;
        try {
            // B-230 patrol R2 P2: a null runService is fail-closed for NEW exchanges (production
            // always passes one; unit tests pass a real/gate-true run service). Already-journaled
            // operations are unaffected.
            canStartNewTransaction =
                    runService != null && runService.canStartNewRaidCurrencyTransaction();
        } catch (RuntimeException | LinkageError ex) {
            logger.log(
                    Level.WARNING,
                    "Raid artifact exchange currency gate evaluation failed; stopping new exchange"
                            + " fail-closed player="
                            + uuid,
                    ex);
            canStartNewTransaction = false;
        }
        if (!canStartNewTransaction) {
            player.sendMessage(
                    "§c通貨単位（Core実効単位）を照合できないため、新規レイド取引を停止しています。管理者にお問い合わせください。");
            runOnMainSafe(onComplete);
            return;
        }
        if (inFlight.putIfAbsent(uuid, Boolean.TRUE) != null) {
            player.sendMessage("§e換金処理中です…");
            runOnMainSafe(onComplete);
            return;
        }
        boolean asyncDispatched = false;
        List<ItemStack> consumed = new ArrayList<>();
        String idem = "raid:exchange:" + uuid + ":" + UUID.randomUUID();
        RaidExchangeJournal.Entry entry = null;
        try {
            PlayerInventory inv = player.getInventory();
            if (inv == null) return;

            // Phase 1: Scan & pre-validate totalMinor before removing ANY slot.
            List<PlannedSlot> planned = new ArrayList<>();
            long totalMinor = 0L;
            int itemCount = 0;
            ItemStack[] storage = inv.getStorageContents();
            if (storage != null) {
                for (int i = 0; i < storage.length; i++) {
                    ItemStack s = storage[i];
                    long unit = RaidArtifactItems.appraiseExtractedUnitMinor(s);
                    if (unit > 0L) {
                        int amt = Math.max(1, s.getAmount());
                        totalMinor = Math.addExact(totalMinor, Math.multiplyExact(unit, (long) amt));
                        itemCount = Math.addExact(itemCount, amt);
                        planned.add(new PlannedSlot(i, false, s.clone()));
                    }
                }
            }
            ItemStack off = inv.getItemInOffHand();
            long offUnit = RaidArtifactItems.appraiseExtractedUnitMinor(off);
            if (offUnit > 0L) {
                int amt = Math.max(1, off.getAmount());
                totalMinor = Math.addExact(totalMinor, Math.multiplyExact(offUnit, (long) amt));
                itemCount = Math.addExact(itemCount, amt);
                planned.add(new PlannedSlot(-1, true, off.clone()));
            }
            if (planned.isEmpty() || totalMinor <= 0L) {
                player.sendMessage("§e換金可能な脱出済み鑑定お宝を所持していません。");
                return;
            }

            // Phase 1.5 (write-ahead): persist snapshots/amount/currency/unit/idem BEFORE removal.
            List<RaidExchangeJournal.StoredItem> storedItems = new ArrayList<>();
            boolean serializeFailed = false;
            for (int slotIdx = 0; slotIdx < planned.size(); slotIdx++) {
                PlannedSlot slot = planned.get(slotIdx);
                String b64 = serializeSafe(slot.snapshot());
                if (b64 == null) {
                    serializeFailed = true;
                    break;
                }
                storedItems.add(
                        fingerprint(
                                slot.snapshot(),
                                b64,
                                slot.storageIndex(),
                                slot.offHand(),
                                mailKey(idem, slotIdx)));
            }
            if (serializeFailed) {
                logger.severe(
                        "CRITICAL: Raid artifact exchange aborted before removal; snapshot serialization"
                                + " failed player="
                                + uuid
                                + " idem="
                                + idem);
                player.sendMessage("§c換金準備に失敗したため中止しました（品物は保持されています）。");
                return;
            }
            String currencyId = config.entryCurrencyId();
            long minorPerCoin = Math.max(1L, config.minorPerCoin());
            long now = System.currentTimeMillis();
            entry =
                    new RaidExchangeJournal.Entry(
                            idem,
                            uuid,
                            currencyId,
                            minorPerCoin,
                            totalMinor,
                            itemCount,
                            now,
                            now,
                            RaidExchangeJournal.Phase.INTENT,
                            "",
                            false,
                            "prepared",
                            storedItems);
            if (!journal.upsert(entry)) {
                logger.severe(
                        "CRITICAL: Raid artifact exchange WAL persist failed before removal; aborting"
                                + " without consuming items player="
                                + uuid
                                + " idem="
                                + idem);
                player.sendMessage("§c換金の記録保存に失敗したため中止しました（品物は保持されています）。");
                return;
            }

            // Phase 2: Consume pre-validated slots. A failure mid-loop leaves removal unknown:
            // neither pay nor return by guessing; the INTENT snapshot is retained on disk.
            boolean removalFailed = false;
            for (PlannedSlot slot : planned) {
                try {
                    if (slot.offHand()) {
                        inv.setItemInOffHand(null);
                    } else {
                        inv.setItem(slot.storageIndex(), null);
                    }
                } catch (Throwable ex) {
                    removalFailed = true;
                    logger.log(
                            Level.SEVERE,
                            "CRITICAL: Raid artifact exchange slot removal failed mid-loop; removal"
                                    + " outcome unknown, holding for reconciliation player="
                                    + uuid
                                    + " idem="
                                    + idem,
                            ex);
                    break;
                }
                consumed.add(slot.snapshot());
            }
            if (removalFailed) {
                if (!journal.transition(
                        idem, RaidExchangeJournal.Phase.OUTCOME_UNKNOWN, "", false, "partial-removal-unknown")) {
                    logger.severe(
                            "CRITICAL: Failed persisting partial-removal unknown state; on-disk INTENT"
                                    + " retained player="
                                    + uuid
                                    + " idem="
                                    + idem);
                }
                player.sendMessage(
                        "§e[重要] 換金品の除去結果が不明なため自動決済・返却を停止しました。取引ID: §f"
                                + idem
                                + " §eを管理者へお伝えください。");
                return;
            }

            // Phase 3: removal confirmation is a separate persisted fact from settlement.
            if (!journal.transition(
                    idem, RaidExchangeJournal.Phase.REMOVED, "", true, "removal-confirmed")) {
                logger.severe(
                        "CRITICAL: Failed persisting removal-confirmed state; not dispatching payment"
                                + " player="
                                + uuid
                                + " idem="
                                + idem);
                player.sendMessage(
                        "§e[重要] 換金の記録に失敗したため決済を保留しました。取引ID: §f"
                                + idem
                                + " §eを管理者へお伝えください。");
                return;
            }
            entry =
                    entry.withPhase(
                            RaidExchangeJournal.Phase.REMOVED, "", true, "removal-confirmed", now);

            CompletableFuture<RewardOutcome> future;
            try {
                future = postRewardAsync(uuid, currencyId, totalMinor, idem);
            } catch (Throwable dispatchEx) {
                journal.transition(
                        idem,
                        RaidExchangeJournal.Phase.OUTCOME_UNKNOWN,
                        RewardOutcome.OUTCOME_UNKNOWN.name(),
                        true,
                        "dispatch-threw");
                logger.log(
                        Level.SEVERE,
                        "CRITICAL: Raid artifact exchange dispatch threw; outcome unknown, holding"
                                + " items to prevent double-minting player="
                                + uuid
                                + " idem="
                                + idem,
                        dispatchEx);
                player.sendMessage(
                        "§e[重要] 換金通信の結果が不明（タイムアウト等）のため、二重付与防止として鑑定品を自動返却しません。取引ID: §f"
                                + idem
                                + " §eを管理者へお伝えください。");
                return;
            }
            if (future == null) {
                // No payment was dispatched (Core unavailable before any RPC), so returning the
                // confirmed-removed items cannot double-mint.
                RaidExchangeJournal.Entry current = currentEntry(idem, entry);
                ReturnResult result =
                        returnJournalItems(current, player, consumed, "pre-dispatch-core-unavailable");
                if (result == ReturnResult.RETURNED) {
                    player.sendMessage(
                            "§c経済システム（FuguCore）が稼働していないため換金を中断し、品物を返却しました。");
                } else {
                    player.sendMessage(
                            "§e[重要] 換金品の返却を保留しました。取引ID: §f"
                                    + idem
                                    + " §eを管理者へお伝えください。");
                }
                return;
            }
            asyncDispatched = true;
            RaidExchangeJournal.Entry dispatchedEntry = entry;
            List<ItemStack> consumedSnapshot = new ArrayList<>(consumed);
            future.whenComplete(
                    (outcome, err) ->
                            handleSettlement(
                                    dispatchedEntry, outcome, err, player, consumedSnapshot, onComplete));
        } catch (ArithmeticException ex) {
            if (entry != null) {
                journal.transition(
                        idem, RaidExchangeJournal.Phase.OUTCOME_UNKNOWN, "", false, "overflow-after-intent");
                logger.severe(
                        "CRITICAL: Raid artifact exchange overflow after journal intent; holding player="
                                + uuid
                                + " idem="
                                + idem);
            } else if (!consumed.isEmpty()) {
                restoreOrMail(player, consumed, idem);
            }
            player.sendMessage("§c換金額が上限を超えています（所持品は保護されました）。");
        } finally {
            if (!asyncDispatched) {
                inFlight.remove(uuid);
                runOnMainSafe(onComplete);
            }
        }
    }

    /**
     * Replays/reconciles every pending journal entry after (re)start (L6: call from {@code
     * onEnable}). {@code INTENT} entries become retained unknowns (removal was never confirmed);
     * {@code REMOVED}/{@code OUTCOME_UNKNOWN} entries with confirmed removal are replayed to Core
     * under the same operation id; explicit-rejection returns are re-driven through the idempotent
     * mailbox/recovery path; terminal entries are only cleaned up.
     *
     * @return number of entries advanced (transitioned, dispatched, returned or cleaned)
     */
    public int recoverPendingOnEnable() {
        int processed = 0;
        for (RaidExchangeJournal.Entry entry : journal.listEntries()) {
            try {
                if (processJournalEntry(entry, lookupPlayer(entry.playerId()))) {
                    processed++;
                }
            } catch (Throwable ex) {
                logger.log(
                        Level.SEVERE,
                        "Raid exchange recovery failed for entry idem=" + entry.idem() + "; entry retained",
                        ex);
            }
        }
        return processed;
    }

    /**
     * Reconciles pending exchanges for one player (L6: call on player join/login). Unknown-removal
     * entries are only reported to the player; confirmed-removal unknowns are replayed under the
     * same operation id.
     */
    public int reconcilePendingForPlayer(Player player) {
        if (player == null) {
            return 0;
        }
        UUID uuid;
        try {
            uuid = player.getUniqueId();
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "Raid exchange reconcile: cannot read player UUID", ex);
            return 0;
        }
        return reconcileForPlayer(uuid, player);
    }

    /** UUID variant of {@link #reconcilePendingForPlayer(Player)} (player may be offline). */
    public int reconcilePendingForPlayer(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        return reconcileForPlayer(playerId, lookupPlayer(playerId));
    }

    private int reconcileForPlayer(UUID uuid, Player knownPlayer) {
        int processed = 0;
        Player effective = knownPlayer;
        if (effective == null) {
            effective = lookupPlayer(uuid);
        }
        for (RaidExchangeJournal.Entry entry : journal.listForPlayer(uuid)) {
            try {
                if (processJournalEntry(entry, effective)) {
                    processed++;
                }
            } catch (Throwable ex) {
                logger.log(
                        Level.SEVERE,
                        "Raid exchange reconcile failed for entry idem=" + entry.idem() + "; entry retained",
                        ex);
            }
        }
        clearStaleReturnMarkers(effective, uuid);
        return processed;
    }

    /**
     * Authoritatively resolves an unknown-removal entry. The caller must only invoke this with
     * evidence (e.g. operator-verified inventory), never as a guess: {@code removalConfirmed=true}
     * transitions the entry to {@code REMOVED} and replays payment under the same operation id;
     * {@code false} means the items authoritatively never left the player, so the journal entry is
     * cancelled without any payment or return dispatch.
     */
    public boolean resolveUnknownRemoval(String idem, boolean removalConfirmed) {
        if (idem == null || idem.isBlank()) {
            return false;
        }
        Optional<RaidExchangeJournal.Entry> found = journal.find(idem);
        if (found.isEmpty()) {
            return false;
        }
        RaidExchangeJournal.Entry entry = found.get();
        if (entry.phase() == RaidExchangeJournal.Phase.SETTLED_OK
                || entry.phase() == RaidExchangeJournal.Phase.RETURNED) {
            return journal.remove(idem);
        }
        if (entry.removalConfirmed()) {
            return replaySettlement(entry, lookupPlayer(entry.playerId()));
        }
        if (!removalConfirmed) {
            boolean removed = journal.remove(idem);
            if (removed) {
                logger.warning(
                        "Raid exchange unknown-removal resolved as NOT removed; journal entry cancelled"
                                + " without payment/return idem="
                                + idem
                                + " player="
                                + entry.playerId());
            }
            return removed;
        }
        if (!journal.transition(
                idem, RaidExchangeJournal.Phase.REMOVED, entry.settlementOutcome(), true,
                "unknown-removal-resolved-confirmed")) {
            logger.severe(
                    "CRITICAL: Failed persisting resolved-removal state idem=" + idem);
            return false;
        }
        RaidExchangeJournal.Entry updated = currentEntry(idem, entry);
        return replaySettlement(updated, lookupPlayer(updated.playerId()));
    }

    private boolean processJournalEntry(RaidExchangeJournal.Entry entry, Player knownPlayer) {
        switch (entry.phase()) {
            case INTENT -> {
                boolean transitioned =
                        journal.transition(
                                entry.idem(),
                                RaidExchangeJournal.Phase.OUTCOME_UNKNOWN,
                                entry.settlementOutcome(),
                                false,
                                "intent-removal-unknown");
                if (transitioned) {
                    logger.log(
                            Level.SEVERE,
                            "CRITICAL: Raid exchange journal INTENT without removal confirmation; holding"
                                    + " as unknown (no payment/return) player="
                                    + entry.playerId()
                                    + " idem="
                                    + entry.idem());
                    notifyUnknownRemoval(knownPlayer, entry.idem());
                    return true;
                }
                return false;
            }
            case REMOVED -> {
                return replaySettlement(entry, knownPlayer);
            }
            case OUTCOME_UNKNOWN -> {
                if (entry.removalConfirmed()) {
                    return replaySettlement(entry, knownPlayer);
                }
                notifyUnknownRemoval(knownPlayer, entry.idem());
                return knownPlayer != null;
            }
            case RETURN_PENDING -> {
                return returnJournalItems(entry, knownPlayer, null, "return-pending")
                        == ReturnResult.RETURNED;
            }
            case RETURN_HELD -> {
                if (entry.allItemsDischarged()) {
                    return journal.remove(entry.idem());
                }
                return returnJournalItems(entry, knownPlayer, null, "return-pending")
                        == ReturnResult.RETURNED;
            }
            case SETTLED_OK, RETURNED -> {
                return journal.remove(entry.idem());
            }
        }
        return false;
    }

    private void notifyUnknownRemoval(Player player, String idem) {
        if (player == null || !safeIsOnline(player)) {
            return;
        }
        try {
            player.sendMessage(
                    "§e[重要] 以前の換金で結果不明の取引があります。二重付与防止のため自動処理を停止しています。取引ID: §f"
                            + idem
                            + " §eを管理者へお伝えください。");
        } catch (Throwable ex) {
            logger.log(Level.FINE, "Failed notifying player of unknown exchange removal", ex);
        }
    }

    /** Replays payment for a confirmed-removal entry under its original operation id. */
    private boolean replaySettlement(RaidExchangeJournal.Entry entry, Player knownPlayer) {
        UUID uuid = entry.playerId();
        if (inFlight.putIfAbsent(uuid, Boolean.TRUE) != null) {
            return false;
        }
        CompletableFuture<RewardOutcome> future;
        try {
            future =
                    postRewardAsync(uuid, entry.currencyId(), entry.totalMinor(), entry.idem());
        } catch (Throwable ex) {
            inFlight.remove(uuid);
            journal.transition(
                    entry.idem(),
                    RaidExchangeJournal.Phase.OUTCOME_UNKNOWN,
                    RewardOutcome.OUTCOME_UNKNOWN.name(),
                    true,
                    "replay-dispatch-threw");
            logger.log(
                    Level.SEVERE,
                    "CRITICAL: Raid exchange replay dispatch threw; outcome unknown retained idem="
                            + entry.idem(),
                    ex);
            return false;
        }
        if (future == null) {
            inFlight.remove(uuid);
            logger.warning(
                    "Raid exchange replay deferred (Core unavailable); entry retained idem="
                            + entry.idem());
            return false;
        }
        future.whenComplete(
                (outcome, err) -> handleSettlement(entry, outcome, err, knownPlayer, null, null));
        return true;
    }

    private void handleSettlement(
            RaidExchangeJournal.Entry entrySnapshot,
            RewardOutcome outcome,
            Throwable err,
            Player knownPlayer,
            List<ItemStack> liveItems,
            Runnable onComplete) {
        UUID uuid = entrySnapshot.playerId();
        String idem = entrySnapshot.idem();
        RewardOutcome effective =
                (err != null || outcome == null) ? RewardOutcome.OUTCOME_UNKNOWN : outcome;
        RaidExchangeJournal.Entry current = currentEntry(idem, entrySnapshot);

        // Persist the settlement fact first (file I/O only, safe on any thread / while disabled).
        // If this fails, do not guess: no return and no re-dispatch beyond the on-disk state.
        boolean persisted = false;
        switch (effective) {
            case OK -> {
                if (!current.removalConfirmed()) {
                    persisted =
                            journal.transition(
                                    idem,
                                    RaidExchangeJournal.Phase.OUTCOME_UNKNOWN,
                                    RewardOutcome.OUTCOME_UNKNOWN.name(),
                                    false,
                                    "settlement-ok-without-removal-confirmation");
                    logger.severe(
                            "CRITICAL: Exchange settlement OK without confirmed removal; holding as"
                                    + " unknown player="
                                    + uuid
                                    + " idem="
                                    + idem);
                    inFlight.remove(uuid);
                    return;
                }
                persisted =
                        journal.transition(
                                idem,
                                RaidExchangeJournal.Phase.SETTLED_OK,
                                RewardOutcome.OK.name(),
                                true,
                                "settlement-ok");
            }
            case EXPLICIT_REJECTED -> persisted =
                    journal.transition(
                            idem,
                            RaidExchangeJournal.Phase.RETURN_PENDING,
                            RewardOutcome.EXPLICIT_REJECTED.name(),
                            current.removalConfirmed(),
                            "settlement-explicit-rejected");
            case OUTCOME_UNKNOWN -> persisted =
                    journal.transition(
                            idem,
                            RaidExchangeJournal.Phase.OUTCOME_UNKNOWN,
                            RewardOutcome.OUTCOME_UNKNOWN.name(),
                            current.removalConfirmed(),
                            "settlement-unknown");
        }
        if (!persisted) {
            logger.log(
                    Level.SEVERE,
                    "CRITICAL: Failed persisting exchange settlement outcome="
                            + effective
                            + "; holding without return/payment guesses player="
                            + uuid
                            + " idem="
                            + idem,
                    err);
            inFlight.remove(uuid);
            return;
        }
        RaidExchangeJournal.Entry settled = currentEntry(idem, current);
        switch (effective) {
            case OK -> finishOk(settled, knownPlayer, onComplete);
            case EXPLICIT_REJECTED -> finishReturn(settled, knownPlayer, liveItems, onComplete);
            case OUTCOME_UNKNOWN -> finishUnknown(settled, knownPlayer, onComplete, err);
        }
    }

    private void finishOk(
            RaidExchangeJournal.Entry entry, Player knownPlayer, Runnable onComplete) {
        UUID uuid = entry.playerId();
        // Terminal cleanup recording; a failed delete leaves SETTLED_OK on disk for restart cleanup
        // (replay would use the same idem, so Core-side deduplication prevents any double-mint).
        if (!journal.remove(entry.idem())) {
            logger.warning(
                    "Raid exchange SETTLED_OK cleanup persist failed; entry retained for restart cleanup idem="
                            + entry.idem());
        }
        Runnable finish =
                () -> {
                    try {
                        if (knownPlayer != null && knownPlayer.isOnline()) {
                            long coins =
                                    entry.totalMinor() / Math.max(1L, entry.minorPerCoin());
                            NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
                            knownPlayer.sendMessage(
                                    "§a[レイド鑑定換金] §f"
                                            + entry.itemCount()
                                            + " 点 §7→ §6+¥"
                                            + nf.format(coins)
                                            + " ふぐコイン");
                            try {
                                if (knownPlayer.getLocation() != null
                                        && knownPlayer.getWorld() != null) {
                                    knownPlayer.playSound(
                                            knownPlayer.getLocation(),
                                            Sound.ENTITY_PLAYER_LEVELUP,
                                            0.7f,
                                            1.3f);
                                }
                            } catch (Throwable ex) {
                                logger.log(Level.FINE, "Exchange success sound failed", ex);
                            }
                        }
                    } finally {
                        inFlight.remove(uuid);
                        runCallbackInline(onComplete);
                    }
                };
        dispatchMainOrDrop(finish, uuid);
    }

    private void finishUnknown(
            RaidExchangeJournal.Entry entry,
            Player knownPlayer,
            Runnable onComplete,
            Throwable err) {
        UUID uuid = entry.playerId();
        logger.log(
                Level.SEVERE,
                "CRITICAL: Raid artifact exchange outcome unknown — holding items to prevent"
                        + " double-minting. player="
                        + uuid
                        + " idem="
                        + entry.idem()
                        + " minor="
                        + entry.totalMinor()
                        + " count="
                        + entry.itemCount(),
                err);
        Runnable finish =
                () -> {
                    try {
                        if (knownPlayer != null && knownPlayer.isOnline()) {
                            knownPlayer.sendMessage(
                                    "§e[重要] 換金通信の結果が不明（タイムアウト等）のため、二重付与防止として鑑定品を自動返却しません。取引ID: §f"
                                            + entry.idem()
                                            + " §eを管理者へお伝えください。");
                        }
                    } finally {
                        inFlight.remove(uuid);
                        runCallbackInline(onComplete);
                    }
                };
        dispatchMainOrDrop(finish, uuid);
    }

    private void finishReturn(
            RaidExchangeJournal.Entry entry,
            Player knownPlayer,
            List<ItemStack> liveItems,
            Runnable onComplete) {
        UUID uuid = entry.playerId();
        Runnable finish =
                () -> {
                    ReturnResult result = ReturnResult.HELD;
                    try {
                        result =
                                returnJournalItems(
                                        entry, knownPlayer, liveItems, "settlement-explicit-rejected");
                    } catch (Throwable ex) {
                        logger.log(
                                Level.SEVERE,
                                "CRITICAL: Exchange return threw; entry retained for replay idem="
                                        + entry.idem(),
                                ex);
                    }
                    try {
                        if (knownPlayer != null && knownPlayer.isOnline()) {
                            if (result == ReturnResult.RETURNED) {
                                knownPlayer.sendMessage(
                                        "§cコイン付与が拒否されたため鑑定品を返却しました。");
                            } else {
                                knownPlayer.sendMessage(
                                        "§e[重要] 換金品の返却を保留しました。取引ID: §f"
                                                + entry.idem()
                                                + " §eを管理者へお伝えください。");
                            }
                        }
                    } finally {
                        inFlight.remove(uuid);
                        runCallbackInline(onComplete);
                    }
                };
        if (Bukkit.getServer() == null) {
            runReturnFileOnly(entry, knownPlayer, liveItems);
            inFlight.remove(uuid);
            return;
        }
        if (isPrimaryThreadSafe()) {
            finish.run();
            return;
        }
        if (tryScheduleMain(finish)) {
            return;
        }
        // Disabled / shutting down off-thread: file I/O only (no inventory, no messages, no
        // callback, and no Player.isOnline() check from this thread).
        runReturnFileOnly(entry, knownPlayer, liveItems);
        inFlight.remove(uuid);
    }

    private void runReturnFileOnly(
            RaidExchangeJournal.Entry entry, Player knownPlayer, List<ItemStack> liveItems) {
        try {
            returnJournalItems(entry, knownPlayer, liveItems, "settlement-explicit-rejected");
        } catch (Throwable ex) {
            logger.log(
                    Level.SEVERE,
                    "CRITICAL: File-only exchange return threw; entry retained for restart replay idem="
                            + entry.idem(),
                    ex);
        }
    }

    private void dispatchMainOrDrop(Runnable finish, UUID uuid) {
        if (Bukkit.getServer() == null) {
            inFlight.remove(uuid);
            return;
        }
        if (isPrimaryThreadSafe()) {
            finish.run();
            return;
        }
        if (tryScheduleMain(finish)) {
            return;
        }
        inFlight.remove(uuid);
    }

    private boolean tryScheduleMain(Runnable task) {
        try {
            if (plugin.isEnabled() && Bukkit.getServer() != null && Bukkit.getScheduler() != null) {
                Bukkit.getScheduler().runTask(plugin, task);
                return true;
            }
        } catch (Throwable ex) {
            logger.log(
                    Level.WARNING,
                    "Raid exchange: failed scheduling main-thread finish; falling back to file-only"
                            + " handling",
                    ex);
        }
        return false;
    }

    private static boolean isPrimaryThreadSafe() {
        try {
            return Bukkit.getServer() != null && Bukkit.isPrimaryThread();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean safeIsOnline(Player player) {
        try {
            return player != null && player.isOnline();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Player lookupPlayer(UUID uuid) {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getPlayer(uuid);
        } catch (Throwable ex) {
            logger.log(Level.FINE, "Raid exchange: player lookup failed", ex);
            return null;
        }
    }

    private RaidExchangeJournal.Entry currentEntry(
            String idem, RaidExchangeJournal.Entry fallback) {
        return journal.find(idem).orElse(fallback);
    }

    private boolean updateItemState(
            RaidExchangeJournal.Entry entry, int index, RaidExchangeJournal.ReturnState state) {
        RaidExchangeJournal.StoredItem current = entry.items().get(index);
        return journal.updateItem(entry.idem(), index, current.withReturnState(state));
    }

    private boolean updateItemPartial(
            RaidExchangeJournal.Entry entry, int index, String remainderB64, int remainderCount) {
        RaidExchangeJournal.StoredItem current = entry.items().get(index);
        return journal.updateItem(
                entry.idem(), index, current.withPartialRemainder(remainderB64, remainderCount));
    }

    /**
     * Drives confirmed-removal items back to the player after an explicit rejection (or a
     * pre-dispatch abort). Inventory placement is recorded per item: {@code ATTEMPTED} is
     * persisted before {@code addItem}, playerdata is flushed ({@code saveData()}) right after
     * it, and only then is {@code DONE}/{@code PARTIAL} persisted — so a recorded placement is
     * always durable inventory, and an {@code ATTEMPTED} item is resolved at login by inventory
     * inspection (present =&gt; DONE, absent =&gt; re-place) instead of being mailed (double) or
     * re-added blindly. Overflow remainders and all file-only returns go through the idempotent
     * mailbox key {@code <idem>-ret-<index>} or the recovery store.
     */
    private ReturnResult returnJournalItems(
            RaidExchangeJournal.Entry entrySnapshot,
            Player knownPlayer,
            List<ItemStack> liveItems,
            String returnDetail) {
        String idem = entrySnapshot.idem();
        UUID uuid = entrySnapshot.playerId();
        RaidExchangeJournal.Entry entry = currentEntry(idem, entrySnapshot);
        if (!entry.removalConfirmed()) {
            // Returning items that may still be in the inventory would double-grant. Removal must
            // be authoritatively resolved first (see resolveUnknownRemoval).
            logger.severe(
                    "CRITICAL: Refusing exchange return without confirmed removal; holding idem="
                            + idem);
            return ReturnResult.HELD;
        }
        if (entry.phase() != RaidExchangeJournal.Phase.RETURN_PENDING
                && entry.phase() != RaidExchangeJournal.Phase.RETURN_HELD) {
            if (!journal.transition(
                    idem,
                    RaidExchangeJournal.Phase.RETURN_PENDING,
                    entry.settlementOutcome().isBlank()
                            ? RewardOutcome.EXPLICIT_REJECTED.name()
                            : entry.settlementOutcome(),
                    true,
                    returnDetail)) {
                logger.severe(
                        "CRITICAL: Failed persisting RETURN_PENDING; holding exchange return idem="
                                + idem);
                return ReturnResult.HELD;
            }
            entry = currentEntry(idem, entry);
        }

        // Primary-thread check MUST come before any Player.isOnline() call: the file-only path
        // runs on arbitrary callback threads while disabled.
        boolean canTouchInventory =
                knownPlayer != null
                        && isPrimaryThreadSafe()
                        && safeIsOnline(knownPlayer)
                        && safeInventory(knownPlayer) != null;
        PlayerInventory touchInventory = canTouchInventory ? safeInventory(knownPlayer) : null;
        boolean canMail;
        try {
            canMail = Bukkit.getServer() != null;
        } catch (Throwable ignored) {
            canMail = false;
        }

        List<RaidRecoveryStore.StoredPendingItem> recoveryItems = new ArrayList<>();
        List<PendingRecoveryUpdate> recoveryUpdates = new ArrayList<>();

        for (int i = 0; i < entry.items().size(); i++) {
            entry = currentEntry(idem, entry);
            RaidExchangeJournal.StoredItem item = entry.items().get(i);
            switch (item.returnState()) {
                case INVENTORY_DONE, MAILED, RECOVERY_HELD, UNKNOWN_HELD -> {
                    // Already discharged in a previous attempt; never re-deliver.
                }
                case INVENTORY_ATTEMPTED -> {
                    // B-230 patrol R2 P1: ATTEMPTED means addItem may have run but no durable
                    // outcome was persisted (crash around addItem/saveData/PLACED/DONE). Resolve
                    // authoritatively by the unique return marker stamped at placement time:
                    // marker total >= count -> durably placed -> PLACED -> DONE; partial marker
                    // total -> top up only the missing amount (stamped, saveData, then
                    // PLACED/DONE or PARTIAL for any overflow); marker absent -> place the full
                    // amount through the same stamped placement path (its saveData success is
                    // required before any retry is recorded). A scan exception is fail-closed:
                    // hold everything, place nothing. While the player cannot be touched, retain
                    // the entry in the journal only (no recovery-store handoff).
                    if (!canTouchInventory) {
                        logger.warning(
                                "Raid exchange return item retained INVENTORY_ATTEMPTED for login"
                                        + " reconciliation idem="
                                        + idem
                                        + " index="
                                        + i);
                    } else {
                        int[] totals;
                        try {
                            totals =
                                    scanInventoryTotals(
                                            touchInventory, knownPlayer, item, markerFor(item, idem, i));
                        } catch (Throwable scanEx) {
                            logger.log(
                                    Level.SEVERE,
                                    "CRITICAL: Exchange return marker scan failed; holding item"
                                            + " INVENTORY_ATTEMPTED fail-closed idem="
                                            + idem,
                                    scanEx);
                            return ReturnResult.HELD;
                        }
                        if (item.returnMarker().isBlank() && (totals[0] > 0 || totals[1] > 0)) {
                            // Legacy pre-marker entry: a fingerprint/marker match may be a
                            // different pre-existing stack, so neither DONE (would lose the
                            // returned item) nor top-up placement (could duplicate it) is safe.
                            // Hold fail-closed for manual resolution instead of guessing.
                            logger.severe(
                                    "CRITICAL: Legacy exchange return resolution is ambiguous"
                                            + " (markerless entry with matching stacks present);"
                                            + " holding without placement idem="
                                            + idem);
                            notifyHeldReturn(knownPlayer, idem);
                            return ReturnResult.HELD;
                        }
                        int authoritativePlaced =
                                item.returnMarker().isBlank() ? 0 : totals[0];
                        if (authoritativePlaced >= item.count()) {
                            if (!savePlayerData(knownPlayer, idem)) {
                                return ReturnResult.HELD;
                            }
                            if (!updateItemState(
                                    entry, i, RaidExchangeJournal.ReturnState.INVENTORY_PLACED)) {
                                logger.severe(
                                        "CRITICAL: Failed persisting INVENTORY_PLACED for marked item;"
                                                + " left ATTEMPTED idem="
                                                + idem);
                                return ReturnResult.HELD;
                            }
                            entry = currentEntry(idem, entry);
                            if (!updateItemState(
                                    entry, i, RaidExchangeJournal.ReturnState.INVENTORY_DONE)) {
                                logger.severe(
                                        "CRITICAL: Failed persisting INVENTORY_DONE for placed item;"
                                                + " left PLACED idem="
                                        + idem);
                                return ReturnResult.HELD;
                            }
                            clearReturnMarker(knownPlayer, touchInventory, markerFor(item, idem, i), idem);
                        } else {
                            int missing = item.count() - authoritativePlaced;
                            ItemStack toPlace = resolveLiveItem(item, i, null);
                            if (toPlace == null) {
                                recoveryItems.add(
                                        new RaidRecoveryStore.StoredPendingItem(
                                                mailKey(idem, i),
                                                item.itemB64(),
                                                item.count(),
                                                true,
                                                true,
                                                0));
                                recoveryUpdates.add(
                                        new PendingRecoveryUpdate(
                                                i, RaidExchangeJournal.ReturnState.UNKNOWN_HELD));
                            } else {
                                toPlace.setAmount(missing);
                                if (placeMarkedItem(
                                                entry,
                                                i,
                                                toPlace,
                                                knownPlayer,
                                                touchInventory,
                                                canMail,
                                                recoveryItems,
                                                recoveryUpdates)
                                        == ReturnResult.HELD) {
                                    return ReturnResult.HELD;
                                }
                            }
                        }
                    }
                }
                case INVENTORY_PLACED -> {
                    // Placement was flushed to playerdata before PLACED was persisted, so this is
                    // authoritative even if the stack was since moved out of the inventory (e.g.
                    // into a chest): only the DONE recording remains.
                    if (!canTouchInventory) {
                        logger.warning(
                                "Raid exchange return item retained INVENTORY_PLACED for login"
                                        + " reconciliation idem="
                                        + idem
                                        + " index="
                                        + i);
                    } else {
                        if (!savePlayerData(knownPlayer, idem)) {
                            return ReturnResult.HELD;
                        }
                        if (!updateItemState(
                                entry, i, RaidExchangeJournal.ReturnState.INVENTORY_DONE)) {
                            logger.severe(
                                    "CRITICAL: Failed persisting INVENTORY_DONE for placed item;"
                                            + " left PLACED idem="
                                            + idem);
                            return ReturnResult.HELD;
                        }
                        clearReturnMarker(
                                knownPlayer, touchInventory, markerFor(item, idem, i), idem);
                    }
                }
                case INVENTORY_PARTIAL -> {
                    if (!routeRemainder(
                            entry,
                            i,
                            item.remainderItemB64(),
                            item.remainderCount(),
                            canMail,
                            recoveryItems,
                            recoveryUpdates)) {
                        return ReturnResult.HELD;
                    }
                }
                case PENDING -> {
                    if (canTouchInventory) {
                        if (!updateItemState(
                                entry, i, RaidExchangeJournal.ReturnState.INVENTORY_ATTEMPTED)) {
                            logger.severe(
                                    "CRITICAL: Failed persisting INVENTORY_ATTEMPTED; holding return idem="
                                            + idem);
                            return ReturnResult.HELD;
                        }
                        entry = currentEntry(idem, entry);
                        ItemStack live = resolveLiveItem(entry.items().get(i), i, liveItems);
                        if (live == null) {
                            recoveryItems.add(
                                    new RaidRecoveryStore.StoredPendingItem(
                                            mailKey(idem, i),
                                            entry.items().get(i).itemB64(),
                                            entry.items().get(i).count(),
                                            true,
                                            true,
                                            0));
                            recoveryUpdates.add(
                                    new PendingRecoveryUpdate(
                                            i, RaidExchangeJournal.ReturnState.UNKNOWN_HELD));
                            continue;
                        }
                        if (placeMarkedItem(
                                        entry,
                                        i,
                                        live,
                                        knownPlayer,
                                        touchInventory,
                                        canMail,
                                        recoveryItems,
                                        recoveryUpdates)
                                == ReturnResult.HELD) {
                            return ReturnResult.HELD;
                        }
                    } else if (canMail) {
                        RaidMailboxFallback.DeliveryOutcome outcome =
                                mailboxFallback.deliverByKey(uuid, mailKey(idem, i), item.itemB64(), item.count());
                        if (outcome == RaidMailboxFallback.DeliveryOutcome.DELIVERED) {
                            if (!updateItemState(
                                    entry, i, RaidExchangeJournal.ReturnState.MAILED)) {
                                logger.severe(
                                        "CRITICAL: Failed persisting MAILED state; holding return idem="
                                                + idem);
                                return ReturnResult.HELD;
                            }
                        } else {
                            boolean unknown =
                                    outcome == RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN;
                            recoveryItems.add(
                                    new RaidRecoveryStore.StoredPendingItem(
                                            mailKey(idem, i), item.itemB64(), item.count(), unknown, true, 0));
                            recoveryUpdates.add(
                                    new PendingRecoveryUpdate(
                                            i,
                                            unknown
                                                    ? RaidExchangeJournal.ReturnState.UNKNOWN_HELD
                                                    : RaidExchangeJournal.ReturnState.RECOVERY_HELD));
                        }
                    } else {
                        recoveryItems.add(
                                new RaidRecoveryStore.StoredPendingItem(
                                        mailKey(idem, i), item.itemB64(), item.count(), true, true, 0));
                        recoveryUpdates.add(
                                new PendingRecoveryUpdate(
                                        i, RaidExchangeJournal.ReturnState.UNKNOWN_HELD));
                    }
                }
            }
        }

        if (!recoveryItems.isEmpty()) {
            boolean persisted;
            try {
                persisted = runService.persistOverworldRecoveryItems(uuid, idem, recoveryItems);
            } catch (Throwable ex) {
                logger.log(
                        Level.SEVERE,
                        "CRITICAL: Persisting exchange return into recovery store threw idem=" + idem,
                        ex);
                persisted = false;
            }
            if (!persisted) {
                // Unlike the legacy path we do not drop items here: dropping while the journal
                // snapshot remains would double-grant on replay. Items stay pending in the journal.
                logger.severe(
                        "CRITICAL: Failed persisting exchange return items into recovery store; items"
                                + " retained in exchange journal idem="
                                + idem);
                return ReturnResult.HELD;
            }
            for (PendingRecoveryUpdate update : recoveryUpdates) {
                RaidExchangeJournal.Entry current = currentEntry(idem, entry);
                if (!updateItemState(current, update.index(), update.state())) {
                    logger.severe(
                            "CRITICAL: Recovery store accepted exchange items but journal state update"
                                    + " failed; entry retained for idempotent replay (same mail keys) idem="
                                    + idem);
                    return ReturnResult.HELD;
                }
            }
        }

        entry = currentEntry(idem, entry);
        if (!entry.allItemsDischarged()) {
            return ReturnResult.HELD;
        }
        if (!journal.transition(
                idem,
                RaidExchangeJournal.Phase.RETURN_HELD,
                RewardOutcome.EXPLICIT_REJECTED.name(),
                true,
                "return-held")) {
            logger.severe(
                    "CRITICAL: Failed persisting RETURN_HELD; all item states are discharged so a"
                            + " restart replay will only finish cleanup idem="
                            + idem);
            return ReturnResult.HELD;
        }
        if (!journal.remove(idem)) {
            logger.warning(
                    "Raid exchange RETURN_HELD cleanup persist failed; entry retained for restart"
                            + " cleanup idem="
                            + idem);
        }
        return ReturnResult.RETURNED;
    }

    /**
     * Routes an inventory-overflow remainder through the idempotent mailbox, or queues it for the
     * recovery store. Returns {@code false} when the caller must abort and hold the whole return.
     */
    private boolean routeRemainder(
            RaidExchangeJournal.Entry entry,
            int index,
            String remainderB64,
            int remainderCount,
            boolean canMail,
            List<RaidRecoveryStore.StoredPendingItem> recoveryItems,
            List<PendingRecoveryUpdate> recoveryUpdates) {
        String idem = entry.idem();
        if (canMail) {
            RaidMailboxFallback.DeliveryOutcome outcome =
                    mailboxFallback.deliverByKey(
                            entry.playerId(), mailKey(idem, index), remainderB64, remainderCount);
            if (outcome == RaidMailboxFallback.DeliveryOutcome.DELIVERED) {
                if (!updateItemState(entry, index, RaidExchangeJournal.ReturnState.MAILED)) {
                    logger.severe(
                            "CRITICAL: Failed persisting MAILED remainder state idem=" + idem);
                    return false;
                }
                return true;
            }
            boolean unknown = outcome == RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN;
            recoveryItems.add(
                    new RaidRecoveryStore.StoredPendingItem(
                            mailKey(idem, index), remainderB64, remainderCount, unknown, true, 0));
            recoveryUpdates.add(
                    new PendingRecoveryUpdate(
                            index,
                            unknown
                                    ? RaidExchangeJournal.ReturnState.UNKNOWN_HELD
                                    : RaidExchangeJournal.ReturnState.RECOVERY_HELD));
            return true;
        }
        recoveryItems.add(
                new RaidRecoveryStore.StoredPendingItem(
                        mailKey(idem, index), remainderB64, remainderCount, true, true, 0));
        recoveryUpdates.add(
                new PendingRecoveryUpdate(index, RaidExchangeJournal.ReturnState.UNKNOWN_HELD));
        return true;
    }

    private static String mailKey(String idem, int index) {
        return idem + "-ret-" + index;
    }

    /**
     * Flushes playerdata after an inventory return placement. Returns false (and the caller holds
     * the item as {@code INVENTORY_ATTEMPTED}) when the flush fails or throws.
     */
    private boolean savePlayerData(Player player, String idem) {
        try {
            player.saveData();
            return true;
        } catch (Throwable ex) {
            logger.log(
                    Level.SEVERE,
                    "CRITICAL: Exchange return playerdata save threw; holding item as"
                            + " INVENTORY_ATTEMPTED idem="
                            + idem,
                    ex);
            return false;
        }
    }

    /** Captures material + artifact PDC fingerprint and the unique return marker at intent time. */
    private static RaidExchangeJournal.StoredItem fingerprint(
            ItemStack snapshot, String b64, int slotIndex, boolean offHand, String returnMarker) {
        String material = "";
        String artifactId = "";
        int artifactTier = -1;
        long artifactValueMinor = 0L;
        try {
            material = snapshot.getType().name();
            var meta = snapshot.getItemMeta();
            if (meta != null) {
                var pdc = meta.getPersistentDataContainer();
                String id =
                        pdc.get(
                                RaidArtifactItems.ARTIFACT_ID_KEY,
                                org.bukkit.persistence.PersistentDataType.STRING);
                Integer tier =
                        pdc.get(
                                RaidArtifactItems.ARTIFACT_TIER_KEY,
                                org.bukkit.persistence.PersistentDataType.INTEGER);
                artifactId = id == null ? "" : id;
                artifactTier = tier == null ? -1 : tier;
            }
            artifactValueMinor = RaidArtifactItems.readAnyArtifactValueMinor(snapshot);
        } catch (Throwable ignored) {
            // Fingerprint is best-effort; legacy fallback is snapshot deserialization + isSimilar.
        }
        return new RaidExchangeJournal.StoredItem(
                b64,
                Math.max(1, snapshot.getAmount()),
                slotIndex,
                offHand,
                RaidExchangeJournal.ReturnState.PENDING,
                "",
                0,
                material,
                artifactId,
                artifactTier,
                artifactValueMinor,
                returnMarker);
    }

    /** Stored marker for this item, or the deterministic legacy fallback derived from idem+index. */
    private static String markerFor(RaidExchangeJournal.StoredItem item, String idem, int index) {
        return item.returnMarker().isBlank() ? mailKey(idem, index) : item.returnMarker();
    }

    private boolean stampReturnMarker(ItemStack stack, String marker) {
        try {
            var meta = stack.getItemMeta();
            if (meta == null) {
                return false;
            }
            meta.getPersistentDataContainer()
                    .set(RETURN_MARKER_KEY, org.bukkit.persistence.PersistentDataType.STRING, marker);
            stack.setItemMeta(meta);
            return true;
        } catch (Throwable ex) {
            logger.log(Level.SEVERE, "Failed stamping exchange return marker", ex);
            return false;
        }
    }

    private static String readReturnMarker(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return null;
        }
        try {
            var meta = stack.getItemMeta();
            if (meta == null) {
                return null;
            }
            return meta.getPersistentDataContainer()
                    .get(RETURN_MARKER_KEY, org.bukkit.persistence.PersistentDataType.STRING);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Counts {@code [markerTotal, fingerprintTotal]} across storage, offhand and ender chest.
     * Inventory access exceptions propagate so the caller can fail closed.
     */
    private static int[] scanInventoryTotals(
            PlayerInventory inventory,
            Player player,
            RaidExchangeJournal.StoredItem item,
            String marker) {
        List<ItemStack> stacks = new ArrayList<>();
        ItemStack[] storage = inventory.getStorageContents();
        if (storage != null) {
            for (ItemStack stack : storage) {
                if (stack != null) {
                    stacks.add(stack);
                }
            }
        }
        ItemStack offHand = inventory.getItemInOffHand();
        if (offHand != null) {
            stacks.add(offHand);
        }
        ItemStack[] armor = inventory.getArmorContents();
        if (armor != null) {
            for (ItemStack stack : armor) {
                if (stack != null) {
                    stacks.add(stack);
                }
            }
        }
        ItemStack cursor = player.getItemOnCursor();
        if (cursor != null) {
            stacks.add(cursor);
        }
        var openView = player.getOpenInventory();
        if (openView != null) {
            var top = openView.getTopInventory();
            if (top != null
                    && (top.getType() == org.bukkit.event.inventory.InventoryType.CRAFTING
                            || top.getType() == org.bukkit.event.inventory.InventoryType.PLAYER)) {
                ItemStack[] topContents = top.getContents();
                if (topContents != null) {
                    for (ItemStack stack : topContents) {
                        if (stack != null) {
                            stacks.add(stack);
                        }
                    }
                }
            }
        }
        var enderChest = player.getEnderChest();
        if (enderChest != null) {
            ItemStack[] enderContents = enderChest.getContents();
            if (enderContents != null) {
                for (ItemStack stack : enderContents) {
                    if (stack != null) {
                        stacks.add(stack);
                    }
                }
            }
        }
        int markerTotal = 0;
        int fingerprintTotal = 0;
        for (ItemStack stack : stacks) {
            int amount = Math.max(1, stack.getAmount());
            if (marker.equals(readReturnMarker(stack))) {
                markerTotal += amount;
            }
            if (matchesFingerprint(stack, item)) {
                fingerprintTotal += amount;
            }
        }
        return new int[] {markerTotal, fingerprintTotal};
    }

    /**
     * Places a stamped stack into the inventory (the caller has persisted {@code ATTEMPTED}):
     * addItem, then playerdata flush, then {@code PLACED} and {@code DONE} (full placement) or
     * {@code PARTIAL} + remainder routing (overflow). Any failure halts as {@code HELD} with the
     * last persisted state intact for marker-based resolution at the next login.
     */
    private ReturnResult placeMarkedItem(
            RaidExchangeJournal.Entry entrySnapshot,
            int index,
            ItemStack stackToPlace,
            Player knownPlayer,
            PlayerInventory touchInventory,
            boolean canMail,
            List<RaidRecoveryStore.StoredPendingItem> recoveryItems,
            List<PendingRecoveryUpdate> recoveryUpdates) {
        String idem = entrySnapshot.idem();
        RaidExchangeJournal.Entry entry = currentEntry(idem, entrySnapshot);
        RaidExchangeJournal.StoredItem item = entry.items().get(index);
        String marker = markerFor(item, idem, index);
        ItemStack stamped = stackToPlace.clone();
        if (!stampReturnMarker(stamped, marker)) {
            logger.severe(
                    "CRITICAL: Failed stamping exchange return marker; holding item ATTEMPTED idem="
                            + idem);
            return ReturnResult.HELD;
        }
        Map<Integer, ItemStack> leftovers;
        try {
            leftovers = touchInventory.addItem(stamped);
        } catch (Throwable ex) {
            logger.log(
                    Level.SEVERE,
                    "CRITICAL: Exchange return addItem threw; item left in INVENTORY_ATTEMPTED for"
                            + " login reconciliation idem="
                            + idem,
                    ex);
            return ReturnResult.HELD;
        }
        if (!savePlayerData(knownPlayer, idem)) {
            return ReturnResult.HELD;
        }
        entry = currentEntry(idem, entry);
        if (leftovers == null || leftovers.isEmpty()) {
            if (!updateItemState(entry, index, RaidExchangeJournal.ReturnState.INVENTORY_PLACED)) {
                logger.severe(
                        "CRITICAL: Failed persisting INVENTORY_PLACED after playerdata flush; item"
                                + " left ATTEMPTED (marker scan resolves it) idem="
                                + idem);
                return ReturnResult.HELD;
            }
            entry = currentEntry(idem, entry);
            if (!updateItemState(entry, index, RaidExchangeJournal.ReturnState.INVENTORY_DONE)) {
                logger.severe(
                        "CRITICAL: Failed persisting INVENTORY_DONE for placed item; left PLACED"
                                + " idem="
                                + idem);
                return ReturnResult.HELD;
            }
            clearReturnMarker(knownPlayer, touchInventory, marker, idem);
            return ReturnResult.RETURNED;
        }
        ItemStack remainder = combineLeftovers(leftovers);
        if (remainder == null) {
            logger.severe(
                    "CRITICAL: Exchange return overflow has no usable remainder stack idem=" + idem);
            return ReturnResult.HELD;
        }
        String remainderB64 = serializeSafe(remainder);
        if (remainderB64 == null) {
            logger.severe(
                    "CRITICAL: Exchange return remainder serialization failed idem=" + idem);
            return ReturnResult.HELD;
        }
        if (!updateItemPartial(entry, index, remainderB64, remainder.getAmount())) {
            logger.severe(
                    "CRITICAL: Failed persisting INVENTORY_PARTIAL remainder idem=" + idem);
            return ReturnResult.HELD;
        }
        entry = currentEntry(idem, entry);
        return routeRemainder(
                        entry,
                        index,
                        remainderB64,
                        remainder.getAmount(),
                        canMail,
                        recoveryItems,
                        recoveryUpdates)
                ? ReturnResult.RETURNED
                : ReturnResult.HELD;
    }

    private static boolean matchesFingerprint(
            ItemStack stack, RaidExchangeJournal.StoredItem item) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        if (!stack.getType().name().equals(item.material())) {
            return false;
        }
        try {
            var meta = stack.getItemMeta();
            if (meta == null) {
                return item.artifactId().isBlank();
            }
            var pdc = meta.getPersistentDataContainer();
            String id =
                    pdc.get(
                            RaidArtifactItems.ARTIFACT_ID_KEY,
                            org.bukkit.persistence.PersistentDataType.STRING);
            Integer tier =
                    pdc.get(
                            RaidArtifactItems.ARTIFACT_TIER_KEY,
                            org.bukkit.persistence.PersistentDataType.INTEGER);
            if (!item.artifactId().isBlank() && !item.artifactId().equals(id)) {
                return false;
            }
            if (item.artifactTier() >= 0 && (tier == null || tier.intValue() != item.artifactTier())) {
                return false;
            }
            return item.artifactValueMinor() <= 0L
                    || RaidArtifactItems.readAnyArtifactValueMinor(stack)
                            == item.artifactValueMinor();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void notifyHeldReturn(Player player, String idem) {
        if (player == null || !safeIsOnline(player)) {
            return;
        }
        try {
            player.sendMessage(
                    "§e[重要] 換金品の返却を保留しました。取引ID: §f"
                            + idem
                            + " §eを管理者へお伝えください。");
        } catch (Throwable ex) {
            logger.log(Level.FINE, "Failed notifying player of held exchange return", ex);
        }
    }

    /**
     * Removes the return marker from every stack carrying it (called after DONE is persisted, so
     * the guard listener no longer treats the discharged item as held). Best-effort: failures are
     * logged and retried by the login sweep in {@link #clearStaleReturnMarkers}.
     */
    private void clearReturnMarker(Player player, PlayerInventory inventory, String marker, String idem) {
        if (player == null || inventory == null || marker == null || marker.isBlank()) {
            return;
        }
        boolean changed = false;
        boolean failed = false;
        try {
            ItemStack[] storage = inventory.getStorageContents();
            if (storage != null) {
                for (int slot = 0; slot < storage.length; slot++) {
                    ItemStack cleaned = unmarkIfMatches(storage[slot], marker);
                    if (cleaned != null) {
                        inventory.setItem(slot, cleaned);
                        changed = true;
                    }
                }
            }
        } catch (Throwable ex) {
            failed = true;
            logger.log(Level.WARNING, "Return marker cleanup failed for storage idem=" + idem, ex);
        }
        try {
            ItemStack cleaned = unmarkIfMatches(inventory.getItemInOffHand(), marker);
            if (cleaned != null) {
                inventory.setItemInOffHand(cleaned);
                changed = true;
            }
        } catch (Throwable ex) {
            failed = true;
            logger.log(Level.WARNING, "Return marker cleanup failed for offhand idem=" + idem, ex);
        }
        try {
            ItemStack[] armor = inventory.getArmorContents();
            if (armor != null) {
                ItemStack[] cleanedArmor = armor.clone();
                boolean armorChanged = false;
                for (int slot = 0; slot < armor.length; slot++) {
                    ItemStack cleaned = unmarkIfMatches(armor[slot], marker);
                    if (cleaned != null) {
                        cleanedArmor[slot] = cleaned;
                        armorChanged = true;
                    }
                }
                if (armorChanged) {
                    inventory.setArmorContents(cleanedArmor);
                    changed = true;
                }
            }
        } catch (Throwable ex) {
            failed = true;
            logger.log(Level.WARNING, "Return marker cleanup failed for armor idem=" + idem, ex);
        }
        try {
            var enderChest = player.getEnderChest();
            if (enderChest != null) {
                ItemStack[] contents = enderChest.getContents();
                if (contents != null) {
                    for (int slot = 0; slot < contents.length; slot++) {
                        ItemStack cleaned = unmarkIfMatches(contents[slot], marker);
                        if (cleaned != null) {
                            enderChest.setItem(slot, cleaned);
                            changed = true;
                        }
                    }
                }
            }
        } catch (Throwable ex) {
            failed = true;
            logger.log(Level.WARNING, "Return marker cleanup failed for ender chest idem=" + idem, ex);
        }
        try {
            var view = player.getOpenInventory();
            if (view != null) {
                ItemStack cleaned = unmarkIfMatches(view.getCursor(), marker);
                if (cleaned != null) {
                    view.setCursor(cleaned);
                    changed = true;
                }
            }
        } catch (Throwable ex) {
            failed = true;
            logger.log(Level.WARNING, "Return marker cleanup failed for cursor idem=" + idem, ex);
        }
        if (changed && !savePlayerData(player, idem)) {
            failed = true;
        }
        if (failed) {
            logger.severe(
                    "CRITICAL: Return marker cleanup incomplete for idem="
                            + idem
                            + "; login sweep will retry (item stays guarded until then)");
        }
    }

    private static ItemStack unmarkIfMatches(ItemStack stack, String marker) {
        if (stack == null || !marker.equals(readReturnMarker(stack))) {
            return null;
        }
        try {
            ItemStack cleaned = stack.clone();
            var meta = cleaned.getItemMeta();
            if (meta == null) {
                return null;
            }
            meta.getPersistentDataContainer().remove(RETURN_MARKER_KEY);
            cleaned.setItemMeta(meta);
            return cleaned;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Login sweep: strips markers whose journal entry is no longer unresolved (e.g. DONE cleanup
     * failed in a previous session). Markers of still-unresolved entries stay guarded.
     */
    private void clearStaleReturnMarkers(Player player, UUID uuid) {
        if (player == null || uuid == null || !safeIsOnline(player)) {
            return;
        }
        try {
            PlayerInventory inventory = safeInventory(player);
            if (inventory == null) {
                return;
            }
            java.util.Set<String> unresolved = new java.util.HashSet<>();
            for (RaidExchangeJournal.Entry entry : journal.listForPlayer(uuid)) {
                if (entry.phase() == RaidExchangeJournal.Phase.INTENT
                        || entry.phase() == RaidExchangeJournal.Phase.REMOVED
                        || entry.phase() == RaidExchangeJournal.Phase.OUTCOME_UNKNOWN
                        || entry.phase() == RaidExchangeJournal.Phase.RETURN_PENDING
                        || entry.phase() == RaidExchangeJournal.Phase.RETURN_HELD) {
                    for (int idx = 0; idx < entry.items().size(); idx++) {
                        RaidExchangeJournal.StoredItem item = entry.items().get(idx);
                        if (!item.returnState().isDischarged()) {
                            unresolved.add(markerFor(item, entry.idem(), idx));
                        }
                    }
                }
            }
            java.util.Set<String> present = new java.util.HashSet<>();
            List<ItemStack> stacks = new ArrayList<>();
            ItemStack[] storage = inventory.getStorageContents();
            if (storage != null) {
                for (ItemStack stack : storage) {
                    if (stack != null) {
                        stacks.add(stack);
                    }
                }
            }
            if (inventory.getItemInOffHand() != null) {
                stacks.add(inventory.getItemInOffHand());
            }
            ItemStack[] armor = inventory.getArmorContents();
            if (armor != null) {
                for (ItemStack stack : armor) {
                    if (stack != null) {
                        stacks.add(stack);
                    }
                }
            }
            for (ItemStack stack : stacks) {
                String found = readReturnMarker(stack);
                if (found != null && !found.isBlank()) {
                    present.add(found);
                }
            }
            for (String marker : present) {
                if (!unresolved.contains(marker)) {
                    clearReturnMarker(player, inventory, marker, "marker-sweep");
                }
            }
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "Stale return marker sweep failed for player=" + uuid, ex);
        }
    }

    private static PlayerInventory safeInventory(Player player) {
        try {
            return player == null ? null : player.getInventory();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private ItemStack resolveLiveItem(
            RaidExchangeJournal.StoredItem stored, int index, List<ItemStack> liveItems) {
        if (liveItems != null && index < liveItems.size() && liveItems.get(index) != null) {
            return liveItems.get(index).clone();
        }
        ItemStack decoded = deserializeSafe(stored.itemB64());
        return decoded != null ? decoded : reconstructFromFingerprint(stored);
    }

    private ItemStack deserializeSafe(String b64) {
        try {
            return ItemStack.deserializeBytes(Base64.getDecoder().decode(b64));
        } catch (RuntimeException | LinkageError ex) {
            logger.log(Level.SEVERE, "Failed deserializing journaled exchange snapshot", ex);
            return null;
        }
    }

    /**
     * Fallback when {@code deserializeBytes} is unavailable (bridge torn down / headless): rebuild
     * the stack from the intent-time fingerprint (material + artifact PDC). Display name/lore are
     * not restored, but material, amount and artifact identity/value are.
     */
    private static ItemStack reconstructFromFingerprint(RaidExchangeJournal.StoredItem item) {
        if (item.material().isBlank()) {
            return null;
        }
        try {
            ItemStack stack =
                    new ItemStack(
                            org.bukkit.Material.valueOf(item.material()), Math.max(1, item.count()));
            if (!item.artifactId().isBlank()) {
                var meta = stack.getItemMeta();
                if (meta != null) {
                    var pdc = meta.getPersistentDataContainer();
                    pdc.set(
                            RaidArtifactItems.ARTIFACT_ID_KEY,
                            org.bukkit.persistence.PersistentDataType.STRING,
                            item.artifactId());
                    if (item.artifactTier() >= 0) {
                        pdc.set(
                                RaidArtifactItems.ARTIFACT_TIER_KEY,
                                org.bukkit.persistence.PersistentDataType.INTEGER,
                                item.artifactTier());
                    }
                    if (item.artifactValueMinor() > 0L) {
                        pdc.set(
                                RaidArtifactItems.ARTIFACT_VALUE_MINOR_KEY,
                                org.bukkit.persistence.PersistentDataType.LONG,
                                item.artifactValueMinor());
                    }
                    stack.setItemMeta(meta);
                }
            }
            return stack;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static ItemStack combineLeftovers(Map<Integer, ItemStack> leftovers) {
        ItemStack combined = null;
        int total = 0;
        for (ItemStack leftover : leftovers.values()) {
            if (leftover == null || leftover.getType().isAir()) {
                continue;
            }
            if (combined == null) {
                combined = leftover.clone();
                total = Math.max(1, leftover.getAmount());
            } else {
                if (!combined.isSimilar(leftover)) {
                    return null;
                }
                total += Math.max(1, leftover.getAmount());
            }
        }
        if (combined != null) {
            combined.setAmount(total);
        }
        return combined;
    }

    private void runOnMainSafe(Runnable callback) {
        if (callback == null || Bukkit.getServer() == null) {
            return;
        }
        if (!Bukkit.isPrimaryThread()) {
            if (plugin.isEnabled() && Bukkit.getScheduler() != null) {
                Bukkit.getScheduler().runTask(plugin, () -> runCallbackInline(callback));
            }
            return;
        }
        runCallbackInline(callback);
    }

    private void runCallbackInline(Runnable callback) {
        if (callback == null) {
            return;
        }
        try {
            callback.run();
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "RaidArtifactExchangeService onComplete error", ex);
        }
    }

    private CompletableFuture<RewardOutcome> postRewardAsync(
            UUID uuid, String currencyId, long minor, String idem) {
        if (gateway != null) {
            return gateway.postSourceRewardAsync(uuid, currencyId, minor, idem);
        }
        if (Bukkit.getServer() == null || Bukkit.getPluginManager() == null) return null;
        Plugin core = Bukkit.getPluginManager().getPlugin("FuguCore");
        if (core == null || !core.isEnabled()) return null;
        try {
            return CoreBridge.postRewardAsync(uuid, currencyId, minor, idem, logger);
        } catch (LinkageError | RuntimeException ex) {
            logger.log(Level.WARNING, "Artifact exchange CoreBridge error", ex);
            return CompletableFuture.completedFuture(RewardOutcome.OUTCOME_UNKNOWN);
        }
    }

    /**
     * Legacy pre-journal return path, kept for the scan-time overflow guard where no journal entry
     * exists yet. Journaled exchanges use {@link #returnJournalItems} instead.
     */
    private void restoreOrMail(Player player, List<ItemStack> items, String idemPrefix) {
        UUID uuid = player.getUniqueId();
        List<ItemStack> toDeliverExternally = new ArrayList<>();
        for (ItemStack item : items) {
            if (item == null || item.getType().isAir()) continue;
            if (player.isOnline() && player.getInventory() != null) {
                Map<Integer, ItemStack> left = player.getInventory().addItem(item.clone());
                for (ItemStack overflow : left.values()) {
                    if (overflow != null && !overflow.getType().isAir()) {
                        toDeliverExternally.add(overflow.clone());
                    }
                }
            } else {
                toDeliverExternally.add(item.clone());
            }
        }
        if (toDeliverExternally.isEmpty()) {
            return;
        }
        List<RaidRecoveryStore.StoredPendingItem> fallbackRecovery = new ArrayList<>();
        List<ItemStack> unserializableItems = new ArrayList<>();
        List<ItemStack> safeDropFallback = new ArrayList<>();
        int idx = 0;
        for (ItemStack pending : toDeliverExternally) {
            String mailKey = idemPrefix + "-ret-" + (idx++);
            int amt = Math.max(1, pending.getAmount());
            String b64 = serializeSafe(pending);
            if (b64 == null) {
                unserializableItems.add(pending);
                continue;
            }
            RaidMailboxFallback.DeliveryOutcome mailOutcome =
                    mailboxFallback.deliverByKey(uuid, mailKey, b64, amt);
            if (mailOutcome == RaidMailboxFallback.DeliveryOutcome.DELIVERED) {
                continue;
            }
            boolean outcomeUnknown = mailOutcome == RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN;
            fallbackRecovery.add(
                    new RaidRecoveryStore.StoredPendingItem(
                            mailKey, b64, amt, outcomeUnknown, true, 0));
            if (!outcomeUnknown) {
                safeDropFallback.add(pending);
            }
        }
        if (!fallbackRecovery.isEmpty()) {
            boolean persisted = runService.persistOverworldRecoveryItems(uuid, idemPrefix, fallbackRecovery);
            if (!persisted) {
                logger.severe(
                        "CRITICAL: Failed persisting undelivered exchange rollback items into pending-recoveries.yml for player="
                                + uuid + " idem=" + idemPrefix);
                dropIfOnline(player, safeDropFallback);
            }
        }
        dropIfOnline(player, unserializableItems);
    }

    private String serializeSafe(ItemStack item) {
        try {
            return Base64.getEncoder().encodeToString(item.serializeAsBytes());
        } catch (RuntimeException | LinkageError ex) {
            logger.log(Level.SEVERE, "Failed serializing artifact for recovery fallback", ex);
            return null;
        }
    }

    private static void dropIfOnline(Player player, List<ItemStack> items) {
        if (items.isEmpty() || !player.isOnline() || player.getWorld() == null || player.getLocation() == null) {
            return;
        }
        for (ItemStack s : items) {
            try {
                player.getWorld().dropItemNaturally(player.getLocation(), s.clone());
            } catch (Throwable ex) {
                Logger.getLogger(RaidArtifactExchangeService.class.getName())
                        .log(Level.WARNING, "Failed dropping rollback item for exchange return", ex);
            }
        }
    }

    private static final class CoreBridge {
        private CoreBridge() {}

        static CompletableFuture<RewardOutcome> postRewardAsync(
                UUID uuid, String currencyId, long minor, String idem, Logger logger) {
            RegisteredServiceProvider<dev.fugu.api.control.ControlPlaneService> ctlRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.control.ControlPlaneService.class);
            RegisteredServiceProvider<dev.fugu.api.currency.CurrencyService> curRsp =
                    Bukkit.getServicesManager().getRegistration(dev.fugu.api.currency.CurrencyService.class);
            if (ctlRsp == null || curRsp == null) return null;
            var status = ctlRsp.getProvider().status();
            if (status.errorCode() != dev.fugu.contracts.error.FuguErrorCode.OK
                    || status.localState() != dev.fugu.contracts.state.CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                return null;
            }
            Optional<dev.fugu.contracts.control.ControlContext> ctx = status.adoptedContext();
            var req = new dev.fugu.api.currency.CurrencyService.PostingRequest(
                    new dev.fugu.contracts.ids.IdempotencyKey(idem),
                    new dev.fugu.contracts.ids.PlayerId(uuid.toString()),
                    new dev.fugu.contracts.ids.AccountId("unused:source"),
                    dev.fugu.contracts.money.Money.ofMinor(new dev.fugu.contracts.ids.CurrencyId(currencyId), minor),
                    ctx.get(),
                    "raid_artifact_exchange");
            return curRsp.getProvider()
                    .postSourceRewardAsync(req)
                    .orTimeout(5, TimeUnit.SECONDS)
                    .handle((res, ex) -> {
                        if (ex != null) {
                            logger.log(Level.WARNING, "Exchange postSourceRewardAsync failed/timed out player=" + uuid, ex);
                            return RewardOutcome.OUTCOME_UNKNOWN;
                        }
                        return classifyRewardOutcome(res != null ? res.errorCode() : null, null);
                    });
        }
    }

    static RewardOutcome classifyRewardOutcome(
            dev.fugu.contracts.error.FuguErrorCode code, Throwable ex) {
        if (ex != null || code == null) {
            return RewardOutcome.OUTCOME_UNKNOWN;
        }
        if (code == dev.fugu.contracts.error.FuguErrorCode.OK) {
            return RewardOutcome.OK;
        }
        if (code == dev.fugu.contracts.error.FuguErrorCode.COMMIT_UNKNOWN
                || code == dev.fugu.contracts.error.FuguErrorCode.INTERNAL) {
            return RewardOutcome.OUTCOME_UNKNOWN;
        }
        // STALE_CONTROL_EPOCH is a pre-commit fence rejection (unminted), so return items immediately.
        return RewardOutcome.EXPLICIT_REJECTED;
    }

}
