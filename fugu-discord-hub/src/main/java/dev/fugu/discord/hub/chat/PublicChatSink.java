package dev.fugu.discord.hub.chat;

/** Receives a public chat line already accepted by {@link PublicChat#keep}. */
@FunctionalInterface
public interface PublicChatSink {
    PublicChatSink NONE = (source, sender, message, epochMillis) -> {};

    void accept(String source, String sender, String message, long epochMillis);
}
