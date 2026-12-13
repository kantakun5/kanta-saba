package dev.fugu.lounge.cards;

import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.PlayingCard;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/**
 * Pure-Java real-time Speed (スピード) engine for 2 players (4 face-up slots + 17 draw deck each, 2 center piles, 2x4 side stacks).
 */
public final class SpeedEngine {
    public static final int HAND_SLOTS = 4;
    public static final int PERSONAL_DECK_SIZE = 17;
    public static final int SIDE_STACK_SIZE = 4;
    /** After one side readies (せーの！), auto-flip if the other side stalls. */
    public static final long FLIP_AUTO_MS = 5_000L;
    /** Whole-match inactivity limit before a safe timeout finish. */
    public static final long INACTIVITY_FINISH_MS = 90_000L;

    private final List<SeatPlayer> players;
    private final PlayingCard[][] handSlots = new PlayingCard[2][HAND_SLOTS];
    private final List<Deque<PlayingCard>> personalDecks = List.of(new ArrayDeque<>(), new ArrayDeque<>());
    private final List<List<PlayingCard>> centerPiles = List.of(new ArrayList<>(), new ArrayList<>());
    private final List<Deque<PlayingCard>> sideStacks = List.of(new ArrayDeque<>(), new ArrayDeque<>());
    private final boolean[] flipReady = new boolean[2];
    private final long[] lastBotActionMs = {Long.MIN_VALUE, Long.MIN_VALUE};
    private final Random flipRng;

    private boolean finished = false;
    private boolean draw = false;
    private int winnerSeat = -1;
    private long actionVersion = 0L;
    private long observedActionVersion = -1L;
    private long lastActivityMs = Long.MIN_VALUE;
    private long flipRequestedAtMs = -1L;
    private String lastEvent = "";

    public SpeedEngine(List<SeatPlayer> players, Random rng) {
        Objects.requireNonNull(players, "players");
        Objects.requireNonNull(rng, "rng");
        if (players.size() != 2) {
            throw new IllegalArgumentException("Speed requires exactly 2 players");
        }
        this.players = List.copyOf(players);
        this.flipRng = rng;

        List<PlayingCard> deck = new ArrayList<>(PlayingCard.standardDeck52());
        Collections.shuffle(deck, rng);
        int cursor = 0;
        for (int seat = 0; seat < 2; seat++) {
            for (int slot = 0; slot < HAND_SLOTS; slot++) {
                handSlots[seat][slot] = deck.get(cursor++);
            }
            for (int d = 0; d < PERSONAL_DECK_SIZE; d++) {
                personalDecks.get(seat).addLast(deck.get(cursor++));
            }
        }
        centerPiles.get(0).add(deck.get(cursor++));
        centerPiles.get(1).add(deck.get(cursor++));
        for (int p = 0; p < 2; p++) {
            for (int s = 0; s < SIDE_STACK_SIZE; s++) {
                sideStacks.get(p).addLast(deck.get(cursor++));
            }
        }
        this.lastEvent = "スピード開始！";
    }

    /** Package-private deterministic constructor for tests. */
    SpeedEngine(
            List<SeatPlayer> players,
            PlayingCard[][] slots,
            List<PlayingCard> deck0,
            List<PlayingCard> deck1,
            PlayingCard center0,
            PlayingCard center1,
            List<PlayingCard> side0,
            List<PlayingCard> side1,
            Random rng) {
        this.players = List.copyOf(players);
        this.flipRng = Objects.requireNonNull(rng, "rng");
        for (int seat = 0; seat < 2; seat++) {
            System.arraycopy(slots[seat], 0, handSlots[seat], 0, HAND_SLOTS);
        }
        personalDecks.get(0).addAll(deck0);
        personalDecks.get(1).addAll(deck1);
        centerPiles.get(0).add(center0);
        centerPiles.get(1).add(center1);
        sideStacks.get(0).addAll(side0);
        sideStacks.get(1).addAll(side1);
        this.lastEvent = "テスト開始";
    }

    public List<SeatPlayer> players() {
        return players;
    }

    public boolean isFinished() {
        return finished;
    }

    public int winnerSeat() {
        return winnerSeat;
    }

    public boolean isDraw() {
        return draw;
    }

