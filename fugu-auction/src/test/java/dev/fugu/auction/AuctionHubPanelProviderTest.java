package dev.fugu.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

final class AuctionHubPanelProviderTest {
    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9_]{1,32}");

    private static final class StubRuntime implements AuctionHubPanelProvider.Runtime {
        boolean enabled = true;
        boolean primaryThread = true;
        boolean throwScheduler;
        boolean online = true;
        boolean permitted = true;
        AuctionService.StatusSnapshot snapshot =
                new AuctionService.StatusSnapshot(
                        AuctionService.PhaseView.IDLE,
                        null,
                        null,
                        "",
                        "",
                        null,
                        0L,
                        0L,
                        "",
                        0L,
                        0,
                        false,
                        false,
                        2,
                        100_000_000L);
        String handDesc = "diamond ×1";
        String handReject;
        String lastSoldAmount;
        Long lastBidMinor;
        boolean cancelled;
        boolean joined;

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public boolean isPrimaryThread() {
            return primaryThread;
        }

        @Override
        public void runOnMain(Runnable task) {
            if (throwScheduler) {
                throw new IllegalStateException("scheduler down");
            }
            task.run();
        }

        @Override
        public boolean isOnlineAndPermitted(UUID playerId) {
            return online && permitted;
        }

        @Override
        public boolean isOnline(UUID playerId) {
            return online;
        }

        @Override
        public AuctionService.StatusSnapshot snapshot(UUID playerId) {
            return snapshot;
        }

        @Override
        public String mainHandDesc(UUID playerId) {
            return handDesc;
        }

        @Override
        public String mainHandRejectReason(UUID playerId) {
            return handReject;
        }

        @Override
        public AuctionService.ActionOutcome sell(UUID playerId, String amountText) {
            lastSoldAmount = amountText;
            return new AuctionService.ActionOutcome(true, "出品しました");
        }

        @Override
        public AuctionService.ActionOutcome join(UUID playerId) {
            joined = true;
            return new AuctionService.ActionOutcome(true, "参加しました");
        }

        @Override
        public AuctionService.ActionOutcome cancel(UUID playerId) {
            cancelled = true;
            return new AuctionService.ActionOutcome(true, "取消しました");
        }

        @Override
        public AuctionService.ActionOutcome bid(UUID playerId, long minor) {
            lastBidMinor = minor;
            return new AuctionService.ActionOutcome(true, "入札しました");
        }
    }

    @Test
    void permissionDeniedOfflineAndSchedulerSafety() {
        StubRuntime rt = new StubRuntime();
        AuctionHubPanelProvider provider = new AuctionHubPanelProvider(rt);
        assertEquals(Set.of("auction"), provider.supportedEntryIds());

        UUID pid = UUID.randomUUID();
        rt.permitted = false;
        HubPanelView denied = provider.inspect(HubPanelRequest.inspect(pid, "Taro", "auction")).join();
        assertEquals(HubPanelView.TONE_DANGER, denied.statusTone());
        assertEquals("fugu.auction.use", denied.sections().get(0).rows().get(0).value());

        rt.permitted = true;
        rt.primaryThread = false;
        rt.throwScheduler = true;
        HubPanelView stopped = provider.inspect(HubPanelRequest.inspect(pid, "Taro", "auction")).join();
        assertEquals(HubPanelView.TONE_WARN, stopped.statusTone());
        assertEquals("停止中", stopped.statusBadge());
    }

    @Test
    void idleSellRequiresTwoStepConfirmAndDetectsHandSwap() {
        StubRuntime rt = new StubRuntime();
        AuctionHubPanelProvider provider = new AuctionHubPanelProvider(rt);
        UUID pid = UUID.randomUUID();

        HubPanelView initial = provider.inspect(HubPanelRequest.inspect(pid, "Taro", "auction")).join();
        assertNotNull(initial.input());
        assertEquals(HubPanelView.Input.MODE_NUMBER, initial.input().mode());
        assertSafeIds(initial);

        HubPanelView bad =
                provider.act(HubPanelRequest.action(pid, "Taro", "auction", "req_sell", "abc")).join();
        assertEquals(HubPanelView.TONE_WARN, bad.noticeTone());
        assertNull(rt.lastSoldAmount);

        HubPanelView confirm =
                provider.act(HubPanelRequest.action(pid, "Taro", "auction", "req_sell", "100")).join();
        assertSafeIds(confirm);
        assertTrue(confirm.actions().stream().anyMatch(a -> "confirm_sell".equals(a.id())));
        assertTrue(confirm.actions().stream().anyMatch(a -> "cancel_confirm".equals(a.id())));
        assertNull(rt.lastSoldAmount);

        // Swapping main hand aborts confirm_sell safely
        rt.handDesc = "dirt ×1";
        HubPanelView swapped =
                provider.act(HubPanelRequest.action(pid, "Taro", "auction", "confirm_sell", "")).join();
        assertEquals(HubPanelView.TONE_WARN, swapped.noticeTone());
        assertNull(rt.lastSoldAmount);

        // Re-confirm and commit
        provider.act(HubPanelRequest.action(pid, "Taro", "auction", "req_sell", "250")).join();
        HubPanelView done =
                provider.act(HubPanelRequest.action(pid, "Taro", "auction", "confirm_sell", "")).join();
        assertEquals("250", rt.lastSoldAmount);
        assertEquals(HubPanelView.TONE_OK, done.noticeTone());
        assertTrue(done.refreshDashboard());
    }

    @Test
    void joiningAndBiddingFlowsWorkWithoutChat() {
        StubRuntime rt = new StubRuntime();
        UUID sellerId = UUID.randomUUID();
        UUID bidderId = UUID.randomUUID();
        UUID lotId = UUID.randomUUID();
        rt.snapshot =
                new AuctionService.StatusSnapshot(
                        AuctionService.PhaseView.JOINING,
                        lotId,
                        sellerId,
                        "Seller",
                        "diamond ×1",
                        null,
                        10_000L,
                        0L,
                        "",
                        60_000L,
                        0,
                        false,
                        false,
                        2,
                        100_000_000L);
        AuctionHubPanelProvider provider = new AuctionHubPanelProvider(rt);

        HubPanelView joinView =
                provider.inspect(HubPanelRequest.inspect(bidderId, "Bidder", "auction")).join();
        assertSafeIds(joinView);
        assertTrue(joinView.actions().stream().anyMatch(a -> "join_auction".equals(a.id())));
        provider.act(HubPanelRequest.action(bidderId, "Bidder", "auction", "join_auction", "")).join();
        assertTrue(rt.joined);

        // Seller 2-step cancel
        rt.snapshot =
                new AuctionService.StatusSnapshot(
                        AuctionService.PhaseView.JOINING,
                        lotId,
                        sellerId,
                        "Seller",
                        "diamond ×1",
                        null,
                        10_000L,
                        0L,
                        "",
                        60_000L,
                        1,
                        false,
                        true,
                        2,
                        100_000_000L);
        HubPanelView reqCancel =
                provider.act(HubPanelRequest.action(sellerId, "Seller", "auction", "req_cancel", "")).join();
        assertSafeIds(reqCancel);
        assertFalse(rt.cancelled);
        provider.act(HubPanelRequest.action(sellerId, "Seller", "auction", "confirm_cancel", "")).join();
        assertTrue(rt.cancelled);

        // Bidding quick buttons + custom
        rt.snapshot =
                new AuctionService.StatusSnapshot(
                        AuctionService.PhaseView.BIDDING,
                        lotId,
                        sellerId,
                        "Seller",
                        "diamond ×1",
                        null,
                        10_000L,
                        15_000L,
                        "Other",
                        30_000L,
                        2,
                        true,
                        false,
                        2,
                        100_000_000L);
        HubPanelView biddingView =
                provider.inspect(HubPanelRequest.inspect(bidderId, "Bidder", "auction")).join();
        assertSafeIds(biddingView);
        assertNotNull(biddingView.input());
        provider.act(HubPanelRequest.action(bidderId, "Bidder", "auction", "bid_plus_10", "")).join();
        assertEquals(16_000L, rt.lastBidMinor);
        provider.act(HubPanelRequest.action(bidderId, "Bidder", "auction", "bid_plus_100", "")).join();
        assertEquals(25_000L, rt.lastBidMinor);
        provider.act(HubPanelRequest.action(bidderId, "Bidder", "auction", "bid_plus_1000", "")).join();
        assertEquals(115_000L, rt.lastBidMinor);
        provider.act(HubPanelRequest.action(bidderId, "Bidder", "auction", "bid_custom", "500")).join();
        assertEquals(50_000L, rt.lastBidMinor);
    }

    private static void assertSafeIds(HubPanelView view) {
        for (HubPanelView.Action action : view.actions()) {
            assertTrue(SAFE_ID.matcher(action.id()).matches(), "invalid action id: " + action.id());
        }
        for (HubPanelView.Section sec : view.sections()) {
            for (HubPanelView.Row row : sec.rows()) {
                if (row.hasAction()) {
                    assertTrue(SAFE_ID.matcher(row.actionId()).matches(), "invalid row actionId: " + row.actionId());
                }
            }
        }
    }
}
