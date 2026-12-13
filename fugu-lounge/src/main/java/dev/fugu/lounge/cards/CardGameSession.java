package dev.fugu.lounge.cards;

import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.cards.CardModels.SeatPlayer;
import dev.fugu.lounge.cards.DaifugoEngine.DaifugoRulesConfig;
import dev.fugu.lounge.cards.TexasHoldemEngine.HoldemConfig;
import dev.fugu.lounge.cards.TexasHoldemEngine.PotPayout;
import dev.fugu.lounge.cards.UnoEngine.UnoRulesConfig;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Runtime session state for a card or Texas Hold'em table installation.
 * Enforces 0-coin stakes whenever AI bots are present.
 */
public final class CardGameSession {
    public enum State {
        LOBBY,
        PLAYING,
        FINISHED
    }

    public static final long TURN_TIMEOUT_MS = 30_000L;
    public static final int BOT_STEP_TICKS = 22;
    public static final int POKER_HAND_OVER_TICKS = 100;
    public static final int FINISH_RESET_TICKS = 100;
    public static final long POKER_DEFAULT_STARTING_CHIPS = 1_000L;
    public static final long POKER_DEFAULT_SMALL_BLIND = 10L;
    public static final long POKER_DEFAULT_BIG_BLIND = 20L;

    private final UUID matchId;
    private InstallationRecord installation;
    private final CardGameType gameType;
    private State state;

    private final UUID hostUuid;
    private final String hostName;
    private final int maxSeats;
    private long stakeMinor;
    private final boolean fillWithBots;
    private final BotDifficulty botDifficulty;

    private final List<SeatPlayer> seats = new ArrayList<>();
    private final Map<UUID, Long> disconnectedDeadlinesMs = new HashMap<>();
    private final Set<Integer> forfeitedSeats = new HashSet<>();

    private boolean wagerLocked;
    private boolean lockingInProgress;
    private boolean escrowSettled;
    private boolean statsRecorded;

    private UnoEngine unoEngine;
    private DaifugoEngine daifugoEngine;
    private OldMaidEngine oldMaidEngine;
    private SevensEngine sevensEngine;
    private SpeedEngine speedEngine;
    private TexasHoldemEngine holdemEngine;

    private UnoRulesConfig unoRules = UnoRulesConfig.DEFAULT;
    private DaifugoRulesConfig daifugoRules = DaifugoRulesConfig.DEFAULT;
    private HoldemConfig holdemConfig =
            new HoldemConfig(POKER_DEFAULT_SMALL_BLIND, POKER_DEFAULT_BIG_BLIND, POKER_DEFAULT_STARTING_CHIPS);

    private int[] pokerHandsWonBySeat = new int[0];
    private final Map<Integer, Long> pokerCashOutPayoutsMinor = new HashMap<>();
    private long pokerRemainingPoolMinor = 0L;
    private int lastCountedPokerHandNumber = 0;
    private int pokerHandOverTicks = POKER_HAND_OVER_TICKS;

    private long turnStartedMs;
    private int botCooldownTicks = BOT_STEP_TICKS;
    private int finishCountdownTicks = FINISH_RESET_TICKS;
    private String finalSummaryLine = "";

    public CardGameSession(
            UUID matchId,
            InstallationRecord installation,
            CardGameType gameType,
            State state,
            UUID hostUuid,
            String hostName,
            int maxSeats,
            long stakeMinor,
            boolean fillWithBots,
            BotDifficulty botDifficulty) {
        this.matchId = Objects.requireNonNull(matchId, "matchId");
        this.installation = Objects.requireNonNull(installation, "installation");
        this.gameType = Objects.requireNonNull(gameType, "gameType");
        this.state = Objects.requireNonNull(state, "state");
        this.hostUuid = Objects.requireNonNull(hostUuid, "hostUuid");
        this.hostName = hostName == null || hostName.isBlank() ? "Player" : hostName;
        this.maxSeats = Math.max(gameType.minPlayers(), Math.min(gameType.maxPlayers(), maxSeats));
        this.fillWithBots = fillWithBots;
        this.botDifficulty = botDifficulty == null ? BotDifficulty.NORMAL : botDifficulty;
        this.stakeMinor = fillWithBots ? 0L : Math.max(0L, stakeMinor);
        this.seats.add(SeatPlayer.human(hostUuid, this.hostName));
    }

