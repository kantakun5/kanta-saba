package dev.fugu.lounge.cards;

import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.PlayingCard;
import dev.fugu.lounge.cards.CardModels.Rank;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import dev.fugu.lounge.cards.CardModels.Suit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/**
 * Pure-Java Sevens (7並べ) engine (2-6 players, A=1..6 <- 7 -> 8..K=13, MAX_PASSES=3, burst on 4th pass).
 */
public final class SevensEngine {
    public static final int MAX_PASSES = 3;

    private final List<SeatPlayer> players;
    private final List<List<PlayingCard>> hands;
    private final boolean[][] boardCards = new boolean[4][14]; // [suit.ordinal()][1..13]
    private final int[] minRank = new int[4];
    private final int[] maxRank = new int[4];
    private final int[] passesUsed;
    private final boolean[] finishedSeat;
    private final boolean[] forfeitedSeat;
    private final boolean[] burstedSeat;
    private final List<Integer> finishOrder = new ArrayList<>();
    private final List<Integer> burstOrder = new ArrayList<>();

    private int currentSeat = 0;
    private boolean finished = false;
    private String lastEvent = "";

    public SevensEngine(List<SeatPlayer> players, Random rng) {
        Objects.requireNonNull(players, "players");
        Objects.requireNonNull(rng, "rng");
        if (players.size() < 2 || players.size() > 6) {
            throw new IllegalArgumentException("Sevens requires 2..6 players");
        }
        this.players = List.copyOf(players);
        int n = players.size();
        this.hands = new ArrayList<>(n);
        this.passesUsed = new int[n];
        this.finishedSeat = new boolean[n];
        this.forfeitedSeat = new boolean[n];
        this.burstedSeat = new boolean[n];
        for (int i = 0; i < n; i++) {
            this.hands.add(new ArrayList<>());
        }

        List<PlayingCard> deck = new ArrayList<>(PlayingCard.standardDeck52());
        Collections.shuffle(deck, rng);
        for (int i = 0; i < deck.size(); i++) {
            hands.get(i % n).add(deck.get(i));
        }

        initBoardAndRemoveSevens();
    }

    /** Package-private deterministic constructor for tests. */
    SevensEngine(List<SeatPlayer> players, List<List<PlayingCard>> initialHands, int startingSeat) {
        this.players = List.copyOf(players);
        int n = players.size();
        this.hands = new ArrayList<>(n);
        this.passesUsed = new int[n];
        this.finishedSeat = new boolean[n];
        this.forfeitedSeat = new boolean[n];
        this.burstedSeat = new boolean[n];
        for (int i = 0; i < n; i++) {
            this.hands.add(new ArrayList<>(initialHands.get(i)));
        }
        this.currentSeat = startingSeat;
        initBoardAndRemoveSevens();
    }

    private void initBoardAndRemoveSevens() {
        for (int s = 0; s < 4; s++) {
            boardCards[s][7] = true;
            minRank[s] = 7;
            maxRank[s] = 7;
        }
        for (int i = 0; i < players.size(); i++) {
            List<PlayingCard> hand = hands.get(i);
            Iterator<PlayingCard> it = hand.iterator();
            while (it.hasNext()) {
                PlayingCard card = it.next();
                if (card.rank() == Rank.SEVEN) {
                    it.remove();
                }
            }
            sortHand(hand);
            if (hand.isEmpty()) {
                finishedSeat[i] = true;
                finishOrder.add(i);
            }
        }
        checkGameOver();
        if (!finished) {
            if (finishedSeat[currentSeat]) {
                currentSeat = nextActiveSeat(currentSeat);
            }
            lastEvent = "7並べ開始！全ての7を場に出しました";
        }
    }

    public List<SeatPlayer> players() {
        return players;
    }

    public int currentSeat() {
        return currentSeat;
    }

    public boolean isFinished() {
        return finished;
    }

    public String lastEvent() {
        return lastEvent;
    }

    public int minRank(Suit suit) {
        Objects.requireNonNull(suit, "suit");
        return minRank[suit.ordinal()];
    }

    public int maxRank(Suit suit) {
        Objects.requireNonNull(suit, "suit");
        return maxRank[suit.ordinal()];
    }

    public boolean isOnBoard(Suit suit, int sevensValue) {
        Objects.requireNonNull(suit, "suit");
        if (sevensValue < 1 || sevensValue > 13) {
            return false;
        }
        return boardCards[suit.ordinal()][sevensValue];
    }

