package dev.fugu.gacha;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Best-effort Minecraft→Discord post via DiscordSRV reflection (B-285).
 *
 * <p>Destination routing: an empty {@code discord-announce-channel-id} keeps the legacy
 * DiscordSRV global/chat/main resolution. A 17–20 digit snowflake posts only to that JDA text
 * channel. Any other explicit value — including a non-String config value such as an unquoted
 * number — is invalid and posts nowhere; it never falls back to the legacy route.
 *
 * <p>Send-out gate (acceptance "送出", applied to both the legacy-compat and JDA deliveries):
 * scheduling the async task and enqueueing into the SDK are only reservations, never a send
 * permission. Immediately before the single irreversible hand-off, the current config
 * generation, the resolved destination, its send ACL ({@code canTalk}) and mention suppression
 * are all re-confirmed (generation and ACL are re-fetched at that point, not cached from
 * enqueue time). If any cannot be confirmed, or the config/permission changed while the task
 * waited, the message is discarded — never re-sent to the same destination, never rerouted to
 * another destination or delivery path. Each message gets at most one delivery attempt. Skip
 * logs contain only the fixed {@link SkipReason} code: never a raw channel id, credential, or
 * exception detail.
 */
final class DiscordSrvRelay {
    static final int MAX_DISCORD_LENGTH = 2000;
    static final String ANNOUNCE_CHANNEL_ID_KEY = "discord-announce-channel-id";

    private DiscordSrvRelay() {}

    enum DestinationKind {
        LEGACY,
        EXPLICIT,
        INVALID
    }

    enum DestinationState {
        CONFIRMED,
        NOT_FOUND,
        JDA_NOT_READY,
        UNCONFIRMED
    }

    enum AclState {
        ALLOWED,
        DENIED,
        UNKNOWN
    }

    enum GenerationState {
        UNCHANGED,
        CHANGED,
        UNKNOWN
    }

    /** Fixed skip codes. Only these names are ever logged; never a raw id or exception detail. */
    enum SkipReason {
        INVALID_CHANNEL_ID,
        JDA_NOT_READY,
        CHANNEL_NOT_FOUND,
        DESTINATION_UNCONFIRMED,
        CONFIG_GENERATION_CHANGED,
        CONFIG_UNCONFIRMED,
        SEND_NOT_PERMITTED,
        ACL_UNCONFIRMED,
        MENTION_UNCONFIRMED,
        DELIVERY_UNCONFIRMED,
        DELIVERY_FAILED
    }

    private enum QueueOutcome {
        QUEUED,
        UNAVAILABLE,
        FAILED
    }

    /**
     * Typed snapshot of the announce-destination setting. {@code channelId} is only meaningful
     * for {@link DestinationKind#EXPLICIT}; it is normalized (stripped) and never logged.
     */
    record AnnounceConfig(DestinationKind kind, String channelId) {
        AnnounceConfig {
            if (kind == null) {
                kind = DestinationKind.INVALID;
            }
            channelId = channelId == null ? "" : channelId.strip();
        }
    }

    /** Supplies the current announce config; production reads the live plugin config. */
    @FunctionalInterface
    interface AnnounceConfigSource {
        AnnounceConfig read();
    }

    static final AnnounceConfig LEGACY_ANNOUNCE_CONFIG =
            new AnnounceConfig(DestinationKind.LEGACY, "");

    record ExplicitResolution(DestinationState state, Object channel) {}

    static void send(JavaPlugin plugin, String text) {
        send(plugin, text, LEGACY_ANNOUNCE_CONFIG);
    }

    static void send(JavaPlugin plugin, String text, String announceChannelId) {
        send(plugin, text, readAnnounceConfig(announceChannelId));
    }

