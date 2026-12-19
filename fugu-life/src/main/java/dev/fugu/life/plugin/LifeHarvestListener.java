package dev.fugu.life.plugin;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import dev.fugu.life.activity.LifeHarvestGuard;
import dev.fugu.life.activity.LifeHarvestRules;
import dev.fugu.life.companion.LifeCompanionUiService;

/**
 * Harvester/chef activity capture (B-245b Slice 3): survival mature-crop
 * harvests, natural log breaks, guarded bamboo breaks and livestock actions
 * are forwarded to {@link LifeCompanionUiService} on the DB executor — the
 * main thread only captures immutable values and submits, so queue
 * saturation or a recording failure never blocks or crashes the tick.
 * Mature crops are rewarded regardless of placement (they are inherently
 * player-planted); logs and bamboo require
 * {@link LifePlacedBlockStore.Origin#NATURAL} (fail-closed on placed or
 * origin-unknown). Bamboo rate limiting and the milking cooldown live in
 * {@link LifeHarvestGuard}; this listener's handlers are
 * MONITOR/ignoreCancelled. Guard state is kept across relogin (no quit
 * clearing) so the bamboo rate limit and milk cooldown cannot be reset by
 * logging out; stale records are pruned by time inside the guard.
 */
public final class LifeHarvestListener implements Listener {

    private final LifeCompanionUiService service;
    private final LifePluginRuntime runtime;
    private final LifePlacedBlockStore placedBlocks;
    private final LifeHarvestGuard guard;
    private final Logger logger;

    public LifeHarvestListener(LifeCompanionUiService service, LifePluginRuntime runtime,
                               LifePlacedBlockStore placedBlocks, LifeHarvestGuard guard,
                               Logger logger) {
        this.service = Objects.requireNonNull(service, "service");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.placedBlocks = Objects.requireNonNull(placedBlocks, "placedBlocks");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.logger = logger != null ? logger : Logger.getLogger(LifeHarvestListener.class.getName());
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
            UUID playerId = event.getPlayer().getUniqueId();
            String materialName = block.getType().name();
            String worldId = block.getWorld().getUID().toString();
            int x = block.getX();
            int y = block.getY();
            int z = block.getZ();
            Instant completedAt = Instant.now();
            if (block.getBlockData() instanceof Ageable ageable
                    && LifeHarvestRules.isMatureCrop(materialName, ageable.getAge(),
                            ageable.getMaximumAge())) {
                submitRecording(() -> service.recordCropHarvestActivity(
                        playerId, materialName, worldId, x, y, z, completedAt),
                        "life crop harvest activity");
            } else if (LifeHarvestRules.isRewardableLog(materialName)
                    && placedBlocks.originOf(block) == LifePlacedBlockStore.Origin.NATURAL) {
                submitRecording(() -> service.recordLogBreakActivity(
                        playerId, materialName, worldId, x, y, z, completedAt),
                        "life log break activity");
            } else if (LifeHarvestRules.isBamboo(materialName)
                    && placedBlocks.originOf(block) == LifePlacedBlockStore.Origin.NATURAL
                    && guard.tryConsumeBamboo(playerId)) {
                submitRecording(() -> service.recordBambooBreakActivity(
                        playerId, worldId, x, y, z, completedAt),
                        "life bamboo break activity");
            }
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life harvest break handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreed(EntityBreedEvent event) {
        try {
            if (!(event.getBreeder() instanceof Player player)) {
                return;
            }
            if (player.getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            Entity entity = event.getEntity();
            if (entity == null) {
                return;
            }
            UUID playerId = player.getUniqueId();
            String worldId = entity.getWorld().getUID().toString();
            String entityUuid = entity.getUniqueId().toString();
            Instant completedAt = Instant.now();
            submitRecording(() -> service.recordLivestockActivity(
                    playerId, "breed", worldId, entityUuid, completedAt),
                    "life livestock breed activity");
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life livestock breed handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onShear(PlayerShearEntityEvent event) {
        try {
            Player player = event.getPlayer();
            if (player == null || player.getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            Entity entity = event.getEntity();
            if (entity == null) {
                return;
            }
            UUID playerId = player.getUniqueId();
            String worldId = entity.getWorld().getUID().toString();
            String entityUuid = entity.getUniqueId().toString();
            Instant completedAt = Instant.now();
            submitRecording(() -> service.recordLivestockActivity(
                    playerId, "shear", worldId, entityUuid, completedAt),
                    "life livestock shear activity");
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life livestock shear handling skipped", ex);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        try {
            if (event.getHand() != EquipmentSlot.HAND) {
                return;
            }
            Player player = event.getPlayer();
            if (player == null || player.getGameMode() != GameMode.SURVIVAL) {
                return;
            }
            if (player.getInventory().getItemInMainHand().getType() != Material.BUCKET) {
                return;
            }
            Entity entity = event.getRightClicked();
            if (entity == null) {
                return;
            }
            if (entity instanceof org.bukkit.entity.Ageable ageableEntity
                    && !ageableEntity.isAdult()) {
                return;
            }
            if (!LifeHarvestRules.isMilkingTarget(entity.getType().name())) {
                return;
            }
            UUID playerId = player.getUniqueId();
            if (!guard.tryMilk(playerId, entity.getUniqueId())) {
                return;
            }
            String worldId = entity.getWorld().getUID().toString();
            String entityUuid = entity.getUniqueId().toString();
            Instant completedAt = Instant.now();
            submitRecording(() -> service.recordLivestockActivity(
                    playerId, "milk", worldId, entityUuid, completedAt),
                    "life livestock milk activity");
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "life livestock milk handling skipped", ex);
        }
    }

    /**
     * Runs {@code recording} on the DB executor; a submit rejection or a
     * recording failure is logged at FINE and swallowed (fail-closed).
     */
    private void submitRecording(Runnable recording, String label) {
        boolean accepted;
        try {
            accepted = runtime.submitDbTask(() -> {
                try {
                    recording.run();
                } catch (RuntimeException ex) {
                    logger.log(Level.FINE, label + " recording skipped", ex);
                }
            });
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, label + " submit failed", ex);
            return;
        }
        if (!accepted) {
            logger.log(Level.FINE, label + " dropped (db queue saturated)");
        }
    }
}
