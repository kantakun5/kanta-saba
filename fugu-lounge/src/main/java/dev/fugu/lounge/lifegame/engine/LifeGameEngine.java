package dev.fugu.lounge.lifegame.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import static dev.fugu.lounge.lifegame.engine.LifeGameModels.*;

/**
 * B-235 Lane A1: pure-Java board-game engine (no Bukkit/Kyori/economy).
 *
 * <p>Deterministic via injected {@link RandomSource}. State machine:
 * LOBBY -&gt; TURN_READY -&gt; SPINNING (spin start; roll not yet revealed)
 * -&gt; MOVING (via {@link #finishSpinAnimation()}) -&gt;
 * BRANCH_CHOICE / CAREER_CHOICE / OPTION_CHOICE / PARTY_MINIGAME
 * -&gt; next TURN_READY ... -&gt; SETTLEMENT.</p>
 *
 * <p>Every public turn action is versioned ({@code stateVersion} +
 * {@code turnSeq}); stale or duplicate inputs are rejected (return false).
 * Forfeited seats (with &gt;= 2 humans remaining) auto-progress on their
 * turns; when remaining humans drop to 1 or 0 the current unconfirmed input
 * is discarded and a fixed snapshot settles immediately.</p>
 */
public final class LifeGameEngine {

    /** Engine-flavoured view of the model RandomSource (same contract). */
    public interface RandomSource extends LifeGameModels.RandomSource {
    }

    public static final int MAX_SEATS = 6;
    public static final long PROMISSORY_NOTE_VALUE = 20_000L;
    public static final long CHILD_ALLOWANCE = 5_000L;
    public static final long CHEF_CATERING_FEE = 5_000L;
    public static final long DEALER_FEE = 8_000L;
    public static final long FISHER_BONUS = 20_000L;
    /** 2048LV smithing bonus paid to an ENCHANT_BLACKSMITH on payday. */
    public static final long BLACKSMITH_FORGE_BONUS = 2_048L;
    public static final long GOAL_PREDICTION_REWARD = LifeGameSettlementMath.GOAL_PREDICTION_REWARD;

    private enum AutoPolicy {
        NORMAL, SAFE
    }

    private CourseType course;
    private RateTier tier;
    private LifeGameBoardGraph graph;
    private final LifeGameModels.RandomSource random;

    private final SeatState[] seats = new SeatState[MAX_SEATS];
    private Phase phase = Phase.LOBBY;
    private long stateVersion = 0L;
    private long turnSeq = 0L;
    private long eventSeq = 0L;
    private long completedSpins = 0L;
    private int currentSeat = -1;
    private int revealedRoll = 0;
    private boolean spinRevealed = false;
    private int pendingSteps = 0;
    private String pendingNextId = null;
    private List<OptionDef> currentOptions = List.of();
    private int goalCounter = 0;
    private EventSnapshot lastEvent = null;
    private LifeGameSettlementMath.SettlementPlan settlementPlan = null;
    private List<LifeGameSettlementMath.ParticipantInput> settlementSnapshot = List.of();
    private final Map<Integer, GoalPrediction> predictions = new LinkedHashMap<>();
    private Map<String, Integer> distToGoal = Map.of();
    private final List<EventSnapshot> eventBuffer = new ArrayList<>();
    private final List<String> lastMovedPath = new ArrayList<>();
    private boolean drivingForfeitAuto = false;

    public LifeGameEngine(CourseType course, RateTier tier, LifeGameModels.RandomSource random) {
        this.course = Objects.requireNonNull(course, "course");
        this.tier = Objects.requireNonNull(tier, "tier");
        this.random = Objects.requireNonNull(random, "random");
        this.graph = LifeGameBoardCatalog.forCourse(course);
        this.distToGoal = computeDistances(graph);
    }

    /** Seeded JDK-random source (deterministic for a given seed). */
    public static RandomSource seededRandom(long seed) {
        Random rnd = new Random(seed);
        return rnd::nextInt;
    }

    // ---------------- lobby ----------------

    public boolean joinSeat(int seatIndex, String displayName) {
        if (phase != Phase.LOBBY || !validSeat(seatIndex) || seats[seatIndex] != null) {
            return false;
        }
        seats[seatIndex] = new SeatState(seatIndex, displayName == null ? "Player" + seatIndex : displayName,
                true, null, CarColor.values()[seatIndex], graph.startId());
        resetAllReady();
        bump();
        return true;
    }

    public boolean leaveSeat(int seatIndex) {
        if (phase != Phase.LOBBY || !validSeat(seatIndex) || seats[seatIndex] == null
                || !seats[seatIndex].human()) {
            return false;
        }
        seats[seatIndex] = null;
        resetAllReady();
        bump();
        return true;
    }

    public boolean addBot(int seatIndex, BotPersonality personality) {
        Objects.requireNonNull(personality, "personality");
        if (phase != Phase.LOBBY || !validSeat(seatIndex) || seats[seatIndex] != null) {
            return false;
        }
        seats[seatIndex] = new SeatState(seatIndex, "Bot-" + personality.displayName() + "-" + seatIndex,
                false, personality, CarColor.values()[seatIndex], graph.startId());
        resetAllReady();
        bump();
        return true;
    }

    public boolean removeBot(int seatIndex) {
        if (phase != Phase.LOBBY || !validSeat(seatIndex) || seats[seatIndex] == null
                || seats[seatIndex].human()) {
            return false;
        }
        seats[seatIndex] = null;
        resetAllReady();
        bump();
        return true;
    }

    private void resetAllReady() {
        for (SeatState s : seats) {
            if (s != null && s.human()) {
                s.setReady(false);
            }
        }
    }

    public boolean setCourse(CourseType newCourse) {
        Objects.requireNonNull(newCourse, "newCourse");
        if (phase != Phase.LOBBY) {
            return false;
        }
        course = newCourse;
        graph = LifeGameBoardCatalog.forCourse(newCourse);
        distToGoal = computeDistances(graph);
        for (SeatState s : seats) {
            if (s != null) {
                s.setReady(false);
                s.setNodeId(graph.startId());
            }
        }
        bump();
        return true;
    }

    public boolean setRateTier(RateTier newTier) {
        Objects.requireNonNull(newTier, "newTier");
        if (phase != Phase.LOBBY) {
            return false;
        }
        tier = newTier;
        for (SeatState s : seats) {
            if (s != null) {
                s.setReady(false);
            }
        }
        bump();
        return true;
    }

    public boolean toggleReady(int seatIndex) {
        if (phase != Phase.LOBBY || !validSeat(seatIndex) || seats[seatIndex] == null
                || !seats[seatIndex].human()) {
            return false;
        }
        seats[seatIndex].setReady(!seats[seatIndex].ready());
        bump();
        return true;
    }

    public boolean setReady(int seatIndex, boolean ready) {
        if (phase != Phase.LOBBY || !validSeat(seatIndex) || seats[seatIndex] == null
                || !seats[seatIndex].human()) {
            return false;
        }
        seats[seatIndex].setReady(ready);
        bump();
        return true;
    }

    public boolean startMatch() {
        return startMatch(stateVersion);
    }

