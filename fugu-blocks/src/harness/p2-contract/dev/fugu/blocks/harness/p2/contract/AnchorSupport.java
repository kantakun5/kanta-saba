package dev.fugu.blocks.harness.p2.contract;

import dev.fugu.blocks.anchor.AnchorPublishGate;
import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.anchor.ExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.anchor.StartupClassifier;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksSchemaDdl;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Isolated ExternalWalStore / AnchorPublishGate / StartupClassifier fixtures
 * built inside the verifier (temp work dirs only, no-op dir syncer on Windows).
 * Mirrors AnchorTestSupport + StartupClassifierTest fixture shapes.
 */
final class AnchorSupport {
    private AnchorSupport() {}

    static final String DEP = "deploy-test-1";
    static final String RSET = "rset-1";

    /** Real run time captured once per process: deterministic checkpoint stamps within the run. */
    static long runBaseMs = System.currentTimeMillis();

    static String genesisPrev() {
        return CanonicalStateDigest.genesisChainDigest(DEP, RSET);
    }

    static Map<IndependentEvidenceArea, String> emptyDigests() {
        return ExternalWalStore.computeDigests(List.of());
    }

    static Map<IndependentEvidenceArea, String> digestsOf(List<ExternalWalStore.InventoryRecord> records) {
        return ExternalWalStore.computeDigests(records);
    }

    static CanonicalStateDigest.AnchorCheckpoint checkpoint(
            long seq, String boundaryId, long step, String phase, String outcome,
            String domain, String ref, String prev, String canonical,
            Map<IndependentEvidenceArea, String> digests) {
        var raw = new CanonicalStateDigest.AnchorCheckpoint(
                seq, seq, boundaryId, step, phase, outcome, domain, ref,
                DEP, 1L, RSET, null, null, null, null,
                1L, canonical, DbFixtures.SHA_C, prev,
                digests.get(IndependentEvidenceArea.CORE),
                digests.get(IndependentEvidenceArea.WORLD),
                digests.get(IndependentEvidenceArea.PLAYERS),
                digests.get(IndependentEvidenceArea.GATEWAY),
                runBaseMs + seq);
        return ExternalWalStore.withEventChainDigest(raw);
    }

    static ExternalWalStore.InventorySnapshot emptySnapshot(long seq) {
        return new ExternalWalStore.InventorySnapshot(seq, RSET, 0L, List.of());
    }

    static ExternalWalStore newStore(Path dir) {
        return new ExternalWalStore(dir, directory -> {});
    }

    static ExternalWalStore.PublishReceipt publishInit(ExternalWalStore store, String canonical)
            throws IOException {
        var cp = checkpoint(1L, "init:" + RSET, 1L, "INIT_EMPTY", null, "INIT", RSET,
                genesisPrev(), canonical, emptyDigests());
        return store.publish(new ExternalWalStore.PublishEnvelope(
                cp, 1L, null, 0L, "", emptySnapshot(1L), null));
    }

    static ExternalWalStore.PublishReceipt publishNormal(
            ExternalWalStore store, String boundaryId, String phase, String outcome,
            String domain, String delta, Map<IndependentEvidenceArea, String> digests,
            String canonical, long restoreGen) throws IOException {
        var entries = store.readWalEntriesStrict();
        long seq = entries.size() + 1L;
        String prev = entries.isEmpty() ? genesisPrev()
                : entries.get(entries.size() - 1).checkpoint().eventChainDigest();
        var cp = checkpoint(seq, boundaryId, 1L, phase, outcome, domain, boundaryId,
                prev, canonical, digests);
        return store.publish(new ExternalWalStore.PublishEnvelope(
                cp, 1L, ExternalWalStore.snapshotManifestSha256(emptySnapshot(1L)),
                restoreGen, delta, null, null));
    }

