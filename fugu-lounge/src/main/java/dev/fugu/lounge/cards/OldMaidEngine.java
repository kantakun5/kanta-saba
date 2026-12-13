package dev.fugu.lounge.cards;

import dev.fugu.lounge.cards.CardModels.PlayingCard;
import dev.fugu.lounge.cards.CardModels.Rank;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

/**
 * Pure-Java Old Maid (ババ抜き) engine using 53 cards (52 + Red Joker).
 */
public final class OldMaidEngine {
    public record PickOutcome(
            int drawerSeat,
            int targetSeat,
            PlayingCard drawnCard,
            List<PlayingCard> droppedPair,
            boolean drawerFinished,
            boolean targetFinished,
            boolean gameFinished) {}

    private final List<SeatPlayer> players;
    private final List<List<PlayingCard>> hands;
    private final boolean[] finishedSeat;
    private final boolean[] forfeitedSeat;
    private final List<Integer> finishOrder = new ArrayList<>();

    private int currentSeat = 0;
    private List<PlayingCard> lastDroppedPair = List.of();
    private boolean finished = false;
    private String lastEvent = "";

    public OldMaidEngine(List<SeatPlayer> players, Random rng) {
        Objects.requireNonNull(players, "players");
        Objects.requireNonNull(rng, "rng");
        if (players.size() < 2 || players.size() > 6) {
            throw new IllegalArgumentException("Old Maid requires 2..6 players");
        }
        this.players = List.copyOf(players);
        int n = players.size();
        this.hands = new ArrayList<>(n);
        this.finishedSeat = new boolean[n];
        this.forfeitedSeat = new boolean[n];
        for (int i = 0; i < n; i++) {
            this.hands.add(new ArrayList<>());
        }

        List<PlayingCard> deck = new ArrayList<>(PlayingCard.standardDeck53());
        Collections.shuffle(deck, rng);
        for (int i = 0; i < deck.size(); i++) {
            hands.get(i % n).add(deck.get(i));
        }

        for (int i = 0; i < n; i++) {
            discardAllPairs(hands.get(i));
            if (hands.get(i).isEmpty()) {
                finishedSeat[i] = true;
                finishOrder.add(i);
            }
        }
        checkGameOver();
        if (!finished) {
            currentSeat = firstActiveSeatFrom(0);
            lastEvent = "ババ抜き開始！" + players.get(currentSeat).name() + " が引く番です";
        }
    }

    public List<SeatPlayer> players() {
        return players;
    }

    public int currentSeat() {
        return currentSeat;
    }

    public int targetSeat() {
        if (finished) {
            return -1;
        }
        return nextActiveSeatAfter(currentSeat);
    }

    public boolean isFinished() {
        return finished;
    }

    public boolean isSeatFinished(int seat) {
        validateSeat(seat);
        return finishedSeat[seat];
    }

    public boolean isSeatForfeited(int seat) {
        validateSeat(seat);
        return forfeitedSeat[seat];
    }

    /**
     * Mid-game forfeit ([G8-M43-07]): the seat's remaining cards (joker
     * included) are dealt one by one to surviving neighbours in turn, with
     * newly formed pairs discarded immediately and empty-handed recipients
     * finished. The seat leaves the ring; one survivor left ends the game.
     */
    public boolean eliminateOrForfeitSeat(int seat) {
        validateSeat(seat);
        if (finished || forfeitedSeat[seat] || finishedSeat[seat]) {
            return false;
        }
        forfeitedSeat[seat] = true;
        int oldCurrent = currentSeat;
        List<PlayingCard> remaining = new ArrayList<>(hands.get(seat));
        hands.get(seat).clear();

        int recipient = nextSurvivorSeatAfter(seat);
        for (PlayingCard card : remaining) {
            if (recipient < 0) {
                break;
            }
            List<PlayingCard> recipientHand = hands.get(recipient);
            recipientHand.add(card);
            discardAllPairs(recipientHand);
            if (recipientHand.isEmpty() && !finishedSeat[recipient]) {
                finishedSeat[recipient] = true;
                finishOrder.add(recipient);
            }
            recipient = nextSurvivorSeatAfter(recipient);
        }
        checkGameOver();
        if (!finished && (finishedSeat[currentSeat] || forfeitedSeat[currentSeat])) {
            int from = (oldCurrent == seat || finishedSeat[oldCurrent] || forfeitedSeat[oldCurrent])
                    ? seat : oldCurrent;
            int next = nextSurvivorSeatAfter(from == seat && oldCurrent != seat ? oldCurrent : seat);
            if (oldCurrent != seat && !finishedSeat[oldCurrent] && !forfeitedSeat[oldCurrent]) {
                currentSeat = oldCurrent;
            } else if (next >= 0) {
                currentSeat = next;
            }
        }
        lastEvent = players.get(seat).name() + " が棄権しました";
        return true;
    }

    private int nextSurvivorSeatAfter(int from) {
        for (int step = 1; step <= players.size(); step++) {
            int s = Math.floorMod(from + step, players.size());
            if (!finishedSeat[s] && !forfeitedSeat[s]) {
                return s;
            }
        }
        return -1;
    }

    public List<PlayingCard> hand(int seat) {
        validateSeat(seat);
        return Collections.unmodifiableList(hands.get(seat));
    }

    public int handSize(int seat) {
        validateSeat(seat);
        return hands.get(seat).size();
    }

    public List<PlayingCard> lastDroppedPair() {
        return lastDroppedPair;
    }

