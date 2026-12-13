package dev.fugu.api.map;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Bidirectional map web-chat bridge SPI (pure Java, no Paper/Bukkit/JDA types).
 *
 * <p>Implemented by {@code FuguDiscordHub} so {@code FuguMap} can relay Minecraft/Discord chat to
 * the web map, query the guild emoji catalog, and accept web-originated chat without a hard
 * dependency on the Discord hub.
 */
public interface MapChatBridgeSpi {
    Pattern EMOJI_ID_PATTERN = Pattern.compile("^\\d{17,20}$");
    Pattern EMOJI_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{2,32}$");

    String SOURCE_MC = "MC";
    String SOURCE_DISCORD = "DISCORD";
    String SOURCE_WEB = "WEB";

    record EmojiMeta(String id, String name, String alias, boolean animated) {
        public EmojiMeta {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            if (!EMOJI_ID_PATTERN.matcher(id).matches()) {
                throw new IllegalArgumentException("invalid emoji id");
            }
            if (!EMOJI_NAME_PATTERN.matcher(name).matches()) {
                throw new IllegalArgumentException("invalid emoji name");
            }
            alias = (alias == null || alias.isBlank()) ? name : alias;
            if (!EMOJI_NAME_PATTERN.matcher(alias).matches()) {
                throw new IllegalArgumentException("invalid emoji alias");
            }
        }
    }

    record ChatRelayEvent(
            String source, UUID senderUuid, String senderName, String message, long timestampMs) {
        public ChatRelayEvent {
            source = (source == null || source.isBlank()) ? SOURCE_MC : source;
            senderName = senderName == null ? "" : senderName;
            message = message == null ? "" : message;
        }
    }

    record WebChatSendResult(boolean accepted, String errorCode, String renderedMessage) {
        public WebChatSendResult {
            errorCode = errorCode == null ? "" : errorCode;
            renderedMessage = renderedMessage == null ? "" : renderedMessage;
        }

        public static WebChatSendResult ok(String renderedMessage) {
            return new WebChatSendResult(true, "", renderedMessage);
        }

        public static WebChatSendResult rejected(String errorCode) {
            return new WebChatSendResult(
                    false,
                    errorCode == null || errorCode.isBlank() ? "chat_rejected" : errorCode,
                    "");
        }
    }

    @FunctionalInterface
    interface ChatRelayListener {
        void onChatRelayed(ChatRelayEvent event);
    }

    @FunctionalInterface
    interface EmojiCatalogListener {
        void onEmojiCatalogUpdated(String catalogVersion, List<EmojiMeta> entries);
    }

    List<EmojiMeta> snapshotAllEmojis();

    List<EmojiMeta> snapshotUsableEmojisFor(UUID mcUuid);

    String emojiCatalogVersion();

    boolean isMutedForChat(UUID mcUuid);

    WebChatSendResult sendFromWeb(UUID senderUuid, String senderName, String rawMessage, long nowMs);

    void addChatRelayListener(ChatRelayListener listener);

    void removeChatRelayListener(ChatRelayListener listener);

    void addEmojiCatalogListener(EmojiCatalogListener listener);

    void removeEmojiCatalogListener(EmojiCatalogListener listener);
}
