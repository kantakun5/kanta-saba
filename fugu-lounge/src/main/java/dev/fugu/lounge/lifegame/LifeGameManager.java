package dev.fugu.lounge.lifegame;

import dev.fugu.lounge.LoungeInstallationManager;
import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.LoungeParticipationRegistry.GameKind;
import dev.fugu.lounge.LoungeParticipationRegistry.Reservation;
import dev.fugu.lounge.LoungeParticipationRegistry.State;
import dev.fugu.lounge.LoungeTexts;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.WagerEscrowCoordinator;
import dev.fugu.lounge.economy.WagerEscrowCoordinator.LockResult;
import dev.fugu.lounge.economy.WagerEscrowCoordinator.SettleResult;
import dev.fugu.lounge.lifegame.LifeGameTableVisuals.CarVisualState;
import dev.fugu.lounge.lifegame.LifeGameWireCodec.NodeView;
import dev.fugu.lounge.lifegame.LifeGameWireCodec.OptionView;
import dev.fugu.lounge.lifegame.LifeGameWireCodec.SeatView;
import dev.fugu.lounge.lifegame.LifeGameWireCodec.WireAction;
import dev.fugu.lounge.lifegame.LifeGameWireCodec.WireSnapshot;
import dev.fugu.lounge.lifegame.engine.LifeGameEngine;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.BoardSpace;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.BotPersonality;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.CarColor;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.CourseType;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.EventSnapshot;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.GoalPrediction;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.HighLowGuess;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.JobType;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.OptionDef;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.PetType;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.Phase;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.RandomSource;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.RateTier;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.SeatState;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.SpaceKind;
import dev.fugu.lounge.lifegame.engine.LifeGameSettlementMath;
import dev.fugu.lounge.lifegame.engine.LifeGameSettlementMath.ParticipantResult;
import dev.fugu.lounge.lifegame.engine.LifeGameSettlementMath.SettlementPlan;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Coordinates all 3D Fugu Life tables, 2-6 seat lobbies + AI bots, 24-tick spinner / 5-tick hop
 * animations, 25s turn timeout, 60s reconnect grace, single-participation reservations, and
 * Write-Ahead zero-sum escrow settlement.
 */
public final class LifeGameManager {
    public static final String FURNITURE_KEY = "life_game_table";
    public static final double MAX_INTERACT_DISTANCE = 8.0;
    public static final long TURN_TIMEOUT_MS = 25_000L;
    public static final long RECONNECT_GRACE_MS = 60_000L;

    public static final int SPIN_TICKS_NORMAL = 24;
    public static final int SPIN_TICKS_FAST_BOT = 8;
    public static final int MOVE_TICKS_NORMAL = 5;
    public static final int MOVE_TICKS_FAST_BOT = 2;
    public static final int BOT_TICKS_NORMAL = 12;
    public static final int BOT_TICKS_FAST_BOT = 4;

    @FunctionalInterface
    public interface StatsRecorder {
        void recordResult(
                UUID playerUuid,
                String playerName,
                boolean won,
                long finalNetWorth,
                long coinDeltaMinor);
    }

    public enum RuntimeState {
        IDLE,
        LOBBY,
        LOCKING,
        ROLLBACK_PENDING,
        PLAYING,
        SETTLEMENT_PENDING,
        SETTLED
    }

    public record ActionResult(boolean ok, String messageJp, String eventKind) {}

    public static final class TableRuntime {
        private InstallationRecord record;
        private LifeGameEngine engine;
        private UUID matchId;
        private long matchGeneration;
        private final UUID[] seatPlayers = new UUID[LifeGameEngine.MAX_SEATS];
        private final String[] seatNames = new String[LifeGameEngine.MAX_SEATS];
        private LifeGameTableVisuals visuals;
        private RuntimeState state = RuntimeState.LOBBY;
        private long turnDeadlineMs;
        private final Map<UUID, Long> reconnectDeadlines = new LinkedHashMap<>();
        private final Set<UUID> disconnectedDuringLock = new HashSet<>();
        private int spinStartTick;
        private int spinElapsedTicks;
        private int spinTotalTicks;
        private long spinSeed;
        private int moveStepTimerTicks;
        private int botStepTimerTicks;
        private boolean fastBotMode;
        private final Deque<String> recentLogs = new ArrayDeque<>(LifeGameWireCodec.MAX_LOGS);
        private List<String> lastMovedPath = List.of();
        private String lastEventKind = "";
        private String lastEventSummary = "";
        private long lastEventCashDelta;
        private final Map<Integer, Long> settledCoinDeltas = new LinkedHashMap<>();
        private volatile boolean pendingEscrowLock;
        private volatile boolean escrowLocked;
        private volatile boolean settlementSubmitted;
        private volatile boolean settlementCompleted;
        private volatile boolean statsRecorded;
        private long lastSeenEventSeq;
        private long currentTick;
        private UUID pendingRollbackMatchId;
        private UUID earlyResolvedMatchId;
        private SettlementPlan pendingSettlementPlan;
        private Map<UUID, Long> pendingSettlementPayouts = Map.of();
        private String pendingSettlementSummary = "";
        private long nextSettlementRetryAtMs;
        private int settlementRetryAttempts;
        private boolean settlementRetryInFlight;
        private long lastClockNowMs;
        private String statusBanner = "ロビー待機中";
        private volatile CompletableFuture<ActionResult> lastLockFuture =
                CompletableFuture.completedFuture(new ActionResult(true, "", ""));
        private volatile CompletableFuture<SettleResult> lastSettleFuture =
                CompletableFuture.completedFuture(new SettleResult(true, false));

        TableRuntime(InstallationRecord record, LifeGameEngine engine, LifeGameTableVisuals visuals) {
            this.record = record;
            this.engine = engine;
            this.visuals = visuals;
        }

        public InstallationRecord record() {
            return record;
        }

        public LifeGameEngine engine() {
            return engine;
        }

        public UUID matchId() {
            return matchId;
        }

        public long matchGeneration() {
            return matchGeneration;
        }

        public RuntimeState state() {
            return state;
        }

        public boolean pendingEscrowLock() {
            return pendingEscrowLock;
        }

        public boolean escrowLocked() {
            return escrowLocked;
        }

        public boolean settlementSubmitted() {
            return settlementSubmitted;
        }

        public boolean settlementCompleted() {
            return settlementCompleted;
        }

        public Map<UUID, Long> reconnectDeadlines() {
            return Map.copyOf(reconnectDeadlines);
        }

        public Map<Integer, Long> settledCoinDeltas() {
            return Map.copyOf(settledCoinDeltas);
        }

        public boolean fastBotMode() {
            return fastBotMode;
        }

        public CompletableFuture<ActionResult> lastLockFuture() {
            return lastLockFuture;
        }

        public CompletableFuture<SettleResult> lastSettleFuture() {
            return lastSettleFuture;
        }
    }

    private final JavaPlugin plugin;
    private volatile LoungeConfig config;
    private final WagerEscrowCoordinator escrow;
    private final Random rng;
    private final Supplier<RandomSource> engineRandomFactory;

    private volatile LoungeParticipationRegistry participationRegistry;
    private volatile StatsRecorder statsRecorder = (uuid, name, won, netWorth, delta) -> {};
    private volatile Ledger ledger;
    private volatile Predicate<UUID> externalMatchCheck = id -> false;
    private volatile Predicate<InstallationRecord> tableValidator = LifeGameManager::isLifeGameTable;
    private volatile Consumer<String> onTableUpdated = id -> {};
    private volatile Consumer<Runnable> mainExecutorForTest;
    private volatile boolean shuttingDown;
    private final Consumer<UUID> escrowResolvedListener = this::onEscrowMatchResolved;

    private final Map<String, LifeGameTableVisuals> visualsByInstall = new HashMap<>();
    private final Map<String, TableRuntime> runtimesByInstall = new HashMap<>();
    private final Map<UUID, String> playerToInstall = new HashMap<>();
    private final Map<UUID, Long> cachedBalanceMinor = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicInteger> bannerSeqByPlayer = new ConcurrentHashMap<>();

    public LifeGameManager(
            JavaPlugin plugin,
            LoungeConfig config,
            WagerEscrowCoordinator escrow,
            LoungeParticipationRegistry participationRegistry,
            StatsRecorder statsRecorder) {
        this(plugin, config, escrow, participationRegistry, statsRecorder, new Random(), null);
    }

    public LifeGameManager(
            JavaPlugin plugin,
            LoungeConfig config,
            WagerEscrowCoordinator escrow,
            LoungeParticipationRegistry participationRegistry,
            StatsRecorder statsRecorder,
            Random rng,
            Supplier<RandomSource> engineRandomFactory) {
        this.plugin = plugin;
        this.config = Objects.requireNonNull(config, "config");
        this.escrow = Objects.requireNonNull(escrow, "escrow");
        this.participationRegistry = participationRegistry;
        if (statsRecorder != null) {
            this.statsRecorder = statsRecorder;
        }
        this.rng = rng == null ? new Random() : rng;
        this.engineRandomFactory = engineRandomFactory != null
                ? engineRandomFactory
                : () -> LifeGameEngine.seededRandom(this.rng.nextLong());
        this.escrow.addMatchResolvedListener(this.escrowResolvedListener);
    }

    public static boolean isLifeGameTable(InstallationRecord rec) {
        return rec != null && rec.type() == LoungeType.LIFE_GAME_TABLE;
    }

    boolean acceptsTableRecord(InstallationRecord rec) {
        return tableValidator.test(rec);
    }

    void setTableValidatorForTest(Predicate<InstallationRecord> validator) {
        this.tableValidator = validator == null ? LifeGameManager::isLifeGameTable : validator;
    }

    void setMainExecutorForTest(Consumer<Runnable> executor) {
        this.mainExecutorForTest = executor;
    }

