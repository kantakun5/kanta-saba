package dev.fugu.qol.feature.b243c3;

import dev.fugu.qol.feature.b243c3.B243c3ProtectionLookup.Verdict;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Protected-container adjacency guard (Q3-2): non-OP placement of hoppers, droppers and rails
 * next to (or on) a protected block is refused, as is placing a hopper minecart on a protected
 * rail. The actor's own SignShop chest ({@code OWNED_BY_SELF}) is allowed.
 */
public final class B243c3AdjacencyGuard implements Listener {

    public static final String MSG_ADJACENT_PROTECTED =
            "§c保護されたコンテナの隣接位置にはホッパー・ドロッパー・レールを設置できません。";

    private static final Set<Material> GUARDED_PLACE_MATERIALS =
            Set.of(
                    Material.HOPPER,
                    Material.DROPPER,
                    Material.RAIL,
                    Material.POWERED_RAIL,
                    Material.DETECTOR_RAIL,
                    Material.ACTIVATOR_RAIL);

    private static final Set<Material> RAIL_MATERIALS =
            Set.of(Material.RAIL, Material.POWERED_RAIL, Material.DETECTOR_RAIL, Material.ACTIVATOR_RAIL);

    private final B243c3ProtectionLookup lookup;

    public B243c3AdjacencyGuard(B243c3ProtectionLookup lookup) {
        this.lookup = lookup == null ? new B243c3ProtectionLookup() : lookup;
    }

    // ---- pure decisions (unit-test seams) ----

    public static boolean isGuardedPlaceMaterial(Material material) {
        return material != null && GUARDED_PLACE_MATERIALS.contains(material);
    }

    public static boolean isRailMaterial(Material material) {
        return material != null && RAIL_MATERIALS.contains(material);
    }

    /** Self coordinate plus the six face neighbours, in a fixed order. */
    public static List<int[]> selfAndNeighbours(int x, int y, int z) {
        List<int[]> coords = new ArrayList<>(7);
        coords.add(new int[] {x, y, z});
        coords.add(new int[] {x, y + 1, z});
        coords.add(new int[] {x, y - 1, z});
        coords.add(new int[] {x + 1, y, z});
        coords.add(new int[] {x - 1, y, z});
        coords.add(new int[] {x, y, z + 1});
        coords.add(new int[] {x, y, z - 1});
        return coords;
    }

    /** Coordinates checked for a hopper-minecart placement on a rail. */
    public static List<int[]> minecartCheckCoords(int x, int y, int z) {
        List<int[]> coords = new ArrayList<>(2);
        coords.add(new int[] {x, y, z});
        coords.add(new int[] {x, y + 1, z});
        return coords;
    }

    /** True when any checked verdict blocks (arena/unknown/owned-by-other/owned-by-system...). */
    public static boolean anyBlocking(List<Verdict> verdicts) {
        if (verdicts == null) {
            return false;
        }
        for (Verdict verdict : verdicts) {
            if (B243c3ProtectionLookup.isHardBlocking(verdict) || B243c3ProtectionLookup.isSoftBlocking(verdict)) {
                return true;
            }
        }
        return false;
    }

    // ---- live checks ----

    private boolean anyCoordinateBlocking(World world, List<int[]> coords, Player actor) {
        if (world == null) {
            return true;
        }
        String worldName;
        java.util.UUID worldId;
        try {
            worldName = world.getName();
            worldId = world.getUID();
        } catch (RuntimeException ex) {
            return true;
        }
        List<Verdict> verdicts = new ArrayList<>(coords.size());
        for (int[] coord : coords) {
            Block block = null;
            try {
                block = world.getBlockAt(coord[0], coord[1], coord[2]);
            } catch (RuntimeException ignored) {
                block = null;
            }
            verdicts.add(lookup.classifyBlock(worldName, worldId, coord[0], coord[1], coord[2], block, actor));
            if (anyBlocking(verdicts)) {
                return true;
            }
        }
        return anyBlocking(verdicts);
    }

    private static void sendSafely(Player player, String message) {
        if (player == null || message == null) {
            return;
        }
        try {
            player.sendMessage(message);
        } catch (RuntimeException ignored) {
            // Keep the guard silent on messaging failure; the cancel already happened.
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Block placed = event.getBlockPlaced();
        if (placed == null || !isGuardedPlaceMaterial(placed.getType())) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null || B243c3ProtectionLookup.safeIsOp(player)) {
            return;
        }
        if (lookup.isPlayerActionRestricted(player)) {
            event.setCancelled(true);
            sendSafely(player, MSG_ADJACENT_PROTECTED);
            return;
        }
        List<int[]> coords = selfAndNeighbours(placed.getX(), placed.getY(), placed.getZ());
        if (anyCoordinateBlocking(placed.getWorld(), coords, player)) {
            event.setCancelled(true);
            sendSafely(player, MSG_ADJACENT_PROTECTED);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null || !isRailMaterial(clicked.getType())) {
            return;
        }
        ItemStack item = null;
        try {
            item = event.getItem();
        } catch (RuntimeException ignored) {
            item = null;
        }
        if (item == null || item.getType() != Material.HOPPER_MINECART) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null || B243c3ProtectionLookup.safeIsOp(player)) {
            return;
        }
        if (lookup.isPlayerActionRestricted(player)) {
            event.setCancelled(true);
            sendSafely(player, MSG_ADJACENT_PROTECTED);
            return;
        }
        List<int[]> coords = minecartCheckCoords(clicked.getX(), clicked.getY(), clicked.getZ());
        if (anyCoordinateBlocking(clicked.getWorld(), coords, player)) {
            event.setCancelled(true);
            sendSafely(player, MSG_ADJACENT_PROTECTED);
        }
    }
}
