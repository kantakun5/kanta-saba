package dev.fugu.blocks.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.anchor.DelegatingExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.order.DeliveryGrantService;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * P1-4: a prior COMMITTED_AWAITING_ANCHOR fence releases only with an
 * independent ExternalWalStore COMMITTED_BOUNDARY proof — local fence state
 * alone (the old stub) must never pass previous=true.
 */
class PaperClaimPortStage2Test {
    @TempDir
    Path tempDir;

    /** N-7 probe: records whether isExternallyCommitted ran inside a DB transaction. */
    private static final class RecordingAnchorPort implements DbStudioActionPort.AnchorPublishPort {
        final DbStudioActionPort.WalAnchorPublisher delegate;
        final java.util.function.Supplier<BlocksDatabase> dbSupplier;
        final List<Boolean> externallyCommittedInsideTx = new ArrayList<>();

        RecordingAnchorPort(DbStudioActionPort.WalAnchorPublisher delegate,
                            java.util.function.Supplier<BlocksDatabase> dbSupplier) {
            this.delegate = delegate;
            this.dbSupplier = dbSupplier;
        }

        @Override
        public void ensureInitialized() {
            delegate.ensureInitialized();
        }

        @Override
        public dev.fugu.blocks.anchor.EffectLaunchPermit grantPublishPermit(
                String boundaryId, String phase, String domain) {
            return delegate.grantPublishPermit(boundaryId, phase, domain);
        }

        @Override
        public dev.fugu.blocks.codec.CanonicalStateDigest.AnchorCheckpoint nextCheckpoint(
                Connection connection, String boundaryId, long stepSeq, String phase,
                String outcome, String domain, String refId) throws SQLException {
            return delegate.nextCheckpoint(connection, boundaryId, stepSeq, phase, outcome, domain, refId);
        }

        @Override
        public long publishCheckpoint(
                dev.fugu.blocks.codec.CanonicalStateDigest.AnchorCheckpoint checkpoint,
                dev.fugu.blocks.anchor.EffectLaunchPermit permit) {
            return delegate.publishCheckpoint(checkpoint, permit);
        }

        @Override
        public boolean isExternallyCommitted(String boundaryId) {
            boolean insideTx;
            try {
                insideTx = !dbSupplier.get().connection().getAutoCommit();
            } catch (Exception ex) {
                insideTx = false;
            }
            externallyCommittedInsideTx.add(insideTx);
            return delegate.isExternallyCommitted(boundaryId);
        }
    }

    private static ExternalEvidenceReader allReadableReader() {
        Map<IndependentEvidenceArea, ExternalEvidenceReader.AreaProbe> probes =
                new EnumMap<>(IndependentEvidenceArea.class);
        for (var area : IndependentEvidenceArea.values()) {
            probes.put(area, request -> new ExternalEvidenceReader.AreaEvidence(
                    area, true, "READABLE", request.expectedTargetObservedGen(),
                    "a".repeat(64), Set.of()));
        }
        return new DelegatingExternalEvidenceReader(probes);
    }

