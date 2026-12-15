package dev.fugu.blocks.anchor;

import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.model.BoundaryPhase;
import java.io.IOException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * Anchor publish serialization gate (B-233b design 2.2.1/2.2.2): evidence is
 * captured lock-out by {@link ExternalEvidenceReader}; inside this gate only
 * an I/O-free generation CAS runs (base anchor seq, restore gen, target gen,
 * unresolved-set equality), then the permit is linearised through
 * {@link RuntimeExecutionGate}, then {@link ExternalWalStore} durably writes
 * snapshot -&gt; WAL -&gt; mirror with separate-handle read-backs. Independent
 * confirmation ({@code ANCHOR_COMMIT_PROVED}) and retirement happen only
 * after all three durability steps completed; any failure halts the runtime
 * gate and retires/releases nothing.
 *
 * <p>Base movement between capture and CAS: when the target itself and the
 * restore generation are unchanged, evidence is re-captured outside the gate
 * against the new base at most twice; a third movement triggers
 * {@code triggerHalt} immediately. Unreadable evidence is a class-0 head
 * stop: halt, publish nothing, reuse no previous value.
 */
public final class AnchorPublishGate {

    public static final int MAX_RECAPTURES = 2;

    public enum PublishStatus {
        ANCHOR_COMMIT_PROVED,
        REJECTED_TARGET_GENERATION_MISMATCH,
        REJECTED_UNRESOLVED_MISMATCH,
        REJECTED_NOT_LINEARIZED,
        REJECTED_RESTORE_GEN_CHANGED,
        REJECTED_NOOP_PROOF_INVALID,
        HALTED_UNREADABLE_EVIDENCE,
        HALTED_BASE_MOVED_EXCEEDED,
        HALTED_RESTORE_GEN_CHANGED,
        HALTED_PUBLISH_FAILED
    }

    public record PublishResult(
            PublishStatus status, long anchorSeq, int recapturesUsed, String detail) {}

