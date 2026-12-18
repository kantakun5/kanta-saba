package dev.fugu.tv.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.trader.TraderEquipmentService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.tv.config.TvPluginConfig;
import dev.fugu.tv.core.protocol.TvActionResultFrame;
import dev.fugu.tv.core.protocol.TvProtocolCodec;
import dev.fugu.tv.core.protocol.TvProtocolConstants;
import dev.fugu.tv.core.protocol.TvPurchaseAction;
import dev.fugu.tv.core.protocol.TvRejectionCode;
import dev.fugu.tv.playback.TvActorSessionRegistry;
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

        FakeView(UUID uuid) { this.uuid = uuid; }

        @Override public UUID uuid() { return uuid; }
        @Override public String name() { return "Wire"; }
        @Override public boolean online() { return true; }
        @Override public boolean dead() { return false; }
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

        @Override
        public CompletableFuture<TraderEquipmentService.EquipmentQuoteResult> createEquipmentQuoteAsync(
                TraderEquipmentService.EquipmentQuoteRequest req) {
            quoteRequests.add(req);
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
                   FakeEquipment equip, boolean bridgeWired) {}

    static Fixture newFixture(boolean wireBridge, boolean purchaseEnabled) {
        var sender = new FakeSender();
        var registry = new TvActorSessionRegistry();
        var views = new java.util.concurrent.ConcurrentHashMap<UUID, FakeView>();
        var clock = new AtomicLong(1_000_000L);
        var subs = new TvSubscriptionManager(null, registry, null, sender,
                views::get, (uuid, msg) -> {}, clock::get, Runnable::run);
        var equip = new FakeEquipment();
        if (wireBridge) {
            var config = TvPluginConfig.builder()
                    .feature(TvPluginConfig.Feature.PURCHASE, purchaseEnabled)
                    .quoteTtlMs(60_000L)
                    .build();
            var bridge = new TvTraderPurchaseBridge(() -> config, () -> false,
                    () -> Optional.of(CTX), () -> equip, () -> new FakeAuth(), clock::get);
            subs.setTraderPurchaseBridge(bridge);
        }
        var view = new FakeView(PLAYER);
        views.put(PLAYER, view);
        subs.onJoin(view);
        return new Fixture(subs, sender, view, equip, wireBridge);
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
}