    public UUID matchId() {
        return matchId;
    }

    public String installId() {
        return installation.id();
    }

    public InstallationRecord installation() {
        return installation;
    }

    public void setInstallation(InstallationRecord installation) {
        this.installation = Objects.requireNonNull(installation, "installation");
    }

    public CardGameType gameType() {
        return gameType;
    }

    public State state() {
        return state;
    }

    public void setState(State state) {
        this.state = Objects.requireNonNull(state, "state");
    }

    public UUID hostUuid() {
        return hostUuid;
    }

    public String hostName() {
        return hostName;
    }

    public int maxSeats() {
        return maxSeats;
    }

    public long stakeMinor() {
        return hasBots() || fillWithBots ? 0L : stakeMinor;
    }

    public boolean fillWithBots() {
        return fillWithBots;
    }

    public BotDifficulty botDifficulty() {
        return botDifficulty;
    }

    public List<SeatPlayer> seats() {
        return Collections.unmodifiableList(seats);
    }

    public int seatCount() {
        return seats.size();
    }

    public boolean hasBots() {
        for (SeatPlayer seat : seats) {
            if (seat.bot()) {
                return true;
            }
        }
        return false;
    }

    public boolean isBotGame() {
        return fillWithBots || hasBots();
    }

    public List<UUID> humanPlayerIds() {
        List<UUID> ids = new ArrayList<>(seats.size());
        for (SeatPlayer seat : seats) {
            if (!seat.bot()) {
                ids.add(seat.id());
            }
        }
        return Collections.unmodifiableList(ids);
    }

    public int seatIndexOf(UUID playerId) {
        if (playerId == null) {
            return -1;
        }
        for (int i = 0; i < seats.size(); i++) {
            SeatPlayer s = seats.get(i);
            if (!s.bot() && playerId.equals(s.id())) {
                return i;
            }
        }
        return -1;
    }

    public boolean involvesHuman(UUID playerId) {
        return seatIndexOf(playerId) >= 0;
    }

    public boolean addHumanSeat(UUID playerId, String playerName) {
        if (state != State.LOBBY || seats.size() >= maxSeats || involvesHuman(playerId)) {
            return false;
        }
        String safeName = playerName == null || playerName.isBlank() ? "Player" : playerName;
        seats.add(SeatPlayer.human(playerId, safeName));
        return true;
    }

    public boolean removeHumanSeat(UUID playerId) {
        if (state != State.LOBBY) {
            return false;
        }
        return seats.removeIf(s -> !s.bot() && s.id().equals(playerId));
    }

    public void addBotSeat(String botName, BotDifficulty difficulty) {
        if (seats.size() >= maxSeats) {
            return;
        }
        this.stakeMinor = 0L;
        seats.add(SeatPlayer.bot(botName, difficulty == null ? this.botDifficulty : difficulty));
    }

    public void fillMissingSeatsWithBots(int targetTotalSeats) {
        int target = Math.max(gameType.minPlayers(), Math.min(maxSeats, targetTotalSeats));
        if (seats.size() < target) {
            this.stakeMinor = 0L;
        }
        int botNum = 1;
        while (seats.size() < target) {
            addBotSeat("Bot-" + botNum, botDifficulty);
            botNum++;
        }
    }

    public UnoRulesConfig unoRules() {
        return unoRules;
    }

    public void setUnoRules(UnoRulesConfig unoRules) {
        this.unoRules = unoRules == null ? UnoRulesConfig.DEFAULT : unoRules;
    }

    public DaifugoRulesConfig daifugoRules() {
        return daifugoRules;
    }

    public void setDaifugoRules(DaifugoRulesConfig daifugoRules) {
        this.daifugoRules = daifugoRules == null ? DaifugoRulesConfig.DEFAULT : daifugoRules;
    }

    public HoldemConfig holdemConfig() {
        return holdemConfig;
    }

