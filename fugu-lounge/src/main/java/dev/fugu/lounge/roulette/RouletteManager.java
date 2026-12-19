package dev.fugu.lounge.roulette;

import dev.fugu.lounge.LoungeParticipationRegistry;
import dev.fugu.lounge.LoungeParticipationRegistry.GameKind;
import dev.fugu.lounge.LoungeParticipationRegistry.State;
import dev.fugu.lounge.LoungeTexts;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpKind;
import dev.fugu.lounge.db.LoungeDatabase.PendingOpRecord;
import dev.fugu.lounge.economy.LoungeEconomy;
import dev.fugu.lounge.economy.LoungeEconomy.Ledger;
import dev.fugu.lounge.economy.LoungeEconomy.OpenHoldInfo;
import dev.fugu.lounge.economy.LoungeEconomy.Pay;
import dev.fugu.lounge.roulette.RouletteTableEngine.ActionResult;
import dev.fugu.lounge.roulette.RouletteTableEngine.Phase;
import dev.fugu.lounge.roulette.RouletteTableEngine.PlayerSeat;
import dev.fugu.lounge.roulette.RouletteTableEngine.SpinOutcome;
import dev.fugu.lounge.roulette.RouletteTableEngine.SpinPlayerSettlement;
import dev.fugu.lounge.roulette.RouletteWireCodec.RouletteSeatView;
import dev.fugu.lounge.roulette.RouletteWireCodec.SpotBetView;
import dev.fugu.lounge.roulette.RouletteWireCodec.WireSnapshot;
import dev.fugu.lounge.roulette.RouletteWorldGeometry.AimResult;
import dev.fugu.lounge.roulette.RouletteWorldGeometry.HitZone;
import dev.fugu.lounge.actionbar.LoungeActionBarCompat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * Coordinates all 3x2 European Roulette tables, up to 6 concurrent seats per table,
 * practice/real-coin mode isolation, 70-tick 3D wheel+ball animation, strict treasury-banked
 * escrow settlement (zero SOURCE issuance), JST daily wager limits, and orphan hold recovery.
 */
public final class RouletteManager {
    public static final String HOLD_REASON = "lounge_roulette";
    public static final String WIN_TRANSFER_REASON = "lounge_roulette_win";
    public static final String PARTIAL_TRANSFER_REASON = "lounge_roulette_partial";
    public static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    public static final long[] CHIP_DENOMINATIONS = {100L, 500L, 1_000L, 5_000L, 10_000L};
    public static final double AUTO_UNSEAT_MAX_DISTANCE = 12.0;
    public static final long IDLE_AUTO_UNSEAT_MS = 120_000L;

    private static final double WORLD_AIM_REACH_METERS = 5.0;
    private static final double WORLD_AIM_COARSE_RADIUS_SQ = 6.8 * 6.8;
    private static final long AIM_ACTION_BAR_SUPPRESS_MS = 1_800L;

    private static final double OUTER_TRACK_METERS = 0.36;
    private static final double POCKET_RADIUS_METERS = 0.193;
    private static final double WHEEL_SPIN_DEGREES = 360.0 * 3.0;
    private static final double BALL_ORBIT_DEGREES = 360.0 * 5.0;
    private static final double LOCK_T = 0.85;
    private static final double DROP_START_T = 0.55;

    private static final Particle.DustOptions WIN_GOLD_DUST =
            new Particle.DustOptions(Color.fromRGB(244, 211, 94), 0.9f);

    private record ActiveHold(
            UUID playerUuid, UUID settlementOpUuid, String holdOpId, long stakeMinor, String dayKey) {}

    private record CachedTableAimEntry(InstallationRecord record, Vec3 center) {}

    public static final class TableRuntime {
        private InstallationRecord record;
        private final RouletteTableEngine engine;
        private int countdownTicksRemaining = -1;
        private int spinElapsedTicks = 0;
        private int spinTotalTicks = 70;
        private UUID activeRoundId;
        private final Map<UUID, ActiveHold> activeRoundHolds = new LinkedHashMap<>();
        private volatile boolean spinStartInFlight = false;
        private String lastBannerJp = "ベット受付中";
        private String lastEventKind = "";

        TableRuntime(InstallationRecord record, long maxSpinCoins, long practiceChips) {
            this.record = record;
            this.engine = new RouletteTableEngine(maxSpinCoins, practiceChips);
        }

        public InstallationRecord record() {
            return record;
        }

        public RouletteTableEngine engine() {
            return engine;
        }

        public int countdownSecondsRemaining() {
            if (countdownTicksRemaining <= 0) {
                return 0;
            }
            return (countdownTicksRemaining + 19) / 20;
        }

        public int spinElapsedTicks() {
            return spinElapsedTicks;
        }

        public int spinTotalTicks() {
            return spinTotalTicks;
        }

        public boolean isSpinStartInFlight() {
            return spinStartInFlight;
        }
    }

    private final JavaPlugin plugin;
    private volatile LoungeConfig config;
    private final LoungeDatabase db;
    private final Ledger ledger;
    private final Random rng;

    private final Map<String, RouletteTableVisuals> visualsByInstall = new HashMap<>();
    private final Map<String, TableRuntime> runtimesByInstall = new HashMap<>();
    private final Map<String, CachedTableAimEntry> aimTablesByInstall = new HashMap<>();
    private final Map<String, Map<String, CachedTableAimEntry>> aimTablesByWorld = new HashMap<>();
    private final Map<UUID, String> playerToInstall = new HashMap<>();

    private final Map<UUID, Long> cachedRealBalanceMinor = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cachedDailyWagerMinor = new ConcurrentHashMap<>();
    private final Map<UUID, String> cachedDailyDayKey = new ConcurrentHashMap<>();
    private final Map<UUID, Long> selectedChipCoinsByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, Long> idleSinceByPlayer = new ConcurrentHashMap<>();
    private volatile LoungeParticipationRegistry participationRegistry;
    private final Map<UUID, Long> aimActionBarSuppressUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicInteger> bannerSeqByPlayer = new ConcurrentHashMap<>();
    private final Set<UUID> settlingPlayers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> orphanScanInFlight = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> reservedTreasuryByRound = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicInteger> activeSettlementsByRound = new ConcurrentHashMap<>();
    private final Set<CompletableFuture<?>> inFlightFutures = ConcurrentHashMap.newKeySet();

    private int aimTickCounter = 0;

    private volatile Predicate<UUID> externalMatchCheck = id -> false;
    private volatile Consumer<String> onTableUpdated = id -> {};
    private volatile boolean shuttingDown = false;

    public RouletteManager(
            JavaPlugin plugin, LoungeConfig config, LoungeDatabase db, LoungeEconomy economy) {
        this(plugin, config, db, economy.asLedger(), new Random());
    }

    public RouletteManager(
            JavaPlugin plugin, LoungeConfig config, LoungeDatabase db, Ledger ledger) {
        this(plugin, config, db, ledger, new Random());
    }

    public RouletteManager(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            Ledger ledger,
            Random rng) {
        this.plugin = plugin;
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
        this.rng = Objects.requireNonNull(rng, "rng");
    }

    public void setConfig(LoungeConfig config) {
        this.config = Objects.requireNonNull(config, "config");
        long maxSpinCoins = Math.max(100L, config.rouletteMaxSpinWagerMinor() / LoungeConfig.MINOR_PER_COIN);
        long practiceChips = config.roulettePracticeStartingChips();
        for (TableRuntime rt : runtimesByInstall.values()) {
            rt.engine.updateLimits(maxSpinCoins, practiceChips);
        }
    }

    public void setExternalMatchCheck(Predicate<UUID> check) {
        this.externalMatchCheck = check == null ? id -> false : check;
    }

