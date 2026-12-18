package dev.fugu.blocks.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.anchor.AnchorInventorySource;
import dev.fugu.blocks.anchor.AnchorTestSupport;
import dev.fugu.blocks.anchor.DelegatingExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.world.ConfirmedWorldInventory;
import dev.fugu.blocks.world.WorldCell;
import dev.fugu.contracts.codec.Sha256;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-233b SEEDED-STORED-DRAFT-SNAPSHOT (plan §2.2): the production
 * {@link AnchorInventorySource} capture and the snapshot-issuing
 * {@link DbStudioActionPort.WalAnchorPublisher} behavior.
 *
 * <p>Covers: (a) the legacy constructor keeps the exact empty-base behavior
 * even when a stored draft file exists; (b) a new source over a real Blocks
 * DB plus fake Gateway draft files publishes a snapshot-issuing checkpoint
 * whose snapshot matches the actual files and whose Gateway digest is
 * non-empty, with WAL self-consistency PASS; (c) unchanged inventory reuses
 * the base snapshot and a later change issues a new snapshot; (d) a missing
 * draft file fails closed with nothing published; (e) the production capture
 * record formats are exact and deterministic across all four areas.
 */
class AnchorInventorySnapshotTest {
    @TempDir
    Path tempDir;

    private static final String DRAFT_ID = "draft-inv-1";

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

    /** Minimal PNG bytes with a valid IHDR (96x16 strip): the probe reads magic + IHDR. */
    private static byte[] pngBytes(int width, int height, byte fill) {
        byte[] bytes = new byte[40];
        int[] magic = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        for (int i = 0; i < magic.length; i++) {
            bytes[i] = (byte) magic[i];
        }
        bytes[11] = 13;
        bytes[12] = 'I';
        bytes[13] = 'H';
        bytes[14] = 'D';
        bytes[15] = 'R';
        bytes[16] = (byte) (width >>> 24);
        bytes[17] = (byte) (width >>> 16);
        bytes[18] = (byte) (width >>> 8);
        bytes[19] = (byte) width;
        bytes[20] = (byte) (height >>> 24);
        bytes[21] = (byte) (height >>> 16);
        bytes[22] = (byte) (height >>> 8);
        bytes[23] = (byte) height;
        bytes[24] = 8;
        for (int i = 25; i < bytes.length; i++) {
            bytes[i] = fill;
        }
        return bytes;
    }

    /** Writes one real draft PNG + meta and inserts its STORED/FINISHED/OPEN row. */
    private static String insertStoredDraftAsset(
            BlocksDatabase db, Path gatewayRoot, String draftId, byte fill) throws Exception {
        Connection c = db.connection();
        if (BlocksDbTestSupport.count(
                c, "SELECT COUNT(*) FROM block_drafts WHERE draft_id = ?", draftId) == 0L) {
            BlocksDbTestSupport.insertDraft(c, draftId, BlocksDbTestSupport.UUID1);
        }
        byte[] png = pngBytes(96, 16, fill);
        String sha = Sha256.hex(Sha256.digest(png));
        Path dir = Files.createDirectories(gatewayRoot.resolve("draft").resolve(draftId));
        Files.write(dir.resolve(sha + ".png"), png);
        Files.writeString(dir.resolve("meta.properties"),
                "ownerUuid=" + BlocksDbTestSupport.UUID1
                        + "\ncreatedEpochSec=100\nexpiresEpochSec=9999\n");
        BlocksDbTestSupport.exec(c,
                "INSERT INTO draft_assets(draft_id, sha256, bytes, gateway_expires_epoch_sec,"
                        + " put_gen, observed_storage_gen, put_phase, delete_phase, status)"
                        + " VALUES (?, ?, ?, NULL, 0, 0, 'FINISHED', 'OPEN', 'STORED')",
                draftId, sha, (long) png.length);
        return sha;
    }

