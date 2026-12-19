package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.gacha.GachaReelCeremony.Timeline;
import dev.fugu.gacha.GachaTicketItems.Rarity;
import org.junit.jupiter.api.Test;

/**
 * B-290: pins the held-ticket ceremony math (timeline tiers, colours, wording, counts).
 * Pure logic only — no Bukkit/Paper types are touched beyond the rarity enum.
 */
class GachaReelCeremonyTest {

    @Test
    void normalTierIs44TicksWithoutFakeout() {
        Timeline t = GachaReelCeremony.timelineFor(Rarity.COMMON, false, false, false);
        assertEquals(44, t.totalTicks());
        assertEquals(16, t.itemStop());
        assertEquals(28, t.enchantStop());
        assertEquals(-1, t.fakeoutStart());
        assertEquals(-1, t.fakeoutUpgrade());
        assertEquals(43, t.levelStop());
        assertFalse(t.fakeout());
        assertFalse(t.dramatic());
    }

    @Test
    void lowRaritiesAloneStayNormal() {
        for (Rarity rarity :
                new Rarity[] {Rarity.DIRT, Rarity.POTETO, Rarity.UNCOMMON, Rarity.RARE}) {
            Timeline t = GachaReelCeremony.timelineFor(rarity, false, false, false);
            assertEquals(44, t.totalTicks(), rarity.name());
            assertFalse(t.fakeout(), rarity.name());
        }
    }

    @Test
    void epicPlainIsHighTier54WithFakeoutStartOnly() {
        Timeline epic = GachaReelCeremony.timelineFor(Rarity.EPIC, false, false, false);
        assertEquals(54, epic.totalTicks());
        assertEquals(16, epic.itemStop());
        assertEquals(28, epic.enchantStop());
        assertEquals(36, epic.fakeoutStart());
        assertEquals(-1, epic.fakeoutUpgrade());
        assertEquals(53, epic.levelStop());
        assertTrue(epic.fakeout());
        assertFalse(epic.dramatic());

        Timeline ultimate = GachaReelCeremony.timelineFor(Rarity.ULTIMATE, false, false, false);
        assertEquals(54, ultimate.totalTicks());
        assertTrue(ultimate.fakeout());
        assertFalse(ultimate.dramatic());
    }

    @Test
    void upsidePityAndFreeSpinLiftLowRarityToHighTier() {
        assertEquals(54, GachaReelCeremony.timelineFor(Rarity.COMMON, true, false, false).totalTicks());
        assertEquals(54, GachaReelCeremony.timelineFor(Rarity.COMMON, false, true, false).totalTicks());
        assertEquals(54, GachaReelCeremony.timelineFor(Rarity.COMMON, false, false, true).totalTicks());
        assertEquals(54, GachaReelCeremony.timelineFor(Rarity.RARE, true, false, false).totalTicks());
    }

