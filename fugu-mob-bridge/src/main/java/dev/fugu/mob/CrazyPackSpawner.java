package dev.fugu.mob;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Spawns packs of crazy mobs near player clusters (min players within radius) and registers them
 * with {@link CrazyPackTracker} for pack-wipeout mini Koma Battles.
 *
 * <p>Default pace: 2+ players, check every 60s, ~10 min cooldown, 4–7 mobs.
 */
final class CrazyPackSpawner {
    private static final EntityType[] PACK_TYPES =
            new EntityType[] {
                EntityType.ZOMBIE,
                EntityType.SKELETON,
                EntityType.HUSK,
                EntityType.STRAY,
                EntityType.DROWNED,
                EntityType.ZOMBIFIED_PIGLIN
            };

    private final JavaPlugin plugin;
    private final MobBridgeConfig config;
    private final CrazyMobSpawnListener crazy;
    private final CrazyPackTracker packTracker;
    private final Map<String, Long> clusterCooldownUntilMs = new ConcurrentHashMap<>();
    private BukkitTask task;

    CrazyPackSpawner(
            JavaPlugin plugin,
            MobBridgeConfig config,
            CrazyMobSpawnListener crazy,
            CrazyPackTracker packTracker) {
        this.plugin = plugin;
        this.config = config;
        this.crazy = crazy;
        this.packTracker = packTracker;
    }

