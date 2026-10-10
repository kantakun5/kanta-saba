package dev.fugu.gacha;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Best-effort Minecraft→Discord post via DiscordSRV reflection. */
final class DiscordSrvRelay {
    private DiscordSrvRelay() {}

    static void send(JavaPlugin plugin, String text) {
        if (plugin == null || !plugin.isEnabled() || text == null || text.isBlank()) {
            return;
        }
        Plugin srv = Bukkit.getPluginManager().getPlugin("DiscordSRV");
        if (srv == null || !srv.isEnabled()) {
            return;
        }
        Bukkit.getScheduler()
                .runTaskAsynchronously(
                        plugin,
                        () -> {
                            try {
                                post(text);
                            } catch (Throwable ex) {
                                plugin.getLogger().fine("DiscordSRV slot announce skipped: " + ex.getMessage());
                            }
                        });
    }

    private static void post(String text) throws Exception {
        Class<?> api = Class.forName("github.scarsz.discordsrv.DiscordSRV");
        Object plugin = api.getMethod("getPlugin").invoke(null);
        if (plugin == null) {
            return;
        }
        Object channel = resolveChannel(plugin);
        if (channel == null) {
            return;
        }
        try {
            Class<?> util = Class.forName("github.scarsz.discordsrv.util.DiscordUtil");
            for (var method : util.getMethods()) {
                if (!"sendMessage".equals(method.getName()) || method.getParameterCount() != 2) {
                    continue;
                }
                Class<?>[] types = method.getParameterTypes();
                if (types[1] == String.class && types[0].isInstance(channel)) {
                    method.invoke(null, channel, text);
                    return;
                }
            }
        } catch (ClassNotFoundException ignored) {
            // fall through to JDA sendMessage
        }
        Object action;
        try {
            action = channel.getClass().getMethod("sendMessage", CharSequence.class).invoke(channel, text);
        } catch (NoSuchMethodException ex) {
            action = channel.getClass().getMethod("sendMessage", String.class).invoke(channel, text);
        }
        try {
            action.getClass().getMethod("queue").invoke(action);
        } catch (NoSuchMethodException ignored) {
            // some wrappers send immediately
        }
    }

    private static Object resolveChannel(Object plugin) throws Exception {
        String[] names = {"global", "chat", "main"};
        try {
            var method =
                    plugin.getClass().getMethod("getDestinationTextChannelForGameChannelName", String.class);
            for (String name : names) {
                Object channel = method.invoke(plugin, name);
                if (channel != null) {
                    return channel;
                }
            }
        } catch (NoSuchMethodException ignored) {
            // older / newer API
        }
        try {
            return plugin.getClass().getMethod("getMainTextChannel").invoke(plugin);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }
}