    /**
     * Deterministic timer driver (B-228a [G8-M43-08]):
     * one-sided flip readiness auto-flips after {@link #FLIP_AUTO_MS};
     * {@link #INACTIVITY_FINISH_MS} without any successful play/flip safely
     * finishes the match (fewer remaining cards wins, tie is a draw).
     * The first call establishes the activity baseline.
     */
    public void tickTimers(long nowMs) {
        if (finished) {
            return;
        }
        if (lastActivityMs == Long.MIN_VALUE) {
            lastActivityMs = nowMs;
            observedActionVersion = actionVersion;
        } else if (actionVersion != observedActionVersion) {
            lastActivityMs = nowMs;
            observedActionVersion = actionVersion;
        }
        boolean onlyOneReady = flipReady[0] ^ flipReady[1];
        if (onlyOneReady) {
            if (flipRequestedAtMs < 0L) {
                flipRequestedAtMs = nowMs;
            } else if (nowMs - flipRequestedAtMs >= FLIP_AUTO_MS) {
                executeFlip();
                flipRequestedAtMs = -1L;
                lastActivityMs = nowMs;
                observedActionVersion = actionVersion;
                return;
            }
        } else {
            flipRequestedAtMs = -1L;
        }
        if (nowMs - lastActivityMs >= INACTIVITY_FINISH_MS) {
            int r0 = remainingCards(0);
            int r1 = remainingCards(1);
            finished = true;
            if (r0 < r1) {
                winnerSeat = 0;
            } else if (r1 < r0) {
                winnerSeat = 1;
            } else {
                winnerSeat = -1;
                draw = true;
            }
            lastEvent = draw
                    ? "90秒無操作タイムアウト（引分）"
                    : players.get(winnerSeat).name() + " が90秒無操作タイムアウトにより勝利";
        }
    }

    public String lastEvent() {
        return lastEvent;
    }

    public PlayingCard handSlot(int seat, int slot) {
        validateSeat(seat);
        validateSlot(slot);
        return handSlots[seat][slot];
    }

    public List<PlayingCard> handSlots(int seat) {
        validateSeat(seat);
        List<PlayingCard> copy = new ArrayList<>(HAND_SLOTS);
        for (int i = 0; i < HAND_SLOTS; i++) {
            copy.add(handSlots[seat][i]);
        }
        return Collections.unmodifiableList(copy);
    }

    public int personalDeckSize(int seat) {
        validateSeat(seat);
        return personalDecks.get(seat).size();
    }

    public int remainingCards(int seat) {
        validateSeat(seat);
        int count = personalDecks.get(seat).size();
        for (int i = 0; i < HAND_SLOTS; i++) {
            if (handSlots[seat][i] != null) {
                count++;
            }
        }
        return count;
    }

    public PlayingCard centerTop(int centerPileIndex) {
        validateCenterPile(centerPileIndex);
        List<PlayingCard> pile = centerPiles.get(centerPileIndex);
        return pile.get(pile.size() - 1);
    }

    public int centerPileSize(int centerPileIndex) {
        validateCenterPile(centerPileIndex);
        return centerPiles.get(centerPileIndex).size();
    }

    public int sideStackSize(int sideIndex) {
        validateCenterPile(sideIndex);
        return sideStacks.get(sideIndex).size();
    }

    public boolean isFlipReady(int seat) {
        validateSeat(seat);
        return flipReady[seat];
    }

    public static boolean isRankAdjacent(PlayingCard a, PlayingCard b) {
        if (a == null || b == null || a.isJoker() || b.isJoker()) {
            return false;
        }
        int r1 = a.rank().value() - 2; // 0..12
        int r2 = b.rank().value() - 2; // 0..12
        int diff = (r1 - r2 + 13) % 13;
        return diff == 1 || diff == 12;
    }

    public boolean canPlay(int seat, int handSlot, int centerPileIndex) {
        validateSeat(seat);
        validateSlot(handSlot);
        validateCenterPile(centerPileIndex);
        if (finished) {
            return false;
        }
        PlayingCard card = handSlots[seat][handSlot];
        if (card == null) {
            return false;
        }
        return isRankAdjacent(card, centerTop(centerPileIndex));
    }

    public boolean hasAnyLegalPlay(int seat) {
        validateSeat(seat);
        for (int slot = 0; slot < HAND_SLOTS; slot++) {
            for (int pile = 0; pile < 2; pile++) {
                if (canPlay(seat, slot, pile)) {
                    return true;
                }
            }
        }
        return false;
    }

