package dev.fugu.paper.tab;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/** B-215R TabCompanionChannelHandler unit tests: framing, limits, rate-limit, detail/trade/pay-refusal. */
class TabCompanionChannelHandlerTest {
    private static final UUID VIEWER = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-0000000000bb");

    private static final class StubBridge implements TabCompanionChannelHandler.Bridge {
        long now = 10_000L;
        boolean tabPerm = true;
        boolean tradePerm = true;
        boolean tradeEnabled = true;
        boolean targetOnline = true;
        boolean liveVanished;
        boolean dispatchResult = true;
        TradeSessionView.Status beforeStatus = TradeSessionView.Status.AVAILABLE;
        TradeSessionView.Status afterStatus = TradeSessionView.Status.RESUME;
        boolean dispatched;
        String lastTradeCommandTarget;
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
        public boolean isLiveVanished(UUID targetId) {
            return liveVanished;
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
        return handler(bridge, false, false);
    }

    private static TabCompanionChannelHandler handler(
            StubBridge bridge, boolean targetConcealed, boolean viewerCanSeeVanished) {
        return handler(bridge, true, targetConcealed, viewerCanSeeVanished);
    }

    private static TabCompanionChannelHandler handler(
            StubBridge bridge,
            boolean includeTargetRow,
            boolean targetConcealed,
            boolean viewerCanSeeVanished) {
        long now = System.currentTimeMillis();
        Map<UUID, TabSnapshot.Row> rows = new java.util.HashMap<>();
        rows.put(
                VIEWER,
                new TabSnapshot.Row(
                        VIEWER,
                        "ViewerName",
                        false,
                        TabFieldValue.visibleText(TabFieldKind.COORDINATES, "world 0 64 0", now),
                        "world"));
        if (includeTargetRow) {
            rows.put(
                    TARGET,
                    new TabSnapshot.Row(
                            TARGET,
                            "TargetName",
                            targetConcealed,
                            targetConcealed
                                    ? TabFieldValue.hidden(TabFieldKind.COORDINATES, now)
                                    : TabFieldValue.visibleText(
                                            TabFieldKind.COORDINATES, "world 10 64 20", now),
                            targetConcealed ? null : "world"));
        }
        TabSnapshot snapshot = new TabSnapshot(rows, now, 1L);
        TabProviderRegistry registry =
                new TabProviderRegistry(
                        () ->
                                List.of(
                                        new TabCoordinatesSource(() -> snapshot, 5_000L),
                                        new TabCoopSource(() -> snapshot, 5_000L)));
        registry.refresh();
        TabAggregationService aggregation =
                new TabAggregationService(
                        registry, () -> snapshot, null, 2, viewerId -> viewerCanSeeVanished);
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
    void tradeWithConcealedTargetIsOfflineAndNeverDispatchedForUnprivilegedViewer() {
        // Genuine offline reply (same nonce) for comparison.
        StubBridge offlineBridge = new StubBridge();
        offlineBridge.targetOnline = false;
        handler(offlineBridge).handleMessage(VIEWER, utf8("FGT1|trade|t9|" + TARGET));
        assertEquals(1, offlineBridge.sent.size());
        String offlineReply = offlineBridge.sent.get(0);
        assertTrue(offlineReply.startsWith("FGT1|trade|t9|OFFLINE|"));

        // Concealed but Bukkit-online target: byte-identical OFFLINE reply, no dispatch.
        StubBridge bridge = new StubBridge();
        TabCompanionChannelHandler h = handler(bridge, true, false);
        h.handleMessage(VIEWER, utf8("FGT1|trade|t9|" + TARGET));
        assertEquals(1, bridge.sent.size());
        assertEquals(offlineReply, bridge.sent.get(0));
        assertTrue(bridge.lastTradeCommandTarget == null && !bridge.dispatched);
    }

    @Test
    void tradeWithConcealedTargetDispatchesForSeeVanishedViewer() {
        StubBridge bridge = new StubBridge();
        TabCompanionChannelHandler h = handler(bridge, true, true);
        h.handleMessage(VIEWER, utf8("FGT1|trade|t1|" + TARGET));
        assertEquals("TargetName", bridge.lastTradeCommandTarget);
        assertEquals(1, bridge.sent.size());
        assertTrue(bridge.sent.get(0).startsWith("FGT1|trade|t1|OK|"));
    }

    @Test
    void tradeWithLiveVanishedTargetIsOfflineEvenWhenSnapshotRowLooksVisible() {
        // Snapshot lag: the row still looks public, but the live vanish re-check blocks dispatch.
        StubBridge bridge = new StubBridge();
        bridge.liveVanished = true;
        TabCompanionChannelHandler h = handler(bridge, false, false);
        h.handleMessage(VIEWER, utf8("FGT1|trade|t1|" + TARGET));
        assertEquals(1, bridge.sent.size());
        assertTrue(bridge.sent.get(0).startsWith("FGT1|trade|t1|OFFLINE|"));
        assertTrue(bridge.lastTradeCommandTarget == null && !bridge.dispatched);

        // A see-vanished viewer is unaffected by the live state.
        StubBridge privileged = new StubBridge();
        privileged.liveVanished = true;
        handler(privileged, false, true).handleMessage(VIEWER, utf8("FGT1|trade|t1|" + TARGET));
        assertEquals("TargetName", privileged.lastTradeCommandTarget);
        assertTrue(privileged.sent.get(0).startsWith("FGT1|trade|t1|OK|"));
    }

    @Test
    void tradeWithMissingSnapshotRowFailsClosedForUnprivilegedViewerOnly() {
        // Bukkit-online (bridge resolves the name) but no snapshot row: fail closed.
        StubBridge bridge = new StubBridge();
        TabCompanionChannelHandler h = handler(bridge, false, false, false);
        h.handleMessage(VIEWER, utf8("FGT1|trade|t1|" + TARGET));
        assertEquals(1, bridge.sent.size());
        assertTrue(bridge.sent.get(0).startsWith("FGT1|trade|t1|OFFLINE|"));
        assertTrue(bridge.lastTradeCommandTarget == null && !bridge.dispatched);

        // Privileged viewers keep the pre-existing behaviour for a missing row.
        StubBridge privileged = new StubBridge();
        handler(privileged, false, false, true)
                .handleMessage(VIEWER, utf8("FGT1|trade|t1|" + TARGET));
        assertEquals("TargetName", privileged.lastTradeCommandTarget);
        assertTrue(privileged.sent.get(0).startsWith("FGT1|trade|t1|OK|"));
    }

    @Test
    void payActionIsRejectedWithoutAnyPaymentOrStateChange() {
        // Phase 1 (B-215R): /pay does not exist, so every PAY action must come back as the
        // existing unavailable refusal and must not move money or consume detail/trade handler
        // state (no detail rate-limit window, no nonce record, no trade dispatch). PAY replies
        // have their own dedicated bucket, exercised by the next test.
        StubBridge bridge = new StubBridge();
        TabCompanionChannelHandler h = handler(bridge);

        h.handleMessage(VIEWER, utf8("FGT1|pay|p1|" + TARGET + "|500"));
        assertEquals(1, bridge.sent.size());
        assertTrue(bridge.sent.get(0).startsWith("FGT1|pay|p1|REJECTED_UNAVAILABLE|"));
        assertTrue(bridge.sent.get(0).contains("送金機能は現在利用できません"));

        // A detail request at the same instant still succeeds: PAY consumed no rate-limit state.
        h.handleMessage(VIEWER, utf8("FGT1|detail|n1|" + TARGET));
        assertEquals(2, bridge.sent.size());
        assertTrue(bridge.sent.get(1).startsWith("FGT1|detail|n1|" + TARGET + "|"));

        // Repeating the same PAY nonce is refused the same way (never REPLAY/CREATED).
        bridge.now += 500L;
        h.handleMessage(VIEWER, utf8("FGT1|pay|p1|" + TARGET + "|500"));
        assertTrue(bridge.sent.get(2).startsWith("FGT1|pay|p1|REJECTED_UNAVAILABLE|"));

        // Invalid target / empty amount are refused before any target or amount handling.
        bridge.now += 500L;
        h.handleMessage(VIEWER, utf8("FGT1|pay|p2|not-a-uuid|500"));
        assertTrue(bridge.sent.get(3).startsWith("FGT1|pay|p2|REJECTED_UNAVAILABLE|"));

        bridge.now += 500L;
        h.handleMessage(VIEWER, utf8("FGT1|pay|p3|" + TARGET + "|"));
        assertTrue(bridge.sent.get(4).startsWith("FGT1|pay|p3|REJECTED_UNAVAILABLE|"));

        // Malformed arity keeps the existing BAD_REQUEST refusal (after the PAY bucket window).
        bridge.now += 500L;
        h.handleMessage(VIEWER, utf8("FGT1|pay|p4|" + TARGET));
        assertTrue(bridge.sent.get(5).startsWith("FGT1|pay|p4|BAD_REQUEST|"));

        assertEquals(6, bridge.sent.size());
        assertTrue(bridge.sent.stream().noneMatch(line -> line.contains("CREATED")));
        assertTrue(bridge.lastTradeCommandTarget == null && !bridge.dispatched);
    }

    @Test
    void payRepliesUseADedicatedRateBucketSeparateFromDetail() {
        StubBridge bridge = new StubBridge();
        TabCompanionChannelHandler h = handler(bridge);

        h.handleMessage(VIEWER, utf8("FGT1|pay|p1|" + TARGET + "|500"));
        assertEquals(1, bridge.sent.size());
        assertTrue(bridge.sent.get(0).startsWith("FGT1|pay|p1|REJECTED_UNAVAILABLE|"));

        // Inside the PAY window (250 ms) further PAY requests get no response at all.
        h.handleMessage(VIEWER, utf8("FGT1|pay|p2|" + TARGET + "|500"));
        assertEquals(1, bridge.sent.size());

        // The detail bucket is untouched by PAY traffic at the same instant.
        h.handleMessage(VIEWER, utf8("FGT1|detail|n1|" + TARGET));
        assertEquals(2, bridge.sent.size());
        assertTrue(bridge.sent.get(1).startsWith("FGT1|detail|n1|" + TARGET + "|"));

        // After the PAY window a refusal is answered again.
        bridge.now += TabCompanionChannelHandler.PAY_RATE_LIMIT_MS;
        h.handleMessage(VIEWER, utf8("FGT1|pay|p3|" + TARGET + "|500"));
        assertEquals(3, bridge.sent.size());
        assertTrue(bridge.sent.get(2).startsWith("FGT1|pay|p3|REJECTED_UNAVAILABLE|"));
    }
}
