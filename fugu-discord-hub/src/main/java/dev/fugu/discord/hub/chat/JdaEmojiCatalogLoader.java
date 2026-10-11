package dev.fugu.discord.hub.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Reads guild custom emoji through DiscordSRV's JDA, without logging names or ids. */
public final class JdaEmojiCatalogLoader {
    private JdaEmojiCatalogLoader() {}

    /** Empty when DiscordSRV or JDA cannot be read. An empty map means the guild has no emoji. */
    public static Optional<Map<String, EmojiCatalog.Entry>> tryLoad() {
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
            Object guilds = jda.getClass().getMethod("getGuilds").invoke(jda);
            if (!(guilds instanceof List<?> list)) {
                return Optional.empty();
            }
            List<EmojiCatalog.Entry> found = new ArrayList<>();
            for (Object guild : list) {
                if (guild == null) {
                    continue;
                }
                Object emotes = invokeEmotes(guild);
                if (!(emotes instanceof List<?> emojiList)) {
                    continue;
                }
                for (Object emoji : emojiList) {
                    if (emoji == null || !available(emoji)) {
                        continue;
                    }
                    String name = String.valueOf(emoji.getClass().getMethod("getName").invoke(emoji));
                    String id = String.valueOf(emoji.getClass().getMethod("getId").invoke(emoji));
                    boolean animated =
                            Boolean.TRUE.equals(
                                    emoji.getClass().getMethod("isAnimated").invoke(emoji));
                    found.add(new EmojiCatalog.Entry(name, id, animated));
                }
            }
            return Optional.of(EmojiCatalog.unique(found));
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return Optional.empty();
        }
    }

    private static Object invokeEmotes(Object guild) throws ReflectiveOperationException {
        try {
            return guild.getClass().getMethod("getEmojis").invoke(guild);
        } catch (NoSuchMethodException ex) {
            return guild.getClass().getMethod("getEmotes").invoke(guild);
        }
    }

    private static boolean available(Object emoji) {
        try {
            Object value = emoji.getClass().getMethod("isAvailable").invoke(emoji);
            return !Boolean.FALSE.equals(value);
        } catch (ReflectiveOperationException ex) {
            return true;
        }
    }
}