    public void setConfig(LoungeConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public void setParticipationRegistry(LoungeParticipationRegistry registry) {
        this.participationRegistry = registry;
    }

    public void setStatsRecorder(StatsRecorder recorder) {
        this.statsRecorder = recorder == null ? (u, n, w, a, d) -> {} : recorder;
    }

    public void setLedger(Ledger ledger) {
        this.ledger = ledger;
    }

    public void setExternalMatchCheck(Predicate<UUID> check) {
        this.externalMatchCheck = check == null ? id -> false : check;
    }

    public void setTableUpdateListener(Consumer<String> listener) {
        this.onTableUpdated = listener == null ? id -> {} : listener;
    }

    // ---- Visual Lifecycle ----

    public void spawnVisuals(InstallationRecord rec) {
        Objects.requireNonNull(rec, "rec");
        LifeGameTableVisuals existing = visualsByInstall.remove(rec.id());
        if (existing != null) {
            existing.despawn();
        }
        TableRuntime rt = runtimesByInstall.get(rec.id());
        LifeGameTableVisuals vis = new LifeGameTableVisuals(rec);
        if (rt != null) {
            rt.record = rec;
            rt.visuals = vis;
        }
        vis.spawnAll(rt != null ? statusComponent(rt) : idleStatusComponent());
        visualsByInstall.put(rec.id(), vis);
        if (rt != null) {
            syncTableVisuals(rt, 0f);
        }
    }

    public void despawnVisuals(String installId) {
        if (installId == null) {
            return;
        }
        TableRuntime rt = runtimesByInstall.remove(installId);
        if (rt != null) {
            abortRemovedTable(rt);
        }
        LifeGameTableVisuals vis = visualsByInstall.remove(installId);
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
        LifeGameTableVisuals vis = visualsByInstall.get(updated.id());
        if (vis != null) {
            vis.refresh(updated, rt != null ? statusComponent(rt) : idleStatusComponent());
            if (rt != null) {
                syncTableVisuals(rt, 0f);
            }
        } else {
            spawnVisuals(updated);
        }
    }

    // ---- Queries & Access Validation ----

    public Optional<TableRuntime> runtimeForInstall(String installId) {
        return Optional.ofNullable(installId == null ? null : runtimesByInstall.get(installId));
    }

    public boolean hasActiveMatch(String installId) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return false;
        }
        return rt.pendingEscrowLock
                || rt.state == RuntimeState.LOCKING
                || rt.state == RuntimeState.ROLLBACK_PENDING
                || rt.state == RuntimeState.SETTLEMENT_PENDING
                || (rt.state != RuntimeState.IDLE && rt.state != RuntimeState.SETTLED && rt.engine.getOccupiedCount() > 0);
    }

    public boolean isPlayerInMatch(UUID playerId) {
        return playerId != null && playerToInstall.containsKey(playerId);
    }

    public String activeInstallIdForPlayer(UUID playerId) {
        return playerId == null ? null : playerToInstall.get(playerId);
    }

    public boolean isDisallowedWorld(String worldName) {
        return config.isDisallowedWorld(worldName);
    }

    public boolean validateTableAccess(Player player, InstallationRecord rec) {
        if (player == null || !player.isOnline() || !acceptsTableRecord(rec)) {
            return false;
        }
        if (config.isDisallowedWorld(rec.world())) {
            return false;
        }
        Location loc = player.getLocation();
        if (loc == null || loc.getWorld() == null || !loc.getWorld().getName().equals(rec.world())) {
            return false;
        }
        Vec3 center = LoungeGeometry.billiardTableCenter(rec.origin(), rec.facing());
        double dx = loc.getX() - center.x();
        double dy = loc.getY() - center.y();
        double dz = loc.getZ() - center.z();
        return dx * dx + dy * dy + dz * dz <= MAX_INTERACT_DISTANCE * MAX_INTERACT_DISTANCE;
    }

    public int boardRevisionFor(String installId) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return 1;
        }
        return rt.engine.getCourse() == CourseType.LONG_68 ? 2 : 1;
    }

    public int currentBannerSeq(UUID playerId) {
        AtomicInteger seq = playerId == null ? null : bannerSeqByPlayer.get(playerId);
        return seq == null ? 0 : seq.get();
    }

    // ---- Lobby & Seat Operations ----

    public ActionResult joinSeat(Player player, InstallationRecord rec, int preferredSeat) {
        if (!validateTableAccess(player, rec)) {
            return new ActionResult(false, "テーブルの近く(8m以内・同じワールド)で操作してください。", "TABLE_RANGE");
        }
        refreshPlayerBalanceAsync(player.getUniqueId());
        return joinSeat(player.getUniqueId(), player.getName(), rec, preferredSeat, System.currentTimeMillis());
    }

    public ActionResult joinSeat(
            UUID playerUuid, String playerName, InstallationRecord rec, int preferredSeat, long nowMs) {
        if (shuttingDown || playerUuid == null || !acceptsTableRecord(rec)) {
            return new ActionResult(false, "無効なテーブルです。", "INVALID");
        }
        if (config.isDisallowedWorld(rec.world())) {
            return new ActionResult(false, "このワールドでは利用できません。", "WORLD_DISALLOWED");
        }
        if (escrow.isSettling(playerUuid) || externalMatchCheck.test(playerUuid)) {
            return new ActionResult(false, "他のラウンジゲームに参加・精算中のため着席できません。", "OTHER_MATCH");
        }
        String existingInstall = playerToInstall.get(playerUuid);
        if (existingInstall != null) {
            String msg = existingInstall.equals(rec.id())
                    ? "すでにこの卓に着席しています。"
                    : "別のフグ人生ゲーム卓に着席中です（先に退席してください）。";
            return new ActionResult(false, msg, "ALREADY_SEATED");
        }

        TableRuntime rt = getOrCreateRuntime(rec);
        if (rt.state == RuntimeState.SETTLED && rt.settlementCompleted) {
            resetRuntimeToLobby(rt);
        }
        if (rt.pendingEscrowLock
                || rt.state == RuntimeState.LOCKING
                || rt.state == RuntimeState.ROLLBACK_PENDING
                || rt.state == RuntimeState.SETTLEMENT_PENDING
                || rt.engine.getPhase() != Phase.LOBBY) {
            return new ActionResult(false, "現在対局進行中のため着席できません。", "MATCH_IN_PROGRESS");
        }
        int targetSeat = preferredSeat;
        if (targetSeat < 0) {
            targetSeat = firstEmptySeat(rt.engine);
        }
        if (targetSeat < 0 || targetSeat >= LifeGameEngine.MAX_SEATS || rt.engine.getSeat(targetSeat) != null) {
            return new ActionResult(false, "空いている席がありません。", "TABLE_FULL");
        }

        boolean reservedHere = false;
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg != null) {
            Optional<Reservation> res = reg.tryReserveLobbySeat(playerUuid, GameKind.LIFE_GAME, rec.id(), nowMs);
            if (res.isEmpty()) {
                return new ActionResult(false, "他のラウンジゲームに参加中のため着席できません。", "OTHER_MATCH");
            }
            reservedHere = true;
        }

        String safeName = (playerName == null || playerName.isBlank()) ? "Player" : playerName;
        if (!rt.engine.joinSeat(targetSeat, safeName)) {
            if (reservedHere) {
                releasePlayerReservation(playerUuid, rec.id());
            }
            return new ActionResult(false, "着席に失敗しました。", "JOIN_FAILED");
        }
        rt.seatPlayers[targetSeat] = playerUuid;
        rt.seatNames[targetSeat] = safeName;
        rt.state = RuntimeState.LOBBY;
        playerToInstall.put(playerUuid, rec.id());
        rt.statusBanner = safeName + " が席" + (targetSeat + 1) + "に着席（全員の準備確認が必要）";
        rt.lastEventKind = "JOIN_SEAT";
        rt.lastEventSummary = rt.statusBanner;
        rt.lastEventCashDelta = 0L;
        appendLog(rt, rt.statusBanner);
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(rec.id());
        return new ActionResult(true, rt.statusBanner, "JOIN_SEAT");
    }

    public ActionResult leaveSeat(Player player, String installId) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです。", "INVALID");
        }
        return leaveSeat(player.getUniqueId(), installId, System.currentTimeMillis());
    }

    public ActionResult leaveSeat(UUID playerUuid, String installId, long nowMs) {
        if (playerUuid == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです。", "INVALID");
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            playerToInstall.remove(playerUuid, installId);
            releasePlayerReservation(playerUuid, installId);
            return new ActionResult(true, "退席しました。", "LEAVE_SEAT");
        }
        if (rt.pendingEscrowLock || rt.state == RuntimeState.LOCKING) {
            return new ActionResult(false, "参加費ロック処理中のため退席できません。", "LOCKING");
        }
        if (rt.state == RuntimeState.ROLLBACK_PENDING || rt.state == RuntimeState.SETTLEMENT_PENDING) {
            return new ActionResult(false, "精算・ロールバック処理中のため退席できません。", "SETTLEMENT_PENDING");
        }
        if (rt.engine.getPhase() != Phase.LOBBY) {
            return new ActionResult(false, "対局中は途中棄権（FORFEIT）を使用してください。", "USE_FORFEIT");
        }
        int seatIdx = seatIndexOf(rt, playerUuid);
        if (seatIdx < 0 || !rt.engine.leaveSeat(seatIdx)) {
            return new ActionResult(false, "この卓に着席していません。", "NOT_SEATED");
        }
        String name = rt.seatNames[seatIdx];
        rt.seatPlayers[seatIdx] = null;
        rt.seatNames[seatIdx] = null;
        playerToInstall.remove(playerUuid, installId);
        releasePlayerReservation(playerUuid, installId);

        if (rt.engine.getHumanCount() == 0) {
            resetRuntimeToLobby(rt);
        } else {
            rt.statusBanner = (name == null ? "プレイヤー" : name) + " が退席しました";
            rt.lastEventKind = "LEAVE_SEAT";
            rt.lastEventSummary = rt.statusBanner;
            rt.lastEventCashDelta = 0L;
            appendLog(rt, rt.statusBanner);
        }
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(installId);
        return new ActionResult(true, "退席しました。", "LEAVE_SEAT");
    }

    public ActionResult addBot(UUID actorUuid, String installId, int personalityOrdinal, long nowMs) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null || !canConfigureLobby(rt, actorUuid)) {
            return new ActionResult(false, "着席中のみボットを追加できます。", "NOT_ALLOWED");
        }
        if (rt.pendingEscrowLock || rt.state != RuntimeState.LOBBY || rt.engine.getPhase() != Phase.LOBBY) {
            return new ActionResult(false, "ロビー中のみ変更できます。", "NOT_LOBBY");
        }
        BotPersonality[] personalities = BotPersonality.values();
        if (personalityOrdinal < 0 || personalityOrdinal >= personalities.length) {
            return new ActionResult(false, "不正なボット性格です。", "INVALID_ARG");
        }
        int empty = firstEmptySeat(rt.engine);
        if (empty < 0) {
            return new ActionResult(false, "空席がありません。", "TABLE_FULL");
        }
        BotPersonality personality = personalities[personalityOrdinal];
        if (!rt.engine.addBot(empty, personality)) {
            return new ActionResult(false, "ボット追加に失敗しました。", "ADD_BOT_FAILED");
        }
        rt.statusBanner = "AI Bot(" + personality.displayName() + ")を席" + (empty + 1) + "に追加";
        rt.lastEventKind = "ADD_BOT";
        rt.lastEventSummary = rt.statusBanner;
        rt.lastEventCashDelta = 0L;
        appendLog(rt, rt.statusBanner);
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(installId);
        return new ActionResult(true, rt.statusBanner, "ADD_BOT");
    }

    public ActionResult removeBot(UUID actorUuid, String installId, int seatIndex, long nowMs) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null || !canConfigureLobby(rt, actorUuid)) {
            return new ActionResult(false, "着席中のみボットを外せます。", "NOT_ALLOWED");
        }
        if (rt.pendingEscrowLock || rt.state != RuntimeState.LOBBY || rt.engine.getPhase() != Phase.LOBBY) {
            return new ActionResult(false, "ロビー中のみ変更できます。", "NOT_LOBBY");
        }
        if (!rt.engine.removeBot(seatIndex)) {
            return new ActionResult(false, "指定席にボットがいません。", "REMOVE_BOT_FAILED");
        }
        rt.statusBanner = "席" + (seatIndex + 1) + "のAI Botを外しました";
        rt.lastEventKind = "REMOVE_BOT";
        rt.lastEventSummary = rt.statusBanner;
        rt.lastEventCashDelta = 0L;
        appendLog(rt, rt.statusBanner);
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(installId);
        return new ActionResult(true, rt.statusBanner, "REMOVE_BOT");
    }

    public ActionResult setCourse(UUID actorUuid, String installId, int courseOrdinal, long nowMs) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null || !canConfigureLobby(rt, actorUuid)) {
            return new ActionResult(false, "着席中のみコースを変更できます。", "NOT_ALLOWED");
        }
        if (rt.pendingEscrowLock || rt.state != RuntimeState.LOBBY || rt.engine.getPhase() != Phase.LOBBY) {
            return new ActionResult(false, "ロビー中のみ変更できます。", "NOT_LOBBY");
        }
        CourseType[] courses = CourseType.values();
        if (courseOrdinal < 0 || courseOrdinal >= courses.length) {
            return new ActionResult(false, "不正なコース指定です。", "INVALID_ARG");
        }
        CourseType course = courses[courseOrdinal];
        if (!rt.engine.setCourse(course)) {
            return new ActionResult(false, "コース変更に失敗しました。", "SET_COURSE_FAILED");
        }
        rt.statusBanner = "コース変更: " + course.displayName() + "（準備リセット）";
        rt.lastEventKind = "SET_COURSE";
        rt.lastEventSummary = rt.statusBanner;
        rt.lastEventCashDelta = 0L;
        appendLog(rt, rt.statusBanner);
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(installId);
        return new ActionResult(true, rt.statusBanner, "SET_COURSE");
    }

    public ActionResult setRateTier(UUID actorUuid, String installId, int tierOrdinal, long nowMs) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null || !canConfigureLobby(rt, actorUuid)) {
            return new ActionResult(false, "着席中のみレートを変更できます。", "NOT_ALLOWED");
        }
        if (rt.pendingEscrowLock || rt.state != RuntimeState.LOBBY || rt.engine.getPhase() != Phase.LOBBY) {
            return new ActionResult(false, "ロビー中のみ変更できます。", "NOT_LOBBY");
        }
        RateTier[] tiers = RateTier.values();
        if (tierOrdinal < 0 || tierOrdinal >= tiers.length) {
            return new ActionResult(false, "不正なレート指定です。", "INVALID_ARG");
        }
        RateTier tier = tiers[tierOrdinal];
        if (!rt.engine.setRateTier(tier)) {
            return new ActionResult(false, "レート変更に失敗しました。", "SET_RATE_FAILED");
        }
        rt.statusBanner = "レート変更: " + tier.displayName() + "（準備リセット）";
        rt.lastEventKind = "SET_RATE_TIER";
        rt.lastEventSummary = rt.statusBanner;
        rt.lastEventCashDelta = 0L;
        appendLog(rt, rt.statusBanner);
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(installId);
        return new ActionResult(true, rt.statusBanner, "SET_RATE_TIER");
    }

    public ActionResult toggleReady(UUID playerUuid, String installId, long nowMs) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return new ActionResult(false, "テーブルが見つかりません。", "NOT_FOUND");
        }
        if (rt.pendingEscrowLock || rt.state != RuntimeState.LOBBY || rt.engine.getPhase() != Phase.LOBBY) {
            return new ActionResult(false, "ロビー中のみ準備状態を切り替えられます。", "NOT_LOBBY");
        }
        int seatIdx = seatIndexOf(rt, playerUuid);
        if (seatIdx < 0 || !rt.engine.toggleReady(seatIdx)) {
            return new ActionResult(false, "着席していません。", "NOT_SEATED");
        }
        boolean ready = rt.engine.getSeat(seatIdx).ready();
        rt.statusBanner = (rt.seatNames[seatIdx] == null ? "プレイヤー" : rt.seatNames[seatIdx])
                + (ready ? " が準備完了" : " が準備解除");
        rt.lastEventKind = "READY_TOGGLE";
        rt.lastEventSummary = rt.statusBanner;
        rt.lastEventCashDelta = 0L;
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(installId);
        return new ActionResult(true, rt.statusBanner, "READY_TOGGLE");
    }

    public ActionResult toggleFastBotMode(UUID actorUuid, String installId) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null || !canConfigureLobby(rt, actorUuid)) {
            return new ActionResult(false, "着席中のみ切替できます。", "NOT_ALLOWED");
        }
        if (rt.pendingEscrowLock
                || rt.state == RuntimeState.LOCKING
                || rt.state == RuntimeState.ROLLBACK_PENDING
                || rt.state == RuntimeState.SETTLEMENT_PENDING
                || rt.state == RuntimeState.SETTLED) {
            return new ActionResult(false, "ロック・精算処理中は切り替えできません。", "NOT_ALLOWED_STATE");
        }
        rt.fastBotMode = !rt.fastBotMode;
        rt.statusBanner = "AI倍速モード: " + (rt.fastBotMode ? "ON" : "OFF");
        rt.lastEventKind = "FAST_BOT";
        rt.lastEventSummary = rt.statusBanner;
        rt.lastEventCashDelta = 0L;
        notifyTableUpdated(installId);
        return new ActionResult(true, rt.statusBanner, "FAST_BOT");
    }

    public ActionResult startMatch(UUID actorUuid, String installId, long expectedVersion, long nowMs) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return new ActionResult(false, "テーブルが見つかりません。", "NOT_FOUND");
        }
        if (shuttingDown) {
            return new ActionResult(false, "サーバー終了処理中のため開始できません。", "SHUTDOWN");
        }
        if (!canConfigureLobby(rt, actorUuid)) {
            return new ActionResult(false, "着席中のみ試合を開始できます。", "NOT_ALLOWED");
        }
        if (rt.pendingEscrowLock || rt.state != RuntimeState.LOBBY || rt.engine.getPhase() != Phase.LOBBY) {
            return new ActionResult(false, "すでに開始処理中または対局中です。", "NOT_LOBBY");
        }
        if (expectedVersion >= 0L && expectedVersion != rt.engine.getStateVersion()) {
            return new ActionResult(false, "卓状態が更新されました。再度開始してください。", "STALE_VERSION");
        }
        if (rt.engine.getOccupiedCount() < 2 || rt.engine.getHumanCount() < 1) {
            return new ActionResult(false, "開始には合計2席以上(人間1人以上)が必要です。", "NOT_ENOUGH_PLAYERS");
        }
        for (SeatState s : rt.engine.getOccupiedSeats()) {
            if (s.human() && !s.ready()) {
                return new ActionResult(false, "全員が準備完了になる必要があります。", "NOT_ALL_READY");
            }
        }

        List<UUID> humanIds = collectHumanPlayerIds(rt);
        long effectiveCap = rt.engine.getEffectiveCapMinor();
        boolean paidEscrowRequired = humanIds.size() > 1 && effectiveCap > 0L;
        if (paidEscrowRequired && !escrow.isAcceptingFinancialOps()) {
            return new ActionResult(false, "経済システムがロック中のため開始できません。", "GATE_CLOSED");
        }

        UUID matchId = UUID.randomUUID();
        rt.matchId = matchId;
        rt.matchGeneration++;
        rt.earlyResolvedMatchId = null;
        rt.pendingRollbackMatchId = null;
        rt.pendingSettlementPlan = null;
        rt.pendingSettlementPayouts = Map.of();
        rt.pendingSettlementSummary = "";
        rt.nextSettlementRetryAtMs = 0L;
        rt.settlementRetryAttempts = 0;
        rt.settlementRetryInFlight = false;
        rt.lastClockNowMs = nowMs;
        rt.settledCoinDeltas.clear();
        rt.recentLogs.clear();
        rt.lastMovedPath = List.of();
        rt.reconnectDeadlines.clear();
        rt.disconnectedDuringLock.clear();
        rt.settlementSubmitted = false;
        rt.settlementCompleted = false;
        rt.statsRecorded = false;
        rt.escrowLocked = false;
        rt.lastSeenEventSeq = 0L;

        if (!paidEscrowRequired) {
            if (!rt.engine.startMatch(rt.engine.getStateVersion())) {
                return new ActionResult(false, "対局を開始できませんでした。", "START_FAILED");
            }
            rt.state = RuntimeState.PLAYING;
            rt.turnDeadlineMs = nowMs + TURN_TIMEOUT_MS;
            rt.botStepTimerTicks = 0;
            for (UUID hid : humanIds) {
                markRegistryActive(hid, installId, matchId, nowMs);
            }
            syncEngineEvents(rt);
            rt.statusBanner = "フグ人生ゲーム スタート！（無料モード）";
            rt.lastEventKind = "MATCH_START";
            rt.lastEventSummary = rt.statusBanner;
            rt.lastEventCashDelta = 0L;
            syncTableVisuals(rt, 0f);
            notifyTableUpdated(installId);
            ActionResult ok = new ActionResult(true, rt.statusBanner, "MATCH_START");
            rt.lastLockFuture = CompletableFuture.completedFuture(ok);
            return ok;
        }

        rt.pendingEscrowLock = true;
        rt.state = RuntimeState.LOCKING;
        rt.statusBanner = "参加上限コインを仮押さえ中...";
        rt.lastEventKind = "LOCKING";
        rt.lastEventSummary = rt.statusBanner;
        rt.lastEventCashDelta = 0L;
        for (UUID hid : humanIds) {
            markRegistryLocking(hid, installId, nowMs);
        }
        notifyTableUpdated(installId);

        CompletableFuture<ActionResult> resultFuture = new CompletableFuture<>();
        rt.lastLockFuture = resultFuture;

        escrow.lockGroup(matchId, humanIds, effectiveCap, nowMs)
                .whenComplete((lockRes, err) -> runOnMain(() -> {
                    ActionResult outcome = finishGroupLock(
                            rt, matchId, humanIds, effectiveCap, lockRes, err, System.currentTimeMillis());
                    resultFuture.complete(outcome);
                }));

        return new ActionResult(true, "参加コインを仮押さえ中です...", "LOCKING");
    }

    private ActionResult finishGroupLock(
            TableRuntime rt,
            UUID matchId,
            List<UUID> humanIds,
            long effectiveCap,
            LockResult lockRes,
            Throwable err,
            long nowMs) {
        rt.pendingEscrowLock = false;
        boolean tableValid = runtimesByInstall.get(rt.record.id()) == rt
                && !shuttingDown
                && rt.engine.getPhase() == Phase.LOBBY
                && matchId.equals(rt.matchId);

        boolean anyDisconnected = false;
        for (UUID hid : humanIds) {
            if (rt.disconnectedDuringLock.contains(hid)
                    || (Bukkit.getServer() != null && !isPlayerOnline(hid))) {
                anyDisconnected = true;
                break;
            }
        }

        String installId = rt.record.id();
        if (!tableValid || err != null || lockRes == null || !lockRes.ok() || anyDisconnected) {
            rt.escrowLocked = false;
            String failReason;
            if (anyDisconnected) {
                failReason = "参加者が切断したため開始を中止しました。";
            } else if (lockRes != null && lockRes.nsf()) {
                failReason = "コイン不足の参加者がいるため開始できませんでした（必要上限: "
                        + LoungeTexts.formatCoins(effectiveCap) + "）。";
            } else {
                failReason = "コインの仮押さえに失敗したため開始を中止しました。";
            }
            boolean lockHeldNeedsCancel = lockRes != null && lockRes.ok();
            boolean rollbackPending = lockHeldNeedsCancel || err != null || lockRes == null || !lockRes.rolledBackCleanly();
            if (rollbackPending) {
                enterRollbackPending(rt, matchId, humanIds, failReason, nowMs);
                if (lockHeldNeedsCancel) {
                    escrow.cancelAndReleaseGroup(matchId, nowMs)
                            .whenComplete((sr, cancelErr) -> runOnMain(() -> {
                                if ((cancelErr == null && sr != null && sr.ok())
                                        || matchId.equals(rt.earlyResolvedMatchId)
                                        || (!escrow.hasActiveEscrow(matchId) && !escrow.isMatchPendingRetry(matchId))) {
                                    completeRollbackToLobby(rt, matchId, failReason, System.currentTimeMillis());
                                }
                            }));
                } else if (matchId.equals(rt.earlyResolvedMatchId) || !escrow.isMatchPendingRetry(matchId)) {
                    completeRollbackToLobby(rt, matchId, failReason, nowMs);
                    return new ActionResult(false, failReason, "LOCK_FAILED");
                }
                return new ActionResult(false, failReason, "ROLLBACK_PENDING");
            }

            rt.state = RuntimeState.LOBBY;
            rt.matchId = null;
            for (UUID hid : humanIds) {
                if (rt.disconnectedDuringLock.contains(hid)) {
                    int sIdx = seatIndexOf(rt, hid);
                    if (sIdx >= 0) {
                        rt.engine.leaveSeat(sIdx);
                        rt.seatPlayers[sIdx] = null;
                        rt.seatNames[sIdx] = null;
                    }
                    playerToInstall.remove(hid, installId);
                    releasePlayerReservation(hid, installId);
                } else {
                    restoreRegistryLobbySeated(hid, installId, nowMs);
                }
            }
            rt.disconnectedDuringLock.clear();
            if (rt.engine.getHumanCount() == 0) {
                resetRuntimeToLobby(rt);
            } else {
                rt.statusBanner = failReason;
                rt.lastEventKind = "LOCK_FAILED";
                rt.lastEventSummary = failReason;
                rt.lastEventCashDelta = 0L;
                appendLog(rt, failReason);
            }
            syncTableVisuals(rt, 0f);
            notifyTableUpdated(installId);
            return new ActionResult(false, failReason, "LOCK_FAILED");
        }

        if (!rt.engine.startMatch(rt.engine.getStateVersion())) {
            String failReason = "開始条件を満たさなかったため仮押さえを解除しました。";
            enterRollbackPending(rt, matchId, humanIds, failReason, nowMs);
            escrow.cancelAndReleaseGroup(matchId, nowMs)
                    .whenComplete((sr, cancelErr) -> runOnMain(() -> {
                        if ((cancelErr == null && sr != null && sr.ok())
                                || matchId.equals(rt.earlyResolvedMatchId)
                                || (!escrow.hasActiveEscrow(matchId) && !escrow.isMatchPendingRetry(matchId))) {
                            completeRollbackToLobby(rt, matchId, failReason, System.currentTimeMillis());
                        }
                    }));
            return new ActionResult(false, failReason, "START_FAILED");
        }

        rt.escrowLocked = true;
        rt.state = RuntimeState.PLAYING;
        rt.turnDeadlineMs = nowMs + TURN_TIMEOUT_MS;
        rt.botStepTimerTicks = 0;
        for (UUID hid : humanIds) {
            markRegistryActive(hid, installId, matchId, nowMs);
        }
        syncEngineEvents(rt);
        rt.statusBanner = "フグ人生ゲーム スタート！（上限 ±" + LoungeTexts.formatCoins(effectiveCap) + "）";
        rt.lastEventKind = "MATCH_START";
        rt.lastEventSummary = rt.statusBanner;
        rt.lastEventCashDelta = 0L;
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(rt.record.id());
        return new ActionResult(true, rt.statusBanner, "MATCH_START");
    }

    // ---- In-Match Turn Actions ----

    /**
     * Admin recovery: unseats non-locked lobby/settled players before table removal.
     * Returns false when an escrow lock, active match, or pending settlement is in progress.
     */
    public boolean forceUnseatNonLockedPlayers(String installId) {
        if (installId == null) {
            return false;
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return true;
        }
        if (rt.pendingEscrowLock
                || rt.state == RuntimeState.LOCKING
                || rt.state == RuntimeState.ROLLBACK_PENDING
                || rt.state == RuntimeState.PLAYING
                || rt.state == RuntimeState.SETTLEMENT_PENDING) {
            return false;
        }
        resetRuntimeToLobby(rt);
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(installId);
        return true;
    }

    /**
     * Direct click on the 3D center spinner hitbox: spins immediately on the player's TURN_READY,
     * joins an open lobby seat if unseated, or requests the UI to open.
     */
    public ActionResult handleSpinnerInteract(Player player, InstallationRecord rec) {
        if (player == null || rec == null) {
            return new ActionResult(false, "無効なテーブルです。", "INVALID");
        }
        if (!validateTableAccess(player, rec)) {
            return new ActionResult(false, "テーブルの近く(8m以内・同じワールド)で操作してください。", "TABLE_RANGE");
        }
        UUID pid = player.getUniqueId();
        TableRuntime rt = runtimesByInstall.get(rec.id());
        if (rt != null && rt.state == RuntimeState.PLAYING) {
            int seatIdx = seatIndexOf(rt, pid);
            if (seatIdx >= 0 && seatIdx == rt.engine.getCurrentSeatIndex()
                    && rt.engine.getPhase() == Phase.TURN_READY) {
                return spinWheel(pid, rec.id(), rt.matchGeneration(), -1L, -1L, System.currentTimeMillis());
            }
            return new ActionResult(true, "人生ゲーム画面を開きます。", "OPEN_UI");
        }
        if (rt != null && (rt.pendingEscrowLock || rt.state == RuntimeState.LOCKING)) {
            return new ActionResult(false, "参加コインの仮押さえ処理中です。", "LOCKING");
        }
        if (rt != null && (rt.state == RuntimeState.ROLLBACK_PENDING || rt.state == RuntimeState.SETTLEMENT_PENDING)) {
            return new ActionResult(false, "精算・ロールバック処理が完了するまでお待ちください。", "SETTLEMENT_PENDING");
        }
        if (rt != null && seatIndexOf(rt, pid) >= 0 && rt.state == RuntimeState.LOBBY) {
            return new ActionResult(true, "人生ゲームロビーを開きます。", "OPEN_UI");
        }
        ActionResult joined = joinSeat(player, rec, -1);
        if (joined.ok()) {
            return new ActionResult(true, joined.messageJp(), "JOINED_OPEN_UI");
        }
        return joined;
    }

    public ActionResult spinWheel(
            UUID playerUuid,
            String installId,
            long matchGen,
            long expectedVersion,
            long expectedTurnSeq,
            long nowMs) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null || rt.state != RuntimeState.PLAYING || !matchGenerationMatches(rt, matchGen)) {
            return new ActionResult(false, "対局中ではありません。", "NOT_PLAYING");
        }
        int seatIdx = seatIndexOf(rt, playerUuid);
        if (seatIdx < 0 || seatIdx != rt.engine.getCurrentSeatIndex()) {
            return new ActionResult(false, "あなたの手番ではありません。", "NOT_YOUR_TURN");
        }
        long ver = expectedVersion >= 0L ? expectedVersion : rt.engine.getStateVersion();
        long seq = expectedTurnSeq >= 0L ? expectedTurnSeq : rt.engine.getTurnSeq();
        if (!rt.engine.spinWheel(ver, seq)) {
            return new ActionResult(false, "現在はルーレットを回せません。", "SPIN_REJECTED");
        }
        initSpinAnimation(rt, nowMs);
        syncEngineEvents(rt);
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(installId);
        return new ActionResult(true, "ルーレット回転開始！", "SPINNING");
    }

    public ActionResult chooseBranch(
            UUID playerUuid,
            String installId,
            long matchGen,
            long expectedVersion,
            long expectedTurnSeq,
            int optionIndex,
            String nextNodeId,
            long nowMs) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null || rt.state != RuntimeState.PLAYING || !matchGenerationMatches(rt, matchGen)) {
            return new ActionResult(false, "対局中ではありません。", "NOT_PLAYING");
        }
        int seatIdx = seatIndexOf(rt, playerUuid);
        if (seatIdx < 0 || seatIdx != rt.engine.getCurrentSeatIndex()) {
            return new ActionResult(false, "あなたの手番ではありません。", "NOT_YOUR_TURN");
        }
        long ver = expectedVersion >= 0L ? expectedVersion : rt.engine.getStateVersion();
        long seq = expectedTurnSeq >= 0L ? expectedTurnSeq : rt.engine.getTurnSeq();
        boolean ok = (nextNodeId != null && !nextNodeId.isBlank())
                ? rt.engine.chooseBranch(ver, seq, nextNodeId.trim())
                : rt.engine.chooseBranch(ver, seq, optionIndex);
        if (!ok) {
            return new ActionResult(false, "その分岐は選択できません。", "BRANCH_REJECTED");
        }
        rt.moveStepTimerTicks = 0;
        rt.turnDeadlineMs = nowMs + TURN_TIMEOUT_MS;
        syncEngineEvents(rt);
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(installId);
        return new ActionResult(true, "ルートを選択しました。", "BRANCH_CHOSEN");
    }

    public ActionResult chooseOption(
            UUID playerUuid,
            String installId,
            long matchGen,
            long expectedVersion,
            long expectedTurnSeq,
            int optionIndex,
            long nowMs) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null || rt.state != RuntimeState.PLAYING || !matchGenerationMatches(rt, matchGen)) {
            return new ActionResult(false, "対局中ではありません。", "NOT_PLAYING");
        }
        int seatIdx = seatIndexOf(rt, playerUuid);
        if (seatIdx < 0 || seatIdx != rt.engine.getCurrentSeatIndex()) {
            return new ActionResult(false, "あなたの手番ではありません。", "NOT_YOUR_TURN");
        }
        long ver = expectedVersion >= 0L ? expectedVersion : rt.engine.getStateVersion();
        long seq = expectedTurnSeq >= 0L ? expectedTurnSeq : rt.engine.getTurnSeq();
        if (!rt.engine.chooseOption(ver, seq, optionIndex)) {
            return new ActionResult(false, "その選択肢は選べません。", "OPTION_REJECTED");
        }
        afterEngineProgress(rt, nowMs);
        return new ActionResult(true, "選択を確定しました。", "OPTION_CHOSEN");
    }

    public ActionResult predictGoalHighLow(
            UUID playerUuid,
            String installId,
            long matchGen,
            long expectedVersion,
            long targetTurnSeq,
            boolean high,
            long nowMs) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null || rt.state != RuntimeState.PLAYING || !matchGenerationMatches(rt, matchGen)) {
            return new ActionResult(false, "対局中ではありません。", "NOT_PLAYING");
        }
        int seatIdx = seatIndexOf(rt, playerUuid);
        if (seatIdx < 0) {
            return new ActionResult(false, "着席していません。", "NOT_SEATED");
        }
        long ver = expectedVersion >= 0L ? expectedVersion : rt.engine.getStateVersion();
        HighLowGuess guess = high ? HighLowGuess.HIGH : HighLowGuess.LOW;
        if (!rt.engine.submitGoalPrediction(seatIdx, guess, ver, targetTurnSeq)) {
            return new ActionResult(false, "現在はゴール後予想を送信できません。", "PREDICT_REJECTED");
        }
        String msg = (rt.seatNames[seatIdx] == null ? "プレイヤー" : rt.seatNames[seatIdx])
                + " が次スピン予想: " + guess.displayName();
        appendLog(rt, msg);
        rt.lastEventKind = "GOAL_PREDICT";
        rt.lastEventSummary = msg;
        rt.lastEventCashDelta = 0L;
        notifyTableUpdated(installId);
        return new ActionResult(true, msg, "GOAL_PREDICT");
    }

    public ActionResult forfeitMatch(UUID playerUuid, String installId, long nowMs) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null || rt.state != RuntimeState.PLAYING) {
            return new ActionResult(false, "対局中ではありません。", "NOT_PLAYING");
        }
        int seatIdx = seatIndexOf(rt, playerUuid);
        if (seatIdx < 0) {
            return new ActionResult(false, "この卓に着席していません。", "NOT_SEATED");
        }
        if (!rt.engine.forfeitSeat(seatIdx, rt.engine.getStateVersion())) {
            return new ActionResult(false, "棄権処理を実行できませんでした。", "FORFEIT_REJECTED");
        }
        rt.reconnectDeadlines.remove(playerUuid);
        if (rt.engine.getPhase() == Phase.SETTLEMENT) {
            if (!rt.escrowLocked) {
                playerToInstall.remove(playerUuid, installId);
            }
            onReachedSettlement(rt, nowMs);
        } else {
            if (!rt.escrowLocked) {
                playerToInstall.remove(playerUuid, installId);
                releasePlayerReservation(playerUuid, installId);
            }
            rt.turnDeadlineMs = nowMs + TURN_TIMEOUT_MS;
            rt.botStepTimerTicks = 0;
            syncEngineEvents(rt);
            syncTableVisuals(rt, 0f);
            notifyTableUpdated(installId);
        }
        return new ActionResult(true, "途中棄権しました。", "FORFEIT");
    }

    public ActionResult dispatchWireAction(Player player, InstallationRecord rec, WireAction action) {
        if (player == null || rec == null || action == null) {
            return new ActionResult(false, "無効なアクションです。", "INVALID");
        }
        UUID pid = player.getUniqueId();
        String installId = rec.id();
        long nowMs = System.currentTimeMillis();
        return switch (action.actionId()) {
            case LifeGameWireCodec.ACT_JOIN_SEAT -> joinSeat(player, rec, action.intArg());
            case LifeGameWireCodec.ACT_LEAVE_SEAT -> leaveSeat(pid, installId, nowMs);
            case LifeGameWireCodec.ACT_ADD_BOT -> addBot(pid, installId, action.intArg(), nowMs);
            case LifeGameWireCodec.ACT_REMOVE_BOT -> removeBot(pid, installId, action.intArg(), nowMs);
            case LifeGameWireCodec.ACT_SET_COURSE -> setCourse(pid, installId, action.intArg(), nowMs);
            case LifeGameWireCodec.ACT_SET_RATE_TIER -> setRateTier(pid, installId, action.intArg(), nowMs);
            case LifeGameWireCodec.ACT_READY_TOGGLE -> toggleReady(pid, installId, nowMs);
            case LifeGameWireCodec.ACT_START_MATCH ->
                    startMatch(pid, installId, action.expectedStateVersion(), nowMs);
            case LifeGameWireCodec.ACT_SPIN_WHEEL -> spinWheel(
                    pid, installId, action.matchGeneration(), action.expectedStateVersion(),
                    action.expectedTurnSeq(), nowMs);
            case LifeGameWireCodec.ACT_CHOOSE_BRANCH -> chooseBranch(
                    pid, installId, action.matchGeneration(), action.expectedStateVersion(),
                    action.expectedTurnSeq(), action.intArg(), action.strArg(), nowMs);
            case LifeGameWireCodec.ACT_CHOOSE_OPTION -> chooseOption(
                    pid, installId, action.matchGeneration(), action.expectedStateVersion(),
                    action.expectedTurnSeq(), action.intArg(), nowMs);
            case LifeGameWireCodec.ACT_GOAL_PREDICT_HIGH_LOW -> predictGoalHighLow(
                    pid, installId, action.matchGeneration(), action.expectedStateVersion(),
                    action.expectedTurnSeq(), action.intArg() != 0, nowMs);
            case LifeGameWireCodec.ACT_TOGGLE_FAST_BOT -> toggleFastBotMode(pid, installId);
            case LifeGameWireCodec.ACT_FORFEIT_MATCH -> forfeitMatch(pid, installId, nowMs);
            default -> new ActionResult(false, "未対応のアクションです。", "UNSUPPORTED");
        };
    }

    // ---- Player Quit / Reconnect Lifecycle ----

    public void handlePlayerQuit(Player player) {
        if (player != null) {
            handlePlayerQuit(player.getUniqueId(), System.currentTimeMillis());
        }
    }

    public void handlePlayerQuit(UUID playerUuid, long nowMs) {
        if (playerUuid == null) {
            return;
        }
        bannerSeqByPlayer.remove(playerUuid);
        String installId = playerToInstall.get(playerUuid);
        if (installId == null) {
            return;
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            playerToInstall.remove(playerUuid);
            return;
        }
        if (rt.pendingEscrowLock || rt.state == RuntimeState.LOCKING || rt.state == RuntimeState.ROLLBACK_PENDING) {
            rt.disconnectedDuringLock.add(playerUuid);
            return;
        }
        if (rt.state == RuntimeState.LOBBY && rt.engine.getPhase() == Phase.LOBBY) {
            leaveSeat(playerUuid, installId, nowMs);
            return;
        }
        if (rt.state == RuntimeState.PLAYING) {
            int seatIdx = seatIndexOf(rt, playerUuid);
            SeatState seat = seatIdx >= 0 ? rt.engine.getSeat(seatIdx) : null;
            if (seat != null && !seat.forfeited() && !seat.finished()) {
                rt.reconnectDeadlines.put(playerUuid, nowMs + RECONNECT_GRACE_MS);
                markRegistryReconnectGrace(playerUuid, installId, nowMs);
                String msg = (rt.seatNames[seatIdx] == null ? "プレイヤー" : rt.seatNames[seatIdx])
                        + " が切断（60秒以内に再接続可能）";
                rt.statusBanner = msg;
                rt.lastEventKind = "DISCONNECT";
                rt.lastEventSummary = msg;
                rt.lastEventCashDelta = 0L;
                appendLog(rt, msg);
                notifyTableUpdated(installId);
            }
        }
    }

    public void handlePlayerJoin(Player player) {
        if (player != null) {
            refreshPlayerBalanceAsync(player.getUniqueId());
            handlePlayerJoin(player.getUniqueId(), player.getName(), System.currentTimeMillis());
        }
    }

    public void handlePlayerJoin(UUID playerUuid, String playerName, long nowMs) {
        if (playerUuid == null) {
            return;
        }
        String installId = playerToInstall.get(playerUuid);
        if (installId == null) {
            return;
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            playerToInstall.remove(playerUuid);
            return;
        }
        if (rt.reconnectDeadlines.remove(playerUuid) != null) {
            int seatIdx = seatIndexOf(rt, playerUuid);
            if (rt.state == RuntimeState.PLAYING && seatIdx >= 0) {
                SeatState seat = rt.engine.getSeat(seatIdx);
                if (seat != null && !seat.forfeited()) {
                    if (rt.matchId != null) {
                        markRegistryActive(playerUuid, installId, rt.matchId, nowMs);
                    }
                    String name = playerName != null ? playerName : rt.seatNames[seatIdx];
                    String msg = (name == null ? "プレイヤー" : name) + " が対局に復帰しました！";
                    rt.statusBanner = msg;
                    rt.lastEventKind = "RECONNECT";
                    rt.lastEventSummary = msg;
                    rt.lastEventCashDelta = 0L;
                    appendLog(rt, msg);
                    notifyTableUpdated(installId);
                }
            }
        }
    }

    // ---- Tick Loop ----

    public void tick() {
        tickAt(System.currentTimeMillis());
    }

    public void tickAt(long nowMs) {
        if (shuttingDown) {
            return;
        }
        for (TableRuntime rt : new ArrayList<>(runtimesByInstall.values())) {
            tickTable(rt, nowMs);
        }
    }

    private void tickTable(TableRuntime rt, long nowMs) {
        if (rt.state == RuntimeState.SETTLEMENT_PENDING) {
            rt.lastClockNowMs = nowMs;
            if (!rt.settlementCompleted
                    && !rt.settlementRetryInFlight
                    && rt.matchId != null
                    && nowMs >= rt.nextSettlementRetryAtMs
                    && !rt.pendingSettlementPayouts.isEmpty()
                    && escrow.hasActiveEscrow(rt.matchId)) {
                UUID matchId = rt.matchId;
                SettlementPlan plan = rt.pendingSettlementPlan;
                Map<UUID, Long> payouts = rt.pendingSettlementPayouts;
                rt.settlementRetryInFlight = true;
                try {
                    rt.lastSettleFuture = escrow.settleMultiPlayerPayouts(matchId, payouts, nowMs)
                            .whenComplete((sr, err) -> runOnMain(() -> handleSettlementOutcome(
                                    rt, matchId, plan, payouts, sr, err, System.currentTimeMillis())));
                } catch (RuntimeException ex) {
                    rt.lastSettleFuture = CompletableFuture.failedFuture(ex);
                    handleSettlementOutcome(rt, matchId, plan, payouts, null, ex, nowMs);
                }
            }
            return;
        }
        if (rt.state != RuntimeState.PLAYING) {
            return;
        }
        rt.lastClockNowMs = nowMs;
        rt.currentTick++;

        // 1. Atomic reconnect-grace expiry (handles simultaneous disconnects in one batch)
        if (!rt.reconnectDeadlines.isEmpty()) {
            List<Integer> expiredSeats = new ArrayList<>();
            List<UUID> expiredActivePlayers = new ArrayList<>();
            List<UUID> clearedGraceOnly = new ArrayList<>();
            for (Map.Entry<UUID, Long> entry : rt.reconnectDeadlines.entrySet()) {
                if (nowMs >= entry.getValue()) {
                    UUID pid = entry.getKey();
                    int seatIdx = seatIndexOf(rt, pid);
                    SeatState s = seatIdx >= 0 ? rt.engine.getSeat(seatIdx) : null;
                    if (s != null && s.human() && !s.forfeited() && !s.finished()) {
                        expiredSeats.add(seatIdx);
                        expiredActivePlayers.add(pid);
                    } else {
                        clearedGraceOnly.add(pid);
                    }
                }
            }
            for (UUID pid : clearedGraceOnly) {
                rt.reconnectDeadlines.remove(pid);
            }
            if (!expiredActivePlayers.isEmpty()) {
                for (UUID pid : expiredActivePlayers) {
                    rt.reconnectDeadlines.remove(pid);
                    if (!rt.escrowLocked) {
                        playerToInstall.remove(pid, rt.record.id());
                    }
                }
                rt.engine.forfeitSeats(expiredSeats, rt.engine.getStateVersion());
                if (rt.engine.getPhase() == Phase.SETTLEMENT) {
                    onReachedSettlement(rt, nowMs);
                    return;
                }
                if (!rt.escrowLocked) {
                    for (UUID pid : expiredActivePlayers) {
                        releasePlayerReservation(pid, rt.record.id());
                    }
                }
                rt.turnDeadlineMs = nowMs + TURN_TIMEOUT_MS;
                rt.botStepTimerTicks = 0;
                syncEngineEvents(rt);
                syncTableVisuals(rt, 0f);
                notifyTableUpdated(rt.record.id());
            }
        }

        Phase phase = rt.engine.getPhase();
        if (phase == Phase.SETTLEMENT) {
            onReachedSettlement(rt, nowMs);
            return;
        }
        if (phase == Phase.LOBBY) {
            return;
        }

        // 2. Active turn / animation progression
        if (phase == Phase.SPINNING) {
            rt.spinElapsedTicks++;
            int total = Math.max(1, rt.spinTotalTicks);
            float t = Math.min(1.0f, rt.spinElapsedTicks / (float) total);
            float eased = 1.0f - (1.0f - t) * (1.0f - t) * (1.0f - t);
            float baseYaw = Math.floorMod(rt.spinSeed, 360L);
            if (rt.visuals != null) {
                rt.visuals.updateSpinnerAngle(baseYaw + eased * 1080.0f);
                if (rt.spinElapsedTicks % 3 == 0) {
                    rt.visuals.playEventEffect("SPIN_PEG", 0.0, 0.0);
                }
            }
            if (rt.spinElapsedTicks >= total) {
                long prevSeq = rt.engine.getTurnSeq();
                rt.engine.finishSpinAnimation();
                rt.moveStepTimerTicks = 0;
                rt.turnDeadlineMs = nowMs + TURN_TIMEOUT_MS;
                afterEngineProgress(rt, nowMs);
                if (rt.engine.getTurnSeq() != prevSeq) {
                    rt.turnDeadlineMs = nowMs + TURN_TIMEOUT_MS;
                }
            }
            return;
        }

        if (phase == Phase.MOVING) {
            int stepInterval = (rt.fastBotMode && isCurrentSeatBot(rt)) ? MOVE_TICKS_FAST_BOT : MOVE_TICKS_NORMAL;
            rt.moveStepTimerTicks++;
            float hopPhase = Math.min(1.0f, rt.moveStepTimerTicks / (float) stepInterval);
            if (rt.moveStepTimerTicks < stepInterval) {
                syncTableVisuals(rt, hopPhase);
                return;
            }
            rt.moveStepTimerTicks = 0;
            int movingSeat = rt.engine.getCurrentSeatIndex();
            String beforeNode = (movingSeat >= 0 && rt.engine.getSeat(movingSeat) != null)
                    ? rt.engine.getSeat(movingSeat).nodeId() : null;
            rt.engine.moveStep();
            String afterNode = (movingSeat >= 0 && rt.engine.getSeat(movingSeat) != null)
                    ? rt.engine.getSeat(movingSeat).nodeId() : null;
            if (rt.visuals != null && afterNode != null && !afterNode.equals(beforeNode)) {
                BoardSpace landed = rt.engine.getGraph().space(afterNode);
                if (landed != null) {
                    rt.visuals.playEventEffect("MOVE_HOP", landed.lx(), landed.lz());
                }
            }
            afterEngineProgress(rt, nowMs);
            return;
        }

        // Decision phases: TURN_READY / BRANCH_CHOICE / CAREER_CHOICE / OPTION_CHOICE / PARTY_MINIGAME
        SeatState currentSeat = rt.engine.getCurrentSeatIndex() >= 0
                ? rt.engine.getSeat(rt.engine.getCurrentSeatIndex()) : null;
        if (currentSeat == null) {
            return;
        }
        if (currentSeat.bot() || currentSeat.forfeited()) {
            int delay = rt.fastBotMode ? BOT_TICKS_FAST_BOT : BOT_TICKS_NORMAL;
            rt.botStepTimerTicks++;
            if (rt.botStepTimerTicks < delay) {
                return;
            }
            rt.botStepTimerTicks = 0;
            Phase before = rt.engine.getPhase();
            long prevTurnSeq = rt.engine.getTurnSeq();
            if (rt.engine.stepAutoOnce()) {
                if (before == Phase.TURN_READY && rt.engine.getPhase() == Phase.SPINNING) {
                    initSpinAnimation(rt, nowMs);
                }
                if (rt.engine.getTurnSeq() != prevTurnSeq) {
                    rt.turnDeadlineMs = nowMs + TURN_TIMEOUT_MS;
                }
                afterEngineProgress(rt, nowMs);
            }
            return;
        }

        // Human turn timeout (25s)
        if (nowMs >= rt.turnDeadlineMs) {
            rt.engine.handleTurnTimeout(rt.engine.getTurnSeq());
            rt.turnDeadlineMs = nowMs + TURN_TIMEOUT_MS;
            rt.botStepTimerTicks = 0;
            afterEngineProgress(rt, nowMs);
        }
    }

    private void afterEngineProgress(TableRuntime rt, long nowMs) {
        syncEngineEvents(rt);
        if (rt.engine.getPhase() == Phase.SETTLEMENT) {
            onReachedSettlement(rt, nowMs);
            return;
        }
        if (rt.engine.getPhase() == Phase.TURN_READY) {
            rt.botStepTimerTicks = 0;
            rt.turnDeadlineMs = nowMs + TURN_TIMEOUT_MS;
        }
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(rt.record.id());
    }

    private void initSpinAnimation(TableRuntime rt, long nowMs) {
        rt.spinStartTick = (int) rt.currentTick;
        rt.spinElapsedTicks = 0;
        rt.spinTotalTicks = (rt.fastBotMode && isCurrentSeatBot(rt)) ? SPIN_TICKS_FAST_BOT : SPIN_TICKS_NORMAL;
        rt.spinSeed = rng.nextLong();
        rt.turnDeadlineMs = nowMs + TURN_TIMEOUT_MS;
    }

    // ---- Rollback & Settlement ----

    private void enterRollbackPending(
            TableRuntime rt, UUID matchId, List<UUID> humanIds, String reason, long nowMs) {
        String installId = rt.record.id();
        rt.state = RuntimeState.ROLLBACK_PENDING;
        rt.pendingRollbackMatchId = matchId;
        rt.escrowLocked = false;
        for (UUID hid : humanIds) {
            markRegistrySettlementPending(hid, installId, nowMs);
        }
        rt.statusBanner = reason + "（ロールバック完了待機中）";
        rt.lastEventKind = "ROLLBACK_PENDING";
        rt.lastEventSummary = rt.statusBanner;
        rt.lastEventCashDelta = 0L;
        appendLog(rt, rt.statusBanner);
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(installId);
    }

    private void completeRollbackToLobby(TableRuntime rt, UUID matchId, String reason, long nowMs) {
        if (shuttingDown || rt == null) {
            return;
        }
        String installId = rt.record.id();
        if (runtimesByInstall.get(installId) != rt
                || rt.state != RuntimeState.ROLLBACK_PENDING
                || !Objects.equals(matchId, rt.pendingRollbackMatchId)) {
            return;
        }
        LoungeParticipationRegistry reg = participationRegistry;
        for (int i = 0; i < LifeGameEngine.MAX_SEATS; i++) {
            UUID pid = rt.seatPlayers[i];
            if (pid == null) {continue;}
            boolean disconnected = rt.disconnectedDuringLock.contains(pid)
                    || (Bukkit.getServer() != null && !isPlayerOnline(pid));
            if (disconnected) {
                rt.engine.leaveSeat(i);
                rt.seatPlayers[i] = null;
                rt.seatNames[i] = null;
                playerToInstall.remove(pid, installId);
                releasePlayerReservation(pid, installId);
            } else {
                rt.engine.setReady(i, false);
                if (reg != null) {
                    releasePlayerReservation(pid, installId);
                    if (reg.tryReserveLobbySeat(pid, GameKind.LIFE_GAME, installId, nowMs).isEmpty()) {
                        rt.engine.leaveSeat(i);
                        rt.seatPlayers[i] = null;
                        rt.seatNames[i] = null;
                        playerToInstall.remove(pid, installId);
                    }
                }
            }
        }
        rt.disconnectedDuringLock.clear();
        rt.earlyResolvedMatchId = null;
        rt.pendingRollbackMatchId = null;
        rt.matchId = null;
        rt.escrowLocked = false;
        if (rt.engine.getHumanCount() == 0) {
            resetRuntimeToLobby(rt);
        } else {
            rt.state = RuntimeState.LOBBY;
            rt.statusBanner = "ロールバック完了・ロビーに戻りました（再度準備確認が必要）";
            rt.lastEventKind = "ROLLBACK_COMPLETED";
            rt.lastEventSummary = rt.statusBanner;
            rt.lastEventCashDelta = 0L;
            appendLog(rt, rt.statusBanner);
        }
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(installId);
    }

    private void onEscrowMatchResolved(UUID matchId) {
        if (matchId == null || shuttingDown) {
            return;
        }
        runOnMain(() -> handleEscrowMatchResolvedOnMain(matchId, System.currentTimeMillis()));
    }

    private void handleEscrowMatchResolvedOnMain(UUID matchId, long nowMs) {
        if (shuttingDown || matchId == null) {
            return;
        }
        for (TableRuntime rt : new ArrayList<>(runtimesByInstall.values())) {
            if (rt.state == RuntimeState.SETTLEMENT_PENDING && matchId.equals(rt.matchId)) {
                completeSettlement(
                        rt,
                        rt.pendingSettlementPlan,
                        rt.pendingSettlementPayouts,
                        new SettleResult(true, false),
                        null,
                        nowMs);
                return;
            }
            if (rt.state == RuntimeState.ROLLBACK_PENDING && matchId.equals(rt.pendingRollbackMatchId)) {
                completeRollbackToLobby(rt, matchId, rt.statusBanner, nowMs);
                return;
            }
            if ((matchId.equals(rt.matchId) || matchId.equals(rt.pendingRollbackMatchId))
                    && rt.state != RuntimeState.SETTLED) {
                rt.earlyResolvedMatchId = matchId;
                return;
            }
        }
    }

    private void onReachedSettlement(TableRuntime rt, long nowMs) {
        if (rt.settlementSubmitted) {
            return;
        }
        rt.settlementSubmitted = true;
        rt.lastClockNowMs = nowMs;
        syncEngineEvents(rt);

        SettlementPlan plan = rt.engine.getSettlementPlan().orElse(null);
        rt.settledCoinDeltas.clear();
        Map<UUID, Long> payoutsMinor = new LinkedHashMap<>();
        if (plan != null) {
            for (ParticipantResult res : plan.results()) {
                rt.settledCoinDeltas.put(res.seatIndex(), res.netMinor());
                UUID pid = res.seatIndex() >= 0 && res.seatIndex() < LifeGameEngine.MAX_SEATS
                        ? rt.seatPlayers[res.seatIndex()] : null;
                if (res.human() && pid != null) {
                    payoutsMinor.put(pid, res.payoutMinor());
                }
            }
        }

        if (rt.visuals != null) {
            BoardSpace goal = rt.engine.getGraph().goalSpace();
            rt.visuals.playEventEffect("SETTLEMENT", goal != null ? goal.lx() : 0.0, goal != null ? goal.lz() : 0.0);
        }

        if (rt.escrowLocked && rt.engine.getEffectiveCapMinor() > 0L && !payoutsMinor.isEmpty()) {
            String installId = rt.record.id();
            UUID matchId = rt.matchId;
            rt.state = RuntimeState.SETTLEMENT_PENDING;
            rt.settlementCompleted = false;
            rt.pendingSettlementPlan = plan;
            rt.pendingSettlementPayouts = Map.copyOf(payoutsMinor);
            rt.pendingSettlementSummary = buildSettlementSummary(rt, plan);
            rt.settlementRetryAttempts = 0;
            rt.nextSettlementRetryAtMs = Long.MAX_VALUE;
            rt.settlementRetryInFlight = true;
            for (int i = 0; i < LifeGameEngine.MAX_SEATS; i++) {
                UUID pid = rt.seatPlayers[i];
                if (pid != null) {
                    markRegistrySettlementPending(pid, installId, nowMs);
                }
            }
            rt.statusBanner = "決算確定・Fugu Coin を精算中...";
            rt.lastEventKind = "SETTLEMENT_PENDING";
            rt.lastEventSummary = rt.statusBanner;
            rt.lastEventCashDelta = 0L;
            syncTableVisuals(rt, 0f);
            notifyTableUpdated(installId);

            try {
                rt.lastSettleFuture = escrow.settleMultiPlayerPayouts(matchId, payoutsMinor, nowMs)
                        .whenComplete((sr, err) -> runOnMain(() -> handleSettlementOutcome(
                                rt, matchId, plan, payoutsMinor, sr, err, System.currentTimeMillis())));
            } catch (RuntimeException ex) {
                rt.lastSettleFuture = CompletableFuture.failedFuture(ex);
                handleSettlementOutcome(rt, matchId, plan, payoutsMinor, null, ex, nowMs);
            }
            return;
        }

        completeSettlement(rt, plan, payoutsMinor, new SettleResult(true, false), null, nowMs);
    }

    private void handleSettlementOutcome(
            TableRuntime rt,
            UUID matchId,
            SettlementPlan plan,
            Map<UUID, Long> payoutsMinor,
            SettleResult settleResult,
            Throwable err,
            long nowMs) {
        if (shuttingDown || runtimesByInstall.get(rt.record.id()) != rt || !Objects.equals(matchId, rt.matchId)) {
            return;
        }
        rt.settlementRetryInFlight = false;
        if (rt.settlementCompleted || rt.state == RuntimeState.SETTLED) {
            return;
        }
        if (err != null || settleResult == null || !settleResult.ok()) {
            if (matchId.equals(rt.earlyResolvedMatchId)
                    || (!escrow.hasActiveEscrow(matchId) && !escrow.isMatchPendingRetry(matchId))) {
                completeSettlement(rt, plan, payoutsMinor, new SettleResult(true, false), null, nowMs);
                return;
            }
            String installId = rt.record.id();
            rt.settlementCompleted = false;
            rt.state = RuntimeState.SETTLEMENT_PENDING;
            rt.settlementRetryAttempts = Math.min(4, rt.settlementRetryAttempts + 1);
            long backoffMs = Math.min(15_000L, 1_000L << rt.settlementRetryAttempts);
            long retryBaseMs = (rt.lastClockNowMs > 0L && Math.abs(nowMs - rt.lastClockNowMs) > 60_000L)
                    ? rt.lastClockNowMs : nowMs;
            rt.nextSettlementRetryAtMs = retryBaseMs + backoffMs;
            for (int i = 0; i < LifeGameEngine.MAX_SEATS; i++) {
                UUID pid = rt.seatPlayers[i];
                if (pid != null) {
                    markRegistrySettlementPending(pid, installId, nowMs);
                }
            }
            rt.statusBanner = "決算確定・Fugu Coin 精算のリトライ待機中...";
            rt.lastEventKind = "SETTLEMENT_PENDING";
            rt.lastEventSummary = rt.statusBanner;
            rt.lastEventCashDelta = 0L;
            syncTableVisuals(rt, 0f);
            notifyTableUpdated(installId);
            if (plugin != null) {
                plugin.getLogger().warning("LifeGame escrow settle queued retry for match " + matchId);
            }
            return;
        }
        completeSettlement(rt, plan, payoutsMinor, settleResult, null, nowMs);
    }

    private void completeSettlement(
            TableRuntime rt,
            SettlementPlan plan,
            Map<UUID, Long> payoutsMinor,
            SettleResult settleResult,
            Throwable err,
            long nowMs) {
        if (rt.settlementCompleted) {
            return;
        }
        rt.settlementCompleted = true;
        rt.state = RuntimeState.SETTLED;
        rt.earlyResolvedMatchId = null;
        String resolvedSummary = (rt.pendingSettlementSummary != null && !rt.pendingSettlementSummary.isBlank())
                ? rt.pendingSettlementSummary : buildSettlementSummary(rt, plan);
        rt.pendingSettlementPlan = null;
        rt.pendingSettlementPayouts = Map.of();
        rt.pendingSettlementSummary = "";
        rt.nextSettlementRetryAtMs = 0L;
        rt.settlementRetryAttempts = 0;
        rt.settlementRetryInFlight = false;
        recordFinalStatsOnce(rt, plan);
        for (int i = 0; i < LifeGameEngine.MAX_SEATS; i++) {
            UUID pid = rt.seatPlayers[i];
            if (pid != null) {
                playerToInstall.remove(pid, rt.record.id());
                releasePlayerReservation(pid, rt.record.id());
            }
        }
        rt.reconnectDeadlines.clear();
        rt.statusBanner = resolvedSummary;
        rt.lastEventKind = "SETTLEMENT";
        rt.lastEventSummary = rt.statusBanner;
        rt.lastEventCashDelta = 0L;
        appendLog(rt, rt.statusBanner);
        syncTableVisuals(rt, 0f);
        notifyTableUpdated(rt.record.id());
    }

    private void recordFinalStatsOnce(TableRuntime rt, SettlementPlan plan) {
        if (rt.statsRecorded) {
            return;
        }
        rt.statsRecorded = true;
        long bestNonForfeitedAsset = Long.MIN_VALUE;
        for (SeatState s : rt.engine.getOccupiedSeats()) {
            if (!s.forfeited()) {
                long asset = s.currentFinalAsset();
                if (asset > bestNonForfeitedAsset) {
                    bestNonForfeitedAsset = asset;
                }
            }
        }
        for (int i = 0; i < LifeGameEngine.MAX_SEATS; i++) {
            UUID pid = rt.seatPlayers[i];
            SeatState s = rt.engine.getSeat(i);
            if (pid == null || s == null || !s.human()) {
                continue;
            }
            ParticipantResult pr = plan != null ? plan.resultFor(i) : null;
            long netWorth = pr != null ? pr.finalAsset() : s.currentFinalAsset();
            long deltaMinor = rt.escrowLocked && pr != null ? pr.netMinor() : 0L;
            boolean won = !s.forfeited() && bestNonForfeitedAsset != Long.MIN_VALUE
                    && netWorth == bestNonForfeitedAsset;
            String name = rt.seatNames[i] != null ? rt.seatNames[i] : s.displayName();
            statsRecorder.recordResult(pid, name, won, netWorth, deltaMinor);
        }
    }

    private static String buildSettlementSummary(TableRuntime rt, SettlementPlan plan) {
        SeatState winner = null;
        long best = Long.MIN_VALUE;
        for (SeatState s : rt.engine.getOccupiedSeats()) {
            if (s.forfeited()) {
                continue;
            }
            long asset = s.currentFinalAsset();
            if (asset > best) {
                best = asset;
                winner = s;
            }
        }
        if (winner == null) {
            return "対局終了（全員棄権）";
        }
        return "決着！ 1位: " + winner.displayName() + " ($ " + String.format(java.util.Locale.US, "%,d", best) + ")";
    }

    // ---- Shutdown Contract (B-228a §2.4 & B-235 §3.1) ----

    /**
     * Shuts down table runtimes and despawns all visuals safely.
     *
     * <p>CRITICAL: Never calls {@code cancelAndReleaseGroup} on decided / settled /
     * settlement-pending matches or active confirmed matches. Active escrow matches preserve
     * durable recovery state across restart; only unconfirmed lobby seats are released.</p>
     */
    public void shutdown() {
        shuttingDown = true;
        escrow.removeMatchResolvedListener(escrowResolvedListener);
        for (TableRuntime rt : new ArrayList<>(runtimesByInstall.values())) {
            boolean settledOrDecided = rt.state == RuntimeState.SETTLEMENT_PENDING
                    || rt.state == RuntimeState.ROLLBACK_PENDING
                    || rt.state == RuntimeState.LOCKING
                    || rt.pendingEscrowLock
                    || rt.state == RuntimeState.SETTLED
                    || rt.settlementSubmitted
                    || rt.engine.getPhase() == Phase.SETTLEMENT;
            if (!settledOrDecided && rt.state == RuntimeState.LOBBY && !rt.pendingEscrowLock) {
                for (UUID pid : rt.seatPlayers) {
                    if (pid != null) {
                        releaseLobbyReservationOnly(pid, rt.record.id());
                    }
                }
            }
        }
        for (LifeGameTableVisuals vis : visualsByInstall.values()) {
            vis.despawn();
        }
        visualsByInstall.clear();
        runtimesByInstall.clear();
        playerToInstall.clear();
        bannerSeqByPlayer.clear();
    }

    private void abortRemovedTable(TableRuntime rt) {
        boolean settledOrDecided = rt.state == RuntimeState.SETTLEMENT_PENDING
                || rt.state == RuntimeState.ROLLBACK_PENDING
                || rt.state == RuntimeState.LOCKING
                || rt.pendingEscrowLock
                || rt.state == RuntimeState.SETTLED
                || rt.settlementSubmitted
                || rt.engine.getPhase() == Phase.SETTLEMENT;
        if (settledOrDecided) {
            return;
        }
        if (rt.state == RuntimeState.LOBBY && !rt.pendingEscrowLock) {
            for (UUID pid : rt.seatPlayers) {
                if (pid != null) {
                    playerToInstall.remove(pid, rt.record.id());
                    releaseLobbyReservationOnly(pid, rt.record.id());
                }
            }
            return;
        }
        if (rt.escrowLocked && rt.matchId != null) {
            escrow.cancelAndReleaseGroup(rt.matchId, System.currentTimeMillis());
        }
        for (UUID pid : rt.seatPlayers) {
            if (pid != null) {
                playerToInstall.remove(pid, rt.record.id());
                releasePlayerReservation(pid, rt.record.id());
            }
        }
    }

    // ---- Snapshot Building (FLL1 v1) ----

    public WireSnapshot buildSnapshotForViewer(
            InstallationRecord rec,
            UUID viewerUuid,
            String overrideBanner,
            String overrideEventKind,
            boolean includeNodes,
            long nowMs) {
        Objects.requireNonNull(rec, "rec");
        TableRuntime rt = runtimesByInstall.get(rec.id());
        if (rt == null) {
            LifeGameEngine idleEngine = new LifeGameEngine(
                    CourseType.SHORT_36, RateTier.FREE, engineRandomFactory.get());
            rt = new TableRuntime(rec, idleEngine, visualsByInstall.get(rec.id()));
        }

        LifeGameEngine engine = rt.engine;
        Phase phase = engine.getPhase();
        int viewerSeat = viewerUuid == null ? -1 : seatIndexOf(rt, viewerUuid);
        SeatState viewerState = viewerSeat >= 0 ? engine.getSeat(viewerSeat) : null;
        boolean viewerInConfirmedMatch = viewerSeat >= 0
                && (rt.pendingEscrowLock
                        || rt.state == RuntimeState.ROLLBACK_PENDING
                        || rt.state == RuntimeState.SETTLEMENT_PENDING
                        || (phase != Phase.LOBBY && phase != Phase.SETTLEMENT
                                && viewerState != null && !viewerState.forfeited()));

        int turnSecondsRemaining = 0;
        if (phase != Phase.LOBBY && phase != Phase.SETTLEMENT) {
            int cur = engine.getCurrentSeatIndex();
            SeatState curSeat = cur >= 0 ? engine.getSeat(cur) : null;
            if (curSeat != null && curSeat.human()) {
                turnSecondsRemaining = (int) Math.max(0L, (rt.turnDeadlineMs - nowMs + 999L) / 1000L);
            }
        }

        boolean canStart = phase == Phase.LOBBY
                && !rt.pendingEscrowLock
                && viewerSeat >= 0
                && engine.getOccupiedCount() >= 2
                && engine.getHumanCount() >= 1
                && allHumansReady(engine);
        boolean canSpin = phase == Phase.TURN_READY
                && viewerSeat >= 0
                && viewerSeat == engine.getCurrentSeatIndex();
        boolean canPredict = viewerSeat >= 0
                && phase != Phase.LOBBY
                && phase != Phase.SETTLEMENT
                && viewerState != null
                && viewerState.finished()
                && !viewerState.forfeited()
                && engine.getPrediction(viewerSeat).isEmpty();

        String banner = (overrideBanner != null && !overrideBanner.isEmpty())
                ? overrideBanner : rt.statusBanner;
        int bannerSeq = viewerUuid == null ? 0 : bannerSeqByPlayer
                .computeIfAbsent(viewerUuid, ignored -> new AtomicInteger(0))
                .incrementAndGet();
        String eventKind = (overrideEventKind != null && !overrideEventKind.isEmpty())
                ? overrideEventKind : rt.lastEventKind;

        List<NodeView> nodeViews = List.of();
        if (includeNodes) {
            List<BoardSpace> spaces = engine.getGraph().spaces();
            List<NodeView> out = new ArrayList<>(spaces.size());
            for (BoardSpace sp : spaces) {
                out.add(new NodeView(
                        sp.id(),
                        (float) sp.u(),
                        (float) sp.v(),
                        sp.kind().name(),
                        sp.label(),
                        sp.tooltip(),
                        sp.nextIds()));
            }
            nodeViews = List.copyOf(out);
        }

        SettlementPlan estimatePlan = null;
        if (phase != Phase.LOBBY) {
            estimatePlan = engine.getSettlementPlan().orElseGet(() ->
                    LifeGameSettlementMath.plan(
                            LifeGameSettlementMath.fromSeats(engine.getOccupiedSeats()),
                            engine.getRateTier()));
        }

        List<SeatView> seatViews = new ArrayList<>(LifeGameEngine.MAX_SEATS);
        for (int i = 0; i < LifeGameEngine.MAX_SEATS; i++) {
            SeatState s = engine.getSeat(i);
            if (s == null) {
                seatViews.add(new SeatView(
                        i,
                        false,
                        false,
                        false,
                        "",
                        "",
                        LifeGameTableVisuals.colorKeyOf(CarColor.values()[i]),
                        false,
                        false,
                        false,
                        false,
                        0,
                        engine.getGraph().startId(),
                        0L,
                        0,
                        JobType.FREETER.name(),
                        JobType.FREETER.displayName(),
                        "見習い",
                        false,
                        0,
                        List.of(),
                        1,
                        0L,
                        0L,
                        0L,
                        0L,
                        false,
                        false));
                continue;
            }
            UUID pid = rt.seatPlayers[i];
            boolean connected = s.bot() || (pid != null && !rt.reconnectDeadlines.containsKey(pid));
            List<String> petNames = new ArrayList<>(s.pets().size());
            for (PetType pet : s.pets()) {
                petNames.add(pet.displayName());
            }
            ParticipantResult pr = estimatePlan != null ? estimatePlan.resultFor(i) : null;
            long estDelta = (s.human() && pr != null && !engine.isEffectiveFree()) ? pr.netMinor() : 0L;
            long settledDelta = rt.settledCoinDeltas.getOrDefault(i, 0L);
            Optional<GoalPrediction> pred = engine.getPrediction(i);
            long assetsVal = s.propertyAppraisal() + s.relicAppraisal();
            seatViews.add(new SeatView(
                    i,
                    true,
                    s.human(),
                    s.bot(),
                    s.botPersonality() == null ? "" : s.botPersonality().name(),
                    s.displayName(),
                    LifeGameTableVisuals.colorKeyOf(s.carColor()),
                    s.ready(),
                    connected,
                    s.forfeited(),
                    s.finished(),
                    s.goalRank(),
                    s.nodeId(),
                    s.cash(),
                    s.promissoryNotes(),
                    s.job().name(),
                    s.job().displayName(),
                    s.jobRank().displayName(),
                    s.hasPartner(),
                    s.childCount(),
                    petNames,
                    s.totalPins(),
                    assetsVal,
                    s.currentFinalAsset(),
                    estDelta,
                    settledDelta,
                    pred.isPresent(),
                    pred.map(p -> p.guess() == HighLowGuess.HIGH).orElse(false)));
        }

        List<OptionView> optionViews = buildOptionViews(engine);
        List<String> logs = List.copyOf(rt.recentLogs);
        List<String> movedPath = rt.lastMovedPath.size() > LifeGameWireCodec.MAX_MOVED_PATH
                ? rt.lastMovedPath.subList(
                        rt.lastMovedPath.size() - LifeGameWireCodec.MAX_MOVED_PATH, rt.lastMovedPath.size())
                : List.copyOf(rt.lastMovedPath);

        return new WireSnapshot(
                true,
                rec.id(),
                "3D フグ人生ゲーム",
                rec.feltTheme().key(),
                viewerUuid != null && viewerUuid.equals(rec.owner()),
                engine.getCourse().name(),
                engine.getRateTier().ordinal(),
                engine.getEffectiveCapMinor(),
                engine.isEffectiveFree(),
                phase.name(),
                rt.matchGeneration,
                engine.getStateVersion(),
                engine.getTurnSeq(),
                engine.getCurrentSeatIndex(),
                viewerSeat,
                viewerInConfirmedMatch,
                engine.getRevealedRoll(),
                rt.spinElapsedTicks,
                rt.spinTotalTicks,
                rt.spinSeed,
                turnSecondsRemaining,
                rt.fastBotMode,
                canStart,
                canSpin,
                canPredict,
                engine.nextPredictionTargetTurnSeq(),
                viewerUuid == null ? 0L : cachedBalanceMinor.getOrDefault(viewerUuid, 0L),
                banner,
                bannerSeq,
                eventKind,
                rt.lastEventSummary,
                rt.lastEventCashDelta,
                engine.getCourse() == CourseType.LONG_68 ? 2 : 1,
                includeNodes,
                nodeViews,
                seatViews,
                optionViews,
                logs,
                movedPath);
    }

    private static List<OptionView> buildOptionViews(LifeGameEngine engine) {
        List<OptionDef> raw = engine.getCurrentOptions();
        if (raw.isEmpty()) {
            return List.of();
        }
        BoardSpace space = engine.getCurrentSpace();
        Phase phase = engine.getPhase();
        List<OptionView> out = new ArrayList<>(raw.size());
        for (OptionDef opt : raw) {
            String title = opt.label();
            String subtitle = space != null ? space.tooltip() : "";
            long costOrReward = 0L;
            if (phase == Phase.CAREER_CHOICE) {
                try {
                    JobType job = JobType.valueOf(opt.id());
                    title = job.displayName();
                    subtitle = job.abilityDescription();
                } catch (IllegalArgumentException ignored) {
                }
            } else if (space != null && space.kind() == SpaceKind.PROPERTY_RELIC && "buy".equals(opt.id())) {
                costOrReward = -space.optionPrice();
                subtitle = "購入 $" + String.format(java.util.Locale.US, "%,d", space.optionPrice())
                        + " / 決算査定 $" + String.format(java.util.Locale.US, "%,d", space.optionValue());
            }
            out.add(new OptionView(opt.index(), opt.id(), title, subtitle, costOrReward, true));
        }
        return List.copyOf(out);
    }

    // ---- Internal Helpers ----

    private TableRuntime getOrCreateRuntime(InstallationRecord rec) {
        TableRuntime rt = runtimesByInstall.get(rec.id());
        if (rt == null) {
            LifeGameEngine engine = new LifeGameEngine(
                    CourseType.SHORT_36, RateTier.FREE, engineRandomFactory.get());
            rt = new TableRuntime(rec, engine, visualsByInstall.get(rec.id()));
            runtimesByInstall.put(rec.id(), rt);
        } else {
            rt.record = rec;
        }
        return rt;
    }

    private void resetRuntimeToLobby(TableRuntime rt) {
        for (int i = 0; i < LifeGameEngine.MAX_SEATS; i++) {
            UUID pid = rt.seatPlayers[i];
            if (pid != null) {
                playerToInstall.remove(pid, rt.record.id());
                releasePlayerReservation(pid, rt.record.id());
            }
            rt.seatPlayers[i] = null;
            rt.seatNames[i] = null;
        }
        rt.engine = new LifeGameEngine(CourseType.SHORT_36, RateTier.FREE, engineRandomFactory.get());
        rt.matchId = null;
        rt.earlyResolvedMatchId = null;
        rt.pendingRollbackMatchId = null;
        rt.pendingSettlementPlan = null;
        rt.pendingSettlementPayouts = Map.of();
        rt.pendingSettlementSummary = "";
        rt.nextSettlementRetryAtMs = 0L;
        rt.settlementRetryAttempts = 0;
        rt.settlementRetryInFlight = false;
        rt.lastClockNowMs = 0L;
        rt.state = RuntimeState.LOBBY;
        rt.reconnectDeadlines.clear();
        rt.disconnectedDuringLock.clear();
        rt.settledCoinDeltas.clear();
        rt.recentLogs.clear();
        rt.lastMovedPath = List.of();
        rt.pendingEscrowLock = false;
        rt.escrowLocked = false;
        rt.settlementSubmitted = false;
        rt.settlementCompleted = false;
        rt.statsRecorded = false;
        rt.lastSeenEventSeq = 0L;
        rt.spinElapsedTicks = 0;
        rt.spinTotalTicks = 0;
        rt.moveStepTimerTicks = 0;
        rt.botStepTimerTicks = 0;
        rt.statusBanner = "ロビー待機中";
        rt.lastEventKind = "";
        rt.lastEventSummary = "";
        rt.lastEventCashDelta = 0L;
    }

    private void syncEngineEvents(TableRuntime rt) {
        List<EventSnapshot> events = rt.engine.drainEvents();
        if (!events.isEmpty()) {
            for (EventSnapshot ev : events) {
                if (ev.sequence() > rt.lastSeenEventSeq) {
                    rt.lastSeenEventSeq = ev.sequence();
                    appendLog(rt, ev.message());
                    rt.lastEventSummary = ev.message();
                    rt.lastEventCashDelta = ev.cashDelta();
                    rt.statusBanner = ev.message();
                    rt.lastEventKind = ev.phaseAfter().name();
                    if (rt.visuals != null && ev.spaceId() != null) {
                        BoardSpace sp = rt.engine.getGraph().space(ev.spaceId());
                        if (sp != null) {
                            String fx = ev.cashDelta() > 0L ? "INCOME"
                                    : (ev.cashDelta() < 0L ? "EXPENSE" : "DEFAULT");
                            rt.visuals.playEventEffect(fx, sp.lx(), sp.lz());
                        }
                    }
                }
            }
        }
        List<String> path = rt.engine.getLastMovedPath();
        if (path != null) {
            rt.lastMovedPath = path;
        }
    }

    private void syncTableVisuals(TableRuntime rt, float hopPhase01) {
        if (rt.visuals == null) {
            return;
        }
        rt.visuals.updateStatusBoard(statusComponent(rt));
        Phase phase = rt.engine.getPhase();
        if (phase == Phase.LOBBY) {
            rt.visuals.updateCars(List.of(), -1, 0f);
            return;
        }
        List<SeatState> occupied = rt.engine.getOccupiedSeats();
        List<CarVisualState> cars = new ArrayList<>(occupied.size());
        int activeSeat = rt.engine.getCurrentSeatIndex();
        Map<String, Integer> sameNodeCount = new HashMap<>();
        for (SeatState s : occupied) {
            BoardSpace sp = rt.engine.getGraph().space(s.nodeId());
            if (sp == null) {
                continue;
            }
            int stackIdx = sameNodeCount.merge(s.nodeId(), 1, Integer::sum) - 1;
            double offsetAngle = stackIdx * (Math.PI / 3.0);
            double offsetR = stackIdx == 0 ? 0.0 : 0.045;
            double lx = sp.lx() + Math.cos(offsetAngle) * offsetR;
            double lz = sp.lz() + Math.sin(offsetAngle) * offsetR;
            float yaw = 0f;
            if (!sp.nextIds().isEmpty()) {
                BoardSpace next = rt.engine.getGraph().space(sp.nextIds().get(0));
                if (next != null) {
                    yaw = (float) Math.toDegrees(Math.atan2(-(next.lx() - sp.lx()), next.lz() - sp.lz()));
                }
            }
            cars.add(new CarVisualState(
                    s.seatIndex(),
                    s.carColor(),
                    s.totalPins(),
                    lx,
                    lz,
                    yaw,
                    s.finished(),
                    s.forfeited()));
        }
        int arrowSeat = (phase == Phase.SETTLEMENT) ? -1 : activeSeat;
        rt.visuals.updateCars(cars, arrowSeat, hopPhase01);
    }

    private void appendLog(TableRuntime rt, String line) {
        if (line == null || line.isBlank()) {
            return;
        }
        while (rt.recentLogs.size() >= LifeGameWireCodec.MAX_LOGS) {
            rt.recentLogs.pollFirst();
        }
        rt.recentLogs.addLast(line);
    }

    private static int firstEmptySeat(LifeGameEngine engine) {
        for (int i = 0; i < LifeGameEngine.MAX_SEATS; i++) {
            if (engine.getSeat(i) == null) {
                return i;
            }
        }
        return -1;
    }

    private static int seatIndexOf(TableRuntime rt, UUID playerUuid) {
        if (rt == null || playerUuid == null) {
            return -1;
        }
        for (int i = 0; i < LifeGameEngine.MAX_SEATS; i++) {
            if (playerUuid.equals(rt.seatPlayers[i])) {
                return i;
            }
        }
        return -1;
    }

    private static List<UUID> collectHumanPlayerIds(TableRuntime rt) {
        List<UUID> out = new ArrayList<>();
        for (int i = 0; i < LifeGameEngine.MAX_SEATS; i++) {
            SeatState s = rt.engine.getSeat(i);
            if (s != null && s.human() && rt.seatPlayers[i] != null) {
                out.add(rt.seatPlayers[i]);
            }
        }
        return out;
    }

    private static boolean allHumansReady(LifeGameEngine engine) {
        for (SeatState s : engine.getOccupiedSeats()) {
            if (s.human() && !s.ready()) {
                return false;
            }
        }
        return true;
    }

    private boolean canConfigureLobby(TableRuntime rt, UUID actorUuid) {
        if (actorUuid == null) {
            return false;
        }
        return seatIndexOf(rt, actorUuid) >= 0 || actorUuid.equals(rt.record.owner());
    }

    private static boolean matchGenerationMatches(TableRuntime rt, long matchGen) {
        return matchGen < 0L || matchGen == rt.matchGeneration;
    }

    private static boolean isCurrentSeatBot(TableRuntime rt) {
        int idx = rt.engine.getCurrentSeatIndex();
        SeatState s = idx >= 0 ? rt.engine.getSeat(idx) : null;
        return s != null && s.bot();
    }

    private void markRegistryLocking(UUID pid, String installId, long nowMs) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || pid == null || installId == null) {
            return;
        }
        reg.reservationOf(pid)
                .filter(res -> res.gameKind() == GameKind.LIFE_GAME && installId.equals(res.installId()))
                .ifPresent(res -> reg.transition(pid, res.generation(), State.LOCKING_HOLD, nowMs));
    }

    private void markRegistryActive(UUID pid, String installId, UUID matchId, long nowMs) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || pid == null || installId == null || matchId == null) {
            return;
        }
        reg.reservationOf(pid)
                .filter(res -> res.gameKind() == GameKind.LIFE_GAME && installId.equals(res.installId()))
                .ifPresent(res -> {
                    if (reg.transition(pid, res.generation(), State.ACTIVE_MATCH, nowMs)) {
                        reg.markActiveMatch(pid, matchId, nowMs);
                    }
                });
    }

    private void markRegistryReconnectGrace(UUID pid, String installId, long nowMs) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || pid == null || installId == null) {
            return;
        }
        reg.reservationOf(pid)
                .filter(res -> res.gameKind() == GameKind.LIFE_GAME && installId.equals(res.installId()))
                .ifPresent(res -> reg.transition(pid, res.generation(), State.RECONNECT_GRACE, nowMs));
    }

    private void markRegistrySettlementPending(UUID pid, String installId, long nowMs) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || pid == null || installId == null) {
            return;
        }
        reg.reservationOf(pid)
                .filter(res -> res.gameKind() == GameKind.LIFE_GAME && installId.equals(res.installId()))
                .ifPresent(res -> reg.transition(pid, res.generation(), State.SETTLEMENT_PENDING, nowMs));
    }

    private void restoreRegistryLobbySeated(UUID pid, String installId, long nowMs) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || pid == null || installId == null) {
            return;
        }
        reg.reservationOf(pid)
                .filter(res -> res.gameKind() == GameKind.LIFE_GAME && installId.equals(res.installId()))
                .ifPresent(res -> reg.transition(pid, res.generation(), State.LOBBY_SEATED, nowMs));
    }

    private void releasePlayerReservation(UUID pid, String installId) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || pid == null || installId == null) {
            return;
        }
        reg.reservationOf(pid)
                .filter(res -> res.gameKind() == GameKind.LIFE_GAME && installId.equals(res.installId()))
                .ifPresent(res -> reg.release(pid, res.generation()));
    }

    private void releaseLobbyReservationOnly(UUID pid, String installId) {
        LoungeParticipationRegistry reg = participationRegistry;
        if (reg == null || pid == null || installId == null) {
            return;
        }
        reg.reservationOf(pid)
                .filter(res -> res.gameKind() == GameKind.LIFE_GAME
                        && installId.equals(res.installId())
                        && res.state() == State.LOBBY_SEATED)
                .ifPresent(res -> reg.release(pid, res.generation()));
    }

    private void refreshPlayerBalanceAsync(UUID playerUuid) {
        Ledger l = ledger;
        if (l == null || playerUuid == null) {
            return;
        }
        l.getBalanceMinor(playerUuid).whenComplete((bal, err) -> {
            if (err == null && bal != null) {
                cachedBalanceMinor.put(playerUuid, bal);
            }
        });
    }

    private static boolean isPlayerOnline(UUID pid) {
        Player p = Bukkit.getPlayer(pid);
        return p != null && p.isOnline();
    }

    private void runOnMain(Runnable task) {
        if (task == null) {
            return;
        }
        Consumer<Runnable> testExec = mainExecutorForTest;
        if (testExec != null) {
            testExec.accept(task);
            return;
        }
        if (Bukkit.getServer() == null || plugin == null) {
            task.run();
            return;
        }
        if (!plugin.isEnabled()) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (plugin.isEnabled()) {
                    task.run();
                }
            });
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "LifeGame runOnMain skipped", ex);
        }
    }

    private void notifyTableUpdated(String installId) {
        try {
            onTableUpdated.accept(installId);
        } catch (RuntimeException ex) {
            if (plugin != null) {
                plugin.getLogger().log(Level.WARNING, "LifeGame table update listener failed", ex);
            }
        }
    }

    private static Component idleStatusComponent() {
        return Component.text("3D フグ人生ゲーム", NamedTextColor.GOLD)
                .appendNewline()
                .append(Component.text("中央ルーレット / 手前プレート右クリックで参加", NamedTextColor.GRAY));
    }

    private static Component statusComponent(TableRuntime rt) {
        Phase phase = rt.engine.getPhase();
        String title = "3D フグ人生ゲーム [" + (rt.engine.getCourse() == CourseType.LONG_68 ? "ロング68" : "ショート36") + "]";
        if (phase == Phase.LOBBY) {
            return Component.text(title, NamedTextColor.GOLD)
                    .appendNewline()
                    .append(Component.text(
                            "参加: " + rt.engine.getOccupiedCount() + "/6 席 | レート: "
                                    + rt.engine.getRateTier().displayName(),
                            NamedTextColor.AQUA));
        }
        if (phase == Phase.SETTLEMENT) {
            return Component.text(title, NamedTextColor.GOLD)
                    .appendNewline()
                    .append(Component.text(rt.statusBanner == null ? "" : rt.statusBanner, NamedTextColor.GREEN));
        }
        int cur = rt.engine.getCurrentSeatIndex();
        SeatState curSeat = cur >= 0 ? rt.engine.getSeat(cur) : null;
        String turnLabel = curSeat != null ? ("手番: " + curSeat.displayName()) : "進行中";
        return Component.text(title, NamedTextColor.GOLD)
                .appendNewline()
                .append(Component.text(turnLabel + " | " + phaseLabelJp(phase), NamedTextColor.YELLOW));
    }

    private static String phaseLabelJp(Phase phase) {
        if (phase == null) {
            return "進行中";
        }
        return switch (phase) {
            case LOBBY -> "ロビー待機中";
            case TURN_READY -> "スピン待ち";
            case SPINNING -> "ルーレット回転中";
            case MOVING -> "コマ移動中";
            case BRANCH_CHOICE -> "分岐選択中";
            case CAREER_CHOICE -> "就職選択中";
            case OPTION_CHOICE -> "イベント選択中";
            case PARTY_MINIGAME -> "全員イベント中";
            case SETTLEMENT -> "決算完了";
        };
    }
}
