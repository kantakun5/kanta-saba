package dev.fugu.lounge.blackjack;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java 6-deck casino blackjack state machine supporting up to 5 concurrent seats,
 * natural 3:2 blackjack, S17 dealer stand, hit, stand, double down, split (including
 * auto-stand ace split), late surrender, insurance, hole-card anti-cheat protection,
 * overflow-safe minor-unit settlement, and treasury worst-case liability calculation.
 */
public final class BlackjackTableEngine {
    public static final int MAX_SEATS = 5;
    public static final int MAX_HANDS_PER_SEAT = 2;
    public static final int DECK_COUNT = 6;
    public static final int SHOE_SIZE = DECK_COUNT * BlackjackCard.DECK_SIZE;
    public static final int RESHUFFLE_THRESHOLD = 78;
    public static final long DEFAULT_MAX_ROUND_WAGER_MINOR = 50_000L;
    public static final long DEFAULT_PRACTICE_CHIPS = 50_000L;
    public static final long MIN_BET_COINS = 100L;
    public static final long BET_STEP_COINS = 100L;
    public static final Set<Long> ALLOWED_CHIPS = Set.of(100L, 500L, 1_000L, 5_000L, 10_000L);

    public static boolean isValidBetAmount(long amountCoins) {
        return amountCoins >= MIN_BET_COINS && (amountCoins % BET_STEP_COINS) == 0L;
    }

    public enum Phase {
        BETTING,
        DEALING,
        INSURANCE,
        PLAYER_TURN,
        DEALER_TURN,
        RESULT
    }

    public enum Outcome {
        PLAYER_BJ,
        DEALER_BJ,
        PLAYER_WIN,
        DEALER_WIN,
        PUSH,
        PLAYER_BUST,
        DEALER_BUST,
        SURRENDER
    }

    public record ActionResult(boolean ok, String messageJp, String eventKind) {}

    public record HandValue(int total, boolean soft, boolean bust, boolean naturalBlackjack) {}

    /**
     * Single deal step emitted during {@link #startDeal()} for 3D card slide animations.
     * For face-down cards (dealer hole card), {@code visibleCard} is strictly {@code null}
     * to prevent any hole-card information leakage before {@link Phase#DEALER_TURN}.
     */
    public record DealStep(
            int seatIndex,
            int handIndex,
            boolean dealer,
            boolean faceUp,
            BlackjackCard visibleCard) {}

    public record HandSettlement(
            int handIndex,
            List<BlackjackCard> cards,
            int handTotal,
            boolean soft,
            long betMinor,
            boolean doubled,
            boolean fromSplit,
            Outcome outcome,
            long payoutMinor,
            long netMinor) {}

    public record SeatSettlement(
            int seatIndex,
            UUID playerId,
            String playerName,
            boolean practiceMode,
            List<HandSettlement> handSettlements,
            long insuranceBetMinor,
            long insurancePayoutMinor,
            long insuranceNetMinor,
            long totalWagerMinor,
            long totalPayoutMinor,
            long netMinor) {}

    public static final class PlayerHand {
        private final List<BlackjackCard> cards = new ArrayList<>();
        private long betMinor;
        private boolean doubled;
        private final boolean fromSplit;
        private final boolean splitFromAces;
        private boolean stood;
        private boolean surrendered;
        private Outcome outcome;
        private long payoutMinor;

        private PlayerHand(long betMinor, boolean fromSplit, boolean splitFromAces) {
            this.betMinor = betMinor;
            this.fromSplit = fromSplit;
            this.splitFromAces = splitFromAces;
        }

        public List<BlackjackCard> cards() {
            return List.copyOf(cards);
        }

        public long betMinor() {
            return betMinor;
        }

        public boolean isDoubled() {
            return doubled;
        }

        public boolean isFromSplit() {
            return fromSplit;
        }

        public boolean isSplitFromAces() {
            return splitFromAces;
        }

        public boolean isStood() {
            return stood;
        }

        public boolean isSurrendered() {
            return surrendered;
        }

        public Outcome outcome() {
            return outcome;
        }

        public long payoutMinor() {
            return payoutMinor;
        }

        public HandValue evaluate() {
            return evaluateCards(cards, fromSplit);
        }

        public int total() {
            return evaluate().total();
        }

        public boolean isSoft() {
            return evaluate().soft();
        }

        public boolean isBust() {
            return evaluate().bust();
        }

        public boolean isNaturalBlackjack() {
            return evaluate().naturalBlackjack();
        }

        public boolean isFinished() {
            HandValue v = evaluate();
            return stood || surrendered || v.bust() || v.naturalBlackjack();
        }

        public boolean canSplitPair() {
            return !fromSplit
                    && cards.size() == 2
                    && cards.get(0).blackjackValue() == cards.get(1).blackjackValue();
        }
    }

    public static final class SeatState {
        private final int seatIndex;
        private UUID playerId;
        private String playerName;
        private boolean practiceMode;
        private final List<PlayerHand> hands = new ArrayList<>(MAX_HANDS_PER_SEAT);
        private long insuranceBetMinor;
        private Boolean insuranceDecision;
        private boolean readyForDeal;
        private long stagedBetMinor;
        private final Deque<Long> chipStack = new ArrayDeque<>();
        private long lastRoundBetMinor;

        private SeatState(int seatIndex) {
            this.seatIndex = seatIndex;
        }

