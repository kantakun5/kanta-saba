package dev.fugu.tv.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.tv.config.DispatchGate;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.core.protocol.TvActionResultFrame;
import dev.fugu.tv.core.protocol.TvProtocolCodec;
import dev.fugu.tv.core.protocol.TvProtocolConstants;
import dev.fugu.tv.core.protocol.TvPurchaseAction;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import dev.fugu.tv.db.TvDatabase;
import dev.fugu.tv.playback.TvActorSessionRegistry;
import dev.fugu.tv.playback.TvPlaybackManager;
import dev.fugu.tv.purchase.TvTraderPurchaseBridge;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * S3 wire delegation (B-234b-2 Wave 2B): with a bridge wired, the three FTC1 purchase
 * actions flow through {@link TvTraderPurchaseBridge} and answer on the existing
 * {@code TvActionResultFrame}; without one, the Wave 2A sealed reply stands.
 */
class TvTraderPurchaseWireTest {

    static final UUID PLAYER = UUID.fromString("55555555-5555-5555-5555-555555555555");
    static final UUID OTHER = UUID.fromString("66666666-6666-6666-6666-666666666666");
    static final ControlContext CTX = new ControlContext(new DeploymentId("dep-wire"), 1L);

    static final class FakeView implements TvSubscriptionManager.PlayerView {
        final UUID uuid;
        final Set<String> perms = new HashSet<>(Set.of("fugu.tv.use"));
        final Set<String> listening = new HashSet<>(Set.of(
                TvProtocolConstants.STATE_CHANNEL, TvProtocolConstants.ACTION_S2C_CHANNEL));
        volatile boolean online = true;
        volatile boolean dead = false;

        FakeView(UUID uuid) { this.uuid = uuid; }

        @Override public UUID uuid() { return uuid; }
        @Override public String name() { return "Wire"; }
        @Override public boolean online() { return online; }
        @Override public boolean dead() { return dead; }
        @Override public boolean hasPermission(String node) { return perms.contains(node); }
        @Override public Set<String> listeningChannels() { return listening; }
        @Override public String worldName() { return "world"; }
        @Override public double x() { return 0; }
        @Override public double y() { return 64; }
        @Override public double z() { return 0; }
    }

    record Sent(UUID player, String channel, byte[] payload) {}

    static final class FakeSender implements TvSubscriptionManager.OutgoingSender {
        final List<Sent> sent = new ArrayList<>();

        @Override
        public synchronized void send(UUID player, String channel, byte[] payload) {
            sent.add(new Sent(player, channel, payload.clone()));
        }

        synchronized List<Sent> toActionResult(UUID player) {
            List<Sent> out = new ArrayList<>();
            for (var s : sent) {
                if (s.player().equals(player) && TvProtocolConstants.ACTION_S2C_CHANNEL.equals(s.channel())) {
                    out.add(s);
                }
            }
            return out;
        }
    }

    static final class FakeEquipment implements TraderEquipmentService {
        final List<TraderEquipmentService.EquipmentQuoteRequest> quoteRequests = new CopyOnWriteArrayList<>();
        final List<TraderEquipmentService.EquipmentPurchaseRequest> purchaseRequests = new CopyOnWriteArrayList<>();
        volatile boolean manualQuotes;
        final List<CompletableFuture<TraderEquipmentService.EquipmentQuoteResult>> pendingQuotes =
                new CopyOnWriteArrayList<>();

        @Override
        public CompletableFuture<TraderEquipmentService.EquipmentQuoteResult> createEquipmentQuoteAsync(
                TraderEquipmentService.EquipmentQuoteRequest req) {
            quoteRequests.add(req);
            if (manualQuotes) {
                var pending = new CompletableFuture<TraderEquipmentService.EquipmentQuoteResult>();
                pendingQuotes.add(pending);
                return pending;
            }
            long price = switch (req.stableKey()) {
                case "EQ:fugu-tv:tv_wide_3x2" -> 1_500_000L;
                case "EQ:fugu-tv:tv_theater_4x3" -> 3_000_000L;
                default -> 500_000L;
            };
            return CompletableFuture.completedFuture(TraderEquipmentService.EquipmentQuoteResult.ok(
                    "quote-secret-wire", price, 42L, 7L, req.viewEpoch(), "2099-01-01T00:00:00Z"));
        }

