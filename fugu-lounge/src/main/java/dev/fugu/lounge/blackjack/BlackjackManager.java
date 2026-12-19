package dev.fugu.lounge.blackjack;

import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.LoungeParticipationRegistry.GameKind;
import dev.fugu.lounge.LoungeParticipationRegistry.State;
import dev.fugu.lounge.LoungeTexts;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.ActionResult;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.DealStep;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.HandSettlement;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.HandValue;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.Outcome;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.Phase;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.PlayerHand;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.SeatSettlement;
import dev.fugu.lounge.blackjack.BlackjackTableEngine.SeatState;
import dev.fugu.lounge.blackjack.BlackjackWorldGeometry.HitZone;
import dev.fugu.lounge.blackjack.BlackjackWorldGeometry.HitZoneType;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry.Vec2;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpKind;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpRecord;
import dev.fugu.lounge.economy.LoungeEconomy;
import dev.fugu.lounge.economy.LoungeEconomy.HoldLookup;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.OpenHoldInfo;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import dev.fugu.lounge.actionbar.LoungeActionBarCompat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Coordinates all 3x2 World-Interactive Blackjack tables: up to 5 concurrent seats,
 * practice/real-coin mode isolation, 1-tick 3D card slide &amp; hole-card flip animation timeline,
 * 2-tick live ActionBar aim guidance, 4-tick private gold aim highlight particles,
 * strict treasury-banked escrow settlement (zero SOURCE issuance), JST daily wager limits,
 * and orphan hold recovery.
 */
public final class BlackjackManager {
    public static final String HOLD_REASON = "lounge_blackjack";
    public static final String WIN_TRANSFER_REASON = "lounge_blackjack_win";
    public static final String PARTIAL_TRANSFER_REASON = "lounge_blackjack_partial";
    public static final ZoneId JST = ZoneId.of("Asia/Tokyo");

    public static final long[] CHIP_DENOMINATIONS = {100L, 500L, 1_000L, 5_000L, 10_000L};
    public static final int DEAL_STEP_INTERVAL_TICKS = 5;
    public static final int INSURANCE_TIMEOUT_TICKS = 100; // 5s
    public static final int PLAYER_TURN_TIMEOUT_TICKS = 600; // 30s
    public static final int HOLE_REVEAL_TICKS = 12;
    public static final int DEALER_DRAW_INTERVAL_TICKS = 10;
    public static final int RESULT_RESET_TICKS = 70; // 3.5s
    public static final long ACTIONBAR_SUPPRESS_MS = 1_800L;
    public static final double INTERACT_MAX_DISTANCE = 5.5;
    public static final double AIM_GUIDE_RADIUS_SQ = 5.8 * 5.8;
    public static final double AUTO_UNSEAT_MAX_DISTANCE = 12.0;
    public static final long IDLE_AUTO_UNSEAT_MS = 120_000L;

    public enum AnimStage {
        IDLE,
        DEALING,
        INSURANCE,
        PLAYER_TURN,
        DEALER_REVEAL,
        DEALER_DRAWING,
        RESULT
    }

    private record ActiveHold(
            UUID playerId, UUID settlementOpUuid, String holdOpId, long stakeMinor, String dayKey) {}

    public static final class TableRuntime {
        private InstallationRecord record;
        private final BlackjackTableEngine engine;
        private AnimStage stage = AnimStage.IDLE;
        private int countdownTicksRemaining = -1;
        private int stageTickCounter = 0;
        private int dealStepIndex = 0;
        private int dealerShownCardCount = 0;
        private int lastTrackedTurnSeat = -1;
        private int lastTrackedTurnHand = -1;
        private volatile UUID activeRoundId;
        private final Map<UUID, List<ActiveHold>> activeRoundHolds = new LinkedHashMap<>();
        private final AtomicInteger extraHoldSeq = new AtomicInteger(1);
        private final Set<UUID> pendingLeavePlayers = new HashSet<>();
        private final Map<UUID, Long> roundPracticeStakedCoins = new HashMap<>();
        private boolean settlementExecuted = false;
        private volatile boolean dealStartInFlight = false;
        private volatile boolean extraHoldInFlight = false;
        private volatile boolean aborted = false;
        private String lastBannerJp = "ベット受付中";

        TableRuntime(InstallationRecord record, BlackjackTableEngine engine) {
            this.record = record;
            this.engine = engine;
        }

        public InstallationRecord record() {
            return record;
        }

        public BlackjackTableEngine engine() {
            return engine;
        }

        public AnimStage stage() {
            return stage;
        }

        public int countdownSecondsRemaining() {
            return countdownTicksRemaining <= 0 ? 0 : (countdownTicksRemaining + 19) / 20;
        }

        public boolean isRoundLocked() {
            return dealStartInFlight || extraHoldInFlight || stage != AnimStage.IDLE;
        }

        public boolean isHoleCardVisuallyRevealed() {
            return stage == AnimStage.DEALER_REVEAL
                    || stage == AnimStage.DEALER_DRAWING
                    || stage == AnimStage.RESULT;
        }
    }

    private final JavaPlugin plugin;
    private volatile LoungeConfig config;
    private final LoungeDatabase db;
    private final Ledger ledger;
    private final Random rng;

    private final Map<String, BlackjackTableVisuals> visualsByInstall = new HashMap<>();
    private final Map<String, TableRuntime> runtimesByInstall = new HashMap<>();
    private final Map<UUID, String> playerToInstall = new HashMap<>();

    private final Map<UUID, Long> practiceChipsByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> selectedChipIdxByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> idleSinceByPlayer = new ConcurrentHashMap<>();
    private volatile LoungeParticipationRegistry participationRegistry;
    private final Map<UUID, Long> actionBarSuppressUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cachedRealBalanceMinor = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cachedDailyWagerMinor = new ConcurrentHashMap<>();
    private final Map<UUID, String> cachedDailyDayKey = new ConcurrentHashMap<>();
    private final Set<UUID> settlingPlayers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> orphanScanInFlight = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> reservedTreasuryByRound = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicInteger> activeSettlementsByRound = new ConcurrentHashMap<>();
    private final Set<CompletableFuture<?>> inFlightFutures = ConcurrentHashMap.newKeySet();

    private volatile Predicate<UUID> externalMatchCheck = id -> false;
    private volatile boolean shuttingDown = false;
    private long tickCounter = 0L;

    public BlackjackManager(
            JavaPlugin plugin, LoungeConfig config, LoungeDatabase db, LoungeEconomy economy) {
        this(plugin, config, db, economy.asLedger(), new Random());
    }

    public BlackjackManager(
            JavaPlugin plugin, LoungeConfig config, LoungeDatabase db, Ledger ledger) {
        this(plugin, config, db, ledger, new Random());
    }

    public BlackjackManager(
            JavaPlugin plugin, LoungeConfig config, LoungeDatabase db, Ledger ledger, Random rng) {
        this.plugin = plugin;
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.rng = Objects.requireNonNull(rng, "rng");
    }

