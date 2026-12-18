package dev.fugu.companion.client.tab;

import static dev.fugu.companion.client.tab.TabTestData.A;
import static dev.fugu.companion.client.tab.TabTestData.B;
import static dev.fugu.companion.client.tab.TabTestData.NOW;
import static dev.fugu.companion.client.tab.TabTestData.detail;
import static dev.fugu.companion.client.tab.TabTestData.error;
import static dev.fugu.companion.client.tab.TabTestData.state;
import static dev.fugu.companion.client.tab.TabTestData.text;
import static dev.fugu.companion.client.tab.TabTestData.trade;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import org.junit.jupiter.api.Test;

class TabResponseInboxTest {
    private static TabResponseInbox inbox() {
        return new TabResponseInbox(new SecureRandom() {
            private int value;

            @Override
            public int nextInt(int bound) {
                return value++ % bound;
            }
        });
    }

    private static String line(String nonce) {
        return detail(
                nonce,
                A,
                "fugubot1",
                true,
                0L,
                NOW,
                text("PRESENCE", "VISIBLE", "ONLINE") + "," + state("CASH_MINOR", "HIDDEN"));
    }

    @Test
    void appliesOwnDetailOnceAndCancelsTheLine() {
        TabResponseInbox inbox = inbox();
        String nonce = inbox.requestDetail(A, "fugubot1", NOW).orElseThrow();
        TabResponseInbox.Result result = inbox.onGameMessage(line(nonce), false, NOW + 120);
        assertTrue(result.applied());
        assertTrue(result.cancel());
        assertEquals(TabWireParse.Kind.DETAIL, result.kind());
        assertEquals(A, result.detail().playerId());
        assertEquals(0, inbox.openRequests());

        TabResponseInbox.Result duplicate = inbox.onGameMessage(line(nonce), false, NOW + 130);
        assertFalse(duplicate.applied());
        assertTrue(duplicate.cancel());
        assertEquals(TabResponseInbox.Outcome.IGNORED_OURS, duplicate.outcome());

        // The parsed value never carries the HIDDEN cash value.
        TabDetail.Field cash = result.detail().field("CASH_MINOR").orElseThrow();
        assertNull(cash.text());
        assertNull(cash.number());
    }

    @Test
    void leavesNormalChatAndUnknownNoncesAlone() {
        TabResponseInbox inbox = inbox();
        inbox.requestDetail(A, "fugubot1", NOW);
        String[] chat = {
            "こんにちは",
            "<fugubot2> hello",
            "[Server] restart in 5 minutes",
            "FGT1 is not a prefix of this line",
            "",
            "FGT1X|detail|abc|" + A + "|{}",
            detail("Zzz999", B, "someone", true, "")
        };
        for (String message : chat) {
            TabResponseInbox.Result result = inbox.onGameMessage(message, false, NOW + 10);
            assertFalse(result.cancel(), () -> "cancelled: " + message);
            assertEquals(TabResponseInbox.Outcome.IGNORED_NOT_OURS, result.outcome());
        }
        assertEquals(1, inbox.openRequests());
    }

    @Test
    void ignoresOverlayMessages() {
        TabResponseInbox inbox = inbox();
        String nonce = inbox.requestDetail(A, "fugubot1", NOW).orElseThrow();
        TabResponseInbox.Result result = inbox.onGameMessage(line(nonce), true, NOW + 50);
        assertFalse(result.cancel());
        assertEquals(TabResponseInbox.Outcome.IGNORED_NOT_OURS, result.outcome());
        assertEquals(1, inbox.openRequests());
    }

    @Test
    void rejectsDifferentTargetAndNameChange() {
        TabResponseInbox inbox = inbox();
        String nonce = inbox.requestDetail(A, "fugubot1", NOW).orElseThrow();
        TabResponseInbox.Result wrongTarget =
                inbox.onGameMessage(
                        detail(nonce, B, "fugubot1", true, 0L, NOW, ""), false, NOW + 100);
        assertTrue(wrongTarget.cancel());
        assertEquals(TabWireParse.Reject.TARGET_MISMATCH, wrongTarget.reject());

        String second = inbox.requestDetail(A, "fugubot1", NOW + 300).orElseThrow();
        TabResponseInbox.Result renamed =
                inbox.onGameMessage(
                        detail(second, A, "renamed", true, 0L, NOW, ""), false, NOW + 400);
        assertEquals(TabWireParse.Reject.NAME_CHANGED, renamed.reject());
        assertTrue(inbox.cached(A, NOW + 400).isEmpty());
    }

    @Test
    void rejectsExpiredAndSuperseded() {
        TabResponseInbox inbox = inbox();
        String first = inbox.requestDetail(A, "fugubot1", NOW).orElseThrow();
        String second = inbox.requestDetail(B, "fugubot2", NOW + 300).orElseThrow();
        TabResponseInbox.Result superseded =
                inbox.onGameMessage(line(first), false, NOW + 350);
        assertTrue(superseded.cancel());
        assertEquals(TabWireParse.Reject.NOT_OUTSTANDING, superseded.reject());

        TabResponseInbox.Result expired =
                inbox.onGameMessage(
                        detail(
                                second,
                                B,
                                "fugubot2",
                                true,
                                0L,
                                NOW,
                                ""),
                        false,
                        NOW + 300 + TabResponseInbox.REQUEST_TTL_MS + 1);
        assertEquals(TabWireParse.Reject.EXPIRED, expired.reject());
    }

