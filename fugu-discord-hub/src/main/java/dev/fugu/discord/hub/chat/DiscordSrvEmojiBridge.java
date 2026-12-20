package dev.fugu.discord.hub.chat;

import dev.fugu.api.map.MapChatBridgeSpi;
import dev.fugu.discord.hub.summary.SummarySources;
import github.scarsz.discordsrv.api.ListenerPriority;
import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.api.events.DiscordGuildMessagePostProcessEvent;
import github.scarsz.discordsrv.api.events.GameChatMessagePostProcessEvent;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.entity.Player;

/**
 * Bridges DiscordSRV chat bus for emoji rendering, D-068 outbound formatting, message-ID
 * deduplication, chat recording, and D-067 inbound notification sound.
 */
public final class DiscordSrvEmojiBridge {
    private static final int MAX_SEEN_MESSAGE_IDS = 256;
    private static final long PENDING_ECHO_TTL_MS = 15_000L;
    private static final int MAX_PENDING_ECHOES = 256;
    private static final String EMOJI_CHAR_CLASS =
            "[\\x{1F000}-\\x{1FAFF}"
                    + "\\u00A9\\u00AE\\u203C\\u2049\\u2122\\u2139"
                    + "\\u2194-\\u2199\\u21A9-\\u21AA\\u231A-\\u231B\\u2328\\u23CF"
                    + "\\u23E9-\\u23F3\\u23F8-\\u23FA\\u24C2\\u25AA-\\u25AB\\u25B6\\u25C0"
                    + "\\u25FB-\\u25FE\\u2600-\\u27BF\\u2B00-\\u2BFF\\u3030\\u303D\\u3297\\u3299]";
    private static final Pattern RAW_CUSTOM_TAG =
            Pattern.compile("<(a?):([A-Za-z0-9_]{2,32}):(\\d{17,20})>");
    private static final Pattern REWRITE_TOKEN =
            Pattern.compile(
                    "<(a?):([A-Za-z0-9_]{2,32}):(\\d{17,20})>"
                            + "|(?<![A-Za-z0-9_<]):(\\+1|-1|x|v|[A-Za-z0-9_]{2,32}):(?![0-9])"
                            + "|(?:[\\x{1F1E6}-\\x{1F1FF}]{2}|"
                            + EMOJI_CHAR_CLASS
                            + ")"
                            + "(?:[\\uFE0E\\uFE0F\\u20E3\\x{1F3FB}-\\x{1F3FF}]|\\u200D"
                            + EMOJI_CHAR_CLASS
                            + ")*");

    record RawCustomTag(String id, String name, boolean animated) {}