        public int seatIndex() {
            return seatIndex;
        }

        public boolean isOccupied() {
            return playerId != null;
        }

        public UUID playerId() {
            return playerId;
        }

        public String playerName() {
            return playerName;
        }

        public boolean practiceMode() {
            return practiceMode;
        }

        public List<PlayerHand> hands() {
            return List.copyOf(hands);
        }

        public long insuranceBetMinor() {
            return insuranceBetMinor;
        }

        public Boolean insuranceDecision() {
            return insuranceDecision;
        }

        public boolean readyForDeal() {
            return readyForDeal;
        }

        public long stagedBetMinor() {
            return stagedBetMinor;
        }

        public List<Long> chipStackSnapshot() {
            return List.copyOf(chipStack);
        }

        public long lastRoundBetMinor() {
            return lastRoundBetMinor;
        }

        public long activeHandWagerMinor() {
            long total = 0L;
            for (PlayerHand hand : hands) {
                total = Math.addExact(total, hand.betMinor);
            }
            return total;
        }

        public long totalWagerMinor() {
            if (!hands.isEmpty()) {
                return Math.addExact(activeHandWagerMinor(), insuranceBetMinor);
            }
            return stagedBetMinor;
        }

        private void clearRoundState() {
            hands.clear();
            insuranceBetMinor = 0L;
            insuranceDecision = null;
            readyForDeal = false;
        }

        private void vacate() {
            playerId = null;
            playerName = null;
            practiceMode = false;
            stagedBetMinor = 0L;
            chipStack.clear();
            lastRoundBetMinor = 0L;
            clearRoundState();
        }
    }

    private final Random random;
    private final boolean autoReshuffle;
    private final Deque<BlackjackCard> shoe = new ArrayDeque<>(SHOE_SIZE);
    private final SeatState[] seats = new SeatState[MAX_SEATS];
    private final List<BlackjackCard> dealerCards = new ArrayList<>();
    private final List<DealStep> lastDealSteps = new ArrayList<>();
    private final List<SeatSettlement> lastSettlements = new ArrayList<>();

    private Phase phase = Phase.BETTING;
    private int roundNumber = 0;
    private int reshuffleCount = 0;
    private boolean lastRoundReshuffled = false;
    private boolean dealerHoleCardRevealed = false;
    private int activeSeatIndex = -1;
    private int activeHandIndex = -1;

    public BlackjackTableEngine() {
        this(new Random());
    }

    public BlackjackTableEngine(Random random) {
        this.random = Objects.requireNonNull(random, "random");
        this.autoReshuffle = true;
        initSeats();
        reshuffleShoe(false);
    }

    /**
     * Deterministic testing constructor that injects a fixed ordered deck (drawn from index 0).
     * Auto-reshuffle before deal is disabled by default so short scripted shoes are not overwritten.
     */
    public BlackjackTableEngine(List<BlackjackCard> scriptedShoe) {
        this(scriptedShoe, new Random(0L), false);
    }

    /**
     * Full testing constructor allowing custom initial shoe cards, deterministic RNG,
     * and explicit control over pre-round auto-reshuffle at {@value #RESHUFFLE_THRESHOLD} cards.
     */
    public BlackjackTableEngine(
            List<BlackjackCard> initialShoe, Random random, boolean autoReshuffle) {
        Objects.requireNonNull(initialShoe, "initialShoe");
        this.random = Objects.requireNonNull(random, "random");
        this.autoReshuffle = autoReshuffle;
        initSeats();
        for (BlackjackCard card : initialShoe) {
            this.shoe.addLast(Objects.requireNonNull(card, "card"));
        }
    }

    private void initSeats() {
        for (int i = 0; i < MAX_SEATS; i++) {
            seats[i] = new SeatState(i);
        }
    }

    public Phase phase() {
        return phase;
    }

    public int roundNumber() {
        return roundNumber;
    }

    public int remainingCards() {
        return shoe.size();
    }

    public int reshuffleCount() {
        return reshuffleCount;
    }

    public boolean lastRoundReshuffled() {
        return lastRoundReshuffled;
    }

    public boolean isDealerHoleCardRevealed() {
        return dealerHoleCardRevealed;
    }

    public int activeSeatIndex() {
        return activeSeatIndex;
    }

    public int activeHandIndex() {
        return activeHandIndex;
    }

    public Optional<UUID> activePlayerId() {
        if (phase != Phase.PLAYER_TURN || activeSeatIndex < 0 || activeSeatIndex >= MAX_SEATS) {
            return Optional.empty();
        }
        return Optional.ofNullable(seats[activeSeatIndex].playerId);
    }

    public SeatState seat(int seatIndex) {
        if (seatIndex < 0 || seatIndex >= MAX_SEATS) {
            throw new IllegalArgumentException("seatIndex out of bounds: " + seatIndex);
        }
        return seats[seatIndex];
    }

    public List<SeatState> seats() {
        return List.of(seats);
    }

    public Optional<SeatState> findSeatByPlayer(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        for (SeatState seat : seats) {
            if (playerId.equals(seat.playerId)) {
                return Optional.of(seat);
            }
        }
        return Optional.empty();
    }

