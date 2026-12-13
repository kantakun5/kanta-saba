package dev.fugu.lounge.cards;

import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import dev.fugu.lounge.cards.CardModels.UnoCard;
import dev.fugu.lounge.cards.CardModels.UnoColor;
import dev.fugu.lounge.cards.CardModels.UnoValue;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/**
 * Pure-Java 108-card UNO state machine (2-6 players, draw stacking, 7-0 rule, jump-in, UNO call/catch).
 */
public final class UnoEngine {
    public static final int INITIAL_HAND_SIZE = 7;

    public record UnoRulesConfig(boolean stackDrawCards, boolean sevenZeroRule, boolean jumpIn) {
        public static final UnoRulesConfig DEFAULT = new UnoRulesConfig(true, true, false);
    }

    public enum Phase {
        PLAYING,
        PICK_WILD_COLOR,
        PICK_SWAP_TARGET,
        FINISHED
    }

    private final UnoRulesConfig rules;
    private final List<SeatPlayer> players;
    private final List<List<UnoCard>> hands;
    private final Deque<UnoCard> drawPile = new ArrayDeque<>();
    private final List<UnoCard> discardPile = new ArrayList<>();
    private final boolean[] unoDeclared;
    private final boolean[] unoVulnerable;
    private final boolean[] forfeitedSeat;

    private Phase phase = Phase.PLAYING;
    private int currentSeat = 0;
    private int direction = 1;
    private UnoColor activeColor;
    private int pendingDrawCount = 0;
    private boolean pendingSkipAfterWild = false;
    private int winnerSeat = -1;
    private String lastEvent = "";
    private Random shuffleRng;

    public UnoEngine(List<SeatPlayer> players, UnoRulesConfig rules, Random rng) {
        Objects.requireNonNull(players, "players");
        this.rules = Objects.requireNonNull(rules, "rules");
        Objects.requireNonNull(rng, "rng");
        if (players.size() < 2 || players.size() > 6) {
            throw new IllegalArgumentException("UNO requires 2..6 players");
        }
        this.players = List.copyOf(players);
        this.shuffleRng = rng;
        int n = players.size();
        this.hands = new ArrayList<>(n);
        this.unoDeclared = new boolean[n];
        this.unoVulnerable = new boolean[n];
        this.forfeitedSeat = new boolean[n];

        List<UnoCard> deck = new ArrayList<>(UnoCard.officialDeck108());
        Collections.shuffle(deck, rng);
        int cursor = 0;
        for (int i = 0; i < n; i++) {
            List<UnoCard> hand = new ArrayList<>(INITIAL_HAND_SIZE);
            for (int c = 0; c < INITIAL_HAND_SIZE; c++) {
                hand.add(deck.get(cursor++));
            }
            hands.add(hand);
        }
        for (int i = cursor; i < deck.size(); i++) {
            drawPile.addLast(deck.get(i));
        }

        // Flip initial face-up card that is not WILD_DRAW_FOUR
        UnoCard starter = drawPile.removeFirst();
        while (starter.value() == UnoValue.WILD_DRAW_FOUR) {
            drawPile.addLast(starter);
            List<UnoCard> temp = new ArrayList<>(drawPile);
            Collections.shuffle(temp, rng);
            drawPile.clear();
            drawPile.addAll(temp);
            starter = drawPile.removeFirst();
        }
        discardPile.add(starter);
        this.activeColor = starter.color().isColored()
                ? starter.color()
                : UnoColor.standardColors().get(rng.nextInt(4));
        this.lastEvent = "ゲーム開始！場札: " + formatCardJp(starter);
    }

