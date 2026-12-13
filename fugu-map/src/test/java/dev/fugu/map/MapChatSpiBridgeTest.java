package dev.fugu.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.MapChatBridgeSpi;
import dev.fugu.map.chat.LocalChatRelayEvent;
import dev.fugu.map.chat.MapChatBridgePort;
import dev.fugu.map.chat.WebChatSendOutcome;
import dev.fugu.map.gateway.GatewayPayloadCodec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * E-P1-05/E-P1-06 regression: the isolated bridge is the only SPI-touching class; it converts
 * SPI results/events/entries into fugu-map-local types and caches one port per raw service.
 */
class MapChatSpiBridgeTest {

    private static final class StubSpi implements MapChatBridgeSpi {
        String version = "stub-v1";
        List<EmojiMeta> all = List.of(
                new EmojiMeta("12345678901234567", "smile", "smile", false),
                new EmojiMeta("123456789012345678", "wave", "handwave", true));
        Map<UUID, List<EmojiMeta>> usableByUuid = Map.of();
        UUID mutedUuid;
        WebChatSendResult sendResult = WebChatSendResult.ok("spi-rendered");
        final List<ChatRelayListener> chatListeners = new ArrayList<>();
        final List<EmojiCatalogListener> emojiListeners = new ArrayList<>();
        boolean failAddChat;
        boolean failAddEmoji;

        @Override
        public List<EmojiMeta> snapshotAllEmojis() {
            return all;
        }

        @Override
        public List<EmojiMeta> snapshotUsableEmojisFor(UUID mcUuid) {
            return usableByUuid.getOrDefault(mcUuid, List.of());
        }

        @Override
        public String emojiCatalogVersion() {
            return version;
        }

        @Override
        public boolean isMutedForChat(UUID mcUuid) {
            return mcUuid != null && mcUuid.equals(mutedUuid);
        }

        @Override
        public WebChatSendResult sendFromWeb(UUID senderUuid, String senderName, String rawMessage, long nowMs) {
            return sendResult;
        }

        @Override
        public void addChatRelayListener(ChatRelayListener listener) {
            if (failAddChat) {
                throw new IllegalStateException("stub chat registration failure");
            }
            chatListeners.add(listener);
        }

        @Override
        public void removeChatRelayListener(ChatRelayListener listener) {
            chatListeners.remove(listener);
        }

        @Override
        public void addEmojiCatalogListener(EmojiCatalogListener listener) {
            if (failAddEmoji) {
                throw new IllegalStateException("stub emoji registration failure");
            }
            emojiListeners.add(listener);
        }

        @Override
        public void removeEmojiCatalogListener(EmojiCatalogListener listener) {
            emojiListeners.remove(listener);
        }
    }

    @Test
    void resolveCachesOnePortPerRawServiceAndConvertsOutcomes() {
        StubSpi spi = new StubSpi();
        MapChatBridgePort first = MapChatSpiBridge.resolve(spi);
        MapChatBridgePort second = MapChatSpiBridge.resolve(spi);
        assertNotNull(first);
        assertSame(first, second, "same raw service must resolve to the identical cached port");

        WebChatSendOutcome outcome = first.sendFromWeb(UUID.randomUUID(), "Alice", "hi", 42L);
        assertTrue(outcome.accepted());
        assertEquals("spi-rendered", outcome.renderedMessage());
        assertEquals("", outcome.errorCode());

        spi.sendResult = MapChatBridgeSpi.WebChatSendResult.rejected("rate_limited");
        WebChatSendOutcome rejected = first.sendFromWeb(UUID.randomUUID(), "Alice", "spam", 43L);
        assertFalse(rejected.accepted());
        assertEquals("rate_limited", rejected.errorCode());

        UUID muted = UUID.randomUUID();
        spi.mutedUuid = muted;
        assertTrue(first.isMutedForChat(muted));
        assertFalse(first.isMutedForChat(UUID.randomUUID()));
        assertEquals("stub-v1", first.emojiCatalogVersion());
    }

    @Test
    void resolveConvertsEmojiEntriesAndHandlesNullCatalog() {
        StubSpi spi = new StubSpi();
        MapChatBridgePort port = MapChatSpiBridge.resolve(spi);
        List<GatewayPayloadCodec.EmojiEntry> all = port.snapshotAllEmojis();
        assertEquals(2, all.size());
        assertEquals(new GatewayPayloadCodec.EmojiEntry("12345678901234567", "smile", "smile", false), all.get(0));
        assertEquals(new GatewayPayloadCodec.EmojiEntry("123456789012345678", "wave", "handwave", true), all.get(1));

        spi.all = null;
        assertEquals(List.of(), port.snapshotAllEmojis(), "null SPI catalog converts to empty");
        assertEquals(List.of(), port.snapshotUsableEmojisFor(UUID.randomUUID()));
    }

