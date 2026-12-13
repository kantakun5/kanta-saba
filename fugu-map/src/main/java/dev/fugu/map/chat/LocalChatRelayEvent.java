package dev.fugu.map.chat;

import java.util.UUID;

/**
 * Local (fugu-map-owned) chat-relay event delivered to the plugin's gateway push listener.
 * Independent of the optional DiscordHub chat SPI type (see {@link WebChatSendOutcome}); the
 * isolated bridge converts SPI relay events into this record.
 */
public record LocalChatRelayEvent(String source, UUID senderUuid, String senderName, String message,
        long timestampMs) {
    public LocalChatRelayEvent {
        source = source == null || source.isBlank() ? "MC" : source;
        senderName = senderName == null ? "" : senderName;
        message = message == null ? "" : message;
    }
}
