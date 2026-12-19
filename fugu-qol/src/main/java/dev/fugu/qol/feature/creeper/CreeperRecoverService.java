package dev.fugu.qol.feature.creeper;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.feature.creeper.CreeperPorts.ProtectionVerdict;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Q-12 six-point chain (§4.2): point-1 reservation (TTL {@code +100t}, backed flag set at point 2),
 * point-2 one-TX persistence, point-3 two-pass batch verification (pass-1 failure is terminal),
 * point-4 self-removal + memory transition, point-5 restore re-authorization (entity-conflict wait
 * only, 5×20t), point-6 restore + memory reinitialization. No chunk is ever force-loaded here.
 */
public final class CreeperRecoverService {

    public static final long RESERVATION_TTL_TICKS = 100L;

    public static final class CaptureReservation {
        private final String opId;
        private final UUID worldUuid;
        private final List<CreeperRestorePlanner.Candidate> captured;
        private final long expireTick;
        private final Map<ChunkSealTracker.CellKey, Long> epochByCell;
        private final Map<ChunkSealTracker.CellKey, Long> sessionByCell;
        private volatile boolean backedByApplyingOp;
        private List<ChunkSealTracker.CellKey> vanillaBlasted = List.of();

        CaptureReservation(String opId, UUID worldUuid, List<CreeperRestorePlanner.Candidate> captured, long expireTick) {
            this(opId, worldUuid, captured, expireTick, Map.of(), Map.of());
        }

        CaptureReservation(String opId, UUID worldUuid, List<CreeperRestorePlanner.Candidate> captured, long expireTick,
                Map<ChunkSealTracker.CellKey, Long> epochByCell, Map<ChunkSealTracker.CellKey, Long> sessionByCell) {
            this.opId = opId;
            this.worldUuid = worldUuid;
            this.captured = List.copyOf(captured);
            this.expireTick = expireTick;
            this.epochByCell = epochByCell == null ? Map.of() : Map.copyOf(epochByCell);
            this.sessionByCell = sessionByCell == null ? Map.of() : Map.copyOf(sessionByCell);
        }

        /** Per-cell captured world epoch (cells hold their own capture epoch, never a batch proxy). */
        public Map<ChunkSealTracker.CellKey, Long> epochByCell() {
            return epochByCell;
        }

        /** Per-cell captured own-chunk session seq. */
        public Map<ChunkSealTracker.CellKey, Long> sessionByCell() {
            return sessionByCell;
        }

        public long epochOf(ChunkSealTracker.CellKey coord) {
            Long v = epochByCell.get(coord);
            return v == null ? Long.MIN_VALUE : v;
        }

        public long sessionOf(ChunkSealTracker.CellKey coord) {
            Long v = sessionByCell.get(coord);
            return v == null ? Long.MIN_VALUE : v;
        }

        public String opId() {
            return opId;
        }

        public UUID worldUuid() {
            return worldUuid;
        }

        public List<CreeperRestorePlanner.Candidate> captured() {
            return captured;
        }

        public long expireTick() {
            return expireTick;
        }

        public boolean backedByApplyingOp() {
            return backedByApplyingOp;
        }

        void markBacked(List<ChunkSealTracker.CellKey> vanilla) {
            this.vanillaBlasted = vanilla == null ? List.of() : List.copyOf(vanilla);
            this.backedByApplyingOp = true;
        }

        public List<ChunkSealTracker.CellKey> vanillaBlasted() {
            return vanillaBlasted;
        }

        public boolean expiredAt(long tick) {
            return !backedByApplyingOp && tick > expireTick;
        }
    }

    public enum RestoreDecision {
        PROCEED,
        WAIT_CONFLICT,
        SKIP_CONFLICT,
        REVIEW_REQUIRED
    }

    private final CreeperStore store;
    private final CreeperPorts.Ports ports;
    private final QolConfig config;
    private final java.util.function.Supplier<QolConfig> configSupplier;
    private final ChunkSealTracker tracker;
    private final CreeperMetrics metrics;
    private volatile ApplyStartedRegistry applyStartedRegistry;
    private final Map<String, CaptureReservation> reservations = new LinkedHashMap<>();
    /** DB-backed {@code world_provenance_epoch} cache (filled by {@link #preloadWorldEpochs}). */
    private final Map<UUID, Long> epochCache = new ConcurrentHashMap<>();

