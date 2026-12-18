package dev.fugu.companion.client.tab;

import static dev.fugu.companion.client.tab.TabTestData.NOW;
import static dev.fugu.companion.client.tab.TabTestData.VIEWER;
import static dev.fugu.companion.client.tab.TabTestData.visibleNumber;
import static dev.fugu.companion.client.tab.TabTestData.visibleText;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TabTradeActionTest {
    private static final long MAX_AGE = 3_000L;

    @Test
    void rejectsOfflineSelfStalePluginAndPermission() {
        TabDetail online = TabTestData.online("a", visibleText("PRESENCE", "ONLINE"));
        TabDetail offline = TabTestData.offline("a", NOW - 1000L);

        assertTrue(TabTradeAction.validate(online, VIEWER, true, true, 0L, MAX_AGE).allowed());
        assertEquals(
                TabTradeAction.Reason.OFFLINE,
                TabTradeAction.validate(offline, VIEWER, true, true, 0L, MAX_AGE).reason());
        assertEquals(
                TabTradeAction.Reason.SELF,
                TabTradeAction.validate(online, TabTestData.A, true, true, 0L, MAX_AGE).reason());
        assertEquals(
                TabTradeAction.Reason.STALE,
                TabTradeAction.validate(online, VIEWER, true, true, MAX_AGE + 1, MAX_AGE).reason());
        assertEquals(
                TabTradeAction.Reason.PLUGIN_UNAVAILABLE,
                TabTradeAction.validate(online, VIEWER, false, true, 0L, MAX_AGE).reason());
        assertEquals(
                TabTradeAction.Reason.NO_PERMISSION,
                TabTradeAction.validate(online, VIEWER, true, false, 0L, MAX_AGE).reason());
        assertEquals(
                TabTradeAction.Reason.NO_TARGET,
                TabTradeAction.validate(null, VIEWER, true, true, 0L, MAX_AGE).reason());
    }

    @Test
    void payEntryIsEnabledOnlyWhenTheServerAdvertisesPay() {
        TabDetail online = TabTestData.online("a", visibleNumber("CASH_MINOR", 0L));
        TabDetail offline = TabTestData.offline("a", NOW - 1000L);

        TabTradeAction.PayEntry off = TabTradeAction.payEntry(online, VIEWER, false);
        assertFalse(off.available());
        assertEquals(TabTradeAction.PayReason.SERVICE_UNAVAILABLE, off.reason());
        assertEquals("送金画面へ（未対応）", off.label());

        TabTradeAction.PayEntry offOffline = TabTradeAction.payEntry(offline, VIEWER, false);
        assertFalse(offOffline.available());
        // Offline is distinguished from "no such target", but an old server still cannot pay.
        assertEquals("送金画面へ（オフライン・未対応）", offOffline.label());

        TabTradeAction.PayEntry self = TabTradeAction.payEntry(online, TabTestData.A, true);
        assertEquals(TabTradeAction.PayReason.SELF, self.reason());

        TabTradeAction.PayEntry none = TabTradeAction.payEntry(null, VIEWER, true);
        assertEquals(TabTradeAction.PayReason.NO_TARGET, none.reason());

        // The helper only reflects its boolean argument (Phase 2 contract). In B-215R Phase 1
        // TabOverlayState always passes false via payUsable(), so neither target is payable yet;
        // see TabOverlayStateTest#payIsDisabledByDefaultInPhase1AndSetterCannotEnableIt.
        TabTradeAction.PayEntry onlineReady = TabTradeAction.payEntry(online, VIEWER, true);
        assertTrue(onlineReady.available());
        TabTradeAction.PayEntry offlineReady = TabTradeAction.payEntry(offline, VIEWER, true);
        assertTrue(offlineReady.available());
        assertEquals("送金画面へ", offlineReady.label());
    }

    @Test
    void payReasonTextMatchesTheEntryReason() {
        assertEquals("自分には送金できません", TabTradeAction.payReasonText(TabTradeAction.PayReason.SELF));
        assertEquals(
                TabPayEntry.UNAVAILABLE_NOTE,
                TabTradeAction.payReasonText(TabTradeAction.PayReason.SERVICE_UNAVAILABLE));
        assertEquals("", TabTradeAction.payReasonText(TabTradeAction.PayReason.READY));
    }
}
