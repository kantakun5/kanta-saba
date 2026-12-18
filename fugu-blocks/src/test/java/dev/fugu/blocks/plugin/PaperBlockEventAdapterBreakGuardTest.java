package dev.fugu.blocks.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.client.BlockTextureTokenService;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.compat.VaultEconomyGate;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.StartupClassificationReport;
import dev.fugu.blocks.net.BlocksWireRouter;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.order.SinkSettlementService;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.verify.UpstreamDrainAttestationVerifier;
import dev.fugu.blocks.vm.BlockScriptPolicyValidator;
import dev.fugu.blocks.world.ConfirmedWorldInventory;
import dev.fugu.blocks.world.EventFlowTimingTuple;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.blocks.world.McaTestFixtures;
import dev.fugu.blocks.world.MonotonicOrder;
import dev.fugu.blocks.world.PhysicalBlockAuthority;
import dev.fugu.blocks.world.PhysicalEvidence;
import dev.fugu.blocks.world.PlayerPhysicalEvidence;
import dev.fugu.blocks.world.RegionMcaFileReader;
import dev.fugu.blocks.world.RegionMcaProof;
import dev.fugu.blocks.world.TombstoneStoneEvidence;
import dev.fugu.blocks.world.WorldCell;
import dev.fugu.blocks.world.WorldProtectionListenerSupport;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.logging.Logger;
import org.bukkit.event.Event;
import org.bukkit.event.block.Action;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Round 2 N-3 + Round 3 (P1-1/P1-3/P2-1/P2-2): the {@code onBreakHighest}
 * pre-dispatch guards and the non-pulse physical proof wiring.
 * A {@code TOMBSTONE_PENDING} (stone-waiting) or {@code QUARANTINED} cell must be
 * cancelled fail-closed instead of entering the ACTIVE-only break commit, which
 * would throw in the writer lane and HALT the runtime. A pulse-owned cell
 * ({@code RESERVING}/{@code POWERED}/{@code RESTORING} and peers) must likewise
 * never reach {@code commitBreakOnce}. An already-cancelled event must never
 * start a physical flow (P1-3). PLACE/BREAK/PISTON/TOMBSTONE stamp a fresh chunk
 * mirror generation + intent into the real {@code .mca} before proof (P1-1), and
 * the tombstone-stone authority path is production-wired (P2-2).
 */
class PaperBlockEventAdapterBreakGuardTest {

    @TempDir
    Path tempDir;

    private static final String ACTOR = BlocksDbTestSupport.UUID1;
    private static final String WORLD = BlocksDbTestSupport.WORLD1;
    private static final String WORLD_KEY = "minecraft:overworld";

    @Test
    void tombstonePendingAndQuarantinedBreaksAreBlocked() {
        assertTrue(PaperBlockEventAdapter.breakBlockedByCellState("TOMBSTONE_PENDING"));
        assertTrue(PaperBlockEventAdapter.breakBlockedByCellState("QUARANTINED"));
    }

    @Test
    void activeAndUnknownCellStatesAreNotBlockedByThisGuard() {
        assertFalse(PaperBlockEventAdapter.breakBlockedByCellState("ACTIVE"));
        assertFalse(PaperBlockEventAdapter.breakBlockedByCellState(null));
        assertFalse(PaperBlockEventAdapter.breakBlockedByCellState(""));
    }

    @Test
    void alreadyCancelledEventsAreSkippedAtHighestPriority() {
        // P1-3: every HIGHEST handler returns before gate dispatch when cancelled.
        assertTrue(PaperBlockEventAdapter.shouldSkipAlreadyCancelled(true));
        assertFalse(PaperBlockEventAdapter.shouldSkipAlreadyCancelled(false));
    }

    @Test
    void tombstonePendingRoutingIsExact() {
        assertTrue(PaperBlockEventAdapter.isTombstonePendingCell("TOMBSTONE_PENDING"));
        assertFalse(PaperBlockEventAdapter.isTombstonePendingCell("ACTIVE"));
        assertFalse(PaperBlockEventAdapter.isTombstonePendingCell("QUARANTINED"));
        assertFalse(PaperBlockEventAdapter.isTombstonePendingCell(null));
    }