    public void setHoldemConfig(HoldemConfig holdemConfig) {
        this.holdemConfig = holdemConfig == null
                ? new HoldemConfig(POKER_DEFAULT_SMALL_BLIND, POKER_DEFAULT_BIG_BLIND, POKER_DEFAULT_STARTING_CHIPS)
                : holdemConfig;
    }

    public void startEngines(
            UnoRulesConfig unoRules,
            DaifugoRulesConfig daifugoRules,
            HoldemConfig holdemConfig,
            Random rng,
            long nowMs) {
        setUnoRules(unoRules);
        setDaifugoRules(daifugoRules);
        setHoldemConfig(holdemConfig);
        startEngines(rng, nowMs);
    }

    public void startEngines(Random rng, long nowMs) {
        Objects.requireNonNull(rng, "rng");
        if (seats.size() < gameType.minPlayers() || seats.size() > gameType.maxPlayers()) {
            throw new IllegalStateException(
                    "Invalid player count " + seats.size() + " for " + gameType);
        }
        if (isBotGame()) {
            this.stakeMinor = 0L;
        }
        this.unoEngine = null;
        this.daifugoEngine = null;
        this.oldMaidEngine = null;
        this.sevensEngine = null;
        this.speedEngine = null;
        this.holdemEngine = null;
        this.pokerHandsWonBySeat = new int[seats.size()];
        this.pokerCashOutPayoutsMinor.clear();
        this.pokerRemainingPoolMinor = (long) seats.size() * stakeMinor();
        this.lastCountedPokerHandNumber = 0;
        this.pokerHandOverTicks = POKER_HAND_OVER_TICKS;
        this.forfeitedSeats.clear();

        switch (gameType) {
            case UNO -> this.unoEngine = new UnoEngine(seats, unoRules, rng);
            case DAIFUGO -> this.daifugoEngine = new DaifugoEngine(seats, daifugoRules, rng);
            case OLD_MAID -> this.oldMaidEngine = new OldMaidEngine(seats, rng);
            case SEVENS -> this.sevensEngine = new SevensEngine(seats, rng);
            case SPEED -> this.speedEngine = new SpeedEngine(seats, rng);
            case TEXAS_HOLDEM -> this.holdemEngine = new TexasHoldemEngine(seats, holdemConfig, rng);
        }
        this.state = State.PLAYING;
        this.turnStartedMs = nowMs;
        this.botCooldownTicks = BOT_STEP_TICKS;
    }

    public UnoEngine unoEngine() {
        return unoEngine;
    }

    public DaifugoEngine daifugoEngine() {
        return daifugoEngine;
    }

    public OldMaidEngine oldMaidEngine() {
        return oldMaidEngine;
    }

    public SevensEngine sevensEngine() {
        return sevensEngine;
    }

    public SpeedEngine speedEngine() {
        return speedEngine;
    }

    public TexasHoldemEngine holdemEngine() {
        return holdemEngine;
    }

    public boolean isWagerLocked() {
        return wagerLocked;
    }

    public void setWagerLocked(boolean wagerLocked) {
        this.wagerLocked = wagerLocked;
    }

    public boolean isLockingInProgress() {
        return lockingInProgress;
    }

    public void setLockingInProgress(boolean lockingInProgress) {
        this.lockingInProgress = lockingInProgress;
    }

    public boolean isEscrowSettled() {
        return escrowSettled;
    }

    public boolean markEscrowSettled() {
        if (escrowSettled) {
            return false;
        }
        escrowSettled = true;
        return true;
    }

    public boolean isStatsRecorded() {
        return statsRecorded;
    }

    public boolean markStatsRecorded() {
        if (statsRecorded) {
            return false;
        }
        statsRecorded = true;
        return true;
    }

    public int currentTurnSeat() {
        if (state != State.PLAYING) {
            return -1;
        }
        return switch (gameType) {
            case UNO -> unoEngine != null && !unoEngine.isFinished() ? unoEngine.currentSeat() : -1;
            case DAIFUGO -> daifugoEngine != null && !daifugoEngine.isFinished() ? daifugoEngine.currentSeat() : -1;
            case OLD_MAID -> oldMaidEngine != null && !oldMaidEngine.isFinished() ? oldMaidEngine.currentSeat() : -1;
            case SEVENS -> sevensEngine != null && !sevensEngine.isFinished() ? sevensEngine.currentSeat() : -1;
            case SPEED -> -1;
            case TEXAS_HOLDEM -> holdemEngine != null && holdemEngine.phase() == TexasHoldemEngine.Phase.BETTING
                    ? holdemEngine.currentSeat()
                    : -1;
        };
    }