    public int passesUsed(int seat) {
        validateSeat(seat);
        return passesUsed[seat];
    }

    public int passesRemaining(int seat) {
        validateSeat(seat);
        return Math.max(0, MAX_PASSES - passesUsed[seat]);
    }

    public boolean isBursted(int seat) {
        validateSeat(seat);
        return burstedSeat[seat];
    }

    public boolean isSeatFinished(int seat) {
        validateSeat(seat);
        return finishedSeat[seat];
    }

    public boolean isSeatForfeited(int seat) {
        validateSeat(seat);
        return forfeitedSeat[seat];
    }

    /** Mid-game forfeit: hand discarded, worst rank (burst order), out of turn rotation. */
    public boolean eliminateOrForfeitSeat(int seat) {
        validateSeat(seat);
        if (finished || forfeitedSeat[seat] || finishedSeat[seat]) {
            return false;
        }
        boolean wasCurrent = seat == currentSeat;
        forfeitedSeat[seat] = true;
        burstedSeat[seat] = true;
        finishedSeat[seat] = true;
        burstOrder.add(seat);
        // Expand the whole hand onto the board first (same as burst) so no
        // lane is permanently sealed by vanished cards.
        for (PlayingCard card : new ArrayList<>(hands.get(seat))) {
            placeOnBoardAndExpand(card);
        }
        hands.get(seat).clear();
        lastEvent = players.get(seat).name() + " が棄権しました";
        if (!checkGameOver() && wasCurrent) {
            currentSeat = nextActiveSeat(seat);
        }
        return true;
    }

    public List<PlayingCard> hand(int seat) {
        validateSeat(seat);
        return Collections.unmodifiableList(hands.get(seat));
    }

    public int handSize(int seat) {
        validateSeat(seat);
        return hands.get(seat).size();
    }

    public List<Integer> rankings() {
        List<Integer> order = new ArrayList<>(players.size());
        order.addAll(finishOrder);
        for (int i = burstOrder.size() - 1; i >= 0; i--) {
            order.add(burstOrder.get(i));
        }
        return Collections.unmodifiableList(order);
    }

    public List<Integer> legalCardIndices(int seat) {
        validateSeat(seat);
        if (finished || finishedSeat[seat] || burstedSeat[seat]) {
            return List.of();
        }
        List<PlayingCard> hand = hands.get(seat);
        List<Integer> legal = new ArrayList<>();
        for (int i = 0; i < hand.size(); i++) {
            if (isPlayableCard(hand.get(i))) {
                legal.add(i);
            }
        }
        return legal;
    }

    public boolean isPlayableCard(PlayingCard card) {
        if (card == null || card.isJoker()) {
            return false;
        }
        int s = card.suit().ordinal();
        int v = card.rank().sevensValue();
        return v == minRank[s] - 1 || v == maxRank[s] + 1;
    }

    public void playCard(int seat, int handIndex) {
        validateSeat(seat);
        if (finished) {
            throw new IllegalStateException("ゲームは終了しています");
        }
        if (seat != currentSeat) {
            throw new IllegalStateException("Not seat " + seat + "'s turn");
        }
        List<PlayingCard> hand = hands.get(seat);
        if (handIndex < 0 || handIndex >= hand.size()) {
            throw new IndexOutOfBoundsException("Invalid hand index: " + handIndex);
        }
        PlayingCard card = hand.get(handIndex);
        if (!isPlayableCard(card)) {
            throw new IllegalArgumentException("Card is not adjacent to board lane: " + card.code());
        }
        hand.remove(handIndex);
        placeOnBoardAndExpand(card);

        if (hand.isEmpty()) {
            finishedSeat[seat] = true;
            finishOrder.add(seat);
            lastEvent = players.get(seat).name() + " が " + card.code() + " を出して上がり！";
        } else {
            lastEvent = players.get(seat).name() + " が " + card.code() + " を出しました";
        }

        if (!checkGameOver()) {
            currentSeat = nextActiveSeat(seat);
        }
    }

