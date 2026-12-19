package dev.fugu.tv.hub;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class TvHubPanelProviderTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final ControlContext CTX = new ControlContext(new DeploymentId("test-deploy"), 1L);
    private static final long CONNECTION_EPOCH = 42L;
    private static final Pattern ACTION_ID_TOKEN = Pattern.compile("^[a-z0-9_]{1,32}$");

    private static TvPluginConfig config(boolean purchaseEnabled) {
        return TvPluginConfig.builder()
                .feature(TvPluginConfig.Feature.PURCHASE, purchaseEnabled)
                .playerMaxTvs(3)
                .build();
    }

    private static final class FakeEquipmentService implements TraderEquipmentService {
        EquipmentQuoteRequest lastQuoteRequest;
        EquipmentPurchaseRequest lastPurchaseRequest;
        final List<EquipmentPurchaseRequest> purchaseRequests = new ArrayList<>();
        EquipmentQuoteResult quoteResult;
        EquipmentPurchaseResult purchaseResult = EquipmentPurchaseResult.ok(
                "order-1", "core-op-1", "ent-1", "COMPLETED");
        /** When set, returned as-is (used to hold a purchase in flight). */
        CompletableFuture<EquipmentPurchaseResult> purchaseFuture;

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
            purchaseRequests.add(req);
            return purchaseFuture != null ? purchaseFuture : CompletableFuture.completedFuture(purchaseResult);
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
                () -> true,
                () -> Optional.of(CTX),
                () -> equipment,
                FakeAuthorizationService::new,
                () -> System.currentTimeMillis());
    }

    private static TvHubPanelProvider provider(TvTraderPurchaseBridge bridge,
            BooleanSupplier operationalGate, BooleanSupplier verifyCompiled,
            Function<UUID, CompletableFuture<Boolean>> blocksUnlockedAsync, int count) {
        TvPluginConfig cfg = config(true);
        return new TvHubPanelProvider(() -> cfg, verifyCompiled, operationalGate, bridge,
                blocksUnlockedAsync, id -> count);
    }

    private static TvHubPanelProvider provider(TvTraderPurchaseBridge bridge, boolean unlocked, int count) {
        return provider(bridge, () -> true, () -> false,
                id -> CompletableFuture.completedFuture(unlocked), count);
    }

    private static TvHubPanelProvider providerWithConfig(TvPluginConfig cfg, TvTraderPurchaseBridge bridge) {
        return new TvHubPanelProvider(() -> cfg, () -> false, () -> true, bridge,
                id -> CompletableFuture.completedFuture(true), id -> 1);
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

    /** Every non-empty action id must match the hub wire token form {@code [a-z0-9_]{1,32}}. */
    private static void assertValidActionIds(HubPanelView view) {
        for (HubPanelView.Section section : view.sections()) {
            for (HubPanelView.Row row : section.rows()) {
                if (!row.actionId().isEmpty()) {
                    assertTrue(ACTION_ID_TOKEN.matcher(row.actionId()).matches(),
                            "row actionId=" + row.actionId());
                }
            }
        }
        for (HubPanelView.Action action : view.actions()) {
            assertTrue(ACTION_ID_TOKEN.matcher(action.id()).matches(), "action id=" + action.id());
        }
    }

    @Test
    void inspectOpenShowsMetricsPricesAndQuoteActions() {
        var provider = provider(null, true, 2);
        assertEquals(Set.of("fugu_tv"), provider.supportedEntryIds());

        HubPanelView view = inspect(provider);
        assertWithinLimits(view);
        assertValidActionIds(view);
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
        assertEquals("quote_tv_small_1x1", rows.get(0).actionId());
        assertEquals("Fugu TV 3x2", rows.get(1).label());
        assertEquals("15,000 C", rows.get(1).value());
        assertEquals("3×2 スタンド・壁掛け", rows.get(1).subtext());
        assertEquals("quote_tv_wide_3x2", rows.get(1).actionId());
        assertEquals("Fugu TV 4x3", rows.get(2).label());
        assertEquals("30,000 C", rows.get(2).value());
        assertEquals("4×3 壁掛け", rows.get(2).subtext());
        assertEquals("quote_tv_theater_4x3", rows.get(2).actionId());
    }

    @Test
    void inspectLockedDisablesRowActionsAndExplains() {
        HubPanelView view = inspect(provider(null, false, 0));
        assertWithinLimits(view);
        assertValidActionIds(view);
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
        HubPanelView view = inspect(providerWithConfig(config(false), null));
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
    void currencyMismatchFailsClosedAsDisabledSale() {
        var wrongCurrency = TvPluginConfig.builder()
                .feature(TvPluginConfig.Feature.PURCHASE, true)
                .currencyId("other_coin")
                .playerMaxTvs(3)
                .build();
        HubPanelView byId = inspect(providerWithConfig(wrongCurrency, null));
        assertEquals("CLOSED", byId.statusBadge());
        assertEquals("一般販売は現在無効です", byId.notice());
        assertEquals("無効", byId.metrics().get(2).value());

        var wrongScale = TvPluginConfig.builder()
                .feature(TvPluginConfig.Feature.PURCHASE, true)
                .currencyScale(3)
                .playerMaxTvs(3)
                .build();
        HubPanelView byScale = inspect(providerWithConfig(wrongScale, null));
        assertEquals("CLOSED", byScale.statusBadge());
        assertEquals("一般販売は現在無効です", byScale.notice());
        assertEquals("無効", byScale.metrics().get(2).value());
    }

    @Test
    void bridgePurchaseDisabledDetailIsTranslatedToDisabledSale() {
        var equipment = new FakeEquipmentService();
        TvPluginConfig bridgeCfg = config(false);
        var disabledBridge = new TvTraderPurchaseBridge(
                () -> bridgeCfg,
                () -> false,
                () -> true,
                () -> Optional.of(CTX),
                () -> equipment,
                FakeAuthorizationService::new,
                () -> System.currentTimeMillis());
        var provider = provider(disabledBridge, true, 0);
        HubPanelView view = act(provider, "quote_tv_small_1x1");
        assertEquals("一般販売は現在無効です", view.notice());
        assertEquals(HubPanelView.TONE_WARN, view.noticeTone());
        assertNull(equipment.lastQuoteRequest);
    }

    @Test
    void operationalGateOffNullOrThrowingFailsClosed() {
        BooleanSupplier[] gates = {
            () -> false,
            null,
            () -> { throw new IllegalStateException("boom"); }
        };
        for (BooleanSupplier gate : gates) {
            HubPanelView view = inspect(provider(null, gate, () -> false,
                    id -> CompletableFuture.completedFuture(true), 0));
            assertEquals("CLOSED", view.statusBadge());
            assertEquals("一般販売は現在無効です", view.notice());
            assertEquals("無効", view.metrics().get(2).value());
            for (HubPanelView.Row row : view.sections().get(0).rows()) {
                assertEquals("", row.actionId(), row.label());
            }
        }
    }

    @Test
    void verifySupplierNullThrowingOrTrueFailsClosed() {
        BooleanSupplier[] verifies = {
            null,
            () -> true,
            () -> { throw new IllegalStateException("boom"); }
        };
        for (BooleanSupplier verify : verifies) {
            HubPanelView view = inspect(provider(null, () -> true, verify,
                    id -> CompletableFuture.completedFuture(true), 0));
            assertEquals("CLOSED", view.statusBadge());
            assertEquals("一般販売は現在無効です", view.notice());
            assertEquals("無効", view.metrics().get(2).value());
        }
    }

    @Test
    void unlockedAsyncAnomaliesAreTreatedAsLocked() {
        List<Function<UUID, CompletableFuture<Boolean>>> suppliers = List.of(
                id -> null,
                id -> { throw new IllegalStateException("boom"); },
                id -> CompletableFuture.completedFuture(null),
                id -> CompletableFuture.failedFuture(new IllegalStateException("boom")));
        for (Function<UUID, CompletableFuture<Boolean>> supplier : suppliers) {
            HubPanelView view = inspect(provider(null, () -> true, () -> false, supplier, 0));
            assertEquals("CLOSED", view.statusBadge());
            assertEquals("未解放", view.metrics().get(1).value());
            assertEquals("建築士トビを解放すると購入できます", view.notice());
        }
        HubPanelView nullSupplier = inspect(provider(null, () -> true, () -> false, null, 0));
        assertEquals("未解放", nullSupplier.metrics().get(1).value());
    }

    @Test
    void nullCollaboratorsFailClosed() {
        var provider = new TvHubPanelProvider(null, null, null, null, null, null);
        HubPanelView view = inspect(provider);
        assertWithinLimits(view);
        assertEquals("CLOSED", view.statusBadge());
        assertEquals("0/3", view.metrics().get(0).value());
        assertEquals("未解放", view.metrics().get(1).value());
        assertEquals("無効", view.metrics().get(2).value());
        assertEquals("一般販売は現在無効です", view.notice());

        HubPanelView acted = act(provider, "quote_tv_small_1x1");
        assertEquals("購入できません", acted.notice());
        assertEquals(HubPanelView.TONE_WARN, acted.noticeTone());
    }

    @Test
    void quoteThenConfirmCompletesPurchaseWithHeldQuote() {
        var equipment = new FakeEquipmentService();
        var provider = provider(bridge(equipment), true, 0);

        HubPanelView quoted = act(provider, "quote_tv_small_1x1");
        assertWithinLimits(quoted);
        assertValidActionIds(quoted);
        assertEquals("見積を取得しました（60 秒以内に確定してください）", quoted.notice());
        assertEquals(HubPanelView.TONE_OK, quoted.noticeTone());
        assertFalse(quoted.refreshDashboard());
        assertEquals(2, quoted.actions().size());
        assertEquals("confirm_tv_small_1x1", quoted.actions().get(0).id());
        assertEquals("購入を確定", quoted.actions().get(0).label());
        assertEquals(HubPanelView.STYLE_PRIMARY, quoted.actions().get(0).style());
        assertEquals("tv_cancel", quoted.actions().get(1).id());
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

        HubPanelView confirmed = act(provider, "confirm_tv_small_1x1");
        assertWithinLimits(confirmed);
        assertValidActionIds(confirmed);
        assertEquals("購入が完了しました。郵便受けから受け取ってください", confirmed.notice());
        assertEquals(HubPanelView.TONE_OK, confirmed.noticeTone());
        assertTrue(confirmed.refreshDashboard());
        assertTrue(confirmed.actions().isEmpty());

        assertNotNull(equipment.lastPurchaseRequest);
        assertEquals(PLAYER, equipment.lastPurchaseRequest.playerId());
        assertEquals("quote-real-1", equipment.lastPurchaseRequest.quoteId());
        // stableOrderId is a fresh random UUID per pending quote (with "tv:" bridge prefix).
        String orderOpId = equipment.lastPurchaseRequest.orderOpId();
        assertTrue(orderOpId.startsWith("tv:hub-"), orderOpId);
        assertDoesNotThrow(() -> UUID.fromString(orderOpId.substring("tv:hub-".length())));
        assertEquals("", equipment.lastPurchaseRequest.optionArg());
        assertEquals("tv-menu", equipment.lastPurchaseRequest.surfaceId());
        assertEquals(500_000L, equipment.lastPurchaseRequest.expectedPriceMinor());
        assertEquals(CONNECTION_EPOCH, equipment.lastPurchaseRequest.connectionEpoch());
    }

    @Test
    void stableOrderIdIsUniquePerQuote() {
        var equipment = new FakeEquipmentService();
        var provider = provider(bridge(equipment), true, 0);
        act(provider, "quote_tv_small_1x1");
        act(provider, "confirm_tv_small_1x1");
        String first = equipment.lastPurchaseRequest.orderOpId();
        act(provider, "quote_tv_small_1x1");
        act(provider, "confirm_tv_small_1x1");
        String second = equipment.lastPurchaseRequest.orderOpId();
        assertFalse(first.equals(second), first + " vs " + second);
    }

    @Test
    void quoteWhileLockedOrDisabledNeverReachesBridge() {
        var equipment = new FakeEquipmentService();
        var locked = provider(bridge(equipment), false, 0);
        HubPanelView lockedView = act(locked, "quote_tv_small_1x1");
        assertEquals("購入できません", lockedView.notice());
        assertNull(equipment.lastQuoteRequest);

        var disabled = providerWithConfig(config(false), bridge(equipment));
        HubPanelView disabledView = act(disabled, "quote_tv_small_1x1");
        assertEquals("購入できません", disabledView.notice());
        assertNull(equipment.lastQuoteRequest);
    }

    @Test
    void unknownQuoteTokenIsRejectedWithoutBridgeCall() {
        var equipment = new FakeEquipmentService();
        var provider = provider(bridge(equipment), true, 0);
        HubPanelView view = act(provider, "quote_bogus_token");
        assertEquals("購入できません", view.notice());
        assertNull(equipment.lastQuoteRequest);
    }

    @Test
    void quoteRejectionIsTranslatedToJapaneseNotice() {
        var equipment = new FakeEquipmentService();
        equipment.quoteResult = TraderEquipmentService.EquipmentQuoteResult.rejected(
                EquipmentRejectReason.TRADER_LOCKED, 500_000L, 7L, 1L, 1L);
        var provider = provider(bridge(equipment), true, 0);
        HubPanelView view = act(provider, "quote_tv_small_1x1");
        assertWithinLimits(view);
        assertEquals("建築士トビが未解放です", view.notice());
        assertEquals(HubPanelView.TONE_WARN, view.noticeTone());
        assertTrue(view.actions().isEmpty());
    }

    @Test
    void confirmRejectionKeepsPendingForRetryWithSameOrderId() {
        var equipment = new FakeEquipmentService();
        equipment.purchaseResult = TraderEquipmentService.EquipmentPurchaseResult.rejected(
                EquipmentRejectReason.INSUFFICIENT_FUNDS, "REJECTED");
        var provider = provider(bridge(equipment), true, 0);
        assertEquals("見積を取得しました（60 秒以内に確定してください）",
                act(provider, "quote_tv_wide_3x2").notice());

        HubPanelView rejected = act(provider, "confirm_tv_wide_3x2");
        assertEquals("残高が不足しています", rejected.notice());
        assertEquals(HubPanelView.TONE_WARN, rejected.noticeTone());
        assertFalse(rejected.refreshDashboard());
        assertEquals(1_500_000L, equipment.lastPurchaseRequest.expectedPriceMinor());

        // Retry is possible and resends the same stable order id.
        equipment.purchaseResult = TraderEquipmentService.EquipmentPurchaseResult.ok(
                "order-1", "core-op-1", "ent-1", "COMPLETED");
        HubPanelView retried = act(provider, "confirm_tv_wide_3x2");
        assertEquals("購入が完了しました。郵便受けから受け取ってください", retried.notice());
        assertEquals(2, equipment.purchaseRequests.size());
        assertEquals(equipment.purchaseRequests.get(0).orderOpId(),
                equipment.purchaseRequests.get(1).orderOpId());
    }

    @Test
    void doubleConfirmWhileInFlightDoesNotResubmit() {
        var equipment = new FakeEquipmentService();
        var provider = provider(bridge(equipment), true, 0);
        act(provider, "quote_tv_small_1x1");

        equipment.purchaseFuture = new CompletableFuture<>();
        var first = provider.act(HubPanelRequest.action(PLAYER, "Tester", "fugu_tv", "confirm_tv_small_1x1"));

        HubPanelView second = act(provider, "confirm_tv_small_1x1");
        assertWithinLimits(second);
        assertValidActionIds(second);
        assertEquals("処理中です。しばらくお待ちください", second.notice());
        assertEquals(1, equipment.purchaseRequests.size());

        equipment.purchaseFuture.complete(TraderEquipmentService.EquipmentPurchaseResult.ok(
                "order-1", "core-op-1", "ent-1", "COMPLETED"));
        HubPanelView firstView = first.join();
        assertEquals("購入が完了しました。郵便受けから受け取ってください", firstView.notice());
        assertEquals(1, equipment.purchaseRequests.size());
    }

    @Test
    void cancelClearsPendingQuote() {
        var equipment = new FakeEquipmentService();
        var provider = provider(bridge(equipment), true, 0);
        act(provider, "quote_tv_theater_4x3");

        HubPanelView cancelled = act(provider, "tv_cancel");
        assertWithinLimits(cancelled);
        assertEquals("キャンセルしました", cancelled.notice());
        assertEquals(HubPanelView.TONE_INFO, cancelled.noticeTone());
        assertTrue(cancelled.actions().isEmpty());

        HubPanelView confirmAfterCancel = act(provider, "confirm_tv_theater_4x3");
        assertEquals("見積が見つかりません。もう一度見積を取得してください", confirmAfterCancel.notice());
        assertNull(equipment.lastPurchaseRequest);
    }

    @Test
    void confirmWithoutPendingQuoteIsRejected() {
        var equipment = new FakeEquipmentService();
        var provider = provider(bridge(equipment), true, 0);
        HubPanelView view = act(provider, "confirm_tv_small_1x1");
        assertEquals("見積が見つかりません。もう一度見積を取得してください", view.notice());
        assertEquals(HubPanelView.TONE_WARN, view.noticeTone());
        assertNull(equipment.lastPurchaseRequest);
    }

    @Test
    void clearPlayerDropsPendingAndIsNullSafe() {
        var equipment = new FakeEquipmentService();
        var provider = provider(bridge(equipment), true, 0);
        act(provider, "quote_tv_small_1x1");

        assertDoesNotThrow(() -> provider.clearPlayer(null));
        provider.clearPlayer(PLAYER);

        HubPanelView view = act(provider, "confirm_tv_small_1x1");
        assertEquals("見積が見つかりません。もう一度見積を取得してください", view.notice());
        assertNull(equipment.lastPurchaseRequest);

        // The quote sequence survives clearPlayer, so a fresh quote after
        // "relogin" works end to end with a new stable order id.
        act(provider, "quote_tv_small_1x1");
        HubPanelView confirmed = act(provider, "confirm_tv_small_1x1");
        assertEquals("購入が完了しました。郵便受けから受け取ってください", confirmed.notice());
        assertNotNull(equipment.lastPurchaseRequest);
    }

    @Test
    void unknownActionFallsBackToInspectView() {
        var provider = provider(null, true, 1);
        HubPanelView view = act(provider, "unknown_action");
        assertWithinLimits(view);
        assertValidActionIds(view);
        assertEquals("OPEN", view.statusBadge());
        assertEquals("", view.notice());
        assertEquals("1/3", view.metrics().get(0).value());
        assertEquals("quote_tv_small_1x1", view.sections().get(0).rows().get(0).actionId());
    }

    @Test
    void actWithNullRequestReturnsInspectEquivalent() {
        var provider = provider(null, true, 0);
        HubPanelView view = provider.act(null).join();
        assertEquals("CLOSED", view.statusBadge());
        assertEquals("0/3", view.metrics().get(0).value());
    }
}
