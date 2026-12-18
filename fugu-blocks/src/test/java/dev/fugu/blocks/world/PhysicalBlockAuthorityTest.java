package dev.fugu.blocks.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.db.PlayerLineageStore;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.world.BreakBoundaryTransitions.DropStatus;
import dev.fugu.blocks.world.BreakBoundaryTransitions.FireStatus;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PhysicalBlockAuthority: PLACE contract I/II + first-TX atomicity, commitBreakOnce +
 * 3-boundary separation, tombstone stone vs durable block_defs facts, MOVABLE-only piston,
 * pulse closure discipline, 4-class failure separation, and negative-Y .mca section tags.
 */
class PhysicalBlockAuthorityTest {

    @TempDir
    Path tempDir;

    private static final String ACTOR = BlocksDbTestSupport.UUID1;
    private static final String WORLD = BlocksDbTestSupport.WORLD1;
    private static final String WORLD_KEY = "minecraft:overworld";

    // ------------------------------------------------------------ fixtures/helpers

    private record Fixture(
            BlocksDatabase db, RuntimeExecutionGate gate,
            ConfirmedWorldInventory inventory, PhysicalBlockAuthority authority) {
    }

    private Fixture openFixture() throws Exception {
        return openFixture("main");
    }

    private Fixture openFixture(String subdir) throws Exception {
        BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir.resolve(subdir));
        Connection c = db.connection();
        BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
        BlocksDbTestSupport.insertBlockDef(c, "def1");
        BlocksDbTestSupport.exec(c, "UPDATE block_defs SET revision = 1 WHERE block_def_id = 'def1'");
        RuntimeExecutionGate gate = new RuntimeExecutionGate();
        ConfirmedWorldInventory inventory = ConfirmedWorldInventory.emptyAt(1L);
        return new Fixture(db, gate, inventory, new PhysicalBlockAuthority(db, gate, inventory));
    }

    private static EventFlowTimingTuple eventTiming() {
        return new EventFlowTimingTuple(10L, 11L, 1_000L, 12L, 1L, 1_100L, 1_200L,
                MonotonicOrder.of(12L, 1_200L, 1L));
    }

    private static NoEventWithdrawalEvidence withdrawalTiming() {
        return new NoEventWithdrawalEvidence(9L, "admission-tok-1", true, true, true, true,
                BlocksDbTestSupport.SHA_B, MonotonicOrder.of(9L, 900L, 1L));
    }

    private static PlayerPhysicalEvidence placeEvidence(
            WorldCell cell, String intentId, PhysicalEvidence.ProofContract contract,
            TimingEvidence timing) {
        RegionMcaProof proof = contract == PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE
                ? RegionMcaProof.successAfterImage(cell.chunkX(), cell.chunkZ(), 7L, intentId,
                        "minecraft:stone", RegionMcaProof.ObservedProof.allMatchedForTest())
                : RegionMcaProof.noEffectUnmanaged(cell.chunkX(), cell.chunkZ(), "minecraft:air",
                        RegionMcaProof.ObservedProof.allMatchedForTest());
        return new PlayerPhysicalEvidence("PLACE", ACTOR, 1L, 0,
                BlocksDbTestSupport.SHA_B, BlocksDbTestSupport.SHA_C,
                List.of(cell), timing, "dat-proof", List.of(proof), contract,
                timing.order());
    }

    private static PlayerPhysicalEvidence breakEvidence(WorldCell cell, String intentId) {
        EventFlowTimingTuple timing = eventTiming();
        return new PlayerPhysicalEvidence("BREAK", ACTOR, 1L, 1, null, null,
                List.of(cell), timing, null,
                List.of(RegionMcaProof.successAfterImage(
                        cell.chunkX(), cell.chunkZ(), 8L, intentId, "minecraft:air",
                        RegionMcaProof.ObservedProof.allMatchedForTest())),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                timing.order());
    }

    /** PLACE contract-I evidence stamped with an explicit mirror generation (Round 3 tie-in). */
    private static PlayerPhysicalEvidence placeEvidenceWithMirrorGen(
            WorldCell cell, String intentId, long mirrorGen) {
        EventFlowTimingTuple timing = eventTiming();
        return new PlayerPhysicalEvidence("PLACE", ACTOR, 1L, 0,
                BlocksDbTestSupport.SHA_B, BlocksDbTestSupport.SHA_C,
                List.of(cell), timing, "dat-proof",
                List.of(RegionMcaProof.successAfterImage(
                        cell.chunkX(), cell.chunkZ(), mirrorGen, intentId,
                        "minecraft:stone", RegionMcaProof.ObservedProof.allMatchedForTest())),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                timing.order());
    }

    /** BREAK contract-I evidence stamped with an explicit mirror generation (Round 3 tie-in). */
    private static PlayerPhysicalEvidence breakEvidenceWithMirrorGen(
            WorldCell cell, String intentId, long mirrorGen) {
        EventFlowTimingTuple timing = eventTiming();
        return new PlayerPhysicalEvidence("BREAK", ACTOR, 1L, 1, null, null,
                List.of(cell), timing, null,
                List.of(RegionMcaProof.successAfterImage(
                        cell.chunkX(), cell.chunkZ(), mirrorGen, intentId, "minecraft:air",
                        RegionMcaProof.ObservedProof.allMatchedForTest())),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                timing.order());
    }

    private record PlacedCell(WorldCell cell, String placementId) {
    }

    /** Places one cell through the full authority flow and releases its fence after anchor proof. */
    private PlacedCell placeCell(Fixture fx, String intentId, String placementId, int x, int y, int z)
            throws Exception {
        return placeCell(fx, intentId, placementId, x, y, z, true);
    }

    private PlacedCell placeCell(Fixture fx, String intentId, String placementId, int x, int y, int z,
            boolean releaseFenceAfterCommit) throws Exception {
        WorldCell cell = new WorldCell(WORLD, x, y, z);
        PhysicalBlockAuthority.PlaceRequest req = new PhysicalBlockAuthority.PlaceRequest(
                intentId, "phys:" + intentId, ACTOR, "nonce-" + intentId, cell, WORLD_KEY,
                "def1", "expected-v1", "{}", BlocksDbTestSupport.SHA_D, "fence-" + intentId,
                100L, 1_000L);
        PlayerLineageStore.ReservationRow reservation = fx.authority().beginPlace(req);
        fx.authority().markPlaceWorldObservedSubmitted(
                intentId, ACTOR, reservation.reservedGen(), 1_100L);
        PhysicalBlockAuthority.PlacedBlockData placed = new PhysicalBlockAuthority.PlacedBlockData(
                placementId, WORLD_KEY, "def1", 1L, "minecraft:stone", "minecraft:stone", 0, ACTOR);
        fx.authority().commitPlaceCommitted(intentId, placed,
                placeEvidence(cell, intentId, PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                        eventTiming()),
                BlocksDbTestSupport.SHA_D, 1_200L);
        if (releaseFenceAfterCommit) {
            releaseFence(fx, "fence-" + intentId);
        }
        return new PlacedCell(cell, placementId);
    }

    private void releaseFence(Fixture fx, String fenceId) throws Exception {
        fx.authority().releaseFenceAfterAnchorProved(fenceId);
    }

    private static long count(Connection c, String sql, Object... params) throws Exception {
        return BlocksDbTestSupport.count(c, sql, params);
    }

    private static String queryString(Connection c, String sql, Object... params) throws Exception {
        try (var ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            try (var rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    // ------------------------------------------------------------ PLACE

    @Test
    void placeCommitContractIAndFirstTxAtomicityWithNonSubtractingInventory() throws Exception {
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            // Pre-confirmed unrelated cell at anchor 1: must survive every reservation (non-subtraction).
            ConfirmedWorldInventory.ConfirmedCell other = ConfirmedWorldInventory.ConfirmedCell.of(
                    new WorldCell(WORLD, 40, 64, 40), "pl-other", 1L, "def1", 1L);
            fx.inventory().applyCommittedDelta(Set.of(other), Set.of());
            String digestBefore = fx.inventory().worldIndependentDigest();

            WorldCell cell = new WorldCell(WORLD, 3, 64, 3);
            PhysicalBlockAuthority.PlaceRequest req = new PhysicalBlockAuthority.PlaceRequest(
                    "intent-1", "phys:intent-1", ACTOR, "nonce-1", cell, WORLD_KEY, "def1",
                    "expected-v1", "{}", BlocksDbTestSupport.SHA_D, "fence-1", 100L, 1_000L);
            PlayerLineageStore.ReservationRow reservation = fx.authority().beginPlace(req);
            // First-ever PLACE: parent generation row (next=2,min=0) + reservation gen 1 atomically.
            assertEquals(1L, reservation.reservedGen());
            PlayerLineageStore.GenerationRow generation =
                    PlayerLineageStore.findGeneration(c, ACTOR).orElseThrow();
            assertEquals(2L, generation.nextAllocGen());
            assertEquals(0L, generation.minCommittedGen());
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM placed_block_intents WHERE intent_id = 'intent-1' AND intent_state = 'RESERVED'"));
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = 'intent-1'"));
            assertEquals("ACTIVE", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-1'"));
            // Taking the reservation did NOT subtract the confirmed inventory.
            assertEquals(1, fx.inventory().size());
            assertTrue(fx.inventory().contains(other));
            assertEquals(digestBefore, fx.inventory().worldIndependentDigest());

            // WORLD_OBSERVED + RESERVED->SUBMITTED move together.
            fx.authority().markPlaceWorldObservedSubmitted("intent-1", ACTOR, 1L, 1_100L);
            assertEquals("WORLD_OBSERVED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-1'"));
            assertEquals("SUBMITTED", PlayerLineageStore.findReservation(c, ACTOR, 1L).orElseThrow().reservationState());

            PhysicalBlockAuthority.PlacedBlockData placed = new PhysicalBlockAuthority.PlacedBlockData(
                    "pl-1", WORLD_KEY, "def1", 1L, "minecraft:stone", "minecraft:stone", 0, ACTOR);
            var result = fx.authority().commitPlaceCommitted("intent-1", placed,
                    placeEvidence(cell, "intent-1", PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                            eventTiming()),
                    BlocksDbTestSupport.SHA_D, 1_200L);
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED, result.branch());
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-1'"));
            assertEquals("COMMITTED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-1'"));
            assertEquals("COMMITTED", PlayerLineageStore.findReservation(c, ACTOR, 1L).orElseThrow().reservationState());
            assertEquals(1L, PlayerLineageStore.findGeneration(c, ACTOR).orElseThrow().minCommittedGen());
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = 'intent-1'"));
            assertEquals("COMMITTED_AWAITING_ANCHOR", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-1'"));
            assertTrue(fx.inventory().containsCell(cell));
            assertTrue(fx.inventory().contains(other)); // delta added, never subtracted others
            assertEquals(2, fx.inventory().size());
        }
    }

    @Test
    void placeAbortContractIINeverPromotesGenerationOrInventory() throws Exception {
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            ConfirmedWorldInventory.ConfirmedCell other = ConfirmedWorldInventory.ConfirmedCell.of(
                    new WorldCell(WORLD, 40, 64, 40), "pl-other", 1L, "def1", 1L);
            fx.inventory().applyCommittedDelta(Set.of(other), Set.of());
            String digestBefore = fx.inventory().worldIndependentDigest();

            // (a) Withdrawal-won abort: NoEventWithdrawalEvidence timing, contract II proof.
            WorldCell cell = new WorldCell(WORLD, 5, 64, 5);
            fx.authority().beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                    "intent-a", "phys:intent-a", ACTOR, "nonce-a", cell, WORLD_KEY, "def1",
                    "expected-v1", "{}", BlocksDbTestSupport.SHA_D, "fence-a", 100L, 1_000L));
            var aborted = fx.authority().abortPlace("intent-a",
                    placeEvidence(cell, "intent-a", PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE,
                            withdrawalTiming()),
                    1_100L);
            assertEquals(PhysicalBlockAuthority.Branch.ABORTED, aborted.branch());
            assertEquals("ABORTED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-a'"));
            assertEquals("NO_EFFECT", PlayerLineageStore.findReservation(c, ACTOR, 1L).orElseThrow().reservationState());
            PlayerLineageStore.GenerationRow generation =
                    PlayerLineageStore.findGeneration(c, ACTOR).orElseThrow();
            assertEquals(0L, generation.minCommittedGen(), "ABORTED must never promote min_committed_gen");
            assertEquals(2L, generation.nextAllocGen(), "burned generation stays burned");
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM placed_blocks"));
            assertEquals(digestBefore, fx.inventory().worldIndependentDigest());
            assertEquals(1, fx.inventory().size());
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = 'intent-a'"));
            assertEquals("COMMITTED_AWAITING_ANCHOR", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-a'"));

            // (b) HIGHEST-rejected abort: real EventFlowTimingTuple with contract-II proof.
            WorldCell cell2 = new WorldCell(WORLD, 6, 64, 6);
            fx.authority().beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                    "intent-b", "phys:intent-b", ACTOR, "nonce-b", cell2, WORLD_KEY, "def1",
                    "expected-v1", "{}", BlocksDbTestSupport.SHA_D, "fence-b", 100L, 1_000L));
            fx.authority().abortPlace("intent-b",
                    placeEvidence(cell2, "intent-b", PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE,
                            eventTiming()),
                    1_100L);
            assertEquals("NO_EFFECT", PlayerLineageStore.findReservation(c, ACTOR, 2L).orElseThrow().reservationState());
            assertEquals(0L, PlayerLineageStore.findGeneration(c, ACTOR).orElseThrow().minCommittedGen());
        }
    }

    @Test
    void contractIMismatchIsRejectedBeforeAnyWrite() throws Exception {
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = new WorldCell(WORLD, 7, 64, 7);
            fx.authority().beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                    "intent-1", "phys:intent-1", ACTOR, "nonce-1", cell, WORLD_KEY, "def1",
                    "expected-v1", "{}", BlocksDbTestSupport.SHA_D, "fence-1", 100L, 1_000L));
            PhysicalBlockAuthority.PlacedBlockData placed = new PhysicalBlockAuthority.PlacedBlockData(
                    "pl-1", WORLD_KEY, "def1", 1L, "minecraft:stone", "minecraft:stone", 0, ACTOR);
            PlayerPhysicalEvidence noEffect = placeEvidence(cell, "intent-1",
                    PhysicalEvidence.ProofContract.NO_EFFECT_PRE_IMAGE, withdrawalTiming());
            assertThrows(IllegalArgumentException.class, () ->
                    fx.authority().commitPlaceCommitted("intent-1", placed, noEffect,
                            BlocksDbTestSupport.SHA_D, 1_100L));
            PlayerPhysicalEvidence success = placeEvidence(cell, "intent-1",
                    PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, eventTiming());
            assertThrows(IllegalArgumentException.class, () ->
                    fx.authority().abortPlace("intent-1", success, 1_100L));
            // Rejected before any write: intent/reservation/fence untouched.
            assertEquals("RESERVED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-1'"));
            assertEquals("RESERVED", PlayerLineageStore.findReservation(c, ACTOR, 1L).orElseThrow().reservationState());
            assertEquals("ACTIVE", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-1'"));
        }
    }

    // ------------------------------------------------------------ BREAK three boundaries

    @Test
    void breakOnceSkipTerminatesAtBoundary1AndDoubleBreakRejected() throws Exception {
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = placeCell(fx, "intent-place", "pl-break", 3, 64, 3);
            PhysicalBlockAuthority.BreakRequest req = new PhysicalBlockAuthority.BreakRequest(
                    "intent-break", "phys:intent-break", placedCell.cell(), "pl-break", 1L,
                    "fence-break", "{}", null, ACTOR,
                    PhysicalBlockAuthority.DropMode.CREATIVE_NO_DROP, 100L, 2_000L);
            var result = fx.authority().commitBreakOnce(req, breakEvidence(placedCell.cell(), "intent-break"));
            assertEquals(DropStatus.SKIP, result.dropStatus());
            assertEquals(FireStatus.NOT_ELIGIBLE_PRE_BOUNDARY, result.fireStatus());
            assertTrue(result.boundary1Terminal(), "SKIP/NOT_ELIGIBLE terminates at boundary 1");
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM drop_ledger WHERE placement_id = 'pl-break'"
                    + " AND status = 'SKIP' AND drop_boundary_id IS NULL"));
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM break_script_audit WHERE placement_id = 'pl-break'"
                    + " AND fire_status = 'NOT_ELIGIBLE_PRE_BOUNDARY' AND script_boundary_id IS NULL"));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-break'"));
            assertFalse(fx.inventory().containsCell(placedCell.cell()));
            assertEquals("COMMITTED_AWAITING_ANCHOR", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-break'"));

            // commitBreakOnce is single-shot: the placed row is gone, a second break fails.
            PhysicalBlockAuthority.BreakRequest again = new PhysicalBlockAuthority.BreakRequest(
                    "intent-break-2", "phys:intent-break-2", placedCell.cell(), "pl-break", 1L,
                    "fence-break-2", "{}", null, ACTOR,
                    PhysicalBlockAuthority.DropMode.CREATIVE_NO_DROP, 100L, 2_100L);
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().commitBreakOnce(again, breakEvidence(placedCell.cell(), "intent-break-2")));

            // Terminal states never rewrite (single-writer table).
            assertFalse(BreakBoundaryTransitions.canTransitionDrop(DropStatus.SKIP, DropStatus.PENDING));
            assertFalse(BreakBoundaryTransitions.canTransitionFire(
                    FireStatus.NOT_ELIGIBLE_PRE_BOUNDARY, FireStatus.PENDING));
            assertThrows(IllegalStateException.class, () ->
                    BreakBoundaryTransitions.assertFireTransition(
                            FireStatus.FIRED, FireStatus.PENDING));
        }
    }

    @Test
    void placeBreakAdvanceChunkMirrorMonotonicallyAcrossConsecutiveCycles() throws Exception {
        // Round 3 lane tie-in: PaperBlockEventAdapter stamps freshMirrorGen = DB current + 1
        // into the chunk PDC and proves it in .mca (contract I). commitPlaceCommitted /
        // commitBreakOnce must advance chunk_sync_meta.mirror_gen to that proved generation
        // in the committing TX; otherwise DB stays at genesis 0 and a second place/break
        // on the same chunk re-stamps generation 1. Two full place->break cycles on one
        // cell must therefore read mirror_gen 0 -> 1 (place) -> 2 (break) -> 3 -> 4.
        Fixture fx = openFixture("mirror-monotonic");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = new WorldCell(WORLD, 3, 64, 3);
            assertEquals(java.util.Optional.of(0L), fx.authority().currentMirrorGen(cell),
                    "first-ever chunk starts at genesis generation 0");
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM chunk_sync_meta"));

            long expectedGen = 0L;
            for (int cycle = 1; cycle <= 2; cycle++) {
                String placeIntent = "intent-mono-place-" + cycle;
                String placementId = "pl-mono-" + cycle;
                long placeGen = expectedGen + 1;
                PlayerLineageStore.ReservationRow reservation = fx.authority().beginPlace(
                        new PhysicalBlockAuthority.PlaceRequest(
                                placeIntent, "phys:" + placeIntent, ACTOR, "nonce-" + placeIntent,
                                cell, WORLD_KEY, "def1", "expected-v1", "{}",
                                BlocksDbTestSupport.SHA_D, "fence-" + placeIntent, 100L,
                                1_000L + 100L * cycle));
                fx.authority().markPlaceWorldObservedSubmitted(
                        placeIntent, ACTOR, reservation.reservedGen(), 1_010L + 100L * cycle);
                fx.authority().commitPlaceCommitted(placeIntent,
                        new PhysicalBlockAuthority.PlacedBlockData(
                                placementId, WORLD_KEY, "def1", 1L, "minecraft:stone",
                                "minecraft:stone", 0, ACTOR),
                        placeEvidenceWithMirrorGen(cell, placeIntent, placeGen),
                        BlocksDbTestSupport.SHA_D, 1_020L + 100L * cycle);
                expectedGen = placeGen;
                assertEquals(expectedGen, count(c, "SELECT mirror_gen FROM chunk_sync_meta"
                                + " WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0", WORLD),
                        "cycle " + cycle + " place must advance mirror_gen to the proved gen");
                assertEquals(java.util.Optional.of(expectedGen),
                        fx.authority().currentMirrorGen(cell));
                fx.authority().releaseFenceAfterAnchorProved("fence-" + placeIntent);

                String breakIntent = "intent-mono-break-" + cycle;
                long breakGen = expectedGen + 1;
                fx.authority().commitBreakOnce(
                        new PhysicalBlockAuthority.BreakRequest(
                                breakIntent, "phys:" + breakIntent, cell, placementId, 1L,
                                "fence-" + breakIntent, "{}", null, ACTOR,
                                PhysicalBlockAuthority.DropMode.CREATIVE_NO_DROP, 100L,
                                2_000L + 100L * cycle),
                        breakEvidenceWithMirrorGen(cell, breakIntent, breakGen));
                expectedGen = breakGen;
                assertEquals(expectedGen, count(c, "SELECT mirror_gen FROM chunk_sync_meta"
                                + " WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0", WORLD),
                        "cycle " + cycle + " break must advance mirror_gen to the proved gen");
                assertEquals(java.util.Optional.of(expectedGen),
                        fx.authority().currentMirrorGen(cell));
                fx.authority().releaseFenceAfterAnchorProved("fence-" + breakIntent);
            }
            assertEquals(4L, expectedGen, "two place->break cycles advance 0 -> 1 -> 2 -> 3 -> 4");
            assertFalse(fx.gate().isHalted(), "monotonic mirror advances must never HALT");
        }
    }

    @Test
    void breakDropBoundary2ThenScriptBoundary3DenyPostBoundary() throws Exception {
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = placeCell(fx, "intent-place", "pl-b2", 4, 64, 4);
            PhysicalBlockAuthority.BreakRequest req = new PhysicalBlockAuthority.BreakRequest(
                    "intent-break", "phys:intent-break", placedCell.cell(), "pl-b2", 1L,
                    "fence-break", "{}", "{\"tool\":\"pickaxe\"}", ACTOR,
                    PhysicalBlockAuthority.DropMode.SURVIVAL_DROP, 100L, 2_000L);
            var b1 = fx.authority().commitBreakOnce(req, breakEvidence(placedCell.cell(), "intent-break"));
            assertEquals(DropStatus.PENDING, b1.dropStatus());
            assertEquals(FireStatus.PENDING, b1.fireStatus());
            assertFalse(b1.boundary1Terminal());

            // Boundary 3 must not start before boundary 2 is OBSERVED.
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().reserveBreakScriptBoundary("pl-b2", 1L, "brk:pl-b2:1:a1", "fence-brk", 2_500L));

            fx.authority().advanceDropToSubmitted("pl-b2", 1L, "drp:pl-b2:1:a1", "fence-drop");
            assertEquals("SUBMITTED", queryString(c,
                    "SELECT status FROM drop_ledger WHERE placement_id = 'pl-b2'"));
            var observed = fx.authority().commitDropObserved("pl-b2", 1L, "drp:pl-b2:1:a1");
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED, observed.branch());
            assertEquals("OBSERVED", queryString(c,
                    "SELECT status FROM drop_ledger WHERE placement_id = 'pl-b2'"));
            assertEquals("COMMITTED_AWAITING_ANCHOR", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-drop'"));

            fx.authority().reserveBreakScriptBoundary("pl-b2", 1L, "brk:pl-b2:1:a1", "fence-brk", 2_600L);
            assertEquals("BOUNDARY_RESERVED", queryString(c,
                    "SELECT fire_status FROM break_script_audit WHERE placement_id = 'pl-b2'"));
            assertEquals("brk:pl-b2:1:a1", queryString(c,
                    "SELECT script_boundary_id FROM break_script_audit WHERE placement_id = 'pl-b2'"));

            // Re-authorization denial: 0 actions, terminal DENIED_POST_BOUNDARY, fence awaits anchor.
            fx.authority().denyBreakScriptPostBoundary("pl-b2", 1L, 0, 2_700L);
            assertEquals("DENIED_POST_BOUNDARY", queryString(c,
                    "SELECT fire_status FROM break_script_audit WHERE placement_id = 'pl-b2'"));
            assertEquals("COMMITTED_AWAITING_ANCHOR", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-brk'"));
            // Terminal: no further transition is permitted by the table.
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().markBreakScriptExecuting("pl-b2", 1L, 2_800L));
        }
    }

    @Test
    void dropUnknownEntry2ReconcilerKeepsOldDropFence() throws Exception {
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = placeCell(fx, "intent-place", "pl-b3", 5, 64, 5);
            fx.authority().commitBreakOnce(new PhysicalBlockAuthority.BreakRequest(
                    "intent-break", "phys:intent-break", placedCell.cell(), "pl-b3", 1L,
                    "fence-break", "{}", "{}", ACTOR,
                    PhysicalBlockAuthority.DropMode.SURVIVAL_DROP, 100L, 2_000L),
                    breakEvidence(placedCell.cell(), "intent-break"));
            fx.authority().advanceDropToSubmitted("pl-b3", 1L, "drp:pl-b3:1:a1", "fence-drop");
            var unknown = fx.authority().commitDropUnknown("pl-b3", 1L, "drp:pl-b3:1:a1");
            assertEquals(PhysicalBlockAuthority.FailureKind.UNKNOWN_INTENT_COMMITTED, unknown.failureKind());
            assertEquals("ACTIVE", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-drop'"),
                    "UNKNOWN drop keeps its fence ACTIVE");

            var closed = fx.authority().closePendingAfterDropUnknown(
                    "pl-b3", 1L, "brk-close:pl-b3:1:a1", "fence-reconcile", 2_900L, true);
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED, closed.branch());
            assertEquals("ABORTED_NO_REPLAY_PRE_EXEC", queryString(c,
                    "SELECT fire_status FROM break_script_audit WHERE placement_id = 'pl-b3'"));
            assertEquals("brk-close:pl-b3:1:a1", queryString(c,
                    "SELECT script_boundary_id FROM break_script_audit WHERE placement_id = 'pl-b3'"));
            // The old drop fence is untouched by the reconciler (VM never entered).
            assertEquals("ACTIVE", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-drop'"));
            assertEquals("COMMITTED_AWAITING_ANCHOR", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-reconcile'"));
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().closePendingAfterDropUnknown(
                            "pl-b3", 1L, "brk-close:pl-b3:1:a2", "fence-reconcile-2", 3_000L, true));
        }
    }

    // ------------------------------------------------------------ tombstone

    @Test
    void tombstoneStoneMatchesDurableBlockDefsFacts() throws Exception {
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = placeCell(fx, "intent-place", "pl-tomb", 3, 64, 3);
            // Definition-deletion TX facts (durable block_defs columns are the only source).
            BlocksDbTestSupport.exec(c, "UPDATE block_defs SET lifecycle_state = 'DELETED_TOMBSTONE',"
                    + " deleted_actor_kind = 'CREATOR', deleted_boundary_id = 'del-boundary-1'"
                    + " WHERE block_def_id = 'def1'");
            BlocksDbTestSupport.exec(c,
                    "UPDATE placed_blocks SET cell_state = 'TOMBSTONE_PENDING' WHERE placement_id = 'pl-tomb'");
            fx.inventory().beginAttempt("seed"); // no-op marker; inventory still holds the cell
            // P1-2: place already created the genesis chunk_sync_meta row; preset its gens.
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET world_key = ?, chunk_gen = 3,"
                    + " mirror_gen = 3, content_version = 1 WHERE world_uuid = ?"
                    + " AND chunk_x = 0 AND chunk_z = 0", WORLD_KEY, WORLD);

            fx.authority().beginTombstoneStone(new PhysicalBlockAuthority.TombstoneRequest(
                    "intent-stone", "stone:intent-stone", placedCell.cell(), "pl-tomb", 1L, "def1",
                    "fence-stone", "{}", "expected-v1", 100L, 3_000L));

            TombstoneStoneEvidence wrongActor = new TombstoneStoneEvidence(
                    "def1", 1L, "DELETED_TOMBSTONE", TombstoneStoneEvidence.DeleteAuditActorKind.ADMIN,
                    "del-boundary-1", placedCell.cell(), "pl-tomb", 1L,
                    new TombstoneStoneEvidence.PreExecutionProof(
                            "minecraft:stone", "minecraft:stone", 3L, "TOMBSTONE_PENDING", 0),
                    new TombstoneStoneEvidence.PostExecutionProof(
                            "minecraft:stone", 4L, true, true),
                    MonotonicOrder.of(30L, 3_000L, 3L));
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().commitTombstoneStone("intent-stone", wrongActor, 3_100L),
                    "ADMIN evidence must not match the durable CREATOR deletion fact");
            // Rolled back: row and intent untouched by the rejected finalize.
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-tomb'"));

            TombstoneStoneEvidence evidence = new TombstoneStoneEvidence(
                    "def1", 1L, "DELETED_TOMBSTONE", TombstoneStoneEvidence.DeleteAuditActorKind.CREATOR,
                    "del-boundary-1", placedCell.cell(), "pl-tomb", 1L,
                    new TombstoneStoneEvidence.PreExecutionProof(
                            "minecraft:stone", "minecraft:stone", 3L, "TOMBSTONE_PENDING", 0),
                    new TombstoneStoneEvidence.PostExecutionProof(
                            "minecraft:stone", 4L, true, true),
                    MonotonicOrder.of(30L, 3_000L, 3L));
            var result = fx.authority().commitTombstoneStone("intent-stone", evidence, 3_100L);
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED, result.branch());
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-tomb'"));
            assertEquals(4L, count(c, "SELECT mirror_gen FROM chunk_sync_meta"
                    + " WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0", WORLD));
            assertEquals("COMMITTED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-stone'"));
            assertFalse(fx.inventory().containsCell(placedCell.cell()));
        }
    }

    /** Round 4 P2-1 fixture: one TOMBSTONE_PENDING cell backed by durable DELETED facts. */
    private PlacedCell setupTombstonePendingCell(Fixture fx, String placementId, int x) throws Exception {
        PlacedCell placedCell = placeCell(fx, "intent-place-" + placementId, placementId, x, 64, x);
        Connection c = fx.db().connection();
        BlocksDbTestSupport.exec(c, "UPDATE block_defs SET lifecycle_state = 'DELETED_TOMBSTONE',"
                + " deleted_actor_kind = 'CREATOR', deleted_boundary_id = 'del-boundary-1'"
                + " WHERE block_def_id = 'def1'");
        BlocksDbTestSupport.exec(c,
                "UPDATE placed_blocks SET cell_state = 'TOMBSTONE_PENDING' WHERE placement_id = ?",
                placementId);
        BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET world_key = ?, chunk_gen = 3,"
                + " mirror_gen = 3, content_version = 1 WHERE world_uuid = ?"
                + " AND chunk_x = 0 AND chunk_z = 0", WORLD_KEY, WORLD);
        return placedCell;
    }

    private static TombstoneStoneEvidence tombstoneEvidence(WorldCell cell, String placementId) {
        return new TombstoneStoneEvidence(
                "def1", 1L, "DELETED_TOMBSTONE", TombstoneStoneEvidence.DeleteAuditActorKind.CREATOR,
                "del-boundary-1", cell, placementId, 1L,
                new TombstoneStoneEvidence.PreExecutionProof(
                        "minecraft:stone", "minecraft:stone", 3L, "TOMBSTONE_PENDING", 0),
                new TombstoneStoneEvidence.PostExecutionProof(
                        "minecraft:stone", 4L, true, true),
                MonotonicOrder.of(30L, 3_000L, 3L));
    }

    @Test
    void tombstoneAbortBeforePhysicalEffectFreesCellForSuccessfulRetry() throws Exception {
        // Round 4 P2-1: a beginTombstoneStone whose physical effect never ran must close
        // deterministically (ABORTED + reservations deleted + fence RELEASED) so the same
        // cell can be begun and committed again with no PK/fence conflict.
        Fixture fx = openFixture("tombstone-abort-retry");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = setupTombstonePendingCell(fx, "pl-tomb-abort", 3);
            fx.authority().beginTombstoneStone(new PhysicalBlockAuthority.TombstoneRequest(
                    "intent-stone-1", "stone:intent-stone-1", placedCell.cell(), "pl-tomb-abort", 1L,
                    "def1", "fence-stone-1", "{}", "expected-v1", 100L, 3_000L));
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM cell_reservations"
                    + " WHERE intent_id = 'intent-stone-1'"));
            assertEquals("ACTIVE", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-stone-1'"));

            fx.authority().abortTombstoneStoneBeforePhysicalEffect(
                    "intent-stone-1", "simulated pre-effect failure");

            assertEquals("ABORTED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-stone-1'"));
            String abortEvidence = queryString(c,
                    "SELECT evidence_json FROM placed_block_intents WHERE intent_id = 'intent-stone-1'");
            assertTrue(abortEvidence != null && abortEvidence.contains("simulated pre-effect failure"),
                    String.valueOf(abortEvidence));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM cell_reservations"
                    + " WHERE intent_id = 'intent-stone-1'"));
            assertEquals("RELEASED", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-stone-1'"));
            assertFalse(fx.inventory().inFlightAttemptIds().contains("intent-stone-1"),
                    "abort must end the in-flight attempt after commit");
            // No physical effect happened: the TOMBSTONE_PENDING row is untouched.
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-tomb-abort'"));
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().abortTombstoneStoneBeforePhysicalEffect(
                            "intent-stone-1", "second abort"));

            // Retry on the same cell: no reservation PK or short-fence clash.
            fx.authority().beginTombstoneStone(new PhysicalBlockAuthority.TombstoneRequest(
                    "intent-stone-2", "stone:intent-stone-2", placedCell.cell(), "pl-tomb-abort", 1L,
                    "def1", "fence-stone-2", "{}", "expected-v1", 100L, 3_100L));
            var result = fx.authority().commitTombstoneStone(
                    "intent-stone-2", tombstoneEvidence(placedCell.cell(), "pl-tomb-abort"), 3_200L);
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED, result.branch());
            assertEquals("COMMITTED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-stone-2'"));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-tomb-abort'"));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM cell_reservations"
                    + " WHERE intent_id = 'intent-stone-2'"));
            assertFalse(fx.inventory().containsCell(placedCell.cell()));
        }
    }

    @Test
    void tombstoneUnknownAfterPhysicalEffectRetainsReservationAndActiveFence() throws Exception {
        // Round 4 P2-1: once the physical effect may have started, the only honest terminal
        // is UNKNOWN, which (like markPulseUnknown) retains reservations + ACTIVE fence.
        Fixture fx = openFixture("tombstone-unknown");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = setupTombstonePendingCell(fx, "pl-tomb-unknown", 4);
            fx.authority().beginTombstoneStone(new PhysicalBlockAuthority.TombstoneRequest(
                    "intent-stone-u", "stone:intent-stone-u", placedCell.cell(), "pl-tomb-unknown", 1L,
                    "def1", "fence-stone-u", "{}", "expected-v1", 100L, 3_000L));

            fx.authority().markTombstoneStoneUnknown(
                    "intent-stone-u", "simulated post-effect failure");

            assertEquals("UNKNOWN", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-stone-u'"));
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM cell_reservations"
                    + " WHERE intent_id = 'intent-stone-u'"),
                    "UNKNOWN must retain the cell reservation");
            assertEquals("ACTIVE", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-stone-u'"),
                    "UNKNOWN must retain the ACTIVE fence");
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-tomb-unknown'"),
                    "UNKNOWN never deletes the placed row");
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().markTombstoneStoneUnknown("intent-stone-u", "second unknown"));
        }
    }

    // ------------------------------------------------------------ piston / explosions

    @Test
    void pistonMovableOnlyWithSelfReservationAndExplosionProtection() throws Exception {
        // Pure decisions first (no DB): MOVABLE+exact self-reservation is the only allowance.
        WorldCell a = new WorldCell(WORLD, 10, 64, 10);
        WorldCell b = new WorldCell(WORLD, 11, 64, 10);
        var movable = PistonProtection.CellFact.custom(a, BlockPistonPolicy.MOVABLE);
        var breakOnPush = PistonProtection.CellFact.custom(a, BlockPistonPolicy.BREAK_ON_PUSH);
        var immovable = PistonProtection.CellFact.custom(a, BlockPistonPolicy.IMMOVABLE);
        assertEquals(PistonProtection.PistonDecision.ALLOW_MOVE,
                PistonProtection.evaluatePistonBegin(List.of(movable)));
        assertEquals(PistonProtection.PistonDecision.PROTECT_CANCEL,
                PistonProtection.evaluatePistonBegin(List.of(breakOnPush)));
        assertEquals(PistonProtection.PistonDecision.PROTECT_CANCEL,
                PistonProtection.evaluatePistonBegin(List.of(immovable, movable)));
        assertEquals(PistonProtection.PistonDecision.ALLOW_MOVE,
                PistonProtection.evaluatePistonContinue(List.of(movable), 1, true));
        assertEquals(PistonProtection.PistonDecision.PROTECT_CANCEL,
                PistonProtection.evaluatePistonContinue(List.of(movable), 0, true));
        assertEquals(PistonProtection.PistonDecision.PROTECT_CANCEL,
                PistonProtection.evaluatePistonContinue(List.of(movable), 2, true));
        assertEquals(PistonProtection.PistonDecision.PROTECT_CANCEL,
                PistonProtection.evaluatePistonContinue(List.of(movable), 1, false));

        // Explosions/natural physics: protect all custom+unknown cells; partial impossibility cancels all.
        var removable = PistonProtection.evaluateNaturalPhysics(List.of(
                new PistonProtection.NaturalCellFact(a, true, false, true),
                new PistonProtection.NaturalCellFact(b, false, false, true)));
        assertEquals(PistonProtection.NaturalDecisionKind.PROTECT_CELLS, removable.kind());
        assertEquals(List.of(a), removable.protectedCells());
        var impossible = PistonProtection.evaluateNaturalPhysics(List.of(
                new PistonProtection.NaturalCellFact(a, true, false, false)));
        assertEquals(PistonProtection.NaturalDecisionKind.CANCEL_WHOLE_EVENT, impossible.kind());
        assertTrue(impossible.cancelsWholeEvent());

        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = placeCell(fx, "intent-place", "pl-piston", 10, 64, 10);
            WorldCell to = new WorldCell(WORLD, 11, 64, 10);
            PhysicalBlockAuthority.PistonCellMove move = new PhysicalBlockAuthority.PistonCellMove(
                    placedCell.cell(), to, "pl-piston", 1L, "def1", 1L, "minecraft:stone",
                    "minecraft:stone", 0, BlockPistonPolicy.MOVABLE);
            PhysicalBlockAuthority.PistonMoveRequest req = new PhysicalBlockAuthority.PistonMoveRequest(
                    "intent-piston", "phys:intent-piston", new WorldCell(WORLD, 9, 64, 10), "EAST",
                    UnmannedPistonEvidence.ActionKind.EXTEND, 5L, "{}", List.of(move),
                    "fence-piston", "{}", 100L, 4_000L);
            fx.authority().beginPistonMove(req);
            // P-2 #6: mirror update is a monotonic CAS on an existing meta row (9 > 7).
            // P1-2: place already created the genesis chunk_sync_meta row; preset its gens.
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET world_key = ?, chunk_gen = 3,"
                    + " mirror_gen = 7, content_version = 1 WHERE world_uuid = ?"
                    + " AND chunk_x = 0 AND chunk_z = 0", WORLD_KEY, WORLD);
            assertEquals(2L, count(c, "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = 'intent-piston'"),
                    "source+destination cells are both reserved");
            assertEquals(2L, count(c, "SELECT COUNT(*) FROM intent_cells WHERE intent_id = 'intent-piston'"));

            UnmannedPistonEvidence evidence = new UnmannedPistonEvidence(
                    WORLD, 9, 64, 10, "EAST", UnmannedPistonEvidence.ActionKind.EXTEND, 5L,
                    "phys:intent-piston", List.of(placedCell.cell()), List.of(to), eventTiming(),
                    List.of(RegionMcaProof.successAfterImage(0, 0, 9L, "intent-piston",
                            "minecraft:stone", RegionMcaProof.ObservedProof.allMatchedForTest())),
                    PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                    MonotonicOrder.of(40L, 4_000L, 5L));
            var result = fx.authority().commitPistonMove("intent-piston", List.of(move), evidence, 4_100L);
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED, result.branch());
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-piston'"
                    + " AND x = 10"));
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-piston'"
                    + " AND x = 11"));
            assertFalse(fx.inventory().containsCell(placedCell.cell()));
            assertTrue(fx.inventory().containsCell(to));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = 'intent-piston'"));

            // BREAK_ON_PUSH begin is rejected outright in Wave 2 unmanned moves.
            WorldCell from2 = new WorldCell(WORLD, 11, 64, 10);
            WorldCell to2 = new WorldCell(WORLD, 12, 64, 10);
            PhysicalBlockAuthority.PistonMoveRequest badReq = new PhysicalBlockAuthority.PistonMoveRequest(
                    "intent-piston-bad", "phys:intent-piston-bad", new WorldCell(WORLD, 9, 64, 10),
                    "EAST", UnmannedPistonEvidence.ActionKind.EXTEND, 6L, "{}",
                    List.of(new PhysicalBlockAuthority.PistonCellMove(from2, to2, "pl-piston", 1L,
                            "def1", 1L, "minecraft:stone", "minecraft:stone", 0,
                            BlockPistonPolicy.BREAK_ON_PUSH)),
                    "fence-piston-bad", "{}", 100L, 4_200L);
            assertThrows(IllegalArgumentException.class, () -> fx.authority().beginPistonMove(badReq));
        }
    }

    @Test
    void chainedPistonPushDeduplicatesSharedCellAndCommitsBothBlocks() throws Exception {
        // Round 2 N-1: A->B, B->C shares cell B. intent_cells must hold B once
        // (destination spec wins), reservations must match the distinct count, the
        // two-phase row move must not collide at B, and the single chunk mirror must
        // advance exactly once even though two per-move proofs name the same chunk.
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell a = placeCell(fx, "intent-place-a", "pl-chain-a", 10, 64, 10);
            PlacedCell b = placeCell(fx, "intent-place-b", "pl-chain-b", 11, 64, 10);
            WorldCell destB = new WorldCell(WORLD, 11, 64, 10);
            WorldCell destC = new WorldCell(WORLD, 12, 64, 10);
            var moveA = new PhysicalBlockAuthority.PistonCellMove(
                    a.cell(), destB, "pl-chain-a", 1L, "def1", 1L, "minecraft:stone",
                    "minecraft:stone", 0, BlockPistonPolicy.MOVABLE);
            var moveB = new PhysicalBlockAuthority.PistonCellMove(
                    b.cell(), destC, "pl-chain-b", 1L, "def1", 1L, "minecraft:stone",
                    "minecraft:stone", 0, BlockPistonPolicy.MOVABLE);
            fx.authority().beginPistonMove(new PhysicalBlockAuthority.PistonMoveRequest(
                    "intent-piston-chain", "phys:intent-piston-chain",
                    new WorldCell(WORLD, 9, 64, 10), "EAST",
                    UnmannedPistonEvidence.ActionKind.EXTEND, 5L, "{}",
                    List.of(moveA, moveB), "fence-piston-chain", "{}", 100L, 4_000L));
            assertEquals(3L, count(c, "SELECT COUNT(*) FROM intent_cells"
                            + " WHERE intent_id = 'intent-piston-chain'"),
                    "shared cell B must be stored exactly once (no PK duplicate)");
            assertEquals(3L, count(c, "SELECT COUNT(*) FROM cell_reservations"
                            + " WHERE intent_id = 'intent-piston-chain'"));
            // P1-2: place already created the genesis chunk_sync_meta row; preset its gens.
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET world_key = ?, chunk_gen = 3,"
                    + " mirror_gen = 7, content_version = 1 WHERE world_uuid = ?"
                    + " AND chunk_x = 0 AND chunk_z = 0", WORLD_KEY, WORLD);
            var observed = RegionMcaProof.ObservedProof.allMatchedForTest();
            UnmannedPistonEvidence evidence = new UnmannedPistonEvidence(
                    WORLD, 9, 64, 10, "EAST", UnmannedPistonEvidence.ActionKind.EXTEND, 5L,
                    "phys:intent-piston-chain", List.of(a.cell(), b.cell()), List.of(destB, destC),
                    eventTiming(),
                    List.of(
                            RegionMcaProof.successAfterImage(0, 0, 9L, "intent-piston-chain",
                                    "minecraft:stone", observed),
                            RegionMcaProof.successAfterImage(0, 0, 9L, "intent-piston-chain",
                                    "minecraft:stone", observed)),
                    PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                    MonotonicOrder.of(40L, 4_000L, 5L));
            var result = fx.authority().commitPistonMove(
                    "intent-piston-chain", List.of(moveA, moveB), evidence, 4_100L);
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED, result.branch());
            assertFalse(fx.gate().isHalted(), "chained push must commit, never HALT");
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE x = 10"));
            assertEquals("pl-chain-a", queryString(c,
                    "SELECT placement_id FROM placed_blocks WHERE x = 11 AND z = 10"));
            assertEquals("pl-chain-b", queryString(c,
                    "SELECT placement_id FROM placed_blocks WHERE x = 12 AND z = 10"));
            assertFalse(fx.inventory().containsCell(a.cell()));
            assertTrue(fx.inventory().containsCell(destB));
            assertTrue(fx.inventory().containsCell(destC));
            assertEquals(9L, count(c, "SELECT mirror_gen FROM chunk_sync_meta"
                    + " WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0", WORLD),
                    "same-chunk mirror advances once to the observed generation");
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM cell_reservations"
                    + " WHERE intent_id = 'intent-piston-chain'"));
        }
    }

    @Test
    void sameChunkTwoNonOverlappingPistonPushesCommitWithOneMirrorAdvance() throws Exception {
        // Round 2 N-1 (second case): two disjoint pushes landing in one chunk. Two
        // proofs name chunk (0,0) at the same generation; the mirror CAS must run
        // once (max per chunk) instead of failing on the second proof.
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell a = placeCell(fx, "intent-place-a", "pl-pair-a", 10, 64, 10);
            PlacedCell b = placeCell(fx, "intent-place-b", "pl-pair-b", 10, 64, 12);
            WorldCell destA = new WorldCell(WORLD, 11, 64, 10);
            WorldCell destB = new WorldCell(WORLD, 11, 64, 12);
            var moveA = new PhysicalBlockAuthority.PistonCellMove(
                    a.cell(), destA, "pl-pair-a", 1L, "def1", 1L, "minecraft:stone",
                    "minecraft:stone", 0, BlockPistonPolicy.MOVABLE);
            var moveB = new PhysicalBlockAuthority.PistonCellMove(
                    b.cell(), destB, "pl-pair-b", 1L, "def1", 1L, "minecraft:stone",
                    "minecraft:stone", 0, BlockPistonPolicy.MOVABLE);
            fx.authority().beginPistonMove(new PhysicalBlockAuthority.PistonMoveRequest(
                    "intent-piston-pair", "phys:intent-piston-pair",
                    new WorldCell(WORLD, 9, 64, 10), "EAST",
                    UnmannedPistonEvidence.ActionKind.EXTEND, 5L, "{}",
                    List.of(moveA, moveB), "fence-piston-pair", "{}", 100L, 4_000L));
            assertEquals(4L, count(c, "SELECT COUNT(*) FROM intent_cells"
                    + " WHERE intent_id = 'intent-piston-pair'"));
            assertEquals(4L, count(c, "SELECT COUNT(*) FROM cell_reservations"
                    + " WHERE intent_id = 'intent-piston-pair'"));
            // P1-2: place already created the genesis chunk_sync_meta row; preset its gens.
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET world_key = ?, chunk_gen = 3,"
                    + " mirror_gen = 7, content_version = 1 WHERE world_uuid = ?"
                    + " AND chunk_x = 0 AND chunk_z = 0", WORLD_KEY, WORLD);
            var observed = RegionMcaProof.ObservedProof.allMatchedForTest();
            UnmannedPistonEvidence evidence = new UnmannedPistonEvidence(
                    WORLD, 9, 64, 10, "EAST", UnmannedPistonEvidence.ActionKind.EXTEND, 5L,
                    "phys:intent-piston-pair", List.of(a.cell(), b.cell()), List.of(destA, destB),
                    eventTiming(),
                    List.of(
                            RegionMcaProof.successAfterImage(0, 0, 9L, "intent-piston-pair",
                                    "minecraft:stone", observed),
                            RegionMcaProof.successAfterImage(0, 0, 9L, "intent-piston-pair",
                                    "minecraft:stone", observed)),
                    PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                    MonotonicOrder.of(41L, 4_100L, 5L));
            var result = fx.authority().commitPistonMove(
                    "intent-piston-pair", List.of(moveA, moveB), evidence, 4_200L);
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED, result.branch());
            assertFalse(fx.gate().isHalted());
            assertEquals("pl-pair-a", queryString(c,
                    "SELECT placement_id FROM placed_blocks WHERE x = 11 AND z = 10"));
            assertEquals("pl-pair-b", queryString(c,
                    "SELECT placement_id FROM placed_blocks WHERE x = 11 AND z = 12"));
            assertEquals(9L, count(c, "SELECT mirror_gen FROM chunk_sync_meta"
                    + " WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0", WORLD));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM cell_reservations"
                    + " WHERE intent_id = 'intent-piston-pair'"));
        }
    }

    // ------------------------------------------------------------ pulse

    @Test
    void pulseStartExtendRestoreClosureDiscipline() throws Exception {
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = placeCell(fx, "intent-place", "pl-pulse", 8, 64, 8);
            WorldCell cell = placedCell.cell();

            fx.authority().beginPulseStart(new PhysicalBlockAuthority.PulseStartRequest(
                    "intent-pulse-s", "pls-s:pulse-1:1:a1", cell, "pl-pulse", 1L, "def1",
                    "minecraft:stone", "minecraft:stone", "minecraft:redstone_block", "pulse-1",
                    "fence-pulse-s", "{}", "expected-v1", "{}", "epoch-1", 200L, 5_000L, 100L, 5_000L));
            assertTrue(fx.authority().isCellClosedByPulse(cell));

            PulsePhysicalEvidence startEvidence = pulseEvidence(
                    PulsePhysicalEvidence.Phase.START_LIVE, 1L, cell, false, 0L);
            var started = fx.authority().commitPulseStart("intent-pulse-s", startEvidence, 5_100L);
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED, started.branch());
            assertTrue(started.detail().contains("NOT released"),
                    "START_LIVE must never release closure: " + started.detail());
            assertEquals("POWERED", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"));
            assertTrue(fx.authority().isCellClosedByPulse(cell), "POWERED keeps the cell closed");
            assertTrue(fx.inventory().containsCell(cell), "live power never subtracts confirmed cells");
            fx.authority().releaseFenceAfterAnchorProved("fence-pulse-s");

            // EXTEND: POWERED -> EXTENDING (pending only), restore must reject while extending.
            fx.authority().beginPulseExtend(new PhysicalBlockAuthority.PulseExtendRequest(
                    "pulse-1", 1L, "intent-pulse-e", "pls-e:pulse-1:2:a1", cell, "fence-pulse-e",
                    "{}", "expected-v1", 300L, 6_000L, 100L, 5_200L));
            assertEquals("EXTENDING", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"));
            assertEquals(1L, count(c, "SELECT pulse_gen FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"),
                    "committed gen/expiry stay untouched until extend finalize");
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().beginPulseRestore(new PhysicalBlockAuthority.PulseRestoreRequest(
                            "pulse-1", 1L, "intent-pulse-r0", "pls-r:pulse-1:1:a0", cell,
                            "fence-pulse-r0", "{}", "expected-v1", 100L, 5_300L)),
                    "RESTORE during EXTENDING (and its fence) must reject");

            fx.authority().commitPulseExtend("intent-pulse-e",
                    pulseEvidence(PulsePhysicalEvidence.Phase.EXTEND_LIVE, 2L, cell, false, 0L), 5_400L);
            assertEquals(2L, count(c, "SELECT pulse_gen FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"));
            assertEquals(300L, count(c, "SELECT expires_tick FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"));
            assertEquals("POWERED", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"));
            assertTrue(fx.authority().isCellClosedByPulse(cell));
            fx.authority().releaseFenceAfterAnchorProved("fence-pulse-e");

            // RESTORE: only the .mca-proved phase releases closure.
            fx.authority().beginPulseRestore(new PhysicalBlockAuthority.PulseRestoreRequest(
                    "pulse-1", 2L, "intent-pulse-r", "pls-r:pulse-1:2:a1", cell, "fence-pulse-r",
                    "{}", "expected-v1", 100L, 5_500L));
            // P-2 #6: restore needs an existing meta row and a fresh gen above it (12 > 7).
            // P1-2: place already created the genesis chunk_sync_meta row; preset its gens.
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET world_key = ?, chunk_gen = 3,"
                    + " mirror_gen = 7, content_version = 1 WHERE world_uuid = ?"
                    + " AND chunk_x = 0 AND chunk_z = 0", WORLD_KEY, WORLD);
            var restored = fx.authority().commitPulseRestore("intent-pulse-r",
                    pulseEvidence(PulsePhysicalEvidence.Phase.RESTORE_MCA, 2L, cell, true, 12L), 5_600L);
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED, restored.branch());
            assertTrue(restored.detail().contains("released"));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"));
            assertFalse(fx.authority().isCellClosedByPulse(cell), "closure released only by RESTORE");
            assertThrows(IllegalArgumentException.class, () ->
                    pulseEvidence(PulsePhysicalEvidence.Phase.START_LIVE, 1L, cell, true, 1L),
                    "START_LIVE must not claim .mca proof");
        }
    }

    private PulsePhysicalEvidence pulseEvidence(
            PulsePhysicalEvidence.Phase phase, long gen, WorldCell cell, boolean mca, long newMirror) {
        return new PulsePhysicalEvidence(phase, "pulse-1", gen, "pl-pulse", 1L, "def1", cell,
                "minecraft:stone", "minecraft:redstone_block", "pre-proof", "post-proof",
                mca, newMirror, MonotonicOrder.of(50L, 5_000L, gen));
    }

    // ------------------------------------------------------------ failure classes

    @Test
    void failureClassificationFourClassesAndClass4Hook() throws Exception {
        assertEquals(PhysicalBlockAuthority.FailureKind.PRE_COMMIT_ROLLBACK,
                PhysicalBlockAuthority.classifyFailure(true, false, false, false, true));
        assertEquals(PhysicalBlockAuthority.FailureKind.LOCAL_COMMIT_OUTCOME_UNKNOWN,
                PhysicalBlockAuthority.classifyFailure(false, true, false, false, false));
        assertEquals(PhysicalBlockAuthority.FailureKind.UNKNOWN_INTENT_COMMITTED,
                PhysicalBlockAuthority.classifyFailure(false, false, true, false, false));
        assertEquals(PhysicalBlockAuthority.FailureKind.ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT,
                PhysicalBlockAuthority.classifyFailure(false, false, false, true, false));
        assertEquals(PhysicalBlockAuthority.FailureKind.ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT,
                PhysicalBlockAuthority.classifyFailure(true, false, false, true, false),
                "class 4 outranks class 1 once the local terminal committed");

        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = new WorldCell(WORLD, 12, 64, 12);
            fx.authority().beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                    "intent-1", "phys:intent-1", ACTOR, "nonce-1", cell, WORLD_KEY, "def1",
                    "expected-v1", "{}", BlocksDbTestSupport.SHA_D, "fence-1", 100L, 1_000L));
            var unknown = fx.authority().markIntentUnknown("intent-1", 1_100L);
            assertEquals(PhysicalBlockAuthority.FailureKind.UNKNOWN_INTENT_COMMITTED, unknown.failureKind());
            assertEquals("UNKNOWN", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-1'"));
            assertEquals("UNKNOWN", PlayerLineageStore.findReservation(c, ACTOR, 1L).orElseThrow().reservationState());
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = 'intent-1'"),
                    "UNKNOWN retains cell reservations");
            assertEquals("ACTIVE", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-1'"),
                    "UNKNOWN retains the ACTIVE fence (never step-7 eligible)");
        }

        Fixture fx2 = openFixture("second");
        try (BlocksDatabase db2 = fx2.db()) {
            Connection c2 = db2.connection();
            placeCell(fx2, "intent-p", "pl-c4", 13, 64, 13, false); // fence stays AWAITING for class 4
            var class4 = fx2.authority().reportAnchorSyncFailedAfterLocalCommit("intent-p");
            assertEquals(PhysicalBlockAuthority.FailureKind.ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT,
                    class4.failureKind());
            assertTrue(fx2.gate().isHalted());
            assertEquals("HALTED_ANCHOR_SYNC_FAILED", fx2.gate().haltReason().orElseThrow());
            assertEquals(0L, count(c2, "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = 'intent-p'"),
                    "class 4 must never recreate cell reservations");
            assertEquals("COMMITTED_AWAITING_ANCHOR", queryString(c2,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-intent-p'"));
        }
    }

    // ---------------------------------------------- P-2 regression tests

    private void insertPreCheckpoint(Connection c, long anchorSeq, String boundaryId) throws Exception {
        String digest = "a".repeat(64);
        BlocksDbTestSupport.exec(c,
                "INSERT INTO integrity_checkpoints(anchor_seq, wal_line_seq, boundary_id, boundary_step_seq,"
                        + " boundary_phase, boundary_outcome, boundary_domain, boundary_ref_id, deployment_id,"
                        + " control_epoch, restore_set_id, restore_manifest_sha256, supersedes_restore_set_id,"
                        + " supersedes_anchor_seq, restored_from_local_seq, schema_version,"
                        + " canonical_state_digest, event_chain_digest, prev_chain_digest, core_independent_digest,"
                        + " world_independent_digest, players_independent_digest, gateway_independent_digest,"
                        + " created_epoch_ms) VALUES (?, ?, ?, 1, 'PRE_BOUNDARY', NULL, 'BREAK_SCRIPT', 'p1',"
                        + " 'dep1', 1, 'set1', NULL, NULL, NULL, NULL, 1, ?, ?, ?, ?, ?, ?, ?, 100)",
                anchorSeq, anchorSeq, boundaryId, digest, digest, digest, digest, digest, digest, digest);
    }

    private PlacedCell seedDropUnknown(Fixture fx) throws Exception {
        PlacedCell placedCell = placeCell(fx, "intent-place", "pl-entry2", 5, 64, 5);
        fx.authority().commitBreakOnce(new PhysicalBlockAuthority.BreakRequest(
                "intent-break", "phys:intent-break", placedCell.cell(), "pl-entry2", 1L,
                "fence-break", "{}", "{}", ACTOR,
                PhysicalBlockAuthority.DropMode.SURVIVAL_DROP, 100L, 2_000L),
                breakEvidence(placedCell.cell(), "intent-break"));
        fx.authority().advanceDropToSubmitted("pl-entry2", 1L, "drp:pl-entry2:1:a1", "fence-drop");
        fx.authority().commitDropUnknown("pl-entry2", 1L, "drp:pl-entry2:1:a1");
        return placedCell;
    }

    @Test
    void denyPostBoundaryFromExecutingClosesZeroEffectDenial() throws Exception {
        // P-2 #1 (authority side): EXECUTING -> DENIED_POST_BOUNDARY must work.
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = placeCell(fx, "intent-place", "pl-deny", 4, 64, 4);
            fx.authority().commitBreakOnce(new PhysicalBlockAuthority.BreakRequest(
                    "intent-break", "phys:intent-break", placedCell.cell(), "pl-deny", 1L,
                    "fence-break", "{}", "{}", ACTOR,
                    PhysicalBlockAuthority.DropMode.SURVIVAL_DROP, 100L, 2_000L),
                    breakEvidence(placedCell.cell(), "intent-break"));
            fx.authority().advanceDropToSubmitted("pl-deny", 1L, "drp:pl-deny:1:a1", "fence-drop");
            fx.authority().commitDropObserved("pl-deny", 1L, "drp:pl-deny:1:a1");
            fx.authority().reserveBreakScriptBoundary("pl-deny", 1L, "brk:pl-deny:1:a1", "fence-brk", 2_600L);
            fx.authority().markBreakScriptExecuting("pl-deny", 1L, 2_700L);
            // Re-Patrol P-2 #1: executedActions > 0 must be rejected at this CAS
            // layer itself — a partial execution can never close as a denial.
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().denyBreakScriptPostBoundary("pl-deny", 1L, 1, 2_800L));
            assertEquals("EXECUTING", queryString(c,
                    "SELECT fire_status FROM break_script_audit WHERE placement_id = 'pl-deny'"),
                    "rejected denial leaves EXECUTING untouched");
            assertEquals("ACTIVE", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-brk'"));
            // The 2-arg unconditional tables no longer permit EXECUTING -> DENIED.
            assertFalse(BreakBoundaryTransitions.canTransitionFire(
                    FireStatus.EXECUTING, FireStatus.DENIED_POST_BOUNDARY));
            assertTrue(BreakBoundaryTransitions.canTransitionFire(
                    FireStatus.EXECUTING, FireStatus.DENIED_POST_BOUNDARY, 0));
            assertFalse(BreakBoundaryTransitions.canTransitionFire(
                    FireStatus.EXECUTING, FireStatus.DENIED_POST_BOUNDARY, 1));
            fx.authority().denyBreakScriptPostBoundary("pl-deny", 1L, 0, 2_800L);
            assertEquals("DENIED_POST_BOUNDARY", queryString(c,
                    "SELECT fire_status FROM break_script_audit WHERE placement_id = 'pl-deny'"));
            assertEquals("COMMITTED_AWAITING_ANCHOR", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-brk'"));
        }
    }

    @Test
    void authorityEntry2RejectsDrainingUnconfirmedAnchorAndOldPre() throws Exception {
        // P-2 #3 / Re-Patrol P-2 #2: authority entry 2 mirrors the coordinator's
        // full pre-inspection, and the gate state is read live via gate.state()
        // inside the TX — there is no caller-supplied gate-state parameter to trust.
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            seedDropUnknown(fx);
            // Unconfirmed drop-boundary anchor rejects (gate live OPEN here).
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().closePendingAfterDropUnknown("pl-entry2", 1L,
                            "brk-close:pl-entry2:1:a1", "fence-reconcile", 2_900L, false));
            assertEquals("PENDING", queryString(c,
                    "SELECT fire_status FROM break_script_audit WHERE placement_id = 'pl-entry2'"));
            assertEquals(null, queryString(c,
                    "SELECT script_boundary_id FROM break_script_audit WHERE placement_id = 'pl-entry2'"));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM operation_fences"
                    + " WHERE resource_key = 'brk-reconcile:pl-entry2:1'"));
            // An old PRE_BOUNDARY checkpoint rejects as well, with no new id/fence.
            insertPreCheckpoint(c, 100L, "brk-vm:pl-entry2:1:a0");
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().closePendingAfterDropUnknown("pl-entry2", 1L,
                            "brk-close:pl-entry2:1:a1", "fence-reconcile", 2_900L, true));
            assertEquals("PENDING", queryString(c,
                    "SELECT fire_status FROM break_script_audit WHERE placement_id = 'pl-entry2'"));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM operation_fences"
                    + " WHERE resource_key = 'brk-reconcile:pl-entry2:1'"));
            assertEquals("ACTIVE", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-drop'"),
                    "old drop fence remains untouched");
        }
        // Live DRAINING rejects: flipping the real gate (not a parameter) blocks
        // the close inside the TX even with a confirmed anchor and no residue.
        Fixture drainingFx = openFixture("entry2-draining");
        try (BlocksDatabase db = drainingFx.db()) {
            Connection c = db.connection();
            seedDropUnknown(drainingFx);
            drainingFx.gate().beginDrain();
            assertEquals(GateState.DRAINING, drainingFx.gate().state());
            assertThrows(IllegalStateException.class, () ->
                    drainingFx.authority().closePendingAfterDropUnknown("pl-entry2", 1L,
                            "brk-close:pl-entry2:1:a1", "fence-reconcile", 2_900L, true));
            assertEquals("PENDING", queryString(c,
                    "SELECT fire_status FROM break_script_audit WHERE placement_id = 'pl-entry2'"));
            assertEquals(null, queryString(c,
                    "SELECT script_boundary_id FROM break_script_audit WHERE placement_id = 'pl-entry2'"));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM operation_fences"
                    + " WHERE resource_key = 'brk-reconcile:pl-entry2:1'"));
        }
        // Live HALTED rejects the same way (never a caller-claimed OPEN).
        Fixture haltedFx = openFixture("entry2-halted");
        try (BlocksDatabase db = haltedFx.db()) {
            Connection c = db.connection();
            seedDropUnknown(haltedFx);
            haltedFx.gate().triggerHalt("entry2-halt-test");
            assertEquals(GateState.HALTED, haltedFx.gate().state());
            assertThrows(IllegalStateException.class, () ->
                    haltedFx.authority().closePendingAfterDropUnknown("pl-entry2", 1L,
                            "brk-close:pl-entry2:1:a1", "fence-reconcile", 2_900L, true));
            assertEquals("PENDING", queryString(c,
                    "SELECT fire_status FROM break_script_audit WHERE placement_id = 'pl-entry2'"));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM operation_fences"
                    + " WHERE resource_key = 'brk-reconcile:pl-entry2:1'"));
        }
    }

    @Test
    void pistonBeginRejectsPoweredSourceAndUnfinishedIntentSource() throws Exception {
        // P-2 #2: a POWERED (pulse-owned) MOVABLE source must never begin a move.
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = placeCell(fx, "intent-place", "pl-piston-pow", 10, 64, 10);
            fx.authority().beginPulseStart(new PhysicalBlockAuthority.PulseStartRequest(
                    "intent-pulse-s", "pls-s:pulse-1:1:a1", placedCell.cell(), "pl-piston-pow", 1L,
                    "def1", "minecraft:stone", "minecraft:stone", "minecraft:redstone_block",
                    "pulse-1", "fence-pulse-s", "{}", "expected-v1", "{}", "epoch-1",
                    200L, 5_000L, 100L, 5_000L));
            fx.authority().commitPulseStart("intent-pulse-s", new PulsePhysicalEvidence(
                    PulsePhysicalEvidence.Phase.START_LIVE, "pulse-1", 1L, "pl-piston-pow", 1L,
                    "def1", placedCell.cell(), "minecraft:stone", "minecraft:redstone_block",
                    "pre", "post", false, 0L, MonotonicOrder.of(50L, 5_000L, 1L)), 5_100L);
            assertEquals("POWERED", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"));
            var move = new PhysicalBlockAuthority.PistonCellMove(
                    placedCell.cell(), new WorldCell(WORLD, 11, 64, 10), "pl-piston-pow", 1L,
                    "def1", 1L, "minecraft:stone", "minecraft:stone", 0, BlockPistonPolicy.MOVABLE);
            var req = new PhysicalBlockAuthority.PistonMoveRequest(
                    "intent-piston-pow", "phys:intent-piston-pow",
                    new WorldCell(WORLD, 9, 64, 10), "EAST",
                    UnmannedPistonEvidence.ActionKind.EXTEND, 5L, "{}", List.of(move),
                    "fence-piston-pow", "{}", 100L, 4_000L);
            assertThrows(IllegalStateException.class, () -> fx.authority().beginPistonMove(req));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM placed_block_intents"
                    + " WHERE intent_id = 'intent-piston-pow'"));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM cell_reservations"
                    + " WHERE intent_id = 'intent-piston-pow'"));
        }

        // Another unfinished intent on the source cell also blocks the begin.
        Fixture fx2 = openFixture("piston-unfinished");
        try (BlocksDatabase db2 = fx2.db()) {
            Connection c2 = db2.connection();
            PlacedCell placedCell = placeCell(fx2, "intent-place", "pl-piston-unf", 10, 64, 10);
            fx2.authority().beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                    "intent-unf", "phys:intent-unf", ACTOR, "nonce-unf", placedCell.cell(),
                    WORLD_KEY, "def1", "expected-v1", "{}", BlocksDbTestSupport.SHA_D,
                    "fence-unf", 100L, 1_000L));
            var move = new PhysicalBlockAuthority.PistonCellMove(
                    placedCell.cell(), new WorldCell(WORLD, 11, 64, 10), "pl-piston-unf", 1L,
                    "def1", 1L, "minecraft:stone", "minecraft:stone", 0, BlockPistonPolicy.MOVABLE);
            var req = new PhysicalBlockAuthority.PistonMoveRequest(
                    "intent-piston-unf", "phys:intent-piston-unf",
                    new WorldCell(WORLD, 9, 64, 10), "EAST",
                    UnmannedPistonEvidence.ActionKind.EXTEND, 5L, "{}", List.of(move),
                    "fence-piston-unf", "{}", 100L, 4_000L);
            assertThrows(IllegalStateException.class, () -> fx2.authority().beginPistonMove(req));
            assertEquals(0L, count(c2, "SELECT COUNT(*) FROM placed_block_intents"
                    + " WHERE intent_id = 'intent-piston-unf'"));
        }
    }

    @Test
    void placeInventoryCollisionIsPreValidatedBeforeDbCommit() throws Exception {
        // P-2 #11: a confirmed-inventory collision at the cell rejects before any
        // placed_blocks row is written.
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = new WorldCell(WORLD, 20, 64, 20);
            fx.inventory().applyCommittedDelta(Set.of(
                    ConfirmedWorldInventory.ConfirmedCell.of(cell, "pl-conflict", 1L, "def1", 1L)),
                    Set.of());
            fx.authority().beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                    "intent-coll", "phys:intent-coll", ACTOR, "nonce-coll", cell, WORLD_KEY,
                    "def1", "expected-v1", "{}", BlocksDbTestSupport.SHA_D, "fence-coll",
                    100L, 1_000L));
            fx.authority().markPlaceWorldObservedSubmitted("intent-coll", ACTOR, 1L, 1_100L);
            var placed = new PhysicalBlockAuthority.PlacedBlockData(
                    "pl-real", WORLD_KEY, "def1", 1L, "minecraft:stone", "minecraft:stone", 0, ACTOR);
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().commitPlaceCommitted("intent-coll", placed,
                            placeEvidence(cell, "intent-coll",
                                    PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, eventTiming()),
                            BlocksDbTestSupport.SHA_D, 1_200L));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-real'"));
            assertEquals("WORLD_OBSERVED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-coll'"));
        }
    }

    @Test
    void pistonDestinationInventoryCollisionIsPreValidatedBeforeDbCommit() throws Exception {
        // P-2 #11 (piston addition side): destination collision rejects pre-TX.
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = placeCell(fx, "intent-place", "pl-piston-coll", 10, 64, 10);
            WorldCell to = new WorldCell(WORLD, 11, 64, 10);
            fx.inventory().applyCommittedDelta(Set.of(
                    ConfirmedWorldInventory.ConfirmedCell.of(to, "pl-dest-conflict", 1L, "def1", 1L)),
                    Set.of());
            var move = new PhysicalBlockAuthority.PistonCellMove(
                    placedCell.cell(), to, "pl-piston-coll", 1L, "def1", 1L,
                    "minecraft:stone", "minecraft:stone", 0, BlockPistonPolicy.MOVABLE);
            fx.authority().beginPistonMove(new PhysicalBlockAuthority.PistonMoveRequest(
                    "intent-piston-coll", "phys:intent-piston-coll",
                    new WorldCell(WORLD, 9, 64, 10), "EAST",
                    UnmannedPistonEvidence.ActionKind.EXTEND, 5L, "{}", List.of(move),
                    "fence-piston-coll", "{}", 100L, 4_000L));
            var evidence = new UnmannedPistonEvidence(
                    WORLD, 9, 64, 10, "EAST", UnmannedPistonEvidence.ActionKind.EXTEND, 5L,
                    "phys:intent-piston-coll", List.of(placedCell.cell()), List.of(to), eventTiming(),
                    List.of(RegionMcaProof.successAfterImage(0, 0, 9L, "intent-piston-coll",
                            "minecraft:stone", RegionMcaProof.ObservedProof.allMatchedForTest())),
                    PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                    MonotonicOrder.of(40L, 4_000L, 5L));
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().commitPistonMove("intent-piston-coll", List.of(move), evidence, 4_100L));
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-piston-coll' AND x = 10"),
                    "source row untouched by the rejected finalize");
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-piston-coll' AND x = 11"));
            assertEquals("RESERVED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-piston-coll'"));
        }
    }

    private PlacedCell drivePulseToRestoring(Fixture fx) throws Exception {
        PlacedCell placedCell = placeCell(fx, "intent-place", "pl-pulse", 8, 64, 8);
        WorldCell cell = placedCell.cell();
        fx.authority().beginPulseStart(new PhysicalBlockAuthority.PulseStartRequest(
                "intent-pulse-s", "pls-s:pulse-1:1:a1", cell, "pl-pulse", 1L, "def1",
                "minecraft:stone", "minecraft:stone", "minecraft:redstone_block", "pulse-1",
                "fence-pulse-s", "{}", "expected-v1", "{}", "epoch-1", 200L, 5_000L, 100L, 5_000L));
        fx.authority().commitPulseStart("intent-pulse-s",
                pulseEvidence(PulsePhysicalEvidence.Phase.START_LIVE, 1L, cell, false, 0L), 5_100L);
        fx.authority().releaseFenceAfterAnchorProved("fence-pulse-s");
        fx.authority().beginPulseRestore(new PhysicalBlockAuthority.PulseRestoreRequest(
                "pulse-1", 1L, "intent-pulse-r", "pls-r:pulse-1:1:a1", cell, "fence-pulse-r",
                "{}", "expected-v1", 100L, 5_500L));
        return placedCell;
    }

    @Test
    void pulseRestoreRejectsStaleMirrorGenAndFirstChunkAbsentMetaRowCreatesGen() throws Exception {
        // P-2 #6 + P1-2: newMirrorGen must strictly exceed the current generation;
        // a chunk with no chunk_sync_meta row is a first-ever chunk at genesis 0, so
        // restore creates the row in its TX and advances it instead of refusing.
        Fixture fx = openFixture();
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = drivePulseToRestoring(fx);
            // P1-2: place already created the genesis chunk_sync_meta row; preset its gens.
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET world_key = ?, chunk_gen = 3,"
                    + " mirror_gen = 12, content_version = 1 WHERE world_uuid = ?"
                    + " AND chunk_x = 0 AND chunk_z = 0", WORLD_KEY, WORLD);
            assertThrows(IllegalStateException.class, () ->
                    fx.authority().commitPulseRestore("intent-pulse-r",
                            pulseEvidence(PulsePhysicalEvidence.Phase.RESTORE_MCA, 1L,
                                    placedCell.cell(), true, 12L), 5_600L),
                    "equal (stale) mirror generation must reject");
            assertEquals("RESTORING", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"));
            assertEquals("RESERVED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-pulse-r'"));
        }

        Fixture fx2 = openFixture("pulse-absent-meta");
        try (BlocksDatabase db2 = fx2.db()) {
            Connection c2 = db2.connection();
            PlacedCell placedCell = drivePulseToRestoring(fx2);
            // Remove the genesis row place created: nextMirrorGen derivation sees 0L.
            BlocksDbTestSupport.exec(c2,
                    "DELETE FROM chunk_sync_meta WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0",
                    WORLD);
            assertEquals(0L, count(c2, "SELECT COUNT(*) FROM chunk_sync_meta"));
            assertEquals(java.util.Optional.of(0L),
                    fx2.authority().currentMirrorGen(placedCell.cell()),
                    "absent meta row reads as genesis generation 0L");
            var restored = fx2.authority().commitPulseRestore("intent-pulse-r",
                    pulseEvidence(PulsePhysicalEvidence.Phase.RESTORE_MCA, 1L,
                            placedCell.cell(), true, 5L), 5_600L);
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED, restored.branch(),
                    "absent chunk_sync_meta row is genesis 0: restore must create and advance it");
            assertEquals(5L, count(c2, "SELECT mirror_gen FROM chunk_sync_meta"
                    + " WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0", WORLD));
            assertEquals(0L, count(c2, "SELECT COUNT(*) FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"));
            assertEquals(0, fx2.gate().livePermitCount());
        }
    }

    // ------------------------------------------------------------ P1-2 + P2-7 regressions (S2R3-1)

    @Test
    void firstChunkWithoutManualMetaInsertCompletesPlacePistonTombstoneAndPulseRestore()
            throws Exception {
        // P1-2: on an empty DB with NO manual chunk_sync_meta INSERT anywhere, place ->
        // piston -> tombstone -> pulse start/extend/restore all commit (each first-ever
        // chunk gets its genesis meta row idempotently inside the committing TX), and
        // P2-7: every boundary leaves livePermitCount() == 0 behind.
        Fixture fx = openFixture("first-chunk");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM chunk_sync_meta"));
            assertEquals(java.util.Optional.of(0L),
                    fx.authority().currentMirrorGen(new WorldCell(WORLD, 3, 64, 3)),
                    "absent meta row reads as genesis generation 0L");

            // PLACE on chunk (0,0).
            PlacedCell pistonCell = placeCell(fx, "intent-fc-place", "pl-fc-piston", 10, 64, 10);
            assertEquals(7L, count(c, "SELECT mirror_gen FROM chunk_sync_meta WHERE world_uuid = ?"
                    + " AND chunk_x = 0 AND chunk_z = 0", WORLD),
                    "place commit created the genesis chunk_sync_meta row and advanced it"
                            + " to the .mca-proved generation (7)");
            assertEquals(0, fx.gate().livePermitCount());

            // PISTON_MOVE within chunk (0,0): mirror advance from place-proved 7 to gen 8.
            WorldCell pistonDest = new WorldCell(WORLD, 11, 64, 10);
            var move = new PhysicalBlockAuthority.PistonCellMove(
                    pistonCell.cell(), pistonDest, "pl-fc-piston", 1L, "def1", 1L,
                    "minecraft:stone", "minecraft:stone", 0, BlockPistonPolicy.MOVABLE);
            fx.authority().beginPistonMove(new PhysicalBlockAuthority.PistonMoveRequest(
                    "intent-fc-piston", "phys:intent-fc-piston", new WorldCell(WORLD, 9, 64, 10),
                    "EAST", UnmannedPistonEvidence.ActionKind.EXTEND, 5L, "{}", List.of(move),
                    "fence-fc-piston", "{}", 100L, 4_000L));
            assertEquals(0, fx.gate().livePermitCount());
            var pistonEvidence = new UnmannedPistonEvidence(
                    WORLD, 9, 64, 10, "EAST", UnmannedPistonEvidence.ActionKind.EXTEND, 5L,
                    "phys:intent-fc-piston", List.of(pistonCell.cell()), List.of(pistonDest),
                    eventTiming(),
                    List.of(RegionMcaProof.successAfterImage(0, 0, 8L, "intent-fc-piston",
                            "minecraft:stone", RegionMcaProof.ObservedProof.allMatchedForTest())),
                    PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE,
                    MonotonicOrder.of(40L, 4_000L, 5L));
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED,
                    fx.authority().commitPistonMove("intent-fc-piston", List.of(move),
                            pistonEvidence, 4_100L).branch());
            assertEquals(8L, count(c, "SELECT mirror_gen FROM chunk_sync_meta WHERE world_uuid = ?"
                    + " AND chunk_x = 0 AND chunk_z = 0", WORLD));
            assertEquals(0, fx.gate().livePermitCount());

            // TOMBSTONE_STONE on first-ever chunk (1,0).
            PlacedCell tombCell = placeCell(fx, "intent-fc-tomb-place", "pl-fc-tomb", 20, 64, 3);
            BlocksDbTestSupport.exec(c, "UPDATE block_defs SET lifecycle_state = 'DELETED_TOMBSTONE',"
                    + " deleted_actor_kind = 'CREATOR', deleted_boundary_id = 'del-boundary-fc'"
                    + " WHERE block_def_id = 'def1'");
            BlocksDbTestSupport.exec(c,
                    "UPDATE placed_blocks SET cell_state = 'TOMBSTONE_PENDING'"
                            + " WHERE placement_id = 'pl-fc-tomb'");
            fx.authority().beginTombstoneStone(new PhysicalBlockAuthority.TombstoneRequest(
                    "intent-fc-stone", "stone:intent-fc-stone", tombCell.cell(), "pl-fc-tomb", 1L,
                    "def1", "fence-fc-stone", "{}", "expected-v1", 100L, 3_000L));
            var tombEvidence = new TombstoneStoneEvidence(
                    "def1", 1L, "DELETED_TOMBSTONE", TombstoneStoneEvidence.DeleteAuditActorKind.CREATOR,
                    "del-boundary-fc", tombCell.cell(), "pl-fc-tomb", 1L,
                    new TombstoneStoneEvidence.PreExecutionProof(
                            "minecraft:stone", "minecraft:stone", 0L, "TOMBSTONE_PENDING", 0),
                    new TombstoneStoneEvidence.PostExecutionProof(
                            "minecraft:stone", 8L, true, true),
                    MonotonicOrder.of(30L, 3_000L, 3L));
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED,
                    fx.authority().commitTombstoneStone("intent-fc-stone", tombEvidence, 3_100L).branch());
            assertEquals(8L, count(c, "SELECT mirror_gen FROM chunk_sync_meta WHERE world_uuid = ?"
                    + " AND chunk_x = 1 AND chunk_z = 0", WORLD));
            assertEquals(0, fx.gate().livePermitCount());

            // PULSE start/extend/restore on first-ever chunk (2,0).
            PlacedCell pulsePlaced = placeCell(fx, "intent-fc-pulse-place", "pl-fc-pulse", 40, 64, 3);
            WorldCell pulseCell = pulsePlaced.cell();
            fx.authority().beginPulseStart(new PhysicalBlockAuthority.PulseStartRequest(
                    "intent-fc-ps", "pls-s:pulse-fc:1:a1", pulseCell, "pl-fc-pulse", 1L, "def1",
                    "minecraft:stone", "minecraft:stone", "minecraft:redstone_block", "pulse-fc",
                    "fence-fc-ps", "{}", "expected-v1", "{}", "epoch-1", 200L, 5_000L, 100L, 5_000L));
            fx.authority().commitPulseStart("intent-fc-ps", new PulsePhysicalEvidence(
                    PulsePhysicalEvidence.Phase.START_LIVE, "pulse-fc", 1L, "pl-fc-pulse", 1L,
                    "def1", pulseCell, "minecraft:stone", "minecraft:redstone_block",
                    "pre-proof", "post-proof", false, 0L, MonotonicOrder.of(50L, 5_000L, 1L)), 5_100L);
            fx.authority().releaseFenceAfterAnchorProved("fence-fc-ps");
            fx.authority().beginPulseExtend(new PhysicalBlockAuthority.PulseExtendRequest(
                    "pulse-fc", 1L, "intent-fc-pe", "pls-e:pulse-fc:2:a1", pulseCell, "fence-fc-pe",
                    "{}", "expected-v1", 300L, 6_000L, 100L, 5_200L));
            fx.authority().commitPulseExtend("intent-fc-pe", new PulsePhysicalEvidence(
                    PulsePhysicalEvidence.Phase.EXTEND_LIVE, "pulse-fc", 2L, "pl-fc-pulse", 1L,
                    "def1", pulseCell, "minecraft:stone", "minecraft:redstone_block",
                    "pre-proof", "post-proof", false, 0L, MonotonicOrder.of(51L, 5_200L, 2L)), 5_400L);
            fx.authority().releaseFenceAfterAnchorProved("fence-fc-pe");
            fx.authority().beginPulseRestore(new PhysicalBlockAuthority.PulseRestoreRequest(
                    "pulse-fc", 2L, "intent-fc-pr", "pls-r:pulse-fc:2:a1", pulseCell, "fence-fc-pr",
                    "{}", "expected-v1", 100L, 5_500L));
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED,
                    fx.authority().commitPulseRestore("intent-fc-pr", new PulsePhysicalEvidence(
                            PulsePhysicalEvidence.Phase.RESTORE_MCA, "pulse-fc", 2L, "pl-fc-pulse",
                            1L, "def1", pulseCell, "minecraft:stone", "minecraft:redstone_block",
                            "pre-proof", "post-proof", true, 8L,
                            MonotonicOrder.of(52L, 5_500L, 2L)), 5_600L).branch());
            assertEquals(8L, count(c, "SELECT mirror_gen FROM chunk_sync_meta WHERE world_uuid = ?"
                    + " AND chunk_x = 2 AND chunk_z = 0", WORLD));
            assertEquals(0L, count(c,
                    "SELECT COUNT(*) FROM active_redstone_pulses WHERE pulse_id = 'pulse-fc'"));
            assertFalse(fx.authority().isCellClosedByPulse(pulseCell));
            assertEquals(0, fx.gate().livePermitCount());
            assertFalse(fx.gate().isHalted(), "first-chunk flows must commit, never HALT");
        }
    }

    @Test
    void drainingAndHaltedRejectNewPhysicalWorkWithoutPermitLeak() throws Exception {
        // P2-7: grant+linearizeNewWork at every physical boundary; DRAINING/HALTED refuse
        // new work before any write and leave no live permit behind.
        Fixture drainingFx = openFixture("gate-draining");
        try (BlocksDatabase db = drainingFx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = placeCell(drainingFx, "intent-place", "pl-gate", 3, 64, 3);
            assertEquals(0, drainingFx.gate().livePermitCount());
            drainingFx.gate().beginDrain();
            WorldCell cell = new WorldCell(WORLD, 5, 64, 5);
            assertThrows(IllegalStateException.class, () ->
                    drainingFx.authority().beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                            "intent-draining", "phys:intent-draining", ACTOR, "nonce-draining",
                            cell, WORLD_KEY, "def1", "expected-v1", "{}", BlocksDbTestSupport.SHA_D,
                            "fence-draining", 100L, 1_000L)));
            assertThrows(IllegalStateException.class, () ->
                    drainingFx.authority().commitBreakOnce(
                            new PhysicalBlockAuthority.BreakRequest(
                                    "intent-break-draining", "phys:intent-break-draining",
                                    placedCell.cell(), "pl-gate", 1L, "fence-break-draining",
                                    "{}", null, ACTOR,
                                    PhysicalBlockAuthority.DropMode.CREATIVE_NO_DROP, 100L, 2_000L),
                            breakEvidence(placedCell.cell(), "intent-break-draining")));
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM placed_block_intents"
                    + " WHERE intent_id = 'intent-draining'"), "no write may slip past DRAINING");
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-gate'"),
                    "rejected break leaves the placed row untouched");
            assertEquals(0, drainingFx.gate().livePermitCount(), "no permit leak under DRAINING");
        }

        Fixture haltedFx = openFixture("gate-halted");
        try (BlocksDatabase db2 = haltedFx.db()) {
            Connection c2 = db2.connection();
            haltedFx.gate().triggerHalt("gate-halt-test");
            assertThrows(IllegalStateException.class, () ->
                    haltedFx.authority().beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                            "intent-halted", "phys:intent-halted", ACTOR, "nonce-halted",
                            new WorldCell(WORLD, 6, 64, 6), WORLD_KEY, "def1", "expected-v1",
                            "{}", BlocksDbTestSupport.SHA_D, "fence-halted", 100L, 1_000L)));
            assertEquals(0L, count(c2, "SELECT COUNT(*) FROM placed_block_intents"
                    + " WHERE intent_id = 'intent-halted'"));
            assertEquals(0, haltedFx.gate().livePermitCount(), "no permit leak under HALTED");
        }
    }

    // ------------------------------------------------------------ P2-10 / P2-11 regressions

    /** Inventory double whose committed-delta apply can be switched to fail (P2-10). */
    private static final class FailingApplyInventory extends ConfirmedWorldInventory {
        volatile boolean failApply;

        FailingApplyInventory() {
            super(1L, Set.of());
        }

        @Override
        public synchronized void applyCommittedDelta(
                Set<ConfirmedCell> adds, Set<ConfirmedCell> removes) {
            if (failApply) {
                throw new IllegalStateException("simulated post-commit inventory failure");
            }
            super.applyCommittedDelta(adds, removes);
        }
    }

    private Fixture openFailingApplyFixture(String subdir) throws Exception {
        BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir.resolve(subdir));
        Connection c = db.connection();
        BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
        BlocksDbTestSupport.insertBlockDef(c, "def1");
        BlocksDbTestSupport.exec(c, "UPDATE block_defs SET revision = 1 WHERE block_def_id = 'def1'");
        RuntimeExecutionGate gate = new RuntimeExecutionGate();
        ConfirmedWorldInventory inventory = new FailingApplyInventory();
        return new Fixture(db, gate, inventory, new PhysicalBlockAuthority(db, gate, inventory));
    }

    @Test
    void postCommitPlaceInventoryFailureHaltsGateClass4() throws Exception {
        // P2-10: DB commit succeeds, then applyCommittedDelta fails -> gate HALTED as
        // class 4 with an explicit PostCommitHaltException (never unclassified/OPEN).
        Fixture fx = openFailingApplyFixture("post-commit-place");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = new WorldCell(WORLD, 21, 64, 21);
            fx.authority().beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                    "intent-pc", "phys:intent-pc", ACTOR, "nonce-pc", cell, WORLD_KEY, "def1",
                    "expected-v1", "{}", BlocksDbTestSupport.SHA_D, "fence-pc", 100L, 1_000L));
            fx.authority().markPlaceWorldObservedSubmitted("intent-pc", ACTOR, 1L, 1_100L);
            ((FailingApplyInventory) fx.inventory()).failApply = true;
            var placed = new PhysicalBlockAuthority.PlacedBlockData(
                    "pl-postcommit", WORLD_KEY, "def1", 1L, "minecraft:stone",
                    "minecraft:stone", 0, ACTOR);
            var ex = assertThrows(PhysicalBlockAuthority.PostCommitHaltException.class, () ->
                    fx.authority().commitPlaceCommitted("intent-pc", placed,
                            placeEvidence(cell, "intent-pc",
                                    PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, eventTiming()),
                            BlocksDbTestSupport.SHA_D, 1_200L));
            assertEquals(PhysicalBlockAuthority.FailureKind.ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT,
                    ex.failureKind());
            assertEquals(PhysicalBlockAuthority.FailureKind.ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT,
                    ex.toFinalizeResult().failureKind());
            assertEquals("intent-pc", ex.intentId());
            assertTrue(ex.getCause().getMessage().contains("simulated post-commit inventory failure"));
            assertEquals(GateState.HALTED, fx.gate().state());
            assertTrue(fx.gate().isHalted());
            assertEquals("HALTED_POST_COMMIT_INVENTORY_FAILED",
                    fx.gate().haltReason().orElseThrow());
            // The failure is post-commit: durable terminal state already landed.
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM placed_blocks"
                    + " WHERE placement_id = 'pl-postcommit'"));
            assertEquals("COMMITTED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-pc'"));
            assertEquals("COMMITTED_AWAITING_ANCHOR", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-pc'"));
            assertFalse(fx.inventory().containsCell(cell),
                    "failed apply leaves the in-memory mirror divergent (hence the halt)");
        }
    }

    @Test
    void postCommitBreakInventoryFailureHaltsGateClass4() throws Exception {
        // P2-10 (BREAK boundary 1): same post-commit classification on the break path.
        Fixture fx = openFailingApplyFixture("post-commit-break");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = placeCell(fx, "intent-place", "pl-break-pc", 22, 64, 22);
            ((FailingApplyInventory) fx.inventory()).failApply = true;
            PhysicalBlockAuthority.BreakRequest req = new PhysicalBlockAuthority.BreakRequest(
                    "intent-break-pc", "phys:intent-break-pc", placedCell.cell(), "pl-break-pc", 1L,
                    "fence-break-pc", "{}", null, ACTOR,
                    PhysicalBlockAuthority.DropMode.CREATIVE_NO_DROP, 100L, 2_000L);
            var ex = assertThrows(PhysicalBlockAuthority.PostCommitHaltException.class, () ->
                    fx.authority().commitBreakOnce(req, breakEvidence(placedCell.cell(), "intent-break-pc")));
            assertEquals(PhysicalBlockAuthority.FailureKind.ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT,
                    ex.failureKind());
            assertEquals(GateState.HALTED, fx.gate().state());
            assertEquals("HALTED_POST_COMMIT_INVENTORY_FAILED",
                    fx.gate().haltReason().orElseThrow());
            // Boundary-1 commit already landed in DB; only the mirror update failed.
            assertEquals(0L, count(c, "SELECT COUNT(*) FROM placed_blocks"
                    + " WHERE placement_id = 'pl-break-pc'"));
            assertEquals("COMMITTED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-break-pc'"));
            assertEquals("SKIP", queryString(c,
                    "SELECT status FROM drop_ledger WHERE placement_id = 'pl-break-pc'"));
            assertTrue(fx.inventory().containsCell(placedCell.cell()),
                    "failed apply leaves the mirror divergent (hence the halt)");
        }
    }

    @Test
    void pulseStartLastCommittedBoundaryStaysPreviousUntilCommit() throws Exception {
        // P2-11: at PULSE_START reserve the uncommitted boundary must NOT be recorded
        // as last_committed; it advances only inside commitPulseStart.
        Fixture fx = openFixture("pulse-last-committed");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            PlacedCell placedCell = placeCell(fx, "intent-place", "pl-pulse", 23, 64, 23);
            String boundary = "pls-s:pulse-1:1:a1";
            fx.authority().beginPulseStart(new PhysicalBlockAuthority.PulseStartRequest(
                    "intent-pulse-s", boundary, placedCell.cell(), "pl-pulse", 1L, "def1",
                    "minecraft:stone", "minecraft:stone", "minecraft:redstone_block", "pulse-1",
                    "fence-pulse-s", "{}", "expected-v1", "{}", "epoch-1", 200L, 5_000L, 100L, 5_000L));
            assertEquals(boundary, queryString(c,
                    "SELECT active_boundary_id FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"),
                    "active boundary is the in-flight attempt");
            String atReserve = queryString(c,
                    "SELECT last_committed_boundary_id FROM active_redstone_pulses"
                            + " WHERE pulse_id = 'pulse-1'");
            assertNotEquals(boundary, atReserve,
                    "PULSE_START must not store the uncommitted boundary as committed");
            assertEquals(PhysicalBlockAuthority.NO_COMMITTED_BOUNDARY_ID, atReserve,
                    "no previous committed boundary for a fresh pulse -> sentinel (none)");
            assertEquals("PREPARED", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"));

            fx.authority().commitPulseStart("intent-pulse-s",
                    pulseEvidence(PulsePhysicalEvidence.Phase.START_LIVE, 1L,
                            placedCell.cell(), false, 0L), 5_100L);
            assertEquals(boundary, queryString(c,
                    "SELECT last_committed_boundary_id FROM active_redstone_pulses"
                            + " WHERE pulse_id = 'pulse-1'"),
                    "last_committed advances to the boundary only upon commit");
            assertEquals("POWERED", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = 'pulse-1'"));
        }
    }

    // ------------------------------------------------------------ .mca negative Y

    @Test
    void mcaSectionVerifierNegativeYUniqueTag() {
        // Measured probes: floorDiv(y,16) with signed BYTE tags, negatives exact.
        assertEquals(-4, McaSectionVerifier.sectionYForBlockY(-64));
        assertEquals(-2, McaSectionVerifier.sectionYForBlockY(-17));
        assertEquals(-1, McaSectionVerifier.sectionYForBlockY(-16));
        assertEquals(-1, McaSectionVerifier.sectionYForBlockY(-1));
        assertEquals(0, McaSectionVerifier.sectionYForBlockY(0));
        assertEquals(19, McaSectionVerifier.sectionYForBlockY(319));
        assertEquals(15, McaSectionVerifier.localY(-1));
        assertEquals(0, McaSectionVerifier.localY(-64));

        List<McaSectionVerifier.TagObservation> sections = List.of(
                new McaSectionVerifier.TagObservation(-4, true),
                new McaSectionVerifier.TagObservation(-2, true),
                new McaSectionVerifier.TagObservation(-1, true),
                new McaSectionVerifier.TagObservation(0, true),
                new McaSectionVerifier.TagObservation(19, true));
        assertTrue(McaSectionVerifier.verifyUniqueSectionTag(sections, -17).proved());
        assertTrue(McaSectionVerifier.verifyUniqueSectionTag(sections, -64).proved());
        assertTrue(McaSectionVerifier.verifyChunkSections(sections, Set.of(-4, -2, -1, 0, 19)).proved());

        List<McaSectionVerifier.TagObservation> duplicated = List.of(
                new McaSectionVerifier.TagObservation(-1, true),
                new McaSectionVerifier.TagObservation(-1, true));
        var dup = McaSectionVerifier.verifyUniqueSectionTag(duplicated, -1);
        assertFalse(dup.proved());
        assertTrue(dup.violations().stream().anyMatch(v -> v.contains("duplicate")));

        var missing = McaSectionVerifier.verifyChunkSections(
                List.of(new McaSectionVerifier.TagObservation(0, true)), Set.of(-4, 0));
        assertFalse(missing.proved());
        assertTrue(missing.violations().stream().anyMatch(v -> v.contains("missing")));

        var wrongType = McaSectionVerifier.verifyChunkSections(
                List.of(new McaSectionVerifier.TagObservation(-2, false)), Set.of(-2));
        assertFalse(wrongType.proved());
        assertTrue(wrongType.violations().stream().anyMatch(v -> v.contains("BYTE")));
    }
}
