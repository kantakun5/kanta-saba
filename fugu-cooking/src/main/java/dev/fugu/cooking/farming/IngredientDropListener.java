package dev.fugu.cooking.farming;

import dev.fugu.cooking.core.CookingRegionGuard;
import dev.fugu.cooking.items.CookingItems;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Drops custom seeds and gathered/hunted cooking ingredients from grass, vanilla crops,
 * mining, underwater kelp/seagrass, mushrooms/podzol, and passive/hostile animals.
 */
public final class IngredientDropListener implements Listener {
    private static final long PLACED_BLOCK_TTL_MS = 30L * 60L * 1000L;
    private static final int MAX_TRACKED_PLACED_BLOCKS = 4096;

    public record DropEligibility(boolean allowWildSeedDrop, boolean allowBlockIngredientDrop) {}

    private record PlacedPos(String world, int x, int y, int z) {}

    public static DropEligibility evaluateDropEligibility(
            boolean isMatureVanillaCrop, boolean isRecentlyPlaced) {
        boolean allowWildSeed = !isRecentlyPlaced || isMatureVanillaCrop;
        boolean allowBlockIngredient = !isRecentlyPlaced;
        return new DropEligibility(allowWildSeed, allowBlockIngredient);
    }

    private final Map<PlacedPos, Long> playerPlacedBlocks = new LinkedHashMap<>(256, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<PlacedPos, Long> eldest) {
            return size() > MAX_TRACKED_PLACED_BLOCKS;
        }
    };

    /** Synthetic region-probe placements (and cancelled events) must never be recorded as player placements. */
    public static boolean shouldRecordPlayerPlacedBlock(boolean probing, boolean cancelled) {
        return !probing && !cancelled;
    }

    /**
     * Records a placed block unless it came from a {@link CookingRegionGuard} probe
     * or was cancelled. Returns {@code true} only when the block was actually tracked.
     */
    public boolean recordPlayerPlacedBlock(
            boolean probing, boolean cancelled, String world, int x, int y, int z) {
        if (!shouldRecordPlayerPlacedBlock(probing, cancelled)) {
            return false;
        }
        playerPlacedBlocks.put(new PlacedPos(world, x, y, z), System.currentTimeMillis());
        return true;
    }

    public int trackedPlacedBlockCount() {
        return playerPlacedBlocks.size();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (CookingRegionGuard.isProbing()) {
            return;
        }
        Block block = event.getBlockPlaced();
        if (CropLogic.isRaidWorld(block.getWorld().getName())) {
            return;
        }
        recordPlayerPlacedBlock(
                CookingRegionGuard.isProbing(), event.isCancelled(),
                block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (!event.isDropItems()) {
            return;
        }
        Player player = event.getPlayer();
        if (player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        Block block = event.getBlock();
        World world = block.getWorld();
        if (CropLogic.isRaidWorld(world.getName())) {
            return;
        }
        boolean isMatureVanillaCrop = block.getBlockData() instanceof Ageable ageable
                && ageable.getAge() >= ageable.getMaximumAge();
        Long placedAt = playerPlacedBlocks.remove(
                new PlacedPos(world.getName(), block.getX(), block.getY(), block.getZ()));
        boolean isRecentlyPlaced = placedAt != null && (System.currentTimeMillis() - placedAt) < PLACED_BLOCK_TTL_MS;
        DropEligibility eligibility = evaluateDropEligibility(isMatureVanillaCrop, isRecentlyPlaced);
        if (!eligibility.allowWildSeedDrop() && !eligibility.allowBlockIngredientDrop()) {
            return;
        }

        ItemStack tool = player.getInventory().getItemInMainHand();
        boolean hasSilkTouch = tool.containsEnchantment(Enchantment.SILK_TOUCH);
        int fortuneLevel = tool.getEnchantmentLevel(Enchantment.FORTUNE);
        String matName = block.getType().name();
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        Location dropLoc = block.getLocation().add(0.5, 0.35, 0.5);

        if (eligibility.allowWildSeedDrop()) {
            CropLogic.rollWildSeedDrop(matName, isMatureVanillaCrop, hasSilkTouch, rng)
                    .ifPresent(crop -> world.dropItemNaturally(dropLoc, CookingItems.createSeed(crop, 1)));
        }

        if (eligibility.allowBlockIngredientDrop()) {
            for (CropLogic.DropRoll roll : CropLogic.rollBlockIngredientDrops(matName, hasSilkTouch, fortuneLevel, rng)) {
                world.dropItemNaturally(
                        dropLoc, CookingItems.createIngredient(roll.ingredient(), roll.amount()));
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        World world = entity.getWorld();
        if (CropLogic.isRaidWorld(world.getName())) {
            return;
        }
        Player killer = entity.getKiller();
        if (killer == null) {
            return;
        }
        int lootingLevel = killer.getInventory().getItemInMainHand().getEnchantmentLevel(Enchantment.LOOTING);
        for (CropLogic.DropRoll roll : CropLogic.rollEntityDrops(entity.getType().name(), lootingLevel, ThreadLocalRandom.current())) {
            event.getDrops().add(CookingItems.createIngredient(roll.ingredient(), roll.amount()));
        }
    }
}