    public CreeperRecoverService(
            CreeperStore store, CreeperPorts.Ports ports, QolConfig config, ChunkSealTracker tracker, CreeperMetrics metrics) {
        this(store, ports, () -> config == null ? QolConfig.allDisabled() : config, tracker, metrics, null);
    }

    /** Live-config constructor (preferred): {@code /qol reload} applies without rewiring. */
    public CreeperRecoverService(
            CreeperStore store, CreeperPorts.Ports ports, java.util.function.Supplier<QolConfig> configSupplier,
            ChunkSealTracker tracker, CreeperMetrics metrics) {
        this(store, ports, configSupplier, tracker, metrics, null);
    }

    /**
     * Full constructor with the shared {@link ApplyStartedRegistry}: self-removal and
     * per-cell restore mutations are marked before they start and cleared only once their
     * durable {@code SELF_REMOVED}/{@code RESTORED} transition succeeds.
     */
    public CreeperRecoverService(
            CreeperStore store, CreeperPorts.Ports ports, java.util.function.Supplier<QolConfig> configSupplier,
            ChunkSealTracker tracker, CreeperMetrics metrics, ApplyStartedRegistry applyStartedRegistry) {
        this.store = Objects.requireNonNull(store, "store");
        this.ports = ports == null ? CreeperPorts.Ports.failClosed() : ports;
        this.configSupplier = configSupplier == null ? () -> QolConfig.allDisabled() : configSupplier;
        this.config = currentConfig();
        this.tracker = Objects.requireNonNull(tracker, "tracker");
        this.metrics = metrics == null ? new CreeperMetrics() : metrics;
        this.applyStartedRegistry = applyStartedRegistry;
    }

    /** Late-wires the shared apply-started registry (Fix-B alternative to the constructor). */
    public void setApplyStartedRegistry(ApplyStartedRegistry applyStartedRegistry) {
        this.applyStartedRegistry = applyStartedRegistry;
    }

    public ApplyStartedRegistry applyStartedRegistry() {
        return applyStartedRegistry;
    }

    /** Marks the irreversible physical apply as started (Step 2c blind-rollback guard). */
    private void markApplyStarted(String opId) {
        ApplyStartedRegistry registry = applyStartedRegistry;
        if (registry != null) {
            registry.markApplyStarted(opId);
        }
    }

    /** Clears the apply-started mark; call ONLY after the durable transition succeeded. */
    private void clearApplyStarted(String opId) {
        ApplyStartedRegistry registry = applyStartedRegistry;
        if (registry != null) {
            registry.clearApplyStarted(opId);
        }
    }

    // ---- world provenance epochs (DB-backed cache) ----

    /**
     * Asynchronously loads {@code world_provenance_epoch} for every supplied world from the DB
     * ({@code qol_world_epochs}) and populates the cache. Worlds whose row is absent cache as
     * {@code 0} (the DB default — never a stale in-memory fiction). Individual load failures
     * leave that world uncached (callers must treat it as not-loaded, not as epoch 0).
     * Returns the loaded subset. Called at startup (Stage B) and on {@code WorldLoadEvent}.
     */
    public CompletableFuture<Map<UUID, Long>> preloadWorldEpochs(Collection<UUID> worldUuids) {
        if (worldUuids == null || worldUuids.isEmpty()) {
            return CompletableFuture.completedFuture(Map.of());
        }
        List<CompletableFuture<?>> pending = new ArrayList<>();
        for (UUID worldUuid : worldUuids) {
            if (worldUuid == null) {
                continue;
            }
            pending.add(
                    store.worldEpoch(worldUuid)
                            .whenComplete(
                                    (epoch, ex) -> {
                                        if (ex == null && epoch != null) {
                                            epochCache.put(worldUuid, epoch);
                                        }
                                    })
                            .exceptionally(ignored -> null));
        }
        return CompletableFuture.allOf(pending.toArray(new CompletableFuture<?>[0]))
                .thenApply(
                        ignored -> {
                            Map<UUID, Long> loaded = new LinkedHashMap<>();
                            for (UUID worldUuid : worldUuids) {
                                if (worldUuid != null) {
                                    Long epoch = epochCache.get(worldUuid);
                                    if (epoch != null) {
                                        loaded.put(worldUuid, epoch);
                                    }
                                }
                            }
                            return Map.copyOf(loaded);
                        });
    }

