package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.tab.TabFieldKind;
import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.api.trade.TradeSessionView;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/** B-215 TabCompanionChannelHandler unit tests: framing, limits, rate-limit, detail/trade/pay. */
class TabCompanionChannelHandlerTest {
    private static final UUID VIEWER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-0000000000bb");

    private static final class StubBridge implements TabCompanionChannelHandler.Bridge {
        long now = 10_000L;
        boolean tabPerm = true;
        boolean tradePerm = true;
        boolean payPerm = true;
        boolean tradeEnabled = true;
        boolean targetOnline = true;
        boolean dispatchResult = true;
        TradeSessionView.Status beforeStatus = TradeSessionView.Status.AVAILABLE;
        TradeSessionView.Status afterStatus = TradeSessionView.Status.RESUME;
        boolean dispatched;
        String lastTradeCommandTarget;
        UUID lastPayTarget;
        String lastPayAmount;
        boolean payAvailable = true;
        final List<String> sent = new ArrayList<>();

        @Override
        public void sendBytes(UUID playerId, byte[] payload) {
            sent.add(new String(payload, StandardCharsets.UTF_8));
        }

        @Override
        public boolean hasTabPermission(UUID playerId) {
            return tabPerm;
        }

        @Override
        public boolean hasTradePermission(UUID playerId) {
            return tradePerm;
        }

        @Override
        public boolean hasPayPermission(UUID playerId) {
            return payPerm;
        }

        @Override
        public Optional<UUID> onlineIdByExactName(String name) {
            return "TargetName".equals(name) && targetOnline ? Optional.of(TARGET) : Optional.empty();
        }

        @Override
        public Optional<String> onlineNameById(UUID playerId) {
            return TARGET.equals(playerId) && targetOnline
                    ? Optional.of("TargetName")
                    : Optional.empty();
        }

        @Override
        public boolean isFuguTradeEnabled() {
            return tradeEnabled;
        }

        @Override
        public TradeSessionView tradeSessionView() {
            return (viewerId, targetId) -> dispatched ? afterStatus : beforeStatus;
        }

        @Override
        public boolean dispatchTradeCommand(UUID viewerId, String targetCurrentName) {
            dispatched = dispatchResult;
            lastTradeCommandTarget = targetCurrentName;
            return dispatchResult;
        }

        @Override
        public CompletableFuture<TabCompanionChannelHandler.PayOutcome> startPay(
                UUID senderId, UUID targetId, String amountRaw) {
            if (!payAvailable) {
                return null;
            }
            lastPayTarget = targetId;
            lastPayAmount = amountRaw;
            return CompletableFuture.completedFuture(
                    new TabCompanionChannelHandler.PayOutcome("CREATED", "3秒後に確認画面が開きます"));
        }

        @Override
        public void runOnMain(Runnable task) {
            task.run();
        }

        @Override
        public long nowMillis() {
            return now;
        }
    }

