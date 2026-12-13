package dev.fugu.lounge.cards;

import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.PlayingCard;
import dev.fugu.lounge.cards.CardModels.Rank;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import dev.fugu.lounge.cards.CardModels.Suit;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure-Java No-Limit Texas Hold'em engine (2-6 players) with exact 7-card hand evaluation,
 * heads-up/multi-way blinds, main + side pots with zero chip leakage, and poker AI bot.
 */
public final class TexasHoldemEngine {
    public enum HandCategory {
        HIGH_CARD(1, "ハイカード"),
        ONE_PAIR(2, "ワンペア"),
        TWO_PAIR(3, "ツーペア"),
        THREE_OF_A_KIND(4, "スリーカード"),
        STRAIGHT(5, "ストレート"),
        FLUSH(6, "フラッシュ"),
        FULL_HOUSE(7, "フルハウス"),
        FOUR_OF_A_KIND(8, "フォーカード"),
        STRAIGHT_FLUSH(9, "ストレートフラッシュ"),
        ROYAL_FLUSH(10, "ロイヤルフラッシュ");

        private final int weight;
        private final String jpName;

        HandCategory(int weight, String jpName) {
            this.weight = weight;
            this.jpName = jpName;
        }

        public int weight() {
            return weight;
        }

        public String jpName() {
            return jpName;
        }
    }

    public record EvaluatedHand(
            HandCategory category,
            long scoreKey,
            List<PlayingCard> bestFive,
            String jpName) implements Comparable<EvaluatedHand> {
        @Override
        public int compareTo(EvaluatedHand other) {
            return Long.compare(this.scoreKey, other.scoreKey);
        }
    }

    public static final class HandEvaluator {
        private HandEvaluator() {}

        public static EvaluatedHand evaluate(List<PlayingCard> cards) {
            Objects.requireNonNull(cards, "cards");
            if (cards.size() < 5 || cards.size() > 7) {
                throw new IllegalArgumentException("HandEvaluator requires 5..7 cards, got " + cards.size());
            }
            Set<PlayingCard> unique = new HashSet<>();
            for (PlayingCard c : cards) {
                Objects.requireNonNull(c, "card");
                if (c.isJoker()) {
                    throw new IllegalArgumentException("Hold'em evaluator does not accept Jokers");
                }
                if (!unique.add(c)) {
                    throw new IllegalArgumentException("Duplicate card in hand: " + c.code());
                }
            }
            int n = cards.size();
            EvaluatedHand best = null;
            List<PlayingCard> combo = new ArrayList<>(5);
            for (int a = 0; a < n - 4; a++) {
                for (int b = a + 1; b < n - 3; b++) {
                    for (int c = b + 1; c < n - 2; c++) {
                        for (int d = c + 1; d < n - 1; d++) {
                            for (int e = d + 1; e < n; e++) {
                                combo.clear();
                                combo.add(cards.get(a));
                                combo.add(cards.get(b));
                                combo.add(cards.get(c));
                                combo.add(cards.get(d));
                                combo.add(cards.get(e));
                                EvaluatedHand candidate = evaluateFive(combo);
                                if (best == null || candidate.compareTo(best) > 0) {
                                    best = candidate;
                                }
                            }
                        }
                    }
                }
            }
            return best;
        }