    /**
     * One publish command. Suppliers/factories are pure (digest/checkpoint
     * computation over captured evidence) and must not perform external I/O;
     * all real external reading happened lock-out in the reader.
     */
    public record PublishCommand(
            ExternalEvidenceReader reader,
            ExternalEvidenceReader.EvidenceRequest initialRequest,
            EffectLaunchPermit permit,
            RuntimeExecutionGate.LinearizePurpose purpose,
            long expectedTargetObservedGen,
            Set<String> expectedUnresolvedIds,
            Function<ExternalEvidenceReader.CapturedEvidence,
                    CanonicalStateDigest.AnchorCheckpoint> checkpointFactory,
            long inventoryBaseAnchorSeq,
            String inventorySnapshotManifestSha256,
            Function<ExternalEvidenceReader.CapturedEvidence, String> deltaFactory,
            Function<ExternalEvidenceReader.CapturedEvidence,
                    ExternalWalStore.InventorySnapshot> snapshotFactory,
            String restoreManifestJson,
            RuntimeExecutionGate.PermitOutcome retireOutcome,
            NoOpClosureProof noopProof) {

        public PublishCommand {
            Objects.requireNonNull(reader, "reader");
            Objects.requireNonNull(initialRequest, "initialRequest");
            Objects.requireNonNull(permit, "permit");
            Objects.requireNonNull(purpose, "purpose");
            Objects.requireNonNull(checkpointFactory, "checkpointFactory");
            Objects.requireNonNull(deltaFactory, "deltaFactory");
            if (expectedTargetObservedGen < 0) {
                throw new IllegalArgumentException("expectedTargetObservedGen must be >= 0");
            }
            expectedUnresolvedIds = expectedUnresolvedIds == null
                    ? Set.of() : Set.copyOf(expectedUnresolvedIds);
            if (retireOutcome == null) {
                retireOutcome = RuntimeExecutionGate.PermitOutcome.COMMITTED;
            }
            if (retireOutcome != RuntimeExecutionGate.PermitOutcome.COMMITTED
                    && retireOutcome != RuntimeExecutionGate.PermitOutcome.NO_OP) {
                throw new IllegalArgumentException(
                        "publish gate retires only COMMITTED or NO_OP outcomes");
            }
        }

        public static Builder builder(
                ExternalEvidenceReader reader,
                ExternalEvidenceReader.EvidenceRequest initialRequest,
                EffectLaunchPermit permit) {
            return new Builder(reader, initialRequest, permit);
        }

        public static final class Builder {
            private final ExternalEvidenceReader reader;
            private final ExternalEvidenceReader.EvidenceRequest initialRequest;
            private final EffectLaunchPermit permit;
            private RuntimeExecutionGate.LinearizePurpose purpose =
                    RuntimeExecutionGate.LinearizePurpose.SAME_BOUNDARY_TERMINAL;
            private long expectedTargetObservedGen;
            private Set<String> expectedUnresolvedIds = Set.of();
            private Function<ExternalEvidenceReader.CapturedEvidence,
                    CanonicalStateDigest.AnchorCheckpoint> checkpointFactory;
            private long inventoryBaseAnchorSeq = -1L;
            private String inventorySnapshotManifestSha256;
            private Function<ExternalEvidenceReader.CapturedEvidence, String> deltaFactory =
                    evidence -> "";
            private Function<ExternalEvidenceReader.CapturedEvidence,
                    ExternalWalStore.InventorySnapshot> snapshotFactory;
            private String restoreManifestJson;
            private RuntimeExecutionGate.PermitOutcome retireOutcome =
                    RuntimeExecutionGate.PermitOutcome.COMMITTED;
            private NoOpClosureProof noopProof;

            private Builder(
                    ExternalEvidenceReader reader,
                    ExternalEvidenceReader.EvidenceRequest initialRequest,
                    EffectLaunchPermit permit) {
                this.reader = reader;
                this.initialRequest = initialRequest;
                this.permit = permit;
            }

            public Builder purpose(RuntimeExecutionGate.LinearizePurpose purpose) {
                this.purpose = purpose;
                return this;
            }

            public Builder expectedTargetObservedGen(long gen) {
                this.expectedTargetObservedGen = gen;
                return this;
            }

            public Builder expectedUnresolvedIds(Set<String> ids) {
                this.expectedUnresolvedIds = ids;
                return this;
            }

            public Builder checkpointFactory(
                    Function<ExternalEvidenceReader.CapturedEvidence,
                            CanonicalStateDigest.AnchorCheckpoint> factory) {
                this.checkpointFactory = factory;
                return this;
            }

            public Builder inventoryBaseAnchorSeq(long base) {
                this.inventoryBaseAnchorSeq = base;
                return this;
            }

            public Builder inventorySnapshotManifestSha256(String sha) {
                this.inventorySnapshotManifestSha256 = sha;
                return this;
            }

            public Builder deltaFactory(
                    Function<ExternalEvidenceReader.CapturedEvidence, String> factory) {
                this.deltaFactory = factory;
                return this;
            }

            public Builder snapshotFactory(
                    Function<ExternalEvidenceReader.CapturedEvidence,
                            ExternalWalStore.InventorySnapshot> factory) {
                this.snapshotFactory = factory;
                return this;
            }

            public Builder restoreManifestJson(String json) {
                this.restoreManifestJson = json;
                return this;
            }

            public Builder retireOutcome(RuntimeExecutionGate.PermitOutcome outcome) {
                this.retireOutcome = outcome;
                return this;
            }

            public Builder noopProof(NoOpClosureProof proof) {
                this.noopProof = proof;
                return this;
            }

            public PublishCommand build() {
                if (inventoryBaseAnchorSeq < 1) {
                    throw new IllegalStateException("inventoryBaseAnchorSeq is required");
                }
                return new PublishCommand(
                        reader, initialRequest, permit, purpose, expectedTargetObservedGen,
                        expectedUnresolvedIds, checkpointFactory, inventoryBaseAnchorSeq,
                        inventorySnapshotManifestSha256, deltaFactory, snapshotFactory,
                        restoreManifestJson, retireOutcome, noopProof);
            }
        }
    }

    private final ExternalWalStore store;
    private final RuntimeExecutionGate runtimeGate;
    private final ReentrantLock publishLock = new ReentrantLock();

    public AnchorPublishGate(ExternalWalStore store, RuntimeExecutionGate runtimeGate) {
        this.store = Objects.requireNonNull(store, "store");
        this.runtimeGate = Objects.requireNonNull(runtimeGate, "runtimeGate");
    }

    /** Current verified base (max WAL seq) from the store tail cache: O(1), no I/O on the CAS path. */
    public long lastVerifiedAnchorSeq() throws IOException {
        return store.lastSeq();
    }

    /** Current restore generation (number of RESTORE_SEAL rows so far), cached tail. */
    public long currentRestoreGen() throws IOException {
        return store.currentRestoreGen();
    }

    /** I/O-free CAS predicate over already-captured evidence (inside the gate). */
    public boolean baseUnchanged(ExternalEvidenceReader.CapturedEvidence captured)
            throws IOException {
        Objects.requireNonNull(captured, "captured");
        return captured.capturedBaseAnchorSeq() == lastVerifiedAnchorSeq()
                && captured.capturedRestoreGen() == currentRestoreGen();
    }

