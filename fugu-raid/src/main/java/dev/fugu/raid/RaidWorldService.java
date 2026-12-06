package dev.fugu.raid;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.Difficulty;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Dedicated void world + P1 one-floor module layout. */
public final class RaidWorldService {
    private final JavaPlugin plugin;
    private final RaidConfig config;
    private final RaidElevatorService elevator;
    private final Map<UUID, Location> returnLocations = new ConcurrentHashMap<>();
    private volatile boolean built;
    private volatile RaidLayout layout;
    private volatile List<Location> lootLocations = List.of();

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

    /**
     * B-133: rebuild only when nobody is inside the raid world. Returns false
     * without touching the world otherwise (this includes admins).
     */
    public boolean rebuild(Long requestedSeed) {
        int players = raidPlayerCount();
        if (!RaidRegenerationGuard.canRegenerate(players)) {
            plugin.getLogger()
                    .info(
                            "Raid rebuild rejected: "
                                    + players
                                    + " player(s) inside "
                                    + config.worldName());
            return false;
        }
        long seed =
                requestedSeed == null
                        ? ThreadLocalRandom.current().nextLong()
                        : requestedSeed;
        World world = ensureWorld();
        clearArea(world);
        RaidLayout next =
                RaidLayoutGenerator.generate(
                        config.layoutWidth(), config.layoutDepth(), seed);
        List<Location> chests = new ArrayList<>();
        for (RaidCell cell : next.cells()) {
            buildModule(world, next, cell, seed, chests);
        }
        layout = next;
        lootLocations = List.copyOf(chests);
        built = true;
        elevator.clear();
        int center = config.moduleSize() / 2;
        world.setSpawnLocation(
                next.entrance().x() * config.moduleSize() + center,
                config.bottomFloorY() + 2,
                next.entrance().z() * config.moduleSize() + center);
        plugin.getLogger()
                .info(
                        "Raid P1 rebuilt seed="
                                + seed
                                + " modules="
                                + next.cells().size()
                                + " chests="
                                + lootLocations.size());
        return true;
    }

    public boolean join(Player player) {
        return join(player, null);
    }

    public boolean join(Player player, Long seed) {
        if (seed != null) {
            int players = raidPlayerCount();
            if (!RaidRegenerationGuard.canRegenerate(players)) {
                player.sendMessage(
                        "§cレイドに参加者がいるため再生成できません。players=" + players + " seed=" + seed);
                return false;
            }
            if (!rebuild(seed)) {
                player.sendMessage("§cレイドの生成に失敗しました。");
                return false;
            }
        } else if (!built) {
            int players = raidPlayerCount();
            if (!RaidRegenerationGuard.canRegenerate(players)) {
                player.sendMessage("§cレイドに参加者がいるため再生成できません。players=" + players);
                return false;
            }
            if (!rebuild(null)) {
                player.sendMessage("§cレイドの生成に失敗しました。");
                return false;
            }
        }
        World world = ensureWorld();
        returnLocations.putIfAbsent(player.getUniqueId(), player.getLocation().clone());
        player.teleport(entranceLocation(world));
        player.setFallDistance(0);
        player.sendMessage(
                "§aレイドP1へ移動しました。seed="
                        + (layout == null ? "?" : layout.seed())
                        + " modules="
                        + (layout == null ? 0 : layout.cells().size()));
        return true;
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
        return (int) Bukkit.getOnlinePlayers().stream().filter(this::isInRaid).count();
    }

    public Location entranceLocation(World world) {
        if (layout == null) {
            int center = config.moduleSize() / 2;
            return new Location(
                    world, center + 0.5, config.bottomFloorY() + 2.0, center + 0.5, 0, 0);
        }
        return cellCenter(world, layout.entrance());
    }

    public Location exitLocation(World world) {
        if (layout == null) {
            return entranceLocation(world);
        }
        return cellCenter(world, layout.exit());
    }

    public String status() {
        World world = Bukkit.getWorld(config.worldName());
        return "world="
                + config.worldName()
                + " loaded="
                + (world != null)
                + " built="
                + built
                + " seed="
                + (layout == null ? "?" : layout.seed())
                + " modules="
                + (layout == null ? 0 : layout.cells().size())
                + " chests="
                + lootLocations.size()
                + " players="
                + raidPlayerCount()
                + " entrance="
                + (layout == null ? "?" : layout.entrance().x() + "," + layout.entrance().z())
                + " exit="
                + (layout == null ? "?" : layout.exit().x() + "," + layout.exit().z());
    }