    public UUID currentTurnPlayerId() {
        int seat = currentTurnSeat();
        if (seat < 0 || seat >= seats.size()) {
            return null;
        }
        return seats.get(seat).id();
    }

    public boolean isEngineFinished() {
        if (state == State.LOBBY) {
            return false;
        }
        return switch (gameType) {
            case UNO -> unoEngine != null && unoEngine.isFinished();
            case DAIFUGO -> daifugoEngine != null && daifugoEngine.isFinished();
            case OLD_MAID -> oldMaidEngine != null && oldMaidEngine.isFinished();
            case SEVENS -> sevensEngine != null && sevensEngine.isFinished();
            case SPEED -> speedEngine != null && speedEngine.isFinished();
            case TEXAS_HOLDEM -> holdemEngine != null && holdemEngine.isMatchFinished();
        };
    }

    public String lastEvent() {
        if (state == State.LOBBY) {
            return "ロビー待機中 (" + seats.size() + "/" + maxSeats + "人)";
        }
        if (state == State.FINISHED && !finalSummaryLine.isBlank()) {
            return finalSummaryLine;
        }
        return switch (gameType) {
            case UNO -> unoEngine != null ? unoEngine.lastEvent() : "";
            case DAIFUGO -> daifugoEngine != null ? daifugoEngine.lastEvent() : "";
            case OLD_MAID -> oldMaidEngine != null ? oldMaidEngine.lastEvent() : "";
            case SEVENS -> sevensEngine != null ? sevensEngine.lastEvent() : "";
            case SPEED -> speedEngine != null ? speedEngine.lastEvent() : "";
            case TEXAS_HOLDEM -> holdemEngine != null ? holdemEngine.lastEvent() : "";
        };
    }

    public void recordPokerHandOutcomeIfNeeded() {
        if (holdemEngine == null || !holdemEngine.isHandOver()) {
            return;
        }
        int handNo = holdemEngine.handNumber();
        if (handNo <= lastCountedPokerHandNumber) {
            return;
        }
        lastCountedPokerHandNumber = handNo;
        Set<Integer> handWinners = new HashSet<>();
        for (PotPayout pot : holdemEngine.lastPotResults()) {
            handWinners.addAll(pot.winnerSeats());
        }
        for (int seat : handWinners) {
            if (seat >= 0 && seat < pokerHandsWonBySeat.length) {
                pokerHandsWonBySeat[seat]++;
            }
        }
    }

    public int pokerHandsWon(int seat) {
        if (seat < 0 || seat >= pokerHandsWonBySeat.length) {
            return 0;
        }
        return pokerHandsWonBySeat[seat];
    }

    /**
     * Personal poker cash-out during HAND_OVER ([G8-M43-06]): pays this seat
     * floor(remainingPoolMinor * seatChips / remainingTotalChips) (BigInteger
     * exact via the engine helper), keeps the fractional remainder in the
     * remaining table pool, and removes the seat from the table for good.
     * The recorded amount is final and survives any later disconnect.
     *
     * @return the fixed minor payout recorded for this seat
     */
    public long cashOutPokerSeat(int seat) {
        if (holdemEngine == null || gameType != CardGameType.TEXAS_HOLDEM) {
            throw new IllegalStateException("Not a poker session");
        }
        if (seat < 0 || seat >= seats.size() || isForfeited(seat)) {
            throw new IllegalStateException("Seat " + seat + " cannot cash out");
        }
        TexasHoldemEngine eng = holdemEngine;
        if (eng.phase() != TexasHoldemEngine.Phase.HAND_OVER) {
            throw new IllegalStateException("Personal cash-out is only available during HAND_OVER");
        }
        long seatChips = Math.max(0L, eng.chips(seat));
        long remainingChips = eng.remainingChipTotal();
        long share = TexasHoldemEngine.proportionalShareMinor(pokerRemainingPoolMinor, seatChips, remainingChips);
        eng.cashOutSeat(seat);
        pokerCashOutPayoutsMinor.put(seat, share);
        pokerRemainingPoolMinor -= share;
        markForfeited(seat);
        return share;
    }

