package dev.fugu.companion.client.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.signshop.SignShopLayoutMath.Layout;
import dev.fugu.companion.client.signshop.SignShopLayoutMath.Rect;
import dev.fugu.companion.client.signshop.SignShopSnapshot.DraftState;
import dev.fugu.companion.client.signshop.SignShopSnapshot.OwnerSalesSummary;
import dev.fugu.companion.client.signshop.SignShopSnapshot.SaleRow;
import dev.fugu.companion.client.signshop.SignShopSnapshot.ShopEntry;
import dev.fugu.companion.client.ui.McUiPalette;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class SignShopProtocolAndLayoutTest {

    @Test
    void snapshotAndActionRoundTripPreserveAllFields() throws Exception {
        ShopEntry e1 =
                new ShopEntry(
                        "11111111-1111-1111-1111-111111111111",
                        "Taro",
                        false,
                        SignShopSnapshot.MODE_SELL,
                        SignShopSnapshot.PRICING_ORACLE,
                        "minecraft:diamond",
                        "ダイヤモンド",
                        "鋭さ V",
                        true,
                        true,
                        50_000L,
                        50_000L,
                        "相場",
                        12,
                        "world",
                        100,
                        64,
                        -20,
                        "SELL|ORACLE|50000|abcd1234");
        DraftState draft =
                new DraftState(
                        true,
                        "",
                        "world",
                        10,
                        65,
                        20,
                        "minecraft:emerald",
                        "エメラルド",
                        "",
                        false,
                        SignShopSnapshot.MODE_BUY,
                        SignShopSnapshot.PRICING_MANUAL,
                        12_500L,
                        15_000L,
                        0);
        SaleRow sale =
                new SaleRow(
                        1_700_000_000_000L,
                        SignShopSnapshot.MODE_SELL,
                        "ダイヤモンド",
                        2,
                        100_000L,
                        98_000L,
                        2_000L,
                        "Hanako");
        SignShopSnapshot snap =
                new SignShopSnapshot(
                        true,
                        false,
                        false,
                        SignShopSnapshot.TAB_BROWSE,
                        SignShopSnapshot.FILTER_IN_STOCK,
                        SignShopSnapshot.SORT_PRICE_ASC,
                        "ダイヤ",
                        1,
                        3,
                        42,
                        1_234_500L,
                        2,
                        2,
                        "購入完了",
                        false,
                        e1.shopId(),
                        e1.shopId(),
                        List.of(e1),
                        List.of(e1),
                        draft,
                        new OwnerSalesSummary(5, 490_000L, 1, 10_000L),
                        List.of(sale));

        byte[] encoded = SignShopProtocolCodec.encodeSnapshotS2C(snap);
        SignShopSnapshot decoded = SignShopProtocolCodec.decodeSnapshotS2C(encoded);
        assertEquals(snap, decoded);

        SignShopAction trade =
                SignShopAction.tradeRemote(e1.shopId(), 16, e1.termsToken(), true);
        byte[] actBytes = SignShopProtocolCodec.encodeActionC2S(trade);
        assertEquals(trade, SignShopProtocolCodec.decodeActionC2S(actBytes));

        SignShopAction create =
                SignShopAction.createConfirm(
                        "world", 10, 65, 20, SignShopSnapshot.MODE_SELL, SignShopSnapshot.PRICING_ORACLE, 0L);
        assertEquals(
                create,
                SignShopProtocolCodec.decodeActionC2S(SignShopProtocolCodec.encodeActionC2S(create)));
    }

    @Test
    void codecRejectsCorruptMagicVersionAndInvalidAction() {
        assertThrows(IOException.class, () -> SignShopProtocolCodec.decodeSnapshotS2C(new byte[] {1, 2, 3}));
        assertThrows(
                IOException.class,
                () -> SignShopProtocolCodec.decodeSnapshotS2C(new byte[] {'B', 'A', 'D', '1', 1, 0}));
        assertThrows(
                IOException.class,
                () -> SignShopProtocolCodec.decodeSnapshotS2C(new byte[] {'F', 'S', 'S', '1', 9, 0}));
        assertThrows(
                IllegalArgumentException.class,
                () -> SignShopProtocolCodec.encodeActionC2S(SignShopAction.tradeRemote("", 1, "", false)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        SignShopProtocolCodec.encodeActionC2S(
                                SignShopAction.tradeRemote("shop-1", 32, "tok", false)));
    }

    @Test
    void layoutMaintainsNonOverlapAndBoundsAcrossResolutions() {
        int[][] sizes = {{480, 270}, {640, 360}, {854, 480}, {960, 540}, {1280, 720}};
        for (int[] sz : sizes) {
            Layout l = SignShopLayoutMath.compute(sz[0], sz[1]);
            Rect screen = new Rect(0, 0, sz[0], sz[1]);
            assertTrue(screen.containsRect(l.panel()), "panel in screen " + sz[0] + "x" + sz[1]);
            assertTrue(screen.containsRect(l.tabBar()), "tabBar in screen " + sz[0] + "x" + sz[1]);
            assertFalse(l.leftPane().intersects(l.rightPane()), "left/right disjoint");
            assertTrue(l.leftPane().containsRect(l.leftHeader()));
            assertTrue(l.leftPane().containsRect(l.inspectCard()));
            assertTrue(l.leftPane().containsRect(l.leftPrimaryBtn()));
            assertTrue(l.leftPane().containsRect(l.leftSecondaryBtn()));
            assertTrue(l.leftPane().containsRect(l.leftLocateBtn()));
            assertFalse(l.leftPrimaryBtn().intersects(l.leftSecondaryBtn()));
            assertFalse(l.inspectCard().intersects(l.leftPrimaryBtn()));

            assertTrue(l.rightPane().containsRect(l.rightHeader()));
            assertTrue(l.rightPane().containsRect(l.toolbarRow()));
            assertTrue(l.rightPane().containsRect(l.shelfWell()));
            assertTrue(l.rightPane().containsRect(l.rightFooter()));
            assertFalse(l.searchBox().intersects(l.filterBtn()));
            assertFalse(l.filterBtn().intersects(l.sortBtn()));
            assertEquals(20, l.shelfSlots().size());
            for (int i = 0; i < l.shelfSlots().size(); i++) {
                Rect slot = l.shelfSlots().get(i);
                assertTrue(l.shelfWell().containsRect(slot), "slot " + i + " inside well");
                for (int j = i + 1; j < l.shelfSlots().size(); j++) {
                    assertFalse(slot.intersects(l.shelfSlots().get(j)), "slots disjoint");
                }
            }
            assertTrue(l.rightPane().containsRect(l.editorPreviewBox()));
            assertTrue(l.rightPane().containsRect(l.editorPriceBox()));
            assertTrue(l.rightPane().containsRect(l.editorActionRow()));
            assertTrue(l.rightPane().containsRect(l.salesListWell()));
            assertFalse(l.editorPreviewBox().intersects(l.editorPriceBox()));
            assertFalse(l.editorActionRow().intersects(l.salesListWell()));
        }
    }

    @Test
    void priceParsingAndPaletteContrastMeetRequirements() {
        assertEquals(12_500L, SignShopLayoutMath.parseMajorToMinor("125", 2, 100_000_000L));
        assertEquals(1_250L, SignShopLayoutMath.parseMajorToMinor("12.5", 2, 100_000_000L));
        assertEquals(-1L, SignShopLayoutMath.parseMajorToMinor("0", 2, 100_000_000L));
        assertEquals(-1L, SignShopLayoutMath.parseMajorToMinor("-5", 2, 100_000_000L));
        assertEquals(-1L, SignShopLayoutMath.parseMajorToMinor("abc", 2, 100_000_000L));
        assertEquals("1,250", SignShopLayoutMath.formatCoins(125_000L, 2));
        assertNotNull(SignShopClientState.get().snapshot());

        assertTrue(McUiPalette.contrastRatio(McUiPalette.INK_PRIMARY, McUiPalette.PANEL_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.INK_GREEN, McUiPalette.CREAM_PARCHMENT_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.INK_AMBER, McUiPalette.CREAM_PARCHMENT_BG) >= 4.5);
        assertTrue(McUiPalette.contrastRatio(McUiPalette.WOOD_HEADER_TEXT, McUiPalette.WOOD_BEVEL_DARK) >= 4.5);
    }
}
