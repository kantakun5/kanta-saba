package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** B-268 精錬リスナーの純関数判定（Crafter・レシピ整合）のテスト。 */
class BossRefineCraftListenerTest {
    private static BossRefineCatalog.MatrixSlot raw(
            BossRefineCatalog.RefineDefinition definition, int amount) {
        return new BossRefineCatalog.MatrixSlot(
                definition.baseMaterialName(), definition.residueId(), null, amount);
    }

    private static BossRefineCatalog.MatrixSlot coal(int amount) {
        return new BossRefineCatalog.MatrixSlot("COAL", null, null, amount);
    }

    private static BossRefineCatalog.RefineDefinition def(String bossId) {
        return BossRefineCatalog.byBossId(bossId).orElseThrow();
    }

    @Test
    void decideCrafterReplacesWhenRecipeAndGridAgree() {
        BossRefineCraftListener.CrafterDecision decision =
                BossRefineCraftListener.decideCrafter(
                        true, false, Optional.of(def("chogath")), List.of(raw(def("chogath"), 1), coal(1)));
        assertEquals(BossRefineCraftListener.CrafterAction.REPLACE_RESULT, decision.action());
        assertEquals("chogath_refined", decision.matched().orElseThrow().refinedId());

        // レシピ定義が取れない場合でも結果精錬残滓＋一致グリッドなら差し替え。
        BossRefineCraftListener.CrafterDecision byResult =
                BossRefineCraftListener.decideCrafter(
                        false, true, Optional.empty(), List.of(raw(def("iron_warden"), 1), coal(1)));
        assertEquals(BossRefineCraftListener.CrafterAction.REPLACE_RESULT, byResult.action());
        assertEquals("iron_warden_refined", byResult.matched().orElseThrow().refinedId());
    }

    @Test
    void decideCrafterCancelsPlainWrongBossAndRecipeMismatch() {
        // 素の同素材 + 石炭 → 取り消し。
        assertEquals(
                BossRefineCraftListener.CrafterAction.CANCEL,
                BossRefineCraftListener.decideCrafter(
                                true,
                                false,
                                Optional.of(def("nikillum")),
                                List.of(
                                        new BossRefineCatalog.MatrixSlot(
                                                "IRON_INGOT", null, null, 1),
                                        coal(1)))
                        .action());
        // レシピ定義とグリッドのボス種別が食い違う → 取り消し。
        assertEquals(
                BossRefineCraftListener.CrafterAction.CANCEL,
                BossRefineCraftListener.decideCrafter(
                                true,
                                false,
                                Optional.of(def("nikillum")),
                                List.of(raw(def("chogath"), 1), coal(1)))
                        .action());
        // 結果が精錬残滓でもグリッド不一致 → 取り消し。
        assertEquals(
                BossRefineCraftListener.CrafterAction.CANCEL,
                BossRefineCraftListener.decideCrafter(
                                false, true, Optional.empty(), List.of(coal(1)))
                        .action());
        assertEquals(
                BossRefineCraftListener.CrafterAction.CANCEL,
                BossRefineCraftListener.decideCrafter(
                                true, false, Optional.empty(), List.of())
                        .action());
    }

    @Test
    void decideCrafterPassesThroughNonRefineRecipesUntouched() {
        assertEquals(
                BossRefineCraftListener.CrafterAction.PASS_THROUGH,
                BossRefineCraftListener.decideCrafter(
                                false,
                                false,
                                Optional.empty(),
                                List.of(raw(def("nikillum"), 1), coal(1)))
                        .action());
        assertTrue(
                BossRefineCraftListener.decideCrafter(
                                false, false, Optional.empty(), List.of())
                        .matched()
                        .isEmpty());
    }

    @Test
    void recipeMatchesRequiresAgreementWhenRecipeDefinitionPresent() {
        assertTrue(
                BossRefineCraftListener.recipeMatches(
                        Optional.of(def("glacies_mech")), Optional.of(def("glacies_mech"))));
        assertTrue(
                BossRefineCraftListener.recipeMatches(
                        Optional.empty(), Optional.of(def("glacies_mech"))));
        assertFalse(
                BossRefineCraftListener.recipeMatches(
                        Optional.of(def("glacies_mech")), Optional.of(def("ashvald"))));
        assertFalse(
                BossRefineCraftListener.recipeMatches(
                        Optional.of(def("glacies_mech")), Optional.empty()));
        assertFalse(
                BossRefineCraftListener.recipeMatches(Optional.empty(), Optional.empty()));
    }

    @Test
    void crafterGridSlotsDropResultSlotWhenContentsExceedNine() {
        ArrayList<BossRefineCatalog.MatrixSlot> contents =
                new ArrayList<>(List.of(raw(def("void_sovereign"), 1), coal(1)));
        for (int i = 0; i < 7; i++) {
            contents.add(new BossRefineCatalog.MatrixSlot("", null, null, 0));
        }
        contents.add(coal(1)); // 結果枠（10番目）
        List<BossRefineCatalog.MatrixSlot> grid = BossRefineCraftListener.crafterGridSlots(contents);
        assertEquals(9, grid.size());
        assertEquals(
                "void_sovereign_refined",
                BossRefineCatalog.matchesMatrix(grid).orElseThrow().refinedId());
        assertEquals(List.of(), BossRefineCraftListener.crafterGridSlots(null));
        assertEquals(
                2,
                BossRefineCraftListener.crafterGridSlots(List.of(coal(1), coal(1))).size());
    }
}