    /** Cached DB epoch for a world, empty when never preloaded (never a fabricated 0). */
    public Optional<Long> cachedWorldEpoch(UUID worldUuid) {
        return worldUuid == null ? Optional.empty() : Optional.ofNullable(epochCache.get(worldUuid));
    }

    /** True when this world's epoch has been loaded from the DB into the cache. */
    public boolean isWorldEpochLoaded(UUID worldUuid) {
        return worldUuid != null && epochCache.containsKey(worldUuid);
    }

    /** Cache accessor with the historical 0 fallback (only meaningful after preload). */
    public long currentWorldEpochCached(UUID worldUuid) {
        return worldUuid == null ? 0L : epochCache.getOrDefault(worldUuid, 0L);
    }

    /** Updates the cache (command-invalidation resync writes the DB-confirmed value here). */
    public void putCachedWorldEpoch(UUID worldUuid, long epoch) {
        if (worldUuid != null) {
            epochCache.put(worldUuid, epoch);
        }
    }

    public QolConfig currentConfig() {
        try {
            QolConfig c = configSupplier == null ? null : configSupplier.get();
            return c == null ? (config == null ? QolConfig.allDisabled() : config) : c;
        } catch (Throwable ignored) {
            return config == null ? QolConfig.allDisabled() : config;
        }
    }

    public ChunkSealTracker tracker() {
        return tracker;
    }

    public CreeperMetrics metrics() {
        return metrics;
    }

    public boolean featureEnabled() {
        return currentConfig().featureEnabled(QolConfig.Feature.Q12_CREEPER_RECOVER);
    }

    // ---- point 1 ----

    /**
     * Point-1 gate + in-memory reservation. {@code currentData} must supply decision-relevant live
     * BlockData for every captured coord and all 6 neighbors (sealed-map comparisons happen here).
     * Returns empty (no reservation, vanilla proceeds untouched) on any failed gate.
     */
    public synchronized Optional<CaptureReservation> reservePoint1(
            String opId,
            UUID worldUuid,
            String worldName,
            List<CreeperRestorePlanner.Candidate> explosionCandidates,
            Map<ChunkSealTracker.CellKey, String> currentData,
            Map<ChunkSealTracker.CellKey, String> sealedMap,
            long currentEpoch,
            long currentBootGen,
            long chunkSessionSeq,
            boolean allNeighborChunksLoaded,
            int activeCellsInWorld,
            long currentTick,
            boolean intakeOpen,
            boolean shuttingDown,
            boolean dbHealthy) {
        Map<ChunkSealTracker.CellKey, Long> epochByCell = new LinkedHashMap<>();
        Map<ChunkSealTracker.CellKey, Long> sessionByCell = new LinkedHashMap<>();
        if (explosionCandidates != null) {
            for (var c : explosionCandidates) {
                if (c != null && c.coord() != null) {
                    epochByCell.put(c.coord(), currentEpoch);
                    sessionByCell.put(c.coord(), chunkSessionSeq);
                }
            }
        }
        return reservePoint1PerCell(opId, worldUuid, worldName, explosionCandidates, currentData, sealedMap,
                epochByCell, sessionByCell, allNeighborChunksLoaded, activeCellsInWorld, currentTick,
                intakeOpen, shuttingDown, dbHealthy);
    }

