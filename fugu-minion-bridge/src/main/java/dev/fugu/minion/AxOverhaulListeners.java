package dev.fugu.minion;

import com.artillexstudios.axminions.api.events.PreMinionPlaceEvent;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.PluginDisableEvent;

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

/**
 * AxMinions disabling on its own is outside Fugu's control: this listener fires only after Ax's own
 * disable handling has run, so it cannot prove exclusion against Ax's out-of-queue stop-save. It
 * still closes our apply gate for any later Fugu work. Until V-05 proves otherwise the platform
 * must be treated as A OFF for the Ax-alone-disable path. The {@code /axminions reload} command
 * path (below) closes the gate before the reload executes.
 */
final class AxDisableListener implements Listener {
    private final AxMinionPlatform platform;

    AxDisableListener(AxMinionPlatform platform) {
        this.platform = platform;
    }

    @EventHandler
    void onPluginDisable(PluginDisableEvent event) {
        if (event.getPlugin() != null && "AxMinions".equals(event.getPlugin().getName())) {
            platform.closeGateAndAwait();
        }
    }
}

/**
 * Detects a player {@code /axminions reload} command before it executes.
 * The handler closes the apply gate, waits for in-flight applies, and reopens only after the
 * fail-closed economy provider and money schedule re-verify (plugin-side). Console-issued reloads
 * are not observed here; the 20-tick watchdog remains the auxiliary safety net for that path.
 */
final class AxReloadListener implements Listener {
    private final Runnable onReloadCommand;

    AxReloadListener(Runnable onReloadCommand) {
        this.onReloadCommand = onReloadCommand;
    }

    static boolean isReloadCommand(String message) {
        if (message == null) {
            return false;
        }
        String normalized = message.trim().toLowerCase(java.util.Locale.ROOT);
        return normalized.equals("/axminions reload") || normalized.startsWith("/axminions reload ");
    }

    @EventHandler
    void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        if (isReloadCommand(event.getMessage())) {
            onReloadCommand.run();
        }
    }
}
