package dev.fugu.api.economy;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure-Java Treasury life-jobs boost SPI (no Bukkit/Paper types).
 *
 * <p>The boost decision (applicable or not, generation, rate, base amount, decision time) is
 * frozen into a {@link BoostContext} inside the same transaction as the base payout, and {@link
 * #tryApplyLifeJobsBoost} only reconciles it afterwards. Uniqueness is {@code (basePayoutId,
 * playerId)} — deliberately <em>without</em> generation — so a retry carrying a newer generation
 * can never create a second reservation. The default {@link #NOOP} reports {@link
 * BoostStatus#NOT_APPLICABLE} because no boost is configured; a real implementation must report
 * {@link BoostStatus#UNKNOWN} (never {@code NOT_APPLICABLE}) when applicability cannot be
 * determined or a failure occurs.
 */
public interface TreasuryBoostSpi {

    /** Boost outcome states. */
    enum BoostStatus {
        NOT_APPLICABLE,
        APPLIED,
        UNKNOWN,
        REJECTED
    }

    /**
     * Frozen boost decision captured at base-payout time. {@code generation} is {@code >= 1},
     * {@code rateBps} is {@code 0..10000} and {@code baseGrossMinor} is {@code >= 0}.
     */
    record BoostContext(
            boolean applicable, long generation, int rateBps, long baseGrossMinor, Instant decidedAt) {
        public BoostContext {
            if (generation < 1) {
                throw new IllegalArgumentException("generation must be >= 1: " + generation);
            }
            if (rateBps < 0 || rateBps > 10_000) {
                throw new IllegalArgumentException("rateBps must be 0..10000: " + rateBps);
            }
            if (baseGrossMinor < 0) {
                throw new IllegalArgumentException("baseGrossMinor must be >= 0: " + baseGrossMinor);
            }
            Objects.requireNonNull(decidedAt, "decidedAt");
        }
    }

    /**
     * Boost result. {@code APPLIED} carries the reservation and ledger-entry ids (and the applied
     * {@code boostMinor}); {@code NOT_APPLICABLE} carries neither id and zero amount; {@code
     * UNKNOWN} and {@code REJECTED} never carry a ledger-entry id or a positive amount. A {@code
     * UNKNOWN} result may still carry the reservation id frozen for the base payout.
     */
    record BoostResult(
            BoostStatus status, String reservationId, String ledgerEntryId, long boostMinor) {
        public BoostResult {
            Objects.requireNonNull(status, "status");
            if (boostMinor < 0) {
                throw new IllegalArgumentException("boostMinor must be >= 0: " + boostMinor);
            }
            if (reservationId != null && reservationId.isEmpty()) {
                throw new IllegalArgumentException("reservationId must be non-empty or null");
            }
            if (ledgerEntryId != null && ledgerEntryId.isEmpty()) {
                throw new IllegalArgumentException("ledgerEntryId must be non-empty or null");
            }
            switch (status) {
                case APPLIED -> {
                    if (reservationId == null || ledgerEntryId == null) {
                        throw new IllegalArgumentException(
                                "APPLIED requires reservationId and ledgerEntryId");
                    }
                }
                case NOT_APPLICABLE -> {
                    if (reservationId != null || ledgerEntryId != null || boostMinor != 0) {
                        throw new IllegalArgumentException(
                                "NOT_APPLICABLE requires null ids and zero boostMinor");
                    }
                }
                case UNKNOWN, REJECTED -> {
                    if (ledgerEntryId != null || boostMinor != 0) {
                        throw new IllegalArgumentException(
                                status + " requires null ledgerEntryId and zero boostMinor");
                    }
                }
            }
        }
    }

    /** Default unconfigured provider: every boost is not applicable. */
    TreasuryBoostSpi NOOP = new TreasuryBoostSpi() {};

    /**
     * Reconciles the frozen {@code ctx} decision for {@code basePayoutId} after the base payout
     * committed. Implementations reserve at most once per {@code (basePayoutId, playerId)}
     * regardless of the generation carried by {@code ctx}. The default {@link #NOOP} applies
     * nothing.
     */
    default BoostResult tryApplyLifeJobsBoost(
            String boostId, String basePayoutId, UUID playerId, long grossMinor, BoostContext ctx) {
        return new BoostResult(BoostStatus.NOT_APPLICABLE, null, null, 0L);
    }
}
