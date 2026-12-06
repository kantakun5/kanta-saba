package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MinionHubPanelProviderTest {
    private static final MinionPriceMath.ShopRates RATES =
            MinionPriceMath.rates(2, 12_000, 8_000, 100L, 45, 2_000);

    @Test
    void nonAdminGetsOnlyToggleActionsAndMatchesState() {
        HubPanelView offView =
                MinionHubPanelProvider.buildView(false, 25_000L, 5_000L, 10, RATES, false);
        assertEquals("minionsell", offView.entryId());
        assertEquals(4, offView.metrics().size());
        assertEquals("OFF", offView.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_WARN, offView.metrics().get(0).tone());
        assertEquals("250.00 ふぐコイン", offView.metrics().get(1).value());
        assertEquals("5000.00 ふぐコイン", offView.metrics().get(2).value());
        assertEquals("80%", offView.metrics().get(3).value());

        assertEquals(2, offView.actions().size());
        assertEquals("toggle_on", offView.actions().get(0).id());
        assertTrue(offView.actions().get(0).enabled());
        assertEquals("toggle_off", offView.actions().get(1).id());
        assertFalse(offView.actions().get(1).enabled());

        HubPanelView onView =
                MinionHubPanelProvider.buildView(true, 500_000L, 5_000L, 10, RATES, false);
        assertEquals("ON", onView.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_OK, onView.metrics().get(0).tone());
        assertFalse(onView.actions().get(0).enabled());
        assertTrue(onView.actions().get(1).enabled());
        assertEquals(HubPanelView.TONE_WARN, onView.sections().get(0).rows().get(1).tone());
    }

    @Test
    void adminGetsRunNowActionAndUncappedMissingRatesHandled() {
        HubPanelView adminView = MinionHubPanelProvider.buildView(true, 0L, 0L, 15, null, true);
        assertEquals(3, adminView.actions().size());
        assertEquals("run_now", adminView.actions().get(2).id());
        assertEquals(HubPanelView.STYLE_DANGER, adminView.actions().get(2).style());
        assertTrue(adminView.actions().get(2).enabled());
        assertEquals("無制限", adminView.metrics().get(2).value());
        assertEquals("未読込", adminView.metrics().get(3).value());
        assertEquals(HubPanelView.TONE_WARN, adminView.metrics().get(3).tone());
        assertFalse(MinionHubPanelProvider.canRunNow(false));
        assertTrue(MinionHubPanelProvider.canRunNow(true));

        HubPanelView confirmView =
                MinionHubPanelProvider.buildView(true, 0L, 0L, 15, null, true, true);
        assertEquals(4, confirmView.actions().size());
        assertEquals(MinionHubPanelProvider.ACTION_CONFIRM_RUN, confirmView.actions().get(2).id());
        assertEquals(HubPanelView.STYLE_DANGER, confirmView.actions().get(2).style());
        assertEquals(MinionHubPanelProvider.ACTION_CANCEL_RUN, confirmView.actions().get(3).id());

        HubPanelView denied = MinionHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.minion.sell", denied.sections().get(0).rows().get(0).value());
    }

    @Test
    void runtimeActionsEnforceToggleTwoStepConfirmPermissionsAndNoHang() throws Exception {
        UUID playerId = UUID.randomUUID();
        StubRuntime rt = new StubRuntime();
        MinionHubPanelProvider provider = new MinionHubPanelProvider(rt);
        assertEquals(Set.of("minionsell"), provider.supportedEntryIds());

        // Toggle ON and OFF
        HubPanelView turnedOn =
                provider.act(
                                HubPanelRequest.action(
                                        playerId,
                                        "Taro",
                                        "minionsell",
                                        MinionHubPanelProvider.ACTION_TOGGLE_ON))
                        .get(1, TimeUnit.SECONDS);
        assertTrue(rt.autoSellOn);
        assertEquals("ON", turnedOn.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_OK, turnedOn.noticeTone());

        HubPanelView turnedOff =
                provider.act(
                                HubPanelRequest.action(
                                        playerId,
                                        "Taro",
                                        "minionsell",
                                        MinionHubPanelProvider.ACTION_TOGGLE_OFF))
                        .get(1, TimeUnit.SECONDS);
        assertFalse(rt.autoSellOn);
        assertEquals("OFF", turnedOff.metrics().get(0).value());

        // Non-admin rejected from run_now and confirm_run
        rt.isAdmin = false;
        HubPanelView nonAdminRun =
                provider.act(
                                HubPanelRequest.action(
                                        playerId,
                                        "Taro",
                                        "minionsell",
                                        MinionHubPanelProvider.ACTION_RUN_NOW))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(HubPanelView.TONE_DANGER, nonAdminRun.noticeTone());
        assertEquals(0, rt.runNowCalls.get());

        // Admin 2-step confirm flow: confirm without step-1 does not execute
        rt.isAdmin = true;
        HubPanelView unprimed =
                provider.act(
                                HubPanelRequest.action(
                                        playerId,
                                        "Admin",
                                        "minionsell",
                                        MinionHubPanelProvider.ACTION_CONFIRM_RUN))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(HubPanelView.TONE_WARN, unprimed.noticeTone());
        assertEquals(0, rt.runNowCalls.get());

        // Step 1 -> Step 2 executes
        HubPanelView step1 =
                provider.act(
                                HubPanelRequest.action(
                                        playerId,
                                        "Admin",
                                        "minionsell",
                                        MinionHubPanelProvider.ACTION_RUN_NOW))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(HubPanelView.TONE_WARN, step1.noticeTone());
        assertTrue(
                step1.actions().stream()
                        .anyMatch(a -> MinionHubPanelProvider.ACTION_CONFIRM_RUN.equals(a.id())));
        assertEquals(0, rt.runNowCalls.get());

        HubPanelView step2 =
                provider.act(
                                HubPanelRequest.action(
                                        playerId,
                                        "Admin",
                                        "minionsell",
                                        MinionHubPanelProvider.ACTION_CONFIRM_RUN))
                        .get(1, TimeUnit.SECONDS);
        assertEquals(1, rt.runNowCalls.get());
        assertEquals(HubPanelView.TONE_OK, step2.noticeTone());
        assertTrue(step2.refreshDashboard());

        // Step 1 -> clearState() invalidates pending confirmation
        provider.act(
                        HubPanelRequest.action(
                                playerId,
                                "Admin",
                                "minionsell",
                                MinionHubPanelProvider.ACTION_RUN_NOW))
                .get(1, TimeUnit.SECONDS);
        provider.clearState();
        provider.act(
                        HubPanelRequest.action(
                                playerId,
                                "Admin",
                                "minionsell",
                                MinionHubPanelProvider.ACTION_CONFIRM_RUN))
                .get(1, TimeUnit.SECONDS);
        assertEquals(1, rt.runNowCalls.get());

        // Permission denied fail-closed
        rt.allowed = false;
        HubPanelView denied =
                provider.inspect(HubPanelRequest.inspect(playerId, "Taro", "minionsell"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("権限なし", denied.statusBadge());

        // Throwable inside handler must never hang (async and primary)
        rt.allowed = true;
        rt.throwError = true;
        rt.primaryThread = false;
        HubPanelView asyncErr =
                provider.inspect(HubPanelRequest.inspect(playerId, "Taro", "minionsell"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("停止中", asyncErr.statusBadge());

        rt.primaryThread = true;
        HubPanelView syncErr =
                provider.inspect(HubPanelRequest.inspect(playerId, "Taro", "minionsell"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("停止中", syncErr.statusBadge());
    }

    private static final class StubRuntime implements MinionHubPanelProvider.RuntimePort {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean allowed = true;
        boolean isAdmin = false;
        boolean autoSellOn = false;
        boolean throwError = false;
        final AtomicInteger runNowCalls = new AtomicInteger();

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        @Override
        public void scheduleSync(Runnable task) {
            task.run();
        }

        @Override
        public MinionHubPanelProvider.AccessState checkAccess(UUID playerId) {
            if (throwError) {
                throw new AssertionError("boom");
            }
            return new MinionHubPanelProvider.AccessState(allowed, isAdmin);
        }

        @Override
        public String toggle(UUID playerId, boolean force) {
            autoSellOn = force;
            return MinionTexts.toggled(force);
        }

        @Override
        public String runNow() {
            runNowCalls.incrementAndGet();
            return MinionTexts.started();
        }

        @Override
        public boolean isAutoSellEnabled(UUID playerId) {
            return autoSellOn;
        }

        @Override
        public long spentTodayMinor(UUID playerId) {
            return 0L;
        }

        @Override
        public long capCoins() {
            return 5_000L;
        }

        @Override
        public int intervalMinutes() {
            return 10;
        }

        @Override
        public MinionPriceMath.ShopRates rates() {
            return RATES;
        }
    }
}