    @Test
    void everyActivePulseStateBlocksBreakAndNoRowDoesNot() {
        // P2-1: RESERVING/POWERED/RESTORING (brief) + durable ledger peers.
        assertTrue(PaperBlockEventAdapter.breakBlockedByActivePulseState("RESERVING"));
        assertTrue(PaperBlockEventAdapter.breakBlockedByActivePulseState("POWERED"));
        assertTrue(PaperBlockEventAdapter.breakBlockedByActivePulseState("RESTORING"));
        assertTrue(PaperBlockEventAdapter.breakBlockedByActivePulseState("PREPARED"));
        assertTrue(PaperBlockEventAdapter.breakBlockedByActivePulseState("EXTENDING"));
        assertTrue(PaperBlockEventAdapter.breakBlockedByActivePulseState("UNKNOWN"));
        assertFalse(PaperBlockEventAdapter.breakBlockedByActivePulseState(null));
        assertFalse(PaperBlockEventAdapter.breakBlockedByActivePulseState(""));
        assertFalse(PaperBlockEventAdapter.breakBlockedByActivePulseState("  "));
    }

    @Test
    void pulseLookupFailureIsFailClosed() {
        // P2-1: DB read failure (unknown ownership) blocks; proved absence does not.
        assertTrue(PaperBlockEventAdapter.breakBlockedByPulseLookup(true, null));
        assertTrue(PaperBlockEventAdapter.breakBlockedByPulseLookup(true, "POWERED"));
        assertFalse(PaperBlockEventAdapter.breakBlockedByPulseLookup(false, null));
        assertFalse(PaperBlockEventAdapter.breakBlockedByPulseLookup(false, ""));
        assertTrue(PaperBlockEventAdapter.breakBlockedByPulseLookup(false, "RESTORING"));
    }

    @Test
    void mainThreadPulseJudgementUsesOnlyCachePredicateAndFailsClosedWhenUnwired() {
        // Round 4 P1-1: the main-thread verdict is the cache predicate alone
        // (no SQLite anywhere in this judgement); unwired = fail-closed true.
        WorldCell cell = new WorldCell(WORLD, 1, 64, 1);
        assertTrue(PaperBlockEventAdapter.isPulseOwnedOnMain(null, cell),
                "unwired predicate must fail closed (treat the cell as pulse-owned)");
        AtomicBoolean owned = new AtomicBoolean(false);
        AtomicInteger evaluations = new AtomicInteger(0);
        Predicate<WorldCell> cache = c -> {
            evaluations.incrementAndGet();
            return owned.get();
        };
        assertFalse(PaperBlockEventAdapter.isPulseOwnedOnMain(cache, cell));
        owned.set(true);
        assertTrue(PaperBlockEventAdapter.isPulseOwnedOnMain(cache, cell));
        assertEquals(2, evaluations.get(),
                "verdict is exactly the cached predicate result, evaluated per call");
    }

    @Test
    void committedPlacementIsNeverRolledBackOnFailure() {
        // Round 4 P2-2: pre-commit failures roll back; COMMITTED never does.
        assertTrue(PaperBlockEventAdapter.shouldRollbackPlacedBlockOnFailure(false));
        assertFalse(PaperBlockEventAdapter.shouldRollbackPlacedBlockOnFailure(true));
    }

    @Test
    void postCommitHaltExceptionIsTreatedAsPostCommitAndNeverRolledBack() {
        // Round 5 P2: commitPlaceCommitted/commitTombstoneStone may throw
        // PostCommitHaltException after the DB transaction committed (the
        // adapter's committed flag is still false then) — the world effect
        // must never be rolled back to AIR / the stone never marked UNKNOWN.
        // Note: the real constructor is (intentId, failureKind, detail, cause).
        var postCommitEx = new PhysicalBlockAuthority.PostCommitHaltException("inv",
                PhysicalBlockAuthority.FailureKind.ANCHOR_SYNC_FAILED_AFTER_LOCAL_COMMIT,
                "post-commit failure", new RuntimeException("boom"));
        assertTrue(PaperBlockEventAdapter.isPostCommitFailure(false, postCommitEx));
        assertFalse(PaperBlockEventAdapter.shouldRollbackPlacedBlockOnFailure(
                PaperBlockEventAdapter.isPostCommitFailure(false, postCommitEx)));
        // Pre-commit failures are not post-commit and still roll back.
        assertFalse(PaperBlockEventAdapter.isPostCommitFailure(
                false, new IllegalStateException("pre-commit")));
        assertTrue(PaperBlockEventAdapter.shouldRollbackPlacedBlockOnFailure(false));
        // The committed flag alone also counts as post-commit.
        assertTrue(PaperBlockEventAdapter.isPostCommitFailure(
                true, new IllegalStateException("after-commit")));
    }

