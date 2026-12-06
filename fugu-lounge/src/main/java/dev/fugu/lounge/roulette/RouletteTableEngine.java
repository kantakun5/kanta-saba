package dev.fugu.lounge.roulette;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java European roulette table state machine supporting up to 6 concurrent seats,
 * isolated practice/real-coin modes, undo/clear/rebet/double controls, treasury liability
 * bounding, and deterministic spin history statistics.
 */
public final class RouletteTableEngine {
    public static final int MAX_SEATS = 6;
    public static final int MAX_HISTORY = 20;
    public static final long DEFAULT_MAX_SPIN_COINS = 50_000L;
    public static final long DEFAULT_PRACTICE_CHIPS = 50_000L;
    public static final Set<Long> ALLOWED_CHIPS = Set.of(100L, 500L, 1_000L, 5_000L, 10_000L);

    private static final int MIN_HOT_COLD_SPINS = 5;

    public enum Phase {
        BETTING,
        SPINNING,
        RESULT
    }

    public record ActionResult(boolean ok, String messageJp, String eventKind) {}

    public record SpinPlayerSettlement(
            UUID playerId,
            String playerName,
            boolean practiceMode,
            long totalStakeCoins,
            long totalPayoutCoins,
            long netCoins,
            List<String> winningSpotIds) {}

    public record SpinOutcome(
            int roundNumber,
            int winningNumber,
            long spinSeed,
            List<SpinPlayerSettlement> settlements) {}

    public record BetDelta(String spotId, long deltaCoins) {}

    private record SpinParticipant(
            UUID playerId,
            String playerName,
            boolean practiceMode,
            Map<String, Long> bets,
            long totalStakeCoins) {}

    public static final class PlayerSeat {
        private final UUID playerId;
        private String name;
        private boolean practiceMode;
        private long practiceChips;
        private boolean ready;
        private boolean pendingLeave;
        private final Map<String, Long> stagedBets = new LinkedHashMap<>();
        private final Deque<BetDelta> undoStack = new ArrayDeque<>();
        private final Map<String, Long> lastSpinBets = new LinkedHashMap<>();
        private long lastPayoutCoins;
        private long lastNetCoins;

        private PlayerSeat(UUID playerId, String name, boolean practiceMode, long practiceChips) {
            this.playerId = playerId;
            this.name = name;
            this.practiceMode = practiceMode;
            this.practiceChips = practiceChips;
        }

        public UUID playerId() {
            return playerId;
        }

        public String name() {
            return name;
        }

        public boolean practiceMode() {
            return practiceMode;
        }

        public long practiceChips() {
            return practiceChips;
        }

        public boolean ready() {
            return ready;
        }

        public boolean pendingLeave() {
            return pendingLeave;
        }

        public Map<String, Long> stagedBets() {
            return Collections.unmodifiableMap(new LinkedHashMap<>(stagedBets));
        }

        public List<BetDelta> undoStackSnapshot() {
            return List.copyOf(undoStack);
        }

        public Map<String, Long> lastSpinBets() {
            return Collections.unmodifiableMap(new LinkedHashMap<>(lastSpinBets));
        }

        public long lastPayoutCoins() {
            return lastPayoutCoins;
        }

        public long lastNetCoins() {
            return lastNetCoins;
        }

        public long totalStagedCoins() {
            long total = 0L;
            for (long amount : stagedBets.values()) {
                total = Math.addExact(total, amount);
            }
            return total;
        }
    }

    private long maxSpinCoins;
    private long defaultPracticeChips;
    private final Map<UUID, PlayerSeat> seats = new LinkedHashMap<>();
    private final Deque<Integer> history = new ArrayDeque<>(MAX_HISTORY);
    private final int[] pocketFrequencies = new int[RouletteWheel.POCKET_COUNT];

    private Phase phase = Phase.BETTING;
    private int roundNumber = 0;
    private int activeWinningNumber = -1;
    private long activeSpinSeed = 0L;
    private final Map<UUID, SpinParticipant> activeSpinParticipants = new LinkedHashMap<>();

