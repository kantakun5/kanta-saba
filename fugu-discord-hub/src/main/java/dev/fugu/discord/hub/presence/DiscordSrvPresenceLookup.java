package dev.fugu.discord.hub.presence;

import java.util.Objects;
import java.util.Optional;
import java.util.logging.Logger;

/** Best-effort Discord online status via DiscordSRV/JDA reflection. */
public final class DiscordSrvPresenceLookup {
    private final Logger logger;

    public DiscordSrvPresenceLookup(Logger logger) {
        this.logger = Objects.requireNonNull(logger);
    }

    public Optional<PresenceBridge.DiscordPresence> lookup(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        try {
            Class<?> api = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            Object plugin = api.getMethod("getPlugin").invoke(null);
            if (plugin == null) {
                return Optional.empty();
            }
            Object jda = plugin.getClass().getMethod("getJda").invoke(plugin);
            if (jda == null) {
                return Optional.empty();
            }
            Object user =
                    jda.getClass()
                            .getMethod("getUserById", String.class)
                            .invoke(jda, discordUserId);
            if (user == null) {
                // try long overload
                try {
                    user =
                            jda.getClass()
                                    .getMethod("getUserById", long.class)
                                    .invoke(jda, Long.parseLong(discordUserId));
                } catch (NumberFormatException ignored) {
                    return Optional.empty();
                }
            }
            if (user == null) {
                return Optional.empty();
            }
            Object mutual =
                    user.getClass().getMethod("getMutualGuilds").invoke(user);
            if (!(mutual instanceof java.util.List<?> list) || list.isEmpty()) {
                return Optional.of(PresenceBridge.DiscordPresence.OFFLINE);
            }
            Object guild = list.get(0);
            Object member =
                    guild.getClass()
                            .getMethod("getMember", user.getClass())
                            .invoke(guild, user);
            if (member == null) {
                member =
                        guild.getClass()
                                .getMethod("getMemberById", String.class)
                                .invoke(guild, discordUserId);
            }
            if (member == null) {
                return Optional.of(PresenceBridge.DiscordPresence.OFFLINE);
            }
            Object status = member.getClass().getMethod("getOnlineStatus").invoke(member);
            String name = String.valueOf(status);
            // JDA OnlineStatus enum names: ONLINE, IDLE, DO_NOT_DISTURB, INVISIBLE, OFFLINE
            if ("INVISIBLE".equalsIgnoreCase(name) || "OFFLINE".equalsIgnoreCase(name)) {
                return Optional.of(PresenceBridge.DiscordPresence.OFFLINE);
            }
            if ("DO_NOT_DISTURB".equalsIgnoreCase(name)) {
                return Optional.of(PresenceBridge.DiscordPresence.DND);
            }
            return Optional.of(PresenceBridge.parse(name));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("presence lookup failed: " + ex.getMessage());
            return Optional.empty();
        }
    }
}
