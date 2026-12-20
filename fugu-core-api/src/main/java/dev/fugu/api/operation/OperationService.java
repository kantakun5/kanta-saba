package dev.fugu.api.operation;

import dev.fugu.api.entitlement.VerifiedItemPayload;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

public interface OperationService {
    OperationResult executeReward(RewardOperationRequest request);

    OperationResult getStatus(OperationId operationId);

    // ---------------------------------------------------------------------------------------------
    // B-238 one-TX sink+entitlement / tombstone / legacy migration / two-axis inspection
    // (design §3.1). All four are default-throwing so out-of-scope test doubles (e.g. fugu-trade
    // FakeOperationService) keep compiling; the production Core implementation overrides each one
    // on the single-writer queue with the TX-begin linearization point.
    // ---------------------------------------------------------------------------------------------

    /**
     * Charges the player and creates the AVAILABLE item entitlement in one Core TX. Requires a
     * {@code CHARGE_NEW_PURCHASE} token; stop/provider/epoch drift at TX begin is a zero-charge
     * {@code STOPPED_OR_STALE_BEFORE_TX} rejection, and insufficient funds commit a zero-leg
     * canonical tombstone ({@code INSUFFICIENT_FUNDS_FENCED}).
     */
    default CompletableFuture<OperationExecutionResult> executeSinkEntitlementAsync(
            SinkEntitlementRequest request) {
        throw new UnsupportedOperationException("executeSinkEntitlementAsync");
    }

    /**
     * Writes (or verifies) the canonical {@code ABORTED_FENCED} tombstone for an already fixed
     * contract. Bypasses MAINTENANCE admission by design and stays usable while purchases are
     * stopped; never charges and never grants.
     */
    default CompletableFuture<OperationExecutionResult> abortUncommittedOperationAsync(
            AbortOperationRequest request) {
        throw new UnsupportedOperationException("abortUncommittedOperationAsync");
    }

    /**
     * Recreates an already-paid legacy lounge purchase as Core mail in one TX: verifies the old
     * sink charge, tombstones an absent refund atomically, then creates the 0-charge migration
     * entitlement. Requires a {@code LEGACY_MIGRATION_ENTITLEMENT} token.
     */
    default CompletableFuture<OperationExecutionResult> executeLegacyLoungeMigrationEntitlementAsync(
            LegacyMigrationEntitlementRequest request) {
        throw new UnsupportedOperationException("executeLegacyLoungeMigrationEntitlementAsync");
    }

    /**
     * Pure-read two-axis inspection: Core ledger facts are snapshotted on the writer, then the
     * delivery axis is composed off-writer from the claim-proof journal. Unwired journals and any
     * read failure surface as lookup-unavailable holds, never as absence.
     */
    default CompletableFuture<OperationInspectionResult> inspectOperationByIdempotencyKeyAsync(
            OperationInspectionRequest request) {
        throw new UnsupportedOperationException("inspectOperationByIdempotencyKeyAsync");
    }

    /**
     * B-302 guarded reward issuance: {@link #executeReward} semantics plus a restore-ledger
     * baseline check inside the writer TX. Only {@code minion_reward} with source amount 0 is
     * accepted. An idempotent replay of an already-stored operation returns that operation
     * without new issuance; a genuinely new issuance is refused (existing rights preserved) when
     * the claim-proof restore ledger is unavailable/not-ok ({@code INTERNAL}), when its
     * generation differs from {@code expectedRestoreLedgerGeneration} ({@code
     * STALE_CONTROL_EPOCH}), or when the operations count is below the ledger/requested minimum
     * ({@code STALE_CONTROL_EPOCH}). {@link #executeReward} itself is unchanged.
     */
    default OperationResult executeRewardGuarded(GuardedRewardRequest request) {
        throw new UnsupportedOperationException("executeRewardGuarded");
    }

    record RewardOperationRequest(
            IdempotencyKey idempotencyKey,
            PlayerId playerId,
            Money sourceAmount,
            String entitlementType,
            String entitlementPayloadJson,
            ControlContext controlContext) {}

    /**
     * Guarded {@code minion_reward} issuance request (B-302 R5-B7): the ordinary reward request
     * plus the restore-ledger baseline the caller expects Core to still be at.
     */
    record GuardedRewardRequest(
            RewardOperationRequest reward,
            long expectedRestoreLedgerGeneration,
            long expectedMinCoreOperationsCount) {

        public GuardedRewardRequest {
            Objects.requireNonNull(reward, "reward");
            if (expectedRestoreLedgerGeneration < 0L) {
                throw new IllegalArgumentException("expectedRestoreLedgerGeneration must not be negative");
            }
            if (expectedMinCoreOperationsCount < 0L) {
                throw new IllegalArgumentException("expectedMinCoreOperationsCount must not be negative");
            }
        }
    }

    record OperationResult(
            FuguErrorCode errorCode,
            Optional<OperationId> operationId,
            Optional<OperationStatus> status,
            Optional<String> entitlementId,
            boolean replay) {
        public static OperationResult ok(
                OperationId operationId, OperationStatus status, String entitlementId, boolean replay) {
            return new OperationResult(
                    FuguErrorCode.OK,
                    Optional.of(operationId),
                    Optional.of(status),
                    Optional.ofNullable(entitlementId),
                    replay);
        }

        public static OperationResult error(FuguErrorCode code) {
            return new OperationResult(code, Optional.empty(), Optional.empty(), Optional.empty(), false);
        }
    }

