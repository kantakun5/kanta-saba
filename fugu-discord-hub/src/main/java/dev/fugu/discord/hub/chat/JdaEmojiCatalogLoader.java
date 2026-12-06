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
    private JdaEmojiCatalogLoader() {};

    /** Legacy snapshot loader: filters unavailable entries and drops duplicate names. */
    public static Optional<Map<String, EmojiCatalog.Entry>> tryLoad() {
        Optional<List<EmojiCatalog.Entry>> loaded = tryLoadEntries();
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
     * DiscordSRV's main guild, falling back to {@code jda.getGuilds()} only when main guild is
     * null.
     */
    public static Optional<List<EmojiCatalog.Entry>> tryLoadEntries() {
        try {
            Class<?> api = Class.forName("github.scarsz.discordsrv.DiscordSRV");
            Object plugin = api.getMethod("getPlugin").invoke(null);
            if (plugin == null) {
                return Optional.empty();
            }
            List<?> guilds = resolveGuilds(plugin);
            if (guilds == null) {
                return Optional.empty();
            }
            List<EmojiCatalog.Entry> found = new ArrayList<>();
            for (Object guild : guilds) {
                if (guild == null) {
                    continue;
                }
                Object emotes = invokeEmotes(guild);
                if (!(emotes instanceof Collection<?> emojiList)) {
                    continue;
                }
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
            }
            return Optional.of(List.copyOf(found));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    private static List<?> resolveGuilds(Object plugin) throws ReflectiveOperationException {
        try {
            Object mainGuild = plugin.getClass().getMethod("getMainGuild").invoke(plugin);
            if (mainGuild != null) {
                return List.of(mainGuild);
            }
        } catch (NoSuchMethodException ignored) {
            // Fall back to JDA guilds below.
        }
        Object jda = plugin.getClass().getMethod("getJda").invoke(plugin);
        if (jda == null) {
            return null;
        }
        Object guilds = jda.getClass().getMethod("getGuilds").invoke(jda);
        return guilds instanceof List<?> list ? list : null;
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