    public List<Integer> finishOrder() {
        return Collections.unmodifiableList(finishOrder);
    }

    public int loserSeat() {
        if (!finished || finishOrder.isEmpty()) {
            return -1;
        }
        return finishOrder.get(finishOrder.size() - 1);
    }

    public String rankLabel(int seat) {
        validateSeat(seat);
        int idx = finishOrder.indexOf(seat);
        if (idx < 0) {
            return "対戦中";
        }
        if (finished && idx == finishOrder.size() - 1) {
            return "ビリ(ババ)";
        }
        return (idx + 1) + "位";
    }

    public String lastEvent() {
        return lastEvent;
    }

    public void shuffleHand(int seat, Random rng) {
        validateSeat(seat);
        Objects.requireNonNull(rng, "rng");
        if (finished || finishedSeat[seat] || forfeitedSeat[seat]) {
            return;
        }
        Collections.shuffle(hands.get(seat), rng);
        lastEvent = players.get(seat).name() + " が手札をシャッフルしました";
    }

    public PickOutcome pickCard(int seat, int targetIndex) {
        validateSeat(seat);
        if (finished) {
            throw new IllegalStateException("ゲームは終了しています");
        }
        if (seat != currentSeat) {
            throw new IllegalStateException("Not seat " + seat + "'s turn");
        }
        int target = targetSeat();
        List<PlayingCard> targetHand = hands.get(target);
        if (targetIndex < 0 || targetIndex >= targetHand.size()) {
            throw new IndexOutOfBoundsException("Invalid target card index: " + targetIndex);
        }

        PlayingCard drawn = targetHand.remove(targetIndex);
        boolean targetJustFinished = false;
        if (targetHand.isEmpty()) {
            finishedSeat[target] = true;
            finishOrder.add(target);
            targetJustFinished = true;
        }

        List<PlayingCard> drawerHand = hands.get(seat);
        List<PlayingCard> dropped = List.of();
        if (!drawn.isJoker()) {
            int matchIdx = -1;
            for (int i = 0; i < drawerHand.size(); i++) {
                PlayingCard existing = drawerHand.get(i);
                if (!existing.isJoker() && existing.rank() == drawn.rank()) {
                    matchIdx = i;
                    break;
                }
            }
            if (matchIdx >= 0) {
                PlayingCard mate = drawerHand.remove(matchIdx);
                dropped = List.of(mate, drawn);
            } else {
                drawerHand.add(drawn);
            }
        } else {
            drawerHand.add(drawn);
        }
        this.lastDroppedPair = dropped;

        boolean drawerJustFinished = false;
        if (drawerHand.isEmpty()) {
            finishedSeat[seat] = true;
            finishOrder.add(seat);
            drawerJustFinished = true;
        }

        checkGameOver();
        if (finished) {
            lastEvent = players.get(loserSeat()).name() + " がババ残り！決着！";
        } else {
            currentSeat = nextActiveSeatAfter(seat);
            String pairNote = dropped.isEmpty() ? "（ペアなし）" : "（ペア成立: " + dropped.get(0).code() + " & " + dropped.get(1).code() + "）";
            lastEvent = players.get(seat).name() + " が " + players.get(target).name() + " から1枚引きました" + pairNote;
        }

        return new PickOutcome(
                seat,
                target,
                drawn,
                dropped,
                drawerJustFinished,
                targetJustFinished,
                finished);
    }

    public void stepBot(int seat, Random rng) {
        validateSeat(seat);
        Objects.requireNonNull(rng, "rng");
        if (finished || seat != currentSeat) {
            return;
        }
        if (hands.get(seat).size() > 1 && rng.nextDouble() < 0.35) {
            shuffleHand(seat, rng);
        }
        int target = targetSeat();
        int targetSize = hands.get(target).size();
        int pickIdx = rng.nextInt(targetSize);
        pickCard(seat, pickIdx);
    }

    private static void discardAllPairs(List<PlayingCard> hand) {
        Map<Rank, PlayingCard> unpaired = new EnumMap<>(Rank.class);
        List<PlayingCard> kept = new ArrayList<>();
        for (PlayingCard card : hand) {
            if (card.isJoker()) {
                kept.add(card);
                continue;
            }
            PlayingCard prev = unpaired.remove(card.rank());
            if (prev == null) {
                unpaired.put(card.rank(), card);
            }
        }
        kept.addAll(unpaired.values());
        hand.clear();
        hand.addAll(kept);
    }

    private void checkGameOver() {
        int aliveCount = 0;
        int aliveSeat = -1;
        for (int i = 0; i < players.size(); i++) {
            if (!finishedSeat[i] && !forfeitedSeat[i]) {
                aliveCount++;
                aliveSeat = i;
            }
        }
        if (aliveCount <= 1) {
            if (aliveCount == 1) {
                finishedSeat[aliveSeat] = true;
                finishOrder.add(aliveSeat);
            }
            finished = true;
        }
    }

    private int firstActiveSeatFrom(int start) {
        for (int step = 0; step < players.size(); step++) {
            int s = (start + step) % players.size();
            if (!finishedSeat[s] && !forfeitedSeat[s]) return s;
        }
        return -1;
    }

    private int nextActiveSeatAfter(int from) {
        return nextSurvivorSeatAfter(from);
    }

    private void validateSeat(int seat) {
        if (seat < 0 || seat >= players.size()) {
            throw new IndexOutOfBoundsException("Invalid seat: " + seat);
        }
    }
}