    /**
     * Publishes one boundary row. Evidence capture and any re-capture run
     * lock-out (no publish lock, no runtime short lock); the generation CAS
     * inside the publish lock performs no external I/O; durable writes run
     * serialized on this gate after linearisation.
     */
    public PublishResult publishWithEvidence(PublishCommand command) {
        Objects.requireNonNull(command, "command");
        int recaptures = 0;
        ExternalEvidenceReader.EvidenceRequest request = command.initialRequest();
        while (true) {
            ExternalEvidenceReader.CapturedEvidence captured;
            try {
                captured = command.reader().capture(request);
            } catch (RuntimeException ex) {
                runtimeGate.triggerHalt("HALTED_EVIDENCE_CAPTURE_FAILED");
                return new PublishResult(PublishStatus.HALTED_UNREADABLE_EVIDENCE, -1L, recaptures,
                        "evidence capture failed: " + ex.getMessage());
            }
            if (captured == null || captured.hasUnreadableArea()) {
                runtimeGate.triggerHalt("HALTED_UNREADABLE_UNKNOWN_EVIDENCE");
                return new PublishResult(PublishStatus.HALTED_UNREADABLE_EVIDENCE, -1L, recaptures,
                        "class-0 head stop: an independent area is unreadable");
            }

            publishLock.lock();
            try {
                long currentBase;
                long currentRestoreGen;
                try {
                    currentBase = lastVerifiedAnchorSeq();
                    currentRestoreGen = currentRestoreGen();
                } catch (IOException ex) {
                    runtimeGate.triggerHalt("HALTED_ANCHOR_TAIL_UNREADABLE");
                    return new PublishResult(PublishStatus.HALTED_PUBLISH_FAILED, -1L, recaptures,
                            "anchor tail unreadable: " + ex.getMessage());
                }
                // restoreGen movement is never re-captured (P1-3): evidence taken
                // under a previous restore generation describes a superseded
                // world generation. PRE_BOUNDARY/LOCAL_COMMIT boundaries are
                // refused before they start; COMMITTED_BOUNDARY (and any other
                // already-started) promotion is rejected AND halted.
                if (captured.capturedRestoreGen() != currentRestoreGen) {
                    String peekPhase;
                    try {
                        var peek = command.checkpointFactory().apply(captured);
                        peekPhase = peek == null ? null : peek.boundaryPhase();
                    } catch (RuntimeException ex) {
                        runtimeGate.triggerHalt("HALTED_PUBLISH_FACTORY_FAILED");
                        return new PublishResult(PublishStatus.HALTED_PUBLISH_FAILED, -1L, recaptures,
                                "checkpoint factory failed during restoreGen classification: "
                                        + ex.getMessage());
                    }
                    if ("PRE_BOUNDARY".equals(peekPhase) || "LOCAL_COMMIT".equals(peekPhase)) {
                        return new PublishResult(PublishStatus.REJECTED_RESTORE_GEN_CHANGED, -1L,
                                recaptures, "restoreGen changed since capture (" + captured.capturedRestoreGen()
                                        + " -> " + currentRestoreGen + "); boundary start refused, phase="
                                        + peekPhase);
                    }
                    runtimeGate.triggerHalt("HALTED_RESTORE_GEN_CHANGED");
                    return new PublishResult(PublishStatus.HALTED_RESTORE_GEN_CHANGED, -1L, recaptures,
                            "restoreGen changed since capture (" + captured.capturedRestoreGen()
                                    + " -> " + currentRestoreGen + "); promotion rejected and halted, phase="
                                    + peekPhase);
                }
                boolean baseMoved = captured.capturedBaseAnchorSeq() != currentBase;
                if (baseMoved) {
                    if (recaptures >= MAX_RECAPTURES) {
                        runtimeGate.triggerHalt("HALTED_BASE_MOVEMENT_EXCEEDED");
                        return new PublishResult(PublishStatus.HALTED_BASE_MOVED_EXCEEDED, -1L,
                                recaptures, "base anchor moved more than "
                                        + MAX_RECAPTURES + " times; halting instead of reusing stale evidence");
                    }
                    recaptures++;
                    request = new ExternalEvidenceReader.EvidenceRequest(
                            command.initialRequest().targetId(),
                            currentBase,
                            currentRestoreGen,
                            command.expectedTargetObservedGen());
                    continue;
                }
                if (captured.targetObservedGen() != command.expectedTargetObservedGen()) {
                    return new PublishResult(PublishStatus.REJECTED_TARGET_GENERATION_MISMATCH,
                            -1L, recaptures, "target observed gen " + captured.targetObservedGen()
                                    + " != expected " + command.expectedTargetObservedGen());
                }
                if (!captured.unresolvedIds().equals(command.expectedUnresolvedIds())) {
                    return new PublishResult(PublishStatus.REJECTED_UNRESOLVED_MISMATCH,
                            -1L, recaptures, "unresolved set mismatch: captured="
                                    + captured.unresolvedIds() + " expected="
                                    + command.expectedUnresolvedIds());
                }

                var outcome = command.retireOutcome();
                // NO_OP proof completeness is verified BEFORE any durable write
                // (P2-8): a missing/incomplete/misbound proof rejects here, so a
                // WAL row is never published for a no-op that cannot retire.
                if (outcome == RuntimeExecutionGate.PermitOutcome.NO_OP) {
                    var proof = command.noopProof();
                    if (proof == null || !proof.matchesPermit(command.permit())
                            || !proof.isCompleteNoOpProof()
                            || proof.externalAnchorSeq() != currentBase + 1) {
                        return new PublishResult(PublishStatus.REJECTED_NOOP_PROOF_INVALID, -1L,
                                recaptures, "no-op closure proof missing/incomplete/misbound before publish: "
                                        + (proof == null ? "null proof"
                                                : "matchesPermit=" + proof.matchesPermit(command.permit())
                                                        + ",complete=" + proof.isCompleteNoOpProof()
                                                        + ",proofSeq=" + proof.externalAnchorSeq()
                                                        + ",expectedSeq=" + (currentBase + 1)));
                    }
                }
                if (outcome == RuntimeExecutionGate.PermitOutcome.NO_OP) {
                    var check = runtimeGate.linearizeLocalCommitOrEffect(
                            command.permit(), command.permit().boundHaltEpoch(),
                            RuntimeExecutionGate.LinearizePurpose.SAME_BOUNDARY_NOOP_CLOSE);
                    if (check != RuntimeExecutionGate.LinearizeResult.PERMITTED_NO_OP_CLOSE) {
                        return new PublishResult(PublishStatus.REJECTED_NOT_LINEARIZED,
                                -1L, recaptures, "no-op close not permitted: " + check);
                    }
                } else {
                    var check = runtimeGate.linearizeLocalCommitOrEffect(
                            command.permit(), command.permit().boundHaltEpoch(), command.purpose());
                    if (check != RuntimeExecutionGate.LinearizeResult.LINEARIZED) {
                        return new PublishResult(PublishStatus.REJECTED_NOT_LINEARIZED,
                                -1L, recaptures, "linearisation rejected: " + check);
                    }
                }

                CanonicalStateDigest.AnchorCheckpoint checkpoint;
                String delta;
                ExternalWalStore.InventorySnapshot snapshot = null;
                try {
                    checkpoint = command.checkpointFactory().apply(captured);
                    delta = command.deltaFactory().apply(captured);
                    if (command.snapshotFactory() != null) {
                        snapshot = command.snapshotFactory().apply(captured);
                    }
                } catch (RuntimeException ex) {
                    runtimeGate.triggerHalt("HALTED_PUBLISH_FACTORY_FAILED");
                    return new PublishResult(PublishStatus.HALTED_PUBLISH_FAILED, -1L, recaptures,
                            "publish factory failed: " + ex.getMessage());
                }
                if (checkpoint == null) {
                    runtimeGate.triggerHalt("HALTED_PUBLISH_FACTORY_FAILED");
                    return new PublishResult(PublishStatus.HALTED_PUBLISH_FAILED, -1L, recaptures,
                            "checkpoint factory returned null");
                }
                if (checkpoint.anchorSeq() != currentBase + 1) {
                    runtimeGate.triggerHalt("HALTED_PUBLISH_SEQ_MISMATCH");
                    return new PublishResult(PublishStatus.HALTED_PUBLISH_FAILED, -1L, recaptures,
                            "checkpoint seq " + checkpoint.anchorSeq()
                                    + " != lastVerified+1 " + (currentBase + 1));
                }
                if (outcome == RuntimeExecutionGate.PermitOutcome.NO_OP
                        && !command.noopProof().matchesCheckpoint(checkpoint)) {
                    return new PublishResult(PublishStatus.REJECTED_NOOP_PROOF_INVALID, -1L,
                            recaptures, "no-op proof not bound to checkpoint boundary/seq: boundaryId="
                                    + checkpoint.boundaryId() + " seq=" + checkpoint.anchorSeq());
                }
                long rowRestoreGen = isRestoreSeal(checkpoint)
                        ? currentRestoreGen + 1
                        : currentRestoreGen;
                var envelope = new ExternalWalStore.PublishEnvelope(
                        checkpoint,
                        command.inventoryBaseAnchorSeq(),
                        snapshot == null ? command.inventorySnapshotManifestSha256() : null,
                        rowRestoreGen,
                        delta == null ? "" : delta,
                        snapshot,
                        command.restoreManifestJson());
                ExternalWalStore.PublishReceipt receipt;
                try {
                    receipt = store.publish(envelope);
                } catch (IOException | RuntimeException ex) {
                    runtimeGate.triggerHalt("HALTED_ANCHOR_SYNC_FAILED");
                    return new PublishResult(PublishStatus.HALTED_PUBLISH_FAILED, -1L, recaptures,
                            "durable anchor publish failed: " + ex.getMessage());
                }

                // All three durability steps + read-backs completed inside
                // store.publish; only now may confirmation/retirement happen.
                if (outcome == RuntimeExecutionGate.PermitOutcome.NO_OP) {
                    var retire = runtimeGate.retire(
                            command.permit(),
                            RuntimeExecutionGate.PermitOutcome.NO_OP,
                            receipt.anchorSeq(),
                            command.noopProof());
                    if (retire != RuntimeExecutionGate.RetireResult.RETIRED) {
                        runtimeGate.triggerHalt("HALTED_NOOP_RETIRE_FAILED");
                        return new PublishResult(PublishStatus.HALTED_PUBLISH_FAILED,
                                receipt.anchorSeq(), recaptures,
                                "anchor durable but NO_OP retirement rejected: " + retire);
                    }
                } else {
                    if (!runtimeGate.markAnchorCommitProved(command.permit(), receipt.anchorSeq())) {
                        runtimeGate.triggerHalt("HALTED_ANCHOR_CONFIRM_FAILED");
                        return new PublishResult(PublishStatus.HALTED_PUBLISH_FAILED,
                                receipt.anchorSeq(), recaptures,
                                "anchor durable but confirmation marking failed");
                    }
                    var retire = runtimeGate.retireCommitted(command.permit());
                    if (retire != RuntimeExecutionGate.RetireResult.RETIRED) {
                        runtimeGate.triggerHalt("HALTED_RETIRE_FAILED");
                        return new PublishResult(PublishStatus.HALTED_PUBLISH_FAILED,
                                receipt.anchorSeq(), recaptures,
                                "anchor durable but COMMITTED retirement rejected: " + retire);
                    }
                }
                return new PublishResult(PublishStatus.ANCHOR_COMMIT_PROVED,
                        receipt.anchorSeq(), recaptures, "ok");
            } finally {
                publishLock.unlock();
            }
        }
    }

