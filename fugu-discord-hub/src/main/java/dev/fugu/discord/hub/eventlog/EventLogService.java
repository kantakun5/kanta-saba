package dev.fugu.discord.hub.eventlog;

import dev.fugu.discord.hub.summary.AdvancementSummary;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

/**
 * Coordinates Fail-Closed Discord event-log routing (join/first-join/leave/death/advancement/
 * startup/shutdown), one-shot lifecycle notifications, atomic config reloads, and duplicate
 * DiscordSRV configuration diagnostics.
 *
 * <p>Never logs or returns raw Discord channel IDs.
 */
public final class EventLogService {
    public static final long DEFAULT_SHUTDOWN_TIMEOUT_MS = 3_000L;

    public record StatusSnapshot(
            boolean enabled,
            boolean validSnowflake,
            boolean ready,
            EventLogSender.ChannelState channelState,
            boolean joinEnabled,
            boolean firstJoinEnabled,
            boolean leaveEnabled,
            boolean deathEnabled,
            boolean achievementEnabled,
            boolean serverLifecycleEnabled,
            long sentCount,
            long failedCount,
            long suppressedCount) {

        public String formatAdminSummary() {
            return "eventLog enabled="
                    + enabled
                    + " valid="
                    + validSnowflake
                    + " ready="
                    + ready
                    + " state="
                    + channelState.name()
                    + " flags=[join="
                    + joinEnabled
                    + ",firstJoin="
                    + firstJoinEnabled
                    + ",leave="
                    + leaveEnabled
                    + ",death="
                    + deathEnabled
                    + ",achievement="
                    + achievementEnabled
                    + ",lifecycle="
                    + serverLifecycleEnabled
                    + "] sent="
                    + sentCount
                    + " failed="
                    + failedCount
                    + " suppressed="
                    + suppressedCount;
        }
    }

    public record ReloadResult(
            boolean enabled,
            boolean validSnowflake,
            EventLogSender.ChannelState channelState,
            List<String> duplicateDiscordSrvKeys) {

        public String formatAdminReply() {
            return "eventLog reloaded enabled="
                    + enabled
                    + " valid="
                    + validSnowflake
                    + " state="
                    + channelState.name()
                    + " duplicates="
                    + duplicateDiscordSrvKeys.size();
        }
    }

    private final Logger logger;
    private final EventLogSender sender;
    private final AtomicReference<EventLogConfig> configRef;
    private final AtomicBoolean startupPending;
    private final AtomicBoolean duplicateDiagPending;
    private final AtomicBoolean shutdownDispatched = new AtomicBoolean(false);
    private final AtomicBoolean channelIssueWarned = new AtomicBoolean(false);
    private final AtomicLong sentCount = new AtomicLong();
    private final AtomicLong failedCount = new AtomicLong();
    private final AtomicLong suppressedCount = new AtomicLong();

