package dev.fugu.discord.hub.chat;

import dev.fugu.api.map.MapChatBridgeSpi;
import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.dependencies.jda.api.JDA;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;

/**
 * {@link MapChatBridgeSpi} implementation backed by the guild {@link EmojiCatalog}.
 *
 * <p>Web-originated chat is sanitized, mute/ban checked, rate limited, and emoji-role enforced
 * server-side before it is broadcast to Minecraft as a plain {@link Component} (never a command,
 * never a synthetic chat event) and posted to the Discord main channel through an injectable
 * {@link DiscordMainChannelSender} port with mentions fully disabled. Minecraft and Discord chat
 * are relayed back to web listeners with custom-emoji tags preserved only for catalog-registered
 * entries.
 */
public final class DiscordHubMapChatBridge implements MapChatBridgeSpi {
    public static final int MAX_MESSAGE_CHARS = 256;
    public static final int MAX_SENDER_NAME_CHARS = 32;

    static final int TOKEN_BURST = 3;
    /** Five messages per ten seconds refills one token every two seconds. */
    static final long TOKEN_REFILL_INTERVAL_MS = 2_000L;
    static final int MAX_TOKEN_BUCKETS = 10_000;
    static final long TOKEN_IDLE_EVICT_MS = 300_000L;

    private static final Pattern SECTION_HEX =
            Pattern.compile("(?i)§x(§[0-9a-fA-F]){6}");
    private static final Pattern SECTION_ANY = Pattern.compile("§[\\s\\S]");
    private static final Pattern AMP_CODE = Pattern.compile("&[0-9a-fA-Fk-oK-OrR]");
    private static final Pattern RELAY_TOKEN =
            Pattern.compile(
                    "<(a?):([A-Za-z0-9_]{2,32}):(\\d{17,20})>"
                            + "|(?<![A-Za-z0-9_<]):([A-Za-z0-9_]{2,32}):(?![0-9])");
    private static final Pattern CUSTOM_TAG =
            Pattern.compile("<(a?):([A-Za-z0-9_]{2,32}):(\\d{17,20})>");
    private static final Pattern MENTION_EVERYONE_HERE =
            Pattern.compile("(?i)@(everyone|here)\\b");
    private static final Pattern MENTION_ID =
            Pattern.compile("<@[!&]?\\d{16,20}>|<#\\d{16,20}>");
    private static final Pattern SNOWFLAKE_MENTION =
            Pattern.compile("<@&\\d{17,20}>|<@!?\\d{17,20}>|<#\\d{17,20}>");
    private static final Pattern SNOWFLAKE = Pattern.compile("^\\d{17,20}$");

    /** Delivery port for the Discord main channel. Implementations must disable all mentions. */
    @FunctionalInterface
    public interface DiscordMainChannelSender {
        /**
         * Queues {@code content} for delivery.
         *
         * @param onSentMessageId invoked with the Discord message ID once accepted by Discord
         * @return {@code true} when the message was queued, {@code false} when skipped
         */
        boolean send(String content, Consumer<String> onSentMessageId);
    }

    /**
     * Production {@link DiscordMainChannelSender} posting to DiscordSRV's main text channel via
     * JDA with {@code allowedMentions(Collections.emptyList())}. Requires a connected JDA and a
     * talkable channel. A per-send outbound-echo token is registered before {@code queue()} is
     * invoked so an echo racing ahead of the success callback is still suppressed; on success
     * the message ID is registered first and only this send's token is then cleaned up (on
     * failure the token is likewise cleared), so identical back-to-back sends never disturb each
     * other and no fingerprint lingers after success. Silently skips when DiscordSRV or JDA is
     * unavailable.
     */
    public static final class JdaDiscordMainChannelSender implements DiscordMainChannelSender {
        private final Supplier<DiscordSrvEmojiBridge> echoBridgeSupplier;
        private final Logger logger;

        public JdaDiscordMainChannelSender() {
            this(() -> null, null);
        }

        public JdaDiscordMainChannelSender(
                Supplier<DiscordSrvEmojiBridge> echoBridgeSupplier, Logger logger) {
            this.echoBridgeSupplier =
                    echoBridgeSupplier == null ? () -> null : echoBridgeSupplier;
            this.logger =
                    logger == null
                            ? Logger.getLogger(JdaDiscordMainChannelSender.class.getName())
                            : logger;
        }

