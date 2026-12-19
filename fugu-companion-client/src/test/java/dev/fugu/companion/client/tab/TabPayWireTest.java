package dev.fugu.companion.client.tab;

import static dev.fugu.companion.client.tab.TabTestData.A;
import static dev.fugu.companion.client.tab.TabTestData.B;
import static dev.fugu.companion.client.tab.TabTestData.NOW;
import static dev.fugu.companion.client.tab.TabTestData.detail;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * B-215R Phase 1: {@code /pay} is not shipped, so {@link TabOverlayState} must never issue a pay
 * request ({@code payUsable()} is always {@code false}; repeated attempts issue no nonce). The
 * Phase 2 contracts are retained and exercised at the layers that remain reachable: the
 * inbox/wire pay reply via {@link TabResponseInbox#requestPay}, and the {@code applyPayResult} /
 * {@code payNotice} formatting on the state. The Phase 2 in-flight duplicate-send guard inside
 * {@code payAttempt} stays unreachable in Phase 1 precisely because the gate never opens.
 */
class TabPayWireTest {
    @Test
    void payAttemptIsBlockedInPhase1AndStateNeverIssuesAPayNonce() {
        TabResponseInbox inbox = new TabResponseInbox();
        TabOverlayState state = new TabOverlayState(inbox);
        state.open(A, NOW);
        state.togglePin(B, "Bob", NOW);

        String detailNonce = state.tick(NOW).orElseThrow().nonce();
        TabResponseInbox.Result detailRes =
                inbox.onPacket(detail(detailNonce, B, "Bob", true, ""), NOW + 50L);
        assertTrue(detailRes.applied());
        state.applyDetail(detailRes.detail(), NOW + 50L);
        int issuedBeforePayAttempts = inbox.issuedCount();

        // Default (Phase 1): no /pay on the server, so the attempt is refused before any nonce.
        assertFalse(state.payCommandAvailable());
        assertFalse(state.payUsable());
        assertFalse(state.payEntry().available());
        TabOverlayState.PayAttempt attempt = state.payAttempt("500", NOW + 400L);
        assertFalse(attempt.sent());
        assertNull(attempt.request());
        assertEquals(TabPayEntry.UNAVAILABLE_NOTE, attempt.message());
        assertFalse(state.payInFlight(NOW + 400L));
        assertEquals(0, inbox.openRequests());
        assertEquals(issuedBeforePayAttempts, inbox.issuedCount());
        assertFalse(inbox.hasPending(NOW + 400L));

        // An explicit enable request is a no-op in Phase 1 and still issues nothing; repeated
        // submits never issue a nonce either (no double-send is possible through the gate).
        state.setPayCommandAvailable(true);
        assertFalse(state.payCommandAvailable());
        assertFalse(state.payUsable());
        assertFalse(state.payEntry().available());
        TabOverlayState.PayAttempt dup = state.payAttempt("500", NOW + 800L);
        assertFalse(dup.sent());
        assertNull(dup.request());
        assertEquals(TabPayEntry.UNAVAILABLE_NOTE, dup.message());
        assertFalse(state.payInFlight(NOW + 800L));
        TabOverlayState.PayAttempt third = state.payAttempt("500", NOW + 1200L);
        assertFalse(third.sent());
        assertNull(third.request());
        assertEquals(issuedBeforePayAttempts, inbox.issuedCount());
        assertEquals(0, inbox.openRequests());
    }

    @Test
    void applyPayResultKeepsPhase2NoticeContractWhileGateStaysClosed() {
        TabResponseInbox inbox = new TabResponseInbox();
        TabOverlayState state = new TabOverlayState(inbox);
        state.open(A, NOW);
        state.togglePin(B, "Bob", NOW);

        String detailNonce = state.tick(NOW).orElseThrow().nonce();
        TabResponseInbox.Result detailRes =
                inbox.onPacket(detail(detailNonce, B, "Bob", true, ""), NOW + 50L);
        assertTrue(detailRes.applied());
        state.applyDetail(detailRes.detail(), NOW + 50L);
        int issuedBeforePayAttempts = inbox.issuedCount();

        // Phase 1 gate: the attempt itself never sends, yet the Phase 2 reply-handling contract
        // (applyPayResult clears in-flight state and shows a sticky, formatted notice) is kept.
        assertFalse(state.payUsable());
        assertFalse(state.payAttempt("500", NOW + 400L).sent());
        assertEquals(issuedBeforePayAttempts, inbox.issuedCount());

        state.applyPayResult("CREATED", "", NOW + 500L);
        assertFalse(state.payInFlight(NOW + 500L));
        assertTrue(state.hasStickyNotice());
        assertEquals(
                "送金確認を開始しました（3秒後に最終確認画面が開きます）", state.notice(NOW + 500L));

        state.applyPayResult("REJECTED_LIMIT", "上限を超えています", NOW + 600L);
        assertFalse(state.payInFlight(NOW + 600L));
        assertTrue(state.hasStickyNotice());
        assertEquals("上限を超えています（REJECTED_LIMIT）", state.notice(NOW + 600L));

        // Applying a result never opens the gate or issues a nonce by itself.
        assertFalse(state.payUsable());
        assertEquals(issuedBeforePayAttempts, inbox.issuedCount());
        assertEquals(0, inbox.openRequests());
    }

    @Test
    void inboxStillAppliesPayRepliesForAnExplicitlyIssuedPayNonce() {
        // Phase 2 contract retention at the inbox layer only: when a nonce was explicitly issued
        // via requestPay, the matching FGT1|pay reply applies. TabOverlayState (above) never
        // issues such a nonce in Phase 1.
        TabResponseInbox inbox = new TabResponseInbox();
        String nonce = inbox.requestPay(B, "Bob", NOW).orElseThrow();

        TabResponseInbox.Result payRes =
                inbox.onPacket(
                        "FGT1|pay|" + nonce + "|AWAITING_CONFIRM|3秒後に最終確認画面が開きます",
                        NOW + 50L);
        assertTrue(payRes.applied());
        assertEquals(TabWireParse.Kind.PAY, payRes.kind());
        assertEquals("AWAITING_CONFIRM", payRes.result());
        assertEquals("3秒後に最終確認画面が開きます", payRes.message());

        String secondNonce = inbox.requestPay(B, "Bob", NOW + 400L).orElseThrow();
        TabResponseInbox.Result errRes =
                inbox.onPacket(
                        "FGT1|pay|" + secondNonce + "|REJECTED_LIMIT|上限を超えています",
                        NOW + 450L);
        assertTrue(errRes.applied());
        assertEquals("REJECTED_LIMIT", errRes.result());
    }

    @Test
    void payNoticeTreatsCreatedAndReusedAsSuccessWithoutCodeSuffix() {
        assertEquals(
                "送金確認を開始しました",
                TabOverlayState.payNotice("CREATED", "送金確認を開始しました"));
        assertEquals(
                "既存の送金確認を再利用します",
                TabOverlayState.payNotice("REUSED", "既存の送金確認を再利用します"));
        assertEquals(
                "送金確認を開始しました（3秒後に最終確認画面が開きます）",
                TabOverlayState.payNotice("CREATED", ""));
        assertEquals(
                "送金確認を開始しました（3秒後に最終確認画面が開きます）",
                TabOverlayState.payNotice("REUSED", "   "));
    }

    @Test
    void failPaySendShowsUnavailableNoteAndLeavesNoPendingPay() {
        TabResponseInbox inbox = new TabResponseInbox();
        TabOverlayState state = new TabOverlayState(inbox);
        state.open(A, NOW);
        state.togglePin(B, "Bob", NOW);

        String detailNonce = state.tick(NOW).orElseThrow().nonce();
        TabResponseInbox.Result detailRes =
                inbox.onPacket(detail(detailNonce, B, "Bob", true, ""), NOW + 50L);
        assertTrue(detailRes.applied());
        state.applyDetail(detailRes.detail(), NOW + 50L);

        state.failPaySend(TabPayEntry.UNAVAILABLE_NOTE, NOW + 410L);
        assertFalse(state.payInFlight(NOW + 410L));
        assertFalse(inbox.hasPending(NOW + 410L));
        assertTrue(state.hasStickyNotice());
        assertEquals(TabPayEntry.UNAVAILABLE_NOTE, state.notice(NOW + 410L));

        // Phase 1: the pay entry stays disabled and payAttempt refuses cleanly (no send).
        assertFalse(state.payEntry().available());
        TabOverlayState.PayAttempt blocked = state.payAttempt("250", NOW + 800L);
        assertFalse(blocked.sent());
        assertNull(blocked.request());
        assertEquals(TabPayEntry.UNAVAILABLE_NOTE, blocked.message());
        assertEquals(0, inbox.openRequests());
    }

    @Test
    void payReplyCannotSatisfyDetailRequest() {
        TabResponseInbox inbox = new TabResponseInbox();
        inbox.sessionStart();
        String nonce = inbox.requestDetail(B, "Bob", NOW).orElseThrow();
        TabResponseInbox.Result res =
                inbox.onPacket("FGT1|pay|" + nonce + "|OK|done", NOW + 50L);
        assertFalse(res.applied());
        assertEquals(TabWireParse.Reject.BAD_KIND, res.reject());
    }
}