    private static boolean isRestoreSeal(CanonicalStateDigest.AnchorCheckpoint checkpoint) {
        try {
            return BoundaryPhase.fromWireName(checkpoint.boundaryPhase())
                    == BoundaryPhase.RESTORE_SEAL;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** Convenience overload without re-capture plumbing for pre-minted permits. */
    public Optional<PublishResult> publishIfBaseCurrent(
            ExternalEvidenceReader.CapturedEvidence captured, PublishCommand command) {
        Objects.requireNonNull(captured, "captured");
        try {
            if (!baseUnchanged(captured)) {
                return Optional.empty();
            }
        } catch (IOException ex) {
            runtimeGate.triggerHalt("HALTED_ANCHOR_TAIL_UNREADABLE");
            return Optional.of(new PublishResult(PublishStatus.HALTED_PUBLISH_FAILED, -1L, 0,
                    "anchor tail unreadable: " + ex.getMessage()));
        }
        // Re-run through the normal path with a reader returning this capture.
        var reader = new ExternalEvidenceReader() {
            @Override
            public CapturedEvidence capture(EvidenceRequest request) {
                return captured;
            }
        };
        var rebuilt = PublishCommand.builder(reader, command.initialRequest(), command.permit())
                .purpose(command.purpose())
                .expectedTargetObservedGen(command.expectedTargetObservedGen())
                .expectedUnresolvedIds(command.expectedUnresolvedIds())
                .checkpointFactory(command.checkpointFactory())
                .inventoryBaseAnchorSeq(command.inventoryBaseAnchorSeq())
                .inventorySnapshotManifestSha256(command.inventorySnapshotManifestSha256())
                .deltaFactory(command.deltaFactory())
                .snapshotFactory(command.snapshotFactory())
                .restoreManifestJson(command.restoreManifestJson())
                .retireOutcome(command.retireOutcome())
                .noopProof(command.noopProof())
                .build();
        return Optional.of(publishWithEvidence(rebuilt));
    }
}