        @Override
        public boolean send(String content, Consumer<String> onSentMessageId) {
            if (content == null || content.isBlank()) {
                return false;
            }
            DiscordSrvEmojiBridge echoBridge = null;
            String channelId = "";
            String echoToken = null;
            try {
                DiscordSRV srv = DiscordSRV.getPlugin();
                if (srv == null || !srv.isEnabled()) {
                    return false;
                }
                JDA jda = srv.getJda();
                if (jda == null || jda.getStatus() != JDA.Status.CONNECTED) {
                    return false;
                }
                var channel = srv.getMainTextChannel();
                if (channel == null || !channel.canTalk()) {
                    return false;
                }
                Object rawChannelId = channel.getId();
                channelId = rawChannelId == null ? "" : String.valueOf(rawChannelId).strip();
                try {
                    echoBridge = echoBridgeSupplier.get();
                } catch (RuntimeException ignored) {
                    echoBridge = null;
                }
                if (echoBridge != null) {
                    echoToken = echoBridge.registerPendingOutboundEcho(channelId, content);
                }
                DiscordSrvEmojiBridge echoBridgeForCallback = echoBridge;
                String echoTokenForCallback = echoToken;
                try {
                    channel
                            .sendMessage(content)
                            .allowedMentions(Collections.emptyList())
                            .queue(
                                    msg -> {
                                        if (onSentMessageId != null
                                                && msg != null
                                                && msg.getId() != null) {
                                            // ID registration first (second defense), then
                                            // clean up only this send's echo token.
                                            onSentMessageId.accept(msg.getId());
                                        }
                                        clearPendingEcho(echoBridgeForCallback, echoTokenForCallback);
                                    },
                                    err -> {
                                        clearPendingEcho(echoBridgeForCallback, echoTokenForCallback);
                                        logger.fine(
                                                "map web chat discord send failed: "
                                                        + (err == null
                                                                ? "null"
                                                                : err.getClass().getSimpleName()));
                                    });
                } catch (RuntimeException ex) {
                    clearPendingEcho(echoBridge, echoToken);
                    logger.fine(
                            "map web chat discord send failed: "
                                    + ex.getClass().getSimpleName());
                    return false;
                }
                return true;
            } catch (LinkageError | RuntimeException ignored) {
                clearPendingEcho(echoBridge, echoToken);
                return false;
            }
        }

        private static void clearPendingEcho(DiscordSrvEmojiBridge echoBridge, String echoToken) {
            if (echoBridge == null || echoToken == null) {
                return;
            }
            try {
                echoBridge.clearPendingOutboundEcho(echoToken);
            } catch (RuntimeException ignored) {
                // Best-effort cleanup; the fingerprint expires on its own.
            }
        }
    }

    private record RenderedOutgoing(String web, String discord, Component mcBody) {}

    private static final class TokenBucket {
        private int tokens;
        private long lastRefillMs;
        // Read by the prune path without holding the bucket lock, so it must be volatile.
        private volatile long lastSeenMs;

        TokenBucket(long nowMs) {
            this.tokens = TOKEN_BURST;
            this.lastRefillMs = nowMs;
            this.lastSeenMs = nowMs;
        }
    }

    private record TokenBucketSnapshot(UUID senderUuid, TokenBucket bucket, long snappedLastSeenMs) {}

    private final EmojiCatalog catalog;
    private final Function<UUID, Set<String>> roleLookup;
    private final Predicate<UUID> linkedLookup;
    private final Predicate<UUID> bannedLookup;
    private final Function<UUID, Optional<String>> discordIdLookup;
    private final BiFunction<String, String, Optional<Boolean>> timedOutLookup;
    private final Supplier<String> guildIdSupplier;
    private final Supplier<Set<UUID>> mutedUuidsSupplier;
    private final Supplier<Set<String>> mutedDiscordIdsSupplier;
    private final Logger logger;

    private final CopyOnWriteArrayList<ChatRelayListener> chatRelayListeners =
            new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<EmojiCatalogListener> emojiCatalogListeners =
            new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<UUID, TokenBucket> tokenBuckets = new ConcurrentHashMap<>();
    private final Object tokenBucketLock = new Object();
    private final AtomicBoolean tokenBucketPruneInProgress = new AtomicBoolean(false);

    private volatile Consumer<Component> mcBroadcaster =
            component -> {
                try {
                    if (Bukkit.getServer() != null) {
                        Bukkit.broadcast(component);
                    }
                } catch (RuntimeException | LinkageError ignored) {
                    // No server (unit tests) or broadcast unavailable: delivery is best-effort.
                }
            };
    private volatile DiscordMainChannelSender discordSender =
            (content, onSentMessageId) -> false;
    private volatile Consumer<String> seenMessageSink = messageId -> {};
    private volatile PublicChatSink publicChatSink = PublicChatSink.NONE;
    private volatile Consumer<UUID> chatSoundNotifier = senderUuid -> {};

