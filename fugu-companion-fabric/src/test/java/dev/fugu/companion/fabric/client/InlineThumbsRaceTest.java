package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.fabric.client.InlineThumbOfferDecision.OfferOutcome;
import dev.fugu.companion.fabric.client.InlineThumbOfferDecision.Tracker;
import org.junit.jupiter.api.Test;

class InlineThumbsRaceTest {
    @Test
    void clickWhileAutoInflightOpensViewerWithoutSchedulingDuplicateThumbFetch() {
        Tracker tracker = new Tracker();
        // P1 #3: interceptClick upgraded inflight.openViewer=true, so onOffer must ONLY open viewer
        // and MUST NOT also call schedule() with the same one-time readToken.
        OfferOutcome clicked = tracker.onOffer(true, true, false, 1_000L);
        assertFalse(clicked.scheduleThumb());
        assertTrue(clicked.openViewer());
        assertFalse(clicked.suppressedAsLateTimeout());
        // P2-3: clearing Phase.LOADING prevents the inline slot from sticking on "読み込み中..."
        assertTrue(InlineThumbOfferDecision.shouldClearLoadingPhaseOnOffer(true, true, false, clicked));

        // Auto-thumb mode schedules thumb only and does not open viewer.
        OfferOutcome auto = tracker.onOffer(true, false, false, 2_000L);
        assertTrue(auto.scheduleThumb());
        assertFalse(auto.openViewer());
        assertFalse(InlineThumbOfferDecision.shouldClearLoadingPhaseOnOffer(true, false, false, auto));

        // Dropped jobs do neither.
        OfferOutcome dropped = tracker.onOffer(true, true, true, 3_000L);
        assertFalse(dropped.scheduleThumb());
        assertFalse(dropped.openViewer());
        assertFalse(InlineThumbOfferDecision.shouldClearLoadingPhaseOnOffer(true, true, true, dropped));
    }

    @Test
    void delayedAutoTimeoutSuppressesUnwantedViewerOpenInside20sWindow() {
        Tracker tracker = new Tracker();
        long t0 = 50_000L;
        tracker.onAutoTimeout("chat-123", t0);
        assertEquals(t0, tracker.lastAutoTimeoutAtMs());
        assertEquals(t0 + 20_000L, tracker.lastAutoTimeoutUntilMs());
        assertTrue(tracker.timedOutAutoChatIdsSnapshot().containsKey("chat-123"));

        // Late offer arrives 5s later with job == null -> suppressed (does NOT pop open viewer!)
        OfferOutcome late = tracker.onOffer(false, false, false, t0 + 5_000L);
        assertFalse(late.openViewer());
        assertFalse(late.scheduleThumb());
        assertTrue(late.suppressedAsLateTimeout());

        // Explicit click during the suppression window has job != null && openViewer=true -> still opens!
        OfferOutcome explicitClick = tracker.onOffer(true, true, false, t0 + 6_000L);
        assertTrue(explicitClick.openViewer());
        assertFalse(explicitClick.scheduleThumb());

        // Once 20s window expires, unassociated offer (e.g. manual /media show) opens normally.
        OfferOutcome afterWindow = tracker.onOffer(false, false, false, t0 + 20_000L);
        assertTrue(afterWindow.openViewer());
        assertFalse(afterWindow.suppressedAsLateTimeout());
        assertTrue(tracker.timedOutAutoChatIdsSnapshot().isEmpty());
    }
}