    /**
     * Per-cell point-1 gate: every captured cell carries its own capture epoch and its own chunk
     * session seq; both are re-verified per cell against the tracker at reservation time and stored
     * on the reservation + DB rows (never a single batch-uniform proxy).
     */
    public synchronized Optional<CaptureReservation> reservePoint1PerCell(
            String opId,
            UUID worldUuid,
            String worldName,
            List<CreeperRestorePlanner.Candidate> explosionCandidates,
            Map<ChunkSealTracker.CellKey, String> currentData,
            Map<ChunkSealTracker.CellKey, String> sealedMap,
            Map<ChunkSealTracker.CellKey, Long> epochByCell,
            Map<ChunkSealTracker.CellKey, Long> sessionByCell,
            boolean allNeighborChunksLoaded,
            int activeCellsInWorld,
            long currentTick,
            boolean intakeOpen,
            boolean shuttingDown,
            boolean dbHealthy) {
        if (!featureEnabled() || !intakeOpen || shuttingDown || !dbHealthy) {
            return Optional.empty();
        }
        if (worldName != null && currentConfig().isWorldExcluded(worldName)) {
            return Optional.empty();
        }
        if (currentConfig().creeperAllowedWorlds() != null
                && !currentConfig().creeperAllowedWorlds().isEmpty()
                && !currentConfig().creeperAllowedWorlds().contains(worldName)) {
            return Optional.empty();
        }
        if (!ports.vanillaWorld().isVanillaStandardWorld(worldUuid, worldName)) {
            return Optional.empty();
        }
        if (!allNeighborChunksLoaded || currentData == null || sealedMap == null) {
            return Optional.empty();
        }
        List<CreeperRestorePlanner.Candidate> capped =
                CreeperRestorePlanner.capCaptured(
                        explosionCandidates,
                        activeCellsInWorld,
                        currentConfig().creeperMaxCellsPerExplosion(),
                        currentConfig().creeperMaxCellsPerWorld());
        if (capped.isEmpty()) {
            return Optional.empty();
        }
        for (var c : capped) {
            var coord = c.coord();
            if (!tracker.isSealed(worldUuid, coord.chunkX(), coord.chunkZ())) {
                return Optional.empty();
            }
            if (!tracker.isCleanForCapture(coord)) {
                return Optional.empty();
            }
            Long cellSession = sessionByCell == null ? null : sessionByCell.get(coord);
            if (cellSession == null
                    || tracker.sessionSeq(worldUuid, coord.chunkX(), coord.chunkZ()) != cellSession) {
                return Optional.empty();
            }
            if (epochByCell == null || !epochByCell.containsKey(coord)) {
                return Optional.empty();
            }
            String current = currentData.get(coord);
            if (current == null || !Objects.equals(current, c.originBlockData())) {
                return Optional.empty();
            }
            if (!Objects.equals(sealedMap.get(coord), c.originBlockData())) {
                return Optional.empty();
            }
            if (ports.protection().queryBlock(worldUuid, coord.x(), coord.y(), coord.z())
                    != ProtectionVerdict.PROVEN_UNOWNED) {
                return Optional.empty();
            }
        }
        // no overlapping active reservation for the same coords
        for (CaptureReservation existing : reservations.values()) {
            for (var c : capped) {
                for (var e : existing.captured()) {
                    if (e.coord().equals(c.coord())) {
                        return Optional.empty();
                    }
                }
            }
        }
        Map<ChunkSealTracker.CellKey, Long> cappedEpochs = new LinkedHashMap<>();
        Map<ChunkSealTracker.CellKey, Long> cappedSessions = new LinkedHashMap<>();
        for (var c : capped) {
            cappedEpochs.put(c.coord(), epochByCell.get(c.coord()));
            cappedSessions.put(c.coord(), sessionByCell.get(c.coord()));
        }
        var reservation = new CaptureReservation(
                opId, worldUuid, capped, currentTick + RESERVATION_TTL_TICKS, cappedEpochs, cappedSessions);
        reservations.put(opId, reservation);
        return Optional.of(reservation);
    }

    public synchronized void releaseReservation(String opId) {
        if (opId != null) {
            reservations.remove(opId);
        }
    }