    /** Creates a minimal real Core inspection-copy DB (operations/postings/accounts). */
    private static SqliteReadOnlyOpener.InspectionCopySet createCoreCopy(
            Path coreCopyPath, boolean withRows) throws Exception {
        if (coreCopyPath.getParent() != null) {
            Files.createDirectories(coreCopyPath.getParent());
        }
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + coreCopyPath);
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE accounts (account_id TEXT PRIMARY KEY,"
                    + " player_id TEXT, account_kind TEXT NOT NULL, currency_id TEXT NOT NULL)");
            st.execute("CREATE TABLE operations (operation_id TEXT PRIMARY KEY,"
                    + " idempotency_key TEXT NOT NULL, payload_hash TEXT NOT NULL,"
                    + " status TEXT NOT NULL, deployment_id TEXT NOT NULL,"
                    + " control_epoch INTEGER NOT NULL, player_id TEXT,"
                    + " created_at_utc TEXT NOT NULL)");
            st.execute("CREATE TABLE postings (posting_id INTEGER PRIMARY KEY,"
                    + " operation_id TEXT NOT NULL, account_id TEXT NOT NULL,"
                    + " currency_id TEXT NOT NULL, amount_minor INTEGER NOT NULL,"
                    + " leg_kind TEXT NOT NULL)");
            if (withRows) {
                st.execute("INSERT INTO accounts VALUES ('acct-player', '"
                        + BlocksDbTestSupport.UUID2 + "', 'PLAYER', 'fugu_coin')");
                st.execute("INSERT INTO accounts VALUES ('system:sink', NULL, 'SINK', 'fugu_coin')");
                st.execute("INSERT INTO operations VALUES ('op-blocks-1',"
                        + " 'fugu-blocks:sink:1', '" + "c".repeat(64) + "', 'COMMITTED',"
                        + " 'dep1', 1, '" + BlocksDbTestSupport.UUID2 + "', '2026-01-01T00:00:00Z')");
                st.execute("INSERT INTO operations VALUES ('op-other-1', 'other:1', '"
                        + "d".repeat(64) + "', 'COMMITTED', 'dep1', 1, NULL,"
                        + " '2026-01-01T00:00:00Z')");
                st.execute("INSERT INTO postings VALUES (1, 'op-blocks-1', 'acct-player',"
                        + " 'fugu_coin', -1500, 'SINK')");
                st.execute("INSERT INTO postings VALUES (2, 'op-blocks-1', 'system:sink',"
                        + " 'fugu_coin', 1500, 'SINK')");
                st.execute("INSERT INTO postings VALUES (3, 'op-other-1', 'acct-player',"
                        + " 'fugu_coin', -5, 'TRANSFER')");
            }
        }
        return new SqliteReadOnlyOpener.InspectionCopySet("set-c", "gen-c", coreCopyPath);
    }

    private static FuguBlocksConfig validConfig(Path base, Path gatewayRoot, Path coreCopyPath) {
        Map<String, String> flat = new HashMap<>();
        flat.put("deployment-id", "dep1");
        flat.put("control-epoch", "1");
        flat.put("config-profile-id", "cfg-1");
        flat.put("run-execution-id", "run-1");
        flat.put("upstream-drain-controller.id", "controller-1");
        flat.put("upstream-drain-controller.attestation-path", base.resolve("att.json").toString());
        flat.put("upstream-drain-controller.hmac-secret", "test-hmac-secret");
        flat.put("preflight-proof-path", base.resolve("proof.json").toString());
        flat.put("external-anchor-dir", base.resolve("external-anchor").toString());
        flat.put("blocks-db-path", base.resolve("blocks.db").toString());
        flat.put("blocks-db.inspection-copy-set-id", "set-b");
        flat.put("blocks-db.inspection-copy-generation-proof", "gen-b");
        flat.put("blocks-db.inspection-copy-path", base.resolve("blocks-copy.db").toString());
        flat.put("core-db.inspection-copy-set-id", "set-c");
        flat.put("core-db.inspection-copy-generation-proof", "gen-c");
        flat.put("core-db.inspection-copy-path", coreCopyPath.toString());
        flat.put("gateway-blocks-root", gatewayRoot.toString());
        flat.put("worker-base-uri", "http://127.0.0.1:8791");
        flat.put("gateway-base-uri", "http://127.0.0.1:8810");
        flat.put("isolated-verification-mode", "true");
        flat.put("texture-token-master-secret", "test-secret-123");
        flat.put("worker-secret", "worker-secret-1");
        flat.put("gateway-media-secret", "gateway-secret-1");
        return FuguBlocksConfig.load(flat);
    }

    private DbStudioActionPort.WalAnchorPublisher sourcePublisher(
            ExternalWalStore wal, RuntimeExecutionGate gate, BlocksDatabase db,
            AnchorInventorySource source) {
        return new DbStudioActionPort.WalAnchorPublisher(
                wal, gate, () -> db, allReadableReader(), "dep1", 1L,
                () -> 1_700_000_000_000L, (String) null, source);
    }

    private void publishBoundary(
            DbStudioActionPort.WalAnchorPublisher publisher, BlocksDatabase db,
            String boundaryId) throws Exception {
        var permit = publisher.grantPublishPermit(boundaryId, "LOCAL_COMMIT", "DRAFT_LIFECYCLE");
        assertNotNull(permit);
        var cp = db.inImmediateTransaction(conn -> {
            var next = publisher.nextCheckpoint(conn, boundaryId, 1L, "LOCAL_COMMIT",
                    "COMMITTED", "DRAFT_LIFECYCLE", boundaryId);
            DbStudioActionPort.insertCheckpoint(conn, next);
            return next;
        });
        assertEquals(cp.anchorSeq(), publisher.publishCheckpoint(cp, permit));
        assertEquals(0, publisher.pendingInventoryCount(),
                "pending inventory decision must be removed after publish");
    }

    // ------------------------------------------------------------ (a) legacy mode

    @Test
    void legacyConstructorKeepsExactEmptyBaseBehaviorWithStoredDraftPresent() throws Exception {
        runLegacyCase("legacy-old-ctor", false);
        runLegacyCase("legacy-null-source", true);
    }

    private void runLegacyCase(String label, boolean explicitNullSource) throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve(label));
        Path gatewayRoot = dir.resolve("gw-root");
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(dir)) {
            String sha = insertStoredDraftAsset(db, gatewayRoot, DRAFT_ID, (byte) 0);
            assertNotNull(sha);
            var wal = new ExternalWalStore(dir.resolve("external-anchor"), directory -> {});
            var gate = new RuntimeExecutionGate();
            DbStudioActionPort.WalAnchorPublisher publisher = explicitNullSource
                    ? sourcePublisher(wal, gate, db, null)
                    : new DbStudioActionPort.WalAnchorPublisher(
                            wal, gate, () -> db, allReadableReader(), "dep1", 1L,
                            () -> 1_700_000_000_000L);
            assertFalse(publisher.hasInventorySource(), label);
            publisher.ensureInitialized();

            publishBoundary(publisher, db, "inv:legacy:" + label);

            var entries = wal.readWalEntriesStrict();
            assertEquals(2, entries.size(), label);
            var second = entries.get(1);
            assertEquals(1L, second.inventoryBaseAnchorSeq(),
                    "legacy mode must reference the seq-1 empty base snapshot: " + label);
            assertEquals("", second.externalInventoryDelta(), label);
            var empty = AnchorTestSupport.emptyDigests();
            assertEquals(empty.get(IndependentEvidenceArea.CORE),
                    second.checkpoint().coreIndependentDigest(), label);
            assertEquals(empty.get(IndependentEvidenceArea.WORLD),
                    second.checkpoint().worldIndependentDigest(), label);
            assertEquals(empty.get(IndependentEvidenceArea.PLAYERS),
                    second.checkpoint().playersIndependentDigest(), label);
            assertEquals(empty.get(IndependentEvidenceArea.GATEWAY),
                    second.checkpoint().gatewayIndependentDigest(),
                    "legacy mode never captures the stored draft: " + label);
            var baseSnapshot = ExternalWalStore.parseSnapshotBytes(
                    Files.readAllBytes(wal.snapshotPath(1L)));
            assertTrue(baseSnapshot.records().isEmpty(), label);
            assertFalse(Files.exists(wal.snapshotPath(2L)),
                    "legacy mode must not issue a seq-2 snapshot: " + label);
            assertTrue(publisher.baselineInventoryRecords().isEmpty(), label);
            assertTrue(wal.verifyExternalSelfConsistency().ok(),
                    label + " " + wal.verifyExternalSelfConsistency().problems());
        }
    }

    // ------------------------------------------------------------ (b) issuing snapshot

    @Test
    void inventorySourcePublishesSnapshotIssuingCheckpointMatchingRealFiles() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("issuing"));
        Path gatewayRoot = dir.resolve("gw-root");
        var coreCopy = createCoreCopy(dir.resolve("core-copy.db"), false);
        var config = validConfig(dir, gatewayRoot, coreCopy.dbPath());
        AtomicReference<ConfirmedWorldInventory> confirmed = new AtomicReference<>(null);
        var source = FuguBlocksPlugin.productionAnchorInventorySource(config, confirmed::get);

        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(dir)) {
            var wal = new ExternalWalStore(dir.resolve("external-anchor"), directory -> {});
            var gate = new RuntimeExecutionGate();
            var publisher = sourcePublisher(wal, gate, db, source);
            assertTrue(publisher.hasInventorySource());
            publisher.ensureInitialized();
            assertTrue(publisher.baselineInventoryRecords().isEmpty());

            String sha = insertStoredDraftAsset(db, gatewayRoot, DRAFT_ID, (byte) 0);
            publishBoundary(publisher, db, "inv:create-draft");

            var entries = wal.readWalEntriesStrict();
            assertEquals(2, entries.size());
            var second = entries.get(1);
            assertEquals(2L, second.inventoryBaseAnchorSeq(),
                    "changed inventory must issue its own snapshot at seq 2");
            assertEquals("", second.externalInventoryDelta());
            assertEquals(ExternalWalStore.snapshotManifestSha256(
                    ExternalWalStore.parseSnapshotBytes(Files.readAllBytes(wal.snapshotPath(2L)))),
                    second.inventorySnapshotManifestSha256());

            var snapshot = ExternalWalStore.parseSnapshotBytes(
                    Files.readAllBytes(wal.snapshotPath(2L)));
            assertEquals(2L, snapshot.anchorSeq());
            assertEquals(1, snapshot.records().size());
            var record = snapshot.records().get(0);
            byte[] fileBytes = Files.readAllBytes(
                    gatewayRoot.resolve("draft").resolve(DRAFT_ID).resolve(sha + ".png"));
            String actualSha = Sha256.hex(Sha256.digest(fileBytes));
            String expectedValue = "v1;bytes=" + fileBytes.length
                    + ";sha256=" + actualSha
                    + ";width=96;height=16"
                    + ";owner=" + BlocksDbTestSupport.UUID1
                    + ";created=100;expires=9999";
            assertEquals(IndependentEvidenceArea.GATEWAY, record.area());
            assertEquals("draft/" + DRAFT_ID + "/" + sha, record.key());
            assertEquals(expectedValue, record.value(),
                    "snapshot record must match the actual draft file on disk");
            assertEquals(sha, actualSha);

            var digests = ExternalWalStore.computeDigests(snapshot.records());
            assertEquals(digests.get(IndependentEvidenceArea.GATEWAY),
                    second.checkpoint().gatewayIndependentDigest());
            assertNotEquals(AnchorTestSupport.emptyDigests().get(IndependentEvidenceArea.GATEWAY),
                    second.checkpoint().gatewayIndependentDigest(),
                    "gateway digest must be non-empty once a stored draft is sealed");
            assertEquals(snapshot.records(), publisher.baselineInventoryRecords());
            assertTrue(wal.verifyExternalSelfConsistency().ok(),
                    wal.verifyExternalSelfConsistency().problems().toString());
            assertTrue(wal.readMirrorEntry().isPresent());
            assertTrue(second.storedEquals(wal.readMirrorEntry().get()));
        }
    }

    // ------------------------------------------------------------ (c) reuse then change

    @Test
    void unchangedInventoryReusesBaseSnapshotAndLaterChangeIssuesNewSnapshot() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("reuse"));
        Path gatewayRoot = dir.resolve("gw-root");
        var coreCopy = createCoreCopy(dir.resolve("core-copy.db"), false);
        var config = validConfig(dir, gatewayRoot, coreCopy.dbPath());
        AtomicReference<ConfirmedWorldInventory> confirmed = new AtomicReference<>(null);
        var source = FuguBlocksPlugin.productionAnchorInventorySource(config, confirmed::get);

        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(dir)) {
            var wal = new ExternalWalStore(dir.resolve("external-anchor"), directory -> {});
            var gate = new RuntimeExecutionGate();
            var publisher = sourcePublisher(wal, gate, db, source);
            publisher.ensureInitialized();

            insertStoredDraftAsset(db, gatewayRoot, DRAFT_ID, (byte) 0);
            publishBoundary(publisher, db, "inv:first");

            // Unchanged inventory: non-issuing row reusing the seq-2 base.
            publishBoundary(publisher, db, "inv:unchanged");
            var entries = wal.readWalEntriesStrict();
            assertEquals(3, entries.size());
            var third = entries.get(2);
            assertEquals(2L, third.inventoryBaseAnchorSeq());
            assertEquals(entries.get(1).inventorySnapshotManifestSha256(),
                    third.inventorySnapshotManifestSha256());
            assertEquals("", third.externalInventoryDelta());
            assertFalse(Files.exists(wal.snapshotPath(3L)),
                    "unchanged inventory must not write a seq-3 snapshot");
            assertEquals(entries.get(1).checkpoint().gatewayIndependentDigest(),
                    third.checkpoint().gatewayIndependentDigest());

            // Later change (second stored draft asset): new issuing snapshot.
            insertStoredDraftAsset(db, gatewayRoot, DRAFT_ID, (byte) 9);
            publishBoundary(publisher, db, "inv:changed");
            entries = wal.readWalEntriesStrict();
            assertEquals(4, entries.size());
            var fourth = entries.get(3);
            assertEquals(4L, fourth.inventoryBaseAnchorSeq());
            var snapshot4 = ExternalWalStore.parseSnapshotBytes(
                    Files.readAllBytes(wal.snapshotPath(4L)));
            assertEquals(2, snapshot4.records().size());
            assertNotEquals(third.checkpoint().gatewayIndependentDigest(),
                    fourth.checkpoint().gatewayIndependentDigest());
            assertEquals(snapshot4.records(), publisher.baselineInventoryRecords());
            assertTrue(wal.verifyExternalSelfConsistency().ok(),
                    wal.verifyExternalSelfConsistency().problems().toString());
        }
    }

    // ------------------------------------------------------------ (c2) pending keyed by (seq, boundary)

    /**
     * P2-2: pending inventory is keyed by (anchorSeq, boundaryId). The
     * surviving boundary builds its checkpoint first; a different boundary
     * then computes the same seq over changed inventory and its transaction
     * rolls back. Publishing the survivor must still use its own captured
     * records/digests (no digest mismatch, no halt); the rolled-back
     * boundary's orphaned pending entry is retained separately and inert.
     */
    @Test
    void rolledBackBoundaryAtSameSeqDoesNotMisbindSurvivorPublish() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("pending-key"));
        Path gatewayRoot = dir.resolve("gw-root");
        var coreCopy = createCoreCopy(dir.resolve("core-copy.db"), false);
        var config = validConfig(dir, gatewayRoot, coreCopy.dbPath());
        AtomicReference<ConfirmedWorldInventory> confirmed = new AtomicReference<>(null);
        var source = FuguBlocksPlugin.productionAnchorInventorySource(config, confirmed::get);

        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(dir)) {
            var wal = new ExternalWalStore(dir.resolve("external-anchor"), directory -> {});
            var gate = new RuntimeExecutionGate();
            var publisher = sourcePublisher(wal, gate, db, source);
            publisher.ensureInitialized();

            String firstSha = insertStoredDraftAsset(db, gatewayRoot, DRAFT_ID, (byte) 0);

            // Survivor builds seq 2 over the one-asset inventory and commits
            // its checkpoint row, but does not publish yet.
            String survivor = "inv:survivor-b";
            var survivorPermit = publisher.grantPublishPermit(
                    survivor, "LOCAL_COMMIT", "DRAFT_LIFECYCLE");
            assertNotNull(survivorPermit);
            var survivorCp = db.inImmediateTransaction(conn -> {
                var next = publisher.nextCheckpoint(conn, survivor, 1L, "LOCAL_COMMIT",
                        "COMMITTED", "DRAFT_LIFECYCLE", survivor);
                DbStudioActionPort.insertCheckpoint(conn, next);
                return next;
            });
            assertEquals(2L, survivorCp.anchorSeq());
            assertEquals(1, publisher.pendingInventoryCount());

            // Inventory changes, then a different boundary computes the same
            // seq and its transaction rolls back (pending recorded, then abandoned).
            insertStoredDraftAsset(db, gatewayRoot, DRAFT_ID, (byte) 9);
            String rolledBack = "inv:rolled-back-a";
            var rolledBackCp = new java.util.concurrent.atomic.AtomicReference<
                    dev.fugu.blocks.codec.CanonicalStateDigest.AnchorCheckpoint>();
            assertThrows(IllegalStateException.class, () -> db.inImmediateTransaction(conn -> {
                rolledBackCp.set(publisher.nextCheckpoint(conn, rolledBack, 1L, "LOCAL_COMMIT",
                        "COMMITTED", "DRAFT_LIFECYCLE", rolledBack));
                throw new IllegalStateException("simulated rollback");
            }));
            assertNotNull(rolledBackCp.get());
            assertEquals(2L, rolledBackCp.get().anchorSeq(),
                    "both boundaries compute seq 2 while seq 1 is the WAL tail");
            assertNotEquals(survivorCp.gatewayIndependentDigest(),
                    rolledBackCp.get().gatewayIndependentDigest(),
                    "the two captures see different inventory, so a seq-only pending key would misbind");
            assertEquals(2, publisher.pendingInventoryCount(),
                    "both boundaries keep separate pending entries");

            // Survivor publishes with its own records: no mismatch, no halt.
            assertEquals(survivorCp.anchorSeq(),
                    publisher.publishCheckpoint(survivorCp, survivorPermit));
            assertFalse(gate.isHalted(), "survivor publish must not halt");
            assertEquals(1, publisher.pendingInventoryCount(),
                    "only the rolled-back boundary's orphaned pending entry remains");

            var entries = wal.readWalEntriesStrict();
            assertEquals(2, entries.size());
            var second = entries.get(1);
            assertEquals(2L, second.inventoryBaseAnchorSeq());
            var snapshot = ExternalWalStore.parseSnapshotBytes(
                    Files.readAllBytes(wal.snapshotPath(2L)));
            assertEquals(1, snapshot.records().size(),
                    "the sealed snapshot must be the survivor's one-asset capture");
            assertEquals("draft/" + DRAFT_ID + "/" + firstSha, snapshot.records().get(0).key());
            assertEquals(ExternalWalStore.computeDigests(snapshot.records())
                            .get(IndependentEvidenceArea.GATEWAY),
                    second.checkpoint().gatewayIndependentDigest());
            assertEquals(survivorCp.gatewayIndependentDigest(),
                    second.checkpoint().gatewayIndependentDigest());
            assertTrue(wal.verifyExternalSelfConsistency().ok(),
                    wal.verifyExternalSelfConsistency().problems().toString());
        }
    }

    // ------------------------------------------------------------ (d) fail-closed mismatch

    @Test
    void missingDraftFileFailsClosedWithoutPublishOrWalRow() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("missing"));
        Path gatewayRoot = Files.createDirectories(dir.resolve("gw-root"));
        var coreCopy = createCoreCopy(dir.resolve("core-copy.db"), false);
        var config = validConfig(dir, gatewayRoot, coreCopy.dbPath());
        AtomicReference<ConfirmedWorldInventory> confirmed = new AtomicReference<>(null);
        var source = FuguBlocksPlugin.productionAnchorInventorySource(config, confirmed::get);

        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(dir)) {
            var wal = new ExternalWalStore(dir.resolve("external-anchor"), directory -> {});
            var gate = new RuntimeExecutionGate();
            var publisher = sourcePublisher(wal, gate, db, source);
            publisher.ensureInitialized();

            Connection c = db.connection();
            BlocksDbTestSupport.insertDraft(c, DRAFT_ID, BlocksDbTestSupport.UUID1);
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO draft_assets(draft_id, sha256, bytes, gateway_expires_epoch_sec,"
                            + " put_gen, observed_storage_gen, put_phase, delete_phase, status)"
                            + " VALUES (?, ?, 40, NULL, 0, 0, 'FINISHED', 'OPEN', 'STORED')",
                    DRAFT_ID, "e".repeat(64));

            var permit = publisher.grantPublishPermit(
                    "inv:missing", "LOCAL_COMMIT", "DRAFT_LIFECYCLE");
            assertNotNull(permit);
            assertThrows(IllegalStateException.class, () -> db.inImmediateTransaction(conn -> {
                var next = publisher.nextCheckpoint(conn, "inv:missing", 1L, "LOCAL_COMMIT",
                        "COMMITTED", "DRAFT_LIFECYCLE", "inv:missing");
                DbStudioActionPort.insertCheckpoint(conn, next);
                return next;
            }), "a DB row without its verified draft file must fail closed");

            assertEquals(1, wal.readWalEntriesStrict().size(),
                    "only the genesis row may exist after the failed capture");
            assertFalse(Files.exists(wal.snapshotPath(2L)));
            assertEquals(1L, BlocksDbTestSupport.count(
                    c, "SELECT COUNT(*) FROM integrity_checkpoints"),
                    "the rolled-back transaction must leave only the genesis checkpoint");
            assertEquals(0L, BlocksDbTestSupport.count(
                    c, "SELECT COUNT(*) FROM integrity_checkpoints WHERE anchor_seq = 2"));
            assertEquals(0, publisher.pendingInventoryCount(),
                    "no stale pending inventory decision may survive the failure");
            assertTrue(gate.isHalted(), "inventory capture failure must halt fail-closed");
        }
    }

    // ------------------------------------------------------------ (e) exact record formats

    @Test
    void productionCaptureRecordsAreExactDeterministicAndTokenSafe() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("format"));
        Path gatewayRoot = dir.resolve("gw-root");
        var coreCopy = createCoreCopy(dir.resolve("core-copy.db"), true);

        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(dir)) {
            Connection c = db.connection();
            String draftSha = insertStoredDraftAsset(db, gatewayRoot, DRAFT_ID, (byte) 0);

            // Gateway world asset: real file + UPLOADED_REFERENCED row.
            byte[] worldPng = pngBytes(96, 16, (byte) 3);
            String worldSha = Sha256.hex(Sha256.digest(worldPng));
            Path worldDir = Files.createDirectories(gatewayRoot.resolve("world"));
            Files.write(worldDir.resolve(worldSha + ".png"), worldPng);
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO world_texture_assets(sha256, bytes, asset_status,"
                            + " ever_put_submitted, observed_storage_gen, ref_count,"
                            + " created_epoch_sec) VALUES (?, ?, 'UPLOADED_REFERENCED', 1, 0, 1, 100)",
                    worldSha, (long) worldPng.length);

            // Committed player generation.
            BlocksDbTestSupport.exec(c,
                    "INSERT INTO player_asset_generations(actor_uuid, next_alloc_gen,"
                            + " min_committed_gen, last_committed_ref_id,"
                            + " last_committed_fingerprint, last_op_kind,"
                            + " last_tracked_state_digest, updated_epoch_ms)"
                            + " VALUES (?, 3, 1, 'phys-place:1', ?, 'PLACE', ?, 1000)",
                    BlocksDbTestSupport.UUID2, "f".repeat(64), "d".repeat(64));

            var confirmed = new ConfirmedWorldInventory(1L, Set.of(
                    ConfirmedWorldInventory.ConfirmedCell.of(
                            new WorldCell(BlocksDbTestSupport.WORLD1, 1, 64, 2),
                            "pl-1", 1L, "def1", 1L)));

            var first = FuguBlocksPlugin.captureAnchorInventoryRecords(
                    c, gatewayRoot, confirmed, coreCopy);
            var second = FuguBlocksPlugin.captureAnchorInventoryRecords(
                    c, gatewayRoot, confirmed, coreCopy);
            assertEquals(first, second, "capture must be deterministic");

            List<String> lines = new ArrayList<>();
            for (var record : first) {
                lines.add(record.canonicalLine());
                assertFalse(record.key().contains("|") || record.key().contains("\n"),
                        record.key());
                assertFalse(record.value().contains("|") || record.value().contains("\n"),
                        record.value());
                assertTrue(record.key().length() <= 512 && record.value().length() <= 512,
                        record.canonicalLine());
            }
            List<String> sorted = new ArrayList<>(lines);
            sorted.sort(String::compareTo);
            assertEquals(sorted, lines, "records must be sorted by canonical line");

            List<String> expected = List.of(
                    "CORE|op-blocks-1|v1;op;idempotencyKey=fugu-blocks:sink:1;payloadHash="
                            + "c".repeat(64) + ";status=COMMITTED;deployment=dep1;epoch=1",
                    "CORE|op-blocks-1:1|v1;posting;account=acct-player;currency=fugu_coin;"
                            + "amountMinor=-1500;legKind=SINK",
                    "CORE|op-blocks-1:2|v1;posting;account=system:sink;currency=fugu_coin;"
                            + "amountMinor=1500;legKind=SINK",
                    "GATEWAY|draft/" + DRAFT_ID + "/" + draftSha
                            + "|v1;bytes=40;sha256=" + draftSha
                            + ";width=96;height=16;owner=" + BlocksDbTestSupport.UUID1
                            + ";created=100;expires=9999",
                    "GATEWAY|world/" + worldSha + ".png"
                            + "|v1;bytes=40;sha256=" + worldSha + ";width=96;height=16",
                    "PLAYERS|" + BlocksDbTestSupport.UUID2
                            + "|v1;nextAllocGen=3;minCommittedGen=1;lastOpKind=PLACE;"
                            + "lastRefId=phys-place:1;lastFingerprint=" + "f".repeat(64)
                            + ";lastTrackedStateDigest=" + "d".repeat(64),
                    "WORLD|" + BlocksDbTestSupport.WORLD1 + ":1:64:2"
                            + "|v1;placementId=pl-1;placementGen=1;blockDefId=def1;defRevision=1");
            List<String> expectedSorted = new ArrayList<>(expected);
            expectedSorted.sort(String::compareTo);
            assertEquals(expectedSorted, lines,
                    "exact per-area record formats (unrelated Core rows excluded)");

            assertTrue(AnchorInventorySource.empty().capture(null).isEmpty());
        }
    }
}
