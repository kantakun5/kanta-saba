package dev.fugu.life.plugin;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import dev.fugu.life.activity.LifeArchitectGuard;
import dev.fugu.life.activity.LifeArchitectRules;
import dev.fugu.life.companion.LifeCompanionUiService;

/**
 * Architect activity capture (B-245b Slice 3): survival placements of
 * building/decorative blocks (see {@link LifeArchitectRules}) are forwarded
 * to {@link LifeCompanionUiService#recordArchitectPlacementActivity} on the
 * DB executor, but only when the in-memory {@link LifeArchitectGuard}
 * allows the placement (same-material self-break within 60 seconds,
 * same-coordinate within 15 minutes and 35 rewarded placements per minute
 * are denied). Guard-denied placements are simply not recorded — this
 * listener never interferes with the place/break events themselves, and
 * breaks are only fed to the guard for same-material cancellation, never
 * rewarded. The main thread only captures immutable values and submits, so
 * queue saturation or a recording failure never blocks or crashes the tick.
 * Handlers are MONITOR/ignoreCancelled and never cancel events.
 */
public final class LifeArchitectListener implements Listener {

    private final LifeCompanionUiService service;
    private final LifePluginRuntime runtime;
    private final LifeArchitectGuard guard;
    private final Logger logger;

    public LifeArchitectListener(LifeCompanionUiService service, LifePluginRuntime runtime,
                                 LifeArchitectGuard guard, Logger logger) {
        this.service = Objects.requireNonNull(service, "service");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.logger = logger != null ? logger : Logger.getLogger(LifeArchitectListener.class.getName());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        try {
            if (!event.canBuild()) {
                return;
            }
            Player player = event.getPlayer();
            if (player == null || player.getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            Block block = event.getBlockPlaced();
            if (block == null || block.getType() == null) {
                return;
            }
            String materialName = block.getType().name();
            if (!LifeArchitectRules.isBuildingBlock(materialName)) {
                return;
            }
            UUID playerId = player.getUniqueId();
            String worldId = block.getWorld().getUID().toString();
            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            if (!guard.allowPlacement(playerId, worldId, x, y, z, materialName)) {
                return;
            }
            Instant completedAt = Instant.now();
            boolean accepted;
            try {
                accepted = runtime.submitDbTask(() -> {
                    try {
                        service.recordArchitectPlacementActivity(playerId, materialName,
                                worldId, x, y, z, completedAt);
                    } catch (RuntimeException ex) {
                        logger.log(Level.FINE, "life architect placement recording skipped", ex);
                    }
                });
            } catch (RuntimeException ex) {
                logger.log(Level.FINE, "life architect placement submit failed", ex);
                return;
            }
            if (!accepted) {
                logger.log(Level.FINE, "life architect placement dropped (db queue saturated)");
            }
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life architect place handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        try {
            Player player = event.getPlayer();
            if (player == null || player.getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            Block block = event.getBlock();
            if (block == null || block.getType() == null) {
                return;
            }
            String materialName = block.getType().name();
            if (!LifeArchitectRules.isBuildingBlock(materialName)) {
                return;
            }
            UUID playerId = player.getUniqueId();
            String worldId = block.getWorld().getUID().toString();
            guard.recordBreak(playerId, worldId, materialName);
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life architect break handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        try {
            Player player = event.getPlayer();
            if (player != null) {
                guard.clear(player.getUniqueId());
            }
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life architect quit handling skipped", ex);
        }
    }
}
