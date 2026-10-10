package dev.fugu.gacha;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Sit on the machine stool. Prefers GSit {@code createSeat}; falls back to an armor stand.
 */
public final class SlotSitBridge {
    private final JavaPlugin plugin;
    private final Map<UUID, ArmorStand> fallbackSeats = new ConcurrentHashMap<>();
    private final boolean gsitPresent;
    private Method createSeat;
    private Method isEntitySitting;

    public SlotSitBridge(JavaPlugin plugin) {
        this.plugin = plugin;
        Plugin gsit = Bukkit.getPluginManager().getPlugin("GSit");
        this.gsitPresent = gsit != null && gsit.isEnabled();
        if (gsitPresent) {
            try {
                Class<?> api = Class.forName("dev.geco.gsit.api.GSitAPI");
                createSeat =
                        api.getMethod(
                                "createSeat",
                                Block.class,
                                org.bukkit.entity.LivingEntity.class,
                                boolean.class,
                                float.class,
                                boolean.class);
                isEntitySitting = api.getMethod("isEntitySitting", org.bukkit.entity.LivingEntity.class);
                plugin.getLogger().info("Slot: GSit linked");
            } catch (ReflectiveOperationException ex) {
                plugin.getLogger().log(Level.WARNING, "Slot: GSit found but API mismatch, using armor-stand sit", ex);
                createSeat = null;
                isEntitySitting = null;
            }
        }
    }

    public boolean gsitPresent() {
        return gsitPresent && createSeat != null;
    }

    public boolean isSitting(Player player) {
        if (player.isInsideVehicle() || player.getPose() == Pose.SITTING) {
            return true;
        }
        if (isEntitySitting != null) {
            try {
                Object sitting = isEntitySitting.invoke(null, player);
                return Boolean.TRUE.equals(sitting);
            } catch (ReflectiveOperationException ignored) {
                return false;
            }
        }
        return fallbackSeats.containsKey(player.getUniqueId());
    }

    public boolean sit(Player player, Block seat, float yaw) {
        if (isSitting(player)) {
            return true;
        }
        if (createSeat != null) {
            try {
                Object result = createSeat.invoke(null, seat, player, Boolean.FALSE, yaw, Boolean.TRUE);
                if (result != null) {
                    return true;
                }
            } catch (ReflectiveOperationException ex) {
                plugin.getLogger().log(Level.FINE, "GSit createSeat failed", ex);
            }
        }
        return sitArmorStand(player, seat, yaw);
    }

    public void stand(Player player) {
        ArmorStand stand = fallbackSeats.remove(player.getUniqueId());
        if (stand != null && stand.isValid()) {
            stand.removePassenger(player);
            stand.remove();
        }
        if (player.isInsideVehicle()) {
            player.leaveVehicle();
        }
    }

    public void shutdown() {
        for (ArmorStand stand : fallbackSeats.values()) {
            if (stand != null && stand.isValid()) {
                stand.remove();
            }
        }
        fallbackSeats.clear();
    }

    public void onQuit(UUID playerId) {
        ArmorStand stand = fallbackSeats.remove(playerId);
        if (stand != null && stand.isValid()) {
            stand.remove();
        }
    }

    private boolean sitArmorStand(Player player, Block seat, float yaw) {
        Location loc = seat.getLocation().add(0.5, 0.05, 0.5);
        loc.setYaw(yaw);
        loc.setPitch(0f);
        ArmorStand stand =
                seat.getWorld()
                        .spawn(
                                loc,
                                ArmorStand.class,
                                as -> {
                                    as.setInvisible(true);
                                    as.setGravity(false);
                                    as.setInvulnerable(true);
                                    as.setBasePlate(false);
                                    as.setArms(false);
                                    as.setSmall(true);
                                    as.setCollidable(false);
                                    as.setPersistent(false);
                                    as.setSilent(true);
                                    as.addScoreboardTag(SlotMachineLayout.TAG);
                                });
        boolean ok = stand.addPassenger(player);
        if (!ok) {
            stand.remove();
            return false;
        }
        fallbackSeats.put(player.getUniqueId(), stand);
        return true;
    }
}
