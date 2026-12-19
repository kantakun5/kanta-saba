package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.gacha.GachaReelCeremony.Step;
import dev.fugu.gacha.GachaReelCeremony.Timeline;
import dev.fugu.gacha.GachaTicketItems.Rarity;
import org.junit.jupiter.api.Test;

/**
 * B-291/B-292: pins the held-ticket ceremony math (3-step timeline with a level tease,
 * colours, wording, counts, floating-display bob and chat button commands).
 * Pure logic only — no Bukkit/Paper types are touched beyond the rarity enum.
 */
class GachaReelCeremonyTest {

    @Test
    void normalTierIs44TicksWithThreeStepsAndFinish43() {
        Timeline t = GachaReelCeremony.timelineFor(Rarity.COMMON, false, false, false);
        assertEquals(44, t.totalTicks());
        assertEquals(8, t.itemReveal());
        assertEquals(17, t.enchantReveal());
        assertEquals(26, t.levelTease());
        assertEquals(34, t.levelReveal());
        assertEquals(43, t.finishTick());
        assertFalse(t.dramatic());
        assertEquals(60, GachaReelCeremony.MAX_TICKS);
    }

    @Test
    void lowRaritiesAloneStayNormal() {
        for (Rarity rarity :
                new Rarity[] {Rarity.DIRT, Rarity.POTETO, Rarity.UNCOMMON, Rarity.RARE}) {
            Timeline t = GachaReelCeremony.timelineFor(rarity, false, false, false);
            assertEquals(44, t.totalTicks(), rarity.name());
            assertEquals(43, t.finishTick(), rarity.name());
            assertFalse(t.dramatic(), rarity.name());
        }
    }

    @Test
    void epicPlainIsHighTier54Ticks() {
        Timeline epic = GachaReelCeremony.timelineFor(Rarity.EPIC, false, false, false);
        assertEquals(54, epic.totalTicks());
        assertEquals(8, epic.itemReveal());
        assertEquals(17, epic.enchantReveal());
        assertEquals(26, epic.levelTease());
        assertEquals(38, epic.levelReveal());
        assertEquals(53, epic.finishTick());
        assertTrue(epic.dramatic());

        Timeline ultimate = GachaReelCeremony.timelineFor(Rarity.ULTIMATE, false, false, false);
        assertEquals(54, ultimate.totalTicks());
        assertEquals(8, ultimate.itemReveal());
        assertEquals(17, ultimate.enchantReveal());
        assertEquals(26, ultimate.levelTease());
        assertEquals(38, ultimate.levelReveal());
        assertEquals(53, ultimate.finishTick());
        assertTrue(ultimate.dramatic());
    }

    @Test
    void upsidePityAndFreeSpinLiftLowRarityToHighTier() {
        assertEquals(54, GachaReelCeremony.timelineFor(Rarity.COMMON, true, false, false).totalTicks());
        assertEquals(54, GachaReelCeremony.timelineFor(Rarity.COMMON, false, true, false).totalTicks());
        assertEquals(54, GachaReelCeremony.timelineFor(Rarity.COMMON, false, false, true).totalTicks());
        assertEquals(54, GachaReelCeremony.timelineFor(Rarity.RARE, true, false, false).totalTicks());
    }

    @Test
    void epicTierWithPityOnlyOrFreeSpinOnlyStaysHigh54NotSupreme() {
        // Pity/free-spin lift low tiers to high, but EPIC/ULTIMATE alone stay 54 (not 60);
        // only an upside roll makes EPIC+ supreme (see supremeTierIs60Ticks).
        assertEquals(54, GachaReelCeremony.timelineFor(Rarity.EPIC, false, true, false).totalTicks());
        assertEquals(54, GachaReelCeremony.timelineFor(Rarity.EPIC, false, false, true).totalTicks());
        assertEquals(
                54, GachaReelCeremony.timelineFor(Rarity.ULTIMATE, false, true, false).totalTicks());
        assertEquals(
                54, GachaReelCeremony.timelineFor(Rarity.ULTIMATE, false, false, true).totalTicks());
        assertEquals(53, GachaReelCeremony.timelineFor(Rarity.EPIC, false, true, false).finishTick());
        assertEquals(
                53, GachaReelCeremony.timelineFor(Rarity.ULTIMATE, false, false, true).finishTick());
    }

