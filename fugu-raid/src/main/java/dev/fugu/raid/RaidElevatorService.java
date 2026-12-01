package dev.fugu.raid;

import com.destroystokyo.paper.event.player.PlayerJumpEvent;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;

/** Directed daylight-sensor multi-floor elevator service. */
public final class RaidElevatorService implements Listener {
    private final String worldName;
    private final long cooldownMillis;
    private final RaidElevatorGraph graph = new RaidElevatorGraph();
    private final Map<UUID, Long> cooldownUntil = new ConcurrentHashMap<>();
    private volatile BooleanSupplier placingGuard = () -> false;
    private volatile BiPredicate<Player, Location> teleportCallback;

    public RaidElevatorService(String worldName, long cooldownMillis) {
        this.worldName = Objects.requireNonNull(worldName, "worldName");
        this.cooldownMillis = Math.max(0L, cooldownMillis);
    }

    public RaidElevatorService(
            String worldName,
            long cooldownMillis,
            BooleanSupplier placingGuard,
            BiPredicate<Player, Location> teleportCallback) {
        this(worldName, cooldownMillis);
        bindWorldGuard(placingGuard, teleportCallback);
    }

    public void bindWorldGuard(
            BooleanSupplier placingGuard, BiPredicate<Player, Location> teleportCallback) {
        this.placingGuard = placingGuard == null ? () -> false : placingGuard;
        this.teleportCallback = teleportCallback;
    }

    public void link(Location lower, Location upper) {
        graph.link(key(lower), 0, key(upper), 1);
    }

    public void link(RaidElevatorLinkSpec spec) {
        graph.link(spec);
    }

    public void registerAll(List<RaidElevatorLinkSpec> specs) {
        graph.clear();
        if (specs == null) {
            return;
        }
        for (RaidElevatorLinkSpec spec : specs) {
            graph.link(spec);
        }
    }

    public void clear() {
        graph.clear();
        cooldownUntil.clear();
    }

    public int sensorCount() {
        return graph.sensorCount();
    }

    public int linkCount() {
        return graph.linkCount();
    }

    public boolean hasUp(int x, int y, int z) {
        return graph.hasUp(new RaidElevatorGraph.BlockKey(x, y, z));
    }

    public boolean hasDown(int x, int y, int z) {
        return graph.hasDown(new RaidElevatorGraph.BlockKey(x, y, z));
    }

    public RaidElevatorGraph graph() {
        return graph;
    }

    @EventHandler
    public void onJump(PlayerJumpEvent event) {
        Player player = event.getPlayer();
        if (player.isSneaking()) {
            return;
        }
        handle(player, true);
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent event) {
        if (!event.isSneaking()) {
            return;
        }
        handle(event.getPlayer(), false);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cooldownUntil.remove(event.getPlayer().getUniqueId());
    }

    private void handle(Player player, boolean up) {
        if (!player.hasPermission("fugu.raid.use")) {
            return;
        }
        if (!worldName.equals(player.getWorld().getName())) {
            return;
        }
        Block sensor = sensorUnder(player);
        if (sensor == null) {
            return;
        }
        if (placingGuard.getAsBoolean()) {
            player.sendActionBar(Component.text("再生成中のため移動できない", NamedTextColor.RED));
            return;
        }
        long now = System.currentTimeMillis();
        Long until = cooldownUntil.get(player.getUniqueId());
        if (until != null && now < until) {
            return;
        }
        RaidElevatorGraph.FloorTarget destination = graph.resolve(key(sensor), up);
        if (destination == null) {
            player.sendActionBar(Component.text("この方向には行けない", NamedTextColor.GRAY));
            return;
        }
        Block destDetector =
                player.getWorld().getBlockAt(destination.x(), destination.y(), destination.z());
        Block destFeet =
                player.getWorld()
                        .getBlockAt(destination.x(), destination.y() + 1, destination.z());
        Block destHead =
                player.getWorld()
                        .getBlockAt(destination.x(), destination.y() + 2, destination.z());
        if (destDetector.getType() != Material.DAYLIGHT_DETECTOR
                || !isSafeLandingSpace(destFeet)
                || !isSafeLandingSpace(destHead)) {
            player.sendActionBar(Component.text("移動先が安全でないため中止しました", NamedTextColor.RED));
            return;
        }
        Location to =
                new Location(
                        player.getWorld(),
                        destination.x() + 0.5,
                        RaidCoordinates.feetYFromDetectorY(destination.y()),
                        destination.z() + 0.5,
                        player.getLocation().getYaw(),
                        player.getLocation().getPitch());
        BiPredicate<Player, Location> callback = teleportCallback;
        boolean ok = callback != null ? callback.test(player, to) : player.teleport(to);
        if (!ok) {
            return;
        }
        player.setFallDistance(0);
        cooldownUntil.put(player.getUniqueId(), now + cooldownMillis);
        player.playSound(to, Sound.ENTITY_ENDERMAN_TELEPORT, 0.6f, 1.4f);
        to.getWorld().spawnParticle(Particle.PORTAL, to, 24, 0.35, 0.6, 0.35, 0.05);
        String directionLabel = up ? "上へ" : "下へ";
        int displayFloor = destination.targetFloor() + 1;
        player.sendActionBar(
                Component.text(
                        directionLabel + " (" + displayFloor + "F)", NamedTextColor.AQUA));
    }

    static boolean isSafeLandingMaterial(Material type) {
        if (type == null) {
            return false;
        }
        return switch (type) {
            case LAVA,
                    WATER,
                    FIRE,
                    SOUL_FIRE,
                    CAMPFIRE,
                    SOUL_CAMPFIRE,
                    CACTUS,
                    SWEET_BERRY_BUSH,
                    WITHER_ROSE,
                    POWDER_SNOW,
                    COBWEB,
                    POINTED_DRIPSTONE -> false;
            default -> true;
        };
    }

    static boolean isSafeLandingSpace(Block block) {
        return block != null
                && block.isPassable()
                && !block.isLiquid()
                && isSafeLandingMaterial(block.getType());
    }

    private Block sensorUnder(Player player) {
        Block at = player.getLocation().getBlock();
        if (at.getType() == Material.DAYLIGHT_DETECTOR) {
            return at;
        }
        Block below = at.getRelative(BlockFace.DOWN);
        return below.getType() == Material.DAYLIGHT_DETECTOR ? below : null;
    }

    private static RaidElevatorGraph.BlockKey key(Location location) {
        return new RaidElevatorGraph.BlockKey(
                location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    private static RaidElevatorGraph.BlockKey key(Block block) {
        return new RaidElevatorGraph.BlockKey(block.getX(), block.getY(), block.getZ());
    }
}
