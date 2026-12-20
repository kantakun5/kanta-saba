package dev.fugu.qol.feature.b243ce2;

import dev.fugu.qol.feature.b243c3.B243c3DynamicEventAdapter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * BigDoors guard (B-243c-e2 §6, G0-4): general players get the {@code bigdoors.user.*} node
 * set (never {@code bigdoors.admin.*} / {@code bigdoorsdebug.*}) with a 128-block / 512-volume
 * cap, and any door touching a Fugu-protected facility or an arena world is cancelled at
 * {@code DoorEventTogglePrepare} (HIGHEST, dynamically registered).
 */
public final class B243ce2BigDoorsGuard implements Listener {

    /** Maximum blocks a general door may move (128 allowed, 129 refused). */
    public static final int MAX_BLOCK_COUNT = 128;

    /** Maximum bounding-volume of a door region (512 allowed, larger refused). */
    public static final long MAX_VOLUME = 512L;

    public static final String MSG_ARENA_DOOR = "§c闘技場・レイドワールドでは大きな扉を作成・操作できません。";

    /** General-player BigDoors nodes (admin/debug nodes are deliberately absent). */
    public static final List<String> USER_PERMISSIONS = List.of(
            "bigdoors.user.base",
            "bigdoors.user.gui",
            "bigdoors.user.createdoor.bigdoor",
            "bigdoors.user.createdoor.drawbridge",
            "bigdoors.user.createdoor.portcullis",
            "bigdoors.user.createdoor.slidingdoor",
            "bigdoors.user.toggledoor",
            "bigdoors.user.toggle",
            "bigdoors.user.deletedoor",
            "bigdoors.user.delete",
            "bigdoors.user.doorinfo",
            "bigdoors.user.info",
            "bigdoors.user.listdoors",
            "bigdoors.user.inspectpowerblock",
            "bigdoors.user.relocatepowerblock",
            "bigdoors.user.setautoclosetime",
            "bigdoors.user.setclosetime",
            "bigdoors.user.setblockstomove",
            "bigdoors.user.lock",
            "bigdoors.user.addowner",
            "bigdoors.user.removeowner",
            "bigdoors.user.receivenotifications");

    private static final Set<String> BIGDOORS_LABELS = Set.of("bigdoor", "bigdoors", "bd");

    private final B243ce2FacilityProbe probe;
    private final B243ce2TransientPermMask mask;
    private final Supplier<Boolean> bigDoorsEnabled;

    /** Live guard (BigDoors presence resolved through the PluginManager). */
    public B243ce2BigDoorsGuard(JavaPlugin owner, B243ce2FacilityProbe probe) {
        this(probe, new B243ce2TransientPermMask(owner), B243ce2BigDoorsGuard::liveBigDoorsEnabled);
    }

    /** Seam constructor for unit tests. */
    B243ce2BigDoorsGuard(
            B243ce2FacilityProbe probe, B243ce2TransientPermMask mask, Supplier<Boolean> bigDoorsEnabled) {
        this.probe = probe != null ? probe : new B243ce2FacilityProbe();
        this.mask = mask != null ? mask : new B243ce2TransientPermMask((JavaPlugin) null);
        this.bigDoorsEnabled = bigDoorsEnabled != null ? bigDoorsEnabled : () -> false;
    }

    private static boolean liveBigDoorsEnabled() {
        try {
            var server = Bukkit.getServer();
            if (server == null || server.getPluginManager() == null) {
                return false;
            }
            Plugin plugin = server.getPluginManager().getPlugin("BigDoors");
            return plugin != null && plugin.isEnabled();
        } catch (Throwable ex) {
            return false;
        }
    }

    // ---- pure rules ----

    /** True when the block count exceeds the 128 cap. */
    public static boolean exceedsBlockCap(int blockCount) {
        return blockCount > MAX_BLOCK_COUNT;
    }

