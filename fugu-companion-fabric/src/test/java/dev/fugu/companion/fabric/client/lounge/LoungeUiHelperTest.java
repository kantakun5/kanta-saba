package dev.fugu.companion.fabric.client.lounge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.lounge.LoungeCardRenderer.CardKind;
import dev.fugu.companion.fabric.client.lounge.LoungeCardRenderer.ChipLayer;
import dev.fugu.companion.fabric.client.lounge.LoungeCardRenderer.FeltPalette;
import dev.fugu.companion.fabric.client.lounge.LoungeCardRenderer.ParsedCard;
import java.util.List;
import org.junit.jupiter.api.Test;

class LoungeUiHelperTest {

    @Test
    void parsesStandardPlayingCardsAndJokers() {
        ParsedCard aceSpades = LoungeCardRenderer.parseCard("SA");
        assertEquals(CardKind.TRUMP, aceSpades.kind());
        assertEquals("A", aceSpades.rankText());
        assertEquals("♠", aceSpades.suitText());
        assertEquals(LoungeCardRenderer.CARD_INK, aceSpades.accentColor());
        assertTrue(aceSpades.royal());

        ParsedCard tenDiamonds = LoungeCardRenderer.parseCard("DT");
        assertEquals(CardKind.TRUMP, tenDiamonds.kind());
        assertEquals("10", tenDiamonds.rankText());
        assertEquals("♦", tenDiamonds.suitText());
        assertEquals(LoungeCardRenderer.CARD_RED, tenDiamonds.accentColor());
        assertFalse(tenDiamonds.royal());

        ParsedCard heartEight = LoungeCardRenderer.parseCard("H8");
        assertEquals("8", heartEight.rankText());
        assertEquals("♥", heartEight.suitText());
        assertEquals(LoungeCardRenderer.CARD_RED, heartEight.accentColor());

        ParsedCard redJoker = LoungeCardRenderer.parseCard("JR");
        assertEquals(CardKind.JOKER_RED, redJoker.kind());
        assertTrue(redJoker.isJoker());
        assertEquals(LoungeCardRenderer.CARD_RED, redJoker.accentColor());

        ParsedCard blackJoker = LoungeCardRenderer.parseCard("JB");
        assertEquals(CardKind.JOKER_BLACK, blackJoker.kind());
        assertTrue(blackJoker.isJoker());
        assertEquals(LoungeCardRenderer.CARD_INK, blackJoker.accentColor());

        ParsedCard back = LoungeCardRenderer.parseCard("BACK");
        assertTrue(back.isBack());
    }

    @Test
    void parsesUnoCardsColorsAndSymbols() {
        ParsedCard r7 = LoungeCardRenderer.parseCard("U:R7");
        assertEquals(CardKind.UNO, r7.kind());
        assertEquals("7", r7.rankText());
        assertEquals(LoungeCardRenderer.UNO_RED, r7.accentColor());
        assertFalse(r7.wild());

        ParsedCard bsk = LoungeCardRenderer.parseCard("U:BSK");
        assertEquals("⊘", bsk.rankText());
        assertEquals(LoungeCardRenderer.UNO_BLUE, bsk.accentColor());

        ParsedCard grv = LoungeCardRenderer.parseCard("U:GRV");
        assertEquals("⇄", grv.rankText());
        assertEquals(LoungeCardRenderer.UNO_GREEN, grv.accentColor());

        ParsedCard yd2 = LoungeCardRenderer.parseCard("U:YD2");
        assertEquals("+2", yd2.rankText());
        assertEquals(LoungeCardRenderer.UNO_YELLOW, yd2.accentColor());

        ParsedCard wwd = LoungeCardRenderer.parseCard("U:WWD");
        assertEquals("W", wwd.rankText());
        assertTrue(wwd.wild());

        ParsedCard ww4 = LoungeCardRenderer.parseCard("U:WW4");
        assertEquals("+4", ww4.rankText());
        assertTrue(ww4.wild());
    }

    @Test
    void feltThemesAndTextContrastStayNonNeonAndWcagAa() {
        FeltPalette green = LoungeCardRenderer.feltPalette("GREEN");
        FeltPalette navy = LoungeCardRenderer.feltPalette("NAVY");
        FeltPalette wine = LoungeCardRenderer.feltPalette("WINE");

        assertEquals("クラシック緑", green.labelJp());
        assertEquals("ロイヤル紺", navy.labelJp());
        assertEquals("ワインレッド", wine.labelJp());

        // Verify crisp ivory text on all 3 felt themes and mahogany frame meets WCAG AA (>= 4.5:1)
        assertTrue(McUiPalette.contrastRatio(LoungeCardRenderer.IVORY_TEXT, green.main()) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(LoungeCardRenderer.IVORY_TEXT, navy.main()) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(LoungeCardRenderer.IVORY_TEXT, wine.main()) >= 4.5);
        assertTrue(
                McUiPalette.contrastRatio(LoungeCardRenderer.IVORY_TEXT, LoungeCardRenderer.MAHOGANY_DARK)
                        >= 4.5);

        // Non-neon saturation check on felt & UNO matte colors
        assertTrue(McUiPalette.hslSaturation(green.main()) < 0.75);
        assertTrue(McUiPalette.hslSaturation(navy.main()) < 0.75);
        assertTrue(McUiPalette.hslSaturation(wine.main()) < 0.75);
    }

