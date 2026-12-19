package dev.fugu.discord.hub.eventlog;

import dev.fugu.discord.hub.chat.JdaEmojiCatalogLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Immutable configuration for routing server lifecycle and player events to a dedicated Discord
 * TextChannel separate from the bidirectional text chat channel.
 *
 * <p>An optional per-kind channel overrides the base {@code event-log-channel-id} for its kind
 * group only when it is blank. A non-blank per-kind value is authoritative for that group: when it
 * is malformed the group fails closed (no delivery and no fallback to the base channel). Only a
 * blank per-kind value may resolve to the base channel, and only when the base value itself is a
 * valid snowflake.
 */
public record EventLogConfig(
        String channelId,
        boolean joinEnabled,
        boolean firstJoinEnabled,
        boolean leaveEnabled,
        boolean deathEnabled,
        boolean achievementEnabled,
        boolean serverLifecycleEnabled,
        String joinChannelId,
        String deathChannelId,
        String achievementChannelId,
        String lifecycleChannelId) {

    public static final String KEY_CHANNEL_ID = "event-log-channel-id";
    public static final String KEY_JOIN = "event-log-join";
    public static final String KEY_FIRST_JOIN = "event-log-first-join";
    public static final String KEY_LEAVE = "event-log-leave";
    public static final String KEY_DEATH = "event-log-death";
    public static final String KEY_ACHIEVEMENT = "event-log-achievement";
    public static final String KEY_SERVER_LIFECYCLE = "event-log-server-lifecycle";
    public static final String KEY_CHANNEL_JOIN_ID = "event-log-channel-join-id";
    public static final String KEY_CHANNEL_DEATH_ID = "event-log-channel-death-id";
    public static final String KEY_CHANNEL_ACHIEVEMENT_ID = "event-log-channel-achievement-id";
    public static final String KEY_CHANNEL_LIFECYCLE_ID = "event-log-channel-lifecycle-id";

    public EventLogConfig {
        channelId = channelId == null ? "" : channelId.strip();
        joinChannelId = joinChannelId == null ? "" : joinChannelId.strip();
        deathChannelId = deathChannelId == null ? "" : deathChannelId.strip();
        achievementChannelId = achievementChannelId == null ? "" : achievementChannelId.strip();
        lifecycleChannelId = lifecycleChannelId == null ? "" : lifecycleChannelId.strip();
    }

    /** Backwards-compatible constructor without per-kind channels (all blank = base channel). */
    public EventLogConfig(
            String channelId,
            boolean joinEnabled,
            boolean firstJoinEnabled,
            boolean leaveEnabled,
            boolean deathEnabled,
            boolean achievementEnabled,
            boolean serverLifecycleEnabled) {
        this(
                channelId,
                joinEnabled,
                firstJoinEnabled,
                leaveEnabled,
                deathEnabled,
                achievementEnabled,
                serverLifecycleEnabled,
                "",
                "",
                "",
                "");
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
                section.getBoolean(KEY_SERVER_LIFECYCLE, true),
                section.getString(KEY_CHANNEL_JOIN_ID, ""),
                section.getString(KEY_CHANNEL_DEATH_ID, ""),
                section.getString(KEY_CHANNEL_ACHIEVEMENT_ID, ""),
                section.getString(KEY_CHANNEL_LIFECYCLE_ID, ""));
    }

    /** True when the base channel or any per-kind channel is non-blank (even when malformed). */
    public boolean configured() {
        return !channelId.isEmpty()
                || !joinChannelId.isEmpty()
                || !deathChannelId.isEmpty()
                || !achievementChannelId.isEmpty()
                || !lifecycleChannelId.isEmpty();
    }

    /** True when a destination (per-kind override or the base channel) is set for {@code kind}. */
    public boolean configuredFor(EventLogMessage.EventKind kind) {
        if (kind == null) {
            return false;
        }
        return !explicitChannelId(kind).isEmpty() || !channelId.isEmpty();
    }

    /**
     * True when at least one kind group resolves to a valid destination channel (the base channel
     * or a valid per-kind override). Unified with {@link #active()} so admin output never mixes
     * base-only validity with per-kind readiness.
     */
    public boolean validSnowflake() {
        return active();
    }

    /** True when the base event-log-channel-id alone is a valid snowflake. */
    public boolean baseValidSnowflake() {
        return isSnowflake(channelId);
    }

    /**
     * True when at least one kind group resolves to a valid destination channel. A valid per-kind
     * channel activates its group even when the base channel is blank or malformed.
     */
    public boolean active() {
        return channelFor(EventLogMessage.EventKind.JOIN).isPresent()
                || channelFor(EventLogMessage.EventKind.DEATH).isPresent()
                || channelFor(EventLogMessage.EventKind.ACHIEVEMENT).isPresent()
                || channelFor(EventLogMessage.EventKind.SERVER_STARTUP).isPresent();
    }

    /**
     * Resolves the delivery channel for {@code kind}. A non-blank per-kind value wins and is used
     * only when it is a valid snowflake; malformed explicit values resolve to empty (fail-closed,
     * never the base channel). A blank per-kind value resolves to the base channel when valid.
     */
    public Optional<String> channelFor(EventLogMessage.EventKind kind) {
        if (kind == null) {
            return Optional.empty();
        }
        String explicit = explicitChannelId(kind);
        if (!explicit.isEmpty()) {
            return isSnowflake(explicit) ? Optional.of(explicit) : Optional.empty();
        }
        return isSnowflake(channelId) ? Optional.of(channelId) : Optional.empty();
    }

    /**
     * True when {@code kind} has an explicit destination that cannot be used: a malformed
     * per-kind value, or a blank per-kind value with a malformed base channel.
     */
    public boolean malformedFor(EventLogMessage.EventKind kind) {
        if (kind == null) {
            return false;
        }
        String explicit = explicitChannelId(kind);
        if (!explicit.isEmpty()) {
            return !isSnowflake(explicit);
        }
        return !channelId.isEmpty() && !isSnowflake(channelId);
    }

    /**
     * Returns true if {@code kind} should be delivered to its resolved dedicated event-log
     * channel. Malformed or missing destinations fail closed (returns false).
     */
    public boolean enabled(EventLogMessage.EventKind kind) {
        if (kind == null) {
            return false;
        }
        return flagEnabled(kind) && channelFor(kind).isPresent();
    }

    /**
     * Returns true if DiscordSRV's default post to the chat channel should be suppressed for
     * {@code kind}. Suppression stays active whenever a destination is configured for the kind
     * (base or per-kind), even when that destination is malformed, so events never fall back to
     * the text chat channel (fail-closed).
     */
    public boolean shouldSuppressDiscordSrv(EventLogMessage.EventKind kind) {
        if (kind == null || !configuredFor(kind)) {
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

    private String explicitChannelId(EventLogMessage.EventKind kind) {
        return switch (kind) {
            case JOIN, FIRST_JOIN, LEAVE -> joinChannelId;
            case DEATH -> deathChannelId;
            case ACHIEVEMENT -> achievementChannelId;
            case SERVER_STARTUP, SERVER_SHUTDOWN -> lifecycleChannelId;
        };
    }

    private static boolean isSnowflake(String value) {
        return value != null && !value.isEmpty() && JdaEmojiCatalogLoader.isValidGuildSnowflake(value);
    }

    /** Returns zero-leak warnings if any configured channel ID is non-blank and malformed. */
    public Optional<String> malformedWarning() {
        List<String> warnings = new ArrayList<>();
        if (!channelId.isEmpty() && !isSnowflake(channelId)) {
            warnings.add(
                    "event-log-channel-id is malformed; Discord event log channel disabled (fail-closed)");
        }
        if (!joinChannelId.isEmpty() && !isSnowflake(joinChannelId)) {
            warnings.add(
                    "event-log-channel-join-id is malformed; join event-log channel disabled (fail-closed)");
        }
        if (!deathChannelId.isEmpty() && !isSnowflake(deathChannelId)) {
            warnings.add(
                    "event-log-channel-death-id is malformed; death event-log channel disabled (fail-closed)");
        }
        if (!achievementChannelId.isEmpty() && !isSnowflake(achievementChannelId)) {
            warnings.add(
                    "event-log-channel-achievement-id is malformed; achievement event-log channel disabled (fail-closed)");
        }
        if (!lifecycleChannelId.isEmpty() && !isSnowflake(lifecycleChannelId)) {
            warnings.add(
                    "event-log-channel-lifecycle-id is malformed; lifecycle event-log channel disabled (fail-closed)");
        }
        return warnings.isEmpty() ? Optional.empty() : Optional.of(String.join("; ", warnings));
    }

    /** Redacts raw channel IDs so accidental logging never exposes Discord snowflakes. */
    @Override
    public String toString() {
        return "EventLogConfig[configured="
                + configured()
                + ", validSnowflake="
                + validSnowflake()
                + ", joinConfigured="
                + !joinChannelId.isEmpty()
                + ", deathConfigured="
                + !deathChannelId.isEmpty()
                + ", achievementConfigured="
                + !achievementChannelId.isEmpty()
                + ", lifecycleConfigured="
                + !lifecycleChannelId.isEmpty()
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
