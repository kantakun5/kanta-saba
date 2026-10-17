package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * 3-reel coin slot. Coin tables change with stake (same RTP, different personality).
 * Ticket extras sit a little off the overworld-chest (D-030) curve, then a second
 * align roll: only three-of-a-kind pays. Last-reel {@code peka} is presentation.
 */
public final class SlotMath {
    public static final int TICKET_PAYOUT = 3;
    /** When a chest rarity is in play, chance the three reels actually line up. */
    public static final int TICKET_ALIGN_THREE_PCT = 30;
    static final int TICKET_ALIGN_TWO_PCT = 45;
    /** Coin multiplier at which titles are skipped and FX/announce get loud. */
    public static final long HYPE_MULT = 8L;
    static final int DENOMINATOR = 10_000;

    public enum Symbol {
        APPLE(Material.APPLE, "リンゴ", 2, false),
        EMERALD(Material.EMERALD, "エメラルド", 4, false),
        BELL(Material.BELL, "ベル", 8, false),
        FIREWORK(Material.FIREWORK_ROCKET, "花火", 10, false),
        DIAMOND(Material.DIAMOND, "ダイヤモンド", 12, false),
        GOLD(Material.GOLD_BLOCK, "金ブロック", 20, true),
        TOTEM(Material.TOTEM_OF_UNDYING, "トーテム", 50, true);

        private final Material material;
        private final String label;
        private final int profitMultiplier;
        private final boolean pekaSymbol;

        Symbol(Material material, String label, int profitMultiplier, boolean pekaSymbol) {
            this.material = material;
            this.label = label;
            this.profitMultiplier = profitMultiplier;
            this.pekaSymbol = pekaSymbol;
        }

        public Material material() {
            return material;
        }

        public String label() {
            return label;
        }

        public int profitMultiplier() {
            return profitMultiplier;
        }

        public boolean pekaSymbol() {
            return pekaSymbol;
        }

        public ItemStack icon() {
            return new ItemStack(material);
        }
    }

    public record SpinResult(
            Symbol[] reels,
            long profitMultiplier,
            OutcomeKind kind,
            List<GachaTicketItems.Rarity> ticketBonuses,
            boolean peka,
            GachaTicketItems.Rarity[] ticketFaces) {
        public SpinResult(
                Symbol[] reels,
                long profitMultiplier,
                OutcomeKind kind,
                List<GachaTicketItems.Rarity> ticketBonuses,
                boolean peka) {
            this(reels, profitMultiplier, kind, ticketBonuses, peka, null);
        }

        public SpinResult {
            if (reels == null || reels.length != 3) {
                throw new IllegalArgumentException("need 3 reels");
            }
            ticketBonuses = ticketBonuses == null ? List.of() : List.copyOf(ticketBonuses);
            ticketFaces = normalizeFaces(ticketBonuses, ticketFaces);
        }

        public boolean coinWin() {
            return profitMultiplier > 0L;
        }

        public boolean win() {
            return coinWin();
        }

        public boolean hasTicketBonus() {
            return !ticketBonuses.isEmpty();
        }

        public GachaTicketItems.Rarity bestTicket() {
            GachaTicketItems.Rarity best = null;
            int spec = -1;
            for (GachaTicketItems.Rarity rarity : ticketBonuses) {
                int rank = ticketSpectacle(rarity);
                if (rank > spec) {
                    spec = rank;
                    best = rarity;
                }
            }
            return best;
        }

        public GachaTicketItems.Rarity ticketFace(int index) {
            if (ticketFaces == null || index < 0 || index >= ticketFaces.length) {
                return null;
            }
            return ticketFaces[index];
        }

        public boolean showsTicket(int index) {
            return ticketFace(index) != null;
        }

        public String displayLine() {
            return reels[0].label() + " | " + reels[1].label() + " | " + reels[2].label();
        }

        public String ticketDisplayLine() {
            GachaTicketItems.Rarity best = bestTicket();
            String label = plainTicketLabel(best);
            return label + " | " + label + " | " + label;
        }

        public String visualLine() {
            return faceLabel(0) + " | " + faceLabel(1) + " | " + faceLabel(2);
        }

        private String faceLabel(int index) {
            GachaTicketItems.Rarity face = ticketFace(index);
            if (face != null) {
                return plainTicketLabel(face);
            }
            return reels[index].label();
        }

        public boolean hypeCoin() {
            return profitMultiplier >= HYPE_MULT;
        }
    }