    /**
     * Anti-cheat view of dealer cards. Strictly exposes only the face-up card before
     * {@link Phase#DEALER_TURN} or {@link Phase#RESULT}.
     */
    public List<BlackjackCard> visibleDealerCards() {
        if (dealerCards.isEmpty()) {
            return List.of();
        }
        if (phase == Phase.DEALER_TURN || phase == Phase.RESULT || dealerHoleCardRevealed) {
            return List.copyOf(dealerCards);
        }
        return List.of(dealerCards.get(0));
    }

    public HandValue visibleDealerHandValue() {
        return evaluateCards(visibleDealerCards(), false);
    }

    public List<DealStep> lastDealSteps() {
        return List.copyOf(lastDealSteps);
    }

    public List<SeatSettlement> lastSettlements() {
        return List.copyOf(lastSettlements);
    }

    public Optional<SeatSettlement> settlementFor(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        for (SeatSettlement settlement : lastSettlements) {
            if (playerId.equals(settlement.playerId())) {
                return Optional.of(settlement);
            }
        }
        return Optional.empty();
    }

    // ---- Betting & Seat Management ----

    public ActionResult placeBet(
            int seatIndex,
            UUID playerId,
            String playerName,
            long amountMinor,
            boolean practiceMode,
            long maxRoundWagerMinor) {
        if (seatIndex < 0 || seatIndex >= MAX_SEATS) {
            return fail("無効な席番号です", "INVALID_SEAT");
        }
        if (playerId == null) {
            return fail("プレイヤーIDが無効です", "INVALID_PLAYER");
        }
        if (playerName == null || playerName.isBlank()) {
            return fail("プレイヤー名が無効です", "INVALID_NAME");
        }
        if (!isValidBetAmount(amountMinor)) {
            return fail(
                    "ベット額は " + MIN_BET_COINS + " 以上かつ " + BET_STEP_COINS + " 単位で指定してください",
                    "INVALID_BET");
        }
        if (phase != Phase.BETTING && phase != Phase.RESULT) {
            return fail("ラウンド進行中はベットできません", "ROUND_IN_PROGRESS");
        }
        if (phase == Phase.RESULT) {
            resetForNextRound();
        }

        Optional<SeatState> existingSeat = findSeatByPlayer(playerId);
        if (existingSeat.isPresent() && existingSeat.get().seatIndex != seatIndex) {
            return fail("すでに別の席に着席しています", "ALREADY_SEATED_OTHER_SEAT");
        }

        SeatState seat = seats[seatIndex];
        if (seat.isOccupied() && !playerId.equals(seat.playerId)) {
            return fail("その席は他のプレイヤーが使用中です", "SEAT_OCCUPIED");
        }

        if (seat.isOccupied() && seat.practiceMode != practiceMode) {
            if (seat.stagedBetMinor > 0L) {
                return fail("モード切替前に現在のベットをクリアしてください", "MODE_MISMATCH");
            }
            seat.practiceMode = practiceMode;
            seat.lastRoundBetMinor = 0L;
        }

        long newTotal;
        try {
            newTotal = Math.addExact(seat.stagedBetMinor, amountMinor);
        } catch (ArithmeticException ex) {
            return fail("ベット上限を超えています", "MAX_WAGER_EXCEEDED");
        }
        if (maxRoundWagerMinor > 0L && newTotal > maxRoundWagerMinor) {
            return fail("1ラウンドの上限額 (" + maxRoundWagerMinor + ") を超えています", "MAX_WAGER_EXCEEDED");
        }

        seat.playerId = playerId;
        seat.playerName = playerName;
        seat.practiceMode = practiceMode;
        seat.stagedBetMinor = newTotal;
        seat.chipStack.push(amountMinor);
        seat.readyForDeal = false;
        return ok(amountMinor + " をベットしました (計 " + newTotal + ")", "BET_PLACED");
    }

    public ActionResult removeLastChip(UUID playerId) {
        if (phase != Phase.BETTING) {
            return fail("ベット受付中のみ取り消せます", "NOT_BETTING_PHASE");
        }
        Optional<SeatState> seatOpt = findSeatByPlayer(playerId);
        if (seatOpt.isEmpty()) {
            return fail("着席していません", "NOT_SEATED");
        }
        SeatState seat = seatOpt.get();
        if (seat.chipStack.isEmpty() || seat.stagedBetMinor <= 0L) {
            return fail("取り消すチップがありません", "NO_BET_TO_REMOVE");
        }
        long removed = seat.chipStack.pop();
        seat.stagedBetMinor = Math.max(0L, seat.stagedBetMinor - removed);
        seat.readyForDeal = false;
        return ok(removed + " を取り消しました (残 " + seat.stagedBetMinor + ")", "CHIP_REMOVED");
    }

    public ActionResult rebet(UUID playerId, long maxRoundWagerMinor) {
        if (phase != Phase.BETTING && phase != Phase.RESULT) {
            return fail("ベット受付中のみリベットできます", "ROUND_IN_PROGRESS");
        }
        if (phase == Phase.RESULT) {
            resetForNextRound();
        }
        Optional<SeatState> seatOpt = findSeatByPlayer(playerId);
        if (seatOpt.isEmpty()) {
            return fail("着席していません", "NOT_SEATED");
        }
        SeatState seat = seatOpt.get();
        if (seat.lastRoundBetMinor <= 0L) {
            return fail("前回のベット履歴がありません", "NO_LAST_BET");
        }
        if (maxRoundWagerMinor > 0L && seat.lastRoundBetMinor > maxRoundWagerMinor) {
            return fail("1ラウンドの上限額 (" + maxRoundWagerMinor + ") を超えています", "MAX_WAGER_EXCEEDED");
        }
        seat.stagedBetMinor = seat.lastRoundBetMinor;
        seat.chipStack.clear();
        seat.chipStack.push(seat.lastRoundBetMinor);
        seat.readyForDeal = false;
        return ok("前回額 (" + seat.lastRoundBetMinor + ") をリベットしました", "REBET");
    }

