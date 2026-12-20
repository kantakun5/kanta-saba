package dev.fugu.qol.feature.b243ce2;

import java.util.List;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * SimpleCarryOn guard (B-243c-e2 §3): permission-masking at LOW and release at MONITOR so the
 * plugin's own HIGH/NORMAL handlers see {@code hasPermission == false} and return with zero
 * side effects, plus the synthetic-event stack guard (SimpleCarryOn fires
 * {@code BlockBreakEvent} / {@code BlockPlaceEvent} / zero-damage
 * {@code EntityDamageByEntityEvent} from inside {@code de.vexo.simplecarryon.*}).
 *
 * <p>The original interact events are never cancelled here, so SignShop/VillagerBridge
 * right-click handling stays untouched.
 */
public final class B243ce2SimpleCarryOnGuard implements Listener {

    public static final String PERM_PICKUP_BLOCKS = "simplecarryon.pickup.blocks";
    public static final String PERM_PICKUP_SPAWNERS = "simplecarryon.pickup.spawners";
    public static final String PERM_PICKUP_ENTITIES = "simplecarryon.pickup.entities";
    public static final String PERM_PICKUP_HOSTILE = "simplecarryon.pickup.hostile";
    public static final String PERM_PICKUP_PLAYERS = "simplecarryon.pickup.players";
    public static final String PERM_BYPASS = "simplecarryon.bypass";

    public static final String SIMPLECARRYON_PREFIX = "de.vexo.simplecarryon.";

    /** Stack-trace seam: true when the current call stack originates in SimpleCarryOn. */
    public interface StackInspector {
        boolean isFromSimpleCarryOn();
    }

    private final B243ce2FacilityProbe probe;
    private final B243ce2TransientPermMask mask;
    private final StackInspector stackInspector;

    /** Live guard (live stack inspection via Thread.getStackTrace). */
    public B243ce2SimpleCarryOnGuard(JavaPlugin owner, B243ce2FacilityProbe probe) {
        this(
                probe,
                new B243ce2TransientPermMask(owner),
                B243ce2SimpleCarryOnGuard::liveStackHasSimpleCarryOn);
    }

    /** Seam constructor for unit tests. */
    B243ce2SimpleCarryOnGuard(
            B243ce2FacilityProbe probe, B243ce2TransientPermMask mask, StackInspector stackInspector) {
        this.probe = probe != null ? probe : new B243ce2FacilityProbe();
        this.mask = mask != null ? mask : new B243ce2TransientPermMask((JavaPlugin) null);
        this.stackInspector = stackInspector != null ? stackInspector : () -> false;
    }

    static boolean liveStackHasSimpleCarryOn() {
        try {
            return stackContainsSimpleCarryOn(Thread.currentThread().getStackTrace());
        } catch (Throwable ex) {
            return false;
        }
    }

