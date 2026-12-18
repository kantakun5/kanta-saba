package dev.fugu.blocks.anchor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksSchemaDdl;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.model.HaltCode;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Step 0..5 decision tree (design 2.2.1/6.2): real Blocks DB (inspection-copy
 * read-only route) paired with a real external WAL store. Covers the
 * Step 1a-only external corruption vs Step 2b self-consistent external-ahead
 * separation, Step 2a/2c, Step 3 residuals, Step 4a/4b/4c exclusive split,
 * and Step 5 normal start. Classification is read-only throughout.
 */
class StartupClassifierTest {

    @TempDir
    Path tempDir;

    private record Fixture(
            Path dbPath,
            StartupClassifier.BlocksDbAccess access,
            ExternalWalStore store,
            StartupClassifier classifier,
            String canonical) {}

    private static CanonicalStateDigest.AnchorCheckpoint initRow(String canonical) {
        return AnchorTestSupport.checkpoint(
                1L, "init:" + AnchorTestSupport.RSET, 1L, "INIT_EMPTY", null, "INIT",
                AnchorTestSupport.RSET, AnchorTestSupport.genesisPrev(), canonical,
                AnchorTestSupport.emptyDigests());
    }

    private static CanonicalStateDigest.AnchorCheckpoint row(
            long seq, String boundary, long step, String phase, String outcome,
            String prev, String canonical) {
        return AnchorTestSupport.checkpoint(
                seq, boundary, step, phase, outcome, "DRAFT_LIFECYCLE", boundary,
                prev, canonical, AnchorTestSupport.emptyDigests());
    }