    /** Package-private deterministic constructor for tests. */
    UnoEngine(
            List<SeatPlayer> players,
            UnoRulesConfig rules,
            List<List<UnoCard>> initialHands,
            List<UnoCard> initialDrawPile,
            UnoCard initialDiscard,
            UnoColor initialActiveColor,
            Random rng) {
        this.rules = Objects.requireNonNull(rules, "rules");
        this.players = List.copyOf(players);
        this.shuffleRng = Objects.requireNonNull(rng, "rng");
        int n = players.size();
        this.hands = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            this.hands.add(new ArrayList<>(initialHands.get(i)));
        }
        this.unoDeclared = new boolean[n];
        this.unoVulnerable = new boolean[n];
        this.forfeitedSeat = new boolean[n];
        this.drawPile.addAll(initialDrawPile);
        this.discardPile.add(initialDiscard);
        this.activeColor = initialActiveColor;
        this.lastEvent = "テスト開始";
    }

    public UnoRulesConfig rules() {
        return rules;
    }

    public List<SeatPlayer> players() {
        return players;
    }

    public Phase phase() {
        return phase;
    }

    public int currentSeat() {
        return currentSeat;
    }

    public int direction() {
        return direction;
    }

    public UnoColor activeColor() {
        return activeColor;
    }

    public int pendingDrawCount() {
        return pendingDrawCount;
    }

    public int winnerSeat() {
        return winnerSeat;
    }

    public boolean isFinished() {
        return phase == Phase.FINISHED;
    }

    public boolean isSeatForfeited(int seat) {
        validateSeat(seat);
        return forfeitedSeat[seat];
    }

    /**
     * Mid-game forfeit ([G8-M43-07]): the seat's hand returns to the draw-pile
     * recycle pool, the seat is excluded from turns and 7/0 swap targets, and
     * play advances safely even when the seat was acting or picking. With one
     * active seat left, that seat wins.
     */
    public boolean eliminateOrForfeitSeat(int seat) {
        validateSeat(seat);
        if (phase == Phase.FINISHED || forfeitedSeat[seat]) {
            return false;
        }
        boolean wasCurrent = seat == currentSeat;
        boolean wasPickPhase = phase == Phase.PICK_WILD_COLOR || phase == Phase.PICK_SWAP_TARGET;
        forfeitedSeat[seat] = true;
        // Return to the BOTTOM of the discard pile (recycled by reshuffle,
        // top discard unchanged, hand order not predictable from the draw pile).
        List<UnoCard> returned = new ArrayList<>(hands.get(seat));
        hands.get(seat).clear();
        discardPile.addAll(0, returned);
        unoDeclared[seat] = false;
        unoVulnerable[seat] = false;

        int activeCount = 0;
        int soleActive = -1;
        for (int i = 0; i < players.size(); i++) {
            if (!forfeitedSeat[i]) {
                activeCount++;
                soleActive = i;
            }
        }
        if (activeCount <= 1) {
            phase = Phase.FINISHED;
            winnerSeat = activeCount == 1 ? soleActive : -1;
            lastEvent = players.get(seat).name() + " が棄権し、" + (winnerSeat >= 0 ? players.get(winnerSeat).name() : "") + " が上がり！";
            return true;
        }
        if (wasCurrent) {
            if (wasPickPhase) {
                phase = Phase.PLAYING;
                pendingSkipAfterWild = false;
                pendingDrawCount = 0;
            } else if (pendingDrawCount > 0 && phase == Phase.PLAYING) {
                // The forfeiting seat takes its pending draw penalty with it.
                pendingDrawCount = 0;
            }
            currentSeat = nextSeat(seat, 1);
        }
        lastEvent = players.get(seat).name() + " が棄権しました";
        return true;
    }

    public String lastEvent() {
        return lastEvent;
    }

    public UnoCard topDiscard() {
        return discardPile.get(discardPile.size() - 1);
    }

    public int drawPileSize() {
        return drawPile.size();
    }

    public int discardPileSize() {
        return discardPile.size();
    }

    public List<UnoCard> hand(int seat) {
        validateSeat(seat);
        return Collections.unmodifiableList(hands.get(seat));
    }

    public int handSize(int seat) {
        validateSeat(seat);
        return hands.get(seat).size();
    }

    public boolean isUnoDeclared(int seat) {
        validateSeat(seat);
        return unoDeclared[seat];
    }

    public boolean isUnoVulnerable(int seat) {
        validateSeat(seat);
        return unoVulnerable[seat];
    }

    public List<Integer> legalCardIndices(int seat) {
        validateSeat(seat);
        if (phase != Phase.PLAYING || forfeitedSeat[seat]) {
            return List.of();
        }
        List<UnoCard> hand = hands.get(seat);
        UnoCard top = topDiscard();
        List<Integer> legal = new ArrayList<>();
        if (seat != currentSeat) {
            if (rules.jumpIn() && pendingDrawCount == 0) {
                for (int i = 0; i < hand.size(); i++) {
                    if (hand.get(i).equals(top)) {
                        legal.add(i);
                    }
                }
            }
            return legal;
        }
        for (int i = 0; i < hand.size(); i++) {
            if (isCardPlayableOnTurn(hand.get(i), top)) {
                legal.add(i);
            }
        }
        return legal;
    }

    private boolean isCardPlayableOnTurn(UnoCard card, UnoCard top) {
        if (pendingDrawCount > 0) {
            if (!rules.stackDrawCards()) {
                return false;
            }
            if (top.value() == UnoValue.DRAW_TWO) {
                return card.value() == UnoValue.DRAW_TWO || card.value() == UnoValue.WILD_DRAW_FOUR;
            }
            if (top.value() == UnoValue.WILD_DRAW_FOUR) {
                return card.value() == UnoValue.WILD_DRAW_FOUR;
            }
            return false;
        }
        return card.value().isWild()
                || card.color() == activeColor
                || card.value() == top.value();
    }

    public void playCard(int seat, int handIndex) {
        validateSeat(seat);
        if (forfeitedSeat[seat]) {
            throw new IllegalStateException("Forfeited seat cannot play");
        }
        if (phase != Phase.PLAYING) {
            throw new IllegalStateException("Cannot play card in phase " + phase);
        }
        List<UnoCard> hand = hands.get(seat);
        if (handIndex < 0 || handIndex >= hand.size()) {
            throw new IndexOutOfBoundsException("Invalid hand index: " + handIndex);
        }
        UnoCard card = hand.get(handIndex);
        UnoCard top = topDiscard();
        boolean jumpingIn = false;
        if (seat != currentSeat) {
            if (rules.jumpIn() && pendingDrawCount == 0 && card.equals(top)) {
                jumpingIn = true;
                currentSeat = seat;
            } else {
                throw new IllegalStateException("Not seat " + seat + "'s turn");
            }
        } else if (!isCardPlayableOnTurn(card, top)) {
            throw new IllegalArgumentException("Illegal UNO play: " + card.code() + " on " + top.code() + " (color=" + activeColor + ")");
        }

        hand.remove(handIndex);
        discardPile.add(card);
        if (card.color().isColored()) {
            activeColor = card.color();
        }

        if (hand.size() == 1) {
            if (!unoDeclared[seat]) {
                unoVulnerable[seat] = true;
            }
        } else {
            unoDeclared[seat] = false;
            unoVulnerable[seat] = false;
        }

        if (hand.isEmpty()) {
            if (card.value() == UnoValue.DRAW_TWO) {
                pendingDrawCount += 2;
            } else if (card.value() == UnoValue.WILD_DRAW_FOUR) {
                pendingDrawCount += 4;
            }
            phase = Phase.FINISHED;
            winnerSeat = seat;
            lastEvent = (jumpingIn ? "ジャンピン！" : "") + players.get(seat).name() + " が上がり！";
            return;
        }

        int n = players.size();
        if (card.value() == UnoValue.WILD || card.value() == UnoValue.WILD_DRAW_FOUR) {
            if (card.value() == UnoValue.WILD_DRAW_FOUR) {
                pendingDrawCount += 4;
                pendingSkipAfterWild = !rules.stackDrawCards();
            } else {
                pendingSkipAfterWild = false;
            }
            phase = Phase.PICK_WILD_COLOR;
            lastEvent = players.get(seat).name() + " が " + formatCardJp(card) + " を出しました（色を選択）";
            return;
        }

        if (rules.sevenZeroRule() && card.value() == UnoValue.SEVEN) {
            phase = Phase.PICK_SWAP_TARGET;
            lastEvent = players.get(seat).name() + " が 7 を出しました（交換相手を選択）";
            return;
        }

        if (rules.sevenZeroRule() && card.value() == UnoValue.ZERO) {
            rotateHandsInDirection();
            lastEvent = players.get(seat).name() + " が 0 を出し、全員の手札が回転しました！";
            advanceTurn(1);
            return;
        }

        if (card.value() == UnoValue.REVERSE) {
            int activeCount = 0;
            for (boolean f : forfeitedSeat) {
                if (!f) {
                    activeCount++;
                }
            }
            if (activeCount == 2) {
                // Official UNO 2-player rule: Reverse acts as Skip
                lastEvent = players.get(seat).name() + " がリバース（2人戦のためスキップ）";
                advanceTurn(2);
            } else {
                direction = -direction;
                lastEvent = players.get(seat).name() + " がリバース！順番が反転しました";
                advanceTurn(1);
            }
            return;
        }

        if (card.value() == UnoValue.SKIP) {
            lastEvent = players.get(seat).name() + " がスキップ！";
            advanceTurn(2);
            return;
        }

        if (card.value() == UnoValue.DRAW_TWO) {
            pendingDrawCount += 2;
            lastEvent = players.get(seat).name() + " がドロー2！（累積 +" + pendingDrawCount + "）";
            if (!rules.stackDrawCards()) {
                int victim = nextSeat(currentSeat, 1);
                drawCardsIntoHand(victim, pendingDrawCount);
                pendingDrawCount = 0;
                advanceTurn(2);
            } else {
                advanceTurn(1);
            }
            return;
        }

        lastEvent = (jumpingIn ? "ジャンピン！" : "") + players.get(seat).name() + " が " + formatCardJp(card) + " を出しました";
        advanceTurn(1);
    }

    static String formatCardJp(UnoCard card) {
        if (card == null) {
            return "";
        }
        return switch (card.value()) {
            case WILD -> "ワイルド";
            case WILD_DRAW_FOUR -> "ワイルド+4";
            case SKIP -> card.color().displayNameJp() + "スキップ";
            case REVERSE -> card.color().displayNameJp() + "リバース";
            case DRAW_TWO -> card.color().displayNameJp() + "+2";
            default -> card.color().displayNameJp() + card.value().code();
        };
    }

    public void pickWildColor(int seat, UnoColor color) {
        validateSeat(seat);
        Objects.requireNonNull(color, "color");
        if (phase != Phase.PICK_WILD_COLOR || seat != currentSeat) {
            throw new IllegalStateException("Not waiting for wild color from seat " + seat);
        }
        if (!color.isColored()) {
            throw new IllegalArgumentException("Must pick a colored UnoColor, got " + color);
        }
        this.activeColor = color;
        this.phase = Phase.PLAYING;
        if (pendingSkipAfterWild) {
            pendingSkipAfterWild = false;
            int victim = nextSeat(currentSeat, 1);
            drawCardsIntoHand(victim, pendingDrawCount);
            pendingDrawCount = 0;
            lastEvent = players.get(seat).name() + " が色 " + color.displayNameJp() + " を選択（次プレイヤー引いてスキップ）";
            advanceTurn(2);
        } else {
            lastEvent = players.get(seat).name() + " が色 " + color.displayNameJp() + " を選択";
            advanceTurn(1);
        }
    }

    public void pickSwapTarget(int seat, int targetSeat) {
        validateSeat(seat);
        validateSeat(targetSeat);
        if (phase != Phase.PICK_SWAP_TARGET || seat != currentSeat) {
            throw new IllegalStateException("Not waiting for swap target from seat " + seat);
        }
        if (targetSeat == seat) {
            throw new IllegalArgumentException("Cannot swap hand with yourself");
        }
        if (forfeitedSeat[seat] || forfeitedSeat[targetSeat]) {
            throw new IllegalArgumentException("Forfeited seats cannot swap hands");
        }
        List<UnoCard> temp = hands.get(seat);
        hands.set(seat, hands.get(targetSeat));
        hands.set(targetSeat, temp);
        syncUnoFlagsForHandSize(seat);
        syncUnoFlagsForHandSize(targetSeat);
        this.phase = Phase.PLAYING;
        lastEvent = players.get(seat).name() + " と " + players.get(targetSeat).name() + " が手札を交換しました！";
        advanceTurn(1);
    }

    /**
     * Draws either pendingDrawCount (when > 0) or 1 card and advances the turn.
     * @return the cards drawn.
     */
    public List<UnoCard> drawCard(int seat) {
        validateSeat(seat);
        if (phase != Phase.PLAYING || seat != currentSeat) {
            throw new IllegalStateException("Not seat " + seat + "'s turn to draw");
        }
        int count = pendingDrawCount > 0 ? pendingDrawCount : 1;
        pendingDrawCount = 0;
        List<UnoCard> drawn = drawCardsIntoHand(seat, count);
        lastEvent = players.get(seat).name() + " が " + drawn.size() + " 枚引きました";
        advanceTurn(1);
        return drawn;
    }

    public boolean callUno(int seat) {
        validateSeat(seat);
        if (phase == Phase.FINISHED) {
            return false;
        }
        int size = hands.get(seat).size();
        boolean prePlayDeclaration = (size == 2 && seat == currentSeat);
        boolean postPlayDeclaration = (size == 1 && !unoDeclared[seat]);
        if (!prePlayDeclaration && !postPlayDeclaration) {
            return false;
        }
        unoDeclared[seat] = true;
        unoVulnerable[seat] = false;
        lastEvent = players.get(seat).name() + " が UNO! を宣言！";
        return true;
    }

    public boolean catchUno(int catcherSeat, int targetSeat) {
        validateSeat(catcherSeat);
        validateSeat(targetSeat);
        if (phase == Phase.FINISHED || catcherSeat == targetSeat) {
            return false;
        }
        if (hands.get(targetSeat).size() != 1 || !unoVulnerable[targetSeat]) {
            return false;
        }
        drawCardsIntoHand(targetSeat, 2);
        unoVulnerable[targetSeat] = false;
        unoDeclared[targetSeat] = false;
        lastEvent = players.get(catcherSeat).name() + " が " + players.get(targetSeat).name() + " のUNO忘れを指摘（+2枚）！";
        return true;
    }

    public void stepBot(int seat, Random rng) {
        validateSeat(seat);
        Objects.requireNonNull(rng, "rng");
        if (phase == Phase.FINISHED || seat != currentSeat) {
            return;
        }
        if (phase == Phase.PICK_WILD_COLOR) {
            pickWildColor(seat, chooseBestColor(seat, rng));
            return;
        }
        if (phase == Phase.PICK_SWAP_TARGET) {
            pickSwapTarget(seat, chooseBestSwapTarget(seat));
            return;
        }
        List<Integer> legal = legalCardIndices(seat);
        if (legal.isEmpty()) {
            drawCard(seat);
            return;
        }
        BotDifficulty diff = players.get(seat).botDifficulty() != null
                ? players.get(seat).botDifficulty()
                : BotDifficulty.NORMAL;
        int chosenIdx = chooseBotCardIndex(seat, legal, diff, rng);
        if (hands.get(seat).size() == 2) {
            double declareChance = switch (diff) {
                case EASY -> 0.70;
                case NORMAL -> 0.85;
                case HARD -> 0.92;
            };
            if (rng.nextDouble() < declareChance) {
                callUno(seat);
            }
        }
        playCard(seat, chosenIdx);
        if (phase == Phase.PICK_WILD_COLOR && currentSeat == seat) {
            pickWildColor(seat, chooseBestColor(seat, rng));
        } else if (phase == Phase.PICK_SWAP_TARGET && currentSeat == seat) {
            pickSwapTarget(seat, chooseBestSwapTarget(seat));
        }
    }

    private int chooseBotCardIndex(int seat, List<Integer> legal, BotDifficulty diff, Random rng) {
        if (diff == BotDifficulty.EASY) {
            return legal.get(rng.nextInt(legal.size()));
        }
        List<UnoCard> hand = hands.get(seat);
        int next = nextSeat(seat, 1);
        boolean nextLow = hands.get(next).size() <= 2;
        int bestIdx = legal.get(0);
        int bestScore = Integer.MIN_VALUE;
        for (int idx : legal) {
            UnoCard card = hand.get(idx);
            int score = 0;
            if (pendingDrawCount > 0) {
                score += card.value() == UnoValue.DRAW_TWO ? 100 : 50;
            } else {
                if (!card.value().isWild()) {
                    score += 40;
                }
                if (nextLow && (card.value() == UnoValue.DRAW_TWO || card.value() == UnoValue.SKIP || card.value() == UnoValue.REVERSE)) {
                    score += 35;
                }
                if (rules.sevenZeroRule() && card.value() == UnoValue.SEVEN) {
                    int minOpp = minOpponentHandSize(seat);
                    score += (hand.size() - minOpp) * 15;
                }
                score += card.value().points();
            }
            if (score > bestScore) {
                bestScore = score;
                bestIdx = idx;
            }
        }
        return bestIdx;
    }

    private UnoColor chooseBestColor(int seat, Random rng) {
        int[] counts = new int[4];
        List<UnoColor> colors = UnoColor.standardColors();
        for (UnoCard c : hands.get(seat)) {
            if (c.color().isColored()) {
                counts[colors.indexOf(c.color())]++;
            }
        }
        int best = 0;
        for (int i = 1; i < 4; i++) {
            if (counts[i] > counts[best]) {
                best = i;
            }
        }
        if (counts[best] == 0) {
            return colors.get(rng.nextInt(4));
        }
        return colors.get(best);
    }

    private int chooseBestSwapTarget(int seat) {
        int bestTarget = -1;
        int minSize = Integer.MAX_VALUE;
        for (int i = 0; i < players.size(); i++) {
            if (i != seat && !forfeitedSeat[i] && hands.get(i).size() < minSize) {
                minSize = hands.get(i).size();
                bestTarget = i;
            }
        }
        return bestTarget;
    }

    private int minOpponentHandSize(int seat) {
        int min = Integer.MAX_VALUE;
        for (int i = 0; i < players.size(); i++) {
            if (i != seat && !forfeitedSeat[i]) {
                min = Math.min(min, hands.get(i).size());
            }
        }
        return min;
    }

    private void rotateHandsInDirection() {
        List<Integer> active = new ArrayList<>();
        for (int i = 0; i < players.size(); i++) {
            if (!forfeitedSeat[i]) {
                active.add(i);
            }
        }
        if (active.size() <= 1) {
            return;
        }
        List<List<UnoCard>> copy = new ArrayList<>();
        for (int seat : active) {
            copy.add(hands.get(seat));
        }
        for (int i = 0; i < active.size(); i++) {
            int target = active.get(Math.floorMod(i + direction, active.size()));
            hands.set(target, copy.get(i));
        }
        for (int seat : active) {
            syncUnoFlagsForHandSize(seat);
        }
    }

    private void syncUnoFlagsForHandSize(int seat) {
        if (hands.get(seat).size() != 1) {
            unoDeclared[seat] = false;
            unoVulnerable[seat] = false;
        } else if (!unoDeclared[seat]) {
            unoVulnerable[seat] = true;
        }
    }

    private List<UnoCard> drawCardsIntoHand(int seat, int count) {
        List<UnoCard> drawn = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (drawPile.isEmpty()) {
                reshuffleDiscardIntoDrawPile();
            }
            if (drawPile.isEmpty()) {
                break;
            }
            UnoCard card = drawPile.removeFirst();
            hands.get(seat).add(card);
            drawn.add(card);
        }
        if (hands.get(seat).size() != 1) {
            unoDeclared[seat] = false;
            unoVulnerable[seat] = false;
        }
        return drawn;
    }

    private void reshuffleDiscardIntoDrawPile() {
        if (discardPile.size() <= 1) {
            return;
        }
        UnoCard top = discardPile.remove(discardPile.size() - 1);
        List<UnoCard> recycle = new ArrayList<>(discardPile);
        discardPile.clear();
        discardPile.add(top);
        Collections.shuffle(recycle, shuffleRng);
        drawPile.addAll(recycle);
    }

    private void advanceTurn(int steps) {
        currentSeat = nextSeat(currentSeat, steps);
    }

    private int nextSeat(int from, int steps) {
        int n = players.size();
        int remaining = Math.max(1, steps);
        int seat = from;
        for (int guard = 0; guard < n * Math.max(1, steps) + n; guard++) {
            seat = Math.floorMod(seat + direction, n);
            if (!forfeitedSeat[seat]) {
                remaining--;
                if (remaining == 0) {
                    return seat;
                }
            }
        }
        return seat;
    }

    private void validateSeat(int seat) {
        if (seat < 0 || seat >= players.size()) {
            throw new IndexOutOfBoundsException("Invalid seat: " + seat);
        }
    }
}
