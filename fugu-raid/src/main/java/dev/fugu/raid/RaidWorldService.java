package dev.fugu.raid;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Dedicated void world + one prototype module pair for B-130 P0. */
public final class RaidWorldService {
    private final JavaPlugin plugin;
    private final RaidConfig config;
    private final RaidElevatorService elevator;
    private final Map<UUID, Location> returnLocations = new ConcurrentHashMap<>();
    private volatile boolean built;

    public RaidWorldService(
            JavaPlugin plugin, RaidConfig config, RaidElevatorService elevator) {
        this.plugin = plugin;
        this.config = config;
        this.elevator = elevator;
    }

    public World ensureWorld() {
        World existing = Bukkit.getWorld(config.worldName());
        if (existing != null) {
            return existing;
        }
        WorldCreator creator = new WorldCreator(config.worldName());
        creator.generator(new VoidChunkGenerator());
        creator.generateStructures(false);
        creator.environment(World.Environment.NORMAL);
        creator.type(WorldType.NORMAL);
        World world = creator.createWorld();
        if (world == null) {
            throw new IllegalStateException("Could not create raid world " + config.worldName());
        }
        world.setGameRule(GameRule.DO_MOB_SPAWNING, false);
        world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        world.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        world.setGameRule(GameRule.KEEP_INVENTORY, true);
        world.setAutoSave(false);
        world.setDifficulty(Difficulty.PEACEFUL);
        world.setTime(6_000L);
        world.setStorm(false);
        world.setThundering(false);
        world.getWorldBorder().setSize(256.0);
        world.setSpawnLocation(config.moduleSize() / 2, config.bottomFloorY() + 2, config.moduleSize() / 2);
        plugin.getLogger().info("Raid world created: " + world.getName());
        return world;
    }

    public void rebuild() {
        World world = ensureWorld();
        clearArea(world);
        int size = config.moduleSize();
        int height = config.interiorHeight();
        buildRoom(world, 0, 0, config.bottomFloorY(), size, height);
        buildRoom(world, 0, 0, config.topFloorY(), size, height);
        elevator.clear();
        int center = size / 2;
        elevator.link(
                new Location(world, center, config.bottomFloorY() + 1, center),
                new Location(world, center, config.topFloorY() + 1, center));
        built = true;
        plugin.getLogger()
                .info(
                        "Raid prototype rebuilt modules=2 sensors="
                                + elevator.sensorCount()
                                + " size="
                                + size
                                + " bottom="
                                + config.bottomFloorY()
                                + " top="
                                + config.topFloorY());
    }

    public void join(Player player) {
        World world = ensureWorld();
        if (!built) {
            rebuild();
        }
        returnLocations.putIfAbsent(player.getUniqueId(), player.getLocation().clone());
        int center = config.moduleSize() / 2;
        Location start =
                new Location(
                        world,
                        center + 0.5,
                        config.bottomFloorY() + 2.0,
                        center + 0.5,
                        player.getLocation().getYaw(),
                        player.getLocation().getPitch());
        player.teleport(start);
        player.setFallDistance(0);
        player.sendMessage(
                "§aレイド・プロトタイプへ移動しました。センサー上でジャンプ＝上、しゃがみ＝下。");
    }

    public void leave(Player player) {
        if (!isInRaid(player)) {
            player.sendMessage("§eレイドの中にいません。");
            return;
        }
        Location back = returnLocations.remove(player.getUniqueId());
        if (back == null || back.getWorld() == null) {
            back = Bukkit.getWorlds().get(0).getSpawnLocation();
        }
        player.teleport(back);
        player.setFallDistance(0);
        player.sendMessage("§aレイドから戻りました。");
    }

    public boolean isInRaid(Player player) {
        return player != null
                && player.getWorld() != null
                && config.worldName().equals(player.getWorld().getName());
    }

    public int raidPlayerCount() {
        return (int)
                Bukkit.getOnlinePlayers().stream()
                        .filter(this::isInRaid)
                        .count();
    }

    public String status() {
        World world = Bukkit.getWorld(config.worldName());
        return "world="
                + config.worldName()
                + " loaded="
                + (world != null)
                + " built="
                + built
                + " sensors="
                + elevator.sensorCount()
                + " players="
                + raidPlayerCount();
    }

    public void shutdown() {
        returnLocations.clear();
    }

    private void clearArea(World world) {
        int size = config.moduleSize();
        int minX = -4;
        int maxX = size + 4;
        int minZ = -4;
        int maxZ = size + 4;
        int minY = Math.max(world.getMinHeight(), config.bottomFloorY() - 4);
        int maxY =
                Math.min(
                        world.getMaxHeight() - 1,
                        config.topFloorY() + config.interiorHeight() + 5);
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    world.getBlockAt(x, y, z).setType(Material.AIR, false);
                }
            }
        }
    }

    private void buildRoom(
            World world, int originX, int originZ, int floorY, int size, int height) {
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                set(world, originX + x, floorY, originZ + z, Material.DEEPSLATE_TILES);
            }
        }
        for (int y = floorY + 1; y <= floorY + height; y++) {
            for (int x = 0; x < size; x++) {
                set(world, originX + x, y, originZ, Material.STONE_BRICKS);
                set(world, originX + x, y, originZ + size - 1, Material.STONE_BRICKS);
            }
            for (int z = 0; z < size; z++) {
                set(world, originX, y, originZ + z, Material.STONE_BRICKS);
                set(world, originX + size - 1, y, originZ + z, Material.STONE_BRICKS);
            }
        }
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                set(
                        world,
                        originX + x,
                        floorY + height + 1,
                        originZ + z,
                        Material.POLISHED_DEEPSLATE);
            }
        }
        int doorStart = size / 2 - 1;
        for (int x = doorStart; x <= doorStart + 2; x++) {
            for (int y = floorY + 1; y <= floorY + 3; y++) {
                set(world, originX + x, y, originZ, Material.AIR);
            }
        }
        set(
                world,
                originX + size / 2,
                floorY + 1,
                originZ + size / 2,
                Material.DAYLIGHT_DETECTOR);
        for (int x : new int[] {2, size - 3}) {
            for (int z : new int[] {2, size - 3}) {
                set(
                        world,
                        originX + x,
                        floorY + height,
                        originZ + z,
                        Material.SEA_LANTERN);
            }
        }
    }

    private static void set(World world, int x, int y, int z, Material material) {
        Block block = world.getBlockAt(x, y, z);
        block.setType(material, false);
    }
}