    public RouletteTableEngine() {
        this(DEFAULT_MAX_SPIN_COINS, DEFAULT_PRACTICE_CHIPS);
    }

    public RouletteTableEngine(long maxSpinCoins, long defaultPracticeChips) {
        if (maxSpinCoins <= 0L) {
            throw new IllegalArgumentException("maxSpinCoins must be positive: " + maxSpinCoins);
        }
        if (defaultPracticeChips <= 0L) {
            throw new IllegalArgumentException("defaultPracticeChips must be positive: " + defaultPracticeChips);
        }
        this.maxSpinCoins = maxSpinCoins;
        this.defaultPracticeChips = defaultPracticeChips;
    }

    public Phase phase() {
        return phase;
    }

    public int roundNumber() {
        return roundNumber;
    }

    public long maxSpinCoins() {
        return maxSpinCoins;
    }

    public long defaultPracticeChips() {
        return defaultPracticeChips;
    }

    public void updateLimits(long maxSpinCoins, long defaultPracticeChips) {
        if (maxSpinCoins <= 0L) {
            throw new IllegalArgumentException("maxSpinCoins must be positive: " + maxSpinCoins);
        }
        if (defaultPracticeChips <= 0L) {
            throw new IllegalArgumentException("defaultPracticeChips must be positive: " + defaultPracticeChips);
        }
        this.maxSpinCoins = maxSpinCoins;
        this.defaultPracticeChips = defaultPracticeChips;
    }

    public int seatCount() {
        return seats.size();
    }

    public boolean isSeated(UUID id) {
        return id != null && seats.containsKey(id);
    }

    public Optional<PlayerSeat> seat(UUID id) {
        return Optional.ofNullable(seats.get(id));
    }

    public List<PlayerSeat> seats() {
        return List.copyOf(seats.values());
    }

    public int activeWinningNumber() {
        return activeWinningNumber;
    }

    public long activeSpinSeed() {
        return activeSpinSeed;
    }

    public List<Integer> history() {
        return List.copyOf(history);
    }

    public int pocketFrequency(int pocket) {
        if (!RouletteWheel.isValidPocket(pocket)) {
            throw new IllegalArgumentException("Invalid pocket: " + pocket);
        }
        return pocketFrequencies[pocket];
    }

    /**
     * Returns true if the player has an active bet locked in the currently spinning round.
     * Real-coin locked players cannot leave until {@link #finishSpin()} settles their escrow.
     */
    public boolean isPlayerLockedInSpin(UUID id) {
        return phase == Phase.SPINNING && id != null && activeSpinParticipants.containsKey(id);
    }

    public ActionResult seatPlayer(UUID id, String name, boolean practiceMode, long initialPracticeChips) {
        if (id == null) {
            return fail("プレイヤーIDが無効です", "INVALID_PLAYER");
        }
        if (name == null || name.isBlank()) {
            return fail("プレイヤー名が無効です", "INVALID_NAME");
        }
        if (initialPracticeChips < 0L) {
            return fail("練習チップ残高が不正です", "INVALID_CHIPS");
        }

        PlayerSeat existing = seats.get(id);
        if (existing != null) {
            existing.name = name;
            existing.pendingLeave = false;
            return ok(name + " の席情報を更新しました", "SEAT_UPDATED");
        }
        if (seats.size() >= MAX_SEATS) {
            return fail("テーブルは満席です (最大" + MAX_SEATS + "名)", "TABLE_FULL");
        }

        seats.put(id, new PlayerSeat(id, name, practiceMode, initialPracticeChips));
        return ok(name + " が着席しました", "SEATED");
    }