    @Test
    void formatsLabelsCoinsAndChipStacksCorrectly() {
        assertEquals("12,340C", LoungeCardRenderer.formatCoinsFromMinor(1_234_000L));
        assertEquals("0C", LoungeCardRenderer.formatCoinsFromMinor(0L));
        assertEquals("12,400", LoungeCardRenderer.formatChips(12_400L));
        assertEquals("12.4K", LoungeCardRenderer.formatChipsCompact(12_400L));

        assertEquals("ビリヤード台 ラウンジ", LoungeCardRenderer.furnitureTitleJp("BILLIARDS"));
        assertEquals("ダーツボード ラウンジ", LoungeCardRenderer.furnitureTitleJp("DARTS"));
        assertEquals("カードテーブル ラウンジ", LoungeCardRenderer.furnitureTitleJp("CARD_TABLE"));
        assertEquals("ポーカーテーブル ラウンジ", LoungeCardRenderer.furnitureTitleJp("POKER_TABLE"));

        assertEquals("テキサスホールデム", LoungeCardRenderer.gameLabelJp("POKER"));
        assertEquals("大富豪", LoungeCardRenderer.gameLabelJp("DAIFUGO"));
        assertEquals("ババ抜き", LoungeCardRenderer.gameLabelJp("OLD_MAID"));
        assertEquals("7並べ", LoungeCardRenderer.gameLabelJp("SEVENS"));
        assertEquals("スピード", LoungeCardRenderer.gameLabelJp("SPEED"));

        List<ChipLayer> layers = LoungeCardRenderer.chipBreakdown(12_450L);
        assertFalse(layers.isEmpty());
        assertEquals(LoungeCardRenderer.CHIP_OBSIDIAN, layers.get(0).fillColor());
        assertTrue(LoungeCardRenderer.chipBreakdown(0L).isEmpty());
    }

    @Test
    void unoYellowInkAndModalPhaseAndSixPlayerSwapCountMatchFixes() {
        ParsedCard yellowFive = LoungeCardRenderer.parseCard("U:Y5");
        assertEquals(LoungeCardRenderer.UNO_YELLOW, yellowFive.accentColor());
        assertEquals(LoungeCardRenderer.UNO_YELLOW_INK, LoungeCardRenderer.unoCenterInk(yellowFive));
        assertTrue(
                McUiPalette.contrastRatio(
                                LoungeCardRenderer.UNO_YELLOW_INK, LoungeCardRenderer.CARD_IVORY)
                        >= 4.5);
        assertTrue(
                McUiPalette.contrastRatio(
                                LoungeCardRenderer.IVORY_TEXT, LoungeCardRenderer.LOUNGE_WELL_BG)
                        >= 7.0);

        assertTrue(FuguCardTableScreen.isUnoWildColorPhase("PICK_WILD_COLOR"));
        assertTrue(FuguCardTableScreen.isUnoWildColorPhase("PICK_COLOR"));
        assertTrue(FuguCardTableScreen.isUnoWildColorPhase("UNO_PICK_COLOR"));
        assertFalse(FuguCardTableScreen.isUnoWildColorPhase("PLAYING"));

        assertTrue(FuguCardTableScreen.isUnoSwapPhase("PICK_SWAP_TARGET"));
        assertTrue(FuguCardTableScreen.isUnoSwapPhase("UNO_PICK_SWAP"));
        assertEquals(5, FuguCardTableScreen.unoSwapButtonCount(5));

        assertEquals("決着", FuguCardTableScreen.pokerPhaseJp("FINISHED"));
        assertEquals("ショーダウン", FuguCardTableScreen.pokerPhaseJp("SHOWDOWN"));

        assertEquals("青7", LoungeCardRenderer.formatCardLabelJp("U:B7"));
        assertEquals("緑スキップ", LoungeCardRenderer.formatCardLabelJp("U:GSK"));
        assertEquals("黄+2", LoungeCardRenderer.formatCardLabelJp("U:YD2"));
        assertEquals("ワイルド", LoungeCardRenderer.formatCardLabelJp("U:WWD"));
        assertEquals("♠A", LoungeCardRenderer.formatCardLabelJp("SA"));
        assertEquals(
                "ゲーム開始！場札: 青7",
                FuguCardTableScreen.sanitizeRecentLogText("ゲーム開始！場札: U:B7"));
        assertEquals(
                "Bot-1 が 緑スキップ を出しました",
                FuguCardTableScreen.sanitizeRecentLogText("Bot-1 が U:GSK を出しました"));
    }
}
