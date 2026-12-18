package dev.fugu.life.plugin;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import dev.fugu.life.activity.LifeMiningRules;
import dev.fugu.life.companion.LifeCompanionUiService;

/**
 * Miner activity capture (B-245b Slice 1): survival breaks of rewardable
 * materials are forwarded to {@link LifeCompanionUiService#recordMiningActivity}
 * on the DB executor — the main thread only captures immutable values and
 * submits, so queue saturation or a recording failure never blocks or crashes
 * the tick. Survival placements of rewardable materials are marked via
 * {@link LifePlacedBlockStore} and their later break is consumed without
 * reward (anti-farm). All handlers are MONITOR/ignoreCancelled.
 */
public final class LifeMiningListener implements Listener {

    private final LifeCompanionUiService service;
    private final LifePluginRuntime runtime;
    private final LifePlacedBlockStore placedBlocks;
    private final Logger logger;

    public LifeMiningListener(LifeCompanionUiService service, LifePluginRuntime runtime,
                              LifePlacedBlockStore placedBlocks, Logger logger) {
        this.service = Objects.requireNonNull(service, "service");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.placedBlocks = Objects.requireNonNull(placedBlocks, "placedBlocks");
        this.logger = logger != null ? logger : Logger.getLogger(LifeMiningListener.class.getName());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        try {
            if (event.getPlayer() == null
                    || event.getPlayer().getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            Block block = event.getBlock();
            String materialName = block.getType().name();
            if (!LifeMiningRules.isRewardable(materialName)) {
                return;
            }
            if (placedBlocks.consumeIfPlaced(block)) {
                return;
            }
            UUID playerId = event.getPlayer().getUniqueId();
            String worldId = block.getWorld().getUID().toString();
            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            Instant completedAt = Instant.now();
            boolean accepted;
            try {
                accepted = runtime.submitDbTask(() -> {
                    try {
                        service.recordMiningActivity(playerId, materialName, worldId, x, y, z,
                                completedAt);
                    } catch (RuntimeException ex) {
                        logger.log(Level.FINE, "life mining activity recording skipped", ex);
                    }
                });
            } catch (RuntimeException ex) {
                logger.log(Level.FINE, "life mining activity submit failed", ex);
                return;
            }
            if (!accepted) {
                logger.log(Level.FINE, "life mining activity dropped (db queue saturated)");
            }
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life mining break handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        try {
            if (event.getPlayer() == null
                    || event.getPlayer().getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            Block block = event.getBlockPlaced();
            if (block == null || !LifeMiningRules.isRewardable(block.getType().name())) {
                return;
            }
            placedBlocks.mark(block);
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life mining place marking skipped", ex);
        }
    }
}
