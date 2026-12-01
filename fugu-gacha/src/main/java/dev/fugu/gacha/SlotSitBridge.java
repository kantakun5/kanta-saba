package dev.fugu.gacha;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Sit on the machine stool. Prefers GSit {@code createSeat}; falls back to an armor stand.
 * Strictly binds each seated player to the specific seat block and seat entity (P-019).
 */
public final class SlotSitBridge {
    private record SeatBinding(ArmorStand stand, UUID worldId, int x, int y, int z) {
        boolean matchesBlock(Block seat) {
            return seat != null
                    && seat.getWorld() != null
                    && worldId.equals(seat.getWorld().getUID())
                    && x == seat.getX()
                    && y == seat.getY()
                    && z == seat.getZ();
        }
    }

    private record GSitBinding(UUID worldId, int x, int y, int z, Entity seatEntity) {
        boolean matchesBlock(Block seat) {
            return seat != null
                    && seat.getWorld() != null
                    && worldId.equals(seat.getWorld().getUID())
                    && x == seat.getX()
                    && y == seat.getY()
                    && z == seat.getZ();
        }
    }

    private final Plugin plugin;
    private final Map<UUID, SeatBinding> fallbackSeats = new ConcurrentHashMap<>();
    private final Map<UUID, GSitBinding> gsitSeats = new ConcurrentHashMap<>();
    private final boolean gsitPresent;
    private Method createSeat;
    private Method isEntitySitting;
    private Method getSeatByEntity;

    public SlotSitBridge(JavaPlugin plugin) {
        this((Plugin) plugin);
    }