    @Test
    void rateLimitsToOneRequestPerWindow() {
        TabResponseInbox inbox = inbox();
        assertTrue(inbox.requestDetail(A, "a", NOW).isPresent());
        for (int i = 0; i < 10; i++) {
            assertTrue(inbox.requestDetail(A, "a", NOW + i).isEmpty());
        }
        assertTrue(inbox.requestDetail(A, "a", NOW + TabResponseInbox.RATE_MS).isPresent());
    }

    @Test
    void dropOnLogoutCloseAndFocusChange() {
        TabResponseInbox inbox = inbox();
        String nonce = inbox.requestDetail(A, "a", NOW).orElseThrow();
        inbox.closeScreen(NOW + 10);
        assertTrue(inbox.onGameMessage(line(nonce), false, NOW + 20).cancel());
        assertFalse(inbox.onGameMessage(line(nonce), false, NOW + 20).applied());
        assertEquals(0, inbox.openRequests());

        String second = inbox.requestDetail(A, "a", NOW + 300).orElseThrow();
        inbox.focus(B, NOW + 310);
        assertTrue(inbox.onGameMessage(line(second), false, NOW + 320).cancel());
        assertEquals(0, inbox.openRequests());

        String third = inbox.requestDetail(A, "a", NOW + 600).orElseThrow();
        inbox.logout(NOW + 610);
        assertTrue(inbox.onGameMessage(line(third), false, NOW + 620).cancel());
        assertFalse(inbox.requestDetail(A, "a", NOW + 900).isPresent());
    }

    @Test
    void cachesForThreeSeconds() {
        TabResponseInbox inbox = inbox();
        String nonce = inbox.requestDetail(A, "fugubot1", NOW).orElseThrow();
        assertTrue(inbox.onGameMessage(line(nonce), false, NOW + 10).applied());
        assertTrue(inbox.cached(A, NOW + 10 + TabResponseInbox.CACHE_MS).isPresent());
        assertTrue(inbox.cached(A, NOW + 11 + TabResponseInbox.CACHE_MS).isEmpty());
        assertTrue(inbox.cached(B, NOW + 20).isEmpty());
    }

    @Test
    void nameLookupAcceptsOnlyMatchingName() {
        TabResponseInbox inbox = inbox();
        String nonce = inbox.requestDetailByName("fugubot2", NOW).orElseThrow();
        TabResponseInbox.Result applied =
                inbox.onGameMessage(
                        detail(nonce, B, "FuguBot2", false, NOW - 1000L, NOW, ""),
                        false,
                        NOW + 100);
        assertTrue(applied.applied());
        assertEquals(B, applied.detail().playerId());

        String second = inbox.requestDetailByName("fugubot2", NOW + 300).orElseThrow();
        TabResponseInbox.Result mismatch =
                inbox.onGameMessage(
                        detail(second, B, "other", false, NOW - 1000L, NOW, ""),
                        false,
                        NOW + 400);
        assertEquals(TabWireParse.Reject.NAME_CHANGED, mismatch.reject());
    }

    @Test
    void focusDropsANameLookupWhenARealTargetTakesOver() {
        TabResponseInbox inbox = inbox();
        inbox.requestDetailByName("fugubot2", NOW);
        assertEquals(1, inbox.openRequests());
        inbox.focus(A, NOW + 10);
        assertEquals(0, inbox.openRequests());
        assertTrue(inbox.requestDetail(A, "fugubot1", NOW + 300).isPresent());
    }

    @Test
    void errorEnvelopeAnswersDetailAndTradeRequests() {
        TabResponseInbox inbox = inbox();
        String detailNonce = inbox.requestDetail(A, "fugubot1", NOW).orElseThrow();
        TabResponseInbox.Result detailError =
                inbox.onGameMessage(
                        error(detailNonce, "NOT_FOUND", "索引に無いプレイヤーです"),
                        false,
                        NOW + 100);
        assertTrue(detailError.applied());
        assertTrue(detailError.cancel());
        assertEquals(TabWireParse.Kind.ERROR, detailError.kind());
        assertEquals("NOT_FOUND", detailError.result());

        String tradeNonce = inbox.requestTrade(A, "fugubot1", NOW + 300).orElseThrow();
        TabResponseInbox.Result tradeError =
                inbox.onGameMessage(
                        error(tradeNonce, "RATE_LIMITED", "少し待って"), false, NOW + 400);
        assertTrue(tradeError.applied());
        assertEquals(TabWireParse.Kind.ERROR, tradeError.kind());
    }

    @Test
    void tradeAnswerOnlyAppliesToTradeRequest() {
        TabResponseInbox inbox = inbox();
        String detailNonce = inbox.requestDetail(A, "fugubot1", NOW).orElseThrow();
        TabResponseInbox.Result wrongKind =
                inbox.onGameMessage(trade(detailNonce, "OK", "started"), false, NOW + 100);
        assertTrue(wrongKind.cancel());
        assertEquals(TabWireParse.Reject.BAD_KIND, wrongKind.reject());

        String tradeNonce = inbox.requestTrade(A, "fugubot1", NOW + 300).orElseThrow();
        TabResponseInbox.Result applied =
                inbox.onGameMessage(trade(tradeNonce, "OK", "started"), false, NOW + 400);
        assertTrue(applied.applied());
        assertEquals(TabWireParse.Kind.TRADE, applied.kind());
        assertEquals("OK", applied.result());
        assertEquals("started", applied.message());
    }
}
