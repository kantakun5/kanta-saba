package dev.fugu.qol.feature.b243c3;

import java.util.List;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;

/**
 * SilkSpawners_v2 guard: protected-area blocking (arena/action-restricted for everyone, soft
 * verdicts and WorldGuard for non-OP), the diamond/netherite-pickaxe + Silk Touch main-hand
 * requirement, OP-only spawn-egg type change, and the 1-chunk / 4-spawner placement cap for
 * non-OP players.
 */
public final class B243c3SilkSpawnersGuard implements Listener {

    /** General-player cap: at most 4 spawners per chunk (a 5th placement is refused). */
    public static final int MAX_SPAWNERS_PER_CHUNK = 4;

    public static final String MSG_PROTECTED_AREA = "§c保護領域内ではスポナーを操作できません。";
    public static final String MSG_EQUIPMENT =
            "§cスポナーのシルクタッチ回収にはメインハンドにダイヤまたはネザライトのツルハシが必要です。";
    public static final String MSG_CHUNK_CAP = "§c1チャンクに設置できるスポナーは最大 4 個までです。";

    /** BlockBreak verdict for the diamond/netherite + Silk Touch equipment rule. */
    public enum BreakDecision {
        /** Silk recovery with approved equipment, creative mining, or plain (no-silk) destroy. */
        ALLOW,
        /** Silk Touch is present somewhere but the main hand is not diamond/netherite + silk. */
        CANCEL_SILK_EQUIPMENT
    }

    private final B243c3ProtectionLookup lookup;

    public B243c3SilkSpawnersGuard(B243c3ProtectionLookup lookup) {
        this.lookup = lookup == null ? new B243c3ProtectionLookup() : lookup;
    }

    // ---- pure decisions (unit-test seams) ----

    private static boolean isApprovedSilkPickaxe(Material mainHand, int mainSilkLevel) {
        return (mainHand == Material.DIAMOND_PICKAXE || mainHand == Material.NETHERITE_PICKAXE)
                && mainSilkLevel >= 1;
    }

    /**
     * BlockBreak rule: creative always passes; an approved diamond/netherite silk pickaxe in the
     * main hand passes; any other Silk Touch presence (weaker pickaxe in main hand, or silk in
     * the off hand) cancels; no Silk Touch anywhere passes through as normal destruction
     * ({@code destroyable: true} semantics).
     */
    public static BreakDecision decideBlockBreak(
            boolean creative, Material mainHand, int mainSilkLevel, int offHandSilkLevel) {
        if (creative) {
            return BreakDecision.ALLOW;
        }
        if (isApprovedSilkPickaxe(mainHand, mainSilkLevel)) {
            return BreakDecision.ALLOW;
        }
        if (mainSilkLevel >= 1 || offHandSilkLevel >= 1) {
            return BreakDecision.CANCEL_SILK_EQUIPMENT;
        }
        return BreakDecision.ALLOW;
    }

    /**
     * SpawnerBreakEvent rule (defense in depth, stricter): unless creative, the main hand must
     * be an approved diamond/netherite Silk Touch pickaxe.
     */
    public static boolean decideSpawnerBreakAllowed(boolean creative, Material mainHand, int mainSilkLevel) {
        return creative || isApprovedSilkPickaxe(mainHand, mainSilkLevel);
    }

    /** Spawn-egg type change is OP/permission only. */
    public static boolean canChangeSpawnerType(boolean playerNull, boolean isOp, boolean hasChangePermission) {
        return !playerNull && (isOp || hasChangePermission);
    }

    /** True when the placement would exceed the cap (existing other spawners {@code >= 4}). */
    public static boolean exceedsChunkCap(int existingOtherSpawnerCount) {
        return existingOtherSpawnerCount >= MAX_SPAWNERS_PER_CHUNK;
    }

    /** Counts spawner coordinates other than the placement target itself. */
    public static int countOtherSpawners(List<int[]> spawnerCoords, int bx, int by, int bz) {
        int count = 0;
        if (spawnerCoords == null) {
            return 0;
        }
        for (int[] coord : spawnerCoords) {
            if (coord == null || coord.length < 3) {
                continue;
            }
            if (coord[0] == bx && coord[1] == by && coord[2] == bz) {
                continue;
            }
            count++;
        }
        return count;
    }