    public boolean startMatch(long expectedVersion) {
        if (phase != Phase.LOBBY || expectedVersion != stateVersion) {
            return false;
        }
        int occupied = 0;
        int humans = 0;
        for (SeatState s : seats) {
            if (s != null) {
                occupied++;
                if (s.human()) {
                    humans++;
                    if (!s.ready()) {
                        return false;
                    }
                }
            }
        }
        if (occupied < 2 || humans < 1) {
            return false;
        }
        goalCounter = 0;
        completedSpins = 0L;
        predictions.clear();
        int first = -1;
        for (int i = 0; i < MAX_SEATS; i++) {
            if (seats[i] != null) {
                seats[i].setNodeId(graph.startId());
                if (first < 0) {
                    first = i;
                }
            }
        }
        currentSeat = first;
        turnSeq = 1L;
        revealedRoll = 0;
        spinRevealed = false;
        pendingSteps = 0;
        pendingNextId = null;
        currentOptions = List.of();
        phase = Phase.TURN_READY;
        bump();
        emit(first, graph.startId(), "ゲームスタート！", 0L);
        return true;
    }

    // ---------------- turn actions (versioned) ----------------

    public boolean spinWheel() {
        return spinWheel(stateVersion, turnSeq);
    }

    public boolean spinWheel(long expectedVersion, long expectedTurnSeq) {
        if (!validTurn(expectedVersion, expectedTurnSeq) || phase != Phase.TURN_READY) {
            return false;
        }
        SeatState seat = seats[currentSeat];
        if (seat == null || seat.finished()) {
            return false;
        }
        internalSpinStart();
        return true;
    }

    /**
     * Reveals the roll for a spin started by {@link #spinWheel()}.
     * Transitions SPINNING -&gt; MOVING. The roll is generated here (and only
     * here), so a second spin call while SPINNING is rejected, never doubled.
     */
    public boolean finishSpinAnimation() {
        return finishSpinAnimation(stateVersion, turnSeq);
    }

    public boolean finishSpinAnimation(long expectedVersion, long expectedTurnSeq) {
        if (!validTurn(expectedVersion, expectedTurnSeq) || phase != Phase.SPINNING) {
            return false;
        }
        internalSpinReveal();
        return true;
    }

    /** Alias for {@link #spinWheel()}. */
    public boolean spin() {
        return spinWheel();
    }

    public boolean spin(long expectedVersion, long expectedTurnSeq) {
        return spinWheel(expectedVersion, expectedTurnSeq);
    }

    public boolean moveStep() {
        return moveStep(stateVersion, turnSeq);
    }

    public boolean moveStep(long expectedVersion, long expectedTurnSeq) {
        if (!validTurn(expectedVersion, expectedTurnSeq) || phase != Phase.MOVING) {
            return false;
        }
        internalMoveStep();
        return true;
    }

    public boolean chooseBranch(int optionIndex) {
        return chooseBranch(stateVersion, turnSeq, optionIndex);
    }

    public boolean chooseBranch(long expectedVersion, long expectedTurnSeq, int optionIndex) {
        if (!validTurn(expectedVersion, expectedTurnSeq) || phase != Phase.BRANCH_CHOICE) {
            return false;
        }
        BoardSpace here = currentSpace();
        if (here == null || optionIndex < 0 || optionIndex >= here.nextIds().size()) {
            return false;
        }
        internalChooseBranch(here.nextIds().get(optionIndex));
        return true;
    }

    public boolean chooseBranch(long expectedVersion, long expectedTurnSeq, String nextNodeId) {
        if (!validTurn(expectedVersion, expectedTurnSeq) || phase != Phase.BRANCH_CHOICE) {
            return false;
        }
        BoardSpace here = currentSpace();
        if (here == null || !here.nextIds().contains(nextNodeId)) {
            return false;
        }
        internalChooseBranch(nextNodeId);
        return true;
    }

    public boolean chooseCareer(JobType job) {
        return chooseCareer(stateVersion, turnSeq, job);
    }

    public boolean chooseCareer(long expectedVersion, long expectedTurnSeq, JobType job) {
        Objects.requireNonNull(job, "job");
        if (!validTurn(expectedVersion, expectedTurnSeq) || phase != Phase.CAREER_CHOICE) {
            return false;
        }
        internalChooseCareer(job);
        return true;
    }

    public boolean chooseOption(int optionIndex) {
        return chooseOption(stateVersion, turnSeq, optionIndex);
    }

    public boolean chooseOption(long expectedVersion, long expectedTurnSeq, int optionIndex) {
        if (!validTurn(expectedVersion, expectedTurnSeq)) {
            return false;
        }
        if (optionIndex < 0 || optionIndex >= currentOptions.size()) {
            return false;
        }
        if (phase == Phase.OPTION_CHOICE) {
            internalChooseOption(optionIndex);
            return true;
        }
        if (phase == Phase.PARTY_MINIGAME) {
            internalResolveParty(optionIndex);
            return true;
        }
        if (phase == Phase.CAREER_CHOICE) {
            // FLB1 CHOOSE_OPTION is unified: index maps to JobType.values()[index].
            internalChooseCareer(JobType.values()[optionIndex]);
            return true;
        }
        return false;
    }

    public boolean resolvePartyMinigame(int choiceIndex) {
        return resolvePartyMinigame(stateVersion, turnSeq, choiceIndex);
    }

    public boolean resolvePartyMinigame(long expectedVersion, long expectedTurnSeq, int choiceIndex) {
        if (!validTurn(expectedVersion, expectedTurnSeq) || phase != Phase.PARTY_MINIGAME) {
            return false;
        }
        if (choiceIndex < 0 || choiceIndex >= currentOptions.size()) {
            return false;
        }
        internalResolveParty(choiceIndex);
        return true;
    }

    /**
     * Plays the current seat's whole turn with the safe/steady auto policy
     * (shortest branch, keep-or-best job, decline speculation for humans;
     * personality policy for bots). Used by bots, timeouts and Monte-Carlo.
     */
    public boolean autoPlayCurrentTurn() {
        if (phase == Phase.LOBBY || phase == Phase.SETTLEMENT || currentSeat < 0) {
            return false;
        }
        autoCompleteCurrentTurn();
        return true;
    }

    /**
     * Advances the current seat by exactly one auto step (spin start, spin
     * reveal, one move step, or one choice resolution). Lets the Paper layer
     * animate Bot/forfeited turns step by step instead of teleporting.
     */
    public boolean stepAutoOnce() {
        if (phase == Phase.LOBBY || phase == Phase.SETTLEMENT || currentSeat < 0) {
            return false;
        }
        SeatState seat = seats[currentSeat];
        return autoStepInternal(seat != null && seat.forfeited() ? AutoPolicy.SAFE : AutoPolicy.NORMAL);
    }

    /** 25-second timeout: always the SAFE policy (index-0 safe branch, "skip" options). */
    public boolean handleTurnTimeout(long expectedTurnSeq) {
        if (expectedTurnSeq != turnSeq || phase == Phase.LOBBY || phase == Phase.SETTLEMENT
                || currentSeat < 0) {
            return false;
        }
        autoCompleteCurrentTurn(AutoPolicy.SAFE);
        return true;
    }

    // ---------------- goal prediction (High/Low) ----------------

    public boolean submitGoalPrediction(int seatIndex, HighLowGuess guess) {
        return submitGoalPrediction(seatIndex, guess, stateVersion);
    }

    public boolean submitGoalPrediction(int seatIndex, HighLowGuess guess, long expectedVersion) {
        return submitGoalPrediction(seatIndex, guess, expectedVersion, nextPredictionTargetTurnSeq());
    }

    /**
     * Explicit-target prediction. Rejects post-diction: a target turn whose
     * spin has already been revealed (or any target other than the next
     * unspun turn) is refused.
     */
    public boolean submitGoalPrediction(int seatIndex, HighLowGuess guess,
                                        long expectedVersion, long targetTurnSeq) {
        Objects.requireNonNull(guess, "guess");
        if (expectedVersion != stateVersion || !validSeat(seatIndex)) {
            return false;
        }
        if (phase == Phase.LOBBY || phase == Phase.SETTLEMENT) {
            return false;
        }
        SeatState seat = seats[seatIndex];
        if (seat == null || !seat.finished() || seat.forfeited()) {
            return false;
        }
        if (targetTurnSeq != nextPredictionTargetTurnSeq()) {
            return false;
        }
        if (predictions.containsKey(seatIndex)) {
            return false; // one prediction per finished seat per spin - no overwrite spam
        }
        predictions.put(seatIndex, new GoalPrediction(seatIndex, guess, targetTurnSeq));
        // Deliberately NO bump(): a finished player's prediction spam must
        // never invalidate the active player's versioned turn inputs.
        return true;
    }

