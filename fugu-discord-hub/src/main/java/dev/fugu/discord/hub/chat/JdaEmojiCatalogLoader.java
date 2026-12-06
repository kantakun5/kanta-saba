package dev.fugu.discord.hub.chat;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Reads guild custom emoji through DiscordSRV's JDA, without logging names or ids. */
public final class JdaEmojiCatalogLoader {
    private JdaEmojiCatalogLoader() {}

    /** Legacy snapshot loader: filters unavailable entries and drops duplicate names. */
    public static Optional<Map<String, EmojiCatalog.Entry>> tryLoad() {
        Optional<List<EmojiCatalog.Entry>> loaded = tryLoadEntries("");
        if (loaded.isEmpty()) {
            return Optional.empty();
        }
        List<EmojiCatalog.Entry> availableOnly = new ArrayList<>();
        for (EmojiCatalog.Entry entry : loaded.get()) {
            if (entry.available()) {
                availableOnly.add(entry);
            }
        }
        return Optional.of(EmojiCatalog.unique(availableOnly));
    }

    /**
     * Reads all custom emoji entries (including availability and role restrictions) from
     * DiscordSRV's main guild only.
     */
    public static Optional<List<EmojiCatalog.Entry>> tryLoadEntries() {
        return tryLoadEntries("");
    }

    /**
     * Reads custom emoji entries from either a pinned guild ID (fail-closed when invalid or
     * missing) or DiscordSRV's main guild when {@code pinnedGuildId} is blank.
     */
    public static Optional<List<EmojiCatalog.Entry>> tryLoadEntries(String pinnedGuildId) {
        try {
            Class<?> api = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            Object plugin = api.getMethod("getPlugin").invoke(null);
            return tryLoadEntries(plugin, pinnedGuildId);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    static Optional<List<EmojiCatalog.Entry>> tryLoadEntries(
            Object discordSrvPlugin, String pinnedGuildId) {
        if (discordSrvPlugin == null) {
            return Optional.empty();
        }
        String pinned = pinnedGuildId == null ? "" : pinnedGuildId.strip();
        try {
            final Object targetGuild;
            if (!pinned.isEmpty()) {
                if (!isValidGuildSnowflake(pinned)) {
                    return Optional.of(List.of());
                }
                Object jda = invokeNoArgSafe(discordSrvPlugin, "getJda");
                if (jda == null) {
                    return Optional.empty();
                }
                targetGuild = resolveGuildById(jda, pinned);
                if (targetGuild == null) {
                    return Optional.of(List.of());
                }
            } else {
                targetGuild = invokeNoArgSafe(discordSrvPlugin, "getMainGuild");
                if (targetGuild == null) {
                    return Optional.empty();
                }
            }
            return Optional.of(readGuildEmojis(targetGuild));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    /**
     * Validates that {@code id} is a 17-20 digit unsigned 64-bit Discord snowflake.
     */
    public static boolean isValidGuildSnowflake(String id) {
        if (id == null) {
            return false;
        }
        String trimmed = id.strip();
        if (!EmojiCatalog.ID.matcher(trimmed).matches()) {
            return false;
        }
        try {
            Long.parseUnsignedLong(trimmed);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    /**
     * Resolves a single JDA guild by exact snowflake ID without falling back to other guilds.
     */
    public static Object resolveGuildById(Object jda, String guildId)
            throws ReflectiveOperationException {
        if (jda == null || !isValidGuildSnowflake(guildId)) {
            return null;
        }
        String trimmedGuildId = guildId.strip();
        try {
            Object guild =
                    jda.getClass()
                            .getMethod("getGuildById", String.class)
                            .invoke(jda, trimmedGuildId);
            if (guild != null) {
                return guild;
            }
        } catch (NoSuchMethodException ignored) {
            // Try long overload below.
        } catch (java.lang.reflect.InvocationTargetException ex) {
            if (ex.getCause() instanceof NumberFormatException) {
                return null;
            }
            throw ex;
        }
        try {
            Object guild =
                    jda.getClass()
                            .getMethod("getGuildById", long.class)
                            .invoke(jda, Long.parseUnsignedLong(trimmedGuildId));
            if (guild != null) {
                return guild;
            }
        } catch (NoSuchMethodException | NumberFormatException ignored) {
            // Fall back to scanning jda.getGuilds() for exact ID match below.
        } catch (java.lang.reflect.InvocationTargetException ex) {
            if (ex.getCause() instanceof NumberFormatException) {
                return null;
            }
            throw ex;
        }
        Object rawGuilds = invokeNoArgSafe(jda, "getGuilds");
        if (rawGuilds instanceof Collection<?> guilds) {
            for (Object guild : guilds) {
                if (guild == null) {
                    continue;
                }
                Object idObj = invokeNoArgSafe(guild, "getId");
                if (idObj != null && trimmedGuildId.equals(String.valueOf(idObj).strip())) {
                    return guild;
                }
            }
        }
        return null;
    }

    private static List<EmojiCatalog.Entry> readGuildEmojis(Object guild)
            throws ReflectiveOperationException {
        Object emotes = invokeEmotes(guild);
        if (!(emotes instanceof Collection<?> emojiList) || emojiList.isEmpty()) {
            return List.of();
        }
        List<EmojiCatalog.Entry> found = new ArrayList<>(emojiList.size());
        for (Object emoji : emojiList) {
            if (emoji == null) {
                continue;
            }
            String name = String.valueOf(emoji.getClass().getMethod("getName").invoke(emoji));
            String id = String.valueOf(emoji.getClass().getMethod("getId").invoke(emoji));
            boolean animated =
                    Boolean.TRUE.equals(
                            emoji.getClass().getMethod("isAnimated").invoke(emoji));
            boolean available = isAvailable(emoji);
            Set<String> roleIds = readRoleIds(emoji);
            found.add(new EmojiCatalog.Entry(name, id, animated, name, available, roleIds));
        }
        return List.copyOf(found);
    }

    private static Object invokeNoArgSafe(Object target, String methodName)
            throws ReflectiveOperationException {
        try {
            return target.getClass().getMethod(methodName).invoke(target);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static Object invokeEmotes(Object guild) throws ReflectiveOperationException {
        try {
            return guild.getClass().getMethod("getEmojis").invoke(guild);
        } catch (NoSuchMethodException ex) {
            return guild.getClass().getMethod("getEmotes").invoke(guild);
        }
    }

    private static boolean isAvailable(Object emoji) {
        try {
            Object value = emoji.getClass().getMethod("isAvailable").invoke(emoji);
            return !Boolean.FALSE.equals(value);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return true;
        }
    }

    private static Set<String> readRoleIds(Object emoji) {
        try {
            Object rawRoles = emoji.getClass().getMethod("getRoles").invoke(emoji);
            if (!(rawRoles instanceof Collection<?> roles) || roles.isEmpty()) {
                return Set.of();
            }
            Set<String> ids = new LinkedHashSet<>();
            for (Object role : roles) {
                if (role == null) {
                    continue;
                }
                Object roleIdObj = role.getClass().getMethod("getId").invoke(role);
                if (roleIdObj != null) {
                    String roleId = String.valueOf(roleIdObj).strip();
                    if (!roleId.isEmpty()) {
                        ids.add(roleId);
                    }
                }
            }
            return ids.isEmpty() ? Set.of() : Set.copyOf(ids);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return Set.of();
        }
    }
}
