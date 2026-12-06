package dev.fugu.mob;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Spawns packs of crazy mobs near player clusters (min players within radius).
 *
 * <p>Default pace: 2+ players, check every 60s, ~10 min cooldown, 4–7 mobs.
 */
final class CrazyPackSpawner {
    /** Raid world never receives ambient crazy packs. */
    static final String RAID_WORLD = "fugu_raid";
    static final String RPG_PLUGIN = "FuguRpg";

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
    private final Map<String, Long> clusterCooldownUntilMs = new ConcurrentHashMap<>();
    private BukkitTask task;

    CrazyPackSpawner(JavaPlugin plugin, MobBridgeConfig config, CrazyMobSpawnListener crazy) {
        this.plugin = plugin;
        this.config = config;
        this.crazy = crazy;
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

    static int pruneExpired(Map<String, Long> cooldowns, long nowMs) {
        int before = cooldowns.size();
        cooldowns.entrySet().removeIf(e -> e.getValue() == null || e.getValue() <= nowMs);
        return before - cooldowns.size();
    }

    /**
     * B-133: never spawn packs in the raid world or while a co-op hunt is running.
     *
     * <p>Pure helper so the exclusion rules can be unit tested without Bukkit.
     */
    static boolean isExcludedLocation(String worldName, boolean inHuntArena, boolean inHunt) {
        if (worldName != null && RAID_WORLD.equalsIgnoreCase(worldName.trim())) {
            return true;
        }
        return inHuntArena || inHunt;
    }

    private void tick() {
        long now = System.currentTimeMillis();
        pruneExpired(clusterCooldownUntilMs, now);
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
            if (isExcludedPlayer(player)) {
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
        if (world == null) {
            return 0;
        }
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        int size = rng.nextInt(pack.packSizeMin(), pack.packSizeMax() + 1);
        int spawned = 0;
        for (int i = 0; i < size; i++) {
            Location spot = findSpawnSpot(center, pack, rng);
            if (spot == null) {
                continue;
            }
            EntityType type = pickType(world, rng);
            LivingEntity mob =
                    (LivingEntity) world.spawnEntity(spot, type, CreatureSpawnEvent.SpawnReason.CUSTOM);
            crazy.applyCrazy(mob);
            spawned++;
        }
        return spawned;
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
            if (isExcludedLocation(world.getName(), inActiveHuntArena(spot), false)) {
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

    private static boolean isExcludedPlayer(Player player) {
        String worldName = null;
        try {
            World world = player.getWorld();
            worldName = world == null ? null : world.getName();
        } catch (RuntimeException ignored) {
            // unloaded world: rely on the hunt checks below
        }
        boolean inArena = inActiveHuntArena(player.getLocation());
        boolean inHunt = isActiveHuntParticipant(player);
        return isExcludedLocation(worldName, inArena, inHunt);
    }

    /** Soft link to FuguRpg; missing plugin or reflection failure is simply "not hunting". */
    private static boolean isActiveHuntParticipant(Player player) {
        Plugin rpg = rpgPlugin();
        if (rpg == null) {
            return false;
        }
        UUID playerId;
        try {
            playerId = player.getUniqueId();
        } catch (RuntimeException ex) {
            return false;
        }
        return playerId != null && invokeBoolean(rpg, "isActiveHuntParticipant", UUID.class, playerId);
    }

    /** Soft link to FuguRpg; missing plugin or reflection failure is simply "not in the arena". */
    private static boolean inActiveHuntArena(Location location) {
        Plugin rpg = rpgPlugin();
        if (rpg == null || location == null) {
            return false;
        }
        return invokeBoolean(rpg, "isInActiveHuntArena", Location.class, location);
    }

    private static Plugin rpgPlugin() {
        try {
            var manager = Bukkit.getPluginManager();
            if (manager == null) {
                return null;
            }
            Plugin rpg = manager.getPlugin(RPG_PLUGIN);
            return rpg != null && rpg.isEnabled() ? rpg : null;
        } catch (Throwable ex) {
            return null;
        }
    }

    private static boolean invokeBoolean(Plugin plugin, String method, Class<?> param, Object arg) {
        try {
            java.lang.reflect.Method reflected = plugin.getClass().getMethod(method, param);
            Object result = reflected.invoke(plugin, arg);
            return result instanceof Boolean value && value;
        } catch (Throwable ex) {
            return false;
        }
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
