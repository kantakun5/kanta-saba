package dev.fugu.enchant;

/**
 * Luck of the Sea: extra catch copies scale to {@code extrasAtMax} at soft-cap. Gacha fishing gate
 * multiplier matches FuguGacha ({@code 1× → 10×} across the same cap).
 */
public final class LuckOfTheSeaBridge {
    /** Must stay in sync with {@code GachaFishingOdds.GATE_MULTIPLIER_AT_MAX}. */
    public static final double GACHA_GATE_MULTIPLIER_AT_MAX = 10.0;
    /** Must stay in sync with {@code GachaFishingOdds.BASE_CHANCE}. */
    public static final double GACHA_BASE_CHANCE = 1.0 / 50.0;

    private LuckOfTheSeaBridge() {}

    public static int extraItems(int soft, int softCap, int extrasAtMax) {
        if (soft <= 0 || extrasAtMax <= 0) {
            return 0;
        }
        int cap = capOrDefault(softCap);
        int n = (int) Math.round(extrasAtMax * (soft / (double) cap));
        return Math.max(0, Math.min(extrasAtMax, n));
    }

    /** Gate multiplier: {@code 1×} at luck 0 → {@link #GACHA_GATE_MULTIPLIER_AT_MAX}× at cap. */
    public static double gachaGateMultiplier(int soft, int softCap) {
        int cap = capOrDefault(softCap);
        int luck = Math.max(0, Math.min(cap, soft));
        double t = luck / (double) cap;
        return 1.0 + (GACHA_GATE_MULTIPLIER_AT_MAX - 1.0) * t;
    }

    public static double gachaTicketChance(int soft, int softCap) {
        return Math.min(1.0, GACHA_BASE_CHANCE * gachaGateMultiplier(soft, softCap));
    }

    private static int capOrDefault(int softCap) {
        return softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
    }
}