    public void setTableUpdateListener(Consumer<String> listener) {
        this.onTableUpdated = listener == null ? id -> {} : listener;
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
            return current.get().gameKind() == GameKind.ROULETTE
                    && installId.equals(current.get().installId());
        }
        return registry.tryReserve(pid, GameKind.ROULETTE, installId, matchId, state,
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

    /** Releases only a ROULETTE reservation for the given install (generation-checked). */
    private void registryRelease(UUID pid, String installId) {
        LoungeParticipationRegistry registry = participationRegistry;
        if (registry == null || pid == null || installId == null) {
            return;
        }
        registry.reservationOf(pid)
                .filter(res -> res.gameKind() == GameKind.ROULETTE && installId.equals(res.installId()))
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
                || current.get().gameKind() != GameKind.ROULETTE) {
            return;
        }
        if (stillSeatedSameInstall && installId != null && installId.equals(current.get().installId())) {
            registry.release(pid, expectedGeneration);
            registry.tryReserve(pid, GameKind.ROULETTE, installId, null, State.LOBBY_SEATED,
                    System.currentTimeMillis());
        } else {
            registry.release(pid, expectedGeneration);
        }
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
            boolean roundLocked, long stagedBetCoins, boolean settling,
            long idleSinceMs, long nowMs, boolean sameWorld, double distanceToCenter) {
        if (roundLocked || stagedBetCoins > 0L || settling) {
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
        Vec3 center = LoungeGeometry.rouletteTableCenter(rec.origin(), rec.facing());
        double dx = loc.getX() - center.x();
        double dy = loc.getY() - center.y();
        double dz = loc.getZ() - center.z();
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return canEnterTable(config, loc.getWorld().getName(), rec.world(), distance);
    }

    /** Entry gate for companion bridges: same world, within 12m, not a disallowed world. */
    public boolean isTableEntryAllowed(Player player, InstallationRecord rec) {
        return rec != null && canPlayerEnterTable(player, rec);
    }

    public boolean isDisallowedWorld(String worldName) {
        return config.isDisallowedWorld(worldName);
    }

    // ---- Visual Lifecycle ----

    public void spawnVisuals(InstallationRecord rec) {
        Objects.requireNonNull(rec, "rec");
        RouletteTableVisuals existing = visualsByInstall.remove(rec.id());
        if (existing != null) {
            existing.despawn();
        }
        TableRuntime rt = runtimesByInstall.get(rec.id());
        if (rt != null) {
            rt.record = rec;
        }
        RouletteTableVisuals vis = new RouletteTableVisuals(rec);
        vis.spawnAll(rt != null ? statusComponent(rt) : idleStatusComponent());
        if (rt != null) {
            long totalBets = totalStagedBetUnits(rt.engine);
            int winNum = rt.engine.phase() == Phase.RESULT ? rt.engine.activeWinningNumber() : -1;
            vis.syncProps(aggregateSpotTotals(rt.engine), totalBets, winNum);
        }
        visualsByInstall.put(rec.id(), vis);
        upsertAimTableCache(rec);
    }

    public void despawnVisuals(String installId) {
        if (installId == null) {
            return;
        }
        TableRuntime rt = runtimesByInstall.remove(installId);
        if (rt != null) {
            abortRuntimeSafely(rt, "テーブルが撤去されたためラウンドを終了しました。");
        }
        RouletteTableVisuals vis = visualsByInstall.remove(installId);
        if (vis != null) {
            vis.despawn();
        }
        removeAimTableCache(installId);
    }

    public void refreshVisuals(InstallationRecord updated) {
        Objects.requireNonNull(updated, "updated");
        TableRuntime rt = runtimesByInstall.get(updated.id());
        if (rt != null) {
            rt.record = updated;
        }
        RouletteTableVisuals vis = visualsByInstall.get(updated.id());
        if (vis != null) {
            vis.refresh(updated, rt != null ? statusComponent(rt) : idleStatusComponent());
            if (rt != null) {
                long totalBets = totalStagedBetUnits(rt.engine);
                int winNum = rt.engine.phase() == Phase.RESULT ? rt.engine.activeWinningNumber() : -1;
                vis.syncProps(aggregateSpotTotals(rt.engine), totalBets, winNum);
            }
            upsertAimTableCache(updated);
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
        return rt.spinStartInFlight
                || rt.engine.phase() == Phase.SPINNING
                || rt.engine.seatCount() > 0;
    }

    public boolean isSpinningOnTable(String installId) {
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return false;
        }
        return rt.spinStartInFlight || rt.engine.phase() == Phase.SPINNING;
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
        cachedRealBalanceMinor.remove(playerId);
        cachedDailyWagerMinor.remove(playerId);
        cachedDailyDayKey.remove(playerId);
        selectedChipCoinsByPlayer.remove(playerId);
        aimActionBarSuppressUntilMs.remove(playerId);
        bannerSeqByPlayer.remove(playerId);
        idleSinceByPlayer.remove(playerId);

        String installId = playerToInstall.get(playerId);
        if (installId == null) {
            return;
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            playerToInstall.remove(playerId);
            registryReleaseIfNotSettling(playerId, installId);
            return;
        }
        if (rt.spinStartInFlight || rt.engine.isPlayerLockedInSpin(playerId)) {
            rt.engine.markPendingLeave(playerId);
            return;
        }
        ActionResult res = rt.engine.unseatPlayer(playerId);
        if (res.ok() && !"UNSEAT_DEFERRED".equals(res.eventKind())) {
            playerToInstall.remove(playerId);
            idleSinceByPlayer.remove(playerId);
            registryReleaseIfNotSettling(playerId, installId);
            if (rt.engine.seatCount() == 0 && rt.engine.phase() != Phase.SPINNING && !rt.spinStartInFlight) {
                rt.countdownTicksRemaining = -1;
            }
            syncIdlePropsAndStatus(rt);
            notifyTableUpdated(installId);
        }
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
            Set<String> pendingCaptureOrPartialHoldIds = new HashSet<>();
            try {
                for (PendingOpRecord op : db.listAllPendingOps()) {
                    if ((op.kind() == PendingOpKind.CAPTURE_HOLD
                                    || op.kind() == PendingOpKind.ROULETTE_PARTIAL_SETTLE)
                            && op.holdOpId() != null
                            && !op.holdOpId().isBlank()) {
                        pendingCaptureOrPartialHoldIds.add(op.holdOpId());
                    }
                }
            } catch (IOException ex) {
                if (plugin != null) {
                    plugin.getLogger().log(Level.WARNING, "Skipping roulette orphan hold scan (pending ops read failed)", ex);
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
                        if (shouldSkipOrphanRelease(hold.operationId(), pendingCaptureOrPartialHoldIds, activeHoldIds)) {
                            continue;
                        }
                        UUID orphanOpId = UUID.nameUUIDFromBytes(
                                ("rl-orphan:" + hold.operationId()).getBytes(StandardCharsets.UTF_8));
                        trackFuture(ledger.releaseHold(orphanOpId, "rl-orphan", hold.operationId())
                                .whenComplete((rel, relErr) -> {
                                    if (relErr == null && rel != null && rel.ok() && plugin != null) {
                                        plugin.getLogger().info("Released orphaned roulette hold op="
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

    static boolean shouldSkipOrphanRelease(
            String holdOpId,
            Set<String> pendingCaptureOrPartialHoldIds,
            Set<String> activeRoundHoldIds) {
        if (holdOpId == null || holdOpId.isBlank()) {
            return true;
        }
        if (pendingCaptureOrPartialHoldIds != null && pendingCaptureOrPartialHoldIds.contains(holdOpId)) {
            return true;
        }
        return activeRoundHoldIds != null && activeRoundHoldIds.contains(holdOpId);
    }

    private Set<String> collectActiveRoundHoldIds() {
        Set<String> ids = new HashSet<>();
        for (TableRuntime rt : runtimesByInstall.values()) {
            for (ActiveHold ah : rt.activeRoundHolds.values()) {
                if (ah != null && ah.holdOpId() != null && !ah.holdOpId().isBlank()) {
                    ids.add(ah.holdOpId());
                }
            }
        }
        return ids;
    }

    // ---- World Direct Interaction & Chip Denomination ----

    public long selectedChipCoins(UUID playerId) {
        if (playerId == null) {
            return CHIP_DENOMINATIONS[0];
        }
        return selectedChipCoinsByPlayer.getOrDefault(playerId, CHIP_DENOMINATIONS[0]);
    }

    public long cycleChipDenomination(UUID playerId) {
        if (playerId == null) {
            return CHIP_DENOMINATIONS[0];
        }
        long current = selectedChipCoins(playerId);
        int idx = 0;
        for (int i = 0; i < CHIP_DENOMINATIONS.length; i++) {
            if (CHIP_DENOMINATIONS[i] == current) {
                idx = i;
                break;
            }
        }
        long next = CHIP_DENOMINATIONS[(idx + 1) % CHIP_DENOMINATIONS.length];
        selectedChipCoinsByPlayer.put(playerId, next);
        return next;
    }

    public boolean handleWorldInteract(Player player, InstallationRecord rec, boolean isLeftClick) {
        if (player == null || rec == null) {
            return false;
        }
        Location eyeLoc = player.getEyeLocation();
        if (eyeLoc == null) {
            return false;
        }
        if (!canPlayerEnterTable(player, rec)) {
            sendWorldInteractActionBar(player, Component.text(
                    "テーブルに近づいてください（12m以内・同じワールド）。", NamedTextColor.YELLOW));
            return true;
        }
        Vector dirVec = eyeLoc.getDirection();
        Vec3 eye = new Vec3(eyeLoc.getX(), eyeLoc.getY(), eyeLoc.getZ());
        Vec3 dir = new Vec3(dirVec.getX(), dirVec.getY(), dirVec.getZ());
        AimResult aim = RouletteWorldGeometry.raycastTable(rec, eye, dir);
        return handleWorldInteractWithAim(player, rec, aim, isLeftClick);
    }

    boolean handleWorldInteractWithAim(
            Player player, InstallationRecord rec, AimResult aim, boolean isLeftClick) {
        if (player == null || rec == null) {
            return false;
        }
        UUID playerId = player.getUniqueId();
        String existingInstall = playerToInstall.get(playerId);
        if (existingInstall != null && !existingInstall.equals(rec.id())) {
            sendWorldInteractActionBar(player, Component.text(
                    "別のルーレットテーブルに着席中です (先に退席してください)。", NamedTextColor.RED));
            playPlayerSound(player, () -> Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 0.8f);
            return true;
        }

        HitZone zone = aim == null ? HitZone.NONE : aim.zone();
        RouletteBetSpot spot = aim == null ? null : aim.spot();
        TableRuntime existingRt = runtimesByInstall.get(rec.id());
        PlayerSeat existingSeat = existingRt != null ? existingRt.engine.seat(playerId).orElse(null) : null;

        if (!isLeftClick) {
            switch (zone) {
                case FELT -> {
                    if (spot == null) {
                        sendWorldInteractActionBar(player, Component.text(
                                "ラシャを狙って右クリックでベット / Shift+右クリックでテーブル設定", NamedTextColor.YELLOW));
                        return true;
                    }
                    if (existingSeat == null) {
                        ActionResult seatRes = seatOrOpen(player, rec, true);
                        if (!seatRes.ok()) {
                            sendWorldInteractActionBar(player, Component.text(seatRes.messageJp(), NamedTextColor.RED));
                            playPlayerSound(player, () -> Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 0.8f);
                            return true;
                        }
                    }
                    long chip = selectedChipCoins(playerId);
                    ActionResult betRes = placeBet(player, rec.id(), spot.id(), chip);
                    if (betRes.ok()) {
                        sendWorldInteractActionBar(player, Component.text(
                                betRes.messageJp() + " (チップ:" + chip + "C)", NamedTextColor.GREEN));
                    } else {
                        sendWorldInteractActionBar(player, Component.text(betRes.messageJp(), NamedTextColor.RED));
                        playPlayerSound(player, () -> Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 0.8f);
                    }
                }
                case WHEEL -> {
                    if (existingSeat == null) {
                        ActionResult seatRes = seatOrOpen(player, rec, true);
                        if (!seatRes.ok()) {
                            sendWorldInteractActionBar(player, Component.text(seatRes.messageJp(), NamedTextColor.RED));
                            playPlayerSound(player, () -> Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 0.8f);
                            return true;
                        }
                        sendWorldInteractActionBar(player, Component.text(
                                "無料練習モードで着席 — ホイール右クリックでスピン開始、ラシャ右クリックでベットできます",
                                NamedTextColor.AQUA));
                        playPlayerSound(player, () -> Sound.UI_BUTTON_CLICK, 0.55f, 1.2f);
                    } else {
                        ActionResult spinRes = spin(player, rec.id());
                        if (spinRes.ok()) {
                            sendWorldInteractActionBar(player, Component.text(spinRes.messageJp(), NamedTextColor.GOLD));
                            playPlayerSound(player, () -> Sound.UI_BUTTON_CLICK, 0.6f, 1.3f);
                        } else {
                            sendWorldInteractActionBar(player, Component.text(spinRes.messageJp(), NamedTextColor.RED));
                            playPlayerSound(player, () -> Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 0.8f);
                        }
                    }
                }
                case CHIP_RACK -> {
                    long nextChip = cycleChipDenomination(playerId);
                    sendWorldInteractActionBar(player, Component.text(
                            "選択チップ: " + nextChip + "C (右で単価切替 / 左で本番⇄練習)", NamedTextColor.GOLD));
                    playPlayerSound(player, () -> Sound.UI_BUTTON_CLICK, 0.55f, 1.25f);
                }
                case NONE -> sendWorldInteractActionBar(player, Component.text(
                        "ラシャを狙って右クリックでベット / Shift+右クリックでテーブル設定", NamedTextColor.YELLOW));
            }
            return true;
        }

        // Left-click interactions
        switch (zone) {
            case FELT -> {
                if (spot == null) {
                    sendWorldInteractActionBar(player, Component.text(
                            "ラシャ左クリックでベット取消 / 回収は Shift+左クリック", NamedTextColor.GRAY));
                    return true;
                }
                long chip = selectedChipCoins(playerId);
                ActionResult remRes = removeBet(player, rec.id(), spot.id(), chip);
                if (remRes.ok()) {
                    sendWorldInteractActionBar(player, Component.text(remRes.messageJp(), NamedTextColor.YELLOW));
                    playPlayerSound(player, () -> Sound.UI_BUTTON_CLICK, 0.55f, 0.85f);
                } else {
                    sendWorldInteractActionBar(player, Component.text(remRes.messageJp(), NamedTextColor.RED));
                    playPlayerSound(player, () -> Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 0.8f);
                }
            }
            case WHEEL -> {
                if (existingSeat == null) {
                    sendWorldInteractActionBar(player, Component.text(
                            "着席していません — ラシャ右クリックでベットできます (回収は Shift+左クリック)",
                            NamedTextColor.YELLOW));
                    playPlayerSound(player, () -> Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 0.8f);
                    return true;
                }
                ActionResult res = existingSeat.totalStagedCoins() > 0L
                        ? undoBet(player, rec.id())
                        : rebet(player, rec.id());
                if (res.ok()) {
                    sendWorldInteractActionBar(player, Component.text(res.messageJp(), NamedTextColor.GREEN));
                    playPlayerSound(player, () -> Sound.UI_BUTTON_CLICK, 0.55f, 1.1f);
                } else {
                    sendWorldInteractActionBar(player, Component.text(res.messageJp(), NamedTextColor.RED));
                    playPlayerSound(player, () -> Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 0.8f);
                }
            }
            case CHIP_RACK -> {
                if (existingSeat != null) {
                    boolean nextPractice = !existingSeat.practiceMode();
                    ActionResult modeRes = setMode(player, rec.id(), nextPractice);
                    if (modeRes.ok()) {
                        sendWorldInteractActionBar(player, Component.text(modeRes.messageJp(), NamedTextColor.AQUA));
                        playPlayerSound(player, () -> Sound.UI_BUTTON_CLICK, 0.6f, nextPractice ? 1.0f : 1.35f);
                    } else {
                        sendWorldInteractActionBar(player, Component.text(modeRes.messageJp(), NamedTextColor.RED));
                        playPlayerSound(player, () -> Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 0.8f);
                    }
                } else {
                    ActionResult seatRes = seatOrOpen(player, rec, true);
                    if (seatRes.ok()) {
                        sendWorldInteractActionBar(player, Component.text(
                                "無料練習モードで着席しました (チップラック左クリックで本番⇄練習切替)",
                                NamedTextColor.AQUA));
                        playPlayerSound(player, () -> Sound.UI_BUTTON_CLICK, 0.55f, 1.2f);
                    } else {
                        sendWorldInteractActionBar(player, Component.text(seatRes.messageJp(), NamedTextColor.RED));
                        playPlayerSound(player, () -> Sound.BLOCK_NOTE_BLOCK_BASS, 0.5f, 0.8f);
                    }
                }
            }
            case NONE -> sendWorldInteractActionBar(player, Component.text(
                    "ラシャ左クリックでベット取消 / ホイール左でUndo・Rebet / 回収は Shift+左クリック",
                    NamedTextColor.GRAY));
        }
        return true;
    }

    private void sendWorldInteractActionBar(Player player, Component component) {
        LoungeActionBarCompat.show("FuguLounge", player, component);
        if (player != null) {
            aimActionBarSuppressUntilMs.put(
                    player.getUniqueId(), System.currentTimeMillis() + AIM_ACTION_BAR_SUPPRESS_MS);
        }
    }

    // ---- Seat & Betting Actions ----

    public ActionResult seatOrOpen(Player player, InstallationRecord rec, boolean practiceMode) {
        if (player == null || rec == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        UUID playerId = player.getUniqueId();
        if (settlingPlayers.contains(playerId)) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        if (externalMatchCheck.test(playerId)) {
            return new ActionResult(false, "他のラウンジゲームに参加中のため着席できません。", "OTHER_MATCH");
        }
        String existingInstall = playerToInstall.get(playerId);
        if (existingInstall != null && !existingInstall.equals(rec.id())) {
            return new ActionResult(false, "別のルーレットテーブルに着席中です (先に退席してください)。", "SEATED_ELSEWHERE");
        }
        if (!canPlayerEnterTable(player, rec)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }

        TableRuntime rt = getOrCreateRuntime(rec);
        boolean alreadySeated = rt.engine.isSeated(playerId);
        boolean reservedHere = !alreadySeated
                && participationRegistry != null
                && participationRegistry.reservationOf(playerId).isEmpty();
        if (!alreadySeated && !registryReserve(playerId, rec.id(), null, State.LOBBY_SEATED)) {
            return new ActionResult(false, "他のラウンジゲームに参加中のため着席できません。", "OTHER_MATCH");
        }
        ActionResult res = rt.engine.seatPlayer(
                playerId, player.getName(), practiceMode, config.roulettePracticeStartingChips());
        if (!res.ok()) {
            if (reservedHere) {
                registryRelease(playerId, rec.id());
            }
            return res;
        }
        playerToInstall.put(playerId, rec.id());
        if (alreadySeated && !rt.spinStartInFlight && rt.engine.phase() != Phase.SPINNING) {
            rt.engine.setMode(playerId, practiceMode);
        }
        rt.lastBannerJp = res.messageJp();
        rt.lastEventKind = res.eventKind();
        refreshPlayerEconomyCacheAsync(playerId, rec.id());
        syncIdlePropsAndStatus(rt);
        notifyTableUpdated(rec.id());
        return res;
    }

    public ActionResult unseatPlayer(Player player, String installId) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        UUID playerId = player.getUniqueId();
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            playerToInstall.remove(playerId);
            registryReleaseIfNotSettling(playerId, installId);
            return new ActionResult(true, "退席しました", "UNSEATED");
        }
        if (rt.spinStartInFlight) {
            return new ActionResult(false, "スピン開始処理中のため退席できません", "SPIN_IN_PROGRESS");
        }
        ActionResult res = rt.engine.unseatPlayer(playerId);
        if (res.ok() && !"UNSEAT_DEFERRED".equals(res.eventKind())) {
            playerToInstall.remove(playerId);
            idleSinceByPlayer.remove(playerId);
            registryReleaseIfNotSettling(playerId, installId);
            if (!hasAnyStagedBets(rt.engine)) {
                rt.countdownTicksRemaining = -1;
            }
        }
        if (res.ok()) {
            rt.lastBannerJp = res.messageJp();
            rt.lastEventKind = res.eventKind();
            syncIdlePropsAndStatus(rt);
            notifyTableUpdated(installId);
        }
        return res;
    }

    public ActionResult setMode(Player player, String installId, boolean practiceMode) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return new ActionResult(false, "着席していません", "NOT_SEATED");
        }
        if (!canPlayerEnterTable(player, rt.record)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        if (settlingPlayers.contains(player.getUniqueId())) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        if (rt.spinStartInFlight) {
            return new ActionResult(false, "スピン開始処理中はモードを切り替えられません", "SPIN_IN_PROGRESS");
        }
        ActionResult res = rt.engine.setMode(player.getUniqueId(), practiceMode);
        if (res.ok()) {
            rt.lastBannerJp = res.messageJp();
            rt.lastEventKind = res.eventKind();
            if (!hasAnyStagedBets(rt.engine)) {
                rt.countdownTicksRemaining = -1;
            }
            if (!practiceMode) {
                refreshPlayerEconomyCacheAsync(player.getUniqueId(), installId);
            }
            syncIdlePropsAndStatus(rt);
            notifyTableUpdated(installId);
        }
        return res;
    }

    public ActionResult placeBet(Player player, String installId, String spotId, long chipCoins) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return new ActionResult(false, "先にテーブルに着席してください", "NOT_SEATED");
        }
        if (!canPlayerEnterTable(player, rt.record)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        if (settlingPlayers.contains(player.getUniqueId())) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        if (rt.spinStartInFlight) {
            return new ActionResult(false, "スピン開始処理中です", "SPIN_IN_PROGRESS");
        }
        UUID pid = player.getUniqueId();
        long realBalCoins = cachedRealBalanceCoins(pid);
        long dailyRemCoins = cachedDailyRemainingCoins(pid);
        ActionResult res = rt.engine.placeBet(pid, spotId, chipCoins, realBalCoins, dailyRemCoins);
        if (res.ok()) {
            rt.lastBannerJp = res.messageJp();
            rt.lastEventKind = res.eventKind();
            maybeStartMultiplayerCountdown(rt);
            playTableSound(rt, () -> Sound.BLOCK_AMETHYST_BLOCK_PLACE, 0.55f, 1.3f);
            syncIdlePropsAndStatus(rt);
            notifyTableUpdated(installId);
        }
        return res;
    }

    public ActionResult removeBet(Player player, String installId, String spotId, long chipCoins) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return new ActionResult(false, "着席していません", "NOT_SEATED");
        }
        if (!canPlayerEnterTable(player, rt.record)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        if (settlingPlayers.contains(player.getUniqueId())) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        if (rt.spinStartInFlight) {
            return new ActionResult(false, "スピン開始処理中です", "SPIN_IN_PROGRESS");
        }
        ActionResult res = rt.engine.removeBet(player.getUniqueId(), spotId, chipCoins);
        if (res.ok()) {
            rt.lastBannerJp = res.messageJp();
            rt.lastEventKind = res.eventKind();
            if (!hasAnyStagedBets(rt.engine)) {
                rt.countdownTicksRemaining = -1;
            }
            syncIdlePropsAndStatus(rt);
            notifyTableUpdated(installId);
        }
        return res;
    }

    public ActionResult undoBet(Player player, String installId) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return new ActionResult(false, "着席していません", "NOT_SEATED");
        }
        if (!canPlayerEnterTable(player, rt.record)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        if (settlingPlayers.contains(player.getUniqueId())) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        if (rt.spinStartInFlight) {
            return new ActionResult(false, "スピン開始処理中です", "SPIN_IN_PROGRESS");
        }
        ActionResult res = rt.engine.undoBet(player.getUniqueId());
        if (res.ok()) {
            rt.lastBannerJp = res.messageJp();
            rt.lastEventKind = res.eventKind();
            if (!hasAnyStagedBets(rt.engine)) {
                rt.countdownTicksRemaining = -1;
            }
            syncIdlePropsAndStatus(rt);
            notifyTableUpdated(installId);
        }
        return res;
    }

    public ActionResult clearBets(Player player, String installId) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return new ActionResult(false, "着席していません", "NOT_SEATED");
        }
        if (!canPlayerEnterTable(player, rt.record)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        if (settlingPlayers.contains(player.getUniqueId())) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        if (rt.spinStartInFlight) {
            return new ActionResult(false, "スピン開始処理中です", "SPIN_IN_PROGRESS");
        }
        ActionResult res = rt.engine.clearBets(player.getUniqueId());
        if (res.ok()) {
            rt.lastBannerJp = res.messageJp();
            rt.lastEventKind = res.eventKind();
            if (!hasAnyStagedBets(rt.engine)) {
                rt.countdownTicksRemaining = -1;
            }
            syncIdlePropsAndStatus(rt);
            notifyTableUpdated(installId);
        }
        return res;
    }

    public ActionResult rebet(Player player, String installId) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return new ActionResult(false, "着席していません", "NOT_SEATED");
        }
        if (!canPlayerEnterTable(player, rt.record)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        if (settlingPlayers.contains(player.getUniqueId())) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        if (rt.spinStartInFlight) {
            return new ActionResult(false, "スピン開始処理中です", "SPIN_IN_PROGRESS");
        }
        UUID pid = player.getUniqueId();
        ActionResult res = rt.engine.rebet(pid, cachedRealBalanceCoins(pid), cachedDailyRemainingCoins(pid));
        if (res.ok()) {
            rt.lastBannerJp = res.messageJp();
            rt.lastEventKind = res.eventKind();
            maybeStartMultiplayerCountdown(rt);
            playTableSound(rt, () -> Sound.BLOCK_AMETHYST_BLOCK_PLACE, 0.55f, 1.3f);
            syncIdlePropsAndStatus(rt);
            notifyTableUpdated(installId);
        }
        return res;
    }

    public ActionResult doubleBets(Player player, String installId) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return new ActionResult(false, "着席していません", "NOT_SEATED");
        }
        if (!canPlayerEnterTable(player, rt.record)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        if (settlingPlayers.contains(player.getUniqueId())) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        if (rt.spinStartInFlight) {
            return new ActionResult(false, "スピン開始処理中です", "SPIN_IN_PROGRESS");
        }
        UUID pid = player.getUniqueId();
        ActionResult res = rt.engine.doubleBets(pid, cachedRealBalanceCoins(pid), cachedDailyRemainingCoins(pid));
        if (res.ok()) {
            rt.lastBannerJp = res.messageJp();
            rt.lastEventKind = res.eventKind();
            playTableSound(rt, () -> Sound.BLOCK_AMETHYST_BLOCK_PLACE, 0.55f, 1.4f);
            syncIdlePropsAndStatus(rt);
            notifyTableUpdated(installId);
        }
        return res;
    }

    public ActionResult resetPracticeChips(Player player, String installId) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return new ActionResult(false, "着席していません", "NOT_SEATED");
        }
        if (!canPlayerEnterTable(player, rt.record)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        if (settlingPlayers.contains(player.getUniqueId())) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        if (rt.spinStartInFlight) {
            return new ActionResult(false, "スピン開始処理中です", "SPIN_IN_PROGRESS");
        }
        ActionResult res = rt.engine.resetPracticeChips(player.getUniqueId());
        if (res.ok()) {
            rt.lastBannerJp = res.messageJp();
            rt.lastEventKind = res.eventKind();
            if (!hasAnyStagedBets(rt.engine)) {
                rt.countdownTicksRemaining = -1;
            }
            syncIdlePropsAndStatus(rt);
            notifyTableUpdated(installId);
        }
        return res;
    }

