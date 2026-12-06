package dev.fugu.discord.hub.presence;

import dev.fugu.discord.hub.chat.JdaEmojiCatalogLoader;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/** Best-effort Discord online status, username, roles, and link lookup via DiscordSRV/JDA reflection. */
public final class DiscordSrvPresenceLookup {
    @FunctionalInterface
    interface PluginSupplier {
        Object get() throws ReflectiveOperationException;
    }

    private final Logger logger;
    private final PluginSupplier pluginSupplier;

    public DiscordSrvPresenceLookup(Logger logger) {
        this(logger, DiscordSrvPresenceLookup::resolveDiscordSrvPlugin);
    }

    DiscordSrvPresenceLookup(Logger logger, PluginSupplier pluginSupplier) {
        this.logger = Objects.requireNonNull(logger, "logger");
        this.pluginSupplier = Objects.requireNonNull(pluginSupplier, "pluginSupplier");
    }

    public Optional<PresenceBridge.DiscordPresence> lookup(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        String id = discordUserId.strip();
        try {
            Object plugin = pluginSupplier.get();
            if (plugin == null) {
                return Optional.empty();
            }
            Object jda = invokeNoArg(plugin, "getJda");
            if (jda == null) {
                return Optional.empty();
            }
            Object user = userById(jda, id);
            Object guild = invokeNoArg(plugin, "getMainGuild");
            if (guild == null) {
                if (user == null) {
                    return Optional.empty();
                }
                Object mutual = invokeNoArg(user, "getMutualGuilds");
                if (!(mutual instanceof java.util.List<?> list) || list.isEmpty()) {
                    return Optional.of(PresenceBridge.DiscordPresence.OFFLINE);
                }
                guild = list.get(0);
            }
            Object member = findMember(guild, user, id);
            if (member == null) {
                return Optional.of(PresenceBridge.DiscordPresence.OFFLINE);
            }
            Object status = invokeNoArg(member, "getOnlineStatus");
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
            logger.fine("presence lookup failed: " + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public Optional<String> lookupUsername(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        String id = discordUserId.strip();
        try {
            Object plugin = pluginSupplier.get();
            if (plugin == null) {
                return Optional.empty();
            }
            Object jda = invokeNoArg(plugin, "getJda");
            if (jda == null) {
                return Optional.empty();
            }
            Object user = userById(jda, id);
            if (user == null) {
                return Optional.empty();
            }
            Object rawName = invokeNoArg(user, "getName");
            if (!(rawName instanceof String name)) {
                return Optional.empty();
            }
            String trimmed = name.strip();
            if (trimmed.isEmpty() || isSnowflake(trimmed)) {
                return Optional.empty();
            }
            return Optional.of(trimmed);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("username lookup failed: " + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public Set<String> lookupMemberRoleIds(String discordUserId) {
        return lookupMemberRoleIds(discordUserId, "");
    }

    public Set<String> lookupMemberRoleIds(String discordUserId, String targetGuildId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Set.of();
        }
        String id = discordUserId.strip();
        String pinned = targetGuildId == null ? "" : targetGuildId.strip();
        if (!pinned.isEmpty() && !isValidGuildSnowflake(pinned)) {
            return Set.of();
        }
        try {
            Object plugin = pluginSupplier.get();
            if (plugin == null) {
                return Set.of();
            }
            Object jda = invokeNoArg(plugin, "getJda");
            final Object guild;
            if (!pinned.isEmpty()) {
                if (jda == null) {
                    return Set.of();
                }
                guild = JdaEmojiCatalogLoader.resolveGuildById(jda, pinned);
            } else {
                guild = invokeNoArg(plugin, "getMainGuild");
            }
            if (guild == null) {
                return Set.of();
            }
            Object user = jda == null ? null : userById(jda, id);
            Object member = findMember(guild, user, id);
            if (member == null) {
                return Set.of();
            }
            Object rolesObj = invokeNoArg(member, "getRoles");
            if (!(rolesObj instanceof Iterable<?> roles)) {
                return Set.of();
            }
            LinkedHashSet<String> ids = new LinkedHashSet<>();
            for (Object role : roles) {
                if (role == null) {
                    continue;
                }
                Object roleId = invokeNoArg(role, "getId");
                if (roleId instanceof String str && !str.isBlank()) {
                    ids.add(str.strip());
                }
            }
            return Set.copyOf(ids);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("role lookup failed: " + ex.getClass().getSimpleName());
            return Set.of();
        }
    }

    public Optional<UUID> lookupMinecraftUuid(String discordUserId) {
        if (discordUserId == null || discordUserId.isBlank()) {
            return Optional.empty();
        }
        String id = discordUserId.strip();
        try {
            Object plugin = pluginSupplier.get();
            if (plugin == null) {
                return Optional.empty();
            }
            Object alm = invokeNoArg(plugin, "getAccountLinkManager");
            if (alm == null) {
                return Optional.empty();
            }
            Object uuidObj = alm.getClass().getMethod("getUuid", String.class).invoke(alm, id);
            if (uuidObj instanceof UUID uuid) {
                return Optional.of(uuid);
            }
            if (uuidObj instanceof String raw && !raw.isBlank()) {
                try {
                    return Optional.of(UUID.fromString(raw.strip()));
                } catch (IllegalArgumentException ignored) {
                    return Optional.empty();
                }
            }
            return Optional.empty();
        } catch (ReflectiveOperationException | RuntimeException ex) {
            logger.fine("minecraft uuid lookup failed: " + ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private static Object resolveDiscordSrvPlugin() throws ReflectiveOperationException {
        Class<?> api = Class.forName("github.scarsz.discordsrv.DiscordSRV");
        return api.getMethod("getPlugin").invoke(null);
    }

    private static Object invokeNoArg(Object target, String methodName)
            throws ReflectiveOperationException {
        return target.getClass().getMethod(methodName).invoke(target);
    }

    private static Object userById(Object jda, String discordUserId)
            throws ReflectiveOperationException {
        try {
            Object user =
                    jda.getClass()
                            .getMethod("getUserById", String.class)
                            .invoke(jda, discordUserId);
            if (user != null) {
                return user;
            }
        } catch (NoSuchMethodException ignored) {
            // Try long overload below.
        }
        try {
            return jda.getClass()
                    .getMethod("getUserById", long.class)
                    .invoke(jda, Long.parseLong(discordUserId));
        } catch (NoSuchMethodException | NumberFormatException ignored) {
            return null;
        }
    }

    private static Object findMember(Object guild, Object user, String discordUserId)
            throws ReflectiveOperationException {
        if (user != null) {
            Method byUser = findSingleArgMethod(guild.getClass(), "getMember", user.getClass());
            if (byUser != null) {
                Object member = byUser.invoke(guild, user);
                if (member != null) {
                    return member;
                }
            }
        }
        try {
            Object member =
                    guild.getClass()
                            .getMethod("getMemberById", String.class)
                            .invoke(guild, discordUserId);
            if (member != null) {
                return member;
            }
        } catch (NoSuchMethodException ignored) {
            // Try long overload below.
        }
        try {
            return guild.getClass()
                    .getMethod("getMemberById", long.class)
                    .invoke(guild, Long.parseLong(discordUserId));
        } catch (NoSuchMethodException | NumberFormatException ignored) {
            return null;
        }
    }

    private static Method findSingleArgMethod(Class<?> target, String name, Class<?> argType) {
        for (Method method : target.getMethods()) {
            if (method.getName().equals(name)
                    && method.getParameterCount() == 1
                    && method.getParameterTypes()[0].isAssignableFrom(argType)) {
                return method;
            }
        }
        return null;
    }

    static boolean isValidGuildSnowflake(String id) {
        return JdaEmojiCatalogLoader.isValidGuildSnowflake(id);
    }

    private static boolean isSnowflake(String value) {
        return value != null && value.strip().matches("\\d{17,20}");
    }
}
