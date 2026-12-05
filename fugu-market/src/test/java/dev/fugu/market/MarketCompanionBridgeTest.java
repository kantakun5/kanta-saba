package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MarketCompanionBridgeTest {
    @Test
    void wireCodecRoundTripsActionsAndValidatesFraming() {
        MarketWireCodec.MarketAction buy =
                new MarketWireCodec.MarketAction("BUY", "fugu", "", 500L, 12L);
        assertTrue(buy.isValid());
        byte[] encoded = MarketWireCodec.encodeActionC2S(buy);
        MarketWireCodec.MarketAction decoded = MarketWireCodec.decodeActionC2S(encoded);
        assertEquals(buy, decoded);

        byte[] badMagic = encoded.clone();
        badMagic[0] = 'Z';
        assertThrows(IllegalArgumentException.class, () -> MarketWireCodec.decodeActionC2S(badMagic));

        byte[] badVer = encoded.clone();
        badVer[4] = 9;
        assertThrows(IllegalArgumentException.class, () -> MarketWireCodec.decodeActionC2S(badVer));

        assertFalse(new MarketWireCodec.MarketAction("BUY", "FUGU", "", 0L, 0L).isValid());
        assertFalse(new MarketWireCodec.MarketAction("LIMIT_BUY", "FUGU", "", 100L, 0L).isValid());

        // Reject fractional amountCoins and signed unicode escape
        byte[] fractional = frameRaw(MarketWireCodec.MAGIC_C2S, "{\"type\":\"BUY\",\"instrumentId\":\"FUGU\",\"arg\":\"\",\"amountCoins\":5.9,\"generation\":1}");
        assertThrows(IllegalArgumentException.class, () -> MarketWireCodec.decodeActionC2S(fractional));
        byte[] badUnicode = frameRaw(MarketWireCodec.MAGIC_C2S, "{\"type\":\"TAB\",\"instrumentId\":\"\",\"arg\":\"\\u+041\",\"amountCoins\":0,\"generation\":0}");
        assertThrows(IllegalArgumentException.class, () -> MarketWireCodec.decodeActionC2S(badUnicode));
    }

    @Test
    void rateLimiterAllowsShortBurstThenThrottlesSpamAcrossCloseAndSeparatesBuckets() {
        MarketCompanionBridge.RateBucket bucket = new MarketCompanionBridge.RateBucket();
        long t = 1_000_000L;
        for (int i = 0; i < 5; i++) {
            assertTrue(MarketCompanionBridge.allowAction(bucket, "REFRESH", t));
        }
        assertFalse(MarketCompanionBridge.allowAction(bucket, "REFRESH", t + 10L));
        assertTrue(MarketCompanionBridge.allowAction(bucket, "CLOSE", t + 10L));
        // CLOSE does NOT reset the bucket
        assertFalse(MarketCompanionBridge.allowAction(bucket, "REFRESH", t + 20L));
        // Separate trade bucket still works independently and throttles after 5
        for (int i = 0; i < 5; i++) {
            assertTrue(MarketCompanionBridge.allowAction(bucket, "BUY", t + 20L));
        }
        assertFalse(MarketCompanionBridge.allowAction(bucket, "BUY", t + 30L));
        assertTrue(MarketCompanionBridge.allowAction(bucket, "BUY", t + 130L));
        assertTrue(MarketCompanionBridge.allowAction(bucket, "REFRESH", t + 250L));
    }

    private static byte[] frameRaw(int magic, String json) {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(5 + body.length);
        buf.putInt(magic);
        buf.put((byte) 1);
        buf.put(body);
        return buf.array();
    }

    @Test
    void companionCapabilityRespectsOnlineChannelAndClassicOptOut() {
        assertTrue(MarketCompanionBridge.isCompanionCapable(true, true, false));
        assertFalse(MarketCompanionBridge.isCompanionCapable(false, true, false));
        assertFalse(MarketCompanionBridge.isCompanionCapable(true, false, false));
        assertFalse(MarketCompanionBridge.isCompanionCapable(true, true, true));
    }

    @Test
    void toastHookSuppressesDuplicateNonModBroadcastOnlyWhenDelivered(@TempDir Path tempDir) throws Exception {
        MarketStore store = new MarketStore(tempDir.resolve("market.db"), tempDir.resolve("market.book"));
        try {
            MarketBook book = store.load("2026-12-06");
            UUID companionPlayer = UUID.randomUUID();
            UUID vanillaPlayer = UUID.randomUUID();
            UUID optOutPlayer = UUID.randomUUID();
            book.rememberPlayer(companionPlayer);
            book.rememberPlayer(vanillaPlayer);
            book.rememberPlayer(optOutPlayer);
            store.save(book);

            List<UUID> chatRecipients = new ArrayList<>();
            MarketBroker broker =
                    new MarketBroker(
                            book,
                            store,
                            stubLedger(),
                            MarketRules::defaults,
                            () -> true,
                            Runnable::run,
                            (uid, msg) -> chatRecipients.add(uid),
                            Logger.getLogger("test"));

            // Opt-in companion + vanilla; leave optOutPlayer at default OFF
            assertTrue(broker.setNewsNotifyEnabled(companionPlayer, true));
            assertTrue(broker.setNewsNotifyEnabled(vanillaPlayer, true));
            assertFalse(broker.isNewsNotifyEnabled(optOutPlayer));

            AtomicInteger toastCount = new AtomicInteger();
            broker.setNewsToastDeliverer(
                    (uid, entry) -> {
                        if (uid.equals(companionPlayer)) {
                            toastCount.incrementAndGet();
                            return true;
                        }
                        return false;
                    });

            MarketNews.Entry published =
                    broker.publishNews(
                            MarketNews.Category.MOVE,
                            "FUGU",
                            MarketNews.Severity.HIGH,
                            "ふぐ水産が急騰（+5.2%）",
                            "現在値 105.20",
                            520);
            assertTrue(published != null && published.id() > 0L);
            assertEquals(1, toastCount.get());
            assertEquals(List.of(vanillaPlayer), chatRecipients);

            // Encode toast wire payload and verify FMN1 header
            byte[] toastBytes = MarketWireCodec.encodeToastS2C(MarketCompanionBridge.toToast(published));
            assertEquals("FMN1", new String(toastBytes, 0, 4, StandardCharsets.US_ASCII));
            assertEquals(1, toastBytes[4]);
        } finally {
            store.close();
        }
    }

    @Test
    void recentCandlesReturnsChronologicalLatestTail(@TempDir Path tempDir) throws Exception {
        MarketStore store = new MarketStore(tempDir.resolve("market.db"), tempDir.resolve("market.book"));
        try {
            MarketBook book = store.load("2026-12-06");
            store.save(book);
            for (int i = 1; i <= 10; i++) {
                store.upsertCandle("FUGU", "10m", i * 600_000L, 10000L + i, 10050L + i, 9950L + i, 10020L + i, i * 100L);
            }
            List<MarketStore.Candle> tail = store.listRecentCandles("FUGU", "10m", 4);
            assertEquals(4, tail.size());
            assertEquals(7 * 600_000L, tail.get(0).bucketStartMs());
            assertEquals(10 * 600_000L, tail.get(3).bucketStartMs());
        } finally {
            store.close();
        }
    }

    private static MarketEconomy.Ledger stubLedger() {
        UUID escrow = UUID.randomUUID();
        return new MarketEconomy.Ledger() {
            @Override
            public UUID escrowId() {
                return escrow;
            }

            @Override
            public CompletableFuture<MarketEconomy.Pay> hold(UUID orderId, String step, UUID buyer, UUID seller, long minor) {
                return CompletableFuture.completedFuture(MarketEconomy.Pay.good("op-" + orderId));
            }

            @Override
            public CompletableFuture<MarketEconomy.Pay> capture(UUID orderId, String step, String holdOperationId) {
                return CompletableFuture.completedFuture(MarketEconomy.Pay.good(holdOperationId));
            }

            @Override
            public CompletableFuture<MarketEconomy.Pay> release(UUID orderId, String step, String holdOperationId) {
                return CompletableFuture.completedFuture(MarketEconomy.Pay.good(holdOperationId));
            }

            @Override
            public CompletableFuture<MarketEconomy.Pay> transfer(UUID orderId, String step, UUID from, UUID to, long minor) {
                return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
            }

            @Override
            public CompletableFuture<MarketEconomy.Pay> source(UUID orderId, String step, UUID player, long minor) {
                return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
            }

            @Override
            public CompletableFuture<FeeSplit.RouteResult> fee(UUID orderId, String prefix, UUID payer, long minor) {
                return CompletableFuture.completedFuture(FeeSplit.RouteResult.done(minor, 0L, false, false));
            }
        };
    }
}
