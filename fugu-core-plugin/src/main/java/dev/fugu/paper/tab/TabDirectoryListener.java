package dev.fugu.paper.tab;

import dev.fugu.core.player.PlayerDirectoryCore;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Feeds the Core offline index from real login/quit events only (B-134 L-5).
 *
 * <p>No playerdata is read and nothing is backfilled: a player who last joined before V14 stays
 * absent until the next join. Writes are queued on the SQLite writer so a join never waits on disk.
 */
public final class TabDirectoryListener implements Listener {
    private final PlayerDirectoryCore directory;
    private final Logger logger;

    public TabDirectoryListener(PlayerDirectoryCore directory, Logger logger) {
        this.directory = directory;
        this.logger = logger;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        String name = event.getPlayer().getName();
        long now = System.currentTimeMillis();
        try {
            directory
                    .submitSeen(id, name, now)
                    .whenComplete(
                            (ignored, error) -> {
                                if (error != null) {
                                    logger.log(
                                            Level.FINE,
                                            "TAB directory join upsert failed for " + id,
                                            error);
                                }
                            });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "TAB directory join upsert rejected for " + id, ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        long now = System.currentTimeMillis();
        try {
            directory
                    .submitLastSeen(id, now)
                    .whenComplete(
                            (ignored, error) -> {
                                if (error != null) {
                                    logger.log(
                                            Level.FINE,
                                            "TAB directory quit update failed for " + id,
                                            error);
                                }
                            });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "TAB directory quit update rejected for " + id, ex);
        }
    }
}