    public long pokerCashOutPayoutMinor(int seat) {
        return pokerCashOutPayoutsMinor.getOrDefault(seat, 0L);
    }

    public boolean isPokerCashedOut(int seat) {
        return pokerCashOutPayoutsMinor.containsKey(seat);
    }

    public long pokerRemainingPoolMinor() {
        return pokerRemainingPoolMinor;
    }

    public boolean hasPokerCashOuts() {
        return !pokerCashOutPayoutsMinor.isEmpty();
    }

    private long pokerDistributablePool(long totalPool) {
        return hasPokerCashOuts() ? pokerRemainingPoolMinor : totalPool;
    }

    private void mergePokerCashOuts(Map<UUID, Long> payouts) {
        for (Map.Entry<Integer, Long> e : pokerCashOutPayoutsMinor.entrySet()) {
            if (e.getKey() >= 0 && e.getKey() < seats.size()) {
                payouts.put(seats.get(e.getKey()).id(), e.getValue());
            }
        }
    }

    public long turnStartedMs() {
        return turnStartedMs;
    }

    public void resetTurnClock(long nowMs) {
        this.turnStartedMs = nowMs;
        this.botCooldownTicks = BOT_STEP_TICKS;
    }

    public int turnRemainingSeconds(long nowMs) {
        if (state != State.PLAYING || currentTurnSeat() < 0) {
            return 0;
        }
        long rem = Math.max(0L, TURN_TIMEOUT_MS - Math.max(0L, nowMs - turnStartedMs));
        return (int) Math.ceil(rem / 1000.0);
    }

    public int decrementAndGetBotCooldownTicks() {
        return --botCooldownTicks;
    }

    public void resetBotCooldownTicks() {
        this.botCooldownTicks = BOT_STEP_TICKS;
    }

    public int decrementAndGetPokerHandOverTicks() {
        return --pokerHandOverTicks;
    }

    public void resetPokerHandOverTicks() {
        this.pokerHandOverTicks = POKER_HAND_OVER_TICKS;
    }

    public int decrementAndGetFinishCountdownTicks() {
        return --finishCountdownTicks;
    }

    public void resetFinishCountdownTicks() {
        this.finishCountdownTicks = FINISH_RESET_TICKS;
    }

    public String finalSummaryLine() {
        return finalSummaryLine;
    }

    public void setFinalSummaryLine(String finalSummaryLine) {
        this.finalSummaryLine = finalSummaryLine == null ? "" : finalSummaryLine;
    }

    public void markForfeited(int seat) {
        forfeitedSeats.add(seat);
    }

    public boolean isForfeited(int seat) {
        return forfeitedSeats.contains(seat);
    }

    public void markDisconnected(UUID playerId, long deadlineMs) {
        if (playerId != null) {
            disconnectedDeadlinesMs.put(playerId, deadlineMs);
        }
    }

    public void clearDisconnected(UUID playerId) {
        if (playerId != null) {
            disconnectedDeadlinesMs.remove(playerId);
        }
    }

    public boolean isDisconnected(UUID playerId) {
        return playerId != null && disconnectedDeadlinesMs.containsKey(playerId);
    }

    public Long disconnectDeadlineMs(UUID playerId) {
        return playerId == null ? null : disconnectedDeadlinesMs.get(playerId);
    }

    public Map<UUID, Long> disconnectedDeadlinesView() {
        return Collections.unmodifiableMap(disconnectedDeadlinesMs);
    }

    public List<UUID> activeNonForfeitedHumans() {
        List<UUID> out = new ArrayList<>();
        for (int i = 0; i < seats.size(); i++) {
            SeatPlayer sp = seats.get(i);
            if (!sp.bot() && !forfeitedSeats.contains(i)) {
                out.add(sp.id());
            }
        }
        return out;
    }

