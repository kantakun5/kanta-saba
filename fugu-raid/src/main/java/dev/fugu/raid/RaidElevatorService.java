package dev.fugu.raid;

import com.destroystokyo.paper.event.player.PlayerJumpEvent;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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

/** Daylight-sensor floor travel for the prototype raid map. */
public final class RaidElevatorService implements Listener {
    private final String worldName;
    private final long cooldownMillis;
    private final Map<BlockKey, BlockKey> links = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cooldownUntil = new ConcurrentHashMap<>();

    public RaidElevatorService(String worldName, long cooldownMillis) {
        this.worldName = worldName;
        this.cooldownMillis = Math.max(0L, cooldownMillis);
    }

    public void link(Location lower, Location upper) {
        BlockKey a = key(lower);
        BlockKey b = key(upper);
        links.put(a, b);
        links.put(b, a);
    }

    public void clear() {
        links.clear();
        cooldownUntil.clear();
    }

    public int sensorCount() {
        return links.size() / 2;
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
        long now = System.currentTimeMillis();
        Long until = cooldownUntil.get(player.getUniqueId());
        if (until != null && now < until) {
            return;
        }
        Block sensor = sensorUnder(player);
        if (sensor == null) {
            return;
        }
        BlockKey destination = links.get(key(sensor));
        if (destination == null) {
            player.sendActionBar(Component.text("この方向には行けない", NamedTextColor.GRAY));
            return;
        }
        Location to =
                new Location(
                        player.getWorld(),
                        destination.x() + 0.5,
                        destination.y() + 1.0,
                        destination.z() + 0.5,
                        player.getLocation().getYaw(),
                        player.getLocation().getPitch());
        if (!player.teleport(to)) {
            return;
        }
        player.setFallDistance(0);
        cooldownUntil.put(player.getUniqueId(), now + cooldownMillis);
        player.playSound(to, Sound.ENTITY_ENDERMAN_TELEPORT, 0.6f, 1.4f);
        to.getWorld()
                .spawnParticle(Particle.PORTAL, to, 24, 0.35, 0.6, 0.35, 0.05);
        player.sendActionBar(
                Component.text(up ? "上へ" : "下へ", NamedTextColor.AQUA));
    }

    private Block sensorUnder(Player player) {
        Block at = player.getLocation().getBlock();
        if (at.getType() == Material.DAYLIGHT_DETECTOR) {
            return at;
        }
        Block below = at.getRelative(BlockFace.DOWN);
        return below.getType() == Material.DAYLIGHT_DETECTOR ? below : null;
    }

    private static BlockKey key(Location location) {
        return new BlockKey(location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    private static BlockKey key(Block block) {
        return new BlockKey(block.getX(), block.getY(), block.getZ());
    }

    private record BlockKey(int x, int y, int z) {}
}
