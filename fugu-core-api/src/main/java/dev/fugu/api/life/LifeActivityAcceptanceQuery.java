package dev.fugu.api.life;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import dev.fugu.api.skill.LifeSkillService.BranchOutcome;
import dev.fugu.api.skill.LifeSkillService.LifeJobKey;
import dev.fugu.api.skill.LifeSkillService.RewardBranch;

/**
 * Read-only acceptance inquiry for life activities recorded under a {@code (sourceId,
 * operationId)} pair (B-302 R5-F). The provider ({@code fugu-life}) answers from its durable
 * acceptance records without writing anything, so a caller holding a delayed or uncertain
 * outcome can reconcile what was actually accepted — including the accepted day key — before
 * confirming its own reservation.
 *
 * <p>{@link #find} distinguishes three outcomes explicitly: {@link LookupStatus#FOUND} (a durable
 * acceptance record exists; the receipt carries its content), {@link LookupStatus#NOT_FOUND}
 * (no record for the pair — only meaningful when the lookup itself succeeded), and {@link
 * LookupStatus#LOOKUP_UNAVAILABLE} (the provider is unregistered, unreadable or failed; callers
 * must treat this as unconfirmed and keep their reservation, never as not-found). When no
 * provider is registered, {@link #NOOP} reports {@code LOOKUP_UNAVAILABLE} for every inquiry.
 */
public interface LifeActivityAcceptanceQuery {

    /** Outcome classification of {@link #find}. */
    enum LookupStatus {
        FOUND,
        NOT_FOUND,
        LOOKUP_UNAVAILABLE
    }

    /**
     * Durable acceptance record for one {@code (sourceId, operationId)} pair. {@code
     * acceptedDayKey} is the business day the provider accepted the parent; {@code parentStatus}
     * is the provider's stored parent status ({@code ACTIVE} for a normally accepted parent).
     */
    record AcceptanceReceipt(
            String canonicalParentId,
            String sourceId,
            String operationId,
            UUID playerId,
            LifeJobKey job,
            String actionKey,
            int count,
            String evidenceDigest,
            String acceptedDayKey,
            String parentStatus,
            Map<RewardBranch, BranchOutcome> branchOutcomes) {
        public AcceptanceReceipt {
            Objects.requireNonNull(canonicalParentId, "canonicalParentId");
            Objects.requireNonNull(sourceId, "sourceId");
            Objects.requireNonNull(operationId, "operationId");
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(job, "job");
            Objects.requireNonNull(actionKey, "actionKey");
            Objects.requireNonNull(evidenceDigest, "evidenceDigest");
            Objects.requireNonNull(acceptedDayKey, "acceptedDayKey");
            Objects.requireNonNull(parentStatus, "parentStatus");
            branchOutcomes = Map.copyOf(Objects.requireNonNull(branchOutcomes, "branchOutcomes"));
            if (canonicalParentId.isEmpty() || canonicalParentId.length() > 326) {
                throw new IllegalArgumentException(
                        "canonicalParentId length must be 1..326: " + canonicalParentId.length());
            }
            if (acceptedDayKey.isEmpty() || parentStatus.isEmpty()) {
                throw new IllegalArgumentException("acceptedDayKey and parentStatus must be non-empty");
            }
            for (Map.Entry<RewardBranch, BranchOutcome> entry : branchOutcomes.entrySet()) {
                if (entry.getKey() != entry.getValue().branch()) {
                    throw new IllegalArgumentException(
                            "branchOutcomes key must equal outcome branch: " + entry.getKey());
                }
            }
        }
    }

    /**
     * Inquiry result. {@code receipt} is non-null exactly when {@code status == FOUND}; {@code
     * NOT_FOUND} and {@code LOOKUP_UNAVAILABLE} never carry a receipt and must not be conflated.
     */
    record LookupResult(LookupStatus status, AcceptanceReceipt receipt) {
        public LookupResult {
            Objects.requireNonNull(status, "status");
            if (status == LookupStatus.FOUND && receipt == null) {
                throw new IllegalArgumentException("receipt must be non-null when FOUND");
            }
            if (status != LookupStatus.FOUND && receipt != null) {
                throw new IllegalArgumentException("receipt must be null unless FOUND");
            }
        }

        /** Found result carrying the durable acceptance record. */
        public static LookupResult found(AcceptanceReceipt receipt) {
            return new LookupResult(LookupStatus.FOUND, receipt);
        }

        /** The lookup ran and no acceptance record exists for the pair. */
        public static LookupResult notFound() {
            return new LookupResult(LookupStatus.NOT_FOUND, null);
        }

        /** The provider could not answer (unregistered, unreadable or failed). */
        public static LookupResult unavailable() {
            return new LookupResult(LookupStatus.LOOKUP_UNAVAILABLE, null);
        }
    }

    /** No-provider fallback: every inquiry is unavailable (fail-closed for grant callers). */
    LifeActivityAcceptanceQuery NOOP = (sourceId, operationId) -> {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(operationId, "operationId");
        return LookupResult.unavailable();
    };

    /**
     * Looks up the durable acceptance record for one {@code (sourceId, operationId)} pair.
     * Read-only: implementations must never write. {@code NOT_FOUND} means the lookup succeeded
     * and no record exists; {@code LOOKUP_UNAVAILABLE} means the lookup itself could not be
     * completed.
     */
    LookupResult find(String sourceId, String operationId);

    /** Convenience view of {@link #find}: the receipt when {@code FOUND}, empty otherwise. */
    default Optional<AcceptanceReceipt> findReceipt(String sourceId, String operationId) {
        LookupResult result = find(sourceId, operationId);
        return result.status() == LookupStatus.FOUND
                ? Optional.of(result.receipt())
                : Optional.empty();
    }
}