    /**
     * Unseats a player in BETTING/RESULT immediately. During SPINNING: non-betting spectators are
     * removed immediately, practice bettors are marked for deferred unseat upon settlement, and
     * real-coin bettors are refused until settlement completes.
     */
    public ActionResult unseatPlayer(UUID id) {
        if (id == null) {
            return fail("プレイヤーIDが無効です", "INVALID_PLAYER");
        }
        PlayerSeat seat = seats.get(id);
        if (seat == null) {
            return fail("着席していません", "NOT_SEATED");
        }

        if (phase == Phase.SPINNING) {
            SpinParticipant participant = activeSpinParticipants.get(id);
            if (participant != null) {
                if (!participant.practiceMode()) {
                    return fail("スピン確定中のためリアルコイン賭け中は退席できません", "LOCKED_IN_SPIN");
                }
                seat.pendingLeave = true;
                return ok("スピン結果確定後に退席します", "UNSEAT_DEFERRED");
            }
        }

        seats.remove(id);
        return ok(seat.name + " が退席しました", "UNSEATED");
    }

    /**
     * Marks a seated player as pending leave so they are removed automatically
     * once the active spin finishes or aborts (including locked real-coin bettors who quit).
     */
    public boolean markPendingLeave(UUID id) {
        if (id == null) {
            return false;
        }
        PlayerSeat seat = seats.get(id);
        if (seat == null) {
            return false;
        }
        seat.pendingLeave = true;
        return true;
    }

    public ActionResult setMode(UUID id, boolean practiceMode) {
        PlayerSeat seat = seats.get(id);
        if (seat == null) {
            return fail("着席していません", "NOT_SEATED");
        }
        if (phase == Phase.SPINNING) {
            return fail("スピン中はモードを切り替えられません", "SPIN_IN_PROGRESS");
        }
        if (seat.practiceMode == practiceMode) {
            return ok(practiceMode ? "すでに練習モードです" : "すでにリアルコインモードです", "MODE_UNCHANGED");
        }

        seat.practiceMode = practiceMode;
        seat.stagedBets.clear();
        seat.undoStack.clear();
        seat.lastSpinBets.clear();
        seat.ready = false;
        return ok(practiceMode ? "練習モードに切り替えました" : "リアルコインモードに切り替えました", "MODE_CHANGED");
    }

    public ActionResult resetPracticeChips(UUID id) {
        PlayerSeat seat = seats.get(id);
        if (seat == null) {
            return fail("着席していません", "NOT_SEATED");
        }
        if (phase == Phase.SPINNING) {
            return fail("スピン中はリセットできません", "SPIN_IN_PROGRESS");
        }
        if (!seat.practiceMode) {
            return fail("練習モードでのみチップをリセットできます", "NOT_PRACTICE_MODE");
        }
        seat.stagedBets.clear();
        seat.undoStack.clear();
        seat.ready = false;
        seat.practiceChips = defaultPracticeChips;
        return ok("練習チップを " + defaultPracticeChips + " にリセットしました", "PRACTICE_RESET");
    }

    public ActionResult placeBet(
            UUID id,
            String spotId,
            long chipCoins,
            long realBalanceCoins,
            long dailyRemainingCoins) {
        PlayerSeat seat = seats.get(id);
        if (seat == null) {
            return fail("着席していません", "NOT_SEATED");
        }
        if (phase == Phase.SPINNING) {
            return fail("スピン中はベットできません", "SPIN_IN_PROGRESS");
        }
        Optional<RouletteBetSpot> spotOpt = RouletteBetSpot.findById(spotId);
        if (spotOpt.isEmpty()) {
            return fail("無効なベットスポットです", "INVALID_SPOT");
        }
        if (!ALLOWED_CHIPS.contains(chipCoins)) {
            return fail("無効なチップ額です", "INVALID_CHIP");
        }

        long currentTotal = seat.totalStagedCoins();
        if (currentTotal > maxSpinCoins - chipCoins) {
            return fail("1スピンの上限額 (" + maxSpinCoins + "C) を超えています", "MAX_SPIN_EXCEEDED");
        }
        long newTotal = currentTotal + chipCoins;
        ActionResult affordability = checkBudgetAndBalance(seat, newTotal, realBalanceCoins, dailyRemainingCoins);
        if (affordability != null) {
            return affordability;
        }

        if (phase == Phase.RESULT) {
            phase = Phase.BETTING;
        }

        String canonicalId = spotOpt.get().id();
        seat.stagedBets.merge(canonicalId, chipCoins, Math::addExact);
        seat.undoStack.push(new BetDelta(canonicalId, chipCoins));
        seat.ready = false;
        return ok(spotOpt.get().labelJp() + " に " + chipCoins + "C ベットしました", "BET_PLACED");
    }

