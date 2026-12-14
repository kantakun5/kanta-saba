package dev.fugu.qol.feature.dragon;

import dev.fugu.qol.QolDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Q-16 persistence and payout dispatch (§4.4, §4.5).
 *
 * <p>All QoL-side writes run as single transactions on the {@link QolDatabase} writer. Encounter
 * finalisation (perturbation inspection + {@code FROZEN}/{@code INCOMPLETE} + {@code DRAGON_FINALIZE}
 * op) is one TX. Each payout is created in one TX as a parent/child pair:
 * non-ACTIVE core → {@code qol_ops(FAILED_ROLLED_BACK)} + {@code dragon_payouts(UNPAID_CORE_INACTIVE)}
 * (terminal, never sent); ACTIVE core → {@code qol_ops(APPLYING)} + {@code dragon_payouts(DISPATCHING)}.
 * {@code FROZEN} exists only on {@code dragon_encounters}, never on {@code dragon_payouts}.
 *
 * <p>Dispatch binds the exact {@code ControlContext} obtained from
 * {@code ControlPlaneService.status()} (via {@link DragonCorePort}) plus a deterministic
 * {@code dispatch_attempt_id}; the Core response is consumed via {@code whenCompleteAsync} on the
 * QoL verifier executor, exceptional completion quarantines immediately to
 * {@code UNKNOWN_NEEDS_REVIEW}, and a committed response becomes {@code PAID} only after
 * {@link CoreSqliteVerifier} has matched the real Core rows in one read transaction.
 */
public final class DragonRewardsService {

    public enum ResolveDecision {
        CONFIRMED_PAID,
        CONFIRMED_UNPAID_VOID
    }

    public record EncounterSnapshot(
            String encounterId,
            UUID dragonUuid,
            UUID worldUuid,
            long bootGen,
            int originVerified,
            double initialHp,
            double finalHp,
            double totalHealing,
            double grossHpDrop,
            double attributedPlayerDamageTotal,
            double unknownNonPlayerDamageTotal,
            double unexplainedHpDrop,
            int attributedCrystalCount,
            int unknownCrystalCount,
            int finalHitSeq,
            int trackingGap,
            String status,
            String top5Json,
            long startedMs,
            long updatedMs) {}

    public record PayoutSnapshot(
            String payoutId,
            String qolOpId,
            String encounterId,
            int rank,
            UUID playerUuid,
            String currencyId,
            String sinkAccountId,
            long amountMinor,
            String idempotencyKey,
            String reason,
            String payloadHash,
            String dispatchAttemptId,
            Long dispatchJvmPid,
            Long dispatchJvmStartMs,
            Long dispatchInvokedMs,
            String coreDeploymentId,
            Long coreControlEpoch,
            String coreOperationId,
            String initialResponseCode,
            String initialResponseStatus,
            Boolean initialResponseReplay,
            String status,
            String verifiedEvidenceHash,
            long createdMs,
            long updatedMs) {}

    public record FinalizeResult(boolean frozen, String status, String reason, String top5Json, long finalHitSeq) {}

    public record DispatchSummary(List<PayoutSnapshot> payouts) {}

    public record ResolveResult(boolean resolved, String reason, String evidenceHash) {}

    /** One pending (non-terminal) payout row backing {@code /qol dragon status} {@code pending_ops}. */
    public record PendingPayoutOp(String opId, String status, String playerUuid) {}

    /**
     * Snapshot backing {@code /qol dragon status}: the latest payout's parent op id/status
     * ({@code null}/{@code "NONE"} when no payout exists), the {@code UNKNOWN_NEEDS_REVIEW} count,
     * and the non-terminal payouts ({@code DISPATCHING} / {@code UNKNOWN_NEEDS_REVIEW}).
     */
    public record DragonStatusSnapshot(
            String latestOpId, String status, int unknownNeedsReviewCount, List<PendingPayoutOp> pendingOps) {
        public DragonStatusSnapshot {
            pendingOps = pendingOps == null ? List.of() : List.copyOf(pendingOps);
        }
    }

    private record Aggregate(String status, List<DragonPayoutPlanner.Participant> participants) {}

    private record PayoutProof(boolean proven, String evidenceHash, String detail) {}

    private record DispatchContext(
            String payoutId,
            String qolOpId,
            String attemptId,
            String idempotencyKey,
            String payloadHash,
            DragonCorePort.CoreControlContext context,
            UUID playerUuid,
            long amountMinor) {}

    private final QolDatabase db;
    private final DragonCorePort corePort;
    private final CoreSqliteVerifier coreVerifier;
    private final Executor qolAsyncVerifierExecutor;
    private final java.util.function.Supplier<DragonCorePort.JvmIdentity> currentJvm;
    private final Clock clock;
    private final Logger logger;

    public DragonRewardsService(
            QolDatabase db,
            DragonCorePort corePort,
            CoreSqliteVerifier coreVerifier,
            Executor qolAsyncVerifierExecutor) {
        this(db, corePort, coreVerifier, qolAsyncVerifierExecutor, null, null, null);
    }

    public DragonRewardsService(
            QolDatabase db,
            DragonCorePort corePort,
            CoreSqliteVerifier coreVerifier,
            Executor qolAsyncVerifierExecutor,
            java.util.function.Supplier<DragonCorePort.JvmIdentity> currentJvm,
            Clock clock,
            Logger logger) {
        this.db = Objects.requireNonNull(db, "db");
        this.corePort = Objects.requireNonNull(corePort, "corePort");
        this.coreVerifier = coreVerifier; // nullable: paid verification then always quarantines
        this.qolAsyncVerifierExecutor = Objects.requireNonNull(qolAsyncVerifierExecutor, "qolAsyncVerifierExecutor");
        this.currentJvm = currentJvm != null ? currentJvm : DragonRewardsService::systemJvmIdentity;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.logger = logger != null ? logger : Logger.getLogger(DragonRewardsService.class.getName());
    }

    private static DragonCorePort.JvmIdentity systemJvmIdentity() {
        return new DragonCorePort.JvmIdentity(
                ProcessHandle.current().pid(), java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime());
    }

    // ---- encounter persistence ----