    public enum OutcomeKind {
        LOSE,
        THREE_OF_A_KIND
    }

    private record WeightedOutcome(OutcomeKind kind, Symbol symbol, int weight, int profitMultiplier) {}

    private SlotMath() {}

    public static SpinResult roll() {
        return roll(ThreadLocalRandom.current(), SlotLuck.current(), SlotStakeOdds.REFERENCE_STAKE_MINOR);
    }

    public static SpinResult roll(long stakeMinor) {
        return roll(ThreadLocalRandom.current(), SlotLuck.current(), stakeMinor);
    }

    static SpinResult roll(Random random) {
        return roll(random, SlotLuck.NONE, SlotStakeOdds.REFERENCE_STAKE_MINOR);
    }

    static SpinResult roll(Random random, SlotLuck luck) {
        return roll(random, luck, SlotStakeOdds.REFERENCE_STAKE_MINOR);
    }

    static SpinResult roll(Random random, SlotLuck luck, long stakeMinor) {
        if (luck == null) {
            luck = SlotLuck.NONE;
        }
        List<WeightedOutcome> table = tableFor(luck, stakeMinor);
        int total = 0;
        for (WeightedOutcome outcome : table) {
            total += outcome.weight;
        }
        if (total <= 0) {
            return materialize(bandTable(stakeMinor).get(0), random, luck, stakeMinor);
        }
        int ticket = random.nextInt(total);
        int cursor = 0;
        for (WeightedOutcome outcome : table) {
            cursor += outcome.weight;
            if (ticket < cursor) {
                return materialize(outcome, random, luck, stakeMinor);
            }
        }
        return materialize(table.get(table.size() - 1), random, luck, stakeMinor);
    }

    static List<WeightedOutcome> bandTable(long stakeMinor) {
        int[] wins = SlotStakeOdds.winWeights(stakeMinor);
        List<WeightedOutcome> table = new ArrayList<>();
        table.add(new WeightedOutcome(OutcomeKind.LOSE, null, SlotStakeOdds.loseWeight(stakeMinor), 0));
        Symbol[] symbols = Symbol.values();
        for (int i = 0; i < symbols.length; i++) {
            Symbol symbol = symbols[i];
            table.add(
                    new WeightedOutcome(
                            OutcomeKind.THREE_OF_A_KIND, symbol, wins[i], symbol.profitMultiplier()));
        }
        return List.copyOf(table);
    }

    static List<WeightedOutcome> tableFor(SlotLuck luck, long stakeMinor) {
        List<WeightedOutcome> base = bandTable(stakeMinor);
        if (luck == null || luck == SlotLuck.NONE) {
            return base;
        }
        if (luck.forceSymbol() != null) {
            Symbol s = luck.forceSymbol();
            return List.of(new WeightedOutcome(OutcomeKind.THREE_OF_A_KIND, s, DENOMINATOR, s.profitMultiplier()));
        }
        int origWin = 0;
        for (WeightedOutcome outcome : base) {
            if (outcome.kind == OutcomeKind.THREE_OF_A_KIND) {
                origWin += outcome.weight;
            }
        }
        final int targetWin;
        if (luck.coinWinPercent().isPresent()) {
            targetWin =
                    clampWeight(
                            (int)
                                    Math.round(
                                            DENOMINATOR * luck.coinWinPercent().getAsDouble() / 100.0));
        } else if (luck.coinBoost() != 1.0) {
            targetWin = clampWeight((int) Math.round(origWin * luck.coinBoost()));
        } else {
            return base;
        }
        return scaleWinWeights(base, targetWin, origWin);
    }

