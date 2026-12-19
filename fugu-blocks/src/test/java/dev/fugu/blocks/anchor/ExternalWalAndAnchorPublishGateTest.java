package dev.fugu.blocks.anchor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.anchor.EffectLaunchPermit.PathKind;
import dev.fugu.blocks.anchor.EffectLaunchPermit.PermitState;
import dev.fugu.blocks.anchor.RuntimeExecutionGate.LinearizePurpose;
import dev.fugu.blocks.anchor.RuntimeExecutionGate.PermitOutcome;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Durable order snapshot -&gt; WAL -&gt; mirror with separate-handle read-backs,
 * orphan snapshots before WAL, full-generation reconstruction, monotonic
 * multi-seal RESTORE_SEAL chains, and the publish gate's lock-out capture /
 * in-gate CAS / base-movement re-capture rules.
 */
class ExternalWalAndAnchorPublishGateTest {

    @TempDir
    Path tempDir;

    /** Test stores inject a no-op directory syncer (Windows cannot fsync dirs; P1-4). */
    private ExternalWalStore newStore(String name) {
        return new ExternalWalStore(tempDir.resolve(name), directory -> {});
    }

    private static ExternalWalStore.InventoryRecord rec(
            IndependentEvidenceArea area, String key, String value) {
        return new ExternalWalStore.InventoryRecord(area, key, value);
    }

    @Test
    void publishOrderIsSnapshotThenWalThenMirrorWithReadbacks() throws Exception {
        var store = newStore("order");
        List<ExternalWalStore.FailPoint> points = new ArrayList<>();
        store.setFailureHookForTest(points::add);

        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);

        assertEquals(List.of(
                ExternalWalStore.FailPoint.BEFORE_SNAPSHOT_WRITE,
                ExternalWalStore.FailPoint.AFTER_SNAPSHOT_BEFORE_WAL,
                ExternalWalStore.FailPoint.BEFORE_WAL_APPEND,
                ExternalWalStore.FailPoint.AFTER_WAL_BEFORE_MIRROR), points);
        assertTrue(Files.isRegularFile(store.snapshotPath(1L)));
        assertTrue(Files.isRegularFile(store.walPath()));
        assertTrue(Files.isRegularFile(store.mirrorPath()));

