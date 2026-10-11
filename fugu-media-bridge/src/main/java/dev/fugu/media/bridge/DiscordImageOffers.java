package dev.fugu.media.bridge;

import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Bukkit;

/**
 * Boundary for other plugins (Discord hub). Call this instead of posting image chat.
 * Does not download bytes. {@code filename} is accepted so callers can pass the attachment name;
 * selection by type happens before this call, and again inside {@link FuguMediaBridgePlugin#announce}.
 */
public final class DiscordImageOffers {
    private static final AtomicReference<FuguMediaBridgePlugin> PLUGIN = new AtomicReference<>();

    private DiscordImageOffers() {}

    static void attach(FuguMediaBridgePlugin plugin) {
        PLUGIN.set(plugin);
    }

    static void detach() {
        PLUGIN.set(null);
    }

    /**
     * @param sizeHint byte size from Discord, or {@code <= 0} when unknown
     * @return OK, DUP, TOO_BIG, RATE, DISABLED, QUEUED, or a URL reject code
     */
    public static String offer(String author, String cdnUrl, String filename, int sizeHint) {
        FuguMediaBridgePlugin plugin = PLUGIN.get();
        if (plugin == null || !plugin.isEnabled()) {
            return "DISABLED";
        }
        if (!Bukkit.isPrimaryThread()) {
            Bukkit.getScheduler().runTask(plugin, () -> offer(author, cdnUrl, filename, sizeHint));
            return "QUEUED";
        }
        if (!plugin.discordGate().allow("discord", System.currentTimeMillis())) {
            return "RATE";
        }
        return plugin.announce(author, cdnUrl, sizeHint);
    }
}
