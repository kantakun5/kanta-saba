package dev.fugu.discord.hub.summary;

import dev.fugu.discord.hub.chat.EmojiText;
import dev.fugu.discord.hub.chat.PublicChat;
import dev.fugu.discord.hub.chat.PublicChatSink;
import github.scarsz.discordsrv.api.ListenerPriority;
import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.api.events.DiscordGuildMessageReceivedEvent;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Logger;

/**
 * Reads guild text messages DiscordSRV already receives. Voice-channel ids from config are stored
 * as {@code vc}. Linked Minecraft channels stay on the post-process path as {@code dc}.
 *
 * <p>DiscordSRV 1.30 publishes {@link DiscordGuildMessageReceivedEvent} only for JDA text channels.
 * Voice chats that never arrive as those events are skipped.
 */
public final class SummaryVoiceFeed {
    private final Logger logger;
    private final Set<String> voiceIds;
    private final PublicChatSink sink;
    private Object api;
    private Object listener;
    private boolean logged;

    public SummaryVoiceFeed(Logger logger, Set<String> voiceIds, PublicChatSink sink) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.voiceIds = voiceIds == null ? Set.of() : Set.copyOf(voiceIds);
        this.sink = sink == null ? PublicChatSink.NONE : sink;
    }

    public int channelCount() {
        return voiceIds.size();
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
            Listener hook = new Listener(voiceIds, sink);
            apiObj.getClass().getMethod("subscribe", Object.class).invoke(apiObj, hook);
            this.api = apiObj;
            this.listener = hook;
            logOnce(
                    "summary vc listens on DiscordGuildMessageReceivedEvent for "
                            + voiceIds.size()
                            + " channel ids. Voice chats DiscordSRV does not emit as text-channel messages are skipped.");
            return true;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("summary vc", ex);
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
            logger.fine("summary vc unsubscribe failed");
        }
    }

    private void logOnce(String line) {
        if (logged) {
            return;
        }
        logged = true;
        logger.info(line);
    }

    public static final class Listener {
        private final Set<String> voiceIds;
        private final PublicChatSink sink;

        Listener(Set<String> voiceIds, PublicChatSink sink) {
            this.voiceIds = voiceIds;
            this.sink = sink;
        }

        @Subscribe(priority = ListenerPriority.MONITOR)
        public void onGuildMessage(DiscordGuildMessageReceivedEvent event) {
            try {
                if (event.getAuthor() != null && event.getAuthor().isBot()) {
                    return;
                }
                String channelId = "";
                if (event.getChannel() != null && event.getChannel().getId() != null) {
                    channelId = event.getChannel().getId();
                }
                if (!SummarySources.voiceChannel(channelId, voiceIds)) {
                    return;
                }
                String raw = "";
                if (event.getMessage() != null && event.getMessage().getContentRaw() != null) {
                    raw = event.getMessage().getContentRaw();
                }
                if (!PublicChat.keep(raw)) {
                    return;
                }
                String author = "discord";
                if (event.getAuthor() != null
                        && event.getAuthor().getName() != null
                        && !event.getAuthor().getName().isBlank()) {
                    author = event.getAuthor().getName();
                }
                sink.accept(SummarySources.VC, author, EmojiText.toMinecraft(raw), System.currentTimeMillis());
            } catch (RuntimeException ex) {
                // one bad message must not break the DiscordSRV bus
            }
        }
    }
}