    SlotSitBridge(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        Plugin gsit =
                Bukkit.getPluginManager() != null
                        ? Bukkit.getPluginManager().getPlugin("GSit")
                        : null;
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
                try {
                    getSeatByEntity = api.getMethod("getSeatByEntity", org.bukkit.entity.LivingEntity.class);
                } catch (NoSuchMethodException ignored) {
                    try {
                        getSeatByEntity = api.getMethod("getSeat", org.bukkit.entity.LivingEntity.class);
                    } catch (NoSuchMethodException ignored2) {
                        getSeatByEntity = null;
                    }
                }
                plugin.getLogger().info("Slot: GSit linked");
            } catch (ReflectiveOperationException ex) {
                plugin.getLogger().log(Level.WARNING, "Slot: GSit found but API mismatch, using armor-stand sit", ex);
                createSeat = null;
                isEntitySitting = null;
                getSeatByEntity = null;
            }
        }
    }

    public boolean gsitPresent() {
        return gsitPresent && createSeat != null;
    }

    void recordGSitSeat(UUID playerId, Block seatBlock, Entity seatEntity) {
        if (playerId == null || seatBlock == null || seatBlock.getWorld() == null) {
            return;
        }
        gsitSeats.put(
                playerId,
                new GSitBinding(
                        seatBlock.getWorld().getUID(),
                        seatBlock.getX(),
                        seatBlock.getY(),
                        seatBlock.getZ(),
                        seatEntity));
    }

    void clearGSitSeat(UUID playerId) {
        if (playerId != null) {
            gsitSeats.remove(playerId);
        }
    }

    /** Package-private test hook for binding a fallback seat without spawning via World.spawn. */
    void bindFallbackSeatForTest(UUID playerId, ArmorStand stand, Block seat) {
        fallbackSeats.put(
                playerId,
                new SeatBinding(
                        stand,
                        seat.getWorld().getUID(),
                        seat.getX(),
                        seat.getY(),
                        seat.getZ()));
    }

    public boolean isSitting(Player player) {
        if (player == null || !player.isInsideVehicle()) {
            return false;
        }
        Entity vehicle = player.getVehicle();
        if (vehicle == null || isNonSeatVehicle(vehicle)) {
            return false;
        }
        SeatBinding fallback = fallbackSeats.get(player.getUniqueId());
        if (isValidFallbackSeat(player, fallback)) {
            return true;
        }
        if (gsitPresent() && isGsitSitting(player)) {
            GSitBinding binding = resolveGSitBinding(player);
            return binding != null
                    && (binding.seatEntity() == null
                            || (binding.seatEntity().isValid()
                                    && binding.seatEntity().equals(vehicle)));
        }
        return false;
    }

    /**
     * Strictly verifies the player is physically seated on the exact bound seat entity/block for
     * {@code seat} in the same world and within seat tolerance (rejects nearby foreign chairs,
     * arbitrary armor stands, boats/minecarts, and arbitrary {@code Pose.SITTING}).
     */
    public boolean isSittingOnSeat(Player player, Block seat) {
        if (player == null || seat == null || seat.getWorld() == null) {
            return false;
        }
        World playerWorld = player.getWorld();
        if (playerWorld == null || !playerWorld.equals(seat.getWorld())) {
            return false;
        }
        if (!player.isInsideVehicle()) {
            return false;
        }
        Entity vehicle = player.getVehicle();
        if (vehicle == null || isNonSeatVehicle(vehicle)) {
            return false;
        }
        Location seatCenter = seat.getLocation().add(0.5, 0.5, 0.5);
        Location playerLoc = player.getLocation();
        if (playerLoc == null
                || playerLoc.getWorld() == null
                || !playerLoc.getWorld().equals(seat.getWorld())
                || playerLoc.distanceSquared(seatCenter) > 2.25) {
            return false;
        }

        SeatBinding fallback = fallbackSeats.get(player.getUniqueId());
        if (fallback != null) {
            if (!fallback.matchesBlock(seat) || !isValidFallbackSeat(player, fallback)) {
                return false;
            }
            Location expectedStand = seat.getLocation().add(0.5, 0.05, 0.5);
            Location standLoc = fallback.stand().getLocation();
            return standLoc != null
                    && standLoc.getWorld() != null
                    && standLoc.getWorld().equals(seat.getWorld())
                    && standLoc.distanceSquared(expectedStand) <= 0.25;
        }

        if (gsitPresent() && isGsitSitting(player)) {
            GSitBinding gsit = resolveGSitBinding(player);
            if (gsit == null || !gsit.matchesBlock(seat)) {
                return false;
            }
            if (gsit.seatEntity() != null) {
                return gsit.seatEntity().isValid() && gsit.seatEntity().equals(vehicle);
            }
            Location vehicleLoc = vehicle.getLocation();
            return vehicleLoc != null
                    && vehicleLoc.getWorld() != null
                    && vehicleLoc.getWorld().equals(seat.getWorld())
                    && vehicleLoc.distanceSquared(seatCenter) <= 1.0;
        }

        return false;
    }

    private static boolean isValidFallbackSeat(Player player, SeatBinding binding) {
        if (binding == null || binding.stand() == null) {
            return false;
        }
        ArmorStand stand = binding.stand();
        return stand.isValid()
                && stand.equals(player.getVehicle())
                && stand.getPassengers().contains(player);
    }

    private boolean isGsitSitting(Player player) {
        if (isEntitySitting == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(isEntitySitting.invoke(null, player));
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    private GSitBinding resolveGSitBinding(Player player) {
        if (getSeatByEntity != null) {
            try {
                Object seatObj = getSeatByEntity.invoke(null, player);
                if (seatObj != null) {
                    Object blockObj = seatObj.getClass().getMethod("getBlock").invoke(seatObj);
                    Entity seatEntity = extractSeatEntity(seatObj);
                    if (blockObj instanceof Block block && block.getWorld() != null) {
                        GSitBinding live =
                                new GSitBinding(
                                        block.getWorld().getUID(),
                                        block.getX(),
                                        block.getY(),
                                        block.getZ(),
                                        seatEntity);
                        gsitSeats.put(player.getUniqueId(), live);
                        return live;
                    }
                }
            } catch (ReflectiveOperationException ignored) {
                // fall back to event-tracked GSitBinding
            }
        }
        return gsitSeats.get(player.getUniqueId());
    }

    private static Entity extractSeatEntity(Object gSeat) {
        try {
            Object entity = gSeat.getClass().getMethod("getSeatEntity").invoke(gSeat);
            return entity instanceof Entity e ? e : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    static boolean isNonSeatVehicle(Entity vehicle) {
        if (vehicle == null) {
            return false;
        }
        return vehicle instanceof org.bukkit.entity.Boat
                || vehicle instanceof org.bukkit.entity.Minecart
                || vehicle instanceof org.bukkit.entity.AbstractHorse
                || vehicle instanceof org.bukkit.entity.Strider
                || vehicle instanceof org.bukkit.entity.Pig;
    }

    public boolean sit(Player player, Block seat, float yaw) {
        if (isSittingOnSeat(player, seat)) {
            return true;
        }
        if (isSitting(player) || player.isInsideVehicle()) {
            stand(player);
        }
        if (createSeat != null) {
            try {
                Object result = createSeat.invoke(null, seat, player, Boolean.FALSE, yaw, Boolean.TRUE);
                if (result != null) {
                    Entity seatEntity = extractSeatEntity(result);
                    if (seatEntity == null && player.isInsideVehicle()) {
                        seatEntity = player.getVehicle();
                    }
                    recordGSitSeat(player.getUniqueId(), seat, seatEntity);
                    return true;
                }
            } catch (ReflectiveOperationException ex) {
                plugin.getLogger().log(Level.FINE, "GSit createSeat failed", ex);
            }
        }
        return sitArmorStand(player, seat, yaw);
    }

    public void stand(Player player) {
        if (player == null) {
            return;
        }
        gsitSeats.remove(player.getUniqueId());
        SeatBinding binding = fallbackSeats.remove(player.getUniqueId());
        if (binding != null && binding.stand() != null && binding.stand().isValid()) {
            binding.stand().removePassenger(player);
            binding.stand().remove();
        }
        if (player.isInsideVehicle()) {
            player.leaveVehicle();
        }
    }

    public void shutdown() {
        for (SeatBinding binding : fallbackSeats.values()) {
            if (binding != null && binding.stand() != null && binding.stand().isValid()) {
                binding.stand().remove();
            }
        }
        fallbackSeats.clear();
        gsitSeats.clear();
    }

    public void onQuit(UUID playerId) {
        gsitSeats.remove(playerId);
        SeatBinding binding = fallbackSeats.remove(playerId);
        if (binding != null && binding.stand() != null && binding.stand().isValid()) {
            binding.stand().remove();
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
        fallbackSeats.put(
                player.getUniqueId(),
                new SeatBinding(
                        stand,
                        seat.getWorld().getUID(),
                        seat.getX(),
                        seat.getY(),
                        seat.getZ()));
        return true;
    }
}