    static List<WeightedOutcome> scaleWinWeights(List<WeightedOutcome> base, int targetWin, int origWin) {
        List<WeightedOutcome> wins = new ArrayList<>();
        for (WeightedOutcome outcome : base) {
            if (outcome.kind == OutcomeKind.THREE_OF_A_KIND) {
                wins.add(outcome);
            }
        }
        int[] weights = new int[wins.size()];
        int used = 0;
        if (origWin > 0 && targetWin > 0 && !wins.isEmpty()) {
            for (int i = 0; i < wins.size(); i++) {
                weights[i] = (int) Math.round(wins.get(i).weight * (targetWin / (double) origWin));
                used += weights[i];
            }
            int idx = weights.length - 1;
            while (used > targetWin && idx >= 0) {
                int cut = Math.min(weights[idx], used - targetWin);
                weights[idx] -= cut;
                used -= cut;
                idx--;
            }
            if (used < targetWin) {
                weights[weights.length - 1] += targetWin - used;
            }
        }
        List<WeightedOutcome> scaled = new ArrayList<>();
        scaled.add(new WeightedOutcome(OutcomeKind.LOSE, null, DENOMINATOR - targetWin, 0));
        for (int i = 0; i < wins.size(); i++) {
            WeightedOutcome outcome = wins.get(i);
            scaled.add(
                    new WeightedOutcome(
                            outcome.kind, outcome.symbol, weights[i], outcome.profitMultiplier));
        }
        return List.copyOf(scaled);
    }

    private static int clampWeight(int weight) {
        return Math.max(0, Math.min(DENOMINATOR, weight));
    }

    private static SpinResult materialize(
            WeightedOutcome outcome, Random random, SlotLuck luck, long stakeMinor) {
        boolean coinWin = outcome.kind == OutcomeKind.THREE_OF_A_KIND && outcome.symbol != null;
        TicketRoll tickets = rollTicketScene(random, luck, coinWin, stakeMinor);
        if (coinWin) {
            Symbol s = outcome.symbol;
            boolean peka = resolvePeka(luck, s.pekaSymbol() || random.nextInt(100) < 18);
            return new SpinResult(
                    new Symbol[] {s, s, s},
                    outcome.profitMultiplier,
                    outcome.kind,
                    tickets.paid(),
                    peka,
                    tickets.faces());
        }
        boolean pekaMiss = random.nextInt(10) < 3;
        boolean peka = resolvePeka(luck, pekaMiss || random.nextInt(100) < 12);
        Symbol[] reels = pekaMiss ? totemNearMiss(random) : randomLosingReels(random);
        return new SpinResult(reels, 0L, OutcomeKind.LOSE, tickets.paid(), peka, tickets.faces());
    }

    private static boolean resolvePeka(SlotLuck luck, boolean natural) {
        if (luck != null && luck.forcePeka().isPresent()) {
            return luck.forcePeka().get();
        }
        return natural;
    }

    record TicketRoll(
            List<GachaTicketItems.Rarity> paid, GachaTicketItems.Rarity[] faces, GachaTicketItems.Rarity inPlay) {}

    /** Paid rarities only (3-of-a-kind after the chest-in-play roll). */
    static List<GachaTicketItems.Rarity> rollTicketBonuses(Random random) {
        return rollTicketBonuses(random, SlotLuck.NONE);
    }

    static List<GachaTicketItems.Rarity> rollTicketBonuses(Random random, SlotLuck luck) {
        return rollTicketScene(random, luck, false, SlotStakeOdds.REFERENCE_STAKE_MINOR).paid();
    }

    static TicketRoll rollTicketScene(Random random, SlotLuck luck, boolean hideTeaseOnCoinWin) {
        return rollTicketScene(random, luck, hideTeaseOnCoinWin, SlotStakeOdds.REFERENCE_STAKE_MINOR);
    }

    static TicketRoll rollTicketScene(
            Random random, SlotLuck luck, boolean hideTeaseOnCoinWin, long stakeMinor) {
        if (luck != null && luck.forceTicket() != null) {
            GachaTicketItems.Rarity forced = luck.forceTicket();
            return new TicketRoll(
                    List.of(forced),
                    new GachaTicketItems.Rarity[] {forced, forced, forced},
                    forced);
        }
        double boost = luck == null ? 1.0 : luck.ticketBoost();
        GachaTicketItems.Rarity inPlay = rollInPlay(random, boost, stakeMinor);
        GachaTicketItems.Rarity[] faces = new GachaTicketItems.Rarity[3];
        if (inPlay != null) {
            int count = rollAlignCount(random);
            if (hideTeaseOnCoinWin && count < 3) {
                return new TicketRoll(List.of(), faces, inPlay);
            }
            placeTicketFaces(faces, inPlay, count, random);
            List<GachaTicketItems.Rarity> paid = count == 3 ? List.of(inPlay) : List.of();
            return new TicketRoll(paid, faces, inPlay);
        }
        if (!hideTeaseOnCoinWin && random.nextInt(100) < 18) {
            faces[random.nextInt(3)] = randomChestTicket(random, stakeMinor);
        }
        return new TicketRoll(List.of(), faces, null);
    }

