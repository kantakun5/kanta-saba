package dev.fugu.discord.hub.chat;

import github.scarsz.discordsrv.api.ListenerPriority;
import github.scarsz.discordsrv.api.Subscribe;
import github.scarsz.discordsrv.api.events.DiscordGuildMessagePostProcessEvent;
import github.scarsz.discordsrv.api.events.GameChatMessagePostProcessEvent;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Rewrites emoji on DiscordSRV's own bus ({@code api.subscribe}). Does not use Bukkit's
 * HandlerList. Custom {@code :name:} is left for DiscordSRV {@code translateEmotes}.
 */
public final class DiscordSrvEmojiBridge {
    private final Logger logger;
    private final EmojiCatalog catalog;
    private final BidirectionalChatBridge chat;
    private final PublicChatSink sink;
    private Object api;
    private Object listener;

    public DiscordSrvEmojiBridge(
            Logger logger,
            EmojiCatalog catalog,
            BidirectionalChatBridge chat,
            PublicChatSink sink) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.chat = Objects.requireNonNull(chat, "chat");
        this.sink = sink == null ? PublicChatSink.NONE : sink;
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
            Listener hook = new Listener(logger, catalog, chat, sink);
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

    public static final class Listener {
        private final Logger logger;
        private final EmojiCatalog catalog;
        private final BidirectionalChatBridge chat;
        private final PublicChatSink sink;

        Listener(
                Logger logger,
                EmojiCatalog catalog,
                BidirectionalChatBridge chat,
                PublicChatSink sink) {
            this.logger = logger;
            this.catalog = catalog;
            this.chat = chat;
            this.sink = sink;
        }

        @Subscribe(priority = ListenerPriority.MONITOR)
        public void onGameToDiscord(GameChatMessagePostProcessEvent event) {
            if (event.isCancelled()) {
                return;
            }
            String processed = event.getProcessedMessage();
            if (processed == null) {
                return;
            }
            String next = EmojiText.prepareForDiscordSrv(processed, catalog.snapshot());
            if (!next.equals(processed)) {
                event.setProcessedMessage(next);
            }
        }

        @Subscribe(priority = ListenerPriority.MONITOR)
        public void onDiscordToGame(DiscordGuildMessagePostProcessEvent event) {
            if (event.isCancelled()) {
                return;
            }
            String raw = "";
            boolean bot = false;
            String author = "discord";
            try {
                if (event.getMessage() != null && event.getMessage().getContentRaw() != null) {
                    raw = event.getMessage().getContentRaw();
                }
                if (event.getAuthor() != null) {
                    bot = event.getAuthor().isBot();
                    if (event.getAuthor().getName() != null && !event.getAuthor().getName().isBlank()) {
                        author = event.getAuthor().getName();
                    }
                }
            } catch (RuntimeException ex) {
                logger.fine("emoji discord read failed");
            }
            String processed = event.getProcessedMessage();
            if (processed != null) {
                String next = EmojiText.toMinecraft(processed, EmojiText.customNames(raw));
                if (!next.equals(processed)) {
                    event.setProcessedMessage(next);
                }
            }
            if (bot || !PublicChat.keep(raw)) {
                return;
            }
            String shown = EmojiText.toMinecraft(raw);
            chat.record(
                    BidirectionalChatBridge.Direction.DISCORD_TO_MINECRAFT, author, shown);
            sink.accept("dc", author, shown, System.currentTimeMillis());
        }
    }
}
