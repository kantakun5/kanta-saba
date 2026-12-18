package dev.fugu.tv.hub;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.trader.EquipmentRejectReason;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.core.furniture.TvFurnitureSpec;
import dev.fugu.tv.purchase.TvEquipmentProvider;
import dev.fugu.tv.purchase.TvTraderPurchaseBridge;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class TvHubPanelProviderTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final ControlContext CTX = new ControlContext(new DeploymentId("test-deploy"), 1L);
    private static final long CONNECTION_EPOCH = 42L;

    private static TvPluginConfig config(boolean purchaseEnabled) {
        return TvPluginConfig.builder()
                .feature(TvPluginConfig.Feature.PURCHASE, purchaseEnabled)
                .playerMaxTvs(3)
                .build();
    }

    private static final class FakeEquipmentService implements TraderEquipmentService {
        EquipmentQuoteRequest lastQuoteRequest;
        EquipmentPurchaseRequest lastPurchaseRequest;
        EquipmentQuoteResult quoteResult;
        EquipmentPurchaseResult purchaseResult = EquipmentPurchaseResult.ok(
                "order-1", "core-op-1", "ent-1", "COMPLETED");

        @Override
        public CompletableFuture<EquipmentQuoteResult> createEquipmentQuoteAsync(EquipmentQuoteRequest req) {
            lastQuoteRequest = req;
            if (quoteResult != null) {
                return CompletableFuture.completedFuture(quoteResult);
            }
            long priceMinor = TvEquipmentProvider.specForStableKey(req.stableKey())
                    .map(spec -> spec.priceMinorForScale(TvFurnitureSpec.DEFAULT_CURRENCY_SCALE))
                    .orElse(0L);
            return CompletableFuture.completedFuture(EquipmentQuoteResult.ok(
                    "quote-real-1", priceMinor, 7L, 1L, req.viewEpoch(), "2099-01-01T00:00:00Z"));
        }

        @Override
        public CompletableFuture<EquipmentPurchaseResult> commitEquipmentPurchaseAsync(
                EquipmentPurchaseRequest req) {
            lastPurchaseRequest = req;
            return CompletableFuture.completedFuture(purchaseResult);
        }
    }

    private static final class FakeAuthorizationService implements OperationAuthorizationService {
        @Override
        public OptionalLong currentConnectionEpoch(UUID playerId) {
            return OptionalLong.of(CONNECTION_EPOCH);
        }
    }

    private static TvTraderPurchaseBridge bridge(FakeEquipmentService equipment) {
        TvPluginConfig cfg = config(true);
        return new TvTraderPurchaseBridge(
                () -> cfg,
                () -> false,
                () -> Optional.of(CTX),
                () -> equipment,
                FakeAuthorizationService::new,
                () -> System.currentTimeMillis());
    }

    private static TvHubPanelProvider provider(TvTraderPurchaseBridge bridge, boolean unlocked, int count) {
        TvPluginConfig cfg = config(true);
        return new TvHubPanelProvider(() -> cfg, () -> false, bridge, id -> unlocked, id -> count);
    }

    private static HubPanelView inspect(TvHubPanelProvider provider) {
        return provider.inspect(HubPanelRequest.inspect(PLAYER, "Tester", "fugu_tv")).join();
    }

    private static HubPanelView act(TvHubPanelProvider provider, String actionId) {
        return provider.act(HubPanelRequest.action(PLAYER, "Tester", "fugu_tv", actionId)).join();
    }

    private static void assertWithinLimits(HubPanelView view) {
        assertTrue(view.metrics().size() <= HubPanelView.MAX_METRICS, "metrics=" + view.metrics().size());
        assertTrue(view.sections().size() <= HubPanelView.MAX_SECTIONS, "sections=" + view.sections().size());
        assertTrue(view.actions().size() <= HubPanelView.MAX_ACTIONS, "actions=" + view.actions().size());
        for (HubPanelView.Section section : view.sections()) {
            assertTrue(section.rows().size() <= HubPanelView.MAX_ROWS_PER_SECTION,
                    "rows=" + section.rows().size());
        }
    }

    @Test
    void inspectOpenShowsMetricsPricesAndQuoteActions() {
        var provider = provider(null, true, 2);
        assertEquals(Set.of("fugu_tv"), provider.supportedEntryIds());

        HubPanelView view = inspect(provider);
        assertWithinLimits(view);
        assertEquals("fugu_tv", view.entryId());
        assertEquals("Fugu TV", view.title());
        assertEquals("3 サイズのテレビ家具", view.subtitle());
        assertEquals("OPEN", view.statusBadge());
        assertEquals(HubPanelView.TONE_OK, view.statusTone());
        assertEquals("", view.notice());
        assertTrue(view.actions().isEmpty());
        assertFalse(view.refreshDashboard());

        assertEquals(3, view.metrics().size());
        assertEquals("設置台数", view.metrics().get(0).label());
        assertEquals("2/3", view.metrics().get(0).value());
        assertEquals("トビ解放", view.metrics().get(1).label());
        assertEquals("解放済み", view.metrics().get(1).value());
        assertEquals(HubPanelView.TONE_OK, view.metrics().get(1).tone());
        assertEquals("一般販売", view.metrics().get(2).label());
        assertEquals("有効", view.metrics().get(2).value());
        assertEquals(HubPanelView.TONE_OK, view.metrics().get(2).tone());

        assertEquals(1, view.sections().size());
        assertEquals("テレビ家具", view.sections().get(0).heading());
        var rows = view.sections().get(0).rows();
        assertEquals(3, rows.size());
        assertEquals("Fugu TV 1x1", rows.get(0).label());
        assertEquals("5,000 C", rows.get(0).value());
        assertEquals("1×1 卓上", rows.get(0).subtext());
        assertEquals(HubPanelView.TONE_INFO, rows.get(0).tone());
        assertEquals("tv:quote:tv_small_1x1", rows.get(0).actionId());
        assertEquals("Fugu TV 3x2", rows.get(1).label());
        assertEquals("15,000 C", rows.get(1).value());
        assertEquals("3×2 スタンド・壁掛け", rows.get(1).subtext());
        assertEquals("tv:quote:tv_wide_3x2", rows.get(1).actionId());
        assertEquals("Fugu TV 4x3", rows.get(2).label());
        assertEquals("30,000 C", rows.get(2).value());
        assertEquals("4×3 壁掛け", rows.get(2).subtext());
        assertEquals("tv:quote:tv_theater_4x3", rows.get(2).actionId());
    }

    @Test
    void inspectLockedDisablesRowActionsAndExplains() {
        HubPanelView view = inspect(provider(null, false, 0));
        assertWithinLimits(view);
        assertEquals("CLOSED", view.statusBadge());
        assertEquals(HubPanelView.TONE_WARN, view.statusTone());
        assertEquals("建築士トビを解放すると購入できます", view.notice());
        assertEquals(HubPanelView.TONE_WARN, view.noticeTone());
        assertEquals("未解放", view.metrics().get(1).value());
        for (HubPanelView.Row row : view.sections().get(0).rows()) {
            assertEquals("", row.actionId(), row.label());
        }
    }

    @Test
    void inspectDisabledSaleDisablesRowActionsAndExplains() {
        TvPluginConfig cfg = config(false);
        var provider = new TvHubPanelProvider(() -> cfg, () -> false, null, id -> true, id -> 1);
        HubPanelView view = inspect(provider);
        assertWithinLimits(view);
        assertEquals("CLOSED", view.statusBadge());
        assertEquals("一般販売は現在無効です", view.notice());
        assertEquals("無効", view.metrics().get(2).value());
        assertEquals(HubPanelView.TONE_WARN, view.metrics().get(2).tone());
        for (HubPanelView.Row row : view.sections().get(0).rows()) {
            assertEquals("", row.actionId(), row.label());
        }
    }

    @Test
    void nullCollaboratorsFailClosed() {
        var provider = new TvHubPanelProvider(null, null, null, null, null);
        HubPanelView view = inspect(provider);
        assertWithinLimits(view);
        assertEquals("CLOSED", view.statusBadge());
        assertEquals("0/3", view.metrics().get(0).value());
        assertEquals("未解放", view.metrics().get(1).value());
        assertEquals("無効", view.metrics().get(2).value());
        assertEquals("一般販売は現在無効です", view.notice());

        HubPanelView acted = act(provider, "tv:quote:tv_small_1x1");
        assertEquals("購入できません", acted.notice());
        assertEquals(HubPanelView.TONE_WARN, acted.noticeTone());
    }

    @Test
    void quoteThenConfirmCompletesPurchaseWithHeldQuote() {
        var equipment = new FakeEquipmentService();
        var provider = provider(bridge(equipment), true, 0);

        HubPanelView quoted = act(provider, "tv:quote:tv_small_1x1");
        assertWithinLimits(quoted);
        assertEquals("見積を取得しました（60 秒以内に確定してください）", quoted.notice());
        assertEquals(HubPanelView.TONE_OK, quoted.noticeTone());
        assertFalse(quoted.refreshDashboard());
        assertEquals(2, quoted.actions().size());
        assertEquals("tv:confirm:tv_small_1x1", quoted.actions().get(0).id());
        assertEquals("購入を確定", quoted.actions().get(0).label());
        assertEquals(HubPanelView.STYLE_PRIMARY, quoted.actions().get(0).style());
        assertEquals("tv:cancel", quoted.actions().get(1).id());
        assertEquals("キャンセル", quoted.actions().get(1).label());
        assertEquals(HubPanelView.STYLE_SECONDARY, quoted.actions().get(1).style());
        for (HubPanelView.Row row : quoted.sections().get(0).rows()) {
            assertEquals("", row.actionId(), row.label());
        }

        assertNotNull(equipment.lastQuoteRequest);
        assertEquals(PLAYER, equipment.lastQuoteRequest.playerId());
        assertEquals("fugu-tv", equipment.lastQuoteRequest.providerId());
        assertEquals("EQ:fugu-tv:tv_small_1x1", equipment.lastQuoteRequest.stableKey());
        assertEquals("", equipment.lastQuoteRequest.optionArg());
        assertEquals("tv-menu", equipment.lastQuoteRequest.surfaceId());
        assertEquals(CONNECTION_EPOCH, equipment.lastQuoteRequest.connectionEpoch());

        HubPanelView confirmed = act(provider, "tv:confirm:tv_small_1x1");
        assertWithinLimits(confirmed);
        assertEquals("購入が完了しました。郵便受けから受け取ってください", confirmed.notice());
        assertEquals(HubPanelView.TONE_OK, confirmed.noticeTone());
        assertTrue(confirmed.refreshDashboard());
        assertTrue(confirmed.actions().isEmpty());

        assertNotNull(equipment.lastPurchaseRequest);
        assertEquals(PLAYER, equipment.lastPurchaseRequest.playerId());
        assertEquals("quote-real-1", equipment.lastPurchaseRequest.quoteId());
        assertEquals("tv:hub-tv_small_1x1-1", equipment.lastPurchaseRequest.orderOpId());
        assertEquals("", equipment.lastPurchaseRequest.optionArg());
        assertEquals("tv-menu", equipment.lastPurchaseRequest.surfaceId());
        assertEquals(500_000L, equipment.lastPurchaseRequest.expectedPriceMinor());
        assertEquals(CONNECTION_EPOCH, equipment.lastPurchaseRequest.connectionEpoch());
    }

    @Test
    void quoteWhileLockedOrDisabledNeverReachesBridge() {
        var equipment = new FakeEquipmentService();
        var locked = provider(bridge(equipment), false, 0);
        HubPanelView lockedView = act(locked, "tv:quote:tv_small_1x1");
        assertEquals("購入できません", lockedView.notice());
        assertNull(equipment.lastQuoteRequest);

        TvPluginConfig cfg = config(false);
        var disabled = new TvHubPanelProvider(() -> cfg, () -> false, bridge(equipment), id -> true, id -> 0);
        HubPanelView disabledView = act(disabled, "tv:quote:tv_small_1x1");
        assertEquals("購入できません", disabledView.notice());
        assertNull(equipment.lastQuoteRequest);
    }

    @Test
    void unknownQuoteTokenIsRejectedWithoutBridgeCall() {
        var equipment = new FakeEquipmentService();
        var provider = provider(bridge(equipment), true, 0);
        HubPanelView view = act(provider, "tv:quote:bogus_token");
        assertEquals("購入できません", view.notice());
        assertNull(equipment.lastQuoteRequest);
    }

    @Test
    void quoteRejectionIsTranslatedToJapaneseNotice() {
        var equipment = new FakeEquipmentService();
        equipment.quoteResult = TraderEquipmentService.EquipmentQuoteResult.rejected(
                EquipmentRejectReason.TRADER_LOCKED, 500_000L, 7L, 1L, 1L);
        var provider = provider(bridge(equipment), true, 0);
        HubPanelView view = act(provider, "tv:quote:tv_small_1x1");
        assertWithinLimits(view);
        assertEquals("建築士トビが未解放です", view.notice());
        assertEquals(HubPanelView.TONE_WARN, view.noticeTone());
        assertTrue(view.actions().isEmpty());
    }

    @Test
    void confirmRejectionIsTranslatedAndClearsPending() {
        var equipment = new FakeEquipmentService();
        equipment.purchaseResult = TraderEquipmentService.EquipmentPurchaseResult.rejected(
                EquipmentRejectReason.INSUFFICIENT_FUNDS, "REJECTED");
        var provider = provider(bridge(equipment), true, 0);
        assertEquals("見積を取得しました（60 秒以内に確定してください）",
                act(provider, "tv:quote:tv_wide_3x2").notice());

        HubPanelView rejected = act(provider, "tv:confirm:tv_wide_3x2");
        assertEquals("残高が不足しています", rejected.notice());
        assertEquals(HubPanelView.TONE_WARN, rejected.noticeTone());
        assertFalse(rejected.refreshDashboard());
        assertEquals(1_500_000L, equipment.lastPurchaseRequest.expectedPriceMinor());

        HubPanelView again = act(provider, "tv:confirm:tv_wide_3x2");
        assertEquals("見積が見つかりません。もう一度見積を取得してください", again.notice());
    }

    @Test
    void cancelClearsPendingQuote() {
        var equipment = new FakeEquipmentService();
        var provider = provider(bridge(equipment), true, 0);
        act(provider, "tv:quote:tv_theater_4x3");

        HubPanelView cancelled = act(provider, "tv:cancel");
        assertWithinLimits(cancelled);
        assertEquals("キャンセルしました", cancelled.notice());
        assertEquals(HubPanelView.TONE_INFO, cancelled.noticeTone());
        assertTrue(cancelled.actions().isEmpty());

        HubPanelView confirmAfterCancel = act(provider, "tv:confirm:tv_theater_4x3");
        assertEquals("見積が見つかりません。もう一度見積を取得してください", confirmAfterCancel.notice());
        assertNull(equipment.lastPurchaseRequest);
    }

    @Test
    void confirmWithoutPendingQuoteIsRejected() {
        var equipment = new FakeEquipmentService();
        var provider = provider(bridge(equipment), true, 0);
        HubPanelView view = act(provider, "tv:confirm:tv_small_1x1");
        assertEquals("見積が見つかりません。もう一度見積を取得してください", view.notice());
        assertEquals(HubPanelView.TONE_WARN, view.noticeTone());
        assertNull(equipment.lastPurchaseRequest);
    }

    @Test
    void unknownActionFallsBackToInspectView() {
        var provider = provider(null, true, 1);
        HubPanelView view = act(provider, "something:else");
        assertWithinLimits(view);
        assertEquals("OPEN", view.statusBadge());
        assertEquals("", view.notice());
        assertEquals("1/3", view.metrics().get(0).value());
        assertEquals("tv:quote:tv_small_1x1", view.sections().get(0).rows().get(0).actionId());
    }

    @Test
    void actWithNullRequestReturnsInspectEquivalent() {
        var provider = provider(null, true, 0);
        HubPanelView view = provider.act(null).join();
        assertEquals("CLOSED", view.statusBadge());
        assertEquals("0/3", view.metrics().get(0).value());
    }
}
