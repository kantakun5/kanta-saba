package dev.fugu.discord.hub.eventlog;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/** Transport abstraction for delivering event logs to a dedicated Discord TextChannel. */
public interface EventLogSender {

    enum ChannelState {
        READY,
        JDA_NOT_READY,
        CHANNEL_NOT_FOUND,
        CANNOT_TALK,
        UNAVAILABLE
    }

    /** Inspects the exact target channel without ever falling back to another channel. */
    ChannelState checkChannel(String channelId);

    /**
     * Queues a message asynchronously to the exact {@code channelId} with allowedMentions disabled.
     *
     * @return true if the send was queued, false if fail-closed skipped before queuing
     */
    boolean sendAsync(
            String channelId,
            EventLogMessage message,
            Runnable onSuccess,
            Consumer<String> onFailure);

    /**
     * Sends a message synchronously with a strict upper bound of {@code timeoutMs} milliseconds.
     * Used for server shutdown notification during {@code onDisable}.
     */
    boolean sendBlocking(String channelId, EventLogMessage message, long timeoutMs);

    /** Resolves a safe http(s) player avatar URL if available. */
    Optional<String> resolveAvatarUrl(String playerName, UUID playerUuid);

    /**
     * Inspects DiscordSRV's active message settings to detect keys that would still post duplicate
     * notifications to the text chat channel. Returns config key names only (never channel IDs).
     */
    List<String> detectDuplicateDiscordSrvSettings(EventLogConfig config);
}