    @Test
    void interactFilterSkipsDenyNonRightClickOffHandAndNonActive() {
        // Round 4 P2-4: the fully-passing shape dispatches...
        assertFalse(PaperBlockEventAdapter.shouldSkipInteract(
                false, Action.RIGHT_CLICK_BLOCK, EquipmentSlot.HAND,
                true, false, false, true, "ACTIVE", true));
        // ...and every single deviation skips before any DB read.
        assertTrue(PaperBlockEventAdapter.shouldSkipInteract(
                true, Action.RIGHT_CLICK_BLOCK, EquipmentSlot.HAND,
                true, false, false, true, "ACTIVE", true),
                "DENY useInteractedBlock must skip");
        assertTrue(PaperBlockEventAdapter.shouldSkipInteract(
                false, Action.LEFT_CLICK_BLOCK, EquipmentSlot.HAND,
                true, false, false, true, "ACTIVE", true),
                "non-RIGHT_CLICK_BLOCK must skip");
        assertTrue(PaperBlockEventAdapter.shouldSkipInteract(
                false, Action.RIGHT_CLICK_BLOCK, EquipmentSlot.OFF_HAND,
                true, false, false, true, "ACTIVE", true),
                "OFF_HAND must skip");
        assertTrue(PaperBlockEventAdapter.shouldSkipInteract(
                false, Action.RIGHT_CLICK_BLOCK, EquipmentSlot.HAND,
                true, false, false, true, "TOMBSTONE_PENDING", true),
                "non-ACTIVE cell must skip");
        assertTrue(PaperBlockEventAdapter.shouldSkipInteract(
                false, Action.RIGHT_CLICK_BLOCK, EquipmentSlot.HAND,
                false, false, false, false, null, true),
                "no clicked block / no custom entry must skip");
        assertTrue(PaperBlockEventAdapter.shouldSkipInteract(
                false, Action.RIGHT_CLICK_BLOCK, EquipmentSlot.HAND,
                true, false, false, true, "ACTIVE", false),
                "unwired VM must skip");
        // Event.Result.DENY is the exact Bukkit verdict the handler compares against.
        assertEquals(Event.Result.DENY, Event.Result.valueOf("DENY"));
    }

    @Test
    void freshMirrorGenAdvancesMonotonically() {
        assertEquals(1L, PaperBlockEventAdapter.nextMirrorGen(0L));
        assertEquals(8L, PaperBlockEventAdapter.nextMirrorGen(7L));
    }

    /**
     * Round 7 P1: two independent adapter instances (restart simulation —
     * both physical sequences restart at the same value) must issue
     * disjoint durable IDs for place/break/piston/tombstone/brk-attempt
     * at the same seq, including every ID derived from them
     * (boundary / fence / nonce / drop-boundary).
     */
    @Test
    void runTagMakesEveryDurableIdUniqueAcrossInstancesAtSameSeq() {
        PaperBlockEventAdapter first = newRunTagAdapter();
        PaperBlockEventAdapter second = newRunTagAdapter();
        assertNotEquals(first.runTag(), second.runTag(),
                "independent instances must carry different run tags");
        assertTrue(first.runTag().matches("[0-9a-f]{24}"), first.runTag());
        assertTrue(second.runTag().matches("[0-9a-f]{24}"), second.runTag());

        long seq = 1L;
        List<String> firstIds = List.of(
                first.placeIntentId(seq), first.placePlacementId(seq),
                first.breakIntentId(seq), first.brkAttemptId(seq),
                first.pistonIntentId(seq), first.tombstoneIntentId(seq));
        List<String> secondIds = List.of(
                second.placeIntentId(seq), second.placePlacementId(seq),
                second.breakIntentId(seq), second.brkAttemptId(seq),
                second.pistonIntentId(seq), second.tombstoneIntentId(seq));
        assertEquals(firstIds.size(), new HashSet<>(firstIds).size(),
                "one instance must not reuse an ID across flows at the same seq");
        Set<String> overlap = new HashSet<>(firstIds);
        overlap.retainAll(secondIds);
        assertTrue(overlap.isEmpty(),
                "place/break/piston/tombstone/brk-attempt IDs must be disjoint across runs: " + overlap);

        // Derived IDs (boundary/fence/nonce) inherit uniqueness from the parents.
        List<String> firstDerived = derivedDurableIds(first, seq);
        List<String> secondDerived = derivedDurableIds(second, seq);
        Set<String> derivedOverlap = new HashSet<>(firstDerived);
        derivedOverlap.retainAll(secondDerived);
        assertTrue(derivedOverlap.isEmpty(),
                "derived boundary/fence/nonce IDs must be disjoint across runs: " + derivedOverlap);
    }