    @Test
    void resolveRejectsNullAndForeignServices() {
        assertNull(MapChatSpiBridge.resolve(null));
        assertNull(MapChatSpiBridge.resolve("not-a-chat-spi"));
        assertNull(MapChatSpiBridge.resolve(new Object()));
    }

    @Test
    void listenerWrappersConvertEventsAndRemoveCleanly() {
        StubSpi spi = new StubSpi();
        MapChatBridgePort port = MapChatSpiBridge.resolve(spi);

        List<LocalChatRelayEvent> chats = new ArrayList<>();
        Consumer<LocalChatRelayEvent> chatListener = chats::add;
        port.addChatRelayListener(chatListener);
        assertEquals(1, spi.chatListeners.size());
        UUID sender = UUID.randomUUID();
        spi.chatListeners.get(0).onChatRelayed(
                new MapChatBridgeSpi.ChatRelayEvent("DISCORD", sender, "Bob", "hello", 777L));
        assertEquals(1, chats.size());
        assertEquals(new LocalChatRelayEvent("DISCORD", sender, "Bob", "hello", 777L), chats.get(0));

        port.removeChatRelayListener(chatListener);
        assertEquals(0, spi.chatListeners.size(), "removal must unregister the exact wrapper");

        List<String> catalogs = new ArrayList<>();
        BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>> emojiListener = (version, entries) ->
                catalogs.add(version + ":" + entries.size() + ":" + entries.get(0).name());
        port.addEmojiCatalogListener(emojiListener);
        assertEquals(1, spi.emojiListeners.size());
        spi.emojiListeners.get(0).onEmojiCatalogUpdated("v9", spi.all);
        assertEquals(List.of("v9:2:smile"), catalogs);

        port.removeEmojiCatalogListener(emojiListener);
        assertEquals(0, spi.emojiListeners.size());
    }

    @Test
    void duplicateListenerRegistrationIsIdempotent() {
        // Round 2 P2: registering the exact same listener instance twice must register the
        // wrapper with the SPI only once (no duplicate delivery path).
        StubSpi spi = new StubSpi();
        MapChatBridgePort port = MapChatSpiBridge.resolve(spi);

        List<LocalChatRelayEvent> chats = new ArrayList<>();
        Consumer<LocalChatRelayEvent> chatListener = chats::add;
        port.addChatRelayListener(chatListener);
        port.addChatRelayListener(chatListener);
        port.addChatRelayListener(chatListener);
        assertEquals(1, spi.chatListeners.size(), "duplicate chat registration must be a no-op");

        BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>> emojiListener = (version, entries) -> {
        };
        port.addEmojiCatalogListener(emojiListener);
        port.addEmojiCatalogListener(emojiListener);
        assertEquals(1, spi.emojiListeners.size(), "duplicate emoji registration must be a no-op");

        // After removal the same instance can be registered again (exactly once more).
        port.removeChatRelayListener(chatListener);
        port.addChatRelayListener(chatListener);
        assertEquals(1, spi.chatListeners.size());
    }

    @Test
    void failedListenerRegistrationLeavesNoWrapperResidue() {
        // Round 2 P2: when spi.add*Listener throws, no wrapper may remain remembered —
        // removal stays a clean no-op and a retry after recovery registers exactly once.
        StubSpi spi = new StubSpi();
        MapChatBridgePort port = MapChatSpiBridge.resolve(spi);

        List<LocalChatRelayEvent> chats = new ArrayList<>();
        Consumer<LocalChatRelayEvent> chatListener = chats::add;
        spi.failAddChat = true;
        assertThrows(IllegalStateException.class, () -> port.addChatRelayListener(chatListener));
        assertEquals(0, spi.chatListeners.size());
        port.removeChatRelayListener(chatListener); // must not throw or touch the SPI list
        assertEquals(0, spi.chatListeners.size());
        spi.failAddChat = false;
        port.addChatRelayListener(chatListener);
        assertEquals(1, spi.chatListeners.size(), "retry after failure registers exactly once");
        port.addChatRelayListener(chatListener);
        assertEquals(1, spi.chatListeners.size(), "post-recovery duplicate stays idempotent");

        BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>> emojiListener = (version, entries) -> {
        };
        spi.failAddEmoji = true;
        assertThrows(IllegalStateException.class, () -> port.addEmojiCatalogListener(emojiListener));
        assertEquals(0, spi.emojiListeners.size());
        port.removeEmojiCatalogListener(emojiListener);
        spi.failAddEmoji = false;
        port.addEmojiCatalogListener(emojiListener);
        assertEquals(1, spi.emojiListeners.size(), "emoji retry after failure registers exactly once");
    }
}
