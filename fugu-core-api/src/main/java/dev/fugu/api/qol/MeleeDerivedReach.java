package dev.fugu.api.qol;

/**
 * Melee reach values derived from enchantments (sweeping edge / piercing) plus channeling and
 * wind-burst state, as reported by {@link EnchantDurabilityQuerySpi#inspectMeleeDerivedReach}.
 *
 * <p>Fail-closed validation: any negative count, or a radius that is negative, {@code NaN},
 * infinite, or greater than {@link #MAX_RADIUS_METERS}, downgrades the snapshot to the
 * {@link #unknown(String)} shape in the compact constructor, so direct construction is treated
 * exactly like the {@link #known} factory.
 */
public record MeleeDerivedReach(
        boolean known,
        int sweepingSoft,
        double sweepingRadiusMeters,
        int piercingSoft,
        double piercingMeters,
        boolean channelingActive,
        int windBurstLevel,
        String reason) {
    public static final double MAX_RADIUS_METERS = 64.0;

    public MeleeDerivedReach {
        reason = reason == null ? "" : reason;
        boolean invalid =
                sweepingSoft < 0
                        || piercingSoft < 0
                        || windBurstLevel < 0
                        || !Double.isFinite(sweepingRadiusMeters)
                        || !Double.isFinite(piercingMeters)
                        || sweepingRadiusMeters < 0.0
                        || piercingMeters < 0.0
                        || sweepingRadiusMeters > MAX_RADIUS_METERS
                        || piercingMeters > MAX_RADIUS_METERS;
        if (invalid) {
            if (reason.isBlank()) {
                reason = "invalid melee derived reach";
            }
            known = false;
        }
        if (!known) {
            sweepingSoft = 0;
            sweepingRadiusMeters = Double.NaN;
            piercingSoft = 0;
            piercingMeters = Double.NaN;
            channelingActive = false;
            windBurstLevel = 0;
            if (reason.isBlank()) {
                reason = "unknown";
            }
        }
    }

    public static MeleeDerivedReach known(
            int sweepingSoft,
            double sweepingRadiusMeters,
            int piercingSoft,
            double piercingMeters,
            boolean channelingActive,
            int windBurstLevel) {
        return known(
                sweepingSoft,
                sweepingRadiusMeters,
                piercingSoft,
                piercingMeters,
                channelingActive,
                windBurstLevel,
                "");
    }

    public static MeleeDerivedReach known(
            int sweepingSoft,
            double sweepingRadiusMeters,
            int piercingSoft,
            double piercingMeters,
            boolean channelingActive,
            int windBurstLevel,
            String reason) {
        return new MeleeDerivedReach(
                true,
                sweepingSoft,
                sweepingRadiusMeters,
                piercingSoft,
                piercingMeters,
                channelingActive,
                windBurstLevel,
                reason);
    }

    public static MeleeDerivedReach unknown() {
        return unknown("unknown");
    }

    public static MeleeDerivedReach unknown(String reason) {
        return new MeleeDerivedReach(false, 0, Double.NaN, 0, Double.NaN, false, 0, reason);
    }
}
