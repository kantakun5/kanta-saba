package dev.fugu.map.chat;

import dev.fugu.map.gateway.GatewayPayloadCodec;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Local port onto the optional DiscordHub chat/emoji bridge (B-242e Round 1).
 *
 * <p>Every type in this interface is owned by {@code fugu-map} (no soft-dependency SPI types), so
 * {@link WebChatRelayService}, {@code McChatFallbackListener}, the gateway RPC layer and the
 * whisper service can reference a {@code Supplier<MapChatBridgePort>} and keep working (fail-closed
 * fallback) when the SPI class itself is absent. The sole implementation that touches the SPI
 * lives in the plugin's isolated bridge helper, which is only loaded after an explicit
 * class-presence check. A {@code null} port from the supplier means "bridge unavailable or not
 * yet listener-attached" and must trigger the fallback paths.
 */
public interface MapChatBridgePort {

    /** Web-origin chat send; the implementation owns emoji-permission and Discord delivery. */
    WebChatSendOutcome sendFromWeb(UUID senderUuid, String senderName, String rawMessage, long nowMs);

    boolean isMutedForChat(UUID mcUuid);

    String emojiCatalogVersion();

    List<GatewayPayloadCodec.EmojiEntry> snapshotAllEmojis();

    List<GatewayPayloadCodec.EmojiEntry> snapshotUsableEmojisFor(UUID mcUuid);

    void addChatRelayListener(Consumer<LocalChatRelayEvent> listener);

    void removeChatRelayListener(Consumer<LocalChatRelayEvent> listener);

    void addEmojiCatalogListener(BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>> listener);

    void removeEmojiCatalogListener(BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>> listener);
}
