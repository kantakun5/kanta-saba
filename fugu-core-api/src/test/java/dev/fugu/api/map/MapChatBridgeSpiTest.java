package dev.fugu.api.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MapChatBridgeSpiTest {
    private static final String VALID_ID = "123456789012345678";
    private static final UUID MC = UUID.fromString("00000000-0000-0000-0000-000000000042");

    @Test
    void constantsAndPatternsMatchWireContract() {
        assertEquals("MC", MapChatBridgeSpi.SOURCE_MC);
        assertEquals("DISCORD", MapChatBridgeSpi.SOURCE_DISCORD);
        assertEquals("WEB", MapChatBridgeSpi.SOURCE_WEB);
        assertTrue(MapChatBridgeSpi.EMOJI_ID_PATTERN.matcher("12345678901234567").matches());
        assertTrue(MapChatBridgeSpi.EMOJI_ID_PATTERN.matcher("12345678901234567890").matches());
        assertFalse(MapChatBridgeSpi.EMOJI_ID_PATTERN.matcher("1234567890123456").matches());
        assertFalse(MapChatBridgeSpi.EMOJI_ID_PATTERN.matcher("123456789012345678901").matches());
        assertFalse(MapChatBridgeSpi.EMOJI_ID_PATTERN.matcher("12345678901234567a").matches());
        assertTrue(MapChatBridgeSpi.EMOJI_NAME_PATTERN.matcher("ab").matches());
        assertTrue(MapChatBridgeSpi.EMOJI_NAME_PATTERN.matcher("Blob_2").matches());
        assertFalse(MapChatBridgeSpi.EMOJI_NAME_PATTERN.matcher("a").matches());
        assertFalse(MapChatBridgeSpi.EMOJI_NAME_PATTERN.matcher("bad-name").matches());
        assertFalse(MapChatBridgeSpi.EMOJI_NAME_PATTERN.matcher("a".repeat(33)).matches());
    }

    @Test
    void emojiMetaAcceptsValidAndDefaultsBlankAliasToName() {
        MapChatBridgeSpi.EmojiMeta meta =
                new MapChatBridgeSpi.EmojiMeta(VALID_ID, "blob", null, false);
        assertEquals(VALID_ID, meta.id());
        assertEquals("blob", meta.name());
        assertEquals("blob", meta.alias());
        assertFalse(meta.animated());

        MapChatBridgeSpi.EmojiMeta blankAlias =
                new MapChatBridgeSpi.EmojiMeta(VALID_ID, "blob", "  ", true);
        assertEquals("blob", blankAlias.alias());
        assertTrue(blankAlias.animated());

        MapChatBridgeSpi.EmojiMeta aliased =
                new MapChatBridgeSpi.EmojiMeta(VALID_ID, "blob", "blob_2", false);
        assertEquals("blob_2", aliased.alias());
    }

    @Test
    void emojiMetaRejectsInvalidIdNameAndAlias() {
        assertThrows(
                NullPointerException.class,
                () -> new MapChatBridgeSpi.EmojiMeta(null, "blob", "blob", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new MapChatBridgeSpi.EmojiMeta("not-a-snowflake", "blob", "blob", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new MapChatBridgeSpi.EmojiMeta("1234567890123456", "blob", "blob", false));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new MapChatBridgeSpi.EmojiMeta(
                                "123456789012345678901", "blob", "blob", false));
        assertThrows(
                NullPointerException.class,
                () -> new MapChatBridgeSpi.EmojiMeta(VALID_ID, null, "blob", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new MapChatBridgeSpi.EmojiMeta(VALID_ID, "a", "a", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new MapChatBridgeSpi.EmojiMeta(VALID_ID, "bad-name", "bad-name", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new MapChatBridgeSpi.EmojiMeta(VALID_ID, "a".repeat(33), "blob", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new MapChatBridgeSpi.EmojiMeta(VALID_ID, "blob", "bad alias", false));
        assertThrows(
                IllegalArgumentException.class,
                () -> new MapChatBridgeSpi.EmojiMeta(VALID_ID, "blob", "x", false));
    }

    @Test
    void chatRelayEventToleratesNulls() {
        MapChatBridgeSpi.ChatRelayEvent nulls =
                new MapChatBridgeSpi.ChatRelayEvent(null, null, null, null, 123L);
        assertEquals(MapChatBridgeSpi.SOURCE_MC, nulls.source());
        assertNull(nulls.senderUuid());
        assertEquals("", nulls.senderName());
        assertEquals("", nulls.message());
        assertEquals(123L, nulls.timestampMs());

        MapChatBridgeSpi.ChatRelayEvent blankSource =
                new MapChatBridgeSpi.ChatRelayEvent("  ", MC, "Steve", "hi", 7L);
        assertEquals(MapChatBridgeSpi.SOURCE_MC, blankSource.source());
        assertEquals(MC, blankSource.senderUuid());
        assertEquals("Steve", blankSource.senderName());
        assertEquals("hi", blankSource.message());

        MapChatBridgeSpi.ChatRelayEvent web =
                new MapChatBridgeSpi.ChatRelayEvent(
                        MapChatBridgeSpi.SOURCE_WEB, MC, "Steve", "yo", 9L);
        assertEquals(MapChatBridgeSpi.SOURCE_WEB, web.source());
    }

    @Test
    void webChatSendResultFactories() {
        MapChatBridgeSpi.WebChatSendResult ok = MapChatBridgeSpi.WebChatSendResult.ok("hello");
        assertTrue(ok.accepted());
        assertEquals("", ok.errorCode());
        assertEquals("hello", ok.renderedMessage());

        MapChatBridgeSpi.WebChatSendResult okNull = MapChatBridgeSpi.WebChatSendResult.ok(null);
        assertTrue(okNull.accepted());
        assertEquals("", okNull.renderedMessage());

        MapChatBridgeSpi.WebChatSendResult rejected =
                MapChatBridgeSpi.WebChatSendResult.rejected("rate_limited");
        assertFalse(rejected.accepted());
        assertEquals("rate_limited", rejected.errorCode());
        assertEquals("", rejected.renderedMessage());

        assertEquals(
                "chat_rejected", MapChatBridgeSpi.WebChatSendResult.rejected(null).errorCode());
        assertEquals(
                "chat_rejected", MapChatBridgeSpi.WebChatSendResult.rejected(" ").errorCode());

        MapChatBridgeSpi.WebChatSendResult direct =
                new MapChatBridgeSpi.WebChatSendResult(true, null, null);
        assertEquals("", direct.errorCode());
        assertEquals("", direct.renderedMessage());
    }

    @Test
    void listenersAreFunctionalAndSpiStubIsUsable() {
        AtomicInteger relayCalls = new AtomicInteger();
        List<String> versions = new ArrayList<>();
        MapChatBridgeSpi.ChatRelayListener relay =
                event -> {
                    relayCalls.incrementAndGet();
                    versions.add(event.source());
                };
        relay.onChatRelayed(
                new MapChatBridgeSpi.ChatRelayEvent(
                        MapChatBridgeSpi.SOURCE_DISCORD, null, "alice", "hey", 1L));
        assertEquals(1, relayCalls.get());
        assertEquals(List.of("DISCORD"), versions);

        AtomicInteger catalogCalls = new AtomicInteger();
        MapChatBridgeSpi.EmojiCatalogListener catalogListener =
                (version, entries) -> {
                    catalogCalls.incrementAndGet();
                    assertEquals("v1", version);
                    assertEquals(1, entries.size());
                };
        catalogListener.onEmojiCatalogUpdated(
                "v1", List.of(new MapChatBridgeSpi.EmojiMeta(VALID_ID, "blob", null, false)));
        assertEquals(1, catalogCalls.get());

        MapChatBridgeSpi spi =
                new MapChatBridgeSpi() {
                    @Override
                    public List<MapChatBridgeSpi.EmojiMeta> snapshotAllEmojis() {
                        return List.of();
                    }

                    @Override
                    public List<MapChatBridgeSpi.EmojiMeta> snapshotUsableEmojisFor(UUID mcUuid) {
                        return List.of();
                    }

                    @Override
                    public String emojiCatalogVersion() {
                        return "empty";
                    }

                    @Override
                    public boolean isMutedForChat(UUID mcUuid) {
                        return false;
                    }

                    @Override
                    public MapChatBridgeSpi.WebChatSendResult sendFromWeb(
                            UUID senderUuid, String senderName, String rawMessage, long nowMs) {
                        return MapChatBridgeSpi.WebChatSendResult.ok(rawMessage);
                    }

                    @Override
                    public void addChatRelayListener(ChatRelayListener listener) {}

                    @Override
                    public void removeChatRelayListener(ChatRelayListener listener) {}

                    @Override
                    public void addEmojiCatalogListener(EmojiCatalogListener listener) {}

                    @Override
                    public void removeEmojiCatalogListener(EmojiCatalogListener listener) {}
                };
        assertEquals(List.of(), spi.snapshotAllEmojis());
        assertEquals(List.of(), spi.snapshotUsableEmojisFor(MC));
        assertEquals("empty", spi.emojiCatalogVersion());
        assertFalse(spi.isMutedForChat(MC));
        assertTrue(spi.sendFromWeb(MC, "Steve", "hi", 1L).accepted());
        spi.addChatRelayListener(relay);
        spi.removeChatRelayListener(relay);
        spi.addEmojiCatalogListener(catalogListener);
        spi.removeEmojiCatalogListener(catalogListener);
    }
}
