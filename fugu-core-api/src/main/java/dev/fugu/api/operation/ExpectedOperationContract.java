package dev.fugu.api.operation;

import java.util.Objects;

/**
 * The caller's fixed expectation for one idempotent Core operation (B-238 design §3.1).
 *
 * <p>Core recomputes {@link #expectedPayloadHash()} and {@link #expectedAbortHash()} itself from
 * these fields during axis-1 inspection and tombstone writes, so a caller can never substitute a
 * different amount, payload, or player after submission. Fields not used by a contract kind are
 * {@code null} (or {@code 0} for {@code amountMinor}); the per-kind factory methods enforce that
 * every field the kind's hash formula binds is present.
 */
public record ExpectedOperationContract(
        Kind kind,
        String idempotencyKey,
        String playerId,
        String currencyIdOrNull,
        long amountMinor,
        String entitlementTypeOrNull,
        String canonicalPayloadJsonOrNull,
        String payloadSha256OrNull,
        String equipmentKeyOrNull,
        String optionArgOrNull,
        String orderIdOrNull,
        String quoteIdOrNull,
        String reasonOrNull,
        String legacyOpIdOrNull) {

    /** The six fixed contract kinds of design §3.1. */
    public enum Kind {
        EQUIPMENT_SINK_ENTITLEMENT,
        LEGACY_LOUNGE_SINK,
        LEGACY_SOURCE_REFUND,
        LEGACY_LOUNGE_MIGRATION_ENTITLEMENT,
        TRADER_SELL_SOURCE,
        MINION_SELL_SOURCE
    }

    public ExpectedOperationContract {
        Objects.requireNonNull(kind, "kind");
        idempotencyKey = requireText(idempotencyKey, "idempotencyKey");
        playerId = requireText(playerId, "playerId");
        switch (kind) {
            case EQUIPMENT_SINK_ENTITLEMENT -> {
                requireKeyFormat(OperationContractHashes.isEquipmentSinkIdempotencyKey(idempotencyKey), kind);
                currencyIdOrNull = requireText(currencyIdOrNull, "currencyId");
                requirePositiveAmount(amountMinor);
                entitlementTypeOrNull = requireText(entitlementTypeOrNull, "entitlementType");
                canonicalPayloadJsonOrNull =
                        requireText(canonicalPayloadJsonOrNull, "canonicalPayloadJson");
                payloadSha256OrNull = requireText(payloadSha256OrNull, "payloadSha256");
                equipmentKeyOrNull = requireText(equipmentKeyOrNull, "equipmentKey");
                optionArgOrNull = Objects.requireNonNull(optionArgOrNull, "optionArg");
                orderIdOrNull = requireText(orderIdOrNull, "orderId");
                quoteIdOrNull = requireText(quoteIdOrNull, "quoteId");
            }
            case LEGACY_LOUNGE_SINK -> {
                requireKeyFormat(OperationContractHashes.isLegacyLoungeSinkIdempotencyKey(idempotencyKey), kind);
                currencyIdOrNull = requireText(currencyIdOrNull, "currencyId");
                requirePositiveAmount(amountMinor);
                reasonOrNull = Objects.requireNonNull(reasonOrNull, "reason");
            }
            case LEGACY_SOURCE_REFUND -> {
                requireKeyFormat(OperationContractHashes.isLegacySourceRefundIdempotencyKey(idempotencyKey), kind);
                currencyIdOrNull = requireText(currencyIdOrNull, "currencyId");
                requirePositiveAmount(amountMinor);
                reasonOrNull = Objects.requireNonNull(reasonOrNull, "reason");
            }
            case LEGACY_LOUNGE_MIGRATION_ENTITLEMENT -> {
                requireKeyFormat(OperationContractHashes.isLegacyMigrationIdempotencyKey(idempotencyKey), kind);
                entitlementTypeOrNull = requireText(entitlementTypeOrNull, "entitlementType");
                canonicalPayloadJsonOrNull =
                        requireText(canonicalPayloadJsonOrNull, "canonicalPayloadJson");
                payloadSha256OrNull = requireText(payloadSha256OrNull, "payloadSha256");
                legacyOpIdOrNull = requireText(legacyOpIdOrNull, "legacyOpId");
            }
            case TRADER_SELL_SOURCE -> {
                requireKeyFormat(OperationContractHashes.isTraderSellIdempotencyKey(idempotencyKey), kind);
                currencyIdOrNull = requireText(currencyIdOrNull, "currencyId");
                requirePositiveAmount(amountMinor);
            }
            case MINION_SELL_SOURCE -> {
                requireKeyFormat(OperationContractHashes.isMinionSellIdempotencyKey(idempotencyKey), kind);
                currencyIdOrNull = requireText(currencyIdOrNull, "currencyId");
                requirePositiveAmount(amountMinor);
            }
        }
    }

    public static ExpectedOperationContract equipmentSinkEntitlement(
            String idempotencyKey,
            String playerId,
            String currencyId,
            long amountMinor,
            String entitlementType,
            String canonicalPayloadJson,
            String payloadSha256,
            String equipmentKey,
            String optionArg,
            String orderId,
            String quoteId) {
        return new ExpectedOperationContract(
                Kind.EQUIPMENT_SINK_ENTITLEMENT,
                idempotencyKey,
                playerId,
                currencyId,
                amountMinor,
                entitlementType,
                canonicalPayloadJson,
                payloadSha256,
                equipmentKey,
                optionArg,
                orderId,
                quoteId,
                null,
                null);
    }

    public static ExpectedOperationContract legacyLoungeSink(
            String idempotencyKey, String playerId, String currencyId, long amountMinor, String reason) {
        return new ExpectedOperationContract(
                Kind.LEGACY_LOUNGE_SINK, idempotencyKey, playerId, currencyId, amountMinor,
                null, null, null, null, null, null, null, reason, null);
    }

    public static ExpectedOperationContract legacySourceRefund(
            String idempotencyKey, String playerId, String currencyId, long amountMinor, String reason) {
        return new ExpectedOperationContract(
                Kind.LEGACY_SOURCE_REFUND, idempotencyKey, playerId, currencyId, amountMinor,
                null, null, null, null, null, null, null, reason, null);
    }

    public static ExpectedOperationContract legacyLoungeMigrationEntitlement(
            String idempotencyKey,
            String playerId,
            String entitlementType,
            String canonicalPayloadJson,
            String payloadSha256,
            String legacyOpId) {
        return new ExpectedOperationContract(
                Kind.LEGACY_LOUNGE_MIGRATION_ENTITLEMENT,
                idempotencyKey,
                playerId,
                null,
                0L,
                entitlementType,
                canonicalPayloadJson,
                payloadSha256,
                null,
                null,
                null,
                null,
                null,
                legacyOpId);
    }

    public static ExpectedOperationContract traderSellSource(
            String idempotencyKey, String playerId, String currencyId, long amountMinor) {
        return new ExpectedOperationContract(
                Kind.TRADER_SELL_SOURCE, idempotencyKey, playerId, currencyId, amountMinor,
                null, null, null, null, null, null, null, null, null);
    }

    public static ExpectedOperationContract minionSellSource(
            String idempotencyKey, String playerId, String currencyId, long amountMinor) {
        return new ExpectedOperationContract(
                Kind.MINION_SELL_SOURCE, idempotencyKey, playerId, currencyId, amountMinor,
                null, null, null, null, null, null, null, null, null);
    }

    /** Core-computed expected {@code payload_hash} for this contract's kind. */
    public String expectedPayloadHash() {
        return switch (kind) {
            case EQUIPMENT_SINK_ENTITLEMENT -> OperationContractHashes.equipmentSinkEntitlementHash(
                    idempotencyKey, playerId, currencyIdOrNull, amountMinor, entitlementTypeOrNull,
                    canonicalPayloadJsonOrNull, payloadSha256OrNull, equipmentKeyOrNull, optionArgOrNull,
                    orderIdOrNull, quoteIdOrNull);
            case LEGACY_LOUNGE_SINK -> OperationContractHashes.legacyLoungeSinkHash(
                    idempotencyKey, playerId, currencyIdOrNull, amountMinor, reasonOrNull);
            case LEGACY_SOURCE_REFUND -> OperationContractHashes.legacySourceRefundHash(
                    idempotencyKey, playerId, currencyIdOrNull, amountMinor, reasonOrNull);
            case LEGACY_LOUNGE_MIGRATION_ENTITLEMENT ->
                    OperationContractHashes.legacyLoungeMigrationEntitlementHash(
                            idempotencyKey, playerId, entitlementTypeOrNull, canonicalPayloadJsonOrNull,
                            payloadSha256OrNull, legacyOpIdOrNull);
            case TRADER_SELL_SOURCE -> OperationContractHashes.traderSellSourceHash(
                    idempotencyKey, playerId, currencyIdOrNull, amountMinor);
            case MINION_SELL_SOURCE -> OperationContractHashes.minionSellSourceHash(
                    idempotencyKey, playerId, currencyIdOrNull, amountMinor);
        };
    }

    /** Canonical {@code ABORTED_FENCED} tombstone hash for this contract. */
    public String expectedAbortHash() {
        return OperationContractHashes.abortHash(this);
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    private static void requireKeyFormat(boolean valid, Kind kind) {
        if (!valid) {
            throw new IllegalArgumentException("idempotency key does not match " + kind + " format");
        }
    }

    private static void requirePositiveAmount(long amountMinor) {
        if (amountMinor <= 0L) {
            throw new IllegalArgumentException("amountMinor must be positive");
        }
    }
}
