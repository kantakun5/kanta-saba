package dev.fugu.discord.hub.eventlog;

import dev.fugu.discord.hub.chat.JdaEmojiCatalogLoader;
import java.util.Optional;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Immutable configuration for routing server lifecycle and player events to a dedicated Discord
 * TextChannel separate from the bidirectional text chat channel.
 */
public record EventLogConfig(
        String channelId,
        boolean joinEnabled,
        boolean firstJoinEnabled,
        boolean leaveEnabled,
        boolean deathEnabled,
        boolean achievementEnabled,
        boolean serverLifecycleEnabled) {

    public static final String KEY_CHANNEL_ID = "event-log-channel-id";
    public static final String KEY_JOIN = "event-log-join";
    public static final String KEY_FIRST_JOIN = "event-log-first-join";
    public static final String KEY_LEAVE = "event-log-leave";
    public static final String KEY_DEATH = "event-log-death";
    public static final String KEY_ACHIEVEMENT = "event-log-achievement";
    public static final String KEY_SERVER_LIFECYCLE = "event-log-server-lifecycle";

    public EventLogConfig {
        channelId = channelId == null ? "" : channelId.strip();
    }

    public static EventLogConfig disabled() {
        return new EventLogConfig("", true, true, true, true, true, true);
    }

    public static EventLogConfig fromSection(ConfigurationSection section) {
        if (section == null) {
            return disabled();
        }
        String rawChannelId = section.getString(KEY_CHANNEL_ID, "");
        return new EventLogConfig(
                rawChannelId == null ? "" : rawChannelId.strip(),
                section.getBoolean(KEY_JOIN, true),
                section.getBoolean(KEY_FIRST_JOIN, true),
                section.getBoolean(KEY_LEAVE, true),
                section.getBoolean(KEY_DEATH, true),
                section.getBoolean(KEY_ACHIEVEMENT, true),
                section.getBoolean(KEY_SERVER_LIFECYCLE, true));
    }

    /** True when event-log-channel-id is non-blank (even if malformed). */
    public boolean configured() {
        return !channelId.isEmpty();
    }

    /** True when event-log-channel-id is a valid 17-20 digit unsigned 64-bit Discord snowflake. */
    public boolean validSnowflake() {
        return configured() && JdaEmojiCatalogLoader.isValidGuildSnowflake(channelId);
    }

    /** True when delivery to the dedicated event-log channel is permitted. */
    public boolean active() {
        return validSnowflake();
    }

    /**
     * Returns true if {@code kind} should be delivered to the dedicated event-log channel.
     * Malformed channel IDs fail closed (returns false).
     */
    public boolean enabled(EventLogMessage.EventKind kind) {
        if (!active() || kind == null) {
            return false;
        }
        return flagEnabled(kind);
    }

    /**
     * Returns true if DiscordSRV's default post to the chat channel should be suppressed for
     * {@code kind}. Even when {@code event-log-channel-id} is malformed, suppression stays active
     * so events never fall back to the text chat channel (fail-closed).
     */
    public boolean shouldSuppressDiscordSrv(EventLogMessage.EventKind kind) {
        if (!configured() || kind == null) {
            return false;
        }
        return flagEnabled(kind);
    }

    private boolean flagEnabled(EventLogMessage.EventKind kind) {
        return switch (kind) {
            case JOIN -> joinEnabled;
            case FIRST_JOIN -> firstJoinEnabled;
            case LEAVE -> leaveEnabled;
            case DEATH -> deathEnabled;
            case ACHIEVEMENT -> achievementEnabled;
            case SERVER_STARTUP, SERVER_SHUTDOWN -> serverLifecycleEnabled;
        };
    }

    /** Returns a zero-leak warning message if channelId is non-blank and malformed. */
    public Optional<String> malformedWarning() {
        if (configured() && !validSnowflake()) {
            return Optional.of(
                    "event-log-channel-id is malformed; Discord event log channel disabled (fail-closed)");
        }
        return Optional.empty();
    }

    /** Redacts raw channelId so accidental logging never exposes Discord snowflakes. */
    @Override
    public String toString() {
        return "EventLogConfig[configured="
                + configured()
                + ", validSnowflake="
                + validSnowflake()
                + ", join="
                + joinEnabled
                + ", firstJoin="
                + firstJoinEnabled
                + ", leave="
                + leaveEnabled
                + ", death="
                + deathEnabled
                + ", achievement="
                + achievementEnabled
                + ", serverLifecycle="
                + serverLifecycleEnabled
                + "]";
    }
}
