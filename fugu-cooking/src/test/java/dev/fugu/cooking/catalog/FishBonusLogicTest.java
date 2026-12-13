package dev.fugu.cooking.catalog;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class FishBonusLogicTest {
    @Test
    void catalogContainsAll35SpeciesAcross5Rarities() {
        assertEquals(35, FishBonusLogic.allSpecies().size());
        long common = countRarity(FishBonusLogic.FishRarity.COMMON);
        long uncommon = countRarity(FishBonusLogic.FishRarity.UNCOMMON);
        long rare = countRarity(FishBonusLogic.FishRarity.RARE);
        long epic = countRarity(FishBonusLogic.FishRarity.EPIC);
        long legendary = countRarity(FishBonusLogic.FishRarity.LEGENDARY);
        assertEquals(12, common);
        assertEquals(10, uncommon);
        assertEquals(7, rare);
        assertEquals(4, epic);
        assertEquals(2, legendary);
    }

    @Test
    void preferredFishAndBigCatchGrantExpectedBonuses() {
        DishDefinition sashimi = DishCatalog.byId("fugu_sashimi").orElseThrow();
        FishBonusLogic.FishInput bigTorafugu =
                FishBonusLogic.FishInput.of("torafugu", "UNCOMMON", 112.5);
        FishBonusLogic.FishEvaluation eval = FishBonusLogic.evaluate(List.of(bigTorafugu), sashimi);
        assertTrue(eval.matchedPreferredFish());
        assertTrue(eval.hasBigCatch());
        assertFalse(eval.requiresConfirmGuard());
        // UNCOMMON(+1) + preferred(+1) + bigCatch(+1) = 3
        assertEquals(3, eval.qualityBonus());
        assertEquals(1, eval.extraServings());
    }

    @Test
    void netherLavaAndEndHabitatsGrantSpecialBuffs() {
        FishBonusLogic.FishEvaluation lava = FishBonusLogic.evaluate(
                List.of(FishBonusLogic.FishInput.of("nether_lava_eel", "RARE", 85.0)), null);
        assertEquals("NETHER_LAVA", lava.habitatTag());
        assertTrue(lava.bonusBuffs().stream().anyMatch(b -> "FIRE_RESISTANCE".equals(b.effectType())));

        FishBonusLogic.FishEvaluation end = FishBonusLogic.evaluate(
                List.of(FishBonusLogic.FishInput.of("chorus_koi", "RARE", 70.0)), null);
        assertEquals("END", end.habitatTag());
        assertTrue(end.bonusBuffs().stream().anyMatch(b -> "NIGHT_VISION".equals(b.effectType())));
        assertTrue(end.bonusBuffs().stream().anyMatch(b -> "SLOW_FALLING".equals(b.effectType())));
    }

    @Test
    void epicAndLegendaryTriggerGuardAndLegendaryForcesThreeStars() {
        FishBonusLogic.FishInput epic = FishBonusLogic.FishInput.of("ryugu_oarfish", "EPIC", 210.0);
        assertTrue(FishBonusLogic.requiresConfirmationGuard(epic));
        assertFalse(FishBonusLogic.requiresConfirmationGuard(
                FishBonusLogic.FishInput.of("kuromaguro", "RARE", 130.0)));

        FishBonusLogic.FishInput legend = FishBonusLogic.FishInput.of("golden_fugu_king", "LEGENDARY", 320.0);
        FishBonusLogic.FishEvaluation eval = FishBonusLogic.evaluate(List.of(legend), null);
        assertTrue(eval.requiresConfirmGuard());
        assertTrue(eval.forceThreeStars());
        assertTrue(eval.hasLegendary());
        assertTrue(eval.broadcastAnnouncement());
        assertEquals("伝説を捌きし料理人", FishBonusLogic.LEGENDARY_HIDDEN_TITLE);
        assertEquals(FishBonusLogic.LEGENDARY_HIDDEN_TITLE, eval.hiddenTitleUnlock());
    }

    @Test
    void catcherNameAndMultiFishPriorityChooseBestFish() {
        DishDefinition funamori = DishCatalog.byId("seafood_funamori").orElseThrow();
        FishBonusLogic.FishInput smallFuna = FishBonusLogic.FishInput.of("funa", "COMMON", 20.0, "BotA");
        FishBonusLogic.FishInput legendFugu = FishBonusLogic.FishInput.of("golden_fugu_king", "LEGENDARY", 300.0, "Taro");
        FishBonusLogic.FishEvaluation eval = FishBonusLogic.evaluate(List.of(smallFuna, legendFugu), funamori);
        assertTrue(eval.hasLegendary());
        assertTrue(eval.hasBigCatch());
        assertTrue(eval.fishCredit().contains("Taro"));
        assertTrue(eval.fishCredit().contains("300.0cm"));
        assertTrue(eval.fishCredit().contains("伝説の黄金フグ王"));
        assertTrue(FishBonusLogic.isBigCatchCredit(eval.fishCredit()));

        // Same rarity: preferred dish fish (torafugu) beats larger non-preferred (madai) for fugu_sashimi
        DishDefinition sashimi = DishCatalog.byId("fugu_sashimi").orElseThrow();
        FishBonusLogic.FishInput madai = FishBonusLogic.FishInput.of("madai", "UNCOMMON", 90.0, "Other");
        FishBonusLogic.FishInput torafugu = FishBonusLogic.FishInput.of("torafugu", "UNCOMMON", 65.5, "fugubot2");
        FishBonusLogic.FishEvaluation sashEval = FishBonusLogic.evaluate(List.of(madai, torafugu), sashimi);
        assertEquals("fugubot2釣獲 65.5cm トラフグ", sashEval.fishCredit());
    }

    private static long countRarity(FishBonusLogic.FishRarity rarity) {
        return FishBonusLogic.allSpecies().values().stream()
                .filter(s -> s.rarity() == rarity)
                .count();
    }
}
