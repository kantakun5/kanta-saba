package dev.fugu.blocks.harness.p2probe;

import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.GatewayDiskFileProbe;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.order.DraftLifecycleService;
import dev.fugu.blocks.world.ConfirmedWorldInventory;
import dev.fugu.blocks.world.WorldCell;
import dev.fugu.contracts.codec.Sha256;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import dev.fugu.blocks.harness.p2probe.ProbeSupport.Checks;
import dev.fugu.blocks.harness.p2probe.ProbeSupport.Live;

/**
 * P2-01 / P2-01B / P2-02: live anchor publication, orphan snapshot and
 * gateway base-guard cases (plan section 3 rows 1-3).
 */
final class CasesAnchor {

    private CasesAnchor() {}

    static EffectLaunchPermit grantPermit(Live ctx, String boundaryId, String phase, String domain) {
        EffectLaunchPermit permit = ctx.anchorPublisher.grantPublishPermit(boundaryId, phase, domain);
        if (permit == null) {
            throw new IllegalStateException("grantPublishPermit returned null (gate="
                    + ctx.gate.state() + ") boundary=" + boundaryId);
        }
        return permit;
    }

    static CanonicalStateDigest.AnchorCheckpoint buildAndInsertCheckpoint(Live ctx, String boundaryId,
            long stepSeq, String phase, String outcome, String domain) throws Exception {
        return ctx.database.inImmediateTransaction(conn -> {
            var next = ctx.anchorPublisher.nextCheckpoint(conn, boundaryId, stepSeq, phase,
                    outcome, domain, boundaryId);
            DbStudioActionPort.insertCheckpoint(conn, next);
            return next;
        });
    }

    private static String firstSnapshotDefId(Live ctx, String fallback) {
        try {
            var snapshot = ctx.customBlockService.currentSnapshot();
            if (snapshot != null && !snapshot.definitionsById().isEmpty()) {
                return new TreeSet<>(snapshot.definitionsById().keySet()).first();
            }
        } catch (RuntimeException ignored) {
            // Fall through to the probe-local definition id.
        }
        return fallback;
    }

    private static void addConfirmedProbeCell(Live ctx, WorldCell cell, String placementId,
            String defId) {
        var confirmed = ConfirmedWorldInventory.ConfirmedCell.of(cell, placementId, 1L, defId, 1L);
        ctx.confirmedInventory.applyCommittedDelta(Set.of(confirmed), Set.of());
    }

    // ------------------------------------------------------------- P2-01