    public ActionResult clearBet(UUID playerId) {
        if (phase != Phase.BETTING) {
            return fail("ベット受付中のみクリアできます", "NOT_BETTING_PHASE");
        }
        Optional<SeatState> seatOpt = findSeatByPlayer(playerId);
        if (seatOpt.isEmpty()) {
            return fail("着席していません", "NOT_SEATED");
        }
        SeatState seat = seatOpt.get();
        seat.stagedBetMinor = 0L;
        seat.chipStack.clear();
        seat.readyForDeal = false;
        return ok("ベットをクリアしました", "BET_CLEARED");
    }

    public ActionResult setPracticeMode(UUID playerId, boolean practiceMode) {
        if (phase != Phase.BETTING && phase != Phase.RESULT) {
            return fail("ラウンド進行中はモードを切り替えられません", "ROUND_IN_PROGRESS");
        }
        Optional<SeatState> seatOpt = findSeatByPlayer(playerId);
        if (seatOpt.isEmpty()) {
            return fail("着席していません", "NOT_SEATED");
        }
        SeatState seat = seatOpt.get();
        if (seat.practiceMode == practiceMode) {
            return ok(practiceMode ? "すでに練習モードです" : "すでに本番モードです", "MODE_UNCHANGED");
        }
        seat.practiceMode = practiceMode;
        seat.stagedBetMinor = 0L;
        seat.chipStack.clear();
        seat.lastRoundBetMinor = 0L;
        seat.readyForDeal = false;
        return ok(practiceMode ? "無料練習モードに切り替えました" : "本番コインモードに切り替えました", "MODE_CHANGED");
    }

    public ActionResult setReadyForDeal(UUID playerId, boolean ready) {
        if (phase != Phase.BETTING) {
            return fail("ベット受付中のみ準備完了を切り替えられます", "NOT_BETTING_PHASE");
        }
        Optional<SeatState> seatOpt = findSeatByPlayer(playerId);
        if (seatOpt.isEmpty()) {
            return fail("着席していません", "NOT_SEATED");
        }
        SeatState seat = seatOpt.get();
        if (ready && seat.stagedBetMinor <= 0L) {
            return fail("ベットしてからディール準備してください", "NO_BET");
        }
        seat.readyForDeal = ready;
        return ok(ready ? "ディール準備完了" : "ディール準備を解除しました", ready ? "READY" : "UNREADY");
    }

    public boolean allSeatedBettorsReady() {
        if (phase != Phase.BETTING) {
            return false;
        }
        boolean anyBet = false;
        for (SeatState seat : seats) {
            if (!seat.isOccupied()) {
                continue;
            }
            if (seat.stagedBetMinor > 0L) {
                anyBet = true;
                if (!seat.readyForDeal) {
                    return false;
                }
            }
        }
        return anyBet;
    }

    public ActionResult leaveSeat(UUID playerId) {
        if (phase != Phase.BETTING && phase != Phase.RESULT) {
            return fail("ラウンド進行中は退席できません", "ROUND_IN_PROGRESS");
        }
        Optional<SeatState> seatOpt = findSeatByPlayer(playerId);
        if (seatOpt.isEmpty()) {
            return fail("着席していません", "NOT_SEATED");
        }
        SeatState seat = seatOpt.get();
        String name = seat.playerName;
        seat.vacate();
        return ok(name + " が退席しました", "UNSEATED");
    }

    public void resetForNextRound() {
        if (phase != Phase.RESULT && phase != Phase.BETTING) {
            throw new IllegalStateException("Cannot reset round during phase " + phase);
        }
        for (SeatState seat : seats) {
            seat.clearRoundState();
        }
        dealerCards.clear();
        lastDealSteps.clear();
        lastSettlements.clear();
        dealerHoleCardRevealed = false;
        activeSeatIndex = -1;
        activeHandIndex = -1;
        phase = Phase.BETTING;
    }

    // ---- Deal & Round Progression ----

