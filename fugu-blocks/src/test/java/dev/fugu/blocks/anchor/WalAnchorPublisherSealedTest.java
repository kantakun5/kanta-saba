package dev.fugu.blocks.anchor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.net.DbStudioActionPort;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * INIT_EMPTY sealed genesis (B-233b): with a supplied sealed restore-set id the
 * seq-1 checkpoint, its inventory snapshot, the mirror and the prev-chain digest
 * all carry that id; without one the legacy deployment-derived {@code rset-...}
 * genesis id is unchanged.
 */
class WalAnchorPublisherSealedTest {

    @TempDir
    Path tempDir;

    private static final String SEALED = "sealed-" + "b".repeat(32);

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

    @Test
    void genesisUsesSuppliedSealedRestoreSetIdEverywhere() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("sealed-case"));
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(dir)) {
            var wal = new ExternalWalStore(dir.resolve("external-anchor"), directory -> {});
            var gate = new RuntimeExecutionGate();
            var publisher = new DbStudioActionPort.WalAnchorPublisher(
                    wal, gate, () -> db, allReadableReader(), "dep1", 1L,
                    () -> 1_700_000_000_000L, SEALED);
            assertEquals(java.util.Optional.of(SEALED), publisher.sealedRestoreSetId());

            publisher.ensureInitialized();

            var entries = wal.readWalEntriesStrict();
            assertEquals(1, entries.size());
            var checkpoint = entries.get(0).checkpoint();
            assertEquals(1L, checkpoint.anchorSeq());
            assertEquals("INIT_EMPTY", checkpoint.boundaryPhase());
            assertEquals(SEALED, checkpoint.restoreSetId());
            assertEquals("init:" + SEALED, checkpoint.boundaryId());
            assertEquals(CanonicalStateDigest.genesisChainDigest("dep1", SEALED),
                    checkpoint.prevChainDigest());

            var snapshot = ExternalWalStore.parseSnapshotBytes(
                    Files.readAllBytes(wal.snapshotPath(1L)));
            assertEquals(SEALED, snapshot.restoreSetId());
            assertEquals(1L, snapshot.anchorSeq());
            assertTrue(snapshot.records().isEmpty());

            assertTrue(wal.readMirrorEntry().isPresent());
            assertEquals(SEALED, wal.readMirrorEntry().get().checkpoint().restoreSetId());

            assertEquals(1L, BlocksDbTestSupport.count(db.connection(),
                    "SELECT COUNT(*) FROM integrity_checkpoints WHERE anchor_seq = 1"
                            + " AND boundary_phase = 'INIT_EMPTY' AND restore_set_id = ?",
                    SEALED));
            assertTrue(wal.verifyExternalSelfConsistency().ok(),
                    wal.verifyExternalSelfConsistency().problems().toString());
        }
    }

    @Test
    void legacyGenesisIdIsUnchangedWithoutSealedId() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("legacy-case"));
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(dir)) {
            var wal = new ExternalWalStore(dir.resolve("external-anchor"), directory -> {});
            var gate = new RuntimeExecutionGate();
            var publisher = new DbStudioActionPort.WalAnchorPublisher(
                    wal, new AnchorPublishGate(wal, gate), gate, () -> db, allReadableReader(),
                    "dep1", 1L, () -> 1_700_000_000_000L);
            assertTrue(publisher.sealedRestoreSetId().isEmpty());

            publisher.ensureInitialized();

            var entries = wal.readWalEntriesStrict();
            assertEquals(1, entries.size());
            assertEquals("rset-dep1", entries.get(0).checkpoint().restoreSetId());
            var snapshot = ExternalWalStore.parseSnapshotBytes(
                    Files.readAllBytes(wal.snapshotPath(1L)));
            assertEquals("rset-dep1", snapshot.restoreSetId());
        }
    }
}
