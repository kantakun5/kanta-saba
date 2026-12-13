package dev.fugu.companion.client.lounge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * [G2-M11-04] contract tests for the shared lounge screen close guard, the disconnect/level-change
 * cleanup semantics, generation-carrying CLOSE actions, and the inbound payload size guard.
 */
class LoungeCloseAndPayloadGuardTest {

    @Test
    void onCloseThenRemovedSendsCloseExactlyOnce() {
        LoungeScreenCloseGuard guard = new LoungeScreenCloseGuard();
        guard.setGeneration(7L);

        // Simulates onClose() first, then the removed() that Minecraft fires afterwards.
        assertTrue(guard.tryClaimCloseNotification());
        assertFalse(guard.tryClaimCloseNotification());
        assertFalse(guard.tryClaimCloseNotification());

        assertTrue(guard.isCloseNotified());
        assertFalse(guard.isServerClosed());
        assertEquals(7L, guard.generation());
    }

    @Test
    void removedOnlySendsCloseExactlyOnce() {
        LoungeScreenCloseGuard guard = new LoungeScreenCloseGuard();

        // Death screen / screen switch / forced close: removed() runs without onClose().
        assertTrue(guard.tryClaimCloseNotification());
        assertFalse(guard.tryClaimCloseNotification());
        assertTrue(guard.isCloseNotified());
    }

    @Test
    void serverClosedSendsCloseZeroTimes() {
        LoungeScreenCloseGuard guard = new LoungeScreenCloseGuard();
        guard.markServerClosed();

        assertFalse(guard.tryClaimCloseNotification());
        assertFalse(guard.tryClaimCloseNotification());
        assertTrue(guard.isServerClosed());
        assertFalse(guard.isCloseNotified());
    }

    @Test
    void disconnectClearsBothStatesAndMarksAllThreeScreensServerClosed() {
        LoungeClientState.get().setSnapshotForTest(openLoungeSnapshot(3));
        RouletteClientState.get().onSnapshot(openRouletteSnapshot(4));

        // One guard per lounge screen kind (launcher / card table / roulette).
        LoungeScreenCloseGuard launcherGuard = new LoungeScreenCloseGuard();
        launcherGuard.setGeneration(3L);
        LoungeScreenCloseGuard cardTableGuard = new LoungeScreenCloseGuard();
        cardTableGuard.setGeneration(3L);
        LoungeScreenCloseGuard rouletteGuard = new LoungeScreenCloseGuard();
        rouletteGuard.setGeneration(4L);
        List<LoungeScreenCloseGuard> guards =
                List.of(launcherGuard, cardTableGuard, rouletteGuard);

        // The exact sequence LoungeNetworking.clearLoungeOnLeave performs on
        // DISCONNECT / AFTER_CLIENT_LEVEL_CHANGE (states cleared, screens marked, then closed).
        LoungeClientState.get().clear();
        RouletteClientState.get().clear();
        LoungeScreenCloseGuard.markAllServerClosed(guards);

        assertEquals(LoungeSnapshot.EMPTY, LoungeClientState.get().current());
        assertEquals(RouletteSnapshot.EMPTY, RouletteClientState.get().current());
        for (LoungeScreenCloseGuard guard : guards) {
            assertTrue(guard.isServerClosed());
            // removed() after the teardown close must not emit CLOSE: 0 sends.
            assertFalse(guard.tryClaimCloseNotification());
            assertFalse(guard.isCloseNotified());
        }
    }

    @Test
    void markAllServerClosedToleratesNullAndNullEntries() {
        LoungeScreenCloseGuard.markAllServerClosed(null);
        LoungeScreenCloseGuard guard = new LoungeScreenCloseGuard();
        LoungeScreenCloseGuard.markAllServerClosed(java.util.Arrays.asList(null, guard));
        assertTrue(guard.isServerClosed());
    }

    @Test
    void closeActionsCarryGenerationAndRoundTripOnExistingWire() {
        LoungeAction loungeClose = LoungeAction.close("inst-1", 42L);
        assertEquals(LoungeAction.ACT_CLOSE, loungeClose.actionType());
        assertEquals(42L, loungeClose.longArg());
        assertTrue(loungeClose.isValid());
        assertEquals(
                loungeClose,
                LoungeProtocolCodec.decodeActionC2S(
                        LoungeProtocolCodec.encodeActionC2S(loungeClose)));
        // Pre-existing factory stays wire-identical (generation 0).
        assertEquals(0L, LoungeAction.close("inst-1").longArg());

        RouletteAction rouletteClose = RouletteAction.close("inst-2", 9L);
        assertEquals(RouletteAction.ACT_CLOSE, rouletteClose.actionType());
        assertEquals(9L, rouletteClose.longArg());
        assertTrue(rouletteClose.isValid());
        assertEquals(
                rouletteClose,
                RouletteProtocolCodec.decodeActionC2S(
                        RouletteProtocolCodec.encodeActionC2S(rouletteClose)));
        assertEquals(0L, RouletteAction.close("inst-2").longArg());
    }