    public DiscordHubMapChatBridge(
            EmojiCatalog catalog,
            Function<UUID, Set<String>> roleLookup,
            Predicate<UUID> linkedLookup,
            Predicate<UUID> bannedLookup,
            Function<UUID, Optional<String>> discordIdLookup,
            BiFunction<String, String, Optional<Boolean>> timedOutLookup,
            Supplier<String> guildIdSupplier,
            Supplier<Set<UUID>> mutedUuidsSupplier,
            Supplier<Set<String>> mutedDiscordIdsSupplier,
            Logger logger) {
        this.catalog = catalog == null ? new EmojiCatalog() : catalog;
        this.roleLookup = roleLookup == null ? uuid -> Set.of() : roleLookup;
        this.linkedLookup = linkedLookup == null ? uuid -> false : linkedLookup;
        this.bannedLookup = bannedLookup == null ? uuid -> false : bannedLookup;
        this.discordIdLookup =
                discordIdLookup == null ? uuid -> Optional.empty() : discordIdLookup;
        this.timedOutLookup =
                timedOutLookup == null
                        ? (discordId, guildId) -> Optional.empty()
                        : timedOutLookup;
        this.guildIdSupplier = guildIdSupplier == null ? () -> "" : guildIdSupplier;
        this.mutedUuidsSupplier =
                mutedUuidsSupplier == null ? () -> Set.of() : mutedUuidsSupplier;
        this.mutedDiscordIdsSupplier =
                mutedDiscordIdsSupplier == null ? () -> Set.of() : mutedDiscordIdsSupplier;
        this.logger =
                logger == null
                        ? Logger.getLogger(DiscordHubMapChatBridge.class.getName())
                        : logger;
    }

    // ------------------------------------------------------------------ delivery ports

    public void setMcBroadcaster(Consumer<Component> mcBroadcaster) {
        if (mcBroadcaster != null) {
            this.mcBroadcaster = mcBroadcaster;
        }
    }

    public void setDiscordMainChannelSender(DiscordMainChannelSender discordSender) {
        if (discordSender != null) {
            this.discordSender = discordSender;
        }
    }

    /** Registers accepted Discord message IDs (e.g. {@code DiscordSrvEmojiBridge::markMessageSeen}). */
    public void setSeenMessageSink(Consumer<String> seenMessageSink) {
        if (seenMessageSink != null) {
            this.seenMessageSink = seenMessageSink;
        }
    }

    public void setPublicChatSink(PublicChatSink publicChatSink) {
        if (publicChatSink != null) {
            this.publicChatSink = publicChatSink;
        }
    }

    public void setChatSoundNotifier(Consumer<UUID> chatSoundNotifier) {
        if (chatSoundNotifier != null) {
            this.chatSoundNotifier = chatSoundNotifier;
        }
    }

    // ------------------------------------------------------------------ MapChatBridgeSpi

    @Override
    public List<EmojiMeta> snapshotAllEmojis() {
        List<EmojiCatalog.Entry> entries;
        try {
            entries = catalog.all();
        } catch (RuntimeException ex) {
            logger.fine("emoji snapshot failed: " + ex.getClass().getSimpleName());
            return List.of();
        }
        List<EmojiMeta> metas = new ArrayList<>(entries.size());
        for (EmojiCatalog.Entry entry : entries) {
            if (entry == null || !entry.available()) {
                continue;
            }
            EmojiMeta meta = toEmojiMetaQuietly(entry);
            if (meta != null) {
                metas.add(meta);
            }
        }
        return List.copyOf(metas);
    }

    @Override
    public List<EmojiMeta> snapshotUsableEmojisFor(UUID mcUuid) {
        Set<String> roles = safeRoles(mcUuid);
        boolean linked = safeLinked(mcUuid);
        List<EmojiCatalog.Entry> entries;
        try {
            entries = catalog.all();
        } catch (RuntimeException ex) {
            logger.fine("usable emoji snapshot failed: " + ex.getClass().getSimpleName());
            return List.of();
        }
        List<EmojiMeta> metas = new ArrayList<>();
        for (EmojiCatalog.Entry entry : entries) {
            if (entry == null || !entry.available()) {
                continue;
            }
            boolean usable;
            try {
                usable = catalog.canUse(entry, roles, linked);
            } catch (RuntimeException ex) {
                usable = false;
            }
            if (!usable) {
                continue;
            }
            EmojiMeta meta = toEmojiMetaQuietly(entry);
            if (meta != null) {
                metas.add(meta);
            }
        }
        return List.copyOf(metas);
    }

    @Override
    public String emojiCatalogVersion() {
        try {
            String version = catalog.catalogVersion();
            return version == null ? "empty" : version;
        } catch (RuntimeException ex) {
            return "empty";
        }
    }

    @Override
    public boolean isMutedForChat(UUID mcUuid) {
        if (mcUuid == null) {
            return true;
        }
        if (safeBanned(mcUuid)) {
            return true;
        }
        return isMutedExcludingBan(mcUuid);
    }