        @Override
        public CompletableFuture<TraderEquipmentService.EquipmentPurchaseResult> commitEquipmentPurchaseAsync(
                TraderEquipmentService.EquipmentPurchaseRequest req) {
            purchaseRequests.add(req);
            return CompletableFuture.completedFuture(TraderEquipmentService.EquipmentPurchaseResult.ok(
                    "order-secret-wire", "core-op-secret", "ent-secret", "COMPLETED"));
        }
    }

    static final class FakeAuth implements OperationAuthorizationService {
        @Override
        public OptionalLong currentConnectionEpoch(UUID playerId) {
            return OptionalLong.of(11L);
        }
    }

    record Fixture(TvSubscriptionManager subs, FakeSender sender, FakeView view,
                   FakeEquipment equip, boolean bridgeWired, TvTraderPurchaseBridge bridge,
                   java.util.concurrent.ConcurrentHashMap<UUID, FakeView> views) {}

    static Fixture newFixture(boolean wireBridge, boolean purchaseEnabled) {
        return newFixtureInternal(wireBridge, purchaseEnabled, null);
    }

    static Fixture newFixtureWithPlayback(TvPlaybackManager playback) {
        return newFixtureInternal(true, true, playback);
    }

    static Fixture newFixtureInternal(boolean wireBridge, boolean purchaseEnabled,
            TvPlaybackManager playback) {
        var sender = new FakeSender();
        var registry = new TvActorSessionRegistry();
        var views = new java.util.concurrent.ConcurrentHashMap<UUID, FakeView>();
        var clock = new AtomicLong(1_000_000L);
        var subs = new TvSubscriptionManager(playback, registry, null, sender,
                views::get, (uuid, msg) -> {}, clock::get, Runnable::run);
        var equip = new FakeEquipment();
        TvTraderPurchaseBridge bridge = null;
        if (wireBridge) {
            var config = TvPluginConfig.builder()
                    .feature(TvPluginConfig.Feature.PURCHASE, purchaseEnabled)
                    .quoteTtlMs(60_000L)
                    .build();
            bridge = new TvTraderPurchaseBridge(() -> config, () -> false, () -> true,
                    () -> Optional.of(CTX), () -> equip, () -> new FakeAuth(), clock::get);
            subs.setTraderPurchaseBridge(bridge);
        }
        var view = new FakeView(PLAYER);
        views.put(PLAYER, view);
        subs.onJoin(view);
        return new Fixture(subs, sender, view, equip, wireBridge, bridge, views);
    }

    static void send(Fixture f, TvPurchaseAction action) throws Exception {
        byte[] bytes = TvProtocolCodec.encodeClientAction(action);
        f.subs().handleMessage(f.view(), TvProtocolConstants.ACTION_CHANNEL, bytes);
    }

    static TvActionResultFrame lastResult(Fixture f) throws Exception {
        var results = f.sender().toActionResult(PLAYER);
        assertFalse(results.isEmpty(), "expected a TvActionResultFrame");
        return TvProtocolCodec.decodeActionResult(results.get(results.size() - 1).payload());
    }

    static void assertWireSafe(TvActionResultFrame frame) {
        assertTrue(frame.detailOrEmpty().getBytes(StandardCharsets.UTF_8).length <= 256);
        assertFalse(frame.detailOrEmpty().contains("://"));
        assertFalse(frame.detailOrEmpty().contains("quote-secret"));
        assertFalse(frame.detailOrEmpty().contains("order-secret"));
        assertFalse(frame.detailOrEmpty().contains("core-op-secret"));
    }