        private static EvaluatedHand evaluateFive(List<PlayingCard> five) {
            List<PlayingCard> sorted = new ArrayList<>(five);
            sorted.sort((x, y) -> Integer.compare(y.rank().value(), x.rank().value()));

            Suit firstSuit = sorted.get(0).suit();
            boolean flush = true;
            for (int i = 1; i < 5; i++) {
                if (sorted.get(i).suit() != firstSuit) {
                    flush = false;
                    break;
                }
            }

            int[] r = new int[5];
            for (int i = 0; i < 5; i++) {
                r[i] = sorted.get(i).rank().value();
            }

            int straightHigh = 0;
            if (r[0] - r[1] == 1 && r[1] - r[2] == 1 && r[2] - r[3] == 1 && r[3] - r[4] == 1) {
                straightHigh = r[0];
            } else if (r[0] == 14 && r[1] == 5 && r[2] == 4 && r[3] == 3 && r[4] == 2) {
                straightHigh = 5; // Wheel A-2-3-4-5
                PlayingCard ace = sorted.remove(0);
                sorted.add(ace);
            }

            if (flush && straightHigh > 0) {
                if (straightHigh == 14) {
                    long key = encodeKey(HandCategory.ROYAL_FLUSH, 14, 13, 12, 11, 10);
                    return new EvaluatedHand(HandCategory.ROYAL_FLUSH, key, List.copyOf(sorted), HandCategory.ROYAL_FLUSH.jpName());
                }
                long key = encodeKey(HandCategory.STRAIGHT_FLUSH, straightHigh, 0, 0, 0, 0);
                return new EvaluatedHand(HandCategory.STRAIGHT_FLUSH, key, List.copyOf(sorted), HandCategory.STRAIGHT_FLUSH.jpName());
            }

            // Rank multiplicity grouping
            int[] freq = new int[15];
            for (int rv : r) {
                freq[rv]++;
            }
            List<int[]> groups = new ArrayList<>(); // [count, rankVal]
            for (int rv = 14; rv >= 2; rv--) {
                if (freq[rv] > 0) {
                    groups.add(new int[] {freq[rv], rv});
                }
            }
            groups.sort((a, b) -> {
                int cCmp = Integer.compare(b[0], a[0]);
                return cCmp != 0 ? cCmp : Integer.compare(b[1], a[1]);
            });

            int c0 = groups.get(0)[0];
            int c1 = groups.size() > 1 ? groups.get(1)[0] : 0;

            if (c0 == 4) {
                int quad = groups.get(0)[1];
                int kicker = groups.get(1)[1];
                long key = encodeKey(HandCategory.FOUR_OF_A_KIND, quad, kicker, 0, 0, 0);
                return new EvaluatedHand(HandCategory.FOUR_OF_A_KIND, key, orderByGroups(sorted, groups), HandCategory.FOUR_OF_A_KIND.jpName());
            }
            if (c0 == 3 && c1 == 2) {
                int trips = groups.get(0)[1];
                int pair = groups.get(1)[1];
                long key = encodeKey(HandCategory.FULL_HOUSE, trips, pair, 0, 0, 0);
                return new EvaluatedHand(HandCategory.FULL_HOUSE, key, orderByGroups(sorted, groups), HandCategory.FULL_HOUSE.jpName());
            }
            if (flush) {
                long key = encodeKey(HandCategory.FLUSH, r[0], r[1], r[2], r[3], r[4]);
                return new EvaluatedHand(HandCategory.FLUSH, key, List.copyOf(sorted), HandCategory.FLUSH.jpName());
            }
            if (straightHigh > 0) {
                long key = encodeKey(HandCategory.STRAIGHT, straightHigh, 0, 0, 0, 0);
                return new EvaluatedHand(HandCategory.STRAIGHT, key, List.copyOf(sorted), HandCategory.STRAIGHT.jpName());
            }
            if (c0 == 3) {
                int trips = groups.get(0)[1];
                int k1 = groups.get(1)[1];
                int k2 = groups.get(2)[1];
                long key = encodeKey(HandCategory.THREE_OF_A_KIND, trips, k1, k2, 0, 0);
                return new EvaluatedHand(HandCategory.THREE_OF_A_KIND, key, orderByGroups(sorted, groups), HandCategory.THREE_OF_A_KIND.jpName());
            }
            if (c0 == 2 && c1 == 2) {
                int hiPair = groups.get(0)[1];
                int loPair = groups.get(1)[1];
                int kicker = groups.get(2)[1];
                long key = encodeKey(HandCategory.TWO_PAIR, hiPair, loPair, kicker, 0, 0);
                return new EvaluatedHand(HandCategory.TWO_PAIR, key, orderByGroups(sorted, groups), HandCategory.TWO_PAIR.jpName());
            }
            if (c0 == 2) {
                int pair = groups.get(0)[1];
                int k1 = groups.get(1)[1];
                int k2 = groups.get(2)[1];
                int k3 = groups.get(3)[1];
                long key = encodeKey(HandCategory.ONE_PAIR, pair, k1, k2, k3, 0);
                return new EvaluatedHand(HandCategory.ONE_PAIR, key, orderByGroups(sorted, groups), HandCategory.ONE_PAIR.jpName());
            }
            long key = encodeKey(HandCategory.HIGH_CARD, r[0], r[1], r[2], r[3], r[4]);
            return new EvaluatedHand(HandCategory.HIGH_CARD, key, List.copyOf(sorted), HandCategory.HIGH_CARD.jpName());
        }

        private static List<PlayingCard> orderByGroups(List<PlayingCard> sorted, List<int[]> groups) {
            List<PlayingCard> ordered = new ArrayList<>(5);
            for (int[] g : groups) {
                for (PlayingCard c : sorted) {
                    if (c.rank().value() == g[1]) {
                        ordered.add(c);
                    }
                }
            }
            return List.copyOf(ordered);
        }

        private static long encodeKey(HandCategory cat, int r1, int r2, int r3, int r4, int r5) {
            return ((long) cat.weight() << 20)
                    | ((long) r1 << 16)
                    | ((long) r2 << 12)
                    | ((long) r3 << 8)
                    | ((long) r4 << 4)
                    | (long) r5;
        }
    }

    public record HoldemConfig(long smallBlind, long bigBlind, long startingChips) {
        public HoldemConfig {
            if (smallBlind <= 0) {
                throw new IllegalArgumentException("smallBlind must be > 0");
            }
            if (bigBlind < smallBlind) {
                throw new IllegalArgumentException("bigBlind must be >= smallBlind");
            }
            if (startingChips <= 0) {
                throw new IllegalArgumentException("startingChips must be > 0");
            }
        }
    }

    public enum Street {
        PRE_FLOP,
        FLOP,
        TURN,
        RIVER,
        SHOWDOWN
    }

    public enum Phase {
        BETTING,
        HAND_OVER,
        MATCH_OVER
    }

    public record PotPayout(long amount, List<Integer> eligibleSeats, List<Integer> winnerSeats) {}

    private final HoldemConfig config;
    private final List<SeatPlayer> players;
    private final long initialTotalChips;
    private final long[] chips;
    private final boolean[] eliminated;
    private final boolean[] satOut;
    private final boolean[] cashedOut;
    private final long[] cashOutChipsBySeat;
    private final List<List<PlayingCard>> holeCards;
    private final boolean[] folded;
    private final boolean[] allIn;
    private final long[] streetBet;
    private final long[] handCommitted;
    private final boolean[] actedThisStreet;
    private final boolean[] canRaiseThisStreet;

    private final List<PlayingCard> deck = new ArrayList<>(52);
    private int deckCursor = 0;
    private final List<PlayingCard> communityCards = new ArrayList<>(5);
    private final List<PotPayout> lastPotResults = new ArrayList<>();
    private final Map<Integer, EvaluatedHand> showdownHands = new HashMap<>();

