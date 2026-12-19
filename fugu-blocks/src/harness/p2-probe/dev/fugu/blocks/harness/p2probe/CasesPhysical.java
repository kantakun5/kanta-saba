package dev.fugu.blocks.harness.p2probe;

import dev.fugu.blocks.anchor.AnchorPublishGate;
import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.anchor.ExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.NoOpClosureProof;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.db.PlayerLineageStore;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.order.BlockLogicalDeleteService;
import dev.fugu.blocks.world.BreakBoundaryTransitions;
import dev.fugu.blocks.world.ConfirmedWorldInventory;
import dev.fugu.blocks.world.PhysicalBlockAuthority;
import dev.fugu.blocks.world.PhysicalEvidence;
import dev.fugu.blocks.world.PlayerPhysicalEvidence;
import dev.fugu.blocks.world.PulsePhysicalEvidence;
import dev.fugu.blocks.world.WorldCell;
import dev.fugu.blocks.harness.p2probe.ProbeSupport.Checks;
import dev.fugu.blocks.harness.p2probe.ProbeSupport.Live;
import dev.fugu.blocks.harness.p2probe.ProbeSupport.WorldInfo;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * P2-06 / P2-07 / P2-07B / P2-09: live PhysicalBlockAuthority, failure-class
 * and break-boundary cases (plan section 3 rows 5-7 and 9). Evidence objects
 * follow the unit-test fixture discipline (synthetic three-point .mca proofs
 * minted from all-matched observed proofs).
 */
final class CasesPhysical {

    private CasesPhysical() {}

    // --------------------------------------------------------------- helpers

    private static String fenceState(Live ctx, String fenceId) throws Exception {
        return ProbeSupport.qString(ctx,
                "SELECT fence_state FROM operation_fences WHERE fence_id = ?", fenceId);
    }

    private static String intentState(Live ctx, String intentId) throws Exception {
        return ProbeSupport.qString(ctx,
                "SELECT intent_state FROM placed_block_intents WHERE intent_id = ?", intentId);
    }

    private static Optional<PlayerLineageStore.GenerationRow> generation(Live ctx, String actor)
            throws Exception {
        synchronized (ctx.database) {
            return PlayerLineageStore.findGeneration(ctx.database.connection(), actor);
        }
    }

    private static Map<String, Object> generationObs(Live ctx, String actor) throws Exception {
        var gen = generation(ctx, actor);
        if (gen.isEmpty()) {
            return ProbeSupport.obs("generationPresent", Boolean.FALSE);
        }
        var row = gen.get();
        return ProbeSupport.obs("generationPresent", Boolean.TRUE,
                "nextAllocGen", Long.valueOf(row.nextAllocGen()),
                "minCommittedGen", Long.valueOf(row.minCommittedGen()),
                "lastOpKind", row.lastOpKind(),
                "lastCommittedRefId", row.lastCommittedRefId());
    }

    private static Map<String, Object> merge(Map<String, Object> a, Map<String, Object> b) {
        Map<String, Object> merged = ProbeSupport.obs();
        merged.putAll(a);
        merged.putAll(b);
        return merged;
    }

    private static String dropStatus(Live ctx, String placementId) throws Exception {
        return ProbeSupport.qString(ctx,
                "SELECT status FROM drop_ledger WHERE placement_id = ?", placementId);
    }

    private static String fireStatus(Live ctx, String placementId) throws Exception {
        return ProbeSupport.qString(ctx,
                "SELECT fire_status FROM break_script_audit WHERE placement_id = ?", placementId);
    }

    // -------------------------------------------------------------- P2-06

    static void p2_06Physical(Live ctx, Checks checks) {
        String actor = ProbeSupport.probeActor(6);
        String defId = "defp206";
        WorldInfo world;
        try {
            world = ctx.world();
            ProbeSupport.ensureTextureAndDef(ctx, defId, actor);
            long defRevision = ProbeSupport.qLong(ctx,
                    "SELECT revision FROM block_defs WHERE block_def_id = ?", defId);
            long lifecycleActive = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM block_defs WHERE block_def_id = ?"
                            + " AND lifecycle_state = 'ACTIVE'", defId);
            checks.add("fixture_def_ensured", defRevision == 1L && lifecycleActive == 1L,
                    ProbeSupport.obs("defId", defId, "revision", Long.valueOf(defRevision),
                            "activeRows", Long.valueOf(lifecycleActive),
                            "worldUuid", world.uuid(), "worldKey", world.key()));
        } catch (Throwable ex) {
            checks.failWithException("fixture_def_ensured", "ensure def", ex);
            return;
        }

        // Pre-confirmed unrelated cell (non-subtraction sentinel).
        String digestBeforeAny = null;
        try {
            var other = ConfirmedWorldInventory.ConfirmedCell.of(
                    new WorldCell(world.uuid(), 40, 64, 40), "pl-p2-other", 1L, defId, 1L);
            ctx.confirmedInventory.applyCommittedDelta(Set.of(other), Set.of());
            digestBeforeAny = ctx.confirmedInventory.worldIndependentDigest();
            checks.add("preconfirmed_other_cell", ctx.confirmedInventory.contains(other),
                    ProbeSupport.obs("inventorySize",
                            Long.valueOf(ctx.confirmedInventory.size()),
                            "worldDigest", digestBeforeAny));
        } catch (Throwable ex) {
            checks.failWithException("preconfirmed_other_cell", "apply other delta", ex);
            return;
        }

        // Contract I place.
        WorldCell cellA = new WorldCell(world.uuid(), 3, 64, 3);
        String intentA = "p2o6-place1";
        long reservedGenA = -1L;
        boolean priorGenerationExisted;
        try {
            priorGenerationExisted = generation(ctx, actor).isPresent();
            var reservation = ctx.physicalAuthority.beginPlace(
                    new PhysicalBlockAuthority.PlaceRequest(intentA, "phys:" + intentA, actor,
                            "nonce-" + intentA, cellA, world.key(), defId, "expected-v1", "{}",
                            ProbeSupport.SHA_D, "fence-" + intentA, ProbeSupport.nowSec(),
                            ProbeSupport.nowMs()));
            reservedGenA = reservation.reservedGen();
            final long reservedGenFinal = reservedGenA;
            long cellReservations = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = ?", intentA);
            boolean genOk = priorGenerationExisted
                    ? generation(ctx, actor).map(g -> g.nextAllocGen() == reservedGenFinal + 1L)
                            .orElse(false)
                    : generation(ctx, actor).map(g -> g.nextAllocGen() == 2L
                            && g.minCommittedGen() == 0L).orElse(false);
            checks.add("place_begin_non_subtracting_first_tx",
                    "RESERVED".equals(intentState(ctx, intentA)) && cellReservations == 1L
                            && "ACTIVE".equals(fenceState(ctx, "fence-" + intentA))
                            && ctx.confirmedInventory.size() == 1
                            && Objects.equals(digestBeforeAny,
                                    ctx.confirmedInventory.worldIndependentDigest()) && genOk,
                    merge(ProbeSupport.obs("intentId", intentA, "reservedGen",
                                    Long.valueOf(reservedGenA),
                                    "priorGenerationExisted", Boolean.valueOf(priorGenerationExisted),
                                    "cellReservations", Long.valueOf(cellReservations),
                                    "fenceState", fenceState(ctx, "fence-" + intentA),
                                    "intentState", intentState(ctx, intentA),
                                    "inventorySize",
                                    Long.valueOf(ctx.confirmedInventory.size()),
                                    "worldDigest", ctx.confirmedInventory.worldIndependentDigest()),
                            generationObs(ctx, actor)));
            ctx.physicalAuthority.markPlaceWorldObservedSubmitted(intentA, actor, reservedGenA,
                    ProbeSupport.nowMs());
            String reservationState = ProbeSupport.qString(ctx,
                    "SELECT reservation_state FROM player_asset_gen_reservations"
                            + " WHERE actor_uuid = ? AND reserved_gen = ?", actor,
                    Long.valueOf(reservedGenA));
            checks.add("place_world_observed_submitted_together",
                    "WORLD_OBSERVED".equals(intentState(ctx, intentA))
                            && "SUBMITTED".equals(reservationState),
                    ProbeSupport.obs("intentState", intentState(ctx, intentA),
                            "reservationState", reservationState));
        } catch (Throwable ex) {
            checks.failWithException("place_begin_non_subtracting_first_tx", "beginPlace A", ex);
            return;
        }

        String digestAfterA = null;
        try {
            var placed = new PhysicalBlockAuthority.PlacedBlockData("pl-p2o6-1", world.key(),
                    defId, 1L, "minecraft:stone", "minecraft:stone", 0, actor);
            var result = ctx.physicalAuthority.commitPlaceCommitted(intentA, placed,
                    ProbeSupport.placeEvidence(cellA, intentA, actor,
                            PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                            ProbeSupport.eventTiming(), 7L),
                    ProbeSupport.SHA_D, ProbeSupport.nowMs());
            long placedRows = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-p2o6-1'");
            long cellReservations = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = ?", intentA);
            String reservationState = ProbeSupport.qString(ctx,
                    "SELECT reservation_state FROM player_asset_gen_reservations"
                            + " WHERE actor_uuid = ? AND reserved_gen = ?", actor,
                    Long.valueOf(reservedGenA));
            digestAfterA = ctx.confirmedInventory.worldIndependentDigest();
            checks.add("place_commit_contractI",
                    result.branch() == PhysicalBlockAuthority.Branch.COMMITTED
                            && placedRows == 1L && "COMMITTED".equals(intentState(ctx, intentA))
                            && "COMMITTED".equals(reservationState) && cellReservations == 0L
                            && "COMMITTED_AWAITING_ANCHOR".equals(fenceState(ctx, "fence-" + intentA))
                            && ctx.confirmedInventory.containsCell(cellA)
                            && ctx.confirmedInventory.size() == 2,
                    merge(ProbeSupport.obs("branch", result.branch(), "detail", result.detail(),
                                    "placedRows", Long.valueOf(placedRows),
                                    "intentState", intentState(ctx, intentA),
                                    "reservationState", reservationState,
                                    "cellReservations", Long.valueOf(cellReservations),
                                    "fenceState", fenceState(ctx, "fence-" + intentA),
                                    "inventoryContainsCell",
                                    Boolean.valueOf(ctx.confirmedInventory.containsCell(cellA)),
                                    "inventorySize",
                                    Long.valueOf(ctx.confirmedInventory.size()),
                                    "worldDigest", digestAfterA),
                            generationObs(ctx, actor)));
        } catch (Throwable ex) {
            checks.failWithException("place_commit_contractI", "commitPlace A", ex);
            return;
        }

        // Contract II aborts (withdrawal timing, then event timing).
        abortPlaceStage(ctx, checks, actor, defId, world, new WorldCell(world.uuid(), 5, 64, 5),
                "p2o6-abort1", "1", digestAfterA, true);
        abortPlaceStage(ctx, checks, actor, defId, world, new WorldCell(world.uuid(), 6, 64, 6),
                "p2o6-abort2", "2", digestAfterA, false);