    public ActionResult removeBet(UUID id, String spotId, long chipCoins) {
        PlayerSeat seat = seats.get(id);
        if (seat == null) {
            return fail("着席していません", "NOT_SEATED");
        }
        if (phase == Phase.SPINNING) {
            return fail("スピン中はベットを変更できません", "SPIN_IN_PROGRESS");
        }
        Optional<RouletteBetSpot> spotOpt = RouletteBetSpot.findById(spotId);
        if (spotOpt.isEmpty()) {
            return fail("無効なベットスポットです", "INVALID_SPOT");
        }
        if (chipCoins > 0L && !ALLOWED_CHIPS.contains(chipCoins)) {
            return fail("無効なチップ額です", "INVALID_CHIP");
        }

        String canonicalId = spotOpt.get().id();
        Long existing = seat.stagedBets.get(canonicalId);
        if (existing == null || existing <= 0L) {
            return fail("そのスポットにベットはありません", "NO_BET_ON_SPOT");
        }

        long removed = (chipCoins <= 0L || chipCoins >= existing) ? existing : chipCoins;
        long remaining = existing - removed;
        if (remaining <= 0L) {
            seat.stagedBets.remove(canonicalId);
        } else {
            seat.stagedBets.put(canonicalId, remaining);
        }
        seat.undoStack.push(new BetDelta(canonicalId, -removed));
        seat.ready = false;
        return ok(spotOpt.get().labelJp() + " から " + removed + "C 取り消しました", "BET_REMOVED");
    }

    public ActionResult undoBet(UUID id) {
        PlayerSeat seat = seats.get(id);
        if (seat == null) {
            return fail("着席していません", "NOT_SEATED");
        }
        if (phase == Phase.SPINNING) {
            return fail("スピン中は取り消せません", "SPIN_IN_PROGRESS");
        }
        if (seat.undoStack.isEmpty()) {
            return fail("取り消すベットがありません", "NOTHING_TO_UNDO");
        }

        BetDelta last = seat.undoStack.pop();
        long delta = last.deltaCoins();
        if (delta > 0L) {
            long current = seat.stagedBets.getOrDefault(last.spotId(), 0L);
            long next = current - delta;
            if (next <= 0L) {
                seat.stagedBets.remove(last.spotId());
            } else {
                seat.stagedBets.put(last.spotId(), next);
            }
        } else if (delta < 0L) {
            seat.stagedBets.merge(last.spotId(), -delta, Math::addExact);
        }
        seat.ready = false;
        return ok("直前のベット操作を戻しました", "BET_UNDONE");
    }

    public ActionResult clearBets(UUID id) {
        PlayerSeat seat = seats.get(id);
        if (seat == null) {
            return fail("着席していません", "NOT_SEATED");
        }
        if (phase == Phase.SPINNING) {
            return fail("スピン中はクリアできません", "SPIN_IN_PROGRESS");
        }
        seat.stagedBets.clear();
        seat.undoStack.clear();
        seat.ready = false;
        return ok("ベットをすべてクリアしました", "BETS_CLEARED");
    }

