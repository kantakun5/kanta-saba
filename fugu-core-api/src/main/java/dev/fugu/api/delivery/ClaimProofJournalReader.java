package dev.fugu.api.delivery;

import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.ids.ClaimAttemptId;
import dev.fugu.contracts.ids.EntitlementId;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * Read boundary over the claim-proof journal and the external restore ledger (B-238 design §3.1
 * Step 2, §3.4.2).
 *
 * <p>Implemented in {@code fugu-core-plugin} by composing {@code ClaimReceiptJournal}, {@code
 * ClaimProofAnchorStore}, and {@code ExternalRestoreLedgerStore}, then injected into Core at
 * startup. Core's writer thread must never wait on these files: restore verification runs before
 * the writer accepts work (startup) or against the in-memory verified snapshot (per claim), and
 * journal lookups run on the separate claim-io worker. When the ledger is unset, mis-placed inside
 * the deployment, unreadable, hash-chain-broken, or inconsistent, verification fails closed and
 * claim/confirm/prune/link display all stay off — there is no automatic re-initialization.
 */
public interface ClaimProofJournalReader {

    /**
     * Startup restore-ledger verification, executed after migrations but before the writer accepts
     * work. A latest {@code RESTORE} entry additionally requires the pre-open Core DB hash to match
     * the ledger's {@code bootCoreDbSha256}; a latest {@code BOOT_CONFIRMED} entry only requires the
     * operations count to be non-decreasing. On success the implementation appends the new {@code
     * BOOT_CONFIRMED} entry for this boot.
     */
    default RestoreLedgerVerification verifyRestoreLedgerOnStartup(
            String deploymentId, int coreSchemaVersion, String currentCoreDbSha256, long currentCoreOperationsCount) {
        throw new UnsupportedOperationException("verifyRestoreLedgerOnStartup");
    }

    /**
     * Per-claim restore-ledger verification against the cached startup snapshot plus {@code
     * currentCoreOperationsCount >= minCoreOperationsCount}. No disk waits on this path.
     */
    default RestoreLedgerVerification verifyRestoreLedgerForClaim(
            String deploymentId, int coreSchemaVersion, long currentCoreOperationsCount) {
        throw new UnsupportedOperationException("verifyRestoreLedgerForClaim");
    }

    /**
     * Looks up the journal original for one claim attempt on the claim-io worker. Empty means no
     * original exists (distinct from "unreadable", which completes exceptionally so callers map it
     * to {@code DELIVERY_LOOKUP_UNAVAILABLE} instead of guessing).
     */
    default CompletableFuture<Optional<ClaimProofRecord>> lookupProofAsync(ClaimAttemptId claimAttemptId) {
        throw new UnsupportedOperationException("lookupProofAsync");
    }

    /**
     * Canonical dataset fingerprint (design §3.4.2):
     * {@code hex(deploymentId|restoreLedgerGeneration|anchorGeneration|restoreCheckpointId|coreSchemaVersion)}.
     */
    static String datasetFingerprintSha256(
            String deploymentId,
            long restoreLedgerGeneration,
            long anchorGeneration,
            String restoreCheckpointId,
            int coreSchemaVersion) {
        Objects.requireNonNull(deploymentId, "deploymentId");
        Objects.requireNonNull(restoreCheckpointId, "restoreCheckpointId");
        return Sha256.hexOfUtf8(
                deploymentId
                        + "|"
                        + restoreLedgerGeneration
                        + "|"
                        + anchorGeneration
                        + "|"
                        + restoreCheckpointId
                        + "|"
                        + coreSchemaVersion);
    }

    /** Outcome of a restore-ledger verification; {@code ok == false} keeps all claim paths closed. */
    record RestoreLedgerVerification(
            boolean ok,
            String detailOrNull,
            long restoreLedgerGeneration,
            long minCoreOperationsCount,
            String restoreCheckpointIdOrNull) {

        public static RestoreLedgerVerification ok(
                long restoreLedgerGeneration, long minCoreOperationsCount, String restoreCheckpointId) {
            return new RestoreLedgerVerification(
                    true, null, restoreLedgerGeneration, minCoreOperationsCount, restoreCheckpointId);
        }

        public static RestoreLedgerVerification failed(String detailOrNull) {
            return new RestoreLedgerVerification(false, detailOrNull, 0L, 0L, null);
        }
    }

    /**
     * One claim-proof journal original ({@code claim-proofs.db}). {@code stage} is one of {@code
     * PROVEN_PENDING_CORE}, {@code CORE_CONFIRMED}, {@code PRUNED}.
     */
    record ClaimProofRecord(
            ClaimAttemptId claimAttemptId,
            EntitlementId entitlementId,
            String operationId,
            String playerUuid,
            String payloadSha256,
            long saveGeneration,
            String savedDatSha256,
            String stage,
            String restoreCheckpointIdOrNull,
            String datasetFingerprintSha256OrNull) {

        public ClaimProofRecord {
            Objects.requireNonNull(claimAttemptId, "claimAttemptId");
            Objects.requireNonNull(entitlementId, "entitlementId");
            Objects.requireNonNull(operationId, "operationId");
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(payloadSha256, "payloadSha256");
            Objects.requireNonNull(savedDatSha256, "savedDatSha256");
            if (stage == null || stage.isBlank()) {
                throw new IllegalArgumentException("stage must not be blank");
            }
        }

        public boolean isPruned() {
            return "PRUNED".equals(stage);
        }

        public boolean isCoreConfirmed() {
            return "CORE_CONFIRMED".equals(stage) || isPruned();
        }

        public boolean isProvenPendingCore() {
            return "PROVEN_PENDING_CORE".equals(stage);
        }
    }
}
