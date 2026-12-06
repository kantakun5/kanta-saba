package dev.fugu.api.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TradeSessionViewTest {
    @Test
    void freeWhenNeitherPlayerHasASession() {
        assertEquals(
                TradeSessionView.Status.AVAILABLE,
                TradeSessionView.resolve(false, false, false, false));
    }

    @Test
    void samePairResumesInsteadOfRejecting() {
        assertEquals(
                TradeSessionView.Status.RESUME,
                TradeSessionView.resolve(true, true, true, false));
        assertEquals(
                TradeSessionView.Status.SETTLING,
                TradeSessionView.resolve(true, true, true, true));
    }

    @Test
    void rejectsWhenEitherSideIsAlreadyBusyOrSettling() {
        assertEquals(
                TradeSessionView.Status.VIEWER_BUSY,
                TradeSessionView.resolve(false, true, false, false));
        assertEquals(
                TradeSessionView.Status.TARGET_BUSY,
                TradeSessionView.resolve(false, false, true, false));
        assertEquals(
                TradeSessionView.Status.BOTH_BUSY,
                TradeSessionView.resolve(false, true, true, false));
        assertEquals(
                TradeSessionView.Status.SETTLING,
                TradeSessionView.resolve(false, false, true, true));
    }
}
