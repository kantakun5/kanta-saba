package dev.fugu.api.operation;

import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Canonical SHA-256 contract fingerprints for the six B-238 operation contracts (design §3.1).
 *
 * <p>The two pre-existing legacy formulas reproduce {@code CurrencyCore} exactly:
 *
 * <ul>
 *   <li>source reward: {@code hex(key|player|currency|amount|reason)}
 *   <li>sink charge: {@code hex("sink|"+key|player|currency|amount|reason)}
 * </ul>
 *
 * The two new contracts ({@link #equipmentSinkEntitlementHash} and {@link
 * #legacyLoungeMigrationEntitlementHash}) use {@link CanonicalJson#encodeAndHashHex} over unwrapped
 * {@code String}/{@code long} fields. Parameters are raw string values (not contract ID records) so
 * the persisted {@code payload_hash} values match the Core writer byte-for-byte.
 *
 * <p>Idempotency-key formats are fixed per contract kind; the {@code *Hash} entry points reject a
 * malformed key with {@link IllegalArgumentException} instead of silently hashing a contract that
 * Core would refuse to replay.
 */
public final class OperationContractHashes {

    /** {@code eq-ord-<id>} — issued by {@code FuguVillagerBridge} equipment orders. */
    public static final Pattern EQUIPMENT_SINK_IDEMPOTENCY_KEY =
            Pattern.compile("^eq-ord-[0-9a-fA-F-]{8,64}$");

    /** {@code lng-<id>-claim-charge} — legacy lounge sink charge. */
    public static final Pattern LEGACY_LOUNGE_SINK_IDEMPOTENCY_KEY =
            Pattern.compile("^lng-[0-9a-fA-F-]{8,64}-claim-charge$");

    /** {@code lng-<id>-claim-refund} — legacy lounge source refund. */
    public static final Pattern LEGACY_SOURCE_REFUND_IDEMPOTENCY_KEY =
            Pattern.compile("^lng-[0-9a-fA-F-]{8,64}-claim-refund$");

    /** {@code lng-mig-<id>} — legacy lounge migration entitlement (0 charge, 0 legs). */
    public static final Pattern LEGACY_MIGRATION_IDEMPOTENCY_KEY =
            Pattern.compile("^lng-mig-[0-9a-fA-F-]{8,64}$");

    /** Trader sell source reward key (design §3.1 contract 5, exact existing format). */
    public static final Pattern TRADER_SELL_IDEMPOTENCY_KEY =
            Pattern.compile("^trader-sell-[0-9]{4}-[0-9]{2}-[0-9]{2}-[0-9a-fA-F-]{36}-[a-z0-9_-]{1,32}-[0-9a-fA-F-]{36}$");

    /** {@code minion-sell-<36>} — issued by {@code FuguMinionBridge}. */
    public static final Pattern MINION_SELL_IDEMPOTENCY_KEY =
            Pattern.compile("^minion-sell-[0-9a-fA-F-]{36}$");

    private OperationContractHashes() {}

    // ---------------------------------------------------------------------------------------------
    // Generic CurrencyCore primitives
    // ---------------------------------------------------------------------------------------------

    /** Generic SOURCE formula: {@code hex(key|player|currency|amount|reason)}. */
    public static String currencySourceHash(
            String idempotencyKey, String playerId, String currencyId, long amountMinor, String reason) {
        return Sha256.hexOfUtf8(
                requireKey(idempotencyKey)
                        + "|"
                        + requireText(playerId, "playerId")
                        + "|"
                        + requireText(currencyId, "currencyId")
                        + "|"
                        + amountMinor
                        + "|"
                        + (reason == null ? "" : reason));
    }

    /** Generic SINK formula: {@code hex("sink|"+key|player|currency|amount|reason)}. */
    public static String currencyChargeHash(
            String idempotencyKey, String playerId, String currencyId, long amountMinor, String reason) {
        return Sha256.hexOfUtf8(
                "sink|"
                        + requireKey(idempotencyKey)
                        + "|"
                        + requireText(playerId, "playerId")
                        + "|"
                        + requireText(currencyId, "currencyId")
                        + "|"
                        + amountMinor
                        + "|"
                        + (reason == null ? "" : reason));
    }

    // ---------------------------------------------------------------------------------------------
    // The six fixed contracts
    // ---------------------------------------------------------------------------------------------

    /**
     * {@code EquipmentSinkEntitlementContract} — new canonical-JSON formula binding the verified item
     * payload, equipment key, option argument, order and quote to the idempotency key.
     */
    public static String equipmentSinkEntitlementHash(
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
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("amountMinor", amountMinor);
        fields.put("canonicalPayloadJson", requireText(canonicalPayloadJson, "canonicalPayloadJson"));
        fields.put("currencyId", requireText(currencyId, "currencyId"));
        fields.put("entitlementType", requireText(entitlementType, "entitlementType"));
        fields.put("equipmentKey", requireText(equipmentKey, "equipmentKey"));
        fields.put("idempotencyKey", requireEquipmentSinkKey(idempotencyKey));
        fields.put("optionArg", Objects.requireNonNull(optionArg, "optionArg"));
        fields.put("orderId", requireText(orderId, "orderId"));
        fields.put("playerId", requireText(playerId, "playerId"));
        fields.put("payloadSha256", requireText(payloadSha256, "payloadSha256"));
        fields.put("quoteId", requireText(quoteId, "quoteId"));
        return CanonicalJson.encodeAndHashHex(fields);
    }

    /** {@code LegacyLoungeSinkContract} — existing {@code CurrencyCore} sink formula, unchanged. */
    public static String legacyLoungeSinkHash(
            String idempotencyKey, String playerId, String currencyId, long amountMinor, String reason) {
        requireMatches(LEGACY_LOUNGE_SINK_IDEMPOTENCY_KEY, idempotencyKey, "legacy lounge sink key");
        return currencyChargeHash(idempotencyKey, playerId, currencyId, amountMinor, reason);
    }

    /** {@code LegacySourceRefundContract} — existing {@code CurrencyCore} source formula, unchanged. */
    public static String legacySourceRefundHash(
            String idempotencyKey, String playerId, String currencyId, long amountMinor, String reason) {
        requireMatches(LEGACY_SOURCE_REFUND_IDEMPOTENCY_KEY, idempotencyKey, "legacy source refund key");
        return currencySourceHash(idempotencyKey, playerId, currencyId, amountMinor, reason);
    }

    /**
     * {@code LegacyLoungeMigrationEntitlementContract} — new canonical-JSON formula for the
     * zero-charge migration entitlement that re-creates an already-paid legacy purchase as Core mail.
     */
    public static String legacyLoungeMigrationEntitlementHash(
            String idempotencyKey,
            String playerId,
            String entitlementType,
            String canonicalPayloadJson,
            String payloadSha256,
            String legacyOpId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("canonicalPayloadJson", requireText(canonicalPayloadJson, "canonicalPayloadJson"));
        fields.put("entitlementType", requireText(entitlementType, "entitlementType"));
        fields.put("idempotencyKey", requireMigrationKey(idempotencyKey));
        fields.put("legacyOpId", requireText(legacyOpId, "legacyOpId"));
        fields.put("playerId", requireText(playerId, "playerId"));
        fields.put("payloadSha256", requireText(payloadSha256, "payloadSha256"));
        return CanonicalJson.encodeAndHashHex(fields);
    }

    /** {@code TraderSellSourceContract} — existing source formula with the fixed {@code trader_sell} reason. */
    public static String traderSellSourceHash(
            String idempotencyKey, String playerId, String currencyId, long amountMinor) {
        requireMatches(TRADER_SELL_IDEMPOTENCY_KEY, idempotencyKey, "trader sell key");
        return currencySourceHash(idempotencyKey, playerId, currencyId, amountMinor, "trader_sell");
    }

    /** {@code MinionSellSourceContract} — existing source formula with the fixed {@code minion_sell} reason. */
    public static String minionSellSourceHash(
            String idempotencyKey, String playerId, String currencyId, long amountMinor) {
        requireMatches(MINION_SELL_IDEMPOTENCY_KEY, idempotencyKey, "minion sell key");
        return currencySourceHash(idempotencyKey, playerId, currencyId, amountMinor, "minion_sell");
    }

    // ---------------------------------------------------------------------------------------------
    // Canonical tombstone (abort) hash
    // ---------------------------------------------------------------------------------------------

    /**
     * Canonical {@code ABORTED_FENCED} tombstone hash:
     * {@code hex("abort|"+kind+"|"+key+"|"+playerId+"|"+expectedPayloadHash)}.
     */
    public static String abortHash(
            String contractKind, String idempotencyKey, String playerId, String expectedPayloadHash) {
        return Sha256.hexOfUtf8(
                "abort|"
                        + requireText(contractKind, "contractKind")
                        + "|"
                        + requireKey(idempotencyKey)
                        + "|"
                        + requireText(playerId, "playerId")
                        + "|"
                        + requireText(expectedPayloadHash, "expectedPayloadHash"));
    }

    /** Tombstone hash for an {@link ExpectedOperationContract}; see {@link #abortHash(String, String, String, String)}. */
    public static String abortHash(ExpectedOperationContract contract) {
        Objects.requireNonNull(contract, "contract");
        return abortHash(
                contract.kind().name(),
                contract.idempotencyKey(),
                contract.playerId(),
                contract.expectedPayloadHash());
    }

    // ---------------------------------------------------------------------------------------------
    // Key format predicates
    // ---------------------------------------------------------------------------------------------

    public static boolean isEquipmentSinkIdempotencyKey(String idempotencyKey) {
        return matches(EQUIPMENT_SINK_IDEMPOTENCY_KEY, idempotencyKey);
    }

    public static boolean isLegacyLoungeSinkIdempotencyKey(String idempotencyKey) {
        return matches(LEGACY_LOUNGE_SINK_IDEMPOTENCY_KEY, idempotencyKey);
    }

    public static boolean isLegacySourceRefundIdempotencyKey(String idempotencyKey) {
        return matches(LEGACY_SOURCE_REFUND_IDEMPOTENCY_KEY, idempotencyKey);
    }

    public static boolean isLegacyMigrationIdempotencyKey(String idempotencyKey) {
        return matches(LEGACY_MIGRATION_IDEMPOTENCY_KEY, idempotencyKey);
    }

    public static boolean isTraderSellIdempotencyKey(String idempotencyKey) {
        return matches(TRADER_SELL_IDEMPOTENCY_KEY, idempotencyKey);
    }

    public static boolean isMinionSellIdempotencyKey(String idempotencyKey) {
        return matches(MINION_SELL_IDEMPOTENCY_KEY, idempotencyKey);
    }

    private static boolean matches(Pattern pattern, String value) {
        return value != null && pattern.matcher(value).matches();
    }

    private static String requireMatches(Pattern pattern, String value, String label) {
        if (!matches(pattern, value)) {
            throw new IllegalArgumentException("invalid " + label + ": " + value);
        }
        return value;
    }

    private static String requireEquipmentSinkKey(String idempotencyKey) {
        return requireMatches(EQUIPMENT_SINK_IDEMPOTENCY_KEY, idempotencyKey, "equipment sink key");
    }

    private static String requireMigrationKey(String idempotencyKey) {
        return requireMatches(LEGACY_MIGRATION_IDEMPOTENCY_KEY, idempotencyKey, "legacy migration key");
    }

    private static String requireKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey must not be blank");
        }
        return idempotencyKey;
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
