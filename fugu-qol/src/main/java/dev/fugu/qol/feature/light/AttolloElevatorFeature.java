package dev.fugu.qol.feature.light;

import com.destroystokyo.paper.event.player.PlayerJumpEvent;
import dev.fugu.qol.QolConfig;
import dev.fugu.qol.store.PlayerPrefsStore;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.IntPredicate;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerToggleSneakEvent;

/**
 * Q-09 AttolloElevator (B-243a §3.1): standing on a daylight detector, jumping ascends and
 * sneaking descends to the next detector in the same {@code (x,z)} column within {@code 2..64m}
 * whose two cells above it are safe (passable). Per-player cooldown 400ms; guard must allow.
 */
public final class AttolloElevatorFeature implements Listener {

    public static final int MIN_DISTANCE = 2;
    public static final int MAX_DISTANCE = 64;
    public static final long COOLDOWN_MS = 400L;

    /**
     * Pure vertical scan: returns the first eligible sensor Y at distance {@code 2..64} from
     * {@code currentSensorY} (ascending when {@code upward}, descending otherwise), bounded by
     * {@code [minY, maxY]}, or {@code -1}. {@code eligible} decides sensor+safe-space per Y.
     */
    public static int scanSensorY(int currentSensorY, boolean upward, int minY, int maxY, IntPredicate eligible) {
        if (eligible == null) {
            return -1;
        }
        if (upward) {
            int from = Math.max(minY, currentSensorY + MIN_DISTANCE);
            int to = Math.min(maxY, currentSensorY + MAX_DISTANCE);
            for (int y = from; y <= to; y++) {
                if (eligible.test(y)) {
                    return y;
                }
            }
        } else {
            int from = Math.min(maxY, currentSensorY - MIN_DISTANCE);
            int to = Math.max(minY, currentSensorY - MAX_DISTANCE);
            for (int y = from; y >= to; y--) {
                if (eligible.test(y)) {
                    return y;
                }
            }
        }
        return -1;
    }

    /**
     * Resolves the sensor Y under the player's feet. A daylight detector is only 0.375 blocks
     * tall, so a player standing on one has feet at {@code sensorY + 0.375} and
     * {@code loc.getBlockY()} equals the sensor Y itself, whereas on a full block it is
     * {@code sensorY + 1}. Prefer the block at the feet Y (partial-block case), then the one
     * below it, or {@code -1} when neither is a daylight detector.
     */
    public static int resolveSensorY(int blockY, IntPredicate isDaylightDetectorAtY) {
        if (isDaylightDetectorAtY == null) {
            return -1;
        }
        if (isDaylightDetectorAtY.test(blockY)) {
            return blockY;
        }
        if (isDaylightDetectorAtY.test(blockY - 1)) {
            return blockY - 1;
        }
        return -1;
    }

    /**
     * Highest sensor Y the scan may consider: the sensor needs its two cells above (feet/head)
     * inside the world, so the scan is capped at {@code maxY - 2}.
     */
    public static int effectiveMaxSensorY(int worldMaxY) {
        return worldMaxY - 2;
    }

    /**
     * SPI inquiry for the teleport target: the target sensor cell and the two landing cells
     * above it must all answer PROVEN_UNOWNED (UNKNOWN/exception fails closed).
     */
    public static boolean targetCellsProvenUnowned(
            LightQolPorts.ProtectedBlockPort protection, UUID worldId, int x, int sensorY, int z) {
        if (protection == null || worldId == null) {
            return false;
        }
        try {
            return protection.queryBlock(worldId, x, sensorY, z).isProvenUnowned()
                    && protection.queryBlock(worldId, x, sensorY + 1, z).isProvenUnowned()
                    && protection.queryBlock(worldId, x, sensorY + 2, z).isProvenUnowned();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private final Supplier<QolConfig> configSupplier;
    private final PlayerPrefsStore prefs;
    private final LightQolPorts.Ports ports;
    private final BooleanSupplier intakeOpenSupplier;
    private final ConcurrentHashMap<UUID, Long> lastUseByPlayer = new ConcurrentHashMap<>();

    public AttolloElevatorFeature(
            Supplier<QolConfig> configSupplier, PlayerPrefsStore prefs, LightQolPorts.Ports ports) {
        this(configSupplier, prefs, ports, () -> true);
    }

    /** Intake-supplying variant: elevator use requires an open intake. */
    public AttolloElevatorFeature(
            Supplier<QolConfig> configSupplier,
            PlayerPrefsStore prefs,
            LightQolPorts.Ports ports,
            BooleanSupplier intakeOpenSupplier) {
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.prefs = prefs;
        this.ports = ports == null ? LightQolPorts.Ports.FAIL_CLOSED : ports;
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onJump(PlayerJumpEvent event) {
        tryElevator(event.getPlayer(), true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onToggleSneak(PlayerToggleSneakEvent event) {
        if (!event.isSneaking()) {
            return; // only the sneak-start edge descends
        }
        tryElevator(event.getPlayer(), false);
    }

    private void tryElevator(Player player, boolean upward) {
        if (player == null || !player.isOnline()) {
            return;
        }
        World world = player.getWorld();
        if (!LightFeatureSupport.isActive(
                configSupplier, prefs, QolConfig.Feature.Q09_ATTOLLO_ELEVATOR, player.getUniqueId(), world.getName(), intakeOpenSupplier)) {
            return;
        }
        if (!ports.guard().inspect(player.getUniqueId()).isAllowed()) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastUseByPlayer.get(player.getUniqueId());
        if (last != null && now - last < COOLDOWN_MS) {
            return;
        }
        Location loc = player.getLocation();
        int x = loc.getBlockX();
        int z = loc.getBlockZ();
        int sensorY =
                resolveSensorY(
                        loc.getBlockY(),
                        y -> world.getBlockAt(x, y, z).getType() == Material.DAYLIGHT_DETECTOR);
        if (sensorY < 0) {
            return;
        }
        int minY = world.getMinHeight();
        // Cap the scan at maxY - 2 so the sensor's two cells above always stay in-world.
        int maxY = effectiveMaxSensorY(world.getMaxHeight());
        int targetY =
                scanSensorY(
                        sensorY,
                        upward,
                        minY,
                        maxY,
                        y -> isEligibleSensor(world, x, y, z));
        if (targetY < 0) {
            return;
        }
        // SPI inquiry: never teleport into a protected/unknown target cell.
        if (!targetCellsProvenUnowned(ports.protection(), world.getUID(), x, targetY, z)) {
            return;
        }
        lastUseByPlayer.put(player.getUniqueId(), now);
        try {
            player.teleport(new Location(world, x + 0.5, targetY + 1.0, z + 0.5, loc.getYaw(), loc.getPitch()));
        } catch (RuntimeException ignored) {
            // Teleport failure is dropped (cooldown stays consumed to avoid retry storms).
        }
    }

    private static boolean isEligibleSensor(World world, int x, int y, int z) {
        if (world.getBlockAt(x, y, z).getType() != Material.DAYLIGHT_DETECTOR) {
            return false;
        }
        Block feet = world.getBlockAt(x, y + 1, z);
        Block head = world.getBlockAt(x, y + 2, z);
        return feet.isPassable() && head.isPassable();
    }

    public void forget(UUID playerId) {
        if (playerId != null) {
            lastUseByPlayer.remove(playerId);
        }
    }
}
