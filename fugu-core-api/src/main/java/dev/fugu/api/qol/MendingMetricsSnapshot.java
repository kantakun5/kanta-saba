package dev.fugu.api.qol;

/**
 * Better-mending operation metrics reported by {@link EnchantDurabilityQuerySpi#mendingMetrics()}.
 *
 * <p>Normalization: negative counters clamp to {@code 0}; a duration that is negative, {@code NaN}
 * or infinite is normalized to {@code NaN} (unknown) rather than a fabricated zero.
 *
 * @param txCount number of transactions recorded in {@code mending-ops.db}; negative values clamp
 *     to {@code 0}
 */
public record MendingMetricsSnapshot(
        long totalOps,
        long committedOps,
        long reviewRequiredOps,
        long rolledBackOps,
        long txCount,
        int queueDepth,
        double txWriteP95Ms,
        double txWriteMaxMs,
        double datSaveWriteP95Ms,
        double datSaveWriteMaxMs,
        double datSnapshotReadP95Ms,
        double datSnapshotReadMaxMs,
        boolean dbHealthy) {
    public MendingMetricsSnapshot {
        totalOps = Math.max(0L, totalOps);
        committedOps = Math.max(0L, committedOps);
        reviewRequiredOps = Math.max(0L, reviewRequiredOps);
        rolledBackOps = Math.max(0L, rolledBackOps);
        txCount = Math.max(0L, txCount);
        queueDepth = Math.max(0, queueDepth);
        txWriteP95Ms = sanitizeDuration(txWriteP95Ms);
        txWriteMaxMs = sanitizeDuration(txWriteMaxMs);
        datSaveWriteP95Ms = sanitizeDuration(datSaveWriteP95Ms);
        datSaveWriteMaxMs = sanitizeDuration(datSaveWriteMaxMs);
        datSnapshotReadP95Ms = sanitizeDuration(datSnapshotReadP95Ms);
        datSnapshotReadMaxMs = sanitizeDuration(datSnapshotReadMaxMs);
    }

    /** Backwards-compatible constructor without a transaction count ({@code txCount == 0}). */
    public MendingMetricsSnapshot(
            long totalOps,
            long committedOps,
            long reviewRequiredOps,
            long rolledBackOps,
            int queueDepth,
            double txWriteP95Ms,
            double txWriteMaxMs,
            double datSaveWriteP95Ms,
            double datSaveWriteMaxMs,
            double datSnapshotReadP95Ms,
            double datSnapshotReadMaxMs,
            boolean dbHealthy) {
        this(
                totalOps,
                committedOps,
                reviewRequiredOps,
                rolledBackOps,
                0L,
                queueDepth,
                txWriteP95Ms,
                txWriteMaxMs,
                datSaveWriteP95Ms,
                datSaveWriteMaxMs,
                datSnapshotReadP95Ms,
                datSnapshotReadMaxMs,
                dbHealthy);
    }

    private static double sanitizeDuration(double value) {
        return Double.isFinite(value) && value >= 0.0 ? value : Double.NaN;
    }

    /** All-zero snapshot ({@code txCount == 0}) with unknown ({@code NaN}) durations and an unhealthy DB flag. */
    public static MendingMetricsSnapshot empty() {
        return new MendingMetricsSnapshot(
                0L,
                0L,
                0L,
                0L,
                0L,
                0,
                Double.NaN,
                Double.NaN,
                Double.NaN,
                Double.NaN,
                Double.NaN,
                Double.NaN,
                false);
    }
}
