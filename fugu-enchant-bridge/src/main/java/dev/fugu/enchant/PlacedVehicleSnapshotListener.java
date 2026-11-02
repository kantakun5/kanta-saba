package dev.fugu.enchant;

import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPlaceEvent;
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
    private final JavaPlugin plugin;
    private final EnchantLoreService lore;
    private final EnchantBridgeConfig config;
    private final NamespacedKey itemKey;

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
        if (hand == null || hand.getType().isAir() || !EnchantLevels.hasAny(hand)) {
            return;
        }
        ItemStack one = hand.clone();
        one.setAmount(1);
        Entity entity = event.getEntity();
        entity.getPersistentDataContainer()
                .set(itemKey, PersistentDataType.BYTE_ARRAY, one.serializeAsBytes());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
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
        lore.refresh(restored);
        at.getWorld().dropItemNaturally(at, restored);
    }

    private static boolean isTracked(Entity entity) {
        if (entity instanceof Boat) {
            return true;
        }
        return entity instanceof Minecart && !(entity instanceof ExplosiveMinecart);
    }
}
