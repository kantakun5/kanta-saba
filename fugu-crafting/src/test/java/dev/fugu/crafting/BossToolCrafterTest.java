package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** B-251 自動作業台（CrafterCraftEvent）判定の純関数テスト。 */
class BossToolCrafterTest {
    private static BossToolCatalog.MatrixSlot slot(String material, String refinedId) {
        return new BossToolCatalog.MatrixSlot(material, refinedId, 1);
    }

    private static List<BossToolCatalog.MatrixSlot> validWhetstoneGrid() {
        return List.of(
                slot("IRON_INGOT", "nikillum_refined"),
                slot("IRON_INGOT", null),
                slot("", null),
                slot("", null),
                slot("", null),
                slot("", null),
                slot("", null),
                slot("", null),
                slot("", null));
    }

    @Test
    void crafterGridSlotsDropResultSlotWhenContentsExceedNine() {
        ArrayList<BossToolCatalog.MatrixSlot> contents = new ArrayList<>(validWhetstoneGrid());
        contents.add(slot("BRICK", "boss_whetstone")); // 結果枠（10番目）を模す
        List<BossToolCatalog.MatrixSlot> grid = BossToolCraftListener.crafterGridSlots(contents);
        assertEquals(9, grid.size());
        assertEquals(
                "boss_whetstone",
                BossToolCatalog.matchesMatrix(grid).orElseThrow().id());
        // 9枠以下はそのまま返す。
        assertEquals(2, BossToolCraftListener.crafterGridSlots(validWhetstoneGrid().subList(0, 2)).size());
        assertEquals(List.of(), BossToolCraftListener.crafterGridSlots(null));
    }

    @Test
    void decideCrafterCancelsWhenOffOrMatrixMismatchAndReplacesWhenMatched() {
        // 一致（ON・道具レシピ）→ 正しい道具へ差し替え。
        BossToolCraftListener.CrafterDecision matched =
                BossToolCraftListener.decideCrafter(true, true, false, validWhetstoneGrid());
        assertEquals(BossToolCraftListener.CrafterAction.REPLACE_RESULT, matched.action());
        assertEquals("boss_whetstone", matched.matched().orElseThrow().id());

        // 結果が道具でも一致すれば差し替え。
        BossToolCraftListener.CrafterDecision byResult =
                BossToolCraftListener.decideCrafter(true, false, true, validWhetstoneGrid());
        assertEquals(BossToolCraftListener.CrafterAction.REPLACE_RESULT, byResult.action());

        // OFF → 道具レシピなら取り消し（ベース素材だけの生産を防ぐ）。
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(false, true, false, validWhetstoneGrid())
                        .action());
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(false, false, true, validWhetstoneGrid())
                        .action());

        // 不一致（素の鉄2個・別ボス精錬）は ON でも取り消し。
        List<BossToolCatalog.MatrixSlot> plainOnly =
                List.of(slot("IRON_INGOT", null), slot("IRON_INGOT", null));
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(true, true, false, plainOnly).action());
        List<BossToolCatalog.MatrixSlot> wrongBoss =
                List.of(
                        slot("AMETHYST_SHARD", "chogath_refined"),
                        slot("IRON_INGOT", null));
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(true, true, true, wrongBoss).action());
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(true, true, false, List.of()).action());
    }

    @Test
    void decideCrafterPassesThroughNonBossRecipesUntouched() {
        // 道具レシピでも結果道具でもなければ、ON/OFF・内容によらず素通し。
        assertEquals(
                BossToolCraftListener.CrafterAction.PASS_THROUGH,
                BossToolCraftListener.decideCrafter(true, false, false, validWhetstoneGrid())
                        .action());
        assertEquals(
                BossToolCraftListener.CrafterAction.PASS_THROUGH,
                BossToolCraftListener.decideCrafter(false, false, false, List.of()).action());
        assertTrue(
                BossToolCraftListener.decideCrafter(true, false, false, validWhetstoneGrid())
                        .matched()
                        .isEmpty());
    }

    @Test
    void reinforceMatrixAlsoMatchesThroughCrafterDecision() {
        List<BossToolCatalog.MatrixSlot> grid =
                List.of(
                        slot("MAGMA_CREAM", "forge_titan_refined"),
                        slot("IRON_INGOT", null),
                        slot("", null));
        BossToolCraftListener.CrafterDecision decision =
                BossToolCraftListener.decideCrafter(true, true, false, grid);
        assertEquals(BossToolCraftListener.CrafterAction.REPLACE_RESULT, decision.action());
        assertEquals("boss_reinforce_kit", decision.matched().orElseThrow().id());
    }
}
