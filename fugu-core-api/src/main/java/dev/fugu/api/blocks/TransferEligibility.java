package dev.fugu.api.blocks;

import dev.fugu.contracts.blocks.BlockLifecycleState;
import dev.fugu.contracts.blocks.BlockVisibility;
import java.util.Objects;

/**
 * Advisory result of a {@link TransferQuery}. This is NOT a commit approval: the irreversible
 * point (listing confirmation, auction close, handover, receipt) must always re-check parties,
 * order id, revision and visibility/lifecycle, which is why {@code recheckRequiredAtCommit}
 * is forced to {@code true} here regardless of the value passed in.
 *
 * @param observedRevision revision observed at inquiry time, or -1 when unknown/unavailable
 * @param effectiveVisibility visibility observed at inquiry time, or null when not found
 * @param lifecycleState lifecycle observed at inquiry time, or null when not found
 */
public record TransferEligibility(
        boolean advisoryAllowed,
        String rejectCode,
        String rejectMessage,
        LookupStatus lookupStatus,
        BlockVisibility effectiveVisibility,
        BlockLifecycleState lifecycleState,
        long observedRevision,
        boolean recheckRequiredAtCommit,
        SettlementPrecedence settlementPrecedence) {

    public TransferEligibility {
        // Forced invariant: an advisory answer can never be treated as a final approval.
        recheckRequiredAtCommit = true;
        Objects.requireNonNull(lookupStatus, "lookupStatus");
        Objects.requireNonNull(settlementPrecedence, "settlementPrecedence");
        if (observedRevision < -1) {
            throw new IllegalArgumentException("observedRevision must be >= -1");
        }
        if (advisoryAllowed) {
            if (rejectCode != null || rejectMessage != null) {
                throw new IllegalArgumentException("allowed eligibility must not carry a reject code/message");
            }
            if (lookupStatus != LookupStatus.FOUND) {
                throw new IllegalArgumentException("only FOUND blocks can be advisory-allowed");
            }
            if (lifecycleState != BlockLifecycleState.ACTIVE) {
                throw new IllegalArgumentException("advisory-allowed requires lifecycleState == ACTIVE");
            }
            if (effectiveVisibility == null) {
                throw new IllegalArgumentException("advisory-allowed requires a non-null effectiveVisibility");
            }
            if (observedRevision < 0) {
                throw new IllegalArgumentException("advisory-allowed requires observedRevision >= 0");
            }
        } else {
            if (rejectCode == null || rejectCode.isBlank()) {
                throw new IllegalArgumentException("rejected eligibility requires a rejectCode");
            }
            if (rejectMessage == null || rejectMessage.isBlank()) {
                throw new IllegalArgumentException("rejected eligibility requires a rejectMessage");
            }
        }
    }

    public static TransferEligibility allowed(
            LookupStatus lookupStatus,
            BlockVisibility effectiveVisibility,
            BlockLifecycleState lifecycleState,
            long observedRevision,
            SettlementPrecedence settlementPrecedence) {
        return new TransferEligibility(true, null, null, lookupStatus, effectiveVisibility,
                lifecycleState, observedRevision, true, settlementPrecedence);
    }

    public static TransferEligibility allowed(
            CustomBlockSummary summary, SettlementPrecedence settlementPrecedence) {
        Objects.requireNonNull(summary, "summary");
        return allowed(LookupStatus.FOUND, summary.visibility(), summary.lifecycleState(),
                summary.revision(), settlementPrecedence);
    }

    public static TransferEligibility rejected(
            String rejectCode,
            String rejectMessage,
            LookupStatus lookupStatus,
            BlockVisibility effectiveVisibility,
            BlockLifecycleState lifecycleState,
            long observedRevision,
            SettlementPrecedence settlementPrecedence) {
        return new TransferEligibility(false, rejectCode, rejectMessage, lookupStatus,
                effectiveVisibility, lifecycleState, observedRevision, true, settlementPrecedence);
    }

    public boolean isRecheckRequiredAtCommit() {
        return recheckRequiredAtCommit;
    }
}