    private final Logger logger;
    private final EmojiCatalog catalog;
    private final BidirectionalChatBridge chat;
    private final PublicChatSink sink;
    private final Set<String> voiceChannelIds;
    private final BooleanSupplier emojiEnabled;
    private final DiscordUsernameResolver usernames;
    private final Function<String, Optional<UUID>> discordToMc;
    private final Function<UUID, Set<String>> mcToRoles;
    private final Predicate<UUID> isLinked;
    private final Consumer<UUID> onDiscordSound;
    private volatile Consumer<MapChatBridgeSpi.ChatRelayEvent> mapChatNotifier = event -> {};
    private final BooleanSupplier forceExplicitOutboundTags;
    private final Supplier<String> approvedWebhookGuildId;
    private final Supplier<String> approvedWebhookChannelId;
    private final Map<String, Boolean> seenMessageIds =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_SEEN_MESSAGE_IDS;
                }
            };
    private record PendingEcho(String fingerprint, long expiresAtMs, long sequence) {}

    // Keyed by per-send token so identical contents sent back-to-back each keep their own entry.
    private final ConcurrentHashMap<String, PendingEcho> pendingOutboundEchoes =
            new ConcurrentHashMap<>();
    private final AtomicLong pendingEchoSequence = new AtomicLong();
    private Object api;
    private Object listener;

    public DiscordSrvEmojiBridge(
            Logger logger,
            EmojiCatalog catalog,
            BidirectionalChatBridge chat,
            PublicChatSink sink,
            Set<String> voiceChannelIds) {
        this(
                logger,
                catalog,
                chat,
                sink,
                voiceChannelIds,
                () -> true,
                new DiscordUsernameResolver(logger),
                id -> Optional.empty(),
                uuid -> Set.of(),
                uuid -> false,
                uuid -> {});
    }

    public DiscordSrvEmojiBridge(
            Logger logger,
            EmojiCatalog catalog,
            BidirectionalChatBridge chat,
            PublicChatSink sink,
            Set<String> voiceChannelIds,
            BooleanSupplier emojiEnabled,
            DiscordUsernameResolver usernames,
            Function<String, Optional<UUID>> discordToMc,
            Function<UUID, Set<String>> mcToRoles,
            Predicate<UUID> isLinked,
            Consumer<UUID> onDiscordSound) {
        this(
                logger,
                catalog,
                chat,
                sink,
                voiceChannelIds,
                emojiEnabled,
                usernames,
                discordToMc,
                mcToRoles,
                isLinked,
                onDiscordSound,
                () -> false);
    }

    public DiscordSrvEmojiBridge(
            Logger logger,
            EmojiCatalog catalog,
            BidirectionalChatBridge chat,
            PublicChatSink sink,
            Set<String> voiceChannelIds,
            BooleanSupplier emojiEnabled,
            DiscordUsernameResolver usernames,
            Function<String, Optional<UUID>> discordToMc,
            Function<UUID, Set<String>> mcToRoles,
            Predicate<UUID> isLinked,
            Consumer<UUID> onDiscordSound,
            BooleanSupplier forceExplicitOutboundTags) {
        this(
                logger,
                catalog,
                chat,
                sink,
                voiceChannelIds,
                emojiEnabled,
                usernames,
                discordToMc,
                mcToRoles,
                isLinked,
                onDiscordSound,
                forceExplicitOutboundTags,
                () -> "",
                () -> "");
    }

    public DiscordSrvEmojiBridge(
            Logger logger,
            EmojiCatalog catalog,
            BidirectionalChatBridge chat,
            PublicChatSink sink,
            Set<String> voiceChannelIds,
            BooleanSupplier emojiEnabled,
            DiscordUsernameResolver usernames,
            Function<String, Optional<UUID>> discordToMc,
            Function<UUID, Set<String>> mcToRoles,
            Predicate<UUID> isLinked,
            Consumer<UUID> onDiscordSound,
            BooleanSupplier forceExplicitOutboundTags,
            Supplier<String> approvedWebhookGuildId,
            Supplier<String> approvedWebhookChannelId) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.chat = Objects.requireNonNull(chat, "chat");
        this.sink = sink == null ? PublicChatSink.NONE : sink;
        this.voiceChannelIds = voiceChannelIds == null ? Set.of() : Set.copyOf(voiceChannelIds);
        this.emojiEnabled = emojiEnabled == null ? () -> true : emojiEnabled;
        this.usernames = usernames;
        this.discordToMc = discordToMc == null ? id -> Optional.empty() : discordToMc;
        this.mcToRoles = mcToRoles == null ? uuid -> Set.of() : mcToRoles;
        this.isLinked = isLinked == null ? uuid -> false : isLinked;
        this.onDiscordSound = onDiscordSound == null ? uuid -> {} : onDiscordSound;
        this.forceExplicitOutboundTags =
                forceExplicitOutboundTags == null ? () -> false : forceExplicitOutboundTags;
        this.approvedWebhookGuildId =
                approvedWebhookGuildId == null ? () -> "" : approvedWebhookGuildId;
        this.approvedWebhookChannelId =
                approvedWebhookChannelId == null ? () -> "" : approvedWebhookChannelId;
    }

    /** @return false when DiscordSRV is not ready yet */ 
    public boolean trySubscribe() {
        if (listener != null) {
            return true;
        }
        try {
            Class<?> srv = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            if (srv.getMethod("getPlugin").invoke(null) == null) {
                return false;
            }
            Object apiObj = srv.getField("api").get(null);
            if (apiObj == null) {
                return false;
            }
            Listener hook = new Listener(this);
            apiObj.getClass().getMethod("subscribe", Object.class).invoke(apiObj, hook);
            this.api = apiObj;
            this.listener = hook;
            return true;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("emoji hook", ex);
        }
    }

    public void unsubscribe() {
        Object apiObj = this.api;
        Object hook = this.listener;
        this.api = null;
        this.listener = null;
        if (apiObj == null || hook == null) {
            return;
        }
        try {
            apiObj.getClass().getMethod("unsubscribe", Object.class).invoke(apiObj, hook);
        } catch (ReflectiveOperationException ex) {
            logger.fine("emoji unsubscribe failed");
        }
    }

    String transformOutbound(UUID playerUuid, String playerName, String processed, boolean webhookMode) {
        return transformOutbound(
                playerUuid, playerName, processed, webhookMode, isRawMessageOnlyFormat());
    }

    String transformOutbound(
            UUID playerUuid,
            String playerName,
            String processed,
            boolean webhookMode,
            boolean rawMessageOnlyFormat) {
        if (processed == null) {
            return null;
        }
        String body = processed;
        if (emojiEnabled.getAsBoolean()) {
            Set<String> roles =
                    playerUuid == null ? Set.of() : safeRoles(mcToRoles, playerUuid);
            boolean linked = playerUuid != null && isLinked.test(playerUuid);
            body =
                    EmojiText.prepareForDiscordSrv(
                            processed,
                            catalog,
                            roles,
                            linked,
                            forceExplicitOutboundTags.getAsBoolean());
        }
        if (LinkedChatFormatter.shouldPrefixDiscordOutbound(
                webhookMode, rawMessageOnlyFormat, body, playerName)) {
            Optional<String> discordUser =
                    (playerUuid == null || usernames == null)
                            ? Optional.empty()
                            : usernames.resolve(playerUuid);
            body = LinkedChatFormatter.formatForDiscord(playerName, discordUser, body);
        }
        if (webhookMode) {
            body = PlayerChatWebhookGate.neutralizeMentions(body);
        }
        return body;
    }

    /** Wires confirmed Discord chat to the map web-chat relay (no-op by default). */
    public void setMapChatNotifier(Consumer<MapChatBridgeSpi.ChatRelayEvent> mapChatNotifier) {
        this.mapChatNotifier = mapChatNotifier == null ? event -> {} : mapChatNotifier;
    }

    boolean recordDiscordToGame(
            String messageId,
            String raw,
            boolean bot,
            String author,
            String authorId,
            String channelId) {
        if (!markMessageSeen(messageId)) {
            return false;
        }
        if (consumePendingOutboundEcho(channelId, raw, System.currentTimeMillis())) {
            // Echo of our own outbound (web-originated) message that arrived before the JDA
            // success callback could register its message ID. Suppress it exactly once.
            return false;
        }
        if (bot || !PublicChat.keep(raw)) {
            return false;
        }
        if (SummarySources.voiceChannel(channelId, voiceChannelIds)) {
            return false;
        }
        String safeAuthor = LinkedChatFormatter.safeDiscordSender(author);
        String shown = EmojiText.toMinecraft(raw);
        chat.record(BidirectionalChatBridge.Direction.DISCORD_TO_MINECRAFT, safeAuthor, shown);
        sink.accept(SummarySources.DC, safeAuthor, shown, System.currentTimeMillis());
        UUID linkedMcUuid =
                (authorId == null || authorId.isBlank())
                        ? null
                        : discordToMc.apply(authorId).orElse(null);
        onDiscordSound.accept(linkedMcUuid);
        notifyMapChat(linkedMcUuid, safeAuthor, raw);
        return true;
    }

    private void notifyMapChat(UUID linkedMcUuid, String safeAuthor, String raw) {
        try {
            String web = DiscordHubMapChatBridge.discordToWebMessage(raw, catalog);
            if (web.isEmpty()) {
                return;
            }
            mapChatNotifier.accept(
                    new MapChatBridgeSpi.ChatRelayEvent(
                            MapChatBridgeSpi.SOURCE_DISCORD,
                            linkedMcUuid,
                            DiscordHubMapChatBridge.sanitizeSenderName(safeAuthor),
                            web,
                            System.currentTimeMillis()));
        } catch (RuntimeException ignored) {
            // Web relay must never break the Discord-to-game bridge.
        }
    }

    /**
     * Registers a Discord message ID as already seen so its echo back through DiscordSRV is
     * deduplicated (used for web-originated messages posted by the map chat bridge).
     *
     * @return {@code true} when the ID was newly recorded (or blank), {@code false} on duplicate
     */
    public boolean markMessageSeen(String messageId) {
        if (messageId == null || messageId.isBlank()) {
            return true;
        }
        synchronized (seenMessageIds) {
            if (seenMessageIds.containsKey(messageId)) {
                return false;
            }
            seenMessageIds.put(messageId, Boolean.TRUE);
            return true;
        }
    }

    /**
     * Pre-registers an outbound message fingerprint before it is queued to Discord, so the
     * DiscordSRV echo is suppressed even when it arrives before the send-success callback has
     * registered the Discord message ID via {@link #markMessageSeen(String)}.
     *
     * <p>Every send gets its own token, so back-to-back sends of identical content never
     * overwrite each other: cancelling or clearing one send leaves the others intact. The
     * caller should {@link #clearPendingOutboundEcho(String) clear} the returned token once the
     * send settles (success callback, after ID registration, or failure) and rely on {@link
     * #consumePendingOutboundEcho} only while the echo is still in flight.
     *
     * @return the per-send token, or {@code null} when nothing was registered
     */
    public String registerPendingOutboundEcho(String channelId, String content) {
        if (content == null || content.isEmpty()) {
            return null;
        }
        long now = System.currentTimeMillis();
        prunePendingOutboundEchoes(now);
        while (pendingOutboundEchoes.size() >= MAX_PENDING_ECHOES) {
            String eldestToken = null;
            long eldestSequence = Long.MAX_VALUE;
            for (Map.Entry<String, PendingEcho> entry : pendingOutboundEchoes.entrySet()) {
                long sequence = entry.getValue().sequence();
                if (sequence < eldestSequence) {
                    eldestSequence = sequence;
                    eldestToken = entry.getKey();
                }
            }
            if (eldestToken == null) {
                break;
            }
            pendingOutboundEchoes.remove(eldestToken);
        }
        String token = UUID.randomUUID().toString();
        pendingOutboundEchoes.put(
                token,
                new PendingEcho(
                        echoFingerprint(channelId, content),
                        now + PENDING_ECHO_TTL_MS,
                        pendingEchoSequence.incrementAndGet()));
        return token;
    }

    /**
     * Cancels the oldest pending echo for this fingerprint (e.g. after a send failure). Removes
     * at most one token, so a second in-flight send of the same content keeps its fingerprint.
     */
    public void cancelPendingOutboundEcho(String channelId, String content) {
        if (content == null || content.isEmpty()) {
            return;
        }
        removeOldestPendingEcho(echoFingerprint(channelId, content));
    }

    /**
     * Removes exactly the pending echo registered for {@code token} (send settled: success
     * callback after message-ID registration, or failure). No-op for unknown/blank tokens.
     */
    public void clearPendingOutboundEcho(String token) {
        if (token == null || token.isEmpty()) {
            return;
        }
        pendingOutboundEchoes.remove(token);
    }

    boolean consumePendingOutboundEcho(String channelId, String content, long nowMs) {
        if (content == null || content.isEmpty()) {
            return false;
        }
        String fingerprint = echoFingerprint(channelId, content);
        while (true) {
            Map.Entry<String, PendingEcho> oldest = oldestPendingEcho(fingerprint);
            if (oldest == null) {
                return false;
            }
            if (!pendingOutboundEchoes.remove(oldest.getKey(), oldest.getValue())) {
                continue;
            }
            if (nowMs <= oldest.getValue().expiresAtMs()) {
                return true;
            }
            // Expired head dropped; check the next token for this fingerprint.
        }
    }

    private Map.Entry<String, PendingEcho> oldestPendingEcho(String fingerprint) {
        Map.Entry<String, PendingEcho> oldest = null;
        for (Map.Entry<String, PendingEcho> entry : pendingOutboundEchoes.entrySet()) {
            PendingEcho pending = entry.getValue();
            if (!pending.fingerprint().equals(fingerprint)) {
                continue;
            }
            if (oldest == null || pending.sequence() < oldest.getValue().sequence()) {
                oldest = entry;
            }
        }
        return oldest;
    }

    private void removeOldestPendingEcho(String fingerprint) {
        Map.Entry<String, PendingEcho> oldest = oldestPendingEcho(fingerprint);
        if (oldest != null) {
            pendingOutboundEchoes.remove(oldest.getKey(), oldest.getValue());
        }
    }

    private void prunePendingOutboundEchoes(long nowMs) {
        pendingOutboundEchoes
                .entrySet()
                .removeIf(entry -> nowMs > entry.getValue().expiresAtMs());
    }

    private static String echoFingerprint(String channelId, String content) {
        return (channelId == null ? "" : channelId) + "\n" + content;
    }

    int pendingOutboundEchoCount() {
        return pendingOutboundEchoes.size();
    }

    private static Set<String> safeRoles(Function<UUID, Set<String>> lookup, UUID uuid) {
        try {
            Set<String> roles = lookup.apply(uuid);
            return roles == null ? Set.of() : roles;
        } catch (RuntimeException ex) {
            return Set.of();
        }
    }

    private static boolean isWebhookDeliveryEnabled() {
        try {
            Class<?> srv = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            Object config = srv.getMethod("config").invoke(null);
            if (config == null) {
                return false;
            }
            Object result =
                    config.getClass()
                            .getMethod("getBoolean", String.class)
                            .invoke(config, "Experiment_WebhookChatMessageDelivery");
            return Boolean.TRUE.equals(result);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean isRawMessageOnlyFormat() {
        try {
            Class<?> srv = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            Object config = srv.getMethod("config").invoke(null);
            if (config == null) {
                return false;
            }
            var getString = config.getClass().getMethod("getString", String.class);
            Object primary = getString.invoke(config, "MinecraftChatToDiscordMessageFormat");
            Object noGroup =
                    getString.invoke(config, "MinecraftChatToDiscordMessageFormatNoPrimaryGroup");
            return isRawMessageOnly(primary) && (noGroup == null || isRawMessageOnly(noGroup));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean isRawMessageOnly(Object value) {
        return value instanceof String str && "%message%".equals(str.strip());
    }

    static Map<String, ArrayDeque<RawCustomTag>> extractRawCustomTags(String raw) {
        if (raw == null || raw.isEmpty()) {
            return Map.of();
        }
        Matcher matcher = RAW_CUSTOM_TAG.matcher(raw);
        Map<String, ArrayDeque<RawCustomTag>> tags = new LinkedHashMap<>();
        while (matcher.find()) {
            boolean animated = "a".equals(matcher.group(1));
            String name = matcher.group(2);
            String id = matcher.group(3);
            tags.computeIfAbsent(name.toLowerCase(Locale.ROOT), k -> new ArrayDeque<>())
                    .addLast(new RawCustomTag(id, name, animated));
        }
        return tags;
    }

    private static void consumeMatchingTag(
            Map<String, ArrayDeque<RawCustomTag>> rawTags, String name, String id) {
        if (rawTags == null || rawTags.isEmpty() || name == null) {
            return;
        }
        ArrayDeque<RawCustomTag> queue = rawTags.get(name.toLowerCase(Locale.ROOT));
        if (queue == null || queue.isEmpty()) {
            return;
        }
        var it = queue.iterator();
        while (it.hasNext()) {
            if (it.next().id().equals(id)) {
                it.remove();
                return;
            }
        }
        queue.pollFirst();
    }

    private static RawCustomTag pollShortcodeTag(
            Map<String, ArrayDeque<RawCustomTag>> rawTags, String shortcode) {
        if (rawTags == null || rawTags.isEmpty() || shortcode == null) {
            return null;
        }
        ArrayDeque<RawCustomTag> queue = rawTags.get(shortcode.toLowerCase(Locale.ROOT));
        if (queue == null || queue.isEmpty()) {
            return null;
        }
        return queue.pollFirst();
    }

    private record CustomReplacement(String colonAlias, String insertion) {}

    private static CustomReplacement customReplacement(String id, String rawName, EmojiCatalog catalog) {
        EmojiCatalog.Entry entry = catalog == null ? null : catalog.byId(id).orElse(null);
        String alias = entry != null ? entry.alias() : rawName;
        return new CustomReplacement(
                ":" + alias + ":", LinkedChatFormatter.EMOJI_INSERTION_PREFIX + id + ":" + alias);
    }

    private static String plainReplacement(String matched, String shortcode, EmojiCatalog catalog) {
        if (shortcode != null) {
            if (catalog != null && catalog.byAlias(shortcode).isPresent()) {
                return matched;
            }
            return EmojiText.toMinecraft(matched, Set.of());
        }
        return EmojiText.toMinecraft(matched, Set.of());
    }

    static net.kyori.adventure.text.Component rewritePaperComponent(
            net.kyori.adventure.text.Component component, EmojiCatalog catalog) {
        return rewritePaperComponent(component, catalog, Map.of());
    }

    static net.kyori.adventure.text.Component rewritePaperComponent(
            net.kyori.adventure.text.Component component,
            EmojiCatalog catalog,
            Map<String, ArrayDeque<RawCustomTag>> rawTags) {
        if (component == null) {
            return null;
        }
        return component.replaceText(
                builder ->
                        builder.match(REWRITE_TOKEN)
                                .replacement(
                                        (match, textBuilder) -> {
                                            String tagId = match.group(3);
                                            if (tagId != null) {
                                                consumeMatchingTag(rawTags, match.group(2), tagId);
                                                CustomReplacement rep =
                                                        customReplacement(
                                                                tagId, match.group(2), catalog);
                                                return applyPaperCustom(textBuilder, rep);
                                            }
                                            String shortcode = match.group(4);
                                            RawCustomTag rawTag =
                                                    pollShortcodeTag(rawTags, shortcode);
                                            if (rawTag != null) {
                                                CustomReplacement rep =
                                                        customReplacement(
                                                                rawTag.id(), rawTag.name(), catalog);
                                                return applyPaperCustom(textBuilder, rep);
                                            }
                                            String replaced =
                                                    plainReplacement(
                                                            match.group(), shortcode, catalog);
                                            return textBuilder.content(replaced);
                                        }));
    }

    private static net.kyori.adventure.text.ComponentLike applyPaperCustom(
            net.kyori.adventure.text.TextComponent.Builder textBuilder, CustomReplacement rep) {
        return textBuilder
                .content(rep.colonAlias())
                .insertion(rep.insertion())
                .hoverEvent(
                        net.kyori.adventure.text.event.HoverEvent.showText(
                                net.kyori.adventure.text.Component.text(rep.colonAlias())));
    }

    public static final class Listener {
        private final DiscordSrvEmojiBridge bridge;

        static github.scarsz.discordsrv.dependencies.kyori.adventure.text.Component
                rewriteDiscordSrvComponent(
                        github.scarsz.discordsrv.dependencies.kyori.adventure.text.Component
                                component,
                        EmojiCatalog catalog) {
            return rewriteDiscordSrvComponent(component, catalog, Map.of());
        }

        static github.scarsz.discordsrv.dependencies.kyori.adventure.text.Component
                rewriteDiscordSrvComponent(
                        github.scarsz.discordsrv.dependencies.kyori.adventure.text.Component
                                component,
                        EmojiCatalog catalog,
                        Map<String, ArrayDeque<RawCustomTag>> rawTags) {
            if (component == null) {
                return null;
            }
            return component.replaceText(
                    builder ->
                            builder.match(REWRITE_TOKEN)
                                    .replacement(
                                            (match, textBuilder) -> {
                                                String tagId = match.group(3);
                                                if (tagId != null) {
                                                    consumeMatchingTag(
                                                            rawTags, match.group(2), tagId);
                                                    CustomReplacement rep =
                                                            customReplacement(
                                                                    tagId,
                                                                    match.group(2),
                                                                    catalog);
                                                    return applyDiscordSrvCustom(textBuilder, rep);
                                                }
                                                String shortcode = match.group(4);
                                                RawCustomTag rawTag =
                                                        pollShortcodeTag(rawTags, shortcode);
                                                if (rawTag != null) {
                                                    CustomReplacement rep =
                                                            customReplacement(
                                                                    rawTag.id(),
                                                                    rawTag.name(),
                                                                    catalog);
                                                    return applyDiscordSrvCustom(textBuilder, rep);
                                                }
                                                String replaced =
                                                        plainReplacement(
                                                                match.group(), shortcode, catalog);
                                                return textBuilder.content(replaced);
                                            }));
        }

        private static github.scarsz.discordsrv.dependencies.kyori.adventure.text.ComponentLike
                applyDiscordSrvCustom(
                        github.scarsz.discordsrv.dependencies.kyori.adventure.text.TextComponent
                                        .Builder
                                textBuilder,
                        CustomReplacement rep) {
            return textBuilder
                    .content(rep.colonAlias())
                    .insertion(rep.insertion())
                    .hoverEvent(
                            github.scarsz.discordsrv.dependencies.kyori.adventure.text.event
                                    .HoverEvent.showText(
                                    github.scarsz.discordsrv.dependencies.kyori.adventure.text
                                            .Component.text(rep.colonAlias())));
        }

        Listener(DiscordSrvEmojiBridge bridge) {
            this.bridge = bridge;
        }

        @Subscribe(priority = ListenerPriority.NORMAL)
        public void onGameToDiscord(GameChatMessagePostProcessEvent event) {
            if (event.isCancelled()) {
                return;
            }
            String processed = event.getProcessedMessage();
            if (processed == null) {
                return;
            }
            Player player = event.getPlayer();
            UUID playerUuid = player == null ? null : player.getUniqueId();
            String playerName = player == null ? "" : player.getName();
            boolean webhookMode = isWebhookDeliveryEnabled();
            String next = bridge.transformOutbound(playerUuid, playerName, processed, webhookMode);
            if (next != null && !next.equals(processed)) {
                event.setProcessedMessage(next);
            }
        }

        @Subscribe(priority = ListenerPriority.MONITOR)
        public void onGameToDiscordWebhookGate(GameChatMessagePostProcessEvent event) {
            if (event == null || event.isCancelled()) {
                return;
            }
            PlayerChatWebhookGate.Decision decision;
            try {
                decision =
                        PlayerChatWebhookGate.evaluateLive(
                                event.getChannel(),
                                bridge.approvedWebhookGuildId,
                                bridge.approvedWebhookChannelId);
            } catch (RuntimeException | LinkageError ex) {
                decision =
                        new PlayerChatWebhookGate.Decision(
                                false, true, PlayerChatWebhookGate.DenyReason.GATE_UNCONFIRMED);
            }
            if (decision == null) {
                decision =
                        new PlayerChatWebhookGate.Decision(
                                false, true, PlayerChatWebhookGate.DenyReason.GATE_UNCONFIRMED);
            }
            if (!decision.allow()) {
                try {
                    event.setCancelled(true);
                } catch (RuntimeException ignored) {
                    // The fixed denial log below is the only observable outcome.
                }
                bridge.logger.warning(decision.denyLogLine());
                return;
            }
            if (!decision.gateActive()) {
                return;
            }
            String processed = event.getProcessedMessage();
            if (processed != null) {
                String neutralized = PlayerChatWebhookGate.neutralizeMentions(processed);
                if (!neutralized.equals(processed)) {
                    event.setProcessedMessage(neutralized);
                }
            }
        }

        @Subscribe(priority = ListenerPriority.NORMAL)
        public void onDiscordToGame(DiscordGuildMessagePostProcessEvent event) {
            if (event.isCancelled()) {
                return;
            }
            String messageId = "";
            String raw = "";
            boolean bot = true;
            String author = "discord";
            String authorId = "";
            boolean authorResolved = false;
            try {
                if (event.getMessage() != null) {
                    if (event.getMessage().getId() != null) {
                        messageId = event.getMessage().getId();
                    }
                    if (event.getMessage().getContentRaw() != null) {
                        raw = event.getMessage().getContentRaw();
                    }
                }
                var discordAuthor = event.getAuthor();
                if (discordAuthor != null) {
                    bot = discordAuthor.isBot();
                    if (discordAuthor.getName() != null
                            && !discordAuthor.getName().isBlank()) {
                        author = discordAuthor.getName();
                    }
                    if (discordAuthor.getId() != null) {
                        authorId = discordAuthor.getId();
                    }
                    authorResolved = true;
                }
            } catch (RuntimeException ex) {
                bridge.logger.fine("emoji discord read failed");
            }
            if (!authorResolved) {
                // Fail closed: never rewrite or relay a message whose author is unverified.
                return;
            }
            if (bridge.emojiEnabled.getAsBoolean()) {
                var mcMessage = event.getMinecraftMessage();
                if (mcMessage != null) {
                    Map<String, ArrayDeque<RawCustomTag>> rawTags = extractRawCustomTags(raw);
                    var rewritten =
                            rewriteDiscordSrvComponent(mcMessage, bridge.catalog, rawTags);
                    if (rewritten != null && !rewritten.equals(mcMessage)) {
                        event.setMinecraftMessage(rewritten);
                    }
                }
            }
            String channelId = channelId(event);
            bridge.recordDiscordToGame(messageId, raw, bot, author, authorId, channelId);
        }

        private static String channelId(DiscordGuildMessagePostProcessEvent event) {
            try {
                if (event.getChannel() == null || event.getChannel().getId() == null) {
                    return "";
                }
                return event.getChannel().getId();
            } catch (RuntimeException ex) {
                return "";
            }
        }
    }
}