    public long nextPredictionTargetTurnSeq() {
        return phase == Phase.TURN_READY ? turnSeq : turnSeq + 1L;
    }

    // ---------------- forfeit ----------------

    public boolean forfeitSeat(int seatIndex) {
        return forfeitSeat(seatIndex, stateVersion);
    }

    public boolean forfeitSeat(int seatIndex, long expectedVersion) {
        return forfeitSeats(java.util.List.of(seatIndex), expectedVersion);
    }

    public boolean forfeitSeats(java.util.Collection<Integer> seatIndices) {
        return forfeitSeats(seatIndices, stateVersion);
    }

    /**
     * Atomic multi-seat forfeit (e.g. simultaneous disconnects). All targets
     * are validated first; on success every target is marked forfeited and
     * the remaining-humans check / early settlement runs exactly once.
     * Bot seats are explicitly rejected.
     */
    public boolean forfeitSeats(java.util.Collection<Integer> seatIndices, long expectedVersion) {
        Objects.requireNonNull(seatIndices, "seatIndices");
        if (expectedVersion != stateVersion || seatIndices.isEmpty()) {
            return false;
        }
        if (phase == Phase.LOBBY || phase == Phase.SETTLEMENT) {
            return false;
        }
        Set<Integer> targets = new HashSet<>(seatIndices);
        if (targets.size() != seatIndices.size()) {
            return false;
        }
        for (Integer idx : targets) {
            if (idx == null || !validSeat(idx)) {
                return false;
            }
            SeatState s = seats[idx];
            if (s == null || !s.human() || s.forfeited() || s.finished()) {
                return false;
            }
        }
        boolean currentForfeited = targets.contains(currentSeat);
        int emitSeat = targets.stream().findFirst().orElse(currentSeat);
        for (Integer idx : targets) {
            SeatState s = seats[idx];
            s.setForfeited(true);
            emit(idx, s.nodeId(), "途中棄権（-$100,000）", -LifeGameSettlementMath.FORFEIT_DEDUCTION);
        }
        if (remainingActiveHumans() <= 1L) {
            // Close the current turn: discard every unconfirmed input and
            // settle from the fixed snapshot taken right now.
            earlySettle(emitSeat);
            return true;
        }
        if (currentForfeited) {
            clearPendingTurnState();
            advanceTurn();
        }
        bump();
        return true;
    }

    long remainingActiveHumans() {
        long c = 0L;
        for (SeatState s : seats) {
            if (s != null && s.human() && !s.forfeited()) {
                c++;
            }
        }
        return c;
    }

    // ---------------- internal turn machinery ----------------

    private void internalSpinStart() {
        SeatState seat = seats[currentSeat];
        phase = Phase.SPINNING;
        revealedRoll = 0;
        spinRevealed = false;
        lastMovedPath.clear();
        bump();
        emit(seat.seatIndex(), seat.nodeId(), "ルーレット回転開始", 0L);
    }

    private void internalSpinReveal() {
        SeatState seat = seats[currentSeat];
        int roll = random.nextInt(10) + 1;
        revealedRoll = roll;
        spinRevealed = true;
        completedSpins++;
        // Evaluate only predictions targeting THIS turn; expire stale ones,
        // keep future ones (submitted during this turn for the next spin).
        if (!predictions.isEmpty()) {
            Iterator<Map.Entry<Integer, GoalPrediction>> it = predictions.entrySet().iterator();
            while (it.hasNext()) {
                GoalPrediction p = it.next().getValue();
                if (p.targetTurnSeq() < turnSeq) {
                    it.remove();
                    continue;
                }
                if (p.targetTurnSeq() > turnSeq) {
                    continue;
                }
                it.remove();
                SeatState ps = validSeat(p.seatIndex()) ? seats[p.seatIndex()] : null;
                if (ps != null && ps.finished() && p.wins(roll)) {
                    applyCash(ps, GOAL_PREDICTION_REWARD);
                    emit(ps.seatIndex(), ps.nodeId(),
                            "ゴール後予想的中（" + p.guess().displayName() + "）+$5,000", GOAL_PREDICTION_REWARD);
                }
            }
        }
        pendingSteps = roll;
        phase = Phase.MOVING;
        bump();
        emit(seat.seatIndex(), seat.nodeId(), "ルーレット " + roll + " マス進む", 0L);
    }

    private void internalMoveStep() {
        SeatState seat = seats[currentSeat];
        BoardSpace here = graph.space(seat.nodeId());
        if (pendingNextId == null && here != null && here.isBranch()) {
            phase = Phase.BRANCH_CHOICE;
            currentOptions = branchOptions(here);
            bump();
            return;
        }
        String nextId = pendingNextId != null ? pendingNextId : here.nextIds().get(0);
        pendingNextId = null;
        seat.setNodeId(nextId);
        BoardSpace landed = graph.space(nextId);
        lastMovedPath.add(nextId);
        pendingSteps--;
        bump();
        if (landed == null) {
            if (pendingSteps <= 0) {
                arrive(seat, landed);
            } else {
                phase = Phase.MOVING;
            }
            return;
        }
        // Training tuition is charged on pass (or exact landing) - no free rides.
        if (landed.hasTag(SpaceTag.TRAINING)) {
            seat.setTrained(true);
            applyCash(seat, -landed.amount());
            emit(seat.seatIndex(), landed.id(), landed.label() + " -$" + landed.amount(), -landed.amount());
        }
        // Payday pays on pass as well as on exact landing (arrive() does not re-pay).
        if (landed.kind() == SpaceKind.PAYDAY) {
            paySalary(seat, landed);
        }
        if (landed.kind() == SpaceKind.GOAL) {
            finishSeat(seat, landed);
            return;
        }
        // Life stops force a halt even when stepped onto mid-move.
        if (landed.kind() == SpaceKind.JOB_STOP || landed.kind() == SpaceKind.MARRIAGE_STOP) {
            pendingSteps = 0;
            arrive(seat, landed);
            return;
        }
        if (pendingSteps <= 0) {
            arrive(seat, landed);
        } else {
            phase = Phase.MOVING;
        }
    }

    private void paySalary(SeatState seat, BoardSpace space) {
        long salary = seat.job().salaryFor(seat.jobRank())
                + (long) seat.childCount() * CHILD_ALLOWANCE
                + (seat.job() == JobType.ENCHANT_BLACKSMITH ? BLACKSMITH_FORGE_BONUS : 0L);
        applyCash(seat, salary);
        emit(seat.seatIndex(), space.id(), "給料日 +" + salary, salary);
    }

    private void internalChooseBranch(String nextId) {
        pendingNextId = nextId;
        currentOptions = List.of();
        phase = Phase.MOVING;
        bump();
    }