    /** Minimal structurally-valid clean .dat (root compound + UUID string) so phase-1 is G0. */
    private static void writeCleanDat(Path worldFolder) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(baos)) {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(8);
            out.writeUTF("UUID");
            out.writeUTF(BlocksDbTestSupport.UUID1);
            out.writeByte(0);
        }
        Path dir = worldFolder.resolve("playerdata");
        Files.createDirectories(dir);
        try (var gz = new GZIPOutputStream(Files.newOutputStream(
                dir.resolve(BlocksDbTestSupport.UUID1 + ".dat")))) {
            gz.write(baos.toByteArray());
        }
    }

    private void publishBoundary(
            DbStudioActionPort.WalAnchorPublisher publisher, BlocksDatabase db,
            String boundaryId, long step, String phase, String outcome) throws Exception {
        var permit = publisher.grantPublishPermit(boundaryId, phase, "ORDER_PAYMENT");
        var cp = db.inImmediateTransaction(conn -> {
            var next = publisher.nextCheckpoint(conn, boundaryId, step, phase, outcome,
                    "ORDER_PAYMENT", boundaryId);
            DbStudioActionPort.insertCheckpoint(conn, next);
            return next;
        });
        publisher.publishCheckpoint(cp, permit);
    }

    @Test
    void claimBeginRequiresIndependentWalProofForPriorAwaitingFence() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            var gate = new RuntimeExecutionGate();
            var wal = new ExternalWalStore(tempDir.resolve("wal"), directory -> {});
            var publisher = new DbStudioActionPort.WalAnchorPublisher(
                    wal, gate, () -> db, allReadableReader(), "dep1", 1L, () -> 1_700_000_000_000L);
            publisher.ensureInitialized();
            Path worldFolder = tempDir.resolve("world");
            Files.createDirectories(worldFolder);
            writeCleanDat(worldFolder);
            var claimPort = new PaperClaimPort(
                    () -> db, new DeliveryGrantService(gate), gate,
                    () -> tempDir.resolve("gw"), () -> worldFolder,
                    () -> 1_700_000_000_000L, message -> {}, publisher, task -> task.run());

            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def-claim", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A);
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q-claim", "o-claim", "def-claim");
            BlocksDbTestSupport.exec(c,
                    "UPDATE block_orders SET order_kind = 'MASS_PRODUCE_COIN', quantity = 64,"
                            + " amount_minor = 10000, order_status = 'PAID_PENDING_DELIVERY'"
                            + " WHERE order_id = 'o-claim'");

            // Prior attempt's fence sits at COMMITTED_AWAITING_ANCHOR locally,
            // but its boundary is NOT in the external WAL: proof must fail.
            db.inImmediateTransactionVoid(conn -> {
                ShortFenceGate.acquireShortTerm(conn, "fence-prev", "order:o-claim",
                        "ORDER", "o-claim", "o-claim", "asset:prev-attempt", 1L);
                ShortFenceGate.markCommittedAwaitingAnchor(conn, "fence-prev", "asset:prev-attempt");
            });
            assertEquals(false, claimPort.previousFenceExternallyCommitted(db, "order:o-claim"),
                    "local COMMITTED_AWAITING_ANCHOR alone is not external proof");

            assertThrows(RuntimeException.class, () ->
                    claimPort.claim(BlocksDbTestSupport.UUID1, "o-claim", "req-1"));
            assertEquals(0L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM asset_attempts"),
                    "begin rolled back: no attempt without the independent WAL proof");

            // Publish the prior boundary to the external WAL (PRE + COMMITTED):
            // now the independent proof passes and begin releases the old fence.
            publishBoundary(publisher, db, "asset:prev-attempt", 1L, "PRE_BOUNDARY", null);
            publishBoundary(publisher, db, "asset:prev-attempt", 2L, "COMMITTED_BOUNDARY", "COMMITTED");
            assertTrue(publisher.isExternallyCommitted("asset:prev-attempt"));
            assertTrue(claimPort.previousFenceExternallyCommitted(db, "order:o-claim"));

            // Retry: begin succeeds (the offline player then closes NO_EFFECT
            // or UNKNOWN — either way the attempt row and the released prior
            // fence prove the begin boundary landed).
            try {
                claimPort.claim(BlocksDbTestSupport.UUID1, "o-claim", "req-1");
            } catch (RuntimeException expectedAfterBegin) {
                // NO_EFFECT classification may refuse after begin; begin itself is the proof point.
            }
            assertEquals(1L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM asset_attempts WHERE order_id = 'o-claim'"),
                    "begin landed after independent WAL proof");
            String prevState;
            try (var ps = c.prepareStatement(
                    "SELECT fence_state FROM operation_fences WHERE fence_id = 'fence-prev'");
                 var rs = ps.executeQuery()) {
                prevState = rs.next() ? rs.getString(1) : null;
            }
            assertEquals("RELEASED", prevState);
            assertTrue(wal.verifyExternalSelfConsistency().ok(),
                    wal.verifyExternalSelfConsistency().problems().toString());
        }
    }

    /**
     * N-7: previousFenceExternallyCommitted reads the fence in its own short
     * transaction and takes the WAL proof after that transaction ends — the
     * probe must never observe a held (autoCommit=false) writer transaction.
     * Local COMMITTED_AWAITING_ANCHOR state alone still never proves.
     */
    @Test
    void previousFenceProofIsReadOutsideTransaction() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            var gate = new RuntimeExecutionGate();
            var wal = new ExternalWalStore(tempDir.resolve("wal"), directory -> {});
            var publisher = new DbStudioActionPort.WalAnchorPublisher(
                    wal, gate, () -> db, allReadableReader(), "dep1", 1L, () -> 1_700_000_000_000L);
            publisher.ensureInitialized();
            var recording = new RecordingAnchorPort(publisher, () -> db);
            Path worldFolder = tempDir.resolve("world");
            Files.createDirectories(worldFolder);
            writeCleanDat(worldFolder);
            var claimPort = new PaperClaimPort(
                    () -> db, new DeliveryGrantService(gate), gate,
                    () -> tempDir.resolve("gw"), () -> worldFolder,
                    () -> 1_700_000_000_000L, message -> {}, recording, task -> task.run());

            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def-n7", BlocksDbTestSupport.UUID1, BlocksDbTestSupport.SHA_A);
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q-n7", "o-n7", "def-n7");
            db.inImmediateTransactionVoid(conn -> {
                ShortFenceGate.acquireShortTerm(conn, "fence-prev", "order:o-n7",
                        "ORDER", "o-n7", "o-n7", "asset:prev-n7", 1L);
                ShortFenceGate.markCommittedAwaitingAnchor(conn, "fence-prev", "asset:prev-n7");
            });
            assertFalse(claimPort.previousFenceExternallyCommitted(db, "order:o-n7"),
                    "local awaiting-anchor state alone is not external proof");
            publishBoundary(publisher, db, "asset:prev-n7", 1L, "PRE_BOUNDARY", null);
            assertFalse(claimPort.previousFenceExternallyCommitted(db, "order:o-n7"),
                    "a PRE_BOUNDARY WAL row is not a commit proof");
            publishBoundary(publisher, db, "asset:prev-n7", 2L, "COMMITTED_BOUNDARY", "COMMITTED");
            assertTrue(claimPort.previousFenceExternallyCommitted(db, "order:o-n7"),
                    "the COMMITTED_BOUNDARY WAL row is the independent proof");

            assertTrue(!recording.externallyCommittedInsideTx.isEmpty(),
                    "the proof must actually consult the anchor port");
            assertTrue(recording.externallyCommittedInsideTx.stream().noneMatch(b -> b),
                    "N-7: no WAL proof read may run inside a held DB transaction: "
                            + recording.externallyCommittedInsideTx);
        }
    }

    /**
     * N-7: isExternallyCommitted answers from the in-memory boundary index —
     * built by the one initialization read and updated on each successful
     * publish — never by re-scanning the WAL from disk. A COMMITTED_BOUNDARY
     * phase is never downgraded by a later phase for the same boundary.
     */
    @Test
    void walIndexAnswersWithoutDiskRescanAndFreshPublisherLoadsIndex() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            var gate = new RuntimeExecutionGate();
            var wal = new ExternalWalStore(tempDir.resolve("wal"), directory -> {});
            var publisher = new DbStudioActionPort.WalAnchorPublisher(
                    wal, gate, () -> db, allReadableReader(), "dep1", 1L, () -> 1_700_000_000_000L);
            publisher.ensureInitialized();
            publishBoundary(publisher, db, "asset:pre-only", 1L, "PRE_BOUNDARY", null);
            publishBoundary(publisher, db, "asset:committed-one", 1L, "PRE_BOUNDARY", null);
            publishBoundary(publisher, db, "asset:committed-one", 2L, "COMMITTED_BOUNDARY", "COMMITTED");
            assertFalse(publisher.isExternallyCommitted("asset:pre-only"));
            assertTrue(publisher.isExternallyCommitted("asset:committed-one"));
            assertFalse(publisher.isExternallyCommitted("asset:never-published"));
            assertEquals("COMMITTED_BOUNDARY",
                    publisher.boundaryPhaseIndexSnapshot().get("asset:committed-one"));
            assertEquals("PRE_BOUNDARY",
                    publisher.boundaryPhaseIndexSnapshot().get("asset:pre-only"));

            // A later non-commit phase for the same boundary must not downgrade the proof.
            publishBoundary(publisher, db, "asset:committed-one", 3L, "INTERMEDIATE_UPDATE", null);
            assertTrue(publisher.isExternallyCommitted("asset:committed-one"),
                    "COMMITTED_BOUNDARY is never downgraded by a later phase");

            // Fresh publisher (restart): the index is rebuilt by the one-time
            // initialization read, outside any transaction.
            var restarted = new DbStudioActionPort.WalAnchorPublisher(
                    wal, gate, () -> db, allReadableReader(), "dep1", 1L, () -> 1_700_000_000_000L);
            assertTrue(restarted.isExternallyCommitted("asset:committed-one"));
            assertFalse(restarted.isExternallyCommitted("asset:pre-only"));

            // With the WAL directory gone, the memory index still answers —
            // proving no per-call disk scan happens on the hot path.
            Files.move(tempDir.resolve("wal"), tempDir.resolve("wal-moved-away"));
            assertTrue(publisher.isExternallyCommitted("asset:committed-one"),
                    "N-7: the answer comes from the memory index, not a disk rescan");
            assertFalse(publisher.isExternallyCommitted("asset:never-published"));
        }
    }
}