    static void send(JavaPlugin plugin, String text, AnnounceConfig announceConfig) {
        if (plugin == null || !plugin.isEnabled() || text == null || text.isBlank()) {
            return;
        }
        // Snapshot the destination setting now; the async task re-reads the config before the
        // hand-off and discards this message if the setting changed while it waited.
        AnnounceConfig snapshot =
                announceConfig == null
                        ? new AnnounceConfig(DestinationKind.INVALID, "")
                        : announceConfig;
        if (snapshot.kind() == DestinationKind.INVALID) {
            logSkip(plugin, SkipReason.INVALID_CHANNEL_ID);
            return;
        }
        Plugin srv = Bukkit.getPluginManager().getPlugin("DiscordSRV");
        if (srv == null || !srv.isEnabled()) {
            if (snapshot.kind() == DestinationKind.EXPLICIT) {
                logSkip(plugin, SkipReason.JDA_NOT_READY);
            }
            return;
        }
        Bukkit.getScheduler()
                .runTaskAsynchronously(
                        plugin,
                        () -> {
                            try {
                                post(plugin, text, snapshot);
                            } catch (Throwable ex) {
                                logSkip(plugin, SkipReason.DELIVERY_FAILED);
                            }
                        });
    }

    private static void post(JavaPlugin plugin, String text, AnnounceConfig snapshot) {
        AnnounceConfigSource source = () -> readAnnounceConfig(plugin.getConfig());
        SkipReason reason = deliverOnce(discordSrvPlugin(), snapshot, text, source);
        if (reason != null) {
            logSkip(plugin, reason);
        }
    }

    /**
     * The full reservation→hand-off flow without Bukkit/plugin dependencies (seam for tests).
     * The config {@code source} is only consulted at hand-off time, so a change made while the
     * message waited is detected here. Returns {@code null} only when the single delivery
     * attempt was handed off; otherwise the fixed skip reason (never retried, never rerouted).
     */
    static SkipReason deliverOnce(
            Object discordSrvPlugin,
            AnnounceConfig snapshot,
            String text,
            AnnounceConfigSource source) {
        if (snapshot == null || snapshot.kind() == DestinationKind.INVALID) {
            return SkipReason.INVALID_CHANNEL_ID;
        }
        if (discordSrvPlugin == null) {
            return SkipReason.JDA_NOT_READY;
        }
        String body = truncateForDiscord(text);
        if (body.isBlank()) {
            return SkipReason.DELIVERY_FAILED;
        }
        Supplier<GenerationState> generationSource = () -> generationFor(snapshot, source);
        if (snapshot.kind() == DestinationKind.EXPLICIT) {
            ExplicitResolution resolved = resolveExplicit(discordSrvPlugin, snapshot.channelId());
            if (resolved.state() != DestinationState.CONFIRMED || resolved.channel() == null) {
                return preflight(resolved.state(), AclState.UNKNOWN, generationSource.get(), false);
            }
            Object channel = resolved.channel();
            return attemptJdaDelivery(channel, body, () -> aclStateOf(channel), generationSource);
        }
        // Legacy route: the same JDA readiness gate as the explicit route. DiscordUtil is only
        // attempted when JDA is ready, so nothing can sit in an SDK queue across a disconnect
        // and surface later after a reconnect.
        DestinationState readiness = readinessOfSrv(discordSrvPlugin);
        if (readiness != DestinationState.CONFIRMED) {
            return preflight(readiness, AclState.UNKNOWN, generationSource.get(), false);
        }
        Object channel = resolveLegacyChannel(discordSrvPlugin);
        if (channel == null) {
            return SkipReason.CHANNEL_NOT_FOUND;
        }
        // DiscordUtil is selected only if it is available before any delivery attempt.
        // Once a mechanism has been invoked, its failure is final: no second mechanism,
        // no retry to the same or another destination.
        Method utilMethod = findDiscordUtilMethod(channel);
        if (utilMethod != null) {
            return attemptDiscordUtilDelivery(
                    utilMethod, channel, body, () -> aclStateOf(channel), generationSource);
        }
        return attemptJdaDelivery(channel, body, () -> aclStateOf(channel), generationSource);
    }

