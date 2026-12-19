package dev.fugu.fishing;

import dev.fugu.api.actionbar.ActionBarOutbox;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Manages temporary water/lava fish-school hotspots ("Nabura") granting +10% Rare+ rate and -25% wait time.
 */
public final class NaburaService {
    private static final double ANGLER_NEIGHBORHOOD_SQ = 24.0 * 24.0;
    private static final double PARTICLE_VIEW_RADIUS_SQ = 32.0 * 32.0;

    public record NaburaSpot(
            UUID id,
            String worldName,
            double x,
            double y,
            double z,
            boolean lava,
            long expiresAtMs) {}

    private final JavaPlugin plugin;
    private final FishingConfig config;
    private final List<NaburaSpot> spots = new CopyOnWriteArrayList<>();
    private BukkitTask tickTask;
    private long tickCounter = 0L;

    public NaburaService(JavaPlugin plugin, FishingConfig config) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
    }

    public void start() {
        if (tickTask == null && plugin.isEnabled()) {
            tickTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 10L, 10L);
        }
    }

    public void stop() {
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        spots.clear();
    }

    public int activeCount() {
        pruneExpired(System.currentTimeMillis());
        return spots.size();
    }

    public List<NaburaSpot> activeSpots() {
        pruneExpired(System.currentTimeMillis());
        return List.copyOf(spots);
    }

    public double naburaRadiusBlocks() {
        return config.naburaRadiusBlocks();
    }

    void addSpotForTest(NaburaSpot spot) {
        if (spot != null) {
            spots.add(spot);
        }
    }

    public boolean isInNabura(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        String worldName = loc.getWorld().getName();
        double rSq = config.naburaRadiusBlocks() * config.naburaRadiusBlocks();
        for (NaburaSpot spot : spots) {
            if (spot.expiresAtMs() <= now || !spot.worldName().equals(worldName)) {
                continue;
            }
            double dx = loc.getX() - spot.x();
            double dz = loc.getZ() - spot.z();
            double dy = Math.abs(loc.getY() - spot.y());
            if (dx * dx + dz * dz <= rSq && dy <= 4.0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Spawns a Nabura ring near {@code center} for admin testing or natural events.
     * Prefers an actual water/lava surface within 2..8 blocks, falling back to {@code center}.
     */
    public NaburaSpot spawnNear(Location center) {
        Objects.requireNonNull(center, "center");
        World world = Objects.requireNonNull(center.getWorld(), "world");
        Location surface = findLiquidSurface(center, 1, 8);
        boolean isLava = world.getEnvironment() == World.Environment.NETHER;
        Location target = surface != null ? surface : center.clone();
        if (surface != null) {
            Material mat = surface.getBlock().getType();
            isLava = mat == Material.LAVA;
        }
        long now = System.currentTimeMillis();
        pruneExpired(now);
        enforceWorldCap(world.getName());
        NaburaSpot spot =
                new NaburaSpot(
                        UUID.randomUUID(),
                        world.getName(),
                        target.getX(),
                        target.getY() + 0.95,
                        target.getZ(),
                        isLava,
                        now + config.naburaDurationSec() * 1000L);
        spots.add(spot);
        emitRingParticles(world, spot);
        return spot;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        pruneExpired(now);
        tickCounter++;

        if (tickCounter % 10L == 0L) {
            maybeAutoSpawn(now);
        }

        for (NaburaSpot spot : spots) {
            if (spot.expiresAtMs() <= now) {
                continue;
            }
            World world = Bukkit.getWorld(spot.worldName());
            if (world == null || !anyPlayerNear(world, spot.x(), spot.y(), spot.z(), PARTICLE_VIEW_RADIUS_SQ)) {
                continue;
            }
            emitRingParticles(world, spot);
        }
    }

    private void maybeAutoSpawn(long now) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.isOnline()) {
                continue;
            }
            ItemStackMainCheck: {
                var main = player.getInventory().getItemInMainHand();
                var off = player.getInventory().getItemInOffHand();
                if (main.getType() != Material.FISHING_ROD && off.getType() != Material.FISHING_ROD) {
                    break ItemStackMainCheck;
                }
                Location pLoc = player.getLocation();
                if (pLoc.getWorld() == null || hasSpotNear(pLoc) || countInWorld(pLoc.getWorld().getName()) >= config.naburaMaxPerWorld()) {
                    break ItemStackMainCheck;
                }
                if (rng.nextDouble() > 0.08) {
                    break ItemStackMainCheck;
                }
                Location surface = findLiquidSurface(pLoc, 6, 14);
                if (surface == null) {
                    break ItemStackMainCheck;
                }
                boolean lava = surface.getBlock().getType() == Material.LAVA;
                NaburaSpot spot =
                        new NaburaSpot(
                                UUID.randomUUID(),
                                pLoc.getWorld().getName(),
                                surface.getX(),
                                surface.getY() + 0.95,
                                surface.getZ(),
                                lava,
                                now + config.naburaDurationSec() * 1000L);
                spots.add(spot);
                ActionBarOutbox.show("FuguFishing", player, Component.text("§b◆ 近くに魚群ナブラが発生しました！ (Rare以上+10% / 待ち時間-25%)"));
            }
        }
    }

    private void emitRingParticles(World world, NaburaSpot spot) {
        double radius = Math.min(2.6, Math.max(1.4, config.naburaRadiusBlocks() * 0.55));
        double baseAngle = (tickCounter * 0.35) % (Math.PI * 2.0);
        Particle primary = spot.lava() ? Particle.LAVA : Particle.BUBBLE_POP;
        Particle secondary = spot.lava() ? Particle.FLAME : Particle.SPLASH;
        for (int i = 0; i < 12; i++) {
            double angle = baseAngle + (i * Math.PI / 6.0);
            double px = spot.x() + Math.cos(angle) * radius;
            double pz = spot.z() + Math.sin(angle) * radius;
            Location pLoc = new Location(world, px, spot.y(), pz);
            world.spawnParticle(primary, pLoc, 1, 0.08, 0.05, 0.08, 0.01);
            if (i % 3 == 0) {
                world.spawnParticle(secondary, pLoc, 1, 0.08, 0.05, 0.08, 0.02);
            }
        }
    }

    private Location findLiquidSurface(Location center, int minDist, int maxDist) {
        World world = center.getWorld();
        if (world == null) {
            return null;
        }
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        for (int attempt = 0; attempt < 24; attempt++) {
            double angle = rng.nextDouble() * Math.PI * 2.0;
            double dist = minDist + rng.nextDouble() * Math.max(1, maxDist - minDist);
            int bx = (int) Math.floor(center.getX() + Math.cos(angle) * dist);
            int bz = (int) Math.floor(center.getZ() + Math.sin(angle) * dist);
            int baseY = center.getBlockY();
            for (int dy = 4; dy >= -8; dy--) {
                int y = baseY + dy;
                if (y <= world.getMinHeight() || y >= world.getMaxHeight() - 1) {
                    continue;
                }
                Block b = world.getBlockAt(bx, y, bz);
                Material t = b.getType();
                if ((t == Material.WATER || t == Material.LAVA) && b.getRelative(0, 1, 0).getType().isAir()) {
                    return new Location(world, bx + 0.5, y, bz + 0.5);
                }
            }
        }
        return null;
    }

    private boolean hasSpotNear(Location loc) {
        String worldName = loc.getWorld().getName();
        for (NaburaSpot spot : spots) {
            if (!spot.worldName().equals(worldName)) {
                continue;
            }
            double dx = loc.getX() - spot.x();
            double dz = loc.getZ() - spot.z();
            if (dx * dx + dz * dz <= ANGLER_NEIGHBORHOOD_SQ) {
                return true;
            }
        }
        return false;
    }

    private int countInWorld(String worldName) {
        int count = 0;
        for (NaburaSpot spot : spots) {
            if (spot.worldName().equals(worldName)) {
                count++;
            }
        }
        return count;
    }

    private void enforceWorldCap(String worldName) {
        int cap = config.naburaMaxPerWorld();
        List<NaburaSpot> inWorld = new ArrayList<>();
        for (NaburaSpot spot : spots) {
            if (spot.worldName().equals(worldName)) {
                inWorld.add(spot);
            }
        }
        while (inWorld.size() >= cap && !inWorld.isEmpty()) {
            NaburaSpot oldest = inWorld.remove(0);
            spots.remove(oldest);
        }
    }

    private void pruneExpired(long now) {
        Iterator<NaburaSpot> it = spots.iterator();
        List<NaburaSpot> expired = new ArrayList<>();
        while (it.hasNext()) {
            NaburaSpot s = it.next();
            if (s.expiresAtMs() <= now) {
                expired.add(s);
            }
        }
        if (!expired.isEmpty()) {
            spots.removeAll(expired);
        }
    }

    private static boolean anyPlayerNear(World world, double x, double y, double z, double distSq) {
        for (Player p : world.getPlayers()) {
            Location l = p.getLocation();
            double dx = l.getX() - x;
            double dy = l.getY() - y;
            double dz = l.getZ() - z;
            if (dx * dx + dy * dy + dz * dz <= distSq) {
                return true;
            }
        }
        return false;
    }
}