    public boolean allHumansDisconnected() {
        List<UUID> humans = activeNonForfeitedHumans();
        if (humans.isEmpty()) {
            return true;
        }
        for (UUID id : humans) {
            if (!isDisconnected(id)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Computes exact zero-sum payouts in minor units for all human players at match end.
     * Guarantees sum(values) == seats.size() * stakeMinor().
     */
    public Map<UUID, Long> computeFinalPayoutsMinor(int forcedWinnerSeat) {
        long stake = stakeMinor();
        Map<UUID, Long> payouts = new LinkedHashMap<>();
        if (stake <= 0L || isBotGame()) {
            for (SeatPlayer sp : seats) {
                if (!sp.bot()) {
                    payouts.put(sp.id(), 0L);
                }
            }
            return payouts;
        }

        int n = seats.size();
        long totalPool = Math.multiplyExact((long) n, stake);

        List<Integer> nonForfeitedSeats = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            if (!forfeitedSeats.contains(i)) {
                nonForfeitedSeats.add(i);
            }
        }
        if (nonForfeitedSeats.isEmpty()) {
            if (hasPokerCashOuts()) {
                // All remaining seats left after personal cash-outs were fixed:
                // pay the fixed cash-outs and split the remaining pool evenly
                // among the non-cashed seats (total preserved exactly).
                List<Integer> poolRecipients = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    if (!pokerCashOutPayoutsMinor.containsKey(i)) {
                        poolRecipients.add(i);
                    }
                }
                Map<UUID, Long> m = poolRecipients.isEmpty()
                        ? singleWinnerPayouts(seats.size() - 1, 0L)
                        : splitEvenlyAmong(poolRecipients, pokerRemainingPoolMinor);
                mergePokerCashOuts(m);
                return m;
            }
            for (SeatPlayer sp : seats) {
                payouts.put(sp.id(), stake);
            }
            return payouts;
        }

        if (forcedWinnerSeat >= 0 && forcedWinnerSeat < n && !isForfeited(forcedWinnerSeat)) {
            Map<UUID, Long> m = singleWinnerPayouts(forcedWinnerSeat, pokerDistributablePool(totalPool));
            mergePokerCashOuts(m);
            return m;
        }

        if (nonForfeitedSeats.size() == 1) {
            Map<UUID, Long> m = singleWinnerPayouts(nonForfeitedSeats.get(0), pokerDistributablePool(totalPool));
            mergePokerCashOuts(m);
            return m;
        }

        if (hasPokerCashOuts() && allHumansDisconnected()) {
            // Everyone left after personal cash-outs were fixed: pay the fixed
            // cash-outs and split the remaining pool evenly among the seats
            // that never cashed out (exact total preservation).
            List<Integer> poolRecipients = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                if (!pokerCashOutPayoutsMinor.containsKey(i) && !forfeitedSeats.contains(i)) {
                    poolRecipients.add(i);
                }
            }
            if (!poolRecipients.isEmpty()) {
                Map<UUID, Long> m = splitEvenlyAmong(poolRecipients, pokerRemainingPoolMinor);
                mergePokerCashOuts(m);
                return m;
            }
        }

        if (gameType == CardGameType.TEXAS_HOLDEM && holdemEngine != null) {
            long totalChips = 0L;
            for (int s : nonForfeitedSeats) {
                totalChips += Math.max(0L, holdemEngine.chips(s));
            }
            long distributable = pokerDistributablePool(totalPool);
            if (totalChips <= 0L) {
                Map<UUID, Long> m = splitEvenlyAmong(nonForfeitedSeats, distributable);
                mergePokerCashOuts(m);
                return m;
            }
            BigInteger poolBig = BigInteger.valueOf(distributable);
            BigInteger denomBig = BigInteger.valueOf(totalChips);
            long[] base = new long[n];
            BigInteger[] rems = new BigInteger[n];
            long assigned = 0L;
            for (int s : nonForfeitedSeats) {
                long ch = Math.max(0L, holdemEngine.chips(s));
                BigInteger num = BigInteger.valueOf(ch).multiply(poolBig);
                BigInteger[] divRem = num.divideAndRemainder(denomBig);
                base[s] = divRem[0].longValueExact();
                rems[s] = divRem[1];
                assigned += base[s];
            }
            long leftover = distributable - assigned;
            if (leftover > 0L) {
                List<Integer> order = new ArrayList<>(nonForfeitedSeats);
                order.sort((a, b) -> {
                    int cmp = rems[b].compareTo(rems[a]);
                    return cmp != 0 ? cmp : Integer.compare(a, b);
                });
                for (int k = 0; k < leftover; k++) {
                    base[order.get(k % order.size())] += 1L;
                }
            }
            for (int i = 0; i < n; i++) {
                payouts.put(seats.get(i).id(), base[i]);
            }
            mergePokerCashOuts(payouts);
            return payouts;
        }

        if (gameType == CardGameType.OLD_MAID && oldMaidEngine != null && oldMaidEngine.isFinished()) {
            int loser = oldMaidEngine.loserSeat();
            List<Integer> eligibleWinners = new ArrayList<>();
            for (int s : oldMaidEngine.finishOrder()) {
                if (s != loser && !isForfeited(s)) {
                    eligibleWinners.add(s);
                }
            }
            if (!eligibleWinners.isEmpty()) {
                return splitEvenlyAmong(eligibleWinners, totalPool);
            }
        }

        int winner = determineWinnerSeat();
        if (winner >= 0 && winner < n && !isForfeited(winner)) {
            return singleWinnerPayouts(winner, totalPool);
        }

        return splitEvenlyAmong(nonForfeitedSeats, totalPool);
    }

