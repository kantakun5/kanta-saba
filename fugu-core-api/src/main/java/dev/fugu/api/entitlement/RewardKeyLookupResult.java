package dev.fugu.api.entitlement;

import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.EntitlementStatus;
import java.util.Objects;

/**
 * Result of {@link EntitlementService#lookupRewardByKey(RewardKeyLookupRequest)} (B-302).
 *
 * <p>{@link Status#FOUND} returns the stored operation/entitlement facts verbatim; callers must
 * adopt the stored payload as-is and never regenerate it. {@link Status#ABSENT} means no Core
 * operation exists for the key. {@link Status#CONTRADICTORY} means a row exists but the four-way
 * owner binding, the {@code minion_reward} type, the exactly-one entitlement rule, or the
 * zero-amount payload-hash/legs axis-1 checks failed. {@link Status#LOOKUP_UNAVAILABLE} means the
 * lookup itself could not be completed consistently and must be treated as a hold, never as
 * absence. Non-{@code FOUND} results carry no operation/entitlement facts.
 */
public record RewardKeyLookupResult(
        Status status,
        FuguErrorCode errorCode,
        String operationIdOrNull,
        String entitlementIdOrNull,
        String entitlementTypeOrNull,
        String payloadJsonOrNull,
        EntitlementStatus entitlementStatusOrNull,
        String detailOrNull) {

    public enum Status {
        FOUND,
        ABSENT,
        CONTRADICTORY,
        LOOKUP_UNAVAILABLE
    }

    public RewardKeyLookupResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(errorCode, "errorCode");
        if (status != Status.FOUND) {
            operationIdOrNull = null;
            entitlementIdOrNull = null;
            entitlementTypeOrNull = null;
            payloadJsonOrNull = null;
            entitlementStatusOrNull = null;
        }
    }

    public static RewardKeyLookupResult found(
            String operationId,
            String entitlementId,
            String entitlementType,
            String payloadJson,
            EntitlementStatus entitlementStatus) {
        return new RewardKeyLookupResult(
                Status.FOUND,
                FuguErrorCode.OK,
                Objects.requireNonNull(operationId, "operationId"),
                Objects.requireNonNull(entitlementId, "entitlementId"),
                Objects.requireNonNull(entitlementType, "entitlementType"),
                Objects.requireNonNull(payloadJson, "payloadJson"),
                Objects.requireNonNull(entitlementStatus, "entitlementStatus"),
                null);
    }

    public static RewardKeyLookupResult absent(String detailOrNull) {
        return new RewardKeyLookupResult(
                Status.ABSENT, FuguErrorCode.NOT_FOUND, null, null, null, null, null, detailOrNull);
    }

    public static RewardKeyLookupResult contradictory(String detailOrNull) {
        return new RewardKeyLookupResult(
                Status.CONTRADICTORY,
                FuguErrorCode.IDEMPOTENCY_CONFLICT,
                null,
                null,
                null,
                null,
                null,
                detailOrNull);
    }

    public static RewardKeyLookupResult lookupUnavailable(FuguErrorCode errorCode, String detailOrNull) {
        return new RewardKeyLookupResult(
                Status.LOOKUP_UNAVAILABLE,
                Objects.requireNonNull(errorCode, "errorCode"),
                null,
                null,
                null,
                null,
                null,
                detailOrNull);
    }
}
