package dev.fugu.jobs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.api.hub.HubPanelView;
import java.time.Duration;
import java.util.List;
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
        assertEquals("2000 コイン (5%)", view.metrics().get(2).value());
        assertEquals("5時間12分 (02:00 JST)", view.metrics().get(3).value());

        List<HubPanelView.Row> tiers = view.sections().get(0).rows();
        assertEquals(4, tiers.size());
        assertEquals(HubPanelView.TONE_OK, tiers.get(0).tone());
        assertEquals("現在の適用段階", tiers.get(0).subtext());
        assertEquals(HubPanelView.TONE_INFO, tiers.get(1).tone());
    }

    @Test
    void higherBracketsHighlightActiveTierWithWarnAndShowTopStage() {
        HubPanelView mid =
                JobsTaxPanelBuilder.buildView(
                        SETTINGS,
                        new JobsDailyIncomeService.Snapshot(650_000L, 25_000L),
                        Duration.ofMinutes(45));
        assertEquals("10%", mid.metrics().get(1).value());
        assertEquals(HubPanelView.TONE_WARN, mid.metrics().get(1).tone());
        assertEquals("5500 コイン (20%)", mid.metrics().get(2).value());
        assertEquals(HubPanelView.TONE_WARN, mid.sections().get(0).rows().get(2).tone());
        assertEquals("現在の適用段階", mid.sections().get(0).rows().get(2).subtext());
        assertEquals(HubPanelView.TONE_INFO, mid.sections().get(0).rows().get(0).tone());

        HubPanelView top =
                JobsTaxPanelBuilder.buildView(
                        SETTINGS,
                        new JobsDailyIncomeService.Snapshot(1_500_000L, 140_000L),
                        Duration.ofMinutes(10));
        assertEquals("20%", top.metrics().get(1).value());
        assertEquals("最高段階", top.metrics().get(2).value());
        assertEquals(HubPanelView.TONE_WARN, top.sections().get(0).rows().get(3).tone());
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
}
