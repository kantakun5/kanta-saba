package dev.fugu.qol.recovery;

import dev.fugu.qol.PlayerDatVerifier;
import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.RegionBlockVerifier;
import dev.fugu.qol.feature.dragon.CoreSqliteVerifier;
import dev.fugu.qol.feature.dragon.DragonCorePort;
import dev.fugu.qol.feature.loader.FuelChunkLoaderService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stage A static-disk recovery and the Step 2c shutdown convergence helper (§4.1 (2.4), §4.3, §4.4, §4.5).
 *
 * <p>Stage A runs only while the server is fully stopped ({@code Bukkit.getWorlds().isEmpty()} —
 * the supplier is injected by the plugin entry point so this class stays testable without a
 * server). When worlds are already loaded, every in-flight head is quarantined to
 * {@code REVIEW_REQUIRED} and no {@code .mca} file is read at all. Otherwise unresolved
 * {@code qol_ops} heads are evaluated oldest-first ({@code ORDER BY created_ms ASC, op_id ASC},
 * one {@code try/catch} per op, overall {@value #STAGE_A_DEADLINE_MS} ms budget) against the
 * static {@code region/*.mca} / {@code entities/*.mca} / player {@code .dat} / Core SQLite
 * primary facts, and only afterwards are {@code SUPERSEDED_BY_NEWER_OP} predecessors terminalised
 * in a single transaction from their chain head's final status (two-phase head-first rule).
 * Anything that cannot be proven exactly fails closed to {@code REVIEW_REQUIRED}; unbranched
 * status combinations default to quarantine as well.
 *
 * <p>{@link #runStageA(long)} blocks on the {@link QolDatabase} writer futures: it is a
 * startup-only ({@code onLoad}) entry point, exactly like {@code QolDatabase.open()}, and must
 * never be called during gameplay {@code onEnable}.
 */
public final class QolStageARecovery {

    public static final long STAGE_A_DEADLINE_MS = 10_000L;

    private static final Set<String> TERMINAL = Set.of("COMMITTED", "FAILED_ROLLED_BACK", "RESOLVED_MANUAL");
    private static final Pattern COORDS_PATTERN =
            Pattern.compile("([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})[:|](-?\\d+),(-?\\d+),(-?\\d+)");
    private static final Pattern TARGET_SUFFIX_PATTERN = Pattern.compile("^[^:]+:(.+)$");

    public record StageARecoveryReport(
            int headsEvaluated,
            int committed,
            int failedRolledBack,
            int resolvedManual,
            int reviewRequired,
            int supersededTerminalized,
            int loadersRemoved,
            int loadersReviewRequired,
            int claimsClaimed,
            int claimsRestoredPendingClaim,
            int claimsReviewRequired,
            int payoutsPaid,
            int payoutsUnpaidVoid,
            int payoutsUnknown,
            boolean worldsEmpty,
            boolean staticVerificationSkipped,
            long elapsedMs,
            List<String> quarantinedOpIds) {
        public StageARecoveryReport {
            quarantinedOpIds = quarantinedOpIds == null ? List.of() : List.copyOf(quarantinedOpIds);
        }
    }

    public record ShutdownConvergenceReport(
            int loadersPausedShutdown,
            int loadersOutOfFuel,
            int applyingRolledBack,
            int returnsVoidedManual,
            int returnsRestoredPendingClaim,
            int creeperCellsSkipped) {}

    public record ClaimingRecoveryResult(String claimId, String outcome, String detail) {}

    private record OpRow(
            String opId,
            String opType,
            String actorUuid,
            String ownerUuid,
            String targetKey,
            String worldFolderRelpath,
            Integer worldMinY,
            Integer worldMaxY,
            String supersededByOpId,
            long opGen,
            String beforeSnapshot,
            String expectedAfterSnapshot,
            String liveAfterSnapshot,
            String observedExternalAfterSnapshot,
            String playerDatState,
            String worldEntityState,
            String status,
            String note,
            long createdMs) {}

    private record LoaderSnap(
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
            String lastOpId) {}

    private record ReturnSnap(
            String claimId,
            String loaderId,
            UUID ownerUuid,
            String status,
            long claimGen,
            String claimOpId,
            long createdMs) {}

    private record ConcreteSnap(
            String mode,
            UUID cauldronWorldUuid,
            int x,
            int y,
            int z,
            int beforeWaterLevel,
            int afterWaterLevel,
            String sourceItemEntityUuid,
            String resultMaterial,
            String dropState) {}

    private record DropEventSnap(String channel, String recipientSaveState, String bagDeltasJson, long createdMs) {}

    private record PayoutSnap(
            String payoutId,
            String qolOpId,
            String encounterId,
            int rank,
            UUID playerUuid,
            long amountMinor,
            String idempotencyKey,
            String payloadHash,
            String dispatchAttemptId,
            Long dispatchJvmPid,
            Long dispatchJvmStartMs,
            String coreDeploymentId,
            Long coreControlEpoch,
            String status) {}

    private record Coords(UUID worldUuid, int x, int y, int z) {}

    private static final class Counters {
        int headsEvaluated;
        int committed;
        int failedRolledBack;
        int resolvedManual;
        int reviewRequired;
        int supersededTerminalized;
        int loadersRemoved;
        int loadersReviewRequired;
        int claimsClaimed;
        int claimsRestoredPendingClaim;
        int claimsReviewRequired;
        int payoutsPaid;
        int payoutsUnpaidVoid;
        int payoutsUnknown;
        final List<String> quarantinedOpIds = new ArrayList<>();
    }

    /** Grace window for a single quarantine write after the Stage A budget is exhausted. */
    private static final long QUARANTINE_GRACE_MS = 500L;

    /** Thrown by {@link #await} when the Stage A overall budget is exhausted mid-evaluation. */
    private static final class StageADeadlineExceededException extends IllegalStateException {
        StageADeadlineExceededException(String message) {
            super(message);
        }
    }

    private final QolDatabase db;
    private final Path worldContainer;
    private final PlayerDatVerifier datVerifier;
    private final CoreSqliteVerifier coreVerifier;
    private final BooleanSupplier worldsEmpty;
    private final Supplier<DragonCorePort.JvmIdentity> currentJvm;
    private final Path bagsYml;
    private final Logger logger;

    /** Active Stage A deadline (nanoTime); 0 = inactive (await uses the plain 10s timeout). */
    private volatile long stageADeadlineNanos;

    /**
     * @param coreVerifier Core SQLite verifier, or {@code null} (every DISPATCHING payout then
     *                     quarantines to {@code UNKNOWN_NEEDS_REVIEW})
     * @param worldsEmpty  static-disk gate supplied by the plugin ({@code Bukkit.getWorlds().isEmpty()})
     * @param bagsYml      static {@code plugins/FuguBags/bags.yml}, or {@code null} (BAG concrete
     *                     rows then quarantine)
     */
    public QolStageARecovery(
            QolDatabase db,
            Path worldContainer,
            PlayerDatVerifier datVerifier,
            CoreSqliteVerifier coreVerifier,
            BooleanSupplier worldsEmpty,
            Supplier<DragonCorePort.JvmIdentity> currentJvm,
            Path bagsYml) {
        this.db = Objects.requireNonNull(db, "db");
        this.worldContainer = Objects.requireNonNull(worldContainer, "worldContainer").toAbsolutePath().normalize();
        this.datVerifier = datVerifier != null ? datVerifier : new PlayerDatVerifier();
        this.coreVerifier = coreVerifier;
        this.worldsEmpty = worldsEmpty != null ? worldsEmpty : () -> false;
        this.currentJvm = currentJvm != null ? currentJvm : QolStageARecovery::systemJvm;
        this.bagsYml = bagsYml;
        this.logger = Logger.getLogger(QolStageARecovery.class.getName());
    }

    public QolStageARecovery(QolDatabase db, Path worldContainer) {
        this(db, worldContainer, null, null, null, null, null);
    }

    private static DragonCorePort.JvmIdentity systemJvm() {
        return new DragonCorePort.JvmIdentity(
                ProcessHandle.current().pid(), java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime());
    }

    // ---- Stage A entry point ----

    /**
     * Startup-only (synchronous) Stage A convergence; see class doc for the blocking contract.
     * The overall 10,000ms budget bounds every {@link #await} (each waits only the remaining
     * time); heads not reached within budget are quarantined and post-processing is aborted.
     */
    public StageARecoveryReport runStageA(long nowMs) {
        long startNanos = System.nanoTime();
        stageADeadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(STAGE_A_DEADLINE_MS);
        try {
            Counters counters = new Counters();
            boolean empty;
            try {
                empty = worldsEmpty.getAsBoolean();
            } catch (Throwable ex) {
                empty = false; // unreadable gate: fail closed, never read static disk
            }
            List<OpRow> ops = await(db.call(conn -> selectAllOps(conn)));
            List<OpRow> heads = new ArrayList<>();
            for (OpRow op : ops) {
                if (!"SUPERSEDED_BY_NEWER_OP".equals(op.status()) && op.supersededByOpId() == null) {
                    heads.add(op);
                }
            }
            boolean deadlineExceeded = false;
            if (!empty) {
                // Worlds already loaded: static reads are forbidden. Quarantine every non-terminal
                // head AND every CLAIMING return (isolation), then terminalise superseded chains.
                for (OpRow head : heads) {
                    if (TERMINAL.contains(head.status())) {
                        continue;
                    }
                    counters.headsEvaluated++;
                    int isolatedPayouts;
                    if (elapsedMs(startNanos) > STAGE_A_DEADLINE_MS) {
                        deadlineExceeded = true;
                        isolatedPayouts = quarantineOp(head.opId(), "Stage A 10,000ms deadline exceeded (worlds loaded)", nowMs);
                    } else {
                        isolatedPayouts = quarantineOp(head.opId(), "Stage A skipped: worlds already loaded (static verification forbidden)", nowMs);
                    }
                    counters.reviewRequired++;
                    counters.payoutsUnknown += isolatedPayouts;
                    counters.quarantinedOpIds.add(head.opId());
                }
                quarantineRunningLoaders(nowMs, counters);
                quarantineClaimingReturns(nowMs, counters);
                if (!deadlineExceeded && elapsedMs(startNanos) <= STAGE_A_DEADLINE_MS) {
                    try {
                        phase2Superseded(nowMs, counters);
                    } catch (StageADeadlineExceededException deadline) {
                        // Budget exhausted during phase 2: abort remaining post-processing.
                    }
                }
                return report(counters, empty, true, startNanos);
            }

            for (OpRow head : heads) {
                if (TERMINAL.contains(head.status())) {
                    continue;
                }
                if (elapsedMs(startNanos) > STAGE_A_DEADLINE_MS) {
                    deadlineExceeded = true;
                    counters.headsEvaluated++;
                    quarantineOp(head.opId(), "Stage A 10,000ms deadline exceeded before evaluation", nowMs);
                    counters.reviewRequired++;
                    counters.quarantinedOpIds.add(head.opId());
                    continue;
                }
                counters.headsEvaluated++;
                String finalStatus;
                try {
                    finalStatus = evaluateHead(head, nowMs, counters);
                } catch (StageADeadlineExceededException deadline) {
                    deadlineExceeded = true;
                    logger.log(Level.WARNING, "Stage A budget exceeded during op " + head.opId() + "; quarantining", deadline);
                    quarantineOp(head.opId(), "Stage A 10,000ms deadline exceeded during evaluation", nowMs);
                    finalStatus = "REVIEW_REQUIRED";
                } catch (Throwable ex) {
                    logger.log(Level.WARNING, "Stage A head evaluation failed; quarantining op " + head.opId(), ex);
                    try {
                        quarantineOp(head.opId(), "Stage A evaluation exception: " + truncate(describe(ex), 300), nowMs);
                    } catch (Throwable ignored) {
                        // DB-level failure: leave the row untouched rather than guessing.
                    }
                    finalStatus = "REVIEW_REQUIRED";
                }
                switch (finalStatus) {
                    case "COMMITTED" -> counters.committed++;
                    case "FAILED_ROLLED_BACK" -> counters.failedRolledBack++;
                    case "RESOLVED_MANUAL" -> counters.resolvedManual++;
                    case "REVIEW_REQUIRED" -> {
                        counters.reviewRequired++;
                        counters.quarantinedOpIds.add(head.opId());
                    }
                    default -> {
                        counters.reviewRequired++;
                        counters.quarantinedOpIds.add(head.opId());
                    }
                }
            }

            if (!deadlineExceeded && elapsedMs(startNanos) <= STAGE_A_DEADLINE_MS) {
                try {
                    cleanupLegacyLoaderStates(nowMs, counters);
                    if (elapsedMs(startNanos) <= STAGE_A_DEADLINE_MS) {
                        recoverRemainingClaiming(nowMs, counters);
                    }
                } catch (StageADeadlineExceededException deadline) {
                    deadlineExceeded = true; // abort remaining post-processing below
                }
            }
            if (!deadlineExceeded && elapsedMs(startNanos) <= STAGE_A_DEADLINE_MS) {
                try {
                    phase2Superseded(nowMs, counters);
                } catch (StageADeadlineExceededException deadline) {
                    // Budget exhausted during phase 2: abort remaining post-processing.
                }
            }
            return report(counters, empty, false, startNanos);
        } finally {
            stageADeadlineNanos = 0L;
        }
    }

    private StageARecoveryReport report(Counters c, boolean empty, boolean skipped, long startNanos) {
        return new StageARecoveryReport(
                c.headsEvaluated,
                c.committed,
                c.failedRolledBack,
                c.resolvedManual,
                c.reviewRequired,
                c.supersededTerminalized,
                c.loadersRemoved,
                c.loadersReviewRequired,
                c.claimsClaimed,
                c.claimsRestoredPendingClaim,
                c.claimsReviewRequired,
                c.payoutsPaid,
                c.payoutsUnpaidVoid,
                c.payoutsUnknown,
                empty,
                skipped,
                elapsedMs(startNanos),
                c.quarantinedOpIds);
    }

    // ---- phase 1: per-head evaluation ----

    private String evaluateHead(OpRow op, long nowMs, Counters counters) {
        String status = op.status();
        boolean externalPending = "SUPERSEDED_BY_EXTERNAL_MUTATION_PENDING_SAVE".equals(status);
        if (!externalPending && !"APPLYING".equals(status) && !"LIVE_APPLIED".equals(status)) {
            quarantineOp(op.opId(), "unbranched head status " + status + " (default quarantine)", nowMs);
            return "REVIEW_REQUIRED";
        }
        return switch (op.opType()) {
            case "ANVIL_REPAIR" -> convergeAnvil(op, externalPending, nowMs);
            case "CONCRETE_MIX" -> convergeConcrete(op, externalPending, nowMs);
            case "INVISIBLE_FRAME_TOGGLE", "INVISIBLE_FRAME_AUTO_SHOW" -> convergeFrame(op, externalPending, nowMs);
            case "CREEPER_CAPTURE" -> convergeCreeper(op, externalPending, nowMs);
            case "DRAGON_FINALIZE" -> convergeDragonFinalize(op, externalPending, nowMs);
            case "DRAGON_PAYOUT" -> convergeDragonPayout(op, externalPending, nowMs, counters);
            case "LOADER_PLACE" -> convergeLoaderPlace(op, externalPending, nowMs);
            case "LOADER_REFUEL" -> convergeLoaderRefuel(op, externalPending, nowMs);
            case "LOADER_BREAK" -> convergeLoaderBreak(op, externalPending, nowMs, counters);
            case "LOADER_CLAIM" -> convergeLoaderClaim(op, externalPending, nowMs, counters);
            default -> {
                quarantineOp(op.opId(), "unknown op_type " + op.opType() + " (default quarantine)", nowMs);
                yield "REVIEW_REQUIRED";
            }
        };
    }

    private String convergeAnvil(OpRow op, boolean externalPending, long nowMs) {
        if ("APPLYING".equals(op.status())
                || "PENDING".equals(op.playerDatState())
                || "FAILED".equals(op.playerDatState())
                || "FAILED".equals(op.worldEntityState())) {
            return quarantineWithLoaderLink(op, "ANVIL_REPAIR APPLYING/dat-pending cannot be auto-promoted", nowMs);
        }
        String expected = externalPending ? op.observedExternalAfterSnapshot() : op.liveAfterSnapshot();
        if (!"VERIFIED".equals(op.playerDatState()) || expected == null || expected.isBlank()) {
            return quarantineWithLoaderLink(op, "ANVIL_REPAIR without VERIFIED dat / live snapshot", nowMs);
        }
        if (externalPending && !db.previousCleanShutdown()) {
            return quarantineWithLoaderLink(op, "ANVIL_REPAIR external-pending requires previous_clean_shutdown=1", nowMs);
        }
        if (!verifyDatStamp(op)) {
            return quarantineWithLoaderLink(op, "ANVIL_REPAIR .dat stamp mismatch", nowMs);
        }
        Coords coords = parseCoords(op.targetKey());
        if (coords == null) {
            return quarantineWithLoaderLink(op, "ANVIL_REPAIR target coordinates unparseable", nowMs);
        }
        RegionBlockVerifier.BlockQuery block = blockAt(op.worldFolderRelpath(), coords.x(), coords.y(), coords.z(), op.worldMinY(), op.worldMaxY());
        if (!blockMatches(expected, block)) {
            return quarantineWithLoaderLink(op, "ANVIL_REPAIR static anvil snapshot mismatch: " + block.reason(), nowMs);
        }
        commitOp(op.opId(), "VERIFIED", "VERIFIED", null, nowMs);
        return "COMMITTED";
    }

    private String convergeConcrete(OpRow op, boolean externalPending, long nowMs) {
        if (externalPending) {
            return quarantineWithLoaderLink(op, "CONCRETE_MIX external-pending is unbranched (default quarantine)", nowMs);
        }
        ConcreteSnap child = await(db.call(conn -> selectConcrete(conn, op.opId())));
        List<DropEventSnap> drops = await(db.call(conn -> selectDrops(conn, op.opId())));
        boolean childPending = drops.stream().anyMatch(d -> "PENDING".equals(d.recipientSaveState()) || "FAILED".equals(d.recipientSaveState()));
        if (child == null
                || "APPLYING".equals(op.status())
                || "PENDING".equals(op.playerDatState())
                || "FAILED".equals(op.playerDatState())
                || "FAILED".equals(op.worldEntityState())
                || "HOLDING_UNPERSISTED".equals(child.dropState())
                || childPending) {
            return quarantineWithLoaderLink(op, "CONCRETE_MIX applying/pending/holding residue", nowMs);
        }
        // Primary facts: static cauldron water level == after_water_level, throw source entity gone.
        RegionBlockVerifier.BlockQuery block =
                blockAt(op.worldFolderRelpath(), child.x(), child.y(), child.z(), op.worldMinY(), op.worldMaxY());
        int level = parseWaterLevel(block.blockData());
        if (level != child.afterWaterLevel()) {
            return quarantineWithLoaderLink(op, "CONCRETE_MIX static water level mismatch (static.level=" + level + ")", nowMs);
        }
        if (child.sourceItemEntityUuid() != null) {
            RegionBlockVerifier.EntityChunk entities =
                    loadEntities(op.worldFolderRelpath(), Math.floorDiv(child.x(), 16), Math.floorDiv(child.z(), 16));
            if (entities.verdict() != RegionBlockVerifier.Verdict.VERIFIED) {
                return quarantineWithLoaderLink(op, "CONCRETE_MIX entities chunk unreadable: " + entities.reason(), nowMs);
            }
            boolean sourcePresent =
                    entities.entities().stream().anyMatch(e -> child.sourceItemEntityUuid().equalsIgnoreCase(e.uuid()));
            if (sourcePresent) {
                return quarantineWithLoaderLink(op, "CONCRETE_MIX throw source entity still present", nowMs);
            }
        }
        boolean hasBagStore = drops.stream().anyMatch(d -> "EXTERNAL_ASYNC_STORE".equals(d.recipientSaveState()));
        if (hasBagStore) {
            if (!db.previousCleanShutdown() || bagsYml == null) {
                return quarantineWithLoaderLink(op, "CONCRETE_MIX BAG store requires clean shutdown + static bags.yml", nowMs);
            }
            for (DropEventSnap drop : drops) {
                if (!"EXTERNAL_ASYNC_STORE".equals(drop.recipientSaveState())) {
                    continue;
                }
                if (!verifyBagDrop(child, drop)) {
                    return quarantineWithLoaderLink(op, "CONCRETE_MIX static bags.yml verification failed", nowMs);
                }
            }
        }
        if ("VERIFIED".equals(op.playerDatState()) && !verifyDatStamp(op)) {
            return quarantineWithLoaderLink(op, "CONCRETE_MIX .dat stamp mismatch", nowMs);
        }
        commitOp(op.opId(), op.playerDatState(), "VERIFIED", null, nowMs);
        return "COMMITTED";
    }

    private boolean verifyBagDrop(ConcreteSnap child, DropEventSnap drop) {
        if (drop.bagDeltasJson() == null || drop.bagDeltasJson().isBlank()) {
            return false;
        }
        Matcher bags = Pattern.compile("\"bag_instance_uuid\"\\s*:\\s*\"([^\"]+)\"").matcher(drop.bagDeltasJson());
        Matcher afters = Pattern.compile("\"after_count\"\\s*:\\s*(\\d+)").matcher(drop.bagDeltasJson());
        List<String> bagIds = new ArrayList<>();
        while (bags.find()) {
            bagIds.add(bags.group(1));
        }
        List<Long> afterCounts = new ArrayList<>();
        while (afters.find()) {
            afterCounts.add(Long.parseLong(afters.group(1)));
        }
        if (bagIds.isEmpty() || bagIds.size() != afterCounts.size()) {
            return false;
        }
        for (int i = 0; i < bagIds.size(); i++) {
            var verified = RegionBlockVerifier.verifyBagMaterial(bagsYml, bagIds.get(i), child.resultMaterial(), drop.createdMs());
            if (!verified.ok() || verified.matchedCount() < afterCounts.get(i)) {
                return false;
            }
        }
        return true;
    }

    private String convergeFrame(OpRow op, boolean externalPending, long nowMs) {
        boolean toggle = "INVISIBLE_FRAME_TOGGLE".equals(op.opType());
        if ("APPLYING".equals(op.status())
                || "FAILED".equals(op.worldEntityState())
                || (toggle && ("PENDING".equals(op.playerDatState()) || "FAILED".equals(op.playerDatState())))) {
            return quarantineWithLoaderLink(op, "FRAME applying/dat-pending cannot be auto-promoted", nowMs);
        }
        String snapshot = externalPending ? op.observedExternalAfterSnapshot() : op.liveAfterSnapshot();
        if (externalPending && !db.previousCleanShutdown()) {
            return quarantineWithLoaderLink(op, "FRAME external-pending requires previous_clean_shutdown=1", nowMs);
        }
        if (toggle && !"VERIFIED".equals(op.playerDatState())) {
            return quarantineWithLoaderLink(op, "FRAME toggle without VERIFIED dat", nowMs);
        }
        if (toggle && !verifyDatStamp(op)) {
            return quarantineWithLoaderLink(op, "FRAME toggle .dat stamp mismatch", nowMs);
        }
        UUID frameUuid = parseUuid(op.targetKey());
        Integer x = snapshotInt(snapshot, "x");
        Integer z = snapshotInt(snapshot, "z");
        Boolean expectedInvisible = snapshotBoolean(snapshot, "invisible");
        if (frameUuid == null || x == null || z == null || expectedInvisible == null) {
            return quarantineWithLoaderLink(op, "FRAME snapshot lacks frame uuid/coords/invisible facts", nowMs);
        }
        RegionBlockVerifier.EntityChunk chunk = loadEntities(op.worldFolderRelpath(), Math.floorDiv(x, 16), Math.floorDiv(z, 16));
        if (chunk.verdict() != RegionBlockVerifier.Verdict.VERIFIED) {
            return quarantineWithLoaderLink(op, "FRAME entities chunk unreadable: " + chunk.reason(), nowMs);
        }
        String frameId = frameUuid.toString();
        var entry = chunk.entities().stream().filter(e -> frameId.equalsIgnoreCase(e.uuid())).findFirst();
        if (entry.isEmpty() || entry.get().invisible() != expectedInvisible.booleanValue()) {
            return quarantineWithLoaderLink(op, "FRAME static entity snapshot mismatch", nowMs);
        }
        commitOp(op.opId(), op.playerDatState(), "VERIFIED", null, nowMs);
        return "COMMITTED";
    }

    private String convergeCreeper(OpRow op, boolean externalPending, long nowMs) {
        if (externalPending || "APPLYING".equals(op.status()) || "FAILED".equals(op.worldEntityState()) || !db.previousCleanShutdown()) {
            quarantineCreeperCells(op.opId(), nowMs);
            return quarantineWithLoaderLink(op, "CREEPER_CAPTURE applying/unclean/external cannot converge", nowMs);
        }
        List<String> cellStatuses = await(db.call(conn -> selectCellStatuses(conn, op.opId())));
        List<long[]> selfRemovedCoords = await(db.call(conn -> selectSelfRemovedCoords(conn, op.opId())));
        if (cellStatuses.isEmpty()
                || cellStatuses.stream().anyMatch(s -> "RESERVED".equals(s) || "RESTORING".equals(s))) {
            quarantineCreeperCells(op.opId(), nowMs);
            return quarantineWithLoaderLink(op, "CREEPER_CAPTURE reserved/restoring cells remain", nowMs);
        }
        for (long[] coord : selfRemovedCoords) {
            RegionBlockVerifier.BlockQuery block =
                    blockAt(op.worldFolderRelpath(), (int) coord[0], (int) coord[1], (int) coord[2], op.worldMinY(), op.worldMaxY());
            if (!"minecraft:air".equals(materialName(block.blockData()))) {
                quarantineCreeperCells(op.opId(), nowMs);
                return quarantineWithLoaderLink(op, "CREEPER_CAPTURE self-removed cell is not static AIR", nowMs);
            }
        }
        await(db.submit(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE creeper_restore_cells SET status='SKIPPED_CONFLICT', updated_ms=? WHERE op_id=? AND status='SELF_REMOVED'")) {
                ps.setLong(1, nowMs);
                ps.setString(2, op.opId());
                ps.executeUpdate();
            }
        }));
        commitOp(op.opId(), "NOT_APPLICABLE", "VERIFIED", null, nowMs);
        return "COMMITTED";
    }

    private String convergeDragonFinalize(OpRow op, boolean externalPending, long nowMs) {
        String encounterId = targetSuffix(op.targetKey());
        if (!externalPending && "APPLYING".equals(op.status()) && encounterId != null) {
            await(db.submit(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE dragon_encounters SET status='INCOMPLETE', tracking_gap=1, updated_ms=?"
                                + " WHERE encounter_id=? AND status IN ('TRACKING','FINALIZING')")) {
                    ps.setLong(1, nowMs);
                    ps.setString(2, encounterId);
                    ps.executeUpdate();
                }
            }));
        }
        return quarantineWithLoaderLink(op, "DRAGON_FINALIZE interrupted finalize", nowMs);
    }

    /**
     * DISPATCHING payout isolation (§4.1 matrix): Stage A NEVER auto-promotes a payout — neither
     * to PAID on Core proof nor to RESOLVED_MANUAL on unpaid-void proof. Core verification still
     * runs, but its result (confirmed flags, evidence hash, detail) is recorded in the op note as
     * auxiliary evidence only; the payout always lands {@code UNKNOWN_NEEDS_REVIEW} with the
     * parent {@code REVIEW_REQUIRED} for manual {@code /qol ops resolve}.
     */
    private String convergeDragonPayout(OpRow op, boolean externalPending, long nowMs, Counters counters) {
        if (externalPending || !"APPLYING".equals(op.status())) {
            counters.payoutsUnknown++;
            return quarantineWithLoaderLink(op, "DRAGON_PAYOUT isolation (§4.1): unbranched status " + op.status(), nowMs);
        }
        PayoutSnap payout = await(db.call(conn -> selectPayoutByOp(conn, op.opId())));
        if (payout == null || !"DISPATCHING".equals(payout.status())) {
            counters.payoutsUnknown++;
            return quarantineWithLoaderLink(op, "DRAGON_PAYOUT isolation (§4.1): parent APPLYING without DISPATCHING child", nowMs);
        }
        CoreSqliteVerifier.Basis basis = new CoreSqliteVerifier.Basis(
                payout.idempotencyKey(),
                payout.payloadHash(),
                payout.coreDeploymentId(),
                payout.coreControlEpoch() == null ? -1L : payout.coreControlEpoch(),
                payout.playerUuid(),
                payout.amountMinor(),
                null);
        boolean paidConfirmed = false;
        boolean unpaidVoidConfirmed = false;
        String paidEvidence = "";
        String unpaidEvidence = "";
        String detail = "core verifier unavailable";
        if (coreVerifier != null && payout.coreDeploymentId() != null && payout.coreControlEpoch() != null) {
            var paid = coreVerifier.verifyPaid(basis, false);
            paidConfirmed = paid.confirmed();
            paidEvidence = paid.evidenceHash() == null ? "" : paid.evidenceHash();
            detail = paid.detail();
            if (payout.dispatchJvmPid() != null && payout.dispatchJvmStartMs() != null) {
                var unpaid = coreVerifier.verifyUnpaidVoid(
                        basis,
                        op.opId(),
                        new DragonCorePort.JvmIdentity(payout.dispatchJvmPid(), payout.dispatchJvmStartMs()),
                        currentJvm.get());
                unpaidVoidConfirmed = unpaid.confirmed();
                unpaidEvidence = unpaid.evidenceHash() == null ? "" : unpaid.evidenceHash();
                detail = paid.detail() + "; unpaid-void: " + unpaid.detail();
            }
        }
        final String auxNote = truncate(
                "Stage A DISPATCHING isolation (§4.1): auto-promotion abolished; "
                        + "corePaidConfirmed=" + paidConfirmed + " corePaidEvidence=" + paidEvidence
                        + "; coreUnpaidVoidConfirmed=" + unpaidVoidConfirmed + " coreUnpaidVoidEvidence=" + unpaidEvidence
                        + "; " + detail,
                500);
        await(db.submit(conn -> {
            updatePayout(conn, payout.payoutId(), "UNKNOWN_NEEDS_REVIEW", null, nowMs);
            updateOp(conn, op.opId(), "REVIEW_REQUIRED", "NOT_APPLICABLE", "NOT_APPLICABLE", auxNote, nowMs, "APPLYING");
        }));
        counters.payoutsUnknown++;
        return "REVIEW_REQUIRED";
    }

    private String convergeLoaderPlace(OpRow op, boolean externalPending, long nowMs) {
        LoaderSnap loader = await(db.call(conn -> findLoaderForOp(conn, op)));
        if (externalPending
                || "APPLYING".equals(op.status())
                || "PENDING".equals(op.playerDatState())
                || "FAILED".equals(op.playerDatState())
                || "FAILED".equals(op.worldEntityState())) {
            quarantineLoaderRow(loader, nowMs);
            return quarantineWithLoaderLink(op, "LOADER_PLACE applying/dat-pending cannot be auto-promoted", nowMs);
        }
        if (!"VERIFIED".equals(op.playerDatState()) || loader == null || !verifyDatStamp(op)) {
            quarantineLoaderRow(loader, nowMs);
            return quarantineWithLoaderLink(op, "LOADER_PLACE without VERIFIED dat/stamp or loader row", nowMs);
        }
        FuelChunkLoaderService.StageAObservation observation =
                loaderObservation(loader, op.worldMinY(), op.worldMaxY());
        boolean placed = observation.readable()
                && observation.blockIsLodestone()
                && observation.chunkPdcReadable()
                && loader.loaderId().equals(observation.pdcLoaderId())
                && FuelChunkLoaderService.formatPos(loader.blockX(), loader.blockY(), loader.blockZ()).equals(observation.pdcLoaderPos());
        if (!placed) {
            quarantineLoaderRow(loader, nowMs);
            return quarantineWithLoaderLink(op, "LOADER_PLACE static lodestone+PDC fingerprint mismatch", nowMs);
        }
        commitOp(op.opId(), "VERIFIED", "VERIFIED", null, nowMs);
        return "COMMITTED";
    }

    private String convergeLoaderRefuel(OpRow op, boolean externalPending, long nowMs) {
        LoaderSnap loader = await(db.call(conn -> findLoaderForOp(conn, op)));
        if (externalPending
                || "APPLYING".equals(op.status())
                || "PENDING".equals(op.playerDatState())
                || "FAILED".equals(op.playerDatState())) {
            quarantineLoaderRow(loader, nowMs);
            return quarantineWithLoaderLink(op, "LOADER_REFUEL applying/dat-pending (no free refuel)", nowMs);
        }
        if (!"VERIFIED".equals(op.playerDatState()) || !verifyDatStamp(op)) {
            quarantineLoaderRow(loader, nowMs);
            return quarantineWithLoaderLink(op, "LOADER_REFUEL without VERIFIED dat/stamp", nowMs);
        }
        commitOp(op.opId(), "VERIFIED", "NOT_APPLICABLE", null, nowMs);
        return "COMMITTED";
    }

    private String convergeLoaderBreak(OpRow op, boolean externalPending, long nowMs, Counters counters) {
        LoaderSnap loader = await(db.call(conn -> findLoaderForOp(conn, op)));
        ReturnSnap pending = loader == null ? null : await(db.call(conn -> findActiveReturn(conn, loader.loaderId(), op.opId())));
        if (externalPending || "APPLYING".equals(op.status()) || "FAILED".equals(op.worldEntityState())) {
            // Reservation-first crash window: the claim stays LOCKED_PENDING_WORLD_SAVE (the
            // physical removal is unproven) while op+loader quarantine against re-activation.
            quarantineLoaderRow(loader, nowMs);
            return quarantineWithLoaderLink(op, "LOADER_BREAK applying crash window (claim stays LOCKED)", nowMs);
        }
        // LIVE_APPLIED: save point 2 strict AND over the fully static region chunk.
        if (loader == null
                || pending == null
                || !"REMOVING_PENDING_WORLD".equals(loader.status())
                || !"LOCKED_PENDING_WORLD_SAVE".equals(pending.status())) {
            quarantineLoaderRow(loader, nowMs);
            return quarantineWithLoaderLink(op, "LOADER_BREAK live-applied without REMOVING+LOCKED pair", nowMs);
        }
        FuelChunkLoaderService.StageAObservation observation =
                loaderObservation(loader, op.worldMinY(), op.worldMaxY());
        boolean unlock = FuelChunkLoaderService.stageAAllowsUnlock(
                observation, loader.loaderId(), loader.blockX(), loader.blockY(), loader.blockZ());
        if (!unlock) {
            counters.loadersReviewRequired++;
            await(db.submit(conn -> {
                updateLoader(conn, loader.loaderId(), "REVIEW_REQUIRED", 0L, nowMs);
                updateReturn(conn, pending.claimId(), "REVIEW_REQUIRED", pending.claimGen(), nowMs);
                updateOp(conn, op.opId(), "REVIEW_REQUIRED", "NOT_APPLICABLE", "PENDING",
                        "Stage A save point 2 strict AND failed (lodestone/PDC remnant or unreadable)", nowMs, "LIVE_APPLIED");
            }));
            return "REVIEW_REQUIRED";
        }
        counters.loadersRemoved++;
        await(db.submit(conn -> {
            updateLoader(conn, loader.loaderId(), "REMOVED", 0L, nowMs);
            updateReturn(conn, pending.claimId(), "PENDING_CLAIM", pending.claimGen(), nowMs);
            updateOp(conn, op.opId(), "COMMITTED", "NOT_APPLICABLE", "VERIFIED", null, nowMs, "LIVE_APPLIED");
        }));
        return "COMMITTED";
    }

    private String convergeLoaderClaim(OpRow op, boolean externalPending, long nowMs, Counters counters) {
        ReturnSnap pending = await(db.call(conn -> selectReturnByClaimOp(conn, op.opId())));
        if (pending == null || externalPending) {
            return quarantineWithLoaderLink(op, "LOADER_CLAIM without its pending return row", nowMs);
        }
        ClaimingRecoveryResult result = recoverClaimingReturn(pending, nowMs, counters);
        return switch (result.outcome()) {
            case "CLAIMED" -> "COMMITTED";
            case "PENDING_CLAIM" -> "FAILED_ROLLED_BACK";
            default -> "REVIEW_REQUIRED";
        };
    }

    // ---- CLAIMING returns (PlayerDatVerifier) ----

    /**
     * Isolates one {@code CLAIMING} return (§4.1): the owner's static {@code .dat} is still read
     * (stamp/lodestone facts), but the result is auxiliary note evidence ONLY — Stage A never
     * auto-promotes to {@code CLAIMED} or restores {@code PENDING_CLAIM}. The return and its op
     * always land {@code REVIEW_REQUIRED} for manual resolution.
     */
    public ClaimingRecoveryResult recoverClaimingReturn(ReturnSnapRow row, long nowMs) {
        Objects.requireNonNull(row, "row");
        return recoverClaimingReturn(new ReturnSnap(row.claimId(), row.loaderId(), row.ownerUuid(), row.status(), row.claimGen(), row.claimOpId(), row.createdMs()), nowMs, new Counters());
    }

    /** Public row view accepted by {@link #recoverClaimingReturn(ReturnSnapRow, long)}. */
    public record ReturnSnapRow(String claimId, String loaderId, UUID ownerUuid, String status, long claimGen, String claimOpId, long createdMs) {}

    private ClaimingRecoveryResult recoverClaimingReturn(ReturnSnap pending, long nowMs, Counters counters) {
        if (!"CLAIMING".equals(pending.status())) {
            return new ClaimingRecoveryResult(pending.claimId(), "REVIEW_REQUIRED", "return is not CLAIMING: " + pending.status());
        }
        OpRow op = pending.claimOpId() == null ? null : await(db.call(conn -> selectOp(conn, pending.claimOpId())));
        LoaderSnap loader = await(db.call(conn -> selectLoader(conn, pending.loaderId())));
        String relpath = loader != null ? loader.worldFolderRelpath() : null;
        PlayerDatVerifier.Verification verification = relpath == null ? null : verifyPlayerDat(relpath, pending.ownerUuid());
        boolean datOk = verification != null && verification.ok();
        boolean stampOk = datOk && op != null && datVerifier.verifyQolOpStamp(verification, op.opId(), op.opGen());
        long lodestones = datOk ? verification.countOf("minecraft:lodestone") : 0L;
        // §4.1 isolation: .dat facts are auxiliary note evidence only, never an auto-promotion.
        String auxDetail = "datOk=" + datOk + ", stampOk=" + stampOk + ", lodestones=" + lodestones
                + ", wouldBeClaimed=" + (stampOk && lodestones >= 1L)
                + ", wouldBeRestoredPendingClaim=" + (datOk && !stampOk && op != null
                        && "APPLYING".equals(op.status()) && lodestones == 0L);
        await(db.submit(conn -> {
            updateReturn(conn, pending.claimId(), "REVIEW_REQUIRED", pending.claimGen(), nowMs);
            if (op != null && ("APPLYING".equals(op.status()) || "LIVE_APPLIED".equals(op.status())
                    || "REVIEW_REQUIRED".equals(op.status()))) {
                updateOp(conn, op.opId(), "REVIEW_REQUIRED", op.playerDatState(), op.worldEntityState(),
                        truncate("Stage A CLAIMING isolation (§4.1): auto-promotion abolished; " + auxDetail, 500),
                        nowMs, op.status());
            }
        }));
        counters.claimsReviewRequired++;
        return new ClaimingRecoveryResult(pending.claimId(), "REVIEW_REQUIRED",
                "CLAIMING isolated (§4.1); auxiliary dat evidence: " + auxDetail);
    }

    /**
     * Worlds-loaded bypass isolation: every {@code CLAIMING} return (and its op) is quarantined
     * without any static {@code .dat} read, exactly like the non-terminal heads.
     */
    private void quarantineClaimingReturns(long nowMs, Counters counters) {
        List<ReturnSnap> claiming;
        try {
            claiming = await(db.call(conn -> selectClaimingReturns(conn)));
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "CLAIMING quarantine scan failed (worlds loaded)", ex);
            return;
        }
        for (ReturnSnap pending : claiming) {
            try {
                awaitQuarantine(db.submit(conn -> {
                    updateReturn(conn, pending.claimId(), "REVIEW_REQUIRED", pending.claimGen(), nowMs);
                    if (pending.claimOpId() != null) {
                        OpRow op = selectOp(conn, pending.claimOpId());
                        if (op != null && ("APPLYING".equals(op.status()) || "LIVE_APPLIED".equals(op.status())
                                || "REVIEW_REQUIRED".equals(op.status()))) {
                            updateOp(conn, op.opId(), "REVIEW_REQUIRED", op.playerDatState(), op.worldEntityState(),
                                    "Stage A skipped (worlds loaded): CLAIMING isolated (§4.1)", nowMs, op.status());
                        }
                    }
                }));
                counters.claimsReviewRequired++;
                if (pending.claimOpId() != null && !counters.quarantinedOpIds.contains(pending.claimOpId())) {
                    counters.quarantinedOpIds.add(pending.claimOpId());
                }
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "CLAIMING quarantine (worlds loaded) failed for " + pending.claimId(), ex);
                counters.claimsReviewRequired++;
            }
        }
    }

    private void recoverRemainingClaiming(long nowMs, Counters counters) {
        List<ReturnSnap> claiming = await(db.call(conn -> selectClaimingReturns(conn)));
        for (ReturnSnap pending : claiming) {
            try {
                recoverClaimingReturn(pending, nowMs, counters);
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "CLAIMING recovery failed for " + pending.claimId(), ex);
                counters.claimsReviewRequired++;
            }
        }
    }

    // ---- legacy loader states + phase 2 ----

    private void cleanupLegacyLoaderStates(long nowMs, Counters counters) {
        List<LoaderSnap> stale = await(db.call(conn -> selectStaleLoaders(conn)));
        for (LoaderSnap loader : stale) {
            try {
                if ("ACTIVE".equals(loader.status()) || "ACTIVATING".equals(loader.status())) {
                    boolean updated = await(db.call(conn -> {
                        LoaderSnap current = selectLoader(conn, loader.loaderId());
                        if (current == null || !"ACTIVE".equals(current.status()) && !"ACTIVATING".equals(current.status())) {
                            return false;
                        }
                        updateLoader(conn, loader.loaderId(), "REVIEW_REQUIRED", current.remainingMs(), nowMs);
                        return true;
                    }));
                    if (updated) {
                        counters.loadersReviewRequired++;
                    }
                    continue;
                }
                // RESERVED: release only when the static chunk proves nothing was placed
                // (not lodestone, no PDC traces, fully readable); otherwise quarantine.
                OpRow linked = loader.lastOpId() == null ? null : await(db.call(conn -> selectOp(conn, loader.lastOpId())));
                Integer minY = linked == null ? null : linked.worldMinY();
                Integer maxY = linked == null ? null : linked.worldMaxY();
                FuelChunkLoaderService.StageAObservation observation = loaderObservation(loader, minY, maxY);
                boolean nothingPlaced = observation.readable()
                        && observation.chunkPdcReadable()
                        && !observation.blockIsLodestone()
                        && observation.pdcLoaderId() == null
                        && observation.pdcLoaderPos() == null;
                boolean handled = await(db.call(conn -> {
                    LoaderSnap current = selectLoader(conn, loader.loaderId());
                    if (current == null || !"RESERVED".equals(current.status())) {
                        return false;
                    }
                    if (nothingPlaced) {
                        updateLoader(conn, loader.loaderId(), "REMOVED", 0L, nowMs);
                        if (linked != null && ("APPLYING".equals(linked.status()) || "LIVE_APPLIED".equals(linked.status()))) {
                            updateOp(conn, linked.opId(), "FAILED_ROLLED_BACK", "NOT_APPLICABLE", "NOT_APPLICABLE", null, nowMs, linked.status());
                        }
                    } else {
                        updateLoader(conn, loader.loaderId(), "REVIEW_REQUIRED", 0L, nowMs);
                        if (linked != null && ("APPLYING".equals(linked.status()) || "LIVE_APPLIED".equals(linked.status()))) {
                            updateOp(conn, linked.opId(), "REVIEW_REQUIRED", linked.playerDatState(), linked.worldEntityState(), "RESERVED TTL unproven at Stage A", nowMs, linked.status());
                        }
                    }
                    return true;
                }));
                if (handled) {
                    if (nothingPlaced) {
                        counters.loadersRemoved++;
                    } else {
                        counters.loadersReviewRequired++;
                    }
                }
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "legacy loader cleanup failed for " + loader.loaderId(), ex);
            }
        }
    }

    private void quarantineRunningLoaders(long nowMs, Counters counters) {
        List<LoaderSnap> stale = await(db.call(conn -> selectStaleLoaders(conn)));
        for (LoaderSnap loader : stale) {
            try {
                boolean updated = await(db.call(conn -> {
                    LoaderSnap current = selectLoader(conn, loader.loaderId());
                    if (current == null || "REMOVED".equals(current.status()) || "REVIEW_REQUIRED".equals(current.status())) {
                        return false;
                    }
                    updateLoader(conn, loader.loaderId(), "REVIEW_REQUIRED", current.remainingMs(), nowMs);
                    return true;
                }));
                if (updated) {
                    counters.loadersReviewRequired++;
                }
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "loader quarantine (worlds loaded) failed for " + loader.loaderId(), ex);
            }
        }
    }

    private void phase2Superseded(long nowMs, Counters counters) {
        Integer terminalized = await(db.call(conn -> {
            List<OpRow> ops = selectAllOps(conn);
            Map<String, OpRow> byId = new HashMap<>();
            for (OpRow op : ops) {
                byId.put(op.opId(), op);
            }
            int count = 0;
            for (OpRow op : ops) {
                if (!"SUPERSEDED_BY_NEWER_OP".equals(op.status())) {
                    continue;
                }
                OpRow head = resolveChainHead(op, byId);
                String headStatus = head == null ? "REVIEW_REQUIRED" : head.status();
                String newStatus;
                String datState = op.playerDatState();
                String worldState = op.worldEntityState();
                if ("COMMITTED".equals(headStatus)) {
                    newStatus = "COMMITTED";
                    worldState = "VERIFIED";
                } else if ("FAILED_ROLLED_BACK".equals(headStatus)) {
                    newStatus = "FAILED_ROLLED_BACK";
                    datState = "NOT_APPLICABLE";
                    worldState = "NOT_APPLICABLE";
                } else if ("RESOLVED_MANUAL".equals(headStatus)) {
                    newStatus = "RESOLVED_MANUAL";
                } else {
                    newStatus = "REVIEW_REQUIRED";
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE qol_ops SET status=?, player_dat_state=?, world_entity_state=?, updated_ms=?"
                                + " WHERE op_id=? AND status='SUPERSEDED_BY_NEWER_OP'")) {
                    ps.setString(1, newStatus);
                    ps.setString(2, datState);
                    ps.setString(3, worldState);
                    ps.setLong(4, nowMs);
                    ps.setString(5, op.opId());
                    count += ps.executeUpdate();
                }
            }
            return count;
        }));
        counters.supersededTerminalized += terminalized;
    }

    private static OpRow resolveChainHead(OpRow start, Map<String, OpRow> byId) {
        Set<String> visited = new HashSet<>();
        OpRow current = start;
        while (current != null && current.supersededByOpId() != null) {
            if (!visited.add(current.opId())) {
                return null; // cycle: orphan chain
            }
            current = byId.get(current.supersededByOpId());
            if (current == null) {
                return null; // missing head
            }
        }
        return current;
    }

    // ---- Step 2c shutdown convergence ----

    /** Convenience overload: no apply-started exclusions, remaining fuel taken from the rows. */
    public CompletableFuture<ShutdownConvergenceReport> convergeOnShutdown(long nowMs) {
        return convergeOnShutdown(nowMs, Set.of(), Map.of());
    }

    /**
     * Single-TX Step 2c convergence for the {@code onDisable} drain window: running loaders
     * ({@code ACTIVE}/{@code ACTIVATING}/{@code PAUSED_EMPTY}) become {@code PAUSED_SHUTDOWN}
     * (or {@code OUT_OF_FUEL} at zero remaining) under strict CAS, and every not-yet-started
     * {@code APPLYING} op (excluding apply-started ops and {@code DRAGON_PAYOUT}/{@code
     * DISPATCHING}) rolls back to {@code FAILED_ROLLED_BACK} with both states
     * {@code NOT_APPLICABLE} plus its spec side effects (RESERVED loader → REMOVED, break claim
     * → VOIDED_MANUAL, claim CLAIMING → PENDING_CLAIM, creeper RESERVED cell → SKIPPED_CONFLICT).
     *
     * @param applyStartedOpIds ops whose physical apply already started on the main thread
     * @param remainingAfterElapsedByLoader per-loader remaining ms after shutdown-elapsed
     *                                      deduction (absent loaders keep their stored value)
     */
    public CompletableFuture<ShutdownConvergenceReport> convergeOnShutdown(
            long nowMs, Set<String> applyStartedOpIds, Map<String, Long> remainingAfterElapsedByLoader) {
        Set<String> started = applyStartedOpIds == null ? Set.of() : Set.copyOf(applyStartedOpIds);
        Map<String, Long> remainingOverride = remainingAfterElapsedByLoader == null ? Map.of() : Map.copyOf(remainingAfterElapsedByLoader);
        return db.call(conn -> {
            int pausedShutdown = 0;
            int outOfFuel = 0;
            int rolledBack = 0;
            int returnsVoided = 0;
            int returnsRestored = 0;
            int creeperSkipped = 0;
            List<LoaderSnap> running = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT * FROM chunk_loaders WHERE status IN ('ACTIVE','ACTIVATING','PAUSED_EMPTY')"
                                    + " ORDER BY created_ms ASC, loader_id ASC");
                    ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    running.add(mapLoader(rs));
                }
            }
            for (LoaderSnap row : running) {
                long remaining = Math.max(0L, remainingOverride.getOrDefault(row.loaderId(), row.remainingMs()));
                String target = remaining == 0L ? "OUT_OF_FUEL" : "PAUSED_SHUTDOWN";
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE chunk_loaders SET status=?, remaining_ms=?, runtime_gen=runtime_gen+1,"
                                + " checkpoint_seq=checkpoint_seq+1, updated_ms=?"
                                + " WHERE loader_id=? AND status=? AND runtime_gen=? AND checkpoint_seq=?")) {
                    ps.setString(1, target);
                    ps.setLong(2, remaining);
                    ps.setLong(3, nowMs);
                    ps.setString(4, row.loaderId());
                    ps.setString(5, row.status());
                    ps.setLong(6, row.runtimeGen());
                    ps.setLong(7, row.checkpointSeq());
                    if (ps.executeUpdate() == 1) {
                        if ("OUT_OF_FUEL".equals(target)) {
                            outOfFuel++;
                        } else {
                            pausedShutdown++;
                        }
                    }
                }
            }
            List<OpRow> applying = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT * FROM qol_ops WHERE status='APPLYING' AND op_type != 'DRAGON_PAYOUT'"
                                    + " ORDER BY created_ms ASC, op_id ASC");
                    ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    applying.add(mapOp(rs));
                }
            }
            for (OpRow op : applying) {
                if (started.contains(op.opId())) {
                    continue;
                }
                int updated;
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE qol_ops SET status='FAILED_ROLLED_BACK', player_dat_state='NOT_APPLICABLE',"
                                + " world_entity_state='NOT_APPLICABLE', note=?, updated_ms=?"
                                + " WHERE op_id=? AND status='APPLYING'")) {
                    ps.setString(1, "shutdown converge: unstarted APPLYING rolled back");
                    ps.setLong(2, nowMs);
                    ps.setString(3, op.opId());
                    updated = ps.executeUpdate();
                }
                if (updated != 1) {
                    continue;
                }
                rolledBack++;
                switch (op.opType()) {
                    case "LOADER_PLACE" -> {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE chunk_loaders SET status='REMOVED', remaining_ms=0, checkpoint_seq=checkpoint_seq+1,"
                                        + " updated_ms=? WHERE last_op_id=? AND status='RESERVED'")) {
                            ps.setLong(1, nowMs);
                            ps.setString(2, op.opId());
                            ps.executeUpdate();
                        }
                    }
                    case "LOADER_BREAK" -> {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE pending_loader_returns SET status='VOIDED_MANUAL', updated_ms=?"
                                        + " WHERE claim_op_id=? AND status='LOCKED_PENDING_WORLD_SAVE'")) {
                            ps.setLong(1, nowMs);
                            ps.setString(2, op.opId());
                            returnsVoided += ps.executeUpdate();
                        }
                    }
                    case "LOADER_CLAIM" -> {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE pending_loader_returns SET status='PENDING_CLAIM', claim_gen=claim_gen+1,"
                                        + " claim_op_id=NULL, updated_ms=? WHERE claim_op_id=? AND status='CLAIMING'")) {
                            ps.setLong(1, nowMs);
                            ps.setString(2, op.opId());
                            returnsRestored += ps.executeUpdate();
                        }
                    }
                    case "CREEPER_CAPTURE" -> {
                        try (PreparedStatement ps = conn.prepareStatement(
                                "UPDATE creeper_restore_cells SET status='SKIPPED_CONFLICT', updated_ms=?"
                                        + " WHERE op_id=? AND status='RESERVED'")) {
                            ps.setLong(1, nowMs);
                            ps.setString(2, op.opId());
                            creeperSkipped += ps.executeUpdate();
                        }
                    }
                    default -> {
                        // ANVIL/CONCRETE/FRAME/DRAGON_FINALIZE APPLYING rows: ledger rollback above is the whole side effect.
                    }
                }
            }
            return new ShutdownConvergenceReport(pausedShutdown, outOfFuel, rolledBack, returnsVoided, returnsRestored, creeperSkipped);
        });
    }

    // ---- static disk observations ----

    private Path resolveWorldFolder(String relpath) {
        if (relpath == null || relpath.isBlank()) {
            return null;
        }
        Path relative = Path.of(relpath);
        if (relative.isAbsolute()) {
            return null;
        }
        Path resolved = worldContainer.resolve(relative).normalize();
        if (!resolved.startsWith(worldContainer)) {
            return null;
        }
        if (Files.isSymbolicLink(resolved)) {
            return null;
        }
        return resolved;
    }

    private RegionBlockVerifier.RegionChunk loadRegion(String relpath, int cx, int cz) {
        Path folder = resolveWorldFolder(relpath);
        if (folder == null) {
            return RegionBlockVerifier.RegionChunk.failed(RegionBlockVerifier.Verdict.CORRUPT, "world folder relpath rejected", cx, cz);
        }
        int rx = Math.floorDiv(cx, 32);
        int rz = Math.floorDiv(cz, 32);
        Path file = folder.resolve("region").resolve("r." + rx + "." + rz + ".mca");
        return RegionBlockVerifier.loadRegionChunk(file, cx, cz);
    }

    private RegionBlockVerifier.EntityChunk loadEntities(String relpath, int cx, int cz) {
        Path folder = resolveWorldFolder(relpath);
        if (folder == null) {
            return RegionBlockVerifier.EntityChunk.failed(RegionBlockVerifier.Verdict.CORRUPT, "world folder relpath rejected", cx, cz);
        }
        int rx = Math.floorDiv(cx, 32);
        int rz = Math.floorDiv(cz, 32);
        Path file = folder.resolve("entities").resolve("r." + rx + "." + rz + ".mca");
        return RegionBlockVerifier.loadEntitiesChunk(file, cx, cz);
    }

    private RegionBlockVerifier.BlockQuery blockAt(String relpath, int x, int y, int z, Integer minY, Integer maxY) {
        int cx = Math.floorDiv(x, 16);
        int cz = Math.floorDiv(z, 16);
        RegionBlockVerifier.RegionChunk chunk = loadRegion(relpath, cx, cz);
        return chunk.blockAt(x, y, z, minY, maxY);
    }

    private FuelChunkLoaderService.StageAObservation loaderObservation(LoaderSnap loader, Integer minY, Integer maxY) {
        RegionBlockVerifier.RegionChunk chunk = loadRegion(loader.worldFolderRelpath(), loader.chunkX(), loader.chunkZ());
        boolean chunkVerified = chunk.verdict() == RegionBlockVerifier.Verdict.VERIFIED;
        RegionBlockVerifier.BlockQuery query =
                chunkVerified
                        ? chunk.blockAt(loader.blockX(), loader.blockY(), loader.blockZ(), minY, maxY)
                        : new RegionBlockVerifier.BlockQuery(chunk.verdict(), chunk.reason(), null);
        boolean readable = chunkVerified && query.verdict() != RegionBlockVerifier.Verdict.CORRUPT;
        boolean lodestone = "minecraft:lodestone".equals(materialName(query.blockData()));
        boolean pdcReadable = chunkVerified;
        String loaderId = null;
        String loaderPos = null;
        if (chunk.chunkBukkitValueKeys().contains(FuelChunkLoaderService.LOADER_ID_KEY)) {
            loaderId = chunk.chunkBukkitValues().get(FuelChunkLoaderService.LOADER_ID_KEY);
            if (loaderId == null) {
                pdcReadable = false; // present but not a readable STRING value
            }
        }
        if (chunk.chunkBukkitValueKeys().contains(FuelChunkLoaderService.LOADER_POS_KEY)) {
            loaderPos = chunk.chunkBukkitValues().get(FuelChunkLoaderService.LOADER_POS_KEY);
            if (loaderPos == null) {
                pdcReadable = false;
            }
        }
        return new FuelChunkLoaderService.StageAObservation(readable, lodestone, pdcReadable, loaderId, loaderPos);
    }

    private PlayerDatVerifier.Verification verifyPlayerDat(String relpath, UUID playerUuid) {
        if (playerUuid == null) {
            return null;
        }
        Path folder = resolveWorldFolder(relpath);
        if (folder == null) {
            return null;
        }
        try {
            Path dat = PlayerDatVerifier.resolve(folder, playerUuid);
            return datVerifier.verifyFile(dat);
        } catch (Throwable ex) {
            return null;
        }
    }

    private boolean verifyDatStamp(OpRow op) {
        if (op.actorUuid() == null) {
            return false;
        }
        UUID actor;
        try {
            actor = UUID.fromString(op.actorUuid());
        } catch (IllegalArgumentException ex) {
            return false;
        }
        PlayerDatVerifier.Verification verification = verifyPlayerDat(op.worldFolderRelpath(), actor);
        return verification != null && verification.ok() && datVerifier.verifyQolOpStamp(verification, op.opId(), op.opGen());
    }

    // ---- small TX helpers ----

    private String quarantineWithLoaderLink(OpRow op, String note, long nowMs) {
        quarantineOp(op.opId(), note, nowMs);
        return "REVIEW_REQUIRED";
    }

    /**
     * Quarantines one head op and, for {@code DRAGON_PAYOUT} heads, its {@code DISPATCHING}
     * child payout in the same TX (Re-Patrol 4 P2-9): the child simultaneously lands in
     * {@code UNKNOWN_NEEDS_REVIEW} so {@code /qol ops resolve} can resolve the pair and the
     * clean barrier is never blocked by a head/child status mismatch.
     *
     * @return number of payout children isolated to {@code UNKNOWN_NEEDS_REVIEW} (0 for non-payout ops)
     */
    private int quarantineOp(String opId, String note, long nowMs) {
        try {
            return awaitQuarantine(db.call(conn -> {
                updateOp(conn, opId, "REVIEW_REQUIRED", null, null, truncate(note, 500), nowMs, null);
                try (PreparedStatement ps = conn.prepareStatement(
                        "UPDATE dragon_payouts SET status='UNKNOWN_NEEDS_REVIEW', updated_ms=?"
                                + " WHERE qol_op_id=? AND status='DISPATCHING'")) {
                    ps.setLong(1, nowMs);
                    ps.setString(2, opId);
                    return ps.executeUpdate();
                }
            }));
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "Stage A quarantine write failed for op " + opId, ex);
            return 0;
        }
    }

    private void commitOp(String opId, String datState, String worldState, String note, long nowMs) {
        await(db.submit(conn -> updateOp(conn, opId, "COMMITTED", datState, worldState, note, nowMs, null)));
    }

    private void quarantineLoaderRow(LoaderSnap loader, long nowMs) {
        if (loader == null || "REMOVED".equals(loader.status()) || "REVIEW_REQUIRED".equals(loader.status())) {
            return;
        }
        await(db.submit(conn -> updateLoader(conn, loader.loaderId(), "REVIEW_REQUIRED", loader.remainingMs(), nowMs)));
    }

    private void quarantineCreeperCells(String opId, long nowMs) {
        await(db.submit(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE creeper_restore_cells SET status='REVIEW_REQUIRED', updated_ms=?"
                            + " WHERE op_id=? AND status IN ('RESERVED','RESTORING')")) {
                ps.setLong(1, nowMs);
                ps.setString(2, opId);
                ps.executeUpdate();
            }
        }));
    }

    /** Status-only (null states) or full-state op update; expectedStatus null = any non-terminal. */
    private static void updateOp(
            Connection conn, String opId, String newStatus, String datState, String worldState, String note, long nowMs,
            String expectedStatus) throws SQLException {
        String sql =
                datState == null
                        ? "UPDATE qol_ops SET status=?, note=?, updated_ms=? WHERE op_id=?"
                        : "UPDATE qol_ops SET status=?, player_dat_state=?, world_entity_state=?, note=?, updated_ms=? WHERE op_id=?";
        if (expectedStatus != null) {
            sql += " AND status=?";
        } else {
            // Quarantine/commit helpers must never clobber a terminal row.
            sql += " AND status IN ('APPLYING','LIVE_APPLIED','SUPERSEDED_BY_EXTERNAL_MUTATION_PENDING_SAVE','SUPERSEDED_BY_NEWER_OP')";
        }
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int i = 1;
            ps.setString(i++, newStatus);
            if (datState != null) {
                ps.setString(i++, datState);
                ps.setString(i++, worldState);
            }
            ps.setString(i++, note);
            ps.setLong(i++, nowMs);
            ps.setString(i++, opId);
            if (expectedStatus != null) {
                ps.setString(i++, expectedStatus);
            }
            ps.executeUpdate();
        }
    }

    private static void updateLoader(Connection conn, String loaderId, String newStatus, long newRemainingMs, long nowMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE chunk_loaders SET status=?, remaining_ms=?, checkpoint_seq=checkpoint_seq+1, updated_ms=? WHERE loader_id=?")) {
            ps.setString(1, newStatus);
            ps.setLong(2, newRemainingMs);
            ps.setLong(3, nowMs);
            ps.setString(4, loaderId);
            ps.executeUpdate();
        }
    }

    private static void updateReturn(Connection conn, String claimId, String newStatus, long newClaimGen, long nowMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE pending_loader_returns SET status=?, claim_gen=?, updated_ms=? WHERE claim_id=?")) {
            ps.setString(1, newStatus);
            ps.setLong(2, newClaimGen);
            ps.setLong(3, nowMs);
            ps.setString(4, claimId);
            ps.executeUpdate();
        }
    }

    private static void updateReturnCas(
            Connection conn, String claimId, String newStatus, long expectedGen, long newGen, String claimOpId, long nowMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE pending_loader_returns SET status=?, claim_gen=?, claim_op_id=?, updated_ms=? WHERE claim_id=? AND claim_gen=?")) {
            ps.setString(1, newStatus);
            ps.setLong(2, newGen);
            ps.setString(3, claimOpId);
            ps.setLong(4, nowMs);
            ps.setString(5, claimId);
            ps.setLong(6, expectedGen);
            ps.executeUpdate();
        }
    }

    private static void updatePayout(Connection conn, String payoutId, String newStatus, String evidence, long nowMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE dragon_payouts SET status=?, verified_evidence_hash=?, updated_ms=? WHERE payout_id=? AND status='DISPATCHING'")) {
            ps.setString(1, newStatus);
            ps.setString(2, evidence);
            ps.setLong(3, nowMs);
            ps.setString(4, payoutId);
            ps.executeUpdate();
        }
    }

    // ---- selects ----

    private static OpRow mapOp(ResultSet rs) throws SQLException {
        return new OpRow(
                rs.getString("op_id"),
                rs.getString("op_type"),
                rs.getString("actor_uuid"),
                rs.getString("owner_uuid"),
                rs.getString("target_key"),
                rs.getString("world_folder_relpath"),
                rs.getObject("world_min_y") == null ? null : rs.getInt("world_min_y"),
                rs.getObject("world_max_y") == null ? null : rs.getInt("world_max_y"),
                rs.getString("superseded_by_op_id"),
                rs.getLong("op_gen"),
                rs.getString("before_snapshot"),
                rs.getString("expected_after_snapshot"),
                rs.getString("live_after_snapshot"),
                rs.getString("observed_external_after_snapshot"),
                rs.getString("player_dat_state"),
                rs.getString("world_entity_state"),
                rs.getString("status"),
                rs.getString("note"),
                rs.getLong("created_ms"));
    }

    private static List<OpRow> selectAllOps(Connection conn) throws SQLException {
        List<OpRow> ops = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM qol_ops ORDER BY created_ms ASC, op_id ASC");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ops.add(mapOp(rs));
            }
        }
        return ops;
    }

    private static OpRow selectOp(Connection conn, String opId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM qol_ops WHERE op_id=?")) {
            ps.setString(1, opId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapOp(rs) : null;
            }
        }
    }

    private static LoaderSnap mapLoader(ResultSet rs) throws SQLException {
        return new LoaderSnap(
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
                rs.getString("last_op_id"));
    }

    private static LoaderSnap selectLoader(Connection conn, String loaderId) throws SQLException {
        if (loaderId == null) {
            return null;
        }
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM chunk_loaders WHERE loader_id=?")) {
            ps.setString(1, loaderId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapLoader(rs) : null;
            }
        }
    }

    private static LoaderSnap findLoaderForOp(Connection conn, OpRow op) throws SQLException {
        String loaderId = null;
        if (op.targetKey() != null && op.targetKey().startsWith("chunk_loader:")) {
            loaderId = op.targetKey().substring("chunk_loader:".length());
        }
        if (loaderId != null) {
            LoaderSnap byTarget = selectLoader(conn, loaderId);
            if (byTarget != null) {
                return byTarget;
            }
        }
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM chunk_loaders WHERE last_op_id=? LIMIT 1")) {
            ps.setString(1, op.opId());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapLoader(rs) : null;
            }
        }
    }

    private static ReturnSnap mapReturn(ResultSet rs) throws SQLException {
        return new ReturnSnap(
                rs.getString("claim_id"),
                rs.getString("loader_id"),
                UUID.fromString(rs.getString("owner_uuid")),
                rs.getString("status"),
                rs.getLong("claim_gen"),
                rs.getString("claim_op_id"),
                rs.getLong("created_ms"));
    }

    private static ReturnSnap findActiveReturn(Connection conn, String loaderId, String opId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT * FROM pending_loader_returns WHERE loader_id=? AND claim_op_id=? LIMIT 1")) {
            ps.setString(1, loaderId);
            ps.setString(2, opId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return mapReturn(rs);
                }
            }
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT * FROM pending_loader_returns WHERE loader_id=?"
                        + " AND status IN ('LOCKED_PENDING_WORLD_SAVE','PENDING_CLAIM','CLAIMING','REVIEW_REQUIRED')"
                        + " ORDER BY created_ms DESC LIMIT 1")) {
            ps.setString(1, loaderId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapReturn(rs) : null;
            }
        }
    }

    private static ReturnSnap selectReturnByClaimOp(Connection conn, String opId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT * FROM pending_loader_returns WHERE claim_op_id=? ORDER BY created_ms ASC LIMIT 1")) {
            ps.setString(1, opId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapReturn(rs) : null;
            }
        }
    }

    private static List<ReturnSnap> selectClaimingReturns(Connection conn) throws SQLException {
        List<ReturnSnap> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT * FROM pending_loader_returns WHERE status='CLAIMING' ORDER BY created_ms ASC, claim_id ASC");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(mapReturn(rs));
            }
        }
        return rows;
    }

    private static List<LoaderSnap> selectStaleLoaders(Connection conn) throws SQLException {
        List<LoaderSnap> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT * FROM chunk_loaders WHERE status IN ('RESERVED','ACTIVE','ACTIVATING')"
                                + " ORDER BY created_ms ASC, loader_id ASC");
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(mapLoader(rs));
            }
        }
        return rows;
    }

    private static ConcreteSnap selectConcrete(Connection conn, String opId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM concrete_mix_ops WHERE op_id=?")) {
            ps.setString(1, opId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                String sourceEntity = rs.getString("source_item_entity_uuid");
                return new ConcreteSnap(
                        rs.getString("mode"),
                        UUID.fromString(rs.getString("cauldron_world_uuid")),
                        rs.getInt("cauldron_x"),
                        rs.getInt("cauldron_y"),
                        rs.getInt("cauldron_z"),
                        rs.getInt("before_water_level"),
                        rs.getInt("after_water_level"),
                        sourceEntity,
                        rs.getString("result_material"),
                        rs.getString("drop_state"));
            }
        }
    }

    private static List<DropEventSnap> selectDrops(Connection conn, String opId) throws SQLException {
        List<DropEventSnap> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT channel, recipient_save_state, bag_deltas_json, created_ms FROM concrete_mix_drop_events WHERE op_id=? ORDER BY seq ASC")) {
            ps.setString(1, opId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new DropEventSnap(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4)));
                }
            }
        }
        return rows;
    }

    private static PayoutSnap selectPayoutByOp(Connection conn, String opId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM dragon_payouts WHERE qol_op_id=?")) {
            ps.setString(1, opId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new PayoutSnap(
                        rs.getString("payout_id"),
                        rs.getString("qol_op_id"),
                        rs.getString("encounter_id"),
                        rs.getInt("rank"),
                        UUID.fromString(rs.getString("player_uuid")),
                        rs.getLong("amount_minor"),
                        rs.getString("idempotency_key"),
                        rs.getString("payload_hash"),
                        rs.getString("dispatch_attempt_id"),
                        rs.getObject("dispatch_jvm_pid") == null ? null : rs.getLong("dispatch_jvm_pid"),
                        rs.getObject("dispatch_jvm_start_ms") == null ? null : rs.getLong("dispatch_jvm_start_ms"),
                        rs.getString("core_deployment_id"),
                        rs.getObject("core_control_epoch") == null ? null : rs.getLong("core_control_epoch"),
                        rs.getString("status"));
            }
        }
    }

    private static List<String> selectCellStatuses(Connection conn, String opId) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT status FROM creeper_restore_cells WHERE op_id=?")) {
            ps.setString(1, opId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(rs.getString(1));
                }
            }
        }
        return rows;
    }

    private static List<long[]> selectSelfRemovedCoords(Connection conn, String opId) throws SQLException {
        List<long[]> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT x, y, z FROM creeper_restore_cells WHERE op_id=? AND status='SELF_REMOVED'")) {
            ps.setString(1, opId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new long[] {rs.getInt(1), rs.getInt(2), rs.getInt(3)});
                }
            }
        }
        return rows;
    }

    // ---- parsing helpers ----

    private static Coords parseCoords(String targetKey) {
        if (targetKey == null) {
            return null;
        }
        Matcher matcher = COORDS_PATTERN.matcher(targetKey);
        if (!matcher.find()) {
            return null;
        }
        try {
            return new Coords(
                    UUID.fromString(matcher.group(1)),
                    Integer.parseInt(matcher.group(2)),
                    Integer.parseInt(matcher.group(3)),
                    Integer.parseInt(matcher.group(4)));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static UUID parseUuid(String value) {
        if (value == null) {
            return null;
        }
        Matcher matcher = Pattern.compile("([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})").matcher(value);
        if (!matcher.find()) {
            return null;
        }
        try {
            return UUID.fromString(matcher.group(1));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String targetSuffix(String targetKey) {
        if (targetKey == null) {
            return null;
        }
        Matcher matcher = TARGET_SUFFIX_PATTERN.matcher(targetKey);
        return matcher.find() ? matcher.group(1) : targetKey;
    }

    private static Integer snapshotInt(String snapshot, String key) {
        if (snapshot == null) {
            return null;
        }
        Matcher quoted = Pattern.compile("\"" + key + "\"\\s*:\\s*(-?\\d+)").matcher(snapshot);
        if (quoted.find()) {
            return Integer.parseInt(quoted.group(1));
        }
        Matcher plain = Pattern.compile("\\b" + key + "=(-?\\d+)").matcher(snapshot);
        return plain.find() ? Integer.parseInt(plain.group(1)) : null;
    }

    private static Boolean snapshotBoolean(String snapshot, String key) {
        if (snapshot == null) {
            return null;
        }
        Matcher quoted = Pattern.compile("\"" + key + "\"\\s*:\\s*(true|false|1|0)").matcher(snapshot);
        if (quoted.find()) {
            return "true".equals(quoted.group(1)) || "1".equals(quoted.group(1));
        }
        Matcher plain = Pattern.compile("\\b" + key + "=(true|false|1|0)").matcher(snapshot);
        if (plain.find()) {
            return "true".equals(plain.group(1)) || "1".equals(plain.group(1));
        }
        return null;
    }

    private static String materialName(String blockData) {
        if (blockData == null) {
            return null;
        }
        String trimmed = blockData.trim().toLowerCase(Locale.ROOT);
        int bracket = trimmed.indexOf('[');
        return bracket >= 0 ? trimmed.substring(0, bracket) : trimmed;
    }

    private static boolean blockMatches(String expected, RegionBlockVerifier.BlockQuery query) {
        if (expected == null || query == null || query.blockData() == null || query.verdict() == RegionBlockVerifier.Verdict.CORRUPT) {
            return false;
        }
        String expectedTrimmed = expected.trim();
        if (expectedTrimmed.equals(query.blockData().trim())) {
            return true;
        }
        // A material-only expected snapshot proves the material; a property-bearing one must match exactly (above).
        return !expectedTrimmed.contains("[") && Objects.equals(materialName(expectedTrimmed), materialName(query.blockData()));
    }

    private static int parseWaterLevel(String blockData) {
        if (blockData == null) {
            return -1;
        }
        Matcher matcher = Pattern.compile("level=(\\d+)").matcher(blockData);
        if (matcher.find()) {
            return Integer.parseInt(matcher.group(1));
        }
        String material = materialName(blockData);
        if ("minecraft:cauldron".equals(material)) {
            return 0;
        }
        return -1;
    }

    /**
     * Budget-linked await: while a Stage A run is active the future may wait at most the
     * remaining budget (never a fresh 10s per call); outside a run the plain 10s timeout applies.
     */
    private <T> T await(CompletableFuture<T> future) {
        long deadline = stageADeadlineNanos;
        long timeoutMs;
        if (deadline <= 0L) {
            timeoutMs = 10_000L;
        } else {
            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0L) {
                throw new StageADeadlineExceededException("Stage A 10,000ms budget exceeded before await");
            }
            timeoutMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
        }
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted during Stage A recovery", interrupted);
        } catch (java.util.concurrent.TimeoutException timedOut) {
            if (deadline > 0L) {
                throw new StageADeadlineExceededException("Stage A 10,000ms budget exceeded during await");
            }
            throw new IllegalStateException("qol.db Stage A task timed out", timedOut);
        } catch (Exception ex) {
            throw new IllegalStateException("qol.db Stage A task failed", ex);
        }
    }

    /**
     * Quarantine-write await: budget applies first; once exceeded, one short grace window lets
     * the quarantine write itself land (remaining heads must actually be quarantined), without
     * granting evaluation work any extra budget.
     */
    private <T> T awaitQuarantine(CompletableFuture<T> future) {
        try {
            return await(future);
        } catch (StageADeadlineExceededException deadline) {
            try {
                return future.get(QUARANTINE_GRACE_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted during Stage A quarantine", interrupted);
            } catch (Exception ex) {
                throw new IllegalStateException("qol.db Stage A quarantine task failed", ex);
            }
        }
    }

    private static long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private static String describe(Throwable ex) {
        Throwable cause = ex;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String message = cause.getMessage();
        return cause.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }
}