    private void arrive(SeatState seat, BoardSpace space) {
        if (space == null) {
            endTurnAdvance();
            return;
        }
        switch (space.kind()) {
            case START -> endTurnAdvance();
            case INCOME -> {
                long delta = space.amount();
                if (space.hasTag(SpaceTag.FISHING)) {
                    if (seat.job() == JobType.LEGENDARY_FISHER) {
                        delta += FISHER_BONUS;
                    }
                    if (seat.hasPet(PetType.GOLDEN_FUGU)) {
                        delta += 2_000L;
                    }
                }
                applyCash(seat, delta);
                emit(seat.seatIndex(), space.id(), space.label() + " +" + delta, delta);
                endTurnAdvance();
            }
            case EXPENSE -> {
                // TRAINING tuition was already charged in internalMoveStep (pass or land).
                long delta = space.hasTag(SpaceTag.TRAINING) ? 0L
                        : (seat.job() == JobType.ENCHANT_BLACKSMITH && space.hasTag(SpaceTag.ACCIDENT))
                                ? 0L : -space.amount();
                applyCash(seat, delta);
                emit(seat.seatIndex(), space.id(), space.label() + " " + delta, delta);
                endTurnAdvance();
            }
            case PAYDAY -> {
                // Salary was already paid in internalMoveStep (pass or land) - never twice.
                endTurnAdvance();
            }
            case JOB_STOP -> {
                phase = Phase.CAREER_CHOICE;
                currentOptions = careerOptions(seat);
                bump();
            }
            case MARRIAGE_STOP -> {
                phase = Phase.OPTION_CHOICE;
                currentOptions = List.of(
                        new OptionDef(0, "marry", "結婚する"),
                        new OptionDef(1, "skip", "見送る"));
                bump();
            }
            case FAMILY_PET -> {
                phase = Phase.OPTION_CHOICE;
                currentOptions = familyOptions(seat);
                bump();
            }
            case PROPERTY_RELIC -> {
                phase = Phase.OPTION_CHOICE;
                boolean hasRelic = seat.properties().stream().anyMatch(PropertyAsset::relic);
                if (space.hasTag(SpaceTag.RELIC_APPRAISE) && hasRelic) {
                    currentOptions = List.of(
                            new OptionDef(0, "appraise", "保有遺物を鑑定する（査定1.5倍）"),
                            new OptionDef(1, "buy", "購入する $" + space.optionPrice()),
                            new OptionDef(2, "skip", "見送る"));
                } else {
                    currentOptions = List.of(
                            new OptionDef(0, "buy", "購入する $" + space.optionPrice()),
                            new OptionDef(1, "skip", "見送る"));
                }
                bump();
            }
            case STOCK_MARKET -> {
                phase = Phase.OPTION_CHOICE;
                currentOptions = List.of(
                        new OptionDef(0, "trade", "株で勝負する"),
                        new OptionDef(1, "skip", "見送る"));
                bump();
            }
            case RAID_EVENT -> {
                phase = Phase.OPTION_CHOICE;
                currentOptions = List.of(
                        new OptionDef(0, "challenge", "レイドに挑戦する"),
                        new OptionDef(1, "skip", "回避する"));
                bump();
            }
            case CAREER_PROMOTE -> {
                if (seat.job() == JobType.FREETER) {
                    // Freeter scout rule: any guild/career stop offers a job.
                    phase = Phase.CAREER_CHOICE;
                    currentOptions = careerOptions(seat);
                } else {
                    phase = Phase.OPTION_CHOICE;
                    currentOptions = List.of(
                            new OptionDef(0, "exam", "昇格試験を受ける"),
                            new OptionDef(1, "skip", "見送る"));
                }
                bump();
            }
            case PARTY_MINIGAME -> {
                phase = Phase.PARTY_MINIGAME;
                currentOptions = partyOptions(space);
                bump();
            }
            case BRANCH_STOP -> endTurnAdvance();
            case GOAL -> finishSeat(seat, space);
        }
    }

    private void internalChooseCareer(JobType job) {
        SeatState seat = seats[currentSeat];
        if (job != seat.job()) {
            JobRank rank = job == JobType.FREETER ? JobRank.APPRENTICE
                    : (seat.trained() ? JobRank.SKILLED : JobRank.APPRENTICE);
            seat.setJob(job, rank);
            seat.setTrained(false);
        }
        emit(seat.seatIndex(), seat.nodeId(),
                "職業選択: " + job.displayName() + "（" + seat.jobRank().displayName() + "）", 0L);
        currentOptions = List.of();
        endTurnAdvance();
    }

    private void internalChooseOption(int optionIndex) {
        SeatState seat = seats[currentSeat];
        BoardSpace space = currentSpace();
        String id = currentOptions.get(optionIndex).id();
        currentOptions = List.of();
        switch (space == null ? SpaceKind.INCOME : space.kind()) {
            case MARRIAGE_STOP -> resolveMarriage(seat, id);
            case FAMILY_PET -> resolveFamily(seat, id);
            case PROPERTY_RELIC -> resolveProperty(seat, space, id);
            case STOCK_MARKET -> resolveStock(seat, space, id);
            case RAID_EVENT -> resolveRaid(seat, space, id);
            case CAREER_PROMOTE -> resolveExam(seat, id);
            default -> {
                // no-op
            }
        }
        endTurnAdvance();
    }

    private void resolveMarriage(SeatState seat, String id) {
        if (!"marry".equals(id) || seat.hasPartner()) {
            emit(seat.seatIndex(), seat.nodeId(), "結婚は見送った", 0L);
            return;
        }
        boolean granted = grantPartnerPinInternal(seat);
        if (!granted) {
            emit(seat.seatIndex(), seat.nodeId(), "ピン満杯で結婚できなかった", 0L);
            return;
        }
        int giftRoll = random.nextInt(10) + 1;
        long gift = (giftRoll % 2 == 0) ? 10_000L : 5_000L;
        long received = 0L;
        for (SeatState other : occupiedSeats()) {
            if (other.seatIndex() != seat.seatIndex()) {
                transfer(other, seat, gift);
                received += gift;
            }
        }
        // Chef catering (unified): every chef seated collects $5,000 from
        // every other seated player at a wedding. A chef marrying collects
        // from all others; a non-chef marrying pays every seated chef.
        for (SeatState chef : occupiedSeats()) {
            if (chef.job() != JobType.THREE_STAR_CHEF) {
                continue;
            }
            for (SeatState other : occupiedSeats()) {
                if (other.seatIndex() != chef.seatIndex()) {
                    transfer(other, chef, CHEF_CATERING_FEE);
                    if (chef.seatIndex() == seat.seatIndex()) {
                        received += CHEF_CATERING_FEE;
                    } else if (other.seatIndex() == seat.seatIndex()) {
                        received -= CHEF_CATERING_FEE;
                    }
                }
            }
        }
        emit(seat.seatIndex(), seat.nodeId(), "結婚！ご祝儀 +" + received, received);
    }

    private void resolveFamily(SeatState seat, String id) {
        if ("pet".equals(id)) {
            PetType pet = PetType.values()[random.nextInt(PetType.values().length)];
            if (grantPetPinInternal(seat, pet)) {
                emit(seat.seatIndex(), seat.nodeId(), "ペット迎え入れ: " + pet.displayName(), 0L);
            }
        } else if ("child".equals(id)) {
            if (grantChildPinInternal(seat)) {
                emit(seat.seatIndex(), seat.nodeId(), "子ども誕生！", 0L);
            }
        } else {
            emit(seat.seatIndex(), seat.nodeId(), "家族イベントは見送った", 0L);
        }
    }

    private void resolveProperty(SeatState seat, BoardSpace space, String id) {
        if ("appraise".equals(id)) {
            if (seat.appraiseRelics()) {
                emit(seat.seatIndex(), space.id(), "保有遺物の査定が1.5倍になった", 0L);
            }
            return;
        }
        if (!"buy".equals(id)) {
            emit(seat.seatIndex(), seat.nodeId(), "購入は見送った", 0L);
            return;
        }
        applyCash(seat, -space.optionPrice());
        seat.addProperty(new PropertyAsset(space.label(), space.optionPrice(),
                space.optionValue(), space.relicSpace()));
        emit(seat.seatIndex(), space.id(), space.label() + "購入 -$" + space.optionPrice(),
                -space.optionPrice());
    }