    /** Orphan expiry: only un-backed reservations expire (backed ones are released explicitly). */
    public synchronized List<CaptureReservation> pruneExpiredReservations(long currentTick) {
        List<CaptureReservation> expired = new ArrayList<>();
        var it = reservations.values().iterator();
        while (it.hasNext()) {
            var r = it.next();
            if (r.expiredAt(currentTick)) {
                expired.add(r);
                it.remove();
            }
        }
        return expired;
    }

    // ---- point 2 ----

    public CompletableFuture<Boolean> persistPoint2(
            CaptureReservation reservation,
            List<ChunkSealTracker.CellKey> vanillaBlasted,
            String targetKey,
            String worldFolderRelpath,
            long currentEpoch,
            long chunkSessionSeq,
            long restoreDueMs,
            long nowMs) {
        Objects.requireNonNull(reservation, "reservation");
        reservation.markBacked(vanillaBlasted);
        return store.insertCaptureTx(
                        reservation.opId(),
                        targetKey,
                        worldFolderRelpath,
                        tracker.bootGen(),
                        currentEpoch,
                        reservation.worldUuid(),
                        reservation.captured(),
                        vanillaBlasted,
                        chunkSessionSeq,
                        reservation.sessionByCell().isEmpty() ? null : reservation.sessionByCell(),
                        restoreDueMs,
                        nowMs)
                .thenApply(
                        v -> {
                            synchronized (this) {
                                reservations.remove(reservation.opId());
                            }
                            for (var c : reservation.captured()) {
                                tracker.initCell(c.coord());
                            }
                            return true;
                        })
                .exceptionally(
                        ex -> {
                            synchronized (CreeperRecoverService.this) {
                                reservations.remove(reservation.opId());
                            }
                            return false;
                        });
    }

    // ---- point 3 pass 1 / pass 2, point 4 ----

    /**
     * Point-3 pass 1 (batch): every captured cell still equals its origin and every 6-face neighbor
     * satisfies the pass-1 rule; all protection queries must be PROVEN_UNOWNED. Any failure is
     * terminal for the whole batch (caller persists SKIPPED_CONFLICT + FAILED_ROLLED_BACK).
     */
    public boolean pass1AllClean(
            List<CreeperRestorePlanner.Candidate> captured,
            Set<ChunkSealTracker.CellKey> vanillaBlasted,
            Map<ChunkSealTracker.CellKey, String> currentData,
            Map<ChunkSealTracker.CellKey, String> sealedMap,
            boolean intakeOpen,
            boolean shuttingDown,
            boolean dbHealthy,
            long currentEpoch,
            long captureEpoch,
            long currentChunkSessionSeq,
            long captureChunkSessionSeq) {
        Map<ChunkSealTracker.CellKey, Long> curEpoch = new LinkedHashMap<>();
        Map<ChunkSealTracker.CellKey, Long> capEpoch = new LinkedHashMap<>();
        Map<ChunkSealTracker.CellKey, Long> curSession = new LinkedHashMap<>();
        Map<ChunkSealTracker.CellKey, Long> capSession = new LinkedHashMap<>();
        if (captured != null) {
            for (var c : captured) {
                if (c != null && c.coord() != null) {
                    curEpoch.put(c.coord(), currentEpoch);
                    capEpoch.put(c.coord(), captureEpoch);
                    curSession.put(c.coord(), currentChunkSessionSeq);
                    capSession.put(c.coord(), captureChunkSessionSeq);
                }
            }
        }
        return pass1AllCleanPerCell(captured, vanillaBlasted, currentData, sealedMap,
                intakeOpen, shuttingDown, dbHealthy, curEpoch, capEpoch, curSession, capSession);
    }

