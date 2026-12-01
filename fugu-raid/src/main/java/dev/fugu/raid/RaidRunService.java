package dev.fugu.raid;

import dev.fugu.raid.RaidMailboxFallback.DeliveryOutcome;
import dev.fugu.raid.RaidRecoveryReconciler.PutResult;
import dev.fugu.raid.RaidRecoveryReconciler.ReconcileResult;
import dev.fugu.raid.RaidRecoveryStore.StoredPendingItem;
import dev.fugu.raid.RaidRecoveryStore.StoredRecoveryEntry;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

/**
 * Coordinates the B-130 P4 raid run loop using monotonic-clock timers, one-shot participant
 * settlement transitions, atomic extraction rollback, Write-Ahead disk persistence
 * (pending-recoveries.yml), and replay-first reconciliation.
 */
public final class RaidRunService {
    private static final int CRAFTING_SLOT_OFFSET = -100;
    private static final Set<PotionEffectType> NEGATIVE_EFFECTS =
            Set.of(
                    PotionEffectType.POISON,
                    PotionEffectType.WITHER,
                    PotionEffectType.WEAKNESS,
                    PotionEffectType.SLOWNESS,
                    PotionEffectType.BLINDNESS,
                    PotionEffectType.HUNGER,
                    PotionEffectType.MINING_FATIGUE,
                    PotionEffectType.NAUSEA,
                    PotionEffectType.DARKNESS,
                    PotionEffectType.LEVITATION);

    private final JavaPlugin plugin;
    private final RaidConfig config;
    private final RaidWorldService worldService;
    private final RaidMailboxFallback mailboxFallback;
    private final RaidRecoveryStore recoveryStore;
    private final RaidRunSession session = new RaidRunSession();
    private final RaidExtractionTracker extractionTracker;
    private final ConcurrentHashMap<UUID, BossBar> bossBars = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, StoredRecoveryEntry> pendingRecoveries =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> deliveredExtractSlotSeq =
            new ConcurrentHashMap<>();
    private final AtomicLong runSeq = new AtomicLong(0L);
    private final Random timeoutRandom = new Random();

    private volatile RaidMobService mobService;
    private volatile BukkitTask tickTask;
    private volatile boolean shuttingDown;

