package dev.fugu.blocks.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.db.PlayerLineageStore;
import dev.fugu.blocks.vm.VmPulsePort;
import dev.fugu.blocks.world.ConfirmedWorldInventory;
import dev.fugu.blocks.world.EventFlowTimingTuple;
import dev.fugu.blocks.world.McaTestFixtures;
import dev.fugu.blocks.world.MonotonicOrder;
import dev.fugu.blocks.world.PhysicalBlockAuthority;
import dev.fugu.blocks.world.PhysicalEvidence;
import dev.fugu.blocks.world.PlayerPhysicalEvidence;
import dev.fugu.blocks.world.RegionMcaProof;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.world.WorldCell;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Round 2 N-3: {@link PaperVmPulsePort} unbound refusal plus the bound
 * {@code bindAuthority} path — START/EXTEND/RESTORE through
 * {@link PhysicalBlockAuthority} begin/commit, a fake {@code PulseWorldBridge}
 * that writes a real {@code .mca} chunk, and {@code RegionMcaFileReader}
 * verification. Bridge/disk failures must return UNKNOWN and quarantine the
 * pulse intent, never a fabricated STARTED/EXTENDED/RESTORED.
 */
class PaperVmPulsePortTest {

    @TempDir
    Path tempDir;

    private static final String ACTOR = BlocksDbTestSupport.UUID1;
    private static final String WORLD = BlocksDbTestSupport.WORLD1;
    private static final String WORLD_KEY = "minecraft:overworld";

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
        Path worldFolder = base.resolve("world");
        return new Fixture(db, gate, inventory, new PhysicalBlockAuthority(db, gate, inventory),
                worldFolder);
    }

    private static EventFlowTimingTuple eventTiming() {
        return new EventFlowTimingTuple(10L, 11L, 1_000L, 12L, 1L, 1_100L, 1_200L,
                MonotonicOrder.of(12L, 1_200L, 1L));
    }

    private WorldCell placeCell(Fixture fx, String placementId, int x, int y, int z)
            throws Exception {
        return placeCellInternal(fx, placementId, x, y, z, true);
    }

    /**
     * Round 5 anchored setup: same durable PLACE as {@link #placeCell} but the
     * PLACE short fence is left {@code COMMITTED_AWAITING_ANCHOR}; the test
     * records its bound boundary in the fake external WAL and the pulse
     * port's before-begin FENCE_GC releases it — no manual release call.
     */
    private WorldCell placeCellAnchoredSetup(Fixture fx, String placementId, int x, int y, int z)
            throws Exception {
        return placeCellInternal(fx, placementId, x, y, z, false);
    }

    private WorldCell placeCellInternal(
            Fixture fx, String placementId, int x, int y, int z, boolean releasePlaceFence)
            throws Exception {
        WorldCell cell = new WorldCell(WORLD, x, y, z);
        fx.authority().beginPlace(new PhysicalBlockAuthority.PlaceRequest(
                "intent-place-" + placementId, "phys:intent-place-" + placementId, ACTOR,
                "nonce-" + placementId, cell, WORLD_KEY, "def1", "expected-v1", "{}",
                BlocksDbTestSupport.SHA_D, "fence-place-" + placementId, 100L, 1_000L));
        fx.authority().markPlaceWorldObservedSubmitted(
                "intent-place-" + placementId, ACTOR, fx.inventory().size() == 0 ? 1L : 1L, 1_100L);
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
        if (releasePlaceFence) {
            fx.authority().releaseFenceAfterAnchorProved("fence-place-" + placementId);
        }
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

    private static long count(Connection c, String sql, Object... params) throws Exception {
        return BlocksDbTestSupport.count(c, sql, params);
    }

    /** Bridge double: applies by writing a real one-chunk .mca with the requested target. */
    private static final class FakeBridge implements PaperVmPulsePort.PulseWorldBridge {
        private final Path folder;
        private final List<String> targets = new ArrayList<>();
        private final List<Long> mirrors = new ArrayList<>();
        private final List<String> intents = new ArrayList<>();
        private boolean failApply;
        private boolean writeWrongBlock;

        FakeBridge(Path folder) {
            this.folder = folder;
        }

        @Override
        public String applyBlockAndSave(String worldUuid, int x, int y, int z,
                String targetBlockData, long mirrorGen, String intentId) {
            targets.add(targetBlockData);
            mirrors.add(mirrorGen);
            intents.add(intentId);
            if (failApply) {
                throw new IllegalStateException("simulated bridge failure");
            }
            try {
                String written = writeWrongBlock ? "minecraft:dirt" : targetBlockData;
                McaTestFixtures.writeRegionChunk(
                        folder, new WorldCell(worldUuid, x, y, z), written, mirrorGen, intentId);
            } catch (java.io.IOException ex) {
                throw new IllegalStateException("fake bridge .mca write failed", ex);
            }
            return targetBlockData;
        }

        @Override
        public Path worldFolder(String worldUuid) {
            return folder;
        }

        String lastIntentId() {
            return intents.get(intents.size() - 1);
        }

        List<String> intents() {
            return List.copyOf(intents);
        }
    }

    /**
     * Round 5 test double for the external WAL: {@code publishCheckpoint}
     * records every published boundary, and only a
     * {@code COMMITTED_BOUNDARY} publish enters the externally committed
     * set (the WAL proof — a {@code PRE_BOUNDARY} alone never counts, as in
     * {@code WalAnchorPublisher}); {@code isExternallyCommitted} answers
     * only from that recorded set — never from local fence state. Checkpoints are real
     * {@link CanonicalStateDigest.AnchorCheckpoint} rows (increasing seq,
     * chain digest stamped) so the production short-TX
     * {@code insertCheckpoint} persists them like the real publisher.
     */
    private static final class RecordingAnchorPort implements DbStudioActionPort.AnchorPublishPort {
        private final RuntimeExecutionGate gate;
        private final Set<String> externallyCommitted = ConcurrentHashMap.newKeySet();
        private final List<String> publishedBoundaries = new ArrayList<>();
        // Seq 1 is the INIT_EMPTY genesis row (schema CHECK); pulses start at 2.
        private final AtomicLong checkpointSequence = new AtomicLong(1L);

        RecordingAnchorPort(RuntimeExecutionGate gate) {
            this.gate = Objects.requireNonNull(gate, "gate");
        }

        /** Simulates a prior boundary already durable in the external WAL. */
        void recordCommittedBoundary(String boundaryId) {
            externallyCommitted.add(boundaryId);
        }

        @Override
        public void ensureInitialized() {}

        @Override
        public EffectLaunchPermit grantPublishPermit(
                String boundaryId, String phase, String domain) {
            return gate.grantPermit(boundaryId, phase + "_PUBLISH", domain,
                    EffectLaunchPermit.PathKind.LINEARIZABLE_LOCAL, boundaryId, true).orElse(null);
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
            if ("COMMITTED_BOUNDARY".equals(checkpoint.boundaryPhase())) {
                externallyCommitted.add(checkpoint.boundaryId());
            }
            publishedBoundaries.add(checkpoint.boundaryId());
            gate.withdrawUnused(permit);
            return checkpoint.anchorSeq();
        }

        @Override
        public boolean isExternallyCommitted(String boundaryId) {
            return boundaryId != null && externallyCommitted.contains(boundaryId);
        }
    }

    private static VmPulsePort.PulseRequest request(
            VmPulsePort.PulseRequestKind kind, String placementId, int duration,
            String existingPulseId, Long existingPulseGen) {
        return new VmPulsePort.PulseRequest(
                kind, WORLD, 8, 64, 8, placementId, 1L, "def1", duration, "origin-1", 0,
                existingPulseId, existingPulseGen, 100L, null);
    }

    @Test
    void unboundPortReturnsUnknownForAllKinds() {
        PaperVmPulsePort port = new PaperVmPulsePort(() -> null);
        assertEquals(VmPulsePort.PulseOutcome.UNKNOWN,
                port.requestStart(request(VmPulsePort.PulseRequestKind.START, "pl-1", 20, null, null))
                        .outcome());
        assertEquals(VmPulsePort.PulseOutcome.UNKNOWN,
                port.requestExtend(request(
                        VmPulsePort.PulseRequestKind.EXTEND, "pl-1", 20, "pulse-1", 1L)).outcome());
        assertEquals(VmPulsePort.PulseOutcome.UNKNOWN,
                port.requestRestore(request(
                        VmPulsePort.PulseRequestKind.RESTORE, "pl-1", 0, "pulse-1", 1L)).outcome());
        assertFalse(port.isAuthorityBound());
    }

    @Test
    void boundStartExtendRestoreRunsThroughAuthorityBridgeAndMca() throws Exception {
        Fixture fx = openFixture("bound-full");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = placeCell(fx, "pl-pulse", 8, 64, 8);
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET chunk_gen = 3, mirror_gen = 7,"
                    + " content_version = 1 WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0",
                    WORLD);
            FakeBridge bridge = new FakeBridge(fx.worldFolder());
            PaperVmPulsePort port = new PaperVmPulsePort(() -> db);
            port.bindAuthority(fx.authority(), bridge);
            assertTrue(port.isAuthorityBound());

            var started = port.requestStart(
                    request(VmPulsePort.PulseRequestKind.START, "pl-pulse", 20, null, null));
            assertEquals(VmPulsePort.PulseOutcome.STARTED, started.outcome(), started.detail());
            assertNotNull(started.pulseId());
            assertEquals(1L, started.pulseGen());
            assertEquals("POWERED", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()));
            assertTrue(fx.authority().isCellClosedByPulse(cell),
                    "START_LIVE must keep the cell closed");
            assertEquals(List.of("minecraft:redstone_block"), bridge.targets);
            assertEquals(Long.valueOf(0L), bridge.mirrors.get(0),
                    "live phases stamp no new mirror");
            assertTrue(port.findActivePulse(WORLD, 8, 64, 8, "pl-pulse", 1L).isPresent());
            fx.authority().releaseFenceAfterAnchorProved("fence-" + bridge.lastIntentId());

            var extended = port.requestExtend(request(
                    VmPulsePort.PulseRequestKind.EXTEND, "pl-pulse", 30,
                    started.pulseId(), 1L));
            assertEquals(VmPulsePort.PulseOutcome.EXTENDED, extended.outcome(), extended.detail());
            assertEquals(2L, extended.pulseGen());
            assertEquals(2L, count(c,
                    "SELECT pulse_gen FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()));
            assertEquals(130L, count(c,
                    "SELECT expires_tick FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()));
            assertTrue(fx.authority().isCellClosedByPulse(cell), "EXTEND keeps closure");
            fx.authority().releaseFenceAfterAnchorProved("fence-" + bridge.lastIntentId());

            var restored = port.requestRestore(request(
                    VmPulsePort.PulseRequestKind.RESTORE, "pl-pulse", 0,
                    started.pulseId(), 2L));
            assertEquals(VmPulsePort.PulseOutcome.RESTORED, restored.outcome(), restored.detail());
            assertEquals(8L, restored.mirrorGen(),
                    "restore stamps fresh gen = chunk_sync_meta 7 + 1");
            assertEquals("minecraft:stone", bridge.targets.get(2),
                    "restore target is the durable original block data");
            assertEquals(Long.valueOf(8L), bridge.mirrors.get(2));
            assertEquals(0L, count(c,
                    "SELECT COUNT(*) FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()));
            assertFalse(fx.authority().isCellClosedByPulse(cell),
                    "only RESTORE_MCA releases closure");
            assertEquals(8L, count(c, "SELECT mirror_gen FROM chunk_sync_meta"
                    + " WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0", WORLD));
            assertEquals("COMMITTED", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = ?",
                    bridge.lastIntentId()));

            // Round 3 P2-4: the RESTORE_MCA evidence must record the restored
            // ORIGINAL block data as expectedAfterBlockData (the powered block
            // recorded at pulse start must not be claimed as the after-image).
            String restoreEvidence = queryString(c,
                    "SELECT evidence_json FROM placed_block_intents WHERE intent_id = ?",
                    bridge.lastIntentId());
            assertNotNull(restoreEvidence);
            assertTrue(restoreEvidence.contains("\"pulsePhase\":\"RESTORE_MCA\""), restoreEvidence);
            assertTrue(restoreEvidence.contains("\"originalBlockData\":\"minecraft:stone\""),
                    restoreEvidence);
            assertTrue(restoreEvidence.contains("\"expectedAfterBlockData\":\"minecraft:stone\""),
                    restoreEvidence);
            assertFalse(restoreEvidence.contains(
                    "\"expectedAfterBlockData\":\"minecraft:redstone_block\""), restoreEvidence);

            // START evidence still legitimately records the powered after-image.
            String startIntent = bridge.intents().get(0);
            String startEvidence = queryString(c,
                    "SELECT evidence_json FROM placed_block_intents WHERE intent_id = ?",
                    startIntent);
            assertNotNull(startEvidence);
            assertTrue(startEvidence.contains("\"pulsePhase\":\"START_LIVE\""), startEvidence);
            assertTrue(startEvidence.contains(
                    "\"expectedAfterBlockData\":\"minecraft:redstone_block\""), startEvidence);
        }
    }

    @Test
    void boundRestoreWithWrongDiskBlockReturnsUnknownAndQuarantines() throws Exception {
        Fixture fx = openFixture("bound-restore-mismatch");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            placeCell(fx, "pl-pulse", 8, 64, 8);
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET chunk_gen = 3, mirror_gen = 7,"
                    + " content_version = 1 WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0",
                    WORLD);
            FakeBridge bridge = new FakeBridge(fx.worldFolder());
            PaperVmPulsePort port = new PaperVmPulsePort(() -> db);
            port.bindAuthority(fx.authority(), bridge);
            var started = port.requestStart(
                    request(VmPulsePort.PulseRequestKind.START, "pl-pulse", 20, null, null));
            assertEquals(VmPulsePort.PulseOutcome.STARTED, started.outcome(), started.detail());
            fx.authority().releaseFenceAfterAnchorProved("fence-" + bridge.lastIntentId());

            bridge.writeWrongBlock = true;
            var restored = port.requestRestore(request(
                    VmPulsePort.PulseRequestKind.RESTORE, "pl-pulse", 0,
                    started.pulseId(), 1L));
            assertEquals(VmPulsePort.PulseOutcome.UNKNOWN, restored.outcome());
            assertTrue(restored.detail().contains(".mca three-point proof failed"),
                    restored.detail());
            assertEquals("UNKNOWN", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()));
            assertEquals("UNKNOWN", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = ?",
                    bridge.lastIntentId()));
            assertEquals("ACTIVE", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?",
                    "fence-" + bridge.lastIntentId()),
                    "quarantined pulse keeps its fence ACTIVE");
            assertFalse(fx.gate().isHalted());
        }
    }

    @Test
    void boundStartWithFailingBridgeReturnsUnknownAndQuarantines() throws Exception {
        Fixture fx = openFixture("bound-start-bridge-fail");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            placeCell(fx, "pl-pulse", 8, 64, 8);
            FakeBridge bridge = new FakeBridge(fx.worldFolder());
            bridge.failApply = true;
            PaperVmPulsePort port = new PaperVmPulsePort(() -> db);
            port.bindAuthority(fx.authority(), bridge);

            var started = port.requestStart(
                    request(VmPulsePort.PulseRequestKind.START, "pl-pulse", 20, null, null));
            assertEquals(VmPulsePort.PulseOutcome.UNKNOWN, started.outcome());
            assertEquals("UNKNOWN", queryString(c,
                    "SELECT intent_state FROM placed_block_intents WHERE intent_id = ?",
                    bridge.lastIntentId()));
            assertEquals("UNKNOWN", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE placement_id = 'pl-pulse'"));
            assertEquals(1L, count(c, "SELECT COUNT(*) FROM cell_reservations WHERE intent_id = ?",
                    bridge.lastIntentId()), "UNKNOWN keeps reservations");
        }
    }

    /** Round 4 P2-4 double: records scheduled expiry tasks for manual firing. */
    private static final class RecordingScheduler implements PaperVmPulsePort.PulseExpiryScheduler {
        private final List<Long> delays = new ArrayList<>();
        private final List<Runnable> tasks = new ArrayList<>();

        @Override
        public void scheduleRestore(long delayTicks, Runnable restoreTask) {
            delays.add(delayTicks);
            tasks.add(restoreTask);
        }

        void runTask(int index) {
            tasks.get(index).run();
        }
    }

    @Test
    void pulseOwnedCacheFailClosedUntilReloadThenTracksStartAndRestore() throws Exception {
        // Round 4 P1-1: unloaded = fail-closed true; empty reload = false; START adds;
        // a DB reload sees the POWERED row; committed RESTORE removes.
        Fixture fx = openFixture("pulse-cache");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = placeCell(fx, "pl-pulse", 8, 64, 8);
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET chunk_gen = 3, mirror_gen = 7,"
                    + " content_version = 1 WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0",
                    WORLD);
            FakeBridge bridge = new FakeBridge(fx.worldFolder());
            PaperVmPulsePort port = new PaperVmPulsePort(() -> db);
            port.bindAuthority(fx.authority(), bridge);

            assertThrows(NullPointerException.class, () -> port.isCellPulseOwnedCached(null));
            assertTrue(port.isCellPulseOwnedCached(cell),
                    "never-loaded cache must fail closed (true)");
            assertTrue(port.isCellPulseOwnedCached(new WorldCell(WORLD, 9, 64, 9)));

            PaperVmPulsePort noDbPort = new PaperVmPulsePort(() -> null);
            assertThrows(SQLException.class, noDbPort::reloadActivePulseCellsFromDb);
            assertTrue(noDbPort.isCellPulseOwnedCached(cell),
                    "failed reload stays fail-closed");

            port.reloadActivePulseCellsFromDb();
            assertFalse(port.isCellPulseOwnedCached(cell), "empty reload proves no pulse");
            assertFalse(port.isCellPulseOwnedCached(new WorldCell(WORLD, 9, 64, 9)));

            var started = port.requestStart(
                    request(VmPulsePort.PulseRequestKind.START, "pl-pulse", 20, null, null));
            assertEquals(VmPulsePort.PulseOutcome.STARTED, started.outcome(), started.detail());
            assertTrue(port.isCellPulseOwnedCached(cell), "START adds the cell at begin");
            fx.authority().releaseFenceAfterAnchorProved("fence-" + bridge.lastIntentId());

            port.reloadActivePulseCellsFromDb();
            assertTrue(port.isCellPulseOwnedCached(cell),
                    "reload from DB sees the POWERED row");

            var restored = port.requestRestore(request(
                    VmPulsePort.PulseRequestKind.RESTORE, "pl-pulse", 0, started.pulseId(), 1L));
            assertEquals(VmPulsePort.PulseOutcome.RESTORED, restored.outcome(), restored.detail());
            assertFalse(port.isCellPulseOwnedCached(cell), "committed RESTORE removes the cell");

            port.reloadActivePulseCellsFromDb();
            assertFalse(port.isCellPulseOwnedCached(cell));
        }
    }

    @Test
    void pulseOwnedCacheStaysOwnedWhenRestoreFailsUnknown() throws Exception {
        // Round 4 P1-1: the cell is removed only after commitPulseRestore succeeds; a
        // bridge/.mca failure quarantines to UNKNOWN and the cell stays pulse-owned.
        Fixture fx = openFixture("pulse-cache-unknown");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = placeCell(fx, "pl-pulse", 8, 64, 8);
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET chunk_gen = 3, mirror_gen = 7,"
                    + " content_version = 1 WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0",
                    WORLD);
            FakeBridge bridge = new FakeBridge(fx.worldFolder());
            PaperVmPulsePort port = new PaperVmPulsePort(() -> db);
            port.bindAuthority(fx.authority(), bridge);
            port.reloadActivePulseCellsFromDb();
            assertFalse(port.isCellPulseOwnedCached(cell));

            var started = port.requestStart(
                    request(VmPulsePort.PulseRequestKind.START, "pl-pulse", 20, null, null));
            assertEquals(VmPulsePort.PulseOutcome.STARTED, started.outcome(), started.detail());
            assertTrue(port.isCellPulseOwnedCached(cell));
            fx.authority().releaseFenceAfterAnchorProved("fence-" + bridge.lastIntentId());

            bridge.writeWrongBlock = true;
            var restored = port.requestRestore(request(
                    VmPulsePort.PulseRequestKind.RESTORE, "pl-pulse", 0, started.pulseId(), 1L));
            assertEquals(VmPulsePort.PulseOutcome.UNKNOWN, restored.outcome());
            assertTrue(port.isCellPulseOwnedCached(cell),
                    "UNKNOWN restore must keep the cell pulse-owned");
            assertEquals("UNKNOWN", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()));
        }
    }

    @Test
    void expiryTimerAutoRestoresAfterStart() throws Exception {
        // Round 4 P2-4: START arms one expiry task; firing it runs requestRestore(gen 1)
        // to RESTORED and drops the cell from the cache.
        Fixture fx = openFixture("pulse-expiry-auto");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = placeCell(fx, "pl-pulse", 8, 64, 8);
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET chunk_gen = 3, mirror_gen = 7,"
                    + " content_version = 1 WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0",
                    WORLD);
            FakeBridge bridge = new FakeBridge(fx.worldFolder());
            PaperVmPulsePort port = new PaperVmPulsePort(() -> db);
            port.bindAuthority(fx.authority(), bridge);
            port.reloadActivePulseCellsFromDb();
            RecordingScheduler scheduler = new RecordingScheduler();
            assertThrows(NullPointerException.class, () -> port.bindExpiryScheduler(null));
            port.bindExpiryScheduler(scheduler);

            var started = port.requestStart(
                    request(VmPulsePort.PulseRequestKind.START, "pl-pulse", 20, null, null));
            assertEquals(VmPulsePort.PulseOutcome.STARTED, started.outcome(), started.detail());
            assertTrue(port.isCellPulseOwnedCached(cell));
            assertEquals(1, scheduler.tasks.size());
            assertEquals(20L, scheduler.delays.get(0));
            fx.authority().releaseFenceAfterAnchorProved("fence-" + bridge.lastIntentId());

            scheduler.runTask(0);

            assertEquals(0L, count(c,
                    "SELECT COUNT(*) FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()), "expiry timer must restore the pulse");
            assertFalse(fx.authority().isCellClosedByPulse(cell));
            assertFalse(port.isCellPulseOwnedCached(cell));
            assertEquals("minecraft:stone", bridge.targets.get(bridge.targets.size() - 1),
                    "timer restore reapplies the original block data");
        }
    }

    @Test
    void expiryTimerExtendSupersedesStaleGenerationTask() throws Exception {
        // Round 4 P2-4: EXTEND arms a second timer at gen 2. Firing the stale gen-1 task
        // is a generation-CAS no-op (REJECTED_CONFLICT inside requestRestore); only the
        // gen-2 task restores.
        Fixture fx = openFixture("pulse-expiry-extend");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = placeCell(fx, "pl-pulse", 8, 64, 8);
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET chunk_gen = 3, mirror_gen = 7,"
                    + " content_version = 1 WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0",
                    WORLD);
            FakeBridge bridge = new FakeBridge(fx.worldFolder());
            PaperVmPulsePort port = new PaperVmPulsePort(() -> db);
            port.bindAuthority(fx.authority(), bridge);
            port.reloadActivePulseCellsFromDb();
            RecordingScheduler scheduler = new RecordingScheduler();
            port.bindExpiryScheduler(scheduler);

            var started = port.requestStart(
                    request(VmPulsePort.PulseRequestKind.START, "pl-pulse", 20, null, null));
            assertEquals(VmPulsePort.PulseOutcome.STARTED, started.outcome(), started.detail());
            fx.authority().releaseFenceAfterAnchorProved("fence-" + bridge.lastIntentId());

            var extended = port.requestExtend(request(
                    VmPulsePort.PulseRequestKind.EXTEND, "pl-pulse", 30, started.pulseId(), 1L));
            assertEquals(VmPulsePort.PulseOutcome.EXTENDED, extended.outcome(), extended.detail());
            assertEquals(2L, extended.pulseGen());
            assertEquals(2, scheduler.tasks.size());
            assertEquals(20L, scheduler.delays.get(0));
            assertEquals(30L, scheduler.delays.get(1));
            fx.authority().releaseFenceAfterAnchorProved("fence-" + bridge.lastIntentId());

            int appliedBeforeStaleFire = bridge.targets.size();
            scheduler.runTask(0);
            assertEquals(appliedBeforeStaleFire, bridge.targets.size(),
                    "stale gen-1 timer must not touch the world (generation CAS)");
            assertEquals("POWERED", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()));
            assertEquals(2L, count(c,
                    "SELECT pulse_gen FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()));
            assertTrue(port.isCellPulseOwnedCached(cell));

            scheduler.runTask(1);
            assertEquals(0L, count(c,
                    "SELECT COUNT(*) FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()), "gen-2 timer must restore the pulse");
            assertFalse(fx.authority().isCellClosedByPulse(cell));
            assertFalse(port.isCellPulseOwnedCached(cell));
        }
    }

    @Test
    void anchoredStartExtendExpiryRestoreReleasesEveryPulseFence() throws Exception {
        // Round 5 P1 (FENCE_GC + step-6 publish): with the anchor port bound,
        // every pulse phase publishes its COMMITTED_BOUNDARY to the external
        // WAL and releases its own fence immediately — no manual fence
        // release anywhere in this flow. The prior PLACE fence, left
        // COMMITTED_AWAITING_ANCHOR by setup, is released by the before-begin
        // hand-over once its boundary is externally proved.
        // Round 6 P1-1/P1-2: each pulse boundary also records
        // PRE_BOUNDARY(step=1, domain=PULSE) after begin succeeds and before
        // any world effect, COMMITTED_BOUNDARY uses domain=PULSE, and every
        // fence release shares its TX with an FENCE_GC LOCAL_COMMIT
        // checkpoint so the final checkpoint digest matches the live
        // canonical digest (no LOCAL_DB_DIGEST_MISMATCH on clean restart).
        Fixture fx = openFixture("pulse-anchored-e2e");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            WorldCell cell = placeCellAnchoredSetup(fx, "pl-pulse", 8, 64, 8);
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET chunk_gen = 3, mirror_gen = 7,"
                    + " content_version = 1 WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0",
                    WORLD);
            FakeBridge bridge = new FakeBridge(fx.worldFolder());
            RecordingAnchorPort anchor = new RecordingAnchorPort(fx.gate());
            anchor.recordCommittedBoundary("phys:intent-place-pl-pulse");
            PaperVmPulsePort port = new PaperVmPulsePort(() -> db);
            port.bindAuthority(fx.authority(), bridge);
            port.bindAnchorPort(anchor, fx.gate());
            assertThrows(NullPointerException.class, () -> port.bindAnchorPort(null, fx.gate()));
            assertThrows(NullPointerException.class, () -> port.bindAnchorPort(anchor, null));
            port.reloadActivePulseCellsFromDb();
            RecordingScheduler scheduler = new RecordingScheduler();
            port.bindExpiryScheduler(scheduler);

            var started = port.requestStart(
                    request(VmPulsePort.PulseRequestKind.START, "pl-pulse", 20, null, null));
            assertEquals(VmPulsePort.PulseOutcome.STARTED, started.outcome(), started.detail());
            assertEquals("RELEASED", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?",
                    "fence-place-pl-pulse"),
                    "before-begin FENCE_GC releases the externally proved PLACE fence");
            String startFenceId = "fence-" + bridge.intents().get(0);
            assertEquals("RELEASED", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?", startFenceId),
                    "START publishes COMMITTED_BOUNDARY then releases its own fence");
            String startBoundary = "pls-s:" + started.pulseId() + ":1:a1";
            assertTrue(anchor.isExternallyCommitted(startBoundary), startBoundary);
            assertTrue(port.isCellPulseOwnedCached(cell));

            var extended = port.requestExtend(request(
                    VmPulsePort.PulseRequestKind.EXTEND, "pl-pulse", 30,
                    started.pulseId(), 1L));
            assertEquals(VmPulsePort.PulseOutcome.EXTENDED, extended.outcome(), extended.detail());
            assertEquals(2L, extended.pulseGen());
            String extendFenceId = "fence-" + bridge.intents().get(1);
            assertEquals("RELEASED", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?", extendFenceId),
                    "EXTEND publishes COMMITTED_BOUNDARY then releases its own fence");
            String extendBoundary = "pls-e:" + started.pulseId() + ":2:a1";
            assertTrue(anchor.isExternallyCommitted(extendBoundary), extendBoundary);
            assertEquals(2, scheduler.tasks.size());

            // Expiry timer (latest generation task) drives requestRestore.
            scheduler.runTask(1);
            assertEquals(0L, count(c,
                    "SELECT COUNT(*) FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()), "expiry timer must restore the pulse");
            String restoreFenceId = "fence-" + bridge.intents().get(2);
            assertEquals("RELEASED", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?",
                    restoreFenceId),
                    "RESTORE publishes COMMITTED_BOUNDARY then releases its own fence");
            String restoreBoundary = "pls-r:" + started.pulseId() + ":2:a1";
            assertTrue(anchor.isExternallyCommitted(restoreBoundary), restoreBoundary);
            // Round 6 publish order: before-begin FENCE_GC for the PLACE
            // fence, then per pulse phase PRE_BOUNDARY + COMMITTED_BOUNDARY
            // (same boundary id, steps 1 and 2) + its own FENCE_GC release.
            assertEquals(List.of(
                    "fence-gc:fence-place-pl-pulse",
                    startBoundary, startBoundary, "fence-gc:" + startFenceId,
                    extendBoundary, extendBoundary, "fence-gc:" + extendFenceId,
                    restoreBoundary, restoreBoundary, "fence-gc:" + restoreFenceId),
                    anchor.publishedBoundaries);

            // Round 6 P1-1: every pulse boundary has PRE(step=1) and
            // COMMITTED(step=2), both in domain PULSE.
            for (String boundary : List.of(startBoundary, extendBoundary, restoreBoundary)) {
                assertEquals(1L, count(c,
                        "SELECT COUNT(*) FROM integrity_checkpoints WHERE boundary_id = ?"
                                + " AND boundary_step_seq = 1 AND boundary_phase = 'PRE_BOUNDARY'"
                                + " AND boundary_domain = 'PULSE' AND boundary_outcome IS NULL",
                        boundary), boundary);
                assertEquals(1L, count(c,
                        "SELECT COUNT(*) FROM integrity_checkpoints WHERE boundary_id = ?"
                                + " AND boundary_step_seq = 2 AND boundary_phase = 'COMMITTED_BOUNDARY'"
                                + " AND boundary_domain = 'PULSE' AND boundary_outcome = 'COMMITTED'",
                        boundary), boundary);
            }

            // Round 6 P1-2: every released fence (the prior PLACE fence plus
            // the three pulse fences) has its FENCE_GC LOCAL_COMMIT(seq=1).
            for (String fenceId : List.of(
                    "fence-place-pl-pulse", startFenceId, extendFenceId, restoreFenceId)) {
                assertEquals(1L, count(c,
                        "SELECT COUNT(*) FROM integrity_checkpoints WHERE boundary_id = ?"
                                + " AND boundary_step_seq = 1 AND boundary_phase = 'LOCAL_COMMIT'"
                                + " AND boundary_domain = 'FENCE_GC' AND boundary_outcome = 'RELEASED'"
                                + " AND boundary_ref_id = ?",
                        "fence-gc:" + fenceId, fenceId), fenceId);
            }

            // Round 6 P1-2: the last checkpoint is the RESTORE fence GC and
            // its recorded canonical digest equals the live digest, so a
            // clean restart cannot hit LOCAL_DB_DIGEST_MISMATCH.
            assertEquals("fence-gc:" + restoreFenceId, queryString(c,
                    "SELECT boundary_id FROM integrity_checkpoints"
                            + " ORDER BY anchor_seq DESC LIMIT 1"));
            String latestCheckpointDigest = queryString(c,
                    "SELECT canonical_state_digest FROM integrity_checkpoints"
                            + " ORDER BY anchor_seq DESC LIMIT 1");
            assertNotNull(latestCheckpointDigest);
            assertEquals(latestCheckpointDigest,
                    CanonicalStateDigest.computeCanonicalStateDigest(c),
                    "final FENCE_GC checkpoint digest must match the live canonical digest");

            // Round 6 P1-2: no fence remains ACTIVE or awaiting anchor.
            assertEquals(0L, count(c,
                    "SELECT COUNT(*) FROM operation_fences"
                            + " WHERE fence_state IN ('ACTIVE', 'COMMITTED_AWAITING_ANCHOR')"));

            assertFalse(fx.authority().isCellClosedByPulse(cell));
            assertFalse(port.isCellPulseOwnedCached(cell));
            assertFalse(fx.gate().isHalted());
        }
    }

    @Test
    void unprovedAwaitingFenceBlocksExtendAndRestoreFailClosed() throws Exception {
        // Round 5 P1 (fail-closed hand-over): START commits locally on an
        // anchor-unbound port (step-6 publish lost, as after a crash), so its
        // fence stays COMMITTED_AWAITING_ANCHOR. Rewiring an anchor port
        // whose external WAL has no COMMITTED_BOUNDARY for that boundary must
        // never release the fence: EXTEND and RESTORE are both refused and
        // the pulse/fence state is untouched. (The pulse fence is never
        // manually released; only the pre-existing placeCell setup helper
        // releases the separate PLACE setup fence.)
        Fixture fx = openFixture("pulse-anchored-unproved");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            placeCell(fx, "pl-pulse", 8, 64, 8);
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET chunk_gen = 3, mirror_gen = 7,"
                    + " content_version = 1 WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0",
                    WORLD);
            FakeBridge bridge = new FakeBridge(fx.worldFolder());
            PaperVmPulsePort unboundPort = new PaperVmPulsePort(() -> db);
            unboundPort.bindAuthority(fx.authority(), bridge);

            var started = unboundPort.requestStart(
                    request(VmPulsePort.PulseRequestKind.START, "pl-pulse", 20, null, null));
            assertEquals(VmPulsePort.PulseOutcome.STARTED, started.outcome(), started.detail());
            String startFenceId = "fence-" + bridge.intents().get(0);
            String startBoundary = "pls-s:" + started.pulseId() + ":1:a1";
            assertEquals("COMMITTED_AWAITING_ANCHOR", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?", startFenceId));
            assertEquals(startBoundary, queryString(c,
                    "SELECT bound_boundary_id FROM operation_fences WHERE fence_id = ?",
                    startFenceId));

            RecordingAnchorPort anchor = new RecordingAnchorPort(fx.gate());
            assertFalse(anchor.isExternallyCommitted(startBoundary),
                    "external WAL has no COMMITTED_BOUNDARY for the START boundary");
            PaperVmPulsePort port = new PaperVmPulsePort(() -> db);
            port.bindAuthority(fx.authority(), bridge);
            port.bindAnchorPort(anchor, fx.gate());
            long preBeforeRefusals = count(c,
                    "SELECT COUNT(*) FROM integrity_checkpoints"
                            + " WHERE boundary_phase = 'PRE_BOUNDARY'");

            var extended = port.requestExtend(request(
                    VmPulsePort.PulseRequestKind.EXTEND, "pl-pulse", 30,
                    started.pulseId(), 1L));
            assertEquals(VmPulsePort.PulseOutcome.REJECTED_CONFLICT,
                    extended.outcome(), extended.detail());

            var restored = port.requestRestore(request(
                    VmPulsePort.PulseRequestKind.RESTORE, "pl-pulse", 0,
                    started.pulseId(), 1L));
            assertEquals(VmPulsePort.PulseOutcome.REJECTED_CONFLICT,
                    restored.outcome(), restored.detail());

            assertEquals("COMMITTED_AWAITING_ANCHOR", queryString(c,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?", startFenceId),
                    "unproved awaiting fence must never be released");
            assertEquals("POWERED", queryString(c,
                    "SELECT pulse_state FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()));
            assertEquals(1L, count(c,
                    "SELECT pulse_gen FROM active_redstone_pulses WHERE pulse_id = ?",
                    started.pulseId()));
            assertEquals(1, bridge.targets.size(),
                    "refused EXTEND/RESTORE must not touch the world");
            assertTrue(anchor.publishedBoundaries.isEmpty());
            // Round 6 P1-1: a begin refused on the unproved awaiting fence
            // publishes no PRE_BOUNDARY at all (clean, no orphan step=1).
            assertEquals(preBeforeRefusals, count(c,
                    "SELECT COUNT(*) FROM integrity_checkpoints"
                            + " WHERE boundary_phase = 'PRE_BOUNDARY'"),
                    "refused EXTEND/RESTORE must not add any PRE_BOUNDARY checkpoint");
            assertEquals(0L, count(c,
                    "SELECT COUNT(*) FROM integrity_checkpoints"
                            + " WHERE boundary_phase = 'PRE_BOUNDARY'"
                            + " AND boundary_domain = 'PULSE' AND boundary_id IN (?, ?)",
                    "pls-e:" + started.pulseId() + ":2:a1",
                    "pls-r:" + started.pulseId() + ":1:a1"));
            assertFalse(fx.gate().isHalted());
        }
    }

    private static Set<String> fenceIdsInDb(Connection c) throws Exception {
        Set<String> fenceIds = new HashSet<>();
        try (var ps = c.prepareStatement("SELECT fence_id FROM operation_fences");
                var rs = ps.executeQuery()) {
            while (rs.next()) {
                fenceIds.add(rs.getString(1));
            }
        }
        return fenceIds;
    }

    private static void assertDisjointIds(Set<String> first, Set<String> second, String label) {
        Set<String> overlap = new HashSet<>(first);
        overlap.retainAll(second);
        assertTrue(overlap.isEmpty(), label + " must be disjoint across runs, overlap=" + overlap);
    }

    /**
     * Round 7 P1 restart regression: the same DB and the same recording
     * anchor port go through a full START/EXTEND/RESTORE cycle on a first
     * {@link PaperVmPulsePort} instance, then a brand-new instance (its
     * {@code pulseSequence} restarts at 0, exactly like a server restart)
     * repeats START/EXTEND/RESTORE on the same cell. Pre-fix, both runs
     * issued {@code pulse-<placement>-<gen>-1-100} and
     * {@code intent-pulse-*-1..3}, colliding on the unique constraints
     * and halting at once; now every pulse/intent/boundary/fence ID is
     * run-unique, all six phases succeed, the last checkpoint digest
     * still matches the live canonical digest and no fence is left over.
     */
    @Test
    void restartedPortReissuesNoDurableIdAndFinishesClean() throws Exception {
        Fixture fx = openFixture("pulse-restart-run-tag");
        try (BlocksDatabase db = fx.db()) {
            Connection c = db.connection();
            placeCellAnchoredSetup(fx, "pl-pulse", 8, 64, 8);
            BlocksDbTestSupport.exec(c, "UPDATE chunk_sync_meta SET chunk_gen = 3, mirror_gen = 7,"
                    + " content_version = 1 WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0",
                    WORLD);
            FakeBridge bridge = new FakeBridge(fx.worldFolder());
            RecordingAnchorPort anchor = new RecordingAnchorPort(fx.gate());
            anchor.recordCommittedBoundary("phys:intent-place-pl-pulse");

            // First run: complete START -> EXTEND -> RESTORE.
            PaperVmPulsePort firstPort = new PaperVmPulsePort(() -> db);
            firstPort.bindAuthority(fx.authority(), bridge);
            firstPort.bindAnchorPort(anchor, fx.gate());
            firstPort.reloadActivePulseCellsFromDb();

            var firstStarted = firstPort.requestStart(
                    request(VmPulsePort.PulseRequestKind.START, "pl-pulse", 20, null, null));
            assertEquals(VmPulsePort.PulseOutcome.STARTED, firstStarted.outcome(),
                    firstStarted.detail());
            var firstExtended = firstPort.requestExtend(request(
                    VmPulsePort.PulseRequestKind.EXTEND, "pl-pulse", 30,
                    firstStarted.pulseId(), 1L));
            assertEquals(VmPulsePort.PulseOutcome.EXTENDED, firstExtended.outcome(),
                    firstExtended.detail());
            assertEquals(2L, firstExtended.pulseGen());
            var firstRestored = firstPort.requestRestore(request(
                    VmPulsePort.PulseRequestKind.RESTORE, "pl-pulse", 0,
                    firstStarted.pulseId(), 2L));
            assertEquals(VmPulsePort.PulseOutcome.RESTORED, firstRestored.outcome(),
                    firstRestored.detail());
            assertEquals(0L, count(c,
                    "SELECT COUNT(*) FROM active_redstone_pulses WHERE pulse_id = ?",
                    firstStarted.pulseId()));

            List<String> firstIntents = bridge.intents();
            assertEquals(3, firstIntents.size(), "one intent per pulse phase in run 1");
            List<String> firstBoundaries = List.copyOf(anchor.publishedBoundaries);
            Set<String> fencesAfterFirstRun = fenceIdsInDb(c);

            // Restart simulation: a fresh instance whose pulseSequence is
            // back at 0, rewired to the same DB, bridge and anchor port.
            PaperVmPulsePort secondPort = new PaperVmPulsePort(() -> db);
            assertNotEquals(firstPort.runTag(), secondPort.runTag(),
                    "restarted instance must carry a fresh run tag");
            assertTrue(secondPort.runTag().matches("[0-9a-f]{24}"), secondPort.runTag());
            secondPort.bindAuthority(fx.authority(), bridge);
            secondPort.bindAnchorPort(anchor, fx.gate());
            secondPort.reloadActivePulseCellsFromDb();
            assertFalse(secondPort.isCellPulseOwnedCached(new WorldCell(WORLD, 8, 64, 8)),
                    "no pulse remains after run 1 restore");

            var secondStarted = secondPort.requestStart(
                    request(VmPulsePort.PulseRequestKind.START, "pl-pulse", 20, null, null));
            assertEquals(VmPulsePort.PulseOutcome.STARTED, secondStarted.outcome(),
                    secondStarted.detail());
            var secondExtended = secondPort.requestExtend(request(
                    VmPulsePort.PulseRequestKind.EXTEND, "pl-pulse", 30,
                    secondStarted.pulseId(), 1L));
            assertEquals(VmPulsePort.PulseOutcome.EXTENDED, secondExtended.outcome(),
                    secondExtended.detail());
            assertEquals(2L, secondExtended.pulseGen());
            var secondRestored = secondPort.requestRestore(request(
                    VmPulsePort.PulseRequestKind.RESTORE, "pl-pulse", 0,
                    secondStarted.pulseId(), 2L));
            assertEquals(VmPulsePort.PulseOutcome.RESTORED, secondRestored.outcome(),
                    secondRestored.detail());
            assertEquals(0L, count(c,
                    "SELECT COUNT(*) FROM active_redstone_pulses WHERE pulse_id = ?",
                    secondStarted.pulseId()));

            List<String> secondIntents = bridge.intents().subList(
                    firstIntents.size(), bridge.intents().size());
            assertEquals(3, secondIntents.size(), "one intent per pulse phase in run 2");
            List<String> secondBoundaries = anchor.publishedBoundaries.subList(
                    firstBoundaries.size(), anchor.publishedBoundaries.size());

            // 1) No unique-constraint collision: all six phases succeeded
            // above on the same DB/anchor (any collision would have
            // surfaced as UNKNOWN/REJECTED_CONFLICT, never as success).
            assertFalse(fx.gate().isHalted());

            // 2) Run 1 and run 2 issued disjoint durable IDs of every kind.
            assertDisjointIds(
                    new HashSet<>(List.of(
                            firstStarted.pulseId(), firstExtended.pulseId(), firstRestored.pulseId())),
                    new HashSet<>(List.of(
                            secondStarted.pulseId(), secondExtended.pulseId(), secondRestored.pulseId())),
                    "pulseId");
            assertDisjointIds(new HashSet<>(firstIntents), new HashSet<>(secondIntents),
                    "intentId");
            assertDisjointIds(new HashSet<>(firstBoundaries), new HashSet<>(secondBoundaries),
                    "boundaryId");
            Set<String> firstFences = new HashSet<>();
            firstIntents.forEach(intent -> firstFences.add("fence-" + intent));
            Set<String> secondFences = new HashSet<>();
            secondIntents.forEach(intent -> secondFences.add("fence-" + intent));
            assertDisjointIds(firstFences, secondFences, "fenceId");
            // The same holds for the fences actually persisted in the DB:
            // run 2 added exactly its three new fences, none reused.
            Set<String> fencesAfterSecondRun = fenceIdsInDb(c);
            Set<String> secondRunDbFences = new HashSet<>(fencesAfterSecondRun);
            secondRunDbFences.removeAll(fencesAfterFirstRun);
            assertEquals(secondFences, secondRunDbFences,
                    "run 2 DB fences must be exactly its own three new fences");

            // 3) Final canonical digest matches the last checkpoint row
            // exactly (clean restart cannot hit LOCAL_DB_DIGEST_MISMATCH)
            // and no fence remains ACTIVE / COMMITTED_AWAITING_ANCHOR.
            String lastCheckpointDigest = queryString(c,
                    "SELECT canonical_state_digest FROM integrity_checkpoints"
                            + " ORDER BY anchor_seq DESC LIMIT 1");
            assertNotNull(lastCheckpointDigest);
            assertEquals(lastCheckpointDigest,
                    CanonicalStateDigest.computeCanonicalStateDigest(c),
                    "final checkpoint digest must match the live canonical digest");
            assertEquals(0L, count(c,
                    "SELECT COUNT(*) FROM operation_fences"
                            + " WHERE fence_state IN ('ACTIVE', 'COMMITTED_AWAITING_ANCHOR')"),
                    "no residual fence may remain after both runs");
            assertEquals(9L, count(c, "SELECT mirror_gen FROM chunk_sync_meta"
                    + " WHERE world_uuid = ? AND chunk_x = 0 AND chunk_z = 0", WORLD),
                    "each restore stamps one fresh mirror generation (7 -> 8 -> 9)");
        }
    }
}