    @Test
    void supremeTierIs60Ticks() {
        for (Rarity rarity :
                new Rarity[] {Rarity.LEGENDARY, Rarity.GODLIKE, Rarity.MORIMORI, Rarity.GOKUJO}) {
            Timeline t = GachaReelCeremony.timelineFor(rarity, false, false, false);
            assertEquals(60, t.totalTicks(), rarity.name());
            assertEquals(8, t.itemReveal(), rarity.name());
            assertEquals(17, t.enchantReveal(), rarity.name());
            assertEquals(26, t.levelTease(), rarity.name());
            assertEquals(44, t.levelReveal(), rarity.name());
            assertEquals(59, t.finishTick(), rarity.name());
            assertTrue(t.dramatic(), rarity.name());
        }
        // Epic+ with an upside roll is dramatic too.
        assertEquals(60, GachaReelCeremony.timelineFor(Rarity.EPIC, true, false, false).totalTicks());
        assertEquals(
                60, GachaReelCeremony.timelineFor(Rarity.ULTIMATE, true, false, false).totalTicks());
    }

    @Test
    void tierRankingIsNormalBelowHighBelowSupreme() {
        int normal = GachaReelCeremony.timelineFor(Rarity.COMMON, false, false, false).totalTicks();
        int high = GachaReelCeremony.timelineFor(Rarity.EPIC, false, false, false).totalTicks();
        int supreme = GachaReelCeremony.timelineFor(Rarity.GOKUJO, false, false, false).totalTicks();
        assertTrue(normal < high && high < supreme);
    }

    @Test
    void revealOrderInvariantHoldsForEveryCombination() {
        boolean[] flags = {false, true};
        for (Rarity rarity : Rarity.values()) {
            for (boolean upside : flags) {
                for (boolean pity : flags) {
                    for (boolean free : flags) {
                        Timeline t = GachaReelCeremony.timelineFor(rarity, upside, pity, free);
                        String where =
                                rarity + "/" + upside + "/" + pity + "/" + free;
                        assertTrue(t.totalTicks() >= 1 && t.totalTicks() <= 60, where);
                        assertTrue(
                                t.totalTicks() == 44 || t.totalTicks() == 54 || t.totalTicks() == 60,
                                where);
                        assertEquals(8, t.itemReveal(), where);
                        assertEquals(17, t.enchantReveal(), where);
                        assertEquals(26, t.levelTease(), where);
                        assertTrue(
                                0 <= t.itemReveal()
                                        && t.itemReveal() < t.enchantReveal()
                                        && t.enchantReveal() < t.levelTease()
                                        && t.levelTease() < t.levelReveal()
                                        && t.levelReveal() < t.finishTick()
                                        && t.finishTick() < t.totalTicks(),
                                where);
                        assertEquals(t.totalTicks() - 1, t.finishTick(), where);
                        assertEquals(t.totalTicks() >= 54, t.dramatic(), where);
                        int expectedLevelReveal =
                                t.totalTicks() == 60 ? 44 : t.totalTicks() == 54 ? 38 : 34;
                        assertEquals(expectedLevelReveal, t.levelReveal(), where);
                    }
                }
            }
        }
    }

    @Test
    void levelTeaseDurationsAreFixedPerTier() {
        Timeline normal = GachaReelCeremony.timelineFor(Rarity.COMMON, false, false, false);
        assertEquals(8, normal.levelReveal() - normal.levelTease());
        assertEquals(9, normal.finishTick() - normal.levelReveal());

        Timeline high = GachaReelCeremony.timelineFor(Rarity.EPIC, false, false, false);
        assertEquals(12, high.levelReveal() - high.levelTease());
        assertEquals(15, high.finishTick() - high.levelReveal());

        Timeline supreme = GachaReelCeremony.timelineFor(Rarity.LEGENDARY, false, false, false);
        assertEquals(18, supreme.levelReveal() - supreme.levelTease());
        assertEquals(15, supreme.finishTick() - supreme.levelReveal());
    }