    static void p2_01Anchor(Live ctx, Checks checks) {
        final String draftId = "draft-b2-seed-create-1";
        Path blocksRoot = ctx.config.gatewayBlocksRoot().toAbsolutePath().normalize();
        List<DraftLifecycleService.DraftAssetRef> target = List.of();
        String deleteBoundary = "p2del:" + draftId + ":a1";
        String deleteFence = "p2-fence-draftdel-01";

        // PRE observations + fix target set (no inventory change at PRE).
        try {
            long preStored = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM draft_assets WHERE draft_id = ? AND status = 'STORED'"
                            + " AND put_phase = 'FINISHED'", draftId);
            long preOpenClosed = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM draft_assets WHERE draft_id = ?"
                            + " AND delete_phase IN ('OPEN', 'CLOSED')", draftId);
            target = ctx.database.inImmediateTransaction(conn ->
                    ctx.draftService.fixDraftAssetTargetSet(conn, draftId));
            List<String> shas = new ArrayList<>();
            for (var ref : target) {
                shas.add(ref.sha256());
            }
            checks.add("pre_target_set_fixed", target.size() == 2, ProbeSupport.obs(
                    "draftId", draftId, "assetCount", Long.valueOf(target.size()),
                    "sha256List", shas, "preStoredFinishedCount", Long.valueOf(preStored),
                    "preOpenClosedCount", Long.valueOf(preOpenClosed)));
        } catch (Throwable ex) {
            checks.failWithException("pre_target_set_fixed", "fixDraftAssetTargetSet", ex);
            return;
        }

        // DELETE PRE_BOUNDARY: mark submitted (inventory still STORED, count unchanged).
        try {
            List<DraftLifecycleService.DraftAssetRef> marked = ctx.database.inImmediateTransaction(
                    conn -> ctx.draftService.markTargetSetDeleteSubmitted(conn,
                            new DraftLifecycleService.MarkDeleteSubmittedCommand(
                                    draftId, deleteBoundary, deleteFence, 1L)));
            long submitted = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM draft_assets WHERE draft_id = ?"
                            + " AND status = 'STORED' AND delete_phase = 'SUBMITTED'", draftId);
            long released = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM draft_assets WHERE draft_id = ? AND status = 'RELEASED'",
                    draftId);
            String fenceState = ProbeSupport.qString(ctx,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?", deleteFence);
            checks.add("pre_delete_submitted_inventory_unchanged",
                    marked.size() == 2 && submitted == 2 && released == 0
                            && "ACTIVE".equals(fenceState),
                    ProbeSupport.obs("markedCount", Long.valueOf(marked.size()),
                            "submittedCount", Long.valueOf(submitted),
                            "releasedCount", Long.valueOf(released),
                            "fenceState", fenceState, "boundaryId", deleteBoundary));
            target = marked;
        } catch (Throwable ex) {
            checks.failWithException("pre_delete_submitted_inventory_unchanged",
                    "markTargetSetDeleteSubmitted", ex);
            return;
        }

        // Real directory deletion on the live gateway root.
        Path draftDir = blocksRoot.resolve("draft").resolve(draftId);
        try {
            checks.add("draft_directory_deleted", deleteDirectoryTree(draftDir, blocksRoot),
                    ProbeSupport.obs("draftDirName", draftDir.getFileName().toString(),
                            "existsAfterDelete", Boolean.valueOf(Files.exists(draftDir))));
        } catch (Throwable ex) {
            checks.failWithException("draft_directory_deleted", "directory deletion", ex);
            return;
        }

        // Disk probes must prove every targeted file absent, then one-diff proof.
        try {
            Map<String, GatewayDiskProbeState> probesBySha = new LinkedHashMap<>();
            boolean allAbsent = true;
            List<String> states = new ArrayList<>();
            for (var ref : target) {
                var evidence = GatewayDiskFileProbe.draftFile(blocksRoot, draftId, ref.sha256())
                        .observe();
                probesBySha.put(ref.sha256(), evidence.state());
                states.add(ref.sha256() + "=" + evidence.state());
                allAbsent &= evidence.state() == GatewayDiskProbeState.ABSENT_PROVED;
            }
            boolean directoryAbsent = !Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS);
            checks.add("disk_probes_absent_proved", allAbsent && directoryAbsent, ProbeSupport.obs(
                    "probes", states, "directoryAbsent", Boolean.valueOf(directoryAbsent)));
            if (!allAbsent || !directoryAbsent) {
                return;
            }
            final List<DraftLifecycleService.DraftAssetRef> submittedSet = target;
            DraftLifecycleService.ProofResult proof = ctx.database.inImmediateTransaction(conn ->
                    ctx.draftService.proveTargetSetDeleted(conn,
                            new DraftLifecycleService.ProveDeleteCommand(draftId, submittedSet,
                                    probesBySha, true, deleteFence, deleteBoundary)));
            long provedReleased = ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM draft_assets WHERE draft_id = ?"
                            + " AND delete_phase = 'PROVED' AND status = 'RELEASED'", draftId);
            String fenceState = ProbeSupport.qString(ctx,
                    "SELECT fence_state FROM operation_fences WHERE fence_id = ?", deleteFence);
            checks.add("target_set_proved_released_one_diff",
                    proof.proved() && proof.assetCount() == 2 && provedReleased == 2
                            && "COMMITTED_AWAITING_ANCHOR".equals(fenceState),
                    ProbeSupport.obs("proof", proof.proof(), "assetCount",
                            Long.valueOf(proof.assetCount()),
                            "provedReleasedCount", Long.valueOf(provedReleased),
                            "fenceState", fenceState));
        } catch (Throwable ex) {
            checks.failWithException("target_set_proved_released_one_diff",
                    "proveTargetSetDeleted", ex);
            return;
        }

        // Normal snapshot-issuing boundary after a confirmed-inventory change.
        long issuingSeq = -1L;
        Path issuingSnapshotPath = null;
        try {
            ctx.anchorPublisher.ensureInitialized();
            String defId = firstSnapshotDefId(ctx, "defp201");
            WorldCell probeCell = new WorldCell(ctx.world().uuid(), 60, 64, 60);
            addConfirmedProbeCell(ctx, probeCell, "pl-p2-01-snap", defId);
            Map<String, Object> before = ProbeSupport.walFacts(ctx);
            String boundary = "p2-01-snap:a1";
            EffectLaunchPermit permit = grantPermit(ctx, boundary, "LOCAL_COMMIT", "DRAFT_LIFECYCLE");
            var cp = buildAndInsertCheckpoint(ctx, boundary, 1L, "LOCAL_COMMIT", "COMMITTED",
                    "DRAFT_LIFECYCLE");
            long published = ctx.anchorPublisher.publishCheckpoint(cp, permit);
            issuingSeq = published;
            issuingSnapshotPath = ctx.walStore.snapshotPath(published);
            boolean snapshotExists = Files.isRegularFile(issuingSnapshotPath);
            String snapshotSha = snapshotExists ? ProbeSupport.sha256File(issuingSnapshotPath) : null;
            List<ExternalWalStore.WalEntry> entries = ctx.walStore.readWalEntriesStrict();
            var tail = entries.get(entries.size() - 1);
            boolean mirrorEquals = ctx.walStore.readMirrorEntry()
                    .map(mirror -> mirror.storedEquals(tail)).orElse(false);
            boolean selfOk = ctx.walStore.verifyExternalSelfConsistency().ok();
            long snapshotRecords = -1L;
            if (snapshotExists) {
                snapshotRecords = ExternalWalStore.parseSnapshotBytes(
                        Files.readAllBytes(issuingSnapshotPath)).records().size();
            }
            Map<String, Object> observed = ProbeSupport.obs(
                    "boundaryId", boundary, "publishedSeq", Long.valueOf(published),
                    "checkpointSeq", Long.valueOf(cp.anchorSeq()),
                    "inventoryBaseAnchorSeq", Long.valueOf(tail.inventoryBaseAnchorSeq()),
                    "snapshotExists", Boolean.valueOf(snapshotExists),
                    "snapshotShaMatchesWal", Boolean.valueOf(
                            snapshotSha != null && snapshotSha.equals(tail.inventorySnapshotManifestSha256())),
                    "snapshotRecordCount", Long.valueOf(snapshotRecords),
                    "mirrorEqualsTail", Boolean.valueOf(mirrorEquals),
                    "selfConsistencyOk", Boolean.valueOf(selfOk),
                    "permitRetired", Boolean.valueOf(permit.isRetired()),
                    "permitProvedSeq", Long.valueOf(permit.provedAnchorSeq()),
                    "pendingInventoryCount",
                    Long.valueOf(ctx.anchorPublisher.pendingInventoryCount()));
            for (Map.Entry<String, Object> entry : ProbeSupport.walFacts(ctx).entrySet()) {
                observed.put("after_" + entry.getKey(), entry.getValue());
            }
            observed.put("beforeWalLines", before.get("walLines"));
            checks.add("snapshot_issuing_boundary_published",
                    published == cp.anchorSeq() && tail.inventoryBaseAnchorSeq() == published
                            && snapshotExists && selfOk && mirrorEquals && permit.isRetired(),
                    observed);
        } catch (Throwable ex) {
            checks.failWithException("snapshot_issuing_boundary_published",
                    "issuing publish", ex);
            return;
        }

        // Delete the referenced snapshot, then attempt a non-issuing boundary (last, destructive).
        try {
            if (issuingSnapshotPath == null || issuingSeq < 1L) {
                checks.add("referenced_snapshot_deleted_nonissuing_halted", false,
                        ProbeSupport.obs("reason", "no issuing snapshot to delete"));
                return;
            }
            boolean deleted = Files.deleteIfExists(issuingSnapshotPath);
            Map<String, Object> beforeAttempt = ProbeSupport.walFacts(ctx);
            String boundary = "p2-01-nonsnap:a1";
            EffectLaunchPermit permit = null;
            CanonicalStateDigest.AnchorCheckpoint cp = null;
            Throwable failure = null;
            try {
                permit = grantPermit(ctx, boundary, "LOCAL_COMMIT", "DRAFT_LIFECYCLE");
                cp = buildAndInsertCheckpoint(ctx, boundary, 1L, "LOCAL_COMMIT", "COMMITTED",
                        "DRAFT_LIFECYCLE");
                ctx.anchorPublisher.publishCheckpoint(cp, permit);
            } catch (Throwable ex) {
                failure = ex;
            }
            Map<String, Object> afterAttempt = ProbeSupport.walFacts(ctx);
            long localCheckpointRows = cp == null ? -1L : ProbeSupport.qLong(ctx,
                    "SELECT COUNT(*) FROM integrity_checkpoints WHERE boundary_id = ?",
                    boundary);
            boolean walFactsValid = ProbeSupport.walFactsValid(beforeAttempt)
                    && ProbeSupport.walFactsValid(afterAttempt);
            boolean walUnchanged = walFactsValid
                    && Objects.equals(beforeAttempt.get("walLines"), afterAttempt.get("walLines"))
                    && Objects.equals(beforeAttempt.get("walSha256"), afterAttempt.get("walSha256"))
                    && Objects.equals(beforeAttempt.get("mirrorSha256"), afterAttempt.get("mirrorSha256"))
                    && Objects.equals(beforeAttempt.get("walLastSeq"), afterAttempt.get("walLastSeq"))
                    && Objects.equals(beforeAttempt.get("publisherLastSeq"),
                            afterAttempt.get("publisherLastSeq"))
                    && Objects.equals(beforeAttempt.get("snapshotSeqs"),
                            afterAttempt.get("snapshotSeqs"));
            checks.add("referenced_snapshot_deleted_nonissuing_halted",
                    deleted && failure != null && ctx.gate.isHalted()
                            && "HALTED_ANCHOR_SYNC_FAILED".equals(ctx.gate.haltReason().orElse(null))
                            && walUnchanged
                            && (permit == null || !permit.isRetired())
                            && !ctx.anchorPublisher.isExternallyCommitted(boundary),
                    ProbeSupport.obs(
                            "deletedSeq", Long.valueOf(issuingSeq),
                            "snapshotDeleted", Boolean.valueOf(deleted),
                            "attemptBoundaryId", boundary,
                            "attemptCheckpointSeq", cp == null ? null : Long.valueOf(cp.anchorSeq()),
                            "localCheckpointRowsForAttempt", Long.valueOf(localCheckpointRows),
                            "publishException", failure == null ? null : ProbeSupport.err(failure),
                            "gateState", ctx.gate.state(),
                            "haltReason", ctx.gate.haltReason().orElse(null),
                            "walUnchanged", Boolean.valueOf(walUnchanged),
                            "permitRetired", permit == null ? null : Boolean.valueOf(permit.isRetired()),
                            "permitState", permit == null ? null : permit.state(),
                            "externallyCommitted", Boolean.valueOf(
                                    ctx.anchorPublisher.isExternallyCommitted(boundary)),
                            "beforeWalLines", beforeAttempt.get("walLines"),
                            "afterWalLines", afterAttempt.get("walLines"),
                            "beforeWalSha256", beforeAttempt.get("walSha256"),
                            "afterWalSha256", afterAttempt.get("walSha256"),
                            "beforeMirrorSha256", beforeAttempt.get("mirrorSha256"),
                            "afterMirrorSha256", afterAttempt.get("mirrorSha256")));
        } catch (Throwable ex) {
            checks.failWithException("referenced_snapshot_deleted_nonissuing_halted",
                    "non-issuing attempt", ex);
        }
    }

    private static boolean deleteDirectoryTree(Path draftDir, Path blocksRoot) throws IOException {
        Path expectedParent = blocksRoot.resolve("draft").normalize();
        Path parent = draftDir.normalize().getParent();
        if (parent == null || !parent.equals(expectedParent)) {
            throw new IOException("draft directory parent mismatch: " + draftDir);
        }
        if (!Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        try (Stream<Path> walk = Files.walk(draftDir)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
        return !Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS);
    }

    // ------------------------------------------------------------ P2-01B

    static void p2_01bAnchorOrphan(Live ctx, Checks checks) {
        ExternalWalStore walStore = ctx.walStore;
        Method setHook;
        try {
            setHook = ExternalWalStore.class.getDeclaredMethod("setFailureHookForTest",
                    ExternalWalStore.IoFailureHook.class);
            setHook.setAccessible(true);
        } catch (Throwable ex) {
            checks.failWithException("orphan_snapshot_preserved_wal_unchanged",
                    "reflective setFailureHookForTest lookup", ex);
            return;
        }
        InvocationHandler handler = (proxy, method, args) -> {
            if ("on".equals(method.getName()) && args != null && args.length == 1
                    && args[0] != null && "AFTER_SNAPSHOT_BEFORE_WAL".equals(args[0].toString())) {
                throw new IOException("p2 probe simulated crash after snapshot durability");
            }
            return null;
        };
        ExternalWalStore.IoFailureHook hook = (ExternalWalStore.IoFailureHook) Proxy.newProxyInstance(
                ExternalWalStore.IoFailureHook.class.getClassLoader(),
                new Class<?>[] {ExternalWalStore.IoFailureHook.class}, handler);
        Map<String, Object> before = ProbeSupport.walFacts(ctx);
        boolean hookSet = false;
        try {
            setHook.invoke(walStore, hook);
            hookSet = true;
            ctx.anchorPublisher.ensureInitialized();
            String defId = firstSnapshotDefId(ctx, "defp201b");
            addConfirmedProbeCell(ctx, new WorldCell(ctx.world().uuid(), 61, 64, 61),
                    "pl-p2-01b-snap", defId);
            String boundary = "p2-01b-orphan:a1";
            EffectLaunchPermit permit = grantPermit(ctx, boundary, "LOCAL_COMMIT", "DRAFT_LIFECYCLE");
            var cp = buildAndInsertCheckpoint(ctx, boundary, 1L, "LOCAL_COMMIT", "COMMITTED",
                    "DRAFT_LIFECYCLE");
            Throwable failure = null;
            try {
                ctx.anchorPublisher.publishCheckpoint(cp, permit);
            } catch (Throwable ex) {
                failure = ex;
            }
            Path orphan = walStore.snapshotPath(cp.anchorSeq());
            boolean orphanExists = Files.isRegularFile(orphan, LinkOption.NOFOLLOW_LINKS);
            long orphanRecords = -1L;
            String orphanSha = null;
            if (orphanExists) {
                byte[] bytes = Files.readAllBytes(orphan);
                orphanSha = Sha256.hex(Sha256.digest(bytes));
                orphanRecords = ExternalWalStore.parseSnapshotBytes(bytes).records().size();
            }
            Map<String, Object> after = ProbeSupport.walFacts(ctx);
            List<Long> unreferenced = walStore.findUnreferencedSnapshotSeqs();
            var verification = walStore.verifyExternalSelfConsistency();
            boolean walUnchanged = ProbeSupport.walFactsValid(before)
                    && ProbeSupport.walFactsValid(after)
                    && Objects.equals(before.get("walLines"), after.get("walLines"))
                    && Objects.equals(before.get("walSha256"), after.get("walSha256"))
                    && Objects.equals(before.get("mirrorSha256"), after.get("mirrorSha256"))
                    && Objects.equals(before.get("walLastSeq"), after.get("walLastSeq"))
                    && Objects.equals(before.get("publisherLastSeq"), after.get("publisherLastSeq"));
            checks.add("orphan_snapshot_preserved_wal_unchanged",
                    hookSet && failure != null && orphanExists && walUnchanged
                            && ctx.gate.isHalted()
                            && "HALTED_ANCHOR_SYNC_FAILED".equals(ctx.gate.haltReason().orElse(null))
                            && !permit.isRetired()
                            && unreferenced.contains(Long.valueOf(cp.anchorSeq())),
                    ProbeSupport.obs(
                            "boundaryId", boundary,
                            "expectedSeq", Long.valueOf(cp.anchorSeq()),
                            "orphanSnapshotExists", Boolean.valueOf(orphanExists),
                            "orphanSnapshotSha256", orphanSha,
                            "orphanRecordCount", Long.valueOf(orphanRecords),
                            "unreferencedSnapshotSeqs", unreferenced,
                            "publishException", failure == null ? null : ProbeSupport.err(failure),
                            "gateState", ctx.gate.state(),
                            "haltReason", ctx.gate.haltReason().orElse(null),
                            "walUnchanged", Boolean.valueOf(walUnchanged),
                            "beforeWalLines", before.get("walLines"),
                            "afterWalLines", after.get("walLines"),
                            "beforeWalSha256", before.get("walSha256"),
                            "afterWalSha256", after.get("walSha256"),
                            "beforeMirrorSha256", before.get("mirrorSha256"),
                            "afterMirrorSha256", after.get("mirrorSha256"),
                            "beforePublisherLastSeq", before.get("publisherLastSeq"),
                            "afterPublisherLastSeq", after.get("publisherLastSeq"),
                            "permitRetired", Boolean.valueOf(permit.isRetired()),
                            "permitState", permit.state(),
                            "selfConsistencyOk", Boolean.valueOf(verification.ok()),
                            "selfConsistencyProblems", verification.problems()));
        } catch (Throwable ex) {
            checks.failWithException("orphan_snapshot_preserved_wal_unchanged",
                    "orphan publish attempt", ex);
        } finally {
            try {
                setHook.invoke(walStore, new Object[] {null});
            } catch (Throwable ignored) {
                // Hook clearing is best-effort after the halt; the case is over.
            }
        }
    }

    // -------------------------------------------------------------- P2-02

    static void p2_02BaseGuard(Live ctx, Checks checks) {
        Path blocksRoot = ctx.config.gatewayBlocksRoot().toAbsolutePath().normalize();
        Path worldDir = blocksRoot.resolve("world");
        byte[] goodPng = ProbeSupport.pngBytes(96, 16);
        String goodSha = ProbeSupport.sha256Bytes(goodPng);
        Path goodFile = worldDir.resolve(goodSha + ".png");
        String absentSha = absentFixtureSha(worldDir);

        // ABSENT_PROVED for a never-created file under the existing root.
        try {
            var evidence = GatewayDiskFileProbe.world(blocksRoot, absentSha).observe();
            checks.add("gateway_absent_proved",
                    evidence.state() == GatewayDiskProbeState.ABSENT_PROVED,
                    ProbeSupport.obs("sha256", absentSha, "state", evidence.state(),
                            "relPath", evidence.relPath()));
        } catch (Throwable ex) {
            checks.failWithException("gateway_absent_proved", "absent probe", ex);
        }

        // PRESENT_VERIFIED after writing the real PNG fixture.
        try {
            Files.createDirectories(worldDir);
            Files.write(goodFile, goodPng);
            var evidence = GatewayDiskFileProbe.world(blocksRoot, goodSha).observe();
            checks.add("gateway_present_verified",
                    evidence.state() == GatewayDiskProbeState.PRESENT_VERIFIED
                            && goodSha.equals(evidence.diskSha256())
                            && evidence.pngWidth() == 96 && evidence.pngHeight() == 16,
                    ProbeSupport.obs("sha256", goodSha, "state", evidence.state(),
                            "diskSha256", evidence.diskSha256(),
                            "diskBytes", Long.valueOf(evidence.diskBytes()),
                            "pngWidth", Long.valueOf(evidence.pngWidth()),
                            "pngHeight", Long.valueOf(evidence.pngHeight())));
        } catch (Throwable ex) {
            checks.failWithException("gateway_present_verified", "present probe", ex);
            return;
        }

        // Content change -> PRESENT_CORRUPT_OR_MISMATCH, then restore correct bytes.
        try {
            Files.write(goodFile, ProbeSupport.pngBytes(10, 10));
            var corrupt = GatewayDiskFileProbe.world(blocksRoot, goodSha).observe();
            checks.add("gateway_content_change_corrupt",
                    corrupt.state() == GatewayDiskProbeState.PRESENT_CORRUPT_OR_MISMATCH,
                    ProbeSupport.obs("sha256", goodSha, "state", corrupt.state(),
                            "diskSha256", corrupt.diskSha256(),
                            "diskBytes", Long.valueOf(corrupt.diskBytes())));
            Files.write(goodFile, goodPng);
            var restored = GatewayDiskFileProbe.world(blocksRoot, goodSha).observe();
            checks.add("gateway_fixture_restored_verified",
                    restored.state() == GatewayDiskProbeState.PRESENT_VERIFIED,
                    ProbeSupport.obs("state", restored.state(), "diskSha256",
                            restored.diskSha256()));
        } catch (Throwable ex) {
            checks.failWithException("gateway_content_change_corrupt", "corrupt probe", ex);
        }

        // Move blocks-root aside (last) and attempt a live publish (class-0 halt).
        Map<String, Object> before = ProbeSupport.walFacts(ctx);
        Path movedRoot = blocksRoot.resolveSibling(
                blocksRoot.getFileName().toString() + ".p2moved-" + System.currentTimeMillis());
        boolean moved = false;
        Throwable failure = null;
        String failureStage = null;
        EffectLaunchPermit permit = null;
        CanonicalStateDigest.AnchorCheckpoint cp = null;
        try {
            Files.move(blocksRoot, movedRoot);
            moved = true;
            var unreadable = GatewayDiskFileProbe.world(blocksRoot, goodSha).observe();
            checks.add("gateway_root_missing_unreadable_unknown",
                    unreadable.state() == GatewayDiskProbeState.UNREADABLE_UNKNOWN,
                    ProbeSupport.obs("state", unreadable.state(), "sha256", goodSha,
                            "rootExistsDuringAttempt",
                            Boolean.valueOf(Files.exists(blocksRoot))));
            String boundary = "p2-02-baseguard:a1";
            try {
                permit = grantPermit(ctx, boundary, "LOCAL_COMMIT", "DRAFT_LIFECYCLE");
            } catch (Throwable ex) {
                failure = ex;
                failureStage = "grantPublishPermit";
            }
            if (failure == null) {
                try {
                    cp = buildAndInsertCheckpoint(ctx, boundary, 1L, "LOCAL_COMMIT", "COMMITTED",
                            "DRAFT_LIFECYCLE");
                } catch (Throwable ex) {
                    failure = ex;
                    failureStage = "nextCheckpoint/insertCheckpoint";
                }
            }
            if (failure == null && cp != null && permit != null) {
                try {
                    ctx.anchorPublisher.publishCheckpoint(cp, permit);
                } catch (Throwable ex) {
                    failure = ex;
                    failureStage = "publishCheckpoint";
                }
            }
            Map<String, Object> after = ProbeSupport.walFacts(ctx);
            boolean walUnchanged = ProbeSupport.walFactsValid(before)
                    && ProbeSupport.walFactsValid(after)
                    && Objects.equals(before.get("walLines"), after.get("walLines"))
                    && Objects.equals(before.get("walSha256"), after.get("walSha256"))
                    && Objects.equals(before.get("mirrorSha256"), after.get("mirrorSha256"))
                    && Objects.equals(before.get("walLastSeq"), after.get("walLastSeq"))
                    && Objects.equals(before.get("publisherLastSeq"), after.get("publisherLastSeq"))
                    && Objects.equals(before.get("snapshotSeqs"), after.get("snapshotSeqs"));
            String haltReason = ctx.gate.haltReason().orElse(null);
            checks.add("unreadable_root_publish_class0_halt_zero_append",
                    moved && failure != null && ctx.gate.isHalted() && walUnchanged
                            && haltReason != null
                            && (haltReason.contains("UNREADABLE") || haltReason.contains("INVENTORY_CAPTURE"))
                            && (permit == null || !permit.isRetired()),
                    ProbeSupport.obs(
                            "boundaryId", boundary,
                            "failureStage", failureStage,
                            "failure", failure == null ? null : ProbeSupport.err(failure),
                            "checkpointSeq", cp == null ? null : Long.valueOf(cp.anchorSeq()),
                            "gateState", ctx.gate.state(),
                            "haltReason", haltReason,
                            "walUnchanged", Boolean.valueOf(walUnchanged),
                            "beforeWalLines", before.get("walLines"),
                            "afterWalLines", after.get("walLines"),
                            "beforeWalSha256", before.get("walSha256"),
                            "afterWalSha256", after.get("walSha256"),
                            "beforeMirrorSha256", before.get("mirrorSha256"),
                            "afterMirrorSha256", after.get("mirrorSha256"),
                            "beforeSnapshotSeqs", before.get("snapshotSeqs"),
                            "afterSnapshotSeqs", after.get("snapshotSeqs"),
                            "permitRetired", permit == null ? null : Boolean.valueOf(permit.isRetired())));
        } catch (Throwable ex) {
            checks.failWithException("unreadable_root_publish_class0_halt_zero_append",
                    "root-move publish attempt", ex);
        } finally {
            boolean restored = false;
            String restoreError = null;
            try {
                if (moved && Files.isDirectory(movedRoot, LinkOption.NOFOLLOW_LINKS)
                        && !Files.exists(blocksRoot)) {
                    Files.move(movedRoot, blocksRoot);
                    restored = Files.isDirectory(blocksRoot, LinkOption.NOFOLLOW_LINKS);
                }
            } catch (Throwable ex) {
                restoreError = ProbeSupport.err(ex);
            }
            checks.add("blocks_root_restored_after_attempt", restored, ProbeSupport.obs(
                    "movedRootName", movedRoot.getFileName().toString(),
                    "restored", Boolean.valueOf(restored),
                    "restoreError", restoreError,
                    "rootExistsAfterRestore",
                    Boolean.valueOf(Files.exists(blocksRoot))));
        }
    }

    private static String absentFixtureSha(Path worldDir) {
        int[][] dims = {{32, 16}, {64, 16}, {16, 16}};
        for (int[] dim : dims) {
            String sha = ProbeSupport.sha256Bytes(ProbeSupport.pngBytes(dim[0], dim[1]));
            if (!Files.exists(worldDir.resolve(sha + ".png"))) {
                return sha;
            }
        }
        return ProbeSupport.sha256Bytes(ProbeSupport.pngBytes(48, 8));
    }
}
