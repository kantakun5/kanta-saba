package dev.fugu.cooking.feast;

import dev.fugu.cooking.core.CookingRegionGuard;
import dev.fugu.cooking.db.CookingDatabase.PlacedFeastRow;
import dev.fugu.cooking.gui.CookingTexts;
import dev.fugu.cooking.items.CookingItems;
import java.util.Objects;
import java.util.Optional;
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
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * Handles feast placement (sneak + right-click), sharing servings (right-click Interaction),
 * untouched owner reclaim (shift + left-click), strict protection against griefing/explosions/pistons/support breaks,
 * and chunk entity restoration.
 */
public final class FeastProtectionListener implements Listener {
    private final FeastDisplayManager feastManager;

    public FeastProtectionListener(FeastDisplayManager feastManager) {
        this.feastManager = Objects.requireNonNull(feastManager, "feastManager");
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack held = event.getItem();
        if (!player.isSneaking() || !CookingItems.isFeastPlaceable(held)) {
            return;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null || FeastDisplayManager.isDisallowedSupportBlock(clicked.getType())) {
            return;
        }
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (event.getBlockFace() != BlockFace.UP) {
            CookingTexts.sendWarn(player, "固体ブロックの上面に向かってスニーク+右クリックで設置してください。");
            return;
        }
        feastManager.placeFeast(player, clicked, held, event.getHand());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        Optional<String> feastIdOpt = feastManager.resolveFeastId(event.getRightClicked());
        if (feastIdOpt.isEmpty()) {
            return;
        }
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        feastManager.eatServing(event.getPlayer(), feastIdOpt.get());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamageEntity(EntityDamageByEntityEvent event) {
        Optional<String> feastIdOpt = feastManager.resolveFeastId(event.getEntity());
        if (feastIdOpt.isEmpty()) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getDamager() instanceof Player player)) {
            return;
        }
        String feastId = feastIdOpt.get();
        if (player.isSneaking()) {
            feastManager.reclaimFeast(player, feastId);
            return;
        }
        Optional<PlacedFeastRow> rowOpt = feastManager.findFeast(feastId);
        if (rowOpt.isPresent()) {
            PlacedFeastRow row = rowOpt.get();
            if (FeastLogic.canOwnerReclaim(
                    row.ownerUuid(), player.getUniqueId().toString(), row.servingsLeft(), row.maxServings())) {
                CookingTexts.sendInfo(player, "スニーク+左クリックで未食の大皿を回収／右クリックで取り分けできます。");
            } else {
                CookingTexts.sendInfo(player, "右クリックで「" + row.displayName() + "」を取り分けられます。");
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (isProtectedFeastOrSupport(block)) {
            event.setCancelled(true);
            CookingTexts.sendWarn(event.getPlayer(), "ごちそう大皿が設置されているため破壊できません。");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (CookingRegionGuard.isProbing()) {
            return;
        }
        Block placed = event.getBlockPlaced();
        if (feastManager.findFeastAt(placed.getWorld(), placed.getX(), placed.getY(), placed.getZ()).isPresent()) {
            event.setCancelled(true);
            CookingTexts.sendWarn(event.getPlayer(), "ごちそう大皿が置かれている場所にはブロックを設置できません。");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        Block to = event.getToBlock();
        if (feastManager.findFeastAt(to.getWorld(), to.getX(), to.getY(), to.getZ()).isPresent()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(this::isProtectedFeastOrSupport);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(this::isProtectedFeastOrSupport);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (affectsProtectedFeast(event.getBlocks(), event.getDirection())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (affectsProtectedFeast(event.getBlocks(), event.getDirection())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        feastManager.onEntitiesLoad(event);
    }

    private boolean affectsProtectedFeast(java.util.List<Block> blocks, BlockFace direction) {
        for (Block block : blocks) {
            if (isProtectedFeastOrSupport(block)) {
                return true;
            }
            Block pushedTo = block.getRelative(direction);
            if (feastManager
                    .findFeastAt(pushedTo.getWorld(), pushedTo.getX(), pushedTo.getY(), pushedTo.getZ())
                    .isPresent()) {
                return true;
            }
        }
        return false;
    }

    private boolean isProtectedFeastOrSupport(Block block) {
        World world = block.getWorld();
        return feastManager.findFeastAt(world, block.getX(), block.getY(), block.getZ()).isPresent()
                || feastManager.findFeastAt(world, block.getX(), block.getY() + 1, block.getZ()).isPresent();
    }
}
