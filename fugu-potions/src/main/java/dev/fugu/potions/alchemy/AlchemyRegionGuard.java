package dev.fugu.potions.alchemy;

import dev.fugu.api.protect.RegionProbeContext;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * B-222 region-protection probe for the 2x2 Forbidden Alchemy Furnace placement (B222-D021).
 * Forbidden worlds ({@code fugu_raid*}, {@code fugu_hunt*}) are always rejected. Otherwise a
 * synthetic {@link BlockPlaceEvent} is fired per footprint block so protection plugins can veto;
 * {@link #isProbing()} (ThreadLocal) lets placement listeners ignore that synthetic event.
 */
public final class AlchemyRegionGuard {
    private static final ThreadLocal<Boolean> PROBING = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private AlchemyRegionGuard() {}

    public static boolean isForbiddenWorld(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return false;
        }
        String norm = worldName.strip().toLowerCase(Locale.ROOT);
        return norm.startsWith("fugu_raid") || norm.startsWith("fugu_hunt");
    }

    public static boolean isProbing() {
        return Boolean.TRUE.equals(PROBING.get());
    }

    /** Runs {@code probe} with the probing ThreadLocal set; always removed in {@code finally}. */
    public static void runProbe(Runnable probe) {
        Objects.requireNonNull(probe, "probe");
        PROBING.set(Boolean.TRUE);
        RegionProbeContext.enter();
        try {
            probe.run();
        } finally {
            RegionProbeContext.exit();
            PROBING.remove();
        }
    }

    public static boolean canPlace(Player player, Block targetBlock, Block againstBlock, ItemStack itemInHand) {
        return canPlace(player, targetBlock, againstBlock, itemInHand, EquipmentSlot.HAND);
    }

    public static boolean canPlace(
            Player player,
            Block targetBlock,
            Block againstBlock,
            ItemStack itemInHand,
            EquipmentSlot hand) {
        if (player == null || targetBlock == null || againstBlock == null) {
            return false;
        }
        if (isForbiddenWorld(worldName(player.getWorld() == null ? null : player.getWorld().getName()))
                || isForbiddenWorld(worldName(targetBlock.getWorld() == null ? null : targetBlock.getWorld().getName()))
                || isForbiddenWorld(worldName(againstBlock.getWorld() == null ? null : againstBlock.getWorld().getName()))) {
            return false;
        }
        if (isProbing()) {
            // Re-entry from within a synthetic-event listener: outer probe already decides.
            return true;
        }
        if (Bukkit.getServer() == null || Bukkit.getPluginManager() == null) {
            return true;
        }
        EquipmentSlot safeHand = hand == null ? EquipmentSlot.HAND : hand;
        PROBING.set(Boolean.TRUE);
        RegionProbeContext.enter();
        try {
            BlockPlaceEvent event = new BlockPlaceEvent(
                    targetBlock,
                    targetBlock.getState(),
                    againstBlock,
                    itemInHand,
                    player,
                    true,
                    safeHand);
            Bukkit.getPluginManager().callEvent(event);
            return !event.isCancelled() && event.canBuild();
        } catch (RuntimeException ignored) {
            return false;
        } finally {
            RegionProbeContext.exit();
            PROBING.remove();
        }
    }

    public static boolean canPlaceAll(
            Player player,
            List<Block> targetBlocks,
            Block againstBlock,
            ItemStack itemInHand,
            EquipmentSlot hand) {
        if (player == null || targetBlocks == null || targetBlocks.isEmpty() || againstBlock == null) {
            return false;
        }
        for (Block targetBlock : targetBlocks) {
            if (!canPlace(player, targetBlock, againstBlock, itemInHand, hand)) {
                return false;
            }
        }
        return true;
    }

    private static String worldName(String name) {
        return name == null ? "" : name;
    }
}