    public ActionResult rebet(UUID id, long realBalanceCoins, long dailyRemainingCoins) {
        PlayerSeat seat = seats.get(id);
        if (seat == null) {
            return fail("着席していません", "NOT_SEATED");
        }
        if (phase == Phase.SPINNING) {
            return fail("スピン中はリピートできません", "SPIN_IN_PROGRESS");
        }
        if (seat.lastSpinBets.isEmpty()) {
            return fail("前回のベット履歴がありません", "NO_LAST_BETS");
        }

        long total = 0L;
        for (long amount : seat.lastSpinBets.values()) {
            total = Math.addExact(total, amount);
        }
        if (total > maxSpinCoins) {
            return fail("1スピンの上限額 (" + maxSpinCoins + "C) を超えています", "MAX_SPIN_EXCEEDED");
        }
        ActionResult affordability = checkBudgetAndBalance(seat, total, realBalanceCoins, dailyRemainingCoins);
        if (affordability != null) {
            return affordability;
        }

        if (phase == Phase.RESULT) {
            phase = Phase.BETTING;
        }

        seat.stagedBets.clear();
        seat.undoStack.clear();
        for (Map.Entry<String, Long> entry : seat.lastSpinBets.entrySet()) {
            seat.stagedBets.put(entry.getKey(), entry.getValue());
            seat.undoStack.push(new BetDelta(entry.getKey(), entry.getValue()));
        }
        seat.ready = false;
        return ok("前回のベット (" + total + "C) を再現しました", "REBET");
    }

    public ActionResult doubleBets(UUID id, long realBalanceCoins, long dailyRemainingCoins) {
        PlayerSeat seat = seats.get(id);
        if (seat == null) {
            return fail("着席していません", "NOT_SEATED");
        }
        if (phase == Phase.SPINNING) {
            return fail("スピン中は2倍にできません", "SPIN_IN_PROGRESS");
        }
        if (seat.stagedBets.isEmpty()) {
            return fail("2倍にするベットがありません", "NO_BETS");
        }

        long currentTotal = seat.totalStagedCoins();
        long doubledTotal;
        try {
            doubledTotal = Math.multiplyExact(currentTotal, 2L);
        } catch (ArithmeticException ex) {
            return fail("1スピンの上限額を超えています", "MAX_SPIN_EXCEEDED");
        }
        if (doubledTotal > maxSpinCoins) {
            return fail("1スピンの上限額 (" + maxSpinCoins + "C) を超えています", "MAX_SPIN_EXCEEDED");
        }
        ActionResult affordability = checkBudgetAndBalance(seat, doubledTotal, realBalanceCoins, dailyRemainingCoins);
        if (affordability != null) {
            return affordability;
        }

        for (Map.Entry<String, Long> entry : new ArrayList<>(seat.stagedBets.entrySet())) {
            long add = entry.getValue();
            seat.stagedBets.put(entry.getKey(), Math.multiplyExact(add, 2L));
            seat.undoStack.push(new BetDelta(entry.getKey(), add));
        }
        seat.ready = false;
        return ok("ベットを2倍 (" + doubledTotal + "C) にしました", "DOUBLED");
    }

    /**
     * Marks the player ready if they have staged bets &gt; 0 and are not spinning.
     * Returns {@code true} if the table should spin immediately.
     */
    public boolean markReadyAndCheckStart(UUID id) {
        PlayerSeat seat = seats.get(id);
        if (seat == null || phase == Phase.SPINNING || seat.totalStagedCoins() <= 0L) {
            return false;
        }
        if (phase == Phase.RESULT) {
            phase = Phase.BETTING;
        }
        seat.ready = true;
        return shouldSpinNow();
    }

    public boolean shouldSpinNow() {
        if (phase == Phase.SPINNING || seats.isEmpty()) {
            return false;
        }
        boolean anyBet = false;
        boolean allBettorsReady = true;
        boolean allSeatedReady = true;
        for (PlayerSeat seat : seats.values()) {
            boolean hasBet = seat.totalStagedCoins() > 0L;
            if (hasBet) {
                anyBet = true;
                if (!seat.ready) {
                    allBettorsReady = false;
                }
            }
            if (!seat.ready) {
                allSeatedReady = false;
            }
        }
        return anyBet && allBettorsReady && (seats.size() == 1 || allSeatedReady);
    }

