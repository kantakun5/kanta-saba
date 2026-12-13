package dev.fugu.lounge.lifegame.engine;

import static dev.fugu.lounge.lifegame.engine.LifeGameModels.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.Test;

class LifeGameEngineTest {

    /** Queue-backed deterministic RandomSource; falls back to 0 when exhausted. */
    static final class ScriptedRandom implements LifeGameModels.RandomSource {
        private final ArrayDeque<Integer> queue = new ArrayDeque<>();

        ScriptedRandom(int... values) {
            for (int v : values) {
                queue.addLast(v);
            }
        }

        @Override
        public int nextInt(int bound) {
            Integer v = queue.pollFirst();
            if (v == null) {
                return 0;
            }
            return Math.floorMod(v, bound);
        }
    }

    // ---------------- helpers ----------------

    private static LifeGameEngine twoHumanScripted(CourseType course, int... script) {
        LifeGameEngine e = new LifeGameEngine(course, RateTier.STANDARD, new ScriptedRandom(script));
        assertTrue(e.joinSeat(0, "Alice"));
        assertTrue(e.joinSeat(1, "Bob"));
        assertTrue(e.setReady(0, true));
        assertTrue(e.setReady(1, true));
        assertTrue(e.startMatch());
        return e;
    }

    private static BoardSpace spaceByLabel(LifeGameEngine e, String labelPart) {
        for (BoardSpace s : e.getGraph().spaces()) {
            if (s.label().contains(labelPart)) {
                return s;
            }
        }
        fail("no space with label containing " + labelPart);
        return null;
    }

    /** Places {@code seat} on the (unique) predecessor of the labelled space. */
    private static void placeBefore(LifeGameEngine e, int seat, String labelPart) {
        BoardSpace target = spaceByLabel(e, labelPart);
        for (BoardSpace s : e.getGraph().spaces()) {
            if (s.nextIds().contains(target.id())) {
                e.getSeat(seat).setNodeId(s.id());
                return;
            }
        }
        fail("no predecessor for " + labelPart);
    }

    private static LifeGameEngine threeHumanScripted(CourseType course, int... script) {
        LifeGameEngine e = new LifeGameEngine(course, RateTier.STANDARD, new ScriptedRandom(script));
        assertTrue(e.joinSeat(0, "Alice"));
        assertTrue(e.joinSeat(1, "Bob"));
        assertTrue(e.joinSeat(2, "Carol"));
        for (int i = 0; i < 3; i++) {
            assertTrue(e.setReady(i, true));
        }
        assertTrue(e.startMatch());
        return e;
    }

    /** Seat 0 is current at match start: spin (scripted roll 1) and step onto the target. */
    private static void landFirstSpace(LifeGameEngine e) {
        assertEquals(Phase.TURN_READY, e.getPhase());
        assertTrue(e.spinWheel());
        assertEquals(Phase.SPINNING, e.getPhase());
        assertTrue(e.finishSpinAnimation());
        assertEquals(Phase.MOVING, e.getPhase());
        assertTrue(e.moveStep());
    }

    // ---------------- lobby ----------------

    @Test
    void lobbyCourseAndRateChangesResetReadyAndStartRequiresAllReady() {
        LifeGameEngine e = new LifeGameEngine(CourseType.SHORT_36, RateTier.FREE,
                LifeGameEngine.seededRandom(1L));
        assertTrue(e.joinSeat(0, "A"));
        assertTrue(e.joinSeat(1, "B"));
        assertTrue(e.setReady(0, true));
        assertTrue(e.setReady(1, true));
        assertTrue(e.setCourse(CourseType.LONG_68));
        assertFalse(e.getSeat(0).ready());
        assertFalse(e.getSeat(1).ready());
        assertEquals(68, e.getGraph().size());
        assertTrue(e.setReady(0, true));
        assertFalse(e.startMatch(), "start must reject when a human is not ready");
        assertTrue(e.setReady(1, true));
        assertTrue(e.setRateTier(RateTier.HIGH));
        assertFalse(e.getSeat(0).ready());
        assertFalse(e.getSeat(1).ready());
        assertTrue(e.setReady(0, true));
        assertTrue(e.setReady(1, true));
        assertTrue(e.startMatch());
        assertEquals(Phase.TURN_READY, e.getPhase());
    }