    /**
     * Mute determination without the Paper ban check (kept separate so {@link #sendFromWeb} can
     * report {@code sender_banned} with exactly one ban lookup). Fails closed when a mute-list
     * supplier throws.
     */
    public boolean isMutedExcludingBan(UUID mcUuid) {
        if (mcUuid == null) {
            return true;
        }
        try {
            Set<UUID> mutedUuids = mutedUuidsSupplier.get();
            if (mutedUuids != null && mutedUuids.contains(mcUuid)) {
                return true;
            }
        } catch (RuntimeException ex) {
            logger.warning("muted uuid check failed: " + ex.getClass().getSimpleName());
            return true;
        }
        Optional<String> discordId = safeDiscordId(mcUuid);
        if (discordId.isEmpty()) {
            return false;
        }
        String discordUserId = discordId.get();
        try {
            Set<String> mutedDiscordIds = mutedDiscordIdsSupplier.get();
            if (mutedDiscordIds != null && mutedDiscordIds.contains(discordUserId)) {
                return true;
            }
        } catch (RuntimeException ex) {
            logger.warning("muted discord id check failed: " + ex.getClass().getSimpleName());
            return true;
        }
        Optional<Boolean> timedOut = safeTimedOut(discordUserId);
        return timedOut.isPresent() && Boolean.TRUE.equals(timedOut.get());
    }

    @Override
    public WebChatSendResult sendFromWeb(
            UUID senderUuid, String senderName, String rawMessage, long nowMs) {
        String sanitizedBody = sanitizeMessage(rawMessage);
        if (sanitizedBody.isEmpty()) {
            return WebChatSendResult.rejected("empty_message");
        }
        String safeSenderName = sanitizeSenderName(senderName);
        if (senderUuid != null && safeBanned(senderUuid)) {
            return WebChatSendResult.rejected("sender_banned");
        }
        if (isMutedExcludingBan(senderUuid)) {
            return WebChatSendResult.rejected("sender_muted");
        }
        if (!tryAcquireToken(senderUuid, nowMs)) {
            return WebChatSendResult.rejected("rate_limited");
        }

        Set<String> roles = safeRoles(senderUuid);
        boolean linked = safeLinked(senderUuid);
        RenderedOutgoing rendered = renderOutgoing(sanitizedBody, roles, linked);
        String webRendered = rendered.web();

        Component mcComponent = buildWebMcComponent(safeSenderName, rendered.mcBody());
        notifyQuietly("map web chat broadcast", () -> mcBroadcaster.accept(mcComponent));
        notifyQuietly(
                "map web chat sound", () -> chatSoundNotifier.accept(senderUuid));
        notifyQuietly(
                "map web chat sink",
                () -> {
                    if (PublicChat.keep(webRendered)) {
                        publicChatSink.accept("web", safeSenderName, webRendered, nowMs);
                    }
                });

        String discordLine =
                truncateCodePoints(
                        "[Web] " + escapeDiscordText(safeSenderName) + ": " + rendered.discord(),
                        2000);
        notifyQuietly(
                "map web chat discord send",
                () -> discordSender.send(discordLine, this::markSeenQuietly));

        fireChatRelay(
                new ChatRelayEvent(SOURCE_WEB, senderUuid, safeSenderName, webRendered, nowMs));
        return WebChatSendResult.ok(webRendered);
    }

    @Override
    public void addChatRelayListener(ChatRelayListener listener) {
        if (listener != null) {
            chatRelayListeners.addIfAbsent(listener);
        }
    }

    @Override
    public void removeChatRelayListener(ChatRelayListener listener) {
        if (listener != null) {
            chatRelayListeners.remove(listener);
        }
    }

    @Override
    public void addEmojiCatalogListener(EmojiCatalogListener listener) {
        if (listener != null) {
            emojiCatalogListeners.addIfAbsent(listener);
        }
    }

    @Override
    public void removeEmojiCatalogListener(EmojiCatalogListener listener) {
        if (listener != null) {
            emojiCatalogListeners.remove(listener);
        }
    }

    /** Drops every relay/catalog listener (used on plugin shutdown). */
    public void clearAllListeners() {
        chatRelayListeners.clear();
        emojiCatalogListeners.clear();
    }

    // ------------------------------------------------------------------ relay entry points

    /** Relays a confirmed Minecraft chat line to web listeners with role-checked emoji tags. */
    public void notifyMinecraftChat(UUID senderUuid, String senderName, String rawMessage, long nowMs) {
        if (rawMessage == null) {
            return;
        }
        String web =
                mcToWebMessage(rawMessage, catalog, safeRoles(senderUuid), safeLinked(senderUuid));
        if (web.isEmpty()) {
            return;
        }
        fireChatRelay(
                new ChatRelayEvent(
                        SOURCE_MC, senderUuid, sanitizeSenderName(senderName), web, nowMs));
    }

    /** Relays a confirmed Discord chat line to web listeners, keeping only registered emoji tags. */
    public void notifyDiscordChat(UUID senderUuid, String senderName, String rawMessage, long nowMs) {
        if (rawMessage == null) {
            return;
        }
        String web = discordToWebMessage(rawMessage, catalog);
        if (web.isEmpty()) {
            return;
        }
        fireChatRelay(
                new ChatRelayEvent(
                        SOURCE_DISCORD,
                        senderUuid,
                        sanitizeSenderName(senderName),
                        web,
                        nowMs));
    }

