package dev.fugu.gacha;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * B-248 payment contract (design contract 3, real {@code CurrencyCore} formulas): charge =
 * {@code "sink|"}-prefixed hash + reasons {@code gacha_common}/{@code gacha_ticket_shop}/
 * {@code gacha_reroll}; refund = unprefixed hash + reason {@code gacha_refund}. Classification of
 * the public {@code PostingResult} is strict three-way — a first-seen {@code replay=true} is never
 * treated as confirmed. Zero-cost actions never call Core and complete as {@code
 * FULFILLED_ZERO_COST}.
 */
public final class GachaPaymentPolicy {
    public static final String REASON_COMMON = "gacha_common";
    public static final String REASON_TICKET_SHOP = "gacha_ticket_shop";
    public static final String REASON_REROLL = "gacha_reroll";
    public static final String REASON_REFUND = "gacha_refund";

    public static final String STATE_PENDING_CHARGE = "PENDING_CHARGE";
    public static final String STATE_CHARGE_CONFIRMED_PENDING_FULFILL = "CHARGE_CONFIRMED_PENDING_FULFILL";
    public static final String STATE_CHARGE_REJECTED_DEFINITIVE = "CHARGE_REJECTED_DEFINITIVE";
    public static final String STATE_CHARGE_UNKNOWN_FROZEN = "CHARGE_UNKNOWN_FROZEN";
    public static final String STATE_FROZEN_AWAITING_CORE_RECONCILE = "FROZEN_AWAITING_CORE_RECONCILE";
    public static final String STATE_CHARGE_CONFIRMED_UNFULFILLED_FROZEN = "CHARGE_CONFIRMED_UNFULFILLED_FROZEN";
    public static final String STATE_REFUND_PENDING = "REFUND_PENDING";
    public static final String STATE_REFUND_UNKNOWN_FROZEN = "REFUND_UNKNOWN_FROZEN";
    public static final String STATE_REFUNDED = "REFUNDED";
    public static final String STATE_FULFILLED = "FULFILLED";
    public static final String STATE_FULFILLED_ZERO_COST = "FULFILLED_ZERO_COST";
    public static final String STATE_LEDGER_CONTRADICTION_FROZEN = "LEDGER_CONTRADICTION_FROZEN";

    /** All eight non-terminal/contradiction states that block the player (design 3.1). */
    public static final Set<String> BLOCKING_STATES =
            Set.of(
                    STATE_PENDING_CHARGE,
                    STATE_CHARGE_CONFIRMED_PENDING_FULFILL,
                    STATE_CHARGE_UNKNOWN_FROZEN,
                    STATE_CHARGE_CONFIRMED_UNFULFILLED_FROZEN,
                    STATE_REFUND_PENDING,
                    STATE_REFUND_UNKNOWN_FROZEN,
                    STATE_FROZEN_AWAITING_CORE_RECONCILE,
                    STATE_LEDGER_CONTRADICTION_FROZEN);

    private static final Set<String> CHARGE_DEFINITIVE_REJECT =
            Set.of("VALIDATION_FAILED", "INVALID_ARGUMENT", "STALE_CONTROL_EPOCH");
    private static final Set<String> REFUND_DEFINITIVE_REJECT =
            Set.of("INVALID_ARGUMENT", "STALE_CONTROL_EPOCH");

    private GachaPaymentPolicy() {}

    public static String chargeReason(String actionKind) {
        String kind = actionKind == null ? "" : actionKind.trim().toUpperCase(java.util.Locale.ROOT);
        return switch (kind) {
            case "COIN_CLASSIC", "COIN_COMPANION_NEW", "COIN_COMPANION_LEGACY" -> REASON_COMMON;
            case "TICKET_BUY" -> REASON_TICKET_SHOP;
            case "REROLL_ITEM", "REROLL_ENCHANT", "REROLL_LEVEL", "REROLL_FULL" -> REASON_REROLL;
            default -> throw new IllegalArgumentException("unknown payment action_kind: " + actionKind);
        };
    }

    public static String refundReason() {
        return REASON_REFUND;
    }

    /** Charge payload hash: {@code "sink|"} prefixed (real CurrencyCore.java:323-334). */
    public static String chargePayloadHash(
            String idemKey, String playerUuid, String currencyId, long amountMinor, String reason) {
        return SlotFingerprintSpec.sha256Hex(
                "sink|" + idemKey + "|" + playerUuid + "|" + currencyId + "|" + amountMinor + "|" + reason);
    }

    /** Refund payload hash: NO prefix (real CurrencyCore.java:287-296). */
    public static String refundPayloadHash(
            String idemKey, String playerUuid, String currencyId, long amountMinor, String reason) {
        return SlotFingerprintSpec.sha256Hex(
                idemKey + "|" + playerUuid + "|" + currencyId + "|" + amountMinor + "|" + reason);
    }

    public static String chargeExpectedLegsJson(String playerUuid, long amountMinor) {
        return "[{\"account\":\"" + playerUuid + "\",\"delta\":" + (-amountMinor)
                + "},{\"account\":\"system:sink\",\"delta\":" + amountMinor + "}]";
    }

    public static String refundExpectedLegsJson(String playerUuid, long amountMinor) {
        return "[{\"account\":\"system:source\",\"delta\":" + (-amountMinor)
                + "},{\"account\":\"" + playerUuid + "\",\"delta\":" + amountMinor + "}]";
    }

