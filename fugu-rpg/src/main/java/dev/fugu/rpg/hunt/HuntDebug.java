package dev.fugu.rpg.hunt;

import java.util.function.Consumer;
import org.bukkit.plugin.Plugin;

/** Info lines for live tests. Disabled by default. Never changes combat. */
public final class HuntDebug {
    static final boolean DEFAULT = false;

    private HuntDebug() {}

    public static boolean enabled(Plugin plugin) {
        if (plugin == null) {
            return DEFAULT;
        }
        return plugin.getConfig().getBoolean("hunt.debug-log", DEFAULT);
    }

    /** When {@code enabled} is false, {@code sink} is not called. */
    public static void emit(boolean enabled, Consumer<String> sink, String message) {
        if (!enabled || sink == null || message == null || message.isEmpty()) {
            return;
        }
        sink.accept(message);
    }

    static void line(Plugin plugin, String message) {
        if (plugin == null) {
            return;
        }
        emit(enabled(plugin), text -> plugin.getLogger().info(text), "hunt debug " + message);
    }
}