        // Contract mismatch is rejected before any write, then cleaned up by a correct abort.
        try {
            WorldCell cellC = new WorldCell(world.uuid(), 7, 64, 7);
            String intentC = "p2o6-mismatch";
            var reservation = ctx.physicalAuthority.beginPlace(
                    new PhysicalBlockAuthority.PlaceRequest(intentC, "phys:" + intentC, actor,
                            "nonce-" + intentC, cellC, world.key(), defId, "expected-v1", "{}",
                            ProbeSupport.SHA_D, "fence-" + intentC, ProbeSupport.nowSec(),
                            ProbeSupport.nowMs()));
            var placed = new PhysicalBlockAuthority.PlacedBlockData("pl-p2o6-mismatch",
                    world.key(), defId, 1L, "minecraft:stone", "minecraft:stone", 0, actor);
            Throwable commitFailure = null;
            try {
                ctx.physicalAuthority.commitPlaceCommitted(intentC, placed,
                        ProbeSupport.placeEvidence(cellC, intentC, actor,
                                PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE,
                                ProbeSupport.withdrawalTiming(), 0L),
                        ProbeSupport.SHA_D, ProbeSupport.nowMs());
            } catch (Throwable ex) {
                commitFailure = ex;
            }
            Throwable abortFailure = null;
            try {
                ctx.physicalAuthority.abortPlace(intentC,
                        ProbeSupport.placeEvidence(cellC, intentC, actor,
                                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                                ProbeSupport.eventTiming(), 7L),
                                ProbeSupport.nowMs());
            } catch (Throwable ex) {
                abortFailure = ex;
            }
            String reservationState = ProbeSupport.qString(ctx,
                    "SELECT reservation_state FROM player_asset_gen_reservations"
                            + " WHERE actor_uuid = ? AND reserved_gen = ?", actor,
                    Long.valueOf(reservation.reservedGen()));
            long placedRows = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-p2o6-mismatch'");
            checks.add("contract_mismatch_rejected_no_write",
                    commitFailure instanceof IllegalArgumentException
                            && abortFailure instanceof IllegalArgumentException
                            && "RESERVED".equals(intentState(ctx, intentC))
                            && "RESERVED".equals(reservationState)
                            && "ACTIVE".equals(fenceState(ctx, "fence-" + intentC))
                            && placedRows == 0L,
                    ProbeSupport.obs("intentId", intentC,
                            "commitException", ProbeSupport.err(commitFailure),
                            "abortException", ProbeSupport.err(abortFailure),
                            "intentState", intentState(ctx, intentC),
                            "reservationState", reservationState,
                            "fenceState", fenceState(ctx, "fence-" + intentC),
                            "placedRows", Long.valueOf(placedRows)));
            ctx.physicalAuthority.abortPlace(intentC,
                    ProbeSupport.placeEvidence(cellC, intentC, actor,
                            PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE,
                            ProbeSupport.withdrawalTiming(), 0L),
                            ProbeSupport.nowMs());
            checks.add("contract_mismatch_cleaned_by_correct_abort",
                    "ABORTED".equals(intentState(ctx, intentC)),
                    ProbeSupport.obs("intentState", intentState(ctx, intentC)));
        } catch (Throwable ex) {
            checks.failWithException("contract_mismatch_rejected_no_write", "mismatch stage", ex);
        }

        // Pulse lifecycle on its own placed cell.
        pulseStage(ctx, checks, actor, defId, world);