    public void setConfig(LoungeConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public void setExternalMatchCheck(Predicate<UUID> check) {
        this.externalMatchCheck = check == null ? id -> false : check;
    }

    public void setParticipationRegistry(LoungeParticipationRegistry registry) {
        this.participationRegistry = registry;
    }

    private boolean registryReserve(UUID pid, String installId, UUID matchId, State state) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry == null) {
            return true;
        }
        var current = registry.reservationOf(pid);
        if (current.isPresent()) {
            return current.get().gameKind() == GameKind.BLACKJACK
                    && installId.equals(current.get().installId());
        }
        return registry.tryReserve(pid, GameKind.BLACKJACK, installId, matchId, state,
                System.currentTimeMillis()).isPresent();
    }

    private void registryMarkActive(UUID pid, UUID matchId) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry != null && matchId != null && registry.reservationOf(pid).isPresent()) {
            registry.markActiveMatch(pid, matchId, System.currentTimeMillis());
        }
    }

    /** Marks settlement pending and returns the reservation generation captured at mark time (-1 if none). */
    private long registryMarkSettlement(UUID pid) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry == null) {
            return -1L;
        }
        var current = registry.reservationOf(pid);
        if (current.isEmpty()) {
            return -1L;
        }
        long generation = current.get().generation();
        registry.markSettlementPending(pid, System.currentTimeMillis());
        return generation;
    }

    /** Releases only a BLACKJACK reservation for the given install (generation-checked). */
    private void registryRelease(UUID pid, String installId) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry == null || pid == null || installId == null) {
            return;
        }
        registry.reservationOf(pid)
                .filter(res -> res.gameKind() == GameKind.BLACKJACK && installId.equals(res.installId()))
                .ifPresent(res -> registry.release(pid, res.generation()));
    }

    private void registryReleaseIfNotSettling(UUID pid, String installId) {
        if (!settlingPlayers.contains(pid)) {
            registryRelease(pid, installId);
        }
    }

    /** Post-settlement transition, verified against the generation captured at settle start. */
    private void registryAfterSettlement(
            UUID pid, String installId, long expectedGeneration, boolean stillSeatedSameInstall) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry == null || expectedGeneration < 0L) {
            return;
        }
        var current = registry.reservationOf(pid);
        if (current.isEmpty() || current.get().generation() != expectedGeneration
                || current.get().gameKind() != GameKind.BLACKJACK) {
            return;
        }
        if (stillSeatedSameInstall && installId != null && installId.equals(current.get().installId())) {
            registry.release(pid, expectedGeneration);
            registry.tryReserve(pid, GameKind.BLACKJACK, installId, null, State.LOBBY_SEATED,
                    System.currentTimeMillis());
        } else {
            registry.release(pid, expectedGeneration);
        }
    }

    private boolean isDisconnected(UUID pid) {
        return Bukkit.getServer() != null && Bukkit.getPlayer(pid) == null;
    }

    private void registryResetToLobby(UUID pid, String installId) {
        registryRelease(pid, installId);
        registryReserve(pid, installId, null, State.LOBBY_SEATED);
    }

    /** Pure entry gate: same world, allowed world, within the auto-unseat range. */
    public static boolean canEnterTable(
            LoungeConfig config, String playerWorld, String tableWorld, double distanceToCenter) {
        if (config == null || playerWorld == null || tableWorld == null) {
            return false;
        }
        if (!playerWorld.equals(tableWorld) || config.isDisallowedWorld(playerWorld)) {
            return false;
        }
        return Double.isNaN(distanceToCenter) || distanceToCenter <= AUTO_UNSEAT_MAX_DISTANCE;
    }

    /** Pure auto-unseat decision for an unbet, unlocked, non-settling seat. */
    public static boolean shouldAutoUnseat(
            boolean roundLocked, long stagedBetMinor, boolean settling,
            long idleSinceMs, long nowMs, boolean sameWorld, double distanceToCenter) {
        if (roundLocked || stagedBetMinor > 0L || settling) {
            return false;
        }
        if (!sameWorld) {
            return true;
        }
        if (!Double.isNaN(distanceToCenter) && distanceToCenter > AUTO_UNSEAT_MAX_DISTANCE) {
            return true;
        }
        return idleSinceMs >= 0L && nowMs - idleSinceMs >= IDLE_AUTO_UNSEAT_MS;
    }

    private boolean canPlayerEnterTable(Player player, InstallationRecord rec) {
        Location loc = player == null ? null : player.getLocation();
        if (loc == null || loc.getWorld() == null) {
            return rec != null && !config.isDisallowedWorld(rec.world());
        }
        Vec3 center = BlackjackWorldGeometry.tableCenter(rec.origin(), rec.facing());
        double dx = loc.getX() - center.x();
        double dy = loc.getY() - center.y();
        double dz = loc.getZ() - center.z();
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return canEnterTable(config, loc.getWorld().getName(), rec.world(), distance);
    }

    // ---- Visual Lifecycle ----

    public void spawnVisuals(InstallationRecord rec) {
        Objects.requireNonNull(rec, "rec");
        BlackjackTableVisuals existing = visualsByInstall.remove(rec.id());
        if (existing != null) {
            existing.despawn();
        }
        TableRuntime rt = runtimesByInstall.get(rec.id());
        if (rt != null) {
            rt.record = rec;
        }
        BlackjackTableVisuals vis = new BlackjackTableVisuals(rec);
        vis.spawnAll(rt != null ? statusComponent(rt) : idleStatusComponent());
        visualsByInstall.put(rec.id(), vis);
        if (rt != null) {
            syncAllVisuals(rt, false);
        }
    }

    public void despawnVisuals(String installId) {
        if (installId == null) {
            return;
        }
        TableRuntime rt = runtimesByInstall.remove(installId);
        if (rt != null) {
            abortRuntimeSafely(rt, "テーブルが撤去されたためラウンドを終了しました。");
        }
        BlackjackTableVisuals vis = visualsByInstall.remove(installId);
        if (vis != null) {
            vis.despawn();
        }
    }

    public void refreshVisuals(InstallationRecord updated) {
        Objects.requireNonNull(updated, "updated");
        TableRuntime rt = runtimesByInstall.get(updated.id());
        if (rt != null) {
            rt.record = updated;
        }
        BlackjackTableVisuals vis = visualsByInstall.get(updated.id());
        if (vis != null) {
            vis.refresh(updated, rt != null ? statusComponent(rt) : idleStatusComponent());
            if (rt != null) {
                syncAllVisuals(rt, false);
            }
        } else {
            spawnVisuals(updated);
        }
    }

    // ---- Queries ----

    public Optional<TableRuntime> runtimeForInstall(String installId) {
        return Optional.ofNullable(installId == null ? null : runtimesByInstall.get(installId));
    }

    public boolean hasActiveMatch(String installId) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return false;
        }
        return rt.isRoundLocked() || countOccupiedSeats(rt.engine) > 0;
    }

    public boolean isRoundInProgress(String installId) {
        TableRuntime rt = runtimesByInstall.get(installId);
        return rt != null && rt.isRoundLocked();
    }

    public boolean isPlayerInMatch(UUID playerId) {
        return playerId != null
                && (playerToInstall.containsKey(playerId) || settlingPlayers.contains(playerId));
    }

    public String activeInstallIdForPlayer(UUID playerId) {
        return playerId == null ? null : playerToInstall.get(playerId);
    }

    public boolean isPlayerSettling(UUID playerId) {
        return playerId != null && settlingPlayers.contains(playerId);
    }

    public long selectedChipCoins(UUID playerId) {
        int idx = Math.floorMod(selectedChipIdxByPlayer.getOrDefault(playerId, 0), CHIP_DENOMINATIONS.length);
        return CHIP_DENOMINATIONS[idx];
    }

    public long practiceChips(UUID playerId) {
        return practiceChipsByPlayer.computeIfAbsent(
                playerId, k -> config.blackjackPracticeStartingChips());
    }

    // ---- Player Lifecycle & Orphan Recovery ----

    public void handlePlayerJoin(Player player) {
        if (player != null) {
            recoverOrphanHolds(player);
        }
    }

    public void handlePlayerQuit(UUID playerId) {
        if (playerId == null) {
            return;
        }
        actionBarSuppressUntilMs.remove(playerId);
        cachedRealBalanceMinor.remove(playerId);
        cachedDailyWagerMinor.remove(playerId);
        cachedDailyDayKey.remove(playerId);
        idleSinceByPlayer.remove(playerId);

        String installId = playerToInstall.get(playerId);
        if (installId == null) {
            // Not seated at any blackjack table: never touch another game's reservation.
            practiceChipsByPlayer.remove(playerId);
            selectedChipIdxByPlayer.remove(playerId);
            return;
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            playerToInstall.remove(playerId);
            practiceChipsByPlayer.remove(playerId);
            selectedChipIdxByPlayer.remove(playerId);
            registryReleaseIfNotSettling(playerId, installId);
            return;
        }
        if (rt.isRoundLocked()) {
            rt.pendingLeavePlayers.add(playerId);
            autoResolveDisconnectedTurn(rt, playerId);
            return;
        }
        leaveSeatInternal(rt, playerId);
        // After leaveSeatInternal's own practice refund credit: drop the quit player's caches
        // so no entry is re-registered for an offline player.
        practiceChipsByPlayer.remove(playerId);
        selectedChipIdxByPlayer.remove(playerId);
    }

    public void recoverOrphanHolds(Player player) {
        if (player == null || shuttingDown) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (isPlayerLockedOrSettling(playerId) || !orphanScanInFlight.add(playerId)) {
            return;
        }
        CompletableFuture<Void> scanFuture = ledger.listOpenHolds(playerId, HOLD_REASON).thenAccept(holds -> {
            if (holds == null || holds.isEmpty() || shuttingDown || (plugin != null && !plugin.isEnabled())) {
                orphanScanInFlight.remove(playerId);
                return;
            }
            Set<String> pendingIds = new HashSet<>();
            try {
                for (PendingOpRecord op : db.listAllPendingOps()) {
                    if (op.kind() == PendingOpKind.CAPTURE_HOLD
                            || op.kind() == PendingOpKind.ROULETTE_PARTIAL_SETTLE
                            || op.kind() == PendingOpKind.BLACKJACK_PARTIAL_SETTLE) {
                        pendingIds.addAll(WagerEscrowCoordinator.parseTrackedHoldIds(op));
                    }
                }
            } catch (IOException ex) {
                if (plugin != null) {
                    plugin.getLogger().log(Level.WARNING, "Skipping blackjack orphan hold scan", ex);
                }
                orphanScanInFlight.remove(playerId);
                return;
            }
            boolean handed = runOnMain(() -> {
                try {
                    if (shuttingDown || isPlayerLockedOrSettling(playerId)) {
                        return;
                    }
                    Set<String> activeHoldIds = collectActiveRoundHoldIds();
                    for (OpenHoldInfo hold : holds) {
                        if (hold == null || hold.operationId() == null || hold.operationId().isBlank()) {
                            continue;
                        }
                        if (pendingIds.contains(hold.operationId()) || activeHoldIds.contains(hold.operationId())) {
                            continue;
                        }
                        UUID orphanOpId = UUID.nameUUIDFromBytes(
                                ("bj-orphan:" + hold.operationId()).getBytes(StandardCharsets.UTF_8));
                        trackFuture(ledger.releaseHold(orphanOpId, "bj-orphan", hold.operationId())
                                .whenComplete((rel, relErr) -> {
                                    if (relErr == null && rel != null && rel.ok() && plugin != null) {
                                        plugin.getLogger().info("Released orphaned blackjack hold op="
                                                + hold.operationId() + " player=" + playerId);
                                    }
                                }));
                    }
                } finally {
                    orphanScanInFlight.remove(playerId);
                }
            });
            if (!handed) {
                orphanScanInFlight.remove(playerId);
            }
        }).exceptionally(err -> {
            orphanScanInFlight.remove(playerId);
            return null;
        });
        trackFuture(scanFuture);
    }

    // ---- World Direct Interaction ----

    /**
     * Handles direct right-click / left-click on a 3D Blackjack table using surface raycasting
     * per B-216 contract section 2.3.
     */
    public boolean handleWorldInteract(Player player, InstallationRecord rec, boolean rightClick) {
        if (player == null || rec == null || shuttingDown || isDeadOrSpectator(player)) {
            return false;
        }
        Location eye = player.getEyeLocation();
        if (!canPlayerEnterTable(player, rec)) {
            sendFeedbackActionBar(player, "テーブルに近づいてください（12m以内・同じワールド）", NamedTextColor.YELLOW);
            return true;
        }
        Vector dir = eye.getDirection();
        HitZone hit = BlackjackWorldGeometry.raycastTableSurface(
                rec.origin(),
                rec.facing(),
                new Vec3(eye.getX(), eye.getY(), eye.getZ()),
                new Vec3(dir.getX(), dir.getY(), dir.getZ()),
                INTERACT_MAX_DISTANCE);
        return handleHitZoneAction(player, rec, hit, rightClick);
    }

    boolean handleHitZoneAction(Player player, InstallationRecord rec, HitZone hit, boolean rightClick) {
        TableRuntime rt = getOrCreateRuntime(rec);
        UUID pid = player.getUniqueId();
        ActionResult res = new ActionResult(false, "操作できません", "NOOP");

        if (!hit.isHit() || hit.type() == HitZoneType.DEALER_AREA || hit.type() == HitZoneType.TABLE_RIM) {
            String hint = switch (rt.stage) {
                case IDLE -> "席を右クリックでベット / シューでディール / トレイでチップ・モード切替";
                case INSURANCE -> "席またはシューを右クリック=保険加入 / 左クリック=見送り";
                case PLAYER_TURN -> "席: 右=HIT 左=STAND | トレイ: 右=DOUBLE 左=SPLIT | シュー左=SURRENDER";
                default -> "演出進行中です...";
            };
            sendFeedbackActionBar(player, hint, NamedTextColor.GRAY);
            return true;
        }

        if (rt.dealStartInFlight || rt.extraHoldInFlight) {
            sendFeedbackActionBar(player, "残高・金庫確認中です...", NamedTextColor.YELLOW);
            return true;
        }

        switch (rt.stage) {
            case IDLE -> {
                res = switch (hit.type()) {
                    case SEAT -> rightClick
                            ? betOnSeat(player, rec, hit.seatIndex(), selectedChipCoins(pid))
                            : undoOrRebet(player, rec);
                    case SHOE -> rightClick
                            ? dealOrReady(player, rec.id())
                            : refillPracticeChips(player, rec.id());
                    case CHIP_TRAY -> rightClick
                            ? cycleChipDenomination(player)
                            : togglePracticeMode(player, rec);
                    default -> new ActionResult(false, "操作できるエリアを狙ってください", "NOOP");
                };
            }
            case INSURANCE -> {
                if (hit.type() == HitZoneType.SEAT || hit.type() == HitZoneType.SHOE) {
                    res = decideInsurance(player, rec.id(), rightClick);
                } else {
                    res = new ActionResult(false, "保険選択中: 席/シュー右クリック=加入 / 左クリック=見送り", "INSURANCE_WAIT");
                }
            }
            case PLAYER_TURN -> {
                res = switch (hit.type()) {
                    case SEAT -> rightClick ? hit(player, rec.id()) : stand(player, rec.id());
                    case CHIP_TRAY -> rightClick ? doubleDown(player, rec.id()) : split(player, rec.id());
                    case SHOE -> !rightClick
                            ? surrender(player, rec.id())
                            : new ActionResult(false, "サレンダーはカードシューを左クリックしてください", "USE_LEFT_CLICK");
                    default -> new ActionResult(false, "手番アクションを選択してください", "NOOP");
                };
            }
            case DEALING, DEALER_REVEAL, DEALER_DRAWING -> {
                res = new ActionResult(false, "カード演出中です...", "ANIMATING");
            }
            case RESULT -> {
                // Allow immediate next-round bet/rebet or wait for auto-reset
                if (hit.type() == HitZoneType.SEAT && rightClick) {
                    resetRoundToBetting(rt);
                    res = betOnSeat(player, rec, hit.seatIndex(), selectedChipCoins(pid));
                } else if (hit.type() == HitZoneType.CHIP_TRAY) {
                    res = rightClick ? cycleChipDenomination(player) : new ActionResult(false, "結果表示中です", "RESULT_WAIT");
                } else {
                    res = new ActionResult(false, "まもなく次ラウンドへ移行します...", "RESULT_WAIT");
                }
            }
        }

        sendFeedbackActionBar(player, res.messageJp(), res.ok() ? NamedTextColor.GREEN : NamedTextColor.RED);
        if (!res.ok()) {
            playPlayerSound(player, "block.note_block.bass", 0.5f, 0.8f);
        }
        return true;
    }

    // ---- Command & Action API ----

    public ActionResult betOnSeat(Player player, InstallationRecord rec, int preferredSeatIndex, long amountCoins) {
        if (player == null || rec == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        if (!BlackjackTableEngine.isValidBetAmount(amountCoins)) {
            return new ActionResult(
                    false,
                    "ベット額は " + BlackjackTableEngine.MIN_BET_COINS
                            + " 以上かつ " + BlackjackTableEngine.BET_STEP_COINS + " 単位で指定してください",
                    "INVALID_BET");
        }
        UUID pid = player.getUniqueId();
        if (settlingPlayers.contains(pid)) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        if (externalMatchCheck.test(pid)) {
            return new ActionResult(false, "他のラウンジゲームに参加中のため着席できません。", "OTHER_MATCH");
        }
        String existingInstall = playerToInstall.get(pid);
        if (existingInstall != null && !existingInstall.equals(rec.id())) {
            return new ActionResult(false, "別のブラックジャックテーブルに着席中です (先に退席してください)。", "SEATED_ELSEWHERE");
        }
        if (!canPlayerEnterTable(player, rec)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        TableRuntime rt = getOrCreateRuntime(rec);
        if (rt.stage == AnimStage.RESULT) {
            resetRoundToBetting(rt);
        }
        if (rt.isRoundLocked()) {
            return new ActionResult(false, "ラウンド進行中はベットできません", "ROUND_IN_PROGRESS");
        }

        Optional<SeatState> existingSeat = rt.engine.findSeatByPlayer(pid);
        int targetSeat = preferredSeatIndex;
        boolean practiceMode = true; // Safe default on first seat
        if (existingSeat.isPresent()) {
            targetSeat = existingSeat.get().seatIndex();
            practiceMode = existingSeat.get().practiceMode();
        } else if (targetSeat < 0 || targetSeat >= BlackjackTableEngine.MAX_SEATS || rt.engine.seat(targetSeat).isOccupied()) {
            targetSeat = findFirstEmptySeat(rt.engine);
            if (targetSeat < 0) {
                return new ActionResult(false, "満席です (最大5名)", "TABLE_FULL");
            }
        }

        if (practiceMode) {
            long chips = practiceChips(pid);
            if (chips < amountCoins) {
                return new ActionResult(
                        false,
                        "練習チップ不足 (残高 " + chips + " / シュー左クリックで補充可)",
                        "INSUFFICIENT_PRACTICE_CHIPS");
            }
        } else {
            long balCoins = cachedRealBalanceCoins(pid);
            long dailyRem = cachedDailyRemainingCoins(pid);
            long alreadyStaged = existingSeat.map(SeatState::stagedBetMinor).orElse(0L);
            long totalNeededCoins;
            try {
                totalNeededCoins = Math.addExact(alreadyStaged, amountCoins);
            } catch (ArithmeticException ex) {
                return new ActionResult(false, "ベット額が上限を超えています", "MAX_WAGER_EXCEEDED");
            }
            if (balCoins < totalNeededCoins) {
                refreshPlayerEconomyCacheAsync(pid);
                return new ActionResult(
                        false,
                        "所持コイン不足 (残高 " + balCoins + "C / 必要 " + totalNeededCoins + "C)",
                        "INSUFFICIENT_REAL_COINS");
            }
            if (dailyRem < totalNeededCoins) {
                return new ActionResult(
                        false,
                        "本日の賭け上限を超過します (本日残り " + dailyRem + "C)",
                        "DAILY_LIMIT_EXCEEDED");
            }
        }

        boolean reservedHere = existingSeat.isEmpty()
                && participationRegistry != null
                && participationRegistry.reservationOf(pid).isEmpty();
        if (existingSeat.isEmpty()
                && !registryReserve(pid, rec.id(), null, State.LOBBY_SEATED)) {
            return new ActionResult(false, "他のラウンジゲームに参加中のため着席できません。", "OTHER_MATCH");
        }
        long maxRoundCoins = maxRoundWagerCoins();
        ActionResult res = rt.engine.placeBet(
                targetSeat, pid, player.getName(), amountCoins, practiceMode, maxRoundCoins);
        if (!res.ok()) {
            if (reservedHere) {
                registryRelease(pid, rec.id());
            }
            return res;
        }
        if (practiceMode) {
            practiceChipsByPlayer.put(pid, practiceChips(pid) - amountCoins);
        } else {
            refreshPlayerEconomyCacheAsync(pid);
        }
        playerToInstall.put(pid, rec.id());
        rt.lastBannerJp = player.getName() + " が " + amountCoins + (practiceMode ? " チップ" : "C") + " ベット";
        maybeStartMultiplayerCountdown(rt);
        playTableSound(rt, "block.amethyst_block.place", 0.55f, 1.35f);
        syncAllVisuals(rt, false);
        return res;
    }

    public ActionResult undoOrRebet(Player player, InstallationRecord rec) {
        if (player == null || rec == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        if (!canPlayerEnterTable(player, rec)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        if (settlingPlayers.contains(player.getUniqueId())) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        TableRuntime rt = getOrCreateRuntime(rec);
        if (rt.stage == AnimStage.RESULT) {
            resetRoundToBetting(rt);
        }
        if (rt.isRoundLocked()) {
            return new ActionResult(false, "ベット受付中のみ操作できます", "ROUND_IN_PROGRESS");
        }
        UUID pid = player.getUniqueId();
        SeatState seat = rt.engine.findSeatByPlayer(pid).orElse(null);
        if (seat == null) {
            return new ActionResult(false, "先に席を右クリックして着席・ベットしてください", "NOT_SEATED");
        }
        if (seat.stagedBetMinor() > 0L) {
            long before = seat.stagedBetMinor();
            ActionResult res = rt.engine.removeLastChip(pid);
            if (res.ok()) {
                long removed = before - seat.stagedBetMinor();
                if (seat.practiceMode() && removed > 0L) {
                    practiceChipsByPlayer.put(pid, practiceChips(pid) + removed);
                }
                if (!hasAnyStagedBets(rt.engine)) {
                    rt.countdownTicksRemaining = -1;
                }
                playTableSound(rt, "ui.button.click", 0.5f, 0.9f);
                syncAllVisuals(rt, false);
            }
            return res;
        }
        // Staged bet is 0 -> rebet last round amount
        long lastBet = seat.lastRoundBetMinor();
        if (lastBet <= 0L) {
            return new ActionResult(false, "取り消すチップも前回ベット履歴もありません", "NO_LAST_BET");
        }
        if (seat.practiceMode()) {
            if (practiceChips(pid) < lastBet) {
                return new ActionResult(false, "練習チップ不足のためリベットできません", "INSUFFICIENT_PRACTICE_CHIPS");
            }
        } else {
            long balCoins = cachedRealBalanceCoins(pid);
            long dailyRem = cachedDailyRemainingCoins(pid);
            if (balCoins < lastBet) {
                refreshPlayerEconomyCacheAsync(pid);
                return new ActionResult(
                        false,
                        "所持コイン不足のためリベットできません (残高 " + balCoins + "C / 必要 " + lastBet + "C)",
                        "INSUFFICIENT_REAL_COINS");
            }
            if (dailyRem < lastBet) {
                return new ActionResult(
                        false,
                        "本日の賭け上限を超過するためリベットできません (本日残り " + dailyRem + "C)",
                        "DAILY_LIMIT_EXCEEDED");
            }
        }
        ActionResult res = rt.engine.rebet(pid, maxRoundWagerCoins());
        if (res.ok()) {
            if (seat.practiceMode()) {
                practiceChipsByPlayer.put(pid, practiceChips(pid) - lastBet);
            } else {
                refreshPlayerEconomyCacheAsync(pid);
            }
            maybeStartMultiplayerCountdown(rt);
            playTableSound(rt, "block.amethyst_block.place", 0.55f, 1.25f);
            syncAllVisuals(rt, false);
        }
        return res;
    }

    public ActionResult cycleChipDenomination(Player player) {
        if (player == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        UUID pid = player.getUniqueId();
        int next = (selectedChipIdxByPlayer.getOrDefault(pid, 0) + 1) % CHIP_DENOMINATIONS.length;
        selectedChipIdxByPlayer.put(pid, next);
        long amt = CHIP_DENOMINATIONS[next];
        playPlayerSound(player, "ui.button.click", 0.6f, 1.3f);
        return new ActionResult(true, "選択チップ額: " + amt, "CHIP_CHANGED");
    }

    public ActionResult setChipDenomination(Player player, long amountCoins) {
        if (player == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        for (int i = 0; i < CHIP_DENOMINATIONS.length; i++) {
            if (CHIP_DENOMINATIONS[i] == amountCoins) {
                selectedChipIdxByPlayer.put(player.getUniqueId(), i);
                return new ActionResult(true, "選択チップ額を " + amountCoins + " に設定しました", "CHIP_CHANGED");
            }
        }
        return new ActionResult(false, "チップ額は 100 / 500 / 1000 / 5000 / 10000 から選択してください", "INVALID_CHIP");
    }

    public ActionResult togglePracticeMode(Player player, InstallationRecord rec) {
        TableRuntime rt = getOrCreateRuntime(rec);
        SeatState seat = rt.engine.findSeatByPlayer(player.getUniqueId()).orElse(null);
        boolean nextPractice = seat != null && !seat.practiceMode();
        return setPracticeMode(player, rec, nextPractice);
    }

    public ActionResult setPracticeMode(Player player, InstallationRecord rec, boolean practiceMode) {
        if (player == null || rec == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        UUID pid = player.getUniqueId();
        if (settlingPlayers.contains(pid)) {
            return new ActionResult(false, "前回のコイン精算処理中です", "SETTLING");
        }
        if (externalMatchCheck.test(pid)) {
            return new ActionResult(false, "他のラウンジゲームに参加中です", "OTHER_MATCH");
        }
        String existingInstall = playerToInstall.get(pid);
        if (existingInstall != null && !existingInstall.equals(rec.id())) {
            return new ActionResult(false, "別のブラックジャックテーブルに着席中です", "SEATED_ELSEWHERE");
        }
        if (!canPlayerEnterTable(player, rec)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        TableRuntime rt = getOrCreateRuntime(rec);
        if (rt.isRoundLocked()) {
            return new ActionResult(false, "ラウンド進行中はモードを切り替えられません", "ROUND_IN_PROGRESS");
        }
        SeatState seat = rt.engine.findSeatByPlayer(pid).orElse(null);
        if (seat == null) {
            int free = findFirstEmptySeat(rt.engine);
            if (free < 0) {
                return new ActionResult(false, "満席です (最大5名)", "TABLE_FULL");
            }
            // Seat player with 0 bet by placing & clearing would mutate chipStack; instead require a bet or switch on existing
            return new ActionResult(false, "先に席を右クリックして着席してからモードを切り替えてください", "NOT_SEATED");
        }
        long refundPractice = seat.practiceMode() ? seat.stagedBetMinor() : 0L;
        ActionResult res = rt.engine.setPracticeMode(pid, practiceMode);
        if (res.ok()) {
            if (refundPractice > 0L) {
                practiceChipsByPlayer.put(pid, practiceChips(pid) + refundPractice);
            }
            if (!practiceMode) {
                refreshPlayerEconomyCacheAsync(pid);
            }
            if (!hasAnyStagedBets(rt.engine)) {
                rt.countdownTicksRemaining = -1;
            }
            playPlayerSound(player, "block.note_block.chime", 0.6f, practiceMode ? 1.1f : 1.4f);
            syncAllVisuals(rt, false);
        }
        return res;
    }

    public ActionResult refillPracticeChips(Player player, String installId) {
        if (player == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        UUID pid = player.getUniqueId();
        long target = config.blackjackPracticeStartingChips();
        long current = practiceChips(pid);
        long next = Math.max(current, target);
        practiceChipsByPlayer.put(pid, next);
        playPlayerSound(player, "entity.experience_orb.pickup", 0.6f, 1.3f);
        if (installId != null) {
            TableRuntime rt = runtimesByInstall.get(installId);
            if (rt != null) {
                syncAllVisuals(rt, false);
            }
        }
        return new ActionResult(true, "練習チップを " + next + " に補充しました", "PRACTICE_REFILLED");
    }

    public ActionResult dealOrReady(Player player, String installId) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return new ActionResult(false, "先にテーブルに着席・ベットしてください", "NOT_SEATED");
        }
        if (!canPlayerEnterTable(player, rt.record)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        if (settlingPlayers.contains(player.getUniqueId())) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        if (rt.stage == AnimStage.RESULT) {
            resetRoundToBetting(rt);
        }
        if (rt.isRoundLocked()) {
            return new ActionResult(false, "すでにラウンドが進行中です", "ROUND_IN_PROGRESS");
        }
        UUID pid = player.getUniqueId();
        ActionResult readyRes = rt.engine.setReadyForDeal(pid, true);
        if (!readyRes.ok()) {
            return readyRes;
        }
        if (rt.engine.allSeatedBettorsReady()) {
            triggerDealStart(rt);
            return new ActionResult(true, "ディールを開始します！", "DEAL_REQUESTED");
        }
        if (rt.countdownTicksRemaining < 0) {
            rt.countdownTicksRemaining = config.blackjackCountdownSeconds() * 20;
        }
        rt.lastBannerJp = "ディール準備完了 (他プレイヤー待機中: " + rt.countdownSecondsRemaining() + "秒)";
        syncAllVisuals(rt, false);
        return new ActionResult(true, rt.lastBannerJp, "READY");
    }

    public ActionResult decideInsurance(Player player, String installId, boolean takeInsurance) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null || rt.stage != AnimStage.INSURANCE) {
            return new ActionResult(false, "現在は保険選択フェーズではありません", "NOT_INSURANCE_PHASE");
        }
        if (rt.extraHoldInFlight) {
            return new ActionResult(false, "決済確認中です...", "HOLD_IN_FLIGHT");
        }
        UUID pid = player.getUniqueId();
        SeatState seat = rt.engine.findSeatByPlayer(pid).orElse(null);
        if (seat == null || seat.hands().isEmpty()) {
            return new ActionResult(false, "このラウンドに参加していません", "NOT_IN_ROUND");
        }
        if (seat.insuranceDecision() != null) {
            return new ActionResult(false, "すでに保険の選択を完了しています", "INSURANCE_ALREADY_DECIDED");
        }

        if (!takeInsurance || seat.practiceMode()) {
            long insCost = takeInsurance ? seat.hands().get(0).betMinor() / 2L : 0L;
            if (takeInsurance && seat.practiceMode()) {
                if (insCost <= 0L) {
                    return new ActionResult(false, "保険ベット額を計算できません", "INVALID_INSURANCE_AMOUNT");
                }
                if (practiceChips(pid) < insCost) {
                    return new ActionResult(false, "練習チップ不足のため保険に加入できません", "INSUFFICIENT_PRACTICE_CHIPS");
                }
            }
            ActionResult res = rt.engine.decideInsurance(pid, takeInsurance, maxRoundWagerCoins());
            if (res.ok()) {
                if (takeInsurance && seat.practiceMode()) {
                    practiceChipsByPlayer.put(pid, practiceChips(pid) - insCost);
                    rt.roundPracticeStakedCoins.merge(pid, insCost, Long::sum);
                }
                afterInsuranceAction(rt, res);
            }
            return res;
        }

        // Real-coin insurance: acquire additional hold & treasury reservation first
        long insCostCoins = seat.hands().get(0).betMinor() / 2L;
        if (insCostCoins <= 0L) {
            return new ActionResult(false, "保険ベット額を計算できません", "INVALID_INSURANCE_AMOUNT");
        }
        if (seat.totalWagerMinor() + insCostCoins > maxRoundWagerCoins()) {
            return new ActionResult(false, "1ラウンドの上限額を超えています", "MAX_WAGER_EXCEEDED");
        }
        long insCostMinor = Math.multiplyExact(insCostCoins, LoungeConfig.MINOR_PER_COIN);
        long extraLiabilityMinor = Math.multiplyExact(insCostMinor, 2L);
        return acquireExtraHoldAndApply(
                rt,
                player,
                insCostMinor,
                extraLiabilityMinor,
                "ins",
                () -> {
                    ActionResult res = rt.engine.decideInsurance(pid, true, maxRoundWagerCoins());
                    if (res.ok()) {
                        afterInsuranceAction(rt, res);
                    }
                    return res;
                });
    }

    public ActionResult hit(Player player, String installId) {
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        TableRuntime rt = validateTurnRuntime(player, installId);
        if (rt == null) {
            return new ActionResult(false, "現在はプレイヤーターンではありません", "NOT_PLAYER_TURN");
        }
        if (rt.extraHoldInFlight) {
            return new ActionResult(false, "決済確認中です...", "HOLD_IN_FLIGHT");
        }
        ActionResult res = rt.engine.hit(player.getUniqueId());
        if (res.ok()) {
            playTableSound(rt, "item.book.page_turn", 0.8f, 1.15f);
            afterPlayerTurnAction(rt, true);
        }
        return res;
    }

    public ActionResult stand(Player player, String installId) {
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        TableRuntime rt = validateTurnRuntime(player, installId);
        if (rt == null) {
            return new ActionResult(false, "現在はプレイヤーターンではありません", "NOT_PLAYER_TURN");
        }
        if (rt.extraHoldInFlight) {
            return new ActionResult(false, "決済確認中です...", "HOLD_IN_FLIGHT");
        }
        ActionResult res = rt.engine.stand(player.getUniqueId());
        if (res.ok()) {
            playTableSound(rt, "block.wooden_button.click_on", 0.7f, 1.0f);
            afterPlayerTurnAction(rt, false);
        }
        return res;
    }

    public ActionResult surrender(Player player, String installId) {
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        TableRuntime rt = validateTurnRuntime(player, installId);
        if (rt == null) {
            return new ActionResult(false, "現在はプレイヤーターンではありません", "NOT_PLAYER_TURN");
        }
        if (rt.extraHoldInFlight) {
            return new ActionResult(false, "決済確認中です...", "HOLD_IN_FLIGHT");
        }
        ActionResult res = rt.engine.surrender(player.getUniqueId());
        if (res.ok()) {
            playTableSound(rt, "block.note_block.bass", 0.7f, 0.9f);
            afterPlayerTurnAction(rt, false);
        }
        return res;
    }

    public ActionResult doubleDown(Player player, String installId) {
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        TableRuntime rt = validateTurnRuntime(player, installId);
        if (rt == null) {
            return new ActionResult(false, "現在はプレイヤーターンではありません", "NOT_PLAYER_TURN");
        }
        if (rt.extraHoldInFlight) {
            return new ActionResult(false, "決済確認中です...", "HOLD_IN_FLIGHT");
        }
        UUID pid = player.getUniqueId();
        if (!pid.equals(rt.engine.activePlayerId().orElse(null))) {
            return new ActionResult(false, "あなたの手番ではありません", "NOT_YOUR_TURN");
        }
        SeatState seat = rt.engine.seat(rt.engine.activeSeatIndex());
        PlayerHand hand = seat.hands().get(rt.engine.activeHandIndex());
        if (hand.cards().size() != 2) {
            return new ActionResult(false, "ダブルダウンは初期2枚のときのみ可能です", "DOUBLE_ONLY_ON_TWO_CARDS");
        }
        long addBetCoins = hand.betMinor();
        if (seat.totalWagerMinor() + addBetCoins > maxRoundWagerCoins()) {
            return new ActionResult(false, "1ラウンドの上限額を超えています", "MAX_WAGER_EXCEEDED");
        }

        if (seat.practiceMode()) {
            if (practiceChips(pid) < addBetCoins) {
                return new ActionResult(false, "練習チップ不足のためダブルダウンできません", "INSUFFICIENT_PRACTICE_CHIPS");
            }
            ActionResult res = rt.engine.doubleDown(pid, maxRoundWagerCoins());
            if (res.ok()) {
                practiceChipsByPlayer.put(pid, practiceChips(pid) - addBetCoins);
                rt.roundPracticeStakedCoins.merge(pid, addBetCoins, Long::sum);
                playTableSound(rt, "block.amethyst_block.place", 0.75f, 1.4f);
                afterPlayerTurnAction(rt, true);
            }
            return res;
        }

        long addBetMinor = Math.multiplyExact(addBetCoins, LoungeConfig.MINOR_PER_COIN);
        return acquireExtraHoldAndApply(
                rt,
                player,
                addBetMinor,
                addBetMinor,
                "dbl",
                () -> {
                    ActionResult res = rt.engine.doubleDown(pid, maxRoundWagerCoins());
                    if (res.ok()) {
                        playTableSound(rt, "block.amethyst_block.place", 0.75f, 1.4f);
                        afterPlayerTurnAction(rt, true);
                    }
                    return res;
                });
    }

    public ActionResult split(Player player, String installId) {
        if (isDeadOrSpectator(player)) {
            return new ActionResult(false, "死亡中またはスペクテイターモードでは操作できません", "PLAYER_INELIGIBLE");
        }
        TableRuntime rt = validateTurnRuntime(player, installId);
        if (rt == null) {
            return new ActionResult(false, "現在はプレイヤーターンではありません", "NOT_PLAYER_TURN");
        }
        if (rt.extraHoldInFlight) {
            return new ActionResult(false, "決済確認中です...", "HOLD_IN_FLIGHT");
        }
        UUID pid = player.getUniqueId();
        if (!pid.equals(rt.engine.activePlayerId().orElse(null))) {
            return new ActionResult(false, "あなたの手番ではありません", "NOT_YOUR_TURN");
        }
        SeatState seat = rt.engine.seat(rt.engine.activeSeatIndex());
        PlayerHand hand = seat.hands().get(rt.engine.activeHandIndex());
        if (seat.hands().size() >= BlackjackTableEngine.MAX_HANDS_PER_SEAT || !hand.canSplitPair()) {
            return new ActionResult(false, "同値の初期2枚のみ1回スプリットできます", "CANNOT_SPLIT");
        }
        long addBetCoins = hand.betMinor();
        if (seat.totalWagerMinor() + addBetCoins > maxRoundWagerCoins()) {
            return new ActionResult(false, "1ラウンドの上限額を超えています", "MAX_WAGER_EXCEEDED");
        }

        if (seat.practiceMode()) {
            if (practiceChips(pid) < addBetCoins) {
                return new ActionResult(false, "練習チップ不足のためスプリットできません", "INSUFFICIENT_PRACTICE_CHIPS");
            }
            ActionResult res = rt.engine.split(pid, maxRoundWagerCoins());
            if (res.ok()) {
                practiceChipsByPlayer.put(pid, practiceChips(pid) - addBetCoins);
                rt.roundPracticeStakedCoins.merge(pid, addBetCoins, Long::sum);
                playTableSound(rt, "item.book.page_turn", 0.85f, 1.25f);
                afterPlayerTurnAction(rt, true);
            }
            return res;
        }

        long addBetMinor = Math.multiplyExact(addBetCoins, LoungeConfig.MINOR_PER_COIN);
        return acquireExtraHoldAndApply(
                rt,
                player,
                addBetMinor,
                addBetMinor,
                "spl",
                () -> {
                    ActionResult res = rt.engine.split(pid, maxRoundWagerCoins());
                    if (res.ok()) {
                        playTableSound(rt, "item.book.page_turn", 0.85f, 1.25f);
                        afterPlayerTurnAction(rt, true);
                    }
                    return res;
                });
    }

    public ActionResult leaveSeat(Player player, String installId) {
        if (player == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        UUID pid = player.getUniqueId();
        String targetInstall = installId != null ? installId : playerToInstall.get(pid);
        if (targetInstall == null) {
            return new ActionResult(true, "着席していません", "NOT_SEATED");
        }
        TableRuntime rt = runtimesByInstall.get(targetInstall);
        if (rt == null) {
            playerToInstall.remove(pid);
            registryReleaseIfNotSettling(pid, targetInstall);
            return new ActionResult(true, "退席しました", "UNSEATED");
        }
        if (rt.isRoundLocked()) {
            rt.pendingLeavePlayers.add(pid);
            return new ActionResult(true, "このラウンド終了後に自動退席します", "UNSEAT_DEFERRED");
        }
        return leaveSeatInternal(rt, pid);
    }

    // ---- 1-Tick Main Loop ----

    public void tick() {
        tick(System.currentTimeMillis());
    }

    public void tick(long nowMs) {
        if (shuttingDown) {
            return;
        }
        tickCounter++;

        for (BlackjackTableVisuals vis : visualsByInstall.values()) {
            vis.tickAnimations();
        }

        for (TableRuntime rt : List.copyOf(runtimesByInstall.values())) {
            tickIdleAutoUnseat(rt, nowMs);
            tickRuntime(rt);
        }

        if (tickCounter % 2 == 0) {
            tickAimGuidesAndParticles((tickCounter % 4) == 0);
        }
    }

    /**
     * Auto-unseats seated players who placed no bet while the table is idle: after 120s without
     * betting, or immediately when beyond 12m from the table center / in another world.
     * Locked rounds, staged bets, and settling players are never auto-unseated.
     */
    private void tickIdleAutoUnseat(TableRuntime rt, long nowMs) {
        boolean roundLocked = rt.isRoundLocked();
        for (SeatState seat : List.copyOf(rt.engine.seats())) {
            if (!seat.isOccupied()) {
                continue;
            }
            UUID pid = seat.playerId();
            boolean sameWorld = true;
            double distance = Double.NaN;
            Player online = Bukkit.getServer() == null ? null : Bukkit.getPlayer(pid);
            if (online != null) {
                Location loc = online.getLocation();
                if (loc != null && loc.getWorld() != null) {
                    sameWorld = loc.getWorld().getName().equals(rt.record.world());
                    Vec3 center = BlackjackWorldGeometry.tableCenter(rt.record.origin(), rt.record.facing());
                    double dx = loc.getX() - center.x();
                    double dy = loc.getY() - center.y();
                    double dz = loc.getZ() - center.z();
                    distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
                }
            }
            boolean settling = settlingPlayers.contains(pid);
            Long idleSinceBoxed = idleSinceByPlayer.get(pid);
            long idleSince = idleSinceBoxed == null ? -1L : idleSinceBoxed;
            if (shouldAutoUnseat(roundLocked, seat.stagedBetMinor(), settling, idleSince, nowMs, sameWorld, distance)) {
                leaveSeatInternal(rt, pid);
                continue;
            }
            if (roundLocked || seat.stagedBetMinor() > 0L || settling) {
                idleSinceByPlayer.remove(pid);
            } else {
                idleSinceByPlayer.computeIfAbsent(pid, ignored -> nowMs);
            }
        }
    }

    /**
     * Admin recovery: unseats every non-locked, non-betting, non-settling player at the table.
     * Returns false (changing nothing) when any locked bet or settling player is present.
     */
    public boolean forceUnseatNonLockedPlayers(String installId) {
        if (installId == null) {
            return false;
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return true;
        }
        if (rt.isRoundLocked()) {
            return false;
        }
        List<UUID> seated = new ArrayList<>();
        for (SeatState seat : rt.engine.seats()) {
            if (!seat.isOccupied()) {
                continue;
            }
            if (seat.stagedBetMinor() > 0L || settlingPlayers.contains(seat.playerId())) {
                return false;
            }
            seated.add(seat.playerId());
        }
        for (UUID pid : seated) {
            leaveSeatInternal(rt, pid);
        }
        return true;
    }

    private void tickRuntime(TableRuntime rt) {
        switch (rt.stage) {
            case IDLE -> {
                if (!rt.dealStartInFlight && rt.countdownTicksRemaining > 0) {
                    rt.countdownTicksRemaining--;
                    if (rt.countdownTicksRemaining == 0) {
                        rt.countdownTicksRemaining = -1;
                        if (hasAnyStagedBets(rt.engine)) {
                            triggerDealStart(rt);
                        }
                    } else if (rt.countdownTicksRemaining % 20 == 0) {
                        rt.lastBannerJp = "ディール開始まで " + rt.countdownSecondsRemaining() + "秒";
                        syncStatusAndBadges(rt);
                    }
                }
            }
            case DEALING -> tickDealing(rt);
            case INSURANCE -> tickInsurance(rt);
            case PLAYER_TURN -> tickPlayerTurn(rt);
            case DEALER_REVEAL -> tickDealerReveal(rt);
            case DEALER_DRAWING -> tickDealerDrawing(rt);
            case RESULT -> tickResultReset(rt);
        }
    }

    private void tickDealing(TableRuntime rt) {
        List<DealStep> steps = rt.engine.lastDealSteps();
        if (rt.stageTickCounter % DEAL_STEP_INTERVAL_TICKS == 0) {
            if (rt.dealStepIndex < steps.size()) {
                DealStep step = steps.get(rt.dealStepIndex++);
                renderDealStep(rt, step);
                playTableSound(rt, "item.book.page_turn", 0.7f, 1.05f + rt.dealStepIndex * 0.03f);
            } else {
                // Dealing animation finished -> transition according to engine phase
                enterPostDealStage(rt);
                return;
            }
        }
        rt.stageTickCounter++;
    }

    private void tickInsurance(TableRuntime rt) {
        rt.stageTickCounter++;
        if (rt.stageTickCounter >= INSURANCE_TIMEOUT_TICKS && !rt.extraHoldInFlight) {
            for (SeatState seat : rt.engine.seats()) {
                if (!seat.hands().isEmpty() && seat.insuranceDecision() == null) {
                    rt.engine.decideInsurance(seat.playerId(), false, maxRoundWagerCoins());
                }
            }
            afterInsuranceAction(rt, new ActionResult(true, "保険受付終了", "INSURANCE_TIMEOUT"));
        } else if (rt.stageTickCounter % 20 == 0) {
            syncStatusAndBadges(rt);
        }
    }

    private void tickPlayerTurn(TableRuntime rt) {
        if (rt.engine.phase() != Phase.PLAYER_TURN) {
            beginDealerRevealStage(rt);
            return;
        }
        int curSeat = rt.engine.activeSeatIndex();
        int curHand = rt.engine.activeHandIndex();
        if (curSeat != rt.lastTrackedTurnSeat || curHand != rt.lastTrackedTurnHand) {
            rt.lastTrackedTurnSeat = curSeat;
            rt.lastTrackedTurnHand = curHand;
            rt.stageTickCounter = 0;
            UUID activePid = rt.engine.activePlayerId().orElse(null);
            if (activePid != null && rt.pendingLeavePlayers.contains(activePid)) {
                rt.engine.stand(activePid);
                afterPlayerTurnAction(rt, false);
                return;
            }
            syncStatusAndBadges(rt);
            return;
        }
        rt.stageTickCounter++;
        if (rt.stageTickCounter >= PLAYER_TURN_TIMEOUT_TICKS && !rt.extraHoldInFlight) {
            UUID activePid = rt.engine.activePlayerId().orElse(null);
            if (activePid != null) {
                rt.engine.stand(activePid);
                if (Bukkit.getServer() != null) {
                    Player p = Bukkit.getPlayer(activePid);
                    if (p != null && p.isOnline()) {
                        LoungeTexts.sendWarn(p, "30秒経過したため自動スタンドしました。");
                    }
                }
                afterPlayerTurnAction(rt, false);
            }
        } else if (rt.stageTickCounter % 20 == 0) {
            syncStatusAndBadges(rt);
        }
    }

    private void tickDealerReveal(TableRuntime rt) {
        rt.stageTickCounter++;
        if (rt.stageTickCounter >= HOLE_REVEAL_TICKS) {
            List<BlackjackCard> dealerCards = rt.engine.visibleDealerCards();
            if (dealerCards.size() > 2) {
                rt.stage = AnimStage.DEALER_DRAWING;
                rt.stageTickCounter = 0;
                rt.dealerShownCardCount = 2;
                syncStatusAndBadges(rt);
            } else {
                completeRoundAndSettle(rt);
            }
        }
    }

    private void tickDealerDrawing(TableRuntime rt) {
        List<BlackjackCard> dealerCards = rt.engine.visibleDealerCards();
        if (rt.stageTickCounter % DEALER_DRAW_INTERVAL_TICKS == 0) {
            if (rt.dealerShownCardCount < dealerCards.size()) {
                rt.dealerShownCardCount++;
                syncDealerCardsVisual(rt, rt.dealerShownCardCount, true, true);
                playTableSound(rt, "item.book.page_turn", 0.75f, 1.15f);
                syncStatusAndBadges(rt);
            } else {
                completeRoundAndSettle(rt);
                return;
            }
        }
        rt.stageTickCounter++;
    }

    private void tickResultReset(TableRuntime rt) {
        rt.stageTickCounter++;
        if (rt.stageTickCounter >= RESULT_RESET_TICKS) {
            resetRoundToBetting(rt);
        }
    }

    // ---- 2-Tick Live ActionBar & 4-Tick Aim Particle Highlight ----

    private void tickAimGuidesAndParticles(boolean emitParticles) {
        if (Bukkit.getServer() == null || visualsByInstall.isEmpty()) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.isDead() || player.getGameMode() == GameMode.SPECTATOR) {
                continue;
            }
            UUID pid = player.getUniqueId();
            if (externalMatchCheck.test(pid)) {
                continue;
            }
            Location eye = player.getEyeLocation();
            World world = eye.getWorld();
            if (world == null) {
                continue;
            }

            BlackjackTableVisuals bestVis = null;
            HitZone bestHit = HitZone.none();
            for (BlackjackTableVisuals vis : visualsByInstall.values()) {
                if (!world.getName().equals(vis.record().world())) {
                    continue;
                }
                Vec3 center = vis.tableCenterWorld();
                double dx = eye.getX() - center.x();
                double dy = eye.getY() - center.y();
                double dz = eye.getZ() - center.z();
                if (dx * dx + dy * dy + dz * dz > AIM_GUIDE_RADIUS_SQ) {
                    continue;
                }
                Vector dir = eye.getDirection();
                HitZone hit = BlackjackWorldGeometry.raycastTableSurface(
                        vis.record().origin(),
                        vis.record().facing(),
                        new Vec3(eye.getX(), eye.getY(), eye.getZ()),
                        new Vec3(dir.getX(), dir.getY(), dir.getZ()),
                        INTERACT_MAX_DISTANCE);
                if (hit.isHit() && hit.distance() < bestHit.distance()) {
                    bestHit = hit;
                    bestVis = vis;
                }
            }

            if (bestVis == null || !bestHit.isHit()) {
                continue;
            }

            if (emitParticles
                    && (bestHit.type() == HitZoneType.SEAT
                            || bestHit.type() == HitZoneType.SHOE
                            || bestHit.type() == HitZoneType.CHIP_TRAY)) {
                Vec2 pPos = switch (bestHit.type()) {
                    case SEAT -> BlackjackWorldGeometry.seatLocalXZ(bestHit.seatIndex());
                    case SHOE -> BlackjackWorldGeometry.SHOE_LOCAL_XZ;
                    case CHIP_TRAY -> BlackjackWorldGeometry.CHIP_TRAY_LOCAL_XZ;
                    default -> new Vec2(bestHit.localX(), bestHit.localZ());
                };
                bestVis.spawnPrivateAimParticle(player, pPos.u(), pPos.v());
            }

            long suppressUntil = actionBarSuppressUntilMs.getOrDefault(pid, 0L);
            if (nowMs < suppressUntil) {
                continue;
            }
            TableRuntime rt = getOrCreateRuntime(bestVis.record());
            Component guide = buildAimGuideActionBar(rt, player, bestHit);
            if (guide != null) {
                LoungeActionBarCompat.show("FuguLounge", player, guide);
            }
        }
    }

    private Component buildAimGuideActionBar(TableRuntime rt, Player player, HitZone hit) {
        UUID pid = player.getUniqueId();
        SeatState seat = rt.engine.findSeatByPlayer(pid).orElse(null);
        long chip = selectedChipCoins(pid);
        String modeLabel = (seat == null || seat.practiceMode()) ? "練習" : "本番";
        return switch (rt.stage) {
            case IDLE -> switch (hit.type()) {
                case SEAT -> Component.text(
                        "席" + (hit.seatIndex() + 1) + " [" + modeLabel + "] | 右: +" + chip + "ベット / 左: 1チップ取消(0ならリベット)",
                        NamedTextColor.GOLD);
                case SHOE -> Component.text(
                        "カードシュー | 右: ディール開始(Ready) / 左: 練習チップ補充 (" + practiceChips(pid) + ")",
                        NamedTextColor.AQUA);
                case CHIP_TRAY -> Component.text(
                        "チップトレイ | 右: チップ額切替(" + chip + ") / 左: 練習⇄本番切替",
                        NamedTextColor.YELLOW);
                default -> Component.text(
                        "ブラックジャック | Shift+右: 設定GUI | Shift+左: 回収",
                        NamedTextColor.GRAY);
            };
            case INSURANCE -> Component.text(
                    "保険受付中 (ディーラーA) | 席/シュー右: 保険加入 / 左: 見送り",
                    NamedTextColor.YELLOW);
            case PLAYER_TURN -> {
                boolean myTurn = pid.equals(rt.engine.activePlayerId().orElse(null));
                if (!myTurn) {
                    String activeName = rt.engine.activeSeatIndex() >= 0
                            ? rt.engine.seat(rt.engine.activeSeatIndex()).playerName()
                            : "-";
                    yield Component.text("手番待機中: " + activeName + " のアクション待ち", NamedTextColor.GRAY);
                }
                yield switch (hit.type()) {
                    case SEAT -> Component.text("自手番 | 右: HIT (もう1枚) / 左: STAND (勝負)", NamedTextColor.GREEN);
                    case CHIP_TRAY -> Component.text("自手番 | 右: DOUBLE DOWN / 左: SPLIT", NamedTextColor.GOLD);
                    case SHOE -> Component.text("自手番 | 左: SURRENDER (半額降伏)", NamedTextColor.RED);
                    default -> Component.text("自手番 | 席: HIT/STAND | トレイ: DOUBLE/SPLIT | シュー左: SURRENDER", NamedTextColor.AQUA);
                };
            }
            case DEALING -> Component.text("カードを配布中...", NamedTextColor.YELLOW);
            case DEALER_REVEAL, DEALER_DRAWING -> Component.text("ディーラーターン進行中...", NamedTextColor.GOLD);
            case RESULT -> Component.text("ラウンド精算完了 — まもなく次ラウンドへ", NamedTextColor.GREEN);
        };
    }

    // ---- Deal Start (Treasury Solvency + Escrow Hold Locking) ----

    private void triggerDealStart(TableRuntime rt) {
        if (shuttingDown || rt.dealStartInFlight || rt.stage != AnimStage.IDLE) {
            return;
        }
        if (!hasAnyStagedBets(rt.engine)) {
            rt.countdownTicksRemaining = -1;
            return;
        }
        rt.countdownTicksRemaining = -1;

        record RealBettorSpec(UUID playerId, String playerName, long stakeMinor) {}
        List<RealBettorSpec> realBettors = new ArrayList<>();
        for (SeatState seat : rt.engine.seats()) {
            if (seat.isOccupied() && !seat.practiceMode() && seat.stagedBetMinor() > 0L) {
                long stakeMinor = Math.multiplyExact(seat.stagedBetMinor(), LoungeConfig.MINOR_PER_COIN);
                realBettors.add(new RealBettorSpec(seat.playerId(), seat.playerName(), stakeMinor));
            }
        }

        if (realBettors.isEmpty()) {
            beginDealNow(rt, UUID.randomUUID(), Map.of());
            return;
        }

        final long worstCaseLiabilityMinor;
        try {
            worstCaseLiabilityMinor = Math.multiplyExact(
                    rt.engine.computeWorstCaseRealNetPayoutMinor(), LoungeConfig.MINOR_PER_COIN);
        } catch (ArithmeticException ex) {
            failDealStart(rt, "最大配当計算で上限を超えたため開始を中止しました。");
            return;
        }

        rt.dealStartInFlight = true;
        rt.lastBannerJp = "残高・金庫確認中...";
        syncStatusAndBadges(rt);

        final UUID roundId = UUID.randomUUID();
        final String dayKey = currentJstDayKey();
        final long dailyLimitMinor = config.blackjackDailyWagerLimitMinor();
        final UUID treasuryUuid = config.blackjackTreasuryUuid();
        final CompletableFuture<Void> taskFuture = new CompletableFuture<>();
        trackFuture(taskFuture);

        Runnable asyncWork = () -> {
            List<ActiveHold> lockedHolds = new ArrayList<>();
            Map<UUID, List<ActiveHold>> holdsByPlayer = new LinkedHashMap<>();
            Map<UUID, List<ActiveHold>> dailyWritten = new LinkedHashMap<>();
            boolean reserved = false;
            try {
                try {
                    // 1. Daily JST wager budget check
                    for (RealBettorSpec spec : realBettors) {
                        long usedMinor = db.getBlackjackDailyWagerMinor(spec.playerId(), dayKey);
                        if (usedMinor > dailyLimitMinor - spec.stakeMinor()) {
                            failDealStartOnMain(
                                    rt,
                                    spec.playerName() + " は本日のブラックジャック賭け上限 ("
                                            + LoungeTexts.formatCoins(dailyLimitMinor) + ") に達しています。");
                            return;
                        }
                    }

                    // 2. Global treasury solvency reservation across all active tables
                    synchronized (reservedTreasuryByRound) {
                        if (!isRuntimeActive(rt)) {
                            rt.dealStartInFlight = false;
                            return;
                        }
                        long treasuryBalMinor = ledger.getBalanceMinor(treasuryUuid).join();
                        if (!isRuntimeActive(rt)) {
                            rt.dealStartInFlight = false;
                            return;
                        }
                        long sum = 0L;
                        for (long v : reservedTreasuryByRound.values()) {
                            sum = Math.addExact(sum, v);
                        }
                        if (treasuryBalMinor - sum < worstCaseLiabilityMinor) {
                            long available = Math.max(0L, treasuryBalMinor - sum);
                            failDealStartOnMain(
                                    rt,
                                    "ハウス金庫の残高不足のため開始できません (利用可能: "
                                            + LoungeTexts.formatCoins(available) + ")。");
                            return;
                        }
                        reservedTreasuryByRound.put(roundId, worstCaseLiabilityMinor);
                        reserved = true;
                    }

                    // 3. Acquire holds
                    for (int i = 0; i < realBettors.size(); i++) {
                        if (!isRuntimeActive(rt)) {
                            releaseLockedHoldsRollback(roundId, lockedHolds);
                            removeRoundReservation(roundId);
                            rt.dealStartInFlight = false;
                            return;
                        }
                        RealBettorSpec spec = realBettors.get(i);
                        String step = "bj-hold-" + i;
                        Pay holdPay = ledger.holdFundsWithReason(
                                roundId, step, spec.playerId(), treasuryUuid, spec.stakeMinor(), HOLD_REASON).join();
                        if (!holdPay.ok() || holdPay.operationId().isBlank()) {
                            releaseLockedHoldsRollback(roundId, lockedHolds);
                            removeRoundReservation(roundId);
                            String msg = holdPay.nsf()
                                    ? spec.playerName() + " の所持コインが不足しています ("
                                            + LoungeTexts.formatCoins(spec.stakeMinor()) + ")。"
                                    : "コインの仮押さえに失敗しました。しばらくしてからお試しください。";
                            failDealStartOnMain(rt, msg);
                            return;
                        }
                        UUID opUuid = UUID.nameUUIDFromBytes(
                                (roundId + ":" + spec.playerId() + ":0").getBytes(StandardCharsets.UTF_8));
                        ActiveHold ah = new ActiveHold(
                                spec.playerId(), opUuid, holdPay.operationId(), spec.stakeMinor(), dayKey);
                        lockedHolds.add(ah);
                        holdsByPlayer.computeIfAbsent(spec.playerId(), k -> new ArrayList<>()).add(ah);
                    }

                    // 4. Record daily wager
                    long nowMs = System.currentTimeMillis();
                    for (RealBettorSpec spec : realBettors) {
                        db.addBlackjackDailyWagerMinor(spec.playerId(), dayKey, spec.stakeMinor(), nowMs);
                        dailyWritten.put(spec.playerId(), List.copyOf(holdsByPlayer.get(spec.playerId())));
                        long updatedUsed = db.getBlackjackDailyWagerMinor(spec.playerId(), dayKey);
                        cachedDailyDayKey.put(spec.playerId(), dayKey);
                        cachedDailyWagerMinor.put(spec.playerId(), updatedUsed);
                    }
                } catch (Exception ex) {
                    releaseLockedHoldsRollback(roundId, lockedHolds);
                    if (reserved) {
                        removeRoundReservation(roundId);
                    }
                    if (!dailyWritten.isEmpty()) {
                        revertDailyWagerSync(dailyWritten);
                    }
                    if (plugin != null) {
                        plugin.getLogger().log(Level.WARNING, "Blackjack deal pre-check/hold error", ex);
                    }
                    failDealStartOnMain(rt, "開始処理中にエラーが発生しました。");
                    return;
                }

                if (!isRuntimeActive(rt)) {
                    releaseLockedHoldsRollback(roundId, lockedHolds);
                    removeRoundReservation(roundId);
                    revertDailyWagerSync(holdsByPlayer);
                    rt.dealStartInFlight = false;
                    return;
                }

                boolean handed = runOnMain(() -> {
                    if (!isRuntimeActive(rt)) {
                        releaseLockedHoldsRollback(roundId, lockedHolds);
                        removeRoundReservation(roundId);
                        revertDailyWagerAsync(holdsByPlayer);
                        rt.dealStartInFlight = false;
                        return;
                    }
                    for (RealBettorSpec spec : realBettors) {
                        SeatState seat = rt.engine.findSeatByPlayer(spec.playerId()).orElse(null);
                        if (seat == null || seat.practiceMode()
                                || Math.multiplyExact(seat.stagedBetMinor(), LoungeConfig.MINOR_PER_COIN) != spec.stakeMinor()) {
                            releaseLockedHoldsRollback(roundId, lockedHolds);
                            removeRoundReservation(roundId);
                            revertDailyWagerAsync(holdsByPlayer);
                            failDealStart(rt, "席情報の変更を検出したため開始を中断しました。");
                            return;
                        }
                    }
                    rt.dealStartInFlight = false;
                    beginDealNow(rt, roundId, holdsByPlayer);
                });
                if (!handed) {
                    releaseLockedHoldsRollback(roundId, lockedHolds);
                    removeRoundReservation(roundId);
                    revertDailyWagerSync(holdsByPlayer);
                    rt.dealStartInFlight = false;
                }
            } finally {
                taskFuture.complete(null);
            }
        };

        if (plugin != null && plugin.isEnabled() && Bukkit.getServer() != null) {
            try {
                Bukkit.getScheduler().runTaskAsynchronously(plugin, asyncWork);
            } catch (RuntimeException ex) {
                taskFuture.complete(null);
                rt.dealStartInFlight = false;
            }
        } else {
            asyncWork.run();
        }
    }

    private ActionResult acquireExtraHoldAndApply(
            TableRuntime rt,
            Player player,
            long addBetMinor,
            long extraLiabilityMinor,
            String stepTag,
            java.util.function.Supplier<ActionResult> onSuccessMain) {
        UUID pid = player.getUniqueId();
        UUID roundId = rt.activeRoundId;
        if (roundId == null) {
            return new ActionResult(false, "ラウンド情報が見つかりません", "NO_ROUND");
        }
        String dayKey = currentJstDayKey();
        long dailyLimitMinor = config.blackjackDailyWagerLimitMinor();
        UUID treasuryUuid = config.blackjackTreasuryUuid();
        final int seq = rt.extraHoldSeq.getAndIncrement();
        final String step = "bj-" + stepTag + "-" + seq;

        rt.extraHoldInFlight = true;
        final CompletableFuture<ActionResult> resultFuture = new CompletableFuture<>();
        trackFuture(resultFuture);

        Runnable asyncWork = () -> {
            ActiveHold acquired = null;
            boolean reservedAdded = false;
            boolean dailyAdded = false;
            try {
                if (!isRuntimeActive(rt) || !Objects.equals(roundId, rt.activeRoundId)) {
                    finishExtraHoldFail(rt, player, "ラウンド状態が変更されました", resultFuture);
                    return;
                }
                long usedMinor = db.getBlackjackDailyWagerMinor(pid, dayKey);
                if (usedMinor > dailyLimitMinor - addBetMinor) {
                    finishExtraHoldFail(rt, player, "本日の賭け上限を超過するため実行できません。", resultFuture);
                    return;
                }

                synchronized (reservedTreasuryByRound) {
                    if (!isRuntimeActive(rt) || !Objects.equals(roundId, rt.activeRoundId)) {
                        finishExtraHoldFail(rt, player, "ラウンド状態が変更されました", resultFuture);
                        return;
                    }
                    long treasuryBal = ledger.getBalanceMinor(treasuryUuid).join();
                    if (!isRuntimeActive(rt) || !Objects.equals(roundId, rt.activeRoundId)) {
                        finishExtraHoldFail(rt, player, "ラウンド状態が変更されました", resultFuture);
                        return;
                    }
                    long sum = 0L;
                    for (long v : reservedTreasuryByRound.values()) {
                        sum = Math.addExact(sum, v);
                    }
                    if (treasuryBal - sum < extraLiabilityMinor) {
                        finishExtraHoldFail(rt, player, "ハウス金庫残高不足のため追加ベットできません。", resultFuture);
                        return;
                    }
                    reservedTreasuryByRound.merge(roundId, extraLiabilityMinor, Math::addExact);
                    reservedAdded = true;
                }

                Pay holdPay = ledger.holdFundsWithReason(
                        roundId, step, pid, treasuryUuid, addBetMinor, HOLD_REASON).join();
                if (!holdPay.ok() || holdPay.operationId().isBlank()) {
                    rollbackExtraReservation(roundId, extraLiabilityMinor);
                    reservedAdded = false;
                    String msg = holdPay.nsf()
                            ? "所持コイン不足のため追加ベットできません (" + LoungeTexts.formatCoins(addBetMinor) + ")。"
                            : "追加ベットの仮押さえに失敗しました。";
                    finishExtraHoldFail(rt, player, msg, resultFuture);
                    return;
                }
                UUID opUuid = UUID.nameUUIDFromBytes(
                        (roundId + ":" + pid + ":" + step).getBytes(StandardCharsets.UTF_8));
                acquired = new ActiveHold(pid, opUuid, holdPay.operationId(), addBetMinor, dayKey);

                if (!isRuntimeActive(rt) || !Objects.equals(roundId, rt.activeRoundId)) {
                    releaseLockedHoldsRollback(roundId, List.of(acquired));
                    rollbackExtraReservation(roundId, extraLiabilityMinor);
                    finishExtraHoldFail(rt, player, "ラウンド状態が変更されました", resultFuture);
                    return;
                }

                long nowMs = System.currentTimeMillis();
                db.addBlackjackDailyWagerMinor(pid, dayKey, addBetMinor, nowMs);
                dailyAdded = true;
                cachedDailyDayKey.put(pid, dayKey);
                cachedDailyWagerMinor.put(pid, db.getBlackjackDailyWagerMinor(pid, dayKey));

                final ActiveHold finalHold = acquired;
                boolean handed = runOnMain(() -> {
                    rt.extraHoldInFlight = false;
                    if (!isRuntimeActive(rt) || !Objects.equals(roundId, rt.activeRoundId)) {
                        releaseLockedHoldsRollback(roundId, List.of(finalHold));
                        rollbackExtraReservation(roundId, extraLiabilityMinor);
                        revertDailyWagerAsync(Map.of(pid, List.of(finalHold)));
                        resultFuture.complete(new ActionResult(false, "ラウンド状態が変更されました", "ROUND_CHANGED"));
                        return;
                    }
                    ActionResult res = onSuccessMain.get();
                    if (res.ok()) {
                        rt.activeRoundHolds.computeIfAbsent(pid, k -> new ArrayList<>()).add(finalHold);
                        sendFeedbackActionBar(player, res.messageJp(), NamedTextColor.GREEN);
                    } else {
                        releaseLockedHoldsRollback(roundId, List.of(finalHold));
                        rollbackExtraReservation(roundId, extraLiabilityMinor);
                        revertDailyWagerAsync(Map.of(pid, List.of(finalHold)));
                        sendFeedbackActionBar(player, res.messageJp(), NamedTextColor.RED);
                    }
                    processPendingLeavesAfterExtraHold(rt);
                    resultFuture.complete(res);
                });
                if (!handed) {
                    rt.extraHoldInFlight = false;
                    releaseLockedHoldsRollback(roundId, List.of(finalHold));
                    rollbackExtraReservation(roundId, extraLiabilityMinor);
                    revertDailyWagerSync(Map.of(pid, List.of(finalHold)));
                    resultFuture.complete(new ActionResult(false, "実行を中断しました", "ABORTED"));
                }
            } catch (Exception ex) {
                if (acquired != null) {
                    releaseLockedHoldsRollback(roundId, List.of(acquired));
                }
                if (reservedAdded) {
                    rollbackExtraReservation(roundId, extraLiabilityMinor);
                }
                if (dailyAdded && acquired != null) {
                    revertDailyWagerSync(Map.of(pid, List.of(acquired)));
                }
                finishExtraHoldFail(rt, player, "追加ベット処理中にエラーが発生しました。", resultFuture);
            }
        };

        if (plugin != null && plugin.isEnabled() && Bukkit.getServer() != null) {
            try {
                Bukkit.getScheduler().runTaskAsynchronously(plugin, asyncWork);
                return new ActionResult(true, "追加ベット残高を確認中...", "HOLD_PENDING");
            } catch (RuntimeException ex) {
                rt.extraHoldInFlight = false;
                resultFuture.complete(new ActionResult(false, "処理を開始できませんでした", "SCHEDULER_ERROR"));
                return new ActionResult(false, "処理を開始できませんでした", "SCHEDULER_ERROR");
            }
        } else {
            asyncWork.run();
            return resultFuture.getNow(new ActionResult(false, "追加ベットに失敗しました", "HOLD_FAILED"));
        }
    }

    private void finishExtraHoldFail(
            TableRuntime rt, Player player, String msg, CompletableFuture<ActionResult> future) {
        ActionResult fail = new ActionResult(false, msg, "EXTRA_HOLD_FAILED");
        boolean handed = runOnMain(() -> {
            rt.extraHoldInFlight = false;
            sendFeedbackActionBar(player, msg, NamedTextColor.RED);
            if (isRuntimeActive(rt)) {
                processPendingLeavesAfterExtraHold(rt);
            }
        });
        if (!handed) {
            rt.extraHoldInFlight = false;
        }
        future.complete(fail);
    }

    private void processPendingLeavesAfterExtraHold(TableRuntime rt) {
        if (rt == null || rt.extraHoldInFlight || rt.pendingLeavePlayers.isEmpty()) {
            return;
        }
        if (rt.stage == AnimStage.INSURANCE) {
            for (UUID pendingPid : Set.copyOf(rt.pendingLeavePlayers)) {
                if (rt.stage != AnimStage.INSURANCE || rt.extraHoldInFlight) {
                    break;
                }
                autoResolveDisconnectedTurn(rt, pendingPid);
            }
        }
        if (rt.stage == AnimStage.PLAYER_TURN && !rt.extraHoldInFlight) {
            UUID activePid = rt.engine.activePlayerId().orElse(null);
            if (activePid != null && rt.pendingLeavePlayers.contains(activePid)) {
                autoResolveDisconnectedTurn(rt, activePid);
            }
        }
    }

    private void rollbackExtraReservation(UUID roundId, long deltaMinor) {
        if (roundId == null || deltaMinor <= 0L) {
            return;
        }
        synchronized (reservedTreasuryByRound) {
            reservedTreasuryByRound.computeIfPresent(roundId, (k, v) -> {
                long next = v - deltaMinor;
                return next <= 0L ? null : next;
            });
        }
    }

    private void removeRoundReservation(UUID roundId) {
        if (roundId == null) {
            return;
        }
        synchronized (reservedTreasuryByRound) {
            reservedTreasuryByRound.remove(roundId);
        }
    }

    private boolean isRuntimeActive(TableRuntime rt) {
        return rt != null
                && !shuttingDown
                && !rt.aborted
                && (plugin == null || plugin.isEnabled())
                && runtimesByInstall.get(rt.record.id()) == rt;
    }

    private static boolean isDeadOrSpectator(Player player) {
        return player != null && (player.isDead() || player.getGameMode() == GameMode.SPECTATOR);
    }

    private void beginDealNow(
            TableRuntime rt, UUID roundId, Map<UUID, List<ActiveHold>> holdsByPlayer) {
        rt.roundPracticeStakedCoins.clear();
        for (SeatState seat : rt.engine.seats()) {
            if (seat.isOccupied() && seat.practiceMode() && seat.stagedBetMinor() > 0L) {
                rt.roundPracticeStakedCoins.put(seat.playerId(), seat.stagedBetMinor());
            }
        }

        ActionResult dealRes = rt.engine.startDeal();
        if (!dealRes.ok()) {
            if (!holdsByPlayer.isEmpty()) {
                List<ActiveHold> flat = flattenHolds(holdsByPlayer);
                releaseLockedHoldsRollback(roundId, flat);
                reservedTreasuryByRound.remove(roundId);
                revertDailyWagerAsync(holdsByPlayer);
            }
            failDealStart(rt, dealRes.messageJp());
            return;
        }

        rt.activeRoundId = roundId;
        for (SeatState seat : rt.engine.seats()) {
            if (seat.isOccupied() && !seat.hands().isEmpty()) {
                registryMarkActive(seat.playerId(), roundId);
            }
        }
        rt.extraHoldSeq.set(1);
        rt.activeRoundHolds.clear();
        for (Map.Entry<UUID, List<ActiveHold>> e : holdsByPlayer.entrySet()) {
            rt.activeRoundHolds.put(e.getKey(), new ArrayList<>(e.getValue()));
        }
        rt.settlementExecuted = false;
        rt.stage = AnimStage.DEALING;
        rt.stageTickCounter = 0;
        rt.dealStepIndex = 0;
        rt.dealerShownCardCount = 0;
        rt.lastTrackedTurnSeat = -1;
        rt.lastTrackedTurnHand = -1;
        rt.lastBannerJp = "カード配布中 (#" + rt.engine.roundNumber() + ")";

        BlackjackTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis != null) {
            vis.clearAllCards();
        }
        syncChipsAndBadges(rt);
        syncStatusAndBadges(rt);
    }

    private void renderDealStep(TableRuntime rt, DealStep step) {
        BlackjackTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis == null) {
            return;
        }
        if (step.dealer()) {
            int cardIdx = rt.dealerShownCardCount;
            rt.dealerShownCardCount++;
            // Strictly anti-cheat: faceDown step ALWAYS renders MODEL_BACK
            String modelId = (step.faceUp() && step.visibleCard() != null)
                    ? step.visibleCard().modelId()
                    : BlackjackCard.MODEL_BACK;
            Vec3 target = BlackjackWorldGeometry.dealerCardLocalPos(cardIdx, 2);
            vis.showCard(BlackjackTableVisuals.dealerCardKey(cardIdx), target, modelId, true);
        } else {
            SeatState seat = rt.engine.seat(step.seatIndex());
            if (seat.hands().isEmpty()) {
                return;
            }
            PlayerHand hand = seat.hands().get(step.handIndex());
            int cardIdx = 0;
            // First round of deal gives card 0, second round gives card 1
            for (int i = 0; i < rt.dealStepIndex - 1; i++) {
                DealStep prev = rt.engine.lastDealSteps().get(i);
                if (!prev.dealer() && prev.seatIndex() == step.seatIndex() && prev.handIndex() == step.handIndex()) {
                    cardIdx++;
                }
            }
            if (cardIdx < hand.cards().size()) {
                BlackjackCard card = step.visibleCard() != null ? step.visibleCard() : hand.cards().get(cardIdx);
                Vec3 target = BlackjackWorldGeometry.playerCardLocalPos(
                        step.seatIndex(), step.handIndex(), seat.hands().size(), cardIdx);
                vis.showCard(
                        BlackjackTableVisuals.playerCardKey(step.seatIndex(), step.handIndex(), cardIdx),
                        target,
                        card.modelId(),
                        true);
            }
        }
    }

    private void enterPostDealStage(TableRuntime rt) {
        Phase enginePhase = rt.engine.phase();
        if (enginePhase == Phase.INSURANCE) {
            rt.stage = AnimStage.INSURANCE;
            rt.stageTickCounter = 0;
            rt.lastBannerJp = "ディーラーアップカード A — 保険を選択 (5秒)";
            // Auto-decline insurance for any already disconnected seat
            for (UUID pid : Set.copyOf(rt.pendingLeavePlayers)) {
                SeatState seat = rt.engine.findSeatByPlayer(pid).orElse(null);
                if (seat != null && !seat.hands().isEmpty() && seat.insuranceDecision() == null) {
                    rt.engine.decideInsurance(pid, false, maxRoundWagerCoins());
                }
            }
            if (rt.engine.phase() != Phase.INSURANCE) {
                enterPostDealStage(rt);
                return;
            }
            syncAllVisuals(rt, false);
            return;
        }
        if (enginePhase == Phase.PLAYER_TURN) {
            rt.stage = AnimStage.PLAYER_TURN;
            rt.stageTickCounter = 0;
            rt.lastTrackedTurnSeat = rt.engine.activeSeatIndex();
            rt.lastTrackedTurnHand = rt.engine.activeHandIndex();
            syncAllVisuals(rt, false);
            UUID activePid = rt.engine.activePlayerId().orElse(null);
            if (activePid != null && rt.pendingLeavePlayers.contains(activePid)) {
                rt.engine.stand(activePid);
                afterPlayerTurnAction(rt, false);
            }
            return;
        }
        // Engine already reached DEALER_TURN or RESULT (e.g., dealer natural BJ or all player natural BJs)
        beginDealerRevealStage(rt);
    }

    private void afterInsuranceAction(TableRuntime rt, ActionResult res) {
        rt.lastBannerJp = res.messageJp();
        syncChipsAndBadges(rt);
        if (rt.engine.phase() == Phase.PLAYER_TURN) {
            rt.stage = AnimStage.PLAYER_TURN;
            rt.stageTickCounter = 0;
            rt.lastTrackedTurnSeat = rt.engine.activeSeatIndex();
            rt.lastTrackedTurnHand = rt.engine.activeHandIndex();
            syncAllVisuals(rt, false);
            UUID activePid = rt.engine.activePlayerId().orElse(null);
            if (activePid != null && rt.pendingLeavePlayers.contains(activePid)) {
                rt.engine.stand(activePid);
                afterPlayerTurnAction(rt, false);
            }
        } else if (rt.engine.phase() == Phase.RESULT || rt.engine.phase() == Phase.DEALER_TURN) {
            beginDealerRevealStage(rt);
        } else {
            syncStatusAndBadges(rt);
        }
    }

    private void afterPlayerTurnAction(TableRuntime rt, boolean slideNewPlayerCards) {
        syncPlayerCardsVisual(rt, slideNewPlayerCards);
        syncChipsAndBadges(rt);
        if (rt.engine.phase() == Phase.PLAYER_TURN) {
            rt.lastTrackedTurnSeat = rt.engine.activeSeatIndex();
            rt.lastTrackedTurnHand = rt.engine.activeHandIndex();
            rt.stageTickCounter = 0;
            syncStatusAndBadges(rt);
            UUID activePid = rt.engine.activePlayerId().orElse(null);
            if (activePid != null && rt.pendingLeavePlayers.contains(activePid)) {
                rt.engine.stand(activePid);
                afterPlayerTurnAction(rt, false);
            }
        } else {
            beginDealerRevealStage(rt);
        }
    }

    private void beginDealerRevealStage(TableRuntime rt) {
        rt.stage = AnimStage.DEALER_REVEAL;
        rt.stageTickCounter = 0;
        rt.dealerShownCardCount = 2;
        rt.lastBannerJp = "ディーラーのホールカードを公開！";

        List<BlackjackCard> dealerCards = rt.engine.visibleDealerCards();
        BlackjackTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis != null && dealerCards.size() >= 2) {
            vis.startHoleCardFlip(dealerCards.get(1));
        }
        playTableSound(rt, "item.book.page_turn", 0.9f, 0.95f);
        syncStatusAndBadges(rt);
    }

    // ---- Settlement & Auto-Reset ----

    private void completeRoundAndSettle(TableRuntime rt) {
        if (rt.settlementExecuted) {
            return;
        }
        rt.settlementExecuted = true;
        rt.stage = AnimStage.RESULT;
        rt.stageTickCounter = 0;

        UUID roundId = rt.activeRoundId;
        Map<UUID, List<ActiveHold>> holdsByPlayer = new LinkedHashMap<>(rt.activeRoundHolds);
        rt.activeRoundId = null;
        rt.activeRoundHolds.clear();
        rt.roundPracticeStakedCoins.clear();

        List<SeatSettlement> settlements = rt.engine.lastSettlements();
        int realSettlementCount = 0;
        for (SeatSettlement s : settlements) {
            if (!s.practiceMode() && holdsByPlayer.containsKey(s.playerId())) {
                realSettlementCount++;
            }
        }
        if (realSettlementCount > 0 && roundId != null) {
            activeSettlementsByRound.put(roundId, new AtomicInteger(realSettlementCount));
        } else if (roundId != null) {
            reservedTreasuryByRound.remove(roundId);
        }

        boolean anyWin = false;
        boolean anyBlackjack = false;
        for (SeatSettlement s : settlements) {
            boolean seatWon = s.netMinor() > 0L;
            boolean seatBj = s.handSettlements().stream().anyMatch(h -> h.outcome() == Outcome.PLAYER_BJ);
            if (seatWon || seatBj) {
                anyWin = true;
            }
            if (seatBj) {
                anyBlackjack = true;
            }
            if (s.practiceMode()) {
                if (s.totalPayoutMinor() > 0L && !isDisconnected(s.playerId())) {
                    practiceChipsByPlayer.put(s.playerId(), practiceChips(s.playerId()) + s.totalPayoutMinor());
                }
            } else {
                List<ActiveHold> holds = holdsByPlayer.get(s.playerId());
                if (holds != null && !holds.isEmpty()) {
                    settleRealPlayer(roundId, s, holds);
                }
            }
            sendSettlementSummaryChat(s, rt.engine.roundNumber(), rt.engine.visibleDealerHandValue().total());
            if (Bukkit.getServer() != null) {
                Player p = Bukkit.getPlayer(s.playerId());
                if (p != null && p.isOnline()) {
                    String snd = seatBj
                            ? "ui.toast.challenge_complete"
                            : (seatWon ? "entity.experience_orb.pickup" : "block.note_block.bass");
                    p.playSound(p.getLocation(), snd, SoundCategory.PLAYERS, 0.75f, seatWon ? 1.25f : 0.85f);
                }
            }
        }

        BlackjackTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis != null && anyWin) {
            vis.spawnWinParticles(anyBlackjack);
        }
        rt.lastBannerJp = "精算完了 (ディーラー: " + rt.engine.visibleDealerHandValue().total() + ")";
        syncAllVisuals(rt, false);
    }

    private void resetRoundToBetting(TableRuntime rt) {
        if (rt.engine.phase() == Phase.RESULT || rt.engine.phase() == Phase.BETTING) {
            rt.engine.resetForNextRound();
        }
        rt.stage = AnimStage.IDLE;
        rt.stageTickCounter = 0;
        rt.dealStepIndex = 0;
        rt.dealerShownCardCount = 0;
        rt.settlementExecuted = false;
        rt.lastBannerJp = "ベット受付中";

        for (UUID pid : Set.copyOf(rt.pendingLeavePlayers)) {
            rt.pendingLeavePlayers.remove(pid);
            leaveSeatInternal(rt, pid);
            if (isDisconnected(pid)) {
                practiceChipsByPlayer.remove(pid);
                selectedChipIdxByPlayer.remove(pid);
            }
        }
        for (SeatState seat : rt.engine.seats()) {
            if (seat.isOccupied() && !settlingPlayers.contains(seat.playerId())) {
                registryResetToLobby(seat.playerId(), rt.record.id());
            }
        }

        BlackjackTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis != null) {
            vis.clearAllCards();
        }
        syncAllVisuals(rt, false);
    }

    private void settleRealPlayer(UUID roundId, SeatSettlement s, List<ActiveHold> holds) {
        UUID playerId = s.playerId();
        UUID treasuryUuid = config.blackjackTreasuryUuid();
        long totalStakeMinorSum = 0L;
        for (ActiveHold h : holds) {
            totalStakeMinorSum = Math.addExact(totalStakeMinorSum, h.stakeMinor());
        }
        final long totalStakeMinor = totalStakeMinorSum;
        long payoutMinor = Math.multiplyExact(s.totalPayoutMinor(), LoungeConfig.MINOR_PER_COIN);
        long netMinor = payoutMinor - totalStakeMinor;
        long nowMs = System.currentTimeMillis();
        UUID baseOpUuid = holds.get(0).settlementOpUuid();

        settlingPlayers.add(playerId);
        long expectedGeneration = registryMarkSettlement(playerId);
        String settleInstallId = playerToInstall.get(playerId);

        CompletableFuture<Void> settleFuture;
        if (payoutMinor == 0L) {
            List<CompletableFuture<Void>> caps = new ArrayList<>(holds.size());
            for (int i = 0; i < holds.size(); i++) {
                ActiveHold h = holds.get(i);
                String step = "bj-cap-" + i;
                caps.add(ledger.captureHold(h.settlementOpUuid(), step, h.holdOpId()).thenAccept(pay -> {
                    if (!pay.ok()) {
                        persistPendingOp(
                                h.settlementOpUuid(),
                                step,
                                PendingOpKind.CAPTURE_HOLD,
                                playerId,
                                treasuryUuid,
                                h.stakeMinor(),
                                h.holdOpId(),
                                h.settlementOpUuid() + "|" + step,
                                nowMs);
                    }
                }));
            }
            settleFuture = CompletableFuture.allOf(caps.toArray(CompletableFuture[]::new));
        } else if (payoutMinor == totalStakeMinor) {
            settleFuture = releaseAllHoldsDurable(holds, playerId, treasuryUuid, "bj-rel", nowMs);
        } else if (payoutMinor > totalStakeMinor) {
            long profitMinor = payoutMinor - totalStakeMinor;
            CompletableFuture<Void> relAll = releaseAllHoldsDurable(holds, playerId, treasuryUuid, "bj-rel", nowMs);
            CompletableFuture<Void> winTx = ledger.transfer(
                    baseOpUuid, "bj-win", treasuryUuid, playerId, profitMinor, WIN_TRANSFER_REASON).thenAccept(pay -> {
                if (!pay.ok()) {
                    persistPendingOp(
                            baseOpUuid,
                            "bj-win",
                            PendingOpKind.TREASURY_PAYOUT,
                            playerId,
                            treasuryUuid,
                            profitMinor,
                            "",
                            baseOpUuid + "|bj-win|reason=" + WIN_TRANSFER_REASON,
                            nowMs);
                }
            });
            settleFuture = CompletableFuture.allOf(relAll, winTx);
        } else {
            // 0 < payoutMinor < totalStakeMinor (e.g., surrender 0.5x or split 1 win / 1 loss)
            // Capture every hold first and verify terminal status before issuing any treasury transfer.
            record CaptureOutcome(ActiveHold hold, String step, HoldLookup status) {}
            List<CompletableFuture<CaptureOutcome>> capFutures = new ArrayList<>(holds.size());
            for (int i = 0; i < holds.size(); i++) {
                ActiveHold h = holds.get(i);
                String step = holds.size() == 1 ? "bj-pcap" : ("bj-pcap-" + i);
                UUID capOpUuid = holds.size() == 1 ? baseOpUuid : h.settlementOpUuid();
                CompletableFuture<CaptureOutcome> cf = ledger.captureHold(capOpUuid, step, h.holdOpId())
                        .thenCompose(pay -> {
                            if (pay != null && pay.ok()) {
                                return CompletableFuture.completedFuture(
                                        new CaptureOutcome(h, step, HoldLookup.COMMITTED));
                            }
                            if (pay != null && !pay.isRetryableUnknown()) {
                                return ledger.holdStatus(h.holdOpId())
                                        .thenApply(st -> new CaptureOutcome(h, step, st));
                            }
                            return CompletableFuture.completedFuture(
                                    new CaptureOutcome(h, step, HoldLookup.UNKNOWN));
                        })
                        .exceptionally(err -> new CaptureOutcome(h, step, HoldLookup.UNKNOWN));
                capFutures.add(cf);
            }
            settleFuture = CompletableFuture.allOf(capFutures.toArray(CompletableFuture[]::new)).thenCompose(v -> {
                long capturedMinor = 0L;
                boolean anyPending = false;
                for (CompletableFuture<CaptureOutcome> cf : capFutures) {
                    CaptureOutcome outcome = cf.join();
                    if (outcome.status() == HoldLookup.COMMITTED) {
                        capturedMinor = Math.addExact(capturedMinor, outcome.hold().stakeMinor());
                    } else if (outcome.status() == HoldLookup.RELEASED || outcome.status() == HoldLookup.NOT_FOUND) {
                        // Terminal unrecovered hold; exclude from safe payout ceiling.
                    } else {
                        anyPending = true;
                    }
                }
                if (anyPending) {
                    StringBuilder holdsSpec = new StringBuilder();
                    for (int i = 0; i < holds.size(); i++) {
                        ActiveHold h = holds.get(i);
                        String step = holds.size() == 1 ? "bj-pcap" : ("bj-pcap-" + i);
                        UUID capOpUuid = holds.size() == 1 ? baseOpUuid : h.settlementOpUuid();
                        if (i > 0) {
                            holdsSpec.append(';');
                        }
                        holdsSpec.append(capOpUuid)
                                .append(',')
                                .append(step)
                                .append(',')
                                .append(h.holdOpId())
                                .append(',')
                                .append(h.stakeMinor());
                    }
                    String payload = baseOpUuid
                            + "|bj-pcap|payout=" + payoutMinor
                            + "|stake=" + totalStakeMinor
                            + "|paystep=bj-ppay|reason=" + PARTIAL_TRANSFER_REASON
                            + "|holds=" + holdsSpec;
                    persistPendingOp(
                            baseOpUuid,
                            "bj-pcap",
                            PendingOpKind.BLACKJACK_PARTIAL_SETTLE,
                            playerId,
                            treasuryUuid,
                            totalStakeMinor,
                            holds.get(0).holdOpId(),
                            payload,
                            nowMs);
                    return CompletableFuture.completedFuture(null);
                }
                long netLossMinor = Math.max(0L, totalStakeMinor - payoutMinor);
                long safePayoutMinor = Math.max(0L, capturedMinor - netLossMinor);
                if (safePayoutMinor <= 0L) {
                    return CompletableFuture.completedFuture(null);
                }
                return ledger.transfer(
                                baseOpUuid, "bj-ppay", treasuryUuid, playerId, safePayoutMinor, PARTIAL_TRANSFER_REASON)
                        .thenAccept(txPay -> {
                            if (!txPay.ok()) {
                                persistPendingOp(
                                        baseOpUuid,
                                        "bj-ppay",
                                        PendingOpKind.TREASURY_PAYOUT,
                                        playerId,
                                        treasuryUuid,
                                        safePayoutMinor,
                                        "",
                                        baseOpUuid + "|bj-ppay|reason=" + PARTIAL_TRANSFER_REASON,
                                        nowMs);
                            }
                        });
            });
        }

        int handsPlayed = s.handSettlements().size();
        int handsWon = 0;
        int naturals = 0;
        for (HandSettlement hs : s.handSettlements()) {
            if (hs.outcome() == Outcome.PLAYER_BJ) {
                handsWon++;
                naturals++;
            } else if (hs.outcome() == Outcome.PLAYER_WIN || hs.outcome() == Outcome.DEALER_BUST) {
                handsWon++;
            }
        }
        final int fHandsPlayed = handsPlayed;
        final int fHandsWon = handsWon;
        final int fNaturals = naturals;

        CompletableFuture<Void> fullFuture = settleFuture.handle((ignored, err) -> {
            if (err != null && plugin != null) {
                plugin.getLogger().log(Level.SEVERE, "Unexpected blackjack settlement error round=" + roundId, err);
            }
            return null;
        }).thenCompose(ignored -> {
            CompletableFuture<Void> dbDone = new CompletableFuture<>();
            Runnable finishDb = () -> {
                try {
                    db.recordBlackjackRound(
                            playerId, s.playerName(), fHandsPlayed, fHandsWon, fNaturals, netMinor, nowMs);
                    refreshPlayerEconomyCacheSync(playerId);
                } catch (IOException ex) {
                    if (plugin != null) {
                        plugin.getLogger().log(Level.WARNING, "Failed to record blackjack stats for " + playerId, ex);
                    }
                } finally {
                    // Registry transition + settlingPlayers removal happen together on the
                    // main thread in production (synchronously when plugin-less/shutting down);
                    // never touch main-thread-only maps/engine state from this async thread.
                    Runnable registryFinish = () -> {
                        TableRuntime settleRt =
                                settleInstallId == null ? null : runtimesByInstall.get(settleInstallId);
                        boolean stillSeated = settleRt != null
                                && settleInstallId.equals(playerToInstall.get(playerId))
                                && settleRt.engine.findSeatByPlayer(playerId).isPresent();
                        registryAfterSettlement(playerId, settleInstallId, expectedGeneration, stillSeated);
                        settlingPlayers.remove(playerId);
                    };
                    if (plugin != null && plugin.isEnabled() && Bukkit.getServer() != null && !shuttingDown) {
                        try {
                            Bukkit.getScheduler().runTask(plugin, registryFinish);
                        } catch (RuntimeException ex) {
                            registryFinish.run();
                        }
                    } else {
                        registryFinish.run();
                    }
                    releaseRoundReservationIfDone(roundId);
                    dbDone.complete(null);
                }
            };
            if (plugin != null && plugin.isEnabled() && Bukkit.getServer() != null && !shuttingDown) {
                try {
                    Bukkit.getScheduler().runTaskAsynchronously(plugin, finishDb);
                } catch (RuntimeException ex) {
                    finishDb.run();
                }
            } else {
                finishDb.run();
            }
            return dbDone;
        });
        trackFuture(fullFuture);
    }

    private CompletableFuture<Void> releaseAllHoldsDurable(
            List<ActiveHold> holds, UUID playerId, UUID treasuryUuid, String stepPrefix, long nowMs) {
        List<CompletableFuture<Void>> futures = new ArrayList<>(holds.size());
        for (int i = 0; i < holds.size(); i++) {
            ActiveHold h = holds.get(i);
            String step = stepPrefix + "-" + i;
            futures.add(ledger.releaseHold(h.settlementOpUuid(), step, h.holdOpId()).thenAccept(pay -> {
                if (!pay.ok()) {
                    persistPendingOp(
                            h.settlementOpUuid(),
                            step,
                            PendingOpKind.RELEASE_HOLD,
                            playerId,
                            treasuryUuid,
                            h.stakeMinor(),
                            h.holdOpId(),
                            h.settlementOpUuid() + "|" + step,
                            nowMs);
                }
            }));
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
    }

    // ---- Shutdown & Safe Abort ----

    /** True when real holds are locked and the round result is already determined. */
    private boolean isDecidedRoundForShutdown(TableRuntime rt) {
        if (rt.activeRoundId == null || rt.activeRoundHolds.isEmpty()) {
            return false;
        }
        Phase phase = rt.engine.phase();
        return rt.stage == AnimStage.DEALER_DRAWING
                || rt.stage == AnimStage.RESULT
                || phase == Phase.DEALER_TURN
                || phase == Phase.RESULT;
    }

    public void shutdown() {
        shuttingDown = true;
        for (TableRuntime rt : List.copyOf(runtimesByInstall.values())) {
            boolean decided = false;
            try {
                decided = isDecidedRoundForShutdown(rt);
                if (decided) {
                    // Result already determined (dealer phase): fast-forward the dealer draw and
                    // settle deterministically instead of blanket-refunding locked holds.
                    // Undecided PLAYER_TURN / INSURANCE / DEALING rounds fall through to the
                    // safe abort below (no result exists yet to honor).
                    rt.dealerShownCardCount = rt.engine.visibleDealerCards().size();
                    rt.stageTickCounter = 0;
                    rt.stage = AnimStage.DEALER_DRAWING;
                    tickDealerDrawing(rt);
                }
            } catch (RuntimeException ex) {
                if (plugin != null) {
                    plugin.getLogger().log(Level.WARNING,
                            "Blackjack shutdown decided-settle failed for table " + rt.record.id(), ex);
                }
            }
            try {
                abortRuntimeSafely(rt, decided ? null : "サーバー停止のためブラックジャックラウンドを中断しました。");
            } catch (RuntimeException ex) {
                if (plugin != null) {
                    plugin.getLogger().log(Level.WARNING,
                            "Blackjack shutdown abort failed for table " + rt.record.id(), ex);
                }
            }
        }
        long deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2500L);
        while (true) {
            List<CompletableFuture<?>> pending = new ArrayList<>(inFlightFutures);
            if (pending.isEmpty()) {
                break;
            }
            long remainMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime());
            if (remainMs <= 0L) {
                break;
            }
            try {
                CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new))
                        .get(remainMs, TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException ex) {
                break;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            } catch (java.util.concurrent.ExecutionException ex) {
                // One failed future must not abandon the remaining in-flight settlements.
                continue;
            }
        }
        reservedTreasuryByRound.clear();
        activeSettlementsByRound.clear();
        runtimesByInstall.clear();
        playerToInstall.clear();
        for (BlackjackTableVisuals vis : visualsByInstall.values()) {
            try {
                vis.despawn();
            } catch (RuntimeException ex) {
                if (plugin != null) {
                    plugin.getLogger().log(Level.WARNING, "Blackjack shutdown visuals despawn failed", ex);
                }
            }
        }
        visualsByInstall.clear();
    }

    private void abortRuntimeSafely(TableRuntime rt, String reasonJp) {
        rt.countdownTicksRemaining = -1;
        rt.dealStartInFlight = false;
        rt.extraHoldInFlight = false;
        UUID roundId;
        synchronized (reservedTreasuryByRound) {
            rt.aborted = true;
            roundId = rt.activeRoundId;
            rt.activeRoundId = null;
            if (roundId != null) {
                reservedTreasuryByRound.remove(roundId);
            }
        }
        Map<UUID, List<ActiveHold>> holds = new LinkedHashMap<>(rt.activeRoundHolds);
        rt.activeRoundHolds.clear();
        if (roundId != null) {
            activeSettlementsByRound.remove(roundId);
        }

        // Refund staged or in-round practice chips
        for (SeatState seat : rt.engine.seats()) {
            if (!seat.isOccupied()) {
                continue;
            }
            UUID pid = seat.playerId();
            if (seat.practiceMode() && seat.stagedBetMinor() > 0L && !isDisconnected(pid)) {
                practiceChipsByPlayer.put(pid, practiceChips(pid) + seat.stagedBetMinor());
            }
            playerToInstall.remove(pid);
            registryReleaseIfNotSettling(pid, rt.record.id());
            if (Bukkit.getServer() != null) {
                Player p = Bukkit.getPlayer(pid);
                if (p != null && p.isOnline() && reasonJp != null) {
                    LoungeTexts.sendWarn(p, reasonJp);
                }
            }
        }
        for (Map.Entry<UUID, Long> e : rt.roundPracticeStakedCoins.entrySet()) {
            if (e.getValue() > 0L && !isDisconnected(e.getKey())) {
                practiceChipsByPlayer.put(e.getKey(), practiceChips(e.getKey()) + e.getValue());
            }
        }
        rt.roundPracticeStakedCoins.clear();

        if (roundId != null && !holds.isEmpty()) {
            long nowMs = System.currentTimeMillis();
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (Map.Entry<UUID, List<ActiveHold>> entry : holds.entrySet()) {
                UUID pid = entry.getKey();
                for (ActiveHold hold : entry.getValue()) {
                    UUID opUuid = hold.settlementOpUuid();
                    String step = "bj-shut";
                    futures.add(ledger.releaseHold(opUuid, step, hold.holdOpId()).thenAccept(pay -> {
                        if (!pay.ok()) {
                            persistPendingOp(
                                    opUuid,
                                    step,
                                    PendingOpKind.RELEASE_HOLD,
                                    pid,
                                    config.blackjackTreasuryUuid(),
                                    hold.stakeMinor(),
                                    hold.holdOpId(),
                                    opUuid + "|" + step,
                                    nowMs);
                        }
                    }));
                }
            }
            try {
                CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(2L, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }
            if (shuttingDown || plugin == null || !plugin.isEnabled()) {
                revertDailyWagerSync(holds);
            } else {
                revertDailyWagerAsync(holds);
            }
        }
    }

    // ---- Visual Sync Helpers ----

    private void syncAllVisuals(TableRuntime rt, boolean slideNewCards) {
        syncPlayerCardsVisual(rt, slideNewCards);
        if (rt.stage == AnimStage.IDLE) {
            BlackjackTableVisuals vis = visualsByInstall.get(rt.record.id());
            if (vis != null) {
                vis.clearAllCards();
            }
        } else if (rt.stage != AnimStage.DEALING) {
            int count = rt.isHoleCardVisuallyRevealed()
                    ? Math.max(2, rt.dealerShownCardCount)
                    : Math.min(2, rt.dealerShownCardCount);
            syncDealerCardsVisual(rt, count, rt.isHoleCardVisuallyRevealed(), false);
        }
        syncChipsAndBadges(rt);
        syncStatusAndBadges(rt);
    }

    private void syncPlayerCardsVisual(TableRuntime rt, boolean slideNew) {
        BlackjackTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis == null) {
            return;
        }
        for (SeatState seat : rt.engine.seats()) {
            List<PlayerHand> hands = seat.hands();
            if (hands.isEmpty()) {
                vis.removeCardsWithPrefix("seat_" + seat.seatIndex() + "_");
                continue;
            }
            for (int h = 0; h < hands.size(); h++) {
                List<BlackjackCard> cards = hands.get(h).cards();
                for (int c = 0; c < cards.size(); c++) {
                    Vec3 pos = BlackjackWorldGeometry.playerCardLocalPos(seat.seatIndex(), h, hands.size(), c);
                    vis.showCard(
                            BlackjackTableVisuals.playerCardKey(seat.seatIndex(), h, c),
                            pos,
                            cards.get(c).modelId(),
                            slideNew);
                }
            }
        }
    }

    private void syncDealerCardsVisual(TableRuntime rt, int shownCount, boolean revealHole, boolean slideNew) {
        BlackjackTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis == null) {
            return;
        }
        List<BlackjackCard> visible = rt.engine.visibleDealerCards();
        int totalToShow = Math.min(shownCount, revealHole ? visible.size() : Math.min(2, shownCount));
        if (totalToShow <= 0) {
            vis.removeCardsWithPrefix("dealer_");
            return;
        }
        for (int i = 0; i < totalToShow; i++) {
            String modelId;
            if (i == 0 && !visible.isEmpty()) {
                modelId = visible.get(0).modelId();
            } else if (i == 1 && !revealHole) {
                modelId = BlackjackCard.MODEL_BACK;
            } else if (i < visible.size()) {
                modelId = visible.get(i).modelId();
            } else {
                modelId = BlackjackCard.MODEL_BACK;
            }
            Vec3 pos = BlackjackWorldGeometry.dealerCardLocalPos(i, totalToShow);
            vis.showCard(BlackjackTableVisuals.dealerCardKey(i), pos, modelId, slideNew);
        }
    }

    private void syncChipsAndBadges(TableRuntime rt) {
        BlackjackTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis == null) {
            return;
        }
        for (SeatState seat : rt.engine.seats()) {
            long betCoins = seat.hands().isEmpty() ? seat.stagedBetMinor() : seat.activeHandWagerMinor();
            vis.syncSeatChip(seat.seatIndex(), betCoins);
            vis.syncInsuranceChip(seat.seatIndex(), seat.insuranceBetMinor());
        }
    }

    private void syncStatusAndBadges(TableRuntime rt) {
        BlackjackTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis == null) {
            return;
        }
        vis.setStatus(statusComponent(rt));

        // Dealer badge (strictly anti-cheat: never leaks hole card before DEALER_REVEAL)
        if (rt.stage == AnimStage.IDLE || rt.dealerShownCardCount <= 0) {
            vis.setDealerBadge(null);
        } else if (!rt.isHoleCardVisuallyRevealed()) {
            List<BlackjackCard> visible = rt.engine.visibleDealerCards();
            String upText = visible.isEmpty() ? "?" : String.valueOf(visible.get(0).blackjackValue());
            vis.setDealerBadge(Component.text("Dealer: " + upText + " + ?", NamedTextColor.GOLD, TextDecoration.BOLD));
        } else {
            List<BlackjackCard> allDealer = rt.engine.visibleDealerCards();
            int shown = Math.min(allDealer.size(), Math.max(2, rt.dealerShownCardCount));
            HandValue dv = BlackjackTableEngine.evaluateCards(allDealer.subList(0, shown), false);
            String label = dv.naturalBlackjack()
                    ? "Dealer: BJ!"
                    : (dv.bust() ? "Dealer: BUST (" + dv.total() + ")" : "Dealer: " + (dv.soft() ? "S" : "") + dv.total());
            NamedTextColor color = dv.bust() ? NamedTextColor.GREEN : NamedTextColor.GOLD;
            vis.setDealerBadge(Component.text(label, color, TextDecoration.BOLD));
        }

        // Per-seat badges
        for (SeatState seat : rt.engine.seats()) {
            if (!seat.isOccupied()) {
                vis.setSeatBadge(seat.seatIndex(), null);
                continue;
            }
            if (seat.hands().isEmpty()) {
                String unit = seat.practiceMode() ? "pt" : "C";
                String readyMark = seat.readyForDeal() ? " ✓" : "";
                vis.setSeatBadge(
                        seat.seatIndex(),
                        Component.text(seat.playerName() + " " + seat.stagedBetMinor() + unit + readyMark, NamedTextColor.AQUA));
                continue;
            }
            StringBuilder sb = new StringBuilder();
            for (int h = 0; h < seat.hands().size(); h++) {
                if (h > 0) {
                    sb.append(" | ");
                }
                PlayerHand hand = seat.hands().get(h);
                HandValue hv = hand.evaluate();
                if (rt.stage == AnimStage.RESULT && hand.outcome() != null) {
                    sb.append(formatOutcomeShort(hand.outcome(), hv.total()));
                } else if (hand.isSurrendered()) {
                    sb.append("SURR");
                } else if (hv.naturalBlackjack()) {
                    sb.append("BJ!");
                } else if (hv.bust()) {
                    sb.append("BUST(").append(hv.total()).append(")");
                } else {
                    if (rt.stage == AnimStage.PLAYER_TURN
                            && rt.engine.activeSeatIndex() == seat.seatIndex()
                            && rt.engine.activeHandIndex() == h) {
                        sb.append("▶ ");
                    }
                    sb.append(hv.soft() ? "S" : "").append(hv.total());
                }
            }
            NamedTextColor color = (rt.stage == AnimStage.PLAYER_TURN
                            && rt.engine.activeSeatIndex() == seat.seatIndex())
                    ? NamedTextColor.YELLOW
                    : NamedTextColor.WHITE;
            vis.setSeatBadge(seat.seatIndex(), Component.text(sb.toString(), color, TextDecoration.BOLD));
        }
    }

    private static String formatOutcomeShort(Outcome outcome, int total) {
        return switch (outcome) {
            case PLAYER_BJ -> "BJ! WIN";
            case PLAYER_WIN, DEALER_BUST -> "WIN (" + total + ")";
            case PUSH -> "PUSH (" + total + ")";
            case SURRENDER -> "SURR";
            case PLAYER_BUST -> "BUST (" + total + ")";
            case DEALER_BJ, DEALER_WIN -> "LOSE (" + total + ")";
        };
    }

    // ---- Internal Helpers ----

    private TableRuntime getOrCreateRuntime(InstallationRecord rec) {
        return runtimesByInstall.computeIfAbsent(
                rec.id(), id -> new TableRuntime(rec, new BlackjackTableEngine(rng)));
    }

    TableRuntime registerCustomEngineForTest(InstallationRecord rec, BlackjackTableEngine engine) {
        TableRuntime rt = new TableRuntime(rec, engine);
        runtimesByInstall.put(rec.id(), rt);
        return rt;
    }

    int reservedTreasuryEntryCount() {
        synchronized (reservedTreasuryByRound) {
            return reservedTreasuryByRound.size();
        }
    }

    private TableRuntime validateTurnRuntime(Player player, String installId) {
        if (player == null || installId == null) {
            return null;
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null || rt.stage != AnimStage.PLAYER_TURN) {
            return null;
        }
        return rt;
    }

    private ActionResult leaveSeatInternal(TableRuntime rt, UUID pid) {
        SeatState seat = rt.engine.findSeatByPlayer(pid).orElse(null);
        long refundPractice = (seat != null && seat.practiceMode()) ? seat.stagedBetMinor() : 0L;
        ActionResult res = rt.engine.leaveSeat(pid);
        if (res.ok()) {
            if (refundPractice > 0L && !isDisconnected(pid)) {
                practiceChipsByPlayer.put(pid, practiceChips(pid) + refundPractice);
            }
            playerToInstall.remove(pid);
            idleSinceByPlayer.remove(pid);
            registryReleaseIfNotSettling(pid, rt.record.id());
            if (!hasAnyStagedBets(rt.engine)) {
                rt.countdownTicksRemaining = -1;
            }
            syncAllVisuals(rt, false);
        }
        return res;
    }

    private void autoResolveDisconnectedTurn(TableRuntime rt, UUID pid) {
        if (rt.extraHoldInFlight) {
            return;
        }
        if (rt.stage == AnimStage.INSURANCE) {
            SeatState seat = rt.engine.findSeatByPlayer(pid).orElse(null);
            if (seat != null && !seat.hands().isEmpty() && seat.insuranceDecision() == null) {
                ActionResult res = rt.engine.decideInsurance(pid, false, maxRoundWagerCoins());
                if (res.ok()) {
                    afterInsuranceAction(rt, res);
                }
            }
        } else if (rt.stage == AnimStage.PLAYER_TURN && pid.equals(rt.engine.activePlayerId().orElse(null))) {
            ActionResult res = rt.engine.stand(pid);
            if (res.ok()) {
                afterPlayerTurnAction(rt, false);
            }
        }
    }

    private void maybeStartMultiplayerCountdown(TableRuntime rt) {
        if (countOccupiedSeats(rt.engine) >= 2 && rt.countdownTicksRemaining < 0 && hasAnyStagedBets(rt.engine)) {
            rt.countdownTicksRemaining = config.blackjackCountdownSeconds() * 20;
        }
    }

    private boolean isPlayerLockedOrSettling(UUID playerId) {
        if (settlingPlayers.contains(playerId)) {
            return true;
        }
        String installId = playerToInstall.get(playerId);
        if (installId == null) {
            return false;
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        return rt != null && rt.isRoundLocked();
    }

    private Set<String> collectActiveRoundHoldIds() {
        Set<String> ids = new HashSet<>();
        for (TableRuntime rt : runtimesByInstall.values()) {
            for (List<ActiveHold> list : rt.activeRoundHolds.values()) {
                for (ActiveHold ah : list) {
                    if (ah != null && ah.holdOpId() != null && !ah.holdOpId().isBlank()) {
                        ids.add(ah.holdOpId());
                    }
                }
            }
        }
        return ids;
    }

    private long maxRoundWagerCoins() {
        return Math.max(100L, config.blackjackMaxRoundWagerMinor() / LoungeConfig.MINOR_PER_COIN);
    }

    private long cachedRealBalanceCoins(UUID playerId) {
        return cachedRealBalanceMinor.getOrDefault(playerId, 0L) / LoungeConfig.MINOR_PER_COIN;
    }

    private long cachedDailyRemainingCoins(UUID playerId) {
        String today = currentJstDayKey();
        long limitMinor = config.blackjackDailyWagerLimitMinor();
        long usedMinor = today.equals(cachedDailyDayKey.get(playerId))
                ? cachedDailyWagerMinor.getOrDefault(playerId, 0L)
                : 0L;
        return Math.max(0L, (limitMinor - usedMinor) / LoungeConfig.MINOR_PER_COIN);
    }

    private void refreshPlayerEconomyCacheAsync(UUID playerId) {
        if (plugin != null && plugin.isEnabled() && Bukkit.getServer() != null) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> refreshPlayerEconomyCacheSync(playerId));
        } else {
            refreshPlayerEconomyCacheSync(playerId);
        }
    }

    private void refreshPlayerEconomyCacheSync(UUID playerId) {
        try {
            long bal = ledger.getBalanceMinor(playerId).join();
            cachedRealBalanceMinor.put(playerId, bal);
        } catch (Exception ignored) {
        }
        String dayKey = currentJstDayKey();
        try {
            long used = db.getBlackjackDailyWagerMinor(playerId, dayKey);
            cachedDailyDayKey.put(playerId, dayKey);
            cachedDailyWagerMinor.put(playerId, used);
        } catch (IOException ignored) {
        }
    }

    private void releaseRoundReservationIfDone(UUID roundId) {
        if (roundId == null) {
            return;
        }
        AtomicInteger rem = activeSettlementsByRound.get(roundId);
        if (rem == null || rem.decrementAndGet() <= 0) {
            activeSettlementsByRound.remove(roundId);
            reservedTreasuryByRound.remove(roundId);
        }
    }

    private void releaseLockedHoldsRollback(UUID roundId, List<ActiveHold> lockedHolds) {
        long nowMs = System.currentTimeMillis();
        for (ActiveHold hold : lockedHolds) {
            UUID opUuid = hold.settlementOpUuid();
            UUID playerUuid = hold.playerId() != null ? hold.playerId() : new UUID(0L, 0L);
            String step = "bj-abort";
            CompletableFuture<Void> relFuture = ledger.releaseHold(opUuid, step, hold.holdOpId()).whenComplete((pay, err) -> {
                if (err != null || pay == null || !pay.ok()) {
                    persistPendingOp(
                            opUuid,
                            step,
                            PendingOpKind.RELEASE_HOLD,
                            playerUuid,
                            config.blackjackTreasuryUuid(),
                            hold.stakeMinor(),
                            hold.holdOpId(),
                            opUuid + "|" + step,
                            nowMs);
                }
            }).thenAccept(ignored -> {});
            trackFuture(relFuture);
        }
    }

    private void revertDailyWagerAsync(Map<UUID, List<ActiveHold>> holdsByPlayer) {
        if (holdsByPlayer == null || holdsByPlayer.isEmpty()) {
            return;
        }
        for (Map.Entry<UUID, List<ActiveHold>> e : holdsByPlayer.entrySet()) {
            for (ActiveHold h : e.getValue()) {
                decrementCachedDailyWager(e.getKey(), h.dayKey(), h.stakeMinor());
            }
        }
        if (shuttingDown || plugin == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
            revertDailyWagerDbOnly(holdsByPlayer);
            return;
        }
        CompletableFuture<Void> future = new CompletableFuture<>();
        trackFuture(future);
        try {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                try {
                    revertDailyWagerDbOnly(holdsByPlayer);
                } finally {
                    future.complete(null);
                }
            });
        } catch (RuntimeException ex) {
            try {
                revertDailyWagerDbOnly(holdsByPlayer);
            } finally {
                future.complete(null);
            }
        }
    }

    private void revertDailyWagerSync(Map<UUID, List<ActiveHold>> holdsByPlayer) {
        if (holdsByPlayer == null || holdsByPlayer.isEmpty()) {
            return;
        }
        for (Map.Entry<UUID, List<ActiveHold>> e : holdsByPlayer.entrySet()) {
            for (ActiveHold h : e.getValue()) {
                decrementCachedDailyWager(e.getKey(), h.dayKey(), h.stakeMinor());
            }
        }
        revertDailyWagerDbOnly(holdsByPlayer);
    }

    private void revertDailyWagerDbOnly(Map<UUID, List<ActiveHold>> holdsByPlayer) {
        long nowMs = System.currentTimeMillis();
        for (Map.Entry<UUID, List<ActiveHold>> e : holdsByPlayer.entrySet()) {
            for (ActiveHold h : e.getValue()) {
                try {
                    db.addBlackjackDailyWagerMinor(e.getKey(), h.dayKey(), -h.stakeMinor(), nowMs);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private void decrementCachedDailyWager(UUID playerId, String dayKey, long stakeMinor) {
        if (dayKey != null && dayKey.equals(cachedDailyDayKey.get(playerId))) {
            cachedDailyWagerMinor.computeIfPresent(playerId, (k, v) -> Math.max(0L, v - stakeMinor));
        }
    }

    private void failDealStartOnMain(TableRuntime rt, String messageJp) {
        if (!runOnMain(() -> failDealStart(rt, messageJp))) {
            rt.dealStartInFlight = false;
        }
    }

    private void failDealStart(TableRuntime rt, String messageJp) {
        rt.dealStartInFlight = false;
        rt.lastBannerJp = messageJp;
        for (SeatState seat : rt.engine.seats()) {
            if (!seat.isOccupied()) {
                continue;
            }
            if (rt.pendingLeavePlayers.remove(seat.playerId())) {
                leaveSeatInternal(rt, seat.playerId());
                continue;
            }
            if (Bukkit.getServer() != null) {
                Player p = Bukkit.getPlayer(seat.playerId());
                if (p != null && p.isOnline()) {
                    LoungeTexts.sendError(p, messageJp);
                }
            }
        }
        if (!hasAnyStagedBets(rt.engine)) {
            rt.countdownTicksRemaining = -1;
        }
        syncAllVisuals(rt, false);
    }

    private void persistPendingOp(
            UUID opUuid,
            String step,
            PendingOpKind kind,
            UUID playerUuid,
            UUID opponentUuid,
            long amountMinor,
            String holdOpId,
            String payload,
            long nowMs) {
        PendingOpRecord rec = new PendingOpRecord(
                opUuid + ":" + step,
                kind,
                playerUuid,
                opponentUuid,
                amountMinor,
                holdOpId,
                payload,
                1,
                nowMs + 2_000L,
                nowMs);
        try {
            db.upsertPendingOp(rec);
        } catch (IOException ex) {
            if (plugin != null) {
                plugin.getLogger().log(Level.SEVERE, "Failed to persist blackjack pending op " + rec.opId(), ex);
            }
        }
    }

    private void sendSettlementSummaryChat(SeatSettlement s, int roundNumber, int dealerTotal) {
        if (Bukkit.getServer() == null) {
            return;
        }
        Player p = Bukkit.getPlayer(s.playerId());
        if (p == null || !p.isOnline()) {
            return;
        }
        String modeTag = s.practiceMode() ? "[練習]" : "[本番]";
        String unit = s.practiceMode() ? "チップ" : "コイン";
        String sign = s.netMinor() > 0L ? "+" : "";
        NamedTextColor color = s.netMinor() > 0L
                ? NamedTextColor.GREEN
                : (s.netMinor() == 0L ? NamedTextColor.YELLOW : NamedTextColor.GRAY);
        LoungeTexts.send(
                p,
                modeTag + " BJ #" + roundNumber + " ディーラー:" + dealerTotal
                        + " | ベット:" + s.totalWagerMinor() + unit
                        + " | 払戻:" + s.totalPayoutMinor() + unit
                        + " (" + sign + s.netMinor() + unit + ")",
                color);
    }

    private void sendFeedbackActionBar(Player player, String msg, NamedTextColor color) {
        if (player == null) {
            return;
        }
        actionBarSuppressUntilMs.put(player.getUniqueId(), System.currentTimeMillis() + ACTIONBAR_SUPPRESS_MS);
        LoungeActionBarCompat.show("FuguLounge", player, Component.text(msg == null ? "" : msg, color, TextDecoration.BOLD));
    }

    private void playTableSound(TableRuntime rt, String soundKey, float vol, float pitch) {
        if (Bukkit.getServer() == null) {
            return;
        }
        BlackjackTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis == null) {
            return;
        }
        Location center = vis.tableCenterLocation();
        if (center != null && center.getWorld() != null) {
            center.getWorld().playSound(center, soundKey, SoundCategory.PLAYERS, vol, pitch);
        }
    }

    private static void playPlayerSound(Player player, String soundKey, float vol, float pitch) {
        if (Bukkit.getServer() == null) {
            return;
        }
        if (player != null && player.isOnline()) {
            player.playSound(player.getLocation(), soundKey, SoundCategory.PLAYERS, vol, pitch);
        }
    }

    private boolean runOnMain(Runnable task) {
        if (plugin == null || Bukkit.getServer() == null || Bukkit.isPrimaryThread()) {
            task.run();
            return true;
        }
        if (!plugin.isEnabled()) {
            return false;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private void trackFuture(CompletableFuture<?> future) {
        if (future == null) {
            return;
        }
        inFlightFutures.add(future);
        future.whenComplete((ignored, err) -> inFlightFutures.remove(future));
    }

    private static List<ActiveHold> flattenHolds(Map<UUID, List<ActiveHold>> map) {
        List<ActiveHold> flat = new ArrayList<>();
        for (List<ActiveHold> list : map.values()) {
            flat.addAll(list);
        }
        return flat;
    }

    private static int countOccupiedSeats(BlackjackTableEngine engine) {
        int count = 0;
        for (SeatState seat : engine.seats()) {
            if (seat.isOccupied()) {
                count++;
            }
        }
        return count;
    }

    private static int findFirstEmptySeat(BlackjackTableEngine engine) {
        for (SeatState seat : engine.seats()) {
            if (!seat.isOccupied()) {
                return seat.seatIndex();
            }
        }
        return -1;
    }

    private static boolean hasAnyStagedBets(BlackjackTableEngine engine) {
        for (SeatState seat : engine.seats()) {
            if (seat.isOccupied() && seat.stagedBetMinor() > 0L) {
                return true;
            }
        }
        return false;
    }

    private static Component idleStatusComponent() {
        return Component.text("ブラックジャック (6D / S17)", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text("席を右クリックで参加・ベット", NamedTextColor.GRAY));
    }

    private static Component statusComponent(TableRuntime rt) {
        int occupied = countOccupiedSeats(rt.engine);
        String header = switch (rt.stage) {
            case IDLE -> rt.countdownTicksRemaining > 0
                    ? "ブラックジャック — 開始まで " + rt.countdownSecondsRemaining() + "秒"
                    : "ブラックジャック — ベット受付中 (" + occupied + "/5)";
            case DEALING -> "ブラックジャック — カード配布中 (#" + rt.engine.roundNumber() + ")";
            case INSURANCE -> "ブラックジャック — 保険受付中 (残" + Math.max(0, (INSURANCE_TIMEOUT_TICKS - rt.stageTickCounter + 19) / 20) + "秒)";
            case PLAYER_TURN -> {
                String active = rt.engine.activeSeatIndex() >= 0
                        ? rt.engine.seat(rt.engine.activeSeatIndex()).playerName()
                        : "-";
                int remSec = Math.max(0, (PLAYER_TURN_TIMEOUT_TICKS - rt.stageTickCounter + 19) / 20);
                yield "手番: " + active + " (" + remSec + "秒)";
            }
            case DEALER_REVEAL, DEALER_DRAWING -> "ディーラーターン (#" + rt.engine.roundNumber() + ")";
            case RESULT -> "精算完了 (#" + rt.engine.roundNumber() + ")";
        };
        NamedTextColor color = switch (rt.stage) {
            case IDLE -> NamedTextColor.GOLD;
            case DEALING, INSURANCE -> NamedTextColor.YELLOW;
            case PLAYER_TURN -> NamedTextColor.AQUA;
            case DEALER_REVEAL, DEALER_DRAWING -> NamedTextColor.GOLD;
            case RESULT -> NamedTextColor.GREEN;
        };
        String sub = "シュー残 " + rt.engine.remainingCards() + "枚 | 着席 " + occupied + "/5";
        return Component.text(header, color, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text(sub, NamedTextColor.GRAY));
    }

    public static String currentJstDayKey() {
        return LocalDate.now(JST).toString();
    }
}