    public ActionResult spin(Player player, String installId) {
        if (player == null || installId == null) {
            return new ActionResult(false, "無効なリクエストです", "INVALID");
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return new ActionResult(false, "先にテーブルに着席してください", "NOT_SEATED");
        }
        if (rt.spinStartInFlight || rt.engine.phase() == Phase.SPINNING) {
            return new ActionResult(false, "すでにスピン中です", "SPIN_IN_PROGRESS");
        }
        UUID pid = player.getUniqueId();
        PlayerSeat seat = rt.engine.seat(pid).orElse(null);
        if (seat == null) {
            return new ActionResult(false, "先にテーブルに着席してください", "NOT_SEATED");
        }
        if (!canPlayerEnterTable(player, rt.record)) {
            return new ActionResult(false, "テーブルに近づいてください（12m以内・同じワールド）", "TABLE_RANGE");
        }
        if (settlingPlayers.contains(player.getUniqueId())) {
            return new ActionResult(false, "前回のコイン精算処理中です。完了後に再度お試しください。", "SETTLING");
        }
        if (seat.totalStagedCoins() <= 0L) {
            return new ActionResult(false, "先に1つ以上のベットを配置してください", "NO_BETS");
        }
        boolean spinNow = rt.engine.markReadyAndCheckStart(pid);
        if (spinNow) {
            triggerSpin(rt);
            return new ActionResult(true, "スピンを開始します！", "SPIN_REQUESTED");
        }
        if (rt.countdownTicksRemaining < 0) {
            rt.countdownTicksRemaining = config.rouletteCountdownSeconds() * 20;
        }
        rt.lastBannerJp = "スピン準備完了 (他プレイヤー待機中: " + rt.countdownSecondsRemaining() + "秒)";
        rt.lastEventKind = "READY";
        syncIdlePropsAndStatus(rt);
        notifyTableUpdated(installId);
        return new ActionResult(true, rt.lastBannerJp, "READY");
    }