    /**
     * Computes the worst-case net profit liability across all 37 pockets for all real-coin bettors:
     * {@code max_p ( sum over real bettors of max(0, payout(player, p) - stake(player)) )}.
     */
    public long computeWorstCaseRealTreasuryLiabilityCoins() {
        long worstCase = 0L;
        for (int pocket = 0; pocket < RouletteWheel.POCKET_COUNT; pocket++) {
            long pocketLiability = 0L;
            for (PlayerSeat seat : seats.values()) {
                if (seat.practiceMode) {
                    continue;
                }
                long stake = seat.totalStagedCoins();
                if (stake <= 0L) {
                    continue;
                }
                long payout = computeTotalPayout(seat.stagedBets, pocket);
                long netProfit = payout - stake;
                if (netProfit > 0L) {
                    pocketLiability = Math.addExact(pocketLiability, netProfit);
                }
            }
            if (pocketLiability > worstCase) {
                worstCase = pocketLiability;
            }
        }
        return worstCase;
    }

    public void beginSpin(Set<UUID> confirmedRealPlayers, int winningNumber, long spinSeed) {
        if (phase == Phase.SPINNING) {
            throw new IllegalStateException("Spin is already in progress");
        }
        if (!RouletteWheel.isValidPocket(winningNumber)) {
            throw new IllegalArgumentException("Invalid winning number: " + winningNumber);
        }
        Set<UUID> confirmedReal = confirmedRealPlayers == null ? Set.of() : confirmedRealPlayers;

        Map<UUID, SpinParticipant> participants = new LinkedHashMap<>();
        for (PlayerSeat seat : seats.values()) {
            long stake = seat.totalStagedCoins();
            if (stake <= 0L) {
                continue;
            }
            if (!seat.practiceMode && !confirmedReal.contains(seat.playerId)) {
                seat.ready = false;
                continue;
            }
            if (seat.practiceMode && seat.practiceChips < stake) {
                throw new IllegalStateException("Insufficient practice chips for " + seat.playerId);
            }
            participants.put(seat.playerId, new SpinParticipant(
                    seat.playerId,
                    seat.name,
                    seat.practiceMode,
                    Collections.unmodifiableMap(new LinkedHashMap<>(seat.stagedBets)),
                    stake));
        }

        if (participants.isEmpty()) {
            throw new IllegalStateException("Cannot begin spin without at least one confirmed bettor");
        }

        for (SpinParticipant participant : participants.values()) {
            PlayerSeat seat = seats.get(participant.playerId());
            if (participant.practiceMode()) {
                seat.practiceChips -= participant.totalStakeCoins();
            }
            seat.lastSpinBets.clear();
            seat.lastSpinBets.putAll(participant.bets());
        }

        activeSpinParticipants.clear();
        activeSpinParticipants.putAll(participants);
        activeWinningNumber = winningNumber;
        activeSpinSeed = spinSeed;
        roundNumber++;
        phase = Phase.SPINNING;
    }

    public SpinOutcome finishSpin() {
        if (phase != Phase.SPINNING) {
            throw new IllegalStateException("No spin is currently in progress");
        }

        List<SpinPlayerSettlement> settlements = new ArrayList<>(activeSpinParticipants.size());
        for (SpinParticipant participant : activeSpinParticipants.values()) {
            long totalPayout = 0L;
            List<String> winningSpotIds = new ArrayList<>();
            for (Map.Entry<String, Long> entry : participant.bets().entrySet()) {
                RouletteBetSpot spot = RouletteBetSpot.requireById(entry.getKey());
                long spotPayout = spot.totalPayoutFor(entry.getValue(), activeWinningNumber);
                if (spotPayout > 0L) {
                    totalPayout = Math.addExact(totalPayout, spotPayout);
                    winningSpotIds.add(spot.id());
                }
            }

            long stake = participant.totalStakeCoins();
            long net = totalPayout - stake;

            PlayerSeat seat = seats.get(participant.playerId());
            if (seat != null) {
                if (participant.practiceMode()) {
                    seat.practiceChips = Math.addExact(seat.practiceChips, totalPayout);
                }
                seat.lastPayoutCoins = totalPayout;
                seat.lastNetCoins = net;
            }

            settlements.add(new SpinPlayerSettlement(
                    participant.playerId(),
                    participant.playerName(),
                    participant.practiceMode(),
                    stake,
                    totalPayout,
                    net,
                    List.copyOf(winningSpotIds)));
        }

        for (PlayerSeat seat : seats.values()) {
            seat.stagedBets.clear();
            seat.undoStack.clear();
            seat.ready = false;
        }
        seats.entrySet().removeIf(entry -> entry.getValue().pendingLeave);

        recordHistory(activeWinningNumber);
        activeSpinParticipants.clear();
        phase = Phase.RESULT;

        return new SpinOutcome(roundNumber, activeWinningNumber, activeSpinSeed, List.copyOf(settlements));
    }

