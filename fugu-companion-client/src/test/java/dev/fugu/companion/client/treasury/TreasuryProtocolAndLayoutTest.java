package dev.fugu.companion.client.treasury;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.treasury.TreasuryLayoutMath.Layout;
import dev.fugu.companion.client.treasury.TreasuryLayoutMath.Rect;
import dev.fugu.companion.client.treasury.TreasurySnapshot.RedemptionRow;
import dev.fugu.companion.client.treasury.TreasurySnapshot.TaxBracket;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class TreasuryProtocolAndLayoutTest {

    @Test
    void snapshotAndActionRoundTripPreserveAllFieldsAndHideOnlinePlayersForNonAdmin() throws Exception {
        List<TaxBracket> brackets =
                List.of(
                        new TaxBracket(1_500_000L, 0),
                        new TaxBracket(5_000_000L, 500),
                        new TaxBracket(Long.MAX_VALUE, 1000));
        RedemptionRow row =
                new RedemptionRow(1_700_000_000_000L, "BOOST", 2_000_000L, "Jobs +25% / 60分間", "Admin");

        TreasurySnapshot adminSnap =
                new TreasurySnapshot(
                        true,
                        true,
                        true,
                        true,
                        true,
                        true,
                        false,
                        TreasurySnapshot.TAB_ADMIN,
                        2,
                        2_400_000L,
                        45_000L,
                        1,
                        500,
                        2_600_000L,
                        1000,
                        10_800L,
                        5000,
                        brackets,
                        6_500_000L,
                        10_000_000L,
                        2500,
                        2_000_000L,
                        400_000L,
                        42L,
                        "Admin",
                        "boost",
                        10_000_000L,
                        1_000_000L,
                        2_000_000L,
                        2500,
                        60,
                        "税率: /pay 0% | /trade 0% | 看板店・フリマ 2% | 株・FX 0.5%",
                        "国庫ブースト発動中",
                        List.of(row),
                        List.of("fugubot1", "fugubot2"));

        byte[] encoded = TreasuryProtocolCodec.encodeSnapshotS2C(adminSnap);
        TreasurySnapshot decoded = TreasuryProtocolCodec.decodeSnapshotS2C(encoded);
        assertEquals(adminSnap, decoded);
        assertEquals(65, decoded.treasuryGoalPercent());
        assertEquals(1_600_000L, decoded.boostRemainingMinor());

        // Non-admin cannot hold ADMIN tab or receive player roster over wire
        TreasurySnapshot playerSnap =
                new TreasurySnapshot(
                        true,
                        false,
                        true,
                        true,
                        false,
                        false,
                        false,
                        TreasurySnapshot.TAB_ADMIN,
                        2,
                        500_000L,
                        0L,
                        0,
                        0,
                        1_000_000L,
                        500,
                        7200L,
                        5000,
                        brackets,
                        3_000_000L,
                        10_000_000L,
                        0,
                        0L,
                        0L,
                        0L,
                        "",
                        "boost",
                        10_000_000L,
                        1_000_000L,
                        2_000_000L,
                        2500,
                        60,
                        "税率",
                        "",
                        List.of(row),
                        List.of("secretPlayer"));
        assertEquals(TreasurySnapshot.TAB_OVERVIEW, playerSnap.activeTab());
        TreasurySnapshot playerDecoded =
                TreasuryProtocolCodec.decodeSnapshotS2C(TreasuryProtocolCodec.encodeSnapshotS2C(playerSnap));
        assertTrue(playerDecoded.onlinePlayers().isEmpty());

        TreasuryAction boost = TreasuryAction.adminBoostStart(2_000_000L, 2500, 60);
        assertEquals(
                boost,
                TreasuryProtocolCodec.decodeActionC2S(TreasuryProtocolCodec.encodeActionC2S(boost)));

        TreasuryAction grant = TreasuryAction.adminGrant("fugubot2", 500_000L, "建築賞");
        assertEquals(
                grant,
                TreasuryProtocolCodec.decodeActionC2S(TreasuryProtocolCodec.encodeActionC2S(grant)));
    }

    @Test
    void codecRejectsInvalidPacketsAndActions() {
        assertThrows(IOException.class, () -> TreasuryProtocolCodec.decodeSnapshotS2C(new byte[] {0, 1}));
        assertThrows(
                IOException.class,
                () -> TreasuryProtocolCodec.decodeActionC2S(new byte[] {'F', 'T', 'A', '1', 9}));
        assertThrows(
                IllegalArgumentException.class,
                () -> TreasuryProtocolCodec.encodeActionC2S(TreasuryAction.adminDividend(0L)));
        assertThrows(
                IllegalArgumentException.class,
                () -> TreasuryProtocolCodec.encodeActionC2S(TreasuryAction.adminGrant("", 100L, "x")));
    }

    @Test
    void layoutMaintainsNonOverlapAndBoundsAcrossResolutions() {
        int[][] sizes = {{480, 270}, {640, 360}, {854, 480}, {960, 540}, {1280, 720}};
        for (int[] sz : sizes) {
            Layout l = TreasuryLayoutMath.compute(sz[0], sz[1]);
            Rect screen = new Rect(0, 0, sz[0], sz[1]);
            assertTrue(screen.containsRect(l.panel()), "panel in screen " + sz[0] + "x" + sz[1]);
            assertTrue(screen.containsRect(l.tabBar()), "tabBar in screen " + sz[0] + "x" + sz[1]);
            assertFalse(l.leftPane().intersects(l.rightPane()));
            assertTrue(l.leftPane().containsRect(l.personalIncomeCard()));
            assertTrue(l.leftPane().containsRect(l.bracketTableWell()));
            assertFalse(l.personalIncomeCard().intersects(l.bracketTableWell()));
            assertTrue(l.rightPane().containsRect(l.treasuryHeroCard()));
            assertTrue(l.rightPane().containsRect(l.boostBannerCard()));
            assertTrue(l.rightPane().containsRect(l.taxSummaryWell()));
            assertFalse(l.treasuryHeroCard().intersects(l.boostBannerCard()));
            assertFalse(l.boostBannerCard().intersects(l.taxSummaryWell()));
            assertTrue(l.rightPane().containsRect(l.adminActionCard()));
            assertTrue(l.rightPane().containsRect(l.adminInputRow1()));
            assertTrue(l.rightPane().containsRect(l.adminInputRow2()));
            assertTrue(l.rightPane().containsRect(l.adminAutoBar()));
            assertFalse(l.adminActionCard().intersects(l.adminInputRow1()));
            assertFalse(l.adminInputRow1().intersects(l.adminInputRow2()));
            assertFalse(l.adminInputRow2().intersects(l.adminAutoBar()));
            assertFalse(l.refreshBtn().intersects(l.classicBtn()));
        }
    }
}