    public CompletableFuture<Void> createEncounter(
            String encounterId, UUID dragonUuid, UUID worldUuid, long bootGen, boolean originVerified,
            boolean trackingGap, double initialHp, long startedMs) {
        Objects.requireNonNull(encounterId, "encounterId");
        Objects.requireNonNull(dragonUuid, "dragonUuid");
        Objects.requireNonNull(worldUuid, "worldUuid");
        return db.submit(
                conn -> {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO dragon_encounters(encounter_id, dragon_uuid, world_uuid, boot_gen, origin_verified,"
                                    + " initial_hp, final_hp, total_healing, gross_hp_drop, attributed_player_damage_total,"
                                    + " unknown_non_player_damage_total, unexplained_hp_drop, attributed_crystal_count,"
                                    + " unknown_crystal_count, final_hit_seq, tracking_gap, status, top5_json, started_ms, updated_ms)"
                                    + " VALUES (?, ?, ?, ?, ?, ?, ?, 0.0, 0.0, 0.0, 0.0, 0.0, 0, 0, 0, ?, 'TRACKING', NULL, ?, ?)")) {
                        ps.setString(1, encounterId);
                        ps.setString(2, dragonUuid.toString());
                        ps.setString(3, worldUuid.toString());
                        ps.setLong(4, bootGen);
                        ps.setInt(5, originVerified ? 1 : 0);
                        ps.setDouble(6, initialHp);
                        ps.setDouble(7, initialHp);
                        ps.setInt(8, trackingGap ? 1 : 0);
                        ps.setLong(9, startedMs);
                        ps.setLong(10, startedMs);
                        ps.executeUpdate();
                    }
                });
    }

    public CompletableFuture<Void> appendHit(DragonSettlement.HitRecord hit) {
        Objects.requireNonNull(hit, "hit");
        return db.submit(
                conn -> {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO dragon_damage_hits(encounter_id, hit_seq, actor_uuid, attribution_kind,"
                                    + " raw_final_damage, effective_hp_drop, tick, cause) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                        ps.setString(1, hit.encounterId());
                        ps.setLong(2, hit.hitSeq());
                        if (hit.actorUuid() == null) {
                            ps.setNull(3, java.sql.Types.VARCHAR);
                        } else {
                            ps.setString(3, hit.actorUuid().toString());
                        }
                        ps.setString(4, hit.kind().name());
                        ps.setDouble(5, hit.rawFinalDamage());
                        ps.setDouble(6, hit.effectiveHpDrop());
                        ps.setLong(7, hit.tick());
                        ps.setString(8, hit.cause());
                        ps.executeUpdate();
                    }
                });
    }

    /**
     * Rewrites the durable attribution of an already-persisted hit (same-tick crystal chain
     * attribution rewrote a settled in-memory hit after its row was appended). Updates
     * {@code actor_uuid} / {@code attribution_kind} / {@code effective_hp_drop} by
     * {@code (encounter_id, hit_seq)}; a missing row is an error so finalize verification stays
     * fail-closed instead of silently masking a lost append.
     */
    public CompletableFuture<Void> updateHitAttribution(DragonSettlement.HitRecord hit) {
        Objects.requireNonNull(hit, "hit");
        return db.submit(
                conn -> {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE dragon_damage_hits SET actor_uuid = ?, attribution_kind = ?, effective_hp_drop = ?"
                                    + " WHERE encounter_id = ? AND hit_seq = ?")) {
                        if (hit.actorUuid() == null) {
                            ps.setNull(1, java.sql.Types.VARCHAR);
                        } else {
                            ps.setString(1, hit.actorUuid().toString());
                        }
                        ps.setString(2, hit.kind().name());
                        ps.setDouble(3, hit.effectiveHpDrop());
                        ps.setString(4, hit.encounterId());
                        ps.setLong(5, hit.hitSeq());
                        if (ps.executeUpdate() != 1) {
                            throw new IllegalStateException(
                                    "dragon_damage_hits attribution update matched 0 rows for encounter "
                                            + hit.encounterId() + " hit_seq=" + hit.hitSeq());
                        }
                    }
                });
    }

    public CompletableFuture<Void> appendCrystal(String encounterId, DragonSettlement.CrystalRecord crystal) {
        Objects.requireNonNull(encounterId, "encounterId");
        Objects.requireNonNull(crystal, "crystal");
        return db.submit(
                conn -> {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO dragon_crystal_breaks(encounter_id, crystal_uuid, actor_uuid, attribution_kind, tick)"
                                    + " VALUES (?, ?, ?, ?, ?)")) {
                        ps.setString(1, encounterId);
                        ps.setString(2, crystal.crystalUuid().toString());
                        if (crystal.actorUuid() == null) {
                            ps.setNull(3, java.sql.Types.VARCHAR);
                        } else {
                            ps.setString(3, crystal.actorUuid().toString());
                        }
                        ps.setString(4, crystal.kind().name());
                        ps.setLong(5, crystal.tick());
                        ps.executeUpdate();
                    }
                });
    }

    public CompletableFuture<Void> persistTrackingTotals(String encounterId, DragonSettlement settlement, long nowMs) {
        Objects.requireNonNull(settlement, "settlement");
        return db.submit(
                conn -> {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE dragon_encounters SET final_hp = ?, total_healing = ?, gross_hp_drop = ?,"
                                    + " attributed_player_damage_total = ?, unknown_non_player_damage_total = ?,"
                                    + " unexplained_hp_drop = ?, attributed_crystal_count = ?, unknown_crystal_count = ?,"
                                    + " final_hit_seq = ?, updated_ms = ? WHERE encounter_id = ? AND status = 'TRACKING'")) {
                        ps.setDouble(1, settlement.finalHp());
                        ps.setDouble(2, settlement.totalHealing());
                        ps.setDouble(3, settlement.grossHpDrop());
                        ps.setDouble(4, settlement.attributedPlayerDamageTotal());
                        ps.setDouble(5, settlement.unknownNonPlayerDamageTotal());
                        ps.setDouble(6, settlement.unexplainedHpDrop());
                        ps.setInt(7, settlement.attributedCrystalCount());
                        ps.setInt(8, settlement.unknownCrystalCount());
                        ps.setLong(9, settlement.settledHitSeq());
                        ps.setLong(10, nowMs);
                        ps.setString(11, encounterId);
                        ps.executeUpdate();
                    }
                });
    }

    /**
     * One-TX finalisation: re-validates origin/boot/world, both accounting identities, durable
     * hit/crystal counts and DB health, runs the payment-vector perturbation inspection, then moves
     * {@code TRACKING -> FROZEN} (or {@code INCOMPLETE} with {@code tracking_gap = 1}) together with
     * the {@code DRAGON_FINALIZE} op row. A second call on a finalised encounter is a no-op.
     */
    public CompletableFuture<FinalizeResult> finalizeEncounter(
            String encounterId, DragonSettlement settlement, UUID expectedWorldUuid, long currentBootGen, long nowMs) {
        Objects.requireNonNull(encounterId, "encounterId");
        Objects.requireNonNull(settlement, "settlement");
        return db.call(
                conn -> {
                    EncounterSnapshot row = selectEncounter(conn, encounterId);
                    if (row == null) {
                        throw new IllegalArgumentException("dragon encounter not found: " + encounterId);
                    }
                    if (!"TRACKING".equals(row.status())) {
                        boolean frozen = "FROZEN".equals(row.status());
                        return new FinalizeResult(frozen, row.status(), "already finalized", row.top5Json(), row.finalHitSeq());
                    }
                    StringBuilder failure = new StringBuilder();
                    if (row.originVerified() != 1) {
                        failure.append("origin_verified=0; ");
                    }
                    if (row.bootGen() != currentBootGen) {
                        failure.append("boot_gen mismatch (row=").append(row.bootGen()).append(" current=").append(currentBootGen).append("); ");
                    }
                    if (expectedWorldUuid != null && !expectedWorldUuid.toString().equals(row.worldUuid().toString())) {
                        failure.append("world mismatch; ");
                    }
                    if (!encounterId.equals(settlement.encounterId())
                            || !settlement.dragonUuid().toString().equals(row.dragonUuid().toString())
                            || !settlement.worldUuid().toString().equals(row.worldUuid().toString())) {
                        failure.append("settlement identity mismatch; ");
                    }
                    if (!db.isHealthy()) {
                        failure.append("db not HEALTHY; ");
                    }
                    double gross = settlement.grossHpDrop();
                    double identity2Left = gross - settlement.totalHealing();
                    double identity2Right = row.initialHp() - settlement.finalHp();
                    if (Math.abs(identity2Left - identity2Right) > DragonSettlement.EPS) {
                        failure.append("hp identity broken (gross-healing=").append(identity2Left)
                                .append(" initial-final=").append(identity2Right).append("); ");
                    }
                    long durableHitCount = 0;
                    long durableMaxSeq = 0;
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT COUNT(*), COALESCE(MAX(hit_seq), 0) FROM dragon_damage_hits WHERE encounter_id = ?")) {
                        ps.setString(1, encounterId);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (rs.next()) {
                                durableHitCount = rs.getLong(1);
                                durableMaxSeq = rs.getLong(2);
                            }
                        }
                    }
                    if (durableHitCount != settlement.settledHitSeq() || durableMaxSeq != settlement.settledHitSeq()) {
                        failure.append("durable hits mismatch (rows=").append(durableHitCount)
                                .append(" maxSeq=").append(durableMaxSeq)
                                .append(" settled=").append(settlement.settledHitSeq()).append("); ");
                    }
                    // Full-row verification (Re-Patrol 3 P1-1): counts alone would freeze a
                    // retroactively rewritten hit whose durable row still says UNKNOWN. Every
                    // durable row must match settlement.hits exactly (seq/actor/kind/effective);
                    // any mismatch goes INCOMPLETE instead of FROZEN.
                    List<DragonSettlement.HitRecord> expectedHits = settlement.hits();
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT hit_seq, actor_uuid, attribution_kind, effective_hp_drop"
                                    + " FROM dragon_damage_hits WHERE encounter_id = ? ORDER BY hit_seq ASC")) {
                        ps.setString(1, encounterId);
                        int index = 0;
                        boolean durableMismatch = false;
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                if (index >= expectedHits.size()) {
                                    failure.append("durable hit rows exceed settlement hits; ");
                                    durableMismatch = true;
                                    break;
                                }
                                DragonSettlement.HitRecord expected = expectedHits.get(index);
                                long seq = rs.getLong(1);
                                String actor = rs.getString(2);
                                String kind = rs.getString(3);
                                double effective = rs.getDouble(4);
                                String expectedActor = expected.actorUuid() == null ? null : expected.actorUuid().toString();
                                if (seq != expected.hitSeq()
                                        || !Objects.equals(actor, expectedActor)
                                        || !expected.kind().name().equals(kind)
                                        || Math.abs(effective - expected.effectiveHpDrop()) > DragonSettlement.EPS) {
                                    failure.append("durable hit mismatch at seq=").append(expected.hitSeq())
                                            .append(" (db actor=").append(actor).append(" kind=").append(kind)
                                            .append(" effective=").append(effective)
                                            .append(" vs settlement actor=").append(expectedActor)
                                            .append(" kind=").append(expected.kind())
                                            .append(" effective=").append(expected.effectiveHpDrop()).append("); ");
                                    durableMismatch = true;
                                    break;
                                }
                                index++;
                            }
                        }
                        if (!durableMismatch && index != expectedHits.size()) {
                            failure.append("durable hit rows missing (rows=").append(index)
                                    .append(" settled=").append(expectedHits.size()).append("); ");
                        }
                    }
                    long durableCrystals = countRows(conn, "SELECT COUNT(*) FROM dragon_crystal_breaks WHERE encounter_id = ?", encounterId);
                    long settlementCrystals = settlement.crystals().size();
                    if (durableCrystals != settlementCrystals) {
                        failure.append("durable crystals mismatch (rows=").append(durableCrystals)
                                .append(" settled=").append(settlementCrystals).append("); ");
                    }

                    List<DragonPayoutPlanner.Participant> participants = settlement.participants();
                    DragonPayoutPlanner.PerturbationResult perturbation = DragonPayoutPlanner.inspect(
                            participants, settlement.unattributedDamage(), settlement.unknownCrystalCount());
                    if (!perturbation.frozenEligible()) {
                        failure.append("perturbation: ").append(perturbation.detail()).append("; ");
                    }
                    boolean frozen = failure.length() == 0;
                    String reason = frozen ? "perturbation-invariant" : failure.toString().trim();
                    String top5Json = top5Json(participants);
                    String opId = UUID.randomUUID().toString();
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE dragon_encounters SET status = ?, tracking_gap = ?, final_hp = ?, total_healing = ?,"
                                    + " gross_hp_drop = ?, attributed_player_damage_total = ?, unknown_non_player_damage_total = ?,"
                                    + " unexplained_hp_drop = ?, attributed_crystal_count = ?, unknown_crystal_count = ?,"
                                    + " final_hit_seq = ?, top5_json = ?, updated_ms = ?"
                                    + " WHERE encounter_id = ? AND status = 'TRACKING'")) {
                        ps.setString(1, frozen ? "FROZEN" : "INCOMPLETE");
                        ps.setInt(2, frozen ? 0 : 1);
                        ps.setDouble(3, settlement.finalHp());
                        ps.setDouble(4, settlement.totalHealing());
                        ps.setDouble(5, gross);
                        ps.setDouble(6, settlement.attributedPlayerDamageTotal());
                        ps.setDouble(7, settlement.unknownNonPlayerDamageTotal());
                        ps.setDouble(8, settlement.unexplainedHpDrop());
                        ps.setInt(9, settlement.attributedCrystalCount());
                        ps.setInt(10, settlement.unknownCrystalCount());
                        ps.setLong(11, settlement.settledHitSeq());
                        ps.setString(12, top5Json);
                        ps.setLong(13, nowMs);
                        ps.setString(14, encounterId);
                        if (ps.executeUpdate() != 1) {
                            throw new IllegalStateException("finalize CAS failed for encounter " + encounterId);
                        }
                    }
                    insertOp(conn, opId, "DRAGON_FINALIZE", row.dragonUuid().toString(), null,
                            "dragon_encounter:" + encounterId, null, null, null,
                            "NOT_APPLICABLE", "NOT_APPLICABLE", frozen ? "COMMITTED" : "FAILED_ROLLED_BACK",
                            reason, currentBootGen, nowMs);
                    return new FinalizeResult(frozen, frozen ? "FROZEN" : "INCOMPLETE", reason, top5Json, settlement.settledHitSeq());
                });
    }

    // ---- payout creation + dispatch ----

    /**
     * Creates (once) and dispatches the rank 1-3 payouts of a FROZEN encounter. The returned future
     * completes only after every dispatch callback has been handled on the QoL verifier executor and
     * its CAS transition committed. Calling again after payouts exist returns the existing snapshots
     * without any re-send.
     */
    public CompletableFuture<DispatchSummary> createPayoutsAndDispatch(String encounterId, long nowMs) {
        Objects.requireNonNull(encounterId, "encounterId");
        return listPayouts(encounterId)
                .thenCompose(
                        existing -> {
                            if (!existing.isEmpty()) {
                                return CompletableFuture.completedFuture(new DispatchSummary(List.copyOf(existing)));
                            }
                            // safeStatus() (ControlPlane照会) must never run on the SQL writer
                            // thread that completed aggregate(): hop to the verifier executor.
                            return aggregate(encounterId)
                                    .thenComposeAsync(
                                            aggregate -> {
                                                if (!"FROZEN".equals(aggregate.status())) {
                                                    return CompletableFuture.completedFuture(new DispatchSummary(List.of()));
                                                }
                                                List<DragonPayoutPlanner.Ranked> ranked =
                                                        DragonPayoutPlanner.rankPayments(aggregate.participants());
                                                DragonCorePort.ControlStatus status = safeStatus();
                                                CompletableFuture<List<PayoutSnapshot>> chain =
                                                        CompletableFuture.completedFuture(new ArrayList<>());
                                                for (DragonPayoutPlanner.Ranked rank : ranked) {
                                                    chain = chain.thenCompose(
                                                            acc -> createOnePayout(encounterId, rank, status, nowMs)
                                                                    .thenApply(
                                                                            snapshot -> {
                                                                                List<PayoutSnapshot> next = new ArrayList<>(acc);
                                                                                next.add(snapshot);
                                                                                return next;
                                                                            }));
                                                }
                                                return chain.thenApply(acc -> new DispatchSummary(List.copyOf(acc)));
                                            }, qolAsyncVerifierExecutor);
                        });
    }

    private DragonCorePort.ControlStatus safeStatus() {
        try {
            DragonCorePort.ControlStatus status = corePort.status();
            return status == null ? DragonCorePort.ControlStatus.inactive("CORE_UNAVAILABLE") : status;
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "ControlPlaneService.status() の取得に失敗しました (Fail-Closed)", ex);
            return DragonCorePort.ControlStatus.inactive("CORE_UNAVAILABLE");
        }
    }

    private CompletableFuture<Aggregate> aggregate(String encounterId) {
        return db.call(
                conn -> {
                    EncounterSnapshot row = selectEncounter(conn, encounterId);
                    if (row == null) {
                        return new Aggregate("NOT_FOUND", List.of());
                    }
                    Map<UUID, double[]> damage = new HashMap<>();
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT actor_uuid, effective_hp_drop FROM dragon_damage_hits"
                                    + " WHERE encounter_id = ? AND attribution_kind = 'PLAYER' AND actor_uuid IS NOT NULL")) {
                        ps.setString(1, encounterId);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                UUID actor = UUID.fromString(rs.getString(1));
                                damage.computeIfAbsent(actor, ignored -> new double[2])[0] += rs.getDouble(2);
                            }
                        }
                    }
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT actor_uuid FROM dragon_crystal_breaks"
                                    + " WHERE encounter_id = ? AND attribution_kind = 'PLAYER' AND actor_uuid IS NOT NULL")) {
                        ps.setString(1, encounterId);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                UUID actor = UUID.fromString(rs.getString(1));
                                damage.computeIfAbsent(actor, ignored -> new double[2])[1] += 1.0;
                            }
                        }
                    }
                    List<DragonPayoutPlanner.Participant> participants = new ArrayList<>();
                    damage.forEach((uuid, values) ->
                            participants.add(new DragonPayoutPlanner.Participant(uuid, values[0], (int) values[1])));
                    return new Aggregate(row.status(), participants);
                });
    }

    private CompletableFuture<PayoutSnapshot> createOnePayout(
            String encounterId, DragonPayoutPlanner.Ranked ranked, DragonCorePort.ControlStatus status, long nowMs) {
        boolean active = status.dispatchable();
        DragonCorePort.CoreControlContext context = active ? status.context().orElseThrow() : null;
        String payoutId = UUID.randomUUID().toString();
        String opId = UUID.randomUUID().toString();
        String attemptId = active ? UUID.randomUUID().toString() : null;
        String idempotencyKey = DragonPayoutPlanner.idempotencyKey(encounterId, ranked.rank(), ranked.playerUuid());
        String reason = DragonPayoutPlanner.reasonForRank(ranked.rank());
        String sink = DragonPayoutPlanner.sinkAccountId(ranked.playerUuid());
        String payloadHash = DragonPayoutPlanner.payloadHash(idempotencyKey, ranked.playerUuid(), ranked.amountMinor(), reason);
        DragonCorePort.JvmIdentity suppliedJvm = active ? currentJvm.get() : null;
        final DragonCorePort.JvmIdentity jvm = active && suppliedJvm == null ? systemJvmIdentity() : suppliedJvm;

        CompletableFuture<Void> inserted = db.submit(
                conn -> {
                    insertOp(conn, opId, "DRAGON_PAYOUT", "SYSTEM", ranked.playerUuid().toString(),
                            "dragon_payout:" + payoutId, null, null, null,
                            "NOT_APPLICABLE", "NOT_APPLICABLE",
                            active ? "APPLYING" : "FAILED_ROLLED_BACK",
                            active ? null : "UNPAID_CORE_INACTIVE", db.bootGen(), nowMs);
                    try (PreparedStatement ps = conn.prepareStatement(
                            "INSERT INTO dragon_payouts(payout_id, qol_op_id, encounter_id, rank, player_uuid, currency_id,"
                                    + " sink_account_id, amount_minor, idempotency_key, reason, payload_hash, dispatch_attempt_id,"
                                    + " dispatch_jvm_pid, dispatch_jvm_start_ms, dispatch_invoked_ms, core_deployment_id,"
                                    + " core_control_epoch, core_operation_id, initial_response_code, initial_response_status,"
                                    + " initial_response_replay, status, verified_evidence_hash, created_ms, updated_ms)"
                                    + " VALUES (?, ?, ?, ?, ?, 'fugu_coin', ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, NULL, NULL, NULL, NULL, ?, NULL, ?, ?)")) {
                        ps.setString(1, payoutId);
                        ps.setString(2, opId);
                        ps.setString(3, encounterId);
                        ps.setInt(4, ranked.rank());
                        ps.setString(5, ranked.playerUuid().toString());
                        ps.setString(6, sink);
                        ps.setLong(7, ranked.amountMinor());
                        ps.setString(8, idempotencyKey);
                        ps.setString(9, reason);
                        ps.setString(10, payloadHash);
                        ps.setString(11, attemptId);
                        if (jvm == null) {
                            ps.setNull(12, java.sql.Types.INTEGER);
                            ps.setNull(13, java.sql.Types.INTEGER);
                        } else {
                            ps.setLong(12, jvm.pid());
                            ps.setLong(13, jvm.startMs());
                        }
                        if (context == null) {
                            ps.setNull(14, java.sql.Types.VARCHAR);
                            ps.setNull(15, java.sql.Types.INTEGER);
                        } else {
                            ps.setString(14, context.deploymentId());
                            ps.setLong(15, context.controlEpoch());
                        }
                        ps.setString(16, active ? "DISPATCHING" : "UNPAID_CORE_INACTIVE");
                        ps.setLong(17, nowMs);
                        ps.setLong(18, nowMs);
                        ps.executeUpdate();
                    }
                });

        if (!active) {
            return inserted.thenCompose(ignored -> getPayout(payoutId));
        }
        DispatchContext dispatch = new DispatchContext(
                payoutId, opId, attemptId, idempotencyKey, payloadHash, context, ranked.playerUuid(), ranked.amountMinor());
        // Dispatch (Core port call) must not run on the SQL writer thread completing `inserted`.
        return inserted.thenComposeAsync(
                ignored -> {
                    logger.info("[QOL-LIFECYCLE] op=DRAGON_PAYOUT state=DISPATCHING op_id=" + opId + " attempt=" + attemptId);
                    DragonCorePort.PostingRequest request = new DragonCorePort.PostingRequest(
                            idempotencyKey, ranked.playerUuid(), sink, ranked.amountMinor(), context, reason, attemptId);
                    CompletableFuture<DragonCorePort.PostingResponse> coreFuture;
                    try {
                        coreFuture = corePort.postSourceRewardAsync(request);
                    } catch (Throwable ex) {
                        coreFuture = CompletableFuture.failedFuture(ex);
                    }
                    if (coreFuture == null) {
                        coreFuture = CompletableFuture.failedFuture(new IllegalStateException("core returned null future"));
                    }
                    submitInvokedStamp(payoutId, attemptId);
                    // whenCompleteAsync propagates an exceptional core completion into its own future;
                    // handle() absorbs that into a normal completion after handleCallback has
                    // quarantined the payout, so callers observe the UNKNOWN snapshot, not a failure.
                    CompletableFuture<Void> handled = coreFuture
                            .whenCompleteAsync(
                                    (response, error) -> handleCallback(dispatch, response, error), qolAsyncVerifierExecutor)
                            .handle((handledValue, ignoredError) -> null);
                    return handled.thenCompose(ignoredAgain -> getPayout(payoutId));
                }, qolAsyncVerifierExecutor);
    }

    private void submitInvokedStamp(String payoutId, String attemptId) {
        try {
            db.submit(
                            conn -> {
                                try (PreparedStatement ps = conn.prepareStatement(
                                        "UPDATE dragon_payouts SET dispatch_invoked_ms = ?, updated_ms = ?"
                                                + " WHERE payout_id = ? AND status = 'DISPATCHING' AND dispatch_attempt_id = ?")) {
                                    long now = clock.millis();
                                    ps.setLong(1, now);
                                    ps.setLong(2, now);
                                    ps.setString(3, payoutId);
                                    ps.setString(4, attemptId);
                                    ps.executeUpdate();
                                }
                            })
                    .whenComplete(
                            (ignored, error) -> {
                                if (error != null) {
                                    logger.log(Level.WARNING, "dispatch_invoked_ms の補助更新に失敗しました", error);
                                }
                            });
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "dispatch_invoked_ms の補助更新の投入に失敗しました", ex);
        }
    }

    /** Runs on the QoL verifier executor (never on the Core writer thread). */
    private void handleCallback(
            DispatchContext dispatch, DragonCorePort.PostingResponse response, Throwable error) {
        try {
            if (error != null) {
                transitionUnknownBlocking(dispatch, null, "callback exception: " + describe(error));
                return;
            }
            if (response == null) {
                transitionUnknownBlocking(dispatch, null, "null core response");
                return;
            }
            if (isPreDispatchRejected(response)) {
                transitionPreRejectedBlocking(dispatch, response);
                return;
            }
            if (isCommittedOk(response)) {
                CoreSqliteVerifier.Basis basis = new CoreSqliteVerifier.Basis(
                        dispatch.idempotencyKey(),
                        dispatch.payloadHash(),
                        dispatch.context().deploymentId(),
                        dispatch.context().controlEpoch(),
                        dispatch.playerUuid(),
                        dispatch.amountMinor(),
                        response.operationId().orElse(null));
                CoreSqliteVerifier.PaidResult verified =
                        coreVerifier == null
                                ? new CoreSqliteVerifier.PaidResult(false, "", "core verifier unavailable")
                                : coreVerifier.verifyPaid(basis, true);
                if (verified.confirmed()) {
                    transitionPaidBlocking(dispatch, response, verified.evidenceHash());
                } else {
                    transitionUnknownBlocking(dispatch, response, "core verification failed: " + verified.detail());
                }
                return;
            }
            transitionUnknownBlocking(dispatch, response,
                    "unexpected response code=" + response.errorCode() + " status=" + response.status()
                            + " replay=" + response.replay() + " operationId=" + response.operationId());
        } catch (Throwable handlerFailure) {
            logger.log(Level.WARNING, "ドラゴン報酬コールバック処理に失敗しました (UNKNOWN 隔離を試みます)", handlerFailure);
            try {
                transitionUnknownBlocking(dispatch, null, "callback handler failure: " + describe(handlerFailure));
            } catch (Throwable ignored) {
                logger.log(Level.SEVERE, "UNKNOWN 隔離への遷移にも失敗しました payout=" + dispatch.payoutId(), ignored);
            }
        }
    }

    private static boolean isPreDispatchRejected(DragonCorePort.PostingResponse response) {
        return response.operationId().isEmpty()
                && response.status().isEmpty()
                && !response.replay()
                && ("QUEUE_FULL".equals(response.errorCode())
                        || "STALE_CONTROL_EPOCH".equals(response.errorCode())
                        || "INVALID_ARGUMENT".equals(response.errorCode()));
    }

    private static boolean isCommittedOk(DragonCorePort.PostingResponse response) {
        return "OK".equals(response.errorCode())
                && response.status().filter("COMMITTED"::equals).isPresent()
                && !response.replay()
                && response.operationId().isPresent();
    }

    private void transitionPaidBlocking(DispatchContext dispatch, DragonCorePort.PostingResponse response, String evidenceHash) {
        awaitDb(transitionPayout(
                dispatch, "PAID", "COMMITTED", response, response.operationId().orElse(null), evidenceHash, null));
    }

    private void transitionPreRejectedBlocking(DispatchContext dispatch, DragonCorePort.PostingResponse response) {
        awaitDb(transitionPayout(
                dispatch, "PRE_DISPATCH_REJECTED", "FAILED_ROLLED_BACK", response, null, null, "PRE_DISPATCH_REJECTED"));
    }

    private void transitionUnknownBlocking(
            DispatchContext dispatch, DragonCorePort.PostingResponse response, String note) {
        String coreOperationId = response == null ? null : response.operationId().orElse(null);
        awaitDb(transitionPayout(dispatch, "UNKNOWN_NEEDS_REVIEW", "REVIEW_REQUIRED", response, coreOperationId, null, note));
    }

    private CompletableFuture<Void> transitionPayout(
            DispatchContext dispatch, String payoutStatus, String opStatus,
            DragonCorePort.PostingResponse response, String coreOperationId, String evidenceHash, String note) {
        long now = clock.millis();
        return db.submit(
                conn -> {
                    if (!payoutMatches(conn, dispatch.payoutId(), "DISPATCHING", dispatch.attemptId())) {
                        return; // late/duplicate callback: CAS 0 is a no-op by contract
                    }
                    int updated;
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE dragon_payouts SET status = ?, core_operation_id = ?, initial_response_code = ?,"
                                    + " initial_response_status = ?, initial_response_replay = ?, verified_evidence_hash = ?, updated_ms = ?"
                                    + " WHERE payout_id = ? AND status = 'DISPATCHING' AND dispatch_attempt_id = ?")) {
                        ps.setString(1, payoutStatus);
                        ps.setString(2, coreOperationId);
                        ps.setString(3, response == null ? null : response.errorCode());
                        ps.setString(4, response == null ? null : response.status().orElse(null));
                        if (response == null) {
                            ps.setNull(5, java.sql.Types.INTEGER);
                        } else {
                            ps.setInt(5, response.replay() ? 1 : 0);
                        }
                        ps.setString(6, evidenceHash);
                        ps.setLong(7, now);
                        ps.setString(8, dispatch.payoutId());
                        ps.setString(9, dispatch.attemptId());
                        updated = ps.executeUpdate();
                    }
                    if (updated != 1) {
                        throw new IllegalStateException("dragon_payouts CAS failed: " + dispatch.payoutId());
                    }
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE qol_ops SET status = ?, note = ?, updated_ms = ? WHERE op_id = ? AND status = 'APPLYING'")) {
                        ps.setString(1, opStatus);
                        ps.setString(2, truncate(note, 500));
                        ps.setLong(3, now);
                        ps.setString(4, dispatch.qolOpId());
                        if (ps.executeUpdate() != 1) {
                            throw new IllegalStateException("qol_ops CAS failed: " + dispatch.qolOpId());
                        }
                    }
                });
    }

    // ---- manual resolution ----

    /**
     * One-time manual resolution of an {@code UNKNOWN_NEEDS_REVIEW} payout (§4.4 (2)). Proof is
     * re-verified against the real Core SQLite in one read transaction first; the child CAS
     * ({@code payout_id + qol_op_id + UNKNOWN_NEEDS_REVIEW + dispatch_attempt_id}), the parent CAS
     * ({@code REVIEW_REQUIRED}) and the audit row then commit in a single TX. Without proof nothing
     * is written and the payout stays quarantined.
     */
    public CompletableFuture<ResolveResult> resolvePayout(
            String qolOpId, String payoutId, String dispatchAttemptId, ResolveDecision decision,
            String resolverUuid, String note, long nowMs) {
        Objects.requireNonNull(decision, "decision");
        return getPayout(payoutId)
                .thenCompose(
                        snapshot -> {
                            if (snapshot == null) {
                                return CompletableFuture.completedFuture(
                                        new ResolveResult(false, "payout not found", ""));
                            }
                            if (!qolOpId.equals(snapshot.qolOpId())
                                    || !Objects.equals(dispatchAttemptId, snapshot.dispatchAttemptId())) {
                                return CompletableFuture.completedFuture(
                                        new ResolveResult(false, "qol_op_id / dispatch_attempt_id mismatch", ""));
                            }
                            if (!"UNKNOWN_NEEDS_REVIEW".equals(snapshot.status())) {
                                return CompletableFuture.completedFuture(
                                        new ResolveResult(false, "payout status is not UNKNOWN_NEEDS_REVIEW: " + snapshot.status(), ""));
                            }
                            if (snapshot.dispatchJvmPid() == null || snapshot.dispatchJvmStartMs() == null
                                    || snapshot.coreDeploymentId() == null || snapshot.coreControlEpoch() == null) {
                                return CompletableFuture.completedFuture(
                                        new ResolveResult(false, "dispatch binding is incomplete; cannot prove", ""));
                            }
                            CoreSqliteVerifier.Basis basis = new CoreSqliteVerifier.Basis(
                                    snapshot.idempotencyKey(),
                                    snapshot.payloadHash(),
                                    snapshot.coreDeploymentId(),
                                    snapshot.coreControlEpoch(),
                                    snapshot.playerUuid(),
                                    snapshot.amountMinor(),
                                    snapshot.coreOperationId());
                            // Core proof must never run on the SQL writer thread that completed
                            // getPayout: verify on the dedicated verifier executor (P2-3).
                            return CompletableFuture.supplyAsync(
                                            () -> provePayoutResolution(basis, decision, qolOpId, snapshot),
                                            qolAsyncVerifierExecutor)
                                    .thenCompose(
                                            proof -> {
                                                if (!proof.proven()) {
                                                    return CompletableFuture.completedFuture(
                                                            new ResolveResult(false, "proof rejected: " + proof.detail(), proof.evidenceHash()));
                                                }
                                                final String provenEvidence = proof.evidenceHash();
                                                final String provenDetail = proof.detail();
                                                return db.call(
                                            conn -> {
                                                if (!payoutMatches(conn, payoutId, "UNKNOWN_NEEDS_REVIEW", dispatchAttemptId)) {
                                                    return new ResolveResult(false, "payout CAS lost (not UNKNOWN_NEEDS_REVIEW anymore)", "");
                                                }
                                                try (PreparedStatement ps = conn.prepareStatement(
                                                        "SELECT status FROM qol_ops WHERE op_id = ?")) {
                                                    ps.setString(1, qolOpId);
                                                    try (ResultSet rs = ps.executeQuery()) {
                                                        if (!rs.next() || !"REVIEW_REQUIRED".equals(rs.getString(1))) {
                                                            return new ResolveResult(false, "qol_ops is not REVIEW_REQUIRED", "");
                                                        }
                                                    }
                                                }
                                                int payoutUpdated;
                                                try (PreparedStatement ps = conn.prepareStatement(
                                                        "UPDATE dragon_payouts SET status = 'RESOLVED_MANUAL',"
                                                                + " verified_evidence_hash = ?, updated_ms = ?"
                                                                + " WHERE payout_id = ? AND qol_op_id = ?"
                                                                + " AND status = 'UNKNOWN_NEEDS_REVIEW' AND dispatch_attempt_id = ?")) {
                                                    ps.setString(1, provenEvidence);
                                                    ps.setLong(2, nowMs);
                                                    ps.setString(3, payoutId);
                                                    ps.setString(4, qolOpId);
                                                    ps.setString(5, dispatchAttemptId);
                                                    payoutUpdated = ps.executeUpdate();
                                                }
                                                if (payoutUpdated != 1) {
                                                    throw new IllegalStateException("resolve payout CAS failed");
                                                }
                                                try (PreparedStatement ps = conn.prepareStatement(
                                                        "UPDATE qol_ops SET status = 'RESOLVED_MANUAL', updated_ms = ?"
                                                                + " WHERE op_id = ? AND status = 'REVIEW_REQUIRED'")) {
                                                    ps.setLong(1, nowMs);
                                                    ps.setString(2, qolOpId);
                                                    if (ps.executeUpdate() != 1) {
                                                        throw new IllegalStateException("resolve qol_ops CAS failed");
                                                    }
                                                }
                                                try (PreparedStatement ps = conn.prepareStatement(
                                                        "INSERT INTO qol_ops_audit(audit_id, op_id, resolver_uuid, decision,"
                                                                + " core_evidence_hash, note, before_evidence, live_evidence, resolved_ms)"
                                                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                                                    ps.setString(1, UUID.randomUUID().toString());
                                                    ps.setString(2, qolOpId);
                                                    ps.setString(3, resolverUuid == null ? "CONSOLE" : resolverUuid);
                                                    ps.setString(4, decision.name());
                                                    ps.setString(5, provenEvidence);
                                                    ps.setString(6, truncate(note, 500));
                                                    ps.setString(7, "payout=UNKNOWN_NEEDS_REVIEW;attempt=" + dispatchAttemptId);
                                                    ps.setString(8, truncate(provenDetail, 500));
                                                    ps.setLong(9, nowMs);
                                                    ps.executeUpdate();
                                                }
                                                return new ResolveResult(true, "resolved via " + decision.name(), provenEvidence);
                                            })
                                    .thenApply(result -> result);
                                            });
                        });
    }

    /** Core proof for manual resolution; only ever invoked on {@code qolAsyncVerifierExecutor}. */
    private PayoutProof provePayoutResolution(
            CoreSqliteVerifier.Basis basis, ResolveDecision decision, String qolOpId, PayoutSnapshot snapshot) {
        if (coreVerifier == null) {
            return new PayoutProof(false, "", "core verifier unavailable");
        }
        if (decision == ResolveDecision.CONFIRMED_PAID) {
            // After a deployment switch the dispatch deployment + legs still prove payment.
            CoreSqliteVerifier.PaidResult verified = coreVerifier.verifyPaid(basis, false);
            return new PayoutProof(verified.confirmed(), verified.evidenceHash(), verified.detail());
        }
        CoreSqliteVerifier.UnpaidVoidResult verified = coreVerifier.verifyUnpaidVoid(
                basis,
                qolOpId,
                new DragonCorePort.JvmIdentity(snapshot.dispatchJvmPid(), snapshot.dispatchJvmStartMs()),
                currentJvm.get());
        return new PayoutProof(verified.confirmed(), verified.evidenceHash(), verified.detail());
    }

    // ---- queries ----

    public CompletableFuture<EncounterSnapshot> getEncounter(String encounterId) {
        return db.call(conn -> selectEncounter(conn, encounterId));
    }

    public CompletableFuture<PayoutSnapshot> getPayout(String payoutId) {
        return db.call(conn -> selectPayout(conn, payoutId));
    }

    /** Payout child row by its parent {@code qol_ops} id (manual {@code /qol ops resolve} lookup). */
    public CompletableFuture<PayoutSnapshot> getPayoutByOpId(String qolOpId) {
        return db.call(
                conn -> {
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT payout_id FROM dragon_payouts WHERE qol_op_id = ? ORDER BY created_ms ASC LIMIT 1")) {
                        ps.setString(1, qolOpId);
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? selectPayout(conn, rs.getString(1)) : null;
                        }
                    }
                });
    }

    /**
     * Read-only latest-payout snapshot for {@code /qol dragon status} (Wave 3B): latest row by
     * {@code created_ms} DESC ({@code updated_ms}/{@code qol_op_id} DESC as deterministic
     * tie-breaks), the {@code UNKNOWN_NEEDS_REVIEW} total, and every non-terminal payout
     * ({@code DISPATCHING} / {@code UNKNOWN_NEEDS_REVIEW}) in creation order. No payout yields
     * {@code latestOpId=null} / {@code status="NONE"} / {@code 0} / empty pending list.
     */
    public CompletableFuture<DragonStatusSnapshot> getDragonStatus() {
        return db.call(
                conn -> {
                    String latestOpId = null;
                    String status = "NONE";
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT qol_op_id, status FROM dragon_payouts"
                                    + " ORDER BY created_ms DESC, updated_ms DESC, qol_op_id DESC LIMIT 1");
                            ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            latestOpId = rs.getString(1);
                            String latestStatus = rs.getString(2);
                            status = latestStatus == null || latestStatus.isBlank() ? "NONE" : latestStatus;
                        }
                    }
                    int unknownCount = 0;
                    try (PreparedStatement ps = conn.prepareStatement(
                                    "SELECT COUNT(*) FROM dragon_payouts WHERE status = 'UNKNOWN_NEEDS_REVIEW'");
                            ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) {
                            unknownCount = rs.getInt(1);
                        }
                    }
                    List<PendingPayoutOp> pending = new ArrayList<>();
                    try (PreparedStatement ps = conn.prepareStatement(
                                    "SELECT qol_op_id, status, player_uuid FROM dragon_payouts"
                                            + " WHERE status IN ('DISPATCHING', 'UNKNOWN_NEEDS_REVIEW')"
                                            + " ORDER BY created_ms ASC, qol_op_id ASC");
                            ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            pending.add(new PendingPayoutOp(rs.getString(1), rs.getString(2), rs.getString(3)));
                        }
                    }
                    return new DragonStatusSnapshot(latestOpId, status, unknownCount, pending);
                });
    }

    public CompletableFuture<List<PayoutSnapshot>> listPayouts(String encounterId) {
        return db.call(
                conn -> {
                    List<PayoutSnapshot> payouts = new ArrayList<>();
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT payout_id FROM dragon_payouts WHERE encounter_id = ? ORDER BY rank ASC")) {
                        ps.setString(1, encounterId);
                        List<String> ids = new ArrayList<>();
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                ids.add(rs.getString(1));
                            }
                        }
                        for (String id : ids) {
                            PayoutSnapshot snapshot = selectPayout(conn, id);
                            if (snapshot != null) {
                                payouts.add(snapshot);
                            }
                        }
                    }
                    return List.copyOf(payouts);
                });
    }

    // ---- SQL helpers ----

    private static EncounterSnapshot selectEncounter(Connection conn, String encounterId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM dragon_encounters WHERE encounter_id = ?")) {
            ps.setString(1, encounterId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new EncounterSnapshot(
                        rs.getString("encounter_id"),
                        UUID.fromString(rs.getString("dragon_uuid")),
                        UUID.fromString(rs.getString("world_uuid")),
                        rs.getLong("boot_gen"),
                        rs.getInt("origin_verified"),
                        rs.getDouble("initial_hp"),
                        rs.getDouble("final_hp"),
                        rs.getDouble("total_healing"),
                        rs.getDouble("gross_hp_drop"),
                        rs.getDouble("attributed_player_damage_total"),
                        rs.getDouble("unknown_non_player_damage_total"),
                        rs.getDouble("unexplained_hp_drop"),
                        rs.getInt("attributed_crystal_count"),
                        rs.getInt("unknown_crystal_count"),
                        rs.getInt("final_hit_seq"),
                        rs.getInt("tracking_gap"),
                        rs.getString("status"),
                        rs.getString("top5_json"),
                        rs.getLong("started_ms"),
                        rs.getLong("updated_ms"));
            }
        }
    }

    private static PayoutSnapshot selectPayout(Connection conn, String payoutId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM dragon_payouts WHERE payout_id = ?")) {
            ps.setString(1, payoutId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                Boolean replay = rs.getObject("initial_response_replay") == null ? null : rs.getInt("initial_response_replay") == 1;
                return new PayoutSnapshot(
                        rs.getString("payout_id"),
                        rs.getString("qol_op_id"),
                        rs.getString("encounter_id"),
                        rs.getInt("rank"),
                        UUID.fromString(rs.getString("player_uuid")),
                        rs.getString("currency_id"),
                        rs.getString("sink_account_id"),
                        rs.getLong("amount_minor"),
                        rs.getString("idempotency_key"),
                        rs.getString("reason"),
                        rs.getString("payload_hash"),
                        rs.getString("dispatch_attempt_id"),
                        rs.getObject("dispatch_jvm_pid") == null ? null : rs.getLong("dispatch_jvm_pid"),
                        rs.getObject("dispatch_jvm_start_ms") == null ? null : rs.getLong("dispatch_jvm_start_ms"),
                        rs.getObject("dispatch_invoked_ms") == null ? null : rs.getLong("dispatch_invoked_ms"),
                        rs.getString("core_deployment_id"),
                        rs.getObject("core_control_epoch") == null ? null : rs.getLong("core_control_epoch"),
                        rs.getString("core_operation_id"),
                        rs.getString("initial_response_code"),
                        rs.getString("initial_response_status"),
                        replay,
                        rs.getString("status"),
                        rs.getString("verified_evidence_hash"),
                        rs.getLong("created_ms"),
                        rs.getLong("updated_ms"));
            }
        }
    }

    private static boolean payoutMatches(Connection conn, String payoutId, String expectedStatus, String attemptId)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT status, dispatch_attempt_id FROM dragon_payouts WHERE payout_id = ?")) {
            ps.setString(1, payoutId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next()
                        && expectedStatus.equals(rs.getString(1))
                        && Objects.equals(attemptId, rs.getString(2));
            }
        }
    }

    private static long countRows(Connection conn, String sql, String param) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        }
    }

    private void insertOp(
            Connection conn, String opId, String opType, String actorUuid, String ownerUuid, String targetKey,
            String worldFolderRelpath, Integer worldMinY, Integer worldMaxY,
            String playerDatState, String worldEntityState, String status, String note, long bootGen, long nowMs)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO qol_ops(op_id, op_type, actor_uuid, owner_uuid, session_id, target_key, world_folder_relpath,"
                        + " world_min_y, world_max_y, coord_op_gen, op_gen, boot_gen, player_dat_state, world_entity_state,"
                        + " status, note, created_ms, updated_ms) VALUES (?, ?, ?, ?, NULL, ?, ?, ?, ?, 1, 1, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, opId);
            ps.setString(2, opType);
            ps.setString(3, actorUuid);
            ps.setString(4, ownerUuid);
            ps.setString(5, targetKey);
            ps.setString(6, worldFolderRelpath);
            if (worldMinY == null) {
                ps.setNull(7, java.sql.Types.INTEGER);
            } else {
                ps.setInt(7, worldMinY);
            }
            if (worldMaxY == null) {
                ps.setNull(8, java.sql.Types.INTEGER);
            } else {
                ps.setInt(8, worldMaxY);
            }
            ps.setLong(9, bootGen);
            ps.setString(10, playerDatState);
            ps.setString(11, worldEntityState);
            ps.setString(12, status);
            ps.setString(13, note);
            ps.setLong(14, nowMs);
            ps.setLong(15, nowMs);
            ps.executeUpdate();
        }
    }

    private static String top5Json(List<DragonPayoutPlanner.Participant> participants) {
        StringBuilder json = new StringBuilder("[");
        List<DragonPayoutPlanner.Participant> top5 = DragonPayoutPlanner.top5(participants);
        for (int i = 0; i < top5.size(); i++) {
            DragonPayoutPlanner.Participant participant = top5.get(i);
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"player_uuid\":\"").append(participant.playerUuid())
                    .append("\",\"damage\":").append(String.format(Locale.ROOT, "%.4f", participant.damage()))
                    .append(",\"crystals\":").append(participant.crystals()).append('}');
        }
        return json.append(']').toString();
    }

    private static void awaitDb(CompletableFuture<?> future) {
        try {
            future.get(10, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while awaiting qol.db transition", interrupted);
        } catch (Exception ex) {
            throw new IllegalStateException("qol.db transition failed", ex);
        }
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