    private static Object discordSrvPlugin() {
        try {
            Class<?> api = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            return api.getMethod("getPlugin").invoke(null);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    /**
     * Typed config read: {@code null} (unset) → LEGACY, a String → classified by its content,
     * anything else (unquoted number, boolean, …) → INVALID. A non-String value must never be
     * treated as "empty means legacy".
     */
    static AnnounceConfig readAnnounceConfig(Object rawValue) {
        if (rawValue == null) {
            return LEGACY_ANNOUNCE_CONFIG;
        }
        if (rawValue instanceof String text) {
            String normalized = normalizeChannelId(text);
            return new AnnounceConfig(classify(normalized), normalized);
        }
        return new AnnounceConfig(DestinationKind.INVALID, "");
    }

    /**
     * Reads the raw typed value from a config section. Returns {@code null} when the config
     * itself cannot be read (callers treat that as unconfirmed, discarding the message).
     */
    static AnnounceConfig readAnnounceConfig(ConfigurationSection config) {
        if (config == null) {
            return null;
        }
        try {
            return readAnnounceConfig(config.get(ANNOUNCE_CHANNEL_ID_KEY));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /**
     * Compares the enqueue-time snapshot against the config re-read at hand-off time. An
     * unreadable or non-String current value is UNKNOWN (cannot confirm → discard).
     */
    static GenerationState generationFor(AnnounceConfig snapshot, AnnounceConfigSource source) {
        AnnounceConfig current = readQuietly(source);
        if (snapshot == null || current == null || current.kind() == DestinationKind.INVALID) {
            return GenerationState.UNKNOWN;
        }
        boolean unchanged =
                snapshot.kind() == current.kind()
                        && normalizeChannelId(snapshot.channelId())
                                .equals(normalizeChannelId(current.channelId()));
        return unchanged ? GenerationState.UNCHANGED : GenerationState.CHANGED;
    }

    private static AnnounceConfig readQuietly(AnnounceConfigSource source) {
        if (source == null) {
            return null;
        }
        try {
            return source.read();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static String normalizeChannelId(String raw) {
        return raw == null ? "" : raw.strip();
    }

    static DestinationKind classify(String raw) {
        String normalized = normalizeChannelId(raw);
        if (normalized.isEmpty()) {
            return DestinationKind.LEGACY;
        }
        return isSnowflake(normalized) ? DestinationKind.EXPLICIT : DestinationKind.INVALID;
    }

    /** 17–20 digit unsigned 64-bit Discord snowflake (same rule as the hub event-log gate). */
    static boolean isSnowflake(String raw) {
        if (raw == null) {
            return false;
        }
        String trimmed = raw.strip();
        if (trimmed.length() < 17 || trimmed.length() > 20) {
            return false;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        try {
            Long.parseUnsignedLong(trimmed);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    static GenerationState generationStateFor(String snapshot, String current, boolean readOk) {
        if (!readOk) {
            return GenerationState.UNKNOWN;
        }
        boolean unchanged = normalizeChannelId(snapshot).equals(normalizeChannelId(current));
        return unchanged ? GenerationState.UNCHANGED : GenerationState.CHANGED;
    }

    /**
     * The common send-out gate, evaluated immediately before the irreversible hand-off.
     * Returns {@code null} only when destination, config generation, send ACL and mention
     * suppression are all confirmed; otherwise the fixed skip reason.
     */
    static SkipReason preflight(
            DestinationState destination,
            AclState acl,
            GenerationState generation,
            boolean mentionConfirmed) {
        if (destination == null || destination == DestinationState.UNCONFIRMED) {
            return SkipReason.DESTINATION_UNCONFIRMED;
        }
        if (destination == DestinationState.NOT_FOUND) {
            return SkipReason.CHANNEL_NOT_FOUND;
        }
        if (destination == DestinationState.JDA_NOT_READY) {
            return SkipReason.JDA_NOT_READY;
        }
        if (generation == null || generation == GenerationState.UNKNOWN) {
            return SkipReason.CONFIG_UNCONFIRMED;
        }
        if (generation == GenerationState.CHANGED) {
            return SkipReason.CONFIG_GENERATION_CHANGED;
        }
        if (acl == null || acl == AclState.UNKNOWN) {
            return SkipReason.ACL_UNCONFIRMED;
        }
        if (acl == AclState.DENIED) {
            return SkipReason.SEND_NOT_PERMITTED;
        }
        if (!mentionConfirmed) {
            return SkipReason.MENTION_UNCONFIRMED;
        }
        return null;
    }

    static String truncateForDiscord(String text) {
        return truncateForDiscord(text, MAX_DISCORD_LENGTH);
    }

    /** Truncates by code points so a surrogate pair is never split at the boundary. */
    static String truncateForDiscord(String text, int maxCodePoints) {
        if (text == null || maxCodePoints <= 0) {
            return "";
        }
        if (text.codePointCount(0, text.length()) <= maxCodePoints) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, maxCodePoints));
    }

    static boolean containsMentionToken(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("<@") || lower.contains("@everyone") || lower.contains("@here");
    }

    static AclState aclStateOf(Object channel) {
        if (channel == null) {
            return AclState.UNKNOWN;
        }
        try {
            Object result = channel.getClass().getMethod("canTalk").invoke(channel);
            if (result instanceof Boolean allowed) {
                return allowed ? AclState.ALLOWED : AclState.DENIED;
            }
            return AclState.UNKNOWN;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return AclState.UNKNOWN;
        }
    }

    private static AclState safeAcl(Supplier<AclState> source) {
        if (source == null) {
            return AclState.UNKNOWN;
        }
        try {
            AclState value = source.get();
            return value == null ? AclState.UNKNOWN : value;
        } catch (RuntimeException ignored) {
            return AclState.UNKNOWN;
        }
    }

    private static GenerationState safeGeneration(Supplier<GenerationState> source) {
        if (source == null) {
            return GenerationState.UNKNOWN;
        }
        try {
            GenerationState value = source.get();
            return value == null ? GenerationState.UNKNOWN : value;
        } catch (RuntimeException ignored) {
            return GenerationState.UNKNOWN;
        }
    }

    /** Explicit-channel resolution only: exact JDA lookup, never the legacy main/chat channel. */
    static ExplicitResolution resolveExplicit(Object discordSrvPlugin, String channelId) {
        if (!isSnowflake(channelId)) {
            return new ExplicitResolution(DestinationState.UNCONFIRMED, null);
        }
        if (discordSrvPlugin == null) {
            return new ExplicitResolution(DestinationState.JDA_NOT_READY, null);
        }
        Object jda = jdaOf(discordSrvPlugin);
        if (jda == null) {
            return new ExplicitResolution(DestinationState.JDA_NOT_READY, null);
        }
        DestinationState readiness = jdaReadiness(discordSrvPlugin, jda);
        if (readiness != DestinationState.CONFIRMED) {
            return new ExplicitResolution(readiness, null);
        }
        Object channel;
        try {
            channel =
                    jda.getClass()
                            .getMethod("getTextChannelById", String.class)
                            .invoke(jda, normalizeChannelId(channelId));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return new ExplicitResolution(DestinationState.UNCONFIRMED, null);
        }
        if (channel == null) {
            return new ExplicitResolution(DestinationState.NOT_FOUND, null);
        }
        return new ExplicitResolution(DestinationState.CONFIRMED, channel);
    }

    private static Object jdaOf(Object discordSrvPlugin) {
        if (discordSrvPlugin == null) {
            return null;
        }
        try {
            return discordSrvPlugin.getClass().getMethod("getJda").invoke(discordSrvPlugin);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    /** JDA readiness of a DiscordSRV plugin object, shared by the explicit and legacy routes. */
    static DestinationState readinessOfSrv(Object discordSrvPlugin) {
        if (discordSrvPlugin == null) {
            return DestinationState.JDA_NOT_READY;
        }
        Object jda = jdaOf(discordSrvPlugin);
        if (jda == null) {
            return DestinationState.JDA_NOT_READY;
        }
        return jdaReadiness(discordSrvPlugin, jda);
    }

    private static DestinationState jdaReadiness(Object discordSrvPlugin, Object jda) {
        String statusName;
        try {
            Object status = jda.getClass().getMethod("getStatus").invoke(jda);
            if (status == null) {
                return DestinationState.UNCONFIRMED;
            }
            statusName = status instanceof Enum<?> e ? e.name() : String.valueOf(status);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return DestinationState.UNCONFIRMED;
        }
        if ("SHUTTING_DOWN".equals(statusName) || "SHUTDOWN".equals(statusName)) {
            return DestinationState.JDA_NOT_READY;
        }
        if ("CONNECTED".equals(statusName)) {
            return DestinationState.CONFIRMED;
        }
        // Mirrors the hub sender: DiscordSRV's own ready flag may precede the JDA status flip.
        return discordSrvReady(discordSrvPlugin)
                ? DestinationState.CONFIRMED
                : DestinationState.JDA_NOT_READY;
    }

    private static boolean discordSrvReady(Object discordSrvPlugin) {
        try {
            Object ready = discordSrvPlugin.getClass().getField("isReady").get(null);
            return Boolean.TRUE.equals(ready);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    /** Legacy resolution: game channels global/chat/main, then DiscordSRV's main text channel. */
    static Object resolveLegacyChannel(Object plugin) {
        if (plugin == null) {
            return null;
        }
        String[] names = {"global", "chat", "main"};
        try {
            Method method =
                    plugin.getClass()
                            .getMethod("getDestinationTextChannelForGameChannelName", String.class);
            for (String name : names) {
                try {
                    Object channel = method.invoke(plugin, name);
                    if (channel != null) {
                        return channel;
                    }
                } catch (ReflectiveOperationException ignored) {
                    // try the next legacy name / the main-channel fallback below
                }
            }
        } catch (NoSuchMethodException ignored) {
            // older / newer API: fall through to getMainTextChannel
        }
        try {
            return plugin.getClass().getMethod("getMainTextChannel").invoke(plugin);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static Method findDiscordUtilMethod(Object channel) {
        Class<?> utilClass;
        try {
            utilClass = Class.forName("github.scarsz.discordsrv.util.DiscordUtil");
        } catch (ClassNotFoundException | LinkageError ignored) {
            return null;
        }
        return findDiscordUtilMethod(utilClass, channel);
    }

    /**
     * Locates (without invoking) a {@code DiscordUtil.sendMessage(channel, String)} method.
     * Lookup-only: {@code null} means the mechanism is unavailable before any attempt, which is
     * the only case where the caller may pick the JDA mechanism instead. Selection is
     * deterministic: an exact channel-class match wins first, then the JDA TextChannel type,
     * then interfaces, then anything else; ties break on the parameter type name so reflection
     * iteration order can never change the choice.
     */
    static Method findDiscordUtilMethod(Class<?> utilClass, Object channel) {
        if (utilClass == null || channel == null) {
            return null;
        }
        List<Method> candidates = new ArrayList<>();
        for (Method method : utilClass.getMethods()) {
            if (!"sendMessage".equals(method.getName()) || method.getParameterCount() != 2) {
                continue;
            }
            Class<?>[] types = method.getParameterTypes();
            if (types[1] == String.class && types[0].isInstance(channel)) {
                candidates.add(method);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        candidates.sort(
                Comparator.comparingInt(
                                (Method m) -> discordUtilRank(m.getParameterTypes()[0], channel))
                        .thenComparing(m -> m.getParameterTypes()[0].getName()));
        return candidates.get(0);
    }

    private static int discordUtilRank(Class<?> paramType, Object channel) {
        if (paramType == channel.getClass()) {
            return 0;
        }
        if ("github.scarsz.discordsrv.dependencies.jda.api.entities.TextChannel"
                .equals(paramType.getName())) {
            return 1;
        }
        if (paramType.isInterface()) {
            return 2;
        }
        return 3;
    }

    /**
     * One DiscordUtil attempt. Mention suppression is confirmed by content (this API takes no
     * allowed-mentions parameter): a body containing mention tokens is discarded, never sent.
     * Generation and ACL are fetched through the suppliers at gate time, immediately before
     * the invocation.
     */
    static SkipReason attemptDiscordUtilDelivery(
            Method method,
            Object channel,
            String text,
            Supplier<AclState> aclSource,
            Supplier<GenerationState> generationSource) {
        if (method == null || channel == null) {
            return SkipReason.DELIVERY_UNCONFIRMED;
        }
        String body = truncateForDiscord(text);
        boolean mentionConfirmed = !containsMentionToken(body);
        SkipReason reason =
                preflight(
                        DestinationState.CONFIRMED,
                        safeAcl(aclSource),
                        safeGeneration(generationSource),
                        mentionConfirmed);
        if (reason != null) {
            return reason;
        }
        try {
            method.invoke(null, channel, body);
            return null;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // The attempt was made; the outcome is unknown. Never retry, never reroute.
            return SkipReason.DELIVERY_FAILED;
        }
    }

    static SkipReason attemptDiscordUtilDelivery(
            Method method, Object channel, String text, AclState acl, GenerationState generation) {
        return attemptDiscordUtilDelivery(method, channel, text, () -> acl, () -> generation);
    }

    /**
     * One JDA attempt: build the action, suppress mentions on it, then re-fetch generation and
     * ACL and re-run the full gate immediately before queueing exactly once. Building an action
     * sends nothing; {@code queue()} is the hand-off. If queueing fails the outcome is unknown
     * — no retry to any destination.
     */
    static SkipReason attemptJdaDelivery(
            Object channel,
            String text,
            Supplier<AclState> aclSource,
            Supplier<GenerationState> generationSource) {
        if (channel == null) {
            return SkipReason.DESTINATION_UNCONFIRMED;
        }
        // Early gate (destination/generation/ACL) so a discarded message builds no action.
        SkipReason early =
                preflight(
                        DestinationState.CONFIRMED,
                        safeAcl(aclSource),
                        safeGeneration(generationSource),
                        true);
        if (early != null) {
            return early;
        }
        String body = truncateForDiscord(text);
        Object action = createJdaAction(channel, body);
        if (action == null) {
            return SkipReason.DELIVERY_FAILED;
        }
        Object suppressed = withMentionsSuppressed(action);
        boolean mentionConfirmed = suppressed != null || !containsMentionToken(body);
        Object effective = suppressed != null ? suppressed : action;
        // Re-fetch generation + ACL against their live sources immediately before the
        // irreversible queue hand-off: values read at reservation time are never reused.
        SkipReason reason =
                preflight(
                        DestinationState.CONFIRMED,
                        safeAcl(aclSource),
                        safeGeneration(generationSource),
                        mentionConfirmed);
        if (reason != null) {
            return reason;
        }
        QueueOutcome outcome = queueAction(effective);
        if (outcome == QueueOutcome.QUEUED) {
            return null;
        }
        return outcome == QueueOutcome.UNAVAILABLE
                ? SkipReason.DELIVERY_UNCONFIRMED
                : SkipReason.DELIVERY_FAILED;
    }

    static SkipReason attemptJdaDelivery(
            Object channel, String text, AclState acl, GenerationState generation) {
        return attemptJdaDelivery(channel, text, () -> acl, () -> generation);
    }

    private static Object createJdaAction(Object channel, String text) {
        try {
            return channel.getClass().getMethod("sendMessage", CharSequence.class).invoke(channel, text);
        } catch (NoSuchMethodException ignored) {
            // fall through to the String overload
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
        try {
            return channel.getClass().getMethod("sendMessage", String.class).invoke(channel, text);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    /**
     * Applies an empty allowed-mentions list and returns the action to queue (some JDA versions
     * return a new action instead of mutating). Returns {@code null} when no mention API exists
     * or it fails — the caller then discards unless the body is provably mention-free.
     */
    static Object withMentionsSuppressed(Object action) {
        if (action == null) {
            return null;
        }
        for (String name : new String[] {"allowedMentions", "setAllowedMentions"}) {
            try {
                Method method = action.getClass().getMethod(name, Collection.class);
                Object result = method.invoke(action, List.of());
                return result != null ? result : action;
            } catch (NoSuchMethodException ignored) {
                // try the next JDA spelling
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return null;
            }
        }
        return null;
    }

    private static QueueOutcome queueAction(Object action) {
        if (action == null) {
            return QueueOutcome.UNAVAILABLE;
        }
        try {
            action.getClass().getMethod("queue").invoke(action);
            return QueueOutcome.QUEUED;
        } catch (NoSuchMethodException ignored) {
            return QueueOutcome.UNAVAILABLE;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return QueueOutcome.FAILED;
        }
    }

    static String skipLogLine(SkipReason reason) {
        return "discord slot announce skipped code=" + (reason == null ? "UNKNOWN" : reason.name());
    }

    private static void logSkip(JavaPlugin plugin, SkipReason reason) {
        if (plugin == null || reason == null) {
            return;
        }
        try {
            plugin.getLogger().warning(skipLogLine(reason));
        } catch (RuntimeException ignored) {
            // logging must never resurrect a discarded delivery
        }
    }
}
