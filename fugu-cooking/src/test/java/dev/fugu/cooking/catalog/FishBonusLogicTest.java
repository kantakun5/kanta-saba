package dev.fugu.cooking.catalog;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class FishBonusLogicTest {
    @Test
    void catalogContainsAll67SpeciesAcross5Rarities() {
        assertEquals(67, FishBonusLogic.allSpecies().size());
        long common = countRarity(FishBonusLogic.FishRarity.COMMON);
        long uncommon = countRarity(FishBonusLogic.FishRarity.UNCOMMON);
        long rare = countRarity(FishBonusLogic.FishRarity.RARE);
        long epic = countRarity(FishBonusLogic.FishRarity.EPIC);
        long legendary = countRarity(FishBonusLogic.FishRarity.LEGENDARY);
        assertEquals(20, common);
        assertEquals(19, uncommon);
        assertEquals(14, rare);
        assertEquals(11, epic);
        assertEquals(3, legendary);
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
                List.of(FishBonusLogic.FishInput.of("lava_utsubo_king", "EPIC", 85.0)), null);
        assertEquals("NETHER_LAVA", lava.habitatTag());
        assertTrue(lava.bonusBuffs().stream().anyMatch(b -> "FIRE_RESISTANCE".equals(b.effectType())));

        FishBonusLogic.FishEvaluation end = FishBonusLogic.evaluate(
                List.of(FishBonusLogic.FishInput.of("chorus_coelacanth", "EPIC", 70.0)), null);
        assertEquals("END", end.habitatTag());
        assertTrue(end.bonusBuffs().stream().anyMatch(b -> "NIGHT_VISION".equals(b.effectType())));
        assertTrue(end.bonusBuffs().stream().anyMatch(b -> "SLOW_FALLING".equals(b.effectType())));
    }

    @Test
    void epicAndLegendaryTriggerGuardAndLegendaryForcesThreeStars() {
        FishBonusLogic.FishInput epic = FishBonusLogic.FishInput.of("ryugu_no_tsukai", "EPIC", 210.0);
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

    @Test
    void newSpeciesDisplayNamesComeFromSharedCatalog() {
        assertEquals("うお(笑)", FishBonusLogic.displayNameFor("uo_wara"));
        assertEquals("Q:お前を消す方法", FishBonusLogic.displayNameFor("omaewo_kesu_houhou"));
        assertEquals("カジキ", FishBonusLogic.displayNameFor("kajiki"));
        assertEquals("しょう油差し", FishBonusLogic.displayNameFor("shouyu_sashi"));
        // B-255 new species
        assertEquals("イカ", FishBonusLogic.displayNameFor("ika"));
        assertEquals("タナゴ", FishBonusLogic.displayNameFor("tanago"));
        assertEquals("キンサケ", FishBonusLogic.displayNameFor("kinsyake"));
        assertEquals("タコ", FishBonusLogic.displayNameFor("tako"));
        assertEquals("カメ", FishBonusLogic.displayNameFor("kame"));
        assertEquals("ピンククラゲ", FishBonusLogic.displayNameFor("pinkkurage"));
        assertEquals("アカイカ", FishBonusLogic.displayNameFor("akaika"));
        assertEquals("タツノオトシゴ", FishBonusLogic.displayNameFor("tatunootoshigo"));
        assertEquals("ウシガエル", FishBonusLogic.displayNameFor("ushigaeru"));
        assertEquals("マンボウ", FishBonusLogic.displayNameFor("manbo"));
        assertEquals("クリオネ", FishBonusLogic.displayNameFor("kurione"));
        assertEquals("ブラックバス", FishBonusLogic.displayNameFor("black_bass"));
        for (String id : List.of("ika", "manbo", "kurione", "ushigaeru")) {
            assertEquals(FishBonusLogic.FishHabitat.OVERWORLD, FishBonusLogic.resolveHabitat(id), id);
            assertTrue(FishBonusLogic.findSpecies(id).isPresent(), id);
        }
    }

    @Test
    void goldKantaFishAndStarlightWhaleGrantEndBuffs() {
        assertEquals(FishBonusLogic.FishHabitat.END, FishBonusLogic.resolveHabitat("gold_kanta_fish"));
        assertEquals(FishBonusLogic.FishHabitat.END, FishBonusLogic.resolveHabitat("starlight_whale"));
        for (String fishId : List.of("gold_kanta_fish", "starlight_whale")) {
            FishBonusLogic.FishEvaluation eval = FishBonusLogic.evaluate(
                    List.of(FishBonusLogic.FishInput.of(fishId, "LEGENDARY", 300.0)), null);
            assertTrue(
                    eval.bonusBuffs().stream().anyMatch(b -> "NIGHT_VISION".equals(b.effectType())), fishId);
            assertTrue(
                    eval.bonusBuffs().stream().anyMatch(b -> "SLOW_FALLING".equals(b.effectType())), fishId);
            assertFalse(
                    eval.bonusBuffs().stream().anyMatch(b -> "FIRE_RESISTANCE".equals(b.effectType())), fishId);
        }
    }

    @Test
    void magmaMaguroGrantsNetherLavaBuff() {
        assertEquals(FishBonusLogic.FishHabitat.NETHER_LAVA, FishBonusLogic.resolveHabitat("magma_maguro"));
        FishBonusLogic.FishEvaluation eval = FishBonusLogic.evaluate(
                List.of(FishBonusLogic.FishInput.of("magma_maguro", "RARE", 120.0)), null);
        assertEquals("NETHER_LAVA", eval.habitatTag());
        assertTrue(eval.bonusBuffs().stream().anyMatch(b -> "FIRE_RESISTANCE".equals(b.effectType())));
    }

    @Test
    void everyDishPreferredFishIdExistsInCatalog() {
        for (DishDefinition dish : DishCatalog.allDishes()) {
            for (String fishId : dish.preferredFishIds()) {
                assertTrue(
                        FishBonusLogic.findSpecies(fishId).isPresent(),
                        dish.id() + " preferred fish missing: " + fishId);
            }
        }
        // shrimp_doria's dead "katsuo" was replaced with the real species "suzuki"
        DishDefinition shrimpDoria = DishCatalog.byId("shrimp_doria").orElseThrow();
        assertTrue(shrimpDoria.preferredFishIds().contains("suzuki"));
        assertFalse(shrimpDoria.preferredFishIds().contains("katsuo"));
    }

    private static long countRarity(FishBonusLogic.FishRarity rarity) {
        return FishBonusLogic.allSpecies().values().stream()
                .filter(s -> s.rarity() == rarity)
                .count();
    }
}