    void start() {
        MobBridgeConfig.PackSpawnConfig pack = config.packSpawn();
        if (!config.enabled() || !pack.enabled()) {
            return;
        }
        long period = 20L * pack.checkIntervalSeconds();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, period, period);
        plugin.getLogger()
                .info(
                        "crazy pack spawn enabled minPlayers="
                                + pack.minPlayers()
                                + " cooldown="
                                + pack.cooldownSeconds()
                                + "s size="
                                + pack.packSizeMin()
                                + "-"
                                + pack.packSizeMax());
    }

    void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        clusterCooldownUntilMs.clear();
    }

    /** Spawns a tracked crazy pack near {@code target} for testing (/loot spawnpack). */
    String spawnPackNear(Player target, int size) {
        if (target == null || !target.isOnline() || isExcludedWorld(target.getWorld())) {
            return null;
        }
        World world = target.getWorld();
        Location base = target.getLocation();
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        int count = Math.max(1, Math.min(7, size));
        List<LivingEntity> spawnedMobs = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            double angle = (Math.PI * 2.0 * i) / count;
            double dist = 4.0 + rng.nextDouble() * 4.0;
            double x = base.getX() + Math.cos(angle) * dist;
            double z = base.getZ() + Math.sin(angle) * dist;
            int iy = world.getHighestBlockYAt((int) Math.floor(x), (int) Math.floor(z)) + 1;
            Location spot = new Location(world, x, Math.max(base.getY(), iy), z);
            if (spot.getY() - base.getY() > 16) {
                spot.setY(base.getY());
            }
            if (!isAllowedSpawnLocation(spot)) {
                continue;
            }
            EntityType type = pickType(world, rng);
            var entity = world.spawnEntity(spot, type, CreatureSpawnEvent.SpawnReason.CUSTOM);
            if (entity instanceof LivingEntity living) {
                crazy.applyCrazy(living);
                spawnedMobs.add(living);
            } else {
                entity.remove();
            }
        }
        if (spawnedMobs.isEmpty()) {
            return null;
        }
        String packId = "pack-" + UUID.randomUUID().toString().substring(0, 8);
        packTracker.registerPack(packId, spawnedMobs);
        return packId;
    }

    private void tick() {
        if (!config.enabled() || !config.packSpawn().enabled()) {
            return;
        }
        MobBridgeConfig.PackSpawnConfig pack = config.packSpawn();
        List<Player> candidates = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.isOnline() || player.isDead()) {
                continue;
            }
            GameMode mode = player.getGameMode();
            if (mode == GameMode.CREATIVE || mode == GameMode.SPECTATOR) {
                continue;
            }
            if (isExcludedWorld(player.getWorld())) {
                continue;
            }
            candidates.add(player);
        }
        if (candidates.size() < pack.minPlayers()) {
            return;
        }

        List<Cluster> clusters = findClusters(candidates, pack);
        if (clusters.isEmpty()) {
            return;
        }

        long now = System.currentTimeMillis();
        clusters.sort((a, b) -> Integer.compare(b.players().size(), a.players().size()));
        for (Cluster cluster : clusters) {
            String key = clusterKey(cluster);
            Long until = clusterCooldownUntilMs.get(key);
            if (until != null && until > now) {
                continue;
            }
            int spawned = spawnPack(cluster, pack);
            if (spawned <= 0) {
                continue;
            }
            clusterCooldownUntilMs.put(key, now + pack.cooldownSeconds() * 1000L);
            if (pack.announce()) {
                Component msg =
                        Component.text("イカれの群れが近づいてくる…（", NamedTextColor.RED)
                                .append(
                                        Component.text(
                                                spawned + "体", NamedTextColor.GOLD, TextDecoration.BOLD))
                                .append(Component.text("）", NamedTextColor.RED));
                for (Player p : cluster.players()) {
                    p.sendActionBar(msg);
                    p.sendMessage(msg);
                }
            }
            plugin.getLogger()
                    .info(
                            "crazy pack spawned n="
                                    + spawned
                                    + " near="
                                    + cluster.players().get(0).getName()
                                    + " clusterSize="
                                    + cluster.players().size());
            return;
        }
    }

    private int spawnPack(Cluster cluster, MobBridgeConfig.PackSpawnConfig pack) {
        Location center = cluster.center();
        World world = center.getWorld();
        if (world == null || isExcludedWorld(world)) {
            return 0;
        }
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        int size = rng.nextInt(pack.packSizeMin(), pack.packSizeMax() + 1);
        List<LivingEntity> spawnedMobs = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            Location spot = findSpawnSpot(center, pack, rng);
            if (spot == null) {
                continue;
            }
            EntityType type = pickType(world, rng);
            var entity = world.spawnEntity(spot, type, CreatureSpawnEvent.SpawnReason.CUSTOM);
            if (entity instanceof LivingEntity living) {
                crazy.applyCrazy(living);
                spawnedMobs.add(living);
            } else {
                entity.remove();
            }
        }
        if (!spawnedMobs.isEmpty()) {
            String packId = "pack-" + UUID.randomUUID().toString().substring(0, 8);
            packTracker.registerPack(packId, spawnedMobs);
        }
        return spawnedMobs.size();
    }

    private static EntityType pickType(World world, ThreadLocalRandom rng) {
        EntityType type = PACK_TYPES[rng.nextInt(PACK_TYPES.length)];
        if (type == EntityType.ZOMBIFIED_PIGLIN
                && world.getEnvironment() != World.Environment.NETHER) {
            return EntityType.ZOMBIE;
        }
        if ((type == EntityType.HUSK || type == EntityType.STRAY || type == EntityType.DROWNED)
                && world.getEnvironment() != World.Environment.NORMAL) {
            return EntityType.ZOMBIE;
        }
        return type;
    }

    /**
     * Fail-closed world exclusion (B-257 / B222-D118): raid, Hunt colosseum, lounge and casino
     * worlds never receive crazy packs. A null/blank name is excluded (cannot judge = deny).
     */
    static boolean isExcludedWorldName(String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return true;
        }
        String normalized = worldName.toLowerCase(Locale.ROOT);
        return normalized.startsWith("fugu_raid")
                || normalized.equals("fugu_hunt_arena")
                || normalized.contains("hunt_arena")
                || normalized.contains("colosseum")
                || normalized.contains("lounge")
                || normalized.contains("casino");
    }

    static boolean isExcludedWorld(World world) {
        return world == null || isExcludedWorldName(world.getName());
    }

    /**
     * Pure spawn-spot predicate (B-257): the floor must be solid and non-liquid, feet and head
     * must be air (never water/lava surfaces), block light must be {@code <= 0} so lit,
     * spawn-suppressed bases are respected, and the Nether bedrock ceiling (feet at
     * {@code y >= 128}) is rejected. A null environment denies the spot (fail-closed).
     * Classification is passed in as booleans so the predicate stays unit-testable without a
     * live registry ({@code Material.isSolid()} needs one on Paper 26.2).
     */
    static boolean isAllowedSpawnSpot(
            String worldName,
            World.Environment environment,
            int spotY,
            boolean floorSolidNonLiquid,
            boolean feetAir,
            boolean headAir,
            int blockLight) {
        if (environment == null) {
            return false;
        }
        if (isExcludedWorldName(worldName)) {
            return false;
        }
        if (environment == World.Environment.NETHER && spotY >= 128) {
            return false;
        }
        if (!floorSolidNonLiquid) {
            return false;
        }
        if (!feetAir || !headAir) {
            return false;
        }
        return blockLight <= 0;
    }

    private static boolean isAir(Material type) {
        return type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR;
    }

    private static boolean isAllowedSpawnLocation(Location spot) {
        if (spot == null || spot.getWorld() == null) {
            return false;
        }
        World world = spot.getWorld();
        Material floor = spot.clone().add(0, -1, 0).getBlock().getType();
        boolean floorSolidNonLiquid =
                floor.isSolid() && floor != Material.WATER && floor != Material.LAVA;
        boolean feetAir = isAir(spot.getBlock().getType());
        boolean headAir = isAir(spot.clone().add(0, 1, 0).getBlock().getType());
        int blockLight = spot.getBlock().getLightFromBlocks();
        return isAllowedSpawnSpot(
                world.getName(),
                world.getEnvironment(),
                spot.getBlockY(),
                floorSolidNonLiquid,
                feetAir,
                headAir,
                blockLight);
    }

    private static Location findSpawnSpot(
            Location center, MobBridgeConfig.PackSpawnConfig pack, ThreadLocalRandom rng) {
        World world = center.getWorld();
        if (world == null) {
            return null;
        }
        for (int attempt = 0; attempt < 16; attempt++) {
            double angle = rng.nextDouble() * Math.PI * 2;
            double dist =
                    pack.spawnRadiusMin()
                            + rng.nextDouble() * (pack.spawnRadiusMax() - pack.spawnRadiusMin());
            double x = center.getX() + Math.cos(angle) * dist;
            double z = center.getZ() + Math.sin(angle) * dist;
            int ix = (int) Math.floor(x);
            int iz = (int) Math.floor(z);
            int iy = world.getHighestBlockYAt(ix, iz) + 1;
            if (iy < world.getMinHeight() + 2 || iy > world.getMaxHeight() - 2) {
                continue;
            }
            Location spot = new Location(world, x + 0.5, iy, z + 0.5);
            if (!isAllowedSpawnLocation(spot)) {
                continue;
            }
            boolean tooClose = false;
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getWorld() != world) {
                    continue;
                }
                if (p.getLocation().distanceSquared(spot) < 10 * 10) {
                    tooClose = true;
                    break;
                }
            }
            if (!tooClose) {
                return spot;
            }
        }
        return null;
    }

    private static List<Cluster> findClusters(
            List<Player> players, MobBridgeConfig.PackSpawnConfig pack) {
        List<Cluster> clusters = new ArrayList<>();
        Set<UUID> claimed = new HashSet<>();
        double r2 = pack.clusterRadius() * pack.clusterRadius();
        for (Player seed : players) {
            if (claimed.contains(seed.getUniqueId())) {
                continue;
            }
            List<Player> group = new ArrayList<>();
            for (Player other : players) {
                if (other.getWorld() != seed.getWorld()) {
                    continue;
                }
                if (other.getLocation().distanceSquared(seed.getLocation()) <= r2) {
                    group.add(other);
                }
            }
            if (group.size() < pack.minPlayers()) {
                continue;
            }
            for (Player p : group) {
                claimed.add(p.getUniqueId());
            }
            clusters.add(new Cluster(List.copyOf(group)));
        }
        return clusters;
    }

    private static String clusterKey(Cluster cluster) {
        Location c = cluster.center();
        return c.getWorld().getUID() + ":" + (c.getBlockX() >> 4) + ":" + (c.getBlockZ() >> 4);
    }

    private record Cluster(List<Player> players) {
        Location center() {
            double x = 0;
            double y = 0;
            double z = 0;
            World world = players.get(0).getWorld();
            for (Player p : players) {
                Location loc = p.getLocation();
                x += loc.getX();
                y += loc.getY();
                z += loc.getZ();
            }
            int n = players.size();
            return new Location(world, x / n, y / n, z / n);
        }
    }
}