    public ActionResult startDeal() {
        if (phase != Phase.BETTING && phase != Phase.RESULT) {
            return fail("すでにラウンドが進行中です", "ROUND_IN_PROGRESS");
        }
        if (phase == Phase.RESULT) {
            resetForNextRound();
        }

        List<SeatState> participants = new ArrayList<>();
        for (SeatState seat : seats) {
            if (seat.isOccupied() && seat.stagedBetMinor > 0L) {
                participants.add(seat);
            }
        }
        if (participants.isEmpty()) {
            return fail("ベットしている席がありません", "NO_BETS");
        }

        if (autoReshuffle && shoe.size() <= RESHUFFLE_THRESHOLD) {
            reshuffleShoe(true);
            lastRoundReshuffled = true;
        } else {
            lastRoundReshuffled = false;
        }

        roundNumber++;
        phase = Phase.DEALING;
        dealerCards.clear();
        lastDealSteps.clear();
        lastSettlements.clear();
        dealerHoleCardRevealed = false;
        activeSeatIndex = -1;
        activeHandIndex = -1;

        for (SeatState seat : seats) {
            seat.clearRoundState();
        }
        for (SeatState seat : participants) {
            long bet = seat.stagedBetMinor;
            seat.lastRoundBetMinor = bet;
            seat.stagedBetMinor = 0L;
            seat.chipStack.clear();
            seat.hands.add(new PlayerHand(bet, false, false));
        }

        // Standard casino dealing order:
        // 1) First card face-up to each participating seat (seat 0..4)
        for (SeatState seat : participants) {
            BlackjackCard card = drawCard();
            seat.hands.get(0).cards.add(card);
            lastDealSteps.add(new DealStep(seat.seatIndex, 0, false, true, card));
        }
        // 2) First card face-up to dealer (upcard)
        BlackjackCard dealerUpCard = drawCard();
        dealerCards.add(dealerUpCard);
        lastDealSteps.add(new DealStep(-1, 0, true, true, dealerUpCard));

        // 3) Second card face-up to each participating seat (seat 0..4)
        for (SeatState seat : participants) {
            BlackjackCard card = drawCard();
            seat.hands.get(0).cards.add(card);
            lastDealSteps.add(new DealStep(seat.seatIndex, 0, false, true, card));
        }
        // 4) Second card face-down to dealer (hole card; never exposed in DealStep)
        BlackjackCard dealerHoleCard = drawCard();
        dealerCards.add(dealerHoleCard);
        lastDealSteps.add(new DealStep(-1, 0, true, false, null));

        // Branch on dealer upcard
        if (dealerUpCard.isAce()) {
            phase = Phase.INSURANCE;
            return ok("ディーラーのアップカードがAです。保険を選択してください", "INSURANCE_OPEN");
        }

        if (dealerUpCard.isTenValue() && evaluateDealerFullHand().naturalBlackjack()) {
            phase = Phase.DEALER_TURN;
            dealerHoleCardRevealed = true;
            settleRound();
            return ok("ディーラーがブラックジャックです", "DEALER_NATURAL_BJ");
        }

        advanceToNextPlayableHandOrDealer();
        return ok("ディールを開始しました", "DEALT");
    }

    public ActionResult decideInsurance(
            UUID playerId, boolean takeInsurance, long maxRoundWagerMinor) {
        if (phase != Phase.INSURANCE) {
            return fail("現在は保険選択フェーズではありません", "NOT_INSURANCE_PHASE");
        }
        Optional<SeatState> seatOpt = findSeatByPlayer(playerId);
        if (seatOpt.isEmpty() || seatOpt.get().hands.isEmpty()) {
            return fail("このラウンドに参加していません", "NOT_IN_ROUND");
        }
        SeatState seat = seatOpt.get();
        if (seat.insuranceDecision != null) {
            return fail("すでに保険の選択を完了しています", "INSURANCE_ALREADY_DECIDED");
        }

        if (takeInsurance) {
            long baseBet = seat.hands.get(0).betMinor;
            long insuranceCost = baseBet / 2L;
            if (insuranceCost <= 0L) {
                return fail("保険ベット額を計算できません", "INVALID_INSURANCE_AMOUNT");
            }
            long newTotal;
            try {
                newTotal = Math.addExact(seat.totalWagerMinor(), insuranceCost);
            } catch (ArithmeticException ex) {
                return fail("ベット上限を超えています", "MAX_WAGER_EXCEEDED");
            }
            if (maxRoundWagerMinor > 0L && newTotal > maxRoundWagerMinor) {
                return fail("1ラウンドの上限額 (" + maxRoundWagerMinor + ") を超えています", "MAX_WAGER_EXCEEDED");
            }
            seat.insuranceBetMinor = insuranceCost;
        }
        seat.insuranceDecision = takeInsurance;

        if (allParticipantsDecidedInsurance()) {
            if (evaluateDealerFullHand().naturalBlackjack()) {
                phase = Phase.DEALER_TURN;
                dealerHoleCardRevealed = true;
                settleRound();
                return ok(
                        takeInsurance
                                ? "保険に加入しました。ディーラーがブラックジャックのため精算します"
                                : "保険を見送りました。ディーラーがブラックジャックのため精算します",
                        "INSURANCE_RESOLVED_DEALER_BJ");
            }
            advanceToNextPlayableHandOrDealer();
            return ok(
                    takeInsurance
                            ? "保険に加入しました。ディーラーはBJではありません"
                            : "保険を見送りました。プレイヤーターンを開始します",
                    "INSURANCE_RESOLVED_CONTINUE");
        }

        return ok(
                takeInsurance ? "保険 (" + seat.insuranceBetMinor + ") に加入しました" : "保険を見送りました",
                takeInsurance ? "INSURANCE_TAKEN" : "INSURANCE_DECLINED");
    }

    // ---- Player Turn Actions ----

    public ActionResult hit(UUID playerId) {
        ActionResult guard = validateActivePlayerTurn(playerId);
        if (guard != null) {
            return guard;
        }
        PlayerHand hand = currentActiveHand();
        BlackjackCard drawn = drawCard();
        hand.cards.add(drawn);
        HandValue value = hand.evaluate();
        if (value.bust()) {
            advanceToNextPlayableHandOrDealer();
            return ok("ヒット (" + drawn.label() + ") でバースト (" + value.total() + ")", "HIT_BUST");
        }
        if (value.total() == 21) {
            hand.stood = true;
            advanceToNextPlayableHandOrDealer();
            return ok("ヒット (" + drawn.label() + ") で 21 に到達し自動スタンドしました", "HIT_21");
        }
        return ok("ヒット (" + drawn.label() + ") 合計 " + value.total(), "HIT");
    }

