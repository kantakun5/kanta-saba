package dev.fugu.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class JobsTaxHubPanelProviderTest {
    private static final JobsTaxSettings SETTINGS =
            JobsTaxSettings.parse(true, 5_000, JobsTaxSettings.DEFAULT_TREASURY, 2, List.of())
                    .settings();

    @Test
    void zeroIncomeHighlightsFirstTierAsOk() {
        HubPanelView view =
                JobsTaxPanelBuilder.buildView(
                        SETTINGS,
                        new JobsDailyIncomeService.Snapshot(0L, 0L),
                        Duration.ofHours(5).plusMinutes(12));

        assertEquals("tax", view.entryId());
        assertEquals(4, view.metrics().size());
        assertEquals("0 ふぐコイン", view.metrics().get(0).value());
        assertEquals("0%", view.metrics().get(1).value());
        assertEquals(HubPanelView.TONE_OK, view.metrics().get(1).tone());
        assertEquals("15000 コイン (5%)", view.metrics().get(2).value());
        assertEquals("5時間12分 (02:00 JST)", view.metrics().get(3).value());

        List<HubPanelView.Row> tiers = view.sections().get(0).rows();
        assertEquals(3, tiers.size());
        assertEquals(HubPanelView.TONE_OK, tiers.get(0).tone());
        assertEquals("現在の適用段階", tiers.get(0).subtext());
        assertEquals(HubPanelView.TONE_INFO, tiers.get(1).tone());
    }

    @Test
    void higherBracketsHighlightActiveTierWithWarnAndShowTopStage() {
        HubPanelView mid =
                JobsTaxPanelBuilder.buildView(
                        SETTINGS,
                        new JobsDailyIncomeService.Snapshot(2_000_000L, 25_000L),
                        Duration.ofMinutes(45));
        assertEquals("5%", mid.metrics().get(1).value());
        assertEquals(HubPanelView.TONE_WARN, mid.metrics().get(1).tone());
        assertEquals("30000 コイン (10%)", mid.metrics().get(2).value());
        assertEquals(HubPanelView.TONE_WARN, mid.sections().get(0).rows().get(1).tone());
        assertEquals("現在の適用段階", mid.sections().get(0).rows().get(1).subtext());
        assertEquals(HubPanelView.TONE_INFO, mid.sections().get(0).rows().get(0).tone());

        HubPanelView top =
                JobsTaxPanelBuilder.buildView(
                        SETTINGS,
                        new JobsDailyIncomeService.Snapshot(6_000_000L, 275_000L),
                        Duration.ofMinutes(10));
        assertEquals("10%", top.metrics().get(1).value());
        assertEquals("最高段階", top.metrics().get(2).value());
        assertEquals(HubPanelView.TONE_WARN, top.sections().get(0).rows().get(2).tone());
    }

    @Test
    void disabledTaxSettingsShowsDisabledState() {
        JobsTaxSettings disabled = JobsTaxSettings.disabled(2);
        HubPanelView view =
                JobsTaxPanelBuilder.buildView(
                        disabled,
                        new JobsDailyIncomeService.Snapshot(300_000L, 0L),
                        Duration.ofHours(1));
        assertEquals("無効 (0%)", view.metrics().get(1).value());
        assertEquals("税制無効", view.metrics().get(2).value());
        assertEquals("税制無効", view.statusBadge());
        assertEquals(
                0,
                view.sections().get(0).rows().stream()
                        .filter(r -> "現在の適用段階".equals(r.subtext()))
                        .count());

        HubPanelView denied = JobsTaxPanelBuilder.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.tax.use", denied.sections().get(0).rows().get(0).value());
    }

    @Test
    void inspectCompletesOnPermissionDenyAsyncReadAndThrowableWithoutHanging() throws Exception {
        UUID playerId = UUID.randomUUID();
        StubRuntime rt = new StubRuntime();
        JobsTaxHubPanelProvider provider = new JobsTaxHubPanelProvider(rt, SETTINGS);
        assertEquals(Set.of("tax"), provider.supportedEntryIds());

        // Permission denied
        rt.access = false;
        HubPanelView denied =
                provider.inspect(HubPanelRequest.inspect(playerId, "Taro", "tax"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("権限なし", denied.statusBadge());

        // Service unavailable
        rt.access = true;
        rt.incomeService = null;
        HubPanelView unavail =
                provider.inspect(HubPanelRequest.inspect(playerId, "Taro", "tax"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("読取不可", unavail.statusBadge());

        // Successful async read
        rt.incomeService = stubIncomeService(new JobsDailyIncomeService.Snapshot(2_000_000L, 25_000L), false);
        HubPanelView ok =
                provider.inspect(HubPanelRequest.inspect(playerId, "Taro", "tax"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("5%", ok.metrics().get(1).value());

        // Async Throwable completes with unavailable view instead of hanging
        rt.incomeService = stubIncomeService(null, true);
        HubPanelView asyncErr =
                provider.inspect(HubPanelRequest.inspect(playerId, "Taro", "tax"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("読取不可", asyncErr.statusBadge());

        // Primary/sync scheduling Throwable completes with stopped view instead of hanging
        rt.primaryThread = false;
        rt.throwOnSyncSchedule = true;
        HubPanelView stopped =
                provider.inspect(HubPanelRequest.inspect(playerId, "Taro", "tax"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("停止中", stopped.statusBadge());
    }

    private static JobsDailyIncomeService stubIncomeService(
            JobsDailyIncomeService.Snapshot snapshot, boolean throwError) {
        return new JobsDailyIncomeService() {
            @Override
            public String dayKey(Instant instant) {
                return "2026-12-06";
            }

            @Override
            public Instant nextRollover(Instant instant) {
                return instant.plus(Duration.ofHours(3));
            }

            @Override
            public Snapshot get(String playerId, String dayKey) {
                if (throwError) {
                    throw new AssertionError("sqlite read crash");
                }
                return snapshot;
            }

            @Override
            public CompletableFuture<Applied> apply(
                    String playerId, String dayKey, long grossDelta, TaxCalculator taxOf) {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public CompletableFuture<Snapshot> revert(
                    String playerId, String dayKey, long grossDelta, long taxDelta) {
                return CompletableFuture.completedFuture(null);
            }
        };
    }

    private static final class StubRuntime implements JobsTaxHubPanelProvider.RuntimePort {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean access = true;
        boolean throwOnSyncSchedule = false;
        JobsDailyIncomeService incomeService;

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
            if (throwOnSyncSchedule) {
                throw new AssertionError("scheduler down");
            }
            task.run();
        }

        @Override
        public void scheduleAsync(Runnable task) {
            task.run();
        }

        @Override
        public boolean hasAccess(UUID playerId) {
            return access;
        }

        @Override
        public JobsDailyIncomeService incomeService() {
            return incomeService;
        }

        @Override
        public void warn(String message) {}
    }
}