    private Map<UUID, Long> singleWinnerPayouts(int winnerSeat, long totalPool) {
        int n = seats.size();
        Map<UUID, Long> payouts = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            payouts.put(seats.get(i).id(), i == winnerSeat ? totalPool : 0L);
        }
        return payouts;
    }

    private Map<UUID, Long> splitEvenlyAmong(List<Integer> recipients, long totalPool) {
        int n = seats.size();
        Map<UUID, Long> payouts = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            payouts.put(seats.get(i).id(), 0L);
        }
        if (recipients.isEmpty()) {
            return payouts;
        }
        long share = totalPool / recipients.size();
        long rem = totalPool % recipients.size();
        for (int s : recipients) {
            long amt = share + (rem > 0L ? 1L : 0L);
            if (rem > 0L) {
                rem--;
            }
            payouts.put(seats.get(s).id(), amt);
        }
        return payouts;
    }

    public int determineWinnerSeat() {
        return switch (gameType) {
            case UNO -> {
                int w = unoEngine != null && unoEngine.isFinished() ? unoEngine.winnerSeat() : -1;
                yield firstEligibleSeat(w >= 0 ? List.of(w) : List.of());
            }
            case DAIFUGO -> daifugoEngine != null && daifugoEngine.isFinished()
                    ? firstEligibleSeat(daifugoEngine.rankings())
                    : -1;
            case OLD_MAID -> oldMaidEngine != null && oldMaidEngine.isFinished()
                    ? firstEligibleSeat(oldMaidEngine.finishOrder())
                    : -1;
            case SEVENS -> sevensEngine != null && sevensEngine.isFinished()
                    ? firstEligibleSeat(sevensEngine.rankings())
                    : -1;
            case SPEED -> {
                int w = speedEngine != null && speedEngine.isFinished() ? speedEngine.winnerSeat() : -1;
                yield firstEligibleSeat(w >= 0 ? List.of(w) : List.of());
            }
            case TEXAS_HOLDEM -> {
                if (holdemEngine == null) {
                    yield -1;
                }
                int mw = holdemEngine.matchWinnerSeat();
                if (mw >= 0 && !isForfeited(mw)) {
                    yield mw;
                }
                int best = -1;
                for (int i = 0; i < seats.size(); i++) {
                    if (!isForfeited(i) && (best < 0 || holdemEngine.chips(i) > holdemEngine.chips(best))) {
                        best = i;
                    }
                }
                yield best;
            }
        };
    }

    private int firstEligibleSeat(List<Integer> orderedSeats) {
        for (int s : orderedSeats) {
            if (s >= 0 && s < seats.size() && !isForfeited(s)) {
                return s;
            }
        }
        return -1;
    }
}
