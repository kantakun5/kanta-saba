package dev.fugu.raid;

import dev.fugu.api.guide.AdventureGuideSignals;
import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.raid.RaidMailboxFallback.DeliveryOutcome;
import dev.fugu.raid.RaidRecoveryReconciler.PutResult;
import dev.fugu.raid.RaidRecoveryReconciler.ReconcileResult;
import dev.fugu.raid.RaidRecoveryStore.StoredPendingItem;
import dev.fugu.raid.RaidRecoveryStore.StoredRecoveryEntry;
import dev.fugu.raid.actionbar.RaidActionBarCompat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

/**
 * Coordinates the B-130 P4 raid run loop using monotonic-clock timers, one-shot participant
 * settlement transitions, atomic extraction rollback, Write-Ahead disk persistence
 * (pending-recoveries.yml), and replay-first reconciliation.
 */
public final class RaidRunService {
    public static final int DEFENSE_WAVE_1_SECONDS = 2;
    public static final int DEFENSE_WAVE_2_SECONDS = 8;
    public static final int DEFENSE_WAVE_1_COUNT = 2;
    public static final int DEFENSE_WAVE_2_COUNT = 3;
    private static final long SHADOW_VEIL_PERIOD_NANOS = 12_000_000_000L;
    private static final long VOLATILE_FLOOR_PERIOD_NANOS = 7_000_000_000L;
    private static final long VOLATILE_WARN_DELAY_NANOS = 1_200_000_000L;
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

    private record PendingBossTome(String runId, ItemStack tome) {}

    /**
     * B-230 patrol P1-1: inventory loot + held tomes captured at disconnect (QUIT). The quit
     * strip still removes them from the live inventory, but if the run later ends by
     * timeout/shutdown they join that settlement's single 50% draw (delivered via
     * mailbox/recovery) instead of vanishing with the tomes. Death/voluntary leave never
     * create a capture.
     *
     * <p>B-230 patrol R2 P2-3 intent: if every participant disconnects, {@code finishRunIfEmpty}
     * ends the run without a timeout draw and the capture is discarded with the QUIT settlement
     * (disconnect-before-normal-completion remains total loss, consistent with voluntary leave;
     * only an actual timeout/shutdown of a still-running session draws captures). Crash
     * durability is a known residual: captures are memory-only because persisting them into the
     * recovery store would let the join-time reconcile deliver 100% outside the draw; a process
     * crash loses the session itself, so no timeout draw can occur afterwards either way.
     */
    private record QuitCapture(
            String runId,
            List<ItemStack> lootStacks,
            List<Integer> lootSlotIndices,
            List<PendingBossTome> tomes) {}

    /**
     * B-230 §3.2: one active primary-extraction attempt. Defense waves (2s/2 mobs, 8s/3 mobs)
     * are scheduled per attempt; spawned mobs are tracked here and removed when the attempt
     * ends for any reason. Stale attempts (different run/point) are invalidated on sight.
     */
    static final class PrimaryDefenseAttempt {
        final UUID playerId;
        final String runId;
        final RaidExtractPoint point;
        final Set<UUID> spawnedMobIds = ConcurrentHashMap.newKeySet();
        int waveStage;
        boolean alarmAnnounced;

        PrimaryDefenseAttempt(UUID playerId, String runId, RaidExtractPoint point) {
            this.playerId = playerId;
            this.runId = runId;
            this.point = point;
        }
    }

