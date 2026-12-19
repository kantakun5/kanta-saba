package dev.fugu.blocks.anchor;

import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;

/** Shared fixtures for anchor tests (test sources only). */
public final class AnchorTestSupport {
    private AnchorTestSupport() {}

    public static final String DEP = "deploy-test-1";
    public static final String RSET = "rset-1";
    public static final String SHA_A = "a".repeat(64);
    public static final String SHA_B = "b".repeat(64);
    public static final String SHA_C = "c".repeat(64);

    public static String genesisPrev() {
        return CanonicalStateDigest.genesisChainDigest(DEP, RSET);
    }

    public static Map<IndependentEvidenceArea, String> emptyDigests() {
        return ExternalWalStore.computeDigests(List.of());
    }

    public static Map<IndependentEvidenceArea, String> digestsOf(
            List<ExternalWalStore.InventoryRecord> records) {
        return ExternalWalStore.computeDigests(records);
    }

    public static CanonicalStateDigest.AnchorCheckpoint checkpoint(
            long seq,
            String boundaryId,
            long step,
            String phase,
            String outcome,
            String domain,
            String ref,
            String prev,
            String canonical,
            Map<IndependentEvidenceArea, String> digests) {
        var raw = new CanonicalStateDigest.AnchorCheckpoint(
                seq, seq, boundaryId, step, phase, outcome, domain, ref,
                DEP, 1L, RSET, null, null, null, null,
                1L, canonical, SHA_C, prev,
                digests.get(IndependentEvidenceArea.CORE),
                digests.get(IndependentEvidenceArea.WORLD),
                digests.get(IndependentEvidenceArea.PLAYERS),
                digests.get(IndependentEvidenceArea.GATEWAY),
                1_700_000_000_000L + seq);
        return ExternalWalStore.withEventChainDigest(raw);
    }

    public static CanonicalStateDigest.AnchorCheckpoint sealCheckpoint(
            long seq,
            String prev,
            String canonical,
            Map<IndependentEvidenceArea, String> digests,
            String newRestoreSetId,
            String supersedesRestoreSetId,
            long supersedesAnchorSeq,
            long restoredFromLocalSeq,
            String restoreManifestSha256) {
        var raw = new CanonicalStateDigest.AnchorCheckpoint(
                seq, seq, "restore:" + newRestoreSetId, 1L,
                "RESTORE_SEAL", "RESTORED_NEW_GENERATION", "RESTORE", newRestoreSetId,
                DEP, 1L, newRestoreSetId, restoreManifestSha256,
                supersedesRestoreSetId, supersedesAnchorSeq, restoredFromLocalSeq,
                1L, canonical, SHA_C, prev,
                digests.get(IndependentEvidenceArea.CORE),
                digests.get(IndependentEvidenceArea.WORLD),
                digests.get(IndependentEvidenceArea.PLAYERS),
                digests.get(IndependentEvidenceArea.GATEWAY),
                1_700_000_000_000L + seq);
        return ExternalWalStore.withEventChainDigest(raw);
    }

    public static String restoreManifestJson(
            String restoreSetId,
            long sealSeq,
            String supersedesRestoreSetId,
            long supersedesAnchorSeq,
            long restoredFromLocalSeq,
            long restoreGen) {
        return "{\"restoreSetId\":\"" + restoreSetId + "\""
                + ",\"sealAnchorSeq\":" + sealSeq
                + ",\"supersedesRestoreSetId\":\"" + supersedesRestoreSetId + "\""
                + ",\"supersedesAnchorSeq\":" + supersedesAnchorSeq
                + ",\"restoredFromLocalSeq\":" + restoredFromLocalSeq
                + ",\"restoreGen\":" + restoreGen + "}";
    }

    public static ExternalWalStore.InventorySnapshot emptySnapshot(long seq) {
        return new ExternalWalStore.InventorySnapshot(seq, RSET, 0L, List.of());
    }

    public static ExternalWalStore.PublishReceipt publishInit(
            ExternalWalStore store, String canonical) throws IOException {
        var cp = checkpoint(
                1L, "init:" + RSET, 1L, "INIT_EMPTY", null, "INIT", RSET,
                genesisPrev(), canonical, emptyDigests());
        return store.publish(new ExternalWalStore.PublishEnvelope(
                cp, 1L, null, 0L, "", emptySnapshot(1L), null));
    }

    /** Publishes seq = current max + 1 referencing base 1 with the given delta/digests. */
    public static ExternalWalStore.PublishReceipt publishNormal(
            ExternalWalStore store,
            String boundaryId,
            String phase,
            String outcome,
            String domain,
            String delta,
            Map<IndependentEvidenceArea, String> digests,
            String canonical,
            long restoreGen) throws IOException {
        var entries = store.readWalEntriesStrict();
        long seq = entries.size() + 1L;
        String prev = entries.isEmpty()
                ? genesisPrev()
                : entries.get(entries.size() - 1).checkpoint().eventChainDigest();
        var cp = checkpoint(seq, boundaryId, 1L, phase, outcome, domain, boundaryId,
                prev, canonical, digests);
        return store.publish(new ExternalWalStore.PublishEnvelope(
                cp, 1L, ExternalWalStore.snapshotManifestSha256(emptySnapshot(1L)),
                restoreGen, delta, null, null));
    }

    public static void insertCheckpoint(
            Connection connection, CanonicalStateDigest.AnchorCheckpoint cp) throws Exception {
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
}