    @Test
    void staleVersionAndOldTurnSeqAreRejected() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0);
        long v = e.getStateVersion();
        long seq = e.getTurnSeq();
        assertFalse(e.spinWheel(v - 1, seq), "stale version must be rejected");
        assertFalse(e.spinWheel(v, seq - 1), "stale turnSeq must be rejected");
        assertTrue(e.spinWheel(v, seq));
        assertFalse(e.spinWheel(), "duplicate spin in same turn must be rejected");
        // finish this turn, then replay the old turn's credentials
        assertTrue(e.autoPlayCurrentTurn());
        assertNotEquals(seq, e.getTurnSeq());
        assertFalse(e.spinWheel(v, seq), "old turnSeq replay must be rejected");
        assertTrue(e.spinWheel());
    }

    @Test
    void turnTimeoutUsesSafeResolutionAndRejectsStaleSeq() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36);
        long seq = e.getTurnSeq();
        assertFalse(e.handleTurnTimeout(seq + 99));
        assertTrue(e.handleTurnTimeout(seq));
        assertEquals(Phase.TURN_READY, e.getPhase());
        assertNotEquals(seq, e.getTurnSeq());
    }

    // ---------------- job table & passives ----------------

    @Test
    void jobSalaryTableMatchesPlan() {
        assertEquals(12_000L, JobType.FREETER.salaryFor(JobRank.MASTER));
        assertEquals(22_000L, JobType.SLAYER_HUNTER.salaryFor(JobRank.APPRENTICE));
        assertEquals(36_000L, JobType.SLAYER_HUNTER.salaryFor(JobRank.SKILLED));
        assertEquals(55_000L, JobType.SLAYER_HUNTER.salaryFor(JobRank.MASTER));
        assertEquals(24_000L, JobType.LEGENDARY_FISHER.salaryFor(JobRank.APPRENTICE));
        assertEquals(38_000L, JobType.LEGENDARY_FISHER.salaryFor(JobRank.SKILLED));
        assertEquals(54_000L, JobType.LEGENDARY_FISHER.salaryFor(JobRank.MASTER));
        assertEquals(23_000L, JobType.THREE_STAR_CHEF.salaryFor(JobRank.APPRENTICE));
        assertEquals(37_000L, JobType.THREE_STAR_CHEF.salaryFor(JobRank.SKILLED));
        assertEquals(52_000L, JobType.THREE_STAR_CHEF.salaryFor(JobRank.MASTER));
        assertEquals(18_000L, JobType.ABYSS_RAID_EXPLORER.salaryFor(JobRank.APPRENTICE));
        assertEquals(35_000L, JobType.ABYSS_RAID_EXPLORER.salaryFor(JobRank.SKILLED));
        assertEquals(68_000L, JobType.ABYSS_RAID_EXPLORER.salaryFor(JobRank.MASTER));
        assertEquals(20_000L, JobType.MARKET_TRADER.salaryFor(JobRank.APPRENTICE));
        assertEquals(40_000L, JobType.MARKET_TRADER.salaryFor(JobRank.SKILLED));
        assertEquals(65_000L, JobType.MARKET_TRADER.salaryFor(JobRank.MASTER));
        assertEquals(25_000L, JobType.ENCHANT_BLACKSMITH.salaryFor(JobRank.APPRENTICE));
        assertEquals(39_000L, JobType.ENCHANT_BLACKSMITH.salaryFor(JobRank.SKILLED));
        assertEquals(56_000L, JobType.ENCHANT_BLACKSMITH.salaryFor(JobRank.MASTER));
        assertEquals(21_000L, JobType.LOUNGE_DEALER.salaryFor(JobRank.APPRENTICE));
        assertEquals(36_000L, JobType.LOUNGE_DEALER.salaryFor(JobRank.SKILLED));
        assertEquals(58_000L, JobType.LOUNGE_DEALER.salaryFor(JobRank.MASTER));
        for (JobType j : JobType.values()) {
            assertFalse(j.abilityDescription().isBlank(), j.name());
            assertFalse(j.displayName().isBlank(), j.name());
        }
    }

    @Test
    void hunterRaidRewardDoubledAndTreatmentHalved() {
        // success: scripted raid die 10
        LifeGameEngine win = twoHumanScripted(CourseType.SHORT_36, 0, 9);
        win.getSeat(0).setJob(JobType.SLAYER_HUNTER, JobRank.APPRENTICE);
        placeBefore(win, 0, "アシュヴァルド襲来");
        landFirstSpace(win);
        assertEquals(Phase.OPTION_CHOICE, win.getPhase());
        assertTrue(win.chooseOption(0)); // challenge
        assertEquals(160_000L, win.getSeat(0).cash(), "hunter raid reward must be 2x $30,000");

        // failure: scripted raid die 1 -> treatment $5,000 (halved)
        LifeGameEngine lose = twoHumanScripted(CourseType.SHORT_36, 0, 0);
        lose.getSeat(0).setJob(JobType.SLAYER_HUNTER, JobRank.APPRENTICE);
        placeBefore(lose, 0, "アシュヴァルド襲来");
        landFirstSpace(lose);
        assertTrue(lose.chooseOption(0));
        assertEquals(95_000L, lose.getSeat(0).cash());
    }

    @Test
    void abyssExplorerRaidBonusAndRelicAppraisalMultiplier() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0, 4); // die 5 + 2 bonus = 7 -> success
        e.getSeat(0).setJob(JobType.ABYSS_RAID_EXPLORER, JobRank.MASTER);
        placeBefore(e, 0, "アシュヴァルド襲来");
        landFirstSpace(e);
        assertTrue(e.chooseOption(0));
        assertEquals(130_000L, e.getSeat(0).cash());
        // relic appraisal 1.5x in final asset
        e.getSeat(0).addProperty(new PropertyAsset("深淵遺物", 30_000L, 40_000L, true));
        long expected = 130_000L + 15_000L + 60_000L; // cash + self pin + relic*1.5
        assertEquals(expected, e.getSeat(0).currentFinalAsset());
    }

    @Test
    void fisherBigCatchBonusOnFishingIncome() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0);
        e.getSeat(0).setJob(JobType.LEGENDARY_FISHER, JobRank.SKILLED);
        placeBefore(e, 0, "釣り大会");
        landFirstSpace(e);
        assertEquals(138_000L, e.getSeat(0).cash(), "income 18,000 + fisher bonus 20,000");
    }

    @Test
    void chefCollectsCateringFeeAtWedding() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0, 1); // gift die 2 (even) -> $10,000
        e.getSeat(0).setJob(JobType.THREE_STAR_CHEF, JobRank.SKILLED);
        placeBefore(e, 0, "結婚STOP");
        landFirstSpace(e);
        assertEquals(Phase.OPTION_CHOICE, e.getPhase());
        assertTrue(e.chooseOption(0)); // marry
        assertEquals(115_000L, e.getSeat(0).cash(), "gift 10,000 + catering 5,000 from Bob");
        assertEquals(85_000L, e.getSeat(1).cash());
        assertTrue(e.getSeat(0).hasPartner());
        assertEquals(2, e.getSeat(0).totalPins());
    }

    @Test
    void traderStockMultipliers() {
        LifeGameEngine win = twoHumanScripted(CourseType.SHORT_36, 0, 0); // nextInt(2)==0 -> profit
        win.getSeat(0).setJob(JobType.MARKET_TRADER, JobRank.SKILLED);
        placeBefore(win, 0, "株券売買");
        landFirstSpace(win);
        assertTrue(win.chooseOption(0));
        assertEquals(130_000L, win.getSeat(0).cash(), "profit $15,000 x 2.0");

        LifeGameEngine lose = twoHumanScripted(CourseType.SHORT_36, 0, 1);
        lose.getSeat(0).setJob(JobType.MARKET_TRADER, JobRank.SKILLED);
        placeBefore(lose, 0, "株券売買");
        landFirstSpace(lose);
        assertTrue(lose.chooseOption(0));
        assertEquals(77_500L, lose.getSeat(0).cash(), "loss $15,000 x 1.5");
    }

    @Test
    void blacksmithNegatesAccidentExpense() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0);
        e.getSeat(0).setJob(JobType.ENCHANT_BLACKSMITH, JobRank.SKILLED);
        placeBefore(e, 0, "事故・修理代");
        landFirstSpace(e);
        assertEquals(100_000L, e.getSeat(0).cash(), "accident expense must be negated");

        LifeGameEngine control = twoHumanScripted(CourseType.SHORT_36, 0);
        placeBefore(control, 0, "事故・修理代");
        landFirstSpace(control);
        assertEquals(88_000L, control.getSeat(0).cash());
    }

    @Test
    void dealerChinchiroParentBonusAndLoserFee() {
        // party rolls: seat0 die5, seat1 die1 -> winner seat0 (+5,000), dealer fee from loser (+8,000)
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0, 4, 0);
        e.getSeat(0).setJob(JobType.LOUNGE_DEALER, JobRank.APPRENTICE);
        placeBefore(e, 0, "一斉チンチロ");
        landFirstSpace(e);
        assertEquals(Phase.PARTY_MINIGAME, e.getPhase());
        assertTrue(e.chooseOption(0));
        assertEquals(113_000L, e.getSeat(0).cash());
        assertEquals(87_000L, e.getSeat(1).cash());
    }

    @Test
    void dealerAuctionCommission() {
        // seat1 is dealer; seat0 bids $10,000 and fails (die 1) -> loses bid + $8,000 fee
        LifeGameEngine e = twoHumanScripted(CourseType.LONG_68, 0, 0);
        e.getSeat(1).setJob(JobType.LOUNGE_DEALER, JobRank.APPRENTICE);
        placeBefore(e, 0, "闇市競り");
        landFirstSpace(e);
        assertEquals(Phase.PARTY_MINIGAME, e.getPhase());
        assertTrue(e.resolvePartyMinigame(0));
        assertEquals(82_000L, e.getSeat(0).cash());
        assertEquals(108_000L, e.getSeat(1).cash());
    }

    @Test
    void fisherFishingPartyBonus() {
        // rolls: seat0(fisher) die3+3=6, seat1 die5 -> fisher wins +5,000 and +20,000 big catch
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0, 2, 4);
        e.getSeat(0).setJob(JobType.LEGENDARY_FISHER, JobRank.MASTER);
        placeBefore(e, 0, "ナブラ釣り");
        landFirstSpace(e);
        assertTrue(e.chooseOption(0));
        assertEquals(125_000L, e.getSeat(0).cash());
        assertEquals(95_000L, e.getSeat(1).cash());
    }

    @Test
    void coopRaidHunterDoubleReward() {
        // rolls 10 + 10 = 20 >= target 10 -> success; hunter seat0 gets 20,000, seat1 gets 10,000
        LifeGameEngine e = twoHumanScripted(CourseType.LONG_68, 0, 9, 9);
        e.getSeat(0).setJob(JobType.SLAYER_HUNTER, JobRank.MASTER);
        placeBefore(e, 0, "ボスレイド協力");
        landFirstSpace(e);
        assertEquals(Phase.PARTY_MINIGAME, e.getPhase());
        assertTrue(e.chooseOption(0));
        assertEquals(120_000L, e.getSeat(0).cash());
        assertEquals(110_000L, e.getSeat(1).cash());
    }

    @Test
    void freeterScoutedAtCareerPromoteSpace() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0);
        assertEquals(JobType.FREETER, e.getSeat(0).job());
        placeBefore(e, 0, "キャリア昇格");
        landFirstSpace(e);
        assertEquals(Phase.CAREER_CHOICE, e.getPhase(), "freeter must be scouted into career choice");
        assertTrue(e.chooseCareer(JobType.SLAYER_HUNTER));
        assertEquals(JobType.SLAYER_HUNTER, e.getSeat(0).job());
        assertEquals(JobRank.APPRENTICE, e.getSeat(0).jobRank());
    }

    @Test
    void promotionExamRaisesRank() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0, 9); // exam die 10
        e.getSeat(0).setJob(JobType.SLAYER_HUNTER, JobRank.APPRENTICE);
        placeBefore(e, 0, "キャリア昇格");
        landFirstSpace(e);
        assertEquals(Phase.OPTION_CHOICE, e.getPhase());
        assertTrue(e.chooseOption(0));
        assertEquals(JobRank.SKILLED, e.getSeat(0).jobRank());
    }

    @Test
    void trainingRouteGrantsSkilledFirstJob() {
        // roll 2 from the branch node, take inner lane (index 1) onto the tuition space.
        // Tuition is charged on PASS (no free ride) and grants the skilled-job right.
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 1);
        e.getSeat(0).setNodeId(spaceByLabel(e, "分岐①").id());
        assertTrue(e.spinWheel()); // die 2
        assertTrue(e.finishSpinAnimation());
        assertTrue(e.moveStep()); // at branch node -> BRANCH_CHOICE
        assertEquals(Phase.BRANCH_CHOICE, e.getPhase());
        assertTrue(e.chooseBranch(1)); // inner lane = 授業料
        assertTrue(e.moveStep()); // onto tuition space (1 step remains)
        assertTrue(e.getSeat(0).trained(), "tuition space grants the skilled-job right");
        assertEquals(85_000L, e.getSeat(0).cash(), "tuition -$15,000 charged on pass");
        assertTrue(e.moveStep()); // second step lands on the part-time job space (+$8,000)
        assertEquals(93_000L, e.getSeat(0).cash());

        LifeGameEngine e2 = twoHumanScripted(CourseType.SHORT_36, 0);
        e2.getSeat(0).setTrained(true);
        placeBefore(e2, 0, "就職STOP");
        landFirstSpace(e2);
        assertEquals(Phase.CAREER_CHOICE, e2.getPhase());
        assertTrue(e2.chooseCareer(JobType.THREE_STAR_CHEF));
        assertEquals(JobRank.SKILLED, e2.getSeat(0).jobRank());
    }

    // ---------------- pins / payday / notes / property ----------------

    @Test
    void pinCapIsSixAcrossAllCategories() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36);
        SeatState s = e.getSeat(0);
        assertEquals(1, s.totalPins(), "self pin only");
        assertTrue(e.grantPartnerPinInternal(s));
        assertFalse(e.grantPartnerPinInternal(s), "partner only once");
        assertTrue(e.grantChildPinInternal(s));
        assertTrue(e.grantChildPinInternal(s));
        assertFalse(e.grantChildPinInternal(s), "children capped at 2");
        assertTrue(e.grantPetPinInternal(s, PetType.WOLF_PUP));
        assertTrue(e.grantPetPinInternal(s, PetType.MINI_DRAGON));
        assertFalse(e.grantPetPinInternal(s, PetType.CAT_KITTEN), "pets capped at 2 / pins capped at 6");
        assertEquals(6, s.totalPins());
    }

    @Test
    void childAllowanceAddedOnPayday() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0);
        assertTrue(e.grantChildPinInternal(e.getSeat(0)));
        placeBefore(e, 0, "第1給料日");
        landFirstSpace(e);
        assertEquals(117_000L, e.getSeat(0).cash(), "freeter 12,000 + child allowance 5,000");
    }

    @Test
    void promissoryNoteIssuedAutomaticallyWhenCashInsufficient() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0);
        e.getSeat(0).setCash(5_000L);
        placeBefore(e, 0, "生活費");
        landFirstSpace(e); // expense $10,000 -> deficit $5,000 -> one $20,000 note
        assertEquals(15_000L, e.getSeat(0).cash());
        assertEquals(1, e.getSeat(0).promissoryNotes());
        // final asset: 15,000 + self pin 15,000 - note repayment 25,000 = 5,000
        assertEquals(5_000L, e.getSeat(0).currentFinalAsset());
    }

    @Test
    void propertyPurchaseAddsAppraisedAsset() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0);
        placeBefore(e, 0, "マイホーム購入");
        landFirstSpace(e);
        assertEquals(Phase.OPTION_CHOICE, e.getPhase());
        assertTrue(e.chooseOption(0)); // buy $55,000, appraisal $48,000
        assertEquals(45_000L, e.getSeat(0).cash());
        assertEquals(1, e.getSeat(0).properties().size());
        assertEquals(48_000L, e.getSeat(0).propertyAppraisal());
    }

    @Test
    void familySpacePetAndChildOptions() {
        LifeGameEngine petEngine = twoHumanScripted(CourseType.SHORT_36, 0, 2);
        placeBefore(petEngine, 0, "ペット保護");
        landFirstSpace(petEngine);
        assertEquals(Phase.OPTION_CHOICE, petEngine.getPhase());
        assertTrue(petEngine.chooseOption(0)); // pet (scripted type index 2 = GOLDEN_FUGU)
        assertEquals(List.of(PetType.GOLDEN_FUGU), petEngine.getSeat(0).pets());

        LifeGameEngine childEngine = twoHumanScripted(CourseType.SHORT_36, 0);
        placeBefore(childEngine, 0, "ペット保護");
        landFirstSpace(childEngine);
        assertTrue(childEngine.chooseOption(1)); // child
        assertEquals(1, childEngine.getSeat(0).childCount());
        assertEquals(2, childEngine.getSeat(0).totalPins());
    }

    // ---------------- goal prediction ----------------

    @Test
    void goalPredictionPaysOnWinAndRejectsPostdiction() {
        LifeGameEngine e = new LifeGameEngine(CourseType.SHORT_36, RateTier.STANDARD,
                LifeGameEngine.seededRandom(42L));
        assertTrue(e.joinSeat(0, "Alice"));
        assertTrue(e.joinSeat(1, "Bob"));
        assertTrue(e.setReady(0, true));
        assertTrue(e.setReady(1, true));
        assertTrue(e.startMatch());
        int guard = 0;
        while (!e.getSeat(0).finished() && !e.getSeat(1).finished() && guard++ < 10_000) {
            assertTrue(e.autoPlayCurrentTurn());
        }
        int finishedSeat = e.getSeat(0).finished() ? 0 : 1;
        assertTrue(e.getSeat(finishedSeat).finished(), "someone must finish");
        assertEquals(Phase.TURN_READY, e.getPhase());

        long cashBefore = e.getSeat(finishedSeat).cash();
        long versionBefore = e.getStateVersion();
        long turnOfSpin = e.getTurnSeq();
        assertTrue(e.submitGoalPrediction(finishedSeat, HighLowGuess.HIGH));
        assertEquals(versionBefore, e.getStateVersion(),
                "prediction must not bump stateVersion (no DoS of the active turn)");
        assertFalse(e.submitGoalPrediction(finishedSeat, HighLowGuess.LOW),
                "duplicate prediction for the same spin must be rejected");
        assertTrue(e.spinWheel(versionBefore, turnOfSpin),
                "active player spin with pre-prediction version must still succeed");
        assertEquals(Phase.SPINNING, e.getPhase());
        assertEquals(0, e.getRevealedRoll(), "roll stays hidden until the spin is revealed");
        assertTrue(e.finishSpinAnimation());
        int roll = e.getRevealedRoll();
        long expected = cashBefore + (roll >= 6 ? 5_000L : 0L);
        assertEquals(expected, e.getSeat(finishedSeat).cash(),
                "HIGH prediction must pay +$5,000 exactly when roll is 6..10");

        // Post-diction: the revealed spin of the current turn is closed.
        assertFalse(e.submitGoalPrediction(finishedSeat, HighLowGuess.LOW,
                e.getStateVersion(), turnOfSpin));
        // A prediction for the NEXT spin is accepted but must not retro-pay.
        long cashAfterSpin = e.getSeat(finishedSeat).cash();
        assertTrue(e.submitGoalPrediction(finishedSeat, HighLowGuess.LOW));
        assertEquals(cashAfterSpin, e.getSeat(finishedSeat).cash());
    }

    @Test
    void unfinishedSeatCannotPredict() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36);
        assertFalse(e.submitGoalPrediction(0, HighLowGuess.HIGH));
        assertFalse(e.submitGoalPrediction(1, HighLowGuess.LOW));
    }

    // ---------------- forfeit ----------------

    @Test
    void forfeitWithTwoHumansRemainingAutoProgresses() {
        LifeGameEngine e = new LifeGameEngine(CourseType.SHORT_36, RateTier.STANDARD,
                LifeGameEngine.seededRandom(7L));
        assertTrue(e.joinSeat(0, "A"));
        assertTrue(e.joinSeat(1, "B"));
        assertTrue(e.joinSeat(2, "C"));
        for (int i = 0; i < 3; i++) {
            assertTrue(e.setReady(i, true));
        }
        assertTrue(e.startMatch());
        assertFalse(e.forfeitSeat(0, e.getStateVersion() - 1), "stale forfeit rejected");
        assertTrue(e.forfeitSeat(0)); // current seat forfeits, 2 humans remain
        assertTrue(e.getSeat(0).forfeited());
        assertEquals(1, e.getCurrentSeatIndex());
        assertEquals(Phase.TURN_READY, e.getPhase());
        assertFalse(e.forfeitSeat(0), "forfeit is one-shot");
        String startNode = e.getSeat(0).nodeId();
        // play seats 1 and 2; on return to seat 0 it must auto-progress
        assertTrue(e.autoPlayCurrentTurn());
        assertTrue(e.autoPlayCurrentTurn());
        assertFalse(e.getSeat(0).nodeId().equals(startNode), "forfeited seat must auto-move");
    }

    @Test
    void forfeitToOneRemainingHumanSettlesFromFixedSnapshot() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0);
        e.getSeat(0).setCash(100_000L);
        e.getSeat(1).setCash(100_000L);
        placeBefore(e, 0, "結婚STOP");
        landFirstSpace(e);
        assertEquals(Phase.OPTION_CHOICE, e.getPhase());
        // seat0 has an unconfirmed marriage choice pending; Bob forfeits now.
        assertTrue(e.forfeitSeat(1));
        assertEquals(Phase.SETTLEMENT, e.getPhase());
        assertFalse(e.getSeat(0).hasPartner(), "unconfirmed choice must be discarded");
        assertEquals(100_000L, e.getSeat(0).cash(), "no gift may be paid from unconfirmed input");
        assertEquals(2, e.getSettlementSnapshot().size());
        assertTrue(e.getSettlementSnapshot().stream().anyMatch(in -> in.forfeited()));
        assertTrue(e.getSettlementPlan().isPresent());
        var plan = e.getSettlementPlan().orElseThrow();
        // Bob's snapshot asset includes the -$100,000 forfeit deduction:
        // cash 100,000 + self pin 15,000 - 100,000 = 15,000
        assertEquals(15_000L, plan.resultFor(1).finalAsset());
        assertEquals(0L, plan.totalNetMinor());
    }

    @Test
    void forfeitToZeroHumansSettlesImmediately() {
        LifeGameEngine e = new LifeGameEngine(CourseType.SHORT_36, RateTier.WHALE,
                LifeGameEngine.seededRandom(3L));
        assertTrue(e.joinSeat(0, "Solo"));
        assertTrue(e.addBot(1, BotPersonality.GAMBLER));
        assertTrue(e.setReady(0, true));
        assertTrue(e.startMatch());
        assertTrue(e.forfeitSeat(0));
        assertEquals(Phase.SETTLEMENT, e.getPhase());
        var plan = e.getSettlementPlan().orElseThrow();
        assertEquals(0L, plan.effectiveCapMinor(), "single human forces free settlement");
        assertEquals(0L, plan.totalNetMinor());
        assertFalse(e.forfeitSeat(1), "no actions after settlement");
    }

    @Test
    void forfeitInLobbyRejected() {
        LifeGameEngine e = new LifeGameEngine(CourseType.SHORT_36, RateTier.FREE,
                LifeGameEngine.seededRandom(5L));
        assertTrue(e.joinSeat(0, "A"));
        assertFalse(e.forfeitSeat(0));
    }

    // ---------------- patrol P1/P2 regression tests ----------------

    @Test
    void lobbySeatChangesResetReady() {
        LifeGameEngine e = new LifeGameEngine(CourseType.SHORT_36, RateTier.STANDARD,
                LifeGameEngine.seededRandom(11L));
        assertTrue(e.joinSeat(0, "A"));
        assertTrue(e.joinSeat(1, "B"));
        assertTrue(e.setReady(0, true));
        assertTrue(e.setReady(1, true));
        assertTrue(e.addBot(2, BotPersonality.STEADY));
        assertFalse(e.getSeat(0).ready(), "addBot must reset ready");
        assertFalse(e.getSeat(1).ready());
        assertTrue(e.setReady(0, true));
        assertTrue(e.setReady(1, true));
        assertTrue(e.leaveSeat(1));
        assertFalse(e.getSeat(0).ready(), "leaveSeat must reset ready");
        assertTrue(e.joinSeat(3, "C"));
        assertTrue(e.setReady(0, true));
        assertTrue(e.setReady(3, true));
        assertTrue(e.removeBot(2));
        assertFalse(e.getSeat(0).ready(), "removeBot must reset ready");
        assertFalse(e.getSeat(3).ready());
        assertTrue(e.joinSeat(1, "B2"));
        assertTrue(e.setReady(0, true));
        assertTrue(e.setReady(1, true));
        assertTrue(e.setReady(3, true));
        assertTrue(e.joinSeat(4, "D"));
        assertFalse(e.getSeat(0).ready(), "joinSeat must reset ready");
    }

    @Test
    void jobStopForcedHaltOnPass() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 6); // die 7
        assertTrue(e.spinWheel());
        assertTrue(e.finishSpinAnimation());
        int guard = 0;
        while (e.getPhase() != Phase.CAREER_CHOICE && guard++ < 100) {
            if (e.getPhase() == Phase.BRANCH_CHOICE) {
                assertTrue(e.chooseBranch(0));
            } else {
                assertTrue(e.moveStep());
            }
        }
        assertEquals(Phase.CAREER_CHOICE, e.getPhase(), "JOB_STOP must force-stop even mid-move");
        assertEquals(100_000L, e.getSeat(0).cash(), "passed income/expense spaces do not apply");
        assertTrue(e.chooseCareer(JobType.SLAYER_HUNTER));
        assertEquals(JobType.SLAYER_HUNTER, e.getSeat(0).job());
    }

    @Test
    void paydayPaysOnPassWithoutDoublePay() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 2); // die 3
        e.getSeat(0).setNodeId(spaceByLabel(e, "就職STOP").id());
        assertTrue(e.spinWheel());
        assertTrue(e.finishSpinAnimation());
        assertTrue(e.moveStep()); // pass payday
        assertEquals(112_000L, e.getSeat(0).cash(), "payday pays on pass (freeter $12,000)");
        assertTrue(e.moveStep()); // pass income (no effect)
        assertEquals(112_000L, e.getSeat(0).cash());
        assertTrue(e.moveStep()); // land fishing income $18,000
        assertEquals(130_000L, e.getSeat(0).cash());
        // exact landing pays exactly once (existing child-allowance test covers
        // the amount; here a plain exact landing must not double-pay)
        LifeGameEngine e2 = twoHumanScripted(CourseType.SHORT_36, 0);
        placeBefore(e2, 0, "第1給料日");
        landFirstSpace(e2);
        assertEquals(112_000L, e2.getSeat(0).cash(), "exact payday landing pays once");
    }

    @Test
    void invalidIndicesAndPhasesRejected() {
        LifeGameEngine lobby = new LifeGameEngine(CourseType.SHORT_36, RateTier.FREE,
                LifeGameEngine.seededRandom(9L));
        assertFalse(lobby.joinSeat(99, "X"));
        assertFalse(lobby.joinSeat(-1, "X"));
        assertNull(lobby.getSeat(99));
        assertNull(lobby.getSeat(-1));

        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36);
        assertFalse(e.moveStep(), "no movement before spinning");
        assertFalse(e.chooseCareer(JobType.SLAYER_HUNTER), "no career choice in TURN_READY");
        assertFalse(e.chooseOption(0), "no options in TURN_READY");
        assertFalse(e.chooseOption(99), "out-of-range option rejected");
        assertFalse(e.chooseBranch(-1), "out-of-range branch rejected");
        assertFalse(e.chooseBranch(99), "out-of-range branch rejected");
        assertFalse(e.resolvePartyMinigame(0), "no party game in TURN_READY");
        assertFalse(e.finishSpinAnimation(), "no spin to reveal in TURN_READY");
    }

    @Test
    void predictionForSkippedTurnDoesNotLeakToNextTurn() {
        LifeGameEngine e = new LifeGameEngine(CourseType.SHORT_36, RateTier.STANDARD,
                LifeGameEngine.seededRandom(99L));
        assertTrue(e.joinSeat(0, "A"));
        assertTrue(e.joinSeat(1, "B"));
        assertTrue(e.joinSeat(2, "C"));
        for (int i = 0; i < 3; i++) {
            assertTrue(e.setReady(i, true));
        }
        assertTrue(e.startMatch());
        int guard = 0;
        while (e.getOccupiedSeats().stream().noneMatch(SeatState::finished) && guard++ < 10_000) {
            assertTrue(e.autoPlayCurrentTurn());
        }
        int finishedSeat = e.getOccupiedSeats().stream().filter(SeatState::finished)
                .findFirst().orElseThrow().seatIndex();
        int current = e.getCurrentSeatIndex();
        assertNotEquals(finishedSeat, current);
        assertEquals(Phase.TURN_READY, e.getPhase());
        assertTrue(e.submitGoalPrediction(finishedSeat, HighLowGuess.HIGH));
        assertTrue(e.getPrediction(finishedSeat).isPresent());
        // Current player forfeits before spinning: the prediction targeting
        // this discarded turn must expire, not leak into the next turn.
        assertTrue(e.forfeitSeat(current));
        assertTrue(e.getPrediction(finishedSeat).isEmpty(),
                "prediction for the forfeited turn must be discarded");
        long cashBefore = e.getSeat(finishedSeat).cash();
        assertTrue(e.autoPlayCurrentTurn());
        assertEquals(cashBefore, e.getSeat(finishedSeat).cash(),
                "next turn spin must not evaluate the expired prediction");
    }

    @Test
    void simultaneousForfeitToZeroHumans() {
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36);
        assertTrue(e.forfeitSeats(List.of(0, 1)));
        assertEquals(Phase.SETTLEMENT, e.getPhase());
        assertEquals(2, e.getSettlementSnapshot().size());
        assertEquals(2, e.getSettlementSnapshot().stream().filter(in -> in.forfeited()).count());
        var plan = e.getSettlementPlan().orElseThrow();
        // both: cash 100,000 + self pin 15,000 - forfeit 100,000 = 15,000 (fair tie)
        assertEquals(15_000L, plan.resultFor(0).finalAsset());
        assertEquals(15_000L, plan.resultFor(1).finalAsset());
        assertEquals(0L, plan.totalNetMinor());
    }

    @Test
    void botSeatForfeitRejected() {
        LifeGameEngine e = new LifeGameEngine(CourseType.SHORT_36, RateTier.STANDARD,
                LifeGameEngine.seededRandom(4L));
        assertTrue(e.joinSeat(0, "Solo"));
        assertTrue(e.addBot(1, BotPersonality.STEADY));
        assertTrue(e.setReady(0, true));
        assertTrue(e.startMatch());
        assertFalse(e.forfeitSeat(1), "bot seats cannot forfeit");
        assertFalse(e.forfeitSeats(List.of(0, 1)), "bulk forfeit including a bot is rejected atomically");
        assertFalse(e.getSeat(0).forfeited());
        assertEquals(Phase.TURN_READY, e.getPhase());
    }

    @Test
    void auctionSuccessChargesNoDealerFee() {
        LifeGameEngine e = twoHumanScripted(CourseType.LONG_68, 0, 9); // bid $10k, die 10 -> win
        e.getSeat(1).setJob(JobType.LOUNGE_DEALER, JobRank.APPRENTICE);
        placeBefore(e, 0, "闇市競り");
        landFirstSpace(e);
        assertTrue(e.resolvePartyMinigame(0));
        assertEquals(90_000L, e.getSeat(0).cash(), "winning bidder pays bid only, no dealer fee");
        assertEquals(100_000L, e.getSeat(1).cash());
        assertEquals(1, e.getSeat(0).properties().size());
        assertTrue(e.getSeat(0).properties().get(0).relic());
    }

    @Test
    void auctionFailurePaysEveryDealer() {
        LifeGameEngine e = threeHumanScripted(CourseType.LONG_68, 0, 0); // bid fails
        e.getSeat(1).setJob(JobType.LOUNGE_DEALER, JobRank.APPRENTICE);
        e.getSeat(2).setJob(JobType.LOUNGE_DEALER, JobRank.APPRENTICE);
        placeBefore(e, 0, "闇市競り");
        landFirstSpace(e);
        assertTrue(e.resolvePartyMinigame(0));
        assertEquals(74_000L, e.getSeat(0).cash(), "bid 10,000 + two dealer fees 8,000 each");
        assertEquals(108_000L, e.getSeat(1).cash());
        assertEquals(108_000L, e.getSeat(2).cash());
    }

    @Test
    void dealerFeeNotChargedToChinchiroWinner() {
        // dealer raw die2 (+2 parent = 4) vs seat1 die5 (winner): dealer is the
        // only loser, pays the $5,000 prize, and collects no loser fee.
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0, 1, 4);
        e.getSeat(0).setJob(JobType.LOUNGE_DEALER, JobRank.APPRENTICE);
        placeBefore(e, 0, "一斉チンチロ");
        landFirstSpace(e);
        assertTrue(e.chooseOption(0));
        assertEquals(95_000L, e.getSeat(0).cash());
        assertEquals(105_000L, e.getSeat(1).cash(), "winner must never pay the dealer loser-fee");
    }

    @Test
    void chinchiroTieSplitsPrize() {
        LifeGameEngine e = threeHumanScripted(CourseType.SHORT_36, 0, 4, 4, 0);
        placeBefore(e, 0, "一斉チンチロ");
        landFirstSpace(e);
        assertTrue(e.chooseOption(0));
        assertEquals(102_500L, e.getSeat(0).cash(), "tie winners split the loser's $5,000");
        assertEquals(102_500L, e.getSeat(1).cash());
        assertEquals(95_000L, e.getSeat(2).cash());
    }

    @Test
    void chefCateringCollectedFromOtherChefWedding() {
        // seat1 is the chef; seat0 marries: gift +$10,000 from seat1, catering -$5,000 to seat1.
        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 0, 1);
        e.getSeat(1).setJob(JobType.THREE_STAR_CHEF, JobRank.SKILLED);
        placeBefore(e, 0, "結婚STOP");
        landFirstSpace(e);
        assertTrue(e.chooseOption(0));
        assertEquals(105_000L, e.getSeat(0).cash());
        assertEquals(95_000L, e.getSeat(1).cash());
    }

    @Test
    void blacksmithNegatesMaintenanceAndEarnsForgeBonus() {
        LifeGameEngine e = twoHumanScripted(CourseType.LONG_68, 0);
        e.getSeat(0).setJob(JobType.ENCHANT_BLACKSMITH, JobRank.APPRENTICE);
        placeBefore(e, 0, "装備メンテナンス");
        landFirstSpace(e);
        assertEquals(100_000L, e.getSeat(0).cash(), "maintenance expense is accident-tagged and negated");

        LifeGameEngine pay = twoHumanScripted(CourseType.SHORT_36, 0);
        pay.getSeat(0).setJob(JobType.ENCHANT_BLACKSMITH, JobRank.APPRENTICE);
        placeBefore(pay, 0, "第1給料日");
        landFirstSpace(pay);
        assertEquals(127_048L, pay.getSeat(0).cash(), "salary 25,000 + 2048LV forge bonus 2,048");
    }

    @Test
    void fisherBonusWorksOnLongCourseFishingSpace() {
        LifeGameEngine e = twoHumanScripted(CourseType.LONG_68, 0);
        e.getSeat(0).setJob(JobType.LEGENDARY_FISHER, JobRank.SKILLED);
        placeBefore(e, 0, "湖畔の釣り");
        landFirstSpace(e);
        assertEquals(138_000L, e.getSeat(0).cash(), "long fishing income 18,000 + bonus 20,000");
    }

    @Test
    void relicAppraiseSpaceMultipliesOwnedRelics() {
        LifeGameEngine e = twoHumanScripted(CourseType.LONG_68, 0);
        e.getSeat(0).addProperty(new PropertyAsset("古代遺物", 30_000L, 40_000L, true));
        placeBefore(e, 0, "遺物鑑定");
        landFirstSpace(e);
        assertEquals(Phase.OPTION_CHOICE, e.getPhase());
        assertEquals(3, e.getCurrentOptions().size());
        assertEquals("appraise", e.getCurrentOptions().get(0).id());
        assertTrue(e.chooseOption(0));
        assertEquals(60_000L, e.getSeat(0).relicAppraisal(), "appraisal x1.5 at the appraisal space");
    }

    @Test
    void petLuckBonusesApply() {
        // WOLF_PUP: raid die 6 + 1 = 7 -> success (would fail without the pup)
        LifeGameEngine wolf = twoHumanScripted(CourseType.SHORT_36, 0, 5);
        assertTrue(wolf.grantPetPinInternal(wolf.getSeat(0), PetType.WOLF_PUP));
        placeBefore(wolf, 0, "アシュヴァルド襲来");
        landFirstSpace(wolf);
        assertTrue(wolf.chooseOption(0));
        assertEquals(130_000L, wolf.getSeat(0).cash());

        // CAT_KITTEN: exam die 2 + 2 = 4 -> pass (would fail without the cat)
        LifeGameEngine cat = twoHumanScripted(CourseType.SHORT_36, 0, 1);
        cat.getSeat(0).setJob(JobType.SLAYER_HUNTER, JobRank.APPRENTICE);
        assertTrue(cat.grantPetPinInternal(cat.getSeat(0), PetType.CAT_KITTEN));
        placeBefore(cat, 0, "キャリア昇格");
        landFirstSpace(cat);
        assertTrue(cat.chooseOption(0));
        assertEquals(JobRank.SKILLED, cat.getSeat(0).jobRank());

        // GOLDEN_FUGU: fishing income +$2,000 (non-fisher)
        LifeGameEngine fugu = twoHumanScripted(CourseType.SHORT_36, 0);
        assertTrue(fugu.grantPetPinInternal(fugu.getSeat(0), PetType.GOLDEN_FUGU));
        placeBefore(fugu, 0, "釣り大会");
        landFirstSpace(fugu);
        assertEquals(120_000L, fugu.getSeat(0).cash());

        // MINI_DRAGON: stock win +$3,000
        LifeGameEngine dragon = twoHumanScripted(CourseType.SHORT_36, 0, 0);
        assertTrue(dragon.grantPetPinInternal(dragon.getSeat(0), PetType.MINI_DRAGON));
        placeBefore(dragon, 0, "株券売買");
        landFirstSpace(dragon);
        assertTrue(dragon.chooseOption(0));
        assertEquals(118_000L, dragon.getSeat(0).cash());
    }

    @Test
    void spinPhasesEventsSnapshotAndEffectiveCapApi() {
        LifeGameEngine lobby = new LifeGameEngine(CourseType.SHORT_36, RateTier.STANDARD,
                LifeGameEngine.seededRandom(21L));
        assertTrue(lobby.joinSeat(0, "Solo"));
        assertTrue(lobby.addBot(1, BotPersonality.STEADY));
        assertEquals(0L, lobby.getEffectiveCapMinor(), "1 human forces effective free cap");
        assertTrue(lobby.isEffectiveFree());
        assertTrue(lobby.joinSeat(2, "Second"));
        assertEquals(500_000L, lobby.getEffectiveCapMinor());
        assertFalse(lobby.isEffectiveFree());

        LifeGameEngine e = twoHumanScripted(CourseType.SHORT_36, 3);
        var snap0 = e.snapshot();
        assertEquals(Phase.TURN_READY, snap0.phase());
        assertEquals(2, snap0.seats().size());
        assertThrows(UnsupportedOperationException.class,
                () -> snap0.seats().get(0).pets().add(PetType.WOLF_PUP));
        assertTrue(e.stepAutoOnce());
        assertEquals(Phase.SPINNING, e.getPhase());
        assertEquals(0, e.getRevealedRoll());
        assertFalse(e.spinWheel(), "second spin while SPINNING must be rejected");
        assertTrue(e.stepAutoOnce());
        assertEquals(Phase.MOVING, e.getPhase());
        assertTrue(e.getRevealedRoll() >= 1 && e.getRevealedRoll() <= 10);
        assertFalse(e.finishSpinAnimation(), "double reveal must be rejected");
        var events = e.drainEvents();
        assertTrue(events.stream().anyMatch(ev -> ev.message().contains("回転開始")));
        assertTrue(events.stream().anyMatch(ev -> ev.message().contains("ルーレット")));
        assertTrue(e.peekEvents().isEmpty(), "drainEvents clears the buffer");
        assertTrue(e.autoPlayCurrentTurn());
        assertFalse(e.getLastMovedPath().isEmpty(), "moved path must be recorded");
        long cashAtSnapshot = snap0.seats().get(0).cash();
        assertEquals(100_000L, cashAtSnapshot, "snapshot is frozen");
    }

    @Test
    void timeoutUsesSafeBranchAndSkipOptions() {
        LifeGameEngine e = twoHumanScripted(CourseType.LONG_68, 0);
        // Put seat0 on long branch 3 start with a pending branch choice via timeout path:
        // set node to br3 (安全side must be index 0).
        BoardSpace br3 = spaceByLabel(e, "分岐③");
        assertEquals("安全ルート", e.getGraph().space(br3.nextIds().get(0)).label(),
                "safe side must be branch index 0 on every branch");
        e.getSeat(0).setNodeId(br3.id());
        long seq = e.getTurnSeq();
        assertTrue(e.handleTurnTimeout(seq));
        assertTrue(e.getSeat(0).nodeId().equals("") || !e.getSeat(0).nodeId().equals(br3.id()),
                "timeout must move the seat off the branch node");
    }

    // ---------------- Monte Carlo: 5,000 short + 5,000 long ----------------

    @Test
    void monteCarloShortAndLongTenThousandGamesCompleteZeroSum() {
        runMonteCarlo(CourseType.SHORT_36, 5_000, 0x5EED_0001L);
        runMonteCarlo(CourseType.LONG_68, 5_000, 0x5EED_0002L);
    }

    private static void runMonteCarlo(CourseType course, int games, long seedBase) {
        for (int game = 0; game < games; game++) {
            RateTier tier = RateTier.values()[game % RateTier.values().length];
            LifeGameEngine e = new LifeGameEngine(course, tier,
                    LifeGameEngine.seededRandom(seedBase + game * 1_000_003L));
            // Rotate the human count 1..6 across games (multi-human settlements
            // are exercised heavily, not just solo-vs-bot forced-free games).
            int humanCount = 1 + (game % 6);
            int targetSeats = 2 + (game % 5);
            if (targetSeats <= humanCount) {
                targetSeats = Math.min(6, humanCount + 1);
            }
            for (int s = 0; s < targetSeats; s++) {
                if (s < humanCount) {
                    assertTrue(e.joinSeat(s, "Monte" + s), "game " + game);
                } else {
                    BotPersonality p = BotPersonality.values()[(game + s) % 3];
                    assertTrue(e.addBot(s, p));
                }
            }
            for (int s = 0; s < humanCount; s++) {
                assertTrue(e.setReady(s, true));
            }
            assertTrue(e.startMatch(), "game " + game + " course " + course);
            int guard = 0;
            while (e.getPhase() != Phase.SETTLEMENT) {
                assertTrue(e.autoPlayCurrentTurn(), "auto turn failed game " + game);
                if (++guard > 50_000) {
                    fail("game " + game + " did not terminate (deadlock/infinite loop)");
                }
            }
            var plan = e.getSettlementPlan().orElseThrow();
            assertEquals(0L, plan.totalNetMinor(), "zero-sum violated game " + game);
            assertEquals(0L, plan.results().stream().mapToLong(r -> r.human() ? r.netMinor() : 0L).sum());
            for (SeatState s : e.getOccupiedSeats()) {
                assertTrue(s.finished(), "game " + game + " seat " + s.seatIndex() + " never finished");
                assertTrue(s.cash() >= 0L, "cash must never go negative (notes cover deficits)");
                assertTrue(s.totalPins() <= SeatState.MAX_PINS);
            }
            if (e.getHumanCount() <= 1) {
                assertEquals(0L, plan.effectiveCapMinor());
            }
        }
    }
}