    public ActionResult stand(UUID playerId) {
        ActionResult guard = validateActivePlayerTurn(playerId);
        if (guard != null) {
            return guard;
        }
        PlayerHand hand = currentActiveHand();
        hand.stood = true;
        int total = hand.total();
        advanceToNextPlayableHandOrDealer();
        return ok("スタンドしました (合計 " + total + ")", "STAND");
    }

    public ActionResult doubleDown(UUID playerId, long maxRoundWagerMinor) {
        ActionResult guard = validateActivePlayerTurn(playerId);
        if (guard != null) {
            return guard;
        }
        SeatState seat = seats[activeSeatIndex];
        PlayerHand hand = currentActiveHand();
        if (hand.cards.size() != 2) {
            return fail("ダブルダウンは初期2枚のときのみ可能です", "DOUBLE_ONLY_ON_TWO_CARDS");
        }
        long addBet = hand.betMinor;
        long newSeatTotal;
        try {
            newSeatTotal = Math.addExact(seat.totalWagerMinor(), addBet);
        } catch (ArithmeticException ex) {
            return fail("ベット上限を超えています", "MAX_WAGER_EXCEEDED");
        }
        if (maxRoundWagerMinor > 0L && newSeatTotal > maxRoundWagerMinor) {
            return fail("1ラウンドの上限額 (" + maxRoundWagerMinor + ") を超えています", "MAX_WAGER_EXCEEDED");
        }

        hand.betMinor = Math.addExact(hand.betMinor, addBet);
        hand.doubled = true;
        BlackjackCard drawn = drawCard();
        hand.cards.add(drawn);
        hand.stood = true;

        HandValue value = hand.evaluate();
        advanceToNextPlayableHandOrDealer();
        if (value.bust()) {
            return ok("ダブルダウン (" + drawn.label() + ") でバースト (" + value.total() + ")", "DOUBLE_BUST");
        }
        return ok("ダブルダウン (" + drawn.label() + ") 合計 " + value.total(), "DOUBLE_DOWN");
    }

    public ActionResult split(UUID playerId, long maxRoundWagerMinor) {
        ActionResult guard = validateActivePlayerTurn(playerId);
        if (guard != null) {
            return guard;
        }
        SeatState seat = seats[activeSeatIndex];
        PlayerHand hand = currentActiveHand();
        if (seat.hands.size() >= MAX_HANDS_PER_SEAT || hand.fromSplit) {
            return fail("スプリットは1回まで可能です", "ALREADY_SPLIT");
        }
        if (hand.cards.size() != 2) {
            return fail("スプリットは初期2枚のときのみ可能です", "SPLIT_ONLY_ON_TWO_CARDS");
        }
        BlackjackCard first = hand.cards.get(0);
        BlackjackCard second = hand.cards.get(1);
        if (first.blackjackValue() != second.blackjackValue()) {
            return fail("同値の2枚のみスプリットできます", "NOT_A_PAIR");
        }

        long addBet = hand.betMinor;
        long newSeatTotal;
        try {
            newSeatTotal = Math.addExact(seat.totalWagerMinor(), addBet);
        } catch (ArithmeticException ex) {
            return fail("ベット上限を超えています", "MAX_WAGER_EXCEEDED");
        }
        if (maxRoundWagerMinor > 0L && newSeatTotal > maxRoundWagerMinor) {
            return fail("1ラウンドの上限額 (" + maxRoundWagerMinor + ") を超えています", "MAX_WAGER_EXCEEDED");
        }

        boolean aceSplit = first.isAce() && second.isAce();
        PlayerHand splitHand0 = new PlayerHand(addBet, true, aceSplit);
        splitHand0.cards.add(first);
        splitHand0.cards.add(drawCard());

        PlayerHand splitHand1 = new PlayerHand(addBet, true, aceSplit);
        splitHand1.cards.add(second);
        splitHand1.cards.add(drawCard());

        if (aceSplit) {
            splitHand0.stood = true;
            splitHand1.stood = true;
        } else {
            if (splitHand0.total() == 21) {
                splitHand0.stood = true;
            }
            if (splitHand1.total() == 21) {
                splitHand1.stood = true;
            }
        }

        seat.hands.clear();
        seat.hands.add(splitHand0);
        seat.hands.add(splitHand1);

        advanceToNextPlayableHandOrDealer();
        return ok(
                aceSplit ? "Aをスプリットしました（各1枚配布で自動スタンド）" : "手札を2つにスプリットしました",
                aceSplit ? "SPLIT_ACES" : "SPLIT");
    }

    public ActionResult surrender(UUID playerId) {
        ActionResult guard = validateActivePlayerTurn(playerId);
        if (guard != null) {
            return guard;
        }
        SeatState seat = seats[activeSeatIndex];
        PlayerHand hand = currentActiveHand();
        if (seat.hands.size() > 1 || hand.fromSplit) {
            return fail("スプリット後はサレンダーできません", "SURRENDER_AFTER_SPLIT_FORBIDDEN");
        }
        if (hand.cards.size() != 2) {
            return fail("サレンダーは初期2枚のときのみ可能です", "SURRENDER_ONLY_ON_TWO_CARDS");
        }

        hand.surrendered = true;
        hand.stood = true;
        advanceToNextPlayableHandOrDealer();
        return ok("サレンダーしました（賭け金の半額を返還）", "SURRENDER");
    }