    /**
     * Builds a paired fixture: external WAL receives {@code walRows} and the
     * Blocks DB receives {@code dbRows}. {@code businessCustomizer} runs on the
     * writer connection BEFORE the canonical digest is taken, so checkpoint
     * rows can carry the digest of the final 22-table state.
     */
    private Fixture buildFixture(
            String name,
            Consumer<Connection> businessCustomizer,
            java.util.function.Function<String, List<CanonicalStateDigest.AnchorCheckpoint>> walRows,
            java.util.function.Function<String, List<CanonicalStateDigest.AnchorCheckpoint>> dbRows)
            throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve(name));
        Path dbPath = dir.resolve("blocks.db");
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
                AnchorTestSupport.insertCheckpoint(db.connection(), cp);
            }
            try (Statement st = db.connection().createStatement()) {
                st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            }
        }
        // Test store: no-op directory syncer (Windows NTFS cannot fsync directories, P1-4).
        var store = new ExternalWalStore(dir.resolve("external"), directory -> {});
        List<CanonicalStateDigest.AnchorCheckpoint> externalRows = walRows.apply(canonical);
        for (var cp : externalRows) {
            if (cp.anchorSeq() == 1L) {
                store.publish(new ExternalWalStore.PublishEnvelope(
                        cp, 1L, null, 0L, "", AnchorTestSupport.emptySnapshot(1L), null));
            } else {
                store.publish(new ExternalWalStore.PublishEnvelope(
                        cp, 1L, ExternalWalStore.snapshotManifestSha256(
                                AnchorTestSupport.emptySnapshot(1L)),
                        0L, "", null, null));
            }
        }
        Path copyDir = Files.createDirectories(dir.resolve("copy"));
        Path copy = copyDir.resolve("blocks.db");
        Files.copy(dbPath, copy);
        var access = StartupClassifier.BlocksDbAccess.inspectionCopy(
                dbPath,
                new SqliteReadOnlyOpener.InspectionCopySet("insp-" + name, "gen-" + name, copy, dbPath));
        return new Fixture(dbPath, access, store, new StartupClassifier(store), canonical);
    }

    private List<CanonicalStateDigest.AnchorCheckpoint> normalRows(String canonical, int upTo) {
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

    private static StartupClassifier.Step4Inputs step4WithGateway(
            StartupClassifier.AreaAvailability gateway) {
        Map<IndependentEvidenceArea, StartupClassifier.AreaAvailability> availability =
                new EnumMap<>(IndependentEvidenceArea.class);
        for (IndependentEvidenceArea area : IndependentEvidenceArea.values()) {
            availability.put(area, StartupClassifier.AreaAvailability.READABLE);
        }
        availability.put(IndependentEvidenceArea.GATEWAY, gateway);
        return new StartupClassifier.Step4Inputs(availability, List.of(), List.of());
    }

    @Test
    void step5NormalStart() throws Exception {
        var fixture = buildFixture("normal", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        var report = fixture.classifier().classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.NORMAL_START, report.primaryHaltCode(), report.toString());
        assertTrue(report.observedReasons().isEmpty());
        assertTrue(report.unobservableChecks().isEmpty());
        assertTrue(report.unresolvedReconciliation().isEmpty());
        assertTrue(report.isNormalStart());
    }

    @Test
    void step0BlocksDbUnreadableWithoutApprovedRoute() throws Exception {
        var fixture = buildFixture("step0", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        var bare = new StartupClassifier.BlocksDbAccess(fixture.dbPath(), null, null);
        var report = fixture.classifier().classify(
                bare, StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.DB_OR_PRAGMA_UNREADABLE, report.primaryHaltCode(), report.toString());
        assertTrue(report.observedReasons().contains(HaltCode.DB_OR_PRAGMA_UNREADABLE.haltCode()));
        assertTrue(report.unobservableChecks().stream()
                .anyMatch(s -> s.contains("Step 1b")), report.unobservableChecks().toString());
        assertTrue(report.unobservableChecks().stream()
                .anyMatch(s -> s.contains("Step 3")), report.unobservableChecks().toString());
        assertTrue(report.unobservableChecks().stream()
                .anyMatch(s -> s.contains("Step 4a")), report.unobservableChecks().toString());
    }

    @Test
    void step0SchemaSha256MismatchHaltsEvenWhenWellFormed() throws Exception {
        // schema_sha256 must equal the frozen-DDL-derived expectation exactly;
        // a well-formed but wrong 64-hex value is a Step 0 stop (P1-2).
        var fixture = buildFixture("step0-sha", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        Path dir = fixture.dbPath().getParent();
        try (BlocksDatabase db = BlocksDatabase.open(fixture.dbPath())) {
            db.connection().createStatement().executeUpdate(
                    "UPDATE schema_meta SET schema_sha256 = '" + "b".repeat(64) + "' WHERE id = 1");
            db.connection().createStatement().execute("PRAGMA wal_checkpoint(TRUNCATE)");
        }
        Path copy = dir.resolve("copy").resolve("blocks.db");
        Files.deleteIfExists(copy);
        Files.copy(fixture.dbPath(), copy);
        var report = fixture.classifier().classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.DB_OR_PRAGMA_UNREADABLE, report.primaryHaltCode(), report.toString());
        assertTrue(report.observedReasons().stream().anyMatch(s -> s.contains("schema_meta-mismatch")),
                report.observedReasons().toString());
    }

    @Test
    void earlyStopLeavesEligibleDraftListEmpty() throws Exception {
        // P2-13: before the Step 4b/4c split is reached, eligibleOfflineExpiredDrafts
        // stays empty even when an eligible-looking candidate was supplied.
        var fixture = buildFixture("step0-eligible", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        var bare = new StartupClassifier.BlocksDbAccess(fixture.dbPath(), null, null);
        var inputs = new StartupClassifier.Step4Inputs(
                StartupClassifier.Step4Inputs.allReadable().areaAvailability(),
                List.of(),
                List.of(eligibleCandidate("draft-early-stop")));
        var detail = fixture.classifier().classifyDetailed(bare, inputs);
        assertEquals(HaltCode.DB_OR_PRAGMA_UNREADABLE, detail.report().primaryHaltCode());
        assertTrue(detail.eligibleOfflineExpiredDrafts().isEmpty(), detail.toString());
        assertEquals(List.of("draft-early-stop"), detail.allExpiredDraftCandidateIds());
    }

    @Test
    void step1aExternalMirrorTamperOnly() throws Exception {
        var fixture = buildFixture("step1a", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        String mirror = Files.readString(fixture.store().mirrorPath());
        String tampered = mirror.replaceFirst(
                "\"boundaryId\":\"[^\"]*\"", "\"boundaryId\":\"tampered-boundary\"");
        Files.writeString(fixture.store().mirrorPath(), tampered);
        var report = fixture.classifier().classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.WAL_CORRUPT_OR_MIRROR_MISMATCH, report.primaryHaltCode(),
                report.toString());
        assertTrue(report.observedReasons().stream().anyMatch(s -> s.startsWith("Step1a:")),
                report.observedReasons().toString());
        assertTrue(report.unobservableChecks().stream().anyMatch(s -> s.contains("Step 3")));
        // P2-13: Step 1b and Step 4a are also unobservable behind a Step 1a stop.
        assertTrue(report.unobservableChecks().stream().anyMatch(s -> s.contains("Step 1b")),
                report.unobservableChecks().toString());
        assertTrue(report.unobservableChecks().stream().anyMatch(s -> s.contains("Step 4a")),
                report.unobservableChecks().toString());
    }

    @Test
    void step1bLocalDigestMismatch() throws Exception {
        var fixture = buildFixture("step1b", c -> {
            // Business row present BEFORE checkpoints: rows carry the digest
            // including it, then the DB diverges below via a second row added
            // by the checkpoint-value trick in tamperLocalDigest().
        }, canonical -> normalRows(canonical, 3), canonical -> normalRows(canonical, 3));
        // Diverge the live 22-table state from the stored canonical digest by
        // rebuilding the copy DB file with one extra texture row.
        Path dir = fixture.dbPath().getParent();
        try (BlocksDatabase db = BlocksDatabase.open(fixture.dbPath())) {
            db.connection().createStatement().executeUpdate(
                    "INSERT INTO world_texture_assets(sha256, bytes, asset_status,"
                            + " ever_put_submitted, observed_storage_gen, ref_count, created_epoch_sec)"
                            + " VALUES ('" + "9".repeat(64)
                            + "', 10, 'UPLOADED_REFERENCED', 1, 0, 1, 100)");
            db.connection().createStatement().execute("PRAGMA wal_checkpoint(TRUNCATE)");
        }
        Path copy = dir.resolve("copy").resolve("blocks.db");
        Files.deleteIfExists(copy);
        Files.copy(fixture.dbPath(), copy);
        var report = fixture.classifier().classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.LOCAL_DB_DIGEST_MISMATCH, report.primaryHaltCode(),
                report.toString());
    }

    @Test
    void step1bLocalHeadMissingDetected() throws Exception {
        // P2-14: local rows starting at seq 2 (seq 1 INIT_EMPTY missing) must be
        // a Step 1b stop, never misread as Step 2b external-ahead.
        var fixture = buildFixture("step1b-head", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> {
                    var r1 = initRow(canonical);
                    var r2 = row(2L, "b1", 1L, "PRE_BOUNDARY", null, r1.eventChainDigest(), canonical);
                    var r3 = row(3L, "b1", 2L, "COMMITTED_BOUNDARY", "COMMITTED",
                            r2.eventChainDigest(), canonical);
                    return List.of(r2, r3);
                });
        var report = fixture.classifier().classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.LOCAL_DB_DIGEST_MISMATCH, report.primaryHaltCode(), report.toString());
        assertTrue(report.observedReasons().stream()
                        .anyMatch(s -> s.contains("Step1b:local-head-missing")),
                report.observedReasons().toString());
    }

    @Test
    void step1bBoundaryStepStructureDetected() throws Exception {
        // P2-14: a two-phase boundary whose first surviving row is step 2
        // (PRE_BOUNDARY step 1 missing) is a Step 1b structural stop.
        var fixture = buildFixture("step1b-step", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> {
                    var r1 = initRow(canonical);
                    var r2 = row(2L, "b1", 2L, "COMMITTED_BOUNDARY", "COMMITTED",
                            r1.eventChainDigest(), canonical);
                    return List.of(r1, r2);
                });
        var report = fixture.classifier().classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.LOCAL_DB_DIGEST_MISMATCH, report.primaryHaltCode(), report.toString());
        assertTrue(report.observedReasons().stream()
                        .anyMatch(s -> s.contains("Step1b:boundary-step-structure")),
                report.observedReasons().toString());
    }

    @Test
    void step2aLocalAhead() throws Exception {
        var fixture = buildFixture("step2a", c -> {},
                canonical -> normalRows(canonical, 2),
                canonical -> normalRows(canonical, 3));
        var report = fixture.classifier().classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.LOCAL_AHEAD, report.primaryHaltCode(), report.toString());
        assertTrue(report.observedReasons().stream().anyMatch(s -> s.startsWith("Step2a:")));
    }

    @Test
    void step2bExternalAheadSelfConsistent() throws Exception {
        // External side is a fully self-consistent seq=3 ledger (WAL +
        // snapshot + mirror agree); the local DB is the seq=2 predecessor.
        // This must reach Step 2b, never fall into Step 1a.
        var fixture = buildFixture("step2b", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 2));
        var report = fixture.classifier().classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.EXTERNAL_AHEAD, report.primaryHaltCode(), report.toString());
        assertTrue(report.observedReasons().stream().anyMatch(s -> s.startsWith("Step2b:")));
    }

    @Test
    void step2cStored24MismatchAtEqualMaxima() throws Exception {
        var fixture = buildFixture("step2c", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> {
                    var rows = new ArrayList<>(normalRows(canonical, 3));
                    var r2 = rows.get(1);
                    // Same canonical digest (Step 1b still passes) but a
                    // different created_epoch_ms with a correctly recomputed
                    // chain digest for seq 3 linkage.
                    var tampered2 = new CanonicalStateDigest.AnchorCheckpoint(
                            r2.anchorSeq(), r2.walLineSeq(), r2.boundaryId(), r2.boundaryStepSeq(),
                            r2.boundaryPhase(), r2.boundaryOutcome(), r2.boundaryDomain(),
                            r2.boundaryRefId(), r2.deploymentId(), r2.controlEpoch(),
                            r2.restoreSetId(), r2.restoreManifestSha256(), r2.supersedesRestoreSetId(),
                            r2.supersedesAnchorSeq(), r2.restoredFromLocalSeq(), r2.schemaVersion(),
                            r2.canonicalStateDigest(), "0".repeat(64), r2.prevChainDigest(),
                            r2.coreIndependentDigest(), r2.worldIndependentDigest(),
                            r2.playersIndependentDigest(), r2.gatewayIndependentDigest(),
                            r2.createdEpochMs() + 999L);
                    var fixed2 = ExternalWalStore.withEventChainDigest(tampered2);
                    rows.set(1, fixed2);
                    var r3 = rows.get(2);
                    var fixed3 = ExternalWalStore.withEventChainDigest(
                            new CanonicalStateDigest.AnchorCheckpoint(
                                    r3.anchorSeq(), r3.walLineSeq(), r3.boundaryId(),
                                    r3.boundaryStepSeq(), r3.boundaryPhase(), r3.boundaryOutcome(),
                                    r3.boundaryDomain(), r3.boundaryRefId(), r3.deploymentId(),
                                    r3.controlEpoch(), r3.restoreSetId(), r3.restoreManifestSha256(),
                                    r3.supersedesRestoreSetId(), r3.supersedesAnchorSeq(),
                                    r3.restoredFromLocalSeq(), r3.schemaVersion(),
                                    r3.canonicalStateDigest(), "0".repeat(64),
                                    fixed2.eventChainDigest(), r3.coreIndependentDigest(),
                                    r3.worldIndependentDigest(), r3.playersIndependentDigest(),
                                    r3.gatewayIndependentDigest(), r3.createdEpochMs()));
                    rows.set(2, fixed3);
                    return rows;
                });
        var report = fixture.classifier().classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.WAL_CORRUPT_OR_MIRROR_MISMATCH, report.primaryHaltCode(),
                report.toString());
        assertTrue(report.observedReasons().stream().anyMatch(s -> s.startsWith("Step2c:")),
                report.observedReasons().toString());
    }

    @Test
    void step3UnfinishedBoundaryAndActiveFence() throws Exception {
        var fixture = buildFixture("step3", c -> {
            try {
                c.createStatement().executeUpdate(
                        "INSERT INTO operation_fences(fence_id, resource_key, owner_kind, owner_id,"
                                + " order_id, fence_kind, bound_boundary_id, fence_state, step_gen)"
                                + " VALUES ('fence-1', 'res-1', 'FENCE_GC', 'owner-1', NULL,"
                                + " 'OP_SHORT_TERM', 'b-open', 'ACTIVE', 0)");
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        }, canonical -> {
            var rows = new ArrayList<>(normalRows(canonical, 2));
            return rows;
        }, canonical -> normalRows(canonical, 2));
        var report = fixture.classifier().classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.RESIDUAL_UNFINISHED, report.primaryHaltCode(), report.toString());
        assertTrue(report.unresolvedReconciliation().stream()
                .anyMatch(s -> s.contains("UNFINISHED_BOUNDARY:b1")),
                report.unresolvedReconciliation().toString());
        assertTrue(report.unresolvedReconciliation().stream()
                .anyMatch(s -> s.contains("RESIDUAL_FENCE:fence-1")),
                report.unresolvedReconciliation().toString());
        assertTrue(report.unobservableChecks().stream().anyMatch(s -> s.contains("Step 4b")));
        assertTrue(report.unobservableChecks().stream().anyMatch(s -> s.contains("Step 4a")),
                report.unobservableChecks().toString());
    }

    @Test
    void step4aGatewayFileAbsent() throws Exception {
        var fixture = buildFixture("step4a", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        var report = fixture.classifier().classify(
                fixture.access(),
                step4WithGateway(StartupClassifier.AreaAvailability.FILE_ABSENT));
        assertEquals(HaltCode.INDEPENDENT_SOURCE_UNAVAILABLE, report.primaryHaltCode(),
                report.toString());
        assertTrue(report.observedReasons().stream()
                .anyMatch(s -> s.contains("GATEWAY=FILE_ABSENT")));
        assertTrue(report.unobservableChecks().stream().anyMatch(s -> s.contains("Step 4b")));
    }

    private static StartupClassifier.ExpiredDraftCandidate eligibleCandidate(String draftId) {
        return new StartupClassifier.ExpiredDraftCandidate(
                draftId, 2L, true, 100L, 200L, true, true, 0L);
    }

    @Test
    void step4bAnomalyWinsOverCoexistingEligibleCandidate() throws Exception {
        var fixture = buildFixture("step4b", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        var inputs = new StartupClassifier.Step4Inputs(
                step4WithGateway(StartupClassifier.AreaAvailability.READABLE).areaAvailability(),
                List.of("CORE_MISMATCH:op-1"),
                List.of(eligibleCandidate("draft-ok"),
                        new StartupClassifier.ExpiredDraftCandidate(
                                "draft-early", 1L, true, 300L, 200L, true, true, 0L)));
        var detail = fixture.classifier().classifyDetailed(fixture.access(), inputs);
        assertEquals(HaltCode.PREMATURE_EXTERNAL_ADVANCE,
                detail.report().primaryHaltCode(), detail.report().toString());
        assertTrue(detail.report().observedReasons().stream()
                .anyMatch(s -> s.contains("draft-ok")), detail.report().observedReasons().toString());
        assertEquals(List.of("draft-ok"), detail.eligibleOfflineExpiredDrafts());
        assertEquals(List.of("draft-ok", "draft-early"), detail.allExpiredDraftCandidateIds());
    }

    @Test
    void step4cEligibleOnlyRequiresOfflineSweepAndNeverAutoCleans() throws Exception {
        var fixture = buildFixture("step4c", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        var inputs = new StartupClassifier.Step4Inputs(
                step4WithGateway(StartupClassifier.AreaAvailability.READABLE).areaAvailability(),
                List.of(),
                List.of(eligibleCandidate("draft-expired")));
        var detail = fixture.classifier().classifyDetailed(fixture.access(), inputs);
        assertEquals(HaltCode.OFFLINE_EXPIRED_DRAFT_SWEEP_REQUIRED,
                detail.report().primaryHaltCode(), detail.report().toString());
        assertTrue(detail.report().unresolvedReconciliation().stream()
                .anyMatch(s -> s.contains("ELIGIBLE_OFFLINE_EXPIRED_DRAFT:draft-expired")));
        // Read-only classification: the candidate remains reported, untouched.
        assertEquals(List.of("draft-expired"), detail.eligibleOfflineExpiredDrafts());
    }

    @Test
    void step5NormalWhenCandidateNotEligibleAndNoAnomalies() throws Exception {
        var fixture = buildFixture("step5-cand", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        var inputs = new StartupClassifier.Step4Inputs(
                step4WithGateway(StartupClassifier.AreaAvailability.READABLE).areaAvailability(),
                List.of(),
                // Expired but the directory is still present: tolerable lag,
                // neither a candidate for sweep nor an anomaly.
                List.of(new StartupClassifier.ExpiredDraftCandidate(
                        "draft-present", 1L, true, 100L, 200L, true, false, 0L)));
        var report = fixture.classifier().classify(fixture.access(), inputs);
        assertEquals(HaltCode.NORMAL_START, report.primaryHaltCode(), report.toString());
    }

    @Test
    void expectedIdentityMatchAllowsNormalStart() throws Exception {
        // P2-7 positive control: seq-1 deployment_id/control_epoch equal to the
        // expected identity (AnchorTestSupport.DEP / epoch 1) passes Step 1b.
        var fixture = buildFixture("identity-ok", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        var classifier = new StartupClassifier(
                fixture.store(), AnchorTestSupport.DEP, 1L);
        assertTrue(classifier.hasExpectedIdentity());
        assertEquals(AnchorTestSupport.DEP, classifier.expectedDeploymentId());
        assertEquals(1L, classifier.expectedControlEpoch());
        var report = classifier.classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.NORMAL_START, report.primaryHaltCode(), report.toString());
    }

    @Test
    void wrongDeploymentIdHaltsAtStep1bIdentityMismatch() throws Exception {
        // P2-7: seq-1 deployment_id differs from the expected identity.
        var fixture = buildFixture("identity-dep", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        var classifier = new StartupClassifier(fixture.store(), "deploy-wrong", 1L);
        var report = classifier.classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.LOCAL_DB_DIGEST_MISMATCH, report.primaryHaltCode(),
                report.toString());
        assertTrue(report.observedReasons().stream()
                        .anyMatch(s -> s.contains("Step1b:identity-mismatch:deploymentId")),
                report.observedReasons().toString());
    }

    @Test
    void wrongControlEpochHaltsAtStep1bIdentityMismatch() throws Exception {
        // P2-7: seq-1 control_epoch differs from the expected identity.
        var fixture = buildFixture("identity-epoch", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        var classifier = StartupClassifier.withExpectedIdentity(
                fixture.store(), AnchorTestSupport.DEP, 999L);
        var report = classifier.classify(
                fixture.access(), StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.LOCAL_DB_DIGEST_MISMATCH, report.primaryHaltCode(),
                report.toString());
        assertTrue(report.observedReasons().stream()
                        .anyMatch(s -> s.contains("Step1b:identity-mismatch:controlEpoch")),
                report.observedReasons().toString());
    }

    private static Runnable tamperByteHook(Path file, int offset) {
        return () -> {
            try {
                byte[] bytes = Files.readAllBytes(file);
                bytes[offset] = (byte) (bytes[offset] ^ 0xFF);
                Files.write(file, bytes);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        };
    }

    @Test
    void postReadDriftOnBoundInspectionCopyHaltsInsteadOfNormalStart() throws Exception {
        // P1-7 part 1: a bound copy set whose bytes change during the read
        // window (simulated by the post-read hook) must fail closed in
        // verifyUnchangedAfterRead() instead of reporting NORMAL_START.
        var fixture = buildFixture("postread-copy", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        Path copy = fixture.access().inspectionCopySet().dbPath();
        var boundSet = SqliteReadOnlyOpener.InspectionCopySet.bind(
                "insp-bound", "gen-bound", copy, fixture.dbPath());
        var boundAccess = StartupClassifier.BlocksDbAccess.inspectionCopy(
                fixture.dbPath(), boundSet);

        // Untouched bound copy: classification is unaffected.
        var clean = new StartupClassifier(fixture.store()).classify(
                boundAccess, StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.NORMAL_START, clean.primaryHaltCode(), clean.toString());

        var drifting = new StartupClassifier(fixture.store());
        drifting.setPostReadHookForTest(tamperByteHook(copy, 300));
        var report = drifting.classify(
                boundAccess, StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.DB_OR_PRAGMA_UNREADABLE, report.primaryHaltCode(),
                report.toString());
        assertTrue(report.observedReasons().stream()
                        .anyMatch(s -> s.contains("post-read-identity-drift")
                                && s.contains("inspectionCopySet")),
                report.observedReasons().toString());
    }

    @Test
    void postReadDriftOnBoundQuiescenceProofHaltsInsteadOfNormalStart() throws Exception {
        // P1-7 part 1 (immutable route): same fail-closed rule for a bound
        // QuiescenceProof handle.
        var fixture = buildFixture("postread-proof", c -> {},
                canonical -> normalRows(canonical, 3),
                canonical -> normalRows(canonical, 3));
        var proof = SqliteReadOnlyOpener.QuiescenceProof.bind(
                "proof-bound", fixture.dbPath(), "test-supervisor");
        var boundAccess = StartupClassifier.BlocksDbAccess.immutable(
                fixture.dbPath(), proof);

        var clean = new StartupClassifier(fixture.store()).classify(
                boundAccess, StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.NORMAL_START, clean.primaryHaltCode(), clean.toString());

        var drifting = new StartupClassifier(fixture.store());
        drifting.setPostReadHookForTest(tamperByteHook(fixture.dbPath(), 300));
        var report = drifting.classify(
                boundAccess, StartupClassifier.Step4Inputs.allReadable());
        assertEquals(HaltCode.DB_OR_PRAGMA_UNREADABLE, report.primaryHaltCode(),
                report.toString());
        assertTrue(report.observedReasons().stream()
                        .anyMatch(s -> s.contains("post-read-identity-drift")
                                && s.contains("quiescenceProof")),
                report.observedReasons().toString());
    }
}
