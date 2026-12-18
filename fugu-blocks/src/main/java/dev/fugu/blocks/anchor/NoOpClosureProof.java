package dev.fugu.blocks.anchor;

import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.contracts.blocks.CustomBlockContract;
import java.util.List;
import java.util.Objects;

/**
 * Dedicated no-effect closure proof (B-233b design 2.2.1/2.2.3 step 7): a
 * never-started permit is closed by this proof, never by pretending a started
 * permit was retired. The proof asserts the permit never reached a handoff or
 * a linearised critical section, carries the operation-specific pre-image
 * evidence digest, and is bound to an externally confirmed
 * {@code COMMITTED_BOUNDARY} anchor sequence.
 *
 * <p>Format checks run here; semantic checks (flags all true, permit/boundary
 * identity, never-started permit state) run in
 * {@link RuntimeExecutionGate#retire} so a malformed proof is rejected at the
 * retirement boundary fail-closed.
 */
public record NoOpClosureProof(
        String permitId,
        String boundaryId,
        String attemptId,
        boolean neverHandedOffExternal,
        boolean neverHandedOffLocalExec,
        boolean neverLinearizedInCriticalSection,
        String preImageEvidenceSha256,
        long externalAnchorSeq,
        boolean externalCommitProved) {

    public NoOpClosureProof {
        if (permitId == null || permitId.isBlank()) {
            throw new IllegalArgumentException("permitId must not be blank");
        }
        if (boundaryId == null || boundaryId.isBlank()) {
            throw new IllegalArgumentException("boundaryId must not be blank");
        }
        if (attemptId == null || attemptId.isBlank()) {
            throw new IllegalArgumentException("attemptId must not be blank");
        }
        if (!CustomBlockContract.isValidSha256(preImageEvidenceSha256)) {
            throw new IllegalArgumentException("preImageEvidenceSha256 must be 64 lowercase hex");
        }
        if (externalAnchorSeq < 1) {
            throw new IllegalArgumentException("externalAnchorSeq must be >= 1");
        }
    }

    /** Mints a proof from a permit that (per its own flags) never started. */
    public static NoOpClosureProof forPermit(
            EffectLaunchPermit permit, String preImageEvidenceSha256, long externalAnchorSeq) {
        Objects.requireNonNull(permit, "permit");
        return new NoOpClosureProof(
                permit.permitId(),
                permit.boundaryId(),
                permit.attemptId(),
                !permit.everHandedOffExternal(),
                !permit.everHandedOff(),
                !permit.everLinearized(),
                preImageEvidenceSha256,
                externalAnchorSeq,
                externalAnchorSeq >= 1);
    }

    /** All semantic conditions for a genuine no-effect closure. */
    public boolean isCompleteNoOpProof() {
        return neverHandedOffExternal
                && neverHandedOffLocalExec
                && neverLinearizedInCriticalSection
                && externalCommitProved;
    }

    /** True when this proof describes exactly this permit's attempt. */
    public boolean matchesPermit(EffectLaunchPermit permit) {
        Objects.requireNonNull(permit, "permit");
        return permitId.equals(permit.permitId())
                && boundaryId.equals(permit.boundaryId())
                && attemptId.equals(permit.attemptId());
    }

    /**
     * Checkpoint binding (P2-8): the proof is bound to one concrete checkpoint
     * by both boundary id and anchor sequence.
     */
    public boolean matchesCheckpoint(CanonicalStateDigest.AnchorCheckpoint checkpoint) {
        return checkpoint != null
                && boundaryId.equals(checkpoint.boundaryId())
                && externalAnchorSeq == checkpoint.anchorSeq();
    }

    /**
     * External-confirmation binding (P2-8): true only when a WAL entry actually
     * exists at this proof's anchor sequence for this boundary (a committed or
     * local-commit boundary row). A merely asserted sequence number is not proof.
     */
    public boolean isConfirmedByWal(List<ExternalWalStore.WalEntry> entries) {
        if (entries == null) {
            return false;
        }
        for (ExternalWalStore.WalEntry entry : entries) {
            var cp = entry.checkpoint();
            if (cp.anchorSeq() == externalAnchorSeq
                    && boundaryId.equals(cp.boundaryId())
                    && ("COMMITTED_BOUNDARY".equals(cp.boundaryPhase())
                            || "LOCAL_COMMIT".equals(cp.boundaryPhase()))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Mints a proof from an actually confirmed WAL entry for this permit's
     * boundary: the sequence and boundary binding come from the entry itself,
     * and the entry must be a committed/local-commit boundary row.
     */
    public static NoOpClosureProof forConfirmedWalEntry(
            EffectLaunchPermit permit, String preImageEvidenceSha256, ExternalWalStore.WalEntry entry) {
        Objects.requireNonNull(permit, "permit");
        Objects.requireNonNull(entry, "entry");
        var cp = entry.checkpoint();
        if (!permit.boundaryId().equals(cp.boundaryId())
                || !("COMMITTED_BOUNDARY".equals(cp.boundaryPhase())
                        || "LOCAL_COMMIT".equals(cp.boundaryPhase()))) {
            throw new IllegalArgumentException(
                    "WAL entry does not confirm this permit's boundary: boundaryId=" + cp.boundaryId()
                            + " phase=" + cp.boundaryPhase());
        }
        return new NoOpClosureProof(
                permit.permitId(),
                cp.boundaryId(),
                permit.attemptId(),
                !permit.everHandedOffExternal(),
                !permit.everHandedOff(),
                !permit.everLinearized(),
                preImageEvidenceSha256,
                cp.anchorSeq(),
                true);
    }
}
