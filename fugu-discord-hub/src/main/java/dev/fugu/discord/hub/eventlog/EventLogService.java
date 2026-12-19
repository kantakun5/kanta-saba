package dev.fugu.discord.hub.eventlog;

import dev.fugu.discord.hub.summary.AdvancementSummary;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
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
 * <p>Delivery is two-phase: a message is first reserved against the resolved per-kind channel and
 * the current config generation, then handed to the transport only after a fresh revalidation of
 * kind, destination, channel permission state, and generation. Queueing is a reservation, never a
 * send permission: stale, revoked, or unknown pending entries are discarded and are never resent
 * to another destination. Delivery failures are never retried automatically.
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
            long suppressedCount,
            long generation,
            String joinState,
            String deathState,
            String achievementState,
            String lifecycleState) {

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
                    + "] kinds=[join="
                    + joinState
                    + ",death="
                    + deathState
                    + ",achievement="
                    + achievementState
                    + ",lifecycle="
                    + lifecycleState
                    + "] generation="
                    + generation
                    + " sent="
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
            List<String> duplicateDiscordSrvKeys,
            long generation,
            String joinState,
            String deathState,
            String achievementState,
            String lifecycleState) {

        public String formatAdminReply() {
            return "eventLog reloaded enabled="
                    + enabled
                    + " valid="
                    + validSnowflake
                    + " state="
                    + channelState.name()
                    + " kinds=[join="
                    + joinState
                    + ",death="
                    + deathState
                    + ",achievement="
                    + achievementState
                    + ",lifecycle="
                    + lifecycleState
                    + "] generation="
                    + generation
                    + " duplicates="
                    + duplicateDiscordSrvKeys.size();
        }
    }

    private static final class PendingMessage {
        private final long generation;
        private final String channelId;
        private final EventLogMessage.EventKind kind;
        private final EventLogMessage message;
        private volatile boolean handedOff;

        private PendingMessage(
                long generation, String channelId, EventLogMessage.EventKind kind, EventLogMessage message) {
            this.generation = generation;
            this.channelId = channelId;
            this.kind = kind;
            this.message = message;
        }
    }

    private final Logger logger;
    private final EventLogSender sender;
    private final AtomicReference<EventLogConfig> configRef;
    private final AtomicLong generation = new AtomicLong(1L);
    private final AtomicBoolean startupPending;
    private final AtomicBoolean duplicateDiagPending;
    private final AtomicBoolean shutdownDispatched = new AtomicBoolean(false);
    private final AtomicBoolean channelIssueWarned = new AtomicBoolean(false);
    private final AtomicLong sentCount = new AtomicLong();
    private final AtomicLong failedCount = new AtomicLong();
    private final AtomicLong suppressedCount = new AtomicLong();

    private final Object pendingLock = new Object();
    private final Deque<PendingMessage> pending = new ArrayDeque<>();
    // Synthetic-acceptance seam (same-package tests only): when true, dispatchAsync only reserves
    // the message so a test can mutate config/permission state before drainPendingForTest().
    private volatile boolean deferPendingDispatchForTest;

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

    /** Current config generation. Every reload increments it and invalidates queued messages. */
    public long configGeneration() {
        return generation.get();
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
     * Atomically swaps configuration, starts a new generation, drops every queued message (old
     * queues are never carried into the new config), emits malformed-ID warnings, diagnoses
     * duplicate DiscordSRV keys, and NEVER emits a fake server startup message.
     */
    public ReloadResult reload(EventLogConfig nextConfig) {
        EventLogConfig next = nextConfig == null ? EventLogConfig.disabled() : nextConfig;
        generation.incrementAndGet();
        synchronized (pendingLock) {
            pending.clear();
        }
        configRef.set(next);
        startupPending.set(false);
        channelIssueWarned.set(false);
        duplicateDiagPending.set(false);
        next.malformedWarning().ifPresent(logger::warning);

        EventLogSender.ChannelState state = aggregateChannelState(next);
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
        return new ReloadResult(
                next.configured(),
                next.validSnowflake(),
                state,
                duplicates,
                generation.get(),
                kindState(next, EventLogMessage.EventKind.JOIN),
                kindState(next, EventLogMessage.EventKind.DEATH),
                kindState(next, EventLogMessage.EventKind.ACHIEVEMENT),
                kindState(next, EventLogMessage.EventKind.SERVER_STARTUP));
    }

    public StatusSnapshot status() {
        EventLogConfig cfg = configRef.get();
        EventLogSender.ChannelState state = aggregateChannelState(cfg);
        boolean ready = cfg.active() && state == EventLogSender.ChannelState.READY;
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
                suppressedCount.get(),
                generation.get(),
                kindState(cfg, EventLogMessage.EventKind.JOIN),
                kindState(cfg, EventLogMessage.EventKind.DEATH),
                kindState(cfg, EventLogMessage.EventKind.ACHIEVEMENT),
                kindState(cfg, EventLogMessage.EventKind.SERVER_STARTUP));
    }

    /**
     * Invoked on {@code DiscordReadyEvent} and periodic startup polling. Sends the one-shot server
     * startup notification once JDA and the resolved lifecycle channel are ready, and runs
     * duplicate-config diagnostics once.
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
        Optional<String> lifecycleChannel = cfg.channelFor(EventLogMessage.EventKind.SERVER_STARTUP);
        if (lifecycleChannel.isEmpty()) {
            startupPending.set(false);
            runDuplicateDiagnosticOnce(cfg);
            return true;
        }
        EventLogSender.ChannelState state = safeCheckChannel(lifecycleChannel.get());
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
            dispatchAsync(EventLogMessage.EventKind.SERVER_STARTUP, EventLogMessage.serverStartup());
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
        return dispatchAsync(kind, msg);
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
        return dispatchAsync(
                EventLogMessage.EventKind.LEAVE, EventLogMessage.leave(playerName, avatarUrl));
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
        return dispatchAsync(EventLogMessage.EventKind.DEATH, msg);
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
                EventLogMessage.EventKind.ACHIEVEMENT,
                EventLogMessage.achievement(playerName, title, avatarUrl));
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
        Optional<String> lifecycleChannel =
                cfg.channelFor(EventLogMessage.EventKind.SERVER_SHUTDOWN);
        if (!cfg.enabled(EventLogMessage.EventKind.SERVER_SHUTDOWN) || lifecycleChannel.isEmpty()) {
            return false;
        }
        // The shutdown notice goes out exactly once, and only through the currently approved
        // lifecycle destination of this generation after a fresh permission-state check.
        EventLogSender.ChannelState state = safeCheckChannel(lifecycleChannel.get());
        if (state != EventLogSender.ChannelState.READY) {
            failedCount.incrementAndGet();
            warnChannelUnavailableOnce(state);
            return false;
        }
        boolean ok;
        try {
            ok =
                    sender.sendBlocking(
                            lifecycleChannel.get(), EventLogMessage.serverShutdown(), timeoutMs);
        } catch (RuntimeException | LinkageError ex) {
            ok = false;
        }
        if (ok) {
            sentCount.incrementAndGet();
        } else {
            failedCount.incrementAndGet();
        }
        return ok;
    }

    /**
     * Reserves {@code message} against the destination resolved for {@code kind} in the current
     * generation, then (unless deferred for tests) drains the queue with a full revalidation
     * immediately before handing each entry to the transport.
     *
     * @return true when the message was handed to the transport, or merely reserved while
     *     dispatch is deferred for tests; false when fail-closed before reservation, or when the
     *     pre-send revalidation discarded the entry
     */
    private boolean dispatchAsync(EventLogMessage.EventKind kind, EventLogMessage message) {
        if (kind == null || message == null || message.kind() != kind) {
            return false;
        }
        long reservedGeneration = generation.get();
        EventLogConfig cfg = configRef.get();
        if (!cfg.enabled(kind)) {
            return false;
        }
        Optional<String> channel = cfg.channelFor(kind);
        if (channel.isEmpty()) {
            return false;
        }
        PendingMessage pendingMessage =
                new PendingMessage(reservedGeneration, channel.get(), kind, message);
        synchronized (pendingLock) {
            pending.addLast(pendingMessage);
        }
        if (deferPendingDispatchForTest) {
            return true;
        }
        drainPending();
        return pendingMessage.handedOff;
    }

    private void drainPending() {
        List<PendingMessage> batch;
        synchronized (pendingLock) {
            if (pending.isEmpty()) {
                return;
            }
            batch = new ArrayList<>(pending);
            pending.clear();
        }
        for (PendingMessage entry : batch) {
            String discardReason = revalidateBeforeSend(entry);
            if (discardReason != null) {
                failedCount.incrementAndGet();
                warnDiscardedOnce(discardReason);
                continue;
            }
            boolean queued;
            try {
                queued =
                        sender.sendAsync(
                                entry.channelId,
                                entry.message,
                                sentCount::incrementAndGet,
                                reason -> {
                                    failedCount.incrementAndGet();
                                    if (channelIssueWarned.compareAndSet(false, true)) {
                                        logger.warning(
                                                "Discord event-log delivery failed (reason="
                                                        + sanitizeReason(reason)
                                                        + "); event skipped (fail-closed, never resent)");
                                    }
                                });
            } catch (RuntimeException | LinkageError ex) {
                // Transport raised instead of reporting: count once, never retry or reroute.
                failedCount.incrementAndGet();
                warnDiscardedOnce("TRANSPORT_ERROR");
                continue;
            }
            if (queued) {
                entry.handedOff = true;
            }
            // A false return or an unknown delivery outcome is final: never retry, never reroute.
        }
    }

    /**
     * Revalidates a reserved message against the live config generation, kind flag, resolved
     * destination, and transport permission state.
     *
     * @return a fixed discard reason code, or null when the entry may be handed to the transport
     *     (mention suppression is enforced by the transport sender for every channel)
     */
    private String revalidateBeforeSend(PendingMessage entry) {
        if (entry.generation != generation.get()) {
            return "STALE_GENERATION";
        }
        EventLogConfig current = configRef.get();
        if (!current.enabled(entry.kind)) {
            return "KIND_DISABLED";
        }
        Optional<String> resolved = current.channelFor(entry.kind);
        if (resolved.isEmpty() || !resolved.get().equals(entry.channelId)) {
            return "DESTINATION_CHANGED";
        }
        EventLogSender.ChannelState state = safeCheckChannel(entry.channelId);
        if (state != EventLogSender.ChannelState.READY) {
            return "CHANNEL_" + state.name();
        }
        return null;
    }

    /**
     * Top-level channel state aggregated over the resolved destination of every kind group
     * (per-kind overrides already resolve through {@code channelFor}, including blank-override
     * fallback to a valid base). READY when any group is ready, else the first terminal state,
     * else UNAVAILABLE. No base-only shortcut, so a well-formed-but-missing base channel cannot
     * contradict READY per-kind states.
     */
    private EventLogSender.ChannelState aggregateChannelState(EventLogConfig cfg) {
        EventLogSender.ChannelState fallback = EventLogSender.ChannelState.UNAVAILABLE;
        for (EventLogMessage.EventKind representative :
                List.of(
                        EventLogMessage.EventKind.JOIN,
                        EventLogMessage.EventKind.DEATH,
                        EventLogMessage.EventKind.ACHIEVEMENT,
                        EventLogMessage.EventKind.SERVER_STARTUP)) {
            Optional<String> channel = cfg.channelFor(representative);
            if (channel.isEmpty()) {
                continue;
            }
            EventLogSender.ChannelState state = safeCheckChannel(channel.get());
            if (state == EventLogSender.ChannelState.READY) {
                return state;
            }
            if (fallback == EventLogSender.ChannelState.UNAVAILABLE
                    && (isTerminalChannelError(state)
                            || state == EventLogSender.ChannelState.JDA_NOT_READY)) {
                fallback = state;
            }
        }
        return fallback;
    }

    private EventLogSender.ChannelState safeCheckChannel(String channelId) {
        try {
            EventLogSender.ChannelState state = sender.checkChannel(channelId);
            return state == null ? EventLogSender.ChannelState.UNAVAILABLE : state;
        } catch (RuntimeException | LinkageError ex) {
            return EventLogSender.ChannelState.UNAVAILABLE;
        }
    }

    /**
     * Fixed-code per-kind state for admin output; never contains a channel ID. The JOIN
     * representative stands for the whole join/first-join/leave channel group (individual flags
     * are reported separately in the snapshot).
     */
    private String kindState(EventLogConfig cfg, EventLogMessage.EventKind representative) {
        boolean flagOn =
                switch (representative) {
                    case JOIN, FIRST_JOIN, LEAVE -> cfg.joinEnabled();
                    case DEATH -> cfg.deathEnabled();
                    case ACHIEVEMENT -> cfg.achievementEnabled();
                    case SERVER_STARTUP, SERVER_SHUTDOWN -> cfg.serverLifecycleEnabled();
                };
        if (!flagOn) {
            return "DISABLED";
        }
        Optional<String> channel = cfg.channelFor(representative);
        if (channel.isEmpty()) {
            return cfg.malformedFor(representative) ? "INVALID" : "UNCONFIGURED";
        }
        return safeCheckChannel(channel.get()).name();
    }

    // --- Synthetic-acceptance seams (same-package tests only) ---

    void setDeferPendingDispatchForTest(boolean defer) {
        this.deferPendingDispatchForTest = defer;
    }

    int pendingCountForTest() {
        synchronized (pendingLock) {
            return pending.size();
        }
    }

    void drainPendingForTest() {
        drainPending();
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

    private void warnDiscardedOnce(String discardReason) {
        if (channelIssueWarned.compareAndSet(false, true)) {
            logger.warning(
                    "Discord event-log delivery discarded before send (reason="
                            + discardReason
                            + "); event skipped (fail-closed, never resent)");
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