    /** Forwards an already-rendered relay event (used by plugin listener wiring). */
    public void publishChatRelay(ChatRelayEvent event) {
        fireChatRelay(event);
    }

    /** Notifies catalog listeners that the guild emoji catalog changed. */
    public void notifyEmojiCatalogUpdated() {
        String version = emojiCatalogVersion();
        List<EmojiMeta> snapshot = snapshotAllEmojis();
        for (EmojiCatalogListener listener : emojiCatalogListeners) {
            try {
                listener.onEmojiCatalogUpdated(version, snapshot);
            } catch (RuntimeException ex) {
                logger.warning(
                        "emoji catalog listener failed: " + ex.getClass().getSimpleName());
            }
        }
    }

    private void fireChatRelay(ChatRelayEvent event) {
        if (event == null) {
            return;
        }
        for (ChatRelayListener listener : chatRelayListeners) {
            try {
                listener.onChatRelayed(event);
            } catch (RuntimeException ex) {
                logger.warning("map chat relay listener failed: " + ex.getClass().getSimpleName());
            }
        }
    }

    // ------------------------------------------------------------------ rendering

    /**
     * Single-tokenization rendering: web, Discord, and Minecraft representations are built from
     * the same token pass so degraded tags are never re-parsed on the Minecraft side.
     */
    private RenderedOutgoing renderOutgoing(String sanitizedBody, Set<String> roles, boolean linked) {
        StringBuilder web = new StringBuilder(sanitizedBody.length());
        StringBuilder discord = new StringBuilder(sanitizedBody.length());
        var mcBody = Component.text();
        Matcher matcher = RELAY_TOKEN.matcher(sanitizedBody);
        int cursor = 0;
        while (matcher.find()) {
            if (matcher.start() > cursor) {
                String text = sanitizedBody.substring(cursor, matcher.start());
                web.append(text);
                discord.append(escapeDiscordText(text));
                mcBody.append(Component.text(text, NamedTextColor.WHITE));
            }
            String tagId = matcher.group(3);
            if (tagId != null) {
                String tagName = matcher.group(2);
                EmojiCatalog.Entry entry = catalog.byId(tagId).orElse(null);
                if (isUsable(entry, roles, linked)) {
                    String tag = canonicalTag(entry);
                    web.append(tag);
                    discord.append(tag);
                    mcBody.append(mcEmojiComponent(entry));
                } else {
                    web.append(':').append(tagName).append(':');
                    discord.append(":\u200B").append(escapeDiscordText(tagName)).append(':');
                    mcBody.append(Component.text(":" + tagName + ":", NamedTextColor.WHITE));
                }
            } else {
                String alias = matcher.group(4);
                EmojiCatalog.Entry entry = catalog.byAlias(alias).orElse(null);
                if (isUsable(entry, roles, linked)) {
                    String tag = canonicalTag(entry);
                    web.append(tag);
                    discord.append(tag);
                    mcBody.append(mcEmojiComponent(entry));
                } else if (entry != null && EmojiCatalog.valid(entry)) {
                    // Registered but not usable by this sender: keep as inert plain text.
                    web.append(':').append(alias).append(':');
                    discord.append(":\u200B").append(escapeDiscordText(alias)).append(':');
                    mcBody.append(Component.text(":" + alias + ":", NamedTextColor.WHITE));
                } else {
                    web.append(matcher.group(0));
                    discord.append(':').append(escapeDiscordText(alias)).append(':');
                    mcBody.append(Component.text(matcher.group(0), NamedTextColor.WHITE));
                }
            }
            cursor = matcher.end();
        }
        if (cursor < sanitizedBody.length()) {
            String text = sanitizedBody.substring(cursor);
            web.append(text);
            discord.append(escapeDiscordText(text));
            mcBody.append(Component.text(text, NamedTextColor.WHITE));
        }
        return new RenderedOutgoing(web.toString(), discord.toString(), mcBody.build());
    }

    private static Component mcEmojiComponent(EmojiCatalog.Entry entry) {
        String colonAlias = ":" + entry.alias() + ":";
        return Component.text(colonAlias, NamedTextColor.WHITE)
                .insertion(
                        LinkedChatFormatter.EMOJI_INSERTION_PREFIX
                                + entry.id()
                                + ":"
                                + entry.alias())
                .hoverEvent(
                        net.kyori.adventure.text.event.HoverEvent.showText(
                                Component.text(colonAlias)));
    }

    private Component buildWebMcComponent(String safeSenderName, Component mcBody) {
        return Component.text()
                .append(Component.text("[Web] ", NamedTextColor.GOLD))
                .append(Component.text(safeSenderName, NamedTextColor.WHITE))
                .append(Component.text(": ", NamedTextColor.WHITE))
                .append(mcBody)
                .build();
    }