    // ---- Treasury Solvency Helpers ----

    /**
     * Computes the worst-case net payout (profit above original stake) for an initial wager:
     * natural blackjack pays 3:2 net ({@code wagerMinor * 3 / 2}), computed without intermediate
     * {@code wagerMinor * 3} overflow.
     */
    public static long worstCaseNetPayoutMinor(long wagerMinor) {
        if (wagerMinor <= 0L) {
            return 0L;
        }
        return Math.addExact(wagerMinor, wagerMinor / 2L);
    }

    /**
     * Computes the conservative upper bound on net payout combining an initial base wager
     * (up to 3:2 net), additional double/split wagers (up to 1:1 net), and insurance wagers
     * (up to 2:1 net).
     */
    public static long worstCaseNetPayoutMinor(
            long baseWagerMinor, long extraDoubleOrSplitWagerMinor, long insuranceWagerMinor) {
        long total = worstCaseNetPayoutMinor(baseWagerMinor);
        if (extraDoubleOrSplitWagerMinor > 0L) {
            total = Math.addExact(total, extraDoubleOrSplitWagerMinor);
        }
        if (insuranceWagerMinor > 0L) {
            total = Math.addExact(total, Math.multiplyExact(insuranceWagerMinor, 2L));
        }
        return total;
    }

    /**
     * Computes the current worst-case net treasury liability across all real-coin seats on the table.
     */
    public long computeWorstCaseRealNetPayoutMinor() {
        long totalLiability = 0L;
        for (SeatState seat : seats) {
            if (!seat.isOccupied() || seat.practiceMode) {
                continue;
            }
            long seatLiability;
            if (seat.hands.isEmpty()) {
                seatLiability = worstCaseNetPayoutMinor(seat.stagedBetMinor);
            } else {
                long dealerBjCase = Math.multiplyExact(seat.insuranceBetMinor, 2L);
                long normalCase = 0L;
                for (PlayerHand hand : seat.hands) {
                    if (hand.surrendered || hand.isBust()) {
                        continue;
                    }
                    long handMaxNet =
                            (!hand.fromSplit && hand.cards.size() == 2 && hand.isNaturalBlackjack())
                                    ? worstCaseNetPayoutMinor(hand.betMinor)
                                    : hand.betMinor;
                    normalCase = Math.addExact(normalCase, handMaxNet);
                }
                seatLiability = Math.max(dealerBjCase, normalCase);
            }
            totalLiability = Math.addExact(totalLiability, seatLiability);
        }
        return totalLiability;
    }

    // ---- Card Evaluation ----

    public static HandValue evaluateCards(List<BlackjackCard> cards, boolean fromSplit) {
        if (cards == null || cards.isEmpty()) {
            return new HandValue(0, false, false, false);
        }
        int total = 0;
        int acesAsEleven = 0;
        for (BlackjackCard card : cards) {
            total += card.blackjackValue();
            if (card.isAce()) {
                acesAsEleven++;
            }
        }
        while (total > 21 && acesAsEleven > 0) {
            total -= 10;
            acesAsEleven--;
        }
        boolean soft = acesAsEleven > 0 && total <= 21;
        boolean bust = total > 21;
        boolean naturalBj = !fromSplit && cards.size() == 2 && total == 21;
        return new HandValue(total, soft, bust, naturalBj);
    }

    // ---- Internal Progression & Settlement ----

    private HandValue evaluateDealerFullHand() {
        return evaluateCards(dealerCards, false);
    }

    private boolean allParticipantsDecidedInsurance() {
        for (SeatState seat : seats) {
            if (!seat.hands.isEmpty() && seat.insuranceDecision == null) {
                return false;
            }
        }
        return true;
    }

    private ActionResult validateActivePlayerTurn(UUID playerId) {
        if (phase != Phase.PLAYER_TURN) {
            return fail("現在はプレイヤーターンではありません", "NOT_PLAYER_TURN");
        }
        if (playerId == null || activeSeatIndex < 0 || activeSeatIndex >= MAX_SEATS) {
            return fail("現在の手番プレイヤーではありません", "NOT_YOUR_TURN");
        }
        SeatState seat = seats[activeSeatIndex];
        if (!playerId.equals(seat.playerId)) {
            return fail("現在は " + seat.playerName + " の手番です", "NOT_YOUR_TURN");
        }
        if (activeHandIndex < 0 || activeHandIndex >= seat.hands.size()) {
            return fail("有効なハンドがありません", "INVALID_HAND");
        }
        return null;
    }

    private PlayerHand currentActiveHand() {
        return seats[activeSeatIndex].hands.get(activeHandIndex);
    }

    private void advanceToNextPlayableHandOrDealer() {
        for (int s = 0; s < MAX_SEATS; s++) {
            SeatState seat = seats[s];
            for (int h = 0; h < seat.hands.size(); h++) {
                if (!seat.hands.get(h).isFinished()) {
                    activeSeatIndex = s;
                    activeHandIndex = h;
                    phase = Phase.PLAYER_TURN;
                    return;
                }
            }
        }
        activeSeatIndex = -1;
        activeHandIndex = -1;
        runDealerTurnAndSettle();
    }