    /** B-238 execution verdicts (design §3.1); new codes live here, never in {@code fugu-contracts}. */
    enum OperationExecutionStatus {
        /** Charge+entitlement committed and verified against the expected contract. */
        COMMITTED_VERIFIED,
        /** Canonical tombstone recorded (or re-verified): zero legs, zero entitlements. */
        ABORTED_FENCED,
        /** Insufficient funds: canonical tombstone committed with zero legs and zero entitlements. */
        INSUFFICIENT_FUNDS_FENCED,
        /** Stop/provider/epoch drift detected at TX begin; nothing was submitted to Core. */
        STOPPED_OR_STALE_BEFORE_TX,
        /** Stored facts contradict the expected contract; caller must hold for manual review. */
        CONTRADICTORY_OR_CORRUPT,
        /** Core or journal unreachable; caller must hold and retry the inspection. */
        LOOKUP_UNAVAILABLE,
        /** Same idempotency key with a different payload hash already exists. */
        IDEMPOTENCY_CONFLICT,
        /** Request failed validation before any TX work. */
        VALIDATION_FAILED
    }

    /** Sink charge + entitlement creation request; the verified item must equal the contract payload. */
    record SinkEntitlementRequest(
            ExpectedOperationContract contract,
            VerifiedItemPayload verifiedItem,
            AuthorizedOperationToken authToken,
            ControlContext controlContext) {

        public SinkEntitlementRequest {
            Objects.requireNonNull(contract, "contract");
            Objects.requireNonNull(verifiedItem, "verifiedItem");
            Objects.requireNonNull(authToken, "authToken");
            Objects.requireNonNull(controlContext, "controlContext");
        }
    }

    /** Tombstone request; the contract must already be fixed in the caller's durable order ledger. */
    record AbortOperationRequest(
            ExpectedOperationContract contract,
            AuthorizedOperationToken authToken,
            ControlContext controlContext) {

        public AbortOperationRequest {
            Objects.requireNonNull(contract, "contract");
            Objects.requireNonNull(authToken, "authToken");
            Objects.requireNonNull(controlContext, "controlContext");
        }
    }

    /** Legacy migration request: migration contract plus the expected old sink/refund contracts. */
    record LegacyMigrationEntitlementRequest(
            ExpectedOperationContract migrationContract,
            ExpectedOperationContract expectedSink,
            ExpectedOperationContract expectedRefund,
            VerifiedItemPayload verifiedItem,
            AuthorizedOperationToken authToken,
            ControlContext controlContext) {

        public LegacyMigrationEntitlementRequest {
            Objects.requireNonNull(migrationContract, "migrationContract");
            Objects.requireNonNull(expectedSink, "expectedSink");
            Objects.requireNonNull(expectedRefund, "expectedRefund");
            Objects.requireNonNull(verifiedItem, "verifiedItem");
            Objects.requireNonNull(authToken, "authToken");
            Objects.requireNonNull(controlContext, "controlContext");
        }
    }

    /** Two-axis inspection request (read-only). */
    record OperationInspectionRequest(
            ExpectedOperationContract contract, ControlContext controlContext) {

        public OperationInspectionRequest {
            Objects.requireNonNull(contract, "contract");
            Objects.requireNonNull(controlContext, "controlContext");
        }
    }

    /** Execution verdict shared by the three mutating B-238 endpoints. */
    record OperationExecutionResult(
            OperationExecutionStatus status,
            FuguErrorCode errorCode,
            String operationIdOrNull,
            String entitlementIdOrNull,
            boolean replay) {

        public OperationExecutionResult {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(errorCode, "errorCode");
        }

        public boolean isCommitted() {
            return status == OperationExecutionStatus.COMMITTED_VERIFIED;
        }

        public boolean isFenced() {
            return status == OperationExecutionStatus.ABORTED_FENCED
                    || status == OperationExecutionStatus.INSUFFICIENT_FUNDS_FENCED;
        }

        public static OperationExecutionResult committed(
                String operationId, String entitlementId, boolean replay) {
            return new OperationExecutionResult(
                    OperationExecutionStatus.COMMITTED_VERIFIED,
                    FuguErrorCode.OK,
                    operationId,
                    entitlementId,
                    replay);
        }

        public static OperationExecutionResult abortedFenced(String operationIdOrNull, boolean replay) {
            return new OperationExecutionResult(
                    OperationExecutionStatus.ABORTED_FENCED,
                    FuguErrorCode.OK,
                    operationIdOrNull,
                    null,
                    replay);
        }

        public static OperationExecutionResult insufficientFundsFenced(String operationId) {
            return new OperationExecutionResult(
                    OperationExecutionStatus.INSUFFICIENT_FUNDS_FENCED,
                    FuguErrorCode.VALIDATION_FAILED,
                    operationId,
                    null,
                    false);
        }

        public static OperationExecutionResult stoppedOrStaleBeforeTx() {
            return new OperationExecutionResult(
                    OperationExecutionStatus.STOPPED_OR_STALE_BEFORE_TX,
                    FuguErrorCode.VALIDATION_FAILED,
                    null,
                    null,
                    false);
        }

        public static OperationExecutionResult lookupUnavailable() {
            return new OperationExecutionResult(
                    OperationExecutionStatus.LOOKUP_UNAVAILABLE,
                    FuguErrorCode.INTERNAL,
                    null,
                    null,
                    false);
        }

        public static OperationExecutionResult error(
                OperationExecutionStatus status, FuguErrorCode errorCode, String operationIdOrNull) {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(errorCode, "errorCode");
            return new OperationExecutionResult(status, errorCode, operationIdOrNull, null, false);
        }
    }
}
