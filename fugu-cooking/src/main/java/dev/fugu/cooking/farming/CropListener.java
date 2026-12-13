package dev.fugu.cooking.farming;

import dev.fugu.cooking.catalog.CropType;
import dev.fugu.cooking.core.CookingRegionGuard;
import dev.fugu.cooking.db.CookingDatabase.PlantedCropRow;
import dev.fugu.cooking.items.CookingItems;
import java.util.Objects;
import java.util.Optional;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * Handles custom seed planting, bone meal acceleration, crop harvesting,
 * protection against farmland loss/water/pistons/explosions, and chunk entity resync.
 */
public final class CropListener implements Listener {
    private final CropManager cropManager;

    public CropListener(CropManager cropManager) {
        this.cropManager = Objects.requireNonNull(cropManager, "cropManager");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null) {
            return;
        }
        ItemStack held = event.getItem();
        Optional<CropType> seedCrop = CookingItems.readSeedCrop(held);
        if (seedCrop.isPresent()) {
            // Cancel vanilla WHEAT_SEEDS placement even on non-top faces so custom seeds stay custom.
            event.setCancelled(true);
            if (event.getBlockFace() == BlockFace.UP && clicked.getType() == Material.FARMLAND) {
                cropManager.plantCrop(event.getPlayer(), clicked, seedCrop.get(), event.getHand());
            }
            return;
        }

        if (event.getHand() != EquipmentSlot.HAND || clicked.getType() != Material.FARMLAND) {
            return;
        }
        Optional<PlantedCropRow> cropAbove = cropManager.findCropAt(
                clicked.getWorld(), clicked.getX(), clicked.getY() + 1, clicked.getZ());
        if (cropAbove.isEmpty()) {
            return;
        }
        if (held != null && held.getType() == Material.BONE_MEAL) {
            event.setCancelled(true);
            cropManager.applyBoneMeal(event.getPlayer(), cropAbove.get().id(), event.getHand());
        } else if (CropLogic.isMature(cropAbove.get().stage())) {
            event.setCancelled(true);
            cropManager.harvestOrBreak(event.getPlayer(), cropAbove.get().id(), true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Optional<String> cropIdOpt = cropManager.resolveCropId(event.getRightClicked());
        if (cropIdOpt.isEmpty()) {
            return;
        }
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Player player = event.getPlayer();
        String cropId = cropIdOpt.get();
        ItemStack main = player.getInventory().getItemInMainHand();
        if (main.getType() == Material.BONE_MEAL) {
            cropManager.applyBoneMeal(player, cropId, EquipmentSlot.HAND);
            return;
        }
        ItemStack off = player.getInventory().getItemInOffHand();
        if (off.getType() == Material.BONE_MEAL) {
            cropManager.applyBoneMeal(player, cropId, EquipmentSlot.OFF_HAND);
            return;
        }

        Optional<PlantedCropRow> row = cropManager.findCropById(cropId);
        if (row.isPresent() && CropLogic.isMature(row.get().stage())) {
            cropManager.harvestOrBreak(player, cropId, true);
        } else {
            cropManager.notifyInspect(player, cropId);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamageEntity(EntityDamageByEntityEvent event) {
        Optional<String> cropIdOpt = cropManager.resolveCropId(event.getEntity());
        if (cropIdOpt.isEmpty()) {
            return;
        }
        event.setCancelled(true);
        if (event.getDamager() instanceof Player player) {
            boolean drop = player.getGameMode() != GameMode.CREATIVE;
            cropManager.harvestOrBreak(player, cropIdOpt.get(), drop);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (CookingRegionGuard.isProbing()) {
            return;
        }
        Block placed = event.getBlockPlaced();
        if (cropManager.findCropAt(placed.getWorld(), placed.getX(), placed.getY(), placed.getZ()).isPresent()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        boolean drop = event.getPlayer().getGameMode() != GameMode.CREATIVE;
        removeAtAndAbove(block, drop);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        Block block = event.getBlock();
        if (block.getType() == Material.FARMLAND && event.getNewState().getType() != Material.FARMLAND) {
            cropManager.removeCropAt(block.getWorld(), block.getX(), block.getY() + 1, block.getZ(), true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        Block block = event.getBlock();
        if (block.getType() == Material.FARMLAND && event.getTo() != Material.FARMLAND) {
            cropManager.removeCropAt(block.getWorld(), block.getX(), block.getY() + 1, block.getZ(), true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        Block to = event.getToBlock();
        cropManager.removeCropAt(to.getWorld(), to.getX(), to.getY(), to.getZ(), true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        for (Block block : event.getBlocks()) {
            removeAtAndAbove(block, true);
            Block dest = block.getRelative(event.getDirection());
            cropManager.removeCropAt(dest.getWorld(), dest.getX(), dest.getY(), dest.getZ(), true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        for (Block block : event.getBlocks()) {
            removeAtAndAbove(block, true);
            Block dest = block.getRelative(event.getDirection());
            cropManager.removeCropAt(dest.getWorld(), dest.getX(), dest.getY(), dest.getZ(), true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        for (Block block : event.blockList()) {
            removeAtAndAbove(block, true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        for (Block block : event.blockList()) {
            removeAtAndAbove(block, true);
        }
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        cropManager.onEntitiesLoad(event);
    }

    private void removeAtAndAbove(Block block, boolean dropItems) {
        World world = block.getWorld();
        cropManager.removeCropAt(world, block.getX(), block.getY(), block.getZ(), dropItems);
        if (block.getType() == Material.FARMLAND) {
            cropManager.removeCropAt(world, block.getX(), block.getY() + 1, block.getZ(), dropItems);
        }
    }
}
