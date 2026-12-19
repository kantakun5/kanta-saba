package dev.fugu.bags;

import java.util.Locale;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * B-257 {@code G6-M29-03 / B222-D148}: raid-boundary guard for new bag operations.
 *
 * <p>The raid world is {@code fugu_raid} (instance worlds use the same prefix), matching the
 * naming used by the other modules. Judgement is fail-closed: a null/blank world name, a null
 * world/player, or a world lookup that throws all deny the <em>new</em> operation. Read-only
 * queries and the existing safe fallbacks (escrow lock/unlock, close, vanishing sweep, and
 * restoring items that were already taken from the player inventory) are intentionally not
 * routed through this guard.
 */
public final class BagBoundaryRules {
    public static final String RAID_WORLD_PREFIX = "fugu_raid";
    public static final String RAID_DENIED = "レイド中はバッグ操作ができません";

    private BagBoundaryRules() {}

    public static boolean isRaidWorldName(String worldName) {
        return worldName != null
                && worldName.strip().toLowerCase(Locale.ROOT).startsWith(RAID_WORLD_PREFIX);
    }

    /** True when a fresh bag operation must be refused: raid world, or position not judgeable. */
    public static boolean shouldDenyNewOperation(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return true;
        }
        return isRaidWorldName(worldName);
    }

    public static boolean shouldDenyNewOperation(World world) {
        if (world == null) {
            return true;
        }
        try {
            return shouldDenyNewOperation(world.getName());
        } catch (RuntimeException ex) {
            return true;
        }
    }

    public static boolean shouldDenyNewOperation(Player player) {
        if (player == null) {
            return true;
        }
        try {
            return shouldDenyNewOperation(player.getWorld());
        } catch (RuntimeException ex) {
            return true;
        }
    }

    /**
     * Amount a withdraw click may take: never more than the bag slot holds and never more than
     * the player inventory has room for, so the remainder stays in the bag instead of dropping
     * at the player's feet. {@code vanillaStack} is the single-click amount; shift-click may
     * take the whole slot subject to the same room cap.
     */
    public static long cappedWithdrawRequest(
            long slotCount, long vanillaStack, boolean shiftClick, long inventoryRoom) {
        if (slotCount <= 0L || inventoryRoom <= 0L) {
            return 0L;
        }
        long requested = shiftClick ? slotCount : vanillaStack;
        if (requested <= 0L) {
            return 0L;
        }
        return Math.min(Math.min(requested, slotCount), inventoryRoom);
    }
}