    static GachaTicketItems.Rarity rollInPlay(Random random, double boost) {
        return rollInPlay(random, boost, SlotStakeOdds.REFERENCE_STAKE_MINOR);
    }

    static GachaTicketItems.Rarity rollInPlay(Random random, double boost, long stakeMinor) {
        double roll = random.nextDouble() * 100.0;
        double cursor = 0.0;
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (!rarity.chestLoot()) {
                continue;
            }
            cursor += SlotStakeOdds.ticketChancePct(rarity, stakeMinor) * Math.max(0.0, boost);
            if (roll < cursor) {
                return rarity;
            }
        }
        return null;
    }

    static int rollAlignCount(Random random) {
        int roll = random.nextInt(100);
        if (roll < TICKET_ALIGN_THREE_PCT) {
            return 3;
        }
        if (roll < TICKET_ALIGN_THREE_PCT + TICKET_ALIGN_TWO_PCT) {
            return 2;
        }
        return 1;
    }

    static void placeTicketFaces(
            GachaTicketItems.Rarity[] faces, GachaTicketItems.Rarity rarity, int count, Random random) {
        Arrays.fill(faces, null);
        if (count >= 3) {
            Arrays.fill(faces, rarity);
            return;
        }
        if (count <= 0) {
            return;
        }
        if (count == 2) {
            int miss = random.nextInt(4) == 0 ? random.nextInt(3) : 2;
            for (int i = 0; i < 3; i++) {
                if (i != miss) {
                    faces[i] = rarity;
                }
            }
            return;
        }
        faces[random.nextInt(3)] = rarity;
    }

    static GachaTicketItems.Rarity randomChestTicket(Random random) {
        return randomChestTicket(random, SlotStakeOdds.REFERENCE_STAKE_MINOR);
    }

    static GachaTicketItems.Rarity randomChestTicket(Random random, long stakeMinor) {
        List<GachaTicketItems.Rarity> loot = new ArrayList<>();
        double total = 0.0;
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (!rarity.chestLoot()) {
                continue;
            }
            loot.add(rarity);
            total += SlotStakeOdds.ticketChancePct(rarity, stakeMinor);
        }
        double ticket = random.nextDouble() * total;
        for (GachaTicketItems.Rarity rarity : loot) {
            ticket -= SlotStakeOdds.ticketChancePct(rarity, stakeMinor);
            if (ticket < 0.0) {
                return rarity;
            }
        }
        return GachaTicketItems.Rarity.DIRT;
    }

    private static GachaTicketItems.Rarity[] normalizeFaces(
            List<GachaTicketItems.Rarity> bonuses, GachaTicketItems.Rarity[] faces) {
        if (faces != null && faces.length == 3) {
            return faces.clone();
        }
        GachaTicketItems.Rarity[] out = new GachaTicketItems.Rarity[3];
        if (bonuses != null && !bonuses.isEmpty()) {
            GachaTicketItems.Rarity best = bonuses.get(0);
            int spec = ticketSpectacle(best);
            for (GachaTicketItems.Rarity rarity : bonuses) {
                int rank = ticketSpectacle(rarity);
                if (rank > spec) {
                    spec = rank;
                    best = rarity;
                }
            }
            Arrays.fill(out, best);
        }
        return out;
    }

    private static String plainTicketLabel(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return "チケット";
        }
        return GachaJaNames.ticketRarity(rarity).replaceAll("§[0-9A-FK-ORa-fk-or]", "");
    }

    static int weightPpm(GachaTicketItems.Rarity rarity) {
        return (int) Math.round(SlotStakeOdds.ticketChancePct(rarity, SlotStakeOdds.REFERENCE_STAKE_MINOR) * 10_000.0);
    }

    static int weightPpm(GachaTicketItems.Rarity rarity, long stakeMinor) {
        return (int) Math.round(SlotStakeOdds.ticketChancePct(rarity, stakeMinor) * 10_000.0);
    }

    static Symbol[] totemNearMiss(Random random) {
        Symbol other;
        do {
            other = randomSymbol(random);
        } while (other == Symbol.TOTEM);
        int miss = 2;
        if (random.nextInt(5) == 0) {
            miss = random.nextInt(3);
        }
        Symbol[] reels = {Symbol.TOTEM, Symbol.TOTEM, Symbol.TOTEM};
        reels[miss] = other;
        return reels;
    }

    static Symbol[] randomLosingReels(Random random) {
        if (random.nextInt(10) < 4) {
            Symbol match = randomSymbol(random);
            Symbol other;
            do {
                other = randomSymbol(random);
            } while (other == match);
            int miss = random.nextInt(3);
            Symbol[] near = new Symbol[] {match, match, match};
            near[miss] = other;
            return near;
        }
        Symbol[] reels = new Symbol[3];
        for (int attempt = 0; attempt < 64; attempt++) {
            reels[0] = randomSymbol(random);
            reels[1] = randomSymbol(random);
            reels[2] = randomSymbol(random);
            if (!isThreeOfAKind(reels)) {
                return reels;
            }
        }
        reels[0] = Symbol.APPLE;
        reels[1] = Symbol.BELL;
        reels[2] = Symbol.DIAMOND;
        return reels;
    }

    static boolean isThreeOfAKind(Symbol[] reels) {
        return reels[0] == reels[1] && reels[1] == reels[2];
    }

    private static Symbol randomSymbol(Random random) {
        return Symbol.values()[random.nextInt(Symbol.values().length)];
    }

    /** Higher = rarer coin symbol (used to scale win FX). */
    public static int coinSpectacle(Symbol symbol) {
        if (symbol == null) {
            return 0;
        }
        return switch (symbol) {
            case APPLE -> 1;
            case EMERALD -> 2;
            case BELL -> 3;
            case DIAMOND -> 4;
            case FIREWORK -> 5;
            case GOLD -> 6;
            case TOTEM -> 7;
        };
    }

    /** Higher = rarer ticket (used to scale bonus FX). */
    public static int ticketSpectacle(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return 0;
        }
        return switch (rarity) {
            case DIRT -> 1;
            case POTETO -> 2;
            case COMMON -> 3;
            case UNCOMMON -> 4;
            case RARE -> 5;
            case EPIC -> 6;
            case ULTIMATE -> 7;
            case LEGENDARY -> 8;
            case GODLIKE -> 9;
            case MORIMORI -> 10;
            case GOKUJO -> 11;
        };
    }

    public static boolean ultimateOrAbove(GachaTicketItems.Rarity rarity) {
        return ticketSpectacle(rarity) >= ticketSpectacle(GachaTicketItems.Rarity.ULTIMATE);
    }

    public static int bestTicketSpectacle(List<GachaTicketItems.Rarity> bonuses) {
        int best = 0;
        if (bonuses == null) {
            return 0;
        }
        for (GachaTicketItems.Rarity rarity : bonuses) {
            best = Math.max(best, ticketSpectacle(rarity));
        }
        return best;
    }

    /**
     * Minor returned to the player. A win pays {@code profitMultiplier × stake} and that figure
     * already includes the stake. A loss pays 0.
     */
    public static long cashPayoutMinor(long profitMultiplier, long stakeMinor) {
        if (profitMultiplier <= 0L || stakeMinor <= 0L) {
            return 0L;
        }
        return profitMultiplier * stakeMinor;
    }

    /** Extra transfer after the held stake is released, so the stake is not paid twice. */
    public static long winProfitTransferMinor(long profitMultiplier, long stakeMinor) {
        long payout = cashPayoutMinor(profitMultiplier, stakeMinor);
        if (payout <= stakeMinor) {
            return 0L;
        }
        return payout - stakeMinor;
    }

    public static long rtpNumerator() {
        return SlotStakeOdds.rtpNumerator(SlotStakeOdds.REFERENCE_STAKE_MINOR);
    }

    public static int rtpDenominator() {
        return DENOMINATOR;
    }

    public static List<String> oddsLines() {
        return SlotStakeOdds.oddsLines();
    }
}
