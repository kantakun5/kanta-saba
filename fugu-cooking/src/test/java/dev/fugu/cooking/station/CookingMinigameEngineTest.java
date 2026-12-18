package dev.fugu.cooking.station;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.catalog.IngredientId;
import dev.fugu.cooking.catalog.IngredientToken;
import dev.fugu.cooking.catalog.QualityLogic;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.items.ItemTokenResolver;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CookingMinigameEngineTest {
    @Test
    void cauldronCursorFollowsTriangleWaveWithinUnitRange() {
        double speed = 0.05;
        assertEquals(0.0, CookingMinigameEngine.cauldronCursorAtTick(0, speed), 1e-9);
        assertEquals(0.5, CookingMinigameEngine.cauldronCursorAtTick(10, speed), 1e-9);
        assertEquals(1.0, CookingMinigameEngine.cauldronCursorAtTick(20, speed), 1e-9);
        assertEquals(0.5, CookingMinigameEngine.cauldronCursorAtTick(30, speed), 1e-9);
        assertEquals(0.0, CookingMinigameEngine.cauldronCursorAtTick(40, speed), 1e-9);

        for (long t = 0; t <= 200; t++) {
            double c = CookingMinigameEngine.cauldronCursorAtTick(t, CookingMinigameEngine.CAULDRON_DEFAULT_SPEED_PER_TICK);
            assertTrue(c >= 0.0 && c <= 1.0, "cursor out of [0,1]: " + c);
        }
    }

    @Test
    void cauldronSweetSpotWidens25PercentOnSoulCampfire() {
        double normalWidth = CookingMinigameEngine.sweetSpotWidth(false);
        double soulWidth = CookingMinigameEngine.sweetSpotWidth(true);
        assertEquals(0.24, normalWidth, 1e-9);
        assertEquals(0.30, soulWidth, 1e-9);

        // 0.36 is outside normal [0.38..0.62] but inside soul [0.35..0.65].
        assertFalse(CookingMinigameEngine.isInSweetSpot(0.36, false));
        assertTrue(CookingMinigameEngine.isInSweetSpot(0.36, true));
        assertTrue(CookingMinigameEngine.isInSweetSpot(0.50, false));
        assertFalse(CookingMinigameEngine.isInSweetSpot(0.10, true));
    }

    @Test
    void cauldronSessionHitsAndZeroBurnGuarantee() {
        // Speed 0.05 -> tick 10 is cursor 0.50 (sweet spot), tick 0 is cursor 0.00 (miss).
        CookingMinigameEngine.CauldronSession perfect = new CookingMinigameEngine.CauldronSession(false, 0L, 0.05);
        CookingMinigameEngine.CauldronHitResult r1 = perfect.registerClick(10L);
        assertTrue(r1.hit());
        assertFalse(r1.finished());
        CookingMinigameEngine.CauldronHitResult r2 = perfect.registerClick(10L);
        assertTrue(r2.hit());
        assertTrue(r2.finished());
        assertEquals(2, perfect.scoreBonus());

        CookingMinigameEngine.CauldronSession oneHit = new CookingMinigameEngine.CauldronSession(false, 0L, 0.05);
        assertTrue(oneHit.registerClick(10L).hit());
        assertFalse(oneHit.registerClick(0L).hit());
        assertTrue(oneHit.isFinished());
        assertEquals(1, oneHit.scoreBonus());

        CookingMinigameEngine.CauldronSession missed = new CookingMinigameEngine.CauldronSession(false, 0L, 0.05);
        missed.tick(100L, CookingMinigameEngine.CAULDRON_TIMEOUT_MS);
        assertTrue(missed.isFinished());
        assertEquals(0, missed.scoreBonus());

        // Zero successes never burn/lose the dish: always >= ★1.
        QualityLogic.QualityResult zeroResult = QualityLogic.evaluate(new QualityLogic.QualityInput(
                DishStation.CAULDRON, missed.hits(), false, false, 1, List.of(), FishBonusLogic.FishEvaluation.NONE));
        assertEquals(1, zeroResult.stars());
    }

    @Test
    void actionBarStringsUsePureBmpCharactersOnly() {
        String cauldronBar = CookingMinigameEngine.renderCauldronActionBar(0.5, true, 1, 2);
        assertTrue(cauldronBar.contains("▲"));
        assertTrue(cauldronBar.contains("(1/2)"));
        assertTrue(isAllBmp(cauldronBar), "Non-BMP codepoint in cauldron ActionBar: " + cauldronBar);

        String skilletCue = CookingMinigameEngine.renderSkilletActionBar(0, 2, 3, true);
        assertTrue(skilletCue.contains("◎"));
        assertTrue(skilletCue.contains("(2/3)"));
        assertTrue(isAllBmp(skilletCue), "Non-BMP codepoint in skillet cue ActionBar: " + skilletCue);

        String skilletWait = CookingMinigameEngine.renderSkilletActionBar(-1, 0, 3, false);
        assertTrue(isAllBmp(skilletWait), "Non-BMP codepoint in skillet wait ActionBar: " + skilletWait);
    }

    @Test
    void skilletPitchFlickDetectsUpwardFlickOnly() {
        assertTrue(CookingMinigameEngine.isUpwardPitchFlick(10.0f, -2.0f));
        assertTrue(CookingMinigameEngine.isUpwardPitchFlick(0.0f, -18.5f));
        assertFalse(CookingMinigameEngine.isUpwardPitchFlick(0.0f, -11.9f));
        assertFalse(CookingMinigameEngine.isUpwardPitchFlick(0.0f, 20.0f));
        assertFalse(CookingMinigameEngine.isUpwardPitchFlick(10.0f, 10.0f));
        assertFalse(CookingMinigameEngine.isUpwardPitchFlick(Float.NaN, -20.0f));
        assertFalse(CookingMinigameEngine.isUpwardPitchFlick(0.0f, Float.NEGATIVE_INFINITY));
    }

    @Test
    void skilletSessionThreeTossWindowsSoulWideningAndScoring() {
        long normalWindow = CookingMinigameEngine.skilletWindowDurationMs(false);
        long soulWindow = CookingMinigameEngine.skilletWindowDurationMs(true);
        assertEquals(1100L, normalWindow);
        assertEquals(1375L, soulWindow);

        long[] starts = CookingMinigameEngine.skilletWindowStartsMs();
        assertEquals(3, starts.length);

        // At starts[0] + 1200ms: expired on normal campfire, still valid on soul campfire.
        CookingMinigameEngine.SkilletSession normal = new CookingMinigameEngine.SkilletSession(false);
        CookingMinigameEngine.SkilletSession soul = new CookingMinigameEngine.SkilletSession(true);
        assertFalse(normal.tryTossByPitch(starts[0] + 1200L, 15.0f, -5.0f));
        assertTrue(soul.tryTossByPitch(starts[0] + 1200L, 15.0f, -5.0f));

        // Same window cannot double-trigger; all 3 windows yield +2 score bonus.
        assertFalse(soul.tryTossByPitch(starts[0] + 1250L, 15.0f, -5.0f));
        assertTrue(soul.tryTossByPitch(starts[1] + 200L, 5.0f, -10.0f));
        assertTrue(soul.tryToss(starts[2] + 300L));
        assertEquals(3, soul.successes());
        assertEquals(2, soul.scoreBonus());
        assertTrue(soul.isCompleted(CookingMinigameEngine.SKILLET_DURATION_MS));
        assertFalse(soul.isCompleted(CookingMinigameEngine.SKILLET_DURATION_MS - 1L));

        assertEquals(1, CookingMinigameEngine.skilletScoreBonus(1));
        assertEquals(1, CookingMinigameEngine.skilletScoreBonus(2));
        assertEquals(0, CookingMinigameEngine.skilletScoreBonus(0));
    }

    @Test
    void airborneArcComputesParabolicHeightAndFullFlip() {
        CookingMinigameEngine.AirbornePose start = CookingMinigameEngine.airborneArc(0.0);
        assertEquals(0.0, start.yOffset(), 1e-9);
        assertEquals(0.0, start.rotationRad(), 1e-9);

        CookingMinigameEngine.AirbornePose apex = CookingMinigameEngine.airborneArc(0.5);
        assertEquals(CookingMinigameEngine.DEFAULT_TOSS_PEAK_HEIGHT, apex.yOffset(), 1e-9);
        assertEquals(Math.PI, apex.rotationRad(), 1e-9);

        CookingMinigameEngine.AirbornePose end = CookingMinigameEngine.airborneArc(1.0);
        assertEquals(0.0, end.yOffset(), 1e-9);
        assertEquals(2.0 * Math.PI, end.rotationRad(), 1e-9);
    }

    @Test
    void potStateEnforcesCapsAndTenSecondFishGuard() {
        CookingPotState state = new CookingPotState();
        ItemTokenResolver.ResolvedItem rice = new ItemTokenResolver.ResolvedItem(
                IngredientToken.ofIngredient(IngredientId.RICE), Optional.empty(), "", false);
        ItemTokenResolver.ResolvedItem dashi = new ItemTokenResolver.ResolvedItem(
                IngredientToken.ofSeasoning(SeasoningType.SECRET_DASHI), Optional.empty(), "", false);

        for (int i = 0; i < CookingPotState.MAX_MAIN_INGREDIENTS; i++) {
            assertTrue(state.addIngredient(rice, null, false, null));
        }
        assertFalse(state.addIngredient(rice, null, false, null));

        for (int i = 0; i < CookingPotState.MAX_SEASONINGS; i++) {
            assertTrue(state.addIngredient(dashi, null, false, null));
        }
        assertFalse(state.addIngredient(dashi, null, false, null));
        assertEquals(5, state.mainIngredientCount());
        assertEquals(2, state.seasoningCount());

        FishBonusLogic.FishInput epicFish = FishBonusLogic.FishInput.of("ryugu_no_tsukai", "EPIC", 210.0);
        ItemTokenResolver.ResolvedItem epicResolved = new ItemTokenResolver.ResolvedItem(
                IngredientToken.ofCustomFish("ryugu_no_tsukai"), Optional.of(epicFish), "釣り人", false);
        assertTrue(CookingPotState.requiresFishGuard(epicResolved));

        FishBonusLogic.FishInput commonFish = FishBonusLogic.FishInput.of("aji", "COMMON", 25.0);
        ItemTokenResolver.ResolvedItem commonResolved = new ItemTokenResolver.ResolvedItem(
                IngredientToken.ofCustomFish("aji"), Optional.of(commonFish), "釣り人", false);
        assertFalse(CookingPotState.requiresFishGuard(commonResolved));

        UUID playerId = UUID.randomUUID();
        long t0 = 1_000_000L;
        state.setPendingFishConfirm(playerId, epicResolved.token(), "リュウグウノツカイ", null, false, t0);
        assertFalse(state.consumeValidPendingFishConfirm(playerId, epicResolved.token(), t0 + 10_001L));

        state.setPendingFishConfirm(playerId, epicResolved.token(), "リュウグウノツカイ", null, true, t0);
        assertTrue(state.validPendingFishConfirm(playerId, t0 + 5_000L).isPresent());
        assertTrue(state.clearPendingFishConfirmFor(playerId));
        assertFalse(state.consumeValidPendingFishConfirm(playerId, epicResolved.token(), t0 + 6_000L));

        state.setPendingFishConfirm(playerId, epicResolved.token(), "リュウグウノツカイ", null, false, t0);
        // P0-2: same-tick / < 250ms confirmation must be rejected to block offhand double-fire bypass.
        assertFalse(state.consumeValidPendingFishConfirm(playerId, epicResolved.token(), t0));
        assertFalse(state.consumeValidPendingFishConfirm(playerId, epicResolved.token(), t0 + 249L));
        assertTrue(state.consumeValidPendingFishConfirm(playerId, epicResolved.token(), t0 + 250L));
        assertFalse(state.consumeValidPendingFishConfirm(playerId, epicResolved.token(), t0 + 9_999L));

        state.setPendingFishConfirm(playerId, epicResolved.token(), "リュウグウノツカイ", null, false, t0);
        assertTrue(state.consumeValidPendingFishConfirm(playerId, epicResolved.token(), t0 + 9_999L));
        assertFalse(state.consumeValidPendingFishConfirm(playerId, epicResolved.token(), t0 + 9_999L));

        // P1-4: CookingPotState.fishInputs preserves catcherName from ResolvedItem.
        CookingPotState fishPot = new CookingPotState();
        assertTrue(fishPot.addIngredient(epicResolved, null, false, null));
        List<FishBonusLogic.FishInput> extracted = fishPot.fishInputs();
        assertEquals(1, extracted.size());
        assertEquals("釣り人", extracted.get(0).catcherName());
    }

    @Test
    void cuttingBoardThreeBeatWindowsAndScoring() {
        assertEquals(5_200L, CookingMinigameEngine.CUTTING_BOARD_DURATION_MS);
        assertEquals(1_050L, CookingMinigameEngine.CUTTING_BOARD_WINDOW_MS);
        long[] starts = CookingMinigameEngine.cuttingBoardWindowStartsMs();
        assertArrayEquals(new long[] {700L, 2_100L, 3_500L}, starts);

        CookingMinigameEngine.CuttingBoardSession session = new CookingMinigameEngine.CuttingBoardSession();
        assertFalse(session.registerChop(0L));
        assertFalse(session.registerChop(699L));
        assertTrue(session.registerChop(700L));
        assertFalse(session.registerChop(800L)); // same window cannot double-trigger
        assertFalse(session.registerChop(1_750L)); // window 0 expired (700+1050)
        assertTrue(session.registerChop(2_100L));
        assertTrue(session.registerChop(3_500L + 1_049L));
        assertEquals(3, session.successes());
        assertEquals(2, session.scoreBonus());
        assertFalse(session.isFinished());
        assertTrue(session.tick(CookingMinigameEngine.CUTTING_BOARD_DURATION_MS));
        assertTrue(session.isFinished());
        assertFalse(session.registerChop(700L)); // finished: no more hits

        CookingMinigameEngine.CuttingBoardSession oneHit = new CookingMinigameEngine.CuttingBoardSession();
        assertTrue(oneHit.registerChop(2_100L));
        assertEquals(1, oneHit.scoreBonus());
        assertEquals(0, CookingMinigameEngine.cuttingBoardScoreBonus(0));
        assertTrue(isAllBmp(session.renderActionBar(700L)));
        assertTrue(isAllBmp(CookingMinigameEngine.renderCuttingBoardActionBar(700L, 1)));
    }

    @Test
    void stoneOvenGoldenAndGoodBandsWithNoBurnLoss() {
        assertEquals(6_500L, CookingMinigameEngine.STONE_OVEN_DURATION_MS);
        CookingMinigameEngine.StoneOvenSession probe = new CookingMinigameEngine.StoneOvenSession();
        assertEquals(0.0, probe.progress01(0L), 1e-9);
        assertEquals(0.5, probe.progress01(3_250L), 1e-9);
        assertEquals(1.0, probe.progress01(6_500L), 1e-9);
        assertEquals(1.0, probe.progress01(99_999L), 1e-9);

        // Golden band [0.48, 0.72] -> 2 (boundaries inclusive).
        assertEquals(2, CookingMinigameEngine.StoneOvenSession.successesForProgress(0.48));
        assertEquals(2, CookingMinigameEngine.StoneOvenSession.successesForProgress(0.60));
        assertEquals(2, CookingMinigameEngine.StoneOvenSession.successesForProgress(0.72));
        // Good band [0.35, 0.48) / (0.72, 0.88] -> 1.
        assertEquals(1, CookingMinigameEngine.StoneOvenSession.successesForProgress(0.35));
        assertEquals(1, CookingMinigameEngine.StoneOvenSession.successesForProgress(0.47));
        assertEquals(1, CookingMinigameEngine.StoneOvenSession.successesForProgress(0.73));
        assertEquals(1, CookingMinigameEngine.StoneOvenSession.successesForProgress(0.88));
        // Outside / timeout -> 0, never burns.
        assertEquals(0, CookingMinigameEngine.StoneOvenSession.successesForProgress(0.0));
        assertEquals(0, CookingMinigameEngine.StoneOvenSession.successesForProgress(0.34));
        assertEquals(0, CookingMinigameEngine.StoneOvenSession.successesForProgress(0.89));
        assertEquals(0, CookingMinigameEngine.StoneOvenSession.successesForProgress(1.0));

        CookingMinigameEngine.StoneOvenSession golden = new CookingMinigameEngine.StoneOvenSession();
        assertEquals(2, golden.pullOut(3_250L)); // p = 0.50
        assertTrue(golden.isFinished());
        assertEquals(2, golden.scoreBonus());

        CookingMinigameEngine.StoneOvenSession good = new CookingMinigameEngine.StoneOvenSession();
        assertEquals(1, good.pullOut(2_600L)); // p = 0.40
        assertEquals(1, good.scoreBonus());

        CookingMinigameEngine.StoneOvenSession timedOut = new CookingMinigameEngine.StoneOvenSession();
        assertTrue(timedOut.tick(CookingMinigameEngine.STONE_OVEN_DURATION_MS));
        assertEquals(0, timedOut.successes());
        QualityLogic.QualityResult zeroResult = QualityLogic.evaluate(new QualityLogic.QualityInput(
                DishStation.STONE_OVEN, timedOut.successes(), false, false, 1, List.of(), FishBonusLogic.FishEvaluation.NONE));
        assertEquals(1, zeroResult.stars()); // ★1 completion guaranteed, no burn loss

        assertTrue(isAllBmp(CookingMinigameEngine.renderStoneOvenActionBar(3_250L)));
        assertTrue(CookingMinigameEngine.renderStoneOvenActionBar(3_250L).contains("こんがり帯"));
    }

    @Test
    void cafeCounterThreeStepsAndScoring() {
        assertEquals(5_400L, CookingMinigameEngine.CAFE_COUNTER_DURATION_MS);
        assertEquals(1_150L, CookingMinigameEngine.CAFE_COUNTER_WINDOW_MS);
        assertArrayEquals(new long[] {650L, 2_150L, 3_650L}, CookingMinigameEngine.cafeCounterWindowStartsMs());

        CookingMinigameEngine.CafeCounterSession session = new CookingMinigameEngine.CafeCounterSession();
        assertFalse(session.registerStep(649L));
        assertTrue(session.registerStep(650L)); // step 1: シェイク
        assertFalse(session.registerStep(700L)); // same window cannot double-trigger
        assertFalse(session.registerStep(1_800L)); // 650+1150 expired
        assertTrue(session.registerStep(2_150L)); // step 2: クリーム
        assertTrue(session.registerStep(3_650L + 1_149L)); // step 3: 仕上げ
        assertEquals(3, session.successes());
        assertEquals(2, session.scoreBonus());
        assertTrue(session.tick(CookingMinigameEngine.CAFE_COUNTER_DURATION_MS));
        assertTrue(session.isFinished());

        CookingMinigameEngine.CafeCounterSession oneStep = new CookingMinigameEngine.CafeCounterSession();
        assertTrue(oneStep.registerStep(650L));
        assertEquals(1, oneStep.scoreBonus());
        assertEquals(0, CookingMinigameEngine.cafeCounterScoreBonus(0));
        assertTrue(isAllBmp(session.renderActionBar(650L)));
        assertTrue(isAllBmp(CookingMinigameEngine.renderCafeCounterActionBar(650L, 0)));
        assertTrue(CookingMinigameEngine.renderCafeCounterActionBar(650L, 0).contains("シェイク"));
    }

    @Test
    void cafeCounterPitchFlickOnlyAcceptedOnFirstStep() {
        CookingMinigameEngine.CafeCounterSession session = new CookingMinigameEngine.CafeCounterSession();
        assertEquals(0, session.activeWindowIndex(650L));
        assertEquals(1, session.activeWindowIndex(2_150L));
        assertEquals(2, session.activeWindowIndex(3_650L));
        assertEquals(-1, session.activeWindowIndex(0L));
        assertEquals(-1, session.activeWindowIndex(1_800L)); // 650+1150 expired, next window not yet open
        assertEquals(-1, session.activeWindowIndex(CookingMinigameEngine.CAFE_COUNTER_DURATION_MS));

        // P2-1: flicks on steps 2/3 are rejected and do not consume the window.
        assertFalse(session.registerStep(2_150L, true));
        assertFalse(session.registerStep(3_650L, true));
        assertEquals(0, session.successes());

        // Step 1 flick succeeds.
        assertTrue(session.registerStep(650L, true));
        assertEquals(1, session.successes());

        // Even after step 1, flicks still cannot complete steps 2/3.
        assertFalse(session.registerStep(2_150L, true));
        assertEquals(1, session.successes());

        // Right clicks (fromPitchFlick=false) complete steps 2 and 3; the earlier
        // rejected flick at 2150ms did not consume that window.
        assertTrue(session.registerStep(2_150L, false));
        assertTrue(session.registerStep(3_650L, false));
        assertEquals(3, session.successes());
    }

    @Test
    void cafeCounterRightClickAllThreeStepsSucceed() {
        CookingMinigameEngine.CafeCounterSession session = new CookingMinigameEngine.CafeCounterSession();
        assertTrue(session.registerStep(650L, false));
        assertTrue(session.registerStep(2_150L, false));
        assertTrue(session.registerStep(3_650L, false));
        assertEquals(3, session.successes());
        assertEquals(2, session.scoreBonus());

        // The 1-arg overload delegates to the right-click path (fromPitchFlick=false).
        CookingMinigameEngine.CafeCounterSession legacy = new CookingMinigameEngine.CafeCounterSession();
        assertTrue(legacy.registerStep(650L));
        assertTrue(legacy.registerStep(2_150L));
        assertTrue(legacy.registerStep(3_650L));
        assertEquals(3, legacy.successes());
    }

    @Test
    void smokerAgingStagesBoundariesAndThreeStarForce() {
        var logic = CookingMinigameEngine.SmokerAgingLogic.class;
        assertNotNull(logic);
        var stage0 = CookingMinigameEngine.SmokerAgingLogic.SmokerStage.STAGE_0_AGING;
        var stage1 = CookingMinigameEngine.SmokerAgingLogic.SmokerStage.STAGE_1_READY;
        var stage2 = CookingMinigameEngine.SmokerAgingLogic.SmokerStage.STAGE_2_READY;
        var stage3 = CookingMinigameEngine.SmokerAgingLogic.SmokerStage.STAGE_3_MASTER;

        int s1 = 120;
        int s2 = 240;
        int s3 = 360;
        assertEquals(stage0, CookingMinigameEngine.SmokerAgingLogic.evaluate(0L, s1, s2, s3));
        assertEquals(stage0, CookingMinigameEngine.SmokerAgingLogic.evaluate(119L, s1, s2, s3));
        assertEquals(stage1, CookingMinigameEngine.SmokerAgingLogic.evaluate(120L, s1, s2, s3));
        assertEquals(stage1, CookingMinigameEngine.SmokerAgingLogic.evaluate(239L, s1, s2, s3));
        assertEquals(stage2, CookingMinigameEngine.SmokerAgingLogic.evaluate(240L, s1, s2, s3));
        assertEquals(stage2, CookingMinigameEngine.SmokerAgingLogic.evaluate(359L, s1, s2, s3));
        assertEquals(stage3, CookingMinigameEngine.SmokerAgingLogic.evaluate(360L, s1, s2, s3));
        assertEquals(stage3, CookingMinigameEngine.SmokerAgingLogic.evaluate(10_000L, s1, s2, s3));

        assertEquals(0, CookingMinigameEngine.SmokerAgingLogic.minigameSuccessesForStage(stage0));
        assertEquals(0, CookingMinigameEngine.SmokerAgingLogic.minigameSuccessesForStage(stage1));
        assertEquals(2, CookingMinigameEngine.SmokerAgingLogic.minigameSuccessesForStage(stage2));
        assertEquals(2, CookingMinigameEngine.SmokerAgingLogic.minigameSuccessesForStage(stage3));

        assertFalse(CookingMinigameEngine.SmokerAgingLogic.forcesThreeStars(stage0));
        assertFalse(CookingMinigameEngine.SmokerAgingLogic.forcesThreeStars(stage1));
        assertFalse(CookingMinigameEngine.SmokerAgingLogic.forcesThreeStars(stage2));
        assertTrue(CookingMinigameEngine.SmokerAgingLogic.forcesThreeStars(stage3));

        assertEquals(120L, CookingMinigameEngine.SmokerAgingLogic.remainingToNextStageSec(0L, s1, s2, s3));
        assertEquals(1L, CookingMinigameEngine.SmokerAgingLogic.remainingToNextStageSec(119L, s1, s2, s3));
        assertEquals(120L, CookingMinigameEngine.SmokerAgingLogic.remainingToNextStageSec(120L, s1, s2, s3));
        assertEquals(1L, CookingMinigameEngine.SmokerAgingLogic.remainingToNextStageSec(239L, s1, s2, s3));
        assertEquals(120L, CookingMinigameEngine.SmokerAgingLogic.remainingToNextStageSec(240L, s1, s2, s3));
        assertEquals(1L, CookingMinigameEngine.SmokerAgingLogic.remainingToNextStageSec(359L, s1, s2, s3));
        assertEquals(0L, CookingMinigameEngine.SmokerAgingLogic.remainingToNextStageSec(360L, s1, s2, s3));

        assertTrue(CookingMinigameEngine.SmokerAgingLogic.formatStatusLabel(stage3, 360L, s1, s2, s3).contains("★3"));
        assertTrue(isAllBmp(CookingMinigameEngine.SmokerAgingLogic.formatStatusLabel(0L, s1, s2, s3)));

        // STAGE_3_MASTER forces ★3 through QualityLogic; STAGE_2 guarantees the +2 bonus (★2).
        QualityLogic.QualityResult master = QualityLogic.evaluate(new QualityLogic.QualityInput(
                DishStation.SMOKER_HEARTH,
                CookingMinigameEngine.SmokerAgingLogic.minigameSuccessesForStage(stage3),
                false, false, 1, List.of(), FishBonusLogic.FishEvaluation.NONE,
                CookingMinigameEngine.SmokerAgingLogic.forcesThreeStars(stage3)));
        assertEquals(3, master.stars());
        assertTrue(master.forceThreeStars());
        QualityLogic.QualityResult stage2Result = QualityLogic.evaluate(new QualityLogic.QualityInput(
                DishStation.SMOKER_HEARTH,
                CookingMinigameEngine.SmokerAgingLogic.minigameSuccessesForStage(stage2),
                false, false, 1, List.of(), FishBonusLogic.FishEvaluation.NONE,
                CookingMinigameEngine.SmokerAgingLogic.forcesThreeStars(stage2)));
        assertEquals(2, stage2Result.stars());
    }

    private static boolean isAllBmp(String text) {
        return text.codePoints().allMatch(cp -> cp <= 0xFFFF);
    }
}