    @Test
    void dismissedScreenSuppressesDelayedNonOpenSnapshotForSameScreen() {
        LoungeDismissedScreens dismissed = new LoungeDismissedScreens();
        assertFalse(dismissed.shouldSuppressAutoOpen("CARD_TABLE", "inst-1", "PLAY_CARD"));

        dismissed.recordLocalClose("CARD_TABLE", "inst-1");

        // 1-RTT delayed update for the just-closed screen: auto-open suppressed.
        assertTrue(dismissed.shouldSuppressAutoOpen("CARD_TABLE", "inst-1", "PLAY_CARD"));
        assertTrue(dismissed.shouldSuppressAutoOpen("card_table", "inst-1", "TURN_UPDATE"));
        assertTrue(dismissed.shouldSuppressAutoOpen("CARD_TABLE", "inst-1", ""));
        assertTrue(dismissed.shouldSuppressAutoOpen("CARD_TABLE", "inst-1", null));

        // Explicit OPEN, a different install, and a different kind are never suppressed.
        assertFalse(dismissed.shouldSuppressAutoOpen("CARD_TABLE", "inst-1", "OPEN"));
        assertFalse(dismissed.shouldSuppressAutoOpen("CARD_TABLE", "inst-2", "PLAY_CARD"));
        assertFalse(dismissed.shouldSuppressAutoOpen("LAUNCHER", "inst-1", "LOBBY_UPDATE"));
        assertFalse(dismissed.shouldSuppressAutoOpen("ROULETTE", "inst-1", "BET_PLACED"));
    }

    @Test
    void dismissedScreenClearsOnOpenAndOnLeave() {
        LoungeDismissedScreens dismissed = new LoungeDismissedScreens();
        dismissed.recordLocalClose("ROULETTE", "roulette-1");
        assertTrue(dismissed.shouldSuppressAutoOpen("ROULETTE", "roulette-1", "BET_UPDATE"));

        // Opening the matching screen clears the record; other clears do not.
        dismissed.clearDismissedFor("ROULETTE", "other-table");
        assertTrue(dismissed.shouldSuppressAutoOpen("ROULETTE", "roulette-1", "BET_UPDATE"));
        dismissed.clearDismissedFor("ROULETTE", "roulette-1");
        assertFalse(dismissed.shouldSuppressAutoOpen("ROULETTE", "roulette-1", "BET_UPDATE"));

        // Disconnect / level-change clear path.
        dismissed.recordLocalClose("POKER_TABLE", "inst-9");
        assertTrue(dismissed.hasDismissed());
        dismissed.clear();
        assertFalse(dismissed.hasDismissed());
        assertFalse(dismissed.shouldSuppressAutoOpen("POKER_TABLE", "inst-9", "PLAY_CARD"));
    }

    @Test
    void dismissedScreenIgnoresEmptyInstallCloses() {
        LoungeDismissedScreens dismissed = new LoungeDismissedScreens();
        dismissed.recordLocalClose("CARD_TABLE", "");
        dismissed.recordLocalClose("CARD_TABLE", null);
        dismissed.recordLocalClose("", "inst-1");
        assertFalse(dismissed.hasDismissed());
        assertFalse(dismissed.shouldSuppressAutoOpen("CARD_TABLE", "inst-1", "PLAY_CARD"));
    }

    @Test
    void oldGenerationCloseDoesNotPolluteDismissedScreens() {
        LoungeDismissedScreens dismissed = new LoungeDismissedScreens();

        // Current generation records normally.
        assertTrue(dismissed.recordLocalCloseIfCurrent("CARD_TABLE", "inst-1", 5L, true, "inst-1", 5L));
        assertTrue(dismissed.shouldSuppressAutoOpen("CARD_TABLE", "inst-1", "PLAY_CARD"));
        dismissed.clear();

        // Old generation (3 < state seq 5): a delayed CLOSE from a previous screen of the same
        // table must not record a dismissal for the current screen.
        assertFalse(dismissed.recordLocalCloseIfCurrent("CARD_TABLE", "inst-1", 3L, true, "inst-1", 5L));
        assertFalse(dismissed.hasDismissed());
        assertFalse(dismissed.shouldSuppressAutoOpen("CARD_TABLE", "inst-1", "PLAY_CARD"));

        // Pure decision matrix.
        assertFalse(LoungeDismissedScreens.shouldRecordLocalClose("inst-1", 4L, true, "inst-1", 5L));
        assertTrue(LoungeDismissedScreens.shouldRecordLocalClose("inst-1", 5L, true, "inst-1", 5L));
        assertTrue(LoungeDismissedScreens.shouldRecordLocalClose("inst-1", 6L, true, "inst-1", 5L));
        assertTrue(LoungeDismissedScreens.shouldRecordLocalClose("inst-1", 0L, true, "inst-1", 5L),
                "legacy generation-0 CLOSE is treated as current");
    }