    /** True when any frame class name belongs to SimpleCarryOn. */
    public static boolean stackContainsSimpleCarryOn(String[] classNames) {
        if (classNames == null) {
            return false;
        }
        for (String name : classNames) {
            if (name != null && name.startsWith(SIMPLECARRYON_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    /** True when any frame class name belongs to SimpleCarryOn. */
    public static boolean stackContainsSimpleCarryOn(Iterable<String> classNames) {
        if (classNames == null) {
            return false;
        }
        for (String name : classNames) {
            if (name != null && name.startsWith(SIMPLECARRYON_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    /** Stack-trace-element form of {@link #stackContainsSimpleCarryOn(String[])}. */
    public static boolean stackContainsSimpleCarryOn(StackTraceElement[] trace) {
        if (trace == null) {
            return false;
        }
        for (StackTraceElement frame : trace) {
            if (frame != null && frame.getClassName() != null
                    && frame.getClassName().startsWith(SIMPLECARRYON_PREFIX)) {
                return true;
            }
        }
        return false;
    }

    // ---- (A) block interact ----

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = false)
    public void onPlayerInteractBlockMask(PlayerInteractEvent event) {
        if (event == null || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Block clicked;
        Player player;
        try {
            clicked = event.getClickedBlock();
            player = event.getPlayer();
        } catch (Throwable ex) {
            return;
        }
        if (clicked == null || player == null || !safeSneaking(player)) {
            return;
        }
        if (probe.isCarryOrDoorBlockedBlock(clicked, player)) {
            mask.maskFalse(player, List.of(PERM_PICKUP_BLOCKS, PERM_PICKUP_SPAWNERS, PERM_BYPASS));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onPlayerInteractRelease(PlayerInteractEvent event) {
        Player player = safePlayer(() -> event == null ? null : event.getPlayer());
        mask.release(player);
    }

    // ---- (B) entity interact ----

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = false)
    public void onPlayerInteractEntityMask(PlayerInteractEntityEvent event) {
        if (event == null) {
            return;
        }
        Player player;
        Entity clicked;
        try {
            player = event.getPlayer();
            clicked = event.getRightClicked();
        } catch (Throwable ex) {
            return;
        }
        if (player == null || clicked == null || !safeSneaking(player)) {
            return;
        }
        if (clicked instanceof Player target) {
            if (isArenaOrRestricted(player, target)) {
                mask.maskFalse(player, List.of(PERM_PICKUP_PLAYERS, PERM_BYPASS));
            }
            return;
        }
        if (probe.isCarryBlockedEntity(player, clicked)) {
            mask.maskFalse(
                    player, List.of(PERM_PICKUP_ENTITIES, PERM_PICKUP_HOSTILE, PERM_BYPASS));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onPlayerInteractEntityRelease(PlayerInteractEntityEvent event) {
        Player player = safePlayer(() -> event == null ? null : event.getPlayer());
        mask.release(player);
    }

    private boolean isArenaOrRestricted(Player actor, Player target) {
        if (target == null) {
            return true;
        }
        Location targetLocation = null;
        try {
            targetLocation = target.getLocation();
        } catch (Throwable ignored) {
            targetLocation = null;
        }
        if (targetLocation != null && probe.isArenaWorld(targetLocation)) {
            return true;
        }
        World targetWorld = null;
        try {
            targetWorld = target.getWorld();
        } catch (Throwable ignored) {
            targetWorld = null;
        }
        if (targetWorld != null
                && (probe.isArenaWorld(targetWorld)
                        || B243ce2FacilityProbe.isArenaWorldName(safeWorldName(targetWorld)))) {
            return true;
        }
        if (targetLocation == null && targetWorld == null) {
            // 対象の座標・ワールドが両方取得不能: restriction 判定へフォールバックせず Fail-Closed。
            return true;
        }
        return probe.isPlayerActionRestricted(actor) || probe.isPlayerActionRestricted(target);
    }

    // ---- (C) synthetic-event stack guard ----

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onSyntheticBlockBreak(BlockBreakEvent event) {
        if (event == null || !stackInspector.isFromSimpleCarryOn()) {
            return;
        }
        Block block = null;
        Player player = null;
        try {
            block = event.getBlock();
            player = event.getPlayer();
        } catch (Throwable ignored) {
            // Fall through with nulls: the probe fails closed below.
        }
        if (block == null || probe.isCarryOrDoorBlockedBlock(block, player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onSyntheticBlockPlace(BlockPlaceEvent event) {
        if (event == null || !stackInspector.isFromSimpleCarryOn()) {
            return;
        }
        Block placed = null;
        Player player = null;
        try {
            placed = event.getBlockPlaced();
            player = event.getPlayer();
        } catch (Throwable ignored) {
            // Fall through with nulls: the probe fails closed below.
        }
        if (placed == null || probe.isCarryOrDoorBlockedBlock(placed, player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onSyntheticEntityDamage(EntityDamageByEntityEvent event) {
        if (event == null || !stackInspector.isFromSimpleCarryOn()) {
            return;
        }
        Entity entity = null;
        Entity damager = null;
        try {
            entity = event.getEntity();
            damager = event.getDamager();
        } catch (Throwable ignored) {
            // Fall through with nulls.
        }
        if (entity == null) {
            return;
        }
        Player actor = damager instanceof Player player ? player : null;
        boolean blocked;
        if (entity instanceof Player target) {
            blocked = actor != null && isArenaOrRestricted(actor, target);
        } else {
            blocked = probe.isCarryBlockedEntity(actor, entity);
        }
        if (blocked) {
            event.setCancelled(true);
        }
    }

    // ---- lifecycle ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = safePlayer(() -> event == null ? null : event.getPlayer());
        mask.release(player);
    }

    /** Releases every transient mask held by this guard. */
    public void cleanup() {
        mask.cleanup();
    }

    /** Attached mask (diagnostics/tests). */
    public B243ce2TransientPermMask mask() {
        return mask;
    }

    private interface PlayerSupplier {
        Player get();
    }

    private static Player safePlayer(PlayerSupplier supplier) {
        try {
            return supplier.get();
        } catch (Throwable ex) {
            return null;
        }
    }

    private static boolean safeSneaking(Player player) {
        try {
            return player != null && player.isSneaking();
        } catch (Throwable ex) {
            return false;
        }
    }

    private static String safeWorldName(World world) {
        try {
            return world == null ? null : world.getName();
        } catch (Throwable ex) {
            return null;
        }
    }
}