    // ---- Tick Loop ----

    public void tick() {
        tick(System.currentTimeMillis());
    }

    public void tick(long nowMs) {
        if (shuttingDown) {
            return;
        }
        for (TableRuntime rt : List.copyOf(runtimesByInstall.values())) {
            tickIdleAutoUnseat(rt, nowMs);
            if (rt.engine.phase() == Phase.SPINNING) {
                tickSpinning(rt);
            } else if (!rt.spinStartInFlight && rt.countdownTicksRemaining > 0) {
                rt.countdownTicksRemaining--;
                if (rt.countdownTicksRemaining == 0) {
                    rt.countdownTicksRemaining = -1;
                    if (hasAnyStagedBets(rt.engine)) {
                        triggerSpin(rt);
                    }
                } else if (rt.countdownTicksRemaining % 20 == 0) {
                    rt.lastBannerJp = "スピン開始まで " + rt.countdownSecondsRemaining() + "秒";
                    syncIdlePropsAndStatus(rt);
                    notifyTableUpdated(rt.record.id());
                }
            }
        }
        if (Bukkit.getServer() != null) {
            aimTickCounter++;
            if (aimTickCounter % 2 == 0) {
                tickAimHud((aimTickCounter % 4) == 0);
            }
        }
    }

    /**
     * Auto-unseats seated players who placed no bet while the table is not spinning: after 120s
     * without betting, or immediately when beyond 12m from the table center / in another world.
     * Spin-locked, bet-locked, and settling players are never auto-unseated.
     */
    private void tickIdleAutoUnseat(TableRuntime rt, long nowMs) {
        boolean roundLocked = rt.spinStartInFlight || rt.engine.phase() == Phase.SPINNING;
        for (PlayerSeat seat : List.copyOf(rt.engine.seats())) {
            UUID pid = seat.playerId();
            boolean sameWorld = true;
            double distance = Double.NaN;
            Player online = Bukkit.getServer() == null ? null : Bukkit.getPlayer(pid);
            if (online != null) {
                Location loc = online.getLocation();
                if (loc != null && loc.getWorld() != null) {
                    sameWorld = loc.getWorld().getName().equals(rt.record.world());
                    Vec3 center = LoungeGeometry.rouletteTableCenter(rt.record.origin(), rt.record.facing());
                    double dx = loc.getX() - center.x();
                    double dy = loc.getY() - center.y();
                    double dz = loc.getZ() - center.z();
                    distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
                }
            }
            boolean betLocked = seat.totalStagedCoins() > 0L
                    || rt.activeRoundHolds.containsKey(pid)
                    || rt.engine.isPlayerLockedInSpin(pid);
            boolean settling = settlingPlayers.contains(pid);
            Long idleSinceBoxed = idleSinceByPlayer.get(pid);
            long idleSince = idleSinceBoxed == null ? -1L : idleSinceBoxed;
            if (shouldAutoUnseat(roundLocked, seat.totalStagedCoins(), settling, idleSince, nowMs, sameWorld, distance)
                    && !betLocked) {
                autoUnseatInternal(rt, pid);
                continue;
            }
            if (roundLocked || betLocked || settling) {
                idleSinceByPlayer.remove(pid);
            } else {
                idleSinceByPlayer.computeIfAbsent(pid, ignored -> nowMs);
            }
        }
    }

    private void autoUnseatInternal(TableRuntime rt, UUID pid) {
        ActionResult res = rt.engine.unseatPlayer(pid);
        if (res.ok() && !"UNSEAT_DEFERRED".equals(res.eventKind())) {
            playerToInstall.remove(pid);
            idleSinceByPlayer.remove(pid);
            registryReleaseIfNotSettling(pid, rt.record.id());
            if (rt.engine.seatCount() == 0 && rt.engine.phase() != Phase.SPINNING && !rt.spinStartInFlight) {
                rt.countdownTicksRemaining = -1;
            }
            syncIdlePropsAndStatus(rt);
            notifyTableUpdated(rt.record.id());
        }
    }

    /**
     * Admin recovery: unseats every non-locked, non-betting, non-settling player at the table.
     * Returns false (changing nothing) when any spin-locked bet or settling player is present.
     */
    public boolean forceUnseatNonLockedPlayers(String installId) {
        if (installId == null) {
            return false;
        }
        TableRuntime rt = runtimesByInstall.get(installId);
        if (rt == null) {
            return true;
        }
        if (rt.spinStartInFlight || rt.engine.phase() == Phase.SPINNING) {
            return false;
        }
        List<UUID> seated = new ArrayList<>();
        for (PlayerSeat seat : rt.engine.seats()) {
            UUID pid = seat.playerId();
            if (seat.totalStagedCoins() > 0L
                    || rt.activeRoundHolds.containsKey(pid)
                    || rt.engine.isPlayerLockedInSpin(pid)
                    || settlingPlayers.contains(pid)) {
                return false;
            }
            seated.add(pid);
        }
        for (UUID pid : seated) {
            autoUnseatInternal(rt, pid);
        }
        return true;
    }

    private void tickAimHud(boolean spawnParticle) {
        tickAimHudForPlayers(Bukkit.getOnlinePlayers(), spawnParticle);
    }

    void tickAimHudForPlayers(Collection<? extends Player> players, boolean spawnParticle) {
        if (players == null || players.isEmpty() || aimTablesByWorld.isEmpty()) {
            return;
        }
        long nowMs = System.currentTimeMillis();

        for (Player player : players) {
            if (player == null
                    || !player.isOnline()
                    || player.isDead()
                    || player.getGameMode() == GameMode.SPECTATOR) {
                continue;
            }
            UUID playerId = player.getUniqueId();
            if (externalMatchCheck.test(playerId)) {
                continue;
            }
            World world = player.getWorld();
            if (world == null) {
                continue;
            }
            String worldName = world.getName();
            Map<String, CachedTableAimEntry> worldTables =
                    worldName == null ? null : aimTablesByWorld.get(worldName);
            if (worldTables == null || worldTables.isEmpty()) {
                continue;
            }
            Location eyeLoc = player.getEyeLocation();
            if (eyeLoc == null) {
                continue;
            }
            Vec3 eye = new Vec3(eyeLoc.getX(), eyeLoc.getY(), eyeLoc.getZ());
            Vector dirVec = eyeLoc.getDirection();
            Vec3 dir = new Vec3(dirVec.getX(), dirVec.getY(), dirVec.getZ());

            InstallationRecord bestRec = null;
            AimResult bestAim = null;
            double bestDist = Double.POSITIVE_INFINITY;

            for (CachedTableAimEntry entry : worldTables.values()) {
                InstallationRecord rec = entry.record();
                if (!Objects.equals(worldName, rec.world())) {
                    continue;
                }
                Vec3 center = entry.center();
                double dx = eye.x() - center.x();
                double dy = eye.y() - center.y();
                double dz = eye.z() - center.z();
                if (dx * dx + dy * dy + dz * dz > WORLD_AIM_COARSE_RADIUS_SQ) {
                    continue;
                }
                AimResult aim = RouletteWorldGeometry.raycastTable(rec, eye, dir);
                if (aim != null
                        && aim.zone() != HitZone.NONE
                        && aim.distanceMeters() <= WORLD_AIM_REACH_METERS
                        && aim.distanceMeters() < bestDist) {
                    bestDist = aim.distanceMeters();
                    bestRec = rec;
                    bestAim = aim;
                }
            }

            if (bestRec == null || bestAim == null) {
                continue;
            }

            Long suppressUntil = aimActionBarSuppressUntilMs.get(playerId);
            boolean suppressActionBar = suppressUntil != null && nowMs < suppressUntil;
            if (suppressUntil != null && !suppressActionBar) {
                aimActionBarSuppressUntilMs.remove(playerId);
            }

            TableRuntime rt = runtimesByInstall.get(bestRec.id());
            Phase phase = rt != null ? rt.engine.phase() : Phase.BETTING;
            boolean spinning = (rt != null && rt.spinStartInFlight) || phase == Phase.SPINNING;
            PlayerSeat seat = rt != null ? rt.engine.seat(playerId).orElse(null) : null;
            String modeLabel = (seat == null || seat.practiceMode()) ? "練習" : "本番";
            long chip = selectedChipCoins(playerId);

            if (spinning) {
                if (!suppressActionBar) {
                    LoungeActionBarCompat.show("FuguLounge", player, Component.text(
                            "ルーレット回転中... [" + modeLabel + "] | Shift+右: テーブル設定", NamedTextColor.YELLOW));
                }
                continue;
            }

            switch (bestAim.zone()) {
                case FELT -> {
                    RouletteBetSpot spot = bestAim.spot();
                    if (spot != null) {
                        if (!suppressActionBar) {
                            long mySpotBet = seat != null ? seat.stagedBets().getOrDefault(spot.id(), 0L) : 0L;
                            String betTag = mySpotBet > 0L ? " [賭:" + mySpotBet + "C]" : "";
                            LoungeActionBarCompat.show("FuguLounge", player, Component.text(
                                    spot.labelJp() + " (" + spot.type().totalMultiplier() + "倍)" + betTag
                                            + " | チップ:" + chip + "C [" + modeLabel + "] | 右:ベット 左:取消",
                                    NamedTextColor.GOLD));
                        }
                        if (spawnParticle && !spinning) {
                            Vec3 localHi = RouletteWorldGeometry.zoneHighlightLocalPos(bestAim);
                            if (localHi != null) {
                                Vec3 worldHi = LoungeGeometry.rouletteLocalToWorld(
                                        bestRec.origin(), bestRec.facing(), localHi.x(), localHi.y(), localHi.z());
                                Location highlightLoc = new Location(world, worldHi.x(), worldHi.y(), worldHi.z());
                                player.spawnParticle(
                                        Particle.DUST, highlightLoc, 1, 0, 0, 0, 0, WIN_GOLD_DUST);
                            }
                        }
                    } else if (!suppressActionBar) {
                        LoungeActionBarCompat.show("FuguLounge", player, Component.text(
                                "ラシャ | チップ:" + chip + "C [" + modeLabel + "] | Shift+右: テーブル設定",
                                NamedTextColor.GRAY));
                    }
                }
                case WHEEL -> {
                    if (!suppressActionBar) {
                        long myTotal = seat != null ? seat.totalStagedCoins() : 0L;
                        String leftHint = myTotal > 0L ? "左:Undo" : "左:Rebet";
                        LoungeActionBarCompat.show("FuguLounge", player, Component.text(
                                "ホイール [" + modeLabel + "] | 右:スピン開始 " + leftHint + " | Shift+右: テーブル設定",
                                NamedTextColor.AQUA));
                    }
                }
                case CHIP_RACK -> {
                    if (!suppressActionBar) {
                        LoungeActionBarCompat.show("FuguLounge", player, Component.text(
                                "チップラック (選択:" + chip + "C / " + modeLabel + ") | 右:単価切替 左:本番⇄練習",
                                NamedTextColor.GREEN));
                    }
                }
                case NONE -> {}
            }
        }
    }