    /** Bounding-box volume of two corner coordinates (inclusive, null = fail-closed). */
    public static long volumeOf(int[] min, int[] max) {
        if (min == null || max == null || min.length < 3 || max.length < 3) {
            return Long.MAX_VALUE;
        }
        long dx = Math.abs((long) max[0] - min[0]) + 1L;
        long dy = Math.abs((long) max[1] - min[1]) + 1L;
        long dz = Math.abs((long) max[2] - min[2]) + 1L;
        return dx * dy * dz;
    }

    /** True when the door volume exceeds the 512 cap (unreadable corners fail closed). */
    public static boolean exceedsVolumeCap(int[] min, int[] max) {
        return volumeOf(min, max) > MAX_VOLUME;
    }

    /** True for BigDoors command labels (bare or {@code bigdoors:}/{@code bigdoor:} prefixed). */
    public static boolean isBigDoorsCommandLabel(String label) {
        if (label == null) {
            return false;
        }
        String normalized = label.strip().toLowerCase(Locale.ROOT);
        if (BIGDOORS_LABELS.contains(normalized)) {
            return true;
        }
        int colon = normalized.indexOf(':');
        if (colon < 0) {
            return false;
        }
        String namespace = normalized.substring(0, colon);
        String local = normalized.substring(colon + 1);
        return (namespace.equals("bigdoors") || namespace.equals("bigdoor"))
                && BIGDOORS_LABELS.contains(local);
    }

    /** Coordinates of a Location/Block/BlockState/Vector-like object; null when unreadable. */
    static int[] coordsOf(Object obj) {
        if (obj == null) {
            return null;
        }
        if (obj instanceof Location location) {
            return new int[] {location.getBlockX(), location.getBlockY(), location.getBlockZ()};
        }
        if (obj instanceof Block block) {
            try {
                return new int[] {block.getX(), block.getY(), block.getZ()};
            } catch (Throwable ex) {
                return null;
            }
        }
        if (obj instanceof BlockState state) {
            try {
                Location location = state.getLocation();
                return location == null
                        ? null
                        : new int[] {location.getBlockX(), location.getBlockY(), location.getBlockZ()};
            } catch (Throwable ex) {
                return null;
            }
        }
        if (obj instanceof Vector vector) {
            return new int[] {vector.getBlockX(), vector.getBlockY(), vector.getBlockZ()};
        }
        Integer x = numberGetter(obj, "getBlockX");
        Integer y = numberGetter(obj, "getBlockY");
        Integer z = numberGetter(obj, "getBlockZ");
        if (x == null || y == null || z == null) {
            x = numberGetter(obj, "getX");
            y = numberGetter(obj, "getY");
            z = numberGetter(obj, "getZ");
        }
        return x == null || y == null || z == null ? null : new int[] {x, y, z};
    }

    private static Integer numberGetter(Object target, String methodName) {
        Object value = invokeGetter(target, methodName);
        return value instanceof Number number ? number.intValue() : null;
    }

    /** Reflective no-arg getter with access override (door classes may be non-public). */
    static Object invokeGetter(Object target, String methodName) {
        if (target == null || methodName == null || methodName.isBlank()) {
            return null;
        }
        try {
            java.lang.reflect.Method method = target.getClass().getMethod(methodName);
            method.setAccessible(true);
            return method.invoke(target);
        } catch (Throwable ex) {
            return null;
        }
    }

    /** Reflective cancel with access override; falls back to the shared adapter. */
    static boolean tryCancelEvent(Object event) {
        if (event == null) {
            return false;
        }
        try {
            java.lang.reflect.Method method = event.getClass().getMethod("setCancelled", boolean.class);
            method.setAccessible(true);
            method.invoke(event, true);
            return true;
        } catch (Throwable ex) {
            return B243c3DynamicEventAdapter.tryCancel(event);
        }
    }