    private static TabCompanionChannelHandler handler(StubBridge bridge) {
        long now = System.currentTimeMillis();
        TabSnapshot snapshot =
                new TabSnapshot(
                        Map.of(
                                VIEWER,
                                new TabSnapshot.Row(
                                        VIEWER,
                                        "ViewerName",
                                        false,
                                        TabFieldValue.visibleText(
                                                TabFieldKind.COORDINATES, "world 0 64 0", now),
                                        "world"),
                                TARGET,
                                new TabSnapshot.Row(
                                        TARGET,
                                        "TargetName",
                                        false,
                                        TabFieldValue.visibleText(
                                                TabFieldKind.COORDINATES, "world 10 64 20", now),
                                        "world")),
                        now,
                        1L);
        TabProviderRegistry registry =
                new TabProviderRegistry(
                        () ->
                                List.of(
                                        new TabCoordinatesSource(() -> snapshot, 5_000L),
                                        new TabCoopSource(() -> snapshot, 5_000L)));
        registry.refresh();
        TabAggregationService aggregation =
                new TabAggregationService(registry, () -> snapshot, null, 2);
        return new TabCompanionChannelHandler(
                aggregation, null, bridge, Logger.getLogger("TabCompanionChannelHandlerTest"));
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void oversizedMalformedAndInvalidNonceMessagesFailClosed() {
        StubBridge bridge = new StubBridge();
        TabCompanionChannelHandler h = handler(bridge);

        h.handleMessage(VIEWER, new byte[TabCompanionChannelHandler.MAX_C2S_BYTES + 1]);
        h.handleMessage(VIEWER, new byte[0]);
        h.handleMessage(VIEWER, new byte[] {(byte) 0xFF, (byte) 0xFE});
        h.handleMessage(VIEWER, utf8("FGT1|detail|bad nonce|" + TARGET));
        h.handleMessage(VIEWER, utf8("FGT1|detail|n1|\n" + TARGET));
        h.handleMessage(VIEWER, utf8("BAD|detail|n1|" + TARGET));

        assertTrue(bridge.sent.isEmpty(), "invalid C2S frames must produce zero S2C replies");
    }

    @Test
    void detailReturnsMaskedSummaryIncludingCoopAndRespectsRateLimit() {
        StubBridge bridge = new StubBridge();
        TabCompanionChannelHandler h = handler(bridge);

        h.handleMessage(VIEWER, utf8("FGT1|detail|n1|" + TARGET));
        assertEquals(1, bridge.sent.size());
        String resp = bridge.sent.get(0);
        assertTrue(resp.startsWith("FGT1|detail|n1|" + TARGET + "|"));
        assertTrue(resp.contains("\"k\":\"COOP\",\"s\":\"VISIBLE\",\"t\":\"SAME_WORLD\""));
        assertTrue(resp.contains("\"k\":\"COORDINATES\",\"s\":\"VISIBLE\",\"t\":\"world 10 64 20\""));

        // Second request within 250ms is rate-limited
        bridge.now += 100L;
        h.handleMessage(VIEWER, utf8("FGT1|detail|n2|" + TARGET));
        assertEquals(2, bridge.sent.size());
        assertTrue(bridge.sent.get(1).startsWith("FGT1|error|n2|RATE_LIMITED|"));

        // After 250ms it succeeds again
        bridge.now += 200L;
        h.handleMessage(VIEWER, utf8("FGT1|detail|n3|TargetName"));
        assertEquals(3, bridge.sent.size());
        assertTrue(bridge.sent.get(2).startsWith("FGT1|detail|n3|" + TARGET + "|"));
    }

    @Test
    void detailRequiresTabPermission() {
        StubBridge bridge = new StubBridge();
        bridge.tabPerm = false;
        TabCompanionChannelHandler h = handler(bridge);

        h.handleMessage(VIEWER, utf8("FGT1|detail|n1|" + TARGET));
        assertEquals(1, bridge.sent.size());
        assertTrue(bridge.sent.get(0).startsWith("FGT1|error|n1|NO_PERMISSION|"));
    }

    @Test
    void tradeReverifiesAndDispatchesTradeCommand() {
        StubBridge bridge = new StubBridge();
        TabCompanionChannelHandler h = handler(bridge);

        h.handleMessage(VIEWER, utf8("FGT1|trade|t1|" + TARGET));
        assertEquals("TargetName", bridge.lastTradeCommandTarget);
        assertEquals(1, bridge.sent.size());
        assertTrue(bridge.sent.get(0).startsWith("FGT1|trade|t1|OK|"));

        // Self trade rejected
        bridge.now += 1_500L;
        h.handleMessage(VIEWER, utf8("FGT1|trade|t2|" + VIEWER));
        assertTrue(bridge.sent.get(1).startsWith("FGT1|trade|t2|SELF|"));

        // Missing trade permission rejected
        bridge.now += 1_500L;
        bridge.tradePerm = false;
        h.handleMessage(VIEWER, utf8("FGT1|trade|t3|" + TARGET));
        assertTrue(bridge.sent.get(2).startsWith("FGT1|trade|t3|NO_PERMISSION|"));
    }

    @Test
    void payDelegatesToPayRuntimeAndRepliesWithPayEnvelope() {
        StubBridge bridge = new StubBridge();
        TabCompanionChannelHandler h = handler(bridge);

        h.handleMessage(VIEWER, utf8("FGT1|pay|p1|" + TARGET + "|500"));
        assertEquals(TARGET, bridge.lastPayTarget);
        assertEquals("500", bridge.lastPayAmount);
        assertEquals(1, bridge.sent.size());
        assertTrue(bridge.sent.get(0).startsWith("FGT1|pay|p1|CREATED|"));

        // Replay of same nonce rejected
        bridge.now += 500L;
        h.handleMessage(VIEWER, utf8("FGT1|pay|p1|" + TARGET + "|500"));
        assertTrue(bridge.sent.get(1).startsWith("FGT1|pay|p1|REPLAY|"));

        // Invalid UUID rejected
        bridge.now += 500L;
        h.handleMessage(VIEWER, utf8("FGT1|pay|p2|not-a-uuid|500"));
        assertTrue(bridge.sent.get(2).startsWith("FGT1|pay|p2|BAD_TARGET|"));

        // Missing fugu.pay.use rejected
        bridge.now += 500L;
        bridge.payPerm = false;
        h.handleMessage(VIEWER, utf8("FGT1|pay|p3|" + TARGET + "|500"));
        assertTrue(bridge.sent.get(3).startsWith("FGT1|pay|p3|NO_PERMISSION|"));
        assertFalse(bridge.sent.get(3).contains("CREATED"));
    }
}