    @Test
    void mismatchedOrClosedStateCloseDoesNotRecordDismissal() {
        LoungeDismissedScreens dismissed = new LoungeDismissedScreens();

        // Install mismatch (another table's state must not supply the kind/install).
        assertFalse(dismissed.recordLocalCloseIfCurrent("CARD_TABLE", "inst-2", 5L, true, "inst-1", 5L));
        // State snapshot no longer open.
        assertFalse(dismissed.recordLocalCloseIfCurrent("CARD_TABLE", "inst-1", 5L, false, "inst-1", 5L));
        // Empty target install never matches.
        assertFalse(dismissed.recordLocalCloseIfCurrent("CARD_TABLE", "", 5L, true, "inst-1", 5L));
        assertFalse(dismissed.recordLocalCloseIfCurrent("CARD_TABLE", null, 5L, true, "inst-1", 5L));
        assertFalse(dismissed.hasDismissed());

        // Roulette-style fallback: empty action install adopts the open state's install.
        assertTrue(dismissed.recordLocalCloseIfCurrent("ROULETTE", "roulette-1", 7L, true, "roulette-1", 7L));
        assertTrue(dismissed.shouldSuppressAutoOpen("ROULETTE", "roulette-1", "BET_UPDATE"));
        assertFalse(dismissed.shouldSuppressAutoOpen("ROULETTE", "roulette-1", "OPEN"));
    }

    @Test
    void rouletteAutoOpenRequiresExplicitOpenEvent() {
        assertTrue(LoungeDismissedScreens.shouldAutoOpenRoulette("OPEN"));
        assertTrue(LoungeDismissedScreens.shouldAutoOpenRoulette("open"));
        assertTrue(LoungeDismissedScreens.shouldAutoOpenRoulette(" Open "));

        // Background updates (e.g. server auto-unseat after a dimension switch) must never
        // pop the roulette screen open when neither roulette nor launcher is displayed.
        assertFalse(LoungeDismissedScreens.shouldAutoOpenRoulette(""));
        assertFalse(LoungeDismissedScreens.shouldAutoOpenRoulette(null));
        assertFalse(LoungeDismissedScreens.shouldAutoOpenRoulette("BET"));
        assertFalse(LoungeDismissedScreens.shouldAutoOpenRoulette("SPIN"));
        assertFalse(LoungeDismissedScreens.shouldAutoOpenRoulette("RESULT"));
        assertFalse(LoungeDismissedScreens.shouldAutoOpenRoulette("BET_PLACED"));
    }

    @Test
    void payloadGuardRejectsOversizedAndNegativeSizesBeforeAllocation() {
        assertEquals(256 * 1024, LoungePayloadGuard.MAX_PAYLOAD_BYTES);
        assertEquals(LoungeProtocolCodec.MAX_PACKET_BYTES, LoungePayloadGuard.MAX_PAYLOAD_BYTES);

        assertTrue(LoungePayloadGuard.isAcceptableSize(0));
        assertTrue(LoungePayloadGuard.isAcceptableSize(LoungePayloadGuard.MAX_PAYLOAD_BYTES));
        assertFalse(
                LoungePayloadGuard.isAcceptableSize(LoungePayloadGuard.MAX_PAYLOAD_BYTES + 1));
        assertFalse(LoungePayloadGuard.isAcceptableSize(-1));
        assertFalse(LoungePayloadGuard.isAcceptableSize(Integer.MIN_VALUE));

        assertEquals(0, LoungePayloadGuard.acceptableSizeOrZero(-1));
        assertEquals(
                0,
                LoungePayloadGuard.acceptableSizeOrZero(
                        LoungePayloadGuard.MAX_PAYLOAD_BYTES + 1));
        assertEquals(
                LoungePayloadGuard.MAX_PAYLOAD_BYTES,
                LoungePayloadGuard.acceptableSizeOrZero(LoungePayloadGuard.MAX_PAYLOAD_BYTES));

        byte[] src = {1, 2, 3};
        byte[] copied = LoungePayloadGuard.copyIfAcceptable(src);
        assertEquals(3, copied.length);
        assertNotSame(src, copied);

        // Oversized input must be rejected (empty result) rather than copied/allocated.
        byte[] oversized = new byte[LoungePayloadGuard.MAX_PAYLOAD_BYTES + 1];
        assertEquals(0, LoungePayloadGuard.copyIfAcceptable(oversized).length);
        assertEquals(0, LoungePayloadGuard.copyIfAcceptable(null).length);
    }

    private static LoungeSnapshot openLoungeSnapshot(int seq) {
        return new LoungeSnapshot(
                true,
                "LAUNCHER",
                "lounge-1",
                "CARD_TABLE",
                "ラウンジ",
                "GREEN",
                true,
                true,
                1_000L,
                100L,
                "PLAY",
                "",
                seq,
                "",
                null,
                null);
    }

    private static RouletteSnapshot openRouletteSnapshot(int seq) {
        return new RouletteSnapshot(
                true,
                "roulette-1",
                "ルーレット",
                "GREEN",
                true,
                false,
                "BETTING",
                1,
                0,
                0,
                0,
                0L,
                -1,
                1_000L,
                0L,
                0L,
                0L,
                50_000L,
                0L,
                0L,
                0L,
                false,
                false,
                false,
                false,
                "",
                seq,
                "",
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of());
    }
}