    @Test
    void nullRarityFallsBackToDirtNormal() {
        Timeline t = GachaReelCeremony.timelineFor(null, false, false, false);
        assertEquals(Rarity.DIRT, t.rarity());
        assertEquals(44, t.totalTicks());
    }

    @Test
    void timelineRejectsBrokenOrdering() {
        // Valid baseline is (44, 8, 17, 26, 34, 43); each case breaks one invariant.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 44, 28, 17, 26, 34, 43,
                                false, 2, 16));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 44, 8, 17, 26, 34, 44,
                                false, 2, 16));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 61, 8, 17, 26, 44, 60,
                                true, 2, 16));
        // Additional rejection cases: non-positive total, equal reveals, negative
        // itemReveal, levelTease/levelReveal or finish ordering, and negative counts.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 0, 8, 17, 26, 34, 43,
                                false, 2, 16));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, -1, 8, 17, 26, 34, 43,
                                false, 2, 16));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 44, 8, 8, 26, 34, 43,
                                false, 2, 16));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 44, -1, 17, 26, 34, 43,
                                false, 2, 16));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 44, 8, 17, 17, 34, 43,
                                false, 2, 16));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 44, 8, 17, 26, 26, 43,
                                false, 2, 16));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 44, 8, 17, 26, 43, 43,
                                false, 2, 16));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 44, 8, 17, 26, 34, 43,
                                false, -1, 16));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 44, 8, 17, 26, 34, 43,
                                false, 2, -1));
    }

    @Test
    void stepTitlesShowItemEnchantAndLevelValues() {
        assertEquals(
                "ダイヤモンド",
                GachaReelCeremony.stepTitle(Step.ITEM, "ダイヤモンド", "効率", 5));
        assertEquals(
                "ダイヤモンド",
                GachaReelCeremony.stepTitle(Step.ITEM, " ダイヤモンド ", "効率", 5));
        assertEquals(
                "効率", GachaReelCeremony.stepTitle(Step.ENCHANT, "ダイヤモンド", "効率", 5));
        assertEquals(
                "Lv.5", GachaReelCeremony.stepTitle(Step.LEVEL, "ダイヤモンド", "効率", 5));
        assertEquals(
                "Lv.0", GachaReelCeremony.stepTitle(Step.LEVEL, null, null, -3));
    }

    @Test
    void stepTitleFallsBackAndTrimsAt24Chars() {
        assertEquals("？", GachaReelCeremony.stepTitle(Step.ITEM, null, "効率", 5));
        assertEquals("？", GachaReelCeremony.stepTitle(Step.ITEM, "  ", "効率", 5));
        assertEquals("？", GachaReelCeremony.stepTitle(Step.ENCHANT, "ダイヤモンド", null, 5));
        assertEquals("？", GachaReelCeremony.stepTitle(Step.ENCHANT, "ダイヤモンド", "", 5));

        String trimmed = GachaReelCeremony.stepTitle(Step.ITEM, "あ".repeat(30), "効率", 5);
        assertEquals(24, trimmed.length());
        assertEquals("あ".repeat(23) + "…", trimmed);
        String trimmedEnchant =
                GachaReelCeremony.stepTitle(Step.ENCHANT, "ダイヤモンド", "い".repeat(30), 5);
        assertEquals(24, trimmedEnchant.length());
        assertTrue(trimmedEnchant.endsWith("…"));
    }

    @Test
    void stepLabelsBarsAndColoursArePinned() {
        assertEquals("① アイテム", GachaReelCeremony.STEP_ITEM_LABEL);
        assertEquals("② エンチャント", GachaReelCeremony.STEP_ENCHANT_LABEL);
        assertEquals("③ レベル", GachaReelCeremony.STEP_LEVEL_LABEL);
        assertEquals("① アイテム", GachaReelCeremony.stepLabel(Step.ITEM));
        assertEquals("② エンチャント", GachaReelCeremony.stepLabel(Step.ENCHANT));
        assertEquals("③ レベル", GachaReelCeremony.stepLabel(Step.LEVEL));

        assertEquals("① アイテム確定", GachaReelCeremony.STEP_ITEM_BAR);
        assertEquals("② エンチャント確定", GachaReelCeremony.STEP_ENCHANT_BAR);
        assertEquals("③ レベル確定", GachaReelCeremony.STEP_LEVEL_BAR);
        assertEquals("① アイテム確定", GachaReelCeremony.stepBarText(Step.ITEM));
        assertEquals("② エンチャント確定", GachaReelCeremony.stepBarText(Step.ENCHANT));
        assertEquals("③ レベル確定", GachaReelCeremony.stepBarText(Step.LEVEL));

        // Compared by RGB value so the test stays free of Adventure enum identity.
        assertEquals(0xFFFFFF, GachaReelCeremony.stepValueColor(Step.ITEM).value());
        assertEquals(0x55FFFF, GachaReelCeremony.stepValueColor(Step.ENCHANT).value());
        assertEquals(0xFFAA00, GachaReelCeremony.stepValueColor(Step.LEVEL).value());
        for (Step step : Step.values()) {
            assertEquals(0xFFAA00, GachaReelCeremony.stepLabelColor(step).value(), step.name());
        }
    }

    @Test
    void nullStepFallsBackToItemDefaultsWithoutThrowing() {
        assertEquals(
                "ダイヤモンド", GachaReelCeremony.stepTitle(null, "ダイヤモンド", "効率", 5));
        assertEquals("① アイテム", GachaReelCeremony.stepLabel(null));
        assertEquals("① アイテム確定", GachaReelCeremony.stepBarText(null));
        assertEquals(0xFFFFFF, GachaReelCeremony.stepValueColor(null).value());
        assertEquals(0xFFAA00, GachaReelCeremony.stepLabelColor(null).value());
    }

    @Test
    void fanfareBeatsFollowExistingTablePlusUpsideBonusCappedAt12() {
        assertEquals(2, GachaReelCeremony.fanfareBeats(Rarity.COMMON));
        assertEquals(3, GachaReelCeremony.fanfareBeats(Rarity.EPIC));
        assertEquals(4, GachaReelCeremony.fanfareBeats(Rarity.ULTIMATE));
        assertEquals(5, GachaReelCeremony.fanfareBeats(Rarity.LEGENDARY));
        assertEquals(6, GachaReelCeremony.fanfareBeats(Rarity.GODLIKE));
        assertEquals(8, GachaReelCeremony.fanfareBeats(Rarity.MORIMORI));
        assertEquals(10, GachaReelCeremony.fanfareBeats(Rarity.GOKUJO));
        assertEquals(2, GachaReelCeremony.fanfareBeats(null));

        assertEquals(4, GachaReelCeremony.fanfareBeats(Rarity.COMMON, true));
        assertEquals(5, GachaReelCeremony.fanfareBeats(Rarity.EPIC, true));
        assertEquals(12, GachaReelCeremony.fanfareBeats(Rarity.GOKUJO, true));

        Timeline t = GachaReelCeremony.timelineFor(Rarity.LEGENDARY, true, false, false);
        assertEquals(7, t.fanfareBeats());
    }

    @Test
    void particleBurstIsMonotonicWithUpsideAndPityBonus() {
        assertEquals(16, GachaReelCeremony.particleBurst(Rarity.COMMON, false));
        assertEquals(16, GachaReelCeremony.particleBurst(Rarity.DIRT, false));
        assertEquals(20, GachaReelCeremony.particleBurst(Rarity.RARE, false));
        assertEquals(28, GachaReelCeremony.particleBurst(Rarity.EPIC, false));
        assertEquals(32, GachaReelCeremony.particleBurst(Rarity.ULTIMATE, false));
        assertEquals(40, GachaReelCeremony.particleBurst(Rarity.LEGENDARY, false));
        assertEquals(44, GachaReelCeremony.particleBurst(Rarity.GODLIKE, false));
        assertEquals(48, GachaReelCeremony.particleBurst(Rarity.MORIMORI, false));
        assertEquals(60, GachaReelCeremony.particleBurst(Rarity.GOKUJO, false));

        assertEquals(24, GachaReelCeremony.particleBurst(Rarity.COMMON, true));
        assertEquals(68, GachaReelCeremony.particleBurst(Rarity.GOKUJO, true));
        assertEquals(24, GachaReelCeremony.particleBurst(Rarity.COMMON, false, true));
        // Upside + pity together still add only +8 (no double-counting).
        assertEquals(24, GachaReelCeremony.particleBurst(Rarity.COMMON, true, true));
        assertEquals(36, GachaReelCeremony.particleBurst(Rarity.EPIC, true, true));
        assertEquals(68, GachaReelCeremony.particleBurst(Rarity.GOKUJO, true, true));

        Timeline t = GachaReelCeremony.timelineFor(Rarity.EPIC, true, false, false);
        assertEquals(36, t.particleBurst());
    }

    @Test
    void rarityColoursFollowDesignTable() {
        // Compared by RGB value so the test stays free of Adventure enum identity.
        assertEquals(0xFFFFFF, GachaReelCeremony.titleColor(Rarity.COMMON).value());
        assertEquals(0x55FF55, GachaReelCeremony.titleColor(Rarity.UNCOMMON).value());
        assertEquals(0x55FFFF, GachaReelCeremony.titleColor(Rarity.RARE).value());
        assertEquals(0xFF55FF, GachaReelCeremony.titleColor(Rarity.EPIC).value());
        assertEquals(0xAA00AA, GachaReelCeremony.titleColor(Rarity.ULTIMATE).value());
        assertEquals(0xFFAA00, GachaReelCeremony.titleColor(Rarity.LEGENDARY).value());
        assertEquals(0x00AAAA, GachaReelCeremony.titleColor(Rarity.GODLIKE).value());
        assertEquals(0x55FF55, GachaReelCeremony.titleColor(Rarity.MORIMORI).value());
        assertEquals(0xFF5555, GachaReelCeremony.titleColor(Rarity.GOKUJO).value());
        assertEquals(0xFFFFFF, GachaReelCeremony.titleColor(null).value());

        assertEquals("WHITE", GachaReelCeremony.bossBarColor(Rarity.COMMON).name());
        assertEquals("GREEN", GachaReelCeremony.bossBarColor(Rarity.UNCOMMON).name());
        assertEquals("BLUE", GachaReelCeremony.bossBarColor(Rarity.RARE).name());
        assertEquals("PURPLE", GachaReelCeremony.bossBarColor(Rarity.EPIC).name());
        assertEquals("PURPLE", GachaReelCeremony.bossBarColor(Rarity.ULTIMATE).name());
        assertEquals("YELLOW", GachaReelCeremony.bossBarColor(Rarity.LEGENDARY).name());
        assertEquals("BLUE", GachaReelCeremony.bossBarColor(Rarity.GODLIKE).name());
        assertEquals("GREEN", GachaReelCeremony.bossBarColor(Rarity.MORIMORI).name());
        assertEquals("RED", GachaReelCeremony.bossBarColor(Rarity.GOKUJO).name());
        assertEquals("WHITE", GachaReelCeremony.bossBarColor(null).name());
    }

    @Test
    void resultTitlesNameTheRarityForPlainUpsidePityAndGokujo() {
        assertEquals(
                "コモン 開封！", GachaReelCeremony.resultTitle(Rarity.COMMON, false, false));
        assertEquals(
                "エピック 開封！", GachaReelCeremony.resultTitle(Rarity.EPIC, false, false));
        assertEquals(
                "エピック 上振れ！", GachaReelCeremony.resultTitle(Rarity.EPIC, true, false));
        assertEquals(
                "エピック 天井発動！", GachaReelCeremony.resultTitle(Rarity.EPIC, false, true));
        assertEquals(
                "エピック 天井発動・上振れ！",
                GachaReelCeremony.resultTitle(Rarity.EPIC, true, true));
        assertEquals(
                "極上 開封！", GachaReelCeremony.resultTitle(Rarity.GOKUJO, false, false));
        assertEquals(
                "極上 上振れ！", GachaReelCeremony.resultTitle(Rarity.GOKUJO, true, false));
        assertEquals(
                "極上 天井発動！", GachaReelCeremony.resultTitle(Rarity.GOKUJO, false, true));
        assertEquals(
                "極上 天井発動・上振れ！",
                GachaReelCeremony.resultTitle(Rarity.GOKUJO, true, true));
        assertEquals(
                "ダート 開封！", GachaReelCeremony.resultTitle(null, false, false));
    }

    @Test
    void resultTitleColourPrefersGokujoThenPityGold() {
        assertEquals(
                0xFF5555, GachaReelCeremony.resultTitleColor(Rarity.GOKUJO, false, true).value());
        assertEquals(
                0xFFAA00, GachaReelCeremony.resultTitleColor(Rarity.EPIC, false, true).value());
        assertEquals(
                0xFF55FF, GachaReelCeremony.resultTitleColor(Rarity.EPIC, true, false).value());
        assertEquals(
                0xFFFFFF, GachaReelCeremony.resultTitleColor(Rarity.COMMON, false, false).value());
    }

    @Test
    void resultSubtitleFormatsAndTrims() {
        assertEquals(
                "ダイヤモンド ／ 効率 Lv.5",
                GachaReelCeremony.resultSubtitle("ダイヤモンド", "効率", 5, false));
        assertEquals(
                "ダイヤモンド ／ 効率 Lv.5 ／ 無料スピン",
                GachaReelCeremony.resultSubtitle("ダイヤモンド", "効率", 5, true));
        assertEquals("？ ／ ？ Lv.1", GachaReelCeremony.resultSubtitle(null, "  ", 1, false));
        assertEquals(
                "ダイヤモンド ／ 効率 Lv.0",
                GachaReelCeremony.resultSubtitle("ダイヤモンド", "効率", -3, false));

        String longText =
                GachaReelCeremony.resultSubtitle("あ".repeat(40), "い".repeat(40), 99, true);
        assertEquals(48, longText.length());
        assertTrue(longText.endsWith("…"));
    }

    @Test
    void resultChatLineRecordsTitleAndSubtitleWithin96Chars() {
        assertEquals(
                "✦ コモン 開封！ ／ ダイヤモンド ／ 効率 Lv.5",
                GachaReelCeremony.resultChatLine(
                        Rarity.COMMON, false, false, "ダイヤモンド", "効率", 5, false));
        assertEquals(
                "✦ エピック 上振れ！ ／ ダイヤモンド ／ 効率 Lv.5",
                GachaReelCeremony.resultChatLine(
                        Rarity.EPIC, true, false, "ダイヤモンド", "効率", 5, false));
        assertEquals(
                "✦ エピック 天井発動！ ／ ダイヤモンド ／ 効率 Lv.5 ／ 無料スピン",
                GachaReelCeremony.resultChatLine(
                        Rarity.EPIC, false, true, "ダイヤモンド", "効率", 5, true));
        assertEquals(
                "✦ エピック 天井発動・上振れ！ ／ ダイヤモンド ／ 効率 Lv.5",
                GachaReelCeremony.resultChatLine(
                        Rarity.EPIC, true, true, "ダイヤモンド", "効率", 5, false));
        assertEquals(
                "✦ 極上 天井発動・上振れ！ ／ ダイヤモンド ／ 効率 Lv.5",
                GachaReelCeremony.resultChatLine(
                        Rarity.GOKUJO, true, true, "ダイヤモンド", "効率", 5, false));
        assertEquals(
                "✦ 極上 開封！ ／ ダイヤモンド ／ 効率 Lv.5",
                GachaReelCeremony.resultChatLine(
                        Rarity.GOKUJO, false, false, "ダイヤモンド", "効率", 5, false));

        String plain =
                GachaReelCeremony.resultChatLine(
                        Rarity.COMMON, false, false, "ダイヤモンド", "効率", 5, false);
        assertFalse(plain.contains("上振れ"));
        String longLine =
                GachaReelCeremony.resultChatLine(
                        Rarity.GOKUJO, true, false, "あ".repeat(80), "い".repeat(80), 99, true);
        assertTrue(longLine.length() <= 96);
        assertTrue(longLine.endsWith("…"));
        // Exact length for this longest-grade input: "✦ "(2) + "極上 上振れ！"(7)
        // + " ／ "(3) + subtitle capped at 48 = 60. The 96-char chat cap is unreachable
        // with current inputs (even the longest rarity label + both-flags title tops
        // out at 2 + 17 + 3 + 48 = 70), so the cap is a defensive bound only.
        assertEquals(60, longLine.length());
    }

    @Test
    void openingWordingIsPinned() {
        assertEquals("✦ ガチャ開封 ✦", GachaReelCeremony.OPENING_TITLE);
        assertEquals("✦ ガチャ抽選中…", GachaReelCeremony.SPINNING_BAR_TEXT);
        assertEquals("レアチケット 1枚", GachaReelCeremony.openingSubtitle("レア"));
        assertEquals("チケット 1枚", GachaReelCeremony.openingSubtitle(null));
        assertEquals("チケット 1枚", GachaReelCeremony.openingSubtitle("  "));
    }

    @Test
    void rarityLabelPlainStripsLegacyCodes() {
        assertEquals("コモン", GachaReelCeremony.rarityLabelPlain(Rarity.COMMON));
        assertEquals("エピック", GachaReelCeremony.rarityLabelPlain(Rarity.EPIC));
        assertEquals("ゴッド", GachaReelCeremony.rarityLabelPlain(Rarity.GODLIKE));
        assertEquals("かんたもりもり", GachaReelCeremony.rarityLabelPlain(Rarity.MORIMORI));
        assertEquals("極上", GachaReelCeremony.rarityLabelPlain(Rarity.GOKUJO));
        assertEquals("？", GachaReelCeremony.rarityLabelPlain(null));
    }

    @Test
    void fireworkCountsAndColoursFollowTier() {
        assertEquals(0, GachaReelCeremony.fireworkCount(Rarity.COMMON));
        assertEquals(0, GachaReelCeremony.fireworkCount(Rarity.RARE));
        assertEquals(0, GachaReelCeremony.fireworkCount(null));
        assertEquals(1, GachaReelCeremony.fireworkCount(Rarity.EPIC));
        assertEquals(1, GachaReelCeremony.fireworkCount(Rarity.ULTIMATE));
        assertEquals(1, GachaReelCeremony.fireworkCount(Rarity.LEGENDARY));
        assertEquals(2, GachaReelCeremony.fireworkCount(Rarity.GODLIKE));
        assertEquals(2, GachaReelCeremony.fireworkCount(Rarity.MORIMORI));
        assertEquals(3, GachaReelCeremony.fireworkCount(Rarity.GOKUJO));

        assertEquals(0xFF55FF, GachaReelCeremony.fireworkRgb(Rarity.EPIC));
        assertEquals(0xAA00AA, GachaReelCeremony.fireworkRgb(Rarity.ULTIMATE));
        assertEquals(0xFFAA00, GachaReelCeremony.fireworkRgb(Rarity.LEGENDARY));
        assertEquals(0x00AAAA, GachaReelCeremony.fireworkRgb(Rarity.GODLIKE));
        assertEquals(0x55FF55, GachaReelCeremony.fireworkRgb(Rarity.MORIMORI));
        assertEquals(0xFF5555, GachaReelCeremony.fireworkRgb(Rarity.GOKUJO));
        assertEquals(0xFFFFFF, GachaReelCeremony.fireworkRgb(Rarity.COMMON));
        assertEquals(0xFFFFFF, GachaReelCeremony.fireworkRgb(Rarity.UNCOMMON));
        assertEquals(0xFFFFFF, GachaReelCeremony.fireworkRgb(Rarity.RARE));
        assertEquals(0xFFFFFF, GachaReelCeremony.fireworkRgb(Rarity.DIRT));
        assertEquals(0xFFFFFF, GachaReelCeremony.fireworkRgb(Rarity.POTETO));
        assertEquals(0xFFFFFF, GachaReelCeremony.fireworkRgb(null));
    }

    @Test
    void progressClampsToUnitRange() {
        assertEquals(0f, GachaReelCeremony.progress(0, 44));
        assertEquals(0.5f, GachaReelCeremony.progress(22, 44));
        assertEquals(1f, GachaReelCeremony.progress(44, 44));
        assertEquals(1f, GachaReelCeremony.progress(100, 44));
        assertEquals(0f, GachaReelCeremony.progress(-5, 44));
        assertEquals(0f, GachaReelCeremony.progress(10, 0));
        assertEquals(0f, GachaReelCeremony.progress(10, -1));
    }

    @Test
    void levelTeaseWordingAndFloatingDisplayConstantsArePinned() {
        assertEquals("…", GachaReelCeremony.LEVEL_TEASE_TITLE);
        assertEquals("③ レベル抽選中…", GachaReelCeremony.LEVEL_TEASE_BAR);
        assertEquals(2.2f, GachaReelCeremony.DISPLAY_SCALE, 0.0001f);
        assertEquals(0.10, GachaReelCeremony.DISPLAY_BOB_AMPLITUDE, 1e-9);
        assertEquals(28, GachaReelCeremony.DISPLAY_BOB_PERIOD_TICKS);
    }

    @Test
    void displayBobOffsetIsPeriodicAndBoundedByAmplitude() {
        assertEquals(0.0, GachaReelCeremony.displayBobOffset(0), 1e-9);
        assertEquals(0.10, GachaReelCeremony.displayBobOffset(7), 1e-6);
        assertEquals(-0.10, GachaReelCeremony.displayBobOffset(21), 1e-6);
        for (int tick = -100; tick <= 200; tick++) {
            double offset = GachaReelCeremony.displayBobOffset(tick);
            assertTrue(
                    Math.abs(offset) <= GachaReelCeremony.DISPLAY_BOB_AMPLITUDE + 1e-9,
                    "tick " + tick + " offset " + offset);
        }
        for (int tick : new int[] {0, 1, 3, 7, 13, 27, -5, 100}) {
            assertEquals(
                    GachaReelCeremony.displayBobOffset(tick),
                    GachaReelCeremony.displayBobOffset(tick + 28),
                    1e-6,
                    "period 28 tick " + tick);
        }
    }

    @Test
    void chatButtonCommandsAndRerollCommandArePinned() {
        assertEquals("/gacha accept", GachaReelCeremony.CMD_ACCEPT);
        assertEquals("/gacha reroll", GachaReelCeremony.CMD_REROLL);
        assertEquals("/gacha reroll cancel", GachaReelCeremony.CMD_REROLL_CANCEL);
        assertEquals(GachaReelCeremony.CMD_REROLL, GachaReelCeremony.rerollCommand(null));
        assertEquals("/gacha reroll full", GachaReelCeremony.rerollCommand(GachaRerollMode.FULL));
        assertEquals("/gacha reroll item", GachaReelCeremony.rerollCommand(GachaRerollMode.ITEM));
        assertEquals(
                "/gacha reroll enchant", GachaReelCeremony.rerollCommand(GachaRerollMode.ENCHANT));
        assertEquals("/gacha reroll level", GachaReelCeremony.rerollCommand(GachaRerollMode.LEVEL));
    }

    @Test
    void epicThresholdMatchesFxContract() {
        assertFalse(GachaReelCeremony.isEpicOrAbove(null));
        assertFalse(GachaReelCeremony.isEpicOrAbove(Rarity.DIRT));
        assertFalse(GachaReelCeremony.isEpicOrAbove(Rarity.POTETO));
        assertFalse(GachaReelCeremony.isEpicOrAbove(Rarity.COMMON));
        assertFalse(GachaReelCeremony.isEpicOrAbove(Rarity.UNCOMMON));
        assertFalse(GachaReelCeremony.isEpicOrAbove(Rarity.RARE));
        assertTrue(GachaReelCeremony.isEpicOrAbove(Rarity.EPIC));
        assertTrue(GachaReelCeremony.isEpicOrAbove(Rarity.ULTIMATE));
        assertTrue(GachaReelCeremony.isEpicOrAbove(Rarity.LEGENDARY));
        assertTrue(GachaReelCeremony.isEpicOrAbove(Rarity.GODLIKE));
        assertTrue(GachaReelCeremony.isEpicOrAbove(Rarity.MORIMORI));
        assertTrue(GachaReelCeremony.isEpicOrAbove(Rarity.GOKUJO));
    }
}
