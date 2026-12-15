package dev.fugu.discord.hub.chat;

import dev.fugu.api.map.MapChatBridgeSpi;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.plugin.Plugin;

/**
 * Paper {@link AsyncChatEvent} renderer for D-068 + inline custom emoji insertion, non-destructive
 * legacy observation fallback, D-067 sound trigger, and chat bridge recording.
 */
public final class MinecraftChatListener implements Listener {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();
    private static final long DEDUP_WINDOW_MS = 200L;
    private static final long PRUNE_AFTER_MS = 5_000L;

    private record RecentChat(String raw, long timestampMs) {}

    private final BidirectionalChatBridge bridge;
    private final DiscordUsernameResolver usernames;
    private final ChatSoundService chatSound;
    private final PublicChatSink sink;
    private final EmojiCatalog catalog;
    private final Plugin plugin;
    private final Consumer<Player> wave2Cue;
    private final Function<UUID, Set<String>> mcToRoles;
    private final Predicate<UUID> isLinked;
    private volatile Consumer<MapChatBridgeSpi.ChatRelayEvent> mapChatNotifier = event -> {};
    private final ConcurrentHashMap<UUID, RecentChat> recentByPlayer = new ConcurrentHashMap<>();

    public MinecraftChatListener(
            BidirectionalChatBridge bridge,
            DiscordUsernameResolver usernames,
            ChatSoundService chatSound,
            PublicChatSink sink) {
        this(bridge, usernames, chatSound, sink, new EmojiCatalog(), null, null);
    }

    public MinecraftChatListener(
            BidirectionalChatBridge bridge,
            DiscordUsernameResolver usernames,
            ChatSoundService chatSound,
            PublicChatSink sink,
            EmojiCatalog catalog,
            Plugin plugin,
            Consumer<Player> wave2Cue) {
        this(
                bridge,
                usernames,
                chatSound,
                sink,
                catalog,
                plugin,
                wave2Cue,
                uuid -> Set.of(),
                uuid -> false);
    }

    public MinecraftChatListener(
            BidirectionalChatBridge bridge,
            DiscordUsernameResolver usernames,
            ChatSoundService chatSound,
            PublicChatSink sink,
            EmojiCatalog catalog,
            Plugin plugin,
            Consumer<Player> wave2Cue,
            Function<UUID, Set<String>> mcToRoles,
            Predicate<UUID> isLinked) {
        this.bridge = Objects.requireNonNull(bridge, "bridge");
        this.usernames = Objects.requireNonNull(usernames, "usernames");
        this.chatSound = Objects.requireNonNull(chatSound, "chatSound");
        this.sink = sink == null ? PublicChatSink.NONE : sink;
        this.catalog = catalog == null ? new EmojiCatalog() : catalog;
        this.plugin = plugin;
        this.wave2Cue = wave2Cue;
        this.mcToRoles = mcToRoles == null ? uuid -> Set.of() : mcToRoles;
        this.isLinked = isLinked == null ? uuid -> false : isLinked;
    }

    /** Wires confirmed Minecraft chat to the map web-chat relay (no-op by default). */
    public void setMapChatNotifier(Consumer<MapChatBridgeSpi.ChatRelayEvent> mapChatNotifier) {
        this.mapChatNotifier = mapChatNotifier == null ? event -> {} : mapChatNotifier;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAsyncChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        UUID playerId = player.getUniqueId();
        Optional<String> discordUser = usernames.resolve(playerId);
        Set<String> senderRoles = safeRoles(mcToRoles, playerId);
        boolean linked = safeLinked(isLinked, playerId);
        event.renderer(
                (source, sourceDisplayName, message, viewer) -> {
                    String body = message == null ? "" : PLAIN.serialize(message);
                    return LinkedChatFormatter.formatWithEmojis(
                            source.getName(),
                            discordUser,
                            body,
                            true,
                            catalog,
                            entry -> catalog.canUse(entry, senderRoles, linked));
                });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAsyncChatMonitor(AsyncChatEvent event) {
        Player player = event.getPlayer();
        String raw = event.message() == null ? "" : PLAIN.serialize(event.message());
        recordAndNotify(player.getUniqueId(), player.getName(), raw);
    }

    private static Set<String> safeRoles(Function<UUID, Set<String>> lookup, UUID uuid) {
        try {
            Set<String> roles = lookup.apply(uuid);
            return roles == null ? Set.of() : roles;
        } catch (RuntimeException ex) {
            return Set.of();
        }
    }

    private static boolean safeLinked(Predicate<UUID> lookup, UUID uuid) {
        try {
            return lookup.test(uuid);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLegacyChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        recordAndNotify(player.getUniqueId(), player.getName(), event.getMessage());
    }

    void recordAndNotify(UUID playerId, String playerName, String raw) {
        if (playerId == null || raw == null) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean[] duplicate = {false};
        recentByPlayer.compute(
                playerId,
                (id, prev) -> {
                    if (prev != null
                            && prev.raw().equals(raw)
                            && (now - prev.timestampMs()) < DEDUP_WINDOW_MS) {
                        duplicate[0] = true;
                        return prev;
                    }
                    return new RecentChat(raw, now);
                });
        if (duplicate[0]) {
            return;
        }
        if (recentByPlayer.size() > 256) {
            pruneStale(now);
        }
        String name = playerName == null ? "?" : playerName;
        if (PublicChat.keep(raw)) {
            bridge.record(
                    BidirectionalChatBridge.Direction.MINECRAFT_TO_DISCORD, name, raw);
            sink.accept("mc", name, raw, now);
            notifyMapChat(playerId, name, raw, now);
        }
        chatSound.notifyOthers(playerId, plugin, wave2Cue);
    }

    private void notifyMapChat(UUID playerId, String playerName, String raw, long now) {
        try {
            String web =
                    DiscordHubMapChatBridge.mcToWebMessage(
                            raw, catalog, safeRoles(mcToRoles, playerId), safeLinked(isLinked, playerId));
            if (web.isEmpty()) {
                return;
            }
            mapChatNotifier.accept(
                    new MapChatBridgeSpi.ChatRelayEvent(
                            MapChatBridgeSpi.SOURCE_MC,
                            playerId,
                            DiscordHubMapChatBridge.sanitizeSenderName(playerName),
                            web,
                            now));
        } catch (RuntimeException ignored) {
            // Web relay must never break Minecraft chat recording.
        }
    }

    private void pruneStale(long now) {
        Iterator<Map.Entry<UUID, RecentChat>> it = recentByPlayer.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, RecentChat> entry = it.next();
            if (now - entry.getValue().timestampMs() > PRUNE_AFTER_MS) {
                it.remove();
            }
        }
    }
}