    private void resolveStock(SeatState seat, BoardSpace space, String id) {
        if (!"trade".equals(id)) {
            emit(seat.seatIndex(), seat.nodeId(), "株は見送った", 0L);
            return;
        }
        long base = space.amount();
        if (random.nextInt(2) == 0) {
            long profit = seat.job() == JobType.MARKET_TRADER ? base * 2L : base;
            if (seat.hasPet(PetType.MINI_DRAGON)) {
                profit += 3_000L;
            }
            applyCash(seat, profit);
            emit(seat.seatIndex(), space.id(), "株の配当 +" + profit, profit);
        } else {
            long loss = seat.job() == JobType.MARKET_TRADER ? base * 3L / 2L : base;
            applyCash(seat, -loss);
            emit(seat.seatIndex(), space.id(), "株の損失 -" + loss, -loss);
        }
    }

    private void resolveRaid(SeatState seat, BoardSpace space, String id) {
        if (!"challenge".equals(id)) {
            emit(seat.seatIndex(), seat.nodeId(), "レイドは回避した", 0L);
            return;
        }
        int roll = random.nextInt(10) + 1;
        int effective = roll + (seat.job() == JobType.ABYSS_RAID_EXPLORER ? 2 : 0)
                + (seat.hasPet(PetType.WOLF_PUP) ? 1 : 0);
        if (effective >= 7) {
            long reward = space.amount();
            if (seat.job() == JobType.SLAYER_HUNTER) {
                reward *= 2L;
            }
            applyCash(seat, reward);
            emit(seat.seatIndex(), space.id(), "レイド討伐成功 +" + reward, reward);
        } else {
            long cost = seat.job() == JobType.SLAYER_HUNTER ? 5_000L : 10_000L;
            applyCash(seat, -cost);
            emit(seat.seatIndex(), space.id(), "レイド敗北 治療費 -" + cost, -cost);
        }
    }

    private void resolveExam(SeatState seat, String id) {
        if (!"exam".equals(id) || seat.jobRank() == JobRank.MASTER) {
            emit(seat.seatIndex(), seat.nodeId(), "昇格試験は見送った", 0L);
            return;
        }
        int roll = random.nextInt(10) + 1 + (seat.hasPet(PetType.CAT_KITTEN) ? 2 : 0);
        if (roll >= 4) {
            seat.setJob(seat.job(), seat.jobRank().next());
            emit(seat.seatIndex(), seat.nodeId(), "昇格合格！ランク: " + seat.jobRank().displayName(), 0L);
        } else {
            emit(seat.seatIndex(), seat.nodeId(), "昇格試験は不合格だった", 0L);
        }
    }

    private void internalResolveParty(int choiceIndex) {
        SeatState active = seats[currentSeat];
        BoardSpace space = currentSpace();
        PartyMinigameKind kind = space == null ? null : space.partyKind();
        currentOptions = List.of();
        if (kind == null) {
            endTurnAdvance();
            return;
        }
        switch (kind) {
            case CHINCHIRO_ONE_ROLL -> resolveChinchiro(active);
            case BLACK_MARKET_AUCTION -> resolveAuction(active, choiceIndex);
            case NABURA_FISHING -> resolveFishing(active);
            case BOSS_RAID_COOP -> resolveCoopRaid(active);
        }
        endTurnAdvance();
    }

    private void resolveChinchiro(SeatState active) {
        List<SeatState> party = occupiedSeats();
        Map<Integer, Integer> effRolls = new LinkedHashMap<>();
        for (SeatState s : party) {
            int r = random.nextInt(10) + 1;
            // Dealer parent bonus: a dealer's roll counts +2.
            if (s.job() == JobType.LOUNGE_DEALER) {
                r += 2;
            }
            effRolls.put(s.seatIndex(), r);
        }
        int best = effRolls.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        List<SeatState> winners = new ArrayList<>();
        List<SeatState> losers = new ArrayList<>();
        for (SeatState s : party) {
            if (effRolls.get(s.seatIndex()) >= best) {
                winners.add(s);
            } else {
                losers.add(s);
            }
        }
        payWinnersSplit(losers, winners, 5_000L);
        // Dealer loser fee: only actual losers pay, to EVERY dealer seat.
        for (SeatState dealer : party) {
            if (dealer.job() != JobType.LOUNGE_DEALER) {
                continue;
            }
            for (SeatState loser : losers) {
                if (loser.seatIndex() != dealer.seatIndex()) {
                    transfer(loser, dealer, DEALER_FEE);
                }
            }
        }
        emit(active.seatIndex(), active.nodeId(),
                "一斉チンチロ 最高は " + winners.stream().map(w -> w.seatIndex() + "番").reduce((a, b) -> a + "," + b).orElse("-")
                        + " (" + best + ")", 0L);
    }

    /** Each loser pays {@code perLoser} in total, split across tied winners (exact sum). */
    private void payWinnersSplit(List<SeatState> losers, List<SeatState> winners, long perLoser) {
        if (winners.isEmpty()) {
            return;
        }
        long share = perLoser / winners.size();
        long remainder = perLoser % winners.size();
        for (SeatState loser : losers) {
            for (int i = 0; i < winners.size(); i++) {
                long pay = share + (i < remainder ? 1L : 0L);
                transfer(loser, winners.get(i), pay);
            }
        }
    }

    private void resolveAuction(SeatState active, int choiceIndex) {
        // Active-bidder auction (spec clarified on the space tooltip):
        // only the turn player bids; the others watch the result.
        if (choiceIndex >= 3) {
            emit(active.seatIndex(), active.nodeId(), "闇市競りは見送った", 0L);
            return;
        }
        long bid = 10_000L * (choiceIndex + 1L);
        applyCash(active, -bid);
        int threshold = choiceIndex == 0 ? 8 : (choiceIndex == 1 ? 6 : 4);
        int roll = random.nextInt(10) + 1;
        if (roll >= threshold) {
            // Success: no dealer fee is charged to a winning bidder.
            active.addProperty(new PropertyAsset("闇市遺物", bid, 45_000L, true));
            emit(active.seatIndex(), active.nodeId(), "闇市競り落札！遺物ゲット", -bid);
        } else {
            // Failure only: every dealer seat collects the $8,000 fee from the loser.
            long fees = 0L;
            for (SeatState dealer : occupiedSeats()) {
                if (dealer.job() == JobType.LOUNGE_DEALER && dealer.seatIndex() != active.seatIndex()) {
                    transfer(active, dealer, DEALER_FEE);
                    fees += DEALER_FEE;
                }
            }
            emit(active.seatIndex(), active.nodeId(), "闇市競り失敗 -$" + (bid + fees), -(bid + fees));
        }
    }

    private void resolveFishing(SeatState active) {
        List<SeatState> party = occupiedSeats();
        Map<Integer, Integer> effRolls = new LinkedHashMap<>();
        for (SeatState s : party) {
            int r = random.nextInt(10) + 1;
            if (s.job() == JobType.LEGENDARY_FISHER) {
                r += 3;
            }
            effRolls.put(s.seatIndex(), r);
        }
        int best = effRolls.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        List<SeatState> winners = new ArrayList<>();
        List<SeatState> losers = new ArrayList<>();
        for (SeatState s : party) {
            if (effRolls.get(s.seatIndex()) >= best) {
                winners.add(s);
            } else {
                losers.add(s);
            }
        }
        payWinnersSplit(losers, winners, 5_000L);
        for (SeatState w : winners) {
            if (w.job() == JobType.LEGENDARY_FISHER) {
                applyCash(w, FISHER_BONUS);
            }
        }
        emit(active.seatIndex(), active.nodeId(),
                "ナブラ釣り 最高は " + winners.stream().map(w -> w.seatIndex() + "番").reduce((a, b) -> a + "," + b).orElse("-"), 0L);
    }