    private void tickSpinning(TableRuntime rt) {
        rt.spinElapsedTicks++;
        int total = Math.max(1, rt.spinTotalTicks);
        double t = Math.min(1.0, (double) rt.spinElapsedTicks / total);

        double seedOffset = Math.floorMod(rt.engine.activeSpinSeed(), 3600L) / 10.0;
        double pocketOffset = RouletteWheel.pocketAngleDegrees(rt.engine.activeWinningNumber());
        double easeWheel = 1.0 - Math.pow(1.0 - t, 3.0);
        double wheelAngle = normalizeDeg(seedOffset + WHEEL_SPIN_DEGREES * easeWheel);

        double ballAngle;
        if (t < LOCK_T) {
            double wheelAtLock = normalizeDeg(seedOffset + WHEEL_SPIN_DEGREES * (1.0 - Math.pow(1.0 - LOCK_T, 3.0)));
            double lockTarget = normalizeDeg(wheelAtLock + pocketOffset);
            double u = t / LOCK_T;
            double easeBall = 1.0 - Math.pow(1.0 - u, 2.4);
            ballAngle = normalizeDeg(lockTarget + BALL_ORBIT_DEGREES * (1.0 - easeBall));
        } else {
            ballAngle = normalizeDeg(wheelAngle + pocketOffset);
        }

        double ballRadius;
        if (t <= DROP_START_T) {
            ballRadius = OUTER_TRACK_METERS;
        } else if (t < LOCK_T) {
            double v = (t - DROP_START_T) / (LOCK_T - DROP_START_T);
            double smoothDrop = v * v * (3.0 - 2.0 * v);
            double base = OUTER_TRACK_METERS - (OUTER_TRACK_METERS - POCKET_RADIUS_METERS) * smoothDrop;
            double bounce = Math.sin(v * Math.PI * 5.0) * (1.0 - v) * 0.012 * Math.min(1.0, v * 4.0);
            ballRadius = Math.max(POCKET_RADIUS_METERS, Math.min(OUTER_TRACK_METERS + 0.01, base + bounce));
        } else {
            ballRadius = POCKET_RADIUS_METERS;
        }

        RouletteTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis != null) {
            vis.updateSpinAnimation(wheelAngle, ballAngle, ballRadius, true);
        }

        // Decelerating wheel click sound
        int interval = t < 0.45 ? 2 : (t < 0.75 ? 4 : 7);
        if (rt.spinElapsedTicks % interval == 0 && t < 0.94) {
            playTableSound(rt, () -> Sound.BLOCK_NOTE_BLOCK_HAT, 0.35f, (float) (1.6 - t * 0.6));
        }

