package dev.fugu.gacha;

import java.util.Set;

/**
 * B-248 slot settlement policy (design contract 5.4): frozen-at-acceptance legs 2–5, leg-5 jackpot
 * three-way classification, and the theoretical ticket-supply figures for the 35-spin pity.
 */
public final class SlotSettlementPolicy {
    public static final long JACKPOT_MIN_CLAIM_MINOR = 10_000L;
    public static final int SLOT_PITY_THRESHOLD = 35;

    /** Natural three-of-a-kind ticket probability at the 100-coin reference stake (design-fixed). */
    public static final double NATURAL_TICKET_P_100C = 0.0668405265;

    static final Set<String> DEFINITIVE_NOT_SENT =
            Set.of("INVALID_ARGUMENT", "VALIDATION_FAILED", "STALE_CONTROL_EPOCH");

    private SlotSettlementPolicy() {}

    public static int jackpotSliceBps(long profitMultiplier) {
        if (profitMultiplier >= 50L) return 10_000;
        if (profitMultiplier >= 20L) return 2_500;
        return 0;
    }

    public static boolean jackpotRequired(long profitMultiplier) {
        return jackpotSliceBps(profitMultiplier) > 0;
    }

    /** Ticket pity eligibility frozen at acceptance: SlotLuck never advances or grants pity. */
    public static boolean ticketEligible(long stakeMinor, long minStakeMinor, boolean slotLuckActive) {
        return !slotLuckActive && stakeMinor >= minStakeMinor;
    }

    public enum JackpotTransferClass {
        COMMITTED,
        DEFINITELY_NOT_SENT_REFUNDABLE,
        UNKNOWN_FROZEN
    }

    /**
     * Leg-5 transfer classification. Only a definitive not-sent result ({@code !replay} + one of
     * the three definite codes) may refund the claim; unknown/replay/exceptional results freeze
     * with no refund. Generation validity is checked by the caller before refunding.
     */
    public static JackpotTransferClass classifyJackpotTransfer(
            boolean hasError, String errorCode, boolean replay, String status, boolean opPresent) {
        String code = errorCode == null ? "" : errorCode.trim().toUpperCase(java.util.Locale.ROOT);
        if (!hasError && "OK".equals(code) && opPresent && "COMMITTED".equals(status) && !replay) {
            return JackpotTransferClass.COMMITTED;
        }
        if (!hasError && !replay && DEFINITIVE_NOT_SENT.contains(code)) {
            return JackpotTransferClass.DEFINITELY_NOT_SENT_REFUNDABLE;
        }
        return JackpotTransferClass.UNKNOWN_FROZEN;
    }

    /** Effective ticket-hit probability with the 35-spin pity: {@code p / (1-(1-p)^35)}. */
    public static double boostedTicketProbability(double naturalP) {
        if (naturalP <= 0.0) return 0.0;
        if (naturalP >= 1.0) return 1.0;
        return naturalP / (1.0 - Math.pow(1.0 - naturalP, SLOT_PITY_THRESHOLD));
    }

    public static double boostedTicketRelativeUplift(double naturalP) {
        if (naturalP <= 0.0) return 0.0;
        return boostedTicketProbability(naturalP) / naturalP - 1.0;
    }
}