    public List<String> mapLines() {
        if (layout == null) {
            return List.of("map=empty");
        }
        List<String> lines = new ArrayList<>();
        lines.add("seed=" + layout.seed() + " modules=" + layout.cells().size());
        for (RaidCell cell : layout.cells()) {
            StringBuilder links = new StringBuilder();
            for (RaidDirection direction : layout.connections(cell)) {
                if (!links.isEmpty()) {
                    links.append(',');
                }
                links.append(direction.name().charAt(0));
            }
            lines.add(
                    "cell="
                            + cell.x()
                            + ","
                            + cell.z()
                            + " type="
                            + layout.type(cell).name()
                            + " links="
                            + links);
        }
        for (Location chest : lootLocations) {
            lines.add(
                    "chest="
                            + chest.getBlockX()
                            + ","
                            + chest.getBlockY()
                            + ","
                            + chest.getBlockZ());
        }
        return lines;
    }

    public void shutdown() {
        returnLocations.clear();
    }

    private Location cellCenter(World world, RaidCell cell) {
        int size = config.moduleSize();
        return new Location(
                world,
                cell.x() * size + size / 2 + 0.5,
                config.bottomFloorY() + 2.0,
                cell.z() * size + size / 2 + 0.5,
                0,
                0);
    }

    private void clearArea(World world) {
        int size = config.moduleSize();
        int width = config.layoutWidth() * size;
        int depth = config.layoutDepth() * size;
        int minX = -4;
        int maxX = width + 4;
        int minZ = -4;
        int maxZ = depth + 4;
        int minY = Math.max(world.getMinHeight(), config.bottomFloorY() - 4);
        int maxY =
                Math.min(
                        world.getMaxHeight() - 1,
                        config.bottomFloorY() + config.interiorHeight() + 5);
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    world.getBlockAt(x, y, z).setType(Material.AIR, false);
                }
            }
        }
    }

    private void buildModule(
            World world,
            RaidLayout layout,
            RaidCell cell,
            long seed,
            List<Location> chests) {
        int size = config.moduleSize();
        int floorY = config.bottomFloorY();
        int height = config.interiorHeight();
        int originX = cell.x() * size;
        int originZ = cell.z() * size;
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                set(world, originX + x, floorY, originZ + z, Material.DEEPSLATE_TILES);
                set(
                        world,
                        originX + x,
                        floorY + height + 1,
                        originZ + z,
                        Material.POLISHED_DEEPSLATE);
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
        for (RaidDirection direction : layout.connections(cell)) {
            carveDoor(world, originX, originZ, floorY, size, direction);
        }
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

        int centerX = originX + size / 2;
        int centerZ = originZ + size / 2;
        RaidModuleType type = layout.type(cell);
        if (type == RaidModuleType.EXIT) {
            set(world, centerX, floorY + 1, centerZ, Material.LODESTONE);
            set(world, centerX, floorY + 2, centerZ, Material.SEA_LANTERN);
        } else if (type == RaidModuleType.LOOT) {
            int firstX = originX + size / 4;
            int firstZ = originZ + size / 4;
            if (placeChest(world, firstX, floorY + 1, firstZ, seed, cell, 0)) {
                chests.add(new Location(world, firstX, floorY + 1, firstZ));
            }
            int secondX = originX + size * 3 / 4;
            int secondZ = originZ + size * 3 / 4;
            if (placeChest(world, secondX, floorY + 1, secondZ, seed, cell, 1)) {
                chests.add(new Location(world, secondX, floorY + 1, secondZ));
            }
        }
    }

    private void carveDoor(
            World world,
            int originX,
            int originZ,
            int floorY,
            int size,
            RaidDirection direction) {
        for (int offset = -1; offset <= 1; offset++) {
            for (int y = floorY + 1; y <= floorY + 3; y++) {
                int x = originX + size / 2 + offset;
                int z = originZ + size / 2 + offset;
                switch (direction) {
                    case NORTH -> set(world, x, y, originZ, Material.AIR);
                    case SOUTH -> set(world, x, y, originZ + size - 1, Material.AIR);
                    case WEST -> set(world, originX, y, z, Material.AIR);
                    case EAST -> set(world, originX + size - 1, y, z, Material.AIR);
                }
            }
        }
    }

    private boolean placeChest(
            World world,
            int x,
            int y,
            int z,
            long seed,
            RaidCell cell,
            int index) {
        Block block = world.getBlockAt(x, y, z);
        block.setType(Material.CHEST, false);
        BlockState state = block.getState();
        if (!(state instanceof Chest chest)) {
            return false;
        }
        long lootSeed = RaidLoot.seedFor(seed, cell.x(), cell.z(), index);
        chest.setLootTable(RaidLoot.DUNGEON_TABLE.getLootTable(), lootSeed);
        chest.update(true, false);
        return true;
    }

    private static void set(World world, int x, int y, int z, Material material) {
        world.getBlockAt(x, y, z).setType(material, false);
    }
}