    public void abortSpinRefundPractice() {
        if (phase != Phase.SPINNING) {
            return;
        }
        for (SpinParticipant participant : activeSpinParticipants.values()) {
            if (participant.practiceMode()) {
                PlayerSeat seat = seats.get(participant.playerId());
                if (seat != null) {
                    seat.practiceChips = Math.addExact(seat.practiceChips, participant.totalStakeCoins());
                }
            }
        }
        for (PlayerSeat seat : seats.values()) {
            seat.ready = false;
        }
        seats.entrySet().removeIf(entry -> entry.getValue().pendingLeave);
        activeSpinParticipants.clear();
        phase = Phase.BETTING;
    }

    public List<Integer> hotNumbers(int limit) {
        return rankNumbers(limit, true);
    }

    public List<Integer> coldNumbers(int limit) {
        return rankNumbers(limit, false);
    }

    private List<Integer> rankNumbers(int limit, boolean descending) {
        if (limit <= 0 || history.size() < MIN_HOT_COLD_SPINS) {
            return List.of();
        }
        int clamped = Math.min(limit, RouletteWheel.POCKET_COUNT);
        List<Integer> pockets = new ArrayList<>(RouletteWheel.POCKET_COUNT);
        for (int p = 0; p < RouletteWheel.POCKET_COUNT; p++) {
            pockets.add(p);
        }
        Comparator<Integer> comparator = (a, b) -> {
            int cmp = Integer.compare(pocketFrequencies[a], pocketFrequencies[b]);
            if (descending) {
                cmp = -cmp;
            }
            return cmp != 0 ? cmp : Integer.compare(a, b);
        };
        pockets.sort(comparator);
        return List.copyOf(pockets.subList(0, clamped));
    }

    private void recordHistory(int winningNumber) {
        if (history.size() >= MAX_HISTORY) {
            history.removeLast();
        }
        history.addFirst(winningNumber);
        pocketFrequencies[winningNumber]++;
    }

    private long computeTotalPayout(Map<String, Long> bets, int pocket) {
        long totalPayout = 0L;
        for (Map.Entry<String, Long> entry : bets.entrySet()) {
            RouletteBetSpot spot = RouletteBetSpot.requireById(entry.getKey());
            long spotPayout = spot.totalPayoutFor(entry.getValue(), pocket);
            if (spotPayout > 0L) {
                totalPayout = Math.addExact(totalPayout, spotPayout);
            }
        }
        return totalPayout;
    }

    private ActionResult checkBudgetAndBalance(
            PlayerSeat seat,
            long requiredTotalCoins,
            long realBalanceCoins,
            long dailyRemainingCoins) {
        if (seat.practiceMode) {
            if (requiredTotalCoins > seat.practiceChips) {
                return fail("練習チップが不足しています", "INSUFFICIENT_PRACTICE_CHIPS");
            }
            return null;
        }
        if (requiredTotalCoins > realBalanceCoins) {
            return fail("所持コインが不足しています", "INSUFFICIENT_REAL_COINS");
        }
        if (requiredTotalCoins > dailyRemainingCoins) {
            return fail("本日のベット上限に達しています", "DAILY_LIMIT_EXCEEDED");
        }
        return null;
    }

    private static ActionResult ok(String messageJp, String eventKind) {
        return new ActionResult(true, messageJp, eventKind);
    }

    private static ActionResult fail(String messageJp, String eventKind) {
        return new ActionResult(false, messageJp, eventKind);
    }
}
