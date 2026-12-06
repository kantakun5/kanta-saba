package dev.fugu.discord.hub.eventlog;

import github.scarsz.discordsrv.DiscordSRV;
import github.scarsz.discordsrv.dependencies.jda.api.EmbedBuilder;
import github.scarsz.discordsrv.dependencies.jda.api.JDA;
import github.scarsz.discordsrv.dependencies.jda.api.entities.TextChannel;
import github.scarsz.discordsrv.dependencies.jda.api.requests.restaction.MessageAction;
import github.scarsz.discordsrv.objects.MessageFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * JDA-backed {@link EventLogSender} using DiscordSRV's existing JDA connection.
 *
 * <p>Never falls back to DiscordSRV's main chat channel and never includes raw channel IDs or
 * credentials in error strings.
 */
public final class JdaEventLogSender implements EventLogSender {

    @Override
    public ChannelState checkChannel(String channelId) {
        if (channelId == null || channelId.isBlank()) {
            return ChannelState.UNAVAILABLE;
        }
        try {
            ResolvedChannel resolved = resolveChannel(channelId);
            return resolved.state();
        } catch (LinkageError | RuntimeException ex) {
            return ChannelState.UNAVAILABLE;
        }
    }

    @Override
    public boolean sendAsync(
            String channelId,
            EventLogMessage message,
            Runnable onSuccess,
            Consumer<String> onFailure) {
        if (channelId == null || channelId.isBlank() || message == null) {
            return false;
        }
        try {
            ResolvedChannel resolved = resolveChannel(channelId);
            if (resolved.state() != ChannelState.READY || resolved.channel() == null) {
                if (onFailure != null) {
                    onFailure.accept(resolved.state().name());
                }
                return false;
            }
            MessageAction action = buildAction(resolved.channel(), message);
            if (action == null) {
                if (onFailure != null) {
                    onFailure.accept("EMPTY_MESSAGE");
                }
                return false;
            }
            action.queue(
                    ok -> {
                        if (onSuccess != null) {
                            onSuccess.run();
                        }
                    },
                    err -> {
                        if (onFailure != null) {
                            onFailure.accept(safeErrorReason(err));
                        }
                    });
            return true;
        } catch (LinkageError | RuntimeException ex) {
            if (onFailure != null) {
                onFailure.accept(safeErrorReason(ex));
            }
            return false;
        }
    }

