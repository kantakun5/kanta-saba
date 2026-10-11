package dev.fugu.media.bridge;

import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.api.events.DiscordGuildMessageReceivedEvent;
import github.scarsz.discordsrv.dependencies.jda.api.entities.Message;
import github.scarsz.discordsrv.dependencies.jda.api.entities.TextChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Bukkit;

/**
 * DiscordSRV listener. Loaded only after the DiscordSRV plugin is present.
 * Subscribes through {@code DiscordSRV.api}, not Bukkit's HandlerList.
 */
public final class DiscordSrvImageHooks {
    private static final AtomicReference<Listener> LISTENER = new AtomicReference<>();

    private DiscordSrvImageHooks() {}

    public static boolean subscribe(FuguMediaBridgePlugin plugin) {
        if (plugin.getServer().getPluginManager().getPlugin("DiscordSRV") == null) {
            return false;
        }
        if (LISTENER.get() != null) {
            return true;
        }
        Listener created = new Listener(plugin);
        DiscordSRV.api.subscribe(created);
        LISTENER.set(created);
        plugin.getLogger().info("Discord image listen attached (click-to-load, no auto display)");
        return true;
    }

    public static void unsubscribe() {
        Listener current = LISTENER.getAndSet(null);
        if (current == null) {
            return;
        }
        try {
            DiscordSRV.api.unsubscribe(current);
        } catch (RuntimeException ignored) {
            // plugin already gone
        }
    }

    public static final class Listener {
        private final FuguMediaBridgePlugin plugin;

        Listener(FuguMediaBridgePlugin plugin) {
            this.plugin = plugin;
        }

        @Subscribe
        public void onDiscordMessage(DiscordGuildMessageReceivedEvent event) {
            try {
                handle(event);
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("discord image listen: " + ex.getClass().getSimpleName());
            }
        }

        private void handle(DiscordGuildMessageReceivedEvent event) {
            Message message = event.getMessage();
            if (message == null) {
                return;
            }
            boolean linked = linked(event.getChannel());
            String content = message.getContentRaw() == null ? "" : message.getContentRaw();
            String author = "Discord";
            if (event.getAuthor() != null && event.getAuthor().getName() != null) {
                author = event.getAuthor().getName();
            }
            List<DiscordAttachmentFilter.View> views = new ArrayList<>();
            for (Message.Attachment attachment : message.getAttachments()) {
                views.add(
                        new DiscordAttachmentFilter.View(
                                attachment.getUrl(),
                                attachment.getFileName(),
                                attachment.getContentType(),
                                attachment.getSize(),
                                attachment.isImage()));
            }
            List<DiscordAttachmentFilter.View> accepted =
                    DiscordAttachmentFilter.select(views, message.isWebhookMessage(), content, linked);
            if (accepted.isEmpty()) {
                return;
            }
            String who = author;
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                for (DiscordAttachmentFilter.View view : accepted) {
                                    DiscordImageOffers.offer(who, view.url(), view.filename(), view.size());
                                }
                            });
        }

        private static boolean linked(TextChannel channel) {
            if (channel == null) {
                return false;
            }
            try {
                DiscordSRV srv = DiscordSRV.getPlugin();
                if (srv == null) {
                    return false;
                }
                TextChannel main = srv.getMainTextChannel();
                if (main != null && channel.getId().equals(main.getId())) {
                    return true;
                }
                String dest = srv.getDestinationGameChannelNameForTextChannel(channel);
                return dest != null && !dest.isBlank();
            } catch (RuntimeException ex) {
                return false;
            }
        }
    }
}
