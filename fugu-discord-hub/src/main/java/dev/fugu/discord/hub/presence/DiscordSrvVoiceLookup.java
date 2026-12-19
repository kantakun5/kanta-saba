package dev.fugu.discord.hub.presence;

import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.Objects;
import java.util.logging.Logger;

/**
 * Best-effort voice-channel lookup through DiscordSRV's bundled (relocated) JDA.
 *
 * <p>Only "is this member connected to a voice channel" is answered. The channel name, guild name,
 * game activity and custom status are never read or logged.
 *
 * <p>Safety rule: the returned {@link Probe#NOT_IN_VOICE} is written only when
 * {@code GuildVoiceState.getChannel()} was actually invoked and returned null. A missing method, a
 * disabled voice cache, a member we cannot see or any reflection failure returns
 * {@link Probe#UNSUPPORTED} or {@link Probe#UNKNOWN}, never "not in voice".
 */
public final class DiscordSrvVoiceLookup {
    public enum Probe {
        IN_VOICE,
        NOT_IN_VOICE,
        UNKNOWN,
        UNSUPPORTED
    }

    private final Logger logger;

    public DiscordSrvVoiceLookup(Logger logger) {
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public Probe lookup(String discordUserId) {
        try {
            return lookupInternal(discordUserId);
        } catch (RuntimeException | LinkageError ex) {
            return unknown("voice lookup", ex);
        }
    }

    private Probe lookupInternal(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Probe.UNKNOWN;
        }
        Object plugin;
        try {
            Class<?> api = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            plugin = api.getMethod("getPlugin").invoke(null);
        } catch (ClassNotFoundException ex) {
            return Probe.UNKNOWN;
        } catch (NoSuchMethodException ex) {
            return Probe.UNSUPPORTED;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return unknown("DiscordSRV access", ex);
        }
        if (plugin == null) {
            return Probe.UNKNOWN;
        }

        Object jda;
        try {
            jda = plugin.getClass().getMethod("getJda").invoke(plugin);
        } catch (NoSuchMethodException ex) {
            return Probe.UNSUPPORTED;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return unknown("getJda", ex);
        }
        if (jda == null) {
            return Probe.UNKNOWN;
        }

        Object user;
        try {
            user = findUser(jda, discordUserId);
        } catch (NoSuchMethodException ex) {
            return Probe.UNSUPPORTED;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return unknown("getUserById", ex);
        }
        if (user == null) {
            return Probe.UNKNOWN;
        }

        Object guild;
        try {
            guild = findGuild(plugin, user);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return unknown("guild lookup", ex);
        }
        if (guild == null) {
            return Probe.UNKNOWN;
        }

        Object member;
        try {
            member = findMember(guild, discordUserId);
        } catch (NoSuchMethodException ex) {
            return Probe.UNSUPPORTED;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return unknown("getMemberById", ex);
        }
        if (member == null) {
            return Probe.UNKNOWN;
        }
        return probeVoice(member);
    }

    /** Null channel is only "not in voice" after a successful call; null part means unproven. */
    static Probe fromChannel(Boolean channelPresent) {
        if (channelPresent == null) {
            return Probe.UNKNOWN;
        }
        return channelPresent ? Probe.IN_VOICE : Probe.NOT_IN_VOICE;
    }

    private Probe probeVoice(Object member) {
        Object voiceState;
        try {
            voiceState = member.getClass().getMethod("getVoiceState").invoke(member);
        } catch (NoSuchMethodException ex) {
            return Probe.UNSUPPORTED;
        } catch (InvocationTargetException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof IllegalStateException) {
                // JDA throws this when CacheFlag.VOICE_STATE is not enabled.
                return Probe.UNSUPPORTED;
            }
            return unknown("getVoiceState", ex);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return unknown("getVoiceState", ex);
        }
        if (voiceState == null) {
            return Probe.UNKNOWN;
        }
        Object channel;
        try {
            channel = voiceState.getClass().getMethod("getChannel").invoke(voiceState);
        } catch (NoSuchMethodException ex) {
            return Probe.UNSUPPORTED;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return unknown("getChannel", ex);
        }
        return fromChannel(channel != null);
    }

    private Probe unknown(String step, Throwable ex) {
        logger.fine("voice lookup failed at " + step + ": " + ex.getClass().getSimpleName());
        return Probe.UNKNOWN;
    }

    private static Object findUser(Object jda, String discordUserId) throws ReflectiveOperationException {
        try {
            return jda.getClass()
                    .getMethod("getUserById", String.class)
                    .invoke(jda, discordUserId);
        } catch (NoSuchMethodException ex) {
            long id = Long.parseLong(discordUserId);
            return jda.getClass().getMethod("getUserById", long.class).invoke(jda, id);
        }
    }

    private static Object findGuild(Object plugin, Object user) throws ReflectiveOperationException {
        try {
            Object mainGuild =
                    plugin.getClass().getMethod("getMainGuild").invoke(plugin);
            if (mainGuild != null) {
                return mainGuild;
            }
        } catch (NoSuchMethodException ignored) {
            // Fall back to the first mutual guild below.
        }
        Object mutual = user.getClass().getMethod("getMutualGuilds").invoke(user);
        if (mutual instanceof List<?> list && !list.isEmpty()) {
            return list.get(0);
        }
        return null;
    }

    private static Object findMember(Object guild, String discordUserId)
            throws ReflectiveOperationException {
        try {
            return guild.getClass()
                    .getMethod("getMemberById", String.class)
                    .invoke(guild, discordUserId);
        } catch (NoSuchMethodException ex) {
            long id = Long.parseLong(discordUserId);
            return guild.getClass().getMethod("getMemberById", long.class).invoke(guild, id);
        }
    }
}
