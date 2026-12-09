package dev.fugu.companion.client.tab;

import static dev.fugu.companion.client.tab.TabTestData.A;
import static dev.fugu.companion.client.tab.TabTestData.B;
import static dev.fugu.companion.client.tab.TabTestData.NOW;
import static dev.fugu.companion.client.tab.TabTestData.detail;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TabPayWireTest {
    @Test
    void payAttemptIssuesNonceAndAppliesSuccessAndErrorReplies() {
        TabResponseInbox inbox = new TabResponseInbox();
        TabOverlayState state = new TabOverlayState(inbox);
        state.open(A, NOW);
        state.setPayCommandAvailable(true);
        state.togglePin(B, "Bob", NOW);

        String detailNonce = state.tick(NOW).orElseThrow().nonce();
        TabResponseInbox.Result detailRes =
                inbox.onPacket(detail(detailNonce, B, "Bob", true, ""), NOW + 50L);
        assertTrue(detailRes.applied());
        state.applyDetail(detailRes.detail(), NOW + 50L);

        TabOverlayState.PayAttempt attempt = state.payAttempt("500", NOW + 400L);
        assertTrue(attempt.sent());
        assertEquals(B, attempt.request().target());
        assertEquals("500", attempt.request().amount());
        assertTrue(state.payInFlight(NOW + 450L));

        // Duplicate submit while in-flight is blocked.
        TabOverlayState.PayAttempt dup = state.payAttempt("500", NOW + 500L);
        assertFalse(dup.sent());

        // S2C PAY reply clears in-flight and displays sticky notice.
        String payLine =
                "FGT1|pay|"
                        + attempt.request().nonce()
                        + "|AWAITING_CONFIRM|3秒後に最終確認画面が開きます";
        TabResponseInbox.Result payRes = inbox.onPacket(payLine, NOW + 550L);
        assertTrue(payRes.applied());
        assertEquals(TabWireParse.Kind.PAY, payRes.kind());
        state.applyPayResult(payRes.result(), payRes.message(), NOW + 550L);
        assertFalse(state.payInFlight(NOW + 550L));
        assertTrue(state.hasStickyNotice());
        assertEquals("3秒後に最終確認画面が開きます", state.notice(NOW + 550L));

        // Error reply formats with code.
        TabOverlayState.PayAttempt second = state.payAttempt("9999999", NOW + 1_000L);
        assertTrue(second.sent());
        TabResponseInbox.Result errRes =
                inbox.onPacket(
                        "FGT1|pay|" + second.request().nonce() + "|REJECTED_LIMIT|上限を超えています",
                        NOW + 1_050L);
        assertTrue(errRes.applied());
        state.applyPayResult(errRes.result(), errRes.message(), NOW + 1_050L);
        assertEquals("上限を超えています（REJECTED_LIMIT）", state.notice(NOW + 1_050L));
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

        TabResponseInbox inbox = new TabResponseInbox();
        TabOverlayState state = new TabOverlayState(inbox);
        state.open(A, NOW);
        state.setPayCommandAvailable(true);
        state.togglePin(B, "Bob", NOW);

        String detailNonce = state.tick(NOW).orElseThrow().nonce();
        TabResponseInbox.Result detailRes =
                inbox.onPacket(detail(detailNonce, B, "Bob", true, ""), NOW + 50L);
        assertTrue(detailRes.applied());
        state.applyDetail(detailRes.detail(), NOW + 50L);

        TabOverlayState.PayAttempt created = state.payAttempt("100", NOW + 400L);
        assertTrue(created.sent());
        TabResponseInbox.Result createdRes =
                inbox.onPacket(
                        "FGT1|pay|" + created.request().nonce() + "|CREATED|3秒後に確認画面が開きます",
                        NOW + 450L);
        assertTrue(createdRes.applied());
        state.applyPayResult(createdRes.result(), createdRes.message(), NOW + 450L);
        assertFalse(state.payInFlight(NOW + 450L));
        assertEquals("3秒後に確認画面が開きます", state.notice(NOW + 450L));

        TabOverlayState.PayAttempt reused = state.payAttempt("100", NOW + 800L);
        assertTrue(reused.sent());
        TabResponseInbox.Result reusedRes =
                inbox.onPacket(
                        "FGT1|pay|" + reused.request().nonce() + "|REUSED|既存の送金確認を継続します",
                        NOW + 850L);
        assertTrue(reusedRes.applied());
        state.applyPayResult(reusedRes.result(), reusedRes.message(), NOW + 850L);
        assertFalse(state.payInFlight(NOW + 850L));
        assertEquals("既存の送金確認を継続します", state.notice(NOW + 850L));
    }

    @Test
    void failPaySendClearsInFlightAndPreventsStuckState() {
        TabResponseInbox inbox = new TabResponseInbox();
        TabOverlayState state = new TabOverlayState(inbox);
        state.open(A, NOW);
        state.setPayCommandAvailable(true);
        state.togglePin(B, "Bob", NOW);

        String detailNonce = state.tick(NOW).orElseThrow().nonce();
        TabResponseInbox.Result detailRes =
                inbox.onPacket(detail(detailNonce, B, "Bob", true, ""), NOW + 50L);
        assertTrue(detailRes.applied());
        state.applyDetail(detailRes.detail(), NOW + 50L);

        TabOverlayState.PayAttempt attempt = state.payAttempt("250", NOW + 400L);
        assertTrue(attempt.sent());
        assertTrue(state.payInFlight(NOW + 410L));

        state.failPaySend(TabPayEntry.UNAVAILABLE_NOTE, NOW + 410L);
        assertFalse(state.payInFlight(NOW + 410L));
        assertFalse(inbox.hasPending(NOW + 410L));
        assertTrue(state.hasStickyNotice());
        assertEquals(TabPayEntry.UNAVAILABLE_NOTE, state.notice(NOW + 410L));

        // When channel is unavailable, pay entry is disabled and payAttempt refuses cleanly.
        state.setPayCommandAvailable(false);
        assertFalse(state.payEntry().available());
        TabOverlayState.PayAttempt blocked = state.payAttempt("250", NOW + 800L);
        assertFalse(blocked.sent());
        assertEquals(TabPayEntry.UNAVAILABLE_NOTE, blocked.message());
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
