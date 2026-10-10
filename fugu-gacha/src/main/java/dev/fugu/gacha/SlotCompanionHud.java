package dev.fugu.gacha;

import dev.fugu.companion.protocol.CompanionChannel;
import dev.fugu.companion.protocol.NoticeS2C;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Pushes seated slot odds to Fabric Companion ({@code notice_s2c} / {@code slot_odds}). */
final class SlotCompanionHud {
    static final String NOTICE_TYPE = "slot_odds";
    private final JavaPlugin plugin;
    private final String channel;
    private final Map<UUID, String> lastBody = new ConcurrentHashMap<>();

    SlotCompanionHud(JavaPlugin plugin) {
        this.plugin = plugin;
        this.channel = CompanionChannel.NOTICE_S2C.namespacedId();
    }

    void start() {
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, channel);
    }

    void stop() {
        lastBody.clear();
        try {
            plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, channel);
        } catch (RuntimeException ignored) {
            // already unregistered on disable
        }
    }

    void show(Player player, long stakeMinor, int scale) {
        if (player == null || !player.isOnline()) {
            return;
        }
        send(player, SlotOddsPanel.format(stakeMinor, scale));
    }

    void hide(Player player) {
        if (player == null) {
            return;
        }
        lastBody.remove(player.getUniqueId());
        send(player, "");
    }

    private void send(Player player, String body) {
        String text = body == null ? "" : body;
        if (text.equals(lastBody.get(player.getUniqueId()))) {
            return;
        }
        lastBody.put(player.getUniqueId(), text);
        try {
            player.sendPluginMessage(plugin, channel, NoticeS2C.plain(NOTICE_TYPE, text).encode());
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "slot odds HUD skipped for " + player.getName(), ex);
        }
    }
}