    public RaidRunService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidMailboxFallback mailboxFallback) {
        this(plugin, config, worldService, mailboxFallback, defaultRecoveryStore(plugin), null);
    }

    public RaidRunService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidMailboxFallback mailboxFallback,
            RaidMobService mobService) {
        this(
                plugin,
                config,
                worldService,
                mailboxFallback,
                defaultRecoveryStore(plugin),
                mobService);
    }

    public RaidRunService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidMailboxFallback mailboxFallback,
            RaidRecoveryStore recoveryStore) {
        this(plugin, config, worldService, mailboxFallback, recoveryStore, null);
    }

    public RaidRunService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidMailboxFallback mailboxFallback,
            RaidRecoveryStore recoveryStore,
            RaidMobService mobService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.mailboxFallback = Objects.requireNonNull(mailboxFallback, "mailboxFallback");
        this.recoveryStore = Objects.requireNonNull(recoveryStore, "recoveryStore");
        this.mobService = mobService;
        this.extractionTracker =
                new RaidExtractionTracker(
                        config.extractSeconds(), config.extractRadius());
        this.pendingRecoveries.putAll(this.recoveryStore.load());
        this.worldService.bindRunService(this);
        if (mobService != null) {
            mobService.bindRunService(this);
        }
    }

    private static RaidRecoveryStore defaultRecoveryStore(JavaPlugin plugin) {
        return new RaidRecoveryStore(
                Objects.requireNonNull(plugin, "plugin")
                        .getDataFolder()
                        .toPath()
                        .resolve("pending-recoveries.yml"),
                plugin.getLogger());
    }

    public void bindMobService(RaidMobService mobService) {
        this.mobService = mobService;
        if (mobService != null) {
            mobService.bindRunService(this);
        }
    }

    public RaidRunState state() {
        return session.state();
    }

    public boolean isRunActive() {
        return session.isActive();
    }

    public boolean isBusy() {
        return session.isBusy();
    }

    public boolean isRunActiveOrStarting() {
        return session.isBusy();
    }

    public String activeRunId() {
        return session.runId();
    }

    public long remainingSeconds() {
        return session.remainingSeconds();
    }

    public int participantCount() {
        return session.participantCount();
    }

    public boolean isActiveParticipant(UUID uuid) {
        return session.isParticipant(uuid);
    }

    public boolean isExtractionInProgress(UUID uuid) {
        return extractionTracker.isInProgress(uuid);
    }

    public void cancelExtraction(Player player, String reason) {
        if (player == null) {
            return;
        }
        if (extractionTracker.reset(player.getUniqueId())) {
            player.sendActionBar(Component.text(reason, NamedTextColor.YELLOW));
        }
    }

    public void cancelExtractionIfOutside(Player player, Location to) {
        if (player == null || !extractionTracker.isInProgress(player.getUniqueId())) {
            return;
        }
        if (to == null || !worldService.isRaidWorld(to.getWorld())) {
            cancelExtraction(player, "抽出エリアから離れたため中断しました");
            return;
        }
        int floor = worldService.floorAtX(to.getX());
        if (!extractionTracker.isWithinZone(
                floor, to.getX(), to.getY(), to.getZ(), worldService.extractPoints())) {
            cancelExtraction(player, "抽出エリアから離れたため中断しました");
        }
    }

    public void startRun(Player initiator, Long requestedSeed) {
        if (shuttingDown || initiator == null) {
            return;
        }
        RaidRunState current = session.state();
        if (current == RaidRunState.ACTIVE) {
            if (requestedSeed == null) {
                joinRun(initiator);
                return;
            }
            initiator.sendMessage(
                    "§c既にレイドランが進行中です (runId="
                            + session.runId()
                            + ")。参加するには /raid join、終了するには /raid end を使用してください。");
            return;
        }
        if (session.isBusy()) {
            initiator.sendMessage("§eレイドの準備または終了処理中です。少々お待ちください。");
            return;
        }

        String runId =
                "R"
                        + runSeq.incrementAndGet()
                        + "-"
                        + Long.toHexString(System.currentTimeMillis());
        if (!session.beginStarting(runId, 0L, 0L)) {
            initiator.sendMessage("§eレイドの準備中です。少々お待ちください。");
            return;
        }
        session.enqueuePendingStarter(initiator.getUniqueId());
        initiator.sendMessage("§eレイドランを生成中です…完了後に自動で開始します (runId=" + runId + ")。");

        worldService.startRunBuild(
                requestedSeed,
                (seed, generationId) -> session.updateStartingGeneration(seed, generationId));
    }

    public void joinRun(Player player) {
        if (shuttingDown || player == null) {
            return;
        }
        RaidRunState st = session.state();
        if (st == RaidRunState.STARTING) {
            session.enqueuePendingStarter(player.getUniqueId());
            player.sendMessage("§eレイドランを生成中です…完了後に自動で参加します。");
            return;
        }
        if (st != RaidRunState.ACTIVE) {
            player.sendMessage("§e進行中のレイドランはありません。/raid start で開始してください。");
            return;
        }
        UUID uuid = player.getUniqueId();
        if (session.hasParticipated(uuid)) {
            RaidParticipantState prev = session.participantState(uuid);
            if (prev == RaidParticipantState.ACTIVE && worldService.isInRaid(player)) {
                player.sendMessage("§e既にレイドランに参加中です。");
            } else {
                player.sendMessage("§eこのレイドランにはすでに精算済みのため再参加できません。");
            }
            return;
        }
        if (enterActiveRun(player)) {
            long rem = session.remainingSeconds();
            player.sendMessage(
                    "§aレイドランに参加しました！runId="
                            + session.runId()
                            + " 残り時間: "
                            + formatDuration(rem));
        } else {
            player.sendMessage("§cレイドへの移動に失敗しました。");
        }
    }

    public void endRunByAdmin(CommandSender sender) {
        RaidRunState st = session.state();
        if (st == RaidRunState.IDLE || st == RaidRunState.ENDED) {
            if (sender != null) {
                sender.sendMessage("§e進行中のレイドランはありません。");
            }
            return;
        }
        if (st == RaidRunState.FINISHING) {
            if (sender != null) {
                sender.sendMessage("§eレイド終了処理中です。");
            }
            return;
        }
        if (sender != null) {
            sender.sendMessage("§eレイドランを管理者操作で終了します (時間切れ精算) ...");
        }
        endRunTimeout();
    }

    public boolean handleLeave(Player player) {
        if (player == null) {
            return false;
        }
        UUID uuid = player.getUniqueId();
        if (session.state() == RaidRunState.STARTING && session.removePendingStarter(uuid)) {
            worldService.cancelWaiting(uuid);
            player.sendMessage("§aレイド開始の待機をキャンセルしました。");
            return true;
        }
        String runId = session.runId();
        if (runId == null || !session.tryBeginSettlement(uuid, runId)) {
            return false;
        }
        if (session.activeParticipants().isEmpty()) {
            stopMobDrops();
        }
        try {
            extractionTracker.reset(uuid);
            removeBossBar(uuid);
            RaidBagSoftDep.closeOpenBagOnEntry(player);

            CapturedSlots captured = captureSlots(player, runId, false);
            List<StoredPendingItem> pendingItems = new ArrayList<>();
            RaidSettlementPlanner.StripPlan plan =
                    RaidSettlementPlanner.planStrip(
                            "leave",
                            captured.inputs(),
                            (type, slotKey, stackKey, amount, sourceSlot) ->
                                    deliverAndCaptureOutcome(
                                            uuid,
                                            runId,
                                            type,
                                            slotKey,
                                            captured.originals().get(sourceSlot),
                                            amount,
                                            false,
                                            pendingItems));

            Location back = worldService.consumeReturnOrDefault(uuid);
            // Write-Ahead: persist return + non-DELIVERED items BEFORE clearing transient slots
            boolean saved = mergeAndPersistPendingRecovery(uuid, back, runId, pendingItems);
            boolean safeToClearTransient = pendingItems.isEmpty() || saved;
            if (applyStripPlanWithWriteAhead(
                    player, captured, plan, safeToClearTransient, "leave", runId)) {
                player.closeInventory();
            }

            recoverGroundSelfDrops(null, uuid, runId, back, true);
            attemptReturnAndReconcile(player, back);

            player.sendMessage(
                    "§eレイドから途中離脱しました。未抽出の戦利品 "
                            + plan.lostLootUnits()
                            + " 個は破棄されました（自前装備は保護されました）。");
            plugin.getLogger()
                    .info(
                            "Raid P4 leave player="
                                    + player.getName()
                                    + " runId="
                                    + runId
                                    + " lostItems="
                                    + plan.lostLootUnits());
        } finally {
            session.completeSettlement(uuid, runId, RaidParticipantState.LEFT);
            finishRunIfEmpty();
        }
        return true;
    }

    public boolean onRunBuildReady(
            long generationId, World world, long seed, RaidBuildPlan plan) {
        if (shuttingDown
                || session.state() != RaidRunState.STARTING
                || session.generationId() != generationId) {
            return false;
        }
        List<UUID> starters = session.drainPendingStarters();
        stopMobDrops();
        purgeWorldOwnedEntities(world, false);
        int durationSec = config.runDurationSeconds();
        if (!session.activate(System.nanoTime(), durationSec)) {
            return false;
        }
        extractionTracker.clear();

        int extractCount = plan == null ? 0 : plan.extractPoints().size();
        int spawnedMobs = 0;
        RaidMobService mobs = this.mobService;
        if (mobs != null
                && config.mobsEnabled()
                && plan != null
                && plan.layout().floorCount() >= 2) {
            spawnedMobs =
                    mobs.spawnPlannedMobs(world, plan.layout(), plan, session.runId(), true);
        }
        plugin.getLogger()
                .info(
                        "Raid P4 run started runId="
                                + session.runId()
                                + " seed="
                                + seed
                                + " durationSec="
                                + durationSec
                                + " extracts="
                                + extractCount
                                + " mobs="
                                + spawnedMobs);

        int entered = 0;
        for (UUID uuid : starters) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                if (enterActiveRun(player, world)) {
                    entered++;
                    player.sendMessage(
                            "§aレイドラン開始！runId="
                                    + session.runId()
                                    + " seed="
                                    + seed
                                    + " 制限時間: "
                                    + formatDuration(durationSec)
                                    + " 抽出ポイント: "
                                    + extractCount
                                    + "箇所");
                } else {
                    player.sendMessage("§cレイドへの移動に失敗しました。");
                }
            }
        }

        if (entered == 0) {
            stopTickTask();
            stopMobDrops();
            RaidRunSession.FinishingSnapshot finishing = session.tryBeginFinishing();
            purgeAfterSettlement(world, finishing != null ? finishing.runId() : null);
            session.finishToIdle();
            return true;
        }

        startTickTask();
        return true;
    }

    public void onRunBuildFailed(long generationId, Throwable cause) {
        if (session.state() != RaidRunState.STARTING) {
            return;
        }
        if (generationId >= 0 && session.generationId() != generationId) {
            return;
        }
        stopMobDrops();
        RaidRunSession.FinishingSnapshot snap = session.tryBeginFinishing();
        purgeWorldOwnedEntities(null, false);
        session.finishToIdle();
        if (snap != null) {
            for (UUID uuid : snap.pendingStarters()) {
                worldService.cancelWaiting(uuid);
                Player player = Bukkit.getPlayer(uuid);
                if (player != null && player.isOnline()) {
                    player.sendMessage("§cレイドランの生成に失敗しました。");
                }
            }
        }
    }

    /**
     * Synchronously settles a cancelled raid death (PlayerDeathEvent LOW): persists any
     * non-DELIVERED self-owned overflow BEFORE clearing cursor/crafting slots, strips
     * raid_loot, resets status, and schedules next-tick return teleport + reconciliation.
     */
    public void settleDeath(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        String runId = session.runId();
        boolean claimed = runId != null && session.tryBeginSettlement(uuid, runId);
        boolean inRaid = worldService.isInRaid(player);
        if (!claimed && !inRaid) {
            return;
        }
        if (claimed && session.activeParticipants().isEmpty()) {
            stopMobDrops();
        }
        String effectiveRunId =
                (runId != null && !runId.isBlank())
                        ? runId
                        : "test-"
                                + runSeq.incrementAndGet()
                                + "-"
                                + Long.toHexString(System.currentTimeMillis());

        try {
            extractionTracker.reset(uuid);
            removeBossBar(uuid);
            RaidBagSoftDep.closeOpenBagOnEntry(player);

            CapturedSlots captured = captureSlots(player, runId, false);
            List<StoredPendingItem> pendingItems = new ArrayList<>();
            RaidSettlementPlanner.StripPlan plan =
                    RaidSettlementPlanner.planStrip(
                            "death",
                            captured.inputs(),
                            (type, slotKey, stackKey, amount, sourceSlot) ->
                                    deliverAndCaptureOutcome(
                                            uuid,
                                            effectiveRunId,
                                            type,
                                            slotKey,
                                            captured.originals().get(sourceSlot),
                                            amount,
                                            false,
                                            pendingItems));

            Location back = worldService.consumeReturnOrDefault(uuid);
            // Write-Ahead BEFORE clearing transient slots and closing inventory
            boolean saved =
                    mergeAndPersistPendingRecovery(uuid, back, effectiveRunId, pendingItems);
            boolean safeToClearTransient = pendingItems.isEmpty() || saved;
            if (applyStripPlanWithWriteAhead(
                    player,
                    captured,
                    plan,
                    safeToClearTransient,
                    "death",
                    effectiveRunId)) {
                player.closeInventory();
            }
            resetStatusAfterCancelledDeath(player);
            recoverGroundSelfDrops(
                    null, uuid, (runId != null && !runId.isBlank()) ? runId : null, back, true);

            scheduleReturnTeleport(uuid, back);

            if (claimed) {
                player.sendMessage(
                        "§cレイド内で死亡しました。戦利品 "
                                + plan.lostLootUnits()
                                + " 個をロストしました（自前装備・経験値は保護されました）。");
                plugin.getLogger()
                        .info(
                                "Raid P4 death player="
                                        + player.getName()
                                        + " runId="
                                        + runId
                                        + " lostItems="
                                        + plan.lostLootUnits());
            }
        } finally {
            if (claimed) {
                session.completeSettlement(uuid, runId, RaidParticipantState.DEAD);
                finishRunIfEmpty();
            }
        }
    }

    public Location handlePlayerRespawn(Player player, Location currentRespawnLocation) {
        if (player == null) {
            return null;
        }
        UUID uuid = player.getUniqueId();
        if (!session.isParticipant(uuid)) {
            stripNonParticipantOnRecovery(player);
        }
        StoredRecoveryEntry recovery = pendingRecoveries.get(uuid);
        boolean respawnInRaid =
                currentRespawnLocation != null
                        && worldService.isRaidWorld(currentRespawnLocation.getWorld());
        if (recovery == null && !respawnInRaid) {
            return null;
        }
        Location back = resolveSafeReturnLocation(uuid, recovery);
        if (recovery != null) {
            scheduleOverworldReconcile(uuid, back);
        }
        return back;
    }

    public void onPlayerQuit(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        session.removePendingStarter(uuid);
        extractionTracker.reset(uuid);
        removeBossBar(uuid);
        RaidBagSoftDep.closeOpenBagOnEntry(player);

        String runId = session.runId();
        if (runId != null && session.tryBeginSettlement(uuid, runId)) {
            if (session.activeParticipants().isEmpty()) {
                stopMobDrops();
            }
            try {
                CapturedSlots captured = captureSlots(player, runId, false);
                List<StoredPendingItem> pendingItems = new ArrayList<>();
                RaidSettlementPlanner.StripPlan plan =
                        RaidSettlementPlanner.planStrip(
                                "quit",
                                captured.inputs(),
                                (type, slotKey, stackKey, amount, sourceSlot) ->
                                        deliverAndCaptureOutcome(
                                                uuid,
                                                runId,
                                                type,
                                                slotKey,
                                                captured.originals().get(sourceSlot),
                                                amount,
                                                false,
                                                pendingItems));

                Location back = worldService.consumeReturnOrDefault(uuid);
                // Write-Ahead BEFORE clearing transient slots
                boolean saved = mergeAndPersistPendingRecovery(uuid, back, runId, pendingItems);
                boolean safeToClearTransient = pendingItems.isEmpty() || saved;
                if (applyStripPlanWithWriteAhead(
                        player, captured, plan, safeToClearTransient, "quit", runId)) {
                    player.closeInventory();
                }
                // On disconnect, persist ground self-drops through mailbox/recovery store (never rely on in-flight quit inventory save).
                recoverGroundSelfDrops(null, uuid, runId, back, false);

                plugin.getLogger()
                        .info(
                                "Raid P4 quit player="
                                        + player.getName()
                                        + " runId="
                                        + runId
                                        + " lostItems="
                                        + plan.lostLootUnits());
            } finally {
                session.completeSettlement(uuid, runId, RaidParticipantState.QUIT);
                finishRunIfEmpty();
            }
            return;
        }

        if (worldService.isInRaid(player)) {
            boolean safeToClose = stripNonParticipantOnRecovery(player);
            if (safeToClose) {
                player.closeInventory();
            }
            Location back = null;
            if (!pendingRecoveries.containsKey(uuid)) {
                back = worldService.consumeReturnOrDefault(uuid);
                mergeAndPersistPendingRecovery(uuid, back, runId, List.of());
            }
            recoverGroundSelfDrops(null, uuid, runId, back, false);
        }
    }

    public void onPlayerJoin(Player player) {
        if (player == null || !plugin.isEnabled()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        Bukkit.getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            Player online = Bukkit.getPlayer(uuid);
                            if (online == null
                                    || !online.isOnline()
                                    || (worldService.isPlacing() && worldService.isInRaid(online))) {
                                return;
                            }
                            if (!session.isParticipant(uuid)) {
                                stripNonParticipantOnRecovery(online);
                            }
                            StoredRecoveryEntry recovery = pendingRecoveries.get(uuid);
                            if (recovery != null) {
                                Location back = resolveSafeReturnLocation(uuid, recovery);
                                boolean inSafeWorld = !worldService.isInRaid(online);
                                if (!inSafeWorld) {
                                    inSafeWorld =
                                            worldService.teleportPlayer(online, back)
                                                    && !worldService.isInRaid(online);
                                    if (inSafeWorld) {
                                        online.sendMessage("§e前回のレイドから安全位置へ帰還しました。");
                                    }
                                }
                                if (inSafeWorld) {
                                    reconcilePendingRecovery(online, back);
                                }
                                return;
                            }
                            if (worldService.isInRaid(online) && !session.isParticipant(uuid)) {
                                Location back = worldService.consumeReturnOrDefault(uuid);
                                if (worldService.teleportPlayer(online, back)
                                        && !worldService.isInRaid(online)) {
                                    online.sendMessage("§e前回のレイドから安全位置へ帰還しました。");
                                }
                            }
                        });
    }

    public void shutdown() {
        shuttingDown = true;
        stopMobDrops();
        stopTickTask();
        clearAllBossBars();

        RaidRunSession.FinishingSnapshot finishing = session.tryBeginFinishing();
        if (finishing != null) {
            for (UUID starter : finishing.pendingStarters()) {
                try {
                    worldService.cancelWaiting(starter);
                } catch (Throwable ex) {
                    plugin.getLogger()
                            .log(Level.WARNING, "Failed cancelling starter " + starter, ex);
                }
            }
            for (UUID uuid : finishing.activeParticipants()) {
                if (!session.tryBeginSettlement(uuid, finishing.runId())) {
                    continue;
                }
                try {
                    Player online = Bukkit.getPlayer(uuid);
                    if (online != null && online.isOnline()) {
                        RaidBagSoftDep.closeOpenBagOnEntry(online);
                        CapturedSlots captured = captureSlots(online, finishing.runId(), false);
                        List<StoredPendingItem> pendingItems = new ArrayList<>();
                        RaidSettlementPlanner.StripPlan plan =
                                RaidSettlementPlanner.planStrip(
                                        "shutdown",
                                        captured.inputs(),
                                        (type, slotKey, stackKey, amount, sourceSlot) ->
                                                deliverAndCaptureOutcome(
                                                        uuid,
                                                        finishing.runId(),
                                                        type,
                                                        slotKey,
                                                        captured.originals().get(sourceSlot),
                                                        amount,
                                                        false,
                                                        pendingItems));
                        Location back = worldService.consumeReturnOrDefault(uuid);
                        boolean saved =
                                mergeAndPersistPendingRecovery(
                                        uuid, back, finishing.runId(), pendingItems);
                        boolean safeToClearTransient = pendingItems.isEmpty() || saved;
                        if (applyStripPlanWithWriteAhead(
                                online,
                                captured,
                                plan,
                                safeToClearTransient,
                                "shutdown",
                                finishing.runId())) {
                            online.closeInventory();
                        }

                        recoverGroundSelfDrops(null, uuid, finishing.runId(), back, true);
                        if (worldService.teleportPlayer(online, back)
                                && !worldService.isInRaid(online)) {
                            reconcilePendingRecovery(online, back);
                        }
                        online.sendMessage("§eサーバー停止のためレイドを安全終了し、元の位置へ戻しました。");
                    } else {
                        recoverGroundSelfDrops(null, uuid, finishing.runId(), null, false);
                    }
                } catch (Throwable ex) {
                    plugin.getLogger()
                            .log(
                                    Level.WARNING,
                                    "Error settling participant on disable: " + uuid,
                                    ex);
                } finally {
                    session.completeSettlement(uuid, finishing.runId(), RaidParticipantState.QUIT);
                }
            }
        }
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!worldService.isInRaid(online)) {
                continue;
            }
            UUID uuid = online.getUniqueId();
            StoredRecoveryEntry entry = pendingRecoveries.get(uuid);
            if (entry != null) {
                try {
                    Location back = resolveSafeReturnLocation(uuid, entry);
                    if (worldService.teleportPlayer(online, back)
                            && !worldService.isInRaid(online)) {
                        reconcilePendingRecovery(online, back);
                    }
                } catch (Throwable ex) {
                    plugin.getLogger()
                            .log(
                                    Level.WARNING,
                                    "Error returning pending recovery player on disable: " + uuid,
                                    ex);
                }
            }
        }
        purgeAfterSettlement(null, finishing != null ? finishing.runId() : null);
        if (!persistRecoveries()) {
            plugin.getLogger().severe("Failed persisting pending-recoveries.yml during shutdown");
        }
        if (finishing != null) {
            session.finishToIdle();
        }
        extractionTracker.clear();
    }

    private boolean enterActiveRun(Player player) {
        return enterActiveRun(player, worldService.ensureWorld());
    }

    private boolean enterActiveRun(Player player, World world) {
        UUID uuid = player.getUniqueId();
        if (session.hasParticipated(uuid)) {
            return false;
        }
        RaidBagSoftDep.closeOpenBagOnEntry(player);
        player.closeInventory();
        if (!worldService.teleportToEntranceForRun(player, world)) {
            return false;
        }
        if (!session.addParticipant(uuid)) {
            worldService.teleportBackToReturn(player);
            return false;
        }
        extractionTracker.reset(uuid);
        showOrUpdateBossBar(player, session.remainingSeconds());
        return true;
    }

    private void startTickTask() {
        stopTickTask();
        tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickRun, 10L, 10L);
    }

    private void stopTickTask() {
        BukkitTask existing = tickTask;
        tickTask = null;
        if (existing != null) {
            existing.cancel();
        }
    }

    private void tickRun() {
        if (shuttingDown || !session.isActive()) {
            stopTickTask();
            return;
        }
        long nowNanos = System.nanoTime();
        if (session.isExpired(nowNanos)) {
            endRunTimeout();
            return;
        }
        long remaining = session.remainingSeconds(nowNanos);
        List<RaidExtractPoint> points = worldService.extractPoints();

        for (UUID uuid : session.activeParticipants()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !player.isOnline()) {
                extractionTracker.reset(uuid);
                continue;
            }
            showOrUpdateBossBar(player, remaining);
            if (player.isDead() || !worldService.isInRaid(player)) {
                extractionTracker.reset(uuid);
                continue;
            }
            Location loc = player.getLocation();
            int floor = worldService.floorAtX(loc.getX());
            RaidExtractionTracker.Update update =
                    extractionTracker.update(
                            uuid, floor, loc.getX(), loc.getY(), loc.getZ(), nowNanos, points);
            switch (update.status()) {
                case IN_PROGRESS ->
                        player.sendActionBar(
                                Component.text(
                                        "抽出中… 残り " + update.remainingSeconds() + " 秒",
                                        NamedTextColor.GREEN));
                case INTERRUPTED ->
                        player.sendActionBar(
                                Component.text("抽出エリアから離れたため中断しました", NamedTextColor.YELLOW));
                case COMPLETED -> settleExtract(player, update.point());
                case IDLE -> {
                    // Outside extraction zone
                }
            }
        }
    }

    void settleExtract(Player player, RaidExtractPoint point) {
        UUID uuid = player.getUniqueId();
        if (!player.isOnline() || player.isDead() || !worldService.isInRaid(player)) {
            extractionTracker.reset(uuid);
            return;
        }
        String runId = session.runId();
        if (runId == null || !session.tryBeginSettlement(uuid, runId)) {
            return;
        }
        boolean committed = false;
        try {
            long remainingSec = session.remainingSeconds();
            CapturedSlots captured = captureSlots(player, runId, true);
            Map<Integer, RaidSettlementPlanner.SlotInput> inputsBySlot = new HashMap<>();
            for (RaidSettlementPlanner.SlotInput input : captured.inputs()) {
                inputsBySlot.put(input.slotIndex(), input);
            }
            List<StoredPendingItem> overworldPending = new ArrayList<>();
            List<RaidSettlementPlanner.SlotMutation> mailedRollbackClears = new ArrayList<>();
            boolean[] sawUnknown = new boolean[1];
            RaidSettlementPlanner.ExtractPlan plan =
                    RaidSettlementPlanner.planExtract(
                            captured.inputs(),
                            (type, slotKey, stackKey, amount, sourceSlot) -> {
                                String seqKey = runId + ":" + uuid + ":" + type + ":" + slotKey;
                                int deliveredSoFar = deliveredExtractSlotSeq.getOrDefault(seqKey, 0);
                                String effectiveSlotKey =
                                        effectiveExtractSlotKey(slotKey, deliveredSoFar);
                                boolean isOverworld = !"extract".equals(type) || slotKey.startsWith("ow_");
                                ItemStack orig = captured.originals().get(sourceSlot);
                                boolean delivered;
                                if (isOverworld) {
                                    delivered =
                                            deliverAndCaptureOutcome(
                                                    uuid,
                                                    runId,
                                                    type,
                                                    effectiveSlotKey,
                                                    orig,
                                                    amount,
                                                    false,
                                                    overworldPending);
                                } else {
                                    DeliveryOutcome outcome =
                                            deliverCloneDetailed(
                                                    uuid,
                                                    runId,
                                                    type,
                                                    effectiveSlotKey,
                                                    orig,
                                                    amount,
                                                    true);
                                    if (outcome == DeliveryOutcome.OUTCOME_UNKNOWN) {
                                        sawUnknown[0] = true;
                                    }
                                    delivered = outcome == DeliveryOutcome.DELIVERED;
                                }
                                if (delivered) {
                                    deliveredExtractSlotSeq.put(seqKey, deliveredSoFar + 1);
                                    RaidSettlementPlanner.SlotInput srcInput =
                                            inputsBySlot.get(sourceSlot);
                                    if (srcInput != null && orig != null) {
                                        int remaining = Math.max(0, orig.getAmount() - amount);
                                        mailedRollbackClears.add(
                                                new RaidSettlementPlanner.SlotMutation(
                                                        sourceSlot,
                                                        srcInput.slotKey(),
                                                        srcInput.area(),
                                                        remaining,
                                                        false));
                                    }
                                }
                                return delivered;
                            });
            if (plan.rollbackToActive()) {
                applySlotMutations(player, captured.originals(), plan.transientUpdates());
                session.rollbackSettlingToActive(uuid, runId);
                extractionTracker.reset(uuid);
                player.sendMessage(
                        sawUnknown[0]
                                ? "§e郵便送信結果の確認待ちのため抽出を保留しました。少し待ってから再試行してください。"
                                : "§c郵便配送に失敗したため抽出を保留しました。空き枠を作って再試行してください。");
                return;
            }

            Location back = worldService.peekReturnOrDefault(uuid);
            // Write-Ahead for any self-owned transient overflow before clearing transient slots
            if (!overworldPending.isEmpty()
                    && !mergeAndPersistPendingRecovery(uuid, back, runId, overworldPending)) {
                // Deduct any overflow items already DELIVERED to mailbox so rolling back to ACTIVE
                // cannot leave delivered copies in the player's raid slots (BUG-010).
                if (!mailedRollbackClears.isEmpty()) {
                    applySlotMutations(player, captured.originals(), mailedRollbackClears);
                }
                plugin.getLogger()
                        .severe(
                                "Write-Ahead persistence failed during extract for player="
                                        + player.getName()
                                        + " runId="
                                        + runId
                                        + "; rolling back to ACTIVE after deducting mailed slots");
                session.rollbackSettlingToActive(uuid, runId);
                extractionTracker.reset(uuid);
                player.sendMessage("§c保護データの保存に失敗したため抽出を保留しました。少し待ってから再試行してください。");
                return;
            }
            if (overworldPending.isEmpty()) {
                mergeAndPersistPendingRecovery(uuid, back, runId, overworldPending);
            }
            worldService.consumeReturnOrDefault(uuid);

            committed = true;
            if (session.activeParticipants().isEmpty()) {
                stopMobDrops();
            }
            extractionTracker.reset(uuid);
            removeBossBar(uuid);
            RaidBagSoftDep.closeOpenBagOnEntry(player);

            applySlotMutations(player, captured.originals(), plan.nonTransientMutations());
            applyTransientMovesToStorage(player, captured.originals(), plan.transientToStorage());
            applySlotMutations(player, captured.originals(), plan.transientUpdates());
            player.closeInventory();

            recoverGroundSelfDrops(null, uuid, runId, back, true);
            attemptReturnAndReconcile(player, back);

            if (plan.mailedLootUnits() > 0 || plan.mailedOverworldUnits() > 0) {
                player.sendMessage("§aインベントリ満杯のため溢れ分を郵便へ送りました: /fugu claim");
            }
            player.sendMessage(
                    "§a抽出成功！（"
                            + point.id()
                            + "）戦利品 "
                            + plan.lootUnits()
                            + " 個を持ち帰りました！");
            plugin.getLogger()
                    .info(
                            "Raid P4 extract player="
                                    + player.getName()
                                    + " runId="
                                    + runId
                                    + " point="
                                    + point.id()
                                    + " lootItems="
                                    + plan.lootUnits()
                                    + " remainingSec="
                                    + remainingSec);
        } finally {
            if (committed) {
                session.completeSettlement(uuid, runId, RaidParticipantState.EXTRACTED);
                finishRunIfEmpty();
            } else if (session.participantState(uuid) == RaidParticipantState.SETTLING) {
                session.rollbackSettlingToActive(uuid, runId);
            }
        }
    }

    private void endRunTimeout() {
        RaidRunSession.FinishingSnapshot finishing = session.tryBeginFinishing();
        if (finishing == null) {
            return;
        }
        stopMobDrops();
        stopTickTask();
        extractionTracker.clear();

        for (UUID starter : finishing.pendingStarters()) {
            worldService.cancelWaiting(starter);
            Player p = Bukkit.getPlayer(starter);
            if (p != null && p.isOnline()) {
                p.sendMessage("§eレイド開始がキャンセルされました。");
            }
        }

        double keepRatio = config.timeoutKeepRatio();
        for (UUID uuid : finishing.activeParticipants()) {
            if (!session.tryBeginSettlement(uuid, finishing.runId())) {
                continue;
            }
            try {
                removeBossBar(uuid);
                Player player = Bukkit.getPlayer(uuid);
                if (player == null || !player.isOnline()) {
                    continue;
                }
                RaidBagSoftDep.closeOpenBagOnEntry(player);
                settleTimeoutForPlayer(player, finishing.runId(), keepRatio);
            } catch (Throwable ex) {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "Error settling timeout for participant: " + uuid,
                                ex);
            } finally {
                session.completeSettlement(
                        uuid, finishing.runId(), RaidParticipantState.TIMED_OUT);
            }
        }

        clearAllBossBars();
        purgeAfterSettlement(null, finishing.runId());
        session.finishToIdle();
    }

    private void settleTimeoutForPlayer(Player player, String runId, double keepRatio) {
        UUID uuid = player.getUniqueId();
        CapturedSlots captured = captureSlots(player, runId, true);
        List<StoredPendingItem> pendingItems = new ArrayList<>();
        RaidSettlementPlanner.TimeoutPlan plan =
                RaidSettlementPlanner.planTimeout(
                        captured.inputs(),
                        keepRatio,
                        timeoutRandom,
                        (type, slotKey, stackKey, amount, sourceSlot) -> {
                            boolean isOverworld = slotKey.startsWith("ow_");
                            return deliverAndCaptureOutcome(
                                    uuid,
                                    runId,
                                    type,
                                    slotKey,
                                    captured.originals().get(sourceSlot),
                                    amount,
                                    !isOverworld,
                                    pendingItems);
                        });

        Location back = worldService.consumeReturnOrDefault(uuid);
        // Write-Ahead: persist approved kept overflow + self overflow BEFORE clearing transient slots
        boolean saved = mergeAndPersistPendingRecovery(uuid, back, runId, pendingItems);
        boolean safeToClearTransient = pendingItems.isEmpty() || saved;
        if (applyTimeoutPlanWithWriteAhead(player, captured, plan, safeToClearTransient, runId)) {
            player.closeInventory();
        }

        recoverGroundSelfDrops(null, uuid, runId, back, true);
        attemptReturnAndReconcile(player, back);

        if (plan.mailedLootUnits() > 0 || plan.mailedOverworldUnits() > 0) {
            player.sendMessage("§aインベントリ満杯のため戦利品を郵便へ送りました: /fugu claim");
        }
        player.sendMessage(
                "§e時間切れ！戦利品の半分（"
                        + plan.keptLootUnits()
                        + "/"
                        + plan.totalLootUnits()
                        + " 個）を持ち帰りました（残り "
                        + plan.lostLootUnits()
                        + " 個はロスト）。");
        plugin.getLogger()
                .info(
                        "Raid P4 timeout player="
                                + player.getName()
                                + " runId="
                                + runId
                                + " keptItems="
                                + plan.keptLootUnits()
                                + " lostItems="
                                + plan.lostLootUnits());
    }

    private record CapturedSlots(
            List<RaidSettlementPlanner.SlotInput> inputs, Map<Integer, ItemStack> originals) {}

    private CapturedSlots captureSlots(Player player, String runId, boolean mergeLootAsUntagged) {
        List<RaidSettlementPlanner.SlotInput> inputs = new ArrayList<>();
        Map<Integer, ItemStack> originals = new HashMap<>();
        List<ItemStack> prototypes = new ArrayList<>();
        List<RaidSettlementPlanner.ItemKind> prototypeKinds = new ArrayList<>();

        ItemStack[] slots = RaidInventorySlots.snapshot42(player);
        for (int i = 0; i < RaidInventorySlots.TOTAL_SLOTS; i++) {
            RaidSettlementPlanner.SlotArea area =
                    i < RaidInventorySlots.STORAGE_COUNT
                            ? RaidSettlementPlanner.SlotArea.STORAGE
                            : (i == RaidInventorySlots.CURSOR_SLOT
                                    ? RaidSettlementPlanner.SlotArea.CURSOR
                                    : RaidSettlementPlanner.SlotArea.EQUIPMENT);
            addCapturedSlot(
                    i,
                    "slot" + i,
                    area,
                    slots[i],
                    runId,
                    mergeLootAsUntagged,
                    inputs,
                    originals,
                    prototypes,
                    prototypeKinds);
        }

        Inventory top = player.getOpenInventory().getTopInventory();
        if (top.getType() == InventoryType.CRAFTING
                || top.getType() == InventoryType.WORKBENCH) {
            for (int i = 1; i < top.getSize(); i++) {
                addCapturedSlot(
                        CRAFTING_SLOT_OFFSET - i,
                        "craft" + i,
                        RaidSettlementPlanner.SlotArea.CRAFTING,
                        top.getItem(i),
                        runId,
                        mergeLootAsUntagged,
                        inputs,
                        originals,
                        prototypes,
                        prototypeKinds);
            }
        }
        return new CapturedSlots(inputs, originals);
    }

    private static void addCapturedSlot(
            int slotIndex,
            String slotKey,
            RaidSettlementPlanner.SlotArea area,
            ItemStack stack,
            String runId,
            boolean mergeLootAsUntagged,
            List<RaidSettlementPlanner.SlotInput> inputs,
            Map<Integer, ItemStack> originals,
            List<ItemStack> prototypes,
            List<RaidSettlementPlanner.ItemKind> prototypeKinds) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            inputs.add(
                    new RaidSettlementPlanner.SlotInput(
                            slotIndex,
                            slotKey,
                            area,
                            RaidSettlementPlanner.ItemKind.EMPTY,
                            "empty",
                            64,
                            0));
            return;
        }
        ItemStack cloned = stack.clone();
        originals.put(slotIndex, cloned);

        RaidSettlementPlanner.ItemKind kind;
        if (RaidLootTag.isCurrentRunLoot(cloned, runId)) {
            kind = RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT;
        } else if (RaidLootTag.isRaidLoot(cloned)) {
            kind = RaidSettlementPlanner.ItemKind.FOREIGN_OR_ORPHAN_LOOT;
        } else {
            kind = RaidSettlementPlanner.ItemKind.SELF_OWNED;
        }

        ItemStack matchProbe = cloned.clone();
        RaidSettlementPlanner.ItemKind matchKind = kind;
        if (mergeLootAsUntagged && kind == RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT) {
            RaidLootSettlement.clearSettledLoot(matchProbe);
            matchKind = RaidSettlementPlanner.ItemKind.SELF_OWNED;
        }
        String stackKey = resolveStackKey(matchProbe, matchKind, prototypes, prototypeKinds);
        int maxStack = Math.max(1, cloned.getMaxStackSize());
        inputs.add(
                new RaidSettlementPlanner.SlotInput(
                        slotIndex, slotKey, area, kind, stackKey, maxStack, cloned.getAmount()));
    }

    private static String resolveStackKey(
            ItemStack probe,
            RaidSettlementPlanner.ItemKind kind,
            List<ItemStack> prototypes,
            List<RaidSettlementPlanner.ItemKind> prototypeKinds) {
        for (int i = 0; i < prototypes.size(); i++) {
            if (prototypeKinds.get(i) == kind && prototypes.get(i).isSimilar(probe)) {
                return "k" + i;
            }
        }
        int index = prototypes.size();
        prototypes.add(probe);
        prototypeKinds.add(kind);
        return "k" + index;
    }

    static String effectiveExtractSlotKey(String slotKey, int deliveredSoFar) {
        return deliveredSoFar <= 0 ? slotKey : slotKey + "_r" + deliveredSoFar;
    }

    private DeliveryOutcome deliverCloneDetailed(
            UUID playerId,
            String runId,
            String settlementType,
            String slotKey,
            ItemStack original,
            int amount,
            boolean clearTag) {
        if (original == null || original.getType().isAir() || amount <= 0) {
            return DeliveryOutcome.EXPLICIT_REJECTED;
        }
        ItemStack copy = RaidLootSettlement.prepareSettledStack(original, amount, clearTag);
        if (copy == null) {
            return DeliveryOutcome.EXPLICIT_REJECTED;
        }
        return mailboxFallback.deliverOverflowDetailed(
                playerId, runId, settlementType, slotKey, copy);
    }

    private boolean deliverAndCaptureOutcome(
            UUID playerId,
            String runId,
            String settlementType,
            String slotKey,
            ItemStack original,
            int amount,
            boolean clearTag,
            List<StoredPendingItem> capturedNonDelivered) {
        if (original == null || original.getType().isAir() || amount <= 0) {
            return false;
        }
        ItemStack copy = RaidLootSettlement.prepareSettledStack(original, amount, clearTag);
        if (copy == null) {
            return false;
        }
        String idempotencyKey =
                RaidMailboxFallback.buildIdempotencyKey(runId, playerId, settlementType, slotKey);
        String itemB64;
        try {
            itemB64 = Base64.getEncoder().encodeToString(copy.serializeAsBytes());
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "Failed serializing item for pending recovery key=" + idempotencyKey,
                            ex);
            return false;
        }
        int count = Math.max(1, copy.getAmount());
        DeliveryOutcome outcome =
                mailboxFallback.deliverByKey(playerId, idempotencyKey, itemB64, count);
        if (outcome == DeliveryOutcome.DELIVERED) {
            return true;
        }
        boolean unknown = outcome == DeliveryOutcome.OUTCOME_UNKNOWN;
        boolean isOverworld = !clearTag;
        capturedNonDelivered.add(
                new StoredPendingItem(idempotencyKey, itemB64, count, unknown, isOverworld, 0));
        return false;
    }

    private static void applyStripPlan(
            Player player,
            Map<Integer, ItemStack> originals,
            RaidSettlementPlanner.StripPlan plan) {
        applySlotMutations(player, originals, plan.lootDeletions());
        applyTransientMovesToStorage(player, originals, plan.selfToStorage());
        applySlotMutations(player, originals, plan.transientClears());
    }

    private static void applySlotMutations(
            Player player,
            Map<Integer, ItemStack> originals,
            List<RaidSettlementPlanner.SlotMutation> mutations) {
        if (mutations == null || mutations.isEmpty()) {
            return;
        }
        Inventory top = player.getOpenInventory().getTopInventory();
        for (RaidSettlementPlanner.SlotMutation mutation : mutations) {
            int idx = mutation.slotIndex();
            ItemStack next = null;
            if (mutation.newAmount() > 0) {
                ItemStack orig = originals.get(idx);
                if (orig != null && !orig.getType().isAir()) {
                    next = orig.clone();
                    next.setAmount(mutation.newAmount());
                    if (mutation.clearTag()) {
                        RaidLootSettlement.clearSettledLoot(next);
                    }
                }
            }
            if (mutation.area() == RaidSettlementPlanner.SlotArea.CRAFTING) {
                int craftSlot = CRAFTING_SLOT_OFFSET - idx;
                if (craftSlot >= 1 && craftSlot < top.getSize()) {
                    top.setItem(craftSlot, next);
                }
            } else {
                RaidInventorySlots.set(player, idx, next);
            }
        }
    }

    private static void applyTransientMovesToStorage(
            Player player,
            Map<Integer, ItemStack> originals,
            List<RaidSettlementPlanner.TransientMoveToStorage> moves) {
        if (moves == null || moves.isEmpty()) {
            return;
        }
        for (RaidSettlementPlanner.TransientMoveToStorage move : moves) {
            ItemStack orig = originals.get(move.sourceSlotIndex());
            if (orig == null || orig.getType().isAir() || move.amountToStore() <= 0) {
                continue;
            }
            ItemStack copy = orig.clone();
            copy.setAmount(move.amountToStore());
            if (move.untag()) {
                RaidLootSettlement.clearSettledLoot(copy);
            }
            player.getInventory().addItem(copy);
        }
    }

    private boolean applyStripPlanWithWriteAhead(
            Player player,
            CapturedSlots captured,
            RaidSettlementPlanner.StripPlan plan,
            boolean safeToClearTransient,
            String contextLabel,
            String runId) {
        if (safeToClearTransient) {
            applyStripPlan(player, captured.originals(), plan);
            return true;
        }
        plugin.getLogger()
                .severe(
                        "Write-Ahead persistence failed during "
                                + contextLabel
                                + " for player="
                                + player.getName()
                                + " runId="
                                + runId
                                + "; preserving unpersisted cursor/crafting slots and suppressing closeInventory()");
        Set<Integer> unpersistedSlots = new HashSet<>();
        for (RaidSettlementPlanner.QueuedItem q : plan.overworldOverflow()) {
            unpersistedSlots.add(q.sourceSlotIndex());
        }
        applySlotMutations(player, captured.originals(), plan.lootDeletions());
        List<RaidSettlementPlanner.TransientMoveToStorage> safeMoves =
                plan.selfToStorage().stream()
                        .filter(m -> !unpersistedSlots.contains(m.sourceSlotIndex()))
                        .toList();
        applyTransientMovesToStorage(player, captured.originals(), safeMoves);
        List<RaidSettlementPlanner.SlotMutation> safeClears =
                plan.transientClears().stream()
                        .filter(m -> m.clearTag() || !unpersistedSlots.contains(m.slotIndex()))
                        .toList();
        applySlotMutations(player, captured.originals(), safeClears);
        return false;
    }

    private boolean applyTimeoutPlanWithWriteAhead(
            Player player,
            CapturedSlots captured,
            RaidSettlementPlanner.TimeoutPlan plan,
            boolean safeToClearTransient,
            String runId) {
        applySlotMutations(player, captured.originals(), plan.nonTransientMutations());
        if (safeToClearTransient) {
            applyTransientMovesToStorage(player, captured.originals(), plan.transientToStorage());
            applySlotMutations(player, captured.originals(), plan.transientClears());
            return true;
        }
        plugin.getLogger()
                .severe(
                        "Write-Ahead persistence failed during timeout for player="
                                + player.getName()
                                + " runId="
                                + runId
                                + "; deleting unselected loot only, preserving unpersisted transient slots, and suppressing closeInventory()");
        Map<Integer, Integer> unpersistedKeptLootBySlot = new HashMap<>();
        for (RaidSettlementPlanner.QueuedItem q : plan.pendingMailboxRetries()) {
            unpersistedKeptLootBySlot.merge(q.sourceSlotIndex(), q.amount(), Integer::sum);
        }
        Set<Integer> unpersistedSlots = new HashSet<>(unpersistedKeptLootBySlot.keySet());
        for (RaidSettlementPlanner.QueuedItem q : plan.overworldOverflow()) {
            unpersistedSlots.add(q.sourceSlotIndex());
        }
        Map<Integer, Integer> skippedFitBySlot = new HashMap<>();
        List<RaidSettlementPlanner.TransientMoveToStorage> safeMoves = new ArrayList<>();
        for (RaidSettlementPlanner.TransientMoveToStorage move : plan.transientToStorage()) {
            if (unpersistedSlots.contains(move.sourceSlotIndex())) {
                skippedFitBySlot.merge(move.sourceSlotIndex(), move.amountToStore(), Integer::sum);
            } else {
                safeMoves.add(move);
            }
        }
        applyTransientMovesToStorage(player, captured.originals(), safeMoves);

        List<RaidSettlementPlanner.SlotMutation> adjustedClears = new ArrayList<>();
        for (RaidSettlementPlanner.SlotMutation mutation : plan.transientClears()) {
            int idx = mutation.slotIndex();
            if (!unpersistedSlots.contains(idx)) {
                adjustedClears.add(mutation);
            } else if (mutation.clearTag()) {
                int keptTotal =
                        unpersistedKeptLootBySlot.getOrDefault(idx, 0)
                                + skippedFitBySlot.getOrDefault(idx, 0);
                adjustedClears.add(
                        new RaidSettlementPlanner.SlotMutation(
                                idx, mutation.slotKey(), mutation.area(), keptTotal, true));
            }
        }
        applySlotMutations(player, captured.originals(), adjustedClears);
        return false;
    }

    private boolean stripNonParticipantOnRecovery(Player player) {
        UUID uuid = player.getUniqueId();
        CapturedSlots captured = captureSlots(player, "__none__", false);
        RaidSettlementPlanner.StripPlan plan =
                RaidSettlementPlanner.planStrip("recovery", captured.inputs(), null);
        String recoveryRunId =
                "recovery-"
                        + runSeq.incrementAndGet()
                        + "-"
                        + Long.toHexString(System.currentTimeMillis());
        List<StoredPendingItem> extraOw = new ArrayList<>();
        boolean serializationFailed = false;
        for (RaidSettlementPlanner.QueuedItem item : plan.overworldOverflow()) {
            ItemStack orig = captured.originals().get(item.sourceSlotIndex());
            if (orig == null || orig.getType().isAir() || item.amount() <= 0) {
                continue;
            }
            ItemStack copy = orig.clone();
            copy.setAmount(item.amount());
            try {
                String b64 = Base64.getEncoder().encodeToString(copy.serializeAsBytes());
                String key =
                        RaidMailboxFallback.buildIdempotencyKey(
                                recoveryRunId, uuid, "recovery", item.slotKey());
                extraOw.add(
                        new StoredPendingItem(key, b64, item.amount(), false, true, 0));
            } catch (RuntimeException ex) {
                serializationFailed = true;
                plugin.getLogger()
                        .log(
                                Level.SEVERE,
                                "Failed serializing recovery item for player=" + player.getName(),
                                ex);
            }
        }
        boolean safeToClearTransient = true;
        if (!extraOw.isEmpty()) {
            Location safeLoc = resolveSafeReturnLocation(uuid, pendingRecoveries.get(uuid));
            safeToClearTransient =
                    mergeAndPersistPendingRecovery(uuid, safeLoc, recoveryRunId, extraOw);
        }
        if (serializationFailed) {
            safeToClearTransient = false;
        }
        return applyStripPlanWithWriteAhead(
                player,
                captured,
                plan,
                safeToClearTransient,
                "recovery-strip",
                recoveryRunId);
    }

    private boolean mergeAndPersistPendingRecovery(
            UUID uuid,
            Location returnLocation,
            String runId,
            List<StoredPendingItem> newItems) {
        StoredRecoveryEntry previous = pendingRecoveries.get(uuid);
        pendingRecoveries.compute(
                uuid,
                (ignored, existing) -> {
                    Location resolvedLoc =
                            (returnLocation != null && returnLocation.getWorld() != null)
                                    ? returnLocation
                                    : null;
                    String worldName =
                            resolvedLoc != null
                                    ? resolvedLoc.getWorld().getName()
                                    : (existing != null ? existing.worldName() : "");
                    double x = resolvedLoc != null ? resolvedLoc.getX() : (existing != null ? existing.x() : 0.0);
                    double y = resolvedLoc != null ? resolvedLoc.getY() : (existing != null ? existing.y() : 64.0);
                    double z = resolvedLoc != null ? resolvedLoc.getZ() : (existing != null ? existing.z() : 0.0);
                    float yaw = resolvedLoc != null ? resolvedLoc.getYaw() : (existing != null ? existing.yaw() : 0.0f);
                    float pitch = resolvedLoc != null ? resolvedLoc.getPitch() : (existing != null ? existing.pitch() : 0.0f);
                    String effectiveRun =
                            runId != null
                                    ? runId
                                    : (existing != null ? existing.settledRunId() : "recovery");
                    Map<String, StoredPendingItem> mergedByKey = new LinkedHashMap<>();
                    if (existing != null) {
                        for (StoredPendingItem oldItem : existing.items()) {
                            mergedByKey.put(oldItem.idempotencyKey(), oldItem);
                        }
                    }
                    if (newItems != null) {
                        for (StoredPendingItem item : newItems) {
                            mergedByKey.put(item.idempotencyKey(), item);
                        }
                    }
                    return new StoredRecoveryEntry(
                            uuid,
                            worldName,
                            x,
                            y,
                            z,
                            yaw,
                            pitch,
                            effectiveRun,
                            List.copyOf(mergedByKey.values()));
                });
        if (!persistRecoveries()) {
            if (previous == null) {
                pendingRecoveries.remove(uuid);
            } else {
                pendingRecoveries.put(uuid, previous);
            }
            return false;
        }
        return true;
    }

    private boolean persistRecoveries() {
        return recoveryStore.save(new LinkedHashMap<>(pendingRecoveries));
    }

    private void attemptReturnAndReconcile(Player player, Location back) {
        if (worldService.teleportPlayer(player, back) && !worldService.isInRaid(player)) {
            reconcilePendingRecovery(player, back);
        }
    }

    private void reconcilePendingRecovery(Player player, Location safeLocation) {
        if (player == null || !player.isOnline() || worldService.isInRaid(player)) {
            return;
        }
        UUID uuid = player.getUniqueId();
        StoredRecoveryEntry entry = pendingRecoveries.get(uuid);
        if (entry == null) {
            return;
        }
        if (entry.items().isEmpty()) {
            pendingRecoveries.remove(uuid);
            if (!persistRecoveries()) {
                plugin.getLogger()
                        .severe("Failed persisting empty pending recovery cleanup for " + uuid);
            }
            return;
        }

        RaidRecoveryReconciler.ClaimLedger claimLedger =
                new RaidRecoveryReconciler.ClaimLedger() {
                    @Override
                    public int claimedAmount(String idempotencyKey) {
                        return RaidLootTag.getClaimedRecoveryAmount(player, idempotencyKey);
                    }

                    @Override
                    public void recordClaimed(String idempotencyKey, int addedAmount) {
                        RaidLootTag.recordClaimedRecoveryAmount(
                                player, idempotencyKey, addedAmount);
                    }
                };
        RaidRecoveryReconciler.StateFlusher stateFlusher =
                () -> {
                    try {
                        player.saveData();
                        return true;
                    } catch (RuntimeException ex) {
                        plugin.getLogger()
                                .log(
                                        Level.SEVERE,
                                        "Failed flushing playerdata during pending recovery for "
                                                + player.getName(),
                                        ex);
                        return false;
                    }
                };

        ReconcileResult result =
                RaidRecoveryReconciler.reconcile(
                        entry.items(),
                        (key, b64, count) -> mailboxFallback.deliverByKey(uuid, key, b64, count),
                        item -> tryPutStoredItem(player, item),
                        claimLedger,
                        stateFlusher,
                        this::adjustStoredItemCount);

        if (result.deliveredByMailCount() > 0) {
            player.sendMessage("§a保留中のアイテムを郵便へ送りました: /fugu claim");
        }
        if (result.addedToInventoryCount() > 0) {
            player.sendMessage("§a保留中のアイテムをインベントリへ返却しました。");
        }
        if (result.corruptCount() > 0) {
            plugin.getLogger()
                    .severe(
                            "Retaining "
                                    + result.corruptCount()
                                    + " corrupt pending recovery item(s) for player="
                                    + player.getName());
            player.sendMessage("§c一部の保留アイテムデータの復元に失敗したため安全保留しました。管理者に連絡してください。");
        }
        int nonCorruptNonUnknownRemaining =
                result.remainingItems().size()
                        - result.retainedUnknownCount()
                        - result.corruptCount();
        if (nonCorruptNonUnknownRemaining > 0) {
            player.sendMessage("§eインベントリに空き枠がないため一部の保留アイテムを保持しています。空き枠を作って再ログインしてください。");
        }

        if (result.remainingItems().isEmpty()) {
            pendingRecoveries.remove(uuid);
        } else {
            pendingRecoveries.put(
                    uuid,
                    new StoredRecoveryEntry(
                            uuid,
                            entry.worldName(),
                            entry.x(),
                            entry.y(),
                            entry.z(),
                            entry.yaw(),
                            entry.pitch(),
                            entry.settledRunId(),
                            result.remainingItems()));
        }
        if (!persistRecoveries()) {
            plugin.getLogger()
                    .severe(
                            "Failed persisting reconciled pending-recoveries.yml for player="
                                    + player.getName());
        }
    }

    private PutResult tryPutStoredItem(Player player, StoredPendingItem item) {
        ItemStack stack = deserializeCleanItem(item);
        if (stack == null) {
            plugin.getLogger()
                    .severe(
                            "Corrupt pending recovery payload; retaining item key="
                                    + item.idempotencyKey());
            return PutResult.corrupt();
        }
        int requestedAmount = stack.getAmount();
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack);
        if (leftover.isEmpty()) {
            return PutResult.addedAll(requestedAmount);
        }
        int leftoverAmount = 0;
        ItemStack prototype = null;
        for (ItemStack entry : leftover.values()) {
            if (entry != null && !entry.getType().isAir() && entry.getAmount() > 0) {
                leftoverAmount += entry.getAmount();
                if (prototype == null) {
                    prototype = entry;
                }
            }
        }
        if (leftoverAmount <= 0 || prototype == null) {
            return PutResult.addedAll(requestedAmount);
        }
        int addedAmount = requestedAmount - leftoverAmount;
        if (addedAmount <= 0) {
            return PutResult.noSpace();
        }
        ItemStack rem =
                RaidRecoveryReconciler.prepareRecoveredStack(
                        prototype.clone(), leftoverAmount, item.overworld());
        try {
            String remB64 = Base64.getEncoder().encodeToString(rem.serializeAsBytes());
            return PutResult.partial(
                    addedAmount,
                    new StoredPendingItem(
                            item.idempotencyKey(),
                            remB64,
                            leftoverAmount,
                            false,
                            item.overworld(),
                            item.remSeq()));
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.SEVERE,
                            "Failed serializing partial remainder for key="
                                    + item.idempotencyKey(),
                            ex);
            return PutResult.partial(
                    addedAmount,
                    new StoredPendingItem(
                            item.idempotencyKey(),
                            item.itemB64(),
                            leftoverAmount,
                            false,
                            item.overworld(),
                            item.remSeq()));
        }
    }

    private String adjustStoredItemCount(String itemB64, int newCount) {
        if (itemB64 == null || itemB64.isBlank() || newCount < 1) {
            return null;
        }
        try {
            byte[] bytes = Base64.getDecoder().decode(itemB64);
            ItemStack stack = ItemStack.deserializeBytes(bytes);
            if (stack == null || stack.getType().isAir()) {
                plugin.getLogger()
                        .severe("Corrupt pending recovery itemB64 during count adjustment");
                return null;
            }
            stack.setAmount(newCount);
            RaidRecoveryReconciler.clearRecoveredLoot(stack);
            return Base64.getEncoder().encodeToString(stack.serializeAsBytes());
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.SEVERE, "Failed adjusting pending recovery item count", ex);
            return null;
        }
    }

    private ItemStack deserializeCleanItem(StoredPendingItem item) {
        try {
            byte[] bytes = Base64.getDecoder().decode(item.itemB64());
            ItemStack stack = ItemStack.deserializeBytes(bytes);
            if (stack == null || stack.getType().isAir()) {
                plugin.getLogger()
                        .severe(
                                "Deserialized null or air ItemStack for pending recovery key="
                                        + item.idempotencyKey());
                return null;
            }
            return RaidRecoveryReconciler.prepareRecoveredStack(
                    stack, Math.max(1, item.count()), item.overworld());
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.SEVERE,
                            "Failed deserializing pending recovery item key="
                                    + item.idempotencyKey(),
                            ex);
            return null;
        }
    }

    private void scheduleReturnTeleport(UUID uuid, Location back) {
        if (shuttingDown || !plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            Player online = Bukkit.getPlayer(uuid);
                            if (online == null
                                    || !online.isOnline()
                                    || worldService.isPlacing()) {
                                return;
                            }
                            attemptReturnAndReconcile(online, back);
                        });
    }

    private void scheduleOverworldReconcile(UUID uuid, Location back) {
        if (shuttingDown || !plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            Player online = Bukkit.getPlayer(uuid);
                            if (online != null
                                    && online.isOnline()
                                    && !worldService.isInRaid(online)) {
                                reconcilePendingRecovery(online, back);
                            }
                        });
    }

    private static void resetStatusAfterCancelledDeath(Player player) {
        player.setFireTicks(0);
        player.setFallDistance(0.0f);
        player.setFreezeTicks(0);
        player.setFoodLevel(Math.max(player.getFoodLevel(), 14));
        player.setSaturation(Math.max(player.getSaturation(), 5.0f));
        for (PotionEffect effect : List.copyOf(player.getActivePotionEffects())) {
            if (NEGATIVE_EFFECTS.contains(effect.getType())) {
                player.removePotionEffect(effect.getType());
            }
        }
    }

    private Location resolveSafeReturnLocation(UUID uuid, StoredRecoveryEntry recovery) {
        if (recovery != null && !recovery.worldName().isBlank()) {
            World world = Bukkit.getWorld(recovery.worldName());
            if (world != null && !worldService.isRaidWorld(world)) {
                return new Location(
                        world,
                        recovery.x(),
                        recovery.y(),
                        recovery.z(),
                        recovery.yaw(),
                        recovery.pitch());
            }
        }
        return worldService.consumeReturnOrDefault(uuid);
    }

    private void finishRunIfEmpty() {
        if (session.state() == RaidRunState.ACTIVE && session.activeParticipants().isEmpty()) {
            stopTickTask();
            clearAllBossBars();
            stopMobDrops();
            RaidRunSession.FinishingSnapshot snap = session.tryBeginFinishing();
            if (snap != null) {
                purgeAfterSettlement(null, snap.runId());
                session.finishToIdle();
            }
        }
    }

    private void stopMobDrops() {
        RaidMobService mobs = this.mobService;
        if (mobs != null) {
            mobs.stopNewDrops();
        }
    }

    private void purgeWorldOwnedEntities(World world, boolean purgePendingSelfDrops) {
        World targetWorld = world != null ? world : worldService.raidWorldOrNull();
        RaidMobService mobs = this.mobService;
        if (mobs != null) {
            mobs.purgeOwnedEntities(targetWorld, purgePendingSelfDrops);
        } else {
            worldService.purgeRaidItemEntities();
        }
    }

    private void purgeAfterSettlement(World world, String finishedRunId) {
        // P0-05: Always recover any remaining ground self-drops for the finished run BEFORE
        // purging owned raid entities, and never blindly delete unrecovered self-drops.
        if (finishedRunId != null && !finishedRunId.isBlank()) {
            recoverGroundSelfDrops(world, null, finishedRunId, null, false);
        }
        purgeWorldOwnedEntities(world, false);
    }

    /**
     * Recovers loaded ground {@code self_drop} {@link Item} entities in {@code fugu_raid} matching
     * {@code targetOwnerUuid} (when non-null) and {@code targetRunId} (when non-null/non-blank),
     * returning them directly to an online owner's inventory or persisting them via mailbox /
     * crash-atomic {@link RaidRecoveryStore} BEFORE removing the ground entity (P0-05).
     *
     * <p>An entity is removed via {@link Item#remove()} ONLY after full return or durable
     * persistence succeeds. If return, serialization, mailbox delivery, and disk persistence all
     * fail, the ground entity is retained intact (or shrunk to the exact unrecovered remainder on
     * partial inventory return) so self-owned gear is never permanently lost.
     */
    int recoverGroundSelfDrops(
            World world,
            UUID targetOwnerUuid,
            String targetRunId,
            Location overrideReturnLocation,
            boolean allowDirectInventoryReturn) {
        World targetWorld = world != null ? world : worldService.raidWorldOrNull();
        if (targetWorld == null) {
            return 0;
        }
        List<Entity> rawEntities = targetWorld.getEntities();
        if (rawEntities == null || rawEntities.isEmpty()) {
            return 0;
        }
        boolean filterRun = targetRunId != null && !targetRunId.isBlank();
        int recoveredEntities = 0;
        int index = 0;
        for (Entity entity : new ArrayList<>(rawEntities)) {
            index++;
            if (!(entity instanceof Item item) || item.isDead()) {
                continue;
            }
            if (!RaidLootTag.isSelfDrop(item)) {
                continue;
            }
            String ownerStr = RaidLootTag.selfDropOwner(item);
            String dropRunId = RaidLootTag.selfDropRunId(item);
            if (ownerStr == null
                    || ownerStr.isBlank()
                    || dropRunId == null
                    || dropRunId.isBlank()) {
                continue;
            }
            UUID ownerUuid;
            try {
                ownerUuid = UUID.fromString(ownerStr);
            } catch (IllegalArgumentException ex) {
                continue;
            }
            if (targetOwnerUuid != null && !targetOwnerUuid.equals(ownerUuid)) {
                continue;
            }
            if (filterRun && !targetRunId.equals(dropRunId)) {
                continue;
            }
            ItemStack stack = item.getItemStack();
            if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                continue;
            }
            if (RaidLootTag.isRaidLoot(stack)) {
                continue;
            }

            ItemStack remaining = stack.clone();
            Player onlineOwner = Bukkit.getPlayer(ownerUuid);
            if (allowDirectInventoryReturn
                    && onlineOwner != null
                    && onlineOwner.isOnline()
                    && onlineOwner.getInventory() != null) {
                try {
                    Map<Integer, ItemStack> leftover =
                            onlineOwner.getInventory().addItem(remaining.clone());
                    if (leftover == null || leftover.isEmpty()) {
                        item.remove();
                        recoveredEntities++;
                        continue;
                    }
                    int leftoverAmount = 0;
                    ItemStack prototype = null;
                    for (ItemStack entry : leftover.values()) {
                        if (entry != null && !entry.getType().isAir() && entry.getAmount() > 0) {
                            leftoverAmount += entry.getAmount();
                            if (prototype == null) {
                                prototype = entry;
                            }
                        }
                    }
                    if (leftoverAmount <= 0 || prototype == null) {
                        item.remove();
                        recoveredEntities++;
                        continue;
                    }
                    if (leftoverAmount < remaining.getAmount()) {
                        remaining = prototype.clone();
                        remaining.setAmount(leftoverAmount);
                        // Shrink ground entity immediately so partial return cannot duplicate.
                        item.setItemStack(remaining.clone());
                    }
                } catch (RuntimeException ex) {
                    plugin.getLogger()
                            .log(
                                    Level.WARNING,
                                    "Direct inventory return failed for ground self-drop owner="
                                            + ownerUuid
                                            + " runId="
                                            + dropRunId
                                            + "; falling back to mailbox/recovery store",
                                    ex);
                }
            }

            UUID entityUuid = item.getUniqueId();
            String slotKey = "selfdrop_" + (entityUuid != null ? entityUuid : ("idx" + index));
            String idempotencyKey =
                    RaidMailboxFallback.buildIdempotencyKey(
                            dropRunId, ownerUuid, "selfdrop", slotKey);
            String itemB64;
            try {
                itemB64 = Base64.getEncoder().encodeToString(remaining.serializeAsBytes());
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(
                                Level.SEVERE,
                                "Failed serializing ground self-drop for owner="
                                        + ownerUuid
                                        + " runId="
                                        + dropRunId
                                        + "; retaining ground item entity",
                                ex);
                continue;
            }
            int count = Math.max(1, remaining.getAmount());
            DeliveryOutcome outcome =
                    mailboxFallback.deliverByKey(ownerUuid, idempotencyKey, itemB64, count);
            if (outcome == DeliveryOutcome.DELIVERED) {
                item.remove();
                recoveredEntities++;
                continue;
            }
            boolean unknown = outcome == DeliveryOutcome.OUTCOME_UNKNOWN;
            StoredPendingItem pendingItem =
                    new StoredPendingItem(idempotencyKey, itemB64, count, unknown, true, 0);
            Location returnLoc =
                    (overrideReturnLocation != null && overrideReturnLocation.getWorld() != null)
                            ? overrideReturnLocation
                            : resolveReturnLocationForRecovery(ownerUuid);
            boolean persisted =
                    mergeAndPersistPendingRecovery(
                            ownerUuid, returnLoc, dropRunId, List.of(pendingItem));
            if (persisted) {
                item.remove();
                recoveredEntities++;
            } else {
                plugin.getLogger()
                        .severe(
                                "Failed persisting ground self-drop into pending-recoveries.yml for owner="
                                        + ownerUuid
                                        + " runId="
                                        + dropRunId
                                        + "; retaining ground item entity without deletion");
            }
        }
        return recoveredEntities;
    }

    private Location resolveReturnLocationForRecovery(UUID ownerUuid) {
        StoredRecoveryEntry existing = pendingRecoveries.get(ownerUuid);
        if (existing != null && !existing.worldName().isBlank()) {
            World world = Bukkit.getWorld(existing.worldName());
            if (world != null && !worldService.isRaidWorld(world)) {
                return new Location(
                        world,
                        existing.x(),
                        existing.y(),
                        existing.z(),
                        existing.yaw(),
                        existing.pitch());
            }
        }
        try {
            return worldService.peekReturnOrDefault(ownerUuid);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    StoredRecoveryEntry pendingRecovery(UUID uuid) {
        return uuid == null ? null : pendingRecoveries.get(uuid);
    }

    private void showOrUpdateBossBar(Player player, long remainingSeconds) {
        UUID uuid = player.getUniqueId();
        BossBar bar =
                bossBars.computeIfAbsent(
                        uuid,
                        ignored -> {
                            BossBar created =
                                    Bukkit.createBossBar(
                                            "", BarColor.GREEN, BarStyle.SOLID);
                            created.addPlayer(player);
                            return created;
                        });
        if (!bar.getPlayers().contains(player)) {
            bar.addPlayer(player);
        }
        int total = Math.max(1, session.durationSeconds());
        double progress = Math.max(0.0, Math.min(1.0, (double) remainingSeconds / total));
        BarColor color =
                remainingSeconds <= 60L
                        ? BarColor.RED
                        : (remainingSeconds <= 300L ? BarColor.YELLOW : BarColor.GREEN);
        bar.setColor(color);
        bar.setProgress(progress);
        bar.setTitle("§6レイド残り時間: §e" + formatDuration(remainingSeconds));
    }

    private void removeBossBar(UUID uuid) {
        BossBar bar = bossBars.remove(uuid);
        if (bar != null) {
            bar.removeAll();
        }
    }

    private void clearAllBossBars() {
        for (BossBar bar : bossBars.values()) {
            bar.removeAll();
        }
        bossBars.clear();
    }

    private static String formatDuration(long seconds) {
        long clamped = Math.max(0L, seconds);
        long mins = clamped / 60L;
        long secs = clamped % 60L;
        return String.format("%02d:%02d", mins, secs);
    }
}