    private void resolveCoopRaid(SeatState active) {
        List<SeatState> party = occupiedSeats();
        int sum = 0;
        for (SeatState s : party) {
            int r = random.nextInt(10) + 1;
            if (s.job() == JobType.ABYSS_RAID_EXPLORER) {
                r += 2;
            }
            sum += r;
        }
        int target = 5 * party.size();
        if (sum >= target) {
            for (SeatState s : party) {
                long reward = s.job() == JobType.SLAYER_HUNTER ? 20_000L : 10_000L;
                applyCash(s, reward);
            }
            emit(active.seatIndex(), active.nodeId(), "協力レイド成功！全員賞金", 10_000L);
        } else {
            for (SeatState s : party) {
                long cost = s.job() == JobType.SLAYER_HUNTER ? 2_500L : 5_000L;
                applyCash(s, -cost);
            }
            emit(active.seatIndex(), active.nodeId(), "協力レイド失敗", -5_000L);
        }
    }

    private void finishSeat(SeatState seat, BoardSpace space) {
        pendingSteps = 0;
        if (seat.forfeited()) {
            // Forfeited seats finish outside the prize ranking: no rank consumed, no prize.
            seat.setFinished(true);
            seat.setGoalRank(0);
            seat.setGoalPrize(0L);
            bump();
            emit(seat.seatIndex(), space.id(), "ゴール（棄権席・賞金対象外）", 0L);
            advanceTurn();
            return;
        }
        goalCounter++;
        long prize = LifeGameBoardCatalog.goalPrizeForRank(goalCounter);
        seat.setFinished(true);
        seat.setGoalRank(goalCounter);
        seat.setGoalPrize(prize);
        bump();
        emit(seat.seatIndex(), space.id(), "ゴール！ " + goalCounter + "着 賞金$" + prize, prize);
        advanceTurn();
    }

    private void endTurnAdvance() {
        currentOptions = List.of();
        advanceTurn();
    }

    private void advanceTurn() {
        int next = -1;
        for (int offset = 1; offset <= MAX_SEATS; offset++) {
            int idx = Math.floorMod(currentSeat + offset, MAX_SEATS);
            SeatState s = seats[idx];
            if (s != null && !s.finished()) {
                next = idx;
                break;
            }
        }
        if (next < 0) {
            settleNormal(currentSeat);
            return;
        }
        currentSeat = next;
        turnSeq++;
        revealedRoll = 0;
        spinRevealed = false;
        pendingSteps = 0;
        pendingNextId = null;
        currentOptions = List.of();
        phase = Phase.TURN_READY;
        bump();
        if (seats[currentSeat].forfeited() && !drivingForfeitAuto) {
            // Iteratively drive forfeited seats with the SAFE policy (no
            // recursion even when only forfeited seats remain unfinished).
            drivingForfeitAuto = true;
            try {
                int guard = 0;
                while (phase != Phase.SETTLEMENT && phase != Phase.LOBBY && currentSeat >= 0
                        && seats[currentSeat] != null && seats[currentSeat].forfeited()
                        && !seats[currentSeat].finished()) {
                    autoCompleteCurrentTurn(AutoPolicy.SAFE);
                    if (++guard > 10_000) {
                        break;
                    }
                }
            } finally {
                drivingForfeitAuto = false;
            }
        }
    }

    private void clearPendingTurnState() {
        revealedRoll = 0;
        spinRevealed = false;
        pendingSteps = 0;
        pendingNextId = null;
        currentOptions = List.of();
        // Discard predictions targeting the discarded (current) turn.
        predictions.entrySet().removeIf(e -> e.getValue().targetTurnSeq() <= turnSeq);
    }

    private void autoCompleteCurrentTurn() {
        SeatState seat = currentSeat >= 0 ? seats[currentSeat] : null;
        autoCompleteCurrentTurn(seat != null && seat.forfeited() ? AutoPolicy.SAFE : AutoPolicy.NORMAL);
    }

    private void autoCompleteCurrentTurn(AutoPolicy policy) {
        long seqAtStart = turnSeq;
        for (int guard = 0; guard < 10_000; guard++) {
            if (phase == Phase.LOBBY || phase == Phase.SETTLEMENT || currentSeat < 0) {
                return;
            }
            if (turnSeq != seqAtStart) {
                return;
            }
            if (!autoStepInternal(policy)) {
                return;
            }
        }
    }

    private boolean autoStepInternal(AutoPolicy policy) {
        if (phase == Phase.LOBBY || phase == Phase.SETTLEMENT || currentSeat < 0) {
            return false;
        }
        SeatState seat = seats[currentSeat];
        if (seat == null || seat.finished()) {
            return false;
        }
        boolean safe = policy == AutoPolicy.SAFE || seat.forfeited();
        switch (phase) {
            case TURN_READY -> internalSpinStart();
            case SPINNING -> internalSpinReveal();
            case MOVING -> internalMoveStep();
            case BRANCH_CHOICE -> internalChooseBranch(safe ? safeBranchNextId() : autoBranchNextId());
            case CAREER_CHOICE -> internalChooseCareer(safe ? seat.job() : autoCareerChoice(seat));
            case OPTION_CHOICE -> internalChooseOption(safe ? safeOptionIndex() : autoOptionIndex());
            case PARTY_MINIGAME -> {
                if (seat.forfeited()) {
                    currentOptions = List.of();
                    emit(seat.seatIndex(), seat.nodeId(), "棄権席はミニイベントを欠席した", 0L);
                    endTurnAdvance();
                } else {
                    internalResolveParty(safe ? safePartyChoice() : autoPartyChoice());
                }
            }
            case LOBBY, SETTLEMENT -> {
                return false;
            }
        }
        return true;
    }

    /** Safe-side branch: catalogs unify the safe lane at branch index 0. */
    public String safeBranchNextId() {
        BoardSpace here = currentSpace();
        return here == null || here.nextIds().isEmpty() ? null : here.nextIds().get(0);
    }

    private int safeOptionIndex() {
        int idx = indexOfOptionId("skip");
        return idx >= 0 ? idx : 0;
    }

    private int safePartyChoice() {
        int idx = indexOfOptionId("skip");
        return idx >= 0 ? idx : 0;
    }

    // ---------------- auto policies (bots + safe defaults) ----------------

    private BotPersonality personalityOf(SeatState seat) {
        return seat.botPersonality() != null ? seat.botPersonality() : BotPersonality.STEADY;
    }

    public String autoBranchNextId() {
        SeatState seat = seats[currentSeat];
        BoardSpace here = currentSpace();
        if (here == null || here.nextIds().size() < 2) {
            return here == null ? null : here.nextIds().get(0);
        }
        BotPersonality p = personalityOf(seat);
        String first = here.nextIds().get(0);
        String second = here.nextIds().get(1);
        if (p == BotPersonality.RAIDER) {
            if (routeHasRaid(first, second)) {
                return first;
            }
            if (routeHasRaid(second, first)) {
                return second;
            }
            return shortestNext(here);
        }
        if (p == BotPersonality.GAMBLER) {
            long score1 = routeScore(first);
            long score2 = routeScore(second);
            if (score1 == score2) {
                return shortestNext(here);
            }
            return score1 > score2 ? first : second;
        }
        return shortestNext(here);
    }

