package dev.fugu.qol.feature.b243c3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.event.vehicle.VehicleUpdateEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * MinecartTrains guard (Q5-1/Q5-2) using only the public Bukkit PDC API.
 *
 * <p>MinecartTrains couples carts at {@code NORMAL} priority by writing the parent UUID into
 * the clicked cart's {@code minecarttrains:coupler} PDC. This guard snapshots that PDC at
 * {@code LOWEST} (before the plugin runs) and re-checks at {@code HIGH} (same tick, right
 * after): protected area, unresolvable/invalid parent, loop, branch (Y) coupling, and the
 * 8-cart cap each roll the PDC back to the snapshot. A {@code LOWEST VehicleMoveEvent} handler
 * detach­es orphaned couplers before the plugin's {@code NORMAL} handler dereferences a missing
 * parent (beta NPE prevention).
 */
public final class B243c3MinecartTrainsGuard implements Listener {

    /** Maximum coupled carts per train (8 allowed, the 9th is refused). */
    public static final int MAX_TRAIN_CARTS = 8;

    public static final NamespacedKey COUPLER_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("minecarttrains:coupler"));

    public static final String MSG_PROTECTED_AREA = "§c保護領域内ではトロッコを連結できません。";
    public static final String MSG_PARENT_INVALID = "§c連結先のトロッコが見つかりません。";
    public static final String MSG_LOOP = "§cトロッコをループ連結できません。";
    public static final String MSG_BRANCH = "§cこのトロッコは既に他の車両と連結されています。";
    public static final String MSG_TOO_LONG = "§c連結できるトロッコは最大 8 両までです。";

    private static final String ABSENT = "\u0000ABSENT";

    private final B243c3ProtectionLookup lookup;
    private final Map<UUID, String> snapshots = new ConcurrentHashMap<>();

    public B243c3MinecartTrainsGuard(B243c3ProtectionLookup lookup) {
        this.lookup = lookup == null ? new B243c3ProtectionLookup() : lookup;
    }

    /** Drops every pending LOWEST snapshot (cleanup / tests). */
    public void clearSnapshots() {
        snapshots.clear();
    }

    // ---- coupler PDC helpers ----

    static String readCoupler(Minecart cart) {
        if (cart == null) {
            return null;
        }
        try {
            PersistentDataContainer pdc = cart.getPersistentDataContainer();
            if (pdc == null) {
                return null;
            }
            String value = pdc.get(COUPLER_KEY, PersistentDataType.STRING);
            return value == null || value.isBlank() ? null : value;
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    static void writeCoupler(Minecart cart, String value) {
        if (cart == null) {
            return;
        }
        try {
            PersistentDataContainer pdc = cart.getPersistentDataContainer();
            if (pdc != null) {
                pdc.set(COUPLER_KEY, PersistentDataType.STRING, value);
            }
        } catch (RuntimeException ex) {
            // Rollback failure is surfaced by the next read; never throw into the event bus.
        }
    }

    static void removeCoupler(Minecart cart) {
        if (cart == null) {
            return;
        }
        try {
            PersistentDataContainer pdc = cart.getPersistentDataContainer();
            if (pdc != null) {
                pdc.remove(COUPLER_KEY);
            }
        } catch (RuntimeException ex) {
            // Best-effort detach; the move handler retries on the next move event.
        }
    }

    static UUID parseUuid(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(text.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /**
     * Restores {@code cart}'s coupler to the LOWEST snapshot. A snapshot that is itself broken
     * (unparseable, or pointing at the cart itself) is removed instead of restored.
     */
    static void rollbackCoupler(Minecart cart, String snapshot) {
        if (cart == null) {
            return;
        }
        UUID snapshotParent = parseUuid(snapshot);
        UUID selfId = null;
        try {
            selfId = cart.getUniqueId();
        } catch (RuntimeException ignored) {
            selfId = null;
        }
        if (snapshotParent != null && !snapshotParent.equals(selfId)) {
            writeCoupler(cart, snapshot.trim());
        } else {
            removeCoupler(cart);
        }
    }

    // ---- pure graph decisions (unit-test seams) ----

    /** True when following {@code childToParent} from {@code start} revisits a cart (cycle). */
    public static boolean hasLoop(Map<UUID, UUID> childToParent, UUID start) {
        if (childToParent == null || start == null) {
            return false;
        }
        Set<UUID> visited = new HashSet<>();
        UUID cursor = start;
        while (cursor != null) {
            if (!visited.add(cursor)) {
                return true;
            }
            cursor = childToParent.get(cursor);
        }
        return false;
    }

    /** True when some other cart already points at {@code parentId} (Y-branch coupling). */
    public static boolean hasBranch(Map<UUID, UUID> childToParent, UUID clickedCart, UUID parentId) {
        if (childToParent == null || parentId == null) {
            return false;
        }
        for (Map.Entry<UUID, UUID> entry : childToParent.entrySet()) {
            if (entry == null || entry.getKey() == null || entry.getKey().equals(clickedCart)) {
                continue;
            }
            if (parentId.equals(entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Size of the undirected coupler component containing {@code seed}, considering only edges
     * whose endpoints are both in {@code allCartIds} (the seed itself always counts once).
     */
    public static int componentSize(Map<UUID, UUID> childToParent, Set<UUID> allCartIds, UUID seed) {
        if (seed == null) {
            return 0;
        }
        Set<UUID> nodes = new HashSet<>();
        nodes.add(seed);
        if (allCartIds != null) {
            nodes.addAll(allCartIds);
        }
        Map<UUID, List<UUID>> adjacency = new HashMap<>();
        if (childToParent != null) {
            for (Map.Entry<UUID, UUID> edge : childToParent.entrySet()) {
                if (edge == null || edge.getKey() == null || edge.getValue() == null) {
                    continue;
                }
                if (!nodes.contains(edge.getKey()) || !nodes.contains(edge.getValue())) {
                    continue;
                }
                adjacency.computeIfAbsent(edge.getKey(), ignored -> new ArrayList<>()).add(edge.getValue());
                adjacency.computeIfAbsent(edge.getValue(), ignored -> new ArrayList<>()).add(edge.getKey());
            }
        }
        Set<UUID> seen = new HashSet<>();
        Deque<UUID> queue = new ArrayDeque<>();
        seen.add(seed);
        queue.add(seed);
        while (!queue.isEmpty()) {
            UUID current = queue.poll();
            for (UUID next : adjacency.getOrDefault(current, List.of())) {
                if (seen.add(next)) {
                    queue.add(next);
                }
            }
        }
        return seen.size();
    }

    /** True when the joined component would exceed {@link #MAX_TRAIN_CARTS} (9+ carts). */
    public static boolean exceedsTrainCap(int componentSize) {
        return componentSize > MAX_TRAIN_CARTS;
    }

    /** Orphan-detach rule for the VehicleMove handler. */
    public static boolean shouldDetachCoupler(
            boolean parseOk, boolean parentExists, boolean parentIsMinecart, boolean parentValid,
            boolean sameWorld) {
        return !parseOk || !parentExists || !parentIsMinecart || !parentValid || !sameWorld;
    }

    /** True when the coupler value changed since the LOWEST snapshot (plugin wrote it). */
    public static boolean couplerChanged(String snapshot, String current) {
        String before = snapshot == null ? null : snapshot.trim();
        String after = current == null ? null : current.trim();
        if (before != null && before.isBlank()) {
            before = null;
        }
        if (after != null && after.isBlank()) {
            after = null;
        }
        return !Objects.equals(before, after);
    }

    // ---- live entity resolution ----

    private static Entity resolveEntity(UUID id) {
        if (id == null) {
            return null;
        }
        try {
            return Bukkit.getEntity(id);
        } catch (Throwable ex) {
            return null;
        }
    }

    private static Location safeLocation(Entity entity) {
        if (entity == null) {
            return null;
        }
        try {
            return entity.getLocation();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static World safeWorld(Entity entity) {
        if (entity == null) {
            return null;
        }
        try {
            return entity.getWorld();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean sameWorld(World a, World b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        try {
            UUID aId = a.getUID();
            UUID bId = b.getUID();
            return aId != null && aId.equals(bId);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** Builds the live coupler graph of one world (child cart UUID -&gt; parent cart UUID). */
    private Map<UUID, UUID> liveCouplerGraph(World world, Minecart clickedCart, String clickedCoupler) {
        Map<UUID, UUID> graph = new HashMap<>();
        Set<UUID> seen = new HashSet<>();
        try {
            if (world != null) {
                for (Minecart cart : world.getEntitiesByClass(Minecart.class)) {
                    if (cart == null) {
                        continue;
                    }
                    UUID id;
                    try {
                        id = cart.getUniqueId();
                    } catch (RuntimeException ex) {
                        continue;
                    }
                    if (id == null) {
                        continue;
                    }
                    seen.add(id);
                    String coupler = cart == clickedCart ? clickedCoupler : readCoupler(cart);
                    UUID parent = parseUuid(coupler);
                    if (parent != null) {
                        graph.put(id, parent);
                    }
                }
            }
        } catch (RuntimeException ex) {
            // Fall through with whatever was collected; the clicked cart edge is added below.
        }
        UUID clickedId = null;
        try {
            clickedId = clickedCart == null ? null : clickedCart.getUniqueId();
        } catch (RuntimeException ignored) {
            clickedId = null;
        }
        UUID clickedParent = parseUuid(clickedCoupler);
        if (clickedId != null) {
            seen.add(clickedId);
            if (clickedParent != null) {
                graph.put(clickedId, clickedParent);
            } else {
                graph.remove(clickedId);
            }
            if (clickedParent != null) {
                seen.add(clickedParent);
            }
        }
        return graph;
    }

    private Set<UUID> liveCartIds(World world, Minecart clickedCart) {
        Set<UUID> ids = new HashSet<>();
        try {
            if (world != null) {
                for (Minecart cart : world.getEntitiesByClass(Minecart.class)) {
                    if (cart != null && cart.getUniqueId() != null) {
                        ids.add(cart.getUniqueId());
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // ids stays partial; componentSize still counts the seed.
        }
        try {
            if (clickedCart != null && clickedCart.getUniqueId() != null) {
                ids.add(clickedCart.getUniqueId());
            }
        } catch (RuntimeException ignored) {
            // Seed-less counting degrades to the clicked cart alone.
        }
        return ids;
    }

    private boolean isProtectedForCoupling(Player player, Location location) {
        return lookup.isAreaBlocked(location, player, true);
    }

    private static void sendSafely(Player player, String message) {
        if (player == null || message == null) {
            return;
        }
        try {
            player.sendMessage(message);
        } catch (RuntimeException ignored) {
            // Keep the guard quiet on messaging failure; the rollback already happened.
        }
    }

    // ---- event handlers ----

    /** LOWEST snapshot of the clicked cart's coupler PDC, before MinecartTrains runs (NORMAL). */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onInteractSnapshot(PlayerInteractEntityEvent event) {
        Entity clicked = null;
        try {
            clicked = event.getRightClicked();
        } catch (RuntimeException ignored) {
            clicked = null;
        }
        if (!(clicked instanceof Minecart cart)) {
            return;
        }
        UUID cartId;
        try {
            cartId = cart.getUniqueId();
        } catch (RuntimeException ex) {
            return;
        }
        if (cartId == null) {
            return;
        }
        String current = readCoupler(cart);
        snapshots.put(cartId, current == null ? ABSENT : current);
    }

    /** HIGH re-check (same tick, after MinecartTrains' NORMAL handler): roll back violations. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = false)
    public void onInteractRecheck(PlayerInteractEntityEvent event) {
        Entity clicked = null;
        try {
            clicked = event.getRightClicked();
        } catch (RuntimeException ignored) {
            clicked = null;
        }
        if (!(clicked instanceof Minecart cart)) {
            return;
        }
        UUID cartId;
        try {
            cartId = cart.getUniqueId();
        } catch (RuntimeException ex) {
            return;
        }
        if (cartId == null) {
            return;
        }
        String snapshotRaw = snapshots.remove(cartId);
        String snapshot = snapshotRaw == null || ABSENT.equals(snapshotRaw) ? null : snapshotRaw;
        String current = readCoupler(cart);
        if (current == null || !couplerChanged(snapshot, current)) {
            return;
        }
        Player player = null;
        try {
            player = event.getPlayer();
        } catch (RuntimeException ignored) {
            player = null;
        }
        World world = safeWorld(cart);
        UUID parentId = parseUuid(current);
        Entity parentEntity = parentId == null ? null : resolveEntity(parentId);
        Minecart parentCart = parentEntity instanceof Minecart minecart ? minecart : null;
        boolean parentValid = false;
        if (parentCart != null) {
            try {
                parentValid = parentCart.isValid();
            } catch (RuntimeException ex) {
                parentValid = false;
            }
        }
        boolean parentInvalid = parentId == null
                || parentEntity == null
                || parentCart == null
                || !parentValid
                || parentId.equals(cartId)
                || !sameWorld(safeWorld(parentCart), world);

        Map<UUID, UUID> graph = liveCouplerGraph(world, cart, current);
        Set<UUID> cartIds = liveCartIds(world, cart);
        boolean loop = parentId != null && hasLoop(graph, cartId);
        boolean branch = parentId != null && hasBranch(graph, cartId, parentId);
        int joinedSize = componentSize(graph, cartIds, cartId);
        boolean tooLong = exceedsTrainCap(joinedSize);

        boolean protectedArea = isProtectedForCoupling(player, B243c3ProtectionLookup.safeLocation(player))
                || isProtectedForCoupling(player, safeLocation(cart))
                || (parentCart != null && isProtectedForCoupling(player, safeLocation(parentCart)));

        String reason = null;
        if (protectedArea) {
            reason = MSG_PROTECTED_AREA;
        } else if (parentInvalid) {
            reason = MSG_PARENT_INVALID;
        } else if (loop) {
            reason = MSG_LOOP;
        } else if (branch) {
            reason = MSG_BRANCH;
        } else if (tooLong) {
            reason = MSG_TOO_LONG;
        }
        if (reason != null) {
            rollbackCoupler(cart, snapshot);
            sendSafely(player, reason);
        }
    }

    /**
     * LOWEST orphan detach on vehicle update: MinecartTrains parses the coupler UUID every tick
     * in its {@code OnVehicleUpdateEvent} handler too, so an invalid/orphaned coupler must be
     * removed here as well, before that handler dereferences it.
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onVehicleUpdate(VehicleUpdateEvent event) {
        Entity vehicle = null;
        try {
            vehicle = event.getVehicle();
        } catch (RuntimeException ignored) {
            vehicle = null;
        }
        detachOrphanCouplerIfNeeded(vehicle);
    }

    /** LOWEST orphan detach: removes couplers whose parent vanished before the plugin sees them. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = false)
    public void onVehicleMove(VehicleMoveEvent event) {
        Entity vehicle = null;
        try {
            vehicle = event.getVehicle();
        } catch (RuntimeException ignored) {
            vehicle = null;
        }
        detachOrphanCouplerIfNeeded(vehicle);
    }

    /** Shared orphan/invalid coupler detach used by both the move and update handlers. */
    private void detachOrphanCouplerIfNeeded(Entity vehicle) {
        if (!(vehicle instanceof Minecart cart)) {
            return;
        }
        String coupler = readCoupler(cart);
        if (coupler == null) {
            return;
        }
        UUID parentId = parseUuid(coupler);
        boolean parseOk = parentId != null;
        Entity parentEntity = parseOk ? resolveEntity(parentId) : null;
        boolean parentIsMinecart = parentEntity instanceof Minecart;
        boolean parentValid = false;
        if (parentIsMinecart) {
            try {
                parentValid = ((Minecart) parentEntity).isValid();
            } catch (RuntimeException ex) {
                parentValid = false;
            }
        }
        boolean sameWorld = parentIsMinecart
                && sameWorld(safeWorld((Entity) parentEntity), safeWorld(cart));
        if (shouldDetachCoupler(parseOk, parentEntity != null, parentIsMinecart, parentValid, sameWorld)) {
            removeCoupler(cart);
        }
    }
}
