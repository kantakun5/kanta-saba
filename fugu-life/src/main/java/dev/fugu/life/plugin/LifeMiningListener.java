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
import dev.fugu.life.activity.LifeMiningRules;
import dev.fugu.life.companion.LifeCompanionUiService;

/**
 * Miner activity capture (B-245b Slice 1+2A): survival breaks of rewardable
 * materials are forwarded to {@link LifeCompanionUiService#recordMiningActivity}
 * on the DB executor — the main thread only captures immutable values and
 * submits, so queue saturation or a recording failure never blocks or crashes
 * the tick. Only {@link LifePlacedBlockStore.Origin#NATURAL} breaks are
 * rewarded: placed and origin-unknown breaks earn nothing (spec 3.10
 * anti-farm, fail-closed). Placement tracking itself lives in
 * {@link LifePlacedBlockListener}; this listener never consumes markers, and
 * its handler is MONITOR/ignoreCancelled.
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
            if (block == null) {
                return;
            }
            String materialName = block.getType().name();
            if (!LifeMiningRules.isRewardable(materialName)) {
                return;
            }
            LifePlacedBlockStore.Origin origin = placedBlocks.originOf(block);
            if (origin != LifePlacedBlockStore.Origin.NATURAL) {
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
}