    /**
     * Per-cell pass 1: every captured cell's current epoch/session must equal its own captured
     * epoch/session (no batch-uniform proxy comparison).
     */
    public boolean pass1AllCleanPerCell(
            List<CreeperRestorePlanner.Candidate> captured,
            Set<ChunkSealTracker.CellKey> vanillaBlasted,
            Map<ChunkSealTracker.CellKey, String> currentData,
            Map<ChunkSealTracker.CellKey, String> sealedMap,
            boolean intakeOpen,
            boolean shuttingDown,
            boolean dbHealthy,
            Map<ChunkSealTracker.CellKey, Long> currentEpochByCell,
            Map<ChunkSealTracker.CellKey, Long> captureEpochByCell,
            Map<ChunkSealTracker.CellKey, Long> currentSessionByCell,
            Map<ChunkSealTracker.CellKey, Long> captureSessionByCell) {
        if (!intakeOpen || shuttingDown || !dbHealthy) {
            return false;
        }
        if (captured == null || currentData == null || sealedMap == null
                || currentEpochByCell == null || captureEpochByCell == null
                || currentSessionByCell == null || captureSessionByCell == null) {
            return false;
        }
        Map<ChunkSealTracker.CellKey, String> origins = CreeperRestorePlanner.originsOf(captured);
        for (var c : captured) {
            var coord = c.coord();
            if (!Objects.equals(currentEpochByCell.get(coord), captureEpochByCell.get(coord))) {
                return false;
            }
            if (!Objects.equals(currentSessionByCell.get(coord), captureSessionByCell.get(coord))) {
                return false;
            }
            if (!tracker.isCleanForCapture(coord)) {
                return false;
            }
            if (!Objects.equals(currentData.get(coord), c.originBlockData())) {
                return false;
            }
            if (ports.protection().queryBlock(coord.worldUuid(), coord.x(), coord.y(), coord.z())
                    != ProtectionVerdict.PROVEN_UNOWNED) {
                return false;
            }
            for (var n : neighbors6(coord)) {
                if (CreeperRestorePlanner.checkNeighborPass1(
                                n, currentData.get(n), sealedMap, origins, vanillaBlasted)
                        != CreeperRestorePlanner.AdjacencyVerdict.OK) {
                    return false;
                }
            }
        }
        return true;
    }

    public static List<ChunkSealTracker.CellKey> neighbors6(ChunkSealTracker.CellKey c) {
        UUID w = c.worldUuid();
        return List.of(
                new ChunkSealTracker.CellKey(w, c.x() + 1, c.y(), c.z()),
                new ChunkSealTracker.CellKey(w, c.x() - 1, c.y(), c.z()),
                new ChunkSealTracker.CellKey(w, c.x(), c.y() + 1, c.z()),
                new ChunkSealTracker.CellKey(w, c.x(), c.y() - 1, c.z()),
                new ChunkSealTracker.CellKey(w, c.x(), c.y(), c.z() + 1),
                new ChunkSealTracker.CellKey(w, c.x(), c.y(), c.z() - 1));
    }