    @Test
    void supremeTierIs60TicksWithFakeoutUpgrade() {
        for (Rarity rarity :
                new Rarity[] {Rarity.LEGENDARY, Rarity.GODLIKE, Rarity.MORIMORI, Rarity.GOKUJO}) {
            Timeline t = GachaReelCeremony.timelineFor(rarity, false, false, false);
            assertEquals(60, t.totalTicks(), rarity.name());
            assertEquals(36, t.fakeoutStart(), rarity.name());
            assertEquals(44, t.fakeoutUpgrade(), rarity.name());
            assertEquals(59, t.levelStop(), rarity.name());
            assertTrue(t.fakeout(), rarity.name());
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
    void stopOrderInvariantHoldsForEveryCombination() {
        boolean[] flags = {false, true};
        for (Rarity rarity : Rarity.values()) {
            for (boolean upside : flags) {
                for (boolean pity : flags) {
                    for (boolean free : flags) {
                        Timeline t = GachaReelCeremony.timelineFor(rarity, upside, pity, free);
                        String where =
                                rarity + "/" + upside + "/" + pity + "/" + free;
                        assertTrue(t.totalTicks() <= 60, where);
                        assertTrue(
                                0 <= t.itemStop()
                                        && t.itemStop() < t.enchantStop()
                                        && t.enchantStop() < t.levelStop()
                                        && t.levelStop() < t.totalTicks(),
                                where);
                        assertEquals(t.totalTicks() - 1, t.levelStop(), where);
                        if (t.fakeoutStart() >= 0) {
                            assertTrue(
                                    t.enchantStop() < t.fakeoutStart()
                                            && t.fakeoutStart() < t.levelStop(),
                                    where);
                        }
                        if (t.fakeoutUpgrade() >= 0) {
                            assertTrue(
                                    t.fakeoutStart() >= 0
                                            && t.fakeoutStart() < t.fakeoutUpgrade()
                                            && t.fakeoutUpgrade() < t.levelStop(),
                                    where);
                        }
                        assertEquals(t.totalTicks() >= 54, t.fakeout(), where);
                        assertEquals(t.totalTicks() >= 60, t.dramatic(), where);
                    }
                }
            }
        }
    }

    @Test
    void nullRarityFallsBackToDirtNormal() {
        Timeline t = GachaReelCeremony.timelineFor(null, false, false, false);
        assertEquals(Rarity.DIRT, t.rarity());
        assertEquals(44, t.totalTicks());
    }

    @Test
    void timelineRejectsBrokenOrdering() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 44, 28, 16, -1, -1, 43,
                                false, false, 2, 16));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new Timeline(
                                Rarity.COMMON, false, false, false, 61, 16, 28, 36, 44, 60,
                                true, true, 2, 16));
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
    void resultTitlesCoverGokujoPityUpsideAndPlain() {
        assertEquals(
                "✦ 極上開封 ✦", GachaReelCeremony.resultTitle(Rarity.GOKUJO, true, true));
        assertEquals(
                "✦ 天井発動！ ✦", GachaReelCeremony.resultTitle(Rarity.EPIC, true, true));
        assertEquals(
                "✦ 上振れ！ ✦", GachaReelCeremony.resultTitle(Rarity.COMMON, true, false));
        assertEquals(
                "✦ コモン 開封！ ✦", GachaReelCeremony.resultTitle(Rarity.COMMON, false, false));
        assertEquals(
                "✦ エピック 開封！ ✦", GachaReelCeremony.resultTitle(Rarity.EPIC, false, false));
        assertEquals(
                "✦ ダート 開封！ ✦", GachaReelCeremony.resultTitle(null, false, false));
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

        String longText =
                GachaReelCeremony.resultSubtitle("あ".repeat(40), "い".repeat(40), 99, true);
        assertTrue(longText.length() <= 48);
        assertTrue(longText.endsWith("…"));
    }

    @Test
    void openingAndFakeoutWordingIsPinned() {
        assertEquals("✦ ガチャ開封 ✦", GachaReelCeremony.OPENING_TITLE);
        assertEquals("✦ ガチャ抽選中…", GachaReelCeremony.SPINNING_BAR_TEXT);
        assertEquals("レアチケット 1枚", GachaReelCeremony.openingSubtitle("レア"));
        assertEquals("チケット 1枚", GachaReelCeremony.openingSubtitle(null));
        assertEquals("チケット 1枚", GachaReelCeremony.openingSubtitle("  "));

        assertEquals("…何かが光っている…！", GachaReelCeremony.FAKEOUT_START_TITLE);
        assertEquals("まだ終わらない…", GachaReelCeremony.FAKEOUT_START_SUBTITLE);
        assertEquals("✦ 昇格!! ✦", GachaReelCeremony.FAKEOUT_UPGRADE_TITLE);
        assertEquals("大当たりの予感…！", GachaReelCeremony.FAKEOUT_UPGRADE_SUBTITLE);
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

        assertEquals(0xFFAA00, GachaReelCeremony.fireworkRgb(Rarity.LEGENDARY));
        assertEquals(0xFF5555, GachaReelCeremony.fireworkRgb(Rarity.GOKUJO));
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
    }

    @Test
    void epicThresholdMatchesFxContract() {
        assertFalse(GachaReelCeremony.isEpicOrAbove(null));
        assertFalse(GachaReelCeremony.isEpicOrAbove(Rarity.DIRT));
        assertFalse(GachaReelCeremony.isEpicOrAbove(Rarity.RARE));
        assertTrue(GachaReelCeremony.isEpicOrAbove(Rarity.EPIC));
        assertTrue(GachaReelCeremony.isEpicOrAbove(Rarity.ULTIMATE));
        assertTrue(GachaReelCeremony.isEpicOrAbove(Rarity.GOKUJO));
    }
}