    /**
     * Converts a Minecraft chat line to its web representation: usable {@code :alias:} shortcodes
     * and custom tags become {@code <a?:name:id>}, unusable catalog emojis stay plain, and
     * mentions are neutralized.
     */
    static String mcToWebMessage(
            String raw, EmojiCatalog catalog, Set<String> roles, boolean linked) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        EmojiCatalog effective = catalog == null ? new EmojiCatalog() : catalog;
        Set<String> safeRoles = roles == null ? Set.of() : roles;
        String text = stripControlsToSpace(raw);
        Matcher matcher = RELAY_TOKEN.matcher(text);
        StringBuilder out = new StringBuilder(text.length());
        int cursor = 0;
        while (matcher.find()) {
            if (matcher.start() > cursor) {
                out.append(neutralizeMentions(text.substring(cursor, matcher.start())));
            }
            String tagId = matcher.group(3);
            if (tagId != null) {
                EmojiCatalog.Entry entry = effective.byId(tagId).orElse(null);
                if (isUsable(effective, entry, safeRoles, linked)) {
                    out.append(canonicalTag(entry));
                } else {
                    out.append(':').append(matcher.group(2)).append(':');
                }
            } else {
                String alias = matcher.group(4);
                EmojiCatalog.Entry entry = effective.byAlias(alias).orElse(null);
                if (isUsable(effective, entry, safeRoles, linked)) {
                    out.append(canonicalTag(entry));
                } else {
                    out.append(matcher.group(0));
                }
            }
            cursor = matcher.end();
        }
        if (cursor < text.length()) {
            out.append(neutralizeMentions(text.substring(cursor)));
        }
        return out.toString().strip();
    }

    /**
     * Converts a Discord chat line to its web representation: available catalog-registered custom
     * tags are canonicalized from the entry, unavailable/unregistered tags degrade to plain
     * {@code :name:}, snowflake mentions are masked, control characters are removed, and the
     * result is length-bounded.
     */
    static String discordToWebMessage(String raw, EmojiCatalog catalog) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        EmojiCatalog effective = catalog == null ? new EmojiCatalog() : catalog;
        String text = stripControlsToSpace(raw);
        Matcher matcher = CUSTOM_TAG.matcher(text);
        StringBuilder out = new StringBuilder(text.length());
        int cursor = 0;
        while (matcher.find()) {
            if (matcher.start() > cursor) {
                out.append(maskSnowflakeMentions(text.substring(cursor, matcher.start())));
            }
            String tagId = matcher.group(3);
            EmojiCatalog.Entry entry = effective.byId(tagId).orElse(null);
            if (entry != null && EmojiCatalog.valid(entry) && entry.available()) {
                out.append(canonicalTag(entry));
            } else {
                out.append(':').append(matcher.group(2)).append(':');
            }
            cursor = matcher.end();
        }
        if (cursor < text.length()) {
            out.append(maskSnowflakeMentions(text.substring(cursor)));
        }
        return truncateForWebRelay(out.toString()).strip();
    }

    /** Replaces raw snowflake mentions so Discord IDs never leak into web relay text. */
    static String maskSnowflakeMentions(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return SNOWFLAKE_MENTION.matcher(text)
                .replaceAll(
                        mr -> {
                            String matched = mr.group();
                            if (matched.startsWith("<#")) {
                                return "#channel";
                            }
                            if (matched.startsWith("<@&")) {
                                return "@role";
                            }
                            return "@user";
                        });
    }

    static final int WEB_RELAY_MAX_CHARS = 512;
    static final int WEB_RELAY_MAX_UTF8_BYTES = 4096;

    /** Bounds relayed text by both code-point count and UTF-8 byte count. */
    static String truncateForWebRelay(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String truncated = truncateCodePoints(text, WEB_RELAY_MAX_CHARS);
        while (!truncated.isEmpty()
                && truncated.getBytes(StandardCharsets.UTF_8).length > WEB_RELAY_MAX_UTF8_BYTES) {
            int end = truncated.offsetByCodePoints(truncated.length(), -1);
            truncated = truncated.substring(0, end);
        }
        return truncated;
    }

    private boolean isUsable(EmojiCatalog.Entry entry, Set<String> roles, boolean linked) {
        return entry != null
                && EmojiCatalog.valid(entry)
                && catalog.canUse(entry, roles, linked);
    }

    private static boolean isUsable(
            EmojiCatalog catalog, EmojiCatalog.Entry entry, Set<String> roles, boolean linked) {
        return entry != null
                && EmojiCatalog.valid(entry)
                && catalog.canUse(entry, roles, linked);
    }

    /**
     * Canonical {@code <a?:name:id>} rendering from the server-side catalog entry only; a
     * client-supplied {@code a} prefix can never upgrade a static emoji (or vice versa).
     */
    private static String canonicalTag(EmojiCatalog.Entry entry) {
        return "<"
                + (entry.animated() ? "a" : "")
                + ":"
                + entry.name()
                + ":"
                + entry.id()
                + ">";
    }

    // ------------------------------------------------------------------ sanitizing

    static String sanitizeMessage(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String stripped = stripDecorationsAndControls(raw).strip();
        return truncateCodePoints(stripped, MAX_MESSAGE_CHARS).strip();
    }

    static String sanitizeSenderName(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "?";
        }
        String cleaned = stripDecorationsAndControls(raw).strip();
        // Never leak a raw Discord snowflake as a display name (Minecraft names are <= 16 chars).
        if (cleaned.isEmpty() || SNOWFLAKE.matcher(cleaned).matches()) {
            return "?";
        }
        return truncateCodePoints(cleaned, MAX_SENDER_NAME_CHARS);
    }

    private static String stripDecorationsAndControls(String raw) {
        String text = stripControlsToSpace(raw);
        text = SECTION_HEX.matcher(text).replaceAll("");
        text = SECTION_ANY.matcher(text).replaceAll("");
        text = text.replace("§", "");
        return stripAmpCodes(text);
    }

    /** Removes {@code &[0-9a-fA-Fk-oK-OrR]} codes repeatedly (bounded) so {@code &&0a} cannot smuggle one. */
    private static String stripAmpCodes(String text) {
        String current = text;
        for (int i = 0; i < 8; i++) {
            String next = AMP_CODE.matcher(current).replaceAll("");
            if (next.equals(current)) {
                return next;
            }
            current = next;
        }
        return current;
    }

    private static String stripControlsToSpace(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String text =
                raw.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        StringBuilder out = new StringBuilder(text.length());
        int index = 0;
        while (index < text.length()) {
            int cp = text.codePointAt(index);
            if (!Character.isISOControl(cp) && cp != 0x7F) {
                out.appendCodePoint(cp);
            }
            index += Character.charCount(cp);
        }
        return out.toString();
    }

    static String neutralizeMentions(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String out =
                MENTION_EVERYONE_HERE.matcher(text).replaceAll(mr -> "@\u200B" + mr.group(1));
        out =
                MENTION_ID.matcher(out)
                        .replaceAll(
                                mr -> {
                                    String matched = mr.group();
                                    return "<\u200B" + matched.substring(1);
                                });
        return out;
    }

    static String escapeDiscordText(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String neutralized = neutralizeMentions(text);
        StringBuilder out = new StringBuilder(neutralized.length() + 8);
        for (int i = 0; i < neutralized.length(); i++) {
            char c = neutralized.charAt(i);
            if (c == '\\'
                    || c == '`'
                    || c == '*'
                    || c == '_'
                    || c == '~'
                    || c == '|'
                    || c == '>') {
                out.append('\\');
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String truncateCodePoints(String text, int maxCodePoints) {
        if (text == null || text.isEmpty() || maxCodePoints <= 0) {
            return "";
        }
        int count = text.codePointCount(0, text.length());
        if (count <= maxCodePoints) {
            return text;
        }
        int endIndex = text.offsetByCodePoints(0, maxCodePoints);
        return text.substring(0, endIndex);
    }

    // ------------------------------------------------------------------ token bucket

    private boolean tryAcquireToken(UUID senderUuid, long nowMs) {
        if (senderUuid == null) {
            return false;
        }
        TokenBucket bucket;
        synchronized (tokenBucketLock) {
            bucket = tokenBuckets.get(senderUuid);
            if (bucket == null) {
                // Strict cap: evict down to MAX-1 before inserting a new sender.
                if (tokenBuckets.size() >= MAX_TOKEN_BUCKETS) {
                    pruneTokenBuckets(nowMs);
                }
                bucket = new TokenBucket(nowMs);
                tokenBuckets.put(senderUuid, bucket);
            }
        }
        synchronized (bucket) {
            long elapsed = Math.max(0L, nowMs - bucket.lastRefillMs);
            long refill = elapsed / TOKEN_REFILL_INTERVAL_MS;
            if (refill > 0) {
                bucket.tokens = (int) Math.min((long) TOKEN_BURST, bucket.tokens + refill);
                if (bucket.tokens >= TOKEN_BURST) {
                    // Full again: discard leftover refill credit so a later burst cannot
                    // exceed TOKEN_BURST (no early extra token after an idle spell).
                    bucket.lastRefillMs = nowMs;
                } else {
                    bucket.lastRefillMs += refill * TOKEN_REFILL_INTERVAL_MS;
                }
            }
            bucket.lastSeenMs = nowMs;
            if (bucket.tokens > 0) {
                bucket.tokens--;
                return true;
            }
            return false;
        }
    }

    /**
     * Evicts idle buckets first, then the eldest by last-seen time, until at most {@code
     * MAX_TOKEN_BUCKETS - 1} entries remain. Sorting runs over an immutable local snapshot so
     * concurrent {@code lastSeenMs} updates cannot disturb the comparator, and an {@link
     * AtomicBoolean} guard single-threads concurrent prune attempts.
     */
    private void pruneTokenBuckets(long nowMs) {
        if (!tokenBucketPruneInProgress.compareAndSet(false, true)) {
            return;
        }
        try {
            List<TokenBucketSnapshot> snapshot = new ArrayList<>(tokenBuckets.size());
            for (Map.Entry<UUID, TokenBucket> entry : tokenBuckets.entrySet()) {
                TokenBucket bucket = entry.getValue();
                snapshot.add(
                        new TokenBucketSnapshot(entry.getKey(), bucket, bucket.lastSeenMs));
            }
            snapshot.sort(
                    Comparator.comparingLong(TokenBucketSnapshot::snappedLastSeenMs)
                            .thenComparing(
                                    snapped -> String.valueOf(snapped.senderUuid())));
            for (TokenBucketSnapshot snapped : snapshot) {
                if (nowMs - snapped.snappedLastSeenMs() > TOKEN_IDLE_EVICT_MS) {
                    tokenBuckets.remove(snapped.senderUuid(), snapped.bucket());
                }
            }
            for (TokenBucketSnapshot snapped : snapshot) {
                if (tokenBuckets.size() <= MAX_TOKEN_BUCKETS - 1) {
                    break;
                }
                tokenBuckets.remove(snapped.senderUuid(), snapped.bucket());
            }
        } finally {
            tokenBucketPruneInProgress.set(false);
        }
    }

    int trackedTokenBucketCount() {
        return tokenBuckets.size();
    }

    // ------------------------------------------------------------------ safe lookups

    private Set<String> safeRoles(UUID mcUuid) {
        if (mcUuid == null) {
            return Set.of();
        }
        try {
            Set<String> roles = roleLookup.apply(mcUuid);
            return roles == null ? Set.of() : roles;
        } catch (RuntimeException ex) {
            logger.fine("member role lookup failed: " + ex.getClass().getSimpleName());
            return Set.of();
        }
    }

    private boolean safeLinked(UUID mcUuid) {
        if (mcUuid == null) {
            return false;
        }
        try {
            return linkedLookup.test(mcUuid);
        } catch (RuntimeException ex) {
            logger.fine("linked lookup failed: " + ex.getClass().getSimpleName());
            return false;
        }
    }

    private boolean safeBanned(UUID mcUuid) {
        if (mcUuid == null) {
            return false;
        }
        try {
            return bannedLookup.test(mcUuid);
        } catch (RuntimeException ex) {
            // Fail closed: a broken ban lookup must not let web chat through.
            logger.warning("mc ban lookup failed: " + ex.getClass().getSimpleName());
            return true;
        }
    }

    private Optional<String> safeDiscordId(UUID mcUuid) {
        if (mcUuid == null) {
            return Optional.empty();
        }
        try {
            Optional<String> discordId = discordIdLookup.apply(mcUuid);
            if (discordId == null || discordId.isEmpty()) {
                return Optional.empty();
            }
            String value = discordId.get().strip();
            return SNOWFLAKE.matcher(value).matches() ? Optional.of(value) : Optional.empty();
        } catch (RuntimeException ex) {
            logger.fine("discord id lookup failed: " + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private Optional<Boolean> safeTimedOut(String discordUserId) {
        String guildId = "";
        try {
            guildId = guildIdSupplier.get();
        } catch (RuntimeException ignored) {
            guildId = "";
        }
        if (guildId == null) {
            guildId = "";
        }
        try {
            Optional<Boolean> timedOut = timedOutLookup.apply(discordUserId, guildId.strip());
            return timedOut == null ? Optional.empty() : timedOut;
        } catch (RuntimeException ex) {
            logger.fine("member timeout lookup failed: " + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private EmojiMeta toEmojiMetaQuietly(EmojiCatalog.Entry entry) {
        try {
            return new EmojiMeta(entry.id(), entry.name(), entry.alias(), entry.animated());
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private void markSeenQuietly(String messageId) {
        if (messageId == null || messageId.isBlank()) {
            return;
        }
        try {
            seenMessageSink.accept(messageId);
        } catch (RuntimeException ex) {
            logger.fine("seen message registration failed: " + ex.getClass().getSimpleName());
        }
    }

    private void notifyQuietly(String what, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException ex) {
            logger.warning(what + " failed: " + ex.getClass().getSimpleName());
        }
    }

    @Override
    public String toString() {
        return "DiscordHubMapChatBridge[catalogVersion="
                + emojiCatalogVersion()
                + ", chatListeners="
                + chatRelayListeners.size()
                + ", emojiListeners="
                + emojiCatalogListeners.size()
                + "]";
    }
}