    /**
     * Uses a pass for the current seat; on the 4th pass (when 0 passes remain), the player bursts (ドボン)
     * and all their remaining cards are placed on the board.
     * @return true if the player bursted, false for a normal pass.
     */
    public boolean pass(int seat) {
        validateSeat(seat);
        if (finished) {
            throw new IllegalStateException("ゲームは終了しています");
        }
        if (seat != currentSeat) {
            throw new IllegalStateException("Not seat " + seat + "'s turn");
        }
        if (passesUsed[seat] < MAX_PASSES) {
            passesUsed[seat]++;
            lastEvent = players.get(seat).name() + " がパス（残りパス: " + passesRemaining(seat) + "回）";
            currentSeat = nextActiveSeat(seat);
            return false;
        }
        // 4th pass -> ドボン (Burst)
        burstedSeat[seat] = true;
        finishedSeat[seat] = true;
        burstOrder.add(seat);
        List<PlayingCard> hand = hands.get(seat);
        for (PlayingCard card : hand) {
            placeOnBoardAndExpand(card);
        }
        hand.clear();
        lastEvent = players.get(seat).name() + " がパス回数超過でドボン！全手札を場に公開しました";
        if (!checkGameOver()) {
            currentSeat = nextActiveSeat(seat);
        }
        return true;
    }

    public void stepBot(int seat, Random rng) {
        validateSeat(seat);
        Objects.requireNonNull(rng, "rng");
        if (finished || seat != currentSeat) {
            return;
        }
        List<Integer> legal = legalCardIndices(seat);
        if (legal.isEmpty()) {
            pass(seat);
            return;
        }
        BotDifficulty diff = players.get(seat).botDifficulty() != null
                ? players.get(seat).botDifficulty()
                : BotDifficulty.NORMAL;
        if (diff == BotDifficulty.EASY) {
            playCard(seat, legal.get(rng.nextInt(legal.size())));
            return;
        }
        List<PlayingCard> hand = hands.get(seat);
        int bestIdx = legal.get(0);
        int bestScore = Integer.MIN_VALUE;
        for (int idx : legal) {
            PlayingCard c = hand.get(idx);
            int v = c.rank().sevensValue();
            int distFromSeven = Math.abs(v - 7);
            int ownFollowUps = countOwnCardsBeyond(hand, c.suit(), v);
            // Prefer locking lanes (cards closer to ends or where bot holds follow-up cards)
            int score = distFromSeven * 10 + ownFollowUps * 15;
            if (v == 1 || v == 13) {
                score += 20;
            }
            if (score > bestScore) {
                bestScore = score;
                bestIdx = idx;
            }
        }
        playCard(seat, bestIdx);
    }

    private static int countOwnCardsBeyond(List<PlayingCard> hand, Suit suit, int val) {
        int count = 0;
        for (PlayingCard c : hand) {
            if (c.suit() == suit) {
                int cv = c.rank().sevensValue();
                if ((val < 7 && cv < val) || (val > 7 && cv > val)) {
                    count++;
                }
            }
        }
        return count;
    }

    private void placeOnBoardAndExpand(PlayingCard card) {
        int s = card.suit().ordinal();
        int v = card.rank().sevensValue();
        boardCards[s][v] = true;
        int min = 7;
        while (min > 1 && boardCards[s][min - 1]) {
            min--;
        }
        int max = 7;
        while (max < 13 && boardCards[s][max + 1]) {
            max++;
        }
        minRank[s] = min;
        maxRank[s] = max;
    }

    private boolean checkGameOver() {
        int activeCount = 0;
        int lastActive = -1;
        for (int i = 0; i < players.size(); i++) {
            if (!finishedSeat[i]) {
                activeCount++;
                lastActive = i;
            }
        }
        if (activeCount <= 1) {
            if (activeCount == 1) {
                finishedSeat[lastActive] = true;
                finishOrder.add(lastActive);
            }
            finished = true;
            lastEvent = "7並べ決着！";
            return true;
        }
        return false;
    }

    private int nextActiveSeat(int from) {
        int n = players.size();
        for (int step = 1; step <= n; step++) {
            int s = (from + step) % n;
            if (!finishedSeat[s]) {
                return s;
            }
        }
        return -1;
    }

    private static void sortHand(List<PlayingCard> hand) {
        hand.sort(Comparator
                .comparingInt((PlayingCard c) -> c.suit().ordinal())
                .thenComparingInt(c -> c.rank().sevensValue()));
    }

    private void validateSeat(int seat) {
        if (seat < 0 || seat >= players.size()) {
            throw new IndexOutOfBoundsException("Invalid seat: " + seat);
        }
    }
}