    /** True for any {@code *_SPAWN_EGG} material. */
    public static boolean isSpawnEgg(Material material) {
        return material != null && material.name().endsWith("_SPAWN_EGG");
    }

    // ---- item helpers ----

    static int silkTouchLevel(ItemStack item) {
        if (item == null) {
            return 0;
        }
        try {
            Enchantment silk = Enchantment.SILK_TOUCH;
            if (silk == null) {
                silk = Enchantment.getByKey(NamespacedKey.minecraft("silk_touch"));
            }
            return silk == null ? 0 : item.getEnchantmentLevel(silk);
        } catch (RuntimeException | LinkageError ex) {
            return 0;
        }
    }

    private static Material mainHandMaterial(Player player) {
        try {
            ItemStack item = player.getInventory().getItemInMainHand();
            return item == null ? Material.AIR : item.getType();
        } catch (RuntimeException ex) {
            return Material.AIR;
        }
    }

    private static int offHandSilkLevel(Player player) {
        try {
            return silkTouchLevel(player.getInventory().getItemInOffHand());
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    private static boolean isCreative(Player player) {
        try {
            return player != null && player.getGameMode() == GameMode.CREATIVE;
        } catch (RuntimeException ex) {
            return false;
        }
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

    private boolean isSilkAreaBlocked(Location location, Player player) {
        return lookup.isAreaBlocked(location, player, true);
    }

    // ---- chunk cap counting (live) ----

    /**
     * Counts existing spawners in {@code chunk} excluding {@code (bx, by, bz)}.
     * Returns {@code -1} when the tile scan fails (callers fail closed with a cancel).
     */
    static int countOtherSpawnersInChunk(Chunk chunk, int bx, int by, int bz) {
        if (chunk == null) {
            return -1;
        }
        try {
            java.util.List<int[]> coords = new java.util.ArrayList<>();
            for (BlockState tile : chunk.getTileEntities()) {
                if (tile == null) {
                    continue;
                }
                boolean spawner;
                try {
                    spawner = tile.getType() == Material.SPAWNER || tile instanceof CreatureSpawner;
                } catch (RuntimeException ex) {
                    continue;
                }
                if (spawner) {
                    coords.add(new int[] {tile.getX(), tile.getY(), tile.getZ()});
                }
            }
            return countOtherSpawners(coords, bx, by, bz);
        } catch (RuntimeException ex) {
            return -1;
        }
    }

    private boolean capExceededForPlacement(Location location, int bx, int by, int bz) {
        Chunk chunk = null;
        try {
            chunk = location.getChunk();
        } catch (RuntimeException ignored) {
            chunk = null;
        }
        int existing = countOtherSpawnersInChunk(chunk, bx, by, bz);
        // Unreadable chunk state fails closed (spec: fallback or Fail-Closed cancel).
        return existing < 0 || exceedsChunkCap(existing);
    }

    // ---- standard Bukkit events ----

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (block == null || block.getType() != Material.SPAWNER) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null) {
            event.setCancelled(true);
            return;
        }
        if (isSilkAreaBlocked(block.getLocation(), player)) {
            event.setCancelled(true);
            sendSafely(player, MSG_PROTECTED_AREA);
            return;
        }
        if (isCreative(player)) {
            return;
        }
        BreakDecision decision = decideBlockBreak(
                false, mainHandMaterial(player), silkTouchLevel(player.getInventory().getItemInMainHand()),
                offHandSilkLevel(player));
        if (decision == BreakDecision.CANCEL_SILK_EQUIPMENT) {
            event.setCancelled(true);
            sendSafely(player, MSG_EQUIPMENT);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Block placed = event.getBlockPlaced();
        if (placed == null || placed.getType() != Material.SPAWNER) {
            return;
        }
        Player player = event.getPlayer();
        if (isSilkAreaBlocked(placed.getLocation(), player)) {
            event.setCancelled(true);
            sendSafely(player, MSG_PROTECTED_AREA);
            return;
        }
        if (player != null && !B243c3ProtectionLookup.safeIsOp(player)
                && capExceededForPlacement(placed.getLocation(), placed.getX(), placed.getY(), placed.getZ())) {
            event.setCancelled(true);
            sendSafely(player, MSG_CHUNK_CAP);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null || clicked.getType() != Material.SPAWNER) {
            return;
        }
        // Both hands are checked: SilkSpawners scans main and off hand for the egg, so an
        // off-hand egg change must be refused here as well (the cancel carries no message,
        // so handling both hand events never spams the player).
        ItemStack item = null;
        try {
            item = event.getItem();
        } catch (RuntimeException ignored) {
            item = null;
        }
        if (item == null || !isSpawnEgg(item.getType())) {
            return;
        }
        Player player = event.getPlayer();
        if (isSilkAreaBlocked(clicked.getLocation(), player)) {
            event.setCancelled(true);
            sendSafely(player, MSG_PROTECTED_AREA);
            return;
        }
        boolean permitted = canChangeSpawnerType(
                player == null,
                player != null && B243c3ProtectionLookup.safeIsOp(player),
                player != null && B243c3ProtectionLookup.safeHasPermission(player, "silkspawners.change.*"));
        if (!permitted) {
            event.setCancelled(true);
        }
    }

    // ---- SilkSpawners_v2 dynamic events ----

    /** {@code SpawnerBreakEvent}: protected area, then strict main-hand equipment rule. */
    public void handleSpawnerBreak(Object event) {
        Player player = B243c3DynamicEventAdapter.invokePlayerGetter(event, "getPlayer");
        Location location = B243c3DynamicEventAdapter.invokeLocationGetter(event, "getLocation");
        if (isSilkAreaBlocked(location, player)) {
            B243c3DynamicEventAdapter.tryCancel(event);
            sendSafely(player, MSG_PROTECTED_AREA);
            return;
        }
        boolean creative = isCreative(player);
        Material main = player == null ? Material.AIR : mainHandMaterial(player);
        int silk = player == null ? 0 : silkTouchLevel(player.getInventory().getItemInMainHand());
        if (!decideSpawnerBreakAllowed(creative, main, silk)) {
            B243c3DynamicEventAdapter.tryCancel(event);
            sendSafely(player, MSG_EQUIPMENT);
        }
    }

    /** {@code SpawnerPlaceEvent}: protected area, then the non-OP per-chunk cap. */
    public void handleSpawnerPlace(Object event) {
        Player player = B243c3DynamicEventAdapter.invokePlayerGetter(event, "getPlayer");
        Location location = B243c3DynamicEventAdapter.invokeLocationGetter(event, "getLocation");
        if (isSilkAreaBlocked(location, player)) {
            B243c3DynamicEventAdapter.tryCancel(event);
            sendSafely(player, MSG_PROTECTED_AREA);
            return;
        }
        if (player != null && !B243c3ProtectionLookup.safeIsOp(player)) {
            boolean exceeded = location == null
                    || capExceededForPlacement(
                            location, location.getBlockX(), location.getBlockY(), location.getBlockZ());
            if (exceeded) {
                B243c3DynamicEventAdapter.tryCancel(event);
                sendSafely(player, MSG_CHUNK_CAP);
            }
        }
    }

    /** {@code SpawnerChangeEvent}: protected area, then OP-only spawn-egg change. */
    public void handleSpawnerChange(Object event) {
        Player player = B243c3DynamicEventAdapter.invokePlayerGetter(event, "getPlayer");
        Location location = B243c3DynamicEventAdapter.invokeLocationGetter(event, "getLocation");
        if (isSilkAreaBlocked(location, player)) {
            B243c3DynamicEventAdapter.tryCancel(event);
            sendSafely(player, MSG_PROTECTED_AREA);
            return;
        }
        boolean permitted = canChangeSpawnerType(
                player == null,
                player != null && B243c3ProtectionLookup.safeIsOp(player),
                player != null && B243c3ProtectionLookup.safeHasPermission(player, "silkspawners.change.*"));
        if (!permitted) {
            B243c3DynamicEventAdapter.tryCancel(event);
        }
    }
}
