package dev.fugu.life.plugin;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import dev.fugu.life.activity.LifeAnglerGuard;
import dev.fugu.life.activity.LifeAnglerRules;
import dev.fugu.life.companion.LifeCompanionUiService;

/**
 * Angler activity capture (B-245b Slice 3): survival vanilla water catches
 * are forwarded to {@link LifeCompanionUiService#recordVanillaFishingActivity}
 * on the DB executor — the main thread only captures immutable values and
 * submits, so queue saturation or a recording failure never blocks or
 * crashes the tick. The hook entity UUID is the cast id (deterministic
 * de-duplication in the service). AFK suspension mirrors the existing
 * fishing guard via {@link LifeAnglerGuard}: catches recorded while
 * suspended earn nothing, and movement is only used to reset the streak.
 * Handlers are MONITOR/ignoreCancelled (quit clearing excepted).
 */
public final class LifeAnglerListener implements Listener {

    private final LifeCompanionUiService service;
    private final LifePluginRuntime runtime;
    private final LifeAnglerGuard guard;
    private final Logger logger;

    public LifeAnglerListener(LifeCompanionUiService service, LifePluginRuntime runtime,
                              LifeAnglerGuard guard, Logger logger) {
        this.service = Objects.requireNonNull(service, "service");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.logger = logger != null ? logger : Logger.getLogger(LifeAnglerListener.class.getName());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerFish(PlayerFishEvent event) {
        try {
            if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH) {
                return;
            }
            Player player = event.getPlayer();
            if (player == null || player.getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            FishHook hook = event.getHook();
            if (hook == null) {
                return;
            }
            boolean hookInWater = hook.isInWater();
            Location hookLocation = hook.getLocation();
            Block hookBlock = hookLocation.getBlock();
            boolean blockWater = hookBlock.getType() == Material.WATER
                    || (hookBlock.getBlockData() instanceof Waterlogged waterlogged
                            && waterlogged.isWaterlogged());
            if (!LifeAnglerRules.isWaterOnlyCatch(true, hookInWater, blockWater)) {
                return;
            }
            UUID playerId = player.getUniqueId();
            Location playerLocation = player.getLocation();
            String worldName = playerLocation.getWorld() == null ? ""
                    : playerLocation.getWorld().getName();
            if (guard.recordCatch(playerId, worldName, playerLocation.getBlockX(),
                    playerLocation.getBlockY(), playerLocation.getBlockZ(),
                    playerLocation.getYaw(), playerLocation.getPitch()).suspended()) {
                return;
            }
            String worldId = hook.getWorld().getUID().toString();
            String castId = hook.getUniqueId().toString();
            Instant completedAt = Instant.now();
            boolean accepted;
            try {
                accepted = runtime.submitDbTask(() -> {
                    try {
                        service.recordVanillaFishingActivity(playerId, worldId, castId,
                                completedAt);
                    } catch (RuntimeException ex) {
                        logger.log(Level.FINE, "life vanilla fishing activity recording skipped", ex);
                    }
                });
            } catch (RuntimeException ex) {
                logger.log(Level.FINE, "life vanilla fishing activity submit failed", ex);
                return;
            }
            if (!accepted) {
                logger.log(Level.FINE, "life vanilla fishing activity dropped (db queue saturated)");
            }
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life vanilla fishing handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerMove(PlayerMoveEvent event) {
        try {
            Location to = event.getTo();
            if (to == null || to.getWorld() == null) {
                return;
            }
            Player player = event.getPlayer();
            if (player == null) {
                return;
            }
            guard.checkMovement(player.getUniqueId(), to.getWorld().getName(), to.getBlockX(),
                    to.getBlockY(), to.getBlockZ(), to.getYaw(), to.getPitch());
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life angler movement handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        try {
            if (event.getPlayer() == null) {
                return;
            }
            UUID playerId = event.getPlayer().getUniqueId();
            guard.clear(playerId);
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life angler quit cleanup skipped", ex);
        }
    }
}