        // Logical delete: durable deleted_* columns + TOMBSTONE_PENDING flip.
        try {
            long revision = ProbeSupport.qLong(ctx,
                    "SELECT revision FROM block_defs WHERE block_def_id = ?", defId);
            String creator = ProbeSupport.qString(ctx,
                    "SELECT creator_uuid FROM block_defs WHERE block_def_id = ?", defId);
            String boundary = "del:" + defId + ":" + revision + ":a1";
            var service = new BlockLogicalDeleteService();
            BlockLogicalDeleteService.DeleteResult result = ctx.database.inImmediateTransaction(
                    conn -> service.delete(conn, new BlockLogicalDeleteService.DeleteCommand(
                            defId, "p2o6-del-op", boundary, "p2-fence-del06",
                            BlockLogicalDeleteService.ActorKind.CREATOR, creator,
                            Long.valueOf(revision), 0L, ProbeSupport.nowSec(), false)));
            String lifecycle = ProbeSupport.qString(ctx,
                    "SELECT lifecycle_state FROM block_defs WHERE block_def_id = ?", defId);
            String deletedKind = ProbeSupport.qString(ctx,
                    "SELECT deleted_actor_kind FROM block_defs WHERE block_def_id = ?", defId);
            String deletedBoundary = ProbeSupport.qString(ctx,
                    "SELECT deleted_boundary_id FROM block_defs WHERE block_def_id = ?", defId);
            long pending = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_blocks WHERE block_def_id = ?"
                            + " AND cell_state = 'TOMBSTONE_PENDING'", defId);
            var check = result.check();
            checks.add("logical_delete_durable_tombstone_pending",
                    result.deleted() && check.allowed()
                            && "DELETED_TOMBSTONE".equals(lifecycle)
                            && "CREATOR".equals(deletedKind) && boundary.equals(deletedBoundary)
                            && pending == result.tombstonePendingCount() && pending >= 1L,
                    ProbeSupport.obs("defId", defId, "boundaryId", boundary,
                            "deleted", Boolean.valueOf(result.deleted()),
                            "revisionBefore", Long.valueOf(revision),
                            "revisionAfter", Long.valueOf(result.revisionAfter()),
                            "lifecycleState", lifecycle, "deletedActorKind", deletedKind,
                            "deletedBoundaryId", deletedBoundary,
                            "tombstonePendingCount", Long.valueOf(result.tombstonePendingCount()),
                            "pendingRowsInDb", Long.valueOf(pending),
                            "condition1", Boolean.valueOf(check.condition1NoNonterminalOrders()),
                            "condition2", Boolean.valueOf(check.condition2NoUnfinishedIntentsOrCells()),
                            "condition3", Boolean.valueOf(check.condition3NoPulses()),
                            "condition4", Boolean.valueOf(check.condition4NoNonterminalDrops()),
                            "condition5", Boolean.valueOf(check.condition5NoUnresolvedBreakScripts()),
                            "condition6", Boolean.valueOf(check.condition6FenceExclusivityAndRevision()),
                            "fenceState", fenceState(ctx, "p2-fence-del06")));
        } catch (Throwable ex) {
            checks.failWithException("logical_delete_durable_tombstone_pending",
                    "logical delete", ex);
        }
    }

    private static void abortPlaceStage(Live ctx, Checks checks, String actor, String defId,
            WorldInfo world, WorldCell cell, String intentId, String suffix, String digestBefore,
            boolean withdrawal) {
        String checkId = "place_abort_contractII_" + suffix;
        try {
            var reservation = ctx.physicalAuthority.beginPlace(
                    new PhysicalBlockAuthority.PlaceRequest(intentId, "phys:" + intentId, actor,
                            "nonce-" + intentId, cell, world.key(), defId, "expected-v1", "{}",
                            ProbeSupport.SHA_D, "fence-" + intentId, ProbeSupport.nowSec(),
                            ProbeSupport.nowMs()));
            long minBefore = generation(ctx, actor).map(g -> g.minCommittedGen()).orElse(-1L);
            PlayerPhysicalEvidence evidence = withdrawal
                    ? ProbeSupport.placeEvidence(cell, intentId, actor,
                            PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE,
                            ProbeSupport.withdrawalTiming(), 0L)
                    : ProbeSupport.placeEvidence(cell, intentId, actor,
                            PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE,
                            ProbeSupport.eventTiming(), 0L);
            var result = ctx.physicalAuthority.abortPlace(intentId, evidence,
                    ProbeSupport.nowMs());
            long minAfter = generation(ctx, actor).map(g -> g.minCommittedGen()).orElse(-1L);
            long nextAfter = generation(ctx, actor).map(g -> g.nextAllocGen()).orElse(-1L);
            String reservationState = ProbeSupport.qString(ctx,
                    "SELECT reservation_state FROM player_asset_gen_reservations"
                            + " WHERE actor_uuid = ? AND reserved_gen = ?", actor,
                    Long.valueOf(reservation.reservedGen()));
            long placedRows = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_blocks WHERE world_uuid = ? AND x = ? AND y = ?"
                            + " AND z = ?", cell.worldUuid(), Long.valueOf(cell.x()),
                    Long.valueOf(cell.y()), Long.valueOf(cell.z()));
            long cellReservations = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = ?", intentId);
            checks.add(checkId,
                    result.branch() == PhysicalBlockAuthority.Branch.ABORTED
                            && "ABORTED".equals(intentState(ctx, intentId))
                            && "NO_EFFECT".equals(reservationState)
                            && minAfter == minBefore && placedRows == 0L && cellReservations == 0L
                            && "COMMITTED_AWAITING_ANCHOR".equals(fenceState(ctx, "fence-" + intentId))
                            && Objects.equals(digestBefore,
                                    ctx.confirmedInventory.worldIndependentDigest()),
                    merge(ProbeSupport.obs("intentId", intentId, "reservedGen",
                                    Long.valueOf(reservation.reservedGen()),
                                    "branch", result.branch(), "detail", result.detail(),
                                    "intentState", intentState(ctx, intentId),
                                    "reservationState", reservationState,
                                    "minCommittedGenBefore", Long.valueOf(minBefore),
                                    "minCommittedGenAfter", Long.valueOf(minAfter),
                                    "nextAllocGenAfter", Long.valueOf(nextAfter),
                                    "placedRowsAtCell", Long.valueOf(placedRows),
                                    "cellReservations", Long.valueOf(cellReservations),
                                    "fenceState", fenceState(ctx, "fence-" + intentId),
                                    "timingKind", withdrawal ? "NO_EVENT_WITHDRAWAL" : "EVENT_FLOW",
                                    "worldDigest", ctx.confirmedInventory.worldIndependentDigest()),
                            generationObs(ctx, actor)));
        } catch (Throwable ex) {
            checks.failWithException(checkId, "abortPlace " + intentId, ex);
        }
    }

    private static void pulseStage(Live ctx, Checks checks, String actor, String defId,
            WorldInfo world) {
        WorldCell cell = new WorldCell(world.uuid(), 8, 64, 8);
        String pulseId = "p2pulse06";
        String placementId = "pl-p2o6-pulse";
        try {
            ProbeSupport.placeCellFully(ctx, actor, defId, cell, "p2o6-place-pulse", placementId,
                    world.key(), true);
            checks.add("pulse_subject_placed",
                    ctx.physicalAuthority.findPlacedCell(cell).isPresent(),
                    ProbeSupport.obs("cell", cell.coordKey(), "placementId", placementId));
        } catch (Throwable ex) {
            checks.failWithException("pulse_subject_placed", "place pulse subject", ex);
            return;
        }
        try {
            long nowMs = ProbeSupport.nowMs();
            ctx.physicalAuthority.beginPulseStart(new PhysicalBlockAuthority.PulseStartRequest(
                    "p2o6-pulse-s", "pls-s:" + pulseId + ":1:a1", cell, placementId, 1L, defId,
                    "minecraft:stone", "minecraft:stone", "minecraft:redstone_block", pulseId,
                    "fence-p2o6-pulse-s", "{}", "expected-v1", "{}", "epoch-1", 200L,
                    nowMs + 60_000L, ProbeSupport.nowSec(), nowMs));
            String pulseState = ProbeSupport.qString(ctx,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
            checks.add("pulse_start_begin_prepared_closure",
                    ctx.physicalAuthority.isCellClosedByPulse(cell)
                            && "PREPARED".equals(pulseState)
                            && ctx.confirmedInventory.containsCell(cell),
                    ProbeSupport.obs("pulseId", pulseId, "pulseState", pulseState,
                            "cellClosedByPulse",
                            Boolean.valueOf(ctx.physicalAuthority.isCellClosedByPulse(cell)),
                            "inventoryContainsCell",
                            Boolean.valueOf(ctx.confirmedInventory.containsCell(cell))));
            var started = ctx.physicalAuthority.commitPulseStart("p2o6-pulse-s",
                    ProbeSupport.pulseEvidence(PulsePhysicalEvidence.Phase.START_LIVE, pulseId, 1L,
                            placementId, defId, cell, false, 0L),
                    ProbeSupport.nowMs());
            pulseState = ProbeSupport.qString(ctx,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
            checks.add("pulse_start_live_closure_never_released",
                    started.branch() == PhysicalBlockAuthority.Branch.COMMITTED
                            && started.detail().contains("NOT released")
                            && "POWERED".equals(pulseState)
                            && ctx.physicalAuthority.isCellClosedByPulse(cell)
                            && "COMMITTED_AWAITING_ANCHOR".equals(
                                    fenceState(ctx, "fence-p2o6-pulse-s")),
                    ProbeSupport.obs("branch", started.branch(), "detail", started.detail(),
                            "pulseState", pulseState, "cellClosedByPulse",
                            Boolean.valueOf(ctx.physicalAuthority.isCellClosedByPulse(cell)),
                            "fenceState", fenceState(ctx, "fence-p2o6-pulse-s")));
            ctx.physicalAuthority.releaseFenceAfterAnchorProved("fence-p2o6-pulse-s");
        } catch (Throwable ex) {
            checks.failWithException("pulse_start_live_closure_never_released",
                    "pulse start", ex);
            return;
        }

        long extendExpireMs = ProbeSupport.nowMs() + 120_000L;
        try {
            ctx.physicalAuthority.beginPulseExtend(new PhysicalBlockAuthority.PulseExtendRequest(
                    pulseId, 1L, "p2o6-pulse-e", "pls-e:" + pulseId + ":2:a1", cell,
                    "fence-p2o6-pulse-e", "{}", "expected-v1", 300L, extendExpireMs,
                    ProbeSupport.nowSec(), ProbeSupport.nowMs()));
            String pulseState = ProbeSupport.qString(ctx,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
            long pulseGen = ProbeSupport.qLong(ctx,
                    "SELECT pulse_gen FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
            long expiresTick = ProbeSupport.qLong(ctx,
                    "SELECT expires_tick FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
            Long pendingTick = ProbeSupport.qLongObj(ctx,
                    "SELECT pending_expires_tick FROM active_redstone_pulses WHERE pulse_id = ?",
                    pulseId);
            Long pendingExpire = ProbeSupport.qLongObj(ctx,
                    "SELECT pending_expire_epoch_ms FROM active_redstone_pulses WHERE pulse_id = ?",
                    pulseId);
            String boundaryId = ProbeSupport.qString(ctx,
                    "SELECT active_boundary_id FROM active_redstone_pulses WHERE pulse_id = ?",
                    pulseId);
            checks.add("pulse_extend_begin_pending_only",
                    "EXTENDING".equals(pulseState) && pulseGen == 1L && expiresTick == 200L
                            && Objects.equals(pendingTick, Long.valueOf(300L))
                            && Objects.equals(pendingExpire, Long.valueOf(extendExpireMs))
                            && ("pls-e:" + pulseId + ":2:a1").equals(boundaryId),
                    ProbeSupport.obs("pulseState", pulseState, "pulseGen", Long.valueOf(pulseGen),
                            "expiresTick", Long.valueOf(expiresTick),
                            "pendingExpiresTick", pendingTick,
                            "pendingExpireEpochMs", pendingExpire,
                            "activeBoundaryId", boundaryId));
        } catch (Throwable ex) {
            checks.failWithException("pulse_extend_begin_pending_only", "beginPulseExtend", ex);
            return;
        }

        try {
            Throwable reExtendFailure = null;
            try {
                ctx.physicalAuthority.beginPulseExtend(new PhysicalBlockAuthority.PulseExtendRequest(
                        pulseId, 1L, "p2o6-pulse-e2", "pls-e:" + pulseId + ":2:a2", cell,
                        "fence-p2o6-pulse-e2", "{}", "expected-v1", 400L, extendExpireMs + 1_000L,
                        ProbeSupport.nowSec(), ProbeSupport.nowMs()));
            } catch (Throwable ex) {
                reExtendFailure = ex;
            }
            Throwable restoreEarlyFailure = null;
            try {
                ctx.physicalAuthority.beginPulseRestore(new PhysicalBlockAuthority.PulseRestoreRequest(
                        pulseId, 1L, "p2o6-pulse-r0", "pls-r:" + pulseId + ":1:a0", cell,
                        "fence-p2o6-pulse-r0", "{}", "expected-v1", ProbeSupport.nowSec(),
                        ProbeSupport.nowMs()));
            } catch (Throwable ex) {
                restoreEarlyFailure = ex;
            }
            long restoreIntentRows = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_block_intents WHERE intent_id = 'p2o6-pulse-r0'");
            String pulseState = ProbeSupport.qString(ctx,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
            checks.add("pulse_extending_exclusivity_cas",
                    reExtendFailure != null && restoreEarlyFailure != null
                            && restoreIntentRows == 0L && "EXTENDING".equals(pulseState),
                    ProbeSupport.obs("reExtendException", ProbeSupport.err(reExtendFailure),
                            "restoreDuringExtendException", ProbeSupport.err(restoreEarlyFailure),
                            "restoreIntentRows", Long.valueOf(restoreIntentRows),
                            "pulseState", pulseState));
        } catch (Throwable ex) {
            checks.failWithException("pulse_extending_exclusivity_cas", "extend exclusivity", ex);
        }

        try {
            var extended = ctx.physicalAuthority.commitPulseExtend("p2o6-pulse-e",
                    ProbeSupport.pulseEvidence(PulsePhysicalEvidence.Phase.EXTEND_LIVE, pulseId, 2L,
                            placementId, defId, cell, false, 0L),
                    ProbeSupport.nowMs());
            long pulseGen = ProbeSupport.qLong(ctx,
                    "SELECT pulse_gen FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
            long expiresTick = ProbeSupport.qLong(ctx,
                    "SELECT expires_tick FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
            Long expireMs = ProbeSupport.qLongObj(ctx,
                    "SELECT expire_epoch_ms FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
            Long pendingTick = ProbeSupport.qLongObj(ctx,
                    "SELECT pending_expires_tick FROM active_redstone_pulses WHERE pulse_id = ?",
                    pulseId);
            String pulseState = ProbeSupport.qString(ctx,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
            checks.add("pulse_extend_commit_new_timer_only_after_commit",
                    extended.branch() == PhysicalBlockAuthority.Branch.COMMITTED
                            && pulseGen == 2L && expiresTick == 300L
                            && Objects.equals(expireMs, Long.valueOf(extendExpireMs))
                            && pendingTick == null && "POWERED".equals(pulseState)
                            && ctx.physicalAuthority.isCellClosedByPulse(cell),
                    ProbeSupport.obs("branch", extended.branch(), "detail", extended.detail(),
                            "pulseGen", Long.valueOf(pulseGen),
                            "expiresTick", Long.valueOf(expiresTick),
                            "expireEpochMs", expireMs, "pendingExpiresTick", pendingTick,
                            "pulseState", pulseState));
            ctx.physicalAuthority.releaseFenceAfterAnchorProved("fence-p2o6-pulse-e");
        } catch (Throwable ex) {
            checks.failWithException("pulse_extend_commit_new_timer_only_after_commit",
                    "commitPulseExtend", ex);
            return;
        }

        try {
            ctx.physicalAuthority.beginPulseRestore(new PhysicalBlockAuthority.PulseRestoreRequest(
                    pulseId, 2L, "p2o6-pulse-r", "pls-r:" + pulseId + ":2:a1", cell,
                    "fence-p2o6-pulse-r", "{}", "expected-v1", ProbeSupport.nowSec(),
                    ProbeSupport.nowMs()));
            String pulseState = ProbeSupport.qString(ctx,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
            checks.add("pulse_restore_begin_restoring",
                    "RESTORING".equals(pulseState),
                    ProbeSupport.obs("pulseState", pulseState));
            int metaUpdated = ctx.database.inImmediateTransaction(conn -> {
                try (var ps = conn.prepareStatement(
                        "UPDATE chunk_sync_meta SET world_key = ?, chunk_gen = 3, mirror_gen = 7,"
                                + " content_version = 1 WHERE world_uuid = ?"
                                + " AND chunk_x = 0 AND chunk_z = 0")) {
                    ps.setString(1, world.key());
                    ps.setString(2, world.uuid());
                    return Integer.valueOf(ps.executeUpdate());
                }
            });
            var restored = ctx.physicalAuthority.commitPulseRestore("p2o6-pulse-r",
                    ProbeSupport.pulseEvidence(PulsePhysicalEvidence.Phase.RESTORE_MCA, pulseId, 2L,
                            placementId, defId, cell, true, 12L),
                    ProbeSupport.nowMs());
            long pulseRows = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM active_redstone_pulses WHERE pulse_id = ?", pulseId);
            checks.add("pulse_restore_mca_only_releases_closure",
                    restored.branch() == PhysicalBlockAuthority.Branch.COMMITTED
                            && restored.detail().contains("released") && pulseRows == 0L
                            && metaUpdated == 1
                            && !ctx.physicalAuthority.isCellClosedByPulse(cell),
                    ProbeSupport.obs("branch", restored.branch(), "detail", restored.detail(),
                            "chunkMetaPresetRowsUpdated", Long.valueOf(metaUpdated),
                            "pulseRowsAfter", Long.valueOf(pulseRows),
                            "cellClosedByPulse", Boolean.valueOf(
                                    ctx.physicalAuthority.isCellClosedByPulse(cell)),
                            "newMirrorGen", Long.valueOf(12L)));
            Throwable startLiveMcaFailure = null;
            try {
                ProbeSupport.pulseEvidence(PulsePhysicalEvidence.Phase.START_LIVE, pulseId, 1L,
                        placementId, defId, cell, true, 1L);
            } catch (Throwable ex) {
                startLiveMcaFailure = ex;
            }
            checks.add("pulse_start_live_rejects_mca_claim",
                    startLiveMcaFailure instanceof IllegalArgumentException,
                    ProbeSupport.obs("exception", ProbeSupport.err(startLiveMcaFailure)));
        } catch (Throwable ex) {
            checks.failWithException("pulse_restore_mca_only_releases_closure",
                    "pulse restore", ex);
        }
    }

    // -------------------------------------------------------------- P2-07

    static void p2_07FailureClasses(Live ctx, Checks checks) {
        String actor = ProbeSupport.probeActor(7);
        String defId = "defp207";
        WorldInfo world;
        try {
            world = ctx.world();
            ProbeSupport.ensureTextureAndDef(ctx, defId, actor);
        } catch (Throwable ex) {
            checks.failWithException("fixture_def_ensured", "ensure def07", ex);
            return;
        }

        // Four-class pure classifier (five records: four classes + precedence).
        record ClassifyCase(String id, boolean rollback, boolean localUnknown, boolean unknownIntent,
                boolean localTerminal, boolean anchorProved, String expected) {}
        List<ClassifyCase> cases = List.of(
                new ClassifyCase("classify_pre_commit_rollback", true, false, false, false, true,
                        "PRE_COMMIT_ROLLBACK"),
                new ClassifyCase("classify_local_commit_outcome_unknown", false, true, false, false,
                        false, "LOCAL_COMMIT_OUTCOME_UNKNOWN"),
                new ClassifyCase("classify_unknown_intent_committed", false, false, true, false,
                        false, "UNKNOWN_INTENT_COMMITTED"),
                new ClassifyCase("classify_anchor_sync_failed", false, false, false, true, false,
                        "ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT"),
                new ClassifyCase("classify_class4_outranks_class1", true, false, false, true, false,
                        "ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT"));
        for (var c : cases) {
            var actual = PhysicalBlockAuthority.classifyFailure(c.rollback(), c.localUnknown(),
                    c.unknownIntent(), c.localTerminal(), c.anchorProved());
            checks.add(c.id(), c.expected().equals(actual.name()), ProbeSupport.obs(
                    "rollbackProved", Boolean.valueOf(c.rollback()),
                    "localOutcomeUnknown", Boolean.valueOf(c.localUnknown()),
                    "unknownIntentCommitted", Boolean.valueOf(c.unknownIntent()),
                    "localTerminalCommitted", Boolean.valueOf(c.localTerminal()),
                    "anchorSyncProved", Boolean.valueOf(c.anchorProved()),
                    "expected", c.expected(), "actual", actual));
        }

        // Class-1 equivalent: pre-commit contract rejection leaves no writes.
        try {
            WorldCell cell = new WorldCell(world.uuid(), 31, 64, 31);
            String intentId = "p2o7-c1";
            var reservation = ctx.physicalAuthority.beginPlace(
                    new PhysicalBlockAuthority.PlaceRequest(intentId, "phys:" + intentId, actor,
                            "nonce-" + intentId, cell, world.key(), defId, "expected-v1", "{}",
                            ProbeSupport.SHA_D, "fence-" + intentId, ProbeSupport.nowSec(),
                            ProbeSupport.nowMs()));
            Throwable failure = null;
            try {
                ctx.physicalAuthority.commitPlaceCommitted(intentId,
                        new PhysicalBlockAuthority.PlacedBlockData("pl-p2o7-c1", world.key(), defId,
                                1L, "minecraft:stone", "minecraft:stone", 0, actor),
                        ProbeSupport.placeEvidence(cell, intentId, actor,
                                PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE,
                                ProbeSupport.withdrawalTiming(), 0L),
                        ProbeSupport.SHA_D, ProbeSupport.nowMs());
            } catch (Throwable ex) {
                failure = ex;
            }
            String reservationState = ProbeSupport.qString(ctx,
                    "SELECT reservation_state FROM player_asset_gen_reservations"
                            + " WHERE actor_uuid = ? AND reserved_gen = ?", actor,
                    Long.valueOf(reservation.reservedGen()));
            checks.add("class1_precommit_rejection_no_write",
                    failure instanceof IllegalArgumentException
                            && "RESERVED".equals(intentState(ctx, intentId))
                            && "RESERVED".equals(reservationState)
                            && "ACTIVE".equals(fenceState(ctx, "fence-" + intentId)),
                    ProbeSupport.obs("intentId", intentId, "exception", ProbeSupport.err(failure),
                            "intentState", intentState(ctx, intentId),
                            "reservationState", reservationState,
                            "fenceState", fenceState(ctx, "fence-" + intentId)));
            ctx.physicalAuthority.abortPlace(intentId,
                    ProbeSupport.placeEvidence(cell, intentId, actor,
                            PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE,
                            ProbeSupport.withdrawalTiming(), 0L),
                            ProbeSupport.nowMs());
        } catch (Throwable ex) {
            checks.failWithException("class1_precommit_rejection_no_write", "class1 stage", ex);
        }

        // Class 3: UNKNOWN intent keeps reservations and the ACTIVE short fence.
        try {
            WorldCell cell = new WorldCell(world.uuid(), 32, 64, 32);
            String intentId = "p2o7-c3";
            var reservation = ctx.physicalAuthority.beginPlace(
                    new PhysicalBlockAuthority.PlaceRequest(intentId, "phys:" + intentId, actor,
                            "nonce-" + intentId, cell, world.key(), defId, "expected-v1", "{}",
                            ProbeSupport.SHA_D, "fence-" + intentId, ProbeSupport.nowSec(),
                            ProbeSupport.nowMs()));
            var unknown = ctx.physicalAuthority.markIntentUnknown(intentId, ProbeSupport.nowMs());
            String reservationState = ProbeSupport.qString(ctx,
                    "SELECT reservation_state FROM player_asset_gen_reservations"
                            + " WHERE actor_uuid = ? AND reserved_gen = ?", actor,
                    Long.valueOf(reservation.reservedGen()));
            long cellReservations = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = ?", intentId);
            String fenceKind = ProbeSupport.qString(ctx,
                    "SELECT fence_kind FROM operation_fences WHERE fence_id = ?",
                    "fence-" + intentId);
            String assertedState = ctx.database.inImmediateTransaction(conn ->
                    ShortFenceGate.assertUnknownKeepsActive(conn, "fence-" + intentId)).fenceState();
            checks.add("class3_mark_unknown_quarantine",
                    unknown.branch() == PhysicalBlockAuthority.Branch.UNKNOWN
                            && unknown.failureKind() == PhysicalBlockAuthority.FailureKind.UNKNOWN_INTENT_COMMITTED
                            && "UNKNOWN".equals(intentState(ctx, intentId))
                            && "UNKNOWN".equals(reservationState) && cellReservations == 1L
                            && "ACTIVE".equals(fenceState(ctx, "fence-" + intentId))
                            && "OP_SHORT_TERM".equals(fenceKind)
                            && "ACTIVE".equals(assertedState),
                    ProbeSupport.obs("intentId", intentId, "branch", unknown.branch(),
                            "failureKind", unknown.failureKind(), "detail", unknown.detail(),
                            "intentState", intentState(ctx, intentId),
                            "reservationState", reservationState,
                            "cellReservations", Long.valueOf(cellReservations),
                            "fenceState", fenceState(ctx, "fence-" + intentId),
                            "fenceKind", fenceKind, "assertUnknownKeepsActiveState", assertedState,
                            "step7Eligible", Boolean.valueOf(false)));
        } catch (Throwable ex) {
            checks.failWithException("class3_mark_unknown_quarantine", "markIntentUnknown", ex);
        }

        // NoOpClosureProof completeness / mismatch / real NO_OP closure
        // publication on live permits. The closure boundary is published
        // through the production AnchorPublishGate so the proof is confirmed by
        // an actual WAL entry and the permit retires only from that durable row.
        try {
            PlayerPhysicalEvidence evidence = ProbeSupport.placeEvidence(
                    new WorldCell(world.uuid(), 33, 64, 33), "p2o7-noop", actor,
                    PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE,
                    ProbeSupport.withdrawalTiming(), 0L);
            String evidenceSha = evidence.sha256();
            String closureBoundary = "p2-noop07:b1";

            var walBefore = ctx.walStore.readWalEntriesStrict();
            var tailBefore = walBefore.get(walBefore.size() - 1);
            var baseline = tailBefore.checkpoint();
            long baseSeq = tailBefore.inventoryBaseAnchorSeq();
            String baseManifestSha = tailBefore.inventorySnapshotManifestSha256();
            long restoreGen = ctx.walStore.currentRestoreGen();
            long expectedSeq = baseline.anchorSeq() + 1L;
            // Build the non-issuing closure checkpoint directly from the verified
            // tail (no inventory capture: P2-07's synthetic definitions are not
            // gateway disk inventory) and record the same row in the DB so the
            // WAL/DB checkpoint lockstep and 23/24-column check stay exact.
            String canonicalDigest;
            synchronized (ctx.database) {
                canonicalDigest = CanonicalStateDigest.computeCanonicalStateDigest(
                        ctx.database.connection());
            }
            var rawClosure = new CanonicalStateDigest.AnchorCheckpoint(
                    expectedSeq, expectedSeq, closureBoundary, 1L, "LOCAL_COMMIT",
                    "COMMITTED", "DRAFT_LIFECYCLE", closureBoundary,
                    baseline.deploymentId(), baseline.controlEpoch(), baseline.restoreSetId(),
                    baseline.restoreManifestSha256(), baseline.supersedesRestoreSetId(),
                    baseline.supersedesAnchorSeq(), baseline.restoredFromLocalSeq(), 1L,
                    canonicalDigest, "0".repeat(64), baseline.eventChainDigest(),
                    baseline.coreIndependentDigest(), baseline.worldIndependentDigest(),
                    baseline.playersIndependentDigest(), baseline.gatewayIndependentDigest(),
                    System.currentTimeMillis());
            var closureCheckpoint = ExternalWalStore.withEventChainDigest(rawClosure);
            final var checkpointToInsert = closureCheckpoint;
            ctx.database.inImmediateTransactionVoid(conn ->
                    DbStudioActionPort.insertCheckpoint(conn, checkpointToInsert));
            if (closureCheckpoint.anchorSeq() != expectedSeq) {
                throw new IllegalStateException("noop closure checkpoint seq " + closureCheckpoint.anchorSeq()
                        + " != expected " + expectedSeq);
            }

            EffectLaunchPermit permit1 = ctx.gate.grantPermit(closureBoundary, "P2_NOOP", "P2_TEST",
                    EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, "p2-noop07-a1", true)
                    .orElseThrow(() -> new IllegalStateException("noop permit1 grant refused"));
            boolean cancelled1 = ctx.gate.cancelBeforeStart(permit1);
            NoOpClosureProof complete = ctx.physicalAuthority.noopProofFor(permit1, evidence,
                    closureCheckpoint.anchorSeq());

            EffectLaunchPermit permit2 = ctx.gate.grantPermit("p2-noop07:b2", "P2_NOOP", "P2_TEST",
                    EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, "p2-noop07-a2", true)
                    .orElseThrow(() -> new IllegalStateException("noop permit2 grant refused"));
            boolean cancelled2 = ctx.gate.cancelBeforeStart(permit2);
            long anchorSeq = closureCheckpoint.anchorSeq();
            NoOpClosureProof incomplete = new NoOpClosureProof(permit2.permitId(),
                    permit2.boundaryId(), permit2.attemptId(), false, true, true, evidenceSha,
                    anchorSeq, true);
            var incompleteRetire = ctx.gate.retire(permit2, RuntimeExecutionGate.PermitOutcome.NO_OP,
                    anchorSeq, incomplete);
            var mismatchedRetire = ctx.gate.retire(permit2, RuntimeExecutionGate.PermitOutcome.NO_OP,
                    anchorSeq, complete);
            checks.add("noop_proof_incomplete_and_mismatched_rejected",
                    cancelled1 && cancelled2 && complete.isCompleteNoOpProof()
                            && complete.matchesPermit(permit1) && !incomplete.isCompleteNoOpProof()
                            && incompleteRetire == RuntimeExecutionGate.RetireResult.REJECTED_NOOP_PROOF_INCOMPLETE
                            && mismatchedRetire == RuntimeExecutionGate.RetireResult.REJECTED_NOOP_PROOF_INCOMPLETE
                            && !permit2.isRetired(),
                    ProbeSupport.obs("anchorSeqUsed", Long.valueOf(anchorSeq),
                            "evidenceSha256", evidenceSha,
                            "completeIsComplete", Boolean.valueOf(complete.isCompleteNoOpProof()),
                            "completeMatchesPermit1", Boolean.valueOf(complete.matchesPermit(permit1)),
                            "incompleteIsComplete", Boolean.valueOf(incomplete.isCompleteNoOpProof()),
                            "incompleteRetireResult", incompleteRetire,
                            "mismatchedRetireResult", mismatchedRetire,
                            "permit2Retired", Boolean.valueOf(permit2.isRetired()),
                            "permit2State", permit2.state()));

            final long targetGen = 7L;
            ExternalEvidenceReader reader = new ExternalEvidenceReader() {
                @Override
                public CapturedEvidence capture(EvidenceRequest request) {
                    Map<IndependentEvidenceArea, AreaEvidence> areas =
                            new EnumMap<>(IndependentEvidenceArea.class);
                    for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
                        areas.put(area, new AreaEvidence(area, true, "READABLE", targetGen,
                                ProbeSupport.SHA_B, Set.of()));
                    }
                    return new CapturedEvidence(baseSeq, restoreGen, targetGen, areas, Set.of());
                }
            };
            var command = AnchorPublishGate.PublishCommand.builder(reader,
                            new ExternalEvidenceReader.EvidenceRequest(closureBoundary, baseSeq,
                                    restoreGen, targetGen), permit1)
                    .purpose(RuntimeExecutionGate.LinearizePurpose.SAME_BOUNDARY_NOOP_CLOSE)
                    .expectedTargetObservedGen(targetGen)
                    .expectedUnresolvedIds(Set.of())
                    .checkpointFactory(captured -> closureCheckpoint)
                    .inventoryBaseAnchorSeq(baseSeq)
                    .inventorySnapshotManifestSha256(baseManifestSha)
                    .deltaFactory(captured -> "")
                    .retireOutcome(RuntimeExecutionGate.PermitOutcome.NO_OP)
                    .noopProof(complete)
                    .build();
            var publishResult = new AnchorPublishGate(ctx.walStore, ctx.gate)
                    .publishWithEvidence(command);
            var walAfter = ctx.walStore.readWalEntriesStrict();
            var tailAfter = walAfter.get(walAfter.size() - 1);
            boolean confirmedByWal = complete.isConfirmedByWal(walAfter);
            NoOpClosureProof confirmedProof = NoOpClosureProof.forConfirmedWalEntry(
                    permit1, evidenceSha, tailAfter);
            boolean confirmedMatchesCheckpoint = confirmedProof.matchesCheckpoint(tailAfter.checkpoint())
                    && confirmedProof.isCompleteNoOpProof()
                    && confirmedProof.matchesPermit(permit1);
            checks.add("noop_proof_complete_retirement",
                    publishResult.status() == AnchorPublishGate.PublishStatus.ANCHOR_COMMIT_PROVED
                            && publishResult.anchorSeq() == closureCheckpoint.anchorSeq()
                            && tailAfter.checkpoint().anchorSeq() == closureCheckpoint.anchorSeq()
                            && closureBoundary.equals(tailAfter.checkpoint().boundaryId())
                            && ("LOCAL_COMMIT".equals(tailAfter.checkpoint().boundaryPhase())
                                || "COMMITTED_BOUNDARY".equals(tailAfter.checkpoint().boundaryPhase()))
                            && confirmedByWal && confirmedMatchesCheckpoint
                            && permit1.isRetired()
                            && permit1.state() == EffectLaunchPermit.PermitState.NOOP_CLOSED_PROVED
                            && permit1.retiredOutcome() == RuntimeExecutionGate.PermitOutcome.NO_OP
                            && ctx.gate.findPermit(permit1.permitId()).isEmpty(),
                    ProbeSupport.obs("publishStatus", publishResult.status(),
                            "publishDetail", publishResult.detail(),
                            "retireResult", RuntimeExecutionGate.RetireResult.RETIRED,
                            "permitState", permit1.state(),
                            "retiredOutcome", permit1.retiredOutcome(),
                            "findPermitAfterRetirePresent",
                            Boolean.valueOf(ctx.gate.findPermit(permit1.permitId()).isPresent()),
                            "isConfirmedByWal", Boolean.valueOf(confirmedByWal),
                            "confirmedProofMatchesCheckpoint",
                            Boolean.valueOf(confirmedMatchesCheckpoint),
                            "confirmedProofPermitId", confirmedProof.permitId(),
                            "confirmedProofBoundaryId", confirmedProof.boundaryId(),
                            "confirmedProofAttemptId", confirmedProof.attemptId(),
                            "confirmedProofAnchorSeq",
                            Long.valueOf(confirmedProof.externalAnchorSeq()),
                            "confirmedProofComplete",
                            Boolean.valueOf(confirmedProof.isCompleteNoOpProof()),
                            "anchorSeqUsed", Long.valueOf(closureCheckpoint.anchorSeq()),
                            "walBoundaryId", tailAfter.checkpoint().boundaryId(),
                            "walBoundaryPhase", tailAfter.checkpoint().boundaryPhase()));
        } catch (Throwable ex) {
            checks.failWithException("noop_proof_complete_retirement", "noop proof stage", ex);
        }

        // Real WAL vs DB AnchorCheckpoint 23/24-column agreement + tamper detection.
        try {
            var entries = ctx.walStore.readWalEntriesStrict();
            var tail = entries.get(entries.size() - 1);
            var walCp = tail.checkpoint();
            CanonicalStateDigest.AnchorCheckpoint dbCp;
            synchronized (ctx.database) {
                dbCp = CanonicalStateDigest.AnchorCheckpoint.readStored(
                        ctx.database.connection(), walCp.anchorSeq());
            }
            List<Object> tampered = new ArrayList<>(walCp.chainInput23());
            Object originalBoundary = tampered.get(3);
            tampered.set(3, String.valueOf(originalBoundary) + "-tamper");
            String tamperedDigest = CanonicalStateDigest.computeEventChainDigest(tampered);
            checks.add("wal_db_checkpoint_23_24_match",
                    walCp.stored24().size() == 24 && walCp.chainInput23().size() == 23
                            && walCp.storedEquals(dbCp) && walCp.verifyEventChainDigest(),
                    ProbeSupport.obs("tailSeq", Long.valueOf(walCp.anchorSeq()),
                            "stored24Size", Long.valueOf(walCp.stored24().size()),
                            "chainInput23Size", Long.valueOf(walCp.chainInput23().size()),
                            "walEqualsDb", Boolean.valueOf(walCp.storedEquals(dbCp)),
                            "eventChainDigest", walCp.eventChainDigest(),
                            "dbEventChainDigest", dbCp.eventChainDigest(),
                            "boundaryId", walCp.boundaryId()));
            checks.add("checkpoint_single_column_tamper_detected",
                    !tamperedDigest.equals(walCp.eventChainDigest()),
                    ProbeSupport.obs("tamperedColumnIndex", Long.valueOf(3L),
                            "originalBoundaryId", String.valueOf(originalBoundary),
                            "tamperedDigest", tamperedDigest,
                            "storedDigest", walCp.eventChainDigest()));
        } catch (Throwable ex) {
            checks.failWithException("wal_db_checkpoint_23_24_match", "WAL/DB checkpoint", ex);
        }

        // Class 4 last: committed local terminal, anchor sync failed, halt.
        // Use a fresh actor: the earlier class-3 UNKNOWN PLACE intent for the
        // shared actor remains active under uq_place_active_actor.
        try {
            String actor4 = ProbeSupport.probeActor(196);
            WorldCell cell = new WorldCell(world.uuid(), 34, 64, 34);
            String intentId = "p2o7-c4";
            ProbeSupport.placeCellFully(ctx, actor4, defId, cell, intentId, "pl-p2o7-c4",
                    world.key(), false);
            var class4 = ctx.physicalAuthority.reportAnchorSyncFailedAfterLocalCommit(intentId);
            long cellReservations = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = ?", intentId);
            checks.add("class4_anchor_sync_failed_after_local_commit",
                    class4.branch() == PhysicalBlockAuthority.Branch.UNKNOWN
                            && class4.failureKind() == PhysicalBlockAuthority.FailureKind.ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT
                            && ctx.gate.isHalted()
                            && "HALTED_ANCHOR_SYNC_FAILED".equals(ctx.gate.haltReason().orElse(null))
                            && "COMMITTED".equals(intentState(ctx, intentId))
                            && cellReservations == 0L
                            && "COMMITTED_AWAITING_ANCHOR".equals(fenceState(ctx, "fence-" + intentId)),
                    ProbeSupport.obs("intentId", intentId, "branch", class4.branch(),
                            "failureKind", class4.failureKind(), "detail", class4.detail(),
                            "gateState", ctx.gate.state(),
                            "haltReason", ctx.gate.haltReason().orElse(null),
                            "intentState", intentState(ctx, intentId),
                            "cellReservations", Long.valueOf(cellReservations),
                            "fenceState", fenceState(ctx, "fence-" + intentId)));
            long postIntentRows = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_block_intents WHERE intent_id = 'p2o7-posthalt'");
            Throwable postFailure = null;
            try {
                ctx.physicalAuthority.beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                        "p2o7-posthalt", "phys:p2o7-posthalt", actor4, "nonce-p2o7-posthalt",
                        new WorldCell(world.uuid(), 35, 64, 35), world.key(), defId, "expected-v1",
                        "{}", ProbeSupport.SHA_D, "fence-p2o7-posthalt", ProbeSupport.nowSec(),
                        ProbeSupport.nowMs()));
            } catch (Throwable ex) {
                postFailure = ex;
            }
            long postIntentRowsAfter = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_block_intents WHERE intent_id = 'p2o7-posthalt'");
            checks.add("post_class4_operation_rejected",
                    postFailure != null && postIntentRows == 0L && postIntentRowsAfter == 0L,
                    ProbeSupport.obs("exception", ProbeSupport.err(postFailure),
                            "intentRowsAfter", Long.valueOf(postIntentRowsAfter)));
        } catch (Throwable ex) {
            checks.failWithException("class4_anchor_sync_failed_after_local_commit",
                    "class4 stage", ex);
        }
    }

    // ------------------------------------------------------------ P2-07B

    static void p2_07bLocalUnknown(Live ctx, Checks checks) {
        String actor = ProbeSupport.probeActor(7);
        String defId = "defp207b";
        WorldInfo world;
        try {
            world = ctx.world();
            ProbeSupport.ensureTextureAndDef(ctx, defId, actor);
        } catch (Throwable ex) {
            checks.failWithException("fixture_def_ensured", "ensure def07b", ex);
            return;
        }
        String intentId = "p2o7b-unknown";
        try {
            WorldCell cell = new WorldCell(world.uuid(), 35, 64, 35);
            var reservation = ctx.physicalAuthority.beginPlace(
                    new PhysicalBlockAuthority.PlaceRequest(intentId, "phys:" + intentId, actor,
                            "nonce-" + intentId, cell, world.key(), defId, "expected-v1", "{}",
                            ProbeSupport.SHA_D, "fence-" + intentId, ProbeSupport.nowSec(),
                            ProbeSupport.nowMs()));
            ctx.physicalAuthority.markPlaceWorldObservedSubmitted(intentId, actor,
                    reservation.reservedGen(), ProbeSupport.nowMs());
            var result = ctx.physicalAuthority.reportLocalCommitOutcomeUnknown(intentId);
            String observedIntent = intentState(ctx, intentId);
            String reservationState = ProbeSupport.qString(ctx,
                    "SELECT reservation_state FROM player_asset_gen_reservations"
                            + " WHERE actor_uuid = ? AND reserved_gen = ?", actor,
                    Long.valueOf(reservation.reservedGen()));
            long cellReservations = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = ?", intentId);
            String fence = fenceState(ctx, "fence-" + intentId);
            checks.add("local_unknown_halt_and_return",
                    result.branch() == PhysicalBlockAuthority.Branch.UNKNOWN
                            && result.failureKind() == PhysicalBlockAuthority.FailureKind.LOCAL_COMMIT_OUTCOME_UNKNOWN
                            && ctx.gate.isHalted()
                            && "HALTED_LOCAL_COMMIT_OUTCOME_UNKNOWN".equals(
                                    ctx.gate.haltReason().orElse(null)),
                    ProbeSupport.obs("intentId", intentId, "branch", result.branch(),
                            "failureKind", result.failureKind(), "detail", result.detail(),
                            "gateState", ctx.gate.state(),
                            "haltReason", ctx.gate.haltReason().orElse(null)));
            // Row survival is recorded as measured, never asserted either way.
            // The only asserted property is that the fence was not released
            // (no step-7 release / no terminal cleanup after the unknown hook).
            checks.add("local_unknown_rows_observed_not_asserted",
                    fence == null || !"RELEASED".equals(fence),
                    ProbeSupport.obs("intentId", intentId, "intentStateObserved", observedIntent,
                            "reservationStateObserved", reservationState,
                            "cellReservationsObserved", Long.valueOf(cellReservations),
                            "fenceStateObserved", fence,
                            "note", "rows recorded as measured; survival not asserted; fence is not RELEASED"));
            long postRowsBefore = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_block_intents WHERE intent_id = 'p2o7b-posthalt'");
            Throwable postFailure = null;
            try {
                ctx.physicalAuthority.beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                        "p2o7b-posthalt", "phys:p2o7b-posthalt", actor, "nonce-p2o7b-posthalt",
                        new WorldCell(world.uuid(), 36, 64, 36), world.key(), defId, "expected-v1",
                        "{}", ProbeSupport.SHA_D, "fence-p2o7b-posthalt", ProbeSupport.nowSec(),
                        ProbeSupport.nowMs()));
            } catch (Throwable ex) {
                postFailure = ex;
            }
            long postRowsAfter = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_block_intents WHERE intent_id = 'p2o7b-posthalt'");
            checks.add("local_unknown_further_operations_rejected",
                    postFailure != null && postRowsBefore == 0L && postRowsAfter == 0L,
                    ProbeSupport.obs("exception", ProbeSupport.err(postFailure),
                            "postIntentRowsAfter", Long.valueOf(postRowsAfter),
                            "gateState", ctx.gate.state()));
        } catch (Throwable ex) {
            checks.failWithException("local_unknown_halt_and_return", "local unknown stage", ex);
        }
    }

    // -------------------------------------------------------------- P2-09

    static void p2_09BreakR04(Live ctx, Checks checks) {
        String actor = ProbeSupport.probeActor(9);
        String defId = "defp209";
        WorldInfo world;
        try {
            world = ctx.world();
            ProbeSupport.ensureTextureAndDef(ctx, defId, actor);
        } catch (Throwable ex) {
            checks.failWithException("fixture_def_ensured", "ensure def09", ex);
            return;
        }

        // Subject 1: SKIP terminates at boundary 1.
        try {
            WorldCell cell = new WorldCell(world.uuid(), 3, 64, 3);
            ProbeSupport.placeCellFully(ctx, actor, defId, cell, "p2o9-place-skip", "pl-p2o9-skip",
                    world.key(), true);
            var req = new PhysicalBlockAuthority.BreakRequest("p2o9-break-skip",
                    "phys:p2o9-break-skip", cell, "pl-p2o9-skip", 1L, "fence-p2o9-break-skip",
                    "{}", null, actor, PhysicalBlockAuthority.DropMode.CREATIVE_NO_DROP,
                    ProbeSupport.nowSec(), ProbeSupport.nowMs());
            var result = ctx.physicalAuthority.commitBreakOnce(req,
                    ProbeSupport.breakEvidence(cell, "p2o9-break-skip", actor, 8L));
            long dropSkip = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM drop_ledger WHERE placement_id = 'pl-p2o9-skip'"
                            + " AND status = 'SKIP' AND drop_boundary_id IS NULL");
            long auditSkip = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM break_script_audit WHERE placement_id = 'pl-p2o9-skip'"
                            + " AND fire_status = 'NOT_ELIGIBLE_PRE_BOUNDARY'"
                            + " AND script_boundary_id IS NULL");
            long placedRows = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-p2o9-skip'");
            checks.add("break_skip_terminates_at_boundary1",
                    result.dropStatus() == BreakBoundaryTransitions.DropStatus.SKIP
                            && result.fireStatus() == BreakBoundaryTransitions.FireStatus.NOT_ELIGIBLE_PRE_BOUNDARY
                            && result.boundary1Terminal() && dropSkip == 1L && auditSkip == 1L
                            && placedRows == 0L
                            && !ctx.confirmedInventory.containsCell(cell)
                            && "COMMITTED_AWAITING_ANCHOR".equals(
                                    fenceState(ctx, "fence-p2o9-break-skip")),
                    ProbeSupport.obs("dropStatus", result.dropStatus(), "fireStatus",
                            result.fireStatus(), "boundary1Terminal",
                            Boolean.valueOf(result.boundary1Terminal()),
                            "dropSkipRows", Long.valueOf(dropSkip),
                            "auditSkipRows", Long.valueOf(auditSkip),
                            "placedRowsAfter", Long.valueOf(placedRows),
                            "inventoryContainsCell",
                            Boolean.valueOf(ctx.confirmedInventory.containsCell(cell)),
                            "fenceState", fenceState(ctx, "fence-p2o9-break-skip")));
            Throwable secondFailure = null;
            try {
                ctx.physicalAuthority.commitBreakOnce(
                        new PhysicalBlockAuthority.BreakRequest("p2o9-break-skip2",
                                "phys:p2o9-break-skip2", cell, "pl-p2o9-skip", 1L,
                                "fence-p2o9-break-skip2", "{}", null, actor,
                                PhysicalBlockAuthority.DropMode.CREATIVE_NO_DROP,
                                ProbeSupport.nowSec(), ProbeSupport.nowMs()),
                        ProbeSupport.breakEvidence(cell, "p2o9-break-skip2", actor, 9L));
            } catch (Throwable ex) {
                secondFailure = ex;
            }
            checks.add("break_second_attempt_rejected", secondFailure != null,
                    ProbeSupport.obs("exception", ProbeSupport.err(secondFailure)));
        } catch (Throwable ex) {
            checks.failWithException("break_skip_terminates_at_boundary1", "SKIP subject", ex);
        }

        breakDeniedSubject(ctx, checks, actor, defId, world);
        breakFiredSubject(ctx, checks, actor, defId, world);
        breakUnknownPartialSubject(ctx, checks, actor, defId, world);
        breakEntry2Subject(ctx, checks, actor, defId, world);
        logicalDeleteUnresolvedStatesAndFences(ctx, checks, actor, world);
        logicalDeleteAfterReleaseSubject(ctx, checks, actor, world);
    }

    private static PhysicalBlockAuthority.BreakRequest survivalBreak(String intentId,
            WorldCell cell, String placementId, String actor) {
        return new PhysicalBlockAuthority.BreakRequest(intentId, "phys:" + intentId, cell,
                placementId, 1L, "fence-" + intentId, "{}", "{\"tool\":\"pickaxe\"}", actor,
                PhysicalBlockAuthority.DropMode.SURVIVAL_DROP, ProbeSupport.nowSec(),
                ProbeSupport.nowMs());
    }

    private static void breakDeniedSubject(Live ctx, Checks checks, String actor, String defId,
            WorldInfo world) {
        String placementId = "pl-p2o9-b2";
        try {
            WorldCell cell = new WorldCell(world.uuid(), 20, 64, 20);
            ProbeSupport.placeCellFully(ctx, actor, defId, cell, "p2o9-place-b2", placementId,
                    world.key(), true);
            var b1 = ctx.physicalAuthority.commitBreakOnce(
                    survivalBreak("p2o9-break-b2", cell, placementId, actor),
                    ProbeSupport.breakEvidence(cell, "p2o9-break-b2", actor, 8L));
            checks.add("break_boundary1_pending_for_survival_drop",
                    b1.dropStatus() == BreakBoundaryTransitions.DropStatus.PENDING
                            && b1.fireStatus() == BreakBoundaryTransitions.FireStatus.PENDING
                            && !b1.boundary1Terminal(),
                    ProbeSupport.obs("dropStatus", b1.dropStatus(), "fireStatus", b1.fireStatus(),
                            "boundary1Terminal", Boolean.valueOf(b1.boundary1Terminal()),
                            "dropLedgerStatus", dropStatus(ctx, placementId),
                            "auditFireStatus", fireStatus(ctx, placementId)));

            Throwable earlyB3Failure = null;
            try {
                ctx.physicalAuthority.reserveBreakScriptBoundary(placementId, 1L,
                        "brk:" + placementId + ":1:a1", "fence-p2o9-brk-b2",
                        ProbeSupport.nowMs());
            } catch (Throwable ex) {
                earlyB3Failure = ex;
            }
            checks.add("boundary3_cannot_start_before_boundary2_observed",
                    earlyB3Failure != null
                            && "PENDING".equals(dropStatus(ctx, placementId)),
                    ProbeSupport.obs("exception", ProbeSupport.err(earlyB3Failure),
                            "dropStatus", dropStatus(ctx, placementId),
                            "fireStatus", fireStatus(ctx, placementId)));

            ctx.physicalAuthority.advanceDropToSubmitted(placementId, 1L,
                    "drp:" + placementId + ":1:a1", "fence-p2o9-drop-b2");
            String submitted = dropStatus(ctx, placementId);
            var observed = ctx.physicalAuthority.commitDropObserved(placementId, 1L,
                    "drp:" + placementId + ":1:a1");
            checks.add("break_boundary2_submitted_to_observed",
                    "SUBMITTED".equals(submitted)
                            && observed.branch() == PhysicalBlockAuthority.Branch.COMMITTED
                            && "OBSERVED".equals(dropStatus(ctx, placementId))
                            && "COMMITTED_AWAITING_ANCHOR".equals(
                                    fenceState(ctx, "fence-p2o9-drop-b2")),
                    ProbeSupport.obs("submittedStatusObserved", submitted,
                            "observedBranch", observed.branch(),
                            "dropStatus", dropStatus(ctx, placementId),
                            "dropFenceState", fenceState(ctx, "fence-p2o9-drop-b2")));

            ctx.physicalAuthority.reserveBreakScriptBoundary(placementId, 1L,
                    "brk:" + placementId + ":1:a1", "fence-p2o9-brk-b2", ProbeSupport.nowMs());
            String reservedStatus = fireStatus(ctx, placementId);
            ctx.physicalAuthority.markBreakScriptExecuting(placementId, 1L, ProbeSupport.nowMs());
            String executingStatus = fireStatus(ctx, placementId);
            Throwable denyWithEffectsFailure = null;
            try {
                ctx.physicalAuthority.denyBreakScriptPostBoundary(placementId, 1L, 1,
                        ProbeSupport.nowMs());
            } catch (Throwable ex) {
                denyWithEffectsFailure = ex;
            }
            String afterDeniedAttempt = fireStatus(ctx, placementId);
            ctx.physicalAuthority.denyBreakScriptPostBoundary(placementId, 1L, 0,
                    ProbeSupport.nowMs());
            Throwable executingAfterDenyFailure = null;
            try {
                ctx.physicalAuthority.markBreakScriptExecuting(placementId, 1L,
                        ProbeSupport.nowMs());
            } catch (Throwable ex) {
                executingAfterDenyFailure = ex;
            }
            checks.add("break_boundary3_denied_post_boundary_zero_effects_only",
                    "BOUNDARY_RESERVED".equals(reservedStatus)
                            && "EXECUTING".equals(executingStatus)
                            && denyWithEffectsFailure != null
                            && "EXECUTING".equals(afterDeniedAttempt)
                            && "DENIED_POST_BOUNDARY".equals(fireStatus(ctx, placementId))
                            && executingAfterDenyFailure != null
                            && "COMMITTED_AWAITING_ANCHOR".equals(
                                    fenceState(ctx, "fence-p2o9-brk-b2")),
                    ProbeSupport.obs("reservedStatusObserved", reservedStatus,
                            "executingStatusObserved", executingStatus,
                            "denyWithExecutedActionsException",
                            ProbeSupport.err(denyWithEffectsFailure),
                            "fireStatusAfterRejectedDeny", afterDeniedAttempt,
                            "fireStatus", fireStatus(ctx, placementId),
                            "executingAfterDenyException",
                            ProbeSupport.err(executingAfterDenyFailure),
                            "brkFenceState", fenceState(ctx, "fence-p2o9-brk-b2")));
        } catch (Throwable ex) {
            checks.failWithException("break_boundary3_denied_post_boundary_zero_effects_only",
                    "DENIED subject", ex);
        }
    }

    private static void breakFiredSubject(Live ctx, Checks checks, String actor, String defId,
            WorldInfo world) {
        String placementId = "pl-p2o9-b3";
        try {
            WorldCell cell = new WorldCell(world.uuid(), 36, 64, 36);
            ProbeSupport.placeCellFully(ctx, actor, defId, cell, "p2o9-place-b3", placementId,
                    world.key(), true);
            ctx.physicalAuthority.commitBreakOnce(
                    survivalBreak("p2o9-break-b3", cell, placementId, actor),
                    ProbeSupport.breakEvidence(cell, "p2o9-break-b3", actor, 8L));
            ctx.physicalAuthority.advanceDropToSubmitted(placementId, 1L,
                    "drp:" + placementId + ":1:a1", "fence-p2o9-drop-b3");
            ctx.physicalAuthority.commitDropObserved(placementId, 1L,
                    "drp:" + placementId + ":1:a1");
            ctx.physicalAuthority.reserveBreakScriptBoundary(placementId, 1L,
                    "brk:" + placementId + ":1:a1", "fence-p2o9-brk-b3", ProbeSupport.nowMs());
            ctx.physicalAuthority.markBreakScriptExecuting(placementId, 1L, ProbeSupport.nowMs());
            ctx.physicalAuthority.commitBreakScriptFired(placementId, 1L, ProbeSupport.nowMs());
            checks.add("break_boundary3_fired",
                    "FIRED".equals(fireStatus(ctx, placementId))
                            && "COMMITTED_AWAITING_ANCHOR".equals(
                                    fenceState(ctx, "fence-p2o9-brk-b3")),
                    ProbeSupport.obs("fireStatus", fireStatus(ctx, placementId),
                            "brkFenceState", fenceState(ctx, "fence-p2o9-brk-b3")));
        } catch (Throwable ex) {
            checks.failWithException("break_boundary3_fired", "FIRED subject", ex);
        }
    }

    private static void breakUnknownPartialSubject(Live ctx, Checks checks, String actor,
            String defId, WorldInfo world) {
        String placementId = "pl-p2o9-b4";
        try {
            WorldCell cell = new WorldCell(world.uuid(), 52, 64, 52);
            ProbeSupport.placeCellFully(ctx, actor, defId, cell, "p2o9-place-b4", placementId,
                    world.key(), true);
            ctx.physicalAuthority.commitBreakOnce(
                    survivalBreak("p2o9-break-b4", cell, placementId, actor),
                    ProbeSupport.breakEvidence(cell, "p2o9-break-b4", actor, 8L));
            ctx.physicalAuthority.advanceDropToSubmitted(placementId, 1L,
                    "drp:" + placementId + ":1:a1", "fence-p2o9-drop-b4");
            ctx.physicalAuthority.commitDropObserved(placementId, 1L,
                    "drp:" + placementId + ":1:a1");
            ctx.physicalAuthority.reserveBreakScriptBoundary(placementId, 1L,
                    "brk:" + placementId + ":1:a1", "fence-p2o9-brk-b4", ProbeSupport.nowMs());
            ctx.physicalAuthority.markBreakScriptExecuting(placementId, 1L, ProbeSupport.nowMs());
            var unknown = ctx.physicalAuthority.markBreakScriptUnknownPartial(placementId, 1L,
                    ProbeSupport.nowMs());
            Throwable replayFailure = null;
            try {
                ctx.physicalAuthority.commitBreakScriptFired(placementId, 1L,
                        ProbeSupport.nowMs());
            } catch (Throwable ex) {
                replayFailure = ex;
            }
            checks.add("break_boundary3_unknown_partial_no_replay",
                    unknown.branch() == PhysicalBlockAuthority.Branch.UNKNOWN
                            && "UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY".equals(
                                    fireStatus(ctx, placementId))
                            && "ACTIVE".equals(fenceState(ctx, "fence-p2o9-brk-b4"))
                            && replayFailure != null,
                    ProbeSupport.obs("branch", unknown.branch(), "failureKind",
                            unknown.failureKind(), "fireStatus", fireStatus(ctx, placementId),
                            "brkFenceState", fenceState(ctx, "fence-p2o9-brk-b4"),
                            "replayException", ProbeSupport.err(replayFailure)));
        } catch (Throwable ex) {
            checks.failWithException("break_boundary3_unknown_partial_no_replay",
                    "UNKNOWN_PARTIAL subject", ex);
        }
    }

    private static void breakEntry2Subject(Live ctx, Checks checks, String actor, String defId,
            WorldInfo world) {
        // Subject 5: drop UNKNOWN -> entry-2 close keeps the old drop fence ACTIVE.
        String placementId = "pl-p2o9-e2";
        try {
            WorldCell cell = new WorldCell(world.uuid(), 68, 64, 68);
            ProbeSupport.placeCellFully(ctx, actor, defId, cell, "p2o9-place-e2", placementId,
                    world.key(), true);
            ctx.physicalAuthority.commitBreakOnce(
                    survivalBreak("p2o9-break-e2", cell, placementId, actor),
                    ProbeSupport.breakEvidence(cell, "p2o9-break-e2", actor, 8L));
            ctx.physicalAuthority.advanceDropToSubmitted(placementId, 1L,
                    "drp:" + placementId + ":1:a1", "fence-p2o9-drop-e2");
            var unknown = ctx.physicalAuthority.commitDropUnknown(placementId, 1L,
                    "drp:" + placementId + ":1:a1");
            long reconcileFencesBefore = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM operation_fences WHERE resource_key = ?",
                    "brk-reconcile:" + placementId + ":1");
            var closed = ctx.physicalAuthority.closePendingAfterDropUnknown(placementId, 1L,
                    "brk-close:" + placementId + ":1:a1", "fence-p2o9-reconcile-e2",
                    ProbeSupport.nowMs(), true);
            String scriptBoundary = ProbeSupport.qString(ctx,
                    "SELECT script_boundary_id FROM break_script_audit WHERE placement_id = ?",
                    placementId);
            checks.add("entry2_close_pending_after_drop_unknown_keeps_old_fence",
                    unknown.branch() == PhysicalBlockAuthority.Branch.UNKNOWN
                            && closed.branch() == PhysicalBlockAuthority.Branch.COMMITTED
                            && reconcileFencesBefore == 0L
                            && "ABORTED_NO_REPLAY_PRE_EXEC".equals(fireStatus(ctx, placementId))
                            && ("brk-close:" + placementId + ":1:a1").equals(scriptBoundary)
                            && "ACTIVE".equals(fenceState(ctx, "fence-p2o9-drop-e2"))
                            && "COMMITTED_AWAITING_ANCHOR".equals(
                                    fenceState(ctx, "fence-p2o9-reconcile-e2")),
                    ProbeSupport.obs("dropUnknownBranch", unknown.branch(),
                            "dropStatus", dropStatus(ctx, placementId),
                            "closeBranch", closed.branch(), "fireStatus",
                            fireStatus(ctx, placementId), "scriptBoundaryId", scriptBoundary,
                            "oldDropFenceState", fenceState(ctx, "fence-p2o9-drop-e2"),
                            "reconcileFenceState", fenceState(ctx, "fence-p2o9-reconcile-e2"),
                            "dropBoundaryAnchorConfirmedSupplied", Boolean.TRUE,
                            "note", "caller-attested precondition per authority entry-2 API"));
            Throwable secondCloseFailure = null;
            try {
                ctx.physicalAuthority.closePendingAfterDropUnknown(placementId, 1L,
                        "brk-close:" + placementId + ":1:a2", "fence-p2o9-reconcile-e2b",
                        ProbeSupport.nowMs(), true);
            } catch (Throwable ex) {
                secondCloseFailure = ex;
            }
            checks.add("entry2_second_close_rejected", secondCloseFailure != null,
                    ProbeSupport.obs("exception", ProbeSupport.err(secondCloseFailure)));
        } catch (Throwable ex) {
            checks.failWithException(
                    "entry2_close_pending_after_drop_unknown_keeps_old_fence",
                    "entry2 subject", ex);
        }

        // Subject 6: unconfirmed drop anchor rejects with no new boundary/fence.
        String placement6 = "pl-p2o9-e2u";
        try {
            WorldCell cell = new WorldCell(world.uuid(), 84, 64, 84);
            ProbeSupport.placeCellFully(ctx, actor, defId, cell, "p2o9-place-e2u", placement6,
                    world.key(), true);
            ctx.physicalAuthority.commitBreakOnce(
                    survivalBreak("p2o9-break-e2u", cell, placement6, actor),
                    ProbeSupport.breakEvidence(cell, "p2o9-break-e2u", actor, 8L));
            ctx.physicalAuthority.advanceDropToSubmitted(placement6, 1L,
                    "drp:" + placement6 + ":1:a1", "fence-p2o9-drop-e2u");
            ctx.physicalAuthority.commitDropUnknown(placement6, 1L,
                    "drp:" + placement6 + ":1:a1");
            Throwable unconfirmedFailure = null;
            try {
                ctx.physicalAuthority.closePendingAfterDropUnknown(placement6, 1L,
                        "brk-close:" + placement6 + ":1:a1", "fence-p2o9-reconcile-e2u",
                        ProbeSupport.nowMs(), false);
            } catch (Throwable ex) {
                unconfirmedFailure = ex;
            }
            String boundaryAfterReject = ProbeSupport.qString(ctx,
                    "SELECT script_boundary_id FROM break_script_audit WHERE placement_id = ?",
                    placement6);
            long reconcileFences = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM operation_fences WHERE resource_key = ?",
                    "brk-reconcile:" + placement6 + ":1");
            checks.add("entry2_unconfirmed_anchor_rejected_no_writes",
                    unconfirmedFailure != null && "PENDING".equals(fireStatus(ctx, placement6))
                            && boundaryAfterReject == null && reconcileFences == 0L,
                    ProbeSupport.obs("exception", ProbeSupport.err(unconfirmedFailure),
                            "fireStatus", fireStatus(ctx, placement6),
                            "scriptBoundaryId", boundaryAfterReject,
                            "reconcileFenceRows", Long.valueOf(reconcileFences)));
            var closed = ctx.physicalAuthority.closePendingAfterDropUnknown(placement6, 1L,
                    "brk-close:" + placement6 + ":1:a1", "fence-p2o9-reconcile-e2u",
                    ProbeSupport.nowMs(), true);
            checks.add("entry2_confirmed_close_succeeds_after_rejection",
                    closed.branch() == PhysicalBlockAuthority.Branch.COMMITTED
                            && "ABORTED_NO_REPLAY_PRE_EXEC".equals(fireStatus(ctx, placement6)),
                    ProbeSupport.obs("branch", closed.branch(), "fireStatus",
                            fireStatus(ctx, placement6)));
        } catch (Throwable ex) {
            checks.failWithException("entry2_unconfirmed_anchor_rejected_no_writes",
                    "entry2 unconfirmed subject", ex);
        }
    }

    /**
     * P2-09 logical delete blocking matrix: one fresh definition per unresolved
     * break_script_audit state (PENDING, BOUNDARY_RESERVED, EXECUTING,
     * UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY) plus related placement fences
     * (drop:*, brk:*, brk-reconcile:*). Each subject is a real
     * BlockLogicalDeleteService.delete attempt that must be rejected without
     * deleting the definition.
     */
    private static void logicalDeleteUnresolvedStatesAndFences(Live ctx, Checks checks,
            String actor, WorldInfo world) {
        String[] labels = {
                "pending_drop_fence",
                "boundary_reserved_brk_fence",
                "executing_brk_fence",
                "unknown_partial_brk_fence",
                "drop_unknown_brk_reconcile_fence"
        };
        for (int i = 0; i < labels.length; i++) {
            String suffix = "s" + (i + 1);
            String defId = "defp209" + suffix;
            String placementId = "pl-p2o9-" + suffix;
            String checkId = "logical_delete_blocked_" + labels[i];
            try {
                ProbeSupport.ensureTextureAndDef(ctx, defId, actor);
                WorldCell cell = new WorldCell(world.uuid(), 120 + i * 4, 64, 120);
                ProbeSupport.placeCellFully(ctx, actor, defId, cell, "p2o9-place-" + suffix,
                        placementId, world.key(), true);
                ctx.physicalAuthority.commitBreakOnce(
                        survivalBreak("p2o9-break-" + suffix, cell, placementId, actor),
                        ProbeSupport.breakEvidence(cell, "p2o9-break-" + suffix, actor, 8L));
                String expectedFire;
                String expectedResKey;
                switch (i) {
                    case 0 -> {
                        ctx.physicalAuthority.advanceDropToSubmitted(placementId, 1L,
                                "drp:" + placementId + ":1:a1",
                                "fence-p2o9-" + suffix + "-drop");
                        expectedFire = "PENDING";
                        expectedResKey = "drop:" + placementId + ":1";
                    }
                    case 1, 2, 3 -> {
                        ctx.physicalAuthority.advanceDropToSubmitted(placementId, 1L,
                                "drp:" + placementId + ":1:a1",
                                "fence-p2o9-" + suffix + "-drop");
                        ctx.physicalAuthority.commitDropObserved(placementId, 1L,
                                "drp:" + placementId + ":1:a1");
                        ctx.physicalAuthority.reserveBreakScriptBoundary(placementId, 1L,
                                "brk:" + placementId + ":1:a1",
                                "fence-p2o9-" + suffix + "-brk", ProbeSupport.nowMs());
                        if (i == 2) {
                            ctx.physicalAuthority.markBreakScriptExecuting(placementId, 1L,
                                    ProbeSupport.nowMs());
                            expectedFire = "EXECUTING";
                        } else if (i == 3) {
                            ctx.physicalAuthority.markBreakScriptExecuting(placementId, 1L,
                                    ProbeSupport.nowMs());
                            ctx.physicalAuthority.markBreakScriptUnknownPartial(placementId, 1L,
                                    ProbeSupport.nowMs());
                            expectedFire = "UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY";
                        } else {
                            expectedFire = "BOUNDARY_RESERVED";
                        }
                        expectedResKey = "brk:" + placementId + ":1";
                    }
                    case 4 -> {
                        ctx.physicalAuthority.advanceDropToSubmitted(placementId, 1L,
                                "drp:" + placementId + ":1:a1",
                                "fence-p2o9-" + suffix + "-drop");
                        ctx.physicalAuthority.commitDropUnknown(placementId, 1L,
                                "drp:" + placementId + ":1:a1");
                        ctx.physicalAuthority.closePendingAfterDropUnknown(placementId, 1L,
                                "brk-close:" + placementId + ":1:a1",
                                "fence-p2o9-" + suffix + "-reconcile",
                                ProbeSupport.nowMs(), true);
                        expectedFire = "ABORTED_NO_REPLAY_PRE_EXEC";
                        expectedResKey = "brk-reconcile:" + placementId + ":1";
                    }
                    default -> throw new IllegalStateException("unexpected subject index " + i);
                }
                long revision = ProbeSupport.qLong(ctx,
                        "SELECT revision FROM block_defs WHERE block_def_id = ?", defId);
                String boundary = "del:" + defId + ":" + revision + ":a1";
                var service = new BlockLogicalDeleteService();
                var blocked = ctx.database.inImmediateTransaction(conn -> service.delete(conn,
                        new BlockLogicalDeleteService.DeleteCommand(defId, "p2o9-dels-" + suffix,
                                boundary, "fence-dels-" + suffix,
                                BlockLogicalDeleteService.ActorKind.CREATOR, actor,
                                Long.valueOf(revision), 0L, ProbeSupport.nowSec(), false)));
                var chk = blocked.check();
                String fire = ProbeSupport.qString(ctx,
                        "SELECT fire_status FROM break_script_audit WHERE placement_id = ?",
                        placementId);
                String drop = dropStatus(ctx, placementId);
                String lifecycle = ProbeSupport.qString(ctx,
                        "SELECT lifecycle_state FROM block_defs WHERE block_def_id = ?", defId);
                String relatedFenceState = ProbeSupport.qString(ctx,
                        "SELECT fence_state FROM operation_fences WHERE resource_key = ?"
                                + " ORDER BY fence_id LIMIT 1", expectedResKey);
                boolean fencePresent = relatedFenceState != null
                        && ("ACTIVE".equals(relatedFenceState)
                            || "COMMITTED_AWAITING_ANCHOR".equals(relatedFenceState));
                boolean stateSpecific;
                if (i == 0) {
                    stateSpecific = "PENDING".equals(fire)
                            && !chk.condition4NoNonterminalDrops()
                            && !chk.condition5NoUnresolvedBreakScripts()
                            && !chk.condition6FenceExclusivityAndRevision()
                            && chk.unresolvedBreakCount() >= 1L
                            && chk.nonterminalDropCount() >= 1L
                            && chk.relatedPlacementFenceCount() >= 1L
                            && fencePresent;
                } else if (i == 4) {
                    stateSpecific = "ABORTED_NO_REPLAY_PRE_EXEC".equals(fire)
                            && "UNKNOWN".equals(drop)
                            && !chk.condition4NoNonterminalDrops()
                            && !chk.condition6FenceExclusivityAndRevision()
                            && chk.relatedPlacementFenceCount() >= 1L
                            && fencePresent;
                } else {
                    stateSpecific = expectedFire.equals(fire)
                            && !chk.condition5NoUnresolvedBreakScripts()
                            && !chk.condition6FenceExclusivityAndRevision()
                            && chk.unresolvedBreakCount() >= 1L
                            && chk.relatedPlacementFenceCount() >= 1L
                            && fencePresent;
                }
                checks.add(checkId,
                        !blocked.deleted() && !chk.allowed()
                                && "ACTIVE".equals(lifecycle) && stateSpecific,
                        ProbeSupport.obs(
                                "defId", defId, "placementId", placementId,
                                "boundaryId", boundary,
                                "deleted", Boolean.valueOf(blocked.deleted()),
                                "lifecycleState", lifecycle,
                                "fireStatus", fire, "expectedFireStatus", expectedFire,
                                "dropStatus", drop,
                                "expectedRelatedResourceKey", expectedResKey,
                                "relatedFenceState", relatedFenceState,
                                "condition4NoNonterminalDrops",
                                Boolean.valueOf(chk.condition4NoNonterminalDrops()),
                                "condition5NoUnresolvedBreakScripts",
                                Boolean.valueOf(chk.condition5NoUnresolvedBreakScripts()),
                                "condition6FenceExclusivityAndRevision",
                                Boolean.valueOf(chk.condition6FenceExclusivityAndRevision()),
                                "nonterminalDropCount", Long.valueOf(chk.nonterminalDropCount()),
                                "unresolvedBreakCount", Long.valueOf(chk.unresolvedBreakCount()),
                                "relatedPlacementFenceCount",
                                Long.valueOf(chk.relatedPlacementFenceCount()),
                                "foreignDefFenceCount", Long.valueOf(chk.foreignDefFenceCount()),
                                "ownDefFenceCount", Long.valueOf(chk.ownDefFenceCount())));
            } catch (Throwable ex) {
                checks.failWithException(checkId, "logical delete unresolved state subject " + suffix, ex);
            }
        }
    }

    private static void logicalDeleteAfterReleaseSubject(Live ctx, Checks checks, String actor,
            WorldInfo world) {
        String defId = "defp209d";
        String placementId = "pl-p2o9-del";
        try {
            ProbeSupport.ensureTextureAndDef(ctx, defId, actor);
            WorldCell cell = new WorldCell(world.uuid(), 100, 64, 100);
            ProbeSupport.placeCellFully(ctx, actor, defId, cell, "p2o9-place-del", placementId,
                    world.key(), true);
            ctx.physicalAuthority.commitBreakOnce(
                    survivalBreak("p2o9-break-del", cell, placementId, actor),
                    ProbeSupport.breakEvidence(cell, "p2o9-break-del", actor, 8L));

            long revision = ProbeSupport.qLong(ctx,
                    "SELECT revision FROM block_defs WHERE block_def_id = ?", defId);
            var service = new BlockLogicalDeleteService();
            String boundary1 = "del:" + defId + ":" + revision + ":a1";
            var blocked = ctx.database.inImmediateTransaction(conn -> service.delete(conn,
                    new BlockLogicalDeleteService.DeleteCommand(defId, "p2o9-del-op1", boundary1,
                            "fence-p2o9-del1", BlockLogicalDeleteService.ActorKind.CREATOR, actor,
                            Long.valueOf(revision), 0L, ProbeSupport.nowSec(), false)));
            String lifecycleAfterBlock = ProbeSupport.qString(ctx,
                    "SELECT lifecycle_state FROM block_defs WHERE block_def_id = ?", defId);
            var blockedCheck = blocked.check();
            checks.add("logical_delete_blocked_by_unresolved_break_and_drop",
                    !blocked.deleted() && !blockedCheck.allowed()
                            && !blockedCheck.condition5NoUnresolvedBreakScripts()
                            && !blockedCheck.condition4NoNonterminalDrops()
                            && "ACTIVE".equals(lifecycleAfterBlock),
                    ProbeSupport.obs("defId", defId, "boundaryId", boundary1,
                            "deleted", Boolean.valueOf(blocked.deleted()),
                            "condition4NoNonterminalDrops",
                            Boolean.valueOf(blockedCheck.condition4NoNonterminalDrops()),
                            "condition5NoUnresolvedBreakScripts",
                            Boolean.valueOf(blockedCheck.condition5NoUnresolvedBreakScripts()),
                            "nonterminalDropCount",
                            Long.valueOf(blockedCheck.nonterminalDropCount()),
                            "unresolvedBreakCount",
                            Long.valueOf(blockedCheck.unresolvedBreakCount()),
                            "lifecycleState", lifecycleAfterBlock,
                            "attemptFenceState", fenceState(ctx, "fence-p2o9-del1")));

            // Resolve audit/drop to terminals, place a second ACTIVE cell, release fences.
            ctx.physicalAuthority.advanceDropToSubmitted(placementId, 1L,
                    "drp:" + placementId + ":1:a1", "fence-p2o9-drop-del");
            ctx.physicalAuthority.commitDropObserved(placementId, 1L,
                    "drp:" + placementId + ":1:a1");
            ctx.physicalAuthority.reserveBreakScriptBoundary(placementId, 1L,
                    "brk:" + placementId + ":1:a1", "fence-p2o9-brk-del", ProbeSupport.nowMs());
            ctx.physicalAuthority.markBreakScriptExecuting(placementId, 1L, ProbeSupport.nowMs());
            ctx.physicalAuthority.denyBreakScriptPostBoundary(placementId, 1L, 0,
                    ProbeSupport.nowMs());
            WorldCell cell2 = new WorldCell(world.uuid(), 101, 64, 100);
            ProbeSupport.placeCellFully(ctx, actor, defId, cell2, "p2o9-place-del2",
                    "pl-p2o9-del2", world.key(), true);
            Map<String, Object> releaseResults = ProbeSupport.obs();
            for (String fenceId : List.of("fence-p2o9-del1", "fence-p2o9-drop-del",
                    "fence-p2o9-brk-del")) {
                String before = fenceState(ctx, fenceId);
                ctx.database.inImmediateTransactionVoid(conn ->
                        ShortFenceGate.releaseCommittedAwaitingAnchor(conn, fenceId, true));
                releaseResults.put(fenceId + ":before", before);
                releaseResults.put(fenceId + ":after", fenceState(ctx, fenceId));
            }
            String boundary2 = "del:" + defId + ":" + revision + ":a2";
            var deleted = ctx.database.inImmediateTransaction(conn -> service.delete(conn,
                    new BlockLogicalDeleteService.DeleteCommand(defId, "p2o9-del-op2", boundary2,
                            "fence-p2o9-del2", BlockLogicalDeleteService.ActorKind.CREATOR, actor,
                            Long.valueOf(revision), 0L, ProbeSupport.nowSec(), false)));
            String lifecycle = ProbeSupport.qString(ctx,
                    "SELECT lifecycle_state FROM block_defs WHERE block_def_id = ?", defId);
            String deletedKind = ProbeSupport.qString(ctx,
                    "SELECT deleted_actor_kind FROM block_defs WHERE block_def_id = ?", defId);
            String deletedBoundary = ProbeSupport.qString(ctx,
                    "SELECT deleted_boundary_id FROM block_defs WHERE block_def_id = ?", defId);
            long pending = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM placed_blocks WHERE block_def_id = ?"
                            + " AND cell_state = 'TOMBSTONE_PENDING'", defId);
            checks.add("logical_delete_after_release_durable_columns",
                    deleted.deleted() && deleted.check().allowed()
                            && "DELETED_TOMBSTONE".equals(lifecycle)
                            && "CREATOR".equals(deletedKind) && boundary2.equals(deletedBoundary)
                            && pending == deleted.tombstonePendingCount() && pending == 1L,
                    merge(ProbeSupport.obs("defId", defId, "boundaryId", boundary2,
                                    "deleted", Boolean.valueOf(deleted.deleted()),
                                    "revisionAfter", Long.valueOf(deleted.revisionAfter()),
                                    "lifecycleState", lifecycle, "deletedActorKind", deletedKind,
                                    "deletedBoundaryId", deletedBoundary,
                                    "tombstonePendingCount",
                                    Long.valueOf(deleted.tombstonePendingCount()),
                                    "pendingRowsInDb", Long.valueOf(pending),
                                    "condition4", Boolean.valueOf(
                                            deleted.check().condition4NoNonterminalDrops()),
                                    "condition5", Boolean.valueOf(
                                            deleted.check().condition5NoUnresolvedBreakScripts()),
                                    "condition6", Boolean.valueOf(
                                            deleted.check().condition6FenceExclusivityAndRevision())),
                            releaseResults));
        } catch (Throwable ex) {
            checks.failWithException("logical_delete_after_release_durable_columns",
                    "logical delete release subject", ex);
        }
    }
}