    /**
     * Point-3 pass 2 + point 4: removes every captured cell inside its self-mutation scope, then
     * transitions memory {@code cell_gen=1} (tainted unchanged) and persists
     * {@code SELF_REMOVED(removed_cell_gen=1)} + {@code LIVE_APPLIED} in one TX.
     * {@code remover} performs the actual block mutation and returns the post-mutation BlockData
     * string (expected {@code minecraft:air[...]}); any non-AIR result fails the batch terminally.
     */
    public CompletableFuture<Boolean> applySelfRemoval(
            String opId,
            List<CreeperRestorePlanner.Candidate> captured,
            Function<ChunkSealTracker.CellKey, String> remover,
            long nowMs) {
        Objects.requireNonNull(remover, "remover");
        // Irreversible physical apply starts with the first self-removal mutation: mark
        // BEFORE the loop so Step 2c can never blindly roll this batch back. Cleared only
        // when the durable SELF_REMOVED + LIVE_APPLIED TX below succeeds.
        markApplyStarted(opId);
        // Pass 2 (only reached after pass 1 passed in the caller).
        boolean allApplied = true;
        List<ChunkSealTracker.CellKey> applied = new ArrayList<>();
        for (var c : captured) {
            String after;
            try {
                try (var scope =
                        SelfBlockMutationScope.enter(
                                c.coord(), opId, c.originBlockData(), "minecraft:air")) {
                    after = remover.apply(c.coord());
                }
            } catch (RuntimeException ex) {
                allApplied = false;
                break;
            }
            if (after == null || !NaturalMaterials.isAir(after)) {
                allApplied = false;
                break;
            }
            applied.add(c.coord());
        }
        if (!allApplied) {
            // Mid-pass-2 failure after at least one cell was already mutated cannot be rolled
            // back safely: quarantine as REVIEW_REQUIRED instead of a clean FAILED_ROLLED_BACK.
            if (!applied.isEmpty()) {
                return store.quarantineBatchTx(opId, "pass2 partial failure after mutation", nowMs)
                        .thenApply(rows -> false);
            }
            return store.failBatchTx(opId, nowMs).thenApply(rows -> false);
        }
        for (var coord : applied) {
            if (!tracker.selfRemoveTransition(coord)) {
                return store.quarantineBatchTx(opId, "memory self-remove transition failed", nowMs)
                        .thenApply(rows -> false);
            }
        }
        List<ChunkSealTracker.CellKey> coords = captured.stream().map(CreeperRestorePlanner.Candidate::coord).toList();
        return store.markSelfRemovedTx(opId, coords, nowMs)
                .thenApply(
                        rows -> {
                            if (rows != coords.size()) {
                                store.quarantineBatchTx(opId, "SELF_REMOVED CAS incomplete", nowMs);
                                return false;
                            }
                            // Durable SELF_REMOVED + LIVE_APPLIED landed: mark may clear.
                            clearApplyStarted(opId);
                            return true;
                        });
    }

    // ---- point 5 ----

    public enum RestoreGate {
        PROCEED,
        WAIT_CONFLICT,
        SKIP_CONFLICT
    }

    /**
     * Point-5 re-authorization (after the RESTORING durable write, back on the main thread).
     * Entity conflict alone waits (bounded by the caller retry budget); everything else skips.
     */
    public RestoreDecision preRestoreGate(
            CreeperStore.RestoreCell cell,
            String liveBlockData,
            Map<ChunkSealTracker.CellKey, String> neighborData,
            Map<ChunkSealTracker.CellKey, String> sealedMap,
            Set<ChunkSealTracker.CellKey> vanillaBlasted,
            Map<ChunkSealTracker.CellKey, String> capturedOrigins,
            long currentEpoch,
            boolean allChunksLoadedAndSessionCurrent,
            boolean intakeOpen,
            boolean shuttingDown,
            boolean dbHealthy,
            boolean entityConflictPresent,
            int retriesSoFar) {
        if (!intakeOpen || shuttingDown || !dbHealthy) {
            return RestoreDecision.SKIP_CONFLICT;
        }
        if (cell == null || cell.captureBootGen() != tracker.bootGen()) {
            return RestoreDecision.SKIP_CONFLICT;
        }
        if (cell.captureWorldEpoch() != currentEpoch) {
            return RestoreDecision.SKIP_CONFLICT;
        }
        if (!allChunksLoadedAndSessionCurrent) {
            return RestoreDecision.SKIP_CONFLICT;
        }
        if (liveBlockData == null || !NaturalMaterials.isAir(liveBlockData)) {
            return RestoreDecision.SKIP_CONFLICT;
        }
        var coord = new ChunkSealTracker.CellKey(UUID.fromString(cell.worldUuid()), cell.x(), cell.y(), cell.z());
        int removedGen = cell.removedCellGen() == null ? Integer.MIN_VALUE : cell.removedCellGen();
        if (!tracker.isCleanForRestore(coord, removedGen)) {
            return RestoreDecision.SKIP_CONFLICT;
        }
        if (neighborData != null) {
            for (var n : neighbors6(coord)) {
                if (CreeperRestorePlanner.checkNeighborRestore(
                                n, neighborData.get(n), sealedMap, capturedOrigins, vanillaBlasted, tracker)
                        != CreeperRestorePlanner.AdjacencyVerdict.OK) {
                    return RestoreDecision.SKIP_CONFLICT;
                }
            }
        }
        if (ports.protection().queryBlock(coord.worldUuid(), coord.x(), coord.y(), coord.z())
                != ProtectionVerdict.PROVEN_UNOWNED) {
            return RestoreDecision.SKIP_CONFLICT;
        }
        if (entityConflictPresent) {
            return CreeperRestorePlanner.conflictRetryExhausted(retriesSoFar)
                    ? RestoreDecision.SKIP_CONFLICT
                    : RestoreDecision.WAIT_CONFLICT;
        }
        return RestoreDecision.PROCEED;
    }

