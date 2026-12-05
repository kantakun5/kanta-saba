package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Bet-sized coin tables (same RTP, different personality) and ticket chances that
 * sit a little off the overworld chest curve: dirt-common down, rare+ slightly up.
 * Higher stakes lean harder into that mix.
 */
final class SlotStakeOdds {
    /** 100 coin — old flat table. Tests and {@code /slot odds} treat this as the reference. */
    static final long REFERENCE_STAKE_MINOR = 10_000L;

    /** Preset stakes in minor (scale 2): 1 / 10 / 100 / 1000 / 10000 coin. */
    static final long[] STAKE_MINOR = {100L, 1_000L, 10_000L, 100_000L, 1_000_000L};

    private static final double[] TILT = {0.35, 0.50, 0.70, 0.85, 1.00};

    /**
     * Win weights per band, {@link SlotMath.Symbol} declaration order. Lose = 10000 − sum.
     * A win pays multiplier × stake (stake included), so each band's cash return is
     * 9800 / 10000 = 98%. Apple is 35 lighter than the old 98.70% profit-only table.
     */
    private static final int[][] WIN_WEIGHTS = {
        {1380, 450, 250, 80, 70, 35, 18},
        {1170, 320, 200, 90, 90, 55, 30},
        {305, 230, 160, 100, 120, 90, 55},
        {175, 150, 120, 90, 110, 111, 69},
        {55, 80, 80, 70, 90, 120, 91}
    };

    private SlotStakeOdds() {}

    static int bandIndex(long stakeMinor) {
        long stake = Math.max(1L, stakeMinor);
        int best = 0;
        long bestDist = Math.abs(stake - STAKE_MINOR[0]);
        for (int i = 1; i < STAKE_MINOR.length; i++) {
            long dist = Math.abs(stake - STAKE_MINOR[i]);
            if (dist < bestDist || dist == bestDist) {
                bestDist = dist;
                best = i;
            }
        }
        return best;
    }

    static long bandStakeMinor(int band) {
        return STAKE_MINOR[clampBand(band)];
    }

    static int[] winWeights(long stakeMinor) {
        return WIN_WEIGHTS[bandIndex(stakeMinor)].clone();
    }

    static int loseWeight(long stakeMinor) {
        int sum = 0;
        for (int weight : WIN_WEIGHTS[bandIndex(stakeMinor)]) {
            sum += weight;
        }
        return SlotMath.DENOMINATOR - sum;
    }

    static double hitPercent(long stakeMinor) {
        int hit = 0;
        for (int weight : WIN_WEIGHTS[bandIndex(stakeMinor)]) {
            hit += weight;
        }
        return hit * 100.0 / SlotMath.DENOMINATOR;
    }

    static double symbolPercent(long stakeMinor, SlotMath.Symbol symbol) {
        if (symbol == null) {
            return 0.0;
        }
        return WIN_WEIGHTS[bandIndex(stakeMinor)][symbol.ordinal()] * 100.0 / SlotMath.DENOMINATOR;
    }

    static double ticketPayPercent(GachaTicketItems.Rarity rarity, long stakeMinor) {
        return ticketChancePct(rarity, stakeMinor) * SlotMath.TICKET_ALIGN_THREE_PCT / 100.0;
    }

    static double tilt(long stakeMinor) {
        return TILT[bandIndex(stakeMinor)];
    }

    /** In-play % for a chest-loot rarity. Not chest loot (極上) is 0. */
    static double ticketChancePct(GachaTicketItems.Rarity rarity, long stakeMinor) {
        if (rarity == null || !rarity.chestLoot()) {
            return 0.0;
        }
        double chest = GachaChestListener.chance(rarity, false);
        double tilt = tilt(stakeMinor);
        double stakeScale =
                stakeMinor >= REFERENCE_STAKE_MINOR
                        ? 1.0
                        : Math.max(0.0, (double) stakeMinor / REFERENCE_STAKE_MINOR);
        return chest * (1.0 + tilt * (ticketTilt(rarity) - 1.0)) * stakeScale;
    }