    public EventLogService(Logger logger, EventLogSender sender, EventLogConfig initialConfig) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.sender = Objects.requireNonNull(sender, "sender");
        EventLogConfig cfg = initialConfig == null ? EventLogConfig.disabled() : initialConfig;
        this.configRef = new AtomicReference<>(cfg);
        this.startupPending = new AtomicBoolean(cfg.enabled(EventLogMessage.EventKind.SERVER_STARTUP));
        this.duplicateDiagPending = new AtomicBoolean(cfg.configured());
        cfg.malformedWarning().ifPresent(logger::warning);
    }

    public EventLogConfig config() {
        return configRef.get();
    }

    public boolean needsDiscordPoll() {
        return startupPending.get() || duplicateDiagPending.get();
    }

    public boolean shouldSuppressDiscordSrvAchievement() {
        return configRef.get().shouldSuppressDiscordSrv(EventLogMessage.EventKind.ACHIEVEMENT);
    }

    public boolean shouldSuppressDiscordSrvDeath() {
        return configRef.get().shouldSuppressDiscordSrv(EventLogMessage.EventKind.DEATH);
    }

    public void recordDiscordSrvSuppressed() {
        suppressedCount.incrementAndGet();
    }

    /**
     * Atomically swaps configuration, emits malformed-ID warnings, diagnoses duplicate DiscordSRV
     * keys, and NEVER emits a fake server startup message.
     */
    public ReloadResult reload(EventLogConfig nextConfig) {
        EventLogConfig next = nextConfig == null ? EventLogConfig.disabled() : nextConfig;
        configRef.set(next);
        startupPending.set(false);
        channelIssueWarned.set(false);
        duplicateDiagPending.set(false);
        next.malformedWarning().ifPresent(logger::warning);

        EventLogSender.ChannelState state =
                next.validSnowflake()
                        ? sender.checkChannel(next.channelId())
                        : EventLogSender.ChannelState.UNAVAILABLE;
        if (next.validSnowflake() && isTerminalChannelError(state)) {
            warnChannelUnavailableOnce(state);
        }
        List<String> duplicates = List.of();
        if (next.configured()) {
            if (state == EventLogSender.ChannelState.JDA_NOT_READY) {
                duplicateDiagPending.set(true);
            } else {
                duplicates = detectAndWarnDuplicates(next);
            }
        }
        return new ReloadResult(next.configured(), next.validSnowflake(), state, duplicates);
    }

    public StatusSnapshot status() {
        EventLogConfig cfg = configRef.get();
        EventLogSender.ChannelState state =
                cfg.validSnowflake()
                        ? sender.checkChannel(cfg.channelId())
                        : EventLogSender.ChannelState.UNAVAILABLE;
        boolean ready = cfg.validSnowflake() && state == EventLogSender.ChannelState.READY;
        return new StatusSnapshot(
                cfg.configured(),
                cfg.validSnowflake(),
                ready,
                state,
                cfg.joinEnabled(),
                cfg.firstJoinEnabled(),
                cfg.leaveEnabled(),
                cfg.deathEnabled(),
                cfg.achievementEnabled(),
                cfg.serverLifecycleEnabled(),
                sentCount.get(),
                failedCount.get(),
                suppressedCount.get());
    }

    /**
     * Invoked on {@code DiscordReadyEvent} and periodic startup polling. Sends the one-shot server
     * startup notification once JDA and the target channel are ready, and runs duplicate-setting
     * diagnostics once.
     *
     * @return true if no further startup/diagnostic polling is needed
     */
    public boolean onDiscordReadyOrPoll() {
        EventLogConfig cfg = configRef.get();
        if (!cfg.configured()) {
            startupPending.set(false);
            duplicateDiagPending.set(false);
            return true;
        }
        if (!cfg.validSnowflake()) {
            startupPending.set(false);
            runDuplicateDiagnosticOnce(cfg);
            return true;
        }
        EventLogSender.ChannelState state = sender.checkChannel(cfg.channelId());
        if (state == EventLogSender.ChannelState.JDA_NOT_READY) {
            return false;
        }
        runDuplicateDiagnosticOnce(cfg);
        if (state != EventLogSender.ChannelState.READY) {
            warnChannelUnavailableOnce(state);
            startupPending.set(false);
            return true;
        }
        if (cfg.enabled(EventLogMessage.EventKind.SERVER_STARTUP)
                && startupPending.compareAndSet(true, false)) {
            dispatchAsync(cfg.channelId(), EventLogMessage.serverStartup());
        } else {
            startupPending.set(false);
        }
        return true;
    }

    public boolean handleJoin(
            String playerName,
            UUID playerUuid,
            boolean hasPlayedBefore,
            boolean joinMessagePresent) {
        if (!joinMessagePresent) {
            return false;
        }
        EventLogConfig cfg = configRef.get();
        EventLogMessage.EventKind kind =
                hasPlayedBefore
                        ? EventLogMessage.EventKind.JOIN
                        : EventLogMessage.EventKind.FIRST_JOIN;
        if (!cfg.enabled(kind)) {
            return false;
        }
        String avatarUrl = resolveAvatarUrlSafe(playerName, playerUuid);
        EventLogMessage msg =
                hasPlayedBefore
                        ? EventLogMessage.join(playerName, avatarUrl)
                        : EventLogMessage.firstJoin(playerName, avatarUrl);
        return dispatchAsync(cfg.channelId(), msg);
    }

    public boolean handleQuit(String playerName, UUID playerUuid, boolean quitMessagePresent) {
        if (!quitMessagePresent) {
            return false;
        }
        EventLogConfig cfg = configRef.get();
        if (!cfg.enabled(EventLogMessage.EventKind.LEAVE)) {
            return false;
        }
        String avatarUrl = resolveAvatarUrlSafe(playerName, playerUuid);
        return dispatchAsync(cfg.channelId(), EventLogMessage.leave(playerName, avatarUrl));
    }

    public boolean handleDeath(
            String playerName,
            UUID playerUuid,
            String plainDeathMessage,
            boolean showDeathMessagesRule) {
        if (!showDeathMessagesRule || plainDeathMessage == null || plainDeathMessage.isBlank()) {
            return false;
        }
        EventLogConfig cfg = configRef.get();
        if (!cfg.enabled(EventLogMessage.EventKind.DEATH)) {
            return false;
        }
        String avatarUrl = resolveAvatarUrlSafe(playerName, playerUuid);
        EventLogMessage msg = EventLogMessage.death(plainDeathMessage, avatarUrl);
        if (msg == null) {
            return false;
        }
        return dispatchAsync(cfg.channelId(), msg);
    }

    public boolean handleAdvancement(
            String playerName,
            UUID playerUuid,
            String namespacedKey,
            boolean hasDisplay,
            boolean announceToChat,
            String title,
            boolean showAdvancementMessagesRule) {
        if (!showAdvancementMessagesRule
                || !AdvancementSummary.include(namespacedKey, hasDisplay, announceToChat)) {
            return false;
        }
        EventLogConfig cfg = configRef.get();
        if (!cfg.enabled(EventLogMessage.EventKind.ACHIEVEMENT)) {
            return false;
        }
        String avatarUrl = resolveAvatarUrlSafe(playerName, playerUuid);
        return dispatchAsync(
                cfg.channelId(), EventLogMessage.achievement(playerName, title, avatarUrl));
    }

    public boolean handleShutdown() {
        return handleShutdown(DEFAULT_SHUTDOWN_TIMEOUT_MS);
    }

    public boolean handleShutdown(long timeoutMs) {
        if (!shutdownDispatched.compareAndSet(false, true)) {
            return false;
        }
        startupPending.set(false);
        EventLogConfig cfg = configRef.get();
        if (!cfg.enabled(EventLogMessage.EventKind.SERVER_SHUTDOWN)) {
            return false;
        }
        boolean ok = sender.sendBlocking(cfg.channelId(), EventLogMessage.serverShutdown(), timeoutMs);
        if (ok) {
            sentCount.incrementAndGet();
        } else {
            failedCount.incrementAndGet();
        }
        return ok;
    }

    private boolean dispatchAsync(String channelId, EventLogMessage message) {
        if (message == null) {
            return false;
        }
        return sender.sendAsync(
                channelId,
                message,
                sentCount::incrementAndGet,
                reason -> {
                    failedCount.incrementAndGet();
                    if (channelIssueWarned.compareAndSet(false, true)) {
                        logger.warning(
                                "Discord event-log delivery failed (reason="
                                        + sanitizeReason(reason)
                                        + "); event skipped (fail-closed)");
                    }
                });
    }

    private String resolveAvatarUrlSafe(String playerName, UUID playerUuid) {
        try {
            Optional<String> url = sender.resolveAvatarUrl(playerName, playerUuid);
            return url == null ? null : url.orElse(null);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private List<String> runDuplicateDiagnosticOnce(EventLogConfig cfg) {
        if (!duplicateDiagPending.compareAndSet(true, false)) {
            return List.of();
        }
        return detectAndWarnDuplicates(cfg);
    }

    private List<String> detectAndWarnDuplicates(EventLogConfig cfg) {
        List<String> duplicates = sender.detectDuplicateDiscordSrvSettings(cfg);
        if (duplicates != null && !duplicates.isEmpty()) {
            logger.warning(
                    "DiscordSRV messages.yml still has active event notifications that may duplicate "
                            + "event-log-channel-id: "
                            + String.join(", ", duplicates)
                            + ". Disable them in DiscordSRV/messages.yml to prevent double-posting to the chat channel.");
            return duplicates;
        }
        return List.of();
    }

    private void warnChannelUnavailableOnce(EventLogSender.ChannelState state) {
        if (channelIssueWarned.compareAndSet(false, true)) {
            logger.warning(
                    "Discord event-log channel unavailable (state="
                            + state.name()
                            + "); skipping delivery (fail-closed, never falling back to chat channel)");
        }
    }

    private static boolean isTerminalChannelError(EventLogSender.ChannelState state) {
        return state == EventLogSender.ChannelState.CHANNEL_NOT_FOUND
                || state == EventLogSender.ChannelState.CANNOT_TALK;
    }

    private static String sanitizeReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "UNKNOWN";
        }
        String clean = EventLogMessage.sanitizeText(reason, 64);
        return clean.isEmpty() ? "UNKNOWN" : clean;
    }
}