    public static String businessFingerprint(
            String attemptId, String playerUuid, String actionKind, String periodId, int ticketQty,
            int unitPriceMinor, String sessionId, long sessionVersion) {
        return GachaLedgerDb.businessFingerprint(
                attemptId, playerUuid, actionKind, periodId, ticketQty, unitPriceMinor, sessionId,
                sessionVersion);
    }

    public static boolean isZeroCost(long amountMinor) {
        return amountMinor == 0L;
    }

    /**
     * Charge three-way classification. {@code errorCode} is the {@code FuguErrorCode} name (or
     * {@code ""} when the future completed exceptionally / returned null).
     */
    public static String classifyCharge(
            boolean hasError, String errorCode, boolean replay, String status, boolean opPresent) {
        String code = errorCode == null ? "" : errorCode.trim().toUpperCase(java.util.Locale.ROOT);
        if (!hasError
                && "OK".equals(code)
                && opPresent
                && "COMMITTED".equals(status)
                && !replay) {
            return STATE_CHARGE_CONFIRMED_PENDING_FULFILL;
        }
        if (!hasError && !replay && CHARGE_DEFINITIVE_REJECT.contains(code)) {
            return STATE_CHARGE_REJECTED_DEFINITIVE;
        }
        if (!hasError && replay) {
            return STATE_FROZEN_AWAITING_CORE_RECONCILE;
        }
        return STATE_CHARGE_UNKNOWN_FROZEN;
    }

    /** Refund three-way classification (definitive reject returns to an unfulfilled-charge freeze). */
    public static String classifyRefund(
            boolean hasError, String errorCode, boolean replay, String status, boolean opPresent) {
        String code = errorCode == null ? "" : errorCode.trim().toUpperCase(java.util.Locale.ROOT);
        if (!hasError
                && "OK".equals(code)
                && opPresent
                && "COMMITTED".equals(status)
                && !replay) {
            return STATE_REFUNDED;
        }
        if (!hasError && !replay && REFUND_DEFINITIVE_REJECT.contains(code)) {
            return STATE_CHARGE_CONFIRMED_UNFULFILLED_FROZEN;
        }
        return STATE_REFUND_UNKNOWN_FROZEN;
    }

    public record RefundGuard(boolean allowed, String reason) {}

    /**
     * Append-only refund history guard (negative control): reissue/fulfill is forbidden whenever
     * the previous attempt outcome is unknown, a confirmed refund already exists, latest evidence
     * is missing/unknown, or the payment projection disagrees with the latest evidence.
     *
     * @param projectionRefundStatus latest projected refund status on {@code payment_attempts}
     *     (may be null/empty when no refund was ever projected)
     */
    public static RefundGuard evaluateRefundGuard(
            List<GachaLedgerDb.RefundHistoryRow> history,
            List<GachaLedgerDb.RefundEvidenceRow> evidence,
            boolean hasConfirmedRefundEvidence,
            String projectionRefundStatus) {
        if (hasConfirmedRefundEvidence) {
            return new RefundGuard(false, "confirmed refund already exists");
        }
        List<GachaLedgerDb.RefundHistoryRow> hist = history == null ? List.of() : history;
        List<GachaLedgerDb.RefundEvidenceRow> ev = evidence == null ? List.of() : evidence;
        if (hist.isEmpty()) {
            return new RefundGuard(true, "no previous refund attempt");
        }
        long latestSeq = hist.stream().mapToLong(GachaLedgerDb.RefundHistoryRow::refundSeq).max().orElse(0L);
        GachaLedgerDb.RefundEvidenceRow latest = null;
        for (GachaLedgerDb.RefundEvidenceRow row : ev) {
            if (row.refundSeq() == latestSeq && "RESULT".equalsIgnoreCase(String.valueOf(row.eventKind()))) {
                latest = row;
            }
        }
        if (latest == null) {
            return new RefundGuard(false, "previous refund attempt outcome unknown (no RESULT evidence)");
        }
        String status = latest.status() == null ? "" : latest.status().trim().toUpperCase(java.util.Locale.ROOT);
        if (status.isBlank() || status.contains("UNKNOWN") || status.contains("PENDING")) {
            return new RefundGuard(false, "previous refund attempt outcome unknown: " + status);
        }
        String projection =
                projectionRefundStatus == null
                        ? ""
                        : projectionRefundStatus.trim().toUpperCase(java.util.Locale.ROOT);
        if (!projection.isEmpty() && !projection.equals(status)) {
            return new RefundGuard(false, "projection/evidence mismatch: projection=" + projection + " evidence=" + status);
        }
        return new RefundGuard(true, "previous refund attempt definitively not refunded");
    }

    /** Action-kind completion-row existence table (design 3.3): which evidence proves fulfillment. */
    public static boolean isFulfillmentProven(String actionKind, String paymentState) {
        if (paymentState == null) {
            return false;
        }
        String state = paymentState.trim().toUpperCase(java.util.Locale.ROOT);
        return STATE_FULFILLED.equals(state) || STATE_FULFILLED_ZERO_COST.equals(state);
    }

    public static boolean isBlockingState(String state) {
        return state != null && BLOCKING_STATES.contains(state.trim().toUpperCase(java.util.Locale.ROOT));
    }

    static {
        Objects.requireNonNull(BLOCKING_STATES);
    }
}