    /**
     * Full-tilt multiplier vs the overworld chest table. Commons compressed,
     * Ultimate+ only a nudge — this is an extra, not a second gacha.
     */
    static double ticketTilt(GachaTicketItems.Rarity rarity) {
        return switch (rarity) {
            case DIRT -> 0.70;
            case POTETO -> 0.80;
            case COMMON -> 0.85;
            case UNCOMMON -> 1.05;
            case RARE -> 1.15;
            case EPIC -> 1.20;
            case ULTIMATE -> 1.25;
            case LEGENDARY -> 1.30;
            case GODLIKE -> 1.30;
            case MORIMORI -> 1.35;
            case GOKUJO -> 0.0;
        };
    }

    /** Weight × multiplier. This is the cash-return numerator: a win pays multiplier × stake. */
    static long rtpNumerator(long stakeMinor) {
        int[] wins = WIN_WEIGHTS[bandIndex(stakeMinor)];
        SlotMath.Symbol[] symbols = SlotMath.Symbol.values();
        long sum = 0L;
        for (int i = 0; i < symbols.length; i++) {
            sum += (long) wins[i] * symbols[i].profitMultiplier();
        }
        return sum;
    }

    static List<String> oddsLines() {
        List<String> lines = new ArrayList<>();
        lines.add("3リール・コイン本線 / チケットはおまけ");
        lines.add(
                "理論RTP ≈ "
                        + String.format(Locale.ROOT, "%.2f", rtpNumerator(REFERENCE_STAKE_MINOR) * 100.0 / SlotMath.DENOMINATOR)
                        + "%（どの賭け金でも）");
        lines.add("当たりは賭け金×倍率（込み）。はずれは没収");
        lines.add("§7低額ほど小当たり、高額ほど金・トーテム");
        for (long stake : STAKE_MINOR) {
            if (stake < REFERENCE_STAKE_MINOR) {
                continue;
            }
            int[] wins = WIN_WEIGHTS[bandIndex(stake)];
            int hit = 0;
            for (int weight : wins) {
                hit += weight;
            }
            int totem = wins[SlotMath.Symbol.TOTEM.ordinal()];
            lines.add(
                    "§7"
                            + majorLabel(stake)
                            + " §f当たり "
                            + formatPct(hit * 100.0 / SlotMath.DENOMINATOR)
                            + "%  トーテム "
                            + formatPct(totem * 100.0 / SlotMath.DENOMINATOR)
                            + "%");
        }
        for (SlotMath.Symbol symbol : SlotMath.Symbol.values()) {
            lines.add("§7" + symbol.label() + "×3 §f→ ×" + symbol.profitMultiplier() + "（賭け金込み）");
        }
        lines.add("§7はずれ §f→ 賭け金没収");
        lines.add(
                "§eおまけ §f宝箱よりダート〜コモン減、レア以上は微増。高額ほどその差。3つ揃いだけ×"
                        + SlotMath.TICKET_PAYOUT
                        + "（揃い "
                        + SlotMath.TICKET_ALIGN_THREE_PCT
                        + "%）");
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (!rarity.chestLoot()) {
                continue;
            }
            double chest = GachaChestListener.chance(rarity, false);
            lines.add(
                    "§8  "
                            + GachaJaNames.ticketRarity(rarity)
                            + " 宝箱 "
                            + formatPct(chest)
                            + "% → "
                            + formatPct(ticketChancePct(rarity, REFERENCE_STAKE_MINOR))
                            + " / "
                            + formatPct(ticketChancePct(rarity, 100_000L))
                            + " / "
                            + formatPct(ticketChancePct(rarity, STAKE_MINOR[STAKE_MINOR.length - 1]))
                            + "%  (100 / 1000 / 10000)");
        }
        return lines;
    }

    private static String majorLabel(long stakeMinor) {
        long major = stakeMinor / 100L;
        return major + "コイン";
    }

    private static int clampBand(int band) {
        if (band < 0) {
            return 0;
        }
        if (band >= STAKE_MINOR.length) {
            return STAKE_MINOR.length - 1;
        }
        return band;
    }

    private static String formatPct(double pct) {
        if (pct >= 1.0) {
            return String.format(Locale.ROOT, "%.1f", pct);
        }
        if (pct >= 0.01) {
            return String.format(Locale.ROOT, "%.2f", pct);
        }
        return String.format(Locale.ROOT, "%.4f", pct);
    }
}