    static void insertCheckpoint(Connection connection, CanonicalStateDigest.AnchorCheckpoint cp)
            throws Exception {
        String sql = "INSERT INTO integrity_checkpoints("
                + "anchor_seq, wal_line_seq, boundary_id, boundary_step_seq, boundary_phase,"
                + " boundary_outcome, boundary_domain, boundary_ref_id, deployment_id,"
                + " control_epoch, restore_set_id, restore_manifest_sha256,"
                + " supersedes_restore_set_id, supersedes_anchor_seq, restored_from_local_seq,"
                + " schema_version, canonical_state_digest, event_chain_digest, prev_chain_digest,"
                + " core_independent_digest, world_independent_digest, players_independent_digest,"
                + " gateway_independent_digest, created_epoch_ms)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            List<Object> values = cp.stored24();
            for (int i = 0; i < values.size(); i++) {
                ps.setObject(i + 1, values.get(i));
            }
            ps.executeUpdate();
        }
    }

    // ---------------------------------------------------------- publish gate

    static ExternalEvidenceReader.AreaEvidence areaEvidence(
            IndependentEvidenceArea area, boolean readable, String state, long gen, Set<String> unresolved) {
        return new ExternalEvidenceReader.AreaEvidence(area, readable, state, gen,
                "a".repeat(64), unresolved);
    }

    static ExternalEvidenceReader.CapturedEvidence captured(
            long base, long restoreGen, long targetGen, Set<String> unresolved) {
        Map<IndependentEvidenceArea, ExternalEvidenceReader.AreaEvidence> areas =
                new EnumMap<>(IndependentEvidenceArea.class);
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            areas.put(area, areaEvidence(area, true, "READABLE", targetGen, unresolved));
        }
        return new ExternalEvidenceReader.CapturedEvidence(
                base, restoreGen, targetGen, areas, unresolved,
                EnumSet.allOf(IndependentEvidenceArea.class));
    }

    static EffectLaunchPermit grantedExternal(RuntimeExecutionGate gate, String boundary) {
        var permit = gate.grantPermit(boundary, "EXECUTE_EFFECT", "TEST",
                EffectLaunchPermit.PathKind.EXTERNAL_HANDOFF, "attempt-" + boundary, true).orElseThrow();
        var handed = gate.handoffExternalEffect(permit, permit.boundHaltEpoch());
        if (handed != RuntimeExecutionGate.HandoffResult.HANDED_OFF) {
            throw new IllegalStateException("external handoff refused: " + handed);
        }
        return permit;
    }

    static AnchorPublishGate.PublishCommand.Builder baseCommand(
            ExternalEvidenceReader reader, EffectLaunchPermit permit,
            ExternalWalStore store, long targetGen) {
        return AnchorPublishGate.PublishCommand.builder(
                        reader,
                        new ExternalEvidenceReader.EvidenceRequest(
                                permit.boundaryId(), 1L, 0L, targetGen),
                        permit)
                .purpose(RuntimeExecutionGate.LinearizePurpose.SAME_BOUNDARY_TERMINAL)
                .expectedTargetObservedGen(targetGen)
                .expectedUnresolvedIds(Set.of())
                .checkpointFactory(capturedEvidence -> {
                    long seq = capturedEvidence.capturedBaseAnchorSeq() + 1;
                    String prev;
                    try {
                        var entries = store.readWalEntriesStrict();
                        prev = entries.get(entries.size() - 1).checkpoint().eventChainDigest();
                    } catch (IOException ex) {
                        throw new IllegalStateException(ex);
                    }
                    return checkpoint(seq, permit.boundaryId(), 1L, "LOCAL_COMMIT", "DONE",
                            "DRAFT_LIFECYCLE", permit.boundaryId(), prev,
                            DbFixtures.SHA_C, emptyDigests());
                })
                .inventoryBaseAnchorSeq(1L)
                .inventorySnapshotManifestSha256(
                        ExternalWalStore.snapshotManifestSha256(emptySnapshot(1L)))
                .deltaFactory(evidence -> "");
    }

    // ----------------------------------------------------- classifier fixture

    record ClassifierFixture(
            Path dbPath,
            StartupClassifier.BlocksDbAccess access,
            ExternalWalStore store,
            StartupClassifier classifier,
            String canonical) {}

    static CanonicalStateDigest.AnchorCheckpoint initRow(String canonical) {
        return checkpoint(1L, "init:" + RSET, 1L, "INIT_EMPTY", null, "INIT", RSET,
                genesisPrev(), canonical, emptyDigests());
    }

    static CanonicalStateDigest.AnchorCheckpoint row(
            long seq, String boundary, long step, String phase, String outcome,
            String prev, String canonical) {
        return checkpoint(seq, boundary, step, phase, outcome,
                "DRAFT_LIFECYCLE", boundary, prev, canonical, emptyDigests());
    }

    static List<CanonicalStateDigest.AnchorCheckpoint> normalRows(String canonical, int upTo) {
        var rows = new ArrayList<CanonicalStateDigest.AnchorCheckpoint>();
        var r1 = initRow(canonical);
        rows.add(r1);
        if (upTo >= 2) {
            rows.add(row(2L, "b1", 1L, "PRE_BOUNDARY", null, r1.eventChainDigest(), canonical));
        }
        if (upTo >= 3) {
            var r2 = rows.get(1);
            rows.add(row(3L, "b1", 2L, "COMMITTED_BOUNDARY", "COMMITTED",
                    r2.eventChainDigest(), canonical));
        }
        return rows;
    }

    static ClassifierFixture buildClassifierFixture(
            Path dir, String name,
            Consumer<Connection> businessCustomizer,
            Function<String, List<CanonicalStateDigest.AnchorCheckpoint>> walRows,
            Function<String, List<CanonicalStateDigest.AnchorCheckpoint>> dbRows)
            throws Exception {
        Path caseDir = Files.createDirectories(dir.resolve(name));
        Path dbPath = caseDir.resolve("blocks.db");
        String canonical;
        List<CanonicalStateDigest.AnchorCheckpoint> localRows;
        try (BlocksDatabase db = BlocksDatabase.open(dbPath)) {
            BlocksSchemaDdl.applySchema(db.connection());
            try (Statement st = db.connection().createStatement()) {
                st.executeUpdate("INSERT INTO schema_meta(id, version, schema_sha256, applied_at) "
                        + "VALUES (1, 1, '" + BlocksSchemaDdl.EXPECTED_SCHEMA_SHA256 + "', 1000)");
            }
            businessCustomizer.accept(db.connection());
            canonical = CanonicalStateDigest.computeCanonicalStateDigest(db.connection());
            localRows = dbRows.apply(canonical);
            for (var cp : localRows) {
                insertCheckpoint(db.connection(), cp);
            }
            try (Statement st = db.connection().createStatement()) {
                st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            }
        }
        var store = newStore(caseDir.resolve("external"));
        List<CanonicalStateDigest.AnchorCheckpoint> externalRows = walRows.apply(canonical);
        for (var cp : externalRows) {
            if (cp.anchorSeq() == 1L) {
                store.publish(new ExternalWalStore.PublishEnvelope(
                        cp, 1L, null, 0L, "", emptySnapshot(1L), null));
            } else {
                store.publish(new ExternalWalStore.PublishEnvelope(
                        cp, 1L, ExternalWalStore.snapshotManifestSha256(emptySnapshot(1L)),
                        0L, "", null, null));
            }
        }
        Path copyDir = Files.createDirectories(caseDir.resolve("copy"));
        Path copy = copyDir.resolve("blocks.db");
        Files.copy(dbPath, copy);
        var access = StartupClassifier.BlocksDbAccess.inspectionCopy(
                dbPath,
                new SqliteReadOnlyOpener.InspectionCopySet("insp-" + name, "gen-" + name, copy, dbPath));
        return new ClassifierFixture(dbPath, access, store, new StartupClassifier(store), canonical);
    }
}
