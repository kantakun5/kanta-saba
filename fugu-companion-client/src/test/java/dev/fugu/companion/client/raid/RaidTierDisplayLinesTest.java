package dev.fugu.companion.client.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.raid.RaidUiSnapshot.TierInfo;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-275 パトロール P1-2: レイド画面のカード行（134px）と詳細行（282px）で弱点元素が
 * trimText に切られないこと。保守的幅見積もり（全角8px/半角6px/空白4px）で検証する。
 */
class RaidTierDisplayLinesTest {

    private static final int CARD_BUDGET_PX = 134;
    private static final int DETAIL_BUDGET_PX = 282;

    private record Case(TierInfo tier, String fullBossName, String compactBossName, String elementLabel) {}

    private static List<Case> fourTiers() {
        return List.of(
                new Case(
                        new TierInfo("tier1", "Tier 1: 浅層", 2, 480, 0L, 120, 0L, false,
                                "アイアン・ウォーデン", 3000L, 12000L, 195, "LIGHTNING", "雷"),
                        "アイアン・ウォーデン", "アイアン・ウォーデン", "雷"),
                new Case(
                        new TierInfo("tier2", "Tier 2: 古書庫", 3, 600, 500L, 60, 0L, true,
                                "禁書庫の主「アーカイブ・リッチ」", 8000L, 24000L, 0, "LIGHT", "光"),
                        "禁書庫の主「アーカイブ・リッチ」", "アーカイブ・リッチ", "光"),
                new Case(
                        new TierInfo("tier3", "Tier 3: 熔鉄炉心", 4, 720, 2000L, 90, 0L, false,
                                "施設監督機「フォージ・タイタン」", 15000L, 40000L, 0, "ICE", "氷"),
                        "施設監督機「フォージ・タイタン」", "フォージ・タイタン", "氷"),
                new Case(
                        new TierInfo("tier4", "Tier 4: 深淵回廊", 5, 900, 5000L, 180, 0L, true,
                                "虚無の君主「ヴォイド・ソヴリン」", 30000L, 80000L, 0, "LIGHT", "光"),
                        "虚無の君主「ヴォイド・ソヴリン」", "ヴォイド・ソヴリン", "光"));
    }

    @Test
    void cardAndDetailLinesKeepWeaknessWithinBudgetsForAllFourTiers() {
        for (Case c : fourTiers()) {
            String card =
                    RaidTierDisplayLines.cardBossLine(
                            c.tier(), c.compactBossName(), RaidTierDisplayLines::estimateWidthPx, CARD_BUDGET_PX);
            assertTrue(card.contains("弱点:" + c.elementLabel()), c.tier().id() + " card=" + card);
            assertTrue(
                    RaidTierDisplayLines.estimateWidthPx(card) <= CARD_BUDGET_PX,
                    c.tier().id() + " card width=" + RaidTierDisplayLines.estimateWidthPx(card) + " line=" + card);

            String detail =
                    RaidTierDisplayLines.detailLine1(
                            c.tier(), c.fullBossName(), c.compactBossName(),
                            RaidTierDisplayLines::estimateWidthPx, DETAIL_BUDGET_PX);
            assertTrue(detail.contains("弱点:" + c.elementLabel()), c.tier().id() + " detail=" + detail);
            assertTrue(
                    RaidTierDisplayLines.estimateWidthPx(detail) <= DETAIL_BUDGET_PX,
                    c.tier().id()
                            + " detail width="
                            + RaidTierDisplayLines.estimateWidthPx(detail)
                            + " line="
                            + detail);
        }
    }

    @Test
    void detailLineFitsWithoutMutatorSuffixWhenTightButKeepsWeakness() {
        Case c = fourTiers().get(1); // 変異有効つきの長い行
        String detail =
                RaidTierDisplayLines.detailLine1(
                        c.tier(), c.fullBossName(), c.compactBossName(),
                        RaidTierDisplayLines::estimateWidthPx, DETAIL_BUDGET_PX);
        // 弱点が残り、収まる形になっている（変異表記が落ちても弱点は優先される）
        assertTrue(detail.contains("弱点:光"), detail);
        assertTrue(RaidTierDisplayLines.estimateWidthPx(detail) <= DETAIL_BUDGET_PX, detail);
    }

    @Test
    void codeOnlyWeaknessStillFitsCardBudget() {
        TierInfo tier =
                new TierInfo("tier1", "Tier 1: 浅層", 2, 480, 0L, 120, 0L, false,
                        "アイアン・ウォーデン", 3000L, 12000L, 195, "LIGHTNING", "");
        String card =
                RaidTierDisplayLines.cardBossLine(
                        tier, "アイアン・ウォーデン", RaidTierDisplayLines::estimateWidthPx, CARD_BUDGET_PX);
        assertTrue(card.contains("弱点:LIGHTNING"), card);
        assertTrue(RaidTierDisplayLines.estimateWidthPx(card) <= CARD_BUDGET_PX, card);
    }

    @Test
    void legacyTierWithoutWeaknessReturnsPlainLinesUnchanged() {
        TierInfo legacy =
                new TierInfo("tier1", "Tier 1: 浅層", 2, 480, 0L, 120, 0L, true,
                        "アイアン・ウォーデン", 3000L, 12000L, 195);
        assertEquals(
                "アイアン・ウォーデン",
                RaidTierDisplayLines.cardBossLine(
                        legacy, "アイアン・ウォーデン", RaidTierDisplayLines::estimateWidthPx, CARD_BUDGET_PX));
        assertEquals(
                "Tier 1: 浅層  |  ボス: アイアン・ウォーデン  [変異有効]",
                RaidTierDisplayLines.detailLine1(
                        legacy, "アイアン・ウォーデン", "アイアン・ウォーデン",
                        RaidTierDisplayLines::estimateWidthPx, DETAIL_BUDGET_PX));
        assertEquals("", RaidTierDisplayLines.weaknessShort(legacy));
        assertEquals("", RaidTierDisplayLines.weaknessShort(null));
    }
}