    private void runDealerTurnAndSettle() {
        phase = Phase.DEALER_TURN;
        dealerHoleCardRevealed = true;

        if (needsDealerDraw()) {
            // S17: Dealer hits on <= 16 and stands on all 17+ (including soft 17).
            while (evaluateDealerFullHand().total() < 17) {
                dealerCards.add(drawCard());
            }
        }
        settleRound();
    }

    private boolean needsDealerDraw() {
        if (evaluateDealerFullHand().naturalBlackjack()) {
            return false;
        }
        for (SeatState seat : seats) {
            for (PlayerHand hand : seat.hands) {
                if (!hand.isSurrendered() && !hand.isBust() && !hand.isNaturalBlackjack()) {
                    return true;
                }
            }
        }
        return false;
    }

    private void settleRound() {
        HandValue dealerVal = evaluateDealerFullHand();
        boolean dealerBj = dealerVal.naturalBlackjack();
        boolean dealerBust = dealerVal.bust();
        int dealerTotal = dealerVal.total();

        List<SeatSettlement> settlements = new ArrayList<>();
        for (SeatState seat : seats) {
            if (seat.hands.isEmpty()) {
                continue;
            }
            List<HandSettlement> handSettlements = new ArrayList<>(seat.hands.size());
            long totalWager = 0L;
            long totalPayout = 0L;

            for (int h = 0; h < seat.hands.size(); h++) {
                PlayerHand hand = seat.hands.get(h);
                HandValue hv = hand.evaluate();
                Outcome outcome = determineHandOutcome(hand, hv, dealerBj, dealerBust, dealerTotal);
                long payout = computeHandPayoutMinor(hand.betMinor, outcome);
                long net = payout - hand.betMinor;

                hand.outcome = outcome;
                hand.payoutMinor = payout;

                totalWager = Math.addExact(totalWager, hand.betMinor);
                totalPayout = Math.addExact(totalPayout, payout);

                handSettlements.add(new HandSettlement(
                        h,
                        List.copyOf(hand.cards),
                        hv.total(),
                        hv.soft(),
                        hand.betMinor,
                        hand.doubled,
                        hand.fromSplit,
                        outcome,
                        payout,
                        net));
            }

            long insBet = seat.insuranceBetMinor;
            long insPayout = (insBet > 0L && dealerBj) ? Math.multiplyExact(insBet, 3L) : 0L;
            long insNet = insPayout - insBet;

            totalWager = Math.addExact(totalWager, insBet);
            totalPayout = Math.addExact(totalPayout, insPayout);
            long seatNet = totalPayout - totalWager;

            settlements.add(new SeatSettlement(
                    seat.seatIndex,
                    seat.playerId,
                    seat.playerName,
                    seat.practiceMode,
                    List.copyOf(handSettlements),
                    insBet,
                    insPayout,
                    insNet,
                    totalWager,
                    totalPayout,
                    seatNet));
        }

        lastSettlements.clear();
        lastSettlements.addAll(settlements);
        phase = Phase.RESULT;
    }

    private static Outcome determineHandOutcome(
            PlayerHand hand,
            HandValue hv,
            boolean dealerBj,
            boolean dealerBust,
            int dealerTotal) {
        if (hand.surrendered) {
            return Outcome.SURRENDER;
        }
        if (hv.bust()) {
            return Outcome.PLAYER_BUST;
        }
        if (hv.naturalBlackjack()) {
            return dealerBj ? Outcome.PUSH : Outcome.PLAYER_BJ;
        }
        if (dealerBj) {
            return Outcome.DEALER_BJ;
        }
        if (dealerBust) {
            return Outcome.DEALER_BUST;
        }
        if (hv.total() > dealerTotal) {
            return Outcome.PLAYER_WIN;
        }
        if (hv.total() < dealerTotal) {
            return Outcome.DEALER_WIN;
        }
        return Outcome.PUSH;
    }

    private static long computeHandPayoutMinor(long betMinor, Outcome outcome) {
        return switch (outcome) {
            case PLAYER_BJ -> Math.addExact(betMinor, worstCaseNetPayoutMinor(betMinor));
            case PLAYER_WIN, DEALER_BUST -> Math.multiplyExact(betMinor, 2L);
            case PUSH -> betMinor;
            case SURRENDER -> betMinor / 2L;
            case DEALER_BJ, DEALER_WIN, PLAYER_BUST -> 0L;
        };
    }

    private BlackjackCard drawCard() {
        if (shoe.isEmpty()) {
            reshuffleShoe(true);
        }
        return shoe.removeFirst();
    }

    private void reshuffleShoe(boolean incrementCounter) {
        List<BlackjackCard> cards = new ArrayList<>(BlackjackCard.multiDeckShoe(DECK_COUNT));
        Collections.shuffle(cards, random);
        shoe.clear();
        shoe.addAll(cards);
        if (incrementCounter) {
            reshuffleCount++;
        }
    }

    private static ActionResult ok(String messageJp, String eventKind) {
        return new ActionResult(true, messageJp, eventKind);
    }

    private static ActionResult fail(String messageJp, String eventKind) {
        return new ActionResult(false, messageJp, eventKind);
    }
}