    private String shortestNext(BoardSpace here) {
        String best = here.nextIds().get(0);
        int bestDist = distToGoal.getOrDefault(best, Integer.MAX_VALUE);
        for (int i = 1; i < here.nextIds().size(); i++) {
            String cand = here.nextIds().get(i);
            int d = distToGoal.getOrDefault(cand, Integer.MAX_VALUE);
            if (d < bestDist) {
                bestDist = d;
                best = cand;
            }
        }
        return best;
    }

    private List<BoardSpace> routeSegment(String nextId) {
        List<BoardSpace> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        BoardSpace cur = graph.space(nextId);
        while (cur != null && seen.add(cur.id())) {
            out.add(cur);
            if (cur.nextIds().size() != 1 || cur.kind() == SpaceKind.GOAL) {
                break;
            }
            cur = graph.space(cur.nextIds().get(0));
        }
        return out;
    }

    private boolean routeHasRaid(String nextId, String otherNextId) {
        for (BoardSpace s : routeSegment(nextId)) {
            if (s.kind() == SpaceKind.RAID_EVENT || s.relicSpace()) {
                return true;
            }
            if (s.id().equals(otherNextId)) {
                break;
            }
        }
        return false;
    }

    private long routeScore(String nextId) {
        long score = 0L;
        for (BoardSpace s : routeSegment(nextId)) {
            score += signedAmount(s);
        }
        return score;
    }

    private static long signedAmount(BoardSpace s) {
        return switch (s.kind()) {
            case INCOME, RAID_EVENT, STOCK_MARKET -> s.amount();
            case EXPENSE -> -s.amount();
            case PROPERTY_RELIC -> s.optionValue() - s.optionPrice();
            default -> 0L;
        };
    }

    public JobType autoCareerChoice(SeatState seat) {
        BotPersonality p = personalityOf(seat);
        if (p == BotPersonality.GAMBLER) {
            return JobType.ABYSS_RAID_EXPLORER;
        }
        if (p == BotPersonality.RAIDER) {
            return seat.job() == JobType.FREETER ? JobType.SLAYER_HUNTER : seat.job();
        }
        // STEADY (and human safe default): keep non-freeter job; freeter takes best-paid job.
        if (seat.job() != JobType.FREETER) {
            return seat.job();
        }
        JobRank achievable = seat.trained() ? JobRank.SKILLED : JobRank.APPRENTICE;
        JobType best = JobType.SLAYER_HUNTER;
        long bestSalary = -1L;
        for (JobType j : JobType.values()) {
            if (j == JobType.FREETER) {
                continue;
            }
            long sal = j.salaryFor(achievable);
            if (sal > bestSalary) {
                bestSalary = sal;
                best = j;
            }
        }
        return best;
    }

    public int autoOptionIndex() {
        SeatState seat = seats[currentSeat];
        BoardSpace space = currentSpace();
        BotPersonality p = personalityOf(seat);
        if (space == null) {
            return 0;
        }
        String wanted = switch (space.kind()) {
            case MARRIAGE_STOP -> seat.hasPartner() ? "skip" : "marry";
            case FAMILY_PET -> autoFamilyOptionId(seat, p);
            case PROPERTY_RELIC -> autoPropertyChoice(seat, space, p);
            case STOCK_MARKET -> (p == BotPersonality.STEADY) ? "skip" : "trade";
            case RAID_EVENT -> autoRaidChoice(seat, p);
            case CAREER_PROMOTE -> seat.jobRank() == JobRank.MASTER ? "skip" : "exam";
            default -> "skip";
        };
        int idx = indexOfOptionId(wanted);
        return idx >= 0 ? idx : 0;
    }

    private String autoFamilyOptionId(SeatState seat, BotPersonality p) {
        boolean canPet = indexOfOptionId("pet") >= 0;
        boolean canChild = indexOfOptionId("child") >= 0;
        if (p == BotPersonality.STEADY) {
            if (canChild) {
                return "child";
            }
            return canPet ? "pet" : "skip";
        }
        if (canPet) {
            return "pet";
        }
        return canChild ? "child" : "skip";
    }

    private String autoPropertyChoice(SeatState seat, BoardSpace space, BotPersonality p) {
        return switch (p) {
            case GAMBLER -> "buy";
            case RAIDER -> space.relicSpace() ? "buy" : (seat.cash() >= space.optionPrice() ? "buy" : "skip");
            case STEADY -> seat.cash() >= space.optionPrice() * 2L ? "buy" : "skip";
        };
    }

    private String autoRaidChoice(SeatState seat, BotPersonality p) {
        return switch (p) {
            case GAMBLER, RAIDER -> "challenge";
            case STEADY -> (seat.job() == JobType.SLAYER_HUNTER
                    || seat.job() == JobType.ABYSS_RAID_EXPLORER
                    || seat.cash() > 30_000L) ? "challenge" : "skip";
        };
    }

    public int autoPartyChoice() {
        SeatState seat = seats[currentSeat];
        BoardSpace space = currentSpace();
        if (space == null || space.partyKind() != PartyMinigameKind.BLACK_MARKET_AUCTION) {
            return 0;
        }
        return switch (personalityOf(seat)) {
            case STEADY -> 0;
            case RAIDER -> 1;
            case GAMBLER -> 2;
        };
    }

    private int indexOfOptionId(String id) {
        for (OptionDef o : currentOptions) {
            if (o.id().equals(id)) {
                return o.index();
            }
        }
        return -1;
    }

    // ---------------- options builders ----------------

    private List<OptionDef> branchOptions(BoardSpace here) {
        List<OptionDef> out = new ArrayList<>();
        for (int i = 0; i < here.nextIds().size(); i++) {
            BoardSpace n = graph.space(here.nextIds().get(i));
            out.add(new OptionDef(i, n.id(), n.label()));
        }
        return out;
    }

    private List<OptionDef> careerOptions(SeatState seat) {
        List<OptionDef> out = new ArrayList<>();
        JobRank achievable = seat.trained() ? JobRank.SKILLED : JobRank.APPRENTICE;
        int i = 0;
        for (JobType j : JobType.values()) {
            JobRank shown = j == seat.job() ? seat.jobRank() : achievable;
            if (j == JobType.FREETER) {
                shown = JobRank.APPRENTICE;
            }
            out.add(new OptionDef(i++, j.name(),
                    j.displayName() + " $" + j.salaryFor(shown) + "（" + shown.displayName() + "）"));
        }
        return out;
    }

    private List<OptionDef> familyOptions(SeatState seat) {
        List<OptionDef> out = new ArrayList<>();
        int i = 0;
        if (seat.pets().size() < SeatState.MAX_PETS && seat.totalPins() < SeatState.MAX_PINS) {
            out.add(new OptionDef(i++, "pet", "ペットを迎える"));
        }
        if (seat.childCount() < SeatState.MAX_CHILDREN && seat.totalPins() < SeatState.MAX_PINS) {
            out.add(new OptionDef(i++, "child", "子どもを迎える"));
        }
        out.add(new OptionDef(i, "skip", "見送る"));
        return out;
    }

    private List<OptionDef> partyOptions(BoardSpace space) {
        if (space.partyKind() == PartyMinigameKind.BLACK_MARKET_AUCTION) {
            return List.of(
                    new OptionDef(0, "bid1", "入札 $10,000"),
                    new OptionDef(1, "bid2", "入札 $20,000"),
                    new OptionDef(2, "bid3", "入札 $30,000"),
                    new OptionDef(3, "skip", "見送る"));
        }
        return List.of(new OptionDef(0, "join", "参加する"));
    }

    // ---------------- settlement ----------------

