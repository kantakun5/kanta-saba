package dev.fugu.map;

import dev.fugu.api.map.MapChatBridgeSpi;
import dev.fugu.map.chat.LocalChatRelayEvent;
import dev.fugu.map.chat.MapChatBridgePort;
import dev.fugu.map.chat.WebChatSendOutcome;
import dev.fugu.map.gateway.GatewayPayloadCodec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Isolated bridge to the optional DiscordHub chat SPI (B-242e Round 1, E-P1-05/E-P1-06).
 *
 * <p>This is the <b>only</b> production class in {@code fugu-map} that references
 * {@code dev.fugu.api.map.MapChatBridgeSpi}. Callers must never load this class unless the SPI
 * class is known present (the plugin checks with
 * {@code Class.forName("dev.fugu.api.map.MapChatBridgeSpi", false, loader)} first and catches
 * {@code RuntimeException | LinkageError}), so an old {@code FuguCore} jar without the SPI cannot
 * break plugin startup, the web-chat fallback, or whisper mute checks.
 *
 * <p>Instances are cached per raw SPI service instance (weak map), so resolving the currently
 * registered service repeatedly returns the identical port object — the plugin relies on that
 * identity to prove its listener-attached port is still the ServicesManager-latest one.
 */
final class MapChatSpiBridge implements MapChatBridgePort {

    private static final Object CACHE_LOCK = new Object();
    // Plain WeakHashMap guarded by CACHE_LOCK; values are weak so the bridge -> SPI (key)
    // strong field cannot keep the entry (and itself) alive through the value.
    private static final Map<Object, WeakReference<MapChatSpiBridge>> CACHE = new WeakHashMap<>();

    private final MapChatBridgeSpi spi;
    private final Map<Consumer<LocalChatRelayEvent>, MapChatBridgeSpi.ChatRelayListener> chatWrappers =
            Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>>,
            MapChatBridgeSpi.EmojiCatalogListener> emojiWrappers =
            Collections.synchronizedMap(new IdentityHashMap<>());

    private MapChatSpiBridge(MapChatBridgeSpi spi) {
        this.spi = spi;
    }

    /**
     * Wraps a raw ServicesManager service object, or returns {@code null} when it is absent or
     * is not a chat-SPI instance. Repeated calls for the same raw instance return the identical
     * bridge while it is strongly reachable (cached as a weak value so an unreferenced bridge
     * and its SPI key can be collected together).
     */
    static MapChatBridgePort resolve(Object rawService) {
        if (rawService == null) {
            return null;
        }
        synchronized (CACHE_LOCK) {
            WeakReference<MapChatSpiBridge> ref = CACHE.get(rawService);
            MapChatSpiBridge cached = ref == null ? null : ref.get();
            if (cached != null) {
                return cached;
            }
            if (!(rawService instanceof MapChatBridgeSpi spi)) {
                if (ref != null) {
                    CACHE.remove(rawService); // purge the cleared stale entry
                }
                return null;
            }
            MapChatSpiBridge created = new MapChatSpiBridge(spi);
            CACHE.put(rawService, new WeakReference<>(created));
            return created;
        }
    }

    @Override
    public WebChatSendOutcome sendFromWeb(UUID senderUuid, String senderName, String rawMessage, long nowMs) {
        MapChatBridgeSpi.WebChatSendResult result = spi.sendFromWeb(senderUuid, senderName, rawMessage, nowMs);
        if (result == null) {
            return WebChatSendOutcome.rejected("chat_unavailable");
        }
        return new WebChatSendOutcome(result.accepted(), result.errorCode(), result.renderedMessage());
    }

    @Override
    public boolean isMutedForChat(UUID mcUuid) {
        return spi.isMutedForChat(mcUuid);
    }

    @Override
    public String emojiCatalogVersion() {
        return spi.emojiCatalogVersion();
    }

    @Override
    public List<GatewayPayloadCodec.EmojiEntry> snapshotAllEmojis() {
        return toLocalEntries(spi.snapshotAllEmojis());
    }

    @Override
    public List<GatewayPayloadCodec.EmojiEntry> snapshotUsableEmojisFor(UUID mcUuid) {
        return toLocalEntries(spi.snapshotUsableEmojisFor(mcUuid));
    }

    @Override
    public void addChatRelayListener(Consumer<LocalChatRelayEvent> listener) {
        if (listener == null) {
            return;
        }
        synchronized (chatWrappers) {
            if (chatWrappers.containsKey(listener)) {
                return; // idempotent: this exact listener instance is already registered
            }
            MapChatBridgeSpi.ChatRelayListener wrapper = event -> {
                if (event != null) {
                    listener.accept(toLocalEvent(event));
                }
            };
            // Register first, remember second: if the SPI rejects the registration the
            // exception propagates with no stale wrapper left behind (retry stays possible).
            spi.addChatRelayListener(wrapper);
            chatWrappers.put(listener, wrapper);
        }
    }

    @Override
    public void removeChatRelayListener(Consumer<LocalChatRelayEvent> listener) {
        if (listener == null) {
            return;
        }
        MapChatBridgeSpi.ChatRelayListener wrapper;
        synchronized (chatWrappers) {
            wrapper = chatWrappers.remove(listener);
        }
        if (wrapper != null) {
            spi.removeChatRelayListener(wrapper);
        }
    }

    @Override
    public void addEmojiCatalogListener(BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>> listener) {
        if (listener == null) {
            return;
        }
        synchronized (emojiWrappers) {
            if (emojiWrappers.containsKey(listener)) {
                return; // idempotent: this exact listener instance is already registered
            }
            MapChatBridgeSpi.EmojiCatalogListener wrapper = (version, entries) ->
                    listener.accept(version, toLocalEntries(entries));
            spi.addEmojiCatalogListener(wrapper);
            emojiWrappers.put(listener, wrapper);
        }
    }

    @Override
    public void removeEmojiCatalogListener(BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>> listener) {
        if (listener == null) {
            return;
        }
        MapChatBridgeSpi.EmojiCatalogListener wrapper;
        synchronized (emojiWrappers) {
            wrapper = emojiWrappers.remove(listener);
        }
        if (wrapper != null) {
            spi.removeEmojiCatalogListener(wrapper);
        }
    }

    static LocalChatRelayEvent toLocalEvent(MapChatBridgeSpi.ChatRelayEvent event) {
        return new LocalChatRelayEvent(event.source(), event.senderUuid(), event.senderName(),
                event.message(), event.timestampMs());
    }

    static List<GatewayPayloadCodec.EmojiEntry> toLocalEntries(List<MapChatBridgeSpi.EmojiMeta> entries) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        List<GatewayPayloadCodec.EmojiEntry> out = new ArrayList<>(entries.size());
        for (MapChatBridgeSpi.EmojiMeta entry : entries) {
            if (entry != null) {
                out.add(new GatewayPayloadCodec.EmojiEntry(entry.id(), entry.name(), entry.alias(),
                        entry.animated()));
            }
        }
        return List.copyOf(out);
    }
}
