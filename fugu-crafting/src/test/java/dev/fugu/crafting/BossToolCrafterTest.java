package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-251/B-268 自動作業台（CrafterCraftEvent）判定の純関数テスト。
 *
 * <p>B-268 では自動作業台はプレイヤーを特定できないため fail-closed で取り消す仕様に変更した。
 * イベント側は常に {@code unlocked=false} を渡すため、以下ではその経路（常に CANCEL）を固定しつつ、
 * 純関数としての解禁時挙動（unlocked=true のときのみ差し替え）も併せて検証する。</p>
 */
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
    void decideCrafterReplacesOnlyWhenEnabledUnlockedAndMatched() {
        // 純関数として: ON・解禁・道具レシピ・一致 → 正しい道具へ差し替え。
        BossToolCraftListener.CrafterDecision matched =
                BossToolCraftListener.decideCrafter(true, true, true, false, validWhetstoneGrid());
        assertEquals(BossToolCraftListener.CrafterAction.REPLACE_RESULT, matched.action());
        assertEquals("boss_whetstone", matched.matched().orElseThrow().id());

        // 結果が道具でも一致すれば差し替え。
        BossToolCraftListener.CrafterDecision byResult =
                BossToolCraftListener.decideCrafter(true, true, false, true, validWhetstoneGrid());
        assertEquals(BossToolCraftListener.CrafterAction.REPLACE_RESULT, byResult.action());
    }

    @Test
    void decideCrafterCancelsWhenLockedAsEventsAlwaysPassUnlockedFalse() {
        // B-268: CrafterCraftEvent はプレイヤー特定不可のため常に unlocked=false で判定され、
        // 一致していても fail-closed で取り消す（素のベース素材だけの生産も防ぐ）。
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(true, false, true, false, validWhetstoneGrid())
                        .action());
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(true, false, false, true, validWhetstoneGrid())
                        .action());
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(true, false, true, true, validWhetstoneGrid())
                        .action());
    }

    @Test
    void decideCrafterCancelsWhenOffOrMatrixMismatch() {
        // OFF → 道具レシピなら取り消し。
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(false, true, true, false, validWhetstoneGrid())
                        .action());
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(false, true, false, true, validWhetstoneGrid())
                        .action());

        // 不一致（素の鉄2個・別ボス精錬）は ON・解禁でも取り消し。
        List<BossToolCatalog.MatrixSlot> plainOnly =
                List.of(slot("IRON_INGOT", null), slot("IRON_INGOT", null));
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(true, true, true, false, plainOnly).action());
        List<BossToolCatalog.MatrixSlot> wrongBoss =
                List.of(
                        slot("AMETHYST_SHARD", "chogath_refined"),
                        slot("IRON_INGOT", null));
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(true, true, true, true, wrongBoss).action());
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(true, true, true, false, List.of()).action());
    }

    @Test
    void decideCrafterPassesThroughNonBossRecipesUntouched() {
        // 道具レシピでも結果道具でもなければ、ON/OFF・解禁・内容によらず素通し。
        assertEquals(
                BossToolCraftListener.CrafterAction.PASS_THROUGH,
                BossToolCraftListener.decideCrafter(true, true, false, false, validWhetstoneGrid())
                        .action());
        assertEquals(
                BossToolCraftListener.CrafterAction.PASS_THROUGH,
                BossToolCraftListener.decideCrafter(true, false, false, false, validWhetstoneGrid())
                        .action());
        assertEquals(
                BossToolCraftListener.CrafterAction.PASS_THROUGH,
                BossToolCraftListener.decideCrafter(false, false, false, false, List.of())
                        .action());
        assertTrue(
                BossToolCraftListener.decideCrafter(true, true, false, false, validWhetstoneGrid())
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
                BossToolCraftListener.decideCrafter(true, true, true, false, grid);
        assertEquals(BossToolCraftListener.CrafterAction.REPLACE_RESULT, decision.action());
        assertEquals("boss_reinforce_kit", decision.matched().orElseThrow().id());
        // イベント経路（unlocked=false）では同じグリッドでも取り消される。
        assertEquals(
                BossToolCraftListener.CrafterAction.CANCEL,
                BossToolCraftListener.decideCrafter(true, false, true, false, grid).action());
    }
}
