package dev.fugu.soundboard;

import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/** Sends the custom sound pack after the player has entered the world. */
final class SoundboardPackListener implements Listener {
    private final FuguSoundboardPlugin plugin;

    SoundboardPackListener(FuguSoundboardPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        SoundboardPackSettings settings = plugin.packSettings();
        ResourcePackHost host = plugin.packHost();
        if (settings == null || !settings.sendOnJoin() || host == null || !host.running()) {
            return;
        }
        Bukkit.getScheduler()
                .runTaskLater(plugin, () -> host.sendTo(event.getPlayer()), 20L);
    }
}