    private int handNumber = 0;
    private int dealerSeat = 0;
    private int smallBlindSeat = -1;
    private int bigBlindSeat = -1;
    private int currentSeat = -1;
    private Street street = Street.PRE_FLOP;
    private Phase phase = Phase.BETTING;
    private long currentHighestBet = 0;
    private long minRaiseIncrement;
    private int matchWinnerSeat = -1;
    private long currentSmallBlind;
    private long currentBigBlind;
    private String lastEvent = "";
    private List<PlayingCard> nextFixedDeckForTest = null;

    public TexasHoldemEngine(List<SeatPlayer> players, long smallBlind, long bigBlind, long startingChips, Random rng) {
        this(players, new HoldemConfig(smallBlind, bigBlind, startingChips), rng);
    }

    public TexasHoldemEngine(List<SeatPlayer> players, HoldemConfig config, Random rng) {
        Objects.requireNonNull(players, "players");
        this.config = Objects.requireNonNull(config, "config");
        Objects.requireNonNull(rng, "rng");
        if (players.size() < 2 || players.size() > 6) {
            throw new IllegalArgumentException("Texas Hold'em requires 2..6 players");
        }
        this.players = List.copyOf(players);
        int n = players.size();
        this.initialTotalChips = config.startingChips() * (long) n;
        this.chips = new long[n];
        Arrays.fill(this.chips, config.startingChips());
        this.eliminated = new boolean[n];
        this.satOut = new boolean[n];
        this.cashedOut = new boolean[n];
        this.cashOutChipsBySeat = new long[n];
        this.currentSmallBlind = config.smallBlind();
        this.currentBigBlind = config.bigBlind();
        this.holeCards = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            this.holeCards.add(new ArrayList<>(2));
        }
        this.folded = new boolean[n];
        this.allIn = new boolean[n];
        this.streetBet = new long[n];
        this.handCommitted = new long[n];
        this.actedThisStreet = new boolean[n];
        this.canRaiseThisStreet = new boolean[n];
        this.minRaiseIncrement = config.bigBlind();
        startHandInternal(rng, false);
    }

    /** Package-private deterministic deck injection for tests. */
    TexasHoldemEngine(List<SeatPlayer> players, HoldemConfig config, List<PlayingCard> fixedFirstDeck, Random rng) {
        Objects.requireNonNull(players, "players");
        this.config = Objects.requireNonNull(config, "config");
        Objects.requireNonNull(rng, "rng");
        if (players.size() < 2 || players.size() > 6) {
            throw new IllegalArgumentException("Texas Hold'em requires 2..6 players");
        }
        this.players = List.copyOf(players);
        int n = players.size();
        this.initialTotalChips = config.startingChips() * (long) n;
        this.chips = new long[n];
        Arrays.fill(this.chips, config.startingChips());
        this.eliminated = new boolean[n];
        this.satOut = new boolean[n];
        this.cashedOut = new boolean[n];
        this.cashOutChipsBySeat = new long[n];
        this.currentSmallBlind = config.smallBlind();
        this.currentBigBlind = config.bigBlind();
        this.holeCards = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            this.holeCards.add(new ArrayList<>(2));
        }
        this.folded = new boolean[n];
        this.allIn = new boolean[n];
        this.streetBet = new long[n];
        this.handCommitted = new long[n];
        this.actedThisStreet = new boolean[n];
        this.canRaiseThisStreet = new boolean[n];
        this.minRaiseIncrement = config.bigBlind();
        this.nextFixedDeckForTest = List.copyOf(fixedFirstDeck);
        startHandInternal(rng, false);
    }

    /** Package-private helper to test custom chip stacks while keeping exact chip conservation. */
    static TexasHoldemEngine withCustomStacksForTest(
            List<SeatPlayer> players, HoldemConfig config, long[] customStacks, List<PlayingCard> fixedDeck, Random rng) {
        TexasHoldemEngine engine = new TexasHoldemEngine(players, config, fixedDeck, rng);
        System.arraycopy(customStacks, 0, engine.chips, 0, players.size());
        engine.handNumber = 0;
        engine.nextFixedDeckForTest = List.copyOf(fixedDeck);
        engine.startHandInternal(rng, false);
        return engine;
    }

    public HoldemConfig config() {
        return config;
    }

    public List<SeatPlayer> players() {
        return players;
    }

    public long initialTotalChips() {
        return initialTotalChips;
    }

    public int handNumber() {
        return handNumber;
    }

    public int dealerSeat() {
        return dealerSeat;
    }

    public int smallBlindSeat() {
        return smallBlindSeat;
    }

    public int bigBlindSeat() {
        return bigBlindSeat;
    }

    public int currentSeat() {
        return currentSeat;
    }

    public Street street() {
        return street;
    }

    public Phase phase() {
        return phase;
    }

    public boolean isHandOver() {
        return phase == Phase.HAND_OVER || phase == Phase.MATCH_OVER;
    }

    public boolean isMatchFinished() {
        return phase == Phase.MATCH_OVER;
    }

    public int matchWinnerSeat() {
        return matchWinnerSeat;
    }

    public long chips(int seat) {
        validateSeat(seat);
        return chips[seat];
    }

    public long totalStackSum() {
        long sum = 0;
        for (long c : chips) {
            sum += c;
        }
        return sum;
    }

    public long totalPot() {
        long sum = 0;
        for (long c : handCommitted) {
            sum += c;
        }
        return phase == Phase.BETTING ? sum : 0;
    }

    public long streetBet(int seat) {
        validateSeat(seat);
        return streetBet[seat];
    }

    public long handCommitted(int seat) {
        validateSeat(seat);
        return handCommitted[seat];
    }

    public long currentHighestBet() {
        return currentHighestBet;
    }

    public long minRaiseIncrement() {
        return minRaiseIncrement;
    }

    public boolean isEliminated(int seat) {
        validateSeat(seat);
        return eliminated[seat] || satOut[seat];
    }

    public boolean isFolded(int seat) {
        validateSeat(seat);
        return folded[seat];
    }

    public boolean isAllIn(int seat) {
        validateSeat(seat);
        return allIn[seat];
    }

    public List<PlayingCard> holeCards(int seat) {
        validateSeat(seat);
        return Collections.unmodifiableList(holeCards.get(seat));
    }

    public List<PlayingCard> communityCards() {
        return Collections.unmodifiableList(communityCards);
    }

    public List<PotPayout> lastPotResults() {
        return Collections.unmodifiableList(lastPotResults);
    }

    public Map<Integer, EvaluatedHand> showdownHands() {
        return Collections.unmodifiableMap(showdownHands);
    }

    public String lastEvent() {
        return lastEvent;
    }

    public long toCall(int seat) {
        validateSeat(seat);
        if (phase != Phase.BETTING || folded[seat] || eliminated[seat] || allIn[seat]) {
            return 0;
        }
        return Math.max(0L, currentHighestBet - streetBet[seat]);
    }

    public boolean canCheck(int seat) {
        return phase == Phase.BETTING && seat == currentSeat && toCall(seat) == 0;
    }

    public boolean canCall(int seat) {
        return phase == Phase.BETTING && seat == currentSeat && toCall(seat) > 0 && chips[seat] > 0;
    }

    public boolean canRaise(int seat) {
        return phase == Phase.BETTING && seat == currentSeat && canRaiseThisStreet[seat] && chips[seat] > toCall(seat);
    }

    public long minRaiseTo(int seat) {
        validateSeat(seat);
        return Math.min(streetBet[seat] + chips[seat], currentHighestBet + minRaiseIncrement);
    }

    public long maxRaiseTo(int seat) {
        validateSeat(seat);
        return streetBet[seat] + chips[seat];
    }

    public void startNextHand(Random rng) {
        Objects.requireNonNull(rng, "rng");
        if (phase == Phase.MATCH_OVER) {
            return;
        }
        if (phase == Phase.BETTING) {
            throw new IllegalStateException("Current hand is still in progress");
        }
        startHandInternal(rng, true);
    }

    public void cashOut() {
        if (phase == Phase.BETTING) {
            throw new IllegalStateException("Cannot cash out mid-hand before settlement");
        }
        phase = Phase.MATCH_OVER;
        int best = -1;
        for (int i = 0; i < players.size(); i++) {
            if (!satOut[i] && (best < 0 || chips[i] > chips[best])) {
                best = i;
            }
        }
        if (best < 0) {
            best = 0;
            for (int i = 1; i < players.size(); i++) {
                if (chips[i] > chips[best]) {
                    best = i;
                }
            }
        }
        matchWinnerSeat = best;
        lastEvent = "キャッシュアウトで試合終了";
    }

    public long currentSmallBlind() {
        return currentSmallBlind;
    }

    public long currentBigBlind() {
        return currentBigBlind;
    }

    public boolean isCashedOut(int seat) {
        validateSeat(seat);
        return cashedOut[seat];
    }

    public long cashOutChips(int seat) {
        validateSeat(seat);
        return cashOutChipsBySeat[seat];
    }

    /** Total chips still at the table (seats that have not sat out / cashed out). */
    public long remainingChipTotal() {
        long sum = 0L;
        for (int i = 0; i < players.size(); i++) {
            if (!satOut[i]) {
                sum += Math.max(0L, chips[i]);
            }
        }
        return sum;
    }

    /**
     * Personal cash-out during HAND_OVER (B-228a [G8-M43-06]): the seat leaves
     * with its current stack, is removed from blinds/dealing/pots forever,
     * and the remaining pool stays at the table. When at most one seated
     * player remains the match ends and the survivor keeps the table pool.
     * Chip conservation: sum(cashOutChips) + remainingChipTotal() is invariant.
     *
     * @return the chip amount cashed out for this seat
     */
    public long cashOutSeat(int seat) {
        validateSeat(seat);
        if (phase != Phase.HAND_OVER) {
            throw new IllegalStateException("Personal cash-out is only available during HAND_OVER");
        }
        if (cashedOut[seat] || satOut[seat]) {
            throw new IllegalStateException("Seat " + seat + " has already left the table");
        }
        long amount = Math.max(0L, chips[seat]);
        chips[seat] = 0L;
        cashedOut[seat] = true;
        cashOutChipsBySeat[seat] = amount;
        satOut[seat] = true;
        folded[seat] = true;
        lastEvent = players.get(seat).name() + " がキャッシュアウト（" + amount + " chips）";

        int remaining = 0;
        int survivor = -1;
        for (int i = 0; i < players.size(); i++) {
            if (!satOut[i] && chips[i] > 0) {
                remaining++;
                survivor = i;
            }
        }
        if (remaining <= 1) {
            phase = Phase.MATCH_OVER;
            matchWinnerSeat = remaining == 1 ? survivor : seat;
        }
        return amount;
    }

    /**
     * Exact proportional split helper (also used by CardGameSession):
     * floor(poolMinor * seatChips / remainingTotalChips) via BigInteger.
     */
    public static long proportionalShareMinor(long poolMinor, long seatChips, long remainingTotalChips) {
        if (poolMinor <= 0L || seatChips <= 0L || remainingTotalChips <= 0L) {
            return 0L;
        }
        return BigInteger.valueOf(poolMinor)
                .multiply(BigInteger.valueOf(seatChips))
                .divide(BigInteger.valueOf(remainingTotalChips))
                .longValueExact();
    }

    public boolean forceFoldSeat(int seat) {
        validateSeat(seat);
        if (phase == Phase.MATCH_OVER) {
            satOut[seat] = true;
            return false;
        }
        boolean changed = !satOut[seat];
        satOut[seat] = true;
        if (phase == Phase.HAND_OVER) {
            folded[seat] = true;
            finalizeHandState();
            if (phase == Phase.MATCH_OVER) {
                lastEvent = players.get(seat).name() + " が離脱し試合終了";
            }
            return changed;
        }
        if (folded[seat] || eliminated[seat]) {
            return changed;
        }
        if (seat == currentSeat) {
            fold(seat);
            return true;
        }
        folded[seat] = true;
        actedThisStreet[seat] = true;
        canRaiseThisStreet[seat] = false;
        lastEvent = players.get(seat).name() + " がフォールド（離脱）";

        int nonFolded = 0;
        int soleSurvivor = -1;
        for (int i = 0; i < players.size(); i++) {
            if (!eliminated[i] && !folded[i]) {
                nonFolded++;
                soleSurvivor = i;
            }
        }
        if (nonFolded <= 1) {
            if (soleSurvivor >= 0) {
                settleSingleWinner(soleSurvivor);
            } else {
                finalizeHandState();
            }
            return true;
        }
        long maxActiveStreetBet = 0L;
        for (int i = 0; i < players.size(); i++) {
            if (!eliminated[i] && !folded[i] && streetBet[i] > maxActiveStreetBet) {
                maxActiveStreetBet = streetBet[i];
            }
        }
        if (currentHighestBet > maxActiveStreetBet) {
            currentHighestBet = maxActiveStreetBet;
        }
        if (isStreetComplete() || !anyPlayerNeedsAction()) {
            finishStreetOrRunout();
            return true;
        }
        if (currentSeat < 0 || eliminated[currentSeat] || folded[currentSeat] || allIn[currentSeat]) {
            currentSeat = findActionableSeatFrom(seat, false);
            if (currentSeat == -1) {
                finishStreetOrRunout();
            }
        }
        return true;
    }

    private void startHandInternal(Random rng, boolean rotateButton) {
        int n = players.size();
        int activePlayers = 0;
        int lastAlive = -1;
        for (int i = 0; i < n; i++) {
            eliminated[i] = chips[i] <= 0 || satOut[i];
            if (!eliminated[i]) {
                activePlayers++;
                lastAlive = i;
            }
            holeCards.get(i).clear();
            folded[i] = eliminated[i];
            allIn[i] = false;
            streetBet[i] = 0;
            handCommitted[i] = 0;
            actedThisStreet[i] = false;
            canRaiseThisStreet[i] = !eliminated[i];
        }
        communityCards.clear();
        lastPotResults.clear();
        showdownHands.clear();

        if (activePlayers <= 1) {
            phase = Phase.MATCH_OVER;
            matchWinnerSeat = lastAlive;
            currentSeat = -1;
            lastEvent = "マッチ終了！";
            return;
        }

        handNumber++;
        // Blind escalation every 5 hands (hands 6, 11, 16, ...): x1.5, capped 200/400.
        if (handNumber > 1 && (handNumber - 1) % 5 == 0) {
            currentSmallBlind = Math.min(200L, (currentSmallBlind * 3L) / 2L);
            currentBigBlind = Math.min(400L, (currentBigBlind * 3L) / 2L);
            if (currentBigBlind < currentSmallBlind) {
                currentBigBlind = currentSmallBlind;
            }
        }
        if (rotateButton) {
            dealerSeat = nextNonEliminatedSeat(dealerSeat);
        } else if (eliminated[dealerSeat]) {
            dealerSeat = nextNonEliminatedSeat(dealerSeat);
        }

        deck.clear();
        if (nextFixedDeckForTest != null) {
            deck.addAll(nextFixedDeckForTest);
            nextFixedDeckForTest = null;
        } else {
            deck.addAll(PlayingCard.standardDeck52());
            Collections.shuffle(deck, rng);
        }
        deckCursor = 0;

        // Deal 2 hole cards to each active seat
        for (int round = 0; round < 2; round++) {
            for (int step = 1; step <= n; step++) {
                int s = (dealerSeat + step) % n;
                if (!eliminated[s]) {
                    holeCards.get(s).add(drawDeckCard());
                }
            }
        }

        if (activePlayers == 2) {
            smallBlindSeat = dealerSeat;
            bigBlindSeat = nextNonEliminatedSeat(dealerSeat);
        } else {
            smallBlindSeat = nextNonEliminatedSeat(dealerSeat);
            bigBlindSeat = nextNonEliminatedSeat(smallBlindSeat);
        }

        street = Street.PRE_FLOP;
        phase = Phase.BETTING;
        currentHighestBet = 0;
        minRaiseIncrement = currentBigBlind;

        postBlind(smallBlindSeat, currentSmallBlind);
        postBlind(bigBlindSeat, currentBigBlind);
        currentHighestBet = Math.max(streetBet[smallBlindSeat], streetBet[bigBlindSeat]);

        int firstCandidate = (activePlayers == 2) ? smallBlindSeat : nextNonEliminatedSeat(bigBlindSeat);
        currentSeat = findActionableSeatFrom(firstCandidate, true);

        lastEvent = "ハンド#" + handNumber + " 開始（BTN: " + players.get(dealerSeat).name() + "）";
        if (currentSeat == -1 || !anyPlayerNeedsAction()) {
            finishStreetOrRunout();
        }
    }

    private void postBlind(int seat, long amount) {
        long actual = Math.min(chips[seat], amount);
        chips[seat] -= actual;
        streetBet[seat] += actual;
        handCommitted[seat] += actual;
        if (chips[seat] == 0) {
            allIn[seat] = true;
        }
    }

    public void fold(int seat) {
        validateTurn(seat);
        folded[seat] = true;
        actedThisStreet[seat] = true;
        lastEvent = players.get(seat).name() + " がフォールド";
        afterAction(seat);
    }

    public void check(int seat) {
        validateTurn(seat);
        if (toCall(seat) != 0) {
            throw new IllegalStateException("Cannot check when toCall=" + toCall(seat));
        }
        actedThisStreet[seat] = true;
        lastEvent = players.get(seat).name() + " がチェック";
        afterAction(seat);
    }

    public void call(int seat) {
        validateTurn(seat);
        long needed = toCall(seat);
        if (needed <= 0) {
            throw new IllegalStateException("Nothing to call; use check()");
        }
        long paid = Math.min(chips[seat], needed);
        chips[seat] -= paid;
        streetBet[seat] += paid;
        handCommitted[seat] += paid;
        actedThisStreet[seat] = true;
        if (chips[seat] == 0) {
            allIn[seat] = true;
            lastEvent = players.get(seat).name() + " がオールインコール (" + paid + ")";
        } else {
            lastEvent = players.get(seat).name() + " がコール (" + paid + ")";
        }
        afterAction(seat);
    }

    public void raiseTo(int seat, long totalStreetBet) {
        validateTurn(seat);
        if (!canRaiseThisStreet[seat]) {
            throw new IllegalStateException("Seat " + seat + " cannot re-raise after a short all-in");
        }
        long maxTotal = maxRaiseTo(seat);
        if (totalStreetBet <= currentHighestBet) {
            throw new IllegalArgumentException("raiseTo must exceed currentHighestBet=" + currentHighestBet);
        }
        if (totalStreetBet > maxTotal) {
            throw new IllegalArgumentException("raiseTo exceeds stack max=" + maxTotal);
        }
        long raiseDelta = totalStreetBet - currentHighestBet;
        boolean isAllIn = (totalStreetBet == maxTotal);
        if (!isAllIn && raiseDelta < minRaiseIncrement) {
            throw new IllegalArgumentException("Raise increment " + raiseDelta + " < minRaiseIncrement " + minRaiseIncrement);
        }
        long added = totalStreetBet - streetBet[seat];
        chips[seat] -= added;
        streetBet[seat] = totalStreetBet;
        handCommitted[seat] += added;
        actedThisStreet[seat] = true;
        if (chips[seat] == 0) {
            allIn[seat] = true;
        }

        boolean isFullRaise = raiseDelta >= minRaiseIncrement;
        currentHighestBet = totalStreetBet;
        if (isFullRaise) {
            minRaiseIncrement = raiseDelta;
            for (int i = 0; i < players.size(); i++) {
                if (i != seat && !eliminated[i] && !folded[i] && !allIn[i]) {
                    actedThisStreet[i] = false;
                    canRaiseThisStreet[i] = true;
                }
            }
        } else {
            for (int i = 0; i < players.size(); i++) {
                if (i != seat && actedThisStreet[i]) {
                    canRaiseThisStreet[i] = false;
                }
            }
        }
        lastEvent = players.get(seat).name() + (isAllIn ? " がオールインレイズ to " : " がレイズ to ") + totalStreetBet;
        afterAction(seat);
    }

    public void allIn(int seat) {
        validateTurn(seat);
        long maxTotal = maxRaiseTo(seat);
        if (maxTotal > currentHighestBet && canRaiseThisStreet[seat]) {
            raiseTo(seat, maxTotal);
        } else if (toCall(seat) > 0) {
            call(seat);
        } else {
            check(seat);
        }
    }

    private void afterAction(int actingSeat) {
        int nonFolded = 0;
        int soleSurvivor = -1;
        for (int i = 0; i < players.size(); i++) {
            if (!eliminated[i] && !folded[i]) {
                nonFolded++;
                soleSurvivor = i;
            }
        }
        if (nonFolded <= 1) {
            settleSingleWinner(soleSurvivor);
            return;
        }
        if (isStreetComplete()) {
            finishStreetOrRunout();
            return;
        }
        currentSeat = findActionableSeatFrom(actingSeat, false);
        if (currentSeat == -1) {
            finishStreetOrRunout();
        }
    }

    private boolean isStreetComplete() {
        for (int i = 0; i < players.size(); i++) {
            if (!eliminated[i] && !folded[i] && !allIn[i]) {
                if (!actedThisStreet[i] || streetBet[i] != currentHighestBet) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean anyPlayerNeedsAction() {
        int canActCount = 0;
        boolean anyoneNeedsCall = false;
        for (int i = 0; i < players.size(); i++) {
            if (!eliminated[i] && !folded[i] && !allIn[i]) {
                canActCount++;
                if (streetBet[i] < currentHighestBet) {
                    anyoneNeedsCall = true;
                }
            }
        }
        return canActCount >= 2 || (canActCount == 1 && anyoneNeedsCall);
    }

    private void finishStreetOrRunout() {
        int canBetCount = 0;
        for (int i = 0; i < players.size(); i++) {
            if (!eliminated[i] && !folded[i] && !allIn[i]) {
                canBetCount++;
            }
        }
        if (street == Street.RIVER || canBetCount <= 1) {
            dealRemainingBoard();
            street = Street.SHOWDOWN;
            settleShowdown();
            return;
        }
        switch (street) {
            case PRE_FLOP -> {
                street = Street.FLOP;
                communityCards.add(drawDeckCard());
                communityCards.add(drawDeckCard());
                communityCards.add(drawDeckCard());
            }
            case FLOP -> {
                street = Street.TURN;
                communityCards.add(drawDeckCard());
            }
            case TURN -> {
                street = Street.RIVER;
                communityCards.add(drawDeckCard());
            }
            default -> {}
        }
        for (int i = 0; i < players.size(); i++) {
            streetBet[i] = 0;
            actedThisStreet[i] = false;
            canRaiseThisStreet[i] = !eliminated[i] && !folded[i] && !allIn[i];
        }
        currentHighestBet = 0;
        minRaiseIncrement = currentBigBlind;
        currentSeat = findActionableSeatFrom(dealerSeat, false);
        lastEvent = street.name() + " が開かれました";
        if (currentSeat == -1) {
            finishStreetOrRunout();
        }
    }

    private void dealRemainingBoard() {
        while (communityCards.size() < 5) {
            communityCards.add(drawDeckCard());
        }
    }

    private void settleSingleWinner(int winner) {
        long pot = 0;
        List<Integer> eligible = List.of(winner);
        for (int i = 0; i < players.size(); i++) {
            pot += handCommitted[i];
        }
        chips[winner] += pot;
        lastPotResults.clear();
        lastPotResults.add(new PotPayout(pot, eligible, List.of(winner)));
        lastEvent = players.get(winner).name() + " がフォールド勝ち（+" + pot + "）！";
        finalizeHandState();
    }

    private void settleShowdown() {
        showdownHands.clear();
        for (int i = 0; i < players.size(); i++) {
            if (!eliminated[i] && !folded[i]) {
                List<PlayingCard> seven = new ArrayList<>(7);
                seven.addAll(holeCards.get(i));
                seven.addAll(communityCards);
                showdownHands.put(i, HandEvaluator.evaluate(seven));
            }
        }

        // Exact Main Pot + Side Pots calculation guaranteeing zero chip leakage
        TreeSet<Long> levels = new TreeSet<>();
        for (long c : handCommitted) {
            if (c > 0) {
                levels.add(c);
            }
        }
        lastPotResults.clear();
        long prevLevel = 0;
        int n = players.size();
        for (long level : levels) {
            long sliceAmount = 0;
            List<Integer> eligible = new ArrayList<>();
            List<Integer> contributors = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                if (handCommitted[i] > prevLevel) {
                    sliceAmount += Math.min(handCommitted[i], level) - prevLevel;
                    contributors.add(i);
                }
                if (!eliminated[i] && !folded[i] && handCommitted[i] >= level) {
                    eligible.add(i);
                }
            }
            if (sliceAmount > 0) {
                List<Integer> poolCandidates = eligible;
                if (poolCandidates.isEmpty()) {
                    // If the highest-committed seat(s) force-folded, return uncalled/orphaned chips
                    // to surviving non-folded seats (or contributors if none) so 0 chips are ever dropped.
                    List<Integer> survivors = new ArrayList<>();
                    for (int i = 0; i < n; i++) {
                        if (!eliminated[i] && !folded[i]) {
                            survivors.add(i);
                        }
                    }
                    poolCandidates = survivors.isEmpty() ? contributors : survivors;
                }
                List<Integer> winners = selectBestHandWinners(poolCandidates);
                distributePotSlice(sliceAmount, poolCandidates, winners);
            }
            prevLevel = level;
        }
        lastEvent = "ショーダウン完了！";
        finalizeHandState();
    }

    private List<Integer> selectBestHandWinners(List<Integer> candidates) {
        EvaluatedHand best = null;
        List<Integer> winners = new ArrayList<>();
        for (int seat : candidates) {
            EvaluatedHand eval = showdownHands.get(seat);
            if (eval == null) {
                continue;
            }
            int cmp = (best == null) ? 1 : eval.compareTo(best);
            if (cmp > 0) {
                best = eval;
                winners.clear();
                winners.add(seat);
            } else if (cmp == 0) {
                winners.add(seat);
            }
        }
        if (winners.isEmpty()) {
            winners.addAll(candidates);
        }
        return winners;
    }

    private void distributePotSlice(long sliceAmount, List<Integer> eligible, List<Integer> winners) {
        if (sliceAmount <= 0 || winners.isEmpty()) {
            return;
        }
        int n = players.size();
        long share = sliceAmount / winners.size();
        long remainder = sliceAmount % winners.size();
        for (int w : winners) {
            chips[w] += share;
        }
        // Distribute odd chips clockwise from left of dealer
        if (remainder > 0) {
            Set<Integer> winnerSet = new HashSet<>(winners);
            for (int step = 1; step <= n && remainder > 0; step++) {
                int s = (dealerSeat + step) % n;
                if (winnerSet.contains(s)) {
                    chips[s] += 1;
                    remainder--;
                }
            }
        }
        lastPotResults.add(new PotPayout(sliceAmount, List.copyOf(eligible), List.copyOf(winners)));
    }

    private void finalizeHandState() {
        currentSeat = -1;
        int aliveWithChips = 0;
        int soleWithChips = -1;
        for (int i = 0; i < players.size(); i++) {
            if (chips[i] > 0 && !satOut[i]) {
                aliveWithChips++;
                soleWithChips = i;
            }
        }
        if (aliveWithChips <= 1) {
            phase = Phase.MATCH_OVER;
            matchWinnerSeat = soleWithChips;
        } else {
            phase = Phase.HAND_OVER;
        }
    }

    public void stepBot(int seat, Random rng) {
        validateSeat(seat);
        Objects.requireNonNull(rng, "rng");
        if (phase != Phase.BETTING || seat != currentSeat) {
            return;
        }
        BotDifficulty diff = players.get(seat).botDifficulty() != null
                ? players.get(seat).botDifficulty()
                : BotDifficulty.NORMAL;
        long toCall = toCall(seat);
        long pot = totalPot();
        double strength = estimateHandStrength(seat); // 0.0 .. 1.0
        double potOdds = toCall == 0 ? 0.0 : (double) toCall / Math.max(1.0, pot + toCall);
        double bluffRoll = rng.nextDouble();
        double bluffChance = switch (diff) {
            case EASY -> 0.08;
            case NORMAL -> 0.14;
            case HARD -> 0.22;
        };

        if (toCall == 0) {
            if (canRaise(seat) && (strength >= 0.62 || (bluffRoll < bluffChance && street != Street.PRE_FLOP))) {
                long target = chooseRaiseTarget(seat, strength, pot, rng);
                raiseTo(seat, target);
            } else {
                check(seat);
            }
            return;
        }

        // Facing a bet
        double callThreshold = Math.max(0.22, potOdds + (diff == BotDifficulty.HARD ? 0.05 : 0.0));
        if (strength >= 0.78 && canRaise(seat) && rng.nextDouble() < 0.65) {
            long target = chooseRaiseTarget(seat, strength, pot, rng);
            raiseTo(seat, target);
        } else if (strength >= callThreshold || (toCall <= config.bigBlind() && strength >= 0.24) || bluffRoll < bluffChance * 0.4) {
            call(seat);
        } else {
            fold(seat);
        }
    }

    private long chooseRaiseTarget(int seat, double strength, long pot, Random rng) {
        long min = minRaiseTo(seat);
        long max = maxRaiseTo(seat);
        if (min >= max) {
            return max;
        }
        long desired = currentHighestBet + Math.max(currentBigBlind, Math.round(pot * (0.4 + strength * 0.5)));
        long clamped = Math.max(min, Math.min(max, desired));
        // Round down to whole chips, never below min
        return Math.max(min, clamped);
    }

    private double estimateHandStrength(int seat) {
        List<PlayingCard> hole = holeCards.get(seat);
        if (street == Street.PRE_FLOP || communityCards.size() < 3) {
            return preFlopStrength(hole.get(0), hole.get(1));
        }
        List<PlayingCard> visible = new ArrayList<>(7);
        visible.addAll(hole);
        visible.addAll(communityCards);
        EvaluatedHand eval = HandEvaluator.evaluate(visible);
        return switch (eval.category()) {
            case HIGH_CARD -> 0.20 + (hole.get(0).rank().value() + hole.get(1).rank().value()) / 140.0;
            case ONE_PAIR -> 0.46;
            case TWO_PAIR -> 0.66;
            case THREE_OF_A_KIND -> 0.76;
            case STRAIGHT -> 0.83;
            case FLUSH -> 0.87;
            case FULL_HOUSE -> 0.93;
            case FOUR_OF_A_KIND -> 0.97;
            case STRAIGHT_FLUSH, ROYAL_FLUSH -> 1.0;
        };
    }

    private static double preFlopStrength(PlayingCard a, PlayingCard b) {
        int hi = Math.max(a.rank().value(), b.rank().value());
        int lo = Math.min(a.rank().value(), b.rank().value());
        boolean pair = (hi == lo);
        boolean suited = (a.suit() == b.suit());
        int gap = hi - lo;
        double score = hi * 1.1;
        if (pair) {
            score = Math.max(10.0, hi * 2.0);
        } else {
            if (suited) score += 2.2;
            if (gap <= 1) score += 1.5;
            else if (gap == 2) score += 0.6;
            else if (gap >= 4) score -= 2.5;
            if (hi >= 12 && lo >= 10) score += 2.0;
        }
        return Math.max(0.05, Math.min(0.98, score / 28.0));
    }

    private PlayingCard drawDeckCard() {
        if (deckCursor >= deck.size()) {
            throw new IllegalStateException("Deck exhausted");
        }
        return deck.get(deckCursor++);
    }

    private int nextNonEliminatedSeat(int from) {
        int n = players.size();
        for (int step = 1; step <= n; step++) {
            int s = (from + step) % n;
            if (!eliminated[s]) {
                return s;
            }
        }
        return -1;
    }

    private int findActionableSeatFrom(int start, boolean inclusive) {
        int n = players.size();
        int startStep = inclusive ? 0 : 1;
        for (int step = startStep; step < n + startStep; step++) {
            int s = (start + step) % n;
            if (!eliminated[s] && !folded[s] && !allIn[s]) {
                return s;
            }
        }
        return -1;
    }

    private void validateTurn(int seat) {
        validateSeat(seat);
        if (phase != Phase.BETTING) {
            throw new IllegalStateException("Not in BETTING phase");
        }
        if (seat != currentSeat) {
            throw new IllegalStateException("Not seat " + seat + "'s turn (current=" + currentSeat + ")");
        }
    }

    private void validateSeat(int seat) {
        if (seat < 0 || seat >= players.size()) {
            throw new IndexOutOfBoundsException("Invalid seat: " + seat);
        }
    }
}