    private static List<String> derivedDurableIds(PaperBlockEventAdapter adapter, long seq) {
        String placeIntent = adapter.placeIntentId(seq);
        String breakIntent = adapter.breakIntentId(seq);
        String pistonIntent = adapter.pistonIntentId(seq);
        String tombstoneIntent = adapter.tombstoneIntentId(seq);
        return List.of(
                "phys-place:" + placeIntent, "fence-" + placeIntent, "nonce-" + placeIntent,
                "phys-break:" + breakIntent, "fence-" + breakIntent,
                "drop-boundary:" + breakIntent, "fence-drop-" + breakIntent,
                "phys-piston:" + pistonIntent, "fence-" + pistonIntent,
                "phys-tombstone:" + tombstoneIntent, "fence-" + tombstoneIntent);
    }

    private static PaperBlockEventAdapter newRunTagAdapter() {
        var router = new BlocksWireRouter(
                Set.of(), new ChunkSyncManager(),
                new BlocksWireRouter.OutboundSink() {
                    @Override
                    public void send(String playerUuid,
                            dev.fugu.contracts.blocks.BlockWireChannel channel, byte[] frame) {
                    }

                    @Override
                    public void chat(String playerUuid, String message) {
                    }
                },
                null, null, System::currentTimeMillis);
        return new PaperBlockEventAdapter(
                allocateTestPlugin(), fenceGcRuntime(new RuntimeExecutionGate()), router,
                () -> Map.of(), Set.of());
    }

    @Test
    void chunkMirrorStampEncodesGenIntentAndChunkExactlyAsReaderExpects() throws Exception {
        // P1-1: the stamp form (chunk_gen + palette index intent at chunkX/Z)
        // must be the form RegionMcaFileReader decodes from a real .mca.
        long freshGen = PaperBlockEventAdapter.nextMirrorGen(7L);
        var encoded = PaperBlockEventAdapter.encodeChunkMirrorStamp(
                WORLD, WORLD_KEY, 2, -1, freshGen, "intent-place-42");
        assertEquals(freshGen, encoded.chunkGen());
        assertEquals(freshGen, encoded.index().mirrorGen());
        assertEquals("intent-place-42", encoded.index().intentId());
        assertEquals(WORLD, encoded.index().worldUuid());
        assertEquals(WORLD_KEY, encoded.index().worldKey());
        assertEquals(2, encoded.index().chunkX());
        assertEquals(-1, encoded.index().chunkZ());
        assertTrue(dev.fugu.blocks.codec.ChunkPdcCodec.verifyRoundTrip(encoded));

        WorldCell cell = new WorldCell(WORLD, 40, 64, -9);
        Path folder = tempDir.resolve("stamp-world");
        McaTestFixtures.writeRegionChunk(folder, cell, "minecraft:stone", freshGen, "intent-place-42");
        assertTrue(RegionMcaFileReader.verifySuccessAfterImage(
                folder, cell, freshGen, "intent-place-42", "minecraft:stone").proved(),
                "stamped .mca must prove with the fresh gen/intent");
        assertFalse(RegionMcaFileReader.verifySuccessAfterImage(
                folder, cell, 7L, "intent-place-42", "minecraft:stone").proved(),
                "stale mirror gen must not prove");
        assertFalse(RegionMcaFileReader.verifySuccessAfterImage(
                folder, cell, freshGen, "intent-place-OLD", "minecraft:stone").proved(),
                "stale intent must not prove");
    }

    // ------------------------------------------------------------ DB-backed fixtures

    private record Fixture(
            BlocksDatabase db, RuntimeExecutionGate gate,
            ConfirmedWorldInventory inventory, PhysicalBlockAuthority authority, Path worldFolder) {}

    private Fixture openFixture(String subdir) throws Exception {
        Path base = tempDir.resolve(subdir);
        BlocksDatabase db = BlocksDbTestSupport.openFresh(base.resolve("db"));
        Connection c = db.connection();
        BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
        BlocksDbTestSupport.insertBlockDef(c, "def1");
        BlocksDbTestSupport.exec(c, "UPDATE block_defs SET revision = 1 WHERE block_def_id = 'def1'");
        RuntimeExecutionGate gate = new RuntimeExecutionGate();
        ConfirmedWorldInventory inventory = ConfirmedWorldInventory.emptyAt(1L);
        return new Fixture(db, gate, inventory, new PhysicalBlockAuthority(db, gate, inventory),
                base.resolve("world"));
    }

    private static EventFlowTimingTuple eventTiming() {
        return new EventFlowTimingTuple(10L, 11L, 1_000L, 12L, 1L, 1_100L, 1_200L,
                MonotonicOrder.of(12L, 1_200L, 1L));
    }