        var entries = store.readWalEntriesStrict();
        assertEquals(1, entries.size());
        String snapshotSha = Sha256.hex(Sha256.digest(Files.readAllBytes(store.snapshotPath(1L))));
        assertEquals(snapshotSha, entries.get(0).inventorySnapshotManifestSha256());
        assertTrue(store.readMirrorEntry().orElseThrow().storedEquals(entries.get(0)));
        assertTrue(store.verifyExternalSelfConsistency().ok());
    }

    @Test
    void haltBeforeWalLeavesUnreferencedSnapshotPreservedAndIgnored() throws Exception {
        var store = newStore("orphan");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        store.setFailureHookForTest(point -> {
            if (point == ExternalWalStore.FailPoint.AFTER_SNAPSHOT_BEFORE_WAL) {
                throw new IOException("simulated crash after snapshot durability");
            }
        });
        // Seq 2 would issue its own snapshot; the crash lands before the WAL.
        var snapshot2 = new ExternalWalStore.InventorySnapshot(
                2L, AnchorTestSupport.RSET, 0L,
                List.of(rec(IndependentEvidenceArea.CORE, "item-1", "v1")));
        var cp = AnchorTestSupport.checkpoint(
                2L, "b-orphan", 1L, "LOCAL_COMMIT", "DONE", "DRAFT_LIFECYCLE", "b-orphan",
                store.readWalEntriesStrict().get(0).checkpoint().eventChainDigest(),
                AnchorTestSupport.SHA_C, AnchorTestSupport.digestsOf(snapshot2.records()));
        assertThrows(IOException.class, () -> store.publish(
                new ExternalWalStore.PublishEnvelope(cp, 2L, null, 0L, "", snapshot2, null)));
        // The digests of the crashed row were the snapshot's; the file remains.
        assertTrue(Files.isRegularFile(store.snapshotPath(2L)), "orphan snapshot preserved");
        assertEquals(List.of(2L), store.findUnreferencedSnapshotSeqs());
        assertEquals(1, store.readWalEntriesStrict().size());
        var verification = store.verifyExternalSelfConsistency();
        assertTrue(verification.ok(), "referenced-only verification: " + verification.problems());
        assertEquals(1L, verification.maxSeq());
        assertEquals(List.of(2L), verification.unreferencedSnapshotSeqs());
    }

    @Test
    void duplicateInventoryAreaKeyRejectedEverywhere() {
        // P2-10: same (area,key) with a different (or same) value is rejected by
        // the snapshot constructor and by digest computation alike.
        assertThrows(IllegalArgumentException.class, () -> new ExternalWalStore.InventorySnapshot(
                1L, AnchorTestSupport.RSET, 0L,
                List.of(rec(IndependentEvidenceArea.CORE, "k1", "v1"),
                        rec(IndependentEvidenceArea.CORE, "k1", "v2"))));
        assertThrows(IllegalArgumentException.class, () -> new ExternalWalStore.InventorySnapshot(
                1L, AnchorTestSupport.RSET, 0L,
                List.of(rec(IndependentEvidenceArea.CORE, "k1", "v1"),
                        rec(IndependentEvidenceArea.CORE, "k1", "v1"))));
        assertThrows(IllegalArgumentException.class, () -> ExternalWalStore.computeDigests(
                List.of(rec(IndependentEvidenceArea.WORLD, "k", "a"),
                        rec(IndependentEvidenceArea.WORLD, "k", "b"))));
        // Different areas with the same key remain legal.
        var ok = new ExternalWalStore.InventorySnapshot(1L, AnchorTestSupport.RSET, 0L,
                List.of(rec(IndependentEvidenceArea.CORE, "k1", "v1"),
                        rec(IndependentEvidenceArea.WORLD, "k1", "v2")));
        assertEquals(2, ok.records().size());
    }

    @Test
    void walUnknownKeyIsRejectedStrictly() throws Exception {
        var store = newStore("wal-unknown-key");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        String wal = Files.readString(store.walPath(), StandardCharsets.UTF_8);
        String tampered = wal.substring(0, wal.length() - 2) + ",\"evilKey\":1}\n";
        Files.writeString(store.walPath(), tampered, StandardCharsets.UTF_8);
        assertThrows(IOException.class, store::readWalEntriesStrict);
        var verification = store.verifyExternalSelfConsistency();
        assertFalse(verification.ok(), verification.problems().toString());
    }

    @Test
    void existingImmutableSnapshotIsNeverReusedWithoutReverification() throws Exception {
        // P2-9: after a crash leaves snapshot seq2 durable, retrying the same
        // publish must fail closed instead of reusing the orphan bytes.
        var store = newStore("orphan-no-reuse");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        store.setFailureHookForTest(point -> {
            if (point == ExternalWalStore.FailPoint.AFTER_SNAPSHOT_BEFORE_WAL) {
                throw new IOException("simulated crash after snapshot durability");
            }
        });
        var snapshot2 = new ExternalWalStore.InventorySnapshot(
                2L, AnchorTestSupport.RSET, 0L,
                List.of(rec(IndependentEvidenceArea.CORE, "item-1", "v1")));
        var cp = AnchorTestSupport.checkpoint(
                2L, "b-no-reuse", 1L, "LOCAL_COMMIT", "DONE", "DRAFT_LIFECYCLE", "b-no-reuse",
                store.readWalEntriesStrict().get(0).checkpoint().eventChainDigest(),
                AnchorTestSupport.SHA_C, AnchorTestSupport.digestsOf(snapshot2.records()));
        var envelope = new ExternalWalStore.PublishEnvelope(cp, 2L, null, 0L, "", snapshot2, null);
        assertThrows(IOException.class, () -> store.publish(envelope));
        assertTrue(Files.isRegularFile(store.snapshotPath(2L)), "orphan snapshot preserved");
        store.setFailureHookForTest(null);
        IOException retry = assertThrows(IOException.class, () -> store.publish(envelope));
        assertTrue(retry.getMessage().contains("already exists"), retry.getMessage());
        assertEquals(1, store.readWalEntriesStrict().size(), "WAL must not advance on unverified reuse");
    }

    @Test
    void directorySyncFailureAbortsPublishAndWorkingSyncerPasses() throws Exception {
        // P1-4: a failing DirectorySyncer stops the durable publish...
        var failing = new ExternalWalStore(tempDir.resolve("dirsync-fail"),
                directory -> { throw new IOException("dir sync denied"); });
        assertThrows(IOException.class, () -> AnchorTestSupport.publishInit(failing, AnchorTestSupport.SHA_C));
        // ...the strict OS default propagates failures instead of swallowing them...
        assertThrows(IOException.class,
                () -> ExternalWalStore.osDirectorySyncer().sync(tempDir.resolve("definitely-missing-dir")));
        // ...and a working syncer lets the full publish through (invoked per step).
        java.util.concurrent.atomic.AtomicInteger syncs = new java.util.concurrent.atomic.AtomicInteger();
        var working = new ExternalWalStore(tempDir.resolve("dirsync-ok"),
                directory -> syncs.incrementAndGet());
        AnchorTestSupport.publishInit(working, AnchorTestSupport.SHA_C);
        assertTrue(syncs.get() >= 2, "directory sync must run for snapshot/WAL/mirror steps: " + syncs.get());
        assertTrue(working.verifyExternalSelfConsistency().ok());
    }

    @Test
    void fullGenerationReconstructionAndMirrorTamperDetection() throws Exception {
        var store = newStore("reconstruct");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);

        var inv2 = List.of(
                rec(IndependentEvidenceArea.CORE, "core-1", "cv1"),
                rec(IndependentEvidenceArea.GATEWAY, "gw-1", "gv1"));
        String delta2 = ExternalWalStore.canonicalDelta(
                inv2, List.of());
        AnchorTestSupport.publishNormal(store, "b-add", "LOCAL_COMMIT", "DONE",
                "DRAFT_LIFECYCLE", delta2, AnchorTestSupport.digestsOf(inv2),
                AnchorTestSupport.SHA_C, 0L);

        var inv3 = List.of(
                rec(IndependentEvidenceArea.GATEWAY, "gw-1", "gv1"),
                rec(IndependentEvidenceArea.WORLD, "cell-1", "wv1"));
        String delta3 = ExternalWalStore.canonicalDelta(
                List.of(rec(IndependentEvidenceArea.WORLD, "cell-1", "wv1")),
                List.of(new ExternalWalStore.InventoryRef(IndependentEvidenceArea.CORE, "core-1")));
        AnchorTestSupport.publishNormal(store, "b-swap", "LOCAL_COMMIT", "DONE",
                "DRAFT_LIFECYCLE", delta3, AnchorTestSupport.digestsOf(inv3),
                AnchorTestSupport.SHA_C, 0L);

        var verification = store.verifyExternalSelfConsistency();
        assertTrue(verification.ok(), "problems=" + verification.problems());
        assertEquals(AnchorTestSupport.digestsOf(inv3),
                verification.digestsBySeq().get(3L));
        assertEquals(AnchorTestSupport.digestsOf(inv2),
                verification.digestsBySeq().get(2L));

        // Mirror-only tamper is a Step 1a failure even with a perfect WAL.
        String mirror = Files.readString(store.mirrorPath(), StandardCharsets.UTF_8);
        String tampered = mirror.replaceFirst("\"eventChainDigest\":\"[0-9a-f]",
                "\"eventChainDigest\":\"0");
        if (tampered.equals(mirror)) {
            tampered = mirror.replaceFirst("\"eventChainDigest\":\"", "\"eventChainDigest\":\"0");
        }
        Files.writeString(store.mirrorPath(), tampered, StandardCharsets.UTF_8);
        var broken = store.verifyExternalSelfConsistency();
        assertFalse(broken.ok());
        assertTrue(broken.problems().stream().anyMatch(p -> p.contains("MIRROR")),
                broken.problems().toString());
    }

    /** Builds init(1) -> add(2) -> seal(4) after a normal(3), returns the store. */
    private ExternalWalStore buildSealedStore(String name) throws Exception {
        var store = newStore(name);
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        var inv2 = List.of(rec(IndependentEvidenceArea.CORE, "core-1", "cv1"));
        AnchorTestSupport.publishNormal(store, "b-a", "LOCAL_COMMIT", "DONE",
                "DRAFT_LIFECYCLE", ExternalWalStore.canonicalDelta(inv2, List.of()),
                AnchorTestSupport.digestsOf(inv2), AnchorTestSupport.SHA_C, 0L);
        AnchorTestSupport.publishNormal(store, "b-b", "LOCAL_COMMIT", "DONE",
                "DRAFT_LIFECYCLE", "", AnchorTestSupport.digestsOf(inv2),
                AnchorTestSupport.SHA_C, 0L);
        String manifest = AnchorTestSupport.restoreManifestJson(
                "rset-2", 4L, AnchorTestSupport.RSET, 3L, 2L, 1L);
        var sealCp = AnchorTestSupport.sealCheckpoint(
                4L,
                store.readWalEntriesStrict().get(2).checkpoint().eventChainDigest(),
                AnchorTestSupport.SHA_C, AnchorTestSupport.digestsOf(inv2),
                "rset-2", AnchorTestSupport.RSET, 3L, 2L, Sha256.hexOfUtf8(manifest));
        var sealSnapshot = new ExternalWalStore.InventorySnapshot(
                4L, "rset-2", 1L, inv2);
        store.publish(new ExternalWalStore.PublishEnvelope(
                sealCp, 4L, null, 1L, "", sealSnapshot, manifest));
        return store;
    }

    @Test
    void restoreSealChainValidMonotonicPassesWithSurvivingIntervals() throws Exception {
        var store = buildSealedStore("seal-ok");
        var verification = store.verifyExternalSelfConsistency();
        assertTrue(verification.ok(), "problems=" + verification.problems());
        assertEquals(1, verification.restoreSeals().size());
        assertEquals(4L, verification.restoreSeals().get(0).sealSeq());
        assertEquals(2L, verification.restoreSeals().get(0).restoredFromLocalSeq());

        var intervals = store.expectedSurvivingIntervals(verification.entries());
        assertEquals(2, intervals.size());
        assertEquals(1L, intervals.get(0)[0]);
        assertEquals(2L, intervals.get(0)[1]);
        assertEquals(4L, intervals.get(1)[0]);
        assertEquals(4L, intervals.get(1)[1]);

        // A normal row after the seal keeps restoreGen=1 and verifies.
        var inv5 = List.of(
                rec(IndependentEvidenceArea.CORE, "core-1", "cv1"),
                rec(IndependentEvidenceArea.PLAYERS, "p-1", "pv1"));
        AnchorTestSupport.publishNormal(store, "b-after-seal", "LOCAL_COMMIT", "DONE",
                "DRAFT_LIFECYCLE",
                ExternalWalStore.canonicalDelta(
                        List.of(rec(IndependentEvidenceArea.PLAYERS, "p-1", "pv1")), List.of()),
                AnchorTestSupport.digestsOf(inv5), AnchorTestSupport.SHA_C, 1L);
        assertTrue(store.verifyExternalSelfConsistency().ok());
    }

    @Test
    void restoreSealNonMonotonicSecondSealFailsVerification() throws Exception {
        var store = buildSealedStore("seal-nonmono");
        // Normal row 5 (after seal at 4), then a second seal at 6 illegally
        // restoring from seq 1 (< s1 = 4): s0 <= r2 must hold, it does not.
        AnchorTestSupport.publishNormal(store, "b-post", "LOCAL_COMMIT", "DONE",
                "DRAFT_LIFECYCLE", "", AnchorTestSupport.emptyDigests(),
                AnchorTestSupport.SHA_C, 1L);
        String manifest = AnchorTestSupport.restoreManifestJson(
                "rset-3", 6L, "rset-2", 5L, 1L, 2L);
        var seal2 = AnchorTestSupport.sealCheckpoint(
                6L,
                store.readWalEntriesStrict().get(4).checkpoint().eventChainDigest(),
                AnchorTestSupport.SHA_C, AnchorTestSupport.emptyDigests(),
                "rset-3", "rset-2", 5L, 1L, Sha256.hexOfUtf8(manifest));
        var snapshot6 = new ExternalWalStore.InventorySnapshot(6L, "rset-3", 2L, List.of());
        store.publish(new ExternalWalStore.PublishEnvelope(
                seal2, 6L, null, 2L, "", snapshot6, manifest));

        var verification = store.verifyExternalSelfConsistency();
        assertFalse(verification.ok());
        assertTrue(verification.problems().stream()
                        .anyMatch(p -> p.contains("NON_MONOTONIC")),
                verification.problems().toString());
    }

    @Test
    void pastSealEvidenceTamperingFailsVerification() throws Exception {
        var store = buildSealedStore("seal-tamper");
        assertTrue(store.verifyExternalSelfConsistency().ok());

        Path manifestPath = store.restoreManifestPath("rset-2");
        String original = Files.readString(manifestPath, StandardCharsets.UTF_8);
        Files.writeString(manifestPath, original + " ", StandardCharsets.UTF_8);
        var broken = store.verifyExternalSelfConsistency();
        assertFalse(broken.ok());
        assertTrue(broken.problems().stream()
                        .anyMatch(p -> p.contains("RESTORE_MANIFEST_SHA")),
                broken.problems().toString());

        Files.writeString(manifestPath, original, StandardCharsets.UTF_8);
        assertTrue(store.verifyExternalSelfConsistency().ok());

        // Tampering the seal snapshot itself is caught by its manifest sha.
        Path snapshot4 = store.snapshotPath(4L);
        byte[] originalSnapshot = Files.readAllBytes(snapshot4);
        Files.write(snapshot4, new byte[] {'{', '}'});
        var brokenSnapshot = store.verifyExternalSelfConsistency();
        assertFalse(brokenSnapshot.ok());
        assertTrue(brokenSnapshot.problems().stream()
                        .anyMatch(p -> p.contains("SNAPSHOT_MANIFEST_SHA")),
                brokenSnapshot.problems().toString());
        Files.write(snapshot4, originalSnapshot);
        assertTrue(store.verifyExternalSelfConsistency().ok());
    }

    // ------------------------------------------------------------ publish gate

    private static ExternalEvidenceReader.AreaEvidence areaEvidence(
            boolean readable, String state, long gen, Set<String> unresolved) {
        return areaEvidence(IndependentEvidenceArea.CORE, readable, state, gen, unresolved);
    }

    private static ExternalEvidenceReader.AreaEvidence areaEvidence(
            IndependentEvidenceArea area, boolean readable, String state, long gen, Set<String> unresolved) {
        return new ExternalEvidenceReader.AreaEvidence(
                area, readable, state, gen, "a".repeat(64), unresolved);
    }

    private static ExternalEvidenceReader.CapturedEvidence captured(
            long base, long restoreGen, long targetGen, Set<String> unresolved) {
        Map<IndependentEvidenceArea, ExternalEvidenceReader.AreaEvidence> areas =
                new EnumMap<>(IndependentEvidenceArea.class);
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            areas.put(area, areaEvidence(area, true, "READABLE", targetGen, unresolved));
        }
        return new ExternalEvidenceReader.CapturedEvidence(
                base, restoreGen, targetGen, areas, unresolved,
                java.util.EnumSet.allOf(IndependentEvidenceArea.class));
    }

    private EffectLaunchPermit grantedExternal(RuntimeExecutionGate gate, String boundary) {
        var permit = gate.grantPermit(boundary, "EXECUTE_EFFECT", "TEST",
                PathKind.EXTERNAL_HANDOFF, "attempt-" + boundary, true).orElseThrow();
        assertEquals(RuntimeExecutionGate.HandoffResult.HANDED_OFF,
                gate.handoffExternalEffect(permit, permit.boundHaltEpoch()));
        return permit;
    }

    private AnchorPublishGate.PublishCommand.Builder baseCommand(
            ExternalEvidenceReader reader,
            EffectLaunchPermit permit,
            ExternalWalStore store,
            long targetGen) {
        return AnchorPublishGate.PublishCommand.builder(
                        reader,
                        new ExternalEvidenceReader.EvidenceRequest(
                                permit.boundaryId(), 1L, 0L, targetGen),
                        permit)
                .purpose(LinearizePurpose.SAME_BOUNDARY_TERMINAL)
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
                    return AnchorTestSupport.checkpoint(
                            seq, permit.boundaryId(), 1L, "LOCAL_COMMIT", "DONE",
                            "DRAFT_LIFECYCLE", permit.boundaryId(), prev,
                            AnchorTestSupport.SHA_C, AnchorTestSupport.emptyDigests());
                })
                .inventoryBaseAnchorSeq(1L)
                .inventorySnapshotManifestSha256(
                        ExternalWalStore.snapshotManifestSha256(AnchorTestSupport.emptySnapshot(1L)))
                .deltaFactory(evidence -> "");
    }

    @Test
    void publishGateRetiresCommittedOnlyAfterDurableProof() throws Exception {
        var store = newStore("gate-happy");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        var gate = new RuntimeExecutionGate();
        var publishGate = new AnchorPublishGate(store, gate);
        var permit = grantedExternal(gate, "b-gate-1");
        var reader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                return captured(1L, 0L, 7L, Set.of());
            }
        };
        var result = publishGate.publishWithEvidence(
                baseCommand(reader, permit, store, 7L).build());
        assertEquals(AnchorPublishGate.PublishStatus.ANCHOR_COMMIT_PROVED, result.status());
        assertEquals(2L, result.anchorSeq());
        assertEquals(0, result.recapturesUsed());
        assertEquals(PermitState.RETIRED_PROVED, permit.state());
        assertEquals(2, store.readWalEntriesStrict().size());
        assertTrue(store.readMirrorEntry().orElseThrow().checkpoint().anchorSeq() == 2L);
        assertTrue(store.verifyExternalSelfConsistency().ok());
    }

    @Test
    void baseMovementTwiceRecapturesAndSucceeds() throws Exception {
        var store = newStore("gate-recapture");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        var gate = new RuntimeExecutionGate();
        var publishGate = new AnchorPublishGate(store, gate);
        var permit = grantedExternal(gate, "b-gate-move");

        var moves = new ArrayDeque<Boolean>(List.of(true, true, false));
        var reader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                long baseBefore = request.capturedBaseAnchorSeq();
                if (Boolean.TRUE.equals(moves.pollFirst())) {
                    try {
                        AnchorTestSupport.publishNormal(store, "b-other-" + baseBefore,
                                "LOCAL_COMMIT", "DONE", "DRAFT_LIFECYCLE", "",
                                AnchorTestSupport.emptyDigests(), AnchorTestSupport.SHA_C, 0L);
                    } catch (IOException ex) {
                        throw new IllegalStateException(ex);
                    }
                }
                return captured(baseBefore, 0L, 7L, Set.of());
            }
        };
        var result = publishGate.publishWithEvidence(
                baseCommand(reader, permit, store, 7L).build());
        assertEquals(AnchorPublishGate.PublishStatus.ANCHOR_COMMIT_PROVED, result.status(),
                result.detail());
        assertEquals(2, result.recapturesUsed());
        assertEquals(4L, result.anchorSeq());
        assertEquals(PermitState.RETIRED_PROVED, permit.state());
        assertFalse(gate.isHalted());
    }

    @Test
    void baseMovementThirdTimeHaltsImmediatelyWithoutPublishing() throws Exception {
        var store = newStore("gate-move-halt");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        var gate = new RuntimeExecutionGate();
        var publishGate = new AnchorPublishGate(store, gate);
        var permit = grantedExternal(gate, "b-gate-stuck");

        var reader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                long baseBefore = request.capturedBaseAnchorSeq();
                try {
                    AnchorTestSupport.publishNormal(store, "b-other-" + baseBefore + "-" + System.nanoTime(),
                            "LOCAL_COMMIT", "DONE", "DRAFT_LIFECYCLE", "",
                            AnchorTestSupport.emptyDigests(), AnchorTestSupport.SHA_C, 0L);
                } catch (IOException ex) {
                    throw new IllegalStateException(ex);
                }
                return captured(baseBefore, 0L, 7L, Set.of());
            }
        };
        var result = publishGate.publishWithEvidence(
                baseCommand(reader, permit, store, 7L).build());
        assertEquals(AnchorPublishGate.PublishStatus.HALTED_BASE_MOVED_EXCEEDED, result.status());
        assertEquals(2, result.recapturesUsed());
        assertTrue(gate.isHalted());
        assertFalse(permit.isRetired());
        var entries = store.readWalEntriesStrict();
        assertEquals(4, entries.size(), "only init + 3 unrelated reader rows, never the target");
        assertTrue(entries.stream().noneMatch(
                e -> e.checkpoint().boundaryId().equals("b-gate-stuck")));
    }

    @Test
    void unreadableEvidenceIsClass0HaltAndPublishesNothing() throws Exception {
        var store = newStore("gate-unreadable");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        var gate = new RuntimeExecutionGate();
        var publishGate = new AnchorPublishGate(store, gate);
        var permit = grantedExternal(gate, "b-gate-unreadable");
        var reader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                Map<IndependentEvidenceArea, AreaEvidence> areas =
                        new EnumMap<>(IndependentEvidenceArea.class);
                areas.put(IndependentEvidenceArea.CORE,
                        areaEvidence(false, "UNREADABLE_UNKNOWN", 7L, Set.of("x")));
                return new CapturedEvidence(1L, 0L, 7L, areas, Set.of("x"));
            }
        };
        var result = publishGate.publishWithEvidence(
                baseCommand(reader, permit, store, 7L).build());
        assertEquals(AnchorPublishGate.PublishStatus.HALTED_UNREADABLE_EVIDENCE, result.status());
        assertTrue(gate.isHalted());
        assertEquals(1, store.readWalEntriesStrict().size());
        assertFalse(permit.isRetired());
    }

    @Test
    void missingRequiredAreaIsUnreadableNotSilentlyClean() {
        // P2-6: a capture missing a required area is not all-readable.
        Map<IndependentEvidenceArea, ExternalEvidenceReader.AreaEvidence> onlyCore =
                new EnumMap<>(IndependentEvidenceArea.class);
        onlyCore.put(IndependentEvidenceArea.CORE,
                areaEvidence(IndependentEvidenceArea.CORE, true, "READABLE", 7L, Set.of()));
        var missing = new ExternalEvidenceReader.CapturedEvidence(
                1L, 0L, 7L, onlyCore, Set.of(),
                Set.of(IndependentEvidenceArea.CORE, IndependentEvidenceArea.WORLD));
        assertFalse(missing.allReadable());
        assertTrue(missing.hasUnreadableArea());
        assertEquals(Set.of(IndependentEvidenceArea.WORLD), missing.missingRequiredAreas());
        // Legacy 5-arg constructor defaults to requiring all four areas.
        var legacy = new ExternalEvidenceReader.CapturedEvidence(1L, 0L, 7L, onlyCore, Set.of());
        assertEquals(Set.of(IndependentEvidenceArea.GATEWAY, IndependentEvidenceArea.PLAYERS,
                IndependentEvidenceArea.WORLD), legacy.missingRequiredAreas());
        assertFalse(legacy.allReadable());
        // An empty capture is never readable.
        var empty = new ExternalEvidenceReader.CapturedEvidence(
                1L, 0L, 7L, Map.of(), Set.of(), Set.of(IndependentEvidenceArea.CORE));
        assertFalse(empty.allReadable());
    }

    @Test
    void delegatingReaderFillsMissingRequiredAreasAsUnreadable() {
        // Default reader requires all four areas; unprobed areas become
        // UNREADABLE_UNKNOWN captures instead of being omitted.
        var reader = new DelegatingExternalEvidenceReader(Map.of(
                IndependentEvidenceArea.CORE,
                request -> areaEvidence(IndependentEvidenceArea.CORE, true, "READABLE", 3L, Set.of())));
        var capturedEvidence = reader.capture(
                new ExternalEvidenceReader.EvidenceRequest("target-1", 1L, 0L, 3L));
        assertFalse(capturedEvidence.allReadable());
        assertEquals(Set.of(), capturedEvidence.missingRequiredAreas(),
                "missing probes are materialised as unreadable captures");
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            var evidence = capturedEvidence.area(area);
            assertTrue(evidence != null, area.name());
            assertEquals(area, evidence.area());
        }
        assertFalse(capturedEvidence.area(IndependentEvidenceArea.WORLD).readable());
        assertEquals("UNREADABLE_UNKNOWN",
                capturedEvidence.area(IndependentEvidenceArea.WORLD).probeState());

        // An explicitly partial reader (of) requires only its own area.
        var partial = DelegatingExternalEvidenceReader.of(IndependentEvidenceArea.CORE,
                request -> areaEvidence(IndependentEvidenceArea.CORE, true, "READABLE", 3L, Set.of()));
        var partialCaptured = partial.capture(
                new ExternalEvidenceReader.EvidenceRequest("target-1", 1L, 0L, 3L));
        assertTrue(partialCaptured.allReadable());
        assertEquals(Set.of(IndependentEvidenceArea.CORE), partialCaptured.requiredAreas());
    }

    @Test
    void delegatingReaderSynthesizesCompositeGenForDistinctIndependentAreas() {
        // N-9: four areas with mutually different real observed generations
        // (and digests) synthesise one deterministic composite generation in
        // [0, 2^60) instead of the Long.MAX_VALUE - 1 conflict sentinel.
        EnumMap<IndependentEvidenceArea, Long> gens = new EnumMap<>(IndependentEvidenceArea.class);
        EnumMap<IndependentEvidenceArea, String> digests =
                new EnumMap<>(IndependentEvidenceArea.class);
        gens.put(IndependentEvidenceArea.CORE, 11L);
        gens.put(IndependentEvidenceArea.GATEWAY, 22L);
        gens.put(IndependentEvidenceArea.WORLD, 33L);
        gens.put(IndependentEvidenceArea.PLAYERS, 44L);
        digests.put(IndependentEvidenceArea.CORE, "a".repeat(64));
        digests.put(IndependentEvidenceArea.GATEWAY, "b".repeat(64));
        digests.put(IndependentEvidenceArea.WORLD, "c".repeat(64));
        digests.put(IndependentEvidenceArea.PLAYERS, "d".repeat(64));
        Map<IndependentEvidenceArea, ExternalEvidenceReader.AreaProbe> probes =
                new EnumMap<>(IndependentEvidenceArea.class);
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            probes.put(area, request -> new ExternalEvidenceReader.AreaEvidence(
                    area, true, "READABLE", gens.get(area), digests.get(area), Set.of()));
        }
        var reader = new DelegatingExternalEvidenceReader(probes);
        var request = new ExternalEvidenceReader.EvidenceRequest("target-1", 1L, 0L, 999L);

        var first = reader.capture(request);
        assertTrue(first.allReadable());
        assertTrue(first.targetObservedGen() >= 0L
                        && first.targetObservedGen() < (1L << 60),
                "composite gen must be in [0, 2^60): " + first.targetObservedGen());
        assertNotEquals(Long.MAX_VALUE - 1, first.targetObservedGen());
        assertEquals(first.targetObservedGen(), reader.capture(request).targetObservedGen(),
                "composite gen is deterministic for identical evidence");

        // One area's generation change moves the composite (CAS drift detection).
        gens.put(IndependentEvidenceArea.WORLD, 34L);
        assertNotEquals(first.targetObservedGen(), reader.capture(request).targetObservedGen());
        gens.put(IndependentEvidenceArea.WORLD, 33L);
        assertEquals(first.targetObservedGen(), reader.capture(request).targetObservedGen());

        // One area's digest change (same generations) also moves the composite.
        digests.put(IndependentEvidenceArea.PLAYERS, "e".repeat(64));
        assertNotEquals(first.targetObservedGen(), reader.capture(request).targetObservedGen());
        digests.put(IndependentEvidenceArea.PLAYERS, "d".repeat(64));

        // All-equal generations keep the real value unchanged (existing compat).
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            gens.put(area, 77L);
        }
        assertEquals(77L, reader.capture(request).targetObservedGen());

        // Single-area reader keeps its real generation unchanged.
        var single = DelegatingExternalEvidenceReader.of(IndependentEvidenceArea.WORLD,
                req -> areaEvidence(IndependentEvidenceArea.WORLD, true, "READABLE", 55L, Set.of()));
        assertEquals(55L, single.capture(request).targetObservedGen());
    }

    @Test
    void publishGateHaltsWhenRequiredAreaMissing() throws Exception {
        var store = newStore("gate-missing-area");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        var gate = new RuntimeExecutionGate();
        var publishGate = new AnchorPublishGate(store, gate);
        var permit = grantedExternal(gate, "b-gate-missing-area");
        var reader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                Map<IndependentEvidenceArea, AreaEvidence> areas =
                        new EnumMap<>(IndependentEvidenceArea.class);
                areas.put(IndependentEvidenceArea.CORE,
                        areaEvidence(IndependentEvidenceArea.CORE, true, "READABLE", 7L, Set.of()));
                return new CapturedEvidence(1L, 0L, 7L, areas, Set.of(),
                        java.util.EnumSet.allOf(IndependentEvidenceArea.class));
            }
        };
        var result = publishGate.publishWithEvidence(
                baseCommand(reader, permit, store, 7L).build());
        assertEquals(AnchorPublishGate.PublishStatus.HALTED_UNREADABLE_EVIDENCE, result.status(),
                result.detail());
        assertTrue(gate.isHalted());
        assertEquals(1, store.readWalEntriesStrict().size());
        assertFalse(permit.isRetired());
    }

    @Test
    void targetGenerationAndUnresolvedMismatchRejectWithoutHaltOrWrite() throws Exception {
        var store = newStore("gate-mismatch");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        var gate = new RuntimeExecutionGate();
        var publishGate = new AnchorPublishGate(store, gate);

        var permitGen = grantedExternal(gate, "b-gate-gen");
        var genReader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                return captured(1L, 0L, 8L, Set.of());
            }
        };
        var genResult = publishGate.publishWithEvidence(
                baseCommand(genReader, permitGen, store, 7L).build());
        assertEquals(AnchorPublishGate.PublishStatus.REJECTED_TARGET_GENERATION_MISMATCH,
                genResult.status());
        assertFalse(gate.isHalted());
        assertEquals(1, store.readWalEntriesStrict().size());

        var permitUnresolved = grantedExternal(gate, "b-gate-unresolved");
        var unresolvedReader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                return captured(1L, 0L, 7L, Set.of("other-op-1"));
            }
        };
        var unresolvedResult = publishGate.publishWithEvidence(
                baseCommand(unresolvedReader, permitUnresolved, store, 7L).build());
        assertEquals(AnchorPublishGate.PublishStatus.REJECTED_UNRESOLVED_MISMATCH,
                unresolvedResult.status());
        assertFalse(gate.isHalted());
        assertEquals(1, store.readWalEntriesStrict().size());
        assertEquals(PermitOutcome.COMMITTED, PermitOutcome.COMMITTED);
    }

    @Test
    void publishGateNoOpRetiresOnlyWithClosureProof() throws Exception {
        var store = newStore("gate-noop");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        var gate = new RuntimeExecutionGate();
        var publishGate = new AnchorPublishGate(store, gate);
        var permit = gate.grantPermit("b-gate-noop", "EXECUTE_EFFECT", "TEST",
                PathKind.LINEARIZABLE_LOCAL, "attempt-b-gate-noop", true).orElseThrow();
        assertTrue(gate.cancelBeforeStart(permit));
        var proof = NoOpClosureProof.forPermit(permit, "f".repeat(64), 2L);
        var reader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                return captured(1L, 0L, 7L, Set.of());
            }
        };
        var command = baseCommand(reader, permit, store, 7L)
                .purpose(LinearizePurpose.SAME_BOUNDARY_NOOP_CLOSE)
                .retireOutcome(PermitOutcome.NO_OP)
                .noopProof(proof)
                .build();
        var result = publishGate.publishWithEvidence(command);
        assertEquals(AnchorPublishGate.PublishStatus.ANCHOR_COMMIT_PROVED, result.status(),
                result.detail());
        assertEquals(PermitState.NOOP_CLOSED_PROVED, permit.state());
        assertEquals(PermitOutcome.NO_OP, permit.retiredOutcome());
        assertEquals(2, store.readWalEntriesStrict().size());
    }

    /** Publishes a RESTORE_SEAL as seq 2 (restoreGen 0 -> 1) on an init-only store. */
    private static void publishSealSeq2(ExternalWalStore store) throws IOException {
        String manifest = AnchorTestSupport.restoreManifestJson(
                "rset-2", 2L, AnchorTestSupport.RSET, 1L, 1L, 1L);
        var sealCp = AnchorTestSupport.sealCheckpoint(
                2L,
                store.readWalEntriesStrict().get(0).checkpoint().eventChainDigest(),
                AnchorTestSupport.SHA_C, AnchorTestSupport.emptyDigests(),
                "rset-2", AnchorTestSupport.RSET, 1L, 1L, Sha256.hexOfUtf8(manifest));
        var snap = new ExternalWalStore.InventorySnapshot(2L, "rset-2", 1L, List.of());
        store.publish(new ExternalWalStore.PublishEnvelope(sealCp, 2L, null, 1L, "", snap, manifest));
    }

    private static AnchorPublishGate.PublishCommand.Builder phasedCommand(
            ExternalEvidenceReader reader, EffectLaunchPermit permit,
            ExternalWalStore store, String phase, String outcome, long step) {
        return AnchorPublishGate.PublishCommand.builder(
                        reader,
                        new ExternalEvidenceReader.EvidenceRequest(permit.boundaryId(), 1L, 0L, 7L),
                        permit)
                .purpose(LinearizePurpose.SAME_BOUNDARY_TERMINAL)
                .expectedTargetObservedGen(7L)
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
                    return AnchorTestSupport.checkpoint(
                            seq, permit.boundaryId(), step, phase, outcome,
                            "WORLD_PHYSICAL", permit.boundaryId(), prev,
                            AnchorTestSupport.SHA_C, AnchorTestSupport.emptyDigests());
                })
                .inventoryBaseAnchorSeq(1L)
                .inventorySnapshotManifestSha256(
                        ExternalWalStore.snapshotManifestSha256(AnchorTestSupport.emptySnapshot(1L)))
                .deltaFactory(evidence -> "");
    }

    @Test
    void restoreGenChangeRefusesPreBoundaryStartWithoutHaltOrRecapture() throws Exception {
        // P1-3: PRE_BOUNDARY + restoreGen moved -> start refused, no re-capture, no halt.
        var store = newStore("gate-restore-pre");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        var gate = new RuntimeExecutionGate();
        var publishGate = new AnchorPublishGate(store, gate);
        var permit = gate.grantPermit("b-restore-pre", "EXECUTE_EFFECT", "TEST",
                PathKind.LINEARIZABLE_LOCAL, "attempt-b-restore-pre", true).orElseThrow();
        var reader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                try {
                    publishSealSeq2(store);
                } catch (IOException ex) {
                    throw new IllegalStateException(ex);
                }
                return captured(1L, 0L, 7L, Set.of());
            }
        };
        var result = publishGate.publishWithEvidence(
                phasedCommand(reader, permit, store, "PRE_BOUNDARY", null, 1L).build());
        assertEquals(AnchorPublishGate.PublishStatus.REJECTED_RESTORE_GEN_CHANGED, result.status(),
                result.detail());
        assertEquals(0, result.recapturesUsed(), "restoreGen change must never re-capture");
        assertFalse(gate.isHalted());
        assertFalse(permit.isRetired());
        assertEquals(2, store.readWalEntriesStrict().size(), "only init + seal, never the refused row");
    }

    @Test
    void restoreGenChangeHaltsCommittedBoundaryPromotion() throws Exception {
        // P1-3: COMMITTED_BOUNDARY + restoreGen moved -> promotion rejected AND halted.
        var store = newStore("gate-restore-commit");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        var gate = new RuntimeExecutionGate();
        var publishGate = new AnchorPublishGate(store, gate);
        var permit = grantedExternal(gate, "b-restore-commit");
        var reader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                try {
                    publishSealSeq2(store);
                } catch (IOException ex) {
                    throw new IllegalStateException(ex);
                }
                return captured(1L, 0L, 7L, Set.of());
            }
        };
        var result = publishGate.publishWithEvidence(
                phasedCommand(reader, permit, store, "COMMITTED_BOUNDARY", "COMMITTED", 2L).build());
        assertEquals(AnchorPublishGate.PublishStatus.HALTED_RESTORE_GEN_CHANGED, result.status(),
                result.detail());
        assertEquals(0, result.recapturesUsed());
        assertTrue(gate.isHalted());
        assertFalse(permit.isRetired());
        assertEquals(2, store.readWalEntriesStrict().size(), "only init + seal, never the rejected promotion");
    }

    @Test
    void noopWithoutValidProofRejectedBeforeAnyWalWrite() throws Exception {
        // P2-8: incomplete / missing / mis-sequenced NO_OP proofs reject before
        // linearization durability: the WAL must not advance.
        var store = newStore("gate-noop-invalid");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        var gate = new RuntimeExecutionGate();
        var publishGate = new AnchorPublishGate(store, gate);
        var reader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                return captured(1L, 0L, 7L, Set.of());
            }
        };

        // Incomplete proof (neverHandedOffExternal=false).
        var p1 = gate.grantPermit("b-noop-bad1", "EXECUTE_EFFECT", "TEST",
                PathKind.LINEARIZABLE_LOCAL, "attempt-b-noop-bad1", true).orElseThrow();
        assertTrue(gate.cancelBeforeStart(p1));
        var incomplete = new NoOpClosureProof(
                p1.permitId(), p1.boundaryId(), p1.attemptId(),
                false, true, true, "f".repeat(64), 2L, true);
        var r1 = publishGate.publishWithEvidence(baseCommand(reader, p1, store, 7L)
                .purpose(LinearizePurpose.SAME_BOUNDARY_NOOP_CLOSE)
                .retireOutcome(PermitOutcome.NO_OP)
                .noopProof(incomplete)
                .build());
        assertEquals(AnchorPublishGate.PublishStatus.REJECTED_NOOP_PROOF_INVALID, r1.status(), r1.detail());
        assertEquals(1, store.readWalEntriesStrict().size());
        assertFalse(p1.isRetired());

        // Missing proof entirely.
        var p2 = gate.grantPermit("b-noop-bad2", "EXECUTE_EFFECT", "TEST",
                PathKind.LINEARIZABLE_LOCAL, "attempt-b-noop-bad2", true).orElseThrow();
        assertTrue(gate.cancelBeforeStart(p2));
        var r2 = publishGate.publishWithEvidence(baseCommand(reader, p2, store, 7L)
                .purpose(LinearizePurpose.SAME_BOUNDARY_NOOP_CLOSE)
                .retireOutcome(PermitOutcome.NO_OP)
                .build());
        assertEquals(AnchorPublishGate.PublishStatus.REJECTED_NOOP_PROOF_INVALID, r2.status(), r2.detail());
        assertEquals(1, store.readWalEntriesStrict().size());

        // Proof bound to the wrong anchor sequence.
        var p3 = gate.grantPermit("b-noop-bad3", "EXECUTE_EFFECT", "TEST",
                PathKind.LINEARIZABLE_LOCAL, "attempt-b-noop-bad3", true).orElseThrow();
        assertTrue(gate.cancelBeforeStart(p3));
        var wrongSeq = NoOpClosureProof.forPermit(p3, "f".repeat(64), 99L);
        var r3 = publishGate.publishWithEvidence(baseCommand(reader, p3, store, 7L)
                .purpose(LinearizePurpose.SAME_BOUNDARY_NOOP_CLOSE)
                .retireOutcome(PermitOutcome.NO_OP)
                .noopProof(wrongSeq)
                .build());
        assertEquals(AnchorPublishGate.PublishStatus.REJECTED_NOOP_PROOF_INVALID, r3.status(), r3.detail());
        assertEquals(1, store.readWalEntriesStrict().size());
        assertFalse(gate.isHalted());
    }

    @Test
    void noopProofCheckpointMismatchRejectedBeforeWalWrite() throws Exception {
        // P2-8: proof must bind to the checkpoint actually being published
        // (boundaryId + seq), checked before the durable write.
        var store = newStore("gate-noop-ckpt");
        AnchorTestSupport.publishInit(store, AnchorTestSupport.SHA_C);
        var gate = new RuntimeExecutionGate();
        var publishGate = new AnchorPublishGate(store, gate);
        var permit = gate.grantPermit("b-noop-ckpt", "EXECUTE_EFFECT", "TEST",
                PathKind.LINEARIZABLE_LOCAL, "attempt-b-noop-ckpt", true).orElseThrow();
        assertTrue(gate.cancelBeforeStart(permit));
        var proof = NoOpClosureProof.forPermit(permit, "f".repeat(64), 2L);
        var reader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                return captured(1L, 0L, 7L, Set.of());
            }
        };
        var command = AnchorPublishGate.PublishCommand.builder(
                        reader,
                        new ExternalEvidenceReader.EvidenceRequest(permit.boundaryId(), 1L, 0L, 7L),
                        permit)
                .purpose(LinearizePurpose.SAME_BOUNDARY_NOOP_CLOSE)
                .expectedTargetObservedGen(7L)
                .expectedUnresolvedIds(Set.of())
                .checkpointFactory(capturedEvidence -> AnchorTestSupport.checkpoint(
                        2L, "some-other-boundary", 1L, "LOCAL_COMMIT", "DONE",
                        "DRAFT_LIFECYCLE", "some-other-boundary",
                        "0".repeat(64), AnchorTestSupport.SHA_C, AnchorTestSupport.emptyDigests()))
                .inventoryBaseAnchorSeq(1L)
                .inventorySnapshotManifestSha256(
                        ExternalWalStore.snapshotManifestSha256(AnchorTestSupport.emptySnapshot(1L)))
                .deltaFactory(evidence -> "")
                .retireOutcome(PermitOutcome.NO_OP)
                .noopProof(proof)
                .build();
        var result = publishGate.publishWithEvidence(command);
        assertEquals(AnchorPublishGate.PublishStatus.REJECTED_NOOP_PROOF_INVALID, result.status(),
                result.detail());
        assertEquals(1, store.readWalEntriesStrict().size(), "no WAL row for a misbound no-op proof");
        assertFalse(permit.isRetired());
        // Helper binding semantics against a real entry.
        var entry = store.readWalEntriesStrict().get(0);
        assertFalse(proof.isConfirmedByWal(store.readWalEntriesStrict()),
                "seq2 is not in the WAL yet (only the init row exists)");
        assertThrows(IllegalArgumentException.class,
                () -> NoOpClosureProof.forConfirmedWalEntry(permit, "f".repeat(64), entry));
    }

    private static byte[] pngBytes(int width, int height) {
        byte[] bytes = new byte[33];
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
        return bytes;
    }

    @Test
    void gatewayDiskFileProbeClassifiesRealDiskStates() throws Exception {
        Path root = Files.createDirectories(tempDir.resolve("gw-root"));
        Path worldDir = Files.createDirectories(root.resolve("world"));

        byte[] png = pngBytes(96, 16);
        String sha = Sha256.hex(Sha256.digest(png));
        Files.write(worldDir.resolve(sha + ".png"), png);
        var verified = GatewayDiskFileProbe.world(root, sha).observe();
        assertEquals(dev.fugu.blocks.model.GatewayDiskProbeState.PRESENT_VERIFIED, verified.state());
        assertEquals(sha, verified.diskSha256());
        assertEquals(96, verified.pngWidth());
        assertEquals(16, verified.pngHeight());

        var absent = GatewayDiskFileProbe.world(root, "b".repeat(64)).observe();
        assertEquals(dev.fugu.blocks.model.GatewayDiskProbeState.ABSENT_PROVED, absent.state());

        byte[] badDims = pngBytes(10, 10);
        String badSha = Sha256.hex(Sha256.digest(badDims));
        Files.write(worldDir.resolve(badSha + ".png"), badDims);
        var corrupt = GatewayDiskFileProbe.world(root, badSha).observe();
        assertEquals(dev.fugu.blocks.model.GatewayDiskProbeState.PRESENT_CORRUPT_OR_MISMATCH,
                corrupt.state());

        var unreadable = GatewayDiskFileProbe.world(
                tempDir.resolve("gw-missing-root"), sha).observe();
        assertEquals(dev.fugu.blocks.model.GatewayDiskProbeState.UNREADABLE_UNKNOWN,
                unreadable.state());
    }
}
