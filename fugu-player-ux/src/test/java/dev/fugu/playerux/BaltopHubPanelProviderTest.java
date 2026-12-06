package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.economy.CashTopService;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class BaltopHubPanelProviderTest {
    @Test
    void buildsTop15AndHighlightsViewer() {
        UUID viewer = UUID.fromString("11111111-1111-1111-1111-111111111111");
        List<CashTopService.Row> rows = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String id =
                    i == 2 ? viewer.toString() : String.format("00000000-0000-0000-0000-%012d", i);
            rows.add(new CashTopService.Row(id, 100_000L - (i * 1_000L)));
        }
        Map<String, String> names = Map.of(viewer.toString(), "FuguPlayer");

        HubPanelView view = BaltopHubPanelProvider.buildView(viewer, false, rows, 2, names::get);

        assertEquals("baltop", view.entryId());
        assertEquals(3, view.metrics().size());
        assertEquals("自分の順位", view.metrics().get(0).label());
        assertEquals("3位", view.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_OK, view.metrics().get(0).tone());
        assertEquals("自分の所持金", view.metrics().get(1).label());
        assertEquals("980.00 ふぐコイン", view.metrics().get(1).value());
        assertEquals("集計対象人数", view.metrics().get(2).label());
        assertEquals("20人", view.metrics().get(2).value());

        assertEquals(1, view.sections().size());
        assertEquals("所持金ランキング Top 15", view.sections().get(0).heading());
        List<HubPanelView.Row> sectionRows = view.sections().get(0).rows();
        assertEquals(15, sectionRows.size());
        assertTrue(sectionRows.get(2).label().startsWith("#3 FuguPlayer"));
        assertEquals(HubPanelView.TONE_OK, sectionRows.get(2).tone());
        assertEquals("あなた", sectionRows.get(2).subtext());
        assertEquals(HubPanelView.TONE_INFO, sectionRows.get(0).tone());
    }

    @Test
    void viewerOutsideTop15AndExcludedAndEmpty() {
        UUID viewer = UUID.fromString("22222222-2222-2222-2222-222222222222");
        List<CashTopService.Row> rows = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            String id = i == 15 ? viewer.toString() : "p" + i;
            rows.add(new CashTopService.Row(id, 50_000L - i * 100L));
        }

        HubPanelView outside = BaltopHubPanelProvider.buildView(viewer, false, rows, 2, id -> id);
        assertEquals("16位", outside.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_INFO, outside.metrics().get(0).tone());
        assertEquals(15, outside.sections().get(0).rows().size());
        assertTrue(
                outside.sections().get(0).rows().stream()
                        .allMatch(r -> HubPanelView.TONE_INFO.equals(r.tone())));

        HubPanelView excluded = BaltopHubPanelProvider.buildView(viewer, true, rows, 2, id -> id);
        assertEquals("対象外", excluded.metrics().get(0).value());
        assertEquals(HubPanelView.TONE_WARN, excluded.metrics().get(0).tone());
        assertEquals("—", excluded.metrics().get(1).value());

        HubPanelView empty =
                BaltopHubPanelProvider.buildView(viewer, false, List.of(), 2, id -> id);
        assertEquals("未記録", empty.metrics().get(0).value());
        assertEquals("0人", empty.metrics().get(2).value());
        assertEquals(1, empty.sections().get(0).rows().size());
        assertEquals(MoneyTopTexts.EMPTY, empty.sections().get(0).rows().get(0).subtext());

        HubPanelView denied = BaltopHubPanelProvider.permissionDeniedView();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.baltop.use", denied.sections().get(0).rows().get(0).value());
    }

    @Test
    void inspectCompletesWithoutHangingOnErrorsAndExceptions() throws Exception {
        UUID viewer = UUID.randomUUID();
        StubRuntime rt = new StubRuntime();
        BaltopHubPanelProvider provider =
                new BaltopHubPanelProvider(rt, new MoneyTopCache(), Set.of());
        assertEquals(Set.of("baltop"), provider.supportedEntryIds());

        // Permission denied
        rt.access = false;
        HubPanelView denied =
                provider.inspect(HubPanelRequest.inspect(viewer, "Taro", "baltop"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("権限なし", denied.statusBadge());

        // Synchronous Throwable inside scheduled task must not hang
        rt.access = true;
        rt.primaryThread = false;
        rt.throwErrorOnLoad = true;
        HubPanelView stopped =
                provider.inspect(HubPanelRequest.inspect(viewer, "Taro", "baltop"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("停止中", stopped.statusBadge());

        // Async failed future returns read-failed view
        rt.throwErrorOnLoad = false;
        rt.service =
                (currency, exclude) -> CompletableFuture.failedFuture(new RuntimeException("boom"));
        HubPanelView failed =
                provider.inspect(HubPanelRequest.inspect(viewer, "Taro", "baltop"))
                        .get(1, TimeUnit.SECONDS);
        assertEquals("読取失敗", failed.statusBadge());
        assertEquals(HubPanelView.TONE_DANGER, failed.statusTone());
    }

    private static final class StubRuntime implements BaltopHubPanelProvider.RuntimePort {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean access = true;
        boolean throwErrorOnLoad = false;
        CashTopService service;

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
        public boolean hasAccess(UUID playerId) {
            return access;
        }

        @Override
        public int currencyScale() {
            return 2;
        }

        @Override
        public long cacheTtlMs() {
            return 10_000L;
        }

        @Override
        public String currencyId() {
            return "fugu_coin";
        }

        @Override
        public CashTopService loadCashTopService() {
            if (throwErrorOnLoad) {
                throw new AssertionError("unexpected linkage error");
            }
            return service;
        }

        @Override
        public String resolvePlayerName(String playerId) {
            return playerId;
        }

        @Override
        public void warn(String message) {}
    }
}