    private final Map<UUID, Long> secondaryGateWarnUntilNanos = new ConcurrentHashMap<>();
    private final Set<RaidGimmickService.BlockPos> openedChestPositions = ConcurrentHashMap.newKeySet();
    private final Set<UUID> raidPositiveBuffedPlayers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> activeJoinInFlight = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, List<PendingBossTome>> pendingBossTomesByPlayer =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, QuitCapture> pendingQuitCaptures =
            new ConcurrentHashMap<>();
    /**
     * B-230 patrol R2 P1-1: a timeout/shutdown whose preservation failed stays in FINISHING
     * with its SETTLING participants and held maps intact until this retry completes it.
     */
    private volatile String pendingTimeoutRunId;
    private volatile double pendingTimeoutKeepRatio = 0.5;
    private volatile boolean pendingTimeoutShutdownContext;
    private volatile BukkitTask timeoutRetryTask;
    private volatile Runnable tacticalCooldownClearHook;
    private volatile java.util.function.Consumer<UUID> tacticalPlayerClearHook;
    private volatile RaidMobService mobService;
    private volatile RaidBossService bossService;
    private volatile RaidHudBridge hudBridge;
    private volatile RaidGimmickService gimmickService;
    private volatile RaidDownedService downedService;
    private volatile RaidDecorDisplayService decorService;
    private volatile RaidEncounterService encounterService;
    private volatile RaidMvpTracker mvpTracker;
    private volatile RaidStatsStore statsStore;
    private volatile RaidEntryBillingService entryBillingService;
    private volatile RaidCombatSoftDep combatSoftDep;
    private volatile RaidResidueService residueService;
    private volatile double initialChestLootMultiplier = 1.0;
    private volatile long activeRunSeed;
    private volatile List<RaidMutator> activeMutators = List.of();
    private volatile long primaryDefenseAlarmUntilNanos;
    /** B-230 §3.2: per-player/per-attempt primary defense state (waves are per attempt). */
    private final ConcurrentHashMap<UUID, PrimaryDefenseAttempt> primaryDefenseAttempts =
            new ConcurrentHashMap<>();
    /** STARTING-phase candidates (present before billing enqueues pending starters). */
    private final Set<UUID> startingCandidates = ConcurrentHashMap.newKeySet();
    /**
     * B-271 §8.4 (revised): stats generation captured at start acceptance for the pending
     * build, keyed by runId. Build-complete and pre-teleport rechecks compare against this
     * acceptance generation (not a generation recaptured at build-ready), so a reload
     * between acceptance and build completion closes the entry gate. Manual/test sessions
     * that never went through start/startPartyRun have no recorded pair for their runId and
     * fall back to the current generation at build-ready.
     */
    private volatile long startingStatsGeneration = Long.MIN_VALUE;
    private volatile String startingStatsGenerationRunId;
    /** Party members recorded at run start for /raid join validation; empty = none recorded. */
    private volatile List<UUID> runPartyMemberIds = List.of();
    private volatile UUID runPartyId;
    private volatile boolean runStartedSolo;
    private volatile Function<UUID, RaidParty> partyProvider;
    private final FileRetentionDecisionStore timeoutRetentionStore;
    private volatile long lastShadowVeilNanos;
    private volatile long lastVolatileFloorNanos;
    private volatile long pendingVolatileBurstNanos;
    private volatile Location pendingVolatileLoc;
    private volatile BukkitTask tickTask;
    private volatile boolean shuttingDown;
    /**
     * B-271 §8.1 (revised): serial boundary between entry-gate adjudication (shutdown flag,
     * stats generation, session generation, billing dispatch token) and the actual teleport
     * handover. {@link #shutdown()} sets {@code shuttingDown} under this lock; gate rechecks and
     * the teleport call run inside it, so stop/generation invalidation and handover are ordered.
     */
    private final Object teleportHandoverLock = new Object();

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
                        config.primaryExtractSeconds(),
                        config.secondaryExtractSeconds(),
                        config.primaryDefenseRadius(),
                        config.extractRadius(),
                        RaidExtractionTracker.DEFAULT_MAX_DELTA_Y);
        this.timeoutRetentionStore =
                new FileRetentionDecisionStore(
                        this.recoveryStore.storeFile().resolveSibling("raid-timeout-retention.tsv"),
                        plugin.getLogger());
        this.pendingRecoveries.putAll(this.recoveryStore.load());
        this.worldService.bindRunService(this);
        RaidLiftService lift = this.worldService.liftService();
        if (lift != null) {
            lift.bindRunContext(this::activeRunId, this::isActiveParticipant);
        }
        if (mobService != null) {
            mobService.bindRunService(this);
        }
    }

    /**
     * B-230 §3.3: file-backed {@link RaidRecoveryReconciler.RetentionDecisionStore}. Plans are
     * persisted (atomic rewrite) before they are applied, so a timeout settlement is drawn
     * exactly once across restarts/re-logins. A corrupt file fails closed ({@link #isDegraded()}):
     * {@link #saveIfAbsent} then refuses, and callers must abort instead of applying an
     * undurable draw. Applied settlement ids are persisted alongside plans so timeout stats
     * are recorded at most once per settlement.
     */
    static final class FileRetentionDecisionStore
            implements RaidRecoveryReconciler.RetentionDecisionStore {
        /** B-230 patrol P2-2: bounds on retained settled plans / applied markers. */
        static final int MAX_RETAINED_PLANS = 512;
        static final int MAX_APPLIED_MARKERS = 1024;

        private final Path file;
        private final java.util.logging.Logger logger;
        private final Map<String, RaidRecoveryReconciler.TimeoutRetentionPlan> plans =
                new LinkedHashMap<>();
        private final Set<String> applied = new LinkedHashSet<>();
        private boolean degraded;

        FileRetentionDecisionStore(Path file, java.util.logging.Logger logger) {
            this.file = Objects.requireNonNull(file, "file");
            this.logger = Objects.requireNonNull(logger, "logger");
            loadLocked();
        }

        boolean isDegraded() {
            synchronized (this) {
                return degraded;
            }
        }

        @Override
        public synchronized Optional<RaidRecoveryReconciler.TimeoutRetentionPlan> find(
                String settlementId) {
            return settlementId == null ? Optional.empty() : Optional.ofNullable(plans.get(settlementId));
        }

        @Override
        public synchronized boolean saveIfAbsent(RaidRecoveryReconciler.TimeoutRetentionPlan plan) {
            Objects.requireNonNull(plan, "plan");
            if (degraded || plans.containsKey(plan.settlementId())) {
                return false;
            }
            pruneLocked();
            plans.put(plan.settlementId(), plan);
            if (!persistLocked()) {
                plans.remove(plan.settlementId());
                return false;
            }
            return true;
        }

        synchronized boolean isApplied(String settlementId) {
            return settlementId != null && applied.contains(settlementId);
        }

        /**
         * Marks a settlement applied and persists the marker. Returns {@code false} when the
         * marker could not be persisted (the in-memory marker is rolled back so a retry can
         * re-mark durably; callers must not record stats until this succeeds).
         */
        synchronized boolean markApplied(String settlementId) {
            if (settlementId == null) {
                return false;
            }
            if (applied.contains(settlementId)) {
                return true;
            }
            applied.add(settlementId);
            pruneLocked();
            if (!persistLocked()) {
                applied.remove(settlementId);
                logger.warning(
                        "Failed persisting timeout-retention applied marker for "
                                + settlementId
                                + "; marker rolled back for retry");
                return false;
            }
            return true;
        }

        synchronized int planCountForTest() {
            return plans.size();
        }

        synchronized int appliedCountForTest() {
            return applied.size();
        }

        /**
         * Bounds growth without ever dropping an unsettled plan: oldest <em>applied</em> plans
         * are pruned first (their settlement is already determined and any in-process re-settle
         * is additionally fenced by the session one-shot settlement); applied markers are capped
         * oldest-first. Unapplied plans are never pruned here.
         */
        private void pruneLocked() {
            if (plans.size() > MAX_RETAINED_PLANS) {
                var iterator = plans.keySet().iterator();
                while (plans.size() > MAX_RETAINED_PLANS && iterator.hasNext()) {
                    String oldest = iterator.next();
                    if (applied.contains(oldest)) {
                        iterator.remove();
                    }
                }
            }
            while (applied.size() > MAX_APPLIED_MARKERS) {
                var iterator = applied.iterator();
                if (!iterator.hasNext()) {
                    break;
                }
                iterator.next();
                iterator.remove();
            }
        }

        private void loadLocked() {
            try {
                if (!Files.exists(file)) {
                    return;
                }
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (String line : lines) {
                    if (line == null || line.isBlank()) {
                        continue;
                    }
                    String[] parts = line.split("\t", -1);
                    if ("PLAN".equals(parts[0]) && parts.length == 6) {
                        String settlementId = decode(parts[1]);
                        int total = Integer.parseInt(parts[2]);
                        int kept = Integer.parseInt(parts[3]);
                        int lost = Integer.parseInt(parts[4]);
                        Map<String, Integer> keptByKey = new LinkedHashMap<>();
                        if (!"-".equals(parts[5]) && !parts[5].isBlank()) {
                            for (String entry : parts[5].split(",", -1)) {
                                String[] kv = entry.split("=", -1);
                                if (kv.length != 2) {
                                    throw new IllegalArgumentException("bad kept entry");
                                }
                                keptByKey.put(decode(kv[0]), Integer.parseInt(kv[1]));
                            }
                        }
                        plans.put(
                                settlementId,
                                new RaidRecoveryReconciler.TimeoutRetentionPlan(
                                        settlementId, keptByKey, total, kept, lost));
                    } else if ("APPLIED".equals(parts[0]) && parts.length == 2) {
                        applied.add(decode(parts[1]));
                    } else {
                        throw new IllegalArgumentException("unknown retention line");
                    }
                }
                pruneLocked();
            } catch (IOException | RuntimeException ex) {
                degraded = true;
                plans.clear();
                applied.clear();
                logger.warning(
                        "Timeout retention store degraded (corrupt/unreadable "
                                + file
                                + "); timeout settlements fail closed until repaired: "
                                + ex.getMessage());
            }
        }

        private boolean persistLocked() {
            try {
                Path parent = file.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                List<String> lines = new ArrayList<>();
                for (RaidRecoveryReconciler.TimeoutRetentionPlan plan : plans.values()) {
                    StringBuilder entries = new StringBuilder();
                    for (Map.Entry<String, Integer> e : plan.keptByKey().entrySet()) {
                        if (entries.length() > 0) {
                            entries.append(',');
                        }
                        entries.append(encode(e.getKey())).append('=').append(e.getValue());
                    }
                    lines.add(
                            String.join(
                                    "\t",
                                    "PLAN",
                                    encode(plan.settlementId()),
                                    Integer.toString(plan.totalEligibleUnits()),
                                    Integer.toString(plan.keptEligibleUnits()),
                                    Integer.toString(plan.lostEligibleUnits()),
                                    entries.length() == 0 ? "-" : entries.toString()));
                }
                for (String settlementId : applied) {
                    lines.add("APPLIED\t" + encode(settlementId));
                }
                Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
                Files.write(tmp, lines, StandardCharsets.UTF_8);
                try {
                    Files.move(
                            tmp,
                            file,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ex) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
                return true;
            } catch (IOException | RuntimeException ex) {
                logger.log(Level.WARNING, "Failed persisting timeout retention store " + file, ex);
                return false;
            }
        }

        private static String encode(String value) {
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(value.getBytes(StandardCharsets.UTF_8));
        }

        private static String decode(String value) {
            return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
        }
    }

    RaidRecoveryReconciler.RetentionDecisionStore timeoutRetentionStoreForTest() {
        return timeoutRetentionStore;
    }

    private static RaidRecoveryStore defaultRecoveryStore(JavaPlugin plugin) {
        return new RaidRecoveryStore(
                Objects.requireNonNull(plugin, "plugin")
                        .getDataFolder()
                        .toPath()
                        .resolve("pending-recoveries.yml"),
                plugin.getLogger());
    }

    private void cancelLiftCharge(UUID uuid) {
        RaidLiftService lift = worldService.liftService();
        if (lift != null) {
            lift.cancelCharge(uuid);
        }
    }

    private void cancelAllRunLiftCharges() {
        RaidLiftService lift = worldService.liftService();
        if (lift != null) {
            lift.cancelAllChargesForRunEnd();
        }
    }

    public void bindMobService(RaidMobService mobService) {
        this.mobService = mobService;
        if (mobService != null) {
            mobService.bindRunService(this);
        }
    }

    public void bindBossService(RaidBossService bossService) {
        this.bossService = bossService;
        if (bossService != null) {
            bossService.bindRunService(this);
        }
    }

    public void bindHudBridge(RaidHudBridge hudBridge) {
        this.hudBridge = hudBridge;
    }

    public void bindGimmickService(RaidGimmickService gimmickService) {
        this.gimmickService = gimmickService;
        if (gimmickService != null) {
            gimmickService.bindRunService(this);
        }
    }

    public void bindDownedService(RaidDownedService downedService) {
        this.downedService = downedService;
        if (downedService != null) {
            downedService.bindRunService(this);
        }
    }

    public void bindDecorService(RaidDecorDisplayService decorService) {
        this.decorService = decorService;
        if (decorService != null) {
            decorService.bindRunService(this);
        }
    }

    public List<RaidMutator> activeMutators() {
        return activeMutators;
    }

    public void bindStatsStore(RaidStatsStore statsStore) {
        this.statsStore = statsStore;
    }

    /** B-271 (CB210): stats-ledger degraded gate shared by every run-entry path. */
    private boolean isStatsStoreDegraded() {
        RaidStatsStore store = statsStore;
        return store != null && store.isDegraded();
    }

    private static final String STATS_DEGRADED_MESSAGE =
            "§c戦績ストアが異常なためレイドに入場できません（管理者へ連絡してください）。";

    private static final String ENTRY_HELD_MESSAGE =
            "§c入場記録の確定が保留されたため入場できません（管理者へ連絡してください）。";

    /** B-271 §8.4: stats load generation captured at acceptance for async rechecks. */
    private long currentStatsGeneration() {
        RaidStatsStore store = statsStore;
        return store == null ? -1L : store.loadGeneration();
    }

    /**
     * B-271 §8.4 entry gate: not shutting down, stats ledger writable and on the same load
     * generation as at acceptance, and the billing journal writable (probed once when
     * degraded). Checked at acceptance, at async-callback return, after revalidation, and
     * immediately before every teleport; a closed gate means no new teleport, charge, or
     * success notification (confirmed charges refund through the existing WAL path).
     */
    private boolean entryGateOpen(long expectedStatsGeneration) {
        if (shuttingDown) {
            return false;
        }
        RaidStatsStore store = statsStore;
        if (store != null
                && (store.isDegraded() || store.loadGeneration() != expectedStatsGeneration)) {
            return false;
        }
        RaidEntryBillingService billing = entryBillingService;
        return billing == null || billing.isJournalWritable();
    }

    private String entryGateClosedMessage() {
        return isStatsStoreDegraded() ? STATS_DEGRADED_MESSAGE : ENTRY_HELD_MESSAGE;
    }

    /** Outcome of one adjudicated entry-teleport handover (§8.1 serial boundary). */
    private enum EntryTeleportOutcome {
        TELEPORTED,
        TELEPORT_FAILED,
        /** Gate closed / dispatch not adjudicated: the teleport was definitively never attempted. */
        GATE_CLOSED,
        /** The teleport call threw: outcome unknown, held (no re-teleport, no refund). */
        OUTCOME_UNKNOWN
    }

    /**
     * B-271 §8.1/§8.4 (revised): the single serial boundary for an entry teleport. Under
     * {@link #teleportHandoverLock} it rechecks shutdown/generation ({@code expectedStatsGeneration},
     * optional session generation), wins the billing dispatch adjudication
     * ({@code dispatch} token: durable {@code PROCESSING} marker + still-current attempt), and only
     * then invokes {@code teleportAction} exactly once. {@link #shutdown()} flips the shutdown flag
     * under the same lock, so stop/generation invalidation and handover cannot interleave.
     * A billing-less fallback passes {@code dispatch == null} and is gated by the same lock.
     */
    private EntryTeleportOutcome teleportEntryHandover(
            long expectedStatsGeneration,
            Long expectedSessionGeneration,
            RaidEntryBillingService.TeleportDispatch dispatch,
            java.util.function.BooleanSupplier teleportAction) {
        synchronized (teleportHandoverLock) {
            if (shuttingDown
                    || (expectedSessionGeneration != null
                            && session.generationId() != expectedSessionGeneration.longValue())
                    || !entryGateOpen(expectedStatsGeneration)) {
                return EntryTeleportOutcome.GATE_CLOSED;
            }
            RaidEntryBillingService billing = entryBillingService;
            if (billing != null) {
                if (dispatch == null
                        || !billing.tryHandoverTeleport(
                                dispatch,
                                () ->
                                        !shuttingDown
                                                && (expectedSessionGeneration == null
                                                        || session.generationId()
                                                                == expectedSessionGeneration.longValue())
                                                && entryGateOpen(expectedStatsGeneration))) {
                    return EntryTeleportOutcome.GATE_CLOSED;
                }
            }
            try {
                return teleportAction.getAsBoolean()
                        ? EntryTeleportOutcome.TELEPORTED
                        : EntryTeleportOutcome.TELEPORT_FAILED;
            } catch (RuntimeException teleportEx) {
                plugin.getLogger()
                        .log(Level.WARNING, "Raid entry teleport outcome unknown; entry held", teleportEx);
                return EntryTeleportOutcome.OUTCOME_UNKNOWN;
            }
        }
    }

    public void bindEncounterService(RaidEncounterService encounterService) {
        this.encounterService = encounterService;
        if (encounterService != null) {
            encounterService.bindRunService(this);
        }
    }

    public void bindMvpTracker(RaidMvpTracker mvpTracker) {
        this.mvpTracker = mvpTracker;
    }

    public void bindTacticalCooldownClearHook(Runnable hook) {
        this.tacticalCooldownClearHook = hook;
    }

    public void bindTacticalPlayerClearHook(java.util.function.Consumer<UUID> hook) {
        this.tacticalPlayerClearHook = hook;
    }

    public boolean isChestOpened(RaidGimmickService.BlockPos pos) {
        return pos != null && openedChestPositions.contains(pos);
    }

    long minorPerCoin() {
        return Math.max(1L, config.minorPerCoin());
    }

    boolean persistOverworldRecoveryItems(
            UUID uuid, String runId, List<StoredPendingItem> items) {
        if (uuid == null || items == null || items.isEmpty()) {
            return true;
        }
        return mergeAndPersistPendingRecovery(uuid, null, runId, items);
    }

    private void runOnMainThread(Runnable task) {
        if (task == null) {
            return;
        }
        if (plugin.isEnabled()
                && Bukkit.getServer() != null
                && Bukkit.getScheduler() != null
                && !Bukkit.isPrimaryThread()) {
            try {
                BukkitTask scheduled = Bukkit.getScheduler().runTask(plugin, task);
                if (scheduled == null) {
                    task.run();
                }
                return;
            } catch (RuntimeException | LinkageError ignored) {
                plugin.getLogger()
                        .fine("Main-thread scheduling unavailable; running inline: " + ignored.getMessage());
            }
        }
        task.run();
    }

    public void bindEntryBillingService(RaidEntryBillingService entryBillingService) {
        this.entryBillingService = entryBillingService;
    }

    public void bindCombatSoftDep(RaidCombatSoftDep combatSoftDep) {
        this.combatSoftDep = combatSoftDep;
    }

    public void bindResidueService(RaidResidueService residueService) {
        this.residueService = residueService;
    }

    /** Live party lookup used by /raid join validation (wired to lobby service in plugin). */
    public void bindPartyProvider(Function<UUID, RaidParty> partyProvider) {
        this.partyProvider = partyProvider;
    }

    /**
     * Records the starting party for join validation. Called internally by
     * {@link #startPartyRun}; also usable by tests that construct sessions manually.
     */
    public void recordRunPartyForJoinValidation(
            List<UUID> memberIds, UUID partyId, boolean soloStarted) {
        this.runPartyMemberIds =
                memberIds == null ? List.of() : List.copyOf(new LinkedHashSet<>(memberIds));
        this.runPartyId = partyId;
        this.runStartedSolo = soloStarted;
    }

    List<UUID> runPartyMemberIdsForTest() {
        return runPartyMemberIds;
    }

    List<UUID> startingCandidatesSnapshotForTest() {
        return List.copyOf(startingCandidates);
    }

    int deliveredExtractSlotSeqSizeForTest() {
        return deliveredExtractSlotSeq.size();
    }

    /**
     * B-230 §2/§3.3 currency gate for NEW transactions: the Core effective unit must be
     * verifiable and canonical (scale 2). The production probe reads FuguCore's
     * {@code currency-scale} config ({@code RaidEntryBillingService.CoreBridge.probeMinorPerCoin});
     * when it cannot be verified (UNVERIFIABLE) or mismatches, new raid charges stop
     * fail-closed. Already-journaled attempts keep their stored amounts and are never
     * reconverted here.
     */
    boolean canStartNewRaidCurrencyTransaction() {
        if (entryBillingService == null) {
            // B-230 patrol R3 P2 fail-closed: without a billing service the Core unit cannot
            // be verified. Only a config with entry charging disabled (no currency transaction
            // at all) may proceed; enabled charging with no billing service stops.
            return !config.entryChargeEnabled();
        }
        if (!config.entryChargeEnabled()) {
            // No currency transaction exists to gate when entry charging is disabled.
            return true;
        }
        Integer coreScale =
                switch (entryBillingService.currencyUnitStatus()) {
                    case MATCH -> RaidConfig.CANONICAL_ENTRY_CURRENCY_SCALE;
                    case MISMATCH -> -1;
                    case UNVERIFIABLE -> null;
                };
        return config.canStartNewCurrencyTransaction(coreScale);
    }

    private void notifyConfirmed(Consumer<Boolean> callback, boolean confirmed) {
        if (callback == null) {
            return;
        }
        try {
            callback.accept(confirmed);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Run start/join confirmation callback failed", ex);
        }
    }

    private void clearStartingRunState() {
        startingCandidates.clear();
        startingStatsGeneration = Long.MIN_VALUE;
        startingStatsGenerationRunId = null;
        runPartyMemberIds = List.of();
        runPartyId = null;
        runStartedSolo = false;
        deliveredExtractSlotSeq.clear();
    }

    /**
     * B-271 §8.4 (revised): acceptance generation recorded at start; see field doc.
     * P3-6: a missing/mismatched record returns the never-matching sentinel
     * ({@code Long.MIN_VALUE}) so the gate closes — the current generation is never
     * recaptured as a new baseline. Manual-session tests either bind no stats store
     * (generation check skipped in {@link #entryGateOpen}) or expect a closed gate.
     */
    private long expectedStartingGeneration(String runId) {
        return runId != null && runId.equals(startingStatsGenerationRunId)
                ? startingStatsGeneration
                : Long.MIN_VALUE;
    }

    /**
     * B-271 P2-3: resolves a free (0-minor) {@code ENTERING} starter that was definitively
     * never teleported at a known boundary (build failure, gate closure, STARTING abort,
     * leave/quit during STARTING, pending-starter settlement) through
     * {@code abortEntering} to {@code CANCELLED_NO_CHARGE}, so it does not linger in
     * {@code pendingUnknownChargeCount}. Paid starters keep the existing
     * refund/compensation path untouched; teleport-exception (outcome-unknown) attempts
     * must never call this.
     */
    private void resolveFreeEnteringNotTeleported(String runId, UUID playerId, RaidTier tier) {
        RaidEntryBillingService billing = entryBillingService;
        if (billing == null || runId == null || playerId == null) {
            return;
        }
        RaidTier effectiveTier = tier != null ? tier : RaidTier.TIER_1;
        if (billing.requiresCharge(effectiveTier)) {
            return;
        }
        billing.abortEntering(runId, playerId);
    }

    /**
     * B-271 §8.4 (442df3e2 revision): records durable authoritative non-entry proof for a
     * paid starter at a boundary where the caller observed teleport was definitely never
     * attempted for this participant in this entry op (offline at the teleport loop, gate
     * closed before the teleport call, or ENTERING persist failure). Never call this from
     * absence, a deadline, another participant's result, or a late/unknown teleport result
     * (those stay held). Free starters are resolved by
     * {@link #resolveFreeEnteringNotTeleported} instead.
     */
    private void recordPaidNonEntryProofNeverTeleported(String runId, UUID playerId, RaidTier tier) {
        RaidEntryBillingService billing = entryBillingService;
        if (billing == null || runId == null || playerId == null) {
            return;
        }
        RaidTier effectiveTier = tier != null ? tier : RaidTier.TIER_1;
        if (!billing.requiresCharge(effectiveTier)) {
            return;
        }
        billing.recordAuthoritativeNonEntry(runId, playerId);
    }

    /**
     * Records durable billing cancellation for every starting candidate, then refunds confirmed
     * charges (B-230 patrol P1-1). UNKNOWN/CHARGING attempts keep their journaled identity: the
     * recorded cancel intent makes a later authoritative reconciliation refund exactly once
     * instead of leaving an orphan COMMITTED charge.
     */
    private void notifyBillingCancellationForStartingAbort(String runId, String refundReason) {
        if (entryBillingService == null || runId == null) {
            return;
        }
        for (UUID candidate : List.copyOf(startingCandidates)) {
            try {
                entryBillingService.requestCancellation(runId, candidate);
                // P2-3: STARTING abort happens before any starter teleport; a free
                // ENTERING intent resolves to CANCELLED_NO_CHARGE instead of lingering.
                resolveFreeEnteringNotTeleported(runId, candidate, session.tier());
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(
                                Level.WARNING,
                                "Failed recording billing cancellation for aborted starter " + candidate,
                                ex);
            }
        }
        entryBillingService.refundRun(runId, refundReason);
    }

    /** Aborts a STARTING session back to IDLE (no build completion may resurrect it). */
    private void abortStartingSession(String runId) {
        if (runId == null || !runId.equals(session.runId())) {
            return;
        }
        notifyBillingCancellationForStartingAbort(runId, "raid_start_aborted");
        session.tryBeginFinishing();
        session.finishToIdle();
        clearStartingRunState();
        clearAllPrimaryDefenseAttempts();
    }

    /** All-starters-left abort: refund/committed obligations, cancel build, return to IDLE. */
    private void abortStartingRun(String runId, String refundReason) {
        if (runId == null || !runId.equals(session.runId())) {
            return;
        }
        long generationId = session.generationId();
        notifyBillingCancellationForStartingAbort(runId, refundReason);
        session.tryBeginFinishing();
        try {
            worldService.cancelActiveRunBuild(generationId);
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "Failed cancelling run build for aborted STARTING run " + runId, ex);
        }
        session.finishToIdle();
        clearStartingRunState();
        clearAllPrimaryDefenseAttempts();
    }

    void onFirstChestOpened(org.bukkit.block.Chest chest, RaidGimmickService.BlockPos pos) {
        if (chest == null || pos == null || !isRunActive()) {
            return;
        }
        if (!openedChestPositions.add(pos)) {
            return;
        }
        RaidDecorDisplayService decor = this.decorService;
        if (decor != null) {
            decor.onChestOpened(chest.getWorld(), pos);
        }
        double delta = lootBonusMultiplier() - initialChestLootMultiplier;
        if (delta > 0.05) {
            RaidWave4LootPopulator.addBonusArtifactIfHigherMultiplier(
                    chest,
                    session.tier(),
                    session.runId(),
                    delta,
                    activeRunSeed ^ pos.hashCode());
        }
    }

    void markChestOpenedWithoutBonus(World world, RaidGimmickService.BlockPos pos) {
        if (pos == null || !isRunActive()) {
            return;
        }
        if (!openedChestPositions.add(pos)) {
            return;
        }
        RaidDecorDisplayService decor = this.decorService;
        if (decor != null) {
            decor.onChestOpened(world, pos);
        }
    }

    void markRaidPositiveBuffed(UUID playerId) {
        if (playerId != null) {
            raidPositiveBuffedPlayers.add(playerId);
        }
    }

    void onBossDefeated(RaidTier bossTier, List<UUID> contributors) {
        String runId = session.runId();
        if (runId == null || runId.isBlank() || contributors == null || contributors.isEmpty()) {
            return;
        }
        RaidTier effective = bossTier != null ? bossTier : (session.tier() != null ? session.tier() : RaidTier.TIER_1);
        // RaidSkillRollMath clamps sealed tome tier to 1..3; Tier 4 Abyss boss awards 2x Tier 3 Boss Tomes.
        int tierNum =
                switch (effective) {
                    case TIER_1 -> 1;
                    case TIER_2 -> 2;
                    case TIER_3, TIER_4 -> 3;
                };
        int tomeCount = effective == RaidTier.TIER_4 ? 2 : 1;
        for (UUID contributorId : contributors) {
            if (contributorId == null || !session.isParticipant(contributorId)) {
                continue;
            }
            Player p = Bukkit.getPlayer(contributorId);
            if (statsStore != null) {
                // §8.4: the boss reward itself is combat-delivered (not stats-ledger
                // dependent), so the tome grant below is unchanged; a failed stats save is
                // held (write-held) and logged without re-recording.
                boolean bossKillRecorded =
                        statsStore.tryRecordBossKill(
                                contributorId,
                                p != null ? p.getName() : RaidLobbyService.resolvePlayerName(contributorId));
                if (!bossKillRecorded) {
                    plugin.getLogger()
                            .log(
                                    Level.SEVERE,
                                    "Boss-kill stats recording held (save refused/failed) runId=" + runId);
                }
            }
            if (p != null && p.isOnline()) {
                int directGranted = 0;
                for (int i = 0; i < tomeCount; i++) {
                    ItemStack tome = RaidSealedTomeItems.createSealedTome(runId, tierNum, true);
                    Map<Integer, ItemStack> leftover = p.getInventory() != null ? p.getInventory().addItem(tome) : Map.of(0, tome);
                    if (!leftover.isEmpty()) {
                        holdBossTomeOverflowInRun(p, contributorId, runId, leftover);
                    } else {
                        directGranted++;
                    }
                }
                if (directGranted > 0) {
                    p.sendMessage("§6[ボス討伐報酬] §e秘伝スキル封印書（ボス産）[Tier " + tierNum + "] x" + directGranted + " を獲得しました！");
                }
            }
        }
    }

    public double lootBonusMultiplier() {
        double bonus =
                RaidMutator.bonusMultiplier(activeMutators)
                        + (gimmickService != null ? gimmickService.lootBonusMultiplier() : 0.0)
                        + (encounterService != null ? encounterService.lootBonusMultiplier() : 0.0);
        return RaidArtifactCatalog.clampEconomyMultiplier(Math.round((1.0 + bonus) * 100.0) / 100.0);
    }

    public boolean isPrimaryDefenseAlarmActive() {
        return System.nanoTime() < primaryDefenseAlarmUntilNanos;
    }

    public boolean shouldCancelExtractionOnDamage(UUID uuid) {
        if (uuid == null) {
            return true;
        }
        if (downedService != null && downedService.isDowned(uuid)) {
            return true;
        }
        RaidExtractPoint point = extractionTracker.activePoint(uuid);
        return point == null || point.isSecondary();
    }

    public RaidTier activeTier() {
        return session.tier();
    }

    public int activeDurationSeconds() {
        return session.durationSeconds();
    }

    public List<UUID> activeParticipants() {
        return session.activeParticipants();
    }

    public RaidExtractionTracker.ActiveProgress activeExtractionProgress(
            UUID uuid, long nowNanos) {
        return extractionTracker.activeProgress(uuid, nowNanos);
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

    public record RaidMapSnapshot(
            String runId,
            String stateName,
            String tierName,
            String worldName,
            int participantCount,
            long startedAtMs,
            long expiresAtMs) {}

    public Optional<RaidMapSnapshot> mapSnapshot() {
        if (shuttingDown) {
            return Optional.empty();
        }
        RaidRunSession.ActiveRunSnapshot snap = session.activeRunSnapshot(System.nanoTime());
        if (snap.state() != RaidRunState.ACTIVE) {
            return Optional.empty();
        }
        String runId = snap.runId();
        if (runId == null || runId.isBlank()) {
            return Optional.empty();
        }
        RaidTier tier = snap.tier();
        String tierName = tier != null ? tier.displayName() : RaidTier.TIER_1.displayName();
        String worldName = config.worldName();
        int count = Math.max(0, snap.participantCount());
        long nowMs = System.currentTimeMillis();
        long remainingMs = Math.max(0L, snap.remainingSeconds() * 1000L);
        long rawStart = snap.startedAtEpochMs();
        long startedAtMs = rawStart > 0L ? rawStart : nowMs;
        long expiresAtMs = Math.max(startedAtMs, nowMs + remainingMs);
        return Optional.of(
                new RaidMapSnapshot(
                        runId,
                        snap.state().name(),
                        tierName,
                        worldName,
                        count,
                        startedAtMs,
                        expiresAtMs));
    }

    RaidRunSession sessionForTest() {
        return session;
    }

    RaidResidueService residueServiceForTest() {
        return residueService;
    }

    public boolean isActiveParticipant(UUID uuid) {
        return session.isParticipant(uuid);
    }

    public boolean hasParticipated(UUID uuid) {
        return session.hasParticipated(uuid);
    }

    public boolean isPendingStarter(UUID uuid) {
        return session.isPendingStarter(uuid);
    }

    /** Local (Wave 1a, pre-SPI) respawn-override decision mirroring ALLOWED / DENIED / UNKNOWN. */
    public enum RespawnOverrideDecision {
        ALLOWED,
        DENIED,
        UNKNOWN
    }

    public boolean hasPendingRecovery(UUID uuid) {
        return uuid != null && pendingRecoveries.containsKey(uuid);
    }

    public boolean isRecoveryStoreLoaded() {
        return recoveryStore.loadedSuccessfully();
    }

    public long recoveryLoadGeneration() {
        return recoveryStore.loadGeneration();
    }

    /**
     * Pure-read respawn-override pre-check implementing the seven raid conditions of B-243a
     * section 3.1 (Q-17): (1) store not loaded / player (or uuid) null -&gt; UNKNOWN, (2) placing
     * into the raid world -&gt; DENIED, (3) pending recovery -&gt; DENIED, (4) saved return location
     * -&gt; DENIED, (5) raid respawn/death world or active participant -&gt; DENIED, (6) non-placing
     * non-participant whose recovery strip would overflow to the overworld -&gt; DENIED, (7)
     * otherwise -&gt; ALLOWED. No inventory, pending-recovery, session, or return-location state
     * is mutated: {@code captureSlots} only clones stacks and {@code planStrip} is a pure
     * planner. Wave 1b adapts the future SPI {@code RespawnContext} onto this local signature.
     */
    public RespawnOverrideDecision willOverrideRespawn(
            UUID uuid, Player player, World respawnWorld, World deathWorld) {
        try {
            if (uuid == null
                    || player == null
                    || !uuid.equals(player.getUniqueId())
                    || !isRecoveryStoreLoaded()) {
                return RespawnOverrideDecision.UNKNOWN;
            }
            if (worldService.isPlacing() && worldService.isRaidWorld(respawnWorld)) {
                return RespawnOverrideDecision.DENIED;
            }
            if (pendingRecoveries.containsKey(uuid)) {
                return RespawnOverrideDecision.DENIED;
            }
            if (worldService.hasReturnLocation(uuid)) {
                return RespawnOverrideDecision.DENIED;
            }
            if (worldService.isRaidWorld(respawnWorld)
                    || worldService.isRaidWorld(deathWorld)
                    || session.isParticipant(uuid)) {
                return RespawnOverrideDecision.DENIED;
            }
            if (!worldService.isPlacing() && !session.isParticipant(uuid)) {
                try {
                    CapturedSlots captured = captureSlots(player, "__none__", false);
                    if (!RaidSettlementPlanner.planStrip("recovery", captured.inputs(), null)
                            .overworldOverflow()
                            .isEmpty()) {
                        return RespawnOverrideDecision.DENIED;
                    }
                } catch (RuntimeException ex) {
                    return RespawnOverrideDecision.UNKNOWN;
                }
            }
            return RespawnOverrideDecision.ALLOWED;
        } catch (RuntimeException ex) {
            return RespawnOverrideDecision.UNKNOWN;
        }
    }

    public boolean isExtractionInProgress(UUID uuid) {
        return extractionTracker.isInProgress(uuid);
    }

    public void cancelExtraction(Player player, String reason) {
        if (player == null) {
            return;
        }
        boolean wasActive = extractionTracker.reset(player.getUniqueId());
        endPrimaryDefenseAttempt(player.getUniqueId());
        if (wasActive) {
            RaidActionBarCompat.show("FuguRaid", player, Component.text(reason, NamedTextColor.YELLOW));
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
        startRun(initiator, requestedSeed, null);
    }

    public void startRun(Player initiator, Long requestedSeed, RaidTier tier) {
        startRun(initiator, requestedSeed, tier, null);
    }

    /**
     * B-230 §3.1 G7-M40-11: {@code onConfirmed} fires {@code true} only after charge +
     * revalidation succeed and the build is enqueued; every failure path fires {@code false}
     * exactly once (Companion UI must stay open on failure).
     */
    public void startRun(
            Player initiator, Long requestedSeed, RaidTier tier, Consumer<Boolean> onConfirmed) {
        if (shuttingDown || initiator == null) {
            notifyConfirmed(onConfirmed, false);
            return;
        }
        // B-271 §8.4: acceptance generation for every later async/teleport recheck.
        long acceptedStatsGeneration = currentStatsGeneration();
        if (worldService.isInRaid(initiator) || session.isParticipant(initiator.getUniqueId())) {
            initiator.sendMessage("§c既にレイド内にいるため開始できません。");
            notifyConfirmed(onConfirmed, false);
            return;
        }
        RaidRunState current = session.state();
        if (current == RaidRunState.ACTIVE) {
            if (requestedSeed == null && tier == null) {
                joinRun(initiator, onConfirmed);
                return;
            }
            initiator.sendMessage(
                    "§c既にレイドランが進行中です (runId="
                            + session.runId()
                            + ")。参加は同一パーティのみ /raid join 可（ソロ開始ランは不可）、終了は /raid end を使用してください。");
            notifyConfirmed(onConfirmed, false);
            return;
        }
        if (session.isBusy()) {
            initiator.sendMessage("§eレイドの準備または終了処理中です。少々お待ちください。");
            notifyConfirmed(onConfirmed, false);
            return;
        }

        String runId =
                "R"
                        + runSeq.incrementAndGet()
                        + "-"
                        + Long.toHexString(System.currentTimeMillis());
        RaidTier effectiveTier = tier != null ? tier : RaidTier.TIER_1;
        UUID initiatorId = initiator.getUniqueId();
        // B-271 (CB210): refuse before billing/build/entry-confirmation (also covers the
        // no-billing-service path below, which would otherwise notify success).
        if (isStatsStoreDegraded()) {
            initiator.sendMessage(STATS_DEGRADED_MESSAGE);
            notifyConfirmed(onConfirmed, false);
            return;
        }
        if (entryBillingService != null) {
            RaidEntryBillingService.ChargeResult localCheck =
                    entryBillingService.checkLocalCooldownAndEconomy(
                            effectiveTier, List.of(initiatorId));
            if (!localCheck.ok()) {
                initiator.sendMessage(localCheck.reason());
                notifyConfirmed(onConfirmed, false);
                return;
            }
            if (!canStartNewRaidCurrencyTransaction()) {
                initiator.sendMessage(
                        "§c通貨単位（Core実効単位）を照合できないため、新規レイド取引を停止しています。管理者にお問い合わせください。");
                notifyConfirmed(onConfirmed, false);
                return;
            }
        }
        if (!session.beginStarting(runId, 0L, 0L, tier)) {
            initiator.sendMessage("§eレイドの準備中です。少々お待ちください。");
            notifyConfirmed(onConfirmed, false);
            return;
        }
        // B-230 G7-M40-09: candidate is tracked before billing so a STARTING leave during
        // charge/build can record cancellation intent and abort when nobody remains.
        // B-271 §8.4 (revised): freeze the acceptance generation for build-ready rechecks.
        startingStatsGeneration = acceptedStatsGeneration;
        startingStatsGenerationRunId = runId;
        startingCandidates.clear();
        startingCandidates.add(initiatorId);
        recordRunPartyForJoinValidation(List.of(initiatorId), null, true);
        if (entryBillingService == null) {
            // B-271 §8.4: the free-entry branch passes the same gate recheck before the build
            // is enqueued and success is confirmed.
            if (!entryGateOpen(acceptedStatsGeneration)) {
                abortStartingRun(runId, "raid_start_gate_closed");
                initiator.sendMessage(entryGateClosedMessage());
                notifyConfirmed(onConfirmed, false);
                return;
            }
            session.enqueuePendingStarter(initiatorId);
            String tierLabel = tier != null ? " [" + tier.displayName() + "]" : "";
            initiator.sendMessage(
                    "§eレイドラン" + tierLabel + "を生成中です…完了後に自動で開始します (runId=" + runId + ")。");
            worldService.startRunBuild(
                    requestedSeed,
                    tier,
                    (seed, generationId) -> session.updateStartingGeneration(seed, generationId));
            notifyConfirmed(onConfirmed, true);
            return;
        }

        entryBillingService
                .preflightAndChargeAsync(runId, effectiveTier, List.of(initiatorId))
                .whenComplete((charge, err) -> runOnMainThread(() -> {
                    boolean ok = err == null && charge != null && charge.ok();
                    if (shuttingDown
                            || session.state() != RaidRunState.STARTING
                            || !runId.equals(session.runId())) {
                        // Always obligate refunds/cancel intent (incl. UNKNOWN outcomes):
                        // refundRun is idempotent and never mints for uncommitted charges.
                        entryBillingService.refundRun(runId, "raid_start_cancelled_during_billing");
                        notifyConfirmed(onConfirmed, false);
                        return;
                    }
                    Player online = Bukkit.getPlayer(initiatorId);
                    // B-271 §8.4: async-return gate recheck (same generation, writable
                    // ledgers, not shutting down) before any build/success side effect.
                    if (!entryGateOpen(acceptedStatsGeneration)) {
                        abortStartingSession(runId);
                        if (online != null && online.isOnline()) {
                            online.sendMessage(entryGateClosedMessage());
                        }
                        notifyConfirmed(onConfirmed, false);
                        return;
                    }
                    if (!ok) {
                        abortStartingSession(runId);
                        if (online != null && online.isOnline()) {
                            String reason = (charge != null && charge.reason() != null)
                                    ? charge.reason()
                                    : "§c入場料の決済中にエラーが発生しました。";
                            online.sendMessage(reason);
                        }
                        notifyConfirmed(onConfirmed, false);
                        return;
                    }
                    // B-230 §3.3: revalidate membership/online/cancel intent immediately
                    // before entry; only eligibleToEnter may proceed to build.
                    if (entryBillingService.requiresCharge(effectiveTier)) {
                        RaidEntryBillingService.RevalidationResult rev =
                                entryBillingService.revalidateBeforeEntry(
                                        runId,
                                        effectiveTier,
                                        List.of(initiatorId),
                                        id -> {
                                            Player p = Bukkit.getPlayer(id);
                                            return p != null
                                                    && p.isOnline()
                                                    && !worldService.isInRaid(p)
                                                    && !entryBillingService.isCancellationRequested(runId, id);
                                        });
                        if (!rev.eligibleToEnter().contains(initiatorId)) {
                            abortStartingRun(runId, "raid_start_revalidation_failed");
                            if (online != null && online.isOnline()) {
                                online.sendMessage(
                                        !rev.heldUnknown().isEmpty() || !rev.heldInFlight().isEmpty()
                                                ? "§e入場料の決済結果を確認中のため開始を中止しました。確定次第、返金または再挑戦が可能になります。"
                                                : "§c入場条件を満たさないため開始を中止しました。決済分は返金手続き中です。");
                            }
                            notifyConfirmed(onConfirmed, false);
                            return;
                        }
                    } else if (online == null || !online.isOnline() || worldService.isInRaid(online)) {
                        abortStartingRun(runId, "raid_starter_unavailable");
                        notifyConfirmed(onConfirmed, false);
                        return;
                    }
                    // B-271 §8.4: recheck after revalidation, immediately before build enqueue
                    // and the confirmed notification (charge + revalidation are durable by now).
                    if (!entryGateOpen(acceptedStatsGeneration)) {
                        abortStartingSession(runId);
                        if (online != null && online.isOnline()) {
                            online.sendMessage(entryGateClosedMessage());
                        }
                        notifyConfirmed(onConfirmed, false);
                        return;
                    }
                    // B-271 §8.4 (revised): free entry also journals a durable per-participant
                    // ENTERING intent before the build/teleport stage. Without it the run
                    // aborts held — no build, no success confirmation.
                    if (!entryBillingService.requiresCharge(effectiveTier)
                            && !entryBillingService.beginFreeEntry(
                                    runId, effectiveTier, initiatorId)) {
                        abortStartingSession(runId);
                        if (online != null && online.isOnline()) {
                            online.sendMessage(entryGateClosedMessage());
                        }
                        notifyConfirmed(onConfirmed, false);
                        return;
                    }
                    session.enqueuePendingStarter(initiatorId);
                    String tierLabel = tier != null ? " [" + tier.displayName() + "]" : "";
                    online.sendMessage(
                            "§eレイドラン" + tierLabel + "を生成中です…完了後に自動で開始します (runId=" + runId + ")。");
                    worldService.startRunBuild(
                            requestedSeed,
                            tier,
                            (seed, generationId) -> session.updateStartingGeneration(seed, generationId));
                    notifyConfirmed(onConfirmed, true);
                }));
    }

    private void holdBossTomeOverflowInRun(
            Player player, UUID contributorId, String runId, Map<Integer, ItemStack> leftover) {
        List<PendingBossTome> list =
                pendingBossTomesByPlayer.computeIfAbsent(
                        contributorId, k -> java.util.Collections.synchronizedList(new ArrayList<>()));
        int stored = 0;
        synchronized (list) {
            for (ItemStack stack : leftover.values()) {
                if (stack == null || stack.getType().isAir()) continue;
                list.add(new PendingBossTome(runId, stack.clone()));
                stored += Math.max(1, stack.getAmount());
            }
        }
        if (stored > 0 && player != null && player.isOnline()) {
            player.sendMessage(
                    "§e[ボス報酬] インベントリ満杯のため未鑑定スキル封印書をラン内一時保管しました（脱出成功で受取・死亡/途中退出で喪失）");
        }
    }

    private void deliverExtractedPendingBossTomes(
            Player player, UUID uuid, String runId, Location back) {
        List<PendingBossTome> held = pendingBossTomesByPlayer.remove(uuid);
        if (held == null || held.isEmpty()) {
            return;
        }
        List<PendingBossTome> snapshot;
        synchronized (held) {
            snapshot = List.copyOf(held);
        }
        List<StoredPendingItem> fallbackItems = new ArrayList<>();
        int directCount = 0;
        int mailedCount = 0;
        int idx = 0;
        for (PendingBossTome entry : snapshot) {
            if (entry == null
                    || !runId.equals(entry.runId())
                    || entry.tome() == null
                    || entry.tome().getType().isAir()) {
                continue;
            }
            ItemStack cleanTome = entry.tome().clone();
            RaidLootTag.clearToVanilla(cleanTome);
            int totalAmt = Math.max(1, cleanTome.getAmount());
            Map<Integer, ItemStack> leftover =
                    player.getInventory() != null
                            ? player.getInventory().addItem(cleanTome)
                            : Map.of(0, cleanTome);
            if (leftover.isEmpty()) {
                directCount += totalAmt;
                continue;
            }
            int leftoverSum = 0;
            for (ItemStack rem : leftover.values()) {
                if (rem == null || rem.getType().isAir()) continue;
                ItemStack remClean = rem.clone();
                RaidLootTag.clearToVanilla(remClean);
                int remAmt = Math.max(1, remClean.getAmount());
                leftoverSum += remAmt;
                String key = "raid:boss_tome:" + runId + ":" + uuid + ":" + (idx++);
                RaidMailboxFallback.DeliveryOutcome out =
                        mailboxFallback.deliverByKey(uuid, key, remClean);
                if (out == RaidMailboxFallback.DeliveryOutcome.DELIVERED) {
                    mailedCount += remAmt;
                    continue;
                }
                String b64;
                try {
                    b64 = Base64.getEncoder().encodeToString(remClean.serializeAsBytes());
                } catch (RuntimeException | LinkageError ex) {
                    b64 = null;
                }
                if (b64 != null) {
                    boolean unknown = out == RaidMailboxFallback.DeliveryOutcome.OUTCOME_UNKNOWN;
                    fallbackItems.add(new StoredPendingItem(key, b64, remAmt, unknown, false, 0));
                }
            }
            directCount += Math.max(0, totalAmt - leftoverSum);
        }
        if (!fallbackItems.isEmpty()) {
            boolean persisted = mergeAndPersistPendingRecovery(uuid, back, runId, fallbackItems);
            if (persisted) {
                player.sendMessage("§6[ボス討伐報酬] §e一時保管していた秘伝スキル封印書（満杯分）を帰還時回収ボックスへ保護保管しました。");
            }
        }
        if (directCount > 0) {
            player.sendMessage("§6[ボス討伐報酬] §a一時保管していた秘伝スキル封印書 x" + directCount + " を受け取りました！");
        }
        if (mailedCount > 0) {
            player.sendMessage("§6[ボス討伐報酬] §a一時保管していた秘伝スキル封印書（満杯分）を郵便へ送りました: /fugu claim");
        }
    }

    public boolean startPartyRun(RaidParty party, RaidTier tier, Long requestedSeed) {
        return startPartyRun(party, tier, requestedSeed, null);
    }

    /** B-230 G7-M40-11 overload: confirmation callback semantics as in {@link #startRun}. */
    public boolean startPartyRun(
            RaidParty party, RaidTier tier, Long requestedSeed, Consumer<Boolean> onConfirmed) {
        if (shuttingDown || party == null || party.members().isEmpty()) {
            notifyConfirmed(onConfirmed, false);
            return false;
        }
        // B-271 §8.4: acceptance generation for every later async/teleport recheck.
        long acceptedStatsGeneration = currentStatsGeneration();
        RaidTier effectiveTier = tier != null ? tier : party.selectedTier();
        if (session.isBusy()) {
            for (UUID memberId : party.members()) {
                Player p = Bukkit.getPlayer(memberId);
                if (p != null && p.isOnline()) {
                    p.sendMessage("§e別のレイドランが準備または進行中です。完了をお待ちください。");
                }
            }
            notifyConfirmed(onConfirmed, false);
            return false;
        }
        if (!party.isAllReady()) {
            Player leader = Bukkit.getPlayer(party.leader());
            if (leader != null && leader.isOnline()) {
                leader.sendMessage("§c全員が準備完了（Ready）になるまで開始できません。");
            }
            notifyConfirmed(onConfirmed, false);
            return false;
        }
        Player leader = Bukkit.getPlayer(party.leader());
        List<Player> onlineMembers = new ArrayList<>();
        for (UUID memberId : party.members()) {
            Player p = Bukkit.getPlayer(memberId);
            if (p == null || !p.isOnline()) {
                String missingName = RaidLobbyService.resolvePlayerName(memberId);
                if (leader != null && leader.isOnline()) {
                    leader.sendMessage("§cオフラインのパーティメンバーがいるため開始できません: " + missingName);
                }
                for (Player other : onlineMembers) {
                    if (leader == null || !other.getUniqueId().equals(leader.getUniqueId())) {
                        other.sendMessage("§cオフラインのパーティメンバーがいるため開始できません: " + missingName);
                    }
                }
                notifyConfirmed(onConfirmed, false);
                return false;
            }
            if (worldService.isInRaid(p) || session.isParticipant(p.getUniqueId())) {
                if (leader != null && leader.isOnline()) {
                    leader.sendMessage("§c既にレイド内にいるメンバーがいるため開始できません: " + p.getName());
                }
                p.sendMessage("§c既にレイド内にいるためパーティレイドを開始できません。");
                notifyConfirmed(onConfirmed, false);
                return false;
            }
            onlineMembers.add(p);
        }
        if (onlineMembers.isEmpty()) {
            notifyConfirmed(onConfirmed, false);
            return false;
        }
        String runId =
                "R"
                        + runSeq.incrementAndGet()
                        + "-"
                        + Long.toHexString(System.currentTimeMillis());
        List<UUID> memberIds = new ArrayList<>(onlineMembers.size());
        for (Player m : onlineMembers) {
            memberIds.add(m.getUniqueId());
        }
        // B-271 (CB210): refuse before billing/build/entry-confirmation.
        if (isStatsStoreDegraded()) {
            for (Player m : onlineMembers) {
                m.sendMessage(STATS_DEGRADED_MESSAGE);
            }
            notifyConfirmed(onConfirmed, false);
            return false;
        }
        if (entryBillingService != null) {
            RaidEntryBillingService.ChargeResult localCheck =
                    entryBillingService.checkLocalCooldownAndEconomy(effectiveTier, memberIds);
            if (!localCheck.ok()) {
                for (Player m : onlineMembers) {
                    m.sendMessage(localCheck.reason());
                }
                notifyConfirmed(onConfirmed, false);
                return false;
            }
            if (!canStartNewRaidCurrencyTransaction()) {
                for (Player m : onlineMembers) {
                    m.sendMessage(
                            "§c通貨単位（Core実効単位）を照合できないため、新規レイド取引を停止しています。管理者にお問い合わせください。");
                }
                notifyConfirmed(onConfirmed, false);
                return false;
            }
        }
        if (!session.beginStarting(runId, 0L, 0L, effectiveTier)) {
            notifyConfirmed(onConfirmed, false);
            return false;
        }
        // B-230 G7-M40-09: track candidates + starting party before billing.
        // B-271 §8.4 (revised): freeze the acceptance generation for build-ready rechecks.
        startingStatsGeneration = acceptedStatsGeneration;
        startingStatsGenerationRunId = runId;
        startingCandidates.clear();
        startingCandidates.addAll(memberIds);
        recordRunPartyForJoinValidation(memberIds, party.partyId(), false);
        if (entryBillingService == null) {
            // B-271 §8.4: the free-entry branch passes the same gate recheck before build
            // enqueue and the confirmed notification.
            if (!entryGateOpen(acceptedStatsGeneration)) {
                abortStartingRun(runId, "raid_party_start_gate_closed");
                for (Player m : onlineMembers) {
                    m.sendMessage(entryGateClosedMessage());
                }
                notifyConfirmed(onConfirmed, false);
                return false;
            }
            enqueueAndBuildParty(onlineMembers, effectiveTier, runId, requestedSeed);
            notifyConfirmed(onConfirmed, true);
            return true;
        }

        entryBillingService
                .preflightAndChargeAsync(runId, effectiveTier, memberIds)
                .whenComplete((charge, err) -> runOnMainThread(() -> {
                    boolean ok = err == null && charge != null && charge.ok();
                    if (shuttingDown
                            || session.state() != RaidRunState.STARTING
                            || !runId.equals(session.runId())) {
                        entryBillingService.refundRun(runId, "raid_party_start_cancelled_during_billing");
                        notifyConfirmed(onConfirmed, false);
                        return;
                    }
                    // B-271 §8.4: async-return gate recheck before any build/success effect.
                    if (!entryGateOpen(acceptedStatsGeneration)) {
                        abortStartingSession(runId);
                        for (UUID id : memberIds) {
                            Player p = Bukkit.getPlayer(id);
                            if (p != null && p.isOnline()) {
                                p.sendMessage(entryGateClosedMessage());
                            }
                        }
                        notifyConfirmed(onConfirmed, false);
                        return;
                    }
                    if (!ok) {
                        abortStartingSession(runId);
                        String msg = (charge != null && charge.reason() != null)
                                ? charge.reason()
                                : "§c入場料の決済中にエラーが発生しました。";
                        for (UUID id : memberIds) {
                            Player p = Bukkit.getPlayer(id);
                            if (p != null && p.isOnline()) {
                                p.sendMessage(msg);
                            }
                        }
                        notifyConfirmed(onConfirmed, false);
                        return;
                    }
                    // B-230 §3.3: revalidate party membership/Ready/online/cancel intent
                    // immediately before build; only eligibleToEnter may proceed.
                    List<UUID> eligibleIds = memberIds;
                    boolean held = false;
                    if (entryBillingService.requiresCharge(effectiveTier)) {
                        RaidEntryBillingService.RevalidationResult rev =
                                entryBillingService.revalidateBeforeEntry(
                                        runId,
                                        effectiveTier,
                                        memberIds,
                                        id -> {
                                            Player p = Bukkit.getPlayer(id);
                                            return p != null
                                                    && p.isOnline()
                                                    && !worldService.isInRaid(p)
                                                    && party.isMember(id)
                                                    && party.isReady(id)
                                                    && !entryBillingService.isCancellationRequested(runId, id);
                                        });
                        eligibleIds = rev.eligibleToEnter();
                        held = !rev.heldUnknown().isEmpty() || !rev.heldInFlight().isEmpty();
                        if (!eligibleIds.containsAll(memberIds)) {
                            abortStartingRun(runId, "raid_party_revalidation_failed");
                            for (UUID remId : memberIds) {
                                Player remPlayer = Bukkit.getPlayer(remId);
                                if (remPlayer != null && remPlayer.isOnline()) {
                                    remPlayer.sendMessage(
                                            held
                                                    ? "§e入場料の決済結果の確認待ちメンバーがいるため出撃を中止しました。確定次第、返金または再挑戦が可能になります。"
                                                    : "§cメンバーが切断・状態変更したため出撃を中止しました。返金手続き中です。");
                                }
                            }
                            notifyConfirmed(onConfirmed, false);
                            return;
                        }
                    } else {
                        for (UUID id : memberIds) {
                            Player p = Bukkit.getPlayer(id);
                            if (p == null || !p.isOnline() || worldService.isInRaid(p)) {
                                abortStartingRun(runId, "raid_party_member_unavailable");
                                for (UUID remId : memberIds) {
                                    Player remPlayer = Bukkit.getPlayer(remId);
                                    if (remPlayer != null && remPlayer.isOnline()) {
                                        remPlayer.sendMessage("§cメンバーが切断・状態変更したため出撃を中止しました。");
                                    }
                                }
                                notifyConfirmed(onConfirmed, false);
                                return;
                            }
                        }
                    }
                    // B-271 §8.4: recheck after revalidation, immediately before build enqueue
                    // and the confirmed notification.
                    if (!entryGateOpen(acceptedStatsGeneration)) {
                        abortStartingSession(runId);
                        for (UUID id : memberIds) {
                            Player p = Bukkit.getPlayer(id);
                            if (p != null && p.isOnline()) {
                                p.sendMessage(entryGateClosedMessage());
                            }
                        }
                        notifyConfirmed(onConfirmed, false);
                        return;
                    }
                    // B-271 §8.4 (revised): free entry journals a durable ENTERING intent
                    // per participant before the build/teleport stage; any failure aborts
                    // the whole start held (no build, no success).
                    if (!entryBillingService.requiresCharge(effectiveTier)) {
                        boolean freeIntentsOk = true;
                        for (UUID id : memberIds) {
                            if (!entryBillingService.beginFreeEntry(runId, effectiveTier, id)) {
                                freeIntentsOk = false;
                                break;
                            }
                        }
                        if (!freeIntentsOk) {
                            abortStartingSession(runId);
                            for (UUID id : memberIds) {
                                Player p = Bukkit.getPlayer(id);
                                if (p != null && p.isOnline()) {
                                    p.sendMessage(entryGateClosedMessage());
                                }
                            }
                            notifyConfirmed(onConfirmed, false);
                            return;
                        }
                    }
                    List<Player> readyMembers = new ArrayList<>(eligibleIds.size());
                    for (UUID id : eligibleIds) {
                        Player p = Bukkit.getPlayer(id);
                        if (p != null) {
                            readyMembers.add(p);
                        }
                    }
                    enqueueAndBuildParty(readyMembers, effectiveTier, runId, requestedSeed);
                    notifyConfirmed(onConfirmed, true);
                }));
        return true;
    }

    private void enqueueAndBuildParty(
            List<Player> members, RaidTier effectiveTier, String runId, Long requestedSeed) {
        for (Player member : members) {
            if (member.getOpenInventory() != null
                    && member.getOpenInventory().getTopInventory() != null
                    && member.getOpenInventory().getTopInventory().getHolder() instanceof RaidLobbyHolder) {
                member.closeInventory();
            }
            session.enqueuePendingStarter(member.getUniqueId());
            member.sendMessage(
                    "§eパーティレイド ["
                            + effectiveTier.displayName()
                            + "] を生成中です…完了後に全員で同時突入します (runId="
                            + runId
                            + ")。");
        }
        worldService.startRunBuild(
                requestedSeed,
                effectiveTier,
                (seed, generationId) -> session.updateStartingGeneration(seed, generationId));
    }

    /**
     * B-230 G7-M40-05 pre-charge join rejection reason, or {@code null} when the player may
     * attempt to join. Party membership is checked against both the recorded starting party
     * and (when bound) the live lobby party; solo-started runs reject everyone.
     */
    private String joinRunRejectionReason(String runId, UUID uuid) {
        if (uuid == null) {
            return "§cプレイヤー情報が無効です。";
        }
        if (runStartedSolo || runPartyMemberIds.isEmpty()) {
            return "§cソロ開始のレイドランには途中参加できません。";
        }
        if (!runPartyMemberIds.contains(uuid)) {
            return "§cこのレイドランへの参加は開始パーティのメンバーに限られます。";
        }
        if (session.participantCount() >= RaidParty.MAX_MEMBERS) {
            return "§cこのレイドランは満員です（最大4人）。";
        }
        Function<UUID, RaidParty> provider = partyProvider;
        if (provider != null) {
            RaidParty liveParty;
            try {
                liveParty = provider.apply(uuid);
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(Level.WARNING, "Party lookup failed during join validation for " + uuid, ex);
                liveParty = null;
            }
            if (liveParty == null || !liveParty.isMember(uuid)) {
                return "§c開始パーティのメンバーではないため参加できません。";
            }
            if (runPartyId != null && !runPartyId.equals(liveParty.partyId())) {
                return "§c開始パーティのメンバーではないため参加できません。";
            }
        }
        if (entryBillingService != null && runId != null) {
            if (entryBillingService.hasUnresolvedAttempt(runId, uuid)) {
                String key =
                        entryBillingService
                                .unresolvedChargeIdempotencyKey(runId, uuid)
                                .map(k -> "（決済ID: " + k + "）")
                                .orElse("");
                return "§c前回の入場決済が未確定のため再参加できません" + key + "。確定後に再試行してください。";
            }
            if (entryBillingService.isCancellationRequested(runId, uuid)) {
                return "§cこのランの入場キャンセルが記録されているため参加できません。";
            }
        }
        return null;
    }

    public void joinRun(Player player) {
        joinRun(player, null);
    }

    /**
     * B-230 G7-M40-05/11: same-party-only join with capacity/unresolved/CD rechecks.
     * {@code onConfirmed} fires true only after charge + revalidation + actual entry.
     */
    public void joinRun(Player player, Consumer<Boolean> onConfirmed) {
        if (shuttingDown || player == null) {
            notifyConfirmed(onConfirmed, false);
            return;
        }
        // B-271 §8.4: acceptance generation for the async callback and teleport rechecks.
        long acceptedStatsGeneration = currentStatsGeneration();
        RaidRunState st = session.state();
        if (st == RaidRunState.STARTING) {
            // Strict anti-freeride lock: disallow non-starter /raid join during STARTING.
            player.sendMessage("§eレイド準備中のため途中参加はできません。開始後は同一パーティのみ /raid join で参加できます（ソロ開始ランは不可／入場料・CDが適用されます）。");
            notifyConfirmed(onConfirmed, false);
            return;
        }
        if (st != RaidRunState.ACTIVE) {
            player.sendMessage("§e進行中のレイドランはありません。/raid start で開始してください。");
            notifyConfirmed(onConfirmed, false);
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
            notifyConfirmed(onConfirmed, false);
            return;
        }
        if (worldService.isInRaid(player)) {
            player.sendMessage("§c既にレイドワールド内にいるため参加できません。");
            notifyConfirmed(onConfirmed, false);
            return;
        }
        String runId = session.runId();
        RaidTier effectiveTier = session.tier() != null ? session.tier() : RaidTier.TIER_1;
        String rejection = joinRunRejectionReason(runId, uuid);
        if (rejection != null) {
            player.sendMessage(rejection);
            notifyConfirmed(onConfirmed, false);
            return;
        }
        // B-271 (CB210): refuse before billing/teleport/entry-confirmation (also covers the
        // no-billing-service free-entry branch below).
        if (isStatsStoreDegraded()) {
            player.sendMessage(STATS_DEGRADED_MESSAGE);
            notifyConfirmed(onConfirmed, false);
            return;
        }
        if (entryBillingService == null) {
            // B-271 §8.4: free-entry branch passes the same gate immediately before teleport.
            // (No billing service is bound in production; this fallback still confirms the
            // entered-stats save before reporting success, §8.4 revised.)
            if (!entryGateOpen(acceptedStatsGeneration)) {
                player.sendMessage(entryGateClosedMessage());
                notifyConfirmed(onConfirmed, false);
                return;
            }
            // §8.1 (revised): even without a billing service the teleport passes the same serial
            // handover boundary (gate vs shutdown adjudicated under teleportHandoverLock).
            EntryTeleportOutcome outcome =
                    teleportEntryHandover(
                            acceptedStatsGeneration, null, null, () -> enterActiveRun(player));
            if (outcome == EntryTeleportOutcome.GATE_CLOSED) {
                player.sendMessage(entryGateClosedMessage());
                notifyConfirmed(onConfirmed, false);
                return;
            }
            if (outcome == EntryTeleportOutcome.OUTCOME_UNKNOWN) {
                player.sendMessage(
                        "§e入場結果を確認中のため保留しました（自動再入場・自動返金は行いません）。管理者へ連絡してください。");
                notifyConfirmed(onConfirmed, false);
                return;
            }
            if (outcome == EntryTeleportOutcome.TELEPORT_FAILED) {
                player.sendMessage("§cレイドへの移動に失敗しました。");
                notifyConfirmed(onConfirmed, false);
                return;
            }
            boolean recorded =
                    statsStore == null
                            || statsStore.tryRecordRunStartedWithCooldown(
                                    uuid,
                                    player.getName(),
                                    effectiveTier,
                                    System.currentTimeMillis(),
                                    config.entryCooldownEnabled());
            if (!recorded) {
                player.sendMessage(
                        "§e入場しましたが入場記録の確定が保留されました（自動再入場・自動返金は行いません）。管理者へ連絡してください。");
                notifyConfirmed(onConfirmed, false);
                return;
            }
            try {
                AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH4_RAID_ENTER);
            } catch (Throwable ignored) {
                // guide is optional; never affect the primary action (non-empty: RaidEmptyCatchGuardTest)
                plugin.getLogger()
                        .log(Level.FINE, "adventure guide CH4_RAID_ENTER markStep skipped", ignored);
            }
            long rem = session.remainingSeconds();
            player.sendMessage(
                    "§aレイドランに参加しました！runId="
                            + session.runId()
                            + " 残り時間: "
                            + formatDuration(rem));
            notifyConfirmed(onConfirmed, true);
            return;
        }
        if (!canStartNewRaidCurrencyTransaction()) {
            player.sendMessage(
                    "§c通貨単位（Core実効単位）を照合できないため、新規レイド取引を停止しています。管理者にお問い合わせください。");
            notifyConfirmed(onConfirmed, false);
            return;
        }
        if (!activeJoinInFlight.add(uuid)) {
            player.sendMessage("§e参加決済を処理中です…");
            notifyConfirmed(onConfirmed, false);
            return;
        }
        boolean asyncDispatched = false;
        try {
            CompletableFuture<RaidEntryBillingService.ChargeResult> future =
                    entryBillingService.chargeSingleForActiveJoinAsync(runId, effectiveTier, uuid);
            asyncDispatched = true;
            future.whenComplete((charge, err) -> runOnMainThread(() -> {
                boolean confirmed = false;
                try {
                    if (err != null || charge == null || !charge.ok()) {
                        if (player.isOnline()) {
                            String reason = (charge != null && charge.reason() != null)
                                    ? charge.reason()
                                    : "§c参加料の決済中にエラーが発生しました。";
                            player.sendMessage(reason);
                        }
                        return;
                    }
                    if (shuttingDown
                            || !player.isOnline()
                            || session.state() != RaidRunState.ACTIVE
                            || !runId.equals(session.runId())
                            || worldService.isInRaid(player)
                            || session.hasParticipated(uuid)) {
                        entryBillingService.refundDirect(runId, uuid, effectiveTier, "raid_join_aborted_refund");
                        if (player.isOnline()) {
                            player.sendMessage("§cレイド状態が変化したため参加を中止しました。決済分は返金手続き中です。");
                        }
                        return;
                    }
                    // B-271 §8.4: async-return gate recheck before revalidation/teleport.
                    if (!entryGateOpen(acceptedStatsGeneration)) {
                        entryBillingService.refundDirect(
                                runId, uuid, effectiveTier, "raid_join_gate_closed_refund");
                        if (player.isOnline()) {
                            player.sendMessage(
                                    entryGateClosedMessage() + "決済分は返金手続き中です。");
                        }
                        return;
                    }
                    // B-230 §3.3: revalidate party/online/capacity immediately before entry.
                    // (hasUnresolvedAttempt is intentionally not part of this eligibility:
                    // the just-committed charge itself is unresolved until entry.)
                    if (entryBillingService.requiresCharge(effectiveTier)) {
                        RaidEntryBillingService.RevalidationResult rev =
                                entryBillingService.revalidateBeforeEntry(
                                        runId,
                                        effectiveTier,
                                        List.of(uuid),
                                        id -> {
                                            Player p = Bukkit.getPlayer(id);
                                            if (p == null || !p.isOnline() || worldService.isInRaid(p)) {
                                                return false;
                                            }
                                            if (session.participantCount() >= RaidParty.MAX_MEMBERS) {
                                                return false;
                                            }
                                            if (!runPartyMemberIds.contains(id)) {
                                                return false;
                                            }
                                            Function<UUID, RaidParty> provider = partyProvider;
                                            if (provider != null) {
                                                RaidParty live = provider.apply(id);
                                                if (live == null || !live.isMember(id)) {
                                                    return false;
                                                }
                                                if (runPartyId != null
                                                        && !runPartyId.equals(live.partyId())) {
                                                    return false;
                                                }
                                            }
                                            return !entryBillingService.isCancellationRequested(runId, id);
                                        });
                        if (!rev.eligibleToEnter().contains(uuid)) {
                            if (player.isOnline()) {
                                player.sendMessage(
                                        !rev.heldUnknown().isEmpty() || !rev.heldInFlight().isEmpty()
                                                ? "§e入場料の決済結果の確認待ちのため参加を中止しました。確定次第、返金または再挑戦が可能になります。"
                                                : "§c参加条件を満たさないため参加を中止しました。決済分は返金手続き中です。");
                            }
                            return;
                        }
                    }
                    // B-271 §8.4: final gate recheck immediately before the teleport side
                    // effect (covers degradation/generation change during revalidation).
                    if (!entryGateOpen(acceptedStatsGeneration)) {
                        entryBillingService.refundDirect(
                                runId, uuid, effectiveTier, "raid_join_gate_closed_refund");
                        if (player.isOnline()) {
                            player.sendMessage(
                                    entryGateClosedMessage() + "決済分は返金手続き中です。");
                        }
                        return;
                    }
                    // B-271 §8.1/§8.4 (revised): ENTERING is only the intent. Before any teleport
                    // handover the stage's durable PROCESSING marker must be journaled
                    // (beginTeleportDispatch), then gate vs handover is adjudicated in one serial
                    // boundary (teleportEntryHandover). Only after the actual move may
                    // tryRecordJoinedPlayerEntered persist ENTERED + stats, and only parent
                    // confirmation (ENTERED + stats + dispatch, same attempt) allows success.
                    // Free entry journals the same ENTERING intent (0-minor attempt).
                    boolean paidEntry = entryBillingService.requiresCharge(effectiveTier);
                    boolean enteringBegun = false;
                    if (paidEntry) {
                        enteringBegun = entryBillingService.beginEntering(runId, uuid);
                        if (!enteringBegun) {
                            entryBillingService.refundDirect(
                                    runId, uuid, effectiveTier, "raid_join_entering_persist_failed");
                            if (player.isOnline()) {
                                player.sendMessage(
                                        "§c入場記録を永続化できないため参加を中止しました。決済分は返金手続き中です。");
                            }
                            return;
                        }
                    } else {
                        enteringBegun =
                                entryBillingService.beginFreeEntry(runId, effectiveTier, uuid);
                        if (!enteringBegun) {
                            if (player.isOnline()) {
                                player.sendMessage(
                                        "§c入場記録を永続化できないため参加を中止しました。");
                            }
                            return;
                        }
                    }
                    java.util.Optional<RaidEntryBillingService.TeleportDispatch> dispatch =
                            entryBillingService.beginTeleportDispatch(runId, uuid);
                    if (dispatch.isEmpty()) {
                        // PROCESSING could not be journaled: teleport was definitively never
                        // attempted. Roll the intent back so the existing compensation path
                        // applies exactly once (paid) / cancels without charge (free).
                        boolean rolledBack = entryBillingService.abortEntering(runId, uuid);
                        if (rolledBack && paidEntry) {
                            entryBillingService.refundDirect(
                                    runId, uuid, effectiveTier, "raid_join_dispatch_persist_failed");
                            if (player.isOnline()) {
                                player.sendMessage(
                                        "§c入場記録を永続化できないため参加を中止しました。決済分は返金手続き中です。");
                            }
                        } else if (rolledBack && player.isOnline()) {
                            player.sendMessage("§c入場記録を永続化できないため参加を中止しました。");
                        } else if (player.isOnline()) {
                            player.sendMessage(
                                    "§e入場結果が不明なため保留しました（自動返金は行いません）。管理者へ連絡してください。");
                        }
                        return;
                    }
                    EntryTeleportOutcome outcome =
                            teleportEntryHandover(
                                    acceptedStatsGeneration,
                                    null,
                                    dispatch.orElseThrow(),
                                    () -> enterActiveRun(player));
                    if (outcome == EntryTeleportOutcome.GATE_CLOSED) {
                        // Handover lost the serial adjudication: never attempted. Same rollback
                        // + existing compensation path as a definite teleport failure.
                        boolean rolledBack = entryBillingService.abortEntering(runId, uuid);
                        if (rolledBack && paidEntry) {
                            entryBillingService.refundDirect(
                                    runId, uuid, effectiveTier, "raid_join_gate_closed_refund");
                            if (player.isOnline()) {
                                player.sendMessage(
                                        entryGateClosedMessage() + "決済分は返金手続き中です。");
                            }
                        } else if (rolledBack && player.isOnline()) {
                            player.sendMessage(entryGateClosedMessage());
                        } else if (player.isOnline()) {
                            player.sendMessage(
                                    "§e入場結果が不明なため保留しました（自動返金は行いません）。管理者へ連絡してください。");
                        }
                        return;
                    }
                    if (outcome == EntryTeleportOutcome.OUTCOME_UNKNOWN) {
                        // Outcome unknown: ENTERING+PROCESSING stays held — no re-teleport,
                        // no refund, no success confirmation.
                        if (player.isOnline()) {
                            player.sendMessage(
                                    "§e入場結果を確認中のため保留しました（自動再入場・自動返金は行いません）。管理者へ連絡してください。");
                        }
                        return;
                    }
                    if (outcome == EntryTeleportOutcome.TELEPORT_FAILED) {
                        // Definite teleport failure: roll ENTERING back (paid -> COMMITTED so
                        // the compensation path applies exactly once; free -> cancelled-no-charge);
                        // if the rollback itself did not persist, the attempt stays ENTERING
                        // held with no refund claim.
                        boolean rolledBack =
                                !enteringBegun || entryBillingService.abortEntering(runId, uuid);
                        if (rolledBack && paidEntry) {
                            entryBillingService.refundDirect(
                                    runId, uuid, effectiveTier, "raid_join_teleport_failed");
                            if (player.isOnline()) {
                                player.sendMessage("§cレイドへの移動に失敗しました。参加料は返金手続き中です。");
                            }
                        } else if (rolledBack && player.isOnline()) {
                            player.sendMessage("§cレイドへの移動に失敗しました。");
                        } else if (player.isOnline()) {
                            player.sendMessage(
                                    "§e入場結果が不明なため保留しました（自動返金は行いません）。管理者へ連絡してください。");
                        }
                        return;
                    }
                    boolean recorded =
                            entryBillingService.tryRecordJoinedPlayerEntered(
                                    session.runId(), uuid, player.getName(), effectiveTier);
                    // §8.1 (revised): ENTERED alone is not success — the same attempt must also
                    // carry durable stats confirmation and its teleport PROCESSING marker.
                    boolean parentConfirmed =
                            recorded && entryBillingService.isEntryParentConfirmed(runId, uuid);
                    if (!parentConfirmed) {
                        // Teleported, but ENTERED/stats confirmation is held: no success
                        // notification or confirmation, and no automatic re-entry/refund.
                        if (player.isOnline()) {
                            player.sendMessage(
                                    "§e入場しましたが入場記録の確定が保留されました（自動再入場・自動返金は行いません）。管理者へ連絡してください。");
                        }
                        return;
                    }
                    try {
                        AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH4_RAID_ENTER);
                    } catch (Throwable ignored) {
                        // guide is optional; never affect the primary action (non-empty: RaidEmptyCatchGuardTest)
                        plugin.getLogger()
                                .log(Level.FINE, "adventure guide CH4_RAID_ENTER markStep skipped", ignored);
                    }
                    long rem = session.remainingSeconds();
                    player.sendMessage(
                            "§aレイドランに参加しました！runId="
                                    + session.runId()
                                    + " 残り時間: "
                                    + formatDuration(rem));
                    confirmed = true;
                } catch (RuntimeException t) {
                    plugin.getLogger().log(Level.WARNING, "Unexpected /raid join completion failure for " + uuid, t);
                    if (!session.hasParticipated(uuid)) {
                        try {
                            entryBillingService.refundDirect(runId, uuid, effectiveTier, "raid_join_exception_refund");
                        } catch (RuntimeException refundEx) {
                            plugin.getLogger()
                                    .log(Level.WARNING, "Join exception refund failed for " + uuid, refundEx);
                        }
                    }
                } finally {
                    activeJoinInFlight.remove(uuid);
                    notifyConfirmed(onConfirmed, confirmed);
                }
            }));
        } catch (RuntimeException ex) {
            if (!asyncDispatched) {
                activeJoinInFlight.remove(uuid);
            }
            plugin.getLogger().log(Level.WARNING, "Failed dispatching /raid join charge for " + uuid, ex);
            notifyConfirmed(onConfirmed, false);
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
        if (session.state() == RaidRunState.STARTING) {
            // B-230 G7-M40-09: leave during billing/build (before pending-starter enqueue)
            // records durable cancellation intent; when nobody remains, abort to IDLE.
            boolean wasPendingStarter = session.removePendingStarter(uuid);
            boolean wasCandidate = startingCandidates.remove(uuid);
            if (!wasPendingStarter && !wasCandidate) {
                return false;
            }
            String startingRunId = session.runId();
            endPrimaryDefenseAttempt(uuid);
            extractionTracker.reset(uuid);
            worldService.cancelWaiting(uuid);
            if (entryBillingService != null && startingRunId != null) {
                entryBillingService.recordLeaveIntent(startingRunId, uuid);
                // P2-3: leaving during STARTING is a definite non-teleport for a free intent.
                resolveFreeEnteringNotTeleported(startingRunId, uuid, session.tier());
            }
            player.sendMessage("§aレイド開始の待機をキャンセルしました。");
            boolean nobodyLeft =
                    startingCandidates.isEmpty() && session.pendingStartersSnapshot().isEmpty();
            if (nobodyLeft && startingRunId != null) {
                abortStartingRun(startingRunId, "raid_starting_all_left");
            }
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
            pendingBossTomesByPlayer.remove(uuid);
            clearPlayerDownedState(player);
            clearPlayerTacticalState(player);
            clearRaidStatusEffects(player);
            cancelLiftCharge(uuid);
            endPrimaryDefenseAttempt(uuid);
            extractionTracker.reset(uuid);
            removeBossBar(uuid);
            sendHudInactive(player);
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
        startingCandidates.clear();
        stopMobDrops();
        purgeWorldOwnedEntities(world, false);
        RaidTier tier = session.tier();
        RaidTier effectiveTier = tier != null ? tier : RaidTier.TIER_1;
        this.activeRunSeed = seed;
        this.activeMutators = RaidMutator.selectForRun(effectiveTier, seed);
        // B-230: tier-unset builds are T1-equivalent (effectiveTier), including duration.
        int baseDurationSec = effectiveTier.durationSeconds();
        int durationSec = RaidMutator.effectiveDurationSeconds(baseDurationSec, activeMutators);
        long runStartNanos = System.nanoTime();
        if (!session.activate(runStartNanos, durationSec)) {
            this.activeMutators = List.of();
            return false;
        }
        extractionTracker.clear();
        if (mvpTracker != null) {
            mvpTracker.reset();
        }

        int extractCount = plan == null ? 0 : plan.extractPoints().size();
        int partySize = Math.max(1, starters.size());
        resetDefenseAndMutatorTimers(runStartNanos);
        boolean frenzy = activeMutators.contains(RaidMutator.FRENZY);
        boolean eliteSurge = activeMutators.contains(RaidMutator.ELITE_SURGE);
        boolean bloodMoon = activeMutators.contains(RaidMutator.BLOOD_MOON);
        boolean glassCannon = RaidMutator.hasGlassCannon(activeMutators);
        boolean treasureFever = RaidMutator.hasTreasureFever(activeMutators);
        int spawnedMobs = 0;
        RaidMobService mobs = this.mobService;
        if (mobs != null
                && config.mobsEnabled()
                && plan != null
                && plan.layout().floorCount() >= 2) {
            mobs.setRunMutators(frenzy, eliteSurge, bloodMoon, glassCannon);
            spawnedMobs =
                    mobs.spawnPlannedMobs(
                            world,
                            plan.layout(),
                            plan,
                            session.runId(),
                            true,
                            effectiveTier,
                            partySize,
                            frenzy,
                            eliteSurge,
                            bloodMoon,
                            glassCannon);
        }
        RaidBossService bosses = this.bossService;
        if (bosses != null
                && config.mobsEnabled()
                && plan != null
                && plan.layout().floorCount() >= 2) {
            bosses.setRunMutators(frenzy, bloodMoon, glassCannon);
            bosses.spawnBossForRun(
                    world, plan, session.runId(), effectiveTier, partySize, bloodMoon, glassCannon);
        }
        this.openedChestPositions.clear();
        double baseLootMult = lootBonusMultiplier();
        this.initialChestLootMultiplier = baseLootMult;
        RaidGimmickService gimmicks = this.gimmickService;
        if (gimmicks != null && plan != null && plan.layout().floorCount() >= 2) {
            gimmicks.startRun(world, plan, session.runId(), effectiveTier, partySize, seed);
        }
        int spawnedDisplays = 0;
        int plannedDisplays = 0;
        RaidDecorDisplayService decor = this.decorService;
        if (decor != null && plan != null && plan.layout().floorCount() >= 2) {
            spawnedDisplays =
                    decor.spawnForPlan(world, plan, effectiveTier, session.runId(), gimmicks);
            RaidDecorPlan decorPlan = decor.lastPlan();
            plannedDisplays = decorPlan != null ? decorPlan.totalDisplayCount() : 0;
        }
        if (config.customTreasureEnabled() && plan != null && plan.layout().floorCount() >= 2) {
            RaidWave4LootPopulator.populateRunChests(
                    world,
                    plan,
                    session.runId(),
                    effectiveTier,
                    seed,
                    baseLootMult,
                    gimmicks,
                    treasureFever);
            if (gimmicks != null) {
                gimmicks.ensureGuaranteedKeyPresent(world, plan, session.runId(), effectiveTier);
            }
        }
        RaidEncounterService encounters = this.encounterService;
        if (encounters != null && plan != null && plan.layout().floorCount() >= 2) {
            encounters.startRun(
                    world,
                    plan,
                    session.runId(),
                    effectiveTier,
                    partySize,
                    seed,
                    gimmicks,
                    activeMutators);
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
                                + spawnedMobs
                                + " displays="
                                + spawnedDisplays
                                + "/"
                                + plannedDisplays);

        List<UUID> teleportedIds = new ArrayList<>();
        boolean enforcePaidStarter =
                entryBillingService != null && entryBillingService.requiresCharge(effectiveTier);
        // B-271 §8.4: build-complete boundary. Recheck against the stats generation
        // captured at start acceptance (storage keyed by runId); every starter rechecks
        // the gate (same generation, writable ledgers, not shutting down) immediately
        // before its teleport, journals ENTERING (paid or free) for that participant, and
        // only receives the start-success message after ENTERED + stats are durably
        // confirmed below. B-271 §8.4 (revised): a generation change since acceptance
        // therefore closes the gate here instead of being recaptured as the new baseline.
        // Single run-id source for this whole build-ready boundary (billing calls, guards and
        // messages below all use buildRunId; session.runId() remains only as the equality guard).
        String buildRunId = session.runId();
        long acceptedStatsGeneration = expectedStartingGeneration(buildRunId);
        startingStatsGeneration = Long.MIN_VALUE;
        startingStatsGenerationRunId = null;
        for (UUID uuid : starters) {
            Player player = Bukkit.getPlayer(uuid);
            if (enforcePaidStarter && !entryBillingService.isChargedForRun(buildRunId, uuid)) {
                if (player != null && player.isOnline()) {
                    player.sendMessage("§c入場料の決済確認が取れなかったため突入をキャンセルしました。");
                }
                continue;
            }
            if (player == null || !player.isOnline()) {
                // P2-3: this starter was never teleported in this op; resolve a free intent.
                // §8.4 (442df3e2): paid starters record durable non-entry proof at this
                // same observed boundary so a later confirmation may compensate them.
                resolveFreeEnteringNotTeleported(buildRunId, uuid, effectiveTier);
                recordPaidNonEntryProofNeverTeleported(buildRunId, uuid, effectiveTier);
                continue;
            }
            if (!entryGateOpen(acceptedStatsGeneration)
                    || session.generationId() != generationId
                    || !buildRunId.equals(session.runId())) {
                // P2-3: gate closed before any teleport attempt for this starter.
                resolveFreeEnteringNotTeleported(buildRunId, uuid, effectiveTier);
                recordPaidNonEntryProofNeverTeleported(buildRunId, uuid, effectiveTier);
                player.sendMessage(entryGateClosedMessage());
                continue;
            }
            boolean enteringBegun = false;
            if (enforcePaidStarter) {
                enteringBegun = entryBillingService.beginEntering(buildRunId, uuid);
                if (!enteringBegun) {
                    // §8.4 (442df3e2): teleport was not attempted (ENTERING not durable);
                    // record this starter's durable non-entry proof for compensation.
                    recordPaidNonEntryProofNeverTeleported(buildRunId, uuid, effectiveTier);
                    player.sendMessage(
                            "§c入場記録を永続化できないため突入を中止しました。決済分は返金手続き中です。");
                    continue;
                }
            } else if (entryBillingService != null) {
                // B-271 §8.4 (revised): free starters also journal ENTERING (idempotent if
                // already registered at acceptance) immediately before their teleport.
                enteringBegun =
                        entryBillingService.beginFreeEntry(buildRunId, effectiveTier, uuid);
                if (!enteringBegun) {
                    player.sendMessage(
                            "§c入場記録を永続化できないため突入を中止しました。");
                    continue;
                }
            }
            // §8.1/§8.4 (revised): ENTERING is intent only. Journal this stage's durable
            // PROCESSING marker, then adjudicate gate vs handover in the serial boundary and
            // teleport exactly once inside it.
            RaidEntryBillingService.TeleportDispatch dispatch = null;
            if (entryBillingService != null && enteringBegun) {
                java.util.Optional<RaidEntryBillingService.TeleportDispatch> begun =
                        entryBillingService.beginTeleportDispatch(buildRunId, uuid);
                if (begun.isEmpty()) {
                    // Dispatch not durable: teleport definitively never attempted. Roll the
                    // intent back (paid: COMMITTED + non-entry proof for the compensation
                    // below; free: cancelled-no-charge).
                    entryBillingService.abortEntering(buildRunId, uuid);
                    player.sendMessage(
                            enforcePaidStarter
                                    ? "§c入場記録を永続化できないため突入を中止しました。決済分は返金手続き中です。"
                                    : "§c入場記録を永続化できないため突入を中止しました。");
                    continue;
                }
                dispatch = begun.orElseThrow();
            }
            EntryTeleportOutcome outcome =
                    teleportEntryHandover(
                            acceptedStatsGeneration,
                            generationId,
                            dispatch,
                            () -> enterActiveRun(player, world));
            if (outcome == EntryTeleportOutcome.TELEPORTED) {
                teleportedIds.add(uuid);
            } else if (outcome == EntryTeleportOutcome.OUTCOME_UNKNOWN) {
                // Outcome unknown: ENTERING+PROCESSING stays held — no re-teleport, no refund.
                player.sendMessage(
                        "§e入場結果を確認中のため保留しました（自動再入場・自動返金は行いません）。管理者へ連絡してください。");
                continue;
            } else if (outcome == EntryTeleportOutcome.GATE_CLOSED) {
                // Never attempted at the serial boundary: resolve the intent like the
                // pre-teleport gate-closure boundary above.
                resolveFreeEnteringNotTeleported(buildRunId, uuid, effectiveTier);
                recordPaidNonEntryProofNeverTeleported(buildRunId, uuid, effectiveTier);
                if (enteringBegun && entryBillingService != null) {
                    entryBillingService.abortEntering(buildRunId, uuid);
                }
                player.sendMessage(entryGateClosedMessage());
                continue;
            } else {
                // Definite failure: the durable rollback records this starter's
                // authoritative non-entry proof, so the compensation below applies exactly
                // once (if the rollback did not persist, ENTERING stays held, unproven).
                if (enteringBegun) {
                    entryBillingService.abortEntering(buildRunId, uuid);
                }
                player.sendMessage("§cレイドへの移動に失敗しました。");
            }
        }
        int entered = teleportedIds.size();

        if (entered == 0) {
            stopTickTask();
            stopMobDrops();
            clearWave3RunServices();
            RaidRunSession.FinishingSnapshot finishing = session.tryBeginFinishing();
            if (entryBillingService != null && finishing != null) {
                entryBillingService.refundRun(finishing.runId(), "raid_no_entered");
            }
            purgeAfterSettlement(world, finishing != null ? finishing.runId() : null);
            session.finishToIdle();
            return true;
        }
        boolean entryConfirmed;
        if (entryBillingService != null) {
            entryConfirmed =
                    entryBillingService.tryConfirmEnteredAndRefundAbsent(
                            buildRunId, effectiveTier, teleportedIds);
        } else if (statsStore != null) {
            // No billing service bound (fallback): confirm entered stats/CD for all
            // teleported starters in one atomic batch before any start-success message.
            Map<UUID, String> enteredNames = new LinkedHashMap<>(teleportedIds.size());
            for (UUID id : teleportedIds) {
                Player p = Bukkit.getPlayer(id);
                enteredNames.put(
                        id, p != null ? p.getName() : RaidLobbyService.resolvePlayerName(id));
            }
            entryConfirmed =
                    statsStore.tryRecordEnteredBatch(
                            enteredNames,
                            effectiveTier,
                            System.currentTimeMillis(),
                            config.entryCooldownEnabled());
        } else {
            entryConfirmed = true;
        }
        // B-271 §8.4 (442df3e2) + §8.1 (revised): the start-success message fires per participant
        // only after that participant's own parent confirmation — durable ENTERED (WAL) + stats
        // confirmation + teleport PROCESSING marker on the same attempt; ENTERED alone never
        // grants it. Another participant's held/refunded state neither grants nor withholds this
        // notice. Held entries get a held notice instead.
        for (UUID uuid : teleportedIds) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !player.isOnline()) {
                continue;
            }
            boolean thisConfirmed;
            if (entryBillingService != null) {
                thisConfirmed = entryBillingService.isEntryParentConfirmed(buildRunId, uuid);
            } else {
                thisConfirmed = entryConfirmed;
            }
            if (thisConfirmed) {
                try {
                    AdventureGuideSignals.markStep(player, AdventureGuideSteps.CH4_RAID_ENTER);
                } catch (Throwable ignored) {
                    // guide is optional; never affect the primary action (non-empty: RaidEmptyCatchGuardTest)
                    plugin.getLogger()
                            .log(Level.FINE, "adventure guide CH4_RAID_ENTER markStep skipped", ignored);
                }
                player.sendMessage(
                        "§aレイドラン開始！runId="
                                + buildRunId
                                + " seed="
                                + seed
                                + " 制限時間: "
                                + formatDuration(durationSec)
                                + " 抽出ポイント: "
                                + extractCount
                                + "箇所");
            } else {
                player.sendMessage(
                        "§e入場しましたが入場記録の確定が保留されました（自動再入場・自動返金は行いません）。管理者へ連絡してください。");
            }
        }

        if (!activeMutators.isEmpty()) {
            String label = RaidMutator.formatLabel(activeMutators);
            for (UUID memberId : session.activeParticipants()) {
                Player p = Bukkit.getPlayer(memberId);
                if (p != null && p.isOnline()) {
                    p.sendMessage("§5[深層変異] " + label + "（戦利品倍率 +" + (int) Math.round(RaidMutator.bonusMultiplier(activeMutators) * 100.0) + "%）");
                }
            }
        }
        if (downedService != null) {
            downedService.startTask();
        }
        RaidHudBridge hud = this.hudBridge;
        if (hud != null) {
            hud.resetForRun(plan != null ? plan.layout() : null, session.activeParticipants());
            hud.start();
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
        clearWave3RunServices();
        RaidTier buildTier = session.tier();
        RaidRunSession.FinishingSnapshot snap = session.tryBeginFinishing();
        // P2-3: a failed build means no starter was ever teleported; resolve free
        // ENTERING intents (pending starters + candidates) to CANCELLED_NO_CHARGE.
        if (snap != null) {
            java.util.LinkedHashSet<UUID> notTeleported =
                    new java.util.LinkedHashSet<>(snap.pendingStarters());
            notTeleported.addAll(startingCandidates);
            for (UUID starterId : notTeleported) {
                resolveFreeEnteringNotTeleported(snap.runId(), starterId, buildTier);
            }
        }
        try {
            if (entryBillingService != null && snap != null) {
                entryBillingService.refundRun(snap.runId(), "raid_build_failed");
            }
            purgeWorldOwnedEntities(null, false);
        } finally {
            if (snap != null) {
                session.finishToIdle();
            }
        }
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
        // B-230 patrol R3 P1-2: death during a timeout retry window must not strip the
        // retry population or drop held tomes. Capture loot+tomes for the pending draw,
        // strip the live inventory, return the player, and leave the participant SETTLING
        // (no death stats; the timeout settlement records stats exactly once on retry).
        if (isUnsettledTimeoutParticipant(uuid)) {
            clearPlayerDownedState(player);
            cancelLiftCharge(uuid);
            endPrimaryDefenseAttempt(uuid);
            extractionTracker.reset(uuid);
            removeBossBar(uuid);
            sendHudInactive(player);
            RaidBagSoftDep.closeOpenBagOnEntry(player);
            captureQuitPopulation(player, uuid, runId);
            stripNonParticipantOnRecovery(player);
            clearPlayerTacticalState(player);
            resetStatusAfterCancelledDeath(player);
            Location back = worldService.consumeReturnOrDefault(uuid);
            recoverGroundSelfDrops(null, uuid, runId, back, true);
            scheduleReturnTeleport(uuid, back);
            player.sendMessage("§e精算処理中のため、戦利品は精算完了まで保持されます。");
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
            pendingBossTomesByPlayer.remove(uuid);
            clearPlayerDownedState(player);
            cancelLiftCharge(uuid);
            endPrimaryDefenseAttempt(uuid);
            extractionTracker.reset(uuid);
            removeBossBar(uuid);
            sendHudInactive(player);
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
            clearPlayerTacticalState(player);
            resetStatusAfterCancelledDeath(player);
            recoverGroundSelfDrops(
                    null, uuid, (runId != null && !runId.isBlank()) ? runId : null, back, true);

            scheduleReturnTeleport(uuid, back);

            if (claimed) {
                if (statsStore != null && !statsStore.tryRecordDeath(uuid, player.getName())) {
                    // §8.4: death settlement above is already WAL-confirmed; the stats row is
                    // held (write-held) and never re-recorded automatically.
                    plugin.getLogger()
                            .log(
                                    Level.SEVERE,
                                    "Death stats recording held (save refused/failed) runId=" + effectiveRunId);
                }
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
        clearPlayerDownedState(player);
        clearPlayerTacticalState(player);
        clearRaidStatusEffects(player);
        cancelLiftCharge(uuid);
        // B-230 patrol P1-1: held tomes are NOT discarded here. The ACTIVE-quit branch below
        // captures them (with the inventory loot about to be stripped) for a later
        // timeout/shutdown draw; STARTING/non-participant exits discard them explicitly.
        boolean wasPendingStarter = session.removePendingStarter(uuid);
        boolean wasStartingCandidate = startingCandidates.remove(uuid);
        endPrimaryDefenseAttempt(uuid);
        extractionTracker.reset(uuid);
        removeBossBar(uuid);
        sendHudInactive(player);
        RaidBagSoftDep.closeOpenBagOnEntry(player);

        // B-230 G7-M40-09: disconnect during STARTING billing/build records the same
        // cancellation intent as /raid leave; last candidate out aborts the run to IDLE.
        if (session.state() == RaidRunState.STARTING
                && (wasPendingStarter || wasStartingCandidate)) {
            String startingRunId = session.runId();
            if (entryBillingService != null && startingRunId != null) {
                entryBillingService.recordLeaveIntent(startingRunId, uuid);
                // P2-3: quitting during STARTING is a definite non-teleport for a free intent.
                resolveFreeEnteringNotTeleported(startingRunId, uuid, session.tier());
            }
            if (startingCandidates.isEmpty()
                    && session.pendingStartersSnapshot().isEmpty()
                    && startingRunId != null) {
                abortStartingRun(startingRunId, "raid_starting_all_left_on_quit");
            }
            pendingBossTomesByPlayer.remove(uuid);
            pendingQuitCaptures.remove(uuid);
            return;
        }

        // B-230 patrol R3 P1-2: disconnect during a timeout/shutdown retry window must not
        // fall into the non-participant strip (which would delete the retry population and
        // deliver/drop tomes directly). Capture the population and leave the participant
        // SETTLING so the pending retry draws it exactly once.
        if (isUnsettledTimeoutParticipant(uuid)) {
            String retryRunId = session.runId();
            captureQuitPopulation(player, uuid, retryRunId);
            stripNonParticipantOnRecovery(player);
            Location back = worldService.consumeReturnOrDefault(uuid);
            mergeAndPersistPendingRecovery(uuid, back, retryRunId, List.of());
            return;
        }

        String runId = session.runId();
        if (runId != null && session.tryBeginSettlement(uuid, runId)) {
            if (session.activeParticipants().isEmpty()) {
                stopMobDrops();
            }
            try {
                CapturedSlots captured = captureSlots(player, runId, false);
                // B-230 patrol P1-1: capture current-run loot + held tomes before the quit
                // strip removes them from the live inventory. They join the run's later
                // timeout/shutdown 50% draw (once) instead of being lost with the tomes.
                // Death/voluntary leave do not capture (they remain total loss).
                captureQuitPopulation(captured, uuid, runId);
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
            // Non-participant in the raid world: preserve held tomes of this run immediately
            // instead of discarding them (disconnect must not silently lose tomes).
            if (runId != null && !heldBossTomesForRun(uuid, runId).isEmpty()) {
                deliverExtractedPendingBossTomes(player, uuid, runId, back);
            } else {
                pendingBossTomesByPlayer.remove(uuid);
            }
            pendingQuitCaptures.remove(uuid);
            recoverGroundSelfDrops(null, uuid, runId, back, false);
        } else {
            pendingBossTomesByPlayer.remove(uuid);
        }
    }

    /**
     * Ledger-independent login rescue (safe while the B-271 publication gate is closed):
     * pending-residue redelivery, non-participant raid-item stripping, and pending-recovery
     * reconciliation to a safe location. It never touches the stats/billing ledgers and never
     * starts a charge, entry, or entry-success notification.
     */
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
                            // B-251: ログイン時に保留中の残滓を再配送する（参加状態によらず）。
                            deliverPendingResidueOnJoin(online);
                            if (!session.isParticipant(uuid)) {
                                clearPlayerDownedState(online);
                                clearPlayerTacticalState(online);
                                clearRaidStatusEffects(online);
                                stripNonParticipantOnRecovery(online);
                                sendHudInactive(online);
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
        // B-251 安全側仕様: 強制停止（shutdown）時はレイド残滓の MVP 特典（+1）を付与しない。
        // 停止中に精算順序が崩れて二重付与・誤付与になるのを避けるため、基本付与もここでは行わない。
        // B-230統合: shutdown同期精算は finalizeTimeoutRun(shutdownContext=true) 経由となり、
        // そこでも特典付与は抑止される（未精算で再試行待ちの場合はそもそも確定しない）。
        // §8.1 (revised): publish shutdown under the teleport handover lock so an entry teleport
        // is either fully adjudicated+invoked before shutdown or refused as never-attempted.
        synchronized (teleportHandoverLock) {
            shuttingDown = true;
        }
        stopMobDrops();
        stopTickTask();
        clearAllBossBars();
        stopHudAndSendInactive();

        RaidRunSession.FinishingSnapshot finishing = session.tryBeginFinishing();
        boolean timeoutUnsettled = false;
        if (finishing != null) {
            if (entryBillingService != null) {
                entryBillingService.refundRun(finishing.runId(), "raid_shutdown_unentered");
            }
            for (UUID starter : finishing.pendingStarters()) {
                // P2-3: pending starters were never teleported; resolve a free intent.
                resolveFreeEnteringNotTeleported(finishing.runId(), starter, session.tier());
                try {
                    worldService.cancelWaiting(starter);
                } catch (Throwable ex) {
                    plugin.getLogger()
                            .log(Level.WARNING, "Failed cancelling starter " + starter, ex);
                }
            }
            // B-230 patrol P1-1: shutdown settles EXACTLY like timeout (same durable 50%
            // retention plan incl. held tomes, stats once, online/offline parity) instead of
            // the old 100% strip. Disconnect-captured participants sweep in afterwards.
            // B-230 patrol R2 P1-1: any preservation failure leaves the run FINISHING with
            // SETTLING participants and held maps intact for retry (never silently dropped).
            double shutdownKeepRatio = config.timeoutKeepRatio();
            timeoutUnsettled = settleTimeoutParticipants(finishing.runId(), shutdownKeepRatio, true);
            timeoutUnsettled |= settlePendingQuitCaptures(finishing.runId(), shutdownKeepRatio);
            if (timeoutUnsettled) {
                plugin.getLogger()
                        .severe(
                                "Shutdown settlement incomplete for run="
                                        + finishing.runId()
                                        + "; keeping session FINISHING and held loot/tomes for retry");
                timeoutUnsettled =
                        syncRetryTimeoutSettlement(finishing.runId(), shutdownKeepRatio, true);
            }
        } else if (session.state() == RaidRunState.FINISHING && session.runId() != null) {
            // B-230 patrol R3 P1-1: already FINISHING with unsettled (SETTLING) participants
            // from a timeout retry window. tryBeginFinishing returned null, but shutdown must
            // still synchronously re-drive the settlement instead of clearing held state.
            String finishingRunId = session.runId();
            plugin.getLogger()
                    .info(
                            "Shutdown found FINISHING unsettled run="
                                    + finishingRunId
                                    + "; retrying settlement synchronously");
            timeoutUnsettled =
                    syncRetryTimeoutSettlement(finishingRunId, config.timeoutKeepRatio(), true);
            if (timeoutUnsettled) {
                plugin.getLogger()
                        .severe(
                                "Shutdown settlement still incomplete for run="
                                        + finishingRunId
                                        + "; keeping session FINISHING and held loot/tomes intact");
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
                    clearPlayerDownedState(online);
                    clearPlayerTacticalState(online);
                    clearRaidStatusEffects(online);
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
        if (!timeoutUnsettled) {
            clearWave3RunServices();
            purgeAfterSettlement(null, finishing != null ? finishing.runId() : null);
        }
        if (!persistRecoveries()) {
            plugin.getLogger().severe("Failed persisting pending-recoveries.yml during shutdown");
        }
        // B-251: 残滓ストアも recoveries 永続化の直後に flush する。B-230 の fail-closed
        // 条件（finishing != null && !timeoutUnsettled のときのみ finishToIdle）は維持し、
        // flush は未精算時でも既付与分を保存するため無条件に行う（新規付与は行わない）。
        if (residueService != null) {
            try {
                residueService.flush();
            } catch (Throwable ex) {
                plugin.getLogger().log(Level.WARNING, "Failed flushing raid-residue.yml during shutdown", ex);
            }
        }
        if (finishing != null && !timeoutUnsettled) {
            session.finishToIdle();
            clearPendingTimeoutRetry();
        }
        extractionTracker.clear();
        // B-230 G7-M40-09: extraction delivery sequence must not leak across runs/shutdown.
        deliveredExtractSlotSeq.clear();
        clearStartingRunState();
        clearAllPrimaryDefenseAttempts();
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
        if (mvpTracker != null) {
            mvpTracker.recordParticipant(uuid, player.getName());
        }
        extractionTracker.reset(uuid);
        RaidHudBridge hud = this.hudBridge;
        if (hud != null) {
            RaidBuildPlan plan = worldService.currentBuildPlan();
            if (plan != null) {
                hud.markVisited(uuid, plan.layout().entrance());
            }
        }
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
        tickMutators(nowNanos);
        RaidEncounterService encounters = this.encounterService;
        if (encounters != null) {
            World raidWorld = worldService.raidWorldOrNull();
            encounters.tickEncounters(raidWorld);
            RaidBuildPlan plan = worldService.currentBuildPlan();
            RaidLayout layout = plan != null ? plan.layout() : null;
            if (layout != null && raidWorld != null) {
                int threat =
                        computeCurrentThreatPercent(
                                remaining,
                                session.durationSeconds(),
                                layout,
                                session.activeParticipants());
                encounters.maybeSpawnAbyssHunter(
                        raidWorld, layout, session.activeParticipants(), threat, nowNanos);
            }
        }

        for (UUID uuid : session.activeParticipants()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !player.isOnline()) {
                endPrimaryDefenseAttempt(uuid);
                extractionTracker.reset(uuid);
                continue;
            }
            showOrUpdateBossBar(player, remaining);
            if (player.isDead() || !worldService.isInRaid(player)) {
                endPrimaryDefenseAttempt(uuid);
                extractionTracker.reset(uuid);
                continue;
            }
            Location loc = player.getLocation();
            int floor = worldService.floorAtX(loc.getX());
            if (downedService != null && downedService.isDowned(uuid)) {
                endPrimaryDefenseAttempt(uuid);
                extractionTracker.reset(uuid);
                continue;
            }
            if (gimmickService != null) {
                RaidCell currentCell = resolveCellAt(loc);
                if (currentCell != null) {
                    gimmickService.onPlayerAtCell(player.getWorld(), currentCell, player);
                }
            }
            if (!extractionTracker.isInProgress(uuid)
                    && isInsideSecondaryPoint(floor, loc, points)
                    && gimmickService != null
                    && !gimmickService.canAccessSecondaryExtract(floor, player)) {
                long warnUntil = secondaryGateWarnUntilNanos.getOrDefault(uuid, 0L);
                if (nowNanos >= warnUntil) {
                    secondaryGateWarnUntilNanos.put(uuid, nowNanos + 3_000_000_000L);
                    player.sendMessage(
                            "§e予備脱出は未解放です（ブレーカー起動、または予備脱出を右クリックしてレイド鍵を消費）。通過だけでは鍵は消費されません。");
                    RaidActionBarCompat.show("FuguRaid", player,
                            Component.text("予備脱出未解放（右クリックで鍵消費可）", NamedTextColor.YELLOW));
                }
                continue;
            }
            RaidExtractionTracker.Update update =
                    extractionTracker.update(
                            uuid, floor, loc.getX(), loc.getY(), loc.getZ(), nowNanos, points);
            switch (update.status()) {
                case IN_PROGRESS -> {
                    if (update.point() != null && !update.point().isSecondary()) {
                        handlePrimaryDefenseTick(player, update, nowNanos);
                        RaidActionBarCompat.show("FuguRaid", player,
                                Component.text(
                                        "防衛抽出中… 残り " + update.remainingSeconds() + " 秒",
                                        NamedTextColor.RED));
                    } else {
                        RaidActionBarCompat.show("FuguRaid", player,
                                Component.text(
                                        "抽出中… 残り " + update.remainingSeconds() + " 秒",
                                        NamedTextColor.GREEN));
                    }
                }
                case INTERRUPTED -> {
                    endPrimaryDefenseAttempt(uuid);
                    RaidActionBarCompat.show("FuguRaid", player,
                            Component.text("抽出エリアから離れたため中断しました", NamedTextColor.YELLOW));
                }
                case COMPLETED -> settleExtract(player, update.point());
                case IDLE -> {
                    // Outside extraction zone
                }
            }
        }
    }

    void settleExtract(Player player, RaidExtractPoint point) {
        UUID uuid = player.getUniqueId();
        // B-230 §3.2: extraction completion ends this player's attempt (safe-zone release
        // restores when it was the EXIT's last attempt; wave mobs are cleaned up).
        endPrimaryDefenseAttempt(uuid);
        if (!player.isOnline() || player.isDead() || !worldService.isInRaid(player)) {
            extractionTracker.reset(uuid);
            return;
        }
        String runId = session.runId();
        if (runId == null || !session.tryBeginSettlement(uuid, runId)) {
            extractionTracker.reset(uuid);
            return;
        }
        boolean committed = false;
        try {
            cancelLiftCharge(uuid);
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
            clearPlayerDownedState(player);
            clearPlayerTacticalState(player);
            clearRaidStatusEffects(player);
            long extractedCoins = sumCarriedLootCoins(captured, runId, minorPerCoin());
            if (mvpTracker != null) {
                mvpTracker.recordExtractedCoins(uuid, player.getName(), extractedCoins);
            }
            RaidTier extractTier = session.tier() != null ? session.tier() : RaidTier.TIER_1;
            if (combatSoftDep != null) {
                combatSoftDep.grantExtractionBonus(uuid, extractTier);
            }
            boolean extractionRecorded = true;
            if (statsStore != null) {
                int clearSec = (int) Math.max(1L, (System.nanoTime() - session.startNanos()) / 1_000_000_000L);
                extractionRecorded =
                        statsStore.tryRecordExtraction(
                                uuid, player.getName(), extractTier, clearSec, extractedCoins);
                if (!extractionRecorded) {
                    // §8.4: extraction settlement was confirmed by the recovery WAL above
                    // (order unchanged); only the stats row is held, never re-recorded.
                    plugin.getLogger()
                            .log(
                                    Level.SEVERE,
                                    "Extraction stats recording held (save refused/failed) runId=" + runId);
                }
            }
            extractionTracker.reset(uuid);
            removeBossBar(uuid);
            sendHudInactive(player);
            RaidBagSoftDep.closeOpenBagOnEntry(player);

            applySlotMutations(player, captured.originals(), plan.nonTransientMutations());
            applyTransientMovesToStorage(player, captured.originals(), plan.transientToStorage());
            applySlotMutations(player, captured.originals(), plan.transientUpdates());
            player.closeInventory();

            deliverExtractedPendingBossTomes(player, uuid, runId, back);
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
            if (!extractionRecorded) {
                player.sendMessage("§e戦績の記録は保留されました（管理者へ連絡してください）。");
            }
            grantResidueOnExtract(player, runId, extractTier);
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

    private void grantResidueOnExtract(Player player, String runId, RaidTier tier) {
        RaidResidueService service = this.residueService;
        if (service == null || player == null) {
            return;
        }
        try {
            // settleExtract の確定点（committed）到達後のため精算結果は EXTRACTED として扱う。
            service.grantBaseOnExtracted(
                    player, runId, RaidResidueRules.effectiveTier(tier), RaidParticipantState.EXTRACTED);
        } catch (Throwable ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "Failed granting raid boss residue player="
                                    + player.getName()
                                    + " runId="
                                    + runId,
                            ex);
        }
    }

    private void grantResidueMvpBonusIfExtracted(String runId, RaidTier tier) {
        RaidResidueService service = this.residueService;
        RaidMvpTracker tracker = this.mvpTracker;
        if (service == null || tracker == null || runId == null || runId.isBlank()) {
            return;
        }
        // ティア既定補完は基本付与側（settleExtract の extractTier）と同一規約に統一する。
        RaidTier effectiveTier = RaidResidueRules.effectiveTier(tier);
        try {
            // 表示MVP（ダメージ/お宝/救助・同一人物は1回）のうち脱出成功した人だけが対象。
            // 表示と付与対象は同一の summarize() 結果が単一情報源。
            List<UUID> recipients =
                    RaidResidueRules.bonusRecipients(tracker.summarize(), session::participantState);
            for (UUID mvpId : recipients) {
                try {
                    service.grantMvpBonus(runId, effectiveTier, mvpId, true);
                } catch (Throwable ex) {
                    // 1人の失敗で他のMVPへの付与を止めない。
                    plugin.getLogger()
                            .log(
                                    Level.WARNING,
                                    "Failed granting raid residue MVP bonus runId="
                                            + runId
                                            + " mvp="
                                            + mvpId,
                                    ex);
                }
            }
        } catch (Throwable ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "Failed granting raid residue MVP bonus runId=" + runId, ex);
        }
    }

    private void deliverPendingResidueOnJoin(Player player) {
        RaidResidueService service = this.residueService;
        if (service == null || player == null) {
            return;
        }
        try {
            service.deliverPending(player);
        } catch (Throwable ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "Failed delivering pending raid residue player=" + player.getName(),
                            ex);
        }
    }

    private void endRunTimeout() {
        RaidRunSession.FinishingSnapshot finishing = session.tryBeginFinishing();
        if (finishing == null) {
            return;
        }
        cancelAllRunLiftCharges();
        stopMobDrops();
        stopTickTask();
        extractionTracker.clear();

        if (entryBillingService != null) {
            entryBillingService.refundRun(finishing.runId(), "raid_admin_or_timeout_cancel");
        }
        for (UUID starter : finishing.pendingStarters()) {
            // P2-3: pending starters were never teleported; resolve a free intent.
            resolveFreeEnteringNotTeleported(finishing.runId(), starter, session.tier());
            worldService.cancelWaiting(starter);
            Player p = Bukkit.getPlayer(starter);
            if (p != null && p.isOnline()) {
                p.sendMessage("§eレイド開始がキャンセルされました。");
            }
        }

        double keepRatio = config.timeoutKeepRatio();
        boolean anyUnsettled = settleTimeoutParticipants(finishing.runId(), keepRatio, false);
        // Disconnect-captured participants (QUIT earlier in this run) join the same draw.
        anyUnsettled |= settlePendingQuitCaptures(finishing.runId(), keepRatio);
        if (anyUnsettled) {
            // B-230 patrol R2 P1-1 fail-closed: do NOT complete TIMED_OUT, clear held maps,
            // purge, or return to IDLE. Participants stay SETTLING and retry re-drives them.
            plugin.getLogger()
                    .severe(
                            "Timeout settlement incomplete for run="
                                    + finishing.runId()
                                    + "; keeping session FINISHING and held loot/tomes for retry");
            beginTimeoutRetry(finishing.runId(), keepRatio, false);
            return;
        }
        finalizeTimeoutRun(finishing.runId(), false);
    }

    /**
     * Settles every ACTIVE/SETTLING participant of {@code runId} under the timeout rule.
     * Participants whose preservation failed stay SETTLING (never completed as TIMED_OUT).
     *
     * @return {@code true} if any participant remains unsettled
     */
    private boolean settleTimeoutParticipants(String runId, double keepRatio, boolean shutdownContext) {
        Set<UUID> targets = new LinkedHashSet<>(session.activeParticipants());
        targets.addAll(session.settlingParticipants());
        boolean anyUnsettled = false;
        for (UUID uuid : targets) {
            if (!settleTimeoutParticipant(uuid, runId, keepRatio, shutdownContext)) {
                anyUnsettled = true;
            }
        }
        return anyUnsettled;
    }

    private boolean settleTimeoutParticipant(
            UUID uuid, String runId, double keepRatio, boolean shutdownContext) {
        boolean begun;
        if (session.participantState(uuid) == RaidParticipantState.SETTLING) {
            begun = true;
        } else {
            begun = session.tryBeginSettlement(uuid, runId);
        }
        if (!begun) {
            return true;
        }
        boolean handled = false;
        try {
            removeBossBar(uuid);
            Player player = Bukkit.getPlayer(uuid);
            if (player == null) {
                handled = settleTimeoutForOfflineParticipant(uuid, runId, keepRatio);
            } else {
                RaidBagSoftDep.closeOpenBagOnEntry(player);
                handled = settleTimeoutForPlayer(player, runId, keepRatio, shutdownContext);
                if (handled && shutdownContext && player.isOnline()) {
                    player.sendMessage("§eサーバー停止のためレイドを安全終了し、元の位置へ戻しました。");
                }
            }
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "Error settling timeout for participant: " + uuid,
                            ex);
        }
        if (handled) {
            session.completeSettlement(uuid, runId, RaidParticipantState.TIMED_OUT);
        }
        return handled;
    }

    private void finalizeTimeoutRun(String runId, boolean shutdownContext) {
        try {
            if (!shutdownContext) {
                broadcastMvpSummary(session.tier(), runId);
                // B-251（B-230統合）: 残滓MVP特典は精算確定時（本finalize）のみに付与する。
                // 未精算で再試行待ち（beginTimeoutRetry）の間はここに到達しないため付与されず、
                // shutdownContext（shutdown同期精算）では付与しない。対象はEXTRACTEDの
                // 表示MVPのみで、helper側の bonusRecipients が担保する。
                grantResidueMvpBonusIfExtracted(runId, session.tier());
            }
            clearAllBossBars();
            stopHudAndSendInactive();
            clearWave3RunServices();
            purgeAfterSettlement(null, runId);
        } finally {
            session.finishToIdle();
            clearPendingTimeoutRetry();
        }
    }

    private void beginTimeoutRetry(String runId, double keepRatio, boolean shutdownContext) {
        pendingTimeoutRunId = runId;
        pendingTimeoutKeepRatio = keepRatio;
        pendingTimeoutShutdownContext = shutdownContext;
        if (timeoutRetryTask != null) {
            return;
        }
        try {
            if (Bukkit.getServer() != null && Bukkit.getScheduler() != null) {
                timeoutRetryTask =
                        Bukkit.getScheduler()
                                .runTaskTimer(plugin, this::retryUnsettledTimeoutSettlements, 100L, 100L);
            }
        } catch (RuntimeException | LinkageError ex) {
            timeoutRetryTask = null;
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "Timeout retry scheduling unavailable; settlement remains pending for manual retry",
                            ex);
        }
    }

    private void clearPendingTimeoutRetry() {
        pendingTimeoutRunId = null;
        BukkitTask task = timeoutRetryTask;
        timeoutRetryTask = null;
        if (task != null) {
            try {
                task.cancel();
            } catch (RuntimeException | LinkageError ignored) {
                // Scheduler teardown race.
            }
        }
    }

    /**
     * Re-drives a fail-closed timeout/shutdown settlement. Returns {@code true} when nothing
     * remains unsettled (run finalized to IDLE). Package-private for tests/ops retry.
     */
    boolean retryUnsettledTimeoutSettlements() {
        String runId = pendingTimeoutRunId;
        if (runId == null || !runId.equals(session.runId())) {
            clearPendingTimeoutRetry();
            return true;
        }
        boolean anyUnsettled =
                settleTimeoutParticipants(runId, pendingTimeoutKeepRatio, pendingTimeoutShutdownContext);
        anyUnsettled |= settlePendingQuitCaptures(runId, pendingTimeoutKeepRatio);
        if (anyUnsettled) {
            return false;
        }
        finalizeTimeoutRun(runId, pendingTimeoutShutdownContext);
        return true;
    }

    /**
     * B-230 patrol R3 P1-1: synchronous bounded retry used by shutdown (the 5s scheduler
     * never fires during disable). Registers the pending retry context, then re-drives the
     * settlement up to 3 immediate rounds. Returns {@code true} if still unsettled.
     */
    private boolean syncRetryTimeoutSettlement(String runId, double keepRatio, boolean shutdownContext) {
        beginTimeoutRetry(runId, keepRatio, shutdownContext);
        for (int attempt = 0; attempt < 3; attempt++) {
            if (retryUnsettledTimeoutSettlements()) {
                return false;
            }
        }
        return true;
    }

    /** True while {@code uuid} is an unsettled (SETTLING) participant of a FINISHING run. */
    private boolean isUnsettledTimeoutParticipant(UUID uuid) {
        return uuid != null
                && session.state() == RaidRunState.FINISHING
                && session.participantState(uuid) == RaidParticipantState.SETTLING;
    }

    /**
     * Captures current-run loot clones + held tomes of {@code uuid} into {@link QuitCapture}
     * (moving tomes out of the held map) without touching session settlement state. Used by
     * disconnect/death during a timeout retry window so the retry population is preserved.
     */
    private void captureQuitPopulation(Player player, UUID uuid, String runId) {
        CapturedSlots captured = captureSlots(player, runId, false);
        captureQuitPopulation(captured, uuid, runId);
    }

    private void captureQuitPopulation(CapturedSlots captured, UUID uuid, String runId) {
        List<ItemStack> quitLoot = new ArrayList<>();
        List<Integer> quitSlotIndices = new ArrayList<>();
        for (RaidSettlementPlanner.SlotInput input : captured.inputs()) {
            if (input != null
                    && input.kind() == RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT
                    && input.amount() > 0) {
                ItemStack orig = captured.originals().get(input.slotIndex());
                if (orig != null && !orig.getType().isAir()) {
                    quitLoot.add(orig.clone());
                    // Slot indices are recorded so captured loot reuses the SAME retention
                    // unit keys (invslot:<slot>) as the pre-quit inventory draw — a plan
                    // persisted by an earlier failed attempt must apply to the capture on retry.
                    quitSlotIndices.add(input.slotIndex());
                }
            }
        }
        List<PendingBossTome> held = heldBossTomesForRun(uuid, runId);
        if (!quitLoot.isEmpty() || !held.isEmpty()) {
            pendingQuitCaptures.put(
                    uuid, new QuitCapture(runId, List.copyOf(quitLoot), List.copyOf(quitSlotIndices), held));
            pendingBossTomesByPlayer.remove(uuid);
        }
    }

    /** Retention unit key for a captured loot stack (stable across online/offline attempts). */
    private static String quitLootKey(QuitCapture capture, int index) {
        if (capture != null
                && capture.lootSlotIndices() != null
                && index >= 0
                && index < capture.lootSlotIndices().size()) {
            return timeoutSlotKey(capture.lootSlotIndices().get(index));
        }
        return timeoutSlotKey(-1000 - index);
    }

    /** Held boss tomes for this run (snapshot; caller decides when the entry is dropped). */
    private List<PendingBossTome> heldBossTomesForRun(UUID uuid, String runId) {
        List<PendingBossTome> held = pendingBossTomesByPlayer.get(uuid);
        if (held == null || held.isEmpty()) {
            return List.of();
        }
        List<PendingBossTome> snapshot;
        synchronized (held) {
            snapshot = List.copyOf(held);
        }
        List<PendingBossTome> mine = new ArrayList<>();
        for (PendingBossTome entry : snapshot) {
            if (entry != null && runId.equals(entry.runId()) && entry.tome() != null
                    && !entry.tome().getType().isAir()) {
                mine.add(entry);
            }
        }
        return mine;
    }

    private static String timeoutSlotKey(int slotIndex) {
        return "invslot:" + slotIndex;
    }

    private static String timeoutTomeKey(int tomeIndex) {
        return "tome:" + tomeIndex;
    }

    private long estimateTomeCoins(List<PendingBossTome> tomes, RaidRecoveryReconciler.TimeoutRetentionPlan plan) {
        long sum = 0L;
        long scale = Math.max(1L, minorPerCoin());
        for (int i = 0; i < tomes.size(); i++) {
            int kept = plan.keptFor(timeoutTomeKey(i));
            if (kept <= 0) {
                continue;
            }
            ItemStack tome = tomes.get(i).tome();
            long minor = RaidArtifactItems.readAnyArtifactValueMinor(tome);
            double unitCoins =
                    minor > 0L ? (minor / (double) scale) : RaidTreasureGenerator.oracleUnitPrice(tome.getType());
            sum += Math.round(unitCoins * kept);
        }
        return sum;
    }

    /**
     * Delivers the plan-kept portion of held boss tomes (timeout settlement) exclusively via
     * capture (mailbox WAL intent first, then recovery-store persist by the caller). Direct
     * inventory delivery was removed (B-230 patrol R2 P1-2): a direct addItem cannot be rolled
     * back when the subsequent persist fails, which would duplicate tomes on retry. Captured
     * tomes reconcile into the inventory on return (online) or via mailbox claim (offline);
     * retries replay the same idempotency keys and never double-grant.
     */
    private void deliverKeptBossTomesForTimeout(
            Player player,
            UUID uuid,
            String runId,
            List<PendingBossTome> heldTomes,
            RaidRecoveryReconciler.TimeoutRetentionPlan retentionPlan,
            List<StoredPendingItem> pendingItems) {
        for (int i = 0; i < heldTomes.size(); i++) {
            int kept = retentionPlan.keptFor(timeoutTomeKey(i));
            if (kept <= 0) {
                continue;
            }
            ItemStack cleanTome = heldTomes.get(i).tome().clone();
            RaidLootTag.clearToVanilla(cleanTome);
            cleanTome.setAmount(kept);
            captureTimeoutTomeDelivery(uuid, runId, i, 0, cleanTome, pendingItems);
        }
    }

    private void captureTimeoutTomeDelivery(
            UUID uuid,
            String runId,
            int tomeIndex,
            int partIndex,
            ItemStack stack,
            List<StoredPendingItem> pendingItems) {
        captureTimeoutItemDelivery(
                uuid, runId, "timeout_tome", "tome" + tomeIndex + "_" + partIndex, stack, pendingItems);
    }

    /** Serializes a kept timeout item and delivers it via mailbox, capturing non-DELIVERED outcomes. */
    private void captureTimeoutItemDelivery(
            UUID uuid,
            String runId,
            String deliveryType,
            String keyPart,
            ItemStack stack,
            List<StoredPendingItem> pendingItems) {
        int count = Math.max(1, stack.getAmount());
        String key = RaidMailboxFallback.buildIdempotencyKey(runId, uuid, deliveryType, keyPart);
        String b64;
        try {
            b64 = Base64.getEncoder().encodeToString(stack.serializeAsBytes());
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "Failed serializing kept timeout item key=" + key, ex);
            return;
        }
        DeliveryOutcome outcome = mailboxFallback.deliverByKey(uuid, key, b64, count);
        if (outcome == DeliveryOutcome.DELIVERED) {
            return;
        }
        pendingItems.add(
                new StoredPendingItem(
                        key, b64, count, outcome == DeliveryOutcome.OUTCOME_UNKNOWN, false, 0));
    }

    /** Serializes a preserved item for the recovery store, or {@code null} if it cannot be serialized. */
    private StoredPendingItem serializePreservedItem(
            UUID uuid, String runId, String type, String keyPart, ItemStack stack, boolean overworld) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return null;
        }
        String key = RaidMailboxFallback.buildIdempotencyKey(runId, uuid, type, keyPart);
        try {
            String b64 = Base64.getEncoder().encodeToString(stack.serializeAsBytes());
            return new StoredPendingItem(key, b64, Math.max(1, stack.getAmount()), false, overworld, 0);
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(
                            Level.WARNING,
                            "Failed serializing preserved timeout item key=" + key + "; preservation aborts fail-closed",
                            ex);
            return null;
        }
    }

    /**
     * Applies the single durable timeout/shutdown settlement. Returns {@code true} when the
     * settlement was applied (or safely preserved to the recovery store after a retention-plan
     * failure); {@code false} when preservation also failed and the inventory/held tomes are
     * left untouched (fail-closed: nothing deleted, player not returned by this path).
     */
    private boolean settleTimeoutForPlayer(
            Player player, String runId, double keepRatio, boolean shutdownContext) {
        UUID uuid = player.getUniqueId();
        boolean online = player.isOnline();
        // B-230 §3.3: held boss tomes join the same 50% retention draw (never dropped here).
        List<PendingBossTome> heldTomes = heldBossTomesForRun(uuid, runId);
        // B-230 patrol R3 P1-2: a disconnect/death capture from the retry window rejoins the
        // same draw even when a Player object is present again at retry time.
        QuitCapture quitCapture = pendingQuitCaptures.get(uuid);
        List<ItemStack> capturedLoot = List.of();
        List<PendingBossTome> allTomes = new ArrayList<>(heldTomes);
        if (quitCapture != null && runId.equals(quitCapture.runId())) {
            capturedLoot = quitCapture.lootStacks();
            allTomes.addAll(0, quitCapture.tomes());
        }
        boolean wasDowned = downedService != null && downedService.isDowned(uuid);
        clearPlayerDownedState(player);
        clearPlayerTacticalState(player);
        clearRaidStatusEffects(player);
        if (wasDowned) {
            restoreFullHealth(player);
        }
        CapturedSlots captured = captureSlots(player, runId, true);
        String settlementId = RaidRecoveryReconciler.buildTimeoutSettlementId(runId, uuid, "timeout");
        boolean alreadyApplied = timeoutRetentionStore.isApplied(settlementId);
        // When a quit/death capture exists it is the authoritative loot population (the live
        // inventory was stripped at capture time); counting inventory CURRENT loot again under
        // the same invslot keys would double-deliver on retry.
        boolean captureHasLoot = !capturedLoot.isEmpty();
        List<RaidRecoveryReconciler.RetentionUnit> units = new ArrayList<>();
        for (RaidSettlementPlanner.SlotInput input : captured.inputs()) {
            if (!captureHasLoot
                    && input != null
                    && input.kind() == RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT
                    && input.amount() > 0) {
                units.add(
                        new RaidRecoveryReconciler.RetentionUnit(
                                timeoutSlotKey(input.slotIndex()), input.amount(), true));
            }
        }
        for (int i = 0; i < capturedLoot.size(); i++) {
            units.add(
                    new RaidRecoveryReconciler.RetentionUnit(
                            quitLootKey(quitCapture, i),
                            Math.max(1, capturedLoot.get(i).getAmount()),
                            true));
        }
        for (int i = 0; i < allTomes.size(); i++) {
            units.add(
                    new RaidRecoveryReconciler.RetentionUnit(
                            timeoutTomeKey(i), Math.max(1, allTomes.get(i).tome().getAmount()), true));
        }
        RaidRecoveryReconciler.TimeoutRetentionPlan retentionPlan;
        try {
            // Persist-before-apply, drawn exactly once (no re-draw on re-login/restart).
            retentionPlan =
                    RaidRecoveryReconciler.planTimeoutRetentionOnce(
                            settlementId, units, keepRatio, timeoutRandom, timeoutRetentionStore);
        } catch (IllegalStateException ex) {
            plugin.getLogger()
                    .log(
                            Level.SEVERE,
                            "Timeout retention plan could not be persisted for " + settlementId
                                    + "; preserving all loot/tomes to the recovery store instead of applying an undurable draw",
                            ex);
            return preserveAllOnRetentionFailure(player, uuid, runId, captured, allTomes, capturedLoot);
        }
        Map<Integer, Integer> keptBySlot = new HashMap<>();
        for (RaidSettlementPlanner.SlotInput input : captured.inputs()) {
            if (!captureHasLoot
                    && input != null
                    && input.kind() == RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT) {
                keptBySlot.put(
                        input.slotIndex(), retentionPlan.keptFor(timeoutSlotKey(input.slotIndex())));
            }
        }
        List<StoredPendingItem> pendingItems = new ArrayList<>();
        RaidSettlementPlanner.TimeoutPlan plan =
                RaidSettlementPlanner.planTimeoutWithKeptSplits(
                        captured.inputs(),
                        keptBySlot,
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
        long capturedKeptCoins = 0L;
        {
            long scale = Math.max(1L, minorPerCoin());
            for (int i = 0; i < capturedLoot.size(); i++) {
                int kept = retentionPlan.keptFor(quitLootKey(quitCapture, i));
                if (kept <= 0) {
                    continue;
                }
                ItemStack clean = capturedLoot.get(i).clone();
                RaidLootTag.clearToVanilla(clean);
                clean.setAmount(kept);
                captureTimeoutItemDelivery(uuid, runId, "timeout_loot", "q" + i + "_0", clean, pendingItems);
                long minor = RaidArtifactItems.readAnyArtifactValueMinor(capturedLoot.get(i));
                double unitCoins =
                        minor > 0L ? (minor / (double) scale) : RaidTreasureGenerator.oracleUnitPrice(clean.getType());
                capturedKeptCoins += Math.round(unitCoins * kept);
            }
        }
        deliverKeptBossTomesForTimeout(player, uuid, runId, allTomes, retentionPlan, pendingItems);

        // B-230 patrol R3 P2: peek the return location first; it is consumed only on the
        // successful return path below, so a failed settlement keeps it for the retry.
        Location back = worldService.peekReturnOrDefault(uuid);
        // B-230 patrol R2 P1-2 ordering: persist captures BEFORE any inventory mutation or
        // held-tome removal. On failure the settlement stays incomplete and retryable
        // (planner/tome mailbox deliveries replay under the same WAL keys, never duplicated).
        boolean saved = mergeAndPersistPendingRecovery(uuid, back, runId, pendingItems);
        if (!saved) {
            plugin.getLogger()
                    .severe(
                            "Failed persisting timeout delivery captures for player="
                                    + uuid
                                    + "; settlement left incomplete, inventory and held tomes untouched");
            return false;
        }
        if (applyTimeoutPlanWithWriteAhead(player, captured, plan, true, runId)) {
            if (online) {
                player.closeInventory();
            }
        }
        pendingBossTomesByPlayer.remove(uuid);

        recoverGroundSelfDrops(null, uuid, runId, back, true);
        if (online) {
            back = worldService.consumeReturnOrDefault(uuid);
            attemptReturnAndReconcile(player, back);
        }
        long totalCoins = sumCarriedLootCoins(captured, runId, minorPerCoin());
        int totalLoot = plan.keptLootUnits() + plan.lostLootUnits();
        long keptCoins = totalLoot > 0 ? Math.round(totalCoins * (plan.keptLootUnits() / (double) totalLoot)) : 0L;
        keptCoins += capturedKeptCoins;
        keptCoins += estimateTomeCoins(allTomes, retentionPlan);
        // B-230 patrol R2 P2-4: stats are recorded only after the applied marker is durable.
        if (!timeoutRetentionStore.markApplied(settlementId)) {
            plugin.getLogger()
                    .severe(
                            "Timeout applied marker could not be persisted for "
                                    + settlementId
                                    + "; settlement left incomplete for retry (deliveries already durable under WAL keys)");
            return false;
        }
        pendingQuitCaptures.remove(uuid);
        if (mvpTracker != null && keptCoins > 0L) {
            mvpTracker.recordExtractedCoins(uuid, player.getName(), keptCoins);
        }
        boolean timeoutRecorded = true;
        if (statsStore != null && !alreadyApplied) {
            // §8.4: the retention/applied WAL above already confirmed this settlement
            // (order unchanged); a failed stats save is held, never re-recorded.
            timeoutRecorded = statsStore.tryRecordTimeout(uuid, player.getName(), keptCoins);
            if (!timeoutRecorded) {
                plugin.getLogger()
                        .log(
                                Level.SEVERE,
                                "Timeout stats recording held (save refused/failed) runId=" + runId
                                        + " settlement=" + settlementId);
            }
        }

        if (online && (plan.mailedLootUnits() > 0 || plan.mailedOverworldUnits() > 0)) {
            player.sendMessage("§aインベントリ満杯のため戦利品を郵便へ送りました: /fugu claim");
        }
        if (online) {
            int keptTomes = 0;
            for (int i = 0; i < allTomes.size(); i++) {
                keptTomes += retentionPlan.keptFor(timeoutTomeKey(i));
            }
            player.sendMessage(
                    (shutdownContext ? "§eサーバー停止に伴う精算！戦利品の半分（" : "§e時間切れ！戦利品の半分（")
                            + plan.keptLootUnits()
                            + "/"
                            + plan.totalLootUnits()
                            + " 個）を持ち帰りました（残り "
                            + plan.lostLootUnits()
                            + " 個はロスト）"
                            + (keptTomes > 0 ? "。一時保管封印書 " + keptTomes + " 個は郵便/回収ボックスへ送りました: /fugu claim" : "")
                            + "。");
            if (!timeoutRecorded) {
                player.sendMessage("§e戦績の記録は保留されました（管理者へ連絡してください）。");
            }
        }
        plugin.getLogger()
                .info(
                        "Raid P4 timeout player="
                                + player.getName()
                                + " runId="
                                + runId
                                + " keptItems="
                                + plan.keptLootUnits()
                                + " lostItems="
                                + plan.lostLootUnits()
                                + " online="
                                + online
                                + " shutdown="
                                + shutdownContext);
        return true;
    }

    /**
     * B-230 patrol P1-2 fail-closed preservation when the retention plan cannot be persisted:
     * every raid-loot/foreign stack and held tome is serialized into the recovery store
     * (Write-Ahead) BEFORE any inventory mutation; only then is the strip applied and the
     * player returned (recovery items reconcile on return). If preservation itself cannot be
     * persisted, nothing is deleted and {@code false} is returned (settlement stays
     * incomplete; no stats/applied marker is recorded). No 50% draw is applied in either case.
     */
    private boolean preserveAllOnRetentionFailure(
            Player player,
            UUID uuid,
            String runId,
            CapturedSlots captured,
            List<PendingBossTome> heldTomes,
            List<ItemStack> capturedLoot) {
        boolean online = player != null && player.isOnline();
        List<StoredPendingItem> preserveItems = new ArrayList<>();
        Map<Integer, RaidSettlementPlanner.SlotInput> inputsBySlot = new HashMap<>();
        for (RaidSettlementPlanner.SlotInput input : captured.inputs()) {
            if (input != null) {
                inputsBySlot.put(input.slotIndex(), input);
            }
        }
        for (Map.Entry<Integer, ItemStack> entry : captured.originals().entrySet()) {
            RaidSettlementPlanner.SlotInput input = inputsBySlot.get(entry.getKey());
            if (input == null
                    || input.kind() == RaidSettlementPlanner.ItemKind.SELF_OWNED
                    || input.kind() == RaidSettlementPlanner.ItemKind.EMPTY
                    || input.amount() <= 0) {
                continue;
            }
            StoredPendingItem item =
                    serializePreservedItem(
                            uuid, runId, "timeout_preserve", "slot" + input.slotKey(), entry.getValue().clone(), false);
            if (item == null) {
                plugin.getLogger()
                        .severe(
                                "Preservation serialization failed for player=" + uuid + "; inventory left untouched");
                return false;
            }
            preserveItems.add(item);
        }
        for (int i = 0; i < heldTomes.size(); i++) {
            StoredPendingItem item =
                    serializePreservedItem(
                            uuid, runId, "timeout_preserve", "tome" + i, heldTomes.get(i).tome().clone(), false);
            if (item == null) {
                plugin.getLogger()
                        .severe(
                                "Preservation serialization failed for held tome player=" + uuid
                                        + "; inventory left untouched");
                return false;
            }
            preserveItems.add(item);
        }
        if (capturedLoot != null) {
            for (int i = 0; i < capturedLoot.size(); i++) {
                StoredPendingItem item =
                        serializePreservedItem(
                                uuid, runId, "timeout_preserve", "qloot" + i, capturedLoot.get(i).clone(), false);
                if (item == null) {
                    plugin.getLogger()
                            .severe(
                                    "Preservation serialization failed for captured loot player=" + uuid
                                            + "; inventory left untouched");
                    return false;
                }
                preserveItems.add(item);
            }
        }
        // Transient self-owned overflow goes through the strip planner WITHOUT delivering yet:
        // queued overflow items join the same Write-Ahead persist below.
        RaidSettlementPlanner.StripPlan strip =
                RaidSettlementPlanner.planStrip("timeout_preserve", captured.inputs(), null);
        for (RaidSettlementPlanner.QueuedItem queued : strip.overworldOverflow()) {
            ItemStack orig = captured.originals().get(queued.sourceSlotIndex());
            if (orig == null) {
                continue;
            }
            ItemStack copy = orig.clone();
            copy.setAmount(queued.amount());
            StoredPendingItem item =
                    serializePreservedItem(
                            uuid, runId, "timeout_preserve", queued.slotKey(), copy, true);
            if (item == null) {
                plugin.getLogger()
                        .severe(
                                "Preservation serialization failed for transient overflow player=" + uuid
                                        + "; inventory left untouched");
                return false;
            }
            preserveItems.add(item);
        }
        Location back = worldService.peekReturnOrDefault(uuid);
        boolean saved = mergeAndPersistPendingRecovery(uuid, back, runId, preserveItems);
        if (!saved) {
            plugin.getLogger()
                    .severe(
                            "Failed preserving all timeout loot to recovery store for player="
                                    + uuid
                                    + "; settlement left incomplete, inventory and held tomes untouched");
            return false;
        }
        applyStripPlanWithWriteAhead(player, captured, strip, true, "timeout_preserve", runId);
        pendingBossTomesByPlayer.remove(uuid);
        pendingQuitCaptures.remove(uuid);
        recoverGroundSelfDrops(null, uuid, runId, back, true);
        if (online) {
            player.sendMessage(
                    "§e精算データの保存に問題が発生したため、戦利品をすべて回収ボックスへ保護保管しました。");
            back = worldService.consumeReturnOrDefault(uuid);
            attemptReturnAndReconcile(player, back);
        }
        plugin.getLogger()
                .severe(
                        "Timeout retention plan unavailable; preserved all loot/tomes to recovery for player="
                                + uuid
                                + " runId="
                                + runId
                                + " preservedItems="
                                + preserveItems.size());
        return true;
    }

    /**
     * B-230 §3.3 offline timeout settlement (no Player object): the same durable 50% plan,
     * drawn over disconnect-captured inventory loot (see {@link QuitCapture}) plus held boss
     * tomes, delivered via mailbox/recovery capture, stats recorded exactly once.
     */
    /**
     * Returns {@code true} when the settlement was applied (or safely preserved to the recovery
     * store after a retention-plan failure); {@code false} when preservation also failed and
     * the captured loot/tomes remain held (nothing deleted, no stats/applied marker).
     */
    private boolean settleTimeoutForOfflineParticipant(UUID uuid, String runId, double keepRatio) {
        QuitCapture capture = pendingQuitCaptures.get(uuid);
        List<ItemStack> capturedLoot = List.of();
        List<PendingBossTome> allTomes = new ArrayList<>(heldBossTomesForRun(uuid, runId));
        if (capture != null && runId.equals(capture.runId())) {
            capturedLoot = capture.lootStacks();
            allTomes.addAll(0, capture.tomes());
        }
        String settlementId = RaidRecoveryReconciler.buildTimeoutSettlementId(runId, uuid, "timeout");
        if (timeoutRetentionStore.isApplied(settlementId)) {
            pendingBossTomesByPlayer.remove(uuid);
            pendingQuitCaptures.remove(uuid);
            return true;
        }
        RaidRecoveryReconciler.TimeoutRetentionPlan retentionPlan;
        try {
            List<RaidRecoveryReconciler.RetentionUnit> units = new ArrayList<>();
            for (int i = 0; i < capturedLoot.size(); i++) {
                units.add(
                        new RaidRecoveryReconciler.RetentionUnit(
                                quitLootKey(capture, i),
                                Math.max(1, capturedLoot.get(i).getAmount()),
                                true));
            }
            for (int i = 0; i < allTomes.size(); i++) {
                units.add(
                        new RaidRecoveryReconciler.RetentionUnit(
                                timeoutTomeKey(i),
                                Math.max(1, allTomes.get(i).tome().getAmount()),
                                true));
            }
            retentionPlan =
                    RaidRecoveryReconciler.planTimeoutRetentionOnce(
                            settlementId, units, keepRatio, timeoutRandom, timeoutRetentionStore);
        } catch (IllegalStateException ex) {
            plugin.getLogger()
                    .log(
                            Level.SEVERE,
                            "Offline timeout retention plan could not be persisted for "
                                    + settlementId
                                    + "; preserving all captured loot/tomes to the recovery store",
                            ex);
            return preserveCapturedOfflineOnRetentionFailure(uuid, runId, capturedLoot, allTomes);
        }
        List<StoredPendingItem> pendingItems = new ArrayList<>();
        long keptCoins = 0L;
        long scale = Math.max(1L, minorPerCoin());
        for (int i = 0; i < capturedLoot.size(); i++) {
            int kept = retentionPlan.keptFor(quitLootKey(capture, i));
            if (kept <= 0) {
                continue;
            }
            ItemStack clean = capturedLoot.get(i).clone();
            RaidLootTag.clearToVanilla(clean);
            clean.setAmount(kept);
            captureTimeoutItemDelivery(uuid, runId, "timeout_loot", "q" + i + "_0", clean, pendingItems);
            long minor = RaidArtifactItems.readAnyArtifactValueMinor(capturedLoot.get(i));
            double unitCoins =
                    minor > 0L ? (minor / (double) scale) : RaidTreasureGenerator.oracleUnitPrice(clean.getType());
            keptCoins += Math.round(unitCoins * kept);
        }
        deliverKeptBossTomesForTimeout(null, uuid, runId, allTomes, retentionPlan, pendingItems);
        // B-230 patrol R2 P1-2 ordering: captures are durable (mail WAL + recovery persist)
        // BEFORE the held tomes / quit capture are dropped from memory. On persist failure
        // everything is retained for retry and no stats/applied marker is recorded.
        if (!mergeAndPersistPendingRecovery(uuid, null, runId, pendingItems)) {
            plugin.getLogger()
                    .severe(
                            "Failed persisting offline timeout delivery recovery for player="
                                    + uuid
                                    + "; captured loot/tomes retained unsettled");
            return false;
        }
        if (!timeoutRetentionStore.markApplied(settlementId)) {
            plugin.getLogger()
                    .severe(
                            "Offline timeout applied marker could not be persisted for "
                                    + settlementId
                                    + "; captured loot/tomes retained for retry");
            return false;
        }
        pendingBossTomesByPlayer.remove(uuid);
        pendingQuitCaptures.remove(uuid);
        keptCoins += estimateTomeCoins(allTomes, retentionPlan);
        if (statsStore != null
                && !statsStore.tryRecordTimeout(
                        uuid, RaidLobbyService.resolvePlayerName(uuid), keptCoins)) {
            // §8.4: settlement is already applied-marker confirmed above; the stats row is
            // held (write-held) and never re-recorded automatically.
            plugin.getLogger()
                    .log(
                            Level.SEVERE,
                            "Offline timeout stats recording held (save refused/failed) runId=" + runId
                                    + " settlement=" + settlementId);
        }
        plugin.getLogger()
                .info(
                        "Raid P4 timeout (offline) player="
                                + uuid
                                + " runId="
                                + runId
                                + " keptItems="
                                + retentionPlan.keptEligibleUnits());
        return true;
    }

    /** Offline counterpart of {@link #preserveAllOnRetentionFailure} (no Player object). */
    private boolean preserveCapturedOfflineOnRetentionFailure(
            UUID uuid, String runId, List<ItemStack> capturedLoot, List<PendingBossTome> allTomes) {
        List<StoredPendingItem> preserveItems = new ArrayList<>();
        for (int i = 0; i < capturedLoot.size(); i++) {
            StoredPendingItem item =
                    serializePreservedItem(
                            uuid, runId, "timeout_preserve", "qloot" + i, capturedLoot.get(i).clone(), false);
            if (item == null) {
                plugin.getLogger()
                        .severe(
                                "Offline preservation serialization failed for player=" + uuid
                                        + "; captured loot/tomes retained unsettled");
                return false;
            }
            preserveItems.add(item);
        }
        for (int i = 0; i < allTomes.size(); i++) {
            StoredPendingItem item =
                    serializePreservedItem(
                            uuid, runId, "timeout_preserve", "tome" + i, allTomes.get(i).tome().clone(), false);
            if (item == null) {
                plugin.getLogger()
                        .severe(
                                "Offline preservation serialization failed for tome player=" + uuid
                                        + "; captured loot/tomes retained unsettled");
                return false;
            }
            preserveItems.add(item);
        }
        if (preserveItems.isEmpty()) {
            return true;
        }
        if (!mergeAndPersistPendingRecovery(uuid, null, runId, preserveItems)) {
            plugin.getLogger()
                    .severe(
                            "Failed preserving offline timeout loot/tomes to recovery store for player="
                                    + uuid
                                    + "; captured loot/tomes retained unsettled");
            return false;
        }
        pendingBossTomesByPlayer.remove(uuid);
        pendingQuitCaptures.remove(uuid);
        plugin.getLogger()
                .severe(
                        "Offline timeout retention plan unavailable; preserved all captured loot/tomes for player="
                                + uuid
                                + " runId="
                                + runId);
        return true;
    }

    /**
     * Settles disconnect-captured participants of {@code runId} (already QUIT in the session,
     * so the timeout loop never sees them) under the same single timeout settlement.
     *
     * @return {@code true} if any capture remains unsettled (fail-closed retry required)
     */
    private boolean settlePendingQuitCaptures(String runId, double keepRatio) {
        if (runId == null) {
            return false;
        }
        boolean anyUnsettled = false;
        for (Map.Entry<UUID, QuitCapture> entry : List.copyOf(pendingQuitCaptures.entrySet())) {
            QuitCapture capture = entry.getValue();
            if (capture != null && runId.equals(capture.runId())) {
                if (!settleTimeoutForOfflineParticipant(entry.getKey(), runId, keepRatio)) {
                    anyUnsettled = true;
                }
            }
        }
        return anyUnsettled;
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
        // B-230 §3.3: retained outcome-unknown deliveries must be surfaced, never silently
        // dropped or blindly returned (they stay pending under the same idempotency key).
        if (result.hasRetainedUnknown()) {
            plugin.getLogger()
                    .warning(
                            "Retaining "
                                    + result.retainedUnknownCount()
                                    + " outcome-unknown pending recovery item(s) for player="
                                    + player.getName()
                                    + " (same-key reconciliation pending; no automatic return)");
            player.sendMessage(
                    "§e配送結果の確認待ちのアイテムが "
                            + result.retainedUnknownCount()
                            + " 件保留されています。確認が取れ次第お渡ししますので、再ログイン時にもう一度お試しください。");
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
        restoreFullHealth(player);
        player.setFireTicks(0);
        player.setFallDistance(0.0f);
        player.setFreezeTicks(0);
        player.setFoodLevel(Math.max(player.getFoodLevel(), 14));
        player.setSaturation(Math.max(player.getSaturation(), 5.0f));
        clearRaidStatusEffects(player);
    }

    private static void restoreFullHealth(Player player) {
        if (player == null) {
            return;
        }
        try {
            AttributeInstance maxHpAttr = player.getAttribute(Attribute.MAX_HEALTH);
            double maxHp =
                    (maxHpAttr != null && Double.isFinite(maxHpAttr.getValue()) && maxHpAttr.getValue() >= 1.0)
                            ? maxHpAttr.getValue()
                            : 20.0;
            player.setHealth(maxHp);
        } catch (RuntimeException | LinkageError ignored) {
            // Mock player safety (static helper has no plugin logger).
        }
    }

    private void clearPlayerTacticalState(Player player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        java.util.function.Consumer<UUID> clearHook = this.tacticalPlayerClearHook;
        if (clearHook != null) {
            clearHook.accept(uuid);
        }
        if (raidPositiveBuffedPlayers.remove(uuid)) {
            try {
                player.removePotionEffect(PotionEffectType.RESISTANCE);
                player.removePotionEffect(PotionEffectType.SPEED);
                player.removePotionEffect(PotionEffectType.STRENGTH);
            } catch (RuntimeException | LinkageError ignored) {
                plugin.getLogger().fine("Tactical buff clear failed (mock safety): " + ignored.getMessage());
            }
        }
    }

    private static void clearRaidStatusEffects(Player player) {
        if (player == null) {
            return;
        }
        try {
            player.removePotionEffect(PotionEffectType.DARKNESS);
            player.removePotionEffect(PotionEffectType.INVISIBILITY);
            for (PotionEffect effect : List.copyOf(player.getActivePotionEffects())) {
                if (NEGATIVE_EFFECTS.contains(effect.getType())) {
                    player.removePotionEffect(effect.getType());
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Mock/test double safety (static helper has no plugin logger).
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

    private void sendHudInactive(Player player) {
        RaidHudBridge hud = this.hudBridge;
        if (hud != null) {
            hud.sendInactive(player);
        }
    }

    private void stopHudAndSendInactive() {
        RaidHudBridge hud = this.hudBridge;
        if (hud != null) {
            hud.sendInactiveToAllAndReset();
        }
    }

    private void clearPlayerDownedState(Player player) {
        RaidDownedService downed = this.downedService;
        if (downed != null && player != null) {
            downed.clearPlayerState(player);
        }
    }

    private static long sumCarriedLootCoins(CapturedSlots captured, String runId, long minorPerCoin) {
        if (captured == null || captured.originals() == null || runId == null) {
            return 0L;
        }
        long scale = Math.max(1L, minorPerCoin);
        double sum = 0.0;
        for (ItemStack orig : captured.originals().values()) {
            if (orig == null || orig.getType().isAir() || !RaidLootTag.isCurrentRunLoot(orig, runId)) {
                continue;
            }
            int amt = Math.max(1, orig.getAmount());
            long minor = RaidArtifactItems.readAnyArtifactValueMinor(orig);
            double unitCoins = minor > 0L ? (minor / (double) scale) : RaidTreasureGenerator.oracleUnitPrice(orig.getType());
            sum += amt * unitCoins;
        }
        return Math.max(0L, Math.round(sum));
    }

    private void clearWave3RunServices() {
        openedChestPositions.clear();
        raidPositiveBuffedPlayers.clear();
        activeMutators = List.of();
        secondaryGateWarnUntilNanos.clear();
        activeJoinInFlight.clear();
        pendingBossTomesByPlayer.clear();
        pendingQuitCaptures.clear();
        // B-230: per-run transient state must not leak into the next run.
        deliveredExtractSlotSeq.clear();
        startingCandidates.clear();
        runPartyMemberIds = List.of();
        runPartyId = null;
        runStartedSolo = false;
        clearAllPrimaryDefenseAttempts();
        resetDefenseAndMutatorTimers(0L);
        Runnable tacticalClear = this.tacticalCooldownClearHook;
        if (tacticalClear != null) {
            tacticalClear.run();
        }
        RaidDownedService downed = this.downedService;
        if (downed != null) {
            downed.clearAllAndRestoreOnlinePlayers();
        }
        RaidGimmickService gimmicks = this.gimmickService;
        if (gimmicks != null) {
            gimmicks.resetAndClearWorldBlocks();
        }
        if (mvpTracker != null) {
            mvpTracker.reset();
        }
        RaidEncounterService encounters = this.encounterService;
        if (encounters != null) {
            encounters.purgeOwnedEntities(worldService.raidWorldOrNull());
        }
        RaidDecorDisplayService decor = this.decorService;
        if (decor != null) {
            decor.shutdown(worldService.raidWorldOrNull());
        }
    }

    private void broadcastMvpSummary(RaidTier tier, String runId) {
        RaidMvpTracker tracker = this.mvpTracker;
        if (tracker == null || !tracker.hasAnyActivity() || Bukkit.getServer() == null) {
            return;
        }
        List<String> lines = tracker.formatSummaryLines(tier, runId);
        for (UUID id : tracker.trackedPlayers()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                for (String line : lines) {
                    p.sendMessage(line);
                }
            }
        }
    }

    private int computeCurrentThreatPercent(
            long remainingSec, int totalSec, RaidLayout layout, List<UUID> participants) {
        if (isPrimaryDefenseAlarmActive()) {
            return 100;
        }
        boolean alarmActive = mobService != null && mobService.isAlarmActive();
        boolean bossActive = bossService != null && bossService.isBossActive();
        boolean anyOnBossFloor = false;
        if (bossActive && layout != null && participants != null && Bukkit.getServer() != null) {
            int bossFloor = Math.max(0, layout.floorCount() - 1);
            for (UUID id : participants) {
                Player p = Bukkit.getPlayer(id);
                if (p != null
                        && p.isOnline()
                        && !p.isDead()
                        && worldService.isInRaid(p)
                        && p.getLocation() != null
                        && worldService.floorAtX(p.getLocation().getX()) == bossFloor) {
                    anyOnBossFloor = true;
                    break;
                }
            }
        }
        int gimmickThreat = gimmickService != null ? gimmickService.threatBonus() : 0;
        double elapsedRatio =
                totalSec > 0
                        ? Math.max(0.0, Math.min(1.0, (double) (totalSec - remainingSec) / totalSec))
                        : 0.0;
        return (int)
                Math.max(
                        0,
                        Math.min(
                                100,
                                Math.round(elapsedRatio * 65.0)
                                        + (alarmActive ? 25 : 0)
                                        + (anyOnBossFloor ? 10 : 0)
                                        + gimmickThreat));
    }

    private void resetDefenseAndMutatorTimers(long nowNanos) {
        this.primaryDefenseAlarmUntilNanos = 0L;
        this.lastShadowVeilNanos = nowNanos;
        this.lastVolatileFloorNanos = nowNanos;
        this.pendingVolatileBurstNanos = 0L;
        this.pendingVolatileLoc = null;
    }

    private RaidCell resolveCellAt(Location loc) {
        RaidBuildPlan plan = worldService.currentBuildPlan();
        if (plan == null || loc == null) {
            return null;
        }
        RaidLayout layout = plan.layout();
        int floor = worldService.floorAtX(loc.getX());
        if (floor < 0 || floor >= layout.floorCount()) {
            return null;
        }
        int stride = Math.max(1, layout.cellStride());
        int cx = Math.floorDiv(loc.getBlockX() - RaidCoordinates.floorOriginX(floor, layout.floorSeparationX()), stride);
        int cz = Math.floorDiv(loc.getBlockZ(), stride);
        return layout.cellAt(floor, cx, cz);
    }

    private boolean isInsideSecondaryPoint(
            int floor, Location loc, List<RaidExtractPoint> points) {
        if (loc == null || points == null || points.isEmpty()) {
            return false;
        }
        List<RaidExtractPoint> secOnly = new ArrayList<>();
        for (RaidExtractPoint pt : points) {
            if (pt != null && pt.isSecondary()) {
                secOnly.add(pt);
            }
        }
        return !secOnly.isEmpty()
                && extractionTracker.isWithinZone(
                        floor, loc.getX(), loc.getY(), loc.getZ(), secOnly);
    }

    /**
     * B-230 §3.2: per-attempt primary defense. Acquires the EXIT safe-zone release for this
     * player, announces the alarm once per attempt, and spawns wave1 (2s/2) and wave2
     * (8s/3) for THIS attempt only. A stale attempt (old run or different point) is ended
     * first so delayed ticks can never spawn into a finished attempt/run.
     */
    void handlePrimaryDefenseTick(
            Player starter, RaidExtractionTracker.Update update, long nowNanos) {
        if (starter == null || update.point() == null) {
            return;
        }
        if (update.point().isSecondary()) {
            endPrimaryDefenseAttempt(starter.getUniqueId());
            return;
        }
        UUID playerId = starter.getUniqueId();
        String runId = session.runId();
        PrimaryDefenseAttempt attempt = primaryDefenseAttempts.get(playerId);
        if (attempt != null
                && (!Objects.equals(attempt.runId, runId)
                        || !attempt.point.id().equals(update.point().id()))) {
            endPrimaryDefenseAttempt(playerId);
            attempt = null;
        }
        if (attempt == null) {
            attempt = new PrimaryDefenseAttempt(playerId, runId, update.point());
            primaryDefenseAttempts.put(playerId, attempt);
        }
        RaidMobService mobs = this.mobService;
        if (mobs != null) {
            mobs.acquirePrimaryExtractSafeZoneRelease(update.point(), playerId);
        }
        if (!attempt.alarmAnnounced) {
            attempt.alarmAnnounced = true;
            long alarmDur = config.primaryExtractSeconds() * 1_000_000_000L;
            long alarmUntil = nowNanos + alarmDur;
            if (alarmUntil > primaryDefenseAlarmUntilNanos) {
                primaryDefenseAlarmUntilNanos = alarmUntil;
            }
            if (mobs != null) {
                mobs.triggerExternalAlarm(alarmDur);
            }
            for (UUID id : session.activeParticipants()) {
                Player p = Bukkit.getPlayer(id);
                if (p != null && p.isOnline()) {
                    p.sendMessage("§c[防衛警報] " + starter.getName() + " が本抽出を開始！" + config.primaryExtractSeconds() + "秒間守り抜け！");
                    if (p.getWorld() != null && p.getLocation() != null && Bukkit.getVersion() != null) {
                        try {
                            p.playSound(p.getLocation(), Sound.EVENT_RAID_HORN, 0.8f, 1.0f);
                        } catch (RuntimeException | LinkageError ignored) {
                            plugin.getLogger()
                                    .fine("Primary defense alarm sound failed: " + ignored.getMessage());
                        }
                    }
                }
            }
        }
        int elapsedSec = update.elapsedSeconds();
        if (elapsedSec >= DEFENSE_WAVE_1_SECONDS && attempt.waveStage < 1) {
            attempt.waveStage = 1;
            spawnDefenseWave(starter.getWorld(), update.point(), DEFENSE_WAVE_1_COUNT, attempt);
        }
        if (elapsedSec >= DEFENSE_WAVE_2_SECONDS && attempt.waveStage < 2) {
            attempt.waveStage = 2;
            spawnDefenseWave(starter.getWorld(), update.point(), DEFENSE_WAVE_2_COUNT, attempt);
        }
    }

    /** Ends one player's primary-defense attempt: cleanup its mobs and release its EXIT. */
    void endPrimaryDefenseAttempt(UUID playerId) {
        if (playerId == null) {
            return;
        }
        PrimaryDefenseAttempt attempt = primaryDefenseAttempts.remove(playerId);
        if (attempt != null) {
            cleanupDefenseWaveMobs(attempt);
        }
        RaidMobService mobs = this.mobService;
        if (mobs != null) {
            mobs.releasePrimaryExtractSafeZoneRelease(playerId);
        }
    }

    void clearAllPrimaryDefenseAttempts() {
        if (primaryDefenseAttempts.isEmpty()) {
            RaidMobService mobs = this.mobService;
            if (mobs != null) {
                mobs.clearPrimaryExtractSafeZoneReleases();
            }
            return;
        }
        for (PrimaryDefenseAttempt attempt : List.copyOf(primaryDefenseAttempts.values())) {
            cleanupDefenseWaveMobs(attempt);
        }
        primaryDefenseAttempts.clear();
        RaidMobService mobs = this.mobService;
        if (mobs != null) {
            mobs.clearPrimaryExtractSafeZoneReleases();
        }
    }

    private void cleanupDefenseWaveMobs(PrimaryDefenseAttempt attempt) {
        if (attempt == null || attempt.spawnedMobIds.isEmpty()) {
            return;
        }
        RaidMobService mobs = this.mobService;
        for (UUID mobId : List.copyOf(attempt.spawnedMobIds)) {
            if (mobs != null) {
                mobs.removeTrackedMob(mobId);
            } else if (Bukkit.getEntity(mobId) instanceof LivingEntity living
                    && RaidMobService.isOwnedRaidMob(living)) {
                living.remove();
            }
        }
        attempt.spawnedMobIds.clear();
    }

    PrimaryDefenseAttempt primaryDefenseAttemptForTest(UUID playerId) {
        return playerId == null ? null : primaryDefenseAttempts.get(playerId);
    }

    void spawnDefenseWave(World world, RaidExtractPoint point, int desiredCount) {
        PrimaryDefenseAttempt attempt = null;
        for (PrimaryDefenseAttempt candidate : primaryDefenseAttempts.values()) {
            if (candidate.point != null && candidate.point.id().equals(point == null ? null : point.id())) {
                attempt = candidate;
                break;
            }
        }
        spawnDefenseWave(world, point, desiredCount, attempt);
    }

    int spawnDefenseWave(
            World world, RaidExtractPoint point, int desiredCount, PrimaryDefenseAttempt attempt) {
        if (world == null || point == null || mobService == null || !config.mobsEnabled()) {
            return 0;
        }
        String runId = session.runId();
        if (runId == null || runId.isBlank()) {
            return 0;
        }
        if (attempt != null && !runId.equals(attempt.runId)) {
            return 0;
        }
        RaidBuildPlan plan = worldService.currentBuildPlan();
        RaidLayout layout = plan != null ? plan.layout() : null;
        RaidTier effectiveTier = session.tier() != null ? session.tier() : RaidTier.TIER_1;
        int partySize = Math.max(1, session.participantCount());
        RaidMobArchetype[] types =
                switch (effectiveTier) {
                    case TIER_1 -> new RaidMobArchetype[] {RaidMobArchetype.FACILITY_GUARD_ZOMBIE, RaidMobArchetype.FACILITY_MINER_SKELETON};
                    case TIER_2 -> new RaidMobArchetype[] {RaidMobArchetype.ARCHIVE_HUSK, RaidMobArchetype.ARCHIVE_PILLAGER};
                    case TIER_3 -> new RaidMobArchetype[] {RaidMobArchetype.VAULT_VINDICATOR, RaidMobArchetype.VAULT_WITHER_SKELETON};
                    case TIER_4 -> new RaidMobArchetype[] {RaidMobArchetype.ABYSS_VOID_STALKER, RaidMobArchetype.ABYSS_RIFT_ZEALOT};
                };
        int spawnedCount = 0;
        // B-230 patrol P2-4: indices continue across waves of the same attempt so wave2
        // does not reuse wave1 spawn offsets (archetype rotation follows the same index).
        int baseIndex = attempt == null ? 0 : attempt.spawnedMobIds.size();
        for (int i = 0; i < desiredCount; i++) {
            int spawnIndex = baseIndex + i;
            Location loc = resolveDefenseWaveSpawnLocation(world, layout, point, spawnIndex);
            if (loc == null) {
                continue;
            }
            LivingEntity spawned =
                    mobService.spawnDynamicMob(
                            world, loc, types[spawnIndex % types.length], runId, effectiveTier, partySize);
            if (spawned != null) {
                spawnedCount++;
                if (attempt != null) {
                    attempt.spawnedMobIds.add(spawned.getUniqueId());
                }
            }
        }
        return spawnedCount;
    }

    /**
     * B-230 §3.2: wave mobs spawn inside the EXIT cell near the lodestone/door (reachable),
     * never at a neighboring-cell center far away. Offsets are deterministic per index and
     * clamped inside the EXIT cell slot.
     */
    Location resolveDefenseWaveSpawnLocation(
            World world, RaidLayout layout, RaidExtractPoint point, int index) {
        if (world == null || point == null) {
            return null;
        }
        double cy = RaidCoordinates.playerFeetY(config.bottomFloorY());
        double[][] offsets = {
            {2, 0}, {-2, 0}, {0, 2}, {0, -2}, {2, 2}, {-2, -2}, {1, 1}, {-1, -1}, {3, 1}, {-3, -1}
        };
        double[] off = offsets[Math.floorMod(index, offsets.length)];
        double x = point.centerX() + off[0];
        double z = point.centerZ() + off[1];
        if (layout != null && point.cell() != null) {
            int stride = Math.max(1, layout.cellStride());
            int sepX = layout.floorSeparationX();
            RaidCell cell = point.cell();
            int ox = RaidCoordinates.slotOriginX(cell.floor(), cell.x(), stride, sepX);
            int oz = RaidCoordinates.slotOriginZ(cell.z(), stride);
            int margin = stride >= 6 ? 1 : 0;
            double minX = ox + margin + 0.5;
            double maxX = ox + stride - 1 - margin + 0.5;
            double minZ = oz + margin + 0.5;
            double maxZ = oz + stride - 1 - margin + 0.5;
            x = Math.max(minX, Math.min(maxX, x));
            z = Math.max(minZ, Math.min(maxZ, z));
        }
        return new Location(world, x, cy, z);
    }

    void tickMutators(long nowNanos) {
        List<RaidMutator> mutators = this.activeMutators;
        if (mutators == null || mutators.isEmpty()) {
            return;
        }
        RaidBuildPlan plan = worldService.currentBuildPlan();
        RaidLayout layout = plan != null ? plan.layout() : null;
        if (mutators.contains(RaidMutator.SHADOW_VEIL)
                && nowNanos - lastShadowVeilNanos >= SHADOW_VEIL_PERIOD_NANOS) {
            lastShadowVeilNanos = nowNanos;
            for (UUID id : session.activeParticipants()) {
                Player p = Bukkit.getPlayer(id);
                if (p == null || !p.isOnline() || p.isDead() || !worldService.isInRaid(p)) {
                    continue;
                }
                if (mobService != null && mobService.isInSafeZone(p.getLocation())) {
                    continue;
                }
                try {
                    p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 80, 0, true, false));
                } catch (RuntimeException | LinkageError ignored) {
                    plugin.getLogger().fine("Shadow veil darkness failed: " + ignored.getMessage());
                }
            }
        }
        if (mutators.contains(RaidMutator.VOLATILE_FLOOR)) {
            if (pendingVolatileLoc != null && nowNanos >= pendingVolatileBurstNanos) {
                Location burstLoc = pendingVolatileLoc;
                pendingVolatileLoc = null;
                pendingVolatileBurstNanos = 0L;
                World w = burstLoc.getWorld();
                if (w != null) {
                    w.spawnParticle(Particle.CLOUD, burstLoc.clone().add(0, 0.4, 0), 16, 1.0, 0.25, 1.0, 0.04);
                    for (Player p : w.getPlayers()) {
                        if (p != null
                                && p.isOnline()
                                && !p.isDead()
                                && worldService.isInRaid(p)
                                && session.isParticipant(p.getUniqueId())
                                && (downedService == null || !downedService.isDowned(p.getUniqueId()))
                                && (mobService == null || !mobService.isInSafeZone(p.getLocation()))
                                && p.getLocation() != null
                                && p.getLocation().distanceSquared(burstLoc) <= 6.25) {
                            p.damage(4.0);
                            Vector knock = p.getLocation().toVector().subtract(burstLoc.toVector()).setY(0).normalize();
                            if (Double.isFinite(knock.getX()) && Double.isFinite(knock.getZ())) {
                                p.setVelocity(knock.multiply(0.35).setY(0.25));
                            }
                        }
                    }
                }
            } else if (pendingVolatileLoc == null
                    && nowNanos - lastVolatileFloorNanos >= VOLATILE_FLOOR_PERIOD_NANOS) {
                lastVolatileFloorNanos = nowNanos;
                for (UUID id : session.activeParticipants()) {
                    Player p = Bukkit.getPlayer(id);
                    if (p == null
                            || !p.isOnline()
                            || p.isDead()
                            || !worldService.isInRaid(p)
                            || (mobService != null && mobService.isInSafeZone(p.getLocation()))) {
                        continue;
                    }
                    RaidCell cell = resolveCellAt(p.getLocation());
                    RaidModuleType mType = (layout != null && cell != null) ? layout.type(cell) : null;
                    if (mType == RaidModuleType.CORRIDOR || mType == RaidModuleType.JUNCTION) {
                        Location warnLoc = p.getLocation().clone();
                        pendingVolatileLoc = warnLoc;
                        pendingVolatileBurstNanos = nowNanos + VOLATILE_WARN_DELAY_NANOS;
                        if (warnLoc.getWorld() != null) {
                            warnLoc.getWorld().spawnParticle(Particle.SMOKE, warnLoc.clone().add(0, 0.2, 0), 12, 0.8, 0.1, 0.8, 0.02);
                        }
                        RaidActionBarCompat.show("FuguRaid", p, Component.text("足元に不安定な衝撃予兆！回避せよ！", NamedTextColor.GOLD));
                        break;
                    }
                }
            }
        }
    }

    private void finishRunIfEmpty() {
        if (session.state() == RaidRunState.ACTIVE && session.activeParticipants().isEmpty()) {
            stopTickTask();
            broadcastMvpSummary(session.tier(), session.runId());
            // B-251: 通常の空終了では抽出済み表示MVPへのみ残滓特典を付与する（未抽出はhelperで除外）。
            grantResidueMvpBonusIfExtracted(session.runId(), session.tier());
            clearAllBossBars();
            stopHudAndSendInactive();
            clearWave3RunServices();
            stopMobDrops();
            RaidRunSession.FinishingSnapshot snap = session.tryBeginFinishing();
            if (snap != null) {
                try {
                    purgeAfterSettlement(null, snap.runId());
                } finally {
                    session.finishToIdle();
                }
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
        RaidBossService bosses = this.bossService;
        if (bosses != null) {
            bosses.purgeOwnedEntities(targetWorld);
        }
        RaidEncounterService encounters = this.encounterService;
        if (encounters != null) {
            encounters.purgeOwnedEntities(targetWorld);
        }
        RaidDecorDisplayService decor = this.decorService;
        if (decor != null) {
            decor.shutdown(targetWorld);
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
            plugin.getLogger()
                    .fine("Failed resolving return location for recovery of " + ownerUuid + ": " + ignored.getMessage());
            return null;
        }
    }

    StoredRecoveryEntry pendingRecovery(UUID uuid) {
        return uuid == null ? null : pendingRecoveries.get(uuid);
    }

    void showOrUpdateBossBar(Player player, long remainingSeconds) {
        UUID uuid = player.getUniqueId();
        Set<String> channels = player.getListeningPluginChannels();
        if (channels != null && channels.contains(RaidHudWireCodec.CHANNEL)) {
            removeBossBar(uuid);
            return;
        }
        BossBar bar =
                bossBars.computeIfAbsent(
                        uuid,
                        ignored -> {
                            BossBar created =
                                    Bukkit.createBossBar(
                                            "", BarColor.GREEN, BarStyle.SOLID);
                            if (created == null) {
                                return null;
                            }
                            created.addPlayer(player);
                            return created;
                        });
        if (bar == null) {
            return;
        }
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
