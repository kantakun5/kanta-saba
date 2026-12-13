package dev.fugu.companion.fabric.client.lounge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.lounge.LifeGameAction;
import dev.fugu.companion.client.lounge.LifeGameClientState;
import dev.fugu.companion.client.lounge.LifeGameLayoutMath;
import dev.fugu.companion.client.lounge.LifeGameSnapshot;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.OptionView;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.SeatView;
import dev.fugu.companion.client.lounge.LoungeScreenCloseGuard;
import dev.fugu.companion.client.ui.McUiPalette;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

class FuguLifeGameScreenTest {

    private static LifeGameSnapshot snapshotWith(
            boolean open,
            String phase,
            int viewerSeatIndex,
            boolean viewerInConfirmedMatch,
            String lastEventKind) {
        return new LifeGameSnapshot(
                open,
                "life-test-01",
                "3D フグ人生ゲーム",
                "green",
                true,
                "SHORT_36",
                1,
                100_000L,
                false,
                phase,
                3L,
                12L,
                4L,
                0,
                viewerSeatIndex,
                viewerInConfirmedMatch,
                6,
                0,
                40,
                42L,
                20,
                false,
                true,
                false,
                false,
                5L,
                500_000L,
                "テスト",
                10,
                lastEventKind,
                "",
                0L,
                1,
                false,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
    }

    @Test
    void backToMenuAllowedOnlyInLobbyOrSpectatorNeverInConfirmedMatch() {
        assertTrue(FuguLifeGameScreen.isBackToMenuAllowed(null));
        assertTrue(FuguLifeGameScreen.isBackToMenuAllowed(LifeGameSnapshot.EMPTY));

        LifeGameSnapshot lobby = snapshotWith(true, "LOBBY", 0, false, "OPEN");
        assertTrue(FuguLifeGameScreen.isBackToMenuAllowed(lobby));

        LifeGameSnapshot spectator = snapshotWith(true, "TURN_READY", -1, false, "OPEN");
        assertTrue(FuguLifeGameScreen.isBackToMenuAllowed(spectator));

        LifeGameSnapshot confirmed = snapshotWith(true, "TURN_READY", 0, true, "MOVE");
        assertFalse(FuguLifeGameScreen.isBackToMenuAllowed(confirmed));
    }

    @Test
    void closeUiEmittedExactlyOnceAcrossOnCloseAndRemovedAndZeroWhenServerClosed() {
        LoungeScreenCloseGuard localGuard = new LoungeScreenCloseGuard();
        localGuard.setGeneration(10L);
        // First call (e.g. onClose) claims the single CLOSE_UI emission.
        assertTrue(FuguLifeGameScreen.shouldEmitCloseUi(false, localGuard));
        // Second call (e.g. removed) must not emit a duplicate CLOSE_UI.
        assertFalse(FuguLifeGameScreen.shouldEmitCloseUi(false, localGuard));
        assertTrue(localGuard.isCloseNotified());

        LoungeScreenCloseGuard serverGuard = new LoungeScreenCloseGuard();
        serverGuard.setGeneration(11L);
        serverGuard.markServerClosed();
        assertFalse(FuguLifeGameScreen.shouldEmitCloseUi(true, serverGuard));
        assertFalse(FuguLifeGameScreen.shouldEmitCloseUi(false, serverGuard));
        assertFalse(serverGuard.isCloseNotified());
    }

    @Test
    void compactToggleAndTabSwitchesNeverConsumeCloseGuard() {
        LoungeScreenCloseGuard guard = new LoungeScreenCloseGuard();
        guard.setGeneration(7L);

        assertTrue(FuguLifeGameScreen.isFullscreenKeyAllowed(GLFW.GLFW_KEY_V, false));
        assertTrue(FuguLifeGameScreen.isFullscreenKeyAllowed(GLFW.GLFW_KEY_V, true));
        assertFalse(FuguLifeGameScreen.isFullscreenKeyAllowed(GLFW.GLFW_KEY_ESCAPE, false));

        assertEquals(0, FuguLifeGameScreen.clampTab(-1));
        assertEquals(1, FuguLifeGameScreen.clampTab(1));
        assertEquals(3, FuguLifeGameScreen.clampTab(99));

        // Switching tabs or toggling compact mode leaves closeGuard untouched so closing later still emits once.
        assertFalse(guard.isCloseNotified());
        assertFalse(guard.isServerClosed());
        assertTrue(FuguLifeGameScreen.shouldEmitCloseUi(false, guard));

        // Compact mode preserves >= 75% open center screen area on standard sizes.
        assertTrue(LifeGameLayoutMath.opaqueAreaRatio(640, 360) <= LifeGameLayoutMath.COMPACT_MAX_OPAQUE_RATIO);
    }

    @Test
    void backgroundUpdatesNeverAutoOpenLifeGameScreen() {
        assertTrue(LoungeNetworking.canAutoOpenOver(null));

        LifeGameSnapshot openSnap = snapshotWith(true, "LOBBY", -1, false, "OPEN");
        assertTrue(LifeGameClientState.shouldAutoOpenLifeGame(openSnap.lastEventKind()));
        assertTrue(LoungeNetworking.shouldOpenLifeGameScreen(null, openSnap));

        for (String bgKind : new String[] {"", "MOVE", "SPINNING", "JOIN_SEAT", "SETTLEMENT"}) {
            LifeGameSnapshot bgSnap = snapshotWith(true, "TURN_READY", 0, true, bgKind);
            assertFalse(
                    LifeGameClientState.shouldAutoOpenLifeGame(bgSnap.lastEventKind()),
                    "Background event must not auto-open: " + bgKind);
            assertFalse(
                    LoungeNetworking.shouldOpenLifeGameScreen(null, bgSnap),
                    "LoungeNetworking must block auto-open for background event: " + bgKind);
        }

        LifeGameSnapshot closedOpen = snapshotWith(false, "LOBBY", -1, false, "OPEN");
        assertFalse(LoungeNetworking.shouldOpenLifeGameScreen(null, closedOpen));
    }

    @Test
    void paletteAndTokenHelpersStayNonNeonAndFormatCleanly() {
        for (String color : new String[] {"red", "blue", "yellow", "green", "purple", "white"}) {
            int argb = FuguLifeGameScreen.carColorArgb(color);
            assertEquals(0xFF000000, argb & 0xFF000000);
            assertTrue(McUiPalette.hslSaturation(argb) < 0.80, "Non-neon car color expected: " + color);
        }
        assertEquals("$100,000", FuguLifeGameScreen.formatBoardDollars(100_000L));
        assertEquals("-$25,000", FuguLifeGameScreen.formatBoardDollars(-25_000L));
        assertEquals("+1,200C", FuguLifeGameScreen.formatCoinDelta(120_000L, false));
        assertEquals("±0C", FuguLifeGameScreen.formatCoinDelta(120_000L, true));
    }

    @Test
    void wheelSectorAtNeedleMatchesAllRollsOneThroughTen() {
        long[] seeds = {0L, 12345L, 987654321L, -42L};
        for (long seed : seeds) {
            for (int roll = 1; roll <= 10; roll++) {
                double stoppedDeg = LifeGameLayoutMath.computeWheelAngleDeg(roll, seed, 1.0f);
                assertEquals(
                        roll,
                        FuguLifeGameScreen.sectorAtNeedle(stoppedDeg),
                        "Stopped wheel needle mismatch for roll=" + roll + " seed=" + seed);
            }
        }
    }

    private static SeatView seat(int seatIndex, boolean forfeited, int finishRank, long netWorth) {
        return new SeatView(
                seatIndex,
                true,
                true,
                false,
                "",
                "P" + seatIndex,
                "red",
                true,
                true,
                forfeited,
                finishRank > 0,
                finishRank,
                "n1",
                netWorth,
                0,
                "FREETER",
                "フリーター",
                "",
                false,
                0,
                List.of(),
                1,
                0L,
                netWorth,
                0L,
                0L,
                false,
                false);
    }

    @Test
    void settlementRankingPrefersNonForfeitedAndHigherNetWorthOverFinishRank() {
        SeatView firstGoalLowerWorth = seat(0, false, 1, 300_000L);
        SeatView secondGoalHigherWorth = seat(1, false, 2, 550_000L);
        SeatView thirdGoalSameWorth = seat(2, false, 3, 550_000L);
        SeatView forfeitedHighestWorth = seat(3, true, 1, 999_000L);

        List<SeatView> ranked = FuguLifeGameScreen.sortedSeatsForRanking(
                List.of(forfeitedHighestWorth, firstGoalLowerWorth, thirdGoalSameWorth, secondGoalHigherWorth));

        assertEquals(4, ranked.size());
        assertEquals(1, ranked.get(0).seatIndex());
        assertEquals(2, ranked.get(1).seatIndex());
        assertEquals(0, ranked.get(2).seatIndex());
        assertEquals(3, ranked.get(3).seatIndex());
    }

    @Test
    void settlementColumnOffsetsStayWithinRowWidthOn320x200() {
        LifeGameLayoutMath.FullLayout fl = LifeGameLayoutMath.computeFullLayout(320, 200);
        int cardW = fl.contentWell().w() - 6;
        int rowW = Math.max(40, cardW - 12);
        int[] cols = FuguLifeGameScreen.settlementColumnOffsets(cardW, rowW);
        assertEquals(7, cols.length);
        for (int i = 1; i < cols.length; i++) {
            assertTrue(cols[i] > cols[i - 1], "Column " + i + " must be strictly right of previous");
        }
        assertTrue(cols[6] <= rowW - 14, "colCoin must not overflow row right edge: " + cols[6] + " vs " + rowW);
    }

    @Test
    void compactHiddenOptionsAndReturnToMapChoiceHelpers() {
        assertEquals(0, FuguLifeGameScreen.compactHiddenOptionCount(0));
        assertEquals(0, FuguLifeGameScreen.compactHiddenOptionCount(3));
        assertEquals(2, FuguLifeGameScreen.compactHiddenOptionCount(5));

        LifeGameSnapshot fourOptions = new LifeGameSnapshot(
                true, "life-1", "title", "green", true, "SHORT_36", 0, 0L, true, "OPTION_CHOICE",
                1L, 1L, 1L, 0, 0, true, 0, 0, 0, 0L, 20, false, false, false, false, 0L, 0L,
                "", 1, "", "", 0L, 1, false, List.of(), List.of(),
                List.of(
                        new OptionView(0, "a", "A", "", 0L, true),
                        new OptionView(1, "b", "B", "", 0L, true),
                        new OptionView(2, "c", "C", "", 0L, true),
                        new OptionView(3, "d", "D", "", 0L, true)),
                List.of(), List.of());
        assertFalse(FuguLifeGameScreen.shouldShowReturnToMapForChoice(0, fourOptions));
        assertTrue(FuguLifeGameScreen.shouldShowReturnToMapForChoice(1, fourOptions));
    }

    @Test
    void chooseBranchActionAllowsStringOrIndexMatchingPaperWireCodec() {
        assertTrue(LifeGameAction.chooseBranch("life-1", 1L, 1L, 1L, 1, -1, "NORTH").isValid());
        assertTrue(LifeGameAction.chooseBranch("life-1", 1L, 1L, 1L, 1, 0, "").isValid());
        assertFalse(LifeGameAction.chooseBranch("life-1", 1L, 1L, 1L, 1, -1, "").isValid());
        assertFalse(LifeGameAction.chooseOption("life-1", 1L, 1L, 1L, 1, -1).isValid());
    }
}
