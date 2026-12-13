package dev.fugu.jukebox.service;

import dev.fugu.api.map.JukeboxMapSnapshotSpi;
import dev.fugu.jukebox.FuguJukeboxPlugin;
import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.store.LibraryStore;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;

import java.util.function.Supplier;

/**
 * Isolates optional {@link JukeboxMapSnapshotSpi} references so {@link FuguJukeboxPlugin} loads
 * cleanly when {@code FuguCore} is absent or predates the map snapshot SPI.
 */
public final class JukeboxMapSnapshotBridge {
    private JukeboxMapSnapshotBridge() {}

    public static Runnable register(
            FuguJukeboxPlugin plugin,
            PlaybackManager playbackManager,
            LibraryStore libraryStore,
            Supplier<JukeboxConfig> configSupplier
    ) {
        ServicesManager servicesManager =
                plugin.getServer() != null ? plugin.getServer().getServicesManager() : null;
        if (servicesManager == null) {
            return null;
        }
        JukeboxMapSnapshotService service =
                new JukeboxMapSnapshotService(playbackManager, libraryStore, configSupplier);
        servicesManager.register(
                JukeboxMapSnapshotSpi.class, service, plugin, ServicePriority.Normal
        );
        return () -> {
            try {
                ServicesManager sm =
                        plugin.getServer() != null ? plugin.getServer().getServicesManager() : null;
                if (sm != null) {
                    sm.unregister(JukeboxMapSnapshotSpi.class, service);
                }
            } catch (LinkageError ignored) {
                // FuguCore API unavailable during shutdown.
            }
        };
    }
}