    /**
     * Door verdict (fail-closed): null door, arena world, block count over 128, volume over
     * 512/unreadable, or any protected block inside the region / at the engine / at the power
     * block cancels the toggle (OP included; WorldGuard is left to BigDoors' own hook).
     */
    public boolean shouldCancelDoor(Object door) {
        try {
            if (door == null) {
                return true;
            }
            Object worldObj = invokeGetter(door, "getWorld");
            if (worldObj == null) {
                return true;
            }
            World world = null;
            String worldName = null;
            if (worldObj instanceof World w) {
                world = w;
                try {
                    worldName = w.getName();
                } catch (Throwable ignored) {
                    worldName = null;
                }
            } else if (worldObj instanceof String name) {
                worldName = name;
            } else {
                Object nameObj = invokeGetter(worldObj, "getName");
                worldName = nameObj instanceof String name ? name : null;
            }
            if (worldName == null
                    || B243ce2FacilityProbe.isArenaWorldName(worldName)
                    || (world != null && probe.isArenaWorld(world))) {
                return true;
            }
            Object countObj = invokeGetter(door, "getBlockCount");
            if (!(countObj instanceof Number count) || exceedsBlockCap(count.intValue())) {
                return true;
            }
            Object minObj = invokeGetter(door, "getMinimum");
            Object maxObj = invokeGetter(door, "getMaximum");
            int[] min = coordsOf(minObj);
            int[] max = coordsOf(maxObj);
            if (min == null || max == null || exceedsVolumeCap(min, max)) {
                return true;
            }
            if (world == null) {
                world = worldOf(minObj);
            }
            if (world == null) {
                world = worldOf(maxObj);
            }
            if (world == null) {
                return true;
            }
            if (probe.isArenaWorld(world)) {
                return true;
            }
            int minX = Math.min(min[0], max[0]);
            int maxX = Math.max(min[0], max[0]);
            int minY = Math.min(min[1], max[1]);
            int maxY = Math.max(min[1], max[1]);
            int minZ = Math.min(min[2], max[2]);
            int maxZ = Math.max(min[2], max[2]);
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        Block block;
                        try {
                            block = world.getBlockAt(x, y, z);
                        } catch (Throwable ex) {
                            return true;
                        }
                        if (block != null && probe.isCarryOrDoorBlockedBlock(block, null)) {
                            return true;
                        }
                    }
                }
            }
            if (isProtectedPoint(door, "getEngine", world)) {
                return true;
            }
            return isProtectedPoint(door, "getPowerBlockLoc", world);
        } catch (Throwable ex) {
            return true;
        }
    }

    private static World worldOf(Object obj) {
        if (obj instanceof Location location) {
            try {
                return location.getWorld();
            } catch (Throwable ex) {
                return null;
            }
        }
        if (obj instanceof Block block) {
            try {
                return block.getWorld();
            } catch (Throwable ex) {
                return null;
            }
        }
        if (obj instanceof BlockState state) {
            try {
                Location location = state.getLocation();
                return location == null ? null : location.getWorld();
            } catch (Throwable ex) {
                return null;
            }
        }
        return null;
    }

    /** Engine/power point check: unreadable or protected points fail closed. */
    private boolean isProtectedPoint(Object door, String getter, World doorWorld) {
        Object point = invokeGetter(door, getter);
        if (point == null) {
            return true;
        }
        int[] coords = coordsOf(point);
        if (coords == null) {
            return true;
        }
        World world = worldOf(point);
        if (world == null) {
            world = doorWorld;
        }
        if (world == null) {
            return true;
        }
        Block block;
        try {
            block = world.getBlockAt(coords[0], coords[1], coords[2]);
        } catch (Throwable ex) {
            return true;
        }
        if (block == null) {
            return true;
        }
        return probe.isCarryOrDoorBlockedBlock(block, null);
    }

    /** Dynamic-event entry: cancels the (reflective) DoorEventTogglePrepare when blocked. */
    public boolean handleDoorTogglePrepare(Object event) {
        Object door = invokeGetter(event, "getDoor");
        boolean cancel = shouldCancelDoor(door);
        if (cancel) {
            tryCancelEvent(event);
        }
        return cancel;
    }

    // ---- session grants ----

    /** Grants the general-user node set when BigDoors is enabled; returns whether granted. */
    public boolean grantUserPermissions(Player player) {
        if (player == null) {
            return false;
        }
        boolean enabled;
        try {
            enabled = Boolean.TRUE.equals(bigDoorsEnabled.get());
        } catch (Throwable ex) {
            enabled = false;
        }
        if (!enabled) {
            return false;
        }
        return mask.grantTrue(player, USER_PERMISSIONS);
    }

    /** Revokes this guard's session attachment for one player. */
    public void revokeUserPermissions(Player player) {
        mask.release(player);
    }

    /** Grants to every online player (registration / plugin-enable sync). */
    public void syncAllOnline() {
        Collection<? extends Player> online;
        try {
            online = Bukkit.getOnlinePlayers();
        } catch (Throwable ex) {
            return;
        }
        if (online == null) {
            return;
        }
        for (Player player : online) {
            grantUserPermissions(player);
        }
    }

    /** Revokes from every online player (plugin-disable path). */
    public void revokeAllOnline() {
        Collection<? extends Player> online;
        try {
            online = Bukkit.getOnlinePlayers();
        } catch (Throwable ex) {
            online = List.of();
        }
        if (online != null) {
            for (Player player : online) {
                revokeUserPermissions(player);
            }
        }
        mask.cleanup();
    }

    /** True when BigDoors is currently enabled (session-grant gate). */
    public boolean isBigDoorsEnabled() {
        try {
            return Boolean.TRUE.equals(bigDoorsEnabled.get());
        } catch (Throwable ex) {
            return false;
        }
    }

    // ---- events ----

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (event != null) {
            try {
                grantUserPermissions(event.getPlayer());
            } catch (Throwable ignored) {
                // Grant retries on the next join/command cycle; never break login.
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event != null) {
            try {
                mask.release(event.getPlayer());
            } catch (Throwable ignored) {
                // Release is best-effort at quit.
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        if (event == null) {
            return;
        }
        String message;
        Player player;
        try {
            message = event.getMessage();
            player = event.getPlayer();
        } catch (Throwable ex) {
            return;
        }
        if (player != null) {
            // Keep the session grant fresh whenever the player uses a BigDoors command.
            grantUserPermissions(player);
        }
        if (player == null || !isBigDoorsCommandLabel(B243ce2ChestSorterGuard.commandLabel(message))) {
            return;
        }
        World world;
        try {
            world = player.getWorld();
        } catch (Throwable ex) {
            world = null;
        }
        String worldName = world == null ? null : safeName(world);
        if ((world != null && probe.isArenaWorld(world))
                || (worldName != null && B243ce2FacilityProbe.isArenaWorldName(worldName))) {
            event.setCancelled(true);
            B243ce2FacilityProbe.sendSafely(player, MSG_ARENA_DOOR);
        }
    }

    /** Releases every session attachment held by this guard. */
    public void cleanup() {
        mask.cleanup();
    }

    /** Attached mask (diagnostics/tests). */
    public B243ce2TransientPermMask mask() {
        return mask;
    }

    private static String safeName(World world) {
        try {
            return world.getName();
        } catch (Throwable ex) {
            return null;
        }
    }

    /** Material of a block-like object (diagnostics/tests helper kept for symmetry). */
    static Material materialOf(Block block) {
        try {
            return block == null ? null : block.getType();
        } catch (Throwable ex) {
            return null;
        }
    }

    /** Collected user nodes (copy for tests/diagnostics). */
    public List<String> userPermissions() {
        return new ArrayList<>(USER_PERMISSIONS);
    }
}
