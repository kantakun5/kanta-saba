package dev.fugu.minion;

import com.artillexstudios.axminions.api.events.PreMinionPlaceEvent;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;

/** Placement-generation bumps: every place attempt advances the coordinate generation durably. */
final class AxPlacementListener implements Listener {
    private final AxMinionPlatform platform;

    AxPlacementListener(AxMinionPlatform platform) {
        this.platform = platform;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    void onPreMinionPlace(PreMinionPlaceEvent event) {
        try {
            Location loc = event.getLocation();
            if (loc == null || loc.getWorld() == null) {
                return;
            }
            String key =
                    PlacementGenerations.locKey(
                            loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
            if (platform.generations() != null) {
                platform.generations().bump(key);
            }
        } catch (RuntimeException ignored) {
            // Generation store failures surface as fail-closed in the services.
        }
    }
}

/** Detects {@code /axminions reload} so the fail-closed economy provider can be re-verified next tick. */
final class AxReloadListener implements Listener {
    private final Runnable onReloadCommand;

    AxReloadListener(Runnable onReloadCommand) {
        this.onReloadCommand = onReloadCommand;
    }

    @EventHandler
    void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        String message = event.getMessage();
        if (message == null) {
            return;
        }
        String normalized = message.trim().toLowerCase(java.util.Locale.ROOT);
        if (normalized.startsWith("/axminions reload")) {
            onReloadCommand.run();
        }
    }
}