    @Test
    void withoutBridgeSealedReplyStands() throws Exception {
        var f = newFixture(false, true);
        send(f, new TvPurchaseAction.RequestQuote("buy-1", PLAYER.toString(),
                "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L));
        var frame = lastResult(f);
        assertFalse(frame.accepted());
        assertEquals(TvRejectionCode.PURCHASE_WIRE_DISABLED_IN_WAVE2A, frame.rejectionCode());
        assertEquals("purchase-wire-disabled", frame.detailOrEmpty());
        assertEquals("buy-1", frame.requestId());
        assertEquals("", frame.tvId());
        assertEquals(0, f.equip().quoteRequests.size());
    }

    @Test
    void quoteSubmitQueryDelegatedThroughBridge() throws Exception {
        var f = newFixture(true, true);

        send(f, new TvPurchaseAction.RequestQuote("wire-q1", PLAYER.toString(),
                "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L));
        var quoteFrame = lastResult(f);
        assertTrue(quoteFrame.accepted());
        assertNull(quoteFrame.rejectionCode());
        assertEquals("equipment:QUOTE_ISSUED", quoteFrame.detailOrEmpty());
        assertEquals("wire-q1", quoteFrame.requestId());
        assertEquals("", quoteFrame.tvId());
        assertWireSafe(quoteFrame);
        assertEquals(1, f.equip().quoteRequests.size());
        assertEquals("tv", f.equip().quoteRequests.get(0).surfaceId());

        // The SubmitOrder quoteId field carries the RequestQuote requestId (server-held token).
        send(f, new TvPurchaseAction.SubmitOrder("wire-s1", PLAYER.toString(), "wire-order-1", "wire-q1",
                "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L, "ignored-gen", "ignored-fp", 1L));
        var submitFrame = lastResult(f);
        assertTrue(submitFrame.accepted());
        assertEquals("equipment:COMPLETED", submitFrame.detailOrEmpty());
        assertWireSafe(submitFrame);
        assertEquals(1, f.equip().purchaseRequests.size());
        assertEquals("quote-secret-wire", f.equip().purchaseRequests.get(0).quoteId());
        assertEquals("tv:wire-order-1", f.equip().purchaseRequests.get(0).orderOpId());

        send(f, new TvPurchaseAction.QueryOrderStatus("wire-qs1", PLAYER.toString(), "wire-order-1"));
        var queryFrame = lastResult(f);
        assertTrue(queryFrame.accepted());
        assertEquals("equipment:COMPLETED", queryFrame.detailOrEmpty());
        assertWireSafe(queryFrame);

        // Pending count returns to zero after every completed delegation.
        assertEquals(0, f.subs().session(PLAYER).orElseThrow().pendingCount());
    }

    @Test
    void buyerMismatchRejectedBeforeBridge() throws Exception {
        var f = newFixture(true, true);
        send(f, new TvPurchaseAction.RequestQuote("buy-x", OTHER.toString(),
                "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L));
        var frame = lastResult(f);
        assertFalse(frame.accepted());
        assertEquals(TvRejectionCode.PERMISSION_DENIED, frame.rejectionCode());
        assertEquals("tv:buyer_mismatch", frame.detailOrEmpty());
        assertEquals(0, f.equip().quoteRequests.size());
        assertEquals(0, f.subs().session(PLAYER).orElseThrow().pendingCount());
    }

    @Test
    void purchaseDisabledRejectsOnWire() throws Exception {
        var f = newFixture(true, false);
        send(f, new TvPurchaseAction.RequestQuote("buy-off", PLAYER.toString(),
                "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L));
        var frame = lastResult(f);
        assertFalse(frame.accepted());
        assertEquals(TvRejectionCode.UNSUPPORTED_COMMAND, frame.rejectionCode());
        assertEquals("tv:purchase_disabled", frame.detailOrEmpty());
        assertWireSafe(frame);
        assertEquals(0, f.equip().quoteRequests.size());
    }

    @Test
    void unknownOrderStatusOnWire() throws Exception {
        var f = newFixture(true, true);
        send(f, new TvPurchaseAction.QueryOrderStatus("qs-unknown", PLAYER.toString(), "never-ordered"));
        var frame = lastResult(f);
        assertFalse(frame.accepted());
        assertEquals(TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, frame.rejectionCode());
        assertEquals("equipment:ORDER_STATUS_UNAVAILABLE", frame.detailOrEmpty());
        assertWireSafe(frame);
    }

    static TvPurchaseAction.RequestQuote quoteAction(String requestId) {
        return new TvPurchaseAction.RequestQuote(requestId, PLAYER.toString(),
                "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L);
    }

    @Test
    void entryPrecheckOfflineDeadWithoutPermissionRejected() throws Exception {
        var offline = newFixture(true, true);
        offline.view().online = false;
        send(offline, quoteAction("pre-offline"));
        var offlineFrame = lastResult(offline);
        assertFalse(offlineFrame.accepted());
        assertEquals(TvRejectionCode.PERMISSION_DENIED, offlineFrame.rejectionCode());
        assertEquals("tv:precheck_failed", offlineFrame.detailOrEmpty());
        assertEquals(0, offline.equip().quoteRequests.size());
        assertEquals(0, offline.subs().session(PLAYER).orElseThrow().pendingCount());

        var dead = newFixture(true, true);
        dead.view().dead = true;
        send(dead, quoteAction("pre-dead"));
        assertEquals(TvRejectionCode.PERMISSION_DENIED, lastResult(dead).rejectionCode());
        assertEquals("tv:precheck_failed", lastResult(dead).detailOrEmpty());
        assertEquals(0, dead.equip().quoteRequests.size());

        var noPerm = newFixture(true, true);
        noPerm.view().perms.remove("fugu.tv.use");
        send(noPerm, quoteAction("pre-noperm"));
        assertEquals(TvRejectionCode.PERMISSION_DENIED, lastResult(noPerm).rejectionCode());
        assertEquals("tv:precheck_failed", lastResult(noPerm).detailOrEmpty());
        assertEquals(0, noPerm.equip().quoteRequests.size());
    }

    @Test
    void entryPrecheckReadOnlyPlaybackRejected() throws Exception {
        java.util.function.Supplier<TvDatabase> noDb = () -> null;
        var playback = new TvPlaybackManager(noDb, null, 50, 10, () -> true);
        assertTrue(playback.isReadOnly());
        var f = newFixtureWithPlayback(playback);
        send(f, quoteAction("pre-readonly"));
        var frame = lastResult(f);
        assertFalse(frame.accepted());
        assertEquals(TvRejectionCode.UNSUPPORTED_COMMAND, frame.rejectionCode());
        assertEquals("tv:purchase_disabled", frame.detailOrEmpty());
        assertEquals(0, f.equip().quoteRequests.size());
        assertEquals(0, f.subs().session(PLAYER).orElseThrow().pendingCount());
    }

    @Test
    void entryPrecheckDrainingRejected() throws Exception {
        var f = newFixture(true, true);
        var gate = new DispatchGate("boot-wire");
        assertTrue(gate.beginDrain());
        f.subs().setDispatchGate(gate);
        send(f, quoteAction("pre-draining"));
        var frame = lastResult(f);
        assertFalse(frame.accepted());
        assertEquals(TvRejectionCode.INVALID_PLAYBACK_STATE, frame.rejectionCode());
        assertEquals("draining", frame.detailOrEmpty());
        assertEquals(0, f.equip().quoteRequests.size());
        assertEquals(0, f.subs().session(PLAYER).orElseThrow().pendingCount());
    }

    @Test
    void quitClearsBridgeStateAndInvokesQuitCleanup() throws Exception {
        var f = newFixture(true, true);
        send(f, quoteAction("quit-q1"));
        assertTrue(lastResult(f).accepted());
        send(f, new TvPurchaseAction.SubmitOrder("quit-s1", PLAYER.toString(), "quit-order-1", "quit-q1",
                "fugu_tv:tv_small_1x1", 1, "fugu_coin", 2, 500_000L, "ignored-gen", "ignored-fp", 1L));
        assertTrue(lastResult(f).accepted());

        var cleaned = new ArrayList<UUID>();
        f.subs().setQuitCleanup(cleaned::add);
        assertTrue(f.subs().onQuit(PLAYER));
        assertEquals(List.of(PLAYER), cleaned);
        assertTrue(f.subs().session(PLAYER).isEmpty());
        // Bridge state was cleared on quit: the recorded order is no longer queryable.
        var afterQuit = f.bridge().queryOrderStatus(PLAYER, "quit-order-1").get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertFalse(afterQuit.accepted());
        assertEquals(TvRejectionCode.RESYNC_RESUBSCRIBE_REQUIRED, afterQuit.rejectionCodeOrNull());
        assertEquals("equipment:ORDER_STATUS_UNAVAILABLE", afterQuit.detailOrEmpty());
    }

    @Test
    void quitCleanupThrowingDoesNotBlockQuit() throws Exception {
        var f = newFixture(true, true);
        f.subs().setQuitCleanup(uuid -> { throw new IllegalStateException("cleanup-secret"); });
        assertTrue(f.subs().onQuit(PLAYER));
        assertTrue(f.subs().session(PLAYER).isEmpty());
    }

    @Test
    void staleReplyAfterQuitSuppressedAndPendingReleased() throws Exception {
        var f = newFixture(true, true);
        f.equip().manualQuotes = true;
        var sessionBefore = f.subs().session(PLAYER).orElseThrow();
        send(f, quoteAction("stale-q1"));
        assertEquals(1, sessionBefore.pendingCount());
        assertTrue(f.sender().toActionResult(PLAYER).isEmpty());
        assertEquals(1, f.equip().pendingQuotes.size());

        assertTrue(f.subs().onQuit(PLAYER));
        f.equip().pendingQuotes.get(0).complete(TraderEquipmentService.EquipmentQuoteResult.ok(
                "quote-secret-wire", 500_000L, 42L, 7L, 1L, "2099-01-01T00:00:00Z"));
        // No result frame may reach the quit player; the pending count is still released.
        assertTrue(f.sender().toActionResult(PLAYER).isEmpty());
        assertEquals(0, sessionBefore.pendingCount());
    }

    @Test
    void completionUsesCurrentViewNotEntryView() throws Exception {
        var f = newFixture(true, true);
        f.equip().manualQuotes = true;
        send(f, quoteAction("current-q1"));
        assertEquals(1, f.subs().session(PLAYER).orElseThrow().pendingCount());

        // Replace the live view with one that no longer listens on the S2C action channel.
        // The completion must re-check capability against this current view, not the entry view.
        var replacement = new FakeView(PLAYER);
        replacement.listening.remove(TvProtocolConstants.ACTION_S2C_CHANNEL);
        f.views().put(PLAYER, replacement);
        f.equip().pendingQuotes.get(0).complete(TraderEquipmentService.EquipmentQuoteResult.ok(
                "quote-secret-wire", 500_000L, 42L, 7L, 1L, "2099-01-01T00:00:00Z"));
        assertTrue(f.sender().toActionResult(PLAYER).isEmpty());
        assertEquals(0, f.subs().session(PLAYER).orElseThrow().pendingCount());
    }

    @Test
    void completionRecheckOfflineSuppressesReply() throws Exception {
        var f = newFixture(true, true);
        f.equip().manualQuotes = true;
        send(f, quoteAction("recheck-q1"));
        assertEquals(1, f.subs().session(PLAYER).orElseThrow().pendingCount());

        f.view().online = false;
        f.equip().pendingQuotes.get(0).complete(TraderEquipmentService.EquipmentQuoteResult.ok(
                "quote-secret-wire", 500_000L, 42L, 7L, 1L, "2099-01-01T00:00:00Z"));
        assertTrue(f.sender().toActionResult(PLAYER).isEmpty());
        assertEquals(0, f.subs().session(PLAYER).orElseThrow().pendingCount());
    }
}
