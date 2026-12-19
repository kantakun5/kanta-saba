package dev.fugu.gacha;

/**
 * B-248 delivery entitlement three-quantity invariant (design contract 2):
 * {@code confirmedDelivered + confirmedUndelivered + unknown == expected} at all times. Unknown
 * quantity is never derived by subtraction into undelivered; startup residue in {@code
 * DELIVERY_DISPATCHED_VERIFYING} moves the whole dispatched quantity to unknown.
 */
public final class GachaDeliveryProof {
    public static final String STATE_PENDING = "PENDING_DELIVERY";
    public static final String STATE_VERIFYING = "DELIVERY_DISPATCHED_VERIFYING";
    public static final String STATE_DELIVERED = "DELIVERED_INVENTORY_VERIFIED";
    public static final String STATE_PARTIAL = "PARTIAL_DELIVERED_PAUSED";
    public static final String STATE_UNKNOWN_FROZEN = "DELIVERY_UNKNOWN_FROZEN";

    private GachaDeliveryProof() {}

    public record Partition(int expected, int confirmedDelivered, int confirmedUndelivered, int unknown) {
        public Partition {
            if (expected < 0 || confirmedDelivered < 0 || confirmedUndelivered < 0 || unknown < 0) {
                throw new IllegalArgumentException("delivery quantities must be >= 0");
            }
            if (confirmedDelivered + confirmedUndelivered + unknown != expected) {
                throw new IllegalArgumentException(
                        "three-quantity invariant violated: "
                                + confirmedDelivered + "+" + confirmedUndelivered + "+" + unknown
                                + " != " + expected);
            }
        }

        public static Partition pending(int expected) {
            return new Partition(expected, 0, expected, 0);
        }

        public String state() {
            if (unknown > 0) return STATE_UNKNOWN_FROZEN;
            if (confirmedDelivered == expected && expected >= 0) return STATE_DELIVERED;
            if (confirmedDelivered > 0) return STATE_PARTIAL;
            return STATE_PENDING;
        }
    }

    /**
     * Post-mutation verification outcome. When every check passed ({@code allVerified}), delivered
     * grows by the verified delta and the remainder stays confirmed-undelivered. On ANY mismatch
     * after mutation, the actually-added memory quantity becomes unknown (never undelivered).
     */
    public record VerificationResult(Partition partition, String state) {}

    public static VerificationResult applyVerification(
            Partition before, int addedMemQty, int leftoverQty, int verifiedDelta, boolean allVerified) {
        if (before == null) {
            throw new IllegalArgumentException("before partition required");
        }
        if (addedMemQty < 0 || leftoverQty < 0 || verifiedDelta < 0) {
            throw new IllegalArgumentException("quantities must be >= 0");
        }
        if (addedMemQty + leftoverQty != before.confirmedUndelivered()) {
            throw new IllegalArgumentException(
                    "added+leftover must equal dispatched undelivered quantity");
        }
        if (!allVerified) {
            Partition after =
                    new Partition(
                            before.expected(),
                            before.confirmedDelivered(),
                            leftoverQty,
                            before.unknown() + addedMemQty);
            return new VerificationResult(after, after.state());
        }
        if (verifiedDelta != addedMemQty) {
            throw new IllegalArgumentException("verified delta must equal added memory quantity when verified");
        }
        Partition after =
                new Partition(
                        before.expected(),
                        before.confirmedDelivered() + verifiedDelta,
                        leftoverQty,
                        before.unknown());
        return new VerificationResult(after, after.state());
    }

    /** Startup residue: whole dispatched quantity moves to unknown, undelivered resets to 0. */
    public static Partition startupResidueToUnknown(Partition verifying, int dispatchedQty) {
        if (verifying == null || dispatchedQty < 0) {
            throw new IllegalArgumentException("verifying partition and dispatched qty required");
        }
        if (verifying.confirmedUndelivered() != dispatchedQty) {
            throw new IllegalArgumentException("dispatched qty must equal confirmed undelivered in VERIFYING");
        }
        return new Partition(
                verifying.expected(), verifying.confirmedDelivered(), 0, verifying.unknown() + dispatchedQty);
    }

    /** Pre-mutation recheck failure / full-inventory rollback: partition unchanged, never frozen. */
    public static Partition rollbackDispatch(Partition before) {
        if (before == null) {
            throw new IllegalArgumentException("before partition required");
        }
        return before;
    }

    public static boolean canDispatch(Partition partition) {
        return partition != null && partition.unknown() == 0 && partition.confirmedUndelivered() > 0;
    }
}