    private WorldCell placeCell(Fixture fx, String placementId, int x, int y, int z)
            throws Exception {
        WorldCell cell = new WorldCell(WORLD, x, y, z);
        fx.authority().beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                "intent-place-" + placementId, "phys:intent-place-" + placementId, ACTOR,
                "nonce-" + placementId, cell, WORLD_KEY, "def1", "expected-v1", "{}",
                BlocksDbTestSupport.SHA_D, "fence-place-" + placementId, 100L, 1_000L));
        fx.authority().markPlaceWorldObservedSubmitted(
                "intent-place-" + placementId, ACTOR, 1L, 1_100L);
        PlayerPhysicalEvidence evidence = new PlayerPhysicalEvidence(
                "PLACE", ACTOR, 1L, 0,
                BlocksDbTestSupport.SHA_B, BlocksDbTestSupport.SHA_C,
                List.of(cell), eventTiming(), "dat-proof",
                List.of(RegionMcaProof.successAfterImage(
                        cell.chunkX(), cell.chunkZ(), 7L, "intent-place-" + placementId,
                        "minecraft:stone", RegionMcaProof.ObservedProof.allMatchedForTest())),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, eventTiming().order());
        fx.authority().commitPlaceCommitted(
                "intent-place-" + placementId,
                new PhysicalBlockAuthority.PlacedBlockData(
                        placementId, WORLD_KEY, "def1", 1L, "minecraft:stone", "minecraft:stone",
                        0, ACTOR),
                evidence, BlocksDbTestSupport.SHA_D, 1_200L);
        fx.authority().releaseFenceAfterAnchorProved("fence-place-" + placementId);
        return cell;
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

    @Test
    void durablePulseRowBlocksBreakUntilItIsGone() throws Exception {
        // P2-1 DB-backed: pulseStateAt reads the live ledger row; the guard blocks
        // while POWERED owns the cell and releases only after the row is deleted.
        Fixture fx = openFixture("pulse-guard-db");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = placeCell(fx, "pl-guard", 8, 64, 8);
            assertEquals(null, PaperBlockEventAdapter.pulseStateAt(db, cell, "pl-guard", 1L));
            assertFalse(PaperBlockEventAdapter.breakBlockedByPulseLookup(
                    false, PaperBlockEventAdapter.pulseStateAt(db, cell, "pl-guard", 1L)));

            BlocksDbTestSupport.exec(c,
                    "INSERT INTO active_redstone_pulses(world_uuid, x, y, z, placement_id,"
                            + " placement_gen, block_def_id, host_material_key, original_block_data,"
                            + " expected_after_block_data, pulse_id, pulse_gen, active_boundary_id,"
                            + " last_committed_boundary_id, origin_json, pulse_state, expires_tick,"
                            + " epoch_id, expire_epoch_ms)"
                            + " VALUES (?, 8, 64, 8, 'pl-guard', 1, 'def1', 'minecraft:stone',"
                            + " 'minecraft:stone', 'minecraft:redstone_block', 'pulse-guard', 1,"
                            + " 'b1', 'b0', '{}', 'POWERED', 999, 'e1', 12345)",
                    WORLD);
            String state = PaperBlockEventAdapter.pulseStateAt(db, cell, "pl-guard", 1L);
            assertEquals("POWERED", state);
            assertTrue(PaperBlockEventAdapter.breakBlockedByPulseLookup(false, state),
                    "POWERED cell must be break-blocked (no HALT via commitBreakOnce)");

            BlocksDbTestSupport.exec(c, "DELETE FROM active_redstone_pulses WHERE pulse_id = 'pulse-guard'");
            assertEquals(null, PaperBlockEventAdapter.pulseStateAt(db, cell, "pl-guard", 1L));
        }
    }

    @Test
    void tombstoneStoneEvidenceBuildsAndCommitsAfterRealMcaProof() throws Exception {
        // P2-2: the exact evidence executeTombstoneStone commits (built via the
        // adapter's static factory) finalizes TOMBSTONE_STONE after a real .mca
        // three-point proof with the fresh mirror gen.
        Fixture fx = openFixture("tombstone-stone");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = placeCell(fx, "pl-tomb", 3, 64, 3);
            BlocksDbTestSupport.exec(c, "UPDATE block_defs SET lifecycle_state = 'DELETED_TOMBSTONE',"
                    + " deleted_actor_kind = 'CREATOR', deleted_boundary_id = 'del-boundary-1'"
                    + " WHERE block_def_id = 'def1'");
            BlocksDbTestSupport.exec(c,
                    "UPDATE placed_blocks SET cell_state = 'TOMBSTONE_PENDING' WHERE placement_id = 'pl-tomb'");
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET chunk_gen = 3, mirror_gen = 3,"
                    + " content_version = 1 WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0",
                    WORLD);

            fx.authority().beginTombstoneStone(new PhysicalBlockAuthority.TombstoneRequest(
                    "intent-stone", "stone:intent-stone", cell, "pl-tomb", 1L, "def1",
                    "fence-stone", "{}", "expected-v1", 100L, 3_000L));

            long freshGen = PaperBlockEventAdapter.nextMirrorGen(3L);
            assertEquals(4L, freshGen);
            McaTestFixtures.writeRegionChunk(
                    fx.worldFolder(), cell, "minecraft:stone", freshGen, "intent-stone");
            assertTrue(RegionMcaFileReader.verifySuccessAfterImage(
                    fx.worldFolder(), cell, freshGen, "intent-stone", "minecraft:stone").proved());

            TombstoneStoneEvidence evidence = PaperBlockEventAdapter.buildTombstoneStoneEvidence(
                    "def1", 1L, "DELETED_TOMBSTONE",
                    TombstoneStoneEvidence.DeleteAuditActorKind.CREATOR, "del-boundary-1",
                    cell, "pl-tomb", 1L,
                    "minecraft:stone", "minecraft:stone", 3L, freshGen,
                    MonotonicOrder.of(30L, 3_000L, 3L));
            assertTrue(evidence.isValid());
            var result = fx.authority().commitTombstoneStone("intent-stone", evidence, 3_100L);
            assertEquals(PhysicalBlockAuthority.Branch.COMMITTED, result.branch());
            assertEquals(0L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM placed_blocks WHERE placement_id = 'pl-tomb'"));
            assertEquals(4L, BlocksDbTestSupport.count(c,
                    "SELECT mirror_gen FROM chunk_sync_meta"
                            + " WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0", WORLD));
            assertFalse(fx.gate().isHalted(), "tombstone stone path must not halt the runtime");
            assertEquals("COMMITTED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = 'intent-stone'"));
        }
    }

    // ------------------------------------------------------------ Round 6 P1-2 FENCE_GC

    private static final class TestPlugin extends JavaPlugin {
        @Override
        public Logger getLogger() {
            return Logger.getLogger("PaperBlockEventAdapterBreakGuardTest");
        }
    }

    private static JavaPlugin allocateTestPlugin() {
        try {
            Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
            Field field = unsafeType.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            Object unsafe = field.get(null);
            Method allocate = unsafeType.getMethod("allocateInstance", Class.class);
            return (JavaPlugin) allocate.invoke(unsafe, TestPlugin.class);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("failed to allocate TestPlugin", ex);
        }
    }

    /** Test WAL double: real checkpoints (seq from 2), publish records the boundary. */
    private static final class RecordingAnchorPort implements DbStudioActionPort.AnchorPublishPort {
        private final RuntimeExecutionGate gate;
        private final Set<String> externallyCommitted = ConcurrentHashMap.newKeySet();
        private final List<String> publishedBoundaries = new ArrayList<>();
        private final List<EffectLaunchPermit> grantedPermits = new ArrayList<>();
        private final AtomicLong checkpointSequence = new AtomicLong(1L);

        RecordingAnchorPort(RuntimeExecutionGate gate) {
            this.gate = Objects.requireNonNull(gate, "gate");
        }

        @Override
        public void ensureInitialized() {}

        @Override
        public EffectLaunchPermit grantPublishPermit(
                String boundaryId, String phase, String domain) {
            EffectLaunchPermit permit = gate.grantPermit(boundaryId, phase + "_PUBLISH", domain,
                    EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, boundaryId, true).orElse(null);
            if (permit != null) {
                grantedPermits.add(permit);
            }
            return permit;
        }

        @Override
        public CanonicalStateDigest.AnchorCheckpoint nextCheckpoint(
                Connection connection, String boundaryId, long stepSeq, String phase,
                String outcome, String domain, String refId) throws SQLException {
            long seq = checkpointSequence.incrementAndGet();
            String canonical = CanonicalStateDigest.computeCanonicalStateDigest(connection);
            var raw = new CanonicalStateDigest.AnchorCheckpoint(
                    seq, seq, boundaryId, stepSeq, phase, outcome, domain, refId,
                    "dep1", 1L, "rset-dep1", null, null, null, null,
                    1L, canonical, "0".repeat(64), "0".repeat(64),
                    "a".repeat(64), "b".repeat(64), "c".repeat(64), "d".repeat(64),
                    System.currentTimeMillis());
            return ExternalWalStore.withEventChainDigest(raw);
        }

        @Override
        public long publishCheckpoint(
                CanonicalStateDigest.AnchorCheckpoint checkpoint, EffectLaunchPermit permit) {
            Objects.requireNonNull(checkpoint, "checkpoint");
            Objects.requireNonNull(permit, "permit");
            externallyCommitted.add(checkpoint.boundaryId());
            publishedBoundaries.add(checkpoint.boundaryId());
            gate.withdrawUnused(permit);
            return checkpoint.anchorSeq();
        }

        @Override
        public boolean isExternallyCommitted(String boundaryId) {
            return boundaryId != null && externallyCommitted.contains(boundaryId);
        }
    }

    private static FuguBlocksRuntime fenceGcRuntime(RuntimeExecutionGate gate) {
        BlockTextureTokenService.TokenEligibilityPort eligibility =
                new BlockTextureTokenService.TokenEligibilityPort() {
                    @Override
                    public Optional<BlockTextureTokenService.WorldSnapshot> worldSnapshot(
                            String playerUuid, String sha256) {
                        return Optional.empty();
                    }

                    @Override
                    public Optional<BlockTextureTokenService.DraftSnapshot> draftSnapshot(
                            String playerUuid, String draftId, String sha256) {
                        return Optional.empty();
                    }
                };
        var ports = new FuguBlocksRuntime.Ports(
                FuguBlocksRuntime.scriptPolicyPort(new BlockScriptPolicyValidator()),
                new PaperVmWorldPort(),
                new PaperVmPulsePort(() -> null),
                request -> CompletableFuture.completedFuture(
                        SinkSettlementService.SinkResult.ok("op-1")),
                (key, buyer, amount, reason, deployment, epoch) ->
                        new SinkSettlementService.CoreEvidence(true, 0L, true),
                (connection, context) -> {},
                eligibility,
                WorldProtectionListenerSupport.withoutSignShopProbe(),
                new ImmutableCustomBlockService(),
                new ChunkSyncManager(),
                gate);
        var facts = new FuguBlocksRuntime.GateFacts(
                () -> true,
                () -> VaultEconomyGate.Observation.VAULT_READY,
                () -> FuguBlocksRuntime.DependencyVerdict.ok(),
                () -> Map.of(),
                StartupClassificationReport::normalStart,
                () -> true,
                () -> new UpstreamDrainAttestationVerifier.VerificationResult(true, List.of(), null));
        return new FuguBlocksRuntime(facts, ports);
    }

    private PaperBlockEventAdapter fenceGcAdapter(Fixture fx, RecordingAnchorPort anchor) {
        var router = new BlocksWireRouter(
                Set.of(), new ChunkSyncManager(),
                new BlocksWireRouter.OutboundSink() {
                    @Override
                    public void send(String playerUuid,
                            dev.fugu.contracts.blocks.BlockWireChannel channel, byte[] frame) {
                    }

                    @Override
                    public void chat(String playerUuid, String message) {
                    }
                },
                null, null, System::currentTimeMillis);
        return new PaperBlockEventAdapter(
                allocateTestPlugin(), fenceGcRuntime(fx.gate()), router,
                () -> Map.of(), Set.of(),
                fx.authority(), null, null, anchor, () -> fx.db(), null,
                System::currentTimeMillis);
    }

    private static void acquireAwaiting(Connection c, String fenceId, String resourceKey,
            String ownerKind, String ownerId, String boundBoundaryId) throws Exception {
        ShortFenceGate.acquireShortTerm(
                c, fenceId, resourceKey, ownerKind, ownerId, null, boundBoundaryId, 0L);
        ShortFenceGate.markCommittedAwaitingAnchor(c, fenceId, boundBoundaryId);
    }

    private static void assertFenceGcReleased(Connection c, String fenceId) throws Exception {
        assertEquals(ShortFenceGate.STATE_RELEASED,
                ShortFenceGate.requireFence(c, fenceId).fenceState(),
                "fence must be RELEASED after FENCE_GC: " + fenceId);
        String gcBoundary = "fence-gc:" + fenceId;
        assertEquals("LOCAL_COMMIT", queryString(c,
                "SELECT boundary_phase FROM integrity_checkpoints WHERE boundary_id = ?", gcBoundary));
        assertEquals("FENCE_GC", queryString(c,
                "SELECT boundary_domain FROM integrity_checkpoints WHERE boundary_id = ?", gcBoundary));
        assertEquals(1L, BlocksDbTestSupport.count(c,
                "SELECT boundary_step_seq FROM integrity_checkpoints WHERE boundary_id = ?", gcBoundary));
        assertEquals("RELEASED", queryString(c,
                "SELECT boundary_outcome FROM integrity_checkpoints WHERE boundary_id = ?", gcBoundary));
        assertEquals(fenceId, queryString(c,
                "SELECT boundary_ref_id FROM integrity_checkpoints WHERE boundary_id = ?", gcBoundary));
        String storedLast = queryString(c,
                "SELECT canonical_state_digest FROM integrity_checkpoints"
                        + " ORDER BY anchor_seq DESC LIMIT 1");
        assertEquals(storedLast, queryString(c,
                "SELECT canonical_state_digest FROM integrity_checkpoints WHERE boundary_id = ?",
                gcBoundary),
                "FENCE_GC checkpoint must be the last checkpoint row");
        assertEquals(storedLast, CanonicalStateDigest.computeCanonicalStateDigest(c),
                "canonical digest after release must match the FENCE_GC checkpoint exactly");
    }

    @Test
    void fenceGcReleasesAwaitingFencesInSameTxAsLocalCommitCheckpoint() throws Exception {
        Fixture fx = openFixture("fence-gc");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            var anchor = new RecordingAnchorPort(fx.gate());
            var adapter = fenceGcAdapter(fx, anchor);
            WorldCell cell = new WorldCell(WORLD, 12, 64, 12);
            acquireAwaiting(c, "fence-gc-world", cell.resourceKey(), "WORLD_PHYSICAL",
                    "intent-gc-world", "phys-break:intent-gc-world");
            acquireAwaiting(c, "fence-drop-gc", "drop:pl-gc:1", "DROP", "pl-gc",
                    "drop-boundary:intent-gc-drop");
            acquireAwaiting(c, "fence-brk-gc", "brk:pl-gc:1", "BREAK_SCRIPT", "pl-gc",
                    "brk-vm:pl-gc:1:a1");

            adapter.releaseFenceWithCheckpoint("fence-gc-world");
            assertFenceGcReleased(c, "fence-gc-world");

            adapter.releaseFenceWithCheckpoint("fence-drop-gc");
            assertFenceGcReleased(c, "fence-drop-gc");

            adapter.releaseFenceWithCheckpoint("fence-brk-gc");
            assertFenceGcReleased(c, "fence-brk-gc");

            assertEquals(3L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM integrity_checkpoints"
                            + " WHERE boundary_phase = 'LOCAL_COMMIT' AND boundary_domain = 'FENCE_GC'"));
            assertEquals(List.of("fence-gc:fence-gc-world", "fence-gc:fence-drop-gc",
                    "fence-gc:fence-brk-gc"), anchor.publishedBoundaries);
        }
    }

    @Test
    void fenceGcRejectsActiveFenceWithoutCheckpointOrPermitLeak() throws Exception {
        Fixture fx = openFixture("fence-gc-active");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            var anchor = new RecordingAnchorPort(fx.gate());
            var adapter = fenceGcAdapter(fx, anchor);
            WorldCell cell = new WorldCell(WORLD, 20, 64, 20);
            ShortFenceGate.acquireShortTerm(c, "fence-gc-active", cell.resourceKey(),
                    "WORLD_PHYSICAL", "intent-gc-active", null, "phys-break:intent-gc-active", 0L);
            long checkpointsBefore = BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM integrity_checkpoints");

            assertThrows(IllegalStateException.class,
                    () -> adapter.releaseFenceWithCheckpoint("fence-gc-active"),
                    "ACTIVE fence must be refused by FENCE_GC release");

            assertEquals(checkpointsBefore, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM integrity_checkpoints"),
                    "no checkpoint may be written for a refused ACTIVE fence");
            assertEquals(0L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM integrity_checkpoints"
                            + " WHERE boundary_id = 'fence-gc:fence-gc-active'"));
            assertEquals(ShortFenceGate.STATE_ACTIVE,
                    ShortFenceGate.requireFence(c, "fence-gc-active").fenceState());
            assertFalse(anchor.publishedBoundaries.contains("fence-gc:fence-gc-active"));
            var permit = anchor.grantedPermits.stream()
                    .filter(p -> "fence-gc:fence-gc-active".equals(p.boundaryId()))
                    .findFirst().orElse(null);
            assertTrue(permit != null, "a GC permit was granted for the attempt");
            assertEquals(EffectLaunchPermit.PermitState.UNUSED_WITHDRAWN, permit.state(),
                    "the GC permit must be withdrawn on refusal, not leaked ISSUED");
            assertTrue(fx.gate().snapshotForPreservation().stream().noneMatch(p ->
                    "fence-gc:fence-gc-active".equals(p.boundaryId())
                            && p.state() == EffectLaunchPermit.PermitState.ISSUED),
                    "no ISSUED GC permit may survive a refused release");
        }
    }
}
