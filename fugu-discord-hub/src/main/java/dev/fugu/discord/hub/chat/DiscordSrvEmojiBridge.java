package dev.fugu.discord.hub.chat;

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
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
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
    private final BooleanSupplier forceExplicitOutboundTags;
    private final Map<String, Boolean> seenMessageIds =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_SEEN_MESSAGE_IDS;
                }
            };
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
        return body;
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
        return true;
    }

    private boolean markMessageSeen(String messageId) {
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
        } catch (ReflectiveOperationException | RuntimeException ex) {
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
        } catch (ReflectiveOperationException | RuntimeException ex) {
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

        @Subscribe(priority = ListenerPriority.NORMAL)
        public void onDiscordToGame(DiscordGuildMessagePostProcessEvent event) {
            if (event.isCancelled()) {
                return;
            }
            String messageId = "";
            String raw = "";
            boolean bot = false;
            String author = "discord";
            String authorId = "";
            try {
                if (event.getMessage() != null) {
                    if (event.getMessage().getId() != null) {
                        messageId = event.getMessage().getId();
                    }
                    if (event.getMessage().getContentRaw() != null) {
                        raw = event.getMessage().getContentRaw();
                    }
                }
                if (event.getAuthor() != null) {
                    bot = event.getAuthor().isBot();
                    if (event.getAuthor().getName() != null
                            && !event.getAuthor().getName().isBlank()) {
                        author = event.getAuthor().getName();
                    }
                    if (event.getAuthor().getId() != null) {
                        authorId = event.getAuthor().getId();
                    }
                }
            } catch (RuntimeException ex) {
                bridge.logger.fine("emoji discord read failed");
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