    private void settleNormal(int emitSeat) {
        settlementSnapshot = LifeGameSettlementMath.fromSeats(occupiedSeats());
        settlementPlan = LifeGameSettlementMath.plan(settlementSnapshot, tier);
        predictions.clear();
        currentOptions = List.of();
        phase = Phase.SETTLEMENT;
        bump();
        emit(emitSeat, graph.goalId(), "全員ゴール！決算開始", 0L);
    }

    private void earlySettle(int emitSeat) {
        clearPendingTurnState();
        settlementSnapshot = LifeGameSettlementMath.fromSeats(occupiedSeats());
        settlementPlan = LifeGameSettlementMath.plan(settlementSnapshot, tier);
        predictions.clear();
        phase = Phase.SETTLEMENT;
        bump();
        emit(emitSeat, seats[emitSeat] == null ? graph.startId() : seats[emitSeat].nodeId(),
                "残存人数確定のため早期決着（固定スナップショット）", 0L);
    }

    // ---------------- cash / pins helpers ----------------

    private void applyCash(SeatState seat, long delta) {
        if (delta >= 0L) {
            seat.adjustCash(delta);
            return;
        }
        long after = seat.cash() + delta;
        if (after >= 0L) {
            seat.adjustCash(delta);
            return;
        }
        long deficit = -after;
        long notes = (deficit + PROMISSORY_NOTE_VALUE - 1L) / PROMISSORY_NOTE_VALUE;
        seat.adjustCash(delta + notes * PROMISSORY_NOTE_VALUE);
        seat.addNotes((int) notes);
    }

    private void transfer(SeatState from, SeatState to, long amount) {
        if (amount <= 0L || from == to) {
            return;
        }
        applyCash(from, -amount);
        applyCash(to, amount);
    }

    boolean grantPartnerPinInternal(SeatState seat) {
        return seat.grantPartner();
    }

    boolean grantChildPinInternal(SeatState seat) {
        return seat.grantChild();
    }

    boolean grantPetPinInternal(SeatState seat, PetType pet) {
        return seat.grantPet(pet);
    }

    // ---------------- misc helpers / getters ----------------

    private boolean validSeat(int idx) {
        return idx >= 0 && idx < MAX_SEATS;
    }

    private boolean validTurn(long expectedVersion, long expectedTurnSeq) {
        return expectedVersion == stateVersion && expectedTurnSeq == turnSeq && currentSeat >= 0;
    }

    private void bump() {
        stateVersion++;
    }

    private void emit(int seatIndex, String spaceId, String message, long cashDelta) {
        eventSeq++;
        lastEvent = new EventSnapshot(eventSeq, seatIndex, spaceId == null ? "" : spaceId,
                message, cashDelta, phase);
        eventBuffer.add(lastEvent);
        while (eventBuffer.size() > 4_096) {
            eventBuffer.remove(0);
        }
    }

    /** Returns all events accumulated since the last drain and clears the buffer. */
    public List<EventSnapshot> drainEvents() {
        List<EventSnapshot> out = List.copyOf(eventBuffer);
        eventBuffer.clear();
        return out;
    }

    /** Non-destructive peek at the accumulated event buffer. */
    public List<EventSnapshot> peekEvents() {
        return List.copyOf(eventBuffer);
    }

    /** Node ids stepped onto during the most recent spin's movement, in order. */
    public List<String> getLastMovedPath() {
        return List.copyOf(lastMovedPath);
    }

    /**
     * Effective escrow cap for the currently configured match: 0 when the
     * selected tier is FREE or at most one human seat is present (forced
     * free), otherwise the tier cap. Computable before startMatch().
     */
    public long getEffectiveCapMinor() {
        if (tier == RateTier.FREE || tier.capMinor() == 0L) {
            return 0L;
        }
        return getHumanCount() <= 1 ? 0L : tier.capMinor();
    }

    public boolean isEffectiveFree() {
        return getEffectiveCapMinor() == 0L;
    }

    /** Immutable deep snapshot of the match for packet/DB use by B-235b. */
    public MatchSnapshot snapshot() {
        List<SeatSnapshot> seatSnapshots = new ArrayList<>();
        for (SeatState s : occupiedSeats()) {
            seatSnapshots.add(SeatSnapshot.from(s));
        }
        return new MatchSnapshot(course, tier, getEffectiveCapMinor(), phase, stateVersion,
                turnSeq, currentSeat, revealedRoll, pendingSteps, seatSnapshots,
                currentOptions, predictions);
    }

    private BoardSpace currentSpace() {
        SeatState s = currentSeat >= 0 ? seats[currentSeat] : null;
        return s == null ? null : graph.space(s.nodeId());
    }

    private List<SeatState> occupiedSeats() {
        List<SeatState> out = new ArrayList<>();
        for (SeatState s : seats) {
            if (s != null) {
                out.add(s);
            }
        }
        return out;
    }

    private static Map<String, Integer> computeDistances(LifeGameBoardGraph g) {
        Map<String, List<String>> reverse = new HashMap<>();
        for (BoardSpace s : g.spaces()) {
            for (String n : s.nextIds()) {
                reverse.computeIfAbsent(n, k -> new ArrayList<>()).add(s.id());
            }
        }
        Map<String, Integer> dist = new HashMap<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        dist.put(g.goalId(), 0);
        queue.add(g.goalId());
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            int d = dist.get(cur);
            for (String pred : reverse.getOrDefault(cur, List.of())) {
                if (dist.putIfAbsent(pred, d + 1) == null) {
                    queue.add(pred);
                }
            }
        }
        return dist;
    }

    public Phase getPhase() {
        return phase;
    }

    public long getStateVersion() {
        return stateVersion;
    }

    public long getTurnSeq() {
        return turnSeq;
    }

    public long getCompletedSpins() {
        return completedSpins;
    }

    public int getCurrentSeatIndex() {
        return currentSeat;
    }

    public SeatState getSeat(int seatIndex) {
        return validSeat(seatIndex) ? seats[seatIndex] : null;
    }

    public List<SeatState> getSeats() {
        return Collections.unmodifiableList(new ArrayList<>(Arrays.asList(seats)));
    }

    public List<SeatState> getOccupiedSeats() {
        return Collections.unmodifiableList(occupiedSeats());
    }

    public int getOccupiedCount() {
        return occupiedSeats().size();
    }

    public int getHumanCount() {
        int c = 0;
        for (SeatState s : seats) {
            if (s != null && s.human()) {
                c++;
            }
        }
        return c;
    }

    public CourseType getCourse() {
        return course;
    }

    public RateTier getRateTier() {
        return tier;
    }

    public LifeGameBoardGraph getGraph() {
        return graph;
    }

    public int getRevealedRoll() {
        return revealedRoll;
    }

    public boolean isSpinRevealed() {
        return spinRevealed;
    }

    public int getPendingSteps() {
        return pendingSteps;
    }

    public List<OptionDef> getCurrentOptions() {
        return List.copyOf(currentOptions);
    }

    public BoardSpace getCurrentSpace() {
        return currentSpace();
    }

    public Optional<EventSnapshot> getLastEvent() {
        return Optional.ofNullable(lastEvent);
    }

    public Optional<LifeGameSettlementMath.SettlementPlan> getSettlementPlan() {
        return Optional.ofNullable(settlementPlan);
    }

    public List<LifeGameSettlementMath.ParticipantInput> getSettlementSnapshot() {
        return List.copyOf(settlementSnapshot);
    }

    public Map<Integer, GoalPrediction> getPredictions() {
        return Map.copyOf(predictions);
    }

    public Optional<GoalPrediction> getPrediction(int seatIndex) {
        return Optional.ofNullable(predictions.get(seatIndex));
    }
}
