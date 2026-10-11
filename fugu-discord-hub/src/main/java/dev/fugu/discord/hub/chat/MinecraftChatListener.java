package dev.fugu.discord.hub.chat;

import java.util.Objects;
import java.util.Optional;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;

/** D-068 format rewrite + D-067 sound + bridge record. */
public final class MinecraftChatListener implements Listener {
    private final BidirectionalChatBridge bridge;
    private final DiscordUsernameResolver usernames;
    private final ChatSoundService chatSound;
    private final PublicChatSink sink;

    public MinecraftChatListener(
            BidirectionalChatBridge bridge,
            DiscordUsernameResolver usernames,
            ChatSoundService chatSound,
            PublicChatSink sink) {
        this.bridge = Objects.requireNonNull(bridge);
        this.usernames = Objects.requireNonNull(usernames);
        this.chatSound = Objects.requireNonNull(chatSound);
        this.sink = sink == null ? PublicChatSink.NONE : sink;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        String raw = event.getMessage();
        Optional<String> discordUser = usernames.resolve(player.getUniqueId());
        String display =
                discordUser.isPresent()
                        ? LinkedChatFormatter.plainLinked(player.getName(), discordUser.get(), raw)
                        : LinkedChatFormatter.plainUnlinked(player.getName(), raw);
        // Show full D-068 line as the chat body (no separate name prefix).
        event.setFormat("%2$s");
        event.setMessage(display);

        if (PublicChat.keep(raw)) {
            bridge.record(
                    BidirectionalChatBridge.Direction.MINECRAFT_TO_DISCORD, player.getName(), raw);
            sink.accept("mc", player.getName(), raw, System.currentTimeMillis());
        }
        chatSound.notifyOthers(player.getUniqueId());
    }
}
