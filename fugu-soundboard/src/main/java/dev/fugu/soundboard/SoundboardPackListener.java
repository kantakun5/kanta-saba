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
        if (settings == null || host == null || !host.running()) {
            return;
        }
        // FuguCore may have enabled after FuguSoundboard: try the coordinator once more.
        host.retryCoordinator();
        if (host.coordinatorManaged()) {
            // B-134: the coordinator sends every registered pack 40 ticks after join.
            return;
        }
        if (!settings.sendOnJoin()) {
            return;
        }
        Bukkit.getScheduler()
                .runTaskLater(plugin, () -> host.sendTo(event.getPlayer()), 20L);
    }
}