    // ---- point 6 ----

    /**
     * Point-6: restores inside the self scope, verifies the live BlockData and protection, moves
     * memory to {@code cell_gen=2}, persists {@code RESTORED(restored_cell_gen=2)}, and only then
     * reinitializes memory to {@code cell_gen=0, tainted=0} after re-verifying the sealed value.
     */
    public CompletableFuture<Boolean> applyRestore(
            CreeperStore.RestoreCell cell,
            String opId,
            Function<ChunkSealTracker.CellKey, String> restorer,
            String sealedExpected,
            long nowMs) {
        var coord = new ChunkSealTracker.CellKey(UUID.fromString(cell.worldUuid()), cell.x(), cell.y(), cell.z());
        // Irreversible physical restore starts with the block placement: mark the CELL op
        // before mutating. Cleared only when the durable RESTORED TX below succeeds.
        markApplyStarted(cell.cellOpId());
        String after;
        try {
            try (var scope =
                    SelfBlockMutationScope.enter(coord, opId, "minecraft:air", cell.originBlockData())) {
                after = restorer.apply(coord);
            }
        } catch (RuntimeException ex) {
            return skipCellAndCommit(cell, opId, nowMs);
        }
        if (!Objects.equals(after, cell.originBlockData())) {
            return skipCellAndCommit(cell, opId, nowMs);
        }
        ProtectionVerdict verdict;
        try {
            verdict = ports.protection().queryBlock(coord.worldUuid(), coord.x(), coord.y(), coord.z());
        } catch (Throwable ex) {
            verdict = ProtectionVerdict.UNKNOWN;
        }
        if (verdict != ProtectionVerdict.PROVEN_UNOWNED) {
            return skipCellAndCommit(cell, opId, nowMs);
        }
        if (!tracker.selfRestoreTransition(coord)) {
            return store.quarantineBatchTx(opId, "memory self-restore transition failed", nowMs)
                    .thenApply(rows -> false);
        }
        // Seal re-verification BEFORE any further durable/memory step: a missing seal value
        // (sealedExpected == null) must NEVER fall through to cell_gen=0 reinitialization —
        // the cell is isolated to REVIEW_REQUIRED with its memory state left untouched.
        if (sealedExpected == null || !Objects.equals(sealedExpected, cell.originBlockData())) {
            return store.quarantineBatchTx(opId, "sealed expected unavailable/mismatched; cell isolated without memory reinit", nowMs)
                    .thenApply(rows -> false);
        }
        return store.markRestoredTx(cell.cellOpId(), nowMs)
                .thenApply(
                        rows -> {
                            if (rows != 1) {
                                return false;
                            }
                            // Durable RESTORED landed and the seal matched: mark may clear,
                            // then memory reinitializes to cell_gen=0 (capture-eligible again).
                            clearApplyStarted(cell.cellOpId());
                            tracker.reinitializeAfterRestore(coord);
                            store.commitBatchIfCompleteTx(opId, nowMs);
                            return true;
                        });
    }

    /** Terminal cell skip + batch finalization attempt, then release the in-memory active budget. */
    private CompletableFuture<Boolean> skipCellAndCommit(CreeperStore.RestoreCell cell, String opId, long nowMs) {
        var coord = new ChunkSealTracker.CellKey(UUID.fromString(cell.worldUuid()), cell.x(), cell.y(), cell.z());
        tracker.forgetCell(coord);
        return store.skipCellTx(cell.cellOpId(), "SKIPPED_CONFLICT", nowMs)
                .thenApply(
                        rows -> {
                            store.commitBatchIfCompleteTx(opId, nowMs);
                            return false;
                        });
    }
}
