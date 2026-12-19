package dev.fugu.qol.feature.loader;

import dev.fugu.qol.ChunkActivationGuard;
import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Q-22 FuelChunkLoader persistence and state machine (§4.3, §4.5).
 *
 * <p>All QoL-side writes run as single transactions on the {@link QolDatabase} writer and every
 * loader update is a strict CAS on {@code (loader_id, status, runtime_gen, checkpoint_seq)}.
 * {@code chunk_loaders} has the 9 spec states, {@code pending_loader_returns} the 6 spec states;
 * the DB CHECK keeps {@code remaining_ms = 0} for RESERVED/OUT_OF_FUEL/REMOVING_PENDING_WORLD/REMOVED,
 * {@code > 0} for ACTIVATING/ACTIVE/PAUSED_*, capped at 72h ({@code 259200000}).
 *
 * <p>Entry contract for the (later-wired) Bukkit listener, in order: protection at HIGH, then for
 * {@code LOADER_BREAK} at HIGHEST first {@code event.setCancelled(true)} (see
 * {@link #evaluateBreakEntry}), then {@link #reserveBreak} (one TX: {@code qol_ops(APPLYING)} +
 * {@code pending_loader_returns(LOCKED_PENDING_WORLD_SAVE)} + in-memory exclusive lock), then main
 * thread re-verification, physical removal, then {@link #applyBreakSavePoint1}. Save point 2 is the
 * next-restart Stage A {@link #stageAUnlock}; claiming is owner-only via {@link #reserveClaim}.
 * Caller-thread world effects (item consumption, block/PDC changes, ticket issue/removal) are
 * performed through the main-thread ports between the async steps, exactly as in §4.3.
 */
public final class FuelChunkLoaderService {

    private static final Logger LOGGER = Logger.getLogger(FuelChunkLoaderService.class.getName());

    public static final String LOADER_ID_KEY = "fuguqol:loader_id";
    public static final String LOADER_POS_KEY = "fuguqol:loader_pos";
    public static final String LOADER_ITEM_KEY = "fuguqol:chunk_loader_item";
    public static final long TTL_MS = 10_000L;
    public static final long CHECKPOINT_INTERVAL_MS = 30_000L;
    public static final long MAX_FUEL_MS = QolConfig.MAX_FUEL_MS; // 259_200_000 (72h)

    public enum LoaderStatus {
        RESERVED,
        OUT_OF_FUEL,
        ACTIVATING,
        ACTIVE,
        PAUSED_EMPTY,
        PAUSED_SHUTDOWN,
        REMOVING_PENDING_WORLD,
        REVIEW_REQUIRED,
        REMOVED
    }

    public enum ReturnStatus {
        LOCKED_PENDING_WORLD_SAVE,
        PENDING_CLAIM,
        CLAIMING,
        CLAIMED,
        VOIDED_MANUAL,
        REVIEW_REQUIRED
    }

    public enum PauseCause {
        EMPTY_EXIT,
        SHUTDOWN,
        OTHER
    }

    public record LoaderRow(
            String loaderId,
            UUID ownerUuid,
            UUID worldUuid,
            String worldFolderRelpath,
            int chunkX,
            int chunkZ,
            int blockX,
            int blockY,
            int blockZ,
            String status,
            long remainingMs,
            long runtimeGen,
            long checkpointSeq,
            Long breakGameTime,
            String lastOpId,
            long createdMs,
            long updatedMs) {}

    public record ReturnRow(
            String claimId,
            String loaderId,
            UUID ownerUuid,
            String status,
            long claimGen,
            String claimOpId,
            long createdMs,
            long updatedMs) {}

    public record PlaceReservation(boolean reserved, String reason, String loaderId, String opId) {}

    public record RefuelReservation(
            boolean reserved, String reason, String loaderId, String opId,
            String expectedStatus, long expectedRuntimeGen, long expectedCheckpointSeq, long remainingMsBefore) {}

    public record RefuelApplyResult(
            boolean applied, String reason, String newStatus, long newRemainingMs, long newCheckpointSeq) {}

    public record BreakReservation(
            boolean reserved, String reason, String loaderId, String opId, String claimId,
            String expectedStatus, long expectedRuntimeGen, long expectedCheckpointSeq,
            long remainingMsBefore, UUID ownerUuid) {}

    public record ClaimReservation(
            boolean reserved, String reason, String claimId, String opId, long claimGenBefore, long claimGenAfter) {}

    public record CheckpointResult(
            boolean applied, String reason, String newStatus, long newRemainingMs, long newCheckpointSeq) {}

    public record PauseResult(
            boolean applied, String reason, String newStatus, long newRuntimeGen, long newCheckpointSeq) {}

    public record ReservedSweepResult(List<String> releasedLoaderIds, List<String> quarantinedLoaderIds) {}

    public record ActivationOutcome(String loaderId, String outcome, String detail, String loaderStatus) {}

    public record BreakEntryDecision(boolean cancelEvent, boolean allowed, String reason) {}

    public record PlaceEntryDecision(boolean cancelEvent, boolean allowed, String reason) {}

    public record RefuelEntryDecision(boolean cancelEvent, boolean allowed, String reason) {}

    /** Stage A static-disk observation for save point 2 (§4.3 (4), strict AND predicate). */
    public record StageAObservation(
            boolean readable, boolean blockIsLodestone, boolean chunkPdcReadable, String pdcLoaderId, String pdcLoaderPos) {}

    private final QolDatabase db;
    private final Supplier<QolConfig> configSupplier;
    private final ChunkActivationGuard guard;
    private final LoaderProtectionPort protection;
    /**
     * Main-thread executor for every Paper API / {@link LoaderWorldPort} call that follows an
     * async DB completion (writer-thread callbacks must never touch Bukkit state). Production
     * injects the plugin scheduler executor; the legacy constructor defaults to {@code Runnable::run}
     * (tests / already-main callers run inline).
     */
    private final Executor mainThreadExecutor;
    /**
     * Shared whole-ledger apply-started registry (injected by the plugin entry point so loader
     * ops join shutdown convergence directly by op id). Legacy constructors create a private
     * registry; {@link #markApplyStarted(String, String)} keeps the loader-id local set and this
     * registry in sync.
     */
    private final ApplyStartedRegistry applyStartedRegistry;

    /** Per-loader DB-op slot owner token (reservation op id, or "" for legacy untokened acquires). */
    private final Map<String, String> dbOpOwnerByLoader = new ConcurrentHashMap<>();
    private final Set<String> applyStartedLoaders = ConcurrentHashMap.newKeySet();
    private final Map<String, Integer> activationAttempts = new HashMap<>();
    private volatile boolean shuttingDown;
    private volatile PauseCause lastPauseCause = PauseCause.EMPTY_EXIT;
    private volatile long activationDeadlineMs = 5_000L;

    public FuelChunkLoaderService(
            QolDatabase db, QolConfig config, ChunkActivationGuard guard, LoaderProtectionPort protection) {
        this(db, config == null ? null : (Supplier<QolConfig>) () -> config, guard, protection, Runnable::run);
    }

    public FuelChunkLoaderService(
            QolDatabase db, Supplier<QolConfig> configSupplier, ChunkActivationGuard guard, LoaderProtectionPort protection) {
        this(db, configSupplier, guard, protection, Runnable::run);
    }

    public FuelChunkLoaderService(
            QolDatabase db, Supplier<QolConfig> configSupplier, ChunkActivationGuard guard,
            LoaderProtectionPort protection, Executor mainThreadExecutor) {
        this(db, configSupplier, guard, protection, mainThreadExecutor, null);
    }

    /** Snapshot-config form of {@link #FuelChunkLoaderService(QolDatabase, Supplier, ChunkActivationGuard, LoaderProtectionPort, Executor, ApplyStartedRegistry)}. */
    public FuelChunkLoaderService(
            QolDatabase db, QolConfig config, ChunkActivationGuard guard,
            LoaderProtectionPort protection, Executor mainThreadExecutor, ApplyStartedRegistry applyStartedRegistry) {
        this(db, config == null ? null : (Supplier<QolConfig>) () -> config, guard, protection,
                mainThreadExecutor, applyStartedRegistry);
    }

    /**
     * Full wiring: injects the shared whole-ledger {@link ApplyStartedRegistry} (production
     * passes the plugin-owned instance so place/refuel/break/claim marks reach shutdown
     * convergence by op id). A {@code null} registry creates a service-private one.
     */
    public FuelChunkLoaderService(
            QolDatabase db, Supplier<QolConfig> configSupplier, ChunkActivationGuard guard,
            LoaderProtectionPort protection, Executor mainThreadExecutor, ApplyStartedRegistry applyStartedRegistry) {
        this.db = Objects.requireNonNull(db, "db");
        this.configSupplier = configSupplier != null ? configSupplier : QolConfig::allDisabled;
        this.guard = Objects.requireNonNull(guard, "guard");
        this.protection = protection != null ? protection : LoaderProtectionPort.failClosed();
        this.mainThreadExecutor = mainThreadExecutor != null ? mainThreadExecutor : Runnable::run;
        this.applyStartedRegistry = applyStartedRegistry != null ? applyStartedRegistry : new ApplyStartedRegistry();
    }

    /** The shared apply-started registry backing this service (never null). */
    public ApplyStartedRegistry applyStartedRegistry() {
        return applyStartedRegistry;
    }

    private QolConfig cfg() {
        QolConfig current = null;
        try {
            current = configSupplier.get();
        } catch (Throwable ignored) {
            current = null;
        }
        return current == null ? QolConfig.allDisabled() : current;
    }

    /** Runs {@code task} on the main thread via the injected executor (writer callbacks hop here). */
    void runOnMain(Runnable task) {
        mainThreadExecutor.execute(task);
    }

    public Executor mainThreadExecutor() {
        return mainThreadExecutor;
    }

    // ---- static helpers ----

    public static int chunkCoord(int blockCoord) {
        return Math.floorDiv(blockCoord, 16);
    }

    public static String formatPos(int x, int y, int z) {
        return x + "," + y + "," + z;
    }

    /** Strict {@code "<x>,<y>,<z>"} parse; returns null for any malformed value. */
    public static int[] parsePos(String pos) {
        if (pos == null) {
            return null;
        }
        String[] parts = pos.split(",", -1);
        if (parts.length != 3) {
            return null;
        }
        try {
            return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2])};
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** Every state except REMOVED occupies quota and is break/place protected (incl. REMOVING_*). */
    public static boolean isProtectedStatus(String status) {
        return status != null && !LoaderStatus.REMOVED.name().equals(status);
    }

    public static boolean isProtectedStatus(LoaderStatus status) {
        return status != null && status != LoaderStatus.REMOVED;
    }

    public static boolean isCheckpointDue(long lastCheckpointMs, long nowMs) {
        return nowMs - lastCheckpointMs >= CHECKPOINT_INTERVAL_MS;
    }

    /**
     * Break entry decision (§4.3): a loader coordinate is always cancelled at entry — for an owner/OP
     * to run the reservation-first flow, and for everyone else as protection.
     */
    public static BreakEntryDecision evaluateBreakEntry(
            LoaderRow row, UUID actorUuid, boolean actorIsOp, boolean hasUnfinishedOp) {
        if (row == null || !isProtectedStatus(row.status())) {
            return new BreakEntryDecision(false, false, "NOT_A_LOADER");
        }
        if (LoaderStatus.REVIEW_REQUIRED.name().equals(row.status())) {
            return new BreakEntryDecision(true, false, "REVIEW_REQUIRED");
        }
        if (hasUnfinishedOp) {
            return new BreakEntryDecision(true, false, "OP_IN_FLIGHT");
        }
        if (actorIsOp || (actorUuid != null && actorUuid.equals(row.ownerUuid()))) {
            return new BreakEntryDecision(true, true, "OK");
        }
        return new BreakEntryDecision(true, false, "PROTECTION_NON_OWNER");
    }

    /**
     * Place entry decision: once the held item is judged a real loader item, vanilla placement is
     * cancelled in ALL cases (protected coordinate/chunk, unknown protection, any cap reached) so
     * the tagged lodestone can never fall through to a plain vanilla lodestone placement. Only a
     * proven-unowned, in-quota placement proceeds to the reservation flow.
     */
    public static PlaceEntryDecision evaluatePlaceEntry(
            boolean loaderItem, LoaderProtectionPort protection, UUID worldUuid, int x, int y, int z,
            LoaderRow existingAtBlock, LoaderRow existingAtChunk, long ownerActiveCount, long totalActiveCount,
            QolConfig config) {
        if (!loaderItem) {
            return new PlaceEntryDecision(false, false, "NOT_LOADER_ITEM");
        }
        if (existingAtBlock != null && isProtectedStatus(existingAtBlock.status())) {
            return new PlaceEntryDecision(true, false, "PROTECTED_COORDINATE");
        }
        if (existingAtChunk != null && isProtectedStatus(existingAtChunk.status())) {
            return new PlaceEntryDecision(true, false, "PROTECTED_CHUNK");
        }
        if (protection == null || !protection.isProvenUnowned(worldUuid, x, y, z)) {
            return new PlaceEntryDecision(true, false, "PROTECTION_UNKNOWN");
        }
        if (totalActiveCount >= config.loaderMaxTotal()) {
            return new PlaceEntryDecision(true, false, "TOTAL_CAP");
        }
        if (ownerActiveCount >= config.loaderMaxPerPlayer()) {
            return new PlaceEntryDecision(true, false, "PER_PLAYER_CAP");
        }
        if (config.loaderMaxPerChunk() <= 0) {
            return new PlaceEntryDecision(true, false, "PER_CHUNK_CAP");
        }
        return new PlaceEntryDecision(true, true, "OK");
    }

    /** Refuel entry decision: allowed statuses only, fuel present, and the 72h cap must not be exceeded. */
    public static RefuelEntryDecision evaluateRefuelEntry(
            LoaderRow row, Long fuelMs, long capMs, boolean hasUnfinishedOp) {
        if (row == null || !isProtectedStatus(row.status())) {
            return new RefuelEntryDecision(false, false, "NOT_A_LOADER");
        }
        String status = row.status();
        if (!LoaderStatus.OUT_OF_FUEL.name().equals(status)
                && !LoaderStatus.PAUSED_EMPTY.name().equals(status)
                && !LoaderStatus.ACTIVE.name().equals(status)) {
            return new RefuelEntryDecision(false, false, "STATUS_NOT_REFUELABLE");
        }
        if (fuelMs == null || fuelMs <= 0L) {
            return new RefuelEntryDecision(false, false, "NOT_FUEL");
        }
        if (hasUnfinishedOp) {
            return new RefuelEntryDecision(false, false, "OP_IN_FLIGHT");
        }
        if (row.remainingMs() + fuelMs > Math.min(capMs, MAX_FUEL_MS)) {
            return new RefuelEntryDecision(false, false, "FUEL_CAP_EXCEEDED");
        }
        return new RefuelEntryDecision(true, true, "OK");
    }

    /**
     * Save point 2 strict AND (§4.3 (4)): the coordinate is not {@code minecraft:lodestone} <em>and</em>
     * both chunk-PDC ownership traces ({@code fuguqol:loader_id} and the matching {@code loader_pos})
     * are absent, with every input legitimately readable. Any remnant, half-remnant or unreadable
     * input fails closed to REVIEW_REQUIRED.
     */
    public static boolean stageAAllowsUnlock(StageAObservation observation, String loaderId, int x, int y, int z) {
        return observation != null
                && observation.readable()
                && observation.chunkPdcReadable()
                && !observation.blockIsLodestone()
                && observation.pdcLoaderId() == null
                && observation.pdcLoaderPos() == null;
    }

    // ---- in-memory serialisation (§4.3 (2): bidirectional main-thread exclusivity) ----

    /** Acquires the per-loader DB-op slot (checkpoint vs refuel/break/pause). False while busy. */
    public boolean tryAcquireDbOp(String loaderId) {
        return tryAcquireDbOp(loaderId, "");
    }

    /**
     * Tokened acquire: the slot is owned by {@code token} (a refuel reservation holds it from
     * reservation time under its op id, so checkpoints/pauses cannot interleave before apply).
     * Re-acquiring with the same token is a no-op success; any other owner fails.
     */
    public boolean tryAcquireDbOp(String loaderId, String token) {
        if (loaderId == null) {
            return false;
        }
        String ownerToken = token == null ? "" : token;
        String existing = dbOpOwnerByLoader.putIfAbsent(loaderId, ownerToken);
        return existing == null || existing.equals(ownerToken);
    }

    public void releaseDbOp(String loaderId) {
        if (loaderId != null) {
            dbOpOwnerByLoader.remove(loaderId);
        }
    }

    /** Releases the slot only when {@code token} still owns it (never steals another op's slot). */
    public void releaseDbOp(String loaderId, String token) {
        if (loaderId != null) {
            dbOpOwnerByLoader.remove(loaderId, token == null ? "" : token);
        }
    }

    public boolean isDbBusy(String loaderId) {
        return loaderId != null && dbOpOwnerByLoader.containsKey(loaderId);
    }

    public String dbOpOwner(String loaderId) {
        return loaderId == null ? null : dbOpOwnerByLoader.get(loaderId);
    }

    /** Marks the physical apply started (item consumed / block being removed). Blocks TTL rollback. */
    public void markApplyStarted(String loaderId) {
        if (loaderId != null) {
            applyStartedLoaders.add(loaderId);
            applyStartedRegistry.markApplyStarted(loaderId);
        }
    }

    /**
     * Marks the physical apply started for one reservation op: the local loader-id set (TTL
     * sweep) and the shared registry by {@code opId} (shutdown convergence) are both recorded
     * immediately before the irreversible physical step. With no op id the loader id itself is
     * registered, matching the legacy form.
     */
    public void markApplyStarted(String loaderId, String opId) {
        if (loaderId != null) {
            applyStartedLoaders.add(loaderId);
        }
        if (opId != null && !opId.isBlank()) {
            applyStartedRegistry.markApplyStarted(opId);
        } else if (loaderId != null) {
            applyStartedRegistry.markApplyStarted(loaderId);
        }
    }

    public boolean hasApplyStarted(String loaderId) {
        return loaderId != null && applyStartedLoaders.contains(loaderId);
    }

    /** Shared-registry view by op id (shutdown convergence / command claim path). */
    public boolean hasApplyStartedOp(String opId) {
        return applyStartedRegistry.hasApplyStarted(opId);
    }

    private void clearApplyStarted(String loaderId) {
        clearApplyStarted(loaderId, null);
    }

    private void clearApplyStarted(String loaderId, String opId) {
        if (loaderId != null) {
            applyStartedLoaders.remove(loaderId);
            applyStartedRegistry.clearApplyStarted(loaderId);
        }
        if (opId != null) {
            applyStartedRegistry.clearApplyStarted(opId);
        }
    }

    private void clearApplyStartedOp(String opId) {
        if (opId != null) {
            applyStartedRegistry.clearApplyStarted(opId);
        }
    }

    public void setShuttingDown(boolean shuttingDown) {
        this.shuttingDown = shuttingDown;
    }

    public boolean isShuttingDown() {
        return shuttingDown;
    }

    public void setActivationDeadlineMs(long activationDeadlineMs) {
        if (activationDeadlineMs > 0L) {
            this.activationDeadlineMs = activationDeadlineMs;
        }
    }

    // ---- LOADER_PLACE ----

    /**
     * Reservation-first placement TX: re-checks all quotas inside the writer TX (2/player,
     * 1/chunk, 24 total over every non-REMOVED row) and inserts
     * {@code chunk_loaders(RESERVED, remaining_ms=0)} + {@code qol_ops(LOADER_PLACE, APPLYING,
     * PENDING, PENDING)} atomically. The caller has already cancelled the vanilla placement, so no
     * item is consumed and no block exists yet.
     */
    public CompletableFuture<PlaceReservation> reservePlace(
            String loaderId, UUID ownerUuid, String sessionId, UUID worldUuid, String worldFolderRelpath,
            Integer worldMinY, Integer worldMaxY, int blockX, int blockY, int blockZ, long nowMs) {
        Objects.requireNonNull(loaderId, "loaderId");
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        Objects.requireNonNull(worldUuid, "worldUuid");
        int chunkX = chunkCoord(blockX);
        int chunkZ = chunkCoord(blockZ);
        String opId = UUID.randomUUID().toString();
        QolConfig currentConfig = cfg();
        return db.call(
                conn -> {
                    if (countRows(conn,
                                    "SELECT COUNT(*) FROM chunk_loaders WHERE status != 'REMOVED'") >= currentConfig.loaderMaxTotal()) {
                        return new PlaceReservation(false, "TOTAL_CAP", loaderId, null);
                    }
                    if (countRows(conn,
                                    "SELECT COUNT(*) FROM chunk_loaders WHERE status != 'REMOVED' AND owner_uuid = ?",
                                    ownerUuid.toString()) >= currentConfig.loaderMaxPerPlayer()) {
                        return new PlaceReservation(false, "PER_PLAYER_CAP", loaderId, null);
                    }
                    if (countRows(conn,
                                    "SELECT COUNT(*) FROM chunk_loaders WHERE status != 'REMOVED' AND world_uuid = ?"
                                            + " AND chunk_x = ? AND chunk_z = ?",
                                    worldUuid.toString(), chunkX, chunkZ) >= currentConfig.loaderMaxPerChunk()) {
                        return new PlaceReservation(false, "PER_CHUNK_CAP", loaderId, null);
                    }
                    if (queryLoader(conn,
                                    "SELECT * FROM chunk_loaders WHERE status != 'REMOVED' AND world_uuid = ?"
                                            + " AND block_x = ? AND block_y = ? AND block_z = ?",
                                    worldUuid.toString(), blockX, blockY, blockZ) != null) {
                        return new PlaceReservation(false, "BLOCK_OCCUPIED_BY_LOADER", loaderId, null);
                    }
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO chunk_loaders(loader_id, owner_uuid, world_uuid, world_folder_relpath, chunk_x,"
                                    + " chunk_z, block_x, block_y, block_z, status, remaining_ms, runtime_gen, checkpoint_seq,"
                                    + " break_game_time, last_op_id, created_ms, updated_ms)"
                                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'RESERVED', 0, 1, 0, NULL, ?, ?, ?)")) {
                        ps.setString(1, loaderId);
                        ps.setString(2, ownerUuid.toString());
                        ps.setString(3, worldUuid.toString());
                        ps.setString(4, worldFolderRelpath);
                        ps.setInt(5, chunkX);
                        ps.setInt(6, chunkZ);
                        ps.setInt(7, blockX);
                        ps.setInt(8, blockY);
                        ps.setInt(9, blockZ);
                        ps.setString(10, opId);
                        ps.setLong(11, nowMs);
                        ps.setLong(12, nowMs);
                        ps.executeUpdate();
                    }
                    insertOp(conn, opId, "LOADER_PLACE", ownerUuid.toString(), ownerUuid.toString(), sessionId,
                            "chunk_loader:" + loaderId, worldFolderRelpath, worldMinY, worldMaxY,
                            "PENDING", "PENDING", "APPLYING", null, nowMs);
                    return new PlaceReservation(true, "OK", loaderId, opId);
                });
    }

    /** After main-thread re-verification and physical apply: RESERVED → OUT_OF_FUEL + op LIVE_APPLIED. */
    public CompletableFuture<Boolean> confirmPlaceApplied(String loaderId, String opId, long expectedRuntimeGen, long nowMs) {
        return db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null || !LoaderStatus.RESERVED.name().equals(row.status()) || row.runtimeGen() != expectedRuntimeGen) {
                        return false;
                    }
                    if (!opMatches(conn, opId, "APPLYING", "PENDING")) {
                        return false;
                    }
                    updateLoader(conn, loaderId, "OUT_OF_FUEL", 0L, row.status(), row.runtimeGen(), row.checkpointSeq(),
                            row.runtimeGen(), row.checkpointSeq() + 1, opId, row.breakGameTime(), nowMs);
                    updateOp(conn, opId, "LIVE_APPLIED", "PENDING", "PENDING", null, nowMs);
                    return true;
                })
                .thenApply(
                        applied -> {
                            if (applied) {
                                clearApplyStarted(loaderId, opId);
                            }
                            return applied;
                        });
    }

    /** Same-tick .dat verification of the consumed loader item: op → COMMITTED/VERIFIED/VERIFIED. */
    public CompletableFuture<Boolean> verifyPlaceDatAndCommit(String loaderId, String opId, long nowMs) {
        return db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null || !LoaderStatus.OUT_OF_FUEL.name().equals(row.status())) {
                        return false;
                    }
                    if (!opMatches(conn, opId, "LIVE_APPLIED", "PENDING")) {
                        return false;
                    }
                    updateOp(conn, opId, "COMMITTED", "VERIFIED", "VERIFIED", null, nowMs);
                    return true;
                })
                .thenApply(
                        committed -> {
                            if (committed) {
                                clearApplyStarted(loaderId, opId);
                            }
                            return committed;
                        });
    }

    /** Never-applied reservation rollback (also the TTL success path shape). */
    public CompletableFuture<Boolean> rollbackPlaceReservation(String loaderId, String opId, long expectedRuntimeGen, long nowMs) {
        return db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null || !LoaderStatus.RESERVED.name().equals(row.status()) || row.runtimeGen() != expectedRuntimeGen) {
                        return false;
                    }
                    if (!opMatches(conn, opId, "APPLYING", null)) {
                        return false;
                    }
                    updateLoader(conn, loaderId, "REMOVED", 0L, row.status(), row.runtimeGen(), row.checkpointSeq(),
                            row.runtimeGen(), row.checkpointSeq() + 1, opId, row.breakGameTime(), nowMs);
                    updateOp(conn, opId, "FAILED_ROLLED_BACK", "NOT_APPLICABLE", "NOT_APPLICABLE", null, nowMs);
                    return true;
                })
                .thenApply(
                        rolledBack -> {
                            if (rolledBack) {
                                clearApplyStarted(loaderId, opId);
                            }
                            return rolledBack;
                        });
    }

    /**
     * RESERVED TTL sweep (10s, judged by the caller’s 20-tick task). Release requires all 4
     * conditions: ① same runtime_gen and apply not in progress, ② chunk legitimately readable and
     * nothing placed, ③ loader item not consumed (apply never started), ④ op not yet LIVE_APPLIED.
     * Any condition failing/unknown quarantines the row to REVIEW_REQUIRED.
     */
    public CompletableFuture<ReservedSweepResult> sweepExpiredReserved(long nowMs, LoaderWorldPort world) {
        Objects.requireNonNull(world, "world");
        return db.call(
                        conn -> {
                            List<LoaderRow> rows = new ArrayList<>();
                            try (PreparedStatement ps = conn.prepareStatement(
                                            "SELECT l.*, o.status AS op_status FROM chunk_loaders l"
                                                    + " LEFT JOIN qol_ops o ON o.op_id = l.last_op_id"
                                                    + " WHERE l.status = 'RESERVED' ORDER BY l.created_ms ASC, l.loader_id ASC");
                                    ResultSet rs = ps.executeQuery()) {
                                while (rs.next()) {
                                    rows.add(mapLoader(rs));
                                }
                            }
                            return rows;
                        })
                .thenCompose(
                        rows -> {
                            // World-port reads below are Paper API: hop off the writer thread first.
                            CompletableFuture<ReservedSweepResult> hopped = new CompletableFuture<>();
                            runOnMain(
                                    () -> {
                                        try {
                                            sweepExpiredReservedOnMain(rows, world, nowMs).whenComplete(
                                                    (result, error) -> {
                                                        if (error != null) {
                                                            hopped.completeExceptionally(error);
                                                        } else {
                                                            hopped.complete(result);
                                                        }
                                                    });
                                        } catch (Throwable ex) {
                                            hopped.completeExceptionally(ex);
                                        }
                                    });
                            return hopped;
                        });
    }

    private CompletableFuture<ReservedSweepResult> sweepExpiredReservedOnMain(
            List<LoaderRow> rows, LoaderWorldPort world, long nowMs) {
        {
                            List<String> released = new ArrayList<>();
                            List<String> quarantined = new ArrayList<>();
                            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
                            for (LoaderRow row : rows) {
                                if (nowMs - row.createdMs() <= TTL_MS) {
                                    continue;
                                }
                                boolean chunkLoaded = false;
                                boolean placed = false;
                                try {
                                    chunkLoaded = world.isChunkLoaded(row.worldUuid(), row.chunkX(), row.chunkZ());
                                    placed = chunkLoaded && world.isBlockLodestone(row.worldUuid(), row.blockX(), row.blockY(), row.blockZ());
                                } catch (Throwable ignored) {
                                    chunkLoaded = false;
                                    placed = false;
                                }
                                boolean applyStarted = hasApplyStarted(row.loaderId());
                                boolean condition1 = !applyStarted && !isDbBusy(row.loaderId());
                                boolean condition2 = chunkLoaded && !placed;
                                boolean condition3 = !applyStarted;
                                // condition ④ is re-read inside the TX below (op must still be APPLYING).
                                boolean all = condition1 && condition2 && condition3;
                                chain = chain.thenCompose(
                                        ignored -> expireReservedTx(row, all, nowMs)
                                                .thenApply(
                                                        outcome -> {
                                                            if ("RELEASED".equals(outcome)) {
                                                                synchronized (released) {
                                                                    released.add(row.loaderId());
                                                                }
                                                                clearApplyStarted(row.loaderId(), row.lastOpId());
                                                            } else if ("QUARANTINED".equals(outcome)) {
                                                                synchronized (quarantined) {
                                                                    quarantined.add(row.loaderId());
                                                                }
                                                            }
                                                            return null;
                                                        }));
                            }
                            return chain.thenApply(
                                    ignored -> new ReservedSweepResult(List.copyOf(released), List.copyOf(quarantined)));
        }
    }

    private CompletableFuture<String> expireReservedTx(LoaderRow snapshot, boolean conditions123, long nowMs) {
        return db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, snapshot.loaderId());
                    if (row == null || !LoaderStatus.RESERVED.name().equals(row.status())
                            || row.runtimeGen() != snapshot.runtimeGen()) {
                        return "SKIPPED";
                    }
                    boolean condition4 = opMatches(conn, row.lastOpId(), "APPLYING", null);
                    // runtime_gen sameness is condition ① together with no apply in progress (checked by caller).
                    if (conditions123 && condition4) {
                        updateLoader(conn, row.loaderId(), "REMOVED", 0L, row.status(), row.runtimeGen(), row.checkpointSeq(),
                                row.runtimeGen(), row.checkpointSeq() + 1, row.lastOpId(), row.breakGameTime(), nowMs);
                        if (row.lastOpId() != null) {
                            updateOp(conn, row.lastOpId(), "FAILED_ROLLED_BACK", "NOT_APPLICABLE", "NOT_APPLICABLE", null, nowMs);
                        }
                        return "RELEASED";
                    }
                    updateLoader(conn, row.loaderId(), "REVIEW_REQUIRED", 0L, row.status(), row.runtimeGen(), row.checkpointSeq(),
                            row.runtimeGen(), row.checkpointSeq() + 1, row.lastOpId(), row.breakGameTime(), nowMs);
                    if (row.lastOpId() != null) {
                        updateOpStatusOnly(conn, row.lastOpId(), "REVIEW_REQUIRED", nowMs);
                    }
                    return "QUARANTINED";
                });
    }

    // ---- LOADER_REFUEL ----

    /**
     * Refuel reservation TX: status must be OUT_OF_FUEL/PAUSED_EMPTY/ACTIVE, no unfinished op, and
     * {@code remaining + fuel <= min(config cap, 72h)} — an over-cap fuel item is rejected whole and
     * never consumed. Any player may refuel (actor is recorded, ownership is not required).
     */
    public CompletableFuture<RefuelReservation> reserveRefuel(String loaderId, UUID actorUuid, long fuelMs, long nowMs) {
        return reserveRefuel(loaderId, actorUuid, fuelMs, nowMs, null, null);
    }

    /** Y-range carrying overload: persists the world Y range on the {@code LOADER_REFUEL} op row. */
    public CompletableFuture<RefuelReservation> reserveRefuel(
            String loaderId, UUID actorUuid, long fuelMs, long nowMs, Integer worldMinY, Integer worldMaxY) {
        Objects.requireNonNull(actorUuid, "actorUuid");
        if (fuelMs <= 0L) {
            return CompletableFuture.completedFuture(
                    new RefuelReservation(false, "INVALID_FUEL", loaderId, null, null, 0L, 0L, 0L));
        }
        String opId = UUID.randomUUID().toString();
        // Hold the per-loader DB-op slot from reservation time (token = op id): no checkpoint,
        // pause or second refuel can advance checkpoint_seq between reservation and apply, which
        // is what used to strand consumed fuel on CAS_MISMATCH and leave APPLYING residues.
        if (!tryAcquireDbOp(loaderId, opId)) {
            return CompletableFuture.completedFuture(
                    new RefuelReservation(false, "DB_OP_IN_FLIGHT", loaderId, null, null, 0L, 0L, 0L));
        }
        long cap = Math.min(cfg().loaderMaxFuelMs(), MAX_FUEL_MS);
        CompletableFuture<RefuelReservation> result = db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null) {
                        return new RefuelReservation(false, "NOT_FOUND", loaderId, null, null, 0L, 0L, 0L);
                    }
                    if (!refuelable(row.status())) {
                        return new RefuelReservation(false, "STATUS_NOT_REFUELABLE", loaderId, null, row.status(),
                                row.runtimeGen(), row.checkpointSeq(), row.remainingMs());
                    }
                    if (hasUnfinishedOp(conn, row.lastOpId())) {
                        return new RefuelReservation(false, "OP_IN_FLIGHT", loaderId, null, row.status(),
                                row.runtimeGen(), row.checkpointSeq(), row.remainingMs());
                    }
                    if (row.remainingMs() + fuelMs > cap) {
                        return new RefuelReservation(false, "FUEL_CAP_EXCEEDED", loaderId, null, row.status(),
                                row.runtimeGen(), row.checkpointSeq(), row.remainingMs());
                    }
                    insertOp(conn, opId, "LOADER_REFUEL", actorUuid.toString(), row.ownerUuid().toString(), null,
                            "chunk_loader:" + loaderId, row.worldFolderRelpath(), worldMinY, worldMaxY,
                            "PENDING", "NOT_APPLICABLE", "APPLYING", null, nowMs);
                    updateLoaderLastOp(conn, row, opId, nowMs);
                    return new RefuelReservation(true, "OK", loaderId, opId, row.status(),
                            row.runtimeGen(), row.checkpointSeq(), row.remainingMs());
                });
        return result.whenComplete(
                (reservation, error) -> {
                    if (error != null || reservation == null || !reservation.reserved()) {
                        releaseDbOp(loaderId, opId);
                    }
                    // On success the slot stays held until apply / rollbackRefuelReservation.
                });
    }

    /**
     * Pre-consumption rollback of a refuel reservation (main-thread re-verification failed):
     * op {@code APPLYING → FAILED_ROLLED_BACK} (both states NOT_APPLICABLE), the loader's
     * {@code last_op_id} link is cleared when it still points at this op, and the reservation's
     * DB-op slot is released — an {@code APPLYING} residue is never left behind.
     */
    public CompletableFuture<Boolean> rollbackRefuelReservation(String loaderId, String opId, long nowMs) {
        CompletableFuture<Boolean> result = db.call(
                conn -> {
                    if (!opMatches(conn, opId, "APPLYING", "PENDING")) {
                        return false;
                    }
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null) {
                        return false;
                    }
                    updateOp(conn, opId, "FAILED_ROLLED_BACK", "NOT_APPLICABLE", "NOT_APPLICABLE",
                            "refuel re-verification failed; reservation rolled back", nowMs);
                    if (opId.equals(row.lastOpId())) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE chunk_loaders SET last_op_id = NULL, updated_ms = ? WHERE loader_id = ?")) {
                            ps.setLong(1, nowMs);
                            ps.setString(2, loaderId);
                            ps.executeUpdate();
                        }
                    }
                    return true;
                });
        return result.whenComplete(
                (rolledBack, error) -> {
                    if (Boolean.TRUE.equals(rolledBack)) {
                        clearApplyStarted(loaderId, opId);
                        releaseDbOp(loaderId, opId);
                    }
                    // Rollback CAS failure keeps the mark and slot fail-closed (Stage A quarantines).
                });
    }

    /**
     * Refuel apply CAS (after main-thread re-verification and fuel consumption): OUT_OF_FUEL →
     * PAUSED_SHUTDOWN while shutting down else PAUSED_EMPTY; PAUSED_EMPTY stays; ACTIVE stays.
     * Serialised against checkpoints through the per-loader DB-op slot — while a checkpoint is in
     * flight this returns {@code DB_OP_IN_FLIGHT} and the caller queues on the main thread and
     * retries with the fresh {@code checkpoint_seq}.
     */
    public CompletableFuture<RefuelApplyResult> applyRefuel(
            String loaderId, String opId, long fuelMs, long expectedRuntimeGen, long expectedCheckpointSeq,
            String expectedStatus, boolean shuttingDown, long nowMs) {
        // Slot ownership: a reservation holds the slot under its op id (token match proceeds);
        // a direct apply without reservation acquires it for this call only. Any other owner
        // (checkpoint/pause/break) defers with DB_OP_IN_FLIGHT and the caller retries.
        boolean reservationHeld = opId != null && opId.equals(dbOpOwner(loaderId));
        if (!reservationHeld && !tryAcquireDbOp(loaderId, opId)) {
            return CompletableFuture.completedFuture(
                    new RefuelApplyResult(false, "DB_OP_IN_FLIGHT", expectedStatus, 0L, expectedCheckpointSeq));
        }
        long cap = Math.min(cfg().loaderMaxFuelMs(), MAX_FUEL_MS);
        CompletableFuture<RefuelApplyResult> result = db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null) {
                        return new RefuelApplyResult(false, "NOT_FOUND", null, 0L, expectedCheckpointSeq);
                    }
                    if (row.runtimeGen() != expectedRuntimeGen || row.checkpointSeq() != expectedCheckpointSeq
                            || !row.status().equals(expectedStatus)) {
                        return new RefuelApplyResult(false, "CAS_MISMATCH", row.status(), row.remainingMs(), row.checkpointSeq());
                    }
                    if (!refuelable(row.status())) {
                        return new RefuelApplyResult(false, "STATUS_NOT_REFUELABLE", row.status(), row.remainingMs(), row.checkpointSeq());
                    }
                    if (row.remainingMs() + fuelMs > cap) {
                        return new RefuelApplyResult(false, "FUEL_CAP_EXCEEDED", row.status(), row.remainingMs(), row.checkpointSeq());
                    }
                    if (!opMatches(conn, opId, "APPLYING", "PENDING")) {
                        return new RefuelApplyResult(false, "OP_MISMATCH", row.status(), row.remainingMs(), row.checkpointSeq());
                    }
                    String newStatus;
                    if (LoaderStatus.OUT_OF_FUEL.name().equals(row.status())) {
                        newStatus = shuttingDown ? "PAUSED_SHUTDOWN" : "PAUSED_EMPTY";
                    } else {
                        newStatus = row.status();
                    }
                    long newRemaining = row.remainingMs() + fuelMs;
                    updateLoader(conn, loaderId, newStatus, newRemaining, row.status(), row.runtimeGen(), row.checkpointSeq(),
                            row.runtimeGen(), row.checkpointSeq() + 1, opId, row.breakGameTime(), nowMs);
                    updateOp(conn, opId, "LIVE_APPLIED", "PENDING", "NOT_APPLICABLE", null, nowMs);
                    return new RefuelApplyResult(true, "OK", newStatus, newRemaining, row.checkpointSeq() + 1);
                });
        return result.whenComplete(
                (applied, error) -> {
                    if (applied != null && applied.applied()) {
                        // Deterministic TX landed (LIVE_APPLIED): clear the apply-started marks
                        // (previously forgotten on refuel success) and free the reservation slot.
                        clearApplyStarted(loaderId, opId);
                        releaseDbOp(loaderId, opId);
                    } else if (!reservationHeld) {
                        // Direct (unreserved) apply: slot was acquired for this call only.
                        releaseDbOp(loaderId, opId);
                    }
                    // Reservation-held CAS_MISMATCH keeps the slot: the caller reloads the fresh
                    // seq from the result and retries applyRefuel with the same op token; fuel was
                    // consumed exactly once before the first attempt and is never re-consumed.
                    // Terminal failures are released by rollbackRefuelReservation.
                });
    }

    /** Same-tick .dat verification of the refueler’s fuel consumption: op → COMMITTED/VERIFIED. */
    public CompletableFuture<Boolean> verifyRefuelDatAndCommit(String loaderId, String opId, long nowMs) {
        return db.call(
                conn -> {
                    if (!opMatches(conn, opId, "LIVE_APPLIED", "PENDING")) {
                        return false;
                    }
                    updateOp(conn, opId, "COMMITTED", "VERIFIED", "NOT_APPLICABLE", null, nowMs);
                    return true;
                })
                .thenApply(
                        committed -> {
                            if (committed) {
                                clearApplyStarted(loaderId, opId);
                            }
                            return committed;
                        });
    }

    private static boolean refuelable(String status) {
        return LoaderStatus.OUT_OF_FUEL.name().equals(status)
                || LoaderStatus.PAUSED_EMPTY.name().equals(status)
                || LoaderStatus.ACTIVE.name().equals(status);
    }

    // ---- checkpoint / pause ----

    /**
     * 30-second checkpoint for an ACTIVE loader: deducts elapsed time under the per-loader DB-op
     * slot (serialised against refuel/break/pause), bumps {@code checkpoint_seq} by strict CAS, and
     * transitions to OUT_OF_FUEL at exactly 0 remaining.
     */
    public CompletableFuture<CheckpointResult> checkpoint(
            String loaderId, long elapsedMs, long expectedRuntimeGen, long expectedCheckpointSeq, long nowMs) {
        if (!tryAcquireDbOp(loaderId)) {
            return CompletableFuture.completedFuture(
                    new CheckpointResult(false, "DB_OP_IN_FLIGHT", null, 0L, expectedCheckpointSeq));
        }
        CompletableFuture<CheckpointResult> result = db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null) {
                        return new CheckpointResult(false, "NOT_FOUND", null, 0L, expectedCheckpointSeq);
                    }
                    if (row.runtimeGen() != expectedRuntimeGen || row.checkpointSeq() != expectedCheckpointSeq) {
                        return new CheckpointResult(false, "CAS_MISMATCH", row.status(), row.remainingMs(), row.checkpointSeq());
                    }
                    if (!LoaderStatus.ACTIVE.name().equals(row.status())) {
                        return new CheckpointResult(false, "NOT_ACTIVE", row.status(), row.remainingMs(), row.checkpointSeq());
                    }
                    long newRemaining = Math.max(0L, row.remainingMs() - Math.max(0L, elapsedMs));
                    String newStatus = newRemaining == 0L ? "OUT_OF_FUEL" : "ACTIVE";
                    updateLoader(conn, loaderId, newStatus, newRemaining, row.status(), row.runtimeGen(), row.checkpointSeq(),
                            row.runtimeGen(), row.checkpointSeq() + 1, row.lastOpId(), row.breakGameTime(), nowMs);
                    return new CheckpointResult(true, "OK", newStatus, newRemaining, row.checkpointSeq() + 1);
                });
        return result.whenComplete((ignored, error) -> releaseDbOp(loaderId));
    }

    /**
     * Final-exit / shutdown pause: {@code runtime_gen++} first (invalidating any in-flight activation
     * callback), then PAUSED_EMPTY / PAUSED_SHUTDOWN (or OUT_OF_FUEL when the remaining time ran out,
     * REVIEW_REQUIRED for an unexplained cause). The caller releases the plugin ticket afterwards via
     * {@link #retireTicket} and must not resume until this TX has completed.
     */
    public CompletableFuture<PauseResult> pauseLoader(String loaderId, PauseCause cause, long remainingMsAfterElapsed, long nowMs) {
        Objects.requireNonNull(cause, "cause");
        lastPauseCause = cause;
        if (!tryAcquireDbOp(loaderId)) {
            return CompletableFuture.completedFuture(new PauseResult(false, "DB_OP_IN_FLIGHT", null, 0L, 0L));
        }
        CompletableFuture<PauseResult> result = db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null) {
                        return new PauseResult(false, "NOT_FOUND", null, 0L, 0L);
                    }
                    if (!LoaderStatus.ACTIVE.name().equals(row.status())
                            && !LoaderStatus.ACTIVATING.name().equals(row.status())) {
                        return new PauseResult(false, "NOT_RUNNING", row.status(), row.runtimeGen(), row.checkpointSeq());
                    }
                    String target;
                    long newRemaining = Math.max(0L, remainingMsAfterElapsed);
                    if (newRemaining == 0L) {
                        target = "OUT_OF_FUEL";
                    } else if (cause == PauseCause.EMPTY_EXIT) {
                        target = "PAUSED_EMPTY";
                    } else if (cause == PauseCause.SHUTDOWN) {
                        target = "PAUSED_SHUTDOWN";
                    } else {
                        target = "REVIEW_REQUIRED";
                    }
                    updateLoader(conn, loaderId, target, newRemaining, row.status(), row.runtimeGen(), row.checkpointSeq(),
                            row.runtimeGen() + 1, row.checkpointSeq() + 1, row.lastOpId(), row.breakGameTime(), nowMs);
                    return new PauseResult(true, "OK", target, row.runtimeGen() + 1, row.checkpointSeq() + 1);
                });
        return result.whenComplete((ignored, error) -> releaseDbOp(loaderId));
    }

    // ---- activation through ChunkActivationGuard (§4.3 (3)) ----

    /** Queues a paused loader for the 4-chunks/tick resume queue (oldest loader first). */
    public CompletableFuture<Boolean> enqueueResume(String loaderId) {
        return getLoader(loaderId)
                .thenApply(
                        row -> {
                            if (row == null
                                    || (!LoaderStatus.PAUSED_EMPTY.name().equals(row.status())
                                            && !LoaderStatus.PAUSED_SHUTDOWN.name().equals(row.status()))) {
                                return false;
                            }
                            return guard.enqueueResume(new ChunkActivationGuard.ActivationRequest(
                                    loaderId,
                                    new ChunkActivationGuard.ChunkKey(row.worldUuid(), row.chunkX(), row.chunkZ()),
                                    row.createdMs(),
                                    row.runtimeGen()));
                        });
    }

    /** Drains at most 4 queued loaders and activates each in order (ticket-free async load first). */
    public CompletableFuture<List<ActivationOutcome>> processResumeQueueTick(LoaderWorldPort world, long nowMs) {
        Objects.requireNonNull(world, "world");
        List<ChunkActivationGuard.ActivationRequest> drained = guard.drainResumeQueue();
        CompletableFuture<List<ActivationOutcome>> chain = CompletableFuture.completedFuture(new ArrayList<>());
        for (ChunkActivationGuard.ActivationRequest request : drained) {
            chain = chain.thenCompose(
                    acc -> beginActivation(request.loaderId(), world, nowMs)
                            .thenApply(
                                    outcome -> {
                                        List<ActivationOutcome> next = new ArrayList<>(acc);
                                        next.add(outcome);
                                        return next;
                                    }));
        }
        return chain.thenApply(List::copyOf);
    }

    /**
     * Full activation sequence: guard pending-async reservation → DB CAS to ACTIVATING → deadline
     * starts immediately before {@code getChunkAtAsync(cx, cz, false)} with no ticket → on completion
     * re-reads generation/status/chunk-loaded/session, lodestone+PDC fingerprint, then (and only
     * then) the guard 0→1 reference transition issues the plugin ticket, holding is verified, and
     * the strict CAS promotes ACTIVATING → ACTIVE. Failure classification follows §4.3 (3) step 5.
     */
    public CompletableFuture<ActivationOutcome> beginActivation(String loaderId, LoaderWorldPort world, long nowMs) {
        Objects.requireNonNull(world, "world");
        if (loaderId == null) {
            return CompletableFuture.completedFuture(new ActivationOutcome(null, "REJECTED", "null loaderId", null));
        }
        return getLoader(loaderId)
                .thenCompose(
                        row -> {
                            if (row == null) {
                                return CompletableFuture.completedFuture(
                                        new ActivationOutcome(loaderId, "REJECTED", "loader not found", null));
                            }
                            if (!LoaderStatus.PAUSED_EMPTY.name().equals(row.status())
                                    && !LoaderStatus.PAUSED_SHUTDOWN.name().equals(row.status())) {
                                return CompletableFuture.completedFuture(
                                        new ActivationOutcome(loaderId, "REJECTED", "status is not resumable: " + row.status(), row.status()));
                            }
                            if (row.remainingMs() <= 0L) {
                                return CompletableFuture.completedFuture(
                                        new ActivationOutcome(loaderId, "REJECTED", "no remaining fuel", row.status()));
                            }
                            ChunkActivationGuard.ChunkKey key =
                                    new ChunkActivationGuard.ChunkKey(row.worldUuid(), row.chunkX(), row.chunkZ());
                            if (!guard.tryBeginPendingAsync(loaderId, key, row.runtimeGen())) {
                                return CompletableFuture.completedFuture(
                                        new ActivationOutcome(loaderId, "REJECTED", "guard cap or chunk already tracked", row.status()));
                            }
                            return activateInDb(row, nowMs)
                                    .thenCompose(
                                            activatedSeq -> {
                                                if (activatedSeq < 0L) {
                                                    guard.cancelPending(loaderId);
                                                    return CompletableFuture.completedFuture(new ActivationOutcome(
                                                            loaderId, "REJECTED", "ACTIVATING CAS failed", row.status()));
                                                }
                                                // The async chunk load is a Paper API call: it (and the
                                                // deadline start immediately before it) runs on the main
                                                // thread, never on the writer thread completing activateInDb.
                                                CompletableFuture<ActivationOutcome> outcome = new CompletableFuture<>();
                                                runOnMain(
                                                        () -> {
                                                            long deadlineNanos = System.nanoTime()
                                                                    + TimeUnit.MILLISECONDS.toNanos(activationDeadlineMs);
                                                            CompletableFuture<Void> load;
                                                            try {
                                                                load = world.loadChunkAsyncNoTicket(
                                                                        row.worldUuid(), row.chunkX(), row.chunkZ());
                                                            } catch (Throwable ex) {
                                                                load = CompletableFuture.failedFuture(ex);
                                                            }
                                                            if (load == null) {
                                                                load = CompletableFuture.failedFuture(
                                                                        new IllegalStateException("null load future"));
                                                            }
                                                            final long startedDeadlineNanos = deadlineNanos;
                                                            load.whenComplete(
                                                                    (ignored, error) ->
                                                                            runOnMain(
                                                                                    () -> handleActivationCompletion(
                                                                                            loaderId, row, activatedSeq, world,
                                                                                            startedDeadlineNanos, error, nowMs, outcome)));
                                                        });
                                                return outcome;
                                            });
                        });
    }

    private CompletableFuture<Long> activateInDb(LoaderRow snapshot, long nowMs) {
        return db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, snapshot.loaderId());
                    if (row == null
                            || !row.status().equals(snapshot.status())
                            || row.runtimeGen() != snapshot.runtimeGen()
                            || row.checkpointSeq() != snapshot.checkpointSeq()) {
                        return -1L;
                    }
                    updateLoader(conn, row.loaderId(), "ACTIVATING", row.remainingMs(), row.status(), row.runtimeGen(), row.checkpointSeq(),
                            row.runtimeGen(), row.checkpointSeq() + 1, row.lastOpId(), row.breakGameTime(), nowMs);
                    return row.checkpointSeq() + 1;
                });
    }

    private void handleActivationCompletion(
            String loaderId, LoaderRow snapshot, long activatedCheckpointSeq, LoaderWorldPort world,
            long deadlineNanos, Throwable loadError, long nowMs, CompletableFuture<ActivationOutcome> outcome) {
        getLoader(loaderId)
                .whenComplete(
                        // Hop off the DB writer thread before ANY LoaderWorldPort call below.
                        (current, fetchError) -> runOnMain(() -> {
                            try {
                                if (fetchError != null || current == null) {
                                    guard.cancelPending(loaderId);
                                    transitionToReview(loaderId, nowMs)
                                            .whenComplete(
                                                    (ignored, ignoredError) ->
                                                            outcome.complete(new ActivationOutcome(
                                                                    loaderId, "REVIEW_REQUIRED", "loader vanished during activation", null)));
                                    return;
                                }
                                boolean timedOut = System.nanoTime() > deadlineNanos;
                                boolean generationChanged = current.runtimeGen() != snapshot.runtimeGen();
                                if (generationChanged) {
                                    guard.cancelPending(loaderId);
                                    String classified;
                                    if (shuttingDown || lastPauseCause == PauseCause.SHUTDOWN) {
                                        classified = "PAUSED_SHUTDOWN";
                                    } else if (lastPauseCause == PauseCause.EMPTY_EXIT) {
                                        classified = "PAUSED_EMPTY";
                                    } else {
                                        classified = "REVIEW_REQUIRED";
                                    }
                                    if ("REVIEW_REQUIRED".equals(classified)
                                            && LoaderStatus.ACTIVATING.name().equals(current.status())) {
                                        transitionToReview(loaderId, nowMs)
                                                .whenComplete(
                                                        (ignored, ignoredError) ->
                                                                outcome.complete(new ActivationOutcome(
                                                                        loaderId, classified, "runtime_gen changed during activation", current.status())));
                                    } else {
                                        outcome.complete(new ActivationOutcome(
                                                loaderId, classified, "runtime_gen changed during activation", current.status()));
                                    }
                                    return;
                                }
                                if (loadError != null || timedOut || shuttingDown) {
                                    if (shuttingDown && loadError == null && !timedOut) {
                                        transitionLoaderStatus(loaderId, "ACTIVATING", snapshot.runtimeGen(), activatedCheckpointSeq,
                                                        "PAUSED_SHUTDOWN", false, nowMs)
                                                .whenComplete(
                                                        (ok, ignoredError) -> {
                                                            guard.cancelPending(loaderId);
                                                            outcome.complete(new ActivationOutcome(
                                                                    loaderId, "PAUSED_SHUTDOWN", "shutdown during activation", "PAUSED_SHUTDOWN"));
                                                        });
                                        return;
                                    }
                                    boolean chunkLoadedNow = safeIsLoaded(world, current);
                                    if (loadError == null && !timedOut && !chunkLoadedNow) {
                                        retryOrReview(loaderId, snapshot, current, world, nowMs, outcome);
                                        return;
                                    }
                                    String detail = timedOut
                                            ? "activation deadline exceeded"
                                            : "async load failed or chunk not loaded: " + describe(loadError);
                                    guard.cancelPending(loaderId);
                                    transitionToReview(loaderId, nowMs)
                                            .whenComplete(
                                                    (ignored, ignoredError) ->
                                                            outcome.complete(new ActivationOutcome(
                                                                    loaderId, "REVIEW_REQUIRED", detail, "REVIEW_REQUIRED")));
                                    return;
                                }
                                // Success re-verification on completion (§4.3 (3) step 3).
                                boolean loaded = safeIsLoaded(world, current);
                                boolean lodestone = false;
                                LoaderWorldPort.ChunkPdc pdc = null;
                                if (loaded) {
                                    try {
                                        lodestone = world.isBlockLodestone(current.worldUuid(), current.blockX(), current.blockY(), current.blockZ());
                                        pdc = world.readChunkPdc(current.worldUuid(), current.chunkX(), current.chunkZ());
                                    } catch (Throwable ignored) {
                                        lodestone = false;
                                        pdc = null;
                                    }
                                }
                                boolean pdcOk = pdc != null
                                        && loaderId.equals(pdc.loaderId())
                                        && formatPos(current.blockX(), current.blockY(), current.blockZ()).equals(pdc.loaderPos());
                                if (!LoaderStatus.ACTIVATING.name().equals(current.status()) || !loaded || !lodestone || !pdcOk) {
                                    if (!loaded) {
                                        retryOrReview(loaderId, snapshot, current, world, nowMs, outcome);
                                    } else {
                                        guard.cancelPending(loaderId);
                                        String detail = !LoaderStatus.ACTIVATING.name().equals(current.status())
                                                ? "status changed: " + current.status()
                                                : (!lodestone ? "block is not LODESTONE" : "chunk PDC fingerprint mismatch");
                                        transitionToReview(loaderId, nowMs)
                                                .whenComplete(
                                                        (ignored, ignoredError) ->
                                                                outcome.complete(new ActivationOutcome(
                                                                        loaderId, "REVIEW_REQUIRED", detail, "REVIEW_REQUIRED")));
                                    }
                                    return;
                                }
                                boolean firstRef = guard.markTicketIssued(loaderId);
                                boolean ticketHeld = false;
                                if (firstRef) {
                                    try {
                                        world.addPluginChunkTicket(current.worldUuid(), current.chunkX(), current.chunkZ());
                                        ticketHeld = world.pluginTicketHeld(current.worldUuid(), current.chunkX(), current.chunkZ())
                                                && world.isChunkLoaded(current.worldUuid(), current.chunkX(), current.chunkZ());
                                    } catch (Throwable ignored) {
                                        ticketHeld = false;
                                    }
                                }
                                if (!firstRef || !ticketHeld) {
                                    if (firstRef) {
                                        safeRemoveTicket(world, current);
                                    }
                                    guard.retire(loaderId);
                                    transitionToReview(loaderId, nowMs)
                                            .whenComplete(
                                                    (ignored, ignoredError) ->
                                                            outcome.complete(new ActivationOutcome(
                                                                    loaderId, "REVIEW_REQUIRED", "plugin ticket not held after issue", "REVIEW_REQUIRED")));
                                    return;
                                }
                                transitionLoaderStatus(loaderId, "ACTIVATING", snapshot.runtimeGen(), activatedCheckpointSeq,
                                                "ACTIVE", false, nowMs)
                                        .whenComplete(
                                                (ok, ignoredError) -> {
                                                    if (Boolean.TRUE.equals(ok)) {
                                                        guard.markActive(loaderId);
                                                        synchronized (activationAttempts) {
                                                            activationAttempts.remove(loaderId);
                                                        }
                                                        outcome.complete(new ActivationOutcome(loaderId, "ACTIVE", "activated", "ACTIVE"));
                                                    } else {
                                                        // Ticket removal is a Paper API call: hop to main first.
                                                        runOnMain(() -> {
                                                            safeRemoveTicket(world, current);
                                                            guard.retire(loaderId);
                                                            transitionToReview(loaderId, nowMs)
                                                                    .whenComplete(
                                                                            (ignored2, ignoredError2) ->
                                                                                    outcome.complete(new ActivationOutcome(
                                                                                            loaderId, "REVIEW_REQUIRED", "ACTIVE CAS failed", "REVIEW_REQUIRED")));
                                                        });
                                                    }
                                                });
                            } catch (Throwable handlerFailure) {
                                guard.cancelPending(loaderId);
                                outcome.complete(new ActivationOutcome(
                                        loaderId, "REVIEW_REQUIRED", "activation handler failure: " + describe(handlerFailure), null));
                            }
                        }));
    }

    private void retryOrReview(
            String loaderId, LoaderRow snapshot, LoaderRow current, LoaderWorldPort world, long nowMs,
            CompletableFuture<ActivationOutcome> outcome) {
        int attempt;
        synchronized (activationAttempts) {
            attempt = activationAttempts.merge(loaderId, 1, Integer::sum);
        }
        guard.cancelPending(loaderId);
        if (attempt > 2) {
            transitionToReview(loaderId, nowMs)
                    .whenComplete(
                            (ignored, ignoredError) ->
                                    outcome.complete(new ActivationOutcome(
                                            loaderId, "REVIEW_REQUIRED", "chunk unload retries exhausted (" + attempt + ")", "REVIEW_REQUIRED")));
            return;
        }
        String target = shuttingDown ? "PAUSED_SHUTDOWN" : "PAUSED_EMPTY";
        transitionLoaderStatus(loaderId, "ACTIVATING", snapshot.runtimeGen(), current.checkpointSeq(), target, false, nowMs)
                .whenComplete(
                        (ok, ignoredError) -> {
                            if (Boolean.TRUE.equals(ok)) {
                                guard.enqueueResume(new ChunkActivationGuard.ActivationRequest(
                                        loaderId,
                                        new ChunkActivationGuard.ChunkKey(current.worldUuid(), current.chunkX(), current.chunkZ()),
                                        current.createdMs(),
                                        current.runtimeGen()));
                                outcome.complete(new ActivationOutcome(
                                        loaderId, "RETRY_" + target, "chunk unloaded during activation, attempt " + attempt, target));
                            } else {
                                transitionToReview(loaderId, nowMs)
                                        .whenComplete(
                                                (ignored2, ignoredError2) ->
                                                        outcome.complete(new ActivationOutcome(
                                                                loaderId, "REVIEW_REQUIRED", "retry pause CAS failed", "REVIEW_REQUIRED")));
                            }
                        });
    }

    private CompletableFuture<Boolean> transitionLoaderStatus(
            String loaderId, String expectedStatus, long expectedRuntimeGen, long expectedCheckpointSeq,
            String targetStatus, boolean incrementRuntimeGen, long nowMs) {
        return db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null
                            || !expectedStatus.equals(row.status())
                            || row.runtimeGen() != expectedRuntimeGen
                            || row.checkpointSeq() != expectedCheckpointSeq) {
                        return false;
                    }
                    updateLoader(conn, loaderId, targetStatus, row.remainingMs(), row.status(), row.runtimeGen(), row.checkpointSeq(),
                            incrementRuntimeGen ? row.runtimeGen() + 1 : row.runtimeGen(), row.checkpointSeq() + 1,
                            row.lastOpId(), row.breakGameTime(), nowMs);
                    return true;
                });
    }

    private CompletableFuture<Boolean> transitionToReview(String loaderId, long nowMs) {
        synchronized (activationAttempts) {
            activationAttempts.remove(loaderId);
        }
        return db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null || LoaderStatus.REVIEW_REQUIRED.name().equals(row.status())
                            || LoaderStatus.REMOVED.name().equals(row.status())) {
                        return false;
                    }
                    // REVIEW_REQUIRED is exempt from the remaining_ms CHECK, and resolution re-normalises to 0.
                    updateLoader(conn, loaderId, "REVIEW_REQUIRED", row.remainingMs(), row.status(), row.runtimeGen(), row.checkpointSeq(),
                            row.runtimeGen(), row.checkpointSeq() + 1, row.lastOpId(), row.breakGameTime(), nowMs);
                    return true;
                });
    }

    /**
     * Releases the guard bookkeeping for a loader; the Bukkit ticket is removed exactly on the
     * guard’s 1→0 reference transition. Returns that transition result.
     */
    public CompletableFuture<Boolean> retireTicket(String loaderId, LoaderWorldPort world) {
        return getLoader(loaderId)
                .thenCompose(
                        row -> {
                            // removePluginChunkTicket is a Paper API call: hop to main before it.
                            CompletableFuture<Boolean> retired = new CompletableFuture<>();
                            runOnMain(
                                    () -> {
                                        boolean droppedToZero = guard.retire(loaderId);
                                        if (droppedToZero && row != null && world != null) {
                                            try {
                                                world.removePluginChunkTicket(row.worldUuid(), row.chunkX(), row.chunkZ());
                                            } catch (Throwable ignored) {
                                                // Ticket removal is re-verified by callers through pluginTicketHeld.
                                            }
                                        }
                                        synchronized (activationAttempts) {
                                            activationAttempts.remove(loaderId);
                                        }
                                        retired.complete(droppedToZero);
                                    });
                            return retired;
                        });
    }

    private static boolean safeIsLoaded(LoaderWorldPort world, LoaderRow row) {
        try {
            return world.isChunkLoaded(row.worldUuid(), row.chunkX(), row.chunkZ());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void safeRemoveTicket(LoaderWorldPort world, LoaderRow row) {
        try {
            world.removePluginChunkTicket(row.worldUuid(), row.chunkX(), row.chunkZ());
        } catch (Throwable ignored) {
            // Best-effort cleanup on an already-quarantined loader.
        }
    }

    // ---- LOADER_BREAK (reservation-first) ----

    /**
     * Break reservation TX — the entry handler has already called {@code event.setCancelled(true)}.
     * Inserts {@code qol_ops(LOADER_BREAK, APPLYING, NOT_APPLICABLE, PENDING)} +
     * {@code pending_loader_returns(LOCKED_PENDING_WORLD_SAVE, claim_gen=1)} and takes the exclusive
     * per-loader lock, leaving {@code chunk_loaders} untouched. Only owner or OP may break, and
     * unfinished ops / REVIEW_REQUIRED loaders are refused. The lock is held until save point 1 or
     * rollback completes. A random-UUID {@code claimId} is generated when null.
     */
    public CompletableFuture<BreakReservation> reserveBreak(
            String loaderId, UUID actorUuid, boolean actorIsOp, String claimIdOrNull, long nowMs) {
        return reserveBreak(loaderId, actorUuid, actorIsOp, claimIdOrNull, nowMs, null, null);
    }

    /**
     * Y-range carrying overload: Stage A save point 2 reads the loader region through
     * {@code qol_ops.world_min_y/world_max_y}, so the break op must persist the world Y range
     * captured at break time (a null range makes the observation unreadable and forces
     * REVIEW_REQUIRED). The 5-arg overload delegates with a null range for compatibility.
     */
    public CompletableFuture<BreakReservation> reserveBreak(
            String loaderId, UUID actorUuid, boolean actorIsOp, String claimIdOrNull, long nowMs,
            Integer worldMinY, Integer worldMaxY) {
        Objects.requireNonNull(actorUuid, "actorUuid");
        if (!tryAcquireDbOp(loaderId)) {
            return CompletableFuture.completedFuture(
                    new BreakReservation(false, "DB_OP_IN_FLIGHT", loaderId, null, claimIdOrNull, null, 0L, 0L, 0L, actorUuid));
        }
        String opId = UUID.randomUUID().toString();
        String claimId = claimIdOrNull != null ? claimIdOrNull : UUID.randomUUID().toString();
        CompletableFuture<BreakReservation> result = db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null) {
                        return new BreakReservation(false, "NOT_FOUND", loaderId, null, claimId, null, 0L, 0L, 0L, actorUuid);
                    }
                    if (!actorIsOp && !actorUuid.equals(row.ownerUuid())) {
                        return new BreakReservation(false, "NOT_OWNER_OR_OP", loaderId, null, claimId, row.status(),
                                row.runtimeGen(), row.checkpointSeq(), row.remainingMs(), row.ownerUuid());
                    }
                    if (LoaderStatus.REVIEW_REQUIRED.name().equals(row.status())) {
                        return new BreakReservation(false, "REVIEW_REQUIRED", loaderId, null, claimId, row.status(),
                                row.runtimeGen(), row.checkpointSeq(), row.remainingMs(), row.ownerUuid());
                    }
                    if (LoaderStatus.REMOVED.name().equals(row.status())) {
                        return new BreakReservation(false, "ALREADY_REMOVED", loaderId, null, claimId, row.status(),
                                row.runtimeGen(), row.checkpointSeq(), row.remainingMs(), row.ownerUuid());
                    }
                    if (hasUnfinishedOp(conn, row.lastOpId())) {
                        return new BreakReservation(false, "OP_IN_FLIGHT", loaderId, null, claimId, row.status(),
                                row.runtimeGen(), row.checkpointSeq(), row.remainingMs(), row.ownerUuid());
                    }
                    if (queryReturnByLoaderActive(conn, loaderId) != null) {
                        return new BreakReservation(false, "RETURN_IN_FLIGHT", loaderId, null, claimId, row.status(),
                                row.runtimeGen(), row.checkpointSeq(), row.remainingMs(), row.ownerUuid());
                    }
                    insertOp(conn, opId, "LOADER_BREAK", actorUuid.toString(), row.ownerUuid().toString(), null,
                            "chunk_loader:" + loaderId, row.worldFolderRelpath(), worldMinY, worldMaxY,
                            "NOT_APPLICABLE", "PENDING", "APPLYING", null, nowMs);
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO pending_loader_returns(claim_id, loader_id, owner_uuid, status, claim_gen,"
                                    + " claim_op_id, created_ms, updated_ms)"
                                    + " VALUES (?, ?, ?, 'LOCKED_PENDING_WORLD_SAVE', 1, ?, ?, ?)")) {
                        ps.setString(1, claimId);
                        ps.setString(2, loaderId);
                        ps.setString(3, row.ownerUuid().toString());
                        ps.setString(4, opId);
                        ps.setLong(5, nowMs);
                        ps.setLong(6, nowMs);
                        ps.executeUpdate();
                    }
                    updateLoaderLastOp(conn, row, opId, nowMs);
                    return new BreakReservation(true, "OK", loaderId, opId, claimId, row.status(),
                            row.runtimeGen(), row.checkpointSeq(), row.remainingMs(), row.ownerUuid());
                });
        return result.whenComplete(
                (reservation, error) -> {
                    if (error != null || reservation == null || !reservation.reserved()) {
                        releaseDbOp(loaderId);
                    }
                    // On success the exclusive lock stays held until save point 1 / rollback.
                });
    }

    /**
     * Save point 1 (after main-thread re-verification, ticket release and physical removal with
     * {@code markApplyStarted} called): one TX CASes the loader to REMOVING_PENDING_WORLD with
     * {@code remaining_ms = 0} (remaining fuel extinguished, coordinate/chunk exclusivity kept) and
     * marks the break op LIVE_APPLIED. The claim stays LOCKED_PENDING_WORLD_SAVE until Stage A.
     */
    public CompletableFuture<Boolean> applyBreakSavePoint1(
            String loaderId, String opId, String claimId, String expectedStatus, long expectedRuntimeGen,
            long expectedCheckpointSeq, long breakGameTime, long nowMs) {
        // Captured inside the TX so the post-commit [QOL-LIFECYCLE] line can name the owner
        // without a second read (Wave 3B, Step 4-4 ①-A).
        AtomicReference<UUID> transitioningOwner = new AtomicReference<>();
        CompletableFuture<Boolean> result = db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null || !row.status().equals(expectedStatus)
                            || row.runtimeGen() != expectedRuntimeGen || row.checkpointSeq() != expectedCheckpointSeq) {
                        return false;
                    }
                    ReturnRow pending = selectReturn(conn, claimId);
                    if (pending == null || !ReturnStatus.LOCKED_PENDING_WORLD_SAVE.name().equals(pending.status())
                            || !loaderId.equals(pending.loaderId()) || !opId.equals(pending.claimOpId())) {
                        return false;
                    }
                    if (!opMatches(conn, opId, "APPLYING", "NOT_APPLICABLE")) {
                        return false;
                    }
                    transitioningOwner.set(row.ownerUuid());
                    updateLoader(conn, loaderId, "REMOVING_PENDING_WORLD", 0L, row.status(), row.runtimeGen(), row.checkpointSeq(),
                            row.runtimeGen(), row.checkpointSeq() + 1, opId, breakGameTime, nowMs);
                    updateOp(conn, opId, "LIVE_APPLIED", "NOT_APPLICABLE", "PENDING", null, nowMs);
                    return true;
                });
        // P2-5: clear/release ONLY on CAS success. The physical block is already gone when this
        // runs, so a CAS failure keeps the apply-started marks (local + shared registry) and the
        // exclusive slot, and quarantines loader/return/op to REVIEW_REQUIRED instead of letting
        // TTL/shutdown convergence blindly roll the removal back.
        return result
                .thenCompose(
                        applied -> {
                            if (Boolean.TRUE.equals(applied)) {
                                // Same key order as DragonRewardsService's [QOL-LIFECYCLE] line
                                // (op/state/op_id/...); emitted only after the TX committed.
                                LOGGER.info(
                                        "[QOL-LIFECYCLE] op=LOADER_BREAK state=REMOVING_PENDING_WORLD op_id="
                                                + loaderId
                                                + " player="
                                                + transitioningOwner.get());
                                clearApplyStarted(loaderId, opId);
                                releaseDbOp(loaderId);
                                return CompletableFuture.completedFuture(true);
                            }
                            return quarantineBreakAfterSavePoint1Failure(loaderId, opId, claimId, nowMs)
                                    .handle((quarantined, quarantineError) -> false);
                        })
                .exceptionallyCompose(
                        ex -> quarantineBreakAfterSavePoint1Failure(loaderId, opId, claimId, nowMs)
                                .handle((quarantined, quarantineError) -> false));
    }

    /**
     * Failure side of save point 1: loader, pending return and break op all move to
     * {@code REVIEW_REQUIRED} (fuel re-normalised to 0) in one TX. Apply-started marks and the
     * DB-op slot are deliberately retained by the caller on this path.
     */
    private CompletableFuture<Boolean> quarantineBreakAfterSavePoint1Failure(
            String loaderId, String opId, String claimId, long nowMs) {
        return db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row != null
                            && !LoaderStatus.REMOVED.name().equals(row.status())
                            && !LoaderStatus.REVIEW_REQUIRED.name().equals(row.status())) {
                        updateLoader(conn, loaderId, "REVIEW_REQUIRED", 0L, row.status(), row.runtimeGen(), row.checkpointSeq(),
                                row.runtimeGen() + 1, row.checkpointSeq() + 1, row.lastOpId(), row.breakGameTime(), nowMs);
                    }
                    ReturnRow pending = claimId == null ? null : selectReturn(conn, claimId);
                    if (pending != null
                            && ReturnStatus.LOCKED_PENDING_WORLD_SAVE.name().equals(pending.status())) {
                        updateReturn(conn, claimId, "REVIEW_REQUIRED", pending.claimGen(), nowMs);
                    }
                    if (opId != null && selectOpStates(conn, opId) != null) {
                        updateOpStatusOnly(conn, opId, "REVIEW_REQUIRED", nowMs);
                    }
                    return true;
                });
    }

    /**
     * Pre-apply rollback: when main-thread re-verification fails before any physical removal, the
     * reservation TX is compensated in one TX (op FAILED_ROLLED_BACK with both states
     * NOT_APPLICABLE, return VOIDED_MANUAL so a later break can reserve a fresh claim).
     */
    public CompletableFuture<Boolean> rollbackBreakBeforeApply(String loaderId, String opId, String claimId, long nowMs) {
        CompletableFuture<Boolean> result = db.call(
                conn -> {
                    ReturnRow pending = selectReturn(conn, claimId);
                    if (pending == null || !ReturnStatus.LOCKED_PENDING_WORLD_SAVE.name().equals(pending.status())
                            || !opId.equals(pending.claimOpId())) {
                        return false;
                    }
                    if (!opMatches(conn, opId, "APPLYING", "NOT_APPLICABLE")) {
                        return false;
                    }
                    updateOp(conn, opId, "FAILED_ROLLED_BACK", "NOT_APPLICABLE", "NOT_APPLICABLE", null, nowMs);
                    updateReturn(conn, claimId, "VOIDED_MANUAL", pending.claimGen(), nowMs);
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row != null && opId.equals(row.lastOpId())) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE chunk_loaders SET last_op_id = NULL, updated_ms = ? WHERE loader_id = ?")) {
                            ps.setLong(1, nowMs);
                            ps.setString(2, loaderId);
                            ps.executeUpdate();
                        }
                    }
                    return true;
                });
        return result.whenComplete(
                (rolledBack, error) -> {
                    if (Boolean.TRUE.equals(rolledBack)) {
                        clearApplyStarted(loaderId, opId);
                        releaseDbOp(loaderId);
                    }
                    // Rollback CAS failure keeps marks/slot fail-closed (Stage A quarantines).
                });
    }

    // ---- save point 2: Stage A unlock ----

    /**
     * Applies the Stage A observation in one TX. On the strict AND predicate the loader becomes
     * REMOVED, the break op COMMITTED/VERIFIED and the return PENDING_CLAIM (automatic unlock);
     * otherwise loader, return and op are quarantined to REVIEW_REQUIRED with the return lock kept.
     */
    public CompletableFuture<Boolean> stageAUnlock(String loaderId, StageAObservation observation, long nowMs) {
        // The predicate itself is position-free; coordinates are re-read from the row inside the TX.
        final boolean unlock = stageAAllowsUnlock(observation, loaderId, 0, 0, 0);
        return db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null || !LoaderStatus.REMOVING_PENDING_WORLD.name().equals(row.status())) {
                        return false;
                    }
                    ReturnRow pending = queryReturnByLoaderActive(conn, loaderId);
                    if (pending == null || !ReturnStatus.LOCKED_PENDING_WORLD_SAVE.name().equals(pending.status())) {
                        return false;
                    }
                    String opId = pending.claimOpId();
                    if (!unlock) {
                        updateLoader(conn, loaderId, "REVIEW_REQUIRED", 0L, row.status(), row.runtimeGen(), row.checkpointSeq(),
                                row.runtimeGen(), row.checkpointSeq() + 1, row.lastOpId(), row.breakGameTime(), nowMs);
                        updateReturn(conn, pending.claimId(), "REVIEW_REQUIRED", pending.claimGen(), nowMs);
                        if (opId != null) {
                            updateOpStatusOnly(conn, opId, "REVIEW_REQUIRED", nowMs);
                        }
                        return false;
                    }
                    updateLoader(conn, loaderId, "REMOVED", 0L, row.status(), row.runtimeGen(), row.checkpointSeq(),
                            row.runtimeGen(), row.checkpointSeq() + 1, row.lastOpId(), row.breakGameTime(), nowMs);
                    updateReturn(conn, pending.claimId(), "PENDING_CLAIM", pending.claimGen(), nowMs);
                    if (opId != null) {
                        updateOp(conn, opId, "COMMITTED", "NOT_APPLICABLE", "VERIFIED", null, nowMs);
                    }
                    return true;
                });
    }

    // ---- LOADER_CLAIM (owner-only) ----

    /**
     * Claim reservation TX: {@code PENDING_CLAIM → CLAIMING} under strict CAS
     * ({@code claim_id + owner_uuid + status + claim_gen}) together with the
     * {@code LOADER_CLAIM/APPLYING} op. The executor must be the recorded owner — OP proxy-claiming
     * is mechanically impossible here (no OP parameter exists).
     */
    public CompletableFuture<ClaimReservation> reserveClaim(String claimId, UUID executorUuid, long nowMs) {
        Objects.requireNonNull(executorUuid, "executorUuid");
        String opId = UUID.randomUUID().toString();
        return db.call(
                conn -> {
                    ReturnRow pending = selectReturn(conn, claimId);
                    if (pending == null) {
                        return new ClaimReservation(false, "NOT_FOUND", claimId, null, 0L, 0L);
                    }
                    if (!executorUuid.equals(pending.ownerUuid())) {
                        return new ClaimReservation(false, "OWNER_ONLY", claimId, null, pending.claimGen(), pending.claimGen());
                    }
                    if (!ReturnStatus.PENDING_CLAIM.name().equals(pending.status())) {
                        return new ClaimReservation(false, "NOT_PENDING_CLAIM", claimId, null, pending.claimGen(), pending.claimGen());
                    }
                    LoaderRow loader = selectLoader(conn, pending.loaderId());
                    if (loader == null || !LoaderStatus.REMOVED.name().equals(loader.status())) {
                        return new ClaimReservation(false, "LOADER_NOT_REMOVED", claimId, null, pending.claimGen(), pending.claimGen());
                    }
                    insertOp(conn, opId, "LOADER_CLAIM", executorUuid.toString(), pending.ownerUuid().toString(), null,
                            "loader_return:" + claimId, loader.worldFolderRelpath(), null, null,
                            "PENDING", "NOT_APPLICABLE", "APPLYING", null, nowMs);
                    long newGen = pending.claimGen() + 1;
                    int updated = updateReturnCas(conn, claimId, "CLAIMING", pending.claimGen(), newGen, opId, nowMs);
                    if (updated != 1) {
                        throw new IllegalStateException("claim CAS failed for " + claimId);
                    }
                    return new ClaimReservation(true, "OK", claimId, opId, pending.claimGen(), newGen);
                });
    }

    /** After the bare loader item was granted live: claim op APPLYING → LIVE_APPLIED. */
    public CompletableFuture<Boolean> markClaimLiveApplied(String claimId, String opId, long nowMs) {
        return db.call(
                conn -> {
                    ReturnRow pending = selectReturn(conn, claimId);
                    if (pending == null || !ReturnStatus.CLAIMING.name().equals(pending.status()) || !opId.equals(pending.claimOpId())) {
                        return false;
                    }
                    if (!opMatches(conn, opId, "APPLYING", "PENDING")) {
                        return false;
                    }
                    updateOp(conn, opId, "LIVE_APPLIED", "PENDING", "NOT_APPLICABLE", null, nowMs);
                    return true;
                });
    }

    /** After same-tick .dat verification: CLAIMING → CLAIMED and op → COMMITTED/VERIFIED in one TX. */
    public CompletableFuture<Boolean> completeClaim(String claimId, String opId, long claimGenBefore, UUID ownerUuid, long nowMs) {
        return db.call(
                conn -> {
                    ReturnRow pending = selectReturn(conn, claimId);
                    if (pending == null || !ReturnStatus.CLAIMING.name().equals(pending.status())
                            || pending.claimGen() != claimGenBefore + 1 || !ownerUuid.equals(pending.ownerUuid())
                            || !opId.equals(pending.claimOpId())) {
                        return false;
                    }
                    if (!opMatches(conn, opId, "LIVE_APPLIED", "PENDING")) {
                        return false;
                    }
                    updateReturnCas(conn, claimId, "CLAIMED", pending.claimGen(), pending.claimGen(), opId, nowMs);
                    updateOp(conn, opId, "COMMITTED", "VERIFIED", "NOT_APPLICABLE", null, nowMs);
                    return true;
                })
                .thenApply(
                        completed -> {
                            if (completed) {
                                // Only the durable CLAIMED confirmation clears the claim mark;
                                // failure/exception paths keep it (command layer mirrors this).
                                clearApplyStartedOp(opId);
                            }
                            return completed;
                        });
    }

    /**
     * Pre-grant rollback: only before the grant started — CLAIMING → PENDING_CLAIM (gen advanced so
     * stale attempts die) and the op FAILED_ROLLED_BACK with both states NOT_APPLICABLE.
     */
    public CompletableFuture<Boolean> rollbackClaimBeforeGrant(String claimId, String opId, long claimGenBefore, long nowMs) {
        return db.call(
                conn -> {
                    ReturnRow pending = selectReturn(conn, claimId);
                    if (pending == null || !ReturnStatus.CLAIMING.name().equals(pending.status())
                            || pending.claimGen() != claimGenBefore + 1 || !opId.equals(pending.claimOpId())) {
                        return false;
                    }
                    if (!opMatches(conn, opId, "APPLYING", "PENDING")) {
                        return false;
                    }
                    updateReturnCas(conn, claimId, "PENDING_CLAIM", pending.claimGen(), pending.claimGen() + 1, null, nowMs);
                    updateOp(conn, opId, "FAILED_ROLLED_BACK", "NOT_APPLICABLE", "NOT_APPLICABLE", null, nowMs);
                    return true;
                });
    }

    /**
     * Startup fallback isolation for interrupted {@code CLAIMING} returns — aligned with Stage A
     * §4.1 (no auto-promotion to CLAIMED / PENDING_CLAIM ever; quarantine only, with the reason
     * recorded in the op note). Stage A ({@code QolStageARecovery}) is the primary path; this
     * service-local sweep exists for callers that run before/without Stage A and must not diverge.
     */
    public CompletableFuture<List<String>> recoverClaimingOnStartup(long nowMs) {
        return db.call(
                        conn -> {
                            List<String> ids = new ArrayList<>();
                            try (PreparedStatement ps = conn.prepareStatement(
                                            "SELECT claim_id FROM pending_loader_returns WHERE status = 'CLAIMING'"
                                                    + " ORDER BY created_ms ASC, claim_id ASC");
                                    ResultSet rs = ps.executeQuery()) {
                                while (rs.next()) {
                                    ids.add(rs.getString(1));
                                }
                            }
                            return ids;
                        })
                .thenCompose(
                        claimIds -> {
                            List<String> recovered = new ArrayList<>();
                            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
                            for (String claimId : claimIds) {
                                chain = chain.thenCompose(
                                        ignored -> db.call(
                                                        conn -> {
                                                            ReturnRow pending = selectReturn(conn, claimId);
                                                            if (pending == null
                                                                    || !ReturnStatus.CLAIMING.name().equals(pending.status())) {
                                                                return false;
                                                            }
                                                            updateReturn(conn, claimId, "REVIEW_REQUIRED", pending.claimGen(), nowMs);
                                                            if (pending.claimOpId() != null) {
                                                                String[] states = selectOpStates(conn, pending.claimOpId());
                                                                if (states != null) {
                                                                    updateOp(conn, pending.claimOpId(), "REVIEW_REQUIRED",
                                                                            states[0], states[1],
                                                                            "startup CLAIMING isolation (§4.1): auto-promotion abolished",
                                                                            nowMs);
                                                                } else {
                                                                    updateOpStatusOnly(conn, pending.claimOpId(), "REVIEW_REQUIRED", nowMs);
                                                                }
                                                            }
                                                            return true;
                                                        })
                                                .thenApply(
                                                        ok -> {
                                                            if (ok) {
                                                                synchronized (recovered) {
                                                                    recovered.add(claimId);
                                                                }
                                                            }
                                                            return null;
                                                        }));
                            }
                            return chain.thenApply(ignored -> List.copyOf(recovered));
                        });
    }

    // ---- manual resolution (§4.4 (2) loader destinations, remaining_ms re-normalised to 0) ----

    /**
     * Approve precondition (anti-duplication): resolving to {@code REMOVED + PENDING_CLAIM} makes
     * the return claimable for a fresh item, so it is only allowed when the physical loader is
     * proven absent — either a static {@link StageAObservation} passing the strict-AND unlock
     * predicate, or an explicit operator confirmation recorded non-blank in the audit note.
     * Without either, approve fails closed and the row stays {@code REVIEW_REQUIRED}.
     */
    public static boolean evaluateResolveApprovePrecondition(
            String targetLoaderStatus, String targetReturnStatusOrNull,
            StageAObservation observationOrNull, boolean manualEntityAbsenceConfirmed, String note) {
        boolean approve = "REMOVED".equals(targetLoaderStatus)
                && ("PENDING_CLAIM".equals(targetReturnStatusOrNull) || "CLAIMED".equals(targetReturnStatusOrNull));
        if (!approve) {
            return true; // void / rollback destinations never mint a claimable return
        }
        boolean provenAbsent = observationOrNull != null
                && stageAAllowsUnlock(observationOrNull, "", 0, 0, 0);
        boolean manualConfirmed = manualEntityAbsenceConfirmed && note != null && !note.isBlank();
        return provenAbsent || manualConfirmed;
    }

    /**
     * Manual resolution of a REVIEW_REQUIRED loader (and optionally its return row) in one TX with
     * strict CAS + audit row. Targets are restricted to the spec destinations; remaining fuel is
     * always re-normalised to 0 — e.g. save-point-1 rollback resolves to OUT_OF_FUEL + VOIDED_MANUAL,
     * which frees the partial-unique return slot and allows a fresh break. Approve destinations
     * additionally require the precondition in {@link #evaluateResolveApprovePrecondition}
     * (legacy signature passes no proof, so approve fails closed here).
     */
    public CompletableFuture<Boolean> resolveLoaderAfterReview(
            String loaderId, String claimIdOrNull, String targetLoaderStatus, String targetReturnStatusOrNull,
            long expectedRuntimeGen, long expectedCheckpointSeq, String resolverUuid, String note, long nowMs) {
        return resolveLoaderAfterReview(
                loaderId, claimIdOrNull, targetLoaderStatus, targetReturnStatusOrNull,
                expectedRuntimeGen, expectedCheckpointSeq, resolverUuid, note, null, false, nowMs);
    }

    /** Full resolution form carrying the approve precondition proof (see class note above). */
    public CompletableFuture<Boolean> resolveLoaderAfterReview(
            String loaderId, String claimIdOrNull, String targetLoaderStatus, String targetReturnStatusOrNull,
            long expectedRuntimeGen, long expectedCheckpointSeq, String resolverUuid, String note,
            StageAObservation observationOrNull, boolean manualEntityAbsenceConfirmed, long nowMs) {
        if (!"REMOVED".equals(targetLoaderStatus) && !"OUT_OF_FUEL".equals(targetLoaderStatus)) {
            return CompletableFuture.completedFuture(false);
        }
        if (targetReturnStatusOrNull != null
                && !"VOIDED_MANUAL".equals(targetReturnStatusOrNull)
                && !"PENDING_CLAIM".equals(targetReturnStatusOrNull)
                && !"CLAIMED".equals(targetReturnStatusOrNull)) {
            return CompletableFuture.completedFuture(false);
        }
        if (!evaluateResolveApprovePrecondition(
                targetLoaderStatus, targetReturnStatusOrNull, observationOrNull, manualEntityAbsenceConfirmed, note)) {
            return CompletableFuture.completedFuture(false);
        }
        return db.call(
                conn -> {
                    LoaderRow row = selectLoader(conn, loaderId);
                    if (row == null || !LoaderStatus.REVIEW_REQUIRED.name().equals(row.status())
                            || row.runtimeGen() != expectedRuntimeGen || row.checkpointSeq() != expectedCheckpointSeq) {
                        return false;
                    }
                    ReturnRow pending = claimIdOrNull == null ? null : selectReturn(conn, claimIdOrNull);
                    if (claimIdOrNull != null
                            && (pending == null || !loaderId.equals(pending.loaderId())
                                    || !ReturnStatus.REVIEW_REQUIRED.name().equals(pending.status()))) {
                        return false;
                    }
                    updateLoader(conn, loaderId, targetLoaderStatus, 0L, row.status(), row.runtimeGen(), row.checkpointSeq(),
                            row.runtimeGen(), row.checkpointSeq() + 1, row.lastOpId(), row.breakGameTime(), nowMs);
                    if (pending != null) {
                        updateReturn(conn, pending.claimId(), targetReturnStatusOrNull, pending.claimGen(), nowMs);
                    }
                    String auditOpId = pending != null && pending.claimOpId() != null ? pending.claimOpId() : row.lastOpId();
                    if (auditOpId != null) {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "INSERT INTO qol_ops_audit(audit_id, op_id, resolver_uuid, decision, core_evidence_hash,"
                                        + " note, before_evidence, live_evidence, resolved_ms)"
                                        + " VALUES (?, ?, ?, 'FORCE_RESOLVED_MANUAL', NULL, ?, ?, ?, ?)")) {
                            ps.setString(1, UUID.randomUUID().toString());
                            ps.setString(2, auditOpId);
                            ps.setString(3, resolverUuid == null ? "CONSOLE" : resolverUuid);
                            ps.setString(4, note);
                            ps.setString(5, "loader=REVIEW_REQUIRED");
                            ps.setString(6, "loader=" + targetLoaderStatus + ";return=" + targetReturnStatusOrNull
                                    + ";approveProof=" + (observationOrNull != null ? "static-absent" : "none")
                                    + ";manualConfirmed=" + manualEntityAbsenceConfirmed);
                            ps.setLong(7, nowMs);
                            ps.executeUpdate();
                        }
                    }
                    return true;
                });
    }

    // ---- queries ----

    public CompletableFuture<LoaderRow> getLoader(String loaderId) {
        return db.call(conn -> selectLoader(conn, loaderId));
    }

    public CompletableFuture<LoaderRow> getLoaderAtBlock(UUID worldUuid, int x, int y, int z) {
        return db.call(
                conn -> queryLoader(conn,
                        "SELECT * FROM chunk_loaders WHERE world_uuid = ? AND block_x = ? AND block_y = ? AND block_z = ?"
                                + " ORDER BY CASE WHEN status = 'REMOVED' THEN 1 ELSE 0 END LIMIT 1",
                        worldUuid.toString(), x, y, z));
    }

    public CompletableFuture<LoaderRow> getLoaderAtChunk(UUID worldUuid, int chunkX, int chunkZ) {
        return db.call(
                conn -> queryLoader(conn,
                        "SELECT * FROM chunk_loaders WHERE world_uuid = ? AND chunk_x = ? AND chunk_z = ?"
                                + " AND status != 'REMOVED' LIMIT 1",
                        worldUuid.toString(), chunkX, chunkZ));
    }

    public CompletableFuture<ReturnRow> getReturn(String claimId) {
        return db.call(conn -> selectReturn(conn, claimId));
    }

    public CompletableFuture<ReturnRow> getActiveReturnByLoader(String loaderId) {
        return db.call(conn -> queryReturnByLoaderActive(conn, loaderId));
    }

    public CompletableFuture<Long> countActiveLoaders() {
        return db.call(conn -> countRows(conn, "SELECT COUNT(*) FROM chunk_loaders WHERE status != 'REMOVED'"));
    }

    public CompletableFuture<Long> countActiveByOwner(UUID ownerUuid) {
        return db.call(
                conn -> countRows(conn,
                        "SELECT COUNT(*) FROM chunk_loaders WHERE status != 'REMOVED' AND owner_uuid = ?",
                        ownerUuid.toString()));
    }

    /**
     * Every paused loader straight from the DB (oldest first). Startup / first-join resume must
     * use this DB-wide query, never the in-memory event index: loaders paused by a previous
     * process ({@code PAUSED_SHUTDOWN}) have no index entry at all after a restart.
     */
    public CompletableFuture<List<LoaderRow>> listPausedLoaders() {
        return db.call(
                conn -> {
                    List<LoaderRow> rows = new ArrayList<>();
                    try (PreparedStatement ps = conn.prepareStatement(
                                    "SELECT * FROM chunk_loaders WHERE status IN ('PAUSED_SHUTDOWN','PAUSED_EMPTY')"
                                            + " ORDER BY created_ms ASC, loader_id ASC");
                            ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            rows.add(mapLoader(rs));
                        }
                    }
                    return List.copyOf(rows);
                });
    }

    /**
     * Every non-{@code REMOVED} loader straight from the DB (oldest first): all eight remaining
     * states ({@code RESERVED} / {@code OUT_OF_FUEL} / {@code ACTIVATING} / {@code ACTIVE} /
     * {@code PAUSED_EMPTY} / {@code PAUSED_SHUTDOWN} / {@code REMOVING_PENDING_WORLD} /
     * {@code REVIEW_REQUIRED}). Used only for Stage B protection-index priming so the own QoL
     * SPI never reports {@code PROVEN_UNOWNED} for a loader that merely was not resumed.
     */
    public CompletableFuture<List<LoaderRow>> listNonRemovedLoaders() {
        return db.call(
                conn -> {
                    List<LoaderRow> rows = new ArrayList<>();
                    try (PreparedStatement ps = conn.prepareStatement(
                                    "SELECT * FROM chunk_loaders WHERE status != 'REMOVED'"
                                            + " ORDER BY created_ms ASC, loader_id ASC");
                            ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            rows.add(mapLoader(rs));
                        }
                    }
                    return List.copyOf(rows);
                });
    }

    /** All currently running ({@code ACTIVE}/{@code ACTIVATING}) loaders from the DB, oldest first. */
    public CompletableFuture<List<LoaderRow>> listRunningLoaders() {
        return db.call(
                conn -> {
                    List<LoaderRow> rows = new ArrayList<>();
                    try (PreparedStatement ps = conn.prepareStatement(
                                    "SELECT * FROM chunk_loaders WHERE status IN ('ACTIVE','ACTIVATING')"
                                            + " ORDER BY created_ms ASC, loader_id ASC");
                            ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            rows.add(mapLoader(rs));
                        }
                    }
                    return List.copyOf(rows);
                });
    }

    // ---- SQL helpers ----

    private static LoaderRow selectLoader(Connection conn, String loaderId) throws SQLException {
        if (loaderId == null) {
            return null;
        }
        return queryLoader(conn, "SELECT * FROM chunk_loaders WHERE loader_id = ?", loaderId);
    }

    private static ReturnRow selectReturn(Connection conn, String claimId) throws SQLException {
        if (claimId == null) {
            return null;
        }
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM pending_loader_returns WHERE claim_id = ?")) {
            ps.setString(1, claimId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapReturn(rs) : null;
            }
        }
    }

    private static ReturnRow queryReturnByLoaderActive(Connection conn, String loaderId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT * FROM pending_loader_returns WHERE loader_id = ?"
                        + " AND status IN ('LOCKED_PENDING_WORLD_SAVE','PENDING_CLAIM','CLAIMING','REVIEW_REQUIRED') LIMIT 1")) {
            ps.setString(1, loaderId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapReturn(rs) : null;
            }
        }
    }

    private static LoaderRow queryLoader(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapLoader(rs) : null;
            }
        }
    }

    private static void bind(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            Object value = params[i];
            if (value instanceof Integer integer) {
                ps.setInt(i + 1, integer);
            } else if (value instanceof Long longValue) {
                ps.setLong(i + 1, longValue);
            } else {
                ps.setString(i + 1, value == null ? null : value.toString());
            }
        }
    }

    private static LoaderRow mapLoader(ResultSet rs) throws SQLException {
        Object breakGameTime = rs.getObject("break_game_time");
        return new LoaderRow(
                rs.getString("loader_id"),
                UUID.fromString(rs.getString("owner_uuid")),
                UUID.fromString(rs.getString("world_uuid")),
                rs.getString("world_folder_relpath"),
                rs.getInt("chunk_x"),
                rs.getInt("chunk_z"),
                rs.getInt("block_x"),
                rs.getInt("block_y"),
                rs.getInt("block_z"),
                rs.getString("status"),
                rs.getLong("remaining_ms"),
                rs.getLong("runtime_gen"),
                rs.getLong("checkpoint_seq"),
                breakGameTime == null ? null : rs.getLong("break_game_time"),
                rs.getString("last_op_id"),
                rs.getLong("created_ms"),
                rs.getLong("updated_ms"));
    }

    private static ReturnRow mapReturn(ResultSet rs) throws SQLException {
        return new ReturnRow(
                rs.getString("claim_id"),
                rs.getString("loader_id"),
                UUID.fromString(rs.getString("owner_uuid")),
                rs.getString("status"),
                rs.getLong("claim_gen"),
                rs.getString("claim_op_id"),
                rs.getLong("created_ms"),
                rs.getLong("updated_ms"));
    }

    private static long countRows(Connection conn, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        }
    }

    /** {@code [player_dat_state, world_entity_state]} for an op, or null when the op row is absent. */
    private static String[] selectOpStates(Connection conn, String opId) throws SQLException {
        if (opId == null) {
            return null;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT player_dat_state, world_entity_state FROM qol_ops WHERE op_id = ?")) {
            ps.setString(1, opId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new String[] {rs.getString(1), rs.getString(2)} : null;
            }
        }
    }

    private static boolean opMatches(Connection conn, String opId, String expectedStatus, String expectedDatState)
            throws SQLException {
        if (opId == null) {
            return false;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT status, player_dat_state FROM qol_ops WHERE op_id = ?")) {
            ps.setString(1, opId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                if (!expectedStatus.equals(rs.getString(1))) {
                    return false;
                }
                return expectedDatState == null || expectedDatState.equals(rs.getString(2));
            }
        }
    }

    private static boolean hasUnfinishedOp(Connection conn, String opId) throws SQLException {
        if (opId == null) {
            return false;
        }
        try (PreparedStatement ps = conn.prepareStatement("SELECT status FROM qol_ops WHERE op_id = ?")) {
            ps.setString(1, opId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                String status = rs.getString(1);
                return "APPLYING".equals(status) || "LIVE_APPLIED".equals(status);
            }
        }
    }

    /**
     * Strict CAS update of chunk_loaders on
     * {@code (loader_id, status, runtime_gen, checkpoint_seq)}; callers pass the freshly re-read
     * row's values from the same TX, so a mismatch here means a genuine concurrent transition.
     */
    private static void updateLoader(
            Connection conn, String loaderId, String newStatus, long newRemainingMs, String expectedStatus,
            long expectedRuntimeGen, long expectedCheckpointSeq, long newRuntimeGen, long newCheckpointSeq,
            String lastOpId, Long breakGameTime, long nowMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE chunk_loaders SET status = ?, remaining_ms = ?, runtime_gen = ?, checkpoint_seq = ?,"
                        + " last_op_id = ?, break_game_time = ?, updated_ms = ?"
                        + " WHERE loader_id = ? AND status = ? AND runtime_gen = ? AND checkpoint_seq = ?")) {
            ps.setString(1, newStatus);
            ps.setLong(2, newRemainingMs);
            ps.setLong(3, newRuntimeGen);
            ps.setLong(4, newCheckpointSeq);
            ps.setString(5, lastOpId);
            if (breakGameTime == null) {
                ps.setNull(6, java.sql.Types.INTEGER);
            } else {
                ps.setLong(6, breakGameTime);
            }
            ps.setLong(7, nowMs);
            ps.setString(8, loaderId);
            ps.setString(9, expectedStatus);
            ps.setLong(10, expectedRuntimeGen);
            ps.setLong(11, expectedCheckpointSeq);
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("chunk_loaders CAS failed for " + loaderId);
            }
        }
    }

    private static void updateLoaderLastOp(Connection conn, LoaderRow row, String opId, long nowMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE chunk_loaders SET last_op_id = ?, updated_ms = ? WHERE loader_id = ? AND status = ?"
                        + " AND runtime_gen = ? AND checkpoint_seq = ?")) {
            ps.setString(1, opId);
            ps.setLong(2, nowMs);
            ps.setString(3, row.loaderId());
            ps.setString(4, row.status());
            ps.setLong(5, row.runtimeGen());
            ps.setLong(6, row.checkpointSeq());
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("chunk_loaders last_op CAS failed for " + row.loaderId());
            }
        }
    }

    private static void updateOp(
            Connection conn, String opId, String newStatus, String playerDatState, String worldEntityState,
            String note, long nowMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE qol_ops SET status = ?, player_dat_state = ?, world_entity_state = ?, note = ?, updated_ms = ?"
                        + " WHERE op_id = ?")) {
            ps.setString(1, newStatus);
            ps.setString(2, playerDatState);
            ps.setString(3, worldEntityState);
            ps.setString(4, note);
            ps.setLong(5, nowMs);
            ps.setString(6, opId);
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("qol_ops update failed for " + opId);
            }
        }
    }

    private static void updateOpStatusOnly(Connection conn, String opId, String newStatus, long nowMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE qol_ops SET status = ?, updated_ms = ? WHERE op_id = ?")) {
            ps.setString(1, newStatus);
            ps.setLong(2, nowMs);
            ps.setString(3, opId);
            ps.executeUpdate();
        }
    }

    private static void updateReturn(Connection conn, String claimId, String newStatus, long newClaimGen, long nowMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE pending_loader_returns SET status = ?, claim_gen = ?, updated_ms = ? WHERE claim_id = ?")) {
            ps.setString(1, newStatus);
            ps.setLong(2, newClaimGen);
            ps.setLong(3, nowMs);
            ps.setString(4, claimId);
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("pending_loader_returns update failed for " + claimId);
            }
        }
    }

    private static int updateReturnCas(
            Connection conn, String claimId, String newStatus, long expectedGen, long newGen, String claimOpId, long nowMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE pending_loader_returns SET status = ?, claim_gen = ?, claim_op_id = ?, updated_ms = ?"
                        + " WHERE claim_id = ? AND claim_gen = ?")) {
            ps.setString(1, newStatus);
            ps.setLong(2, newGen);
            ps.setString(3, claimOpId);
            ps.setLong(4, nowMs);
            ps.setString(5, claimId);
            ps.setLong(6, expectedGen);
            return ps.executeUpdate();
        }
    }

    private void insertOp(
            Connection conn, String opId, String opType, String actorUuid, String ownerUuid, String sessionId,
            String targetKey, String worldFolderRelpath, Integer worldMinY, Integer worldMaxY,
            String playerDatState, String worldEntityState, String status, String note, long nowMs) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO qol_ops(op_id, op_type, actor_uuid, owner_uuid, session_id, target_key, world_folder_relpath,"
                        + " world_min_y, world_max_y, coord_op_gen, op_gen, boot_gen, player_dat_state, world_entity_state,"
                        + " status, note, created_ms, updated_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, 1, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, opId);
            ps.setString(2, opType);
            ps.setString(3, actorUuid);
            ps.setString(4, ownerUuid);
            ps.setString(5, sessionId);
            ps.setString(6, targetKey);
            ps.setString(7, worldFolderRelpath);
            if (worldMinY == null) {
                ps.setNull(8, java.sql.Types.INTEGER);
            } else {
                ps.setInt(8, worldMinY);
            }
            if (worldMaxY == null) {
                ps.setNull(9, java.sql.Types.INTEGER);
            } else {
                ps.setInt(9, worldMaxY);
            }
            ps.setLong(10, db.bootGen());
            ps.setString(11, playerDatState);
            ps.setString(12, worldEntityState);
            ps.setString(13, status);
            ps.setString(14, note);
            ps.setLong(15, nowMs);
            ps.setLong(16, nowMs);
            ps.executeUpdate();
        }
    }

    private static String describe(Throwable ex) {
        if (ex == null) {
            return "";
        }
        Throwable cause = ex;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return cause.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }
}
