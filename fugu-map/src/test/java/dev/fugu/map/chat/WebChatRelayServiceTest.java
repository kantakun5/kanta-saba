package dev.fugu.map.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WebChatRelayServiceTest {

    private record GatewayPush(String source, String senderName, String message, long timestampMs) {
    }

    private final List<String> broadcasts = new ArrayList<>();
    private final List<GatewayPush> pushes = new ArrayList<>();
    private final Set<UUID> banned = new HashSet<>();
    private final Set<UUID> muted = new HashSet<>();
    private FakeMapChatBridgePort spi;
    private WebChatRelayService service;

    @BeforeEach
    void setUp() {
        broadcasts.clear();
        pushes.clear();
        banned.clear();
        muted.clear();
        spi = null;
        service = fallbackService();
    }

    private WebChatRelayService fallbackService() {
        return new WebChatRelayService(
                () -> spi,
                component -> broadcasts.add(PlainTextComponentSerializer.plainText().serialize(component)),
                (source, name, message, ts) -> {
                    pushes.add(new GatewayPush(source, name, message, ts));
                    return true;
                },
                banned::contains,
                muted::contains);
    }

    @Test
    void spiPresentDelegatesWholesaleWithoutFallbackBroadcastOrPush() {
        spi = new FakeMapChatBridgePort();
        spi.sendResult = WebChatSendOutcome.ok("rendered-emoji-text");
        UUID sender = UUID.randomUUID();
        WebChatSendOutcome result = service.send(sender, "Alice", "raw §a text", 1234L);
        assertTrue(result.accepted());
        assertEquals("rendered-emoji-text", result.renderedMessage());
        assertEquals(1, spi.sendCalls);
        assertEquals(sender, spi.lastSenderUuid);
        assertEquals("Alice", spi.lastSenderName);
        assertEquals("raw §a text", spi.lastRawMessage, "SPI receives the raw message (it sanitizes)");
        assertEquals(1234L, spi.lastNowMs);
        assertTrue(broadcasts.isEmpty(), "no fallback MC broadcast on the SPI path (no duplication)");
        assertTrue(pushes.isEmpty(), "no fallback gateway push on the SPI path (SPI notifies listeners)");
    }

    @Test
    void spiRejectionIsPassedThroughUnchanged() {
        spi = new FakeMapChatBridgePort();
        spi.sendResult = WebChatSendOutcome.rejected("sender_muted");
        WebChatSendOutcome result = service.sendFromWeb(UUID.randomUUID(), "Bob", "hi", 5L);
        assertFalse(result.accepted());
        assertEquals("sender_muted", result.errorCode());
        assertTrue(broadcasts.isEmpty());
        assertTrue(pushes.isEmpty());
    }

    @Test
    void fallbackBroadcastsWebPrefixedComponentOnceAndPushesGatewayOnce() {
        UUID sender = UUID.randomUUID();
        WebChatSendOutcome result = service.send(sender, "Alice", "hello web", 777L);
        assertTrue(result.accepted());
        assertEquals("hello web", result.renderedMessage());
        assertEquals(List.of("[Web] Alice: hello web"), broadcasts);
        assertEquals(1, pushes.size(), "exactly one gateway push (no loop, no duplicate)");
        assertEquals(new GatewayPush("WEB", "Alice", "hello web", 777L), pushes.get(0));
    }

    @Test
    void fallbackStripsDecorationsControlsAndTurnsCrLfIntoSpaces() {
        // §x hex sequence, §a, &. codes and a stray control char must all disappear;
        // CR/LF become spaces instead of vanishing or splitting lines.
        String raw = "§x§f§f§0§0§0§0Red &aGreen\r\nnextline";
        WebChatSendOutcome result = service.send(UUID.randomUUID(), "Bob", raw, 1L);
        assertTrue(result.accepted(), result.errorCode());
        assertEquals("Red Green  nextline", result.renderedMessage());
        assertEquals(List.of("[Web] Bob: Red Green  nextline"), broadcasts);
    }

    @Test
    void fallbackTruncatesTo256Chars() {
        String raw = "x".repeat(300);
        WebChatSendOutcome result = service.send(UUID.randomUUID(), "Bob", raw, 1L);
        assertTrue(result.accepted());
        assertEquals(256, result.renderedMessage().length());
        assertEquals(256, WebChatRelayService.sanitizeMessage(raw).length());
    }

    @Test
    void fallbackRejectsEmptyAfterSanitize() {
        WebChatSendOutcome result = service.send(UUID.randomUUID(), "Bob", "§a&c", 1L);
        assertFalse(result.accepted());
        assertEquals("empty_message", result.errorCode());
        assertEquals("", result.renderedMessage());
        assertTrue(broadcasts.isEmpty());
        assertTrue(pushes.isEmpty());
    }

    @Test
    void fallbackRejectsBannedSenderBeforeRateLimit() {
        UUID bad = UUID.randomUUID();
        banned.add(bad);
        WebChatSendOutcome result = service.send(bad, "Bad", "spam", 1L);
        assertFalse(result.accepted());
        assertEquals("sender_banned", result.errorCode());
        assertTrue(broadcasts.isEmpty());
        assertTrue(pushes.isEmpty());
        // Banned attempts must not consume the token bucket.
        banned.remove(bad);
        assertTrue(service.send(bad, "Bad", "legit now", 1L).accepted());
    }

    @Test
    void fallbackRejectsMutedSender() {
        UUID quiet = UUID.randomUUID();
        muted.add(quiet);
        WebChatSendOutcome result = service.send(quiet, "Quiet", "hello?", 1L);
        assertFalse(result.accepted());
        assertEquals("sender_muted", result.errorCode());
        assertTrue(broadcasts.isEmpty());
        assertTrue(pushes.isEmpty());
    }

    @Test
    void fallbackRejectsNullSenderUuidFailClosedAsMuted() {
        // E-P2-08: web-origin senders must be authenticated; a missing UUID cannot be
        // mute/rate-attributed, so it is rejected exactly like a muted sender (after the
        // empty-message check, which keeps its precedence).
        WebChatSendOutcome result = service.send(null, "NoId", "hello?", 1L);
        assertFalse(result.accepted());
        assertEquals("sender_muted", result.errorCode());
        assertEquals("empty_message", service.send(null, "NoId", "§a", 1L).errorCode());
        assertTrue(broadcasts.isEmpty());
        assertTrue(pushes.isEmpty());
        // A normal UUID still works afterwards (the null attempt consumed no bucket).
        assertTrue(service.send(UUID.randomUUID(), "NoId", "hello?", 1L).accepted());
    }

    @Test
    void throwingBanAndMuteProbesIncludingLinkageErrorFailOpenToFallback() {
        // E-P1-05: probes that blow up with LinkageError (absent soft-dependency class) must not
        // tear down the fallback; they read as "not banned / not muted".
        WebChatRelayService throwing = new WebChatRelayService(
                () -> {
                    throw new LinkageError("spi class missing");
                },
                component -> broadcasts.add(PlainTextComponentSerializer.plainText().serialize(component)),
                (source, name, message, ts) -> {
                    pushes.add(new GatewayPush(source, name, message, ts));
                    return true;
                },
                uuid -> {
                    throw new LinkageError("ban class missing");
                },
                uuid -> {
                    throw new IllegalStateException("mute probe broken");
                });
        WebChatSendOutcome result = throwing.send(UUID.randomUUID(), "Alice", "still works", 3L);
        assertTrue(result.accepted(), result.errorCode());
        assertEquals(1, broadcasts.size());
        assertEquals(1, pushes.size());
        assertFalse(throwing.isMutedOrBanned(UUID.randomUUID()));
    }

    @Test
    void fallbackRateLimitBurstThreeThenRefill() {
        UUID sender = UUID.randomUUID();
        long t = 10_000L;
        for (int i = 0; i < 3; i++) {
            assertTrue(service.send(sender, "Alice", "m" + i, t).accepted(), "burst " + i);
        }
        assertEquals("rate_limited", service.send(sender, "Alice", "one too many", t).errorCode());
        assertEquals(3, broadcasts.size());
        assertEquals(3, pushes.size());
        // 2 seconds refill = 1 token (5 per 10s).
        assertTrue(service.send(sender, "Alice", "after refill", t + 2_000L).accepted());
        assertEquals("rate_limited", service.send(sender, "Alice", "still too fast", t + 2_000L).errorCode());
    }

    @Test
    void rateLimitBucketsAreCappedAndIdleBucketsEvicted() {
        long t = 100_000L;
        for (int i = 0; i < WebChatRelayService.MAX_BUCKETS; i++) {
            service.send(UUID.randomUUID(), "Flood", "hi", t);
        }
        assertEquals(WebChatRelayService.MAX_BUCKETS, service.bucketCount());
        // A brand-new sender is fail-closed while the table is full of fresh buckets.
        assertEquals("rate_limited",
                service.send(UUID.randomUUID(), "Flood", "hi", t).errorCode());
        // After two idle windows the stale buckets are evicted and the new sender fits.
        assertTrue(service.send(UUID.randomUUID(), "Flood", "hi", t + 30_000L).accepted());
        assertEquals(1, service.bucketCount(), "idle buckets evicted before inserting the new sender");
    }

    @Test
    void senderNameIsSanitizedAndBlankBecomesQuestionMark() {
        assertEquals("?", WebChatRelayService.sanitizeSenderName("§a"));
        assertEquals("?", WebChatRelayService.sanitizeSenderName(null));
        assertEquals(32, WebChatRelayService.sanitizeSenderName("N".repeat(50)).length());
        service.send(UUID.randomUUID(), "§cBadName", "hi", 1L);
        assertEquals(List.of("[Web] BadName: hi"), broadcasts);
        assertEquals("BadName", pushes.get(0).senderName());
    }

    @Test
    void isMutedOrBannedUnionsBanMuteCheckerAndSpi() {
        UUID sender = UUID.randomUUID();
        assertFalse(service.isMutedOrBanned(sender));
        assertFalse(service.isMutedOrBanned(null));
        muted.add(sender);
        assertTrue(service.isMutedOrBanned(sender), "mute-checker hit");
        muted.clear();
        banned.add(sender);
        assertTrue(service.isMutedOrBanned(sender), "ban-checker hit");
        banned.clear();
        spi = new FakeMapChatBridgePort();
        spi.muted = uuid -> sender.equals(uuid);
        assertTrue(service.isMutedOrBanned(sender), "SPI isMutedForChat hit");
    }

    @Test
    void fallbackBroadcastUsesPlainComponentTextOnly() {
        service.send(UUID.randomUUID(), "Alice", "plain only", 9L);
        assertEquals(1, broadcasts.size());
        String text = broadcasts.get(0);
        assertTrue(text.startsWith("[Web] Alice: "), text);
        assertFalse(text.contains("§"), "no legacy color codes survive into the component");
    }
}
