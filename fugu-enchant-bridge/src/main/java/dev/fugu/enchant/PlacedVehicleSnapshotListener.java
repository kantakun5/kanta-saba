package dev.fugu.enchant;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.vehicle.VehicleCreateEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Boats/minecarts placed from enchanted items keep the exact item on the entity PDC, so breaking
 * the vehicle gives the enchanted item back instead of a plain vanilla one. Container carts also
 * spill their contents.
 */
public final class PlacedVehicleSnapshotListener implements Listener {
    private static final long DISPENSE_WINDOW_NANOS = 500_000_000L;
    private static final int MAX_PENDING_DISPENSES = 64;
    private static final double MAX_DISPENSE_DIST_SQ = 9.0;

    private final JavaPlugin plugin;
    private final EnchantLoreService lore;
    private final EnchantBridgeConfig config;
    private final NamespacedKey itemKey;
    private final Deque<PendingDispense> pendingDispenses = new ArrayDeque<>();

    private record PendingDispense(
            UUID worldUid, double x, double y, double z, byte[] itemBytes, long createdNanos) {}

    public PlacedVehicleSnapshotListener(
            JavaPlugin plugin, EnchantLoreService lore, EnchantBridgeConfig config) {
        this.plugin = plugin;
        this.lore = lore;
        this.config = config;
        this.itemKey = new NamespacedKey(plugin, "placed_vehicle_item");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(EntityPlaceEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null || !isTracked(event.getEntity())) {
            return;
        }
        ItemStack hand =
                event.getHand() == EquipmentSlot.OFF_HAND
                        ? player.getInventory().getItemInOffHand()
                        : player.getInventory().getItemInMainHand();
        if (hand == null || GachaPrizeTag.isAir(hand.getType()) || !shouldSnapshot(hand)) {
            return;
        }
        ItemStack one = hand.clone();
        one.setAmount(1);
        Entity entity = event.getEntity();
        entity.getPersistentDataContainer()
                .set(itemKey, PersistentDataType.BYTE_ARRAY, one.serializeAsBytes());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent event) {
        if (!config.enabled()) {
            return;
        }
        ItemStack item = event.getItem();
        if (item == null || GachaPrizeTag.isAir(item.getType()) || !isVehicleMaterial(item.getType())) {
            return;
        }
        if (!EnchantLevels.hasAny(item) && !GachaPrizeTag.isGachaPrize(item)) {
            return;
        }
        Block block = event.getBlock();
        World world = block.getWorld();
        if (world == null) {
            return;
        }
        Block target = block;
        if (block.getBlockData() instanceof Directional dir) {
            target = block.getRelative(dir.getFacing());
        }
        ItemStack one = item.clone();
        one.setAmount(1);
        long now = System.nanoTime();
        prunePendingDispenses(now);
        pendingDispenses.addLast(
                new PendingDispense(
                        world.getUID(),
                        target.getX() + 0.5,
                        target.getY() + 0.5,
                        target.getZ() + 0.5,
                        one.serializeAsBytes(),
                        now));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleCreate(VehicleCreateEvent event) {
        if (!config.enabled() || pendingDispenses.isEmpty()) {
            return;
        }
        Entity vehicle = event.getVehicle();
        if (!isTracked(vehicle)) {
            return;
        }
        if (vehicle.getPersistentDataContainer().has(itemKey, PersistentDataType.BYTE_ARRAY)) {
            return;
        }
        Location loc = vehicle.getLocation();
        World world = loc.getWorld();
        if (world == null) {
            return;
        }
        long now = System.nanoTime();
        prunePendingDispenses(now);
        Iterator<PendingDispense> it = pendingDispenses.iterator();
        while (it.hasNext()) {
            PendingDispense p = it.next();
            if (!p.worldUid().equals(world.getUID())) {
                continue;
            }
            double dx = loc.getX() - p.x();
            double dy = loc.getY() - p.y();
            double dz = loc.getZ() - p.z();
            if (dx * dx + dy * dy + dz * dz <= MAX_DISPENSE_DIST_SQ) {
                vehicle.getPersistentDataContainer()
                        .set(itemKey, PersistentDataType.BYTE_ARRAY, p.itemBytes());
                it.remove();
                return;
            }
        }
    }

    private void prunePendingDispenses(long now) {
        while (!pendingDispenses.isEmpty()
                && (pendingDispenses.size() >= MAX_PENDING_DISPENSES
                        || now - pendingDispenses.peekFirst().createdNanos()
                                > DISPENSE_WINDOW_NANOS)) {
            pendingDispenses.removeFirst();
        }
    }

    static boolean isVehicleMaterial(Material type) {
        if (type == null || type == Material.TNT_MINECART) {
            return false;
        }
        String name = type.name();
        return name.endsWith("_BOAT")
                || name.endsWith("_CHEST_BOAT")
                || name.endsWith("_RAFT")
                || name.endsWith("_CHEST_RAFT")
                || name.endsWith("MINECART");
    }

    /** Enchanted vehicles and gacha prize vehicles (even without enchants) keep their PDC. */
    static boolean shouldSnapshot(ItemStack hand) {
        return hand != null
                && !GachaPrizeTag.isAir(hand.getType())
                && isVehicleMaterial(hand.getType())
                && GachaPrizeTag.shouldPreserve(hand);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDestroy(VehicleDestroyEvent event) {
        if (!config.enabled()) {
            return;
        }
        Entity vehicle = event.getVehicle();
        byte[] bytes =
                vehicle.getPersistentDataContainer().get(itemKey, PersistentDataType.BYTE_ARRAY);
        if (bytes == null || bytes.length == 0) {
            return;
        }
        ItemStack restored;
        try {
            restored = ItemStack.deserializeBytes(bytes);
        } catch (RuntimeException ex) {
            return;
        }
        if (restored == null || restored.getType().isAir()) {
            return;
        }
        restored.setAmount(1);
        event.setCancelled(true);
        Location at = vehicle.getLocation();
        // Do NOT spill the container here. Paper/vanilla still runs ChestBoat/MinecartChest
        // dropContents() after the cancelled destroy, so dropping here would duplicate every item.
        vehicle.eject();
        vehicle.remove();
        GachaPrizeTag.keepThroughRefresh(restored, () -> lore.refresh(restored));
        at.getWorld().dropItemNaturally(at, restored);
    }

    private static boolean isTracked(Entity entity) {
        if (entity instanceof Boat) {
            return true;
        }
        return entity instanceof Minecart && !(entity instanceof ExplosiveMinecart);
    }
}