    @Override
    public boolean sendBlocking(String channelId, EventLogMessage message, long timeoutMs) {
        if (channelId == null || channelId.isBlank() || message == null) {
            return false;
        }
        long boundedMs = Math.max(100L, Math.min(10_000L, timeoutMs));
        try {
            ResolvedChannel resolved = resolveChannel(channelId);
            if (resolved.state() != ChannelState.READY || resolved.channel() == null) {
                return false;
            }
            MessageAction action = buildAction(resolved.channel(), message);
            if (action == null) {
                return false;
            }
            CompletableFuture<?> future = action.submit();
            try {
                future.get(boundedMs, TimeUnit.MILLISECONDS);
                return true;
            } catch (TimeoutException ex) {
                future.cancel(true);
                return false;
            } catch (InterruptedException ex) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                return false;
            } catch (ExecutionException | RuntimeException ex) {
                return false;
            }
        } catch (LinkageError | RuntimeException ex) {
            return false;
        }
    }

    @Override
    public Optional<String> resolveAvatarUrl(String playerName, UUID playerUuid) {
        if (playerName == null || playerName.isBlank() || playerUuid == null) {
            return Optional.empty();
        }
        try {
            String raw = DiscordSRV.getAvatarUrl(playerName, playerUuid);
            return Optional.ofNullable(EventLogMessage.sanitizeAvatarUrl(raw));
        } catch (LinkageError | RuntimeException ex) {
            return Optional.empty();
        }
    }

    @Override
    public List<String> detectDuplicateDiscordSrvSettings(EventLogConfig config) {
        if (config == null || !config.configured()) {
            return List.of();
        }
        try {
            DiscordSRV plugin = DiscordSRV.getPlugin();
            if (plugin == null || !plugin.isEnabled()) {
                return List.of();
            }
            List<String> duplicates = new ArrayList<>();
            if (config.joinEnabled() && isMessageFormatActive(plugin, "MinecraftPlayerJoinMessage")) {
                duplicates.add("MinecraftPlayerJoinMessage");
            }
            if (config.firstJoinEnabled()
                    && isMessageFormatActive(plugin, "MinecraftPlayerFirstJoinMessage")) {
                duplicates.add("MinecraftPlayerFirstJoinMessage");
            }
            if (config.leaveEnabled() && isMessageFormatActive(plugin, "MinecraftPlayerLeaveMessage")) {
                duplicates.add("MinecraftPlayerLeaveMessage");
            }
            if (config.serverLifecycleEnabled()) {
                if (isNonBlankConfigString("DiscordChatChannelServerStartupMessage")) {
                    duplicates.add("DiscordChatChannelServerStartupMessage");
                }
                if (isNonBlankConfigString("DiscordChatChannelServerShutdownMessage")) {
                    duplicates.add("DiscordChatChannelServerShutdownMessage");
                }
            }
            return duplicates.isEmpty() ? List.of() : List.copyOf(duplicates);
        } catch (LinkageError | RuntimeException ex) {
            return List.of();
        }
    }

    private static boolean isMessageFormatActive(DiscordSRV plugin, String key) {
        try {
            MessageFormat format = plugin.getMessageFromConfiguration(key);
            return format != null && format.isAnyContent();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static boolean isNonBlankConfigString(String key) {
        try {
            String val = DiscordSRV.config().getStringElse(key, "");
            return val != null && !val.isBlank();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private record ResolvedChannel(ChannelState state, TextChannel channel) {}

    private static ResolvedChannel resolveChannel(String channelId) {
        DiscordSRV plugin = DiscordSRV.getPlugin();
        if (plugin == null || !plugin.isEnabled()) {
            return new ResolvedChannel(ChannelState.JDA_NOT_READY, null);
        }
        JDA jda = plugin.getJda();
        if (jda == null) {
            return new ResolvedChannel(ChannelState.JDA_NOT_READY, null);
        }
        JDA.Status status = jda.getStatus();
        if (!DiscordSRV.isReady && status != JDA.Status.CONNECTED) {
            return new ResolvedChannel(ChannelState.JDA_NOT_READY, null);
        }
        if (status == JDA.Status.SHUTTING_DOWN || status == JDA.Status.SHUTDOWN) {
            return new ResolvedChannel(ChannelState.JDA_NOT_READY, null);
        }
        // Strict exact channel lookup only — never falls back to getMainTextChannel().
        TextChannel channel = jda.getTextChannelById(channelId);
        if (channel == null) {
            return new ResolvedChannel(ChannelState.CHANNEL_NOT_FOUND, null);
        }
        if (!channel.canTalk()) {
            return new ResolvedChannel(ChannelState.CANNOT_TALK, null);
        }
        return new ResolvedChannel(ChannelState.READY, channel);
    }

    static MessageAction buildAction(TextChannel channel, EventLogMessage message) {
        MessageAction action;
        if (message.embed()) {
            if (message.authorName() == null || message.authorName().isBlank()) {
                return null;
            }
            EmbedBuilder eb = new EmbedBuilder();
            eb.setColor(message.colorRgb());
            if (message.authorIconUrl() != null) {
                try {
                    eb.setAuthor(message.authorName(), null, message.authorIconUrl());
                } catch (IllegalArgumentException ex) {
                    eb.setAuthor(message.authorName());
                }
            } else {
                eb.setAuthor(message.authorName());
            }
            action = channel.sendMessageEmbeds(eb.build());
        } else {
            if (message.plainContent() == null || message.plainContent().isBlank()) {
                return null;
            }
            action = channel.sendMessage(message.plainContent());
        }
        // Strictly block all Discord mentions (@everyone, @here, roles, users).
        return action.allowedMentions(Collections.emptyList());
    }

    static String safeErrorReason(Throwable err) {
        if (err == null) {
            return "UNKNOWN";
        }
        return err.getClass().getSimpleName();
    }
}