    public boolean playCard(int seat, int handSlot, int centerPileIndex) {
        validateSeat(seat);
        validateSlot(handSlot);
        validateCenterPile(centerPileIndex);
        if (finished || !canPlay(seat, handSlot, centerPileIndex)) {
            return false;
        }
        PlayingCard card = handSlots[seat][handSlot];
        actionVersion++;
        centerPiles.get(centerPileIndex).add(card);
        Deque<PlayingCard> deck = personalDecks.get(seat);
        handSlots[seat][handSlot] = deck.isEmpty() ? null : deck.removeFirst();
        flipReady[0] = false;
        flipReady[1] = false;

        if (remainingCards(seat) == 0) {
            finished = true;
            winnerSeat = seat;
            lastEvent = players.get(seat).name() + " がスピード勝利！";
        } else {
            lastEvent = players.get(seat).name() + " が " + card.code() + " を場" + (centerPileIndex + 1) + "に出しました";
        }
        return true;
    }

    /**
     * Marks a seat ready to flip (せーの！). Flips immediately when both seats are ready.
     * @return true if the flip executed.
     */
    public boolean requestFlip(int seat) {
        validateSeat(seat);
        if (finished) {
            return false;
        }
        flipReady[seat] = true;
        if (flipReady[0] && flipReady[1]) {
            executeFlip();
            return true;
        }
        lastEvent = players.get(seat).name() + " が「せーの！」待機中";
        return false;
    }

    private void executeFlip() {
        if (sideStacks.get(0).isEmpty() || sideStacks.get(1).isEmpty()) {
            recycleCenterPilesToSideStacks();
        }
        for (int p = 0; p < 2; p++) {
            if (!sideStacks.get(p).isEmpty()) {
                centerPiles.get(p).add(sideStacks.get(p).removeFirst());
            }
        }
        flipReady[0] = false;
        flipReady[1] = false;
        flipRequestedAtMs = -1L;
        actionVersion++;
        lastEvent = "せーの！新しい台札がめくられました";
    }

    private void recycleCenterPilesToSideStacks() {
        List<PlayingCard> pool = new ArrayList<>();
        for (int p = 0; p < 2; p++) {
            while (!sideStacks.get(p).isEmpty()) {
                pool.add(sideStacks.get(p).removeFirst());
            }
            pool.addAll(centerPiles.get(p));
            centerPiles.get(p).clear();
        }
        Collections.shuffle(pool, flipRng);
        // Keep 1 base card if needed? We distribute all into the 2 side stacks so executeFlip pops 1 to each center pile.
        for (int i = 0; i < pool.size(); i++) {
            sideStacks.get(i % 2).addLast(pool.get(i));
        }
    }

    public static long botReactionIntervalMs(BotDifficulty difficulty) {
        if (difficulty == null) {
            return 950L;
        }
        return switch (difficulty) {
            case EASY -> 1600L;
            case NORMAL -> 950L;
            case HARD -> 520L;
        };
    }

    public void tickBot(Random rng, long nowMs) {
        Objects.requireNonNull(rng, "rng");
        if (finished) {
            return;
        }
        for (int seat = 0; seat < 2; seat++) {
            if (players.get(seat).bot()) {
                tickBotSeat(seat, rng, nowMs);
                if (finished) {
                    return;
                }
            }
        }
    }

    public void tickBotSeat(int seat, Random rng, long nowMs) {
        validateSeat(seat);
        Objects.requireNonNull(rng, "rng");
        if (finished || !players.get(seat).bot()) {
            return;
        }
        long interval = botReactionIntervalMs(players.get(seat).botDifficulty());
        if (lastBotActionMs[seat] != Long.MIN_VALUE && nowMs - lastBotActionMs[seat] < interval) {
            return;
        }
        List<int[]> legalMoves = new ArrayList<>();
        for (int slot = 0; slot < HAND_SLOTS; slot++) {
            for (int pile = 0; pile < 2; pile++) {
                if (canPlay(seat, slot, pile)) {
                    legalMoves.add(new int[] {slot, pile});
                }
            }
        }
        if (!legalMoves.isEmpty()) {
            int[] move = legalMoves.get(rng.nextInt(legalMoves.size()));
            playCard(seat, move[0], move[1]);
            lastBotActionMs[seat] = nowMs;
        } else if (!flipReady[seat]) {
            requestFlip(seat);
            lastBotActionMs[seat] = nowMs;
        }
    }

    private void validateSeat(int seat) {
        if (seat < 0 || seat >= 2) {
            throw new IndexOutOfBoundsException("Invalid seat for Speed: " + seat);
        }
    }

    private static void validateSlot(int slot) {
        if (slot < 0 || slot >= HAND_SLOTS) {
            throw new IndexOutOfBoundsException("Invalid hand slot: " + slot);
        }
    }

    private static void validateCenterPile(int pile) {
        if (pile < 0 || pile >= 2) {
            throw new IndexOutOfBoundsException("Invalid center pile index: " + pile);
        }
    }
}
