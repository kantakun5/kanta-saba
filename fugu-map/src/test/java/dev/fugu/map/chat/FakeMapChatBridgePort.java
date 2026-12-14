package dev.fugu.map.chat;

import dev.fugu.map.gateway.GatewayPayloadCodec;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** In-memory {@link MapChatBridgePort} stub for {@code fugu-map} unit tests (B-242e). */
public final class FakeMapChatBridgePort implements MapChatBridgePort {

    public String version = "v1";
    public List<GatewayPayloadCodec.EmojiEntry> all = List.of();
    public List<GatewayPayloadCodec.EmojiEntry> usableForNull;
    public Map<UUID, List<GatewayPayloadCodec.EmojiEntry>> usableByUuid = Map.of();
    public Predicate<UUID> muted = uuid -> false;
    public WebChatSendOutcome sendResult;
    public int sendCalls;
    public UUID lastSenderUuid;
    public String lastSenderName;
    public String lastRawMessage;
    public long lastNowMs = -1L;
    public int usableCalls;
    public UUID lastViewerUuid;
    public boolean lastViewerUuidSet;

    private final List<Consumer<LocalChatRelayEvent>> chatListeners = new CopyOnWriteArrayList<>();
    private final List<BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>>> emojiListeners =
            new CopyOnWriteArrayList<>();

    public FakeMapChatBridgePort() {
    }

    public FakeMapChatBridgePort(String version, List<GatewayPayloadCodec.EmojiEntry> all) {
        this.version = version;
        this.all = all;
    }

    @Override
    public WebChatSendOutcome sendFromWeb(UUID senderUuid, String senderName, String rawMessage, long nowMs) {
        sendCalls++;
        lastSenderUuid = senderUuid;
        lastSenderName = senderName;
        lastRawMessage = rawMessage;
        lastNowMs = nowMs;
        return sendResult != null ? sendResult : WebChatSendOutcome.ok(rawMessage == null ? "" : rawMessage);
    }

    @Override
    public boolean isMutedForChat(UUID mcUuid) {
        return mcUuid != null && muted != null && muted.test(mcUuid);
    }

    @Override
    public String emojiCatalogVersion() {
        return version;
    }

    @Override
    public List<GatewayPayloadCodec.EmojiEntry> snapshotAllEmojis() {
        return all == null ? List.of() : List.copyOf(all);
    }

    @Override
    public List<GatewayPayloadCodec.EmojiEntry> snapshotUsableEmojisFor(UUID mcUuid) {
        usableCalls++;
        lastViewerUuid = mcUuid;
        lastViewerUuidSet = true;
        if (mcUuid != null && usableByUuid != null && usableByUuid.containsKey(mcUuid)) {
            List<GatewayPayloadCodec.EmojiEntry> usable = usableByUuid.get(mcUuid);
            return usable == null ? List.of() : List.copyOf(usable);
        }
        return usableForNull == null ? List.of() : List.copyOf(usableForNull);
    }

    @Override
    public void addChatRelayListener(Consumer<LocalChatRelayEvent> listener) {
        if (listener != null) {
            chatListeners.add(listener);
        }
    }

    @Override
    public void removeChatRelayListener(Consumer<LocalChatRelayEvent> listener) {
        chatListeners.remove(listener);
    }

    @Override
    public void addEmojiCatalogListener(BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>> listener) {
        if (listener != null) {
            emojiListeners.add(listener);
        }
    }

    @Override
    public void removeEmojiCatalogListener(BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>> listener) {
        emojiListeners.remove(listener);
    }

    public int chatListenerCount() {
        return chatListeners.size();
    }

    public int emojiListenerCount() {
        return emojiListeners.size();
    }

    public void fireChat(LocalChatRelayEvent event) {
        for (Consumer<LocalChatRelayEvent> listener : chatListeners) {
            listener.accept(event);
        }
    }

    public void fireEmojiCatalog(String catalogVersion, List<GatewayPayloadCodec.EmojiEntry> entries) {
        for (BiConsumer<String, List<GatewayPayloadCodec.EmojiEntry>> listener : emojiListeners) {
            listener.accept(catalogVersion, entries);
        }
    }
}