        if (rt.spinElapsedTicks >= total) {
            completeSpin(rt);
        }
    }

    // ---- Spin Start (House-Banked Treasury Checks & Hold Locking) ----

    private void triggerSpin(TableRuntime rt) {
        if (shuttingDown || rt.spinStartInFlight || rt.engine.phase() == Phase.SPINNING) {
            return;
        }
        if (!hasAnyStagedBets(rt.engine)) {
            rt.countdownTicksRemaining = -1;
            return;
        }
        rt.countdownTicksRemaining = -1;

        record RealBettorSpec(UUID playerId, String playerName, long stakeMinor) {}
        List<RealBettorSpec> realBettors = new ArrayList<>();
        for (PlayerSeat seat : rt.engine.seats()) {
            long stakeCoins = seat.totalStagedCoins();
            if (!seat.practiceMode() && stakeCoins > 0L) {
                long stakeMinor = Math.multiplyExact(stakeCoins, LoungeConfig.MINOR_PER_COIN);
                realBettors.add(new RealBettorSpec(seat.playerId(), seat.name(), stakeMinor));
            }
        }

        if (realBettors.isEmpty()) {
            beginSpinNow(rt, UUID.randomUUID(), Set.of(), Map.of());
            return;
        }

        final long worstCaseLiabilityMinor;
        try {
            worstCaseLiabilityMinor = Math.multiplyExact(
                    rt.engine.computeWorstCaseRealTreasuryLiabilityCoins(), LoungeConfig.MINOR_PER_COIN);
        } catch (ArithmeticException ex) {
            failSpinStart(rt, "§c[ルーレット] 最大配当計算で上限を超えたためスピンを中止しました。", "LIABILITY_OVERFLOW");
            return;
        }

        rt.spinStartInFlight = true;
        rt.lastBannerJp = "残高・金庫確認中...";
        rt.lastEventKind = "LOCKING";
        notifyTableUpdated(rt.record.id());

        final UUID roundId = UUID.randomUUID();
        final String dayKey = currentJstDayKey();
        final long dailyLimitMinor = config.rouletteDailyWagerLimitMinor();
        final UUID treasuryUuid = config.rouletteTreasuryUuid();
        final CompletableFuture<Void> spinTaskFuture = new CompletableFuture<>();
        trackFuture(spinTaskFuture);

        Runnable asyncWork = () -> {
            List<ActiveHold> lockedHolds = new ArrayList<>();
            Map<UUID, ActiveHold> holdsByPlayer = new LinkedHashMap<>();
            Map<UUID, ActiveHold> dailyWritten = new LinkedHashMap<>();
            boolean reserved = false;
            try {
                try {
                    // 1. Daily JST wager budget check for every real-coin bettor
                    for (RealBettorSpec spec : realBettors) {
                        long usedMinor = db.getRouletteDailyWagerMinor(spec.playerId(), dayKey);
                        if (usedMinor > dailyLimitMinor - spec.stakeMinor()) {
                            failSpinStartOnMain(
                                    rt,
                                    "§c[ルーレット] " + spec.playerName() + " は本日のベット上限 ("
                                            + LoungeTexts.formatCoins(dailyLimitMinor) + ") に達しています。",
                                    "DAILY_LIMIT_EXCEEDED");
                            return;
                        }
                    }

                    // 2. Global treasury solvency check & atomic multi-table reservation BEFORE locking any player funds
                    synchronized (reservedTreasuryByRound) {
                        long treasuryBalMinor = ledger.getBalanceMinor(treasuryUuid).join();
                        long sum = 0L;
                        for (long v : reservedTreasuryByRound.values()) {
                            sum = Math.addExact(sum, v);
                        }
                        if (treasuryBalMinor - sum < worstCaseLiabilityMinor) {
                            long available = Math.max(0L, treasuryBalMinor - sum);
                            failSpinStartOnMain(
                                    rt,
                                    "§c[ルーレット] ハウス金庫の残高不足のため開始できません (利用可能残高: "
                                            + LoungeTexts.formatCoins(available)
                                            + " / 必要最大配当: "
                                            + LoungeTexts.formatCoins(worstCaseLiabilityMinor)
                                            + ")。",
                                    "TREASURY_INSUFFICIENT");
                            return;
                        }
                        reservedTreasuryByRound.put(roundId, worstCaseLiabilityMinor);
                        reserved = true;
                    }

                    // 3. Acquire holds for every real-coin bettor
                    for (int i = 0; i < realBettors.size(); i++) {
                        if (shuttingDown || (plugin != null && !plugin.isEnabled())) {
                            releaseLockedHoldsRollback(roundId, lockedHolds);
                            reservedTreasuryByRound.remove(roundId);
                            rt.spinStartInFlight = false;
                            return;
                        }
                        RealBettorSpec spec = realBettors.get(i);
                        String step = "rl-hold-" + i;
                        Pay holdPay = ledger.holdFundsWithReason(
                                roundId, step, spec.playerId(), treasuryUuid, spec.stakeMinor(), HOLD_REASON).join();
                        if (!holdPay.ok() || holdPay.operationId().isBlank()) {
                            releaseLockedHoldsRollback(roundId, lockedHolds);
                            reservedTreasuryByRound.remove(roundId);
                            String msg = holdPay.nsf()
                                    ? "§c[ルーレット] " + spec.playerName() + " の所持コインが不足しています ("
                                            + LoungeTexts.formatCoins(spec.stakeMinor()) + ")。"
                                    : "§c[ルーレット] コインの仮押さえに失敗しました。しばらくしてからお試しください。";
                            failSpinStartOnMain(rt, msg, holdPay.nsf() ? "INSUFFICIENT_REAL_COINS" : "HOLD_FAILED");
                            return;
                        }
                        UUID settlementOpUuid = UUID.nameUUIDFromBytes(
                                (roundId + ":" + spec.playerId()).getBytes(StandardCharsets.UTF_8));
                        ActiveHold ah = new ActiveHold(
                                spec.playerId(), settlementOpUuid, holdPay.operationId(), spec.stakeMinor(), dayKey);
                        lockedHolds.add(ah);
                        holdsByPlayer.put(spec.playerId(), ah);
                    }

                    // 4. Record daily wager usage now that holds succeeded
                    long nowMs = System.currentTimeMillis();
                    for (RealBettorSpec spec : realBettors) {
                        db.addRouletteDailyWagerMinor(spec.playerId(), dayKey, spec.stakeMinor(), nowMs);
                        dailyWritten.put(spec.playerId(), holdsByPlayer.get(spec.playerId()));
                        long updatedUsed = db.getRouletteDailyWagerMinor(spec.playerId(), dayKey);
                        cachedDailyDayKey.put(spec.playerId(), dayKey);
                        cachedDailyWagerMinor.put(spec.playerId(), updatedUsed);
                    }
                } catch (Exception ex) {
                    releaseLockedHoldsRollback(roundId, lockedHolds);
                    if (reserved) {
                        reservedTreasuryByRound.remove(roundId);
                    }
                    if (!dailyWritten.isEmpty()) {
                        revertDailyWagerSync(dailyWritten);
                    }
                    if (plugin != null) {
                        plugin.getLogger().log(Level.WARNING, "Roulette spin pre-check/hold error", ex);
                    }
                    failSpinStartOnMain(rt, "§c[ルーレット] 開始処理中にエラーが発生しました。", "SPIN_ERROR");
                    return;
                }

                if (shuttingDown || (plugin != null && !plugin.isEnabled())) {
                    releaseLockedHoldsRollback(roundId, lockedHolds);
                    reservedTreasuryByRound.remove(roundId);
                    revertDailyWagerSync(holdsByPlayer);
                    rt.spinStartInFlight = false;
                    return;
                }

                boolean handed = runOnMain(() -> {
                    if (shuttingDown || (plugin != null && !plugin.isEnabled())) {
                        releaseLockedHoldsRollback(roundId, lockedHolds);
                        reservedTreasuryByRound.remove(roundId);
                        revertDailyWagerAsync(holdsByPlayer);
                        rt.spinStartInFlight = false;
                        return;
                    }
                    // Verify seats & stakes did not drift
                    Set<UUID> confirmed = new LinkedHashSet<>();
                    for (RealBettorSpec spec : realBettors) {
                        PlayerSeat seat = rt.engine.seat(spec.playerId()).orElse(null);
                        if (seat == null || seat.practiceMode()
                                || Math.multiplyExact(seat.totalStagedCoins(), LoungeConfig.MINOR_PER_COIN) != spec.stakeMinor()) {
                            releaseLockedHoldsRollback(roundId, lockedHolds);
                            reservedTreasuryByRound.remove(roundId);
                            revertDailyWagerAsync(holdsByPlayer);
                            failSpinStart(rt, "§c[ルーレット] 席情報の変更を検出したためスピンを中断しました。", "SEAT_CHANGED");
                            return;
                        }
                        confirmed.add(spec.playerId());
                    }
                    rt.spinStartInFlight = false;
                    beginSpinNow(rt, roundId, confirmed, holdsByPlayer);
                });
                if (!handed) {
                    releaseLockedHoldsRollback(roundId, lockedHolds);
                    reservedTreasuryByRound.remove(roundId);
                    revertDailyWagerSync(holdsByPlayer);
                    rt.spinStartInFlight = false;
                }
            } finally {
                spinTaskFuture.complete(null);
            }
        };

        if (plugin != null && plugin.isEnabled() && Bukkit.getServer() != null) {
            try {
                Bukkit.getScheduler().runTaskAsynchronously(plugin, asyncWork);
            } catch (RuntimeException ex) {
                spinTaskFuture.complete(null);
                rt.spinStartInFlight = false;
            }
        } else {
            asyncWork.run();
        }
    }

    private void beginSpinNow(
            TableRuntime rt,
            UUID roundId,
            Set<UUID> confirmedRealPlayers,
            Map<UUID, ActiveHold> holdsByPlayer) {
        int winningNumber = RouletteWheel.spin(rng);
        long spinSeed = rng.nextLong();
        rt.activeRoundId = roundId;
        rt.activeRoundHolds.clear();
        rt.activeRoundHolds.putAll(holdsByPlayer);
        rt.spinElapsedTicks = 0;
        rt.spinTotalTicks = config.rouletteSpinDurationTicks();

        rt.engine.beginSpin(confirmedRealPlayers, winningNumber, spinSeed);
        for (PlayerSeat seat : rt.engine.seats()) {
            registryMarkActive(seat.playerId(), roundId);
        }
        rt.lastBannerJp = "ルーレット回転中... (#" + rt.engine.roundNumber() + ")";
        rt.lastEventKind = "SPIN_START";

        RouletteTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis != null) {
            vis.syncProps(aggregateSpotTotals(rt.engine), totalStagedBetUnits(rt.engine), -1);
            vis.setStatus(statusComponent(rt));
        }
        playTableSound(rt, () -> Sound.BLOCK_BAMBOO_WOOD_TRAPDOOR_OPEN, 0.7f, 1.15f);
        notifyTableUpdated(rt.record.id());
    }

    // ---- Spin Completion & Settlement ----

    private void completeSpin(TableRuntime rt) {
        UUID roundId = rt.activeRoundId;
        Map<UUID, ActiveHold> holds = new LinkedHashMap<>(rt.activeRoundHolds);
        rt.activeRoundId = null;
        rt.activeRoundHolds.clear();

        SpinOutcome outcome = rt.engine.finishSpin();
        int winNum = outcome.winningNumber();
        String pocketJp = RouletteWheel.pocketLabelJp(winNum);
        rt.lastBannerJp = "当選番号: " + pocketJp + " (#" + outcome.roundNumber() + ")";
        rt.lastEventKind = "SPIN_RESULT";

        RouletteTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis != null) {
            double finalWheelDeg = normalizeDeg(Math.floorMod(outcome.spinSeed(), 3600L) / 10.0 + WHEEL_SPIN_DEGREES);
            double finalBallDeg = normalizeDeg(finalWheelDeg + RouletteWheel.pocketAngleDegrees(winNum));
            vis.updateSpinAnimation(finalWheelDeg, finalBallDeg, POCKET_RADIUS_METERS, true);
            vis.syncProps(Map.of(), 0L, winNum);
            vis.setStatus(statusComponent(rt));
        }

        int realSettlementCount = 0;
        for (SpinPlayerSettlement s : outcome.settlements()) {
            if (!s.practiceMode() && holds.containsKey(s.playerId())) {
                realSettlementCount++;
            }
        }
        if (realSettlementCount > 0 && roundId != null) {
            activeSettlementsByRound.put(roundId, new AtomicInteger(realSettlementCount));
        } else if (roundId != null) {
            reservedTreasuryByRound.remove(roundId);
        }

        boolean anyWin = false;
        for (SpinPlayerSettlement s : outcome.settlements()) {
            if (s.totalPayoutCoins() > 0L) {
                anyWin = true;
            }
            if (!s.practiceMode()) {
                ActiveHold hold = holds.get(s.playerId());
                if (hold != null) {
                    settleRealPlayer(roundId, s, hold, rt.record.id());
                }
            }
            sendSettlementSummaryChat(s, outcome.roundNumber(), winNum);
            if (Bukkit.getServer() != null) {
                Player p = Bukkit.getPlayer(s.playerId());
                if (p != null && p.isOnline()) {
                    p.playSound(
                            p.getLocation(),
                            s.totalPayoutCoins() > 0L ? Sound.ENTITY_EXPERIENCE_ORB_PICKUP : Sound.BLOCK_NOTE_BLOCK_BASS,
                            SoundCategory.PLAYERS,
                            0.75f,
                            s.totalPayoutCoins() > 0L ? 1.25f : 0.85f);
                }
            }
        }

        // Remove unseated players who left via deferred unseat. Settling players keep their
        // SETTLEMENT_PENDING reservation until their own settlement completes (see below).
        for (Map.Entry<UUID, String> e : new ArrayList<>(playerToInstall.entrySet())) {
            if (rt.record.id().equals(e.getValue()) && !rt.engine.isSeated(e.getKey())) {
                playerToInstall.remove(e.getKey());
                idleSinceByPlayer.remove(e.getKey());
                registryReleaseIfNotSettling(e.getKey(), rt.record.id());
            }
        }
        for (PlayerSeat seat : rt.engine.seats()) {
            if (!settlingPlayers.contains(seat.playerId())) {
                registryResetToLobby(seat.playerId(), rt.record.id());
            }
        }

        if (anyWin) {
            spawnWinParticles(rt);
        }
        notifyTableUpdated(rt.record.id());
    }

    private void settleRealPlayer(
            UUID roundId, SpinPlayerSettlement s, ActiveHold hold, String installId) {
        UUID playerId = s.playerId();
        UUID treasuryUuid = config.rouletteTreasuryUuid();
        UUID opUuid = hold.settlementOpUuid();
        long stakeMinor = hold.stakeMinor();
        long payoutMinor = Math.multiplyExact(s.totalPayoutCoins(), LoungeConfig.MINOR_PER_COIN);
        long netMinor = payoutMinor - stakeMinor;
        long nowMs = System.currentTimeMillis();

        settlingPlayers.add(playerId);
        long expectedGeneration = registryMarkSettlement(playerId);

        CompletableFuture<Void> settleFuture;
        if (payoutMinor == 0L) {
            settleFuture = ledger.captureHold(opUuid, "rl-cap", hold.holdOpId()).thenAccept(pay -> {
                if (!pay.ok()) {
                    persistPendingOp(
                            opUuid,
                            "rl-cap",
                            PendingOpKind.CAPTURE_HOLD,
                            playerId,
                            treasuryUuid,
                            stakeMinor,
                            hold.holdOpId(),
                            opUuid + "|rl-cap",
                            nowMs);
                }
            });
        } else if (payoutMinor == stakeMinor) {
            settleFuture = ledger.releaseHold(opUuid, "rl-rel", hold.holdOpId()).thenAccept(pay -> {
                if (!pay.ok()) {
                    persistPendingOp(
                            opUuid,
                            "rl-rel",
                            PendingOpKind.RELEASE_HOLD,
                            playerId,
                            treasuryUuid,
                            stakeMinor,
                            hold.holdOpId(),
                            opUuid + "|rl-rel",
                            nowMs);
                }
            });
        } else if (payoutMinor > stakeMinor) {
            long profitMinor = payoutMinor - stakeMinor;
            CompletableFuture<Void> relFuture = ledger.releaseHold(opUuid, "rl-rel", hold.holdOpId()).thenAccept(pay -> {
                if (!pay.ok()) {
                    persistPendingOp(
                            opUuid,
                            "rl-rel",
                            PendingOpKind.RELEASE_HOLD,
                            playerId,
                            treasuryUuid,
                            stakeMinor,
                            hold.holdOpId(),
                            opUuid + "|rl-rel",
                            nowMs);
                }
            });
            CompletableFuture<Void> winFuture = ledger.transfer(
                    opUuid, "rl-win", treasuryUuid, playerId, profitMinor, WIN_TRANSFER_REASON).thenAccept(pay -> {
                if (!pay.ok()) {
                    persistPendingOp(
                            opUuid,
                            "rl-win",
                            PendingOpKind.TREASURY_PAYOUT,
                            playerId,
                            treasuryUuid,
                            profitMinor,
                            "",
                            opUuid + "|rl-win",
                            nowMs);
                }
            });
            settleFuture = CompletableFuture.allOf(relFuture, winFuture);
        } else {
            // 0 < payoutMinor < stakeMinor: capture hold first, then transfer partial payout from treasury
            settleFuture = ledger.captureHold(opUuid, "rl-pcap", hold.holdOpId()).thenCompose(capPay -> {
                if (!capPay.ok()) {
                    persistPendingOp(
                            opUuid,
                            "rl-pcap",
                            PendingOpKind.ROULETTE_PARTIAL_SETTLE,
                            playerId,
                            treasuryUuid,
                            stakeMinor,
                            hold.holdOpId(),
                            opUuid + "|rl-pcap|payout=" + payoutMinor,
                            nowMs);
                    return CompletableFuture.completedFuture(null);
                }
                return ledger.transfer(
                        opUuid, "rl-ppay", treasuryUuid, playerId, payoutMinor, PARTIAL_TRANSFER_REASON)
                        .thenAccept(txPay -> {
                            if (!txPay.ok()) {
                                persistPendingOp(
                                        opUuid,
                                        "rl-ppay",
                                        PendingOpKind.TREASURY_PAYOUT,
                                        playerId,
                                        treasuryUuid,
                                        payoutMinor,
                                        "",
                                        opUuid + "|rl-ppay",
                                        nowMs);
                            }
                        });
            });
        }

        Runnable dbAndCache = () -> {
            try {
                db.recordRouletteSpin(playerId, s.playerName(), netMinor > 0L, payoutMinor, netMinor, nowMs);
            } catch (IOException ex) {
                if (plugin != null) {
                    plugin.getLogger().log(Level.WARNING, "Failed to record roulette spin stats for " + playerId, ex);
                }
            }
            refreshPlayerEconomyCacheSync(playerId);
        };

        CompletableFuture<Void> fullSettleFuture = settleFuture.handle((ignored, err) -> {
            if (err != null && plugin != null) {
                plugin.getLogger().log(Level.SEVERE, "Unexpected roulette settlement error round=" + roundId, err);
            }
            return null;
        }).thenCompose(ignored -> {
            CompletableFuture<Void> dbDone = new CompletableFuture<>();
            Runnable finishDb = () -> {
                try {
                    dbAndCache.run();
                } finally {
                    // Registry transition + settlingPlayers removal together (main thread in
                    // production; synchronous when plugin-less/shutting down). Never touch
                    // main-thread-only maps/engine state from this async thread.
                    Runnable registryFinish = () -> {
                        TableRuntime settleRt = installId == null ? null : runtimesByInstall.get(installId);
                        boolean stillSeated = settleRt != null
                                && installId.equals(playerToInstall.get(playerId))
                                && settleRt.engine.isSeated(playerId);
                        registryAfterSettlement(playerId, installId, expectedGeneration, stillSeated);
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
                    runOnMain(() -> notifyTableUpdated(installId));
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
        trackFuture(fullSettleFuture);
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

    // ---- Shutdown ----

    public void shutdown() {
        shuttingDown = true;
        for (TableRuntime rt : List.copyOf(runtimesByInstall.values())) {
            boolean decided = false;
            try {
                decided = rt.engine.phase() == Phase.SPINNING
                        && rt.activeRoundId != null && !rt.activeRoundHolds.isEmpty();
                if (decided) {
                    // Winning number is already decided: settle it deterministically instead of
                    // blanket-refunding locked holds. Tracked settle futures are awaited below.
                    completeSpin(rt);
                }
            } catch (RuntimeException ex) {
                if (plugin != null) {
                    plugin.getLogger().log(Level.WARNING,
                            "Roulette shutdown decided-settle failed for table " + rt.record.id(), ex);
                }
            }
            try {
                abortRuntimeSafely(rt, decided ? null : "サーバー停止のためルーレットラウンドを中断しました。");
            } catch (RuntimeException ex) {
                if (plugin != null) {
                    plugin.getLogger().log(Level.WARNING,
                            "Roulette shutdown abort failed for table " + rt.record.id(), ex);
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
        aimTablesByInstall.clear();
        aimTablesByWorld.clear();
        playerToInstall.clear();
        selectedChipCoinsByPlayer.clear();
        aimActionBarSuppressUntilMs.clear();
        for (RouletteTableVisuals vis : visualsByInstall.values()) {
            try {
                vis.despawn();
            } catch (RuntimeException ex) {
                if (plugin != null) {
                    plugin.getLogger().log(Level.WARNING, "Roulette shutdown visuals despawn failed", ex);
                }
            }
        }
        visualsByInstall.clear();
    }

    private void abortRuntimeSafely(TableRuntime rt, String reasonJp) {
        rt.countdownTicksRemaining = -1;
        rt.spinStartInFlight = false;
        UUID roundId = rt.activeRoundId;
        Map<UUID, ActiveHold> holds = new LinkedHashMap<>(rt.activeRoundHolds);
        rt.activeRoundId = null;
        rt.activeRoundHolds.clear();
        if (roundId != null) {
            activeSettlementsByRound.remove(roundId);
            reservedTreasuryByRound.remove(roundId);
        }

        if (rt.engine.phase() == Phase.SPINNING) {
            rt.engine.abortSpinRefundPractice();
        }
        for (PlayerSeat seat : rt.engine.seats()) {
            playerToInstall.remove(seat.playerId());
            registryReleaseIfNotSettling(seat.playerId(), rt.record.id());
            if (Bukkit.getServer() != null) {
                Player p = Bukkit.getPlayer(seat.playerId());
                if (p != null && p.isOnline() && reasonJp != null) {
                    LoungeTexts.sendWarn(p, reasonJp);
                }
            }
        }
        if (roundId != null && !holds.isEmpty()) {
            long nowMs = System.currentTimeMillis();
            List<CompletableFuture<Void>> futures = new ArrayList<>(holds.size());
            int idx = 0;
            for (Map.Entry<UUID, ActiveHold> entry : holds.entrySet()) {
                UUID pid = entry.getKey();
                ActiveHold hold = entry.getValue();
                String step = "rl-shut-" + (idx++);
                futures.add(ledger.releaseHold(roundId, step, hold.holdOpId()).thenAccept(pay -> {
                    if (!pay.ok()) {
                        persistPendingOp(
                                roundId,
                                step,
                                PendingOpKind.RELEASE_HOLD,
                                pid,
                                config.rouletteTreasuryUuid(),
                                hold.stakeMinor(),
                                hold.holdOpId(),
                                roundId + "|" + step,
                                nowMs);
                    }
                }));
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

    // ---- Snapshot Builder for Companion FLR1 ----

    /** Latest banner sequence assigned to this viewer (0 when none has been sent yet). */
    public int currentBannerSeq(UUID playerId) {
        AtomicInteger seq = playerId == null ? null : bannerSeqByPlayer.get(playerId);
        return seq == null ? 0 : seq.get();
    }

    public WireSnapshot buildSnapshotForViewer(
            InstallationRecord rec, Player viewer, String bannerOverride, String eventKindOverride) {
        if (rec == null || viewer == null) {
            return WireSnapshot.closed("");
        }
        UUID viewerId = viewer.getUniqueId();
        TableRuntime rt = getOrCreateRuntime(rec);
        RouletteTableEngine eng = rt.engine;
        PlayerSeat viewerSeat = eng.seat(viewerId).orElse(null);

        boolean owner = viewerId.equals(rec.owner()) || viewer.hasPermission("fugu.lounge.admin");
        boolean practiceMode = viewerSeat == null || viewerSeat.practiceMode();
        long balMinor = cachedRealBalanceMinor.getOrDefault(viewerId, 0L);
        long dailyLimMinor = config.rouletteDailyWagerLimitMinor();
        long dailyRemMinor = Math.multiplyExact(cachedDailyRemainingCoins(viewerId), LoungeConfig.MINOR_PER_COIN);
        long maxSpinMinor = config.rouletteMaxSpinWagerMinor();

        long viewerTotalBets = viewerSeat != null ? viewerSeat.totalStagedCoins() : 0L;
        long viewerLastPay = viewerSeat != null ? viewerSeat.lastPayoutCoins() : 0L;
        long viewerLastNet = viewerSeat != null ? viewerSeat.lastNetCoins() : 0L;
        boolean canRebet = viewerSeat != null
                && eng.phase() != Phase.SPINNING
                && !rt.spinStartInFlight
                && !viewerSeat.lastSpinBets().isEmpty();
        boolean canUndo = viewerSeat != null
                && eng.phase() != Phase.SPINNING
                && !rt.spinStartInFlight
                && !viewerSeat.undoStackSnapshot().isEmpty();
        boolean canDouble = viewerSeat != null
                && eng.phase() != Phase.SPINNING
                && !rt.spinStartInFlight
                && viewerTotalBets > 0L
                && viewerTotalBets * 2L <= eng.maxSpinCoins();

        int winNum = eng.phase() == Phase.BETTING ? -1 : eng.activeWinningNumber();
        Map<String, Long> viewerBets = viewerSeat != null ? viewerSeat.stagedBets() : Map.of();
        Map<String, Long> othersBets = new LinkedHashMap<>();
        for (PlayerSeat seat : eng.seats()) {
            if (!seat.playerId().equals(viewerId)) {
                for (Map.Entry<String, Long> e : seat.stagedBets().entrySet()) {
                    othersBets.merge(e.getKey(), e.getValue(), Long::sum);
                }
            }
        }
        Set<String> allSpots = new LinkedHashSet<>(viewerBets.keySet());
        allSpots.addAll(othersBets.keySet());
        List<SpotBetView> betViews = new ArrayList<>(allSpots.size());
        for (String spotId : allSpots) {
            long mine = viewerBets.getOrDefault(spotId, 0L);
            long others = othersBets.getOrDefault(spotId, 0L);
            boolean winningSpot = eng.phase() == Phase.RESULT
                    && RouletteWheel.isValidPocket(winNum)
                    && RouletteBetSpot.findById(spotId).map(s -> s.covers(winNum)).orElse(false);
            betViews.add(new SpotBetView(spotId, mine, others, winningSpot));
        }

        List<RouletteSeatView> seatViews = new ArrayList<>(eng.seatCount());
        for (PlayerSeat seat : eng.seats()) {
            seatViews.add(new RouletteSeatView(
                    seat.name(),
                    seat.playerId().equals(viewerId),
                    seat.practiceMode(),
                    seat.ready(),
                    seat.totalStagedCoins(),
                    seat.lastPayoutCoins(),
                    seat.lastNetCoins()));
        }

        String banner = (bannerOverride != null && !bannerOverride.isBlank())
                ? bannerOverride
                : rt.lastBannerJp;
        String evKind = (eventKindOverride != null && !eventKindOverride.isBlank())
                ? eventKindOverride
                : rt.lastEventKind;
        int seq = bannerSeqByPlayer
                .computeIfAbsent(viewerId, k -> new AtomicInteger(0))
                .incrementAndGet();

        return new WireSnapshot(
                true,
                rec.id(),
                rec.type().displayName(),
                rec.feltTheme().name(),
                owner,
                practiceMode,
                eng.phase().name(),
                eng.roundNumber(),
                rt.countdownSecondsRemaining(),
                rt.spinElapsedTicks,
                rt.spinTotalTicks,
                eng.activeSpinSeed(),
                winNum,
                balMinor,
                viewerSeat != null ? viewerSeat.practiceChips() : config.roulettePracticeStartingChips(),
                dailyRemMinor,
                dailyLimMinor,
                maxSpinMinor,
                viewerTotalBets,
                viewerLastPay,
                viewerLastNet,
                canRebet,
                canUndo,
                canDouble,
                viewerSeat != null && viewerSeat.ready(),
                banner,
                seq,
                evKind,
                betViews,
                seatViews,
                eng.history(),
                eng.hotNumbers(5),
                eng.coldNumbers(5));
    }

    // ---- Internal Helpers ----

    private TableRuntime getOrCreateRuntime(InstallationRecord rec) {
        TableRuntime rt = runtimesByInstall.computeIfAbsent(
                rec.id(),
                id -> new TableRuntime(
                        rec,
                        Math.max(100L, config.rouletteMaxSpinWagerMinor() / LoungeConfig.MINOR_PER_COIN),
                        config.roulettePracticeStartingChips()));
        upsertAimTableCache(rec);
        return rt;
    }

    private void upsertAimTableCache(InstallationRecord rec) {
        if (rec == null || rec.id() == null) {
            return;
        }
        CachedTableAimEntry prev = aimTablesByInstall.get(rec.id());
        if (prev != null && !Objects.equals(prev.record().world(), rec.world())) {
            removeFromWorldAimCache(prev.record().world(), rec.id());
        }
        Vec3 center = LoungeGeometry.rouletteTableCenter(rec.origin(), rec.facing());
        CachedTableAimEntry entry = new CachedTableAimEntry(rec, center);
        aimTablesByInstall.put(rec.id(), entry);
        if (rec.world() != null) {
            aimTablesByWorld
                    .computeIfAbsent(rec.world(), w -> new LinkedHashMap<>())
                    .put(rec.id(), entry);
        }
    }

    private void removeAimTableCache(String installId) {
        if (installId == null) {
            return;
        }
        CachedTableAimEntry prev = aimTablesByInstall.remove(installId);
        if (prev != null) {
            removeFromWorldAimCache(prev.record().world(), installId);
        }
    }

    private void removeFromWorldAimCache(String worldName, String installId) {
        if (worldName == null || installId == null) {
            return;
        }
        Map<String, CachedTableAimEntry> perWorld = aimTablesByWorld.get(worldName);
        if (perWorld != null) {
            perWorld.remove(installId);
            if (perWorld.isEmpty()) {
                aimTablesByWorld.remove(worldName);
            }
        }
    }

    private void maybeStartMultiplayerCountdown(TableRuntime rt) {
        if (rt.engine.seatCount() >= 2 && rt.countdownTicksRemaining < 0 && hasAnyStagedBets(rt.engine)) {
            rt.countdownTicksRemaining = config.rouletteCountdownSeconds() * 20;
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
        return rt != null && (rt.spinStartInFlight || rt.engine.isPlayerLockedInSpin(playerId));
    }

    private long cachedRealBalanceCoins(UUID playerId) {
        return cachedRealBalanceMinor.getOrDefault(playerId, 0L) / LoungeConfig.MINOR_PER_COIN;
    }

    private long cachedDailyRemainingCoins(UUID playerId) {
        String today = currentJstDayKey();
        long limitMinor = config.rouletteDailyWagerLimitMinor();
        long usedMinor = today.equals(cachedDailyDayKey.get(playerId))
                ? cachedDailyWagerMinor.getOrDefault(playerId, 0L)
                : 0L;
        return Math.max(0L, (limitMinor - usedMinor) / LoungeConfig.MINOR_PER_COIN);
    }

    private void refreshPlayerEconomyCacheAsync(UUID playerId, String installId) {
        if (plugin != null && plugin.isEnabled() && Bukkit.getServer() != null) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                refreshPlayerEconomyCacheSync(playerId);
                runOnMain(() -> notifyTableUpdated(installId));
            });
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
            long used = db.getRouletteDailyWagerMinor(playerId, dayKey);
            cachedDailyDayKey.put(playerId, dayKey);
            cachedDailyWagerMinor.put(playerId, used);
        } catch (IOException ignored) {
        }
    }

    private void releaseLockedHoldsRollback(UUID roundId, List<ActiveHold> lockedHolds) {
        long nowMs = System.currentTimeMillis();
        for (int i = 0; i < lockedHolds.size(); i++) {
            ActiveHold hold = lockedHolds.get(i);
            String step = "rl-abort-" + i;
            CompletableFuture<Void> relFuture = ledger.releaseHold(roundId, step, hold.holdOpId()).whenComplete((pay, err) -> {
                if (err != null || pay == null || !pay.ok()) {
                    persistPendingOp(
                            roundId,
                            step,
                            PendingOpKind.RELEASE_HOLD,
                            hold.playerUuid() != null ? hold.playerUuid() : new UUID(0L, 0L),
                            config.rouletteTreasuryUuid(),
                            hold.stakeMinor(),
                            hold.holdOpId(),
                            roundId + "|" + step,
                            nowMs);
                }
            }).thenAccept(ignored -> {});
            trackFuture(relFuture);
        }
    }

    private void revertDailyWagerAsync(Map<UUID, ActiveHold> holdsByPlayer) {
        if (holdsByPlayer == null || holdsByPlayer.isEmpty()) {
            return;
        }
        for (Map.Entry<UUID, ActiveHold> e : holdsByPlayer.entrySet()) {
            decrementCachedDailyWager(e.getKey(), e.getValue().dayKey(), e.getValue().stakeMinor());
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

    private void revertDailyWagerSync(Map<UUID, ActiveHold> holdsByPlayer) {
        if (holdsByPlayer == null || holdsByPlayer.isEmpty()) {
            return;
        }
        for (Map.Entry<UUID, ActiveHold> e : holdsByPlayer.entrySet()) {
            decrementCachedDailyWager(e.getKey(), e.getValue().dayKey(), e.getValue().stakeMinor());
        }
        revertDailyWagerDbOnly(holdsByPlayer);
    }

    private void revertDailyWagerDbOnly(Map<UUID, ActiveHold> holdsByPlayer) {
        long nowMs = System.currentTimeMillis();
        for (Map.Entry<UUID, ActiveHold> e : holdsByPlayer.entrySet()) {
            try {
                db.addRouletteDailyWagerMinor(
                        e.getKey(), e.getValue().dayKey(), -e.getValue().stakeMinor(), nowMs);
            } catch (IOException ignored) {
            }
        }
    }

    private void decrementCachedDailyWager(UUID playerId, String dayKey, long stakeMinor) {
        if (dayKey != null && dayKey.equals(cachedDailyDayKey.get(playerId))) {
            cachedDailyWagerMinor.computeIfPresent(playerId, (k, v) -> Math.max(0L, v - stakeMinor));
        }
    }

    private void failSpinStartOnMain(TableRuntime rt, String messageLegacy, String eventKind) {
        if (!runOnMain(() -> failSpinStart(rt, messageLegacy, eventKind))) {
            rt.spinStartInFlight = false;
        }
    }

    private void failSpinStart(TableRuntime rt, String messageLegacy, String eventKind) {
        rt.spinStartInFlight = false;
        rt.lastBannerJp = messageLegacy.replaceAll("§.", "");
        rt.lastEventKind = eventKind;
        for (PlayerSeat seat : rt.engine.seats()) {
            if (seat.pendingLeave()) {
                rt.engine.unseatPlayer(seat.playerId());
                playerToInstall.remove(seat.playerId());
                idleSinceByPlayer.remove(seat.playerId());
                registryReleaseIfNotSettling(seat.playerId(), rt.record.id());
                continue;
            }
            if (Bukkit.getServer() != null) {
                Player p = Bukkit.getPlayer(seat.playerId());
                if (p != null && p.isOnline()) {
                    p.sendMessage(messageLegacy);
                }
            }
        }
        boolean anyStaged = false;
        for (PlayerSeat seat : rt.engine.seats()) {
            if (seat.totalStagedCoins() > 0L) {
                anyStaged = true;
                break;
            }
        }
        if (!anyStaged) {
            rt.countdownTicksRemaining = -1;
        }
        syncIdlePropsAndStatus(rt);
        notifyTableUpdated(rt.record.id());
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
                plugin.getLogger().log(Level.SEVERE, "Failed to persist roulette pending op " + rec.opId(), ex);
            }
        }
    }

    private void syncIdlePropsAndStatus(TableRuntime rt) {
        RouletteTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis == null) {
            return;
        }
        long totalBets = totalStagedBetUnits(rt.engine);
        int winNum = rt.engine.phase() == Phase.RESULT ? rt.engine.activeWinningNumber() : -1;
        vis.syncProps(aggregateSpotTotals(rt.engine), totalBets, winNum);
        vis.setStatus(statusComponent(rt));
    }

    private void notifyTableUpdated(String installId) {
        onTableUpdated.accept(installId);
    }

    private void sendSettlementSummaryChat(SpinPlayerSettlement s, int roundNumber, int winNum) {
        if (Bukkit.getServer() == null) {
            return;
        }
        Player p = Bukkit.getPlayer(s.playerId());
        if (p == null || !p.isOnline()) {
            return;
        }
        String modeTag = s.practiceMode() ? "[練習]" : "[本番]";
        String unit = s.practiceMode() ? "チップ" : "コイン";
        String pocketJp = RouletteWheel.pocketLabelJp(winNum);
        String sign = s.netCoins() > 0L ? "+" : "";
        NamedTextColor color = s.netCoins() > 0L
                ? NamedTextColor.GREEN
                : (s.netCoins() == 0L ? NamedTextColor.YELLOW : NamedTextColor.GRAY);
        LoungeTexts.send(
                p,
                modeTag + " #" + roundNumber + " 当選: " + pocketJp
                        + " | ベット: " + s.totalStakeCoins() + unit
                        + " | 配当: " + s.totalPayoutCoins() + unit
                        + " (" + sign + s.netCoins() + unit + ")",
                color);
    }

    private void playTableSound(TableRuntime rt, Supplier<Sound> soundSupplier, float vol, float pitch) {
        if (Bukkit.getServer() == null || soundSupplier == null) {
            return;
        }
        RouletteTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis == null) {
            return;
        }
        Location center = vis.tableCenterLocation();
        if (center != null && center.getWorld() != null) {
            Sound sound = soundSupplier.get();
            if (sound != null) {
                center.getWorld().playSound(center, sound, SoundCategory.PLAYERS, vol, pitch);
            }
        }
    }

    private void spawnWinParticles(TableRuntime rt) {
        RouletteTableVisuals vis = visualsByInstall.get(rt.record.id());
        if (vis == null) {
            return;
        }
        Location center = vis.tableCenterLocation();
        if (center == null) {
            return;
        }
        World world = center.getWorld();
        if (world == null) {
            return;
        }
        world.spawnParticle(
                Particle.DUST,
                center.clone().add(0.0, 0.30, 0.0),
                20,
                0.75,
                0.20,
                0.40,
                0.0,
                WIN_GOLD_DUST);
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

    private static Component idleStatusComponent() {
        return Component.text("ヨーロピアンルーレット", NamedTextColor.GOLD, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text("右クリックで参加 (0-36)", NamedTextColor.GRAY));
    }

    private static Component statusComponent(TableRuntime rt) {
        RouletteTableEngine eng = rt.engine;
        String header = switch (eng.phase()) {
            case BETTING -> rt.countdownTicksRemaining > 0
                    ? "ルーレット — 開始まで " + rt.countdownSecondsRemaining() + "秒"
                    : "ルーレット — ベット受付中 (" + eng.seatCount() + "/6)";
            case SPINNING -> "ルーレット — 回転中! (#" + eng.roundNumber() + ")";
            case RESULT -> "当選: " + RouletteWheel.pocketLabelJp(eng.activeWinningNumber());
        };
        NamedTextColor headerColor = switch (eng.phase()) {
            case BETTING -> NamedTextColor.GOLD;
            case SPINNING -> NamedTextColor.YELLOW;
            case RESULT -> {
                int w = eng.activeWinningNumber();
                yield RouletteWheel.isGreen(w)
                        ? NamedTextColor.GREEN
                        : (RouletteWheel.isRed(w) ? NamedTextColor.RED : NamedTextColor.WHITE);
            }
        };
        long totalBets = totalStagedBetUnits(eng);
        String sub = totalBets > 0L
                ? "テーブル合計ベット: " + totalBets
                : "着席: " + eng.seatCount() + "/6名";
        return Component.text(header, headerColor, TextDecoration.BOLD)
                .append(Component.newline())
                .append(Component.text(sub, NamedTextColor.GRAY));
    }

    private static void playPlayerSound(Player player, Supplier<Sound> soundSupplier, float vol, float pitch) {
        if (Bukkit.getServer() == null || player == null || !player.isOnline() || soundSupplier == null) {
            return;
        }
        Location loc = player.getLocation();
        if (loc != null) {
            Sound sound = soundSupplier.get();
            if (sound != null) {
                player.playSound(loc, sound, SoundCategory.PLAYERS, vol, pitch);
            }
        }
    }

    public static Map<String, Long> aggregateSpotTotals(RouletteTableEngine engine) {
        if (engine == null) {
            return Map.of();
        }
        Map<String, Long> totals = new LinkedHashMap<>();
        for (PlayerSeat seat : engine.seats()) {
            for (Map.Entry<String, Long> e : seat.stagedBets().entrySet()) {
                Long amount = e.getValue();
                if (amount != null && amount > 0L) {
                    totals.merge(e.getKey(), amount, Math::addExact);
                }
            }
        }
        return totals;
    }

    private static long totalStagedBetUnits(RouletteTableEngine eng) {
        long total = 0L;
        for (PlayerSeat seat : eng.seats()) {
            total += seat.totalStagedCoins();
        }
        return total;
    }

    private static boolean hasAnyStagedBets(RouletteTableEngine eng) {
        for (PlayerSeat seat : eng.seats()) {
            if (seat.totalStagedCoins() > 0L) {
                return true;
            }
        }
        return false;
    }

    private static double normalizeDeg(double deg) {
        double mod = deg % 360.0;
        return mod < 0.0 ? mod + 360.0 : mod;
    }

    public static String currentJstDayKey() {
        return LocalDate.now(JST).toString();
    }
}
