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

        FishBonusLogic.FishInput epicFish = FishBonusLogic.FishInput.of("ryugu_oarfish", "EPIC", 210.0);
        ItemTokenResolver.ResolvedItem epicResolved = new ItemTokenResolver.ResolvedItem(
                IngredientToken.ofCustomFish("ryugu_oarfish"), Optional.of(epicFish), "釣り人", false);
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

    private static boolean isAllBmp(String text) {
        return text.codePoints().allMatch(cp -> cp <= 0xFFFF);
    }
}
