package dev.fugu.companion.client.tab;

import static dev.fugu.companion.client.tab.TabTestData.A;
import static dev.fugu.companion.client.tab.TabTestData.B;
import static dev.fugu.companion.client.tab.TabTestData.NOW;
import static dev.fugu.companion.client.tab.TabTestData.VIEWER;
import static dev.fugu.companion.client.tab.TabTestData.state;
import static dev.fugu.companion.client.tab.TabTestData.text;
import static dev.fugu.companion.client.tab.TabTestData.trade;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TabOverlayStateTest {
    private final TabResponseInbox inbox =
            new TabResponseInbox(
                    new SecureRandom() {
                        private int value;

                        @Override
                        public int nextInt(int bound) {
                            return value++ % bound;
                        }
                    });
    private final TabOverlayState state = new TabOverlayState(inbox);

    private static TabDetail detail(UUID id, String name, boolean online) {
        return new TabDetail(id, name, online, online ? 0L : NOW - 60_000L, NOW, List.of());
    }

    private static String detailLine(String nonce, UUID id, String name, boolean online, String fields) {
        return TabTestData.detail(nonce, id, name, online, 0L, NOW, fields);
    }

    @Test
    void hoverWaitsThreeHundredMillisecondsThenRequestsOneTarget() {
        state.open(VIEWER, NOW);
        state.hoverRow(A, "fugubot1", NOW);
        assertTrue(state.tick(NOW + 299).isEmpty());
        Optional<TabOverlayState.Request> request = state.tick(NOW + 300);
        assertTrue(request.isPresent());
        assertEquals(TabOverlayState.Kind.DETAIL, request.orElseThrow().kind());
        assertEquals(A, request.orElseThrow().target());
        // A single outstanding request is reused, never duplicated.
        assertTrue(state.tick(NOW + 400).isEmpty());
    }

    @Test
    void pinSkipsDwellAndSurvivesHoverChanges() {
        state.open(VIEWER, NOW);
        state.togglePin(A, "fugubot1", NOW);
        Optional<TabOverlayState.Request> request = state.tick(NOW + 1);
        assertTrue(request.isPresent());
        state.applyDetail(detail(A, "fugubot1", true), NOW + 10);
        assertNotNull(state.detail());

        state.hoverRow(B, "fugubot2", NOW + 20);
        assertEquals(A, state.pinnedId());
        assertEquals(A, state.selectionId());
        assertNotNull(state.detail(), "hovering another row must not replace the pinned detail");

        state.unpin(NOW + 30);
        assertEquals(A, state.selectionId());
        state.hoverRow(B, "fugubot2", NOW + 40);
        assertEquals(B, state.selectionId());
    }

    @Test
    void targetSwitchDropsTheOldDetail() {
        state.open(VIEWER, NOW);
        state.hoverRow(A, "a", NOW);
        state.applyDetail(detail(A, "a", true), NOW + 10);
        assertNotNull(state.detail());
        state.hoverRow(B, "b", NOW + 20);
        assertNull(state.detail());
        assertEquals(B, state.selectionId());
    }

    @Test
    void closeAndLogoutDiscardEverything() {
        state.open(VIEWER, NOW);
        state.togglePin(A, "a", NOW);
        state.applyDetail(detail(A, "a", true), NOW + 10);
        state.close(NOW + 20);
        assertFalse(state.isOpen());
        assertNull(state.detail());
        assertNull(state.pinnedId());
        assertTrue(state.tick(NOW + 30).isEmpty());

        state.open(VIEWER, NOW + 100);
        state.togglePin(A, "a", NOW + 100);
        state.logout(NOW + 110);
        assertNull(state.detail());
        assertNull(state.viewerId());
    }

    @Test
    void appliesOnlyTheCurrentTarget() {
        state.open(VIEWER, NOW);
        state.hoverRow(A, "a", NOW);
        state.applyDetail(detail(B, "b", true), NOW + 10);
        assertNull(state.detail());
        state.applyDetail(detail(A, "a", true), NOW + 20);
        assertNotNull(state.detail());
    }

    @Test
    void offlineLookupDoesNotJoinTheList() {
        state.open(VIEWER, NOW);
        Optional<TabOverlayState.Request> lookup = state.search("fugubot2", NOW);
        assertTrue(lookup.isPresent());
        assertEquals(TabOverlayState.Kind.DETAIL, lookup.orElseThrow().kind());
        assertNull(lookup.orElseThrow().target());
        assertNull(state.selectionId());

        state.applyDetail(detail(B, "fugubot2", false), NOW + 100);
        assertEquals(B, state.lookupId());
        assertEquals(B, state.selectionId());
        assertFalse(state.detail().online());
        assertTrue(
                state.lines(NOW + 100).stream()
                        .anyMatch(line -> line.label().equals("最終ログイン")));
    }

    @Test
    void privacyMaskNeverShowsAValue() {
        state.open(VIEWER, NOW);
        state.togglePin(A, "a", NOW);
        String nonce = state.tick(NOW + 1).orElseThrow().nonce();
        TabResponseInbox.Result result =
                inbox.onGameMessage(
                        detailLine(
                                nonce,
                                A,
                                "a",
                                true,
                                state("CASH_MINOR", "HIDDEN") + "," + state("LIFETIME_XP", "HIDDEN")),
                        false,
                        NOW + 10);
        assertTrue(result.applied());
        state.applyDetail(result.detail(), NOW + 10);
        for (TabFieldText.Line line : state.lines(NOW + 10)) {
            if (line.label().equals("所持金") || line.label().equals("生涯XP")) {
                assertEquals("非公開", line.value());
            }
        }
        assertTrue(
                result.detail().fields().stream()
                        .filter(TabDetail.Field::hidden)
                        .allMatch(field -> field.text() == null && field.number() == null));
    }

    @Test
    void tradeNeedsFreshOnlineDetailAndCallsOnlyTheRequest() {
        state.open(VIEWER, NOW);
        state.togglePin(A, "fugubot1", NOW);
        assertFalse(state.tradeAttempt(NOW + 10).sent());
        assertTrue(state.tradeAttempt(NOW + 10).message().contains("再確認"));

        state.applyDetail(detail(A, "fugubot1", true), NOW + 20);
        TabOverlayState.TradeAttempt attempt = state.tradeAttempt(NOW + 30);
        assertTrue(attempt.sent());
        assertEquals(TabOverlayState.Kind.TRADE, attempt.request().kind());
        assertEquals(A, attempt.request().target());
        assertTrue(attempt.message().contains("相手の画面"));

        // A stale summary must not dispatch a trade.
        assertFalse(state.tradeAttempt(NOW + 20 + TabTradeAction.MAX_DETAIL_AGE_MS + 1).sent());
    }

    @Test
    void lookupOnlineTargetCanTrade() {
        state.open(VIEWER, NOW);
        assertTrue(state.search("fugubot2", NOW).isPresent());
        state.applyDetail(detail(B, "fugubot2", true), NOW + 100);

        // Lookup-resolved target: no pinned/hover row, but selectionId() resolves to the lookup
        // and the same detail pane must offer a working trade button (not "再確認しています").
        assertNull(state.pinnedId());
        assertNull(state.hoverId());
        assertEquals(B, state.lookupId());
        assertEquals(B, state.selectionId());
        assertNotNull(state.detail());
        assertTrue(state.detail().online());

        // search() issued a detail nonce at NOW, so the trade nonce needs past the 250 ms rate.
        TabOverlayState.TradeAttempt attempt = state.tradeAttempt(NOW + 400);
        assertTrue(attempt.sent());
        assertEquals(TabOverlayState.Kind.TRADE, attempt.request().kind());
        assertEquals(B, attempt.request().target());
        assertEquals("fugubot2", attempt.request().expectedName());
        assertTrue(state.tradeInFlight(NOW + 401));

        // The one-click lock applies on the lookup path too.
        TabOverlayState.TradeAttempt dup = state.tradeAttempt(NOW + 800);
        assertFalse(dup.sent());
        assertTrue(dup.message().contains("応答"));

        state.applyTradeResult("OK", "started", NOW + 900);
        assertFalse(state.tradeInFlight(NOW + 901));
        assertTrue(state.tradeAttempt(NOW + 1000).sent());
    }

    @Test
    void lookupOfflineTargetCannotTrade() {
        state.open(VIEWER, NOW);
        assertTrue(state.search("fugubot2", NOW).isPresent());
        state.applyDetail(detail(B, "fugubot2", false), NOW + 100);
        assertEquals(B, state.lookupId());
        assertEquals(B, state.selectionId());

        TabOverlayState.TradeAttempt attempt = state.tradeAttempt(NOW + 400);
        assertFalse(attempt.sent());
        assertTrue(attempt.message().contains("オフライン"));
        assertFalse(state.tradeInFlight(NOW + 400));
    }

    @Test
    void hoverAndClickAlwaysNameTheSameRow() {
        state.open(VIEWER, NOW);
        state.hoverRow(A, "a", NOW);
        assertEquals(A, state.selectionId(), "hover selects the row under the cursor");
        state.togglePin(A, "a", NOW + 1);
        assertEquals(A, state.pinnedId(), "the click pins the hovered row");
        assertEquals(A, state.selectionId());

        // Back to the list: unpin, then the next paint follows the cursor to another row.
        state.unpin(NOW + 10);
        state.hoverRow(B, "b", NOW + 20);
        assertEquals(B, state.selectionId());
        state.togglePin(B, "b", NOW + 30);
        assertEquals(B, state.pinnedId());
        assertEquals(B, state.selectionId());
    }

    @Test
    void aDoubleClickSendsOnlyOneTradeCommand() {
        state.open(VIEWER, NOW);
        state.togglePin(A, "fugubot1", NOW);
        state.applyDetail(detail(A, "fugubot1", true), NOW + 20);
        TabOverlayState.TradeAttempt first = state.tradeAttempt(NOW + 30);
        assertTrue(first.sent());
        assertTrue(state.tradeInFlight(NOW + 31));

        // 400 ms later the inbox rate limit has passed, so without the lock a second nonce (and a
        // second `/fugu tab trade`) would be sent. R3 saw exactly that.
        TabOverlayState.TradeAttempt second = state.tradeAttempt(NOW + 430);
        assertFalse(second.sent());
        assertTrue(second.message().contains("応答"));
        assertTrue(state.tradeInFlight(NOW + 430));

        // The server's answer releases the lock; a deliberate retry is allowed again.
        state.applyTradeResult("OK", "started", NOW + 500);
        assertFalse(state.tradeInFlight(NOW + 501));
        assertTrue(state.tradeAttempt(NOW + 600).sent());
    }

    @Test
    void closingTheScreenClearsTheTradeLock() {
        state.open(VIEWER, NOW);
        state.togglePin(A, "fugubot1", NOW);
        state.applyDetail(detail(A, "fugubot1", true), NOW + 20);
        assertTrue(state.tradeAttempt(NOW + 30).sent());
        state.close(NOW + 40);
        assertFalse(state.tradeInFlight(NOW + 41));
    }

    @Test
    void offlineTargetCannotTradeButPayEntryIsDistinct() {
        state.open(VIEWER, NOW);
        state.togglePin(A, "fugubot1", NOW);
        state.applyDetail(detail(A, "fugubot1", false), NOW + 10);
        TabOverlayState.TradeAttempt attempt = state.tradeAttempt(NOW + 20);
        assertFalse(attempt.sent());
        assertTrue(attempt.message().contains("オフライン"));

        TabTradeAction.PayEntry pay = state.payEntry();
        assertFalse(pay.available());
        assertTrue(pay.label().contains("オフライン"));
    }

    @Test
    void tradeResultNeverLooksApproved() {
        state.open(VIEWER, NOW);
        state.applyTradeResult("OK", "started", NOW);
        assertTrue(state.notice(NOW).contains("相手の画面も開きます"));
        state.applyTradeResult("REJECTED", "offline", NOW + 10);
        assertTrue(state.notice(NOW + 10).contains("取引できませんでした"));
        assertFalse(state.notice(NOW + 10).contains("承認"));
    }

    @Test
    void rejectionClearsANameLookupAndShowsAReason() {
        state.open(VIEWER, NOW);
        state.search("missing", NOW);
        state.applyReject(TabWireParse.Reject.NAME_CHANGED, NOW + 10);
        assertNull(state.lookupId());
        assertTrue(state.notice(NOW + 10).contains("破棄"));
    }

    @Test
    void notesExpire() {
        state.open(VIEWER, NOW);
        state.note("hello", NOW);
        assertEquals("hello", state.notice(NOW + 100));
        assertEquals("", state.notice(NOW + 9_000));
    }

    @Test
    void tradeNoticeDoesNotClaimApproval() {
        assertEquals(
                "取引を開始しました。相手の画面も開きます（started）",
                TabOverlayState.tradeNotice("OK", "started"));
        assertEquals("取引できませんでした（OFFLINE）", TabOverlayState.tradeNotice("OFFLINE", ""));
        assertFalse(TabOverlayState.tradeNotice("OK", "").contains("承認"));
    }

    @Test
    void stateDoesNotAcceptTradeAnswersForDetailRequests() {
        state.open(VIEWER, NOW);
        state.hoverRow(A, "a", NOW);
        String detailNonce = state.tick(NOW + 300).orElseThrow().nonce();
        TabResponseInbox.Result result =
                inbox.onGameMessage(trade(detailNonce, "OK", ""), false, NOW + 310);
        assertTrue(result.cancel());
        assertFalse(result.applied());
        assertNull(state.detail());
    }

    @Test
    void lookupAnswerFromWrongNameIsIgnored() {
        state.open(VIEWER, NOW);
        state.search("fugubot2", NOW);
        state.applyDetail(detail(A, "someone", false), NOW + 10);
        assertNull(state.lookupId());
        assertNull(state.detail());
    }

    @Test
    void payIsDisabledByDefaultInPhase1AndSetterCannotEnableIt() {
        state.open(VIEWER, NOW);
        state.togglePin(A, "fugubot1", NOW);
        state.applyDetail(detail(A, "fugubot1", true), NOW + 10);

        // B-215R Phase 1: /pay is not shipped, so paying is fixed unavailable by default.
        assertFalse(TabOverlayState.PHASE1_PAY_ENABLED);
        assertFalse(state.payCommandAvailable());
        assertFalse(state.payUsable());
        assertFalse(state.payEntry().available());
        assertEquals(TabTradeAction.PayReason.SERVICE_UNAVAILABLE, state.payEntry().reason());
        assertTrue(state.payCommand("10").isEmpty());
        assertTrue(state.payCommand("10.50").isEmpty());
        assertTrue(state.payCommand("").isEmpty());

        // Even an explicit enable request (e.g. a Fabric caller probing the channel) cannot
        // turn Phase 1 paying on: no entry, no /pay command and no PayRequest is ever produced.
        state.setPayCommandAvailable(true);
        assertFalse(state.payCommandAvailable());
        assertFalse(state.payUsable());
        assertFalse(state.payEntry().available());
        assertTrue(state.payCommand("10.50").isEmpty());
        assertTrue(state.payCommand(" 1000000.00 ").isEmpty());
        TabOverlayState.PayAttempt attempt = state.payAttempt("500", NOW + 400);
        assertFalse(attempt.sent());
        assertNull(attempt.request());
        assertEquals(TabPayEntry.UNAVAILABLE_NOTE, attempt.message());
        assertFalse(state.payInFlight(NOW + 400));
        assertEquals(0, inbox.openRequests());

        // Offline targets stay distinguished in the label, but are likewise never payable.
        state.togglePin(B, "fugubot2", NOW + 100);
        state.applyDetail(detail(B, "fugubot2", false), NOW + 110);
        assertFalse(state.payEntry().available());
        assertTrue(state.payEntry().label().contains("オフライン"));
        assertTrue(state.payCommand("5").isEmpty());

        // Self never offers the entry either.
        state.togglePin(VIEWER, "me", NOW + 200);
        state.applyDetail(detail(VIEWER, "me", true), NOW + 210);
        assertFalse(state.payEntry().available());
        assertTrue(state.payCommand("5").isEmpty());
    }

    @Test
    void payCommandStaysEmptyInPhase1RegardlessOfSelection() {
        state.open(VIEWER, NOW);
        state.setPayCommandAvailable(true);
        state.hoverRow(A, "a", NOW);
        state.applyDetail(detail(A, "a", true), NOW + 10);
        assertEquals(A, state.selectionId());
        assertTrue(state.payCommand("1").isEmpty());

        state.hoverRow(B, "b", NOW + 20); // switches selection and drops A's detail
        assertTrue(state.payCommand("1").isEmpty());
    }

    @Test
    void lookupStaysUntilAnExplicitActionAndRejectsHoverChanges() {
        state.open(VIEWER, NOW);
        assertTrue(state.search("fugubot2", NOW).isPresent());
        assertTrue(state.isLookupActive());
        // A hover over a row must not discard the pending lookup or the result.
        state.hoverRow(A, "someone", NOW + 10);
        assertNull(state.hoverId());
        assertTrue(state.isLookupActive());

        state.applyDetail(detail(B, "fugubot2", false), NOW + 100);
        assertEquals(B, state.lookupId());
        assertTrue(state.isLookupActive());
        // Still no hover takeover while the result is displayed.
        state.hoverRow(A, "someone", NOW + 110);
        assertNull(state.hoverId());
        assertEquals(B, state.selectionId());

        // A row click is an explicit action: it clears the lookup and pins the row.
        state.togglePin(A, "someone", NOW + 200);
        assertFalse(state.isLookupActive());
        assertEquals(A, state.pinnedId());
    }

    @Test
    void searchAcceptsAFullUuidAndRejectsOverlongTextWithoutTruncating() {
        state.open(VIEWER, NOW);
        String uuid = "9f4b269b-1fef-3dec-9f0b-99a52205b1c1";
        assertEquals(36, uuid.length());
        TabOverlayState.Request request = state.search(uuid, NOW).orElseThrow();
        assertEquals(uuid, request.expectedName());
        assertEquals(uuid, state.lookupQuery());

        StringBuilder tooLong = new StringBuilder();
        for (int i = 0; i < TabOverlayState.MAX_SEARCH_CHARS + 1; i++) {
            tooLong.append('a');
        }
        assertTrue(state.search(tooLong.toString(), NOW + 300).isEmpty());
        assertTrue(state.notice(NOW + 300).contains("長すぎ"));
    }

    @Test
    void cashKeepsTheLastPublicValueWhileTheServerRefreshes() {
        state.open(VIEWER, NOW);
        state.togglePin(A, "a", NOW);
        state.applyDetail(
                new TabDetail(
                        A,
                        "a",
                        true,
                        0L,
                        NOW,
                        List.of(new TabDetail.Field("CASH_MINOR", "VISIBLE", null, 123456L))),
                NOW + 10);
        assertEquals("¥1,234.56", find(state.lines(NOW + 10), "所持金"));

        // The next detail refresh has no cash yet (server cache is slower): keep the old value and
        // mark it as updating instead of flashing 未定.
        state.applyDetail(
                new TabDetail(
                        A,
                        "a",
                        true,
                        0L,
                        NOW,
                        List.of(new TabDetail.Field("CASH_MINOR", "UNKNOWN", null, null))),
                NOW + 3_000);
        assertEquals("¥1,234.56（更新中）", find(state.lines(NOW + 3_000), "所持金"));

        // After the retention window it is honestly undetermined.
        assertEquals("未定", find(state.lines(NOW + 20_000), "所持金"));

        // Opt-out always wins and never shows the retained value.
        state.applyDetail(
                new TabDetail(
                        A,
                        "a",
                        true,
                        0L,
                        NOW,
                        List.of(new TabDetail.Field("CASH_MINOR", "HIDDEN", null, null))),
                NOW + 20_100);
        assertEquals("非公開", find(state.lines(NOW + 20_100), "所持金"));
    }

    @Test
    void serverErrorsExplainTheNextActionAndStopWaiting() {
        state.open(VIEWER, NOW);
        state.search("missing", NOW);
        state.applyError("NOT_FOUND", "索引に無いプレイヤーです", NOW + 10);
        assertFalse(state.isLookupActive());
        assertTrue(state.notice(NOW + 10).contains("UUID"));
        assertTrue(state.notice(NOW + 10).contains("NOT_FOUND"));

        state.applyError("AMBIGUOUS", null, NOW + 20);
        assertTrue(state.notice(NOW + 20).contains("完全な名前"));
        state.applyError("NO_PERMISSION", null, NOW + 30);
        assertTrue(state.notice(NOW + 30).contains("fugu.tab.use"));
        state.applyError("RATE_LIMITED", null, NOW + 40);
        assertTrue(state.notice(NOW + 40).contains("少し待って"));
    }

    @Test
    void cashMemoIsPerTargetAndHiddenClearsOnlyThatTarget() {
        state.open(VIEWER, NOW);
        state.togglePin(A, "a", NOW);
        state.applyDetail(
                new TabDetail(
                        A,
                        "a",
                        true,
                        0L,
                        NOW,
                        List.of(new TabDetail.Field("CASH_MINOR", "VISIBLE", null, 100L))),
                NOW + 10);
        assertEquals("¥1.00", find(state.lines(NOW + 10), "所持金"));

        state.togglePin(B, "b", NOW + 20);
        state.applyDetail(
                new TabDetail(
                        B,
                        "b",
                        true,
                        0L,
                        NOW,
                        List.of(new TabDetail.Field("CASH_MINOR", "UNKNOWN", null, null))),
                NOW + 30);
        // B has no public cash memory; A's value must not leak into B.
        assertEquals("未定", find(state.lines(NOW + 30), "所持金"));

        state.togglePin(A, "a", NOW + 40);
        state.applyDetail(
                new TabDetail(
                        A,
                        "a",
                        true,
                        0L,
                        NOW,
                        List.of(new TabDetail.Field("CASH_MINOR", "UNKNOWN", null, null))),
                NOW + 50);
        // Returning to A keeps A's last public value.
        assertEquals("¥1.00（更新中）", find(state.lines(NOW + 50), "所持金"));

        state.applyDetail(
                new TabDetail(
                        A,
                        "a",
                        true,
                        0L,
                        NOW,
                        List.of(new TabDetail.Field("CASH_MINOR", "HIDDEN", null, null))),
                NOW + 60);
        assertEquals("非公開", find(state.lines(NOW + 60), "所持金"));

        state.applyDetail(
                new TabDetail(
                        A,
                        "a",
                        true,
                        0L,
                        NOW,
                        List.of(new TabDetail.Field("CASH_MINOR", "UNKNOWN", null, null))),
                NOW + 70);
        // Opt-out removed A's memo; it is not resurrected.
        assertEquals("未定", find(state.lines(NOW + 70), "所持金"));
    }

    @Test
    void pinHoverSelectsTheSmallScreenTarget() {
        state.open(VIEWER, NOW);
        state.hoverRow(A, "fugubot1", NOW);
        state.pinHover(NOW + 10);
        assertEquals(A, state.pinnedId());
        assertTrue(state.tick(NOW + 20).isPresent());
    }

    private static String find(List<TabFieldText.Line> lines, String label) {
        return lines.stream()
                .filter(line -> line.label().equals(label))
                .findFirst()
                .map(TabFieldText.Line::value)
                .orElseThrow(() -> new AssertionError("missing " + label + " in " + lines));
    }

    @Test
    void fieldsShowServerMaskText() {
        state.open(VIEWER, NOW);
        state.hoverRow(A, "a", NOW);
        state.applyDetail(
                new TabDetail(
                        A,
                        "a",
                        true,
                        0L,
                        NOW,
                        List.of(
                                new TabDetail.Field("VOICE", "UNKNOWN", null, null),
                                new TabDetail.Field("PRESENCE", "VISIBLE", "ONLINE", null))),
                NOW + 10);
        List<TabFieldText.Line> lines = state.lines(NOW + 10);
        assertTrue(lines.stream().anyMatch(line -> line.value().equals("VC未定")));
        assertTrue(lines.stream().anyMatch(line -> line.value().equals("online")));
    }
}
