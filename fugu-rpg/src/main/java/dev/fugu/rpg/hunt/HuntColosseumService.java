package dev.fugu.rpg.hunt;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.entity.Player;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Dedicated circular Colosseum world ({@code fugu_hunt_arena}) plus safe player return tracking.
 * Pure geometry methods are static so unit tests can verify radii, seating tiers, and pillars.
 */
public final class HuntColosseumService {
    public static final String DEFAULT_WORLD_NAME = "fugu_hunt_arena";
    public static final int CENTER_X = 0;
    public static final int FLOOR_Y = 64;
    public static final int CENTER_Z = 0;
    public static final int FLOOR_RADIUS = 24;
    public static final int WALL_INNER_RADIUS = 25;
    public static final int WALL_OUTER_RADIUS = 28;
    public static final int CONTAINMENT_HEIGHT = 24;
    public static final int PILLAR_OFFSET = 17;
    public static final int EMBLEM_RADIUS = 4;
    public static final int PRELOAD_CHUNK_MIN = -2;
    public static final int PRELOAD_CHUNK_MAX = 2;

    public record BlockPos(int x, int y, int z) {}

    public enum BlockRole {
        FLOOR_EMBLEM,
        FLOOR_STONE,
        FLOOR_RIM,
        PILLAR_COLUMN,
        PILLAR_LIGHT,
        SEATING_TIER,
        OUTER_WALL,
        BARRIER_CONTAINMENT,
        AIR
    }

    private final JavaPlugin plugin;
    private final Map<UUID, Location> returnLocations = new ConcurrentHashMap<>();
    private volatile boolean built;

    public HuntColosseumService(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public String worldName() {
        if (plugin == null) {
            return DEFAULT_WORLD_NAME;
        }
        String raw = plugin.getConfig().getString("hunt.colosseum-world", DEFAULT_WORLD_NAME);
        return (raw == null || raw.isBlank()) ? DEFAULT_WORLD_NAME : raw.trim();
    }

    public boolean isColosseumWorld(World world) {
        return world != null && isColosseumWorldName(world.getName(), worldName());
    }

    public boolean isProtectedLocation(Location loc) {
        return loc != null && isColosseumWorld(loc.getWorld());
    }

    public static boolean isColosseumWorldName(String candidate, String expected) {
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        String target = (expected == null || expected.isBlank()) ? DEFAULT_WORLD_NAME : expected;
        return candidate.equalsIgnoreCase(target);
    }

    public static boolean isCornerPillar(int dx, int dz) {
        return Math.abs(dx) == PILLAR_OFFSET && Math.abs(dz) == PILLAR_OFFSET;
    }

    public static boolean isInsideBattleFloor(int dx, int dz) {
        return Math.hypot(dx, dz) <= FLOOR_RADIUS;
    }

    public static int seatingHeightForRadius(double dist) {
        if (dist <= FLOOR_RADIUS + 0.5d) {
            return -1;
        }
        if (dist <= 25.5d) {
            return 1;
        }
        if (dist <= 26.5d) {
            return 3;
        }
        if (dist <= 27.5d) {
            return 5;
        }
        if (dist <= WALL_OUTER_RADIUS + 0.5d) {
            return 8;
        }
        return -1;
    }

    /** Classifies block role at relative offset {@code (dx, dy, dz)} where {@code dy = y - FLOOR_Y}. */
    public static BlockRole classify(int dx, int dy, int dz) {
        double dist = Math.hypot(dx, dz);
        if (dy == -2) {
            return dist <= WALL_OUTER_RADIUS + 0.5d ? BlockRole.FLOOR_RIM : BlockRole.AIR;
        }
        if (dy == -1) {
            if (dist <= EMBLEM_RADIUS + 0.5d) {
                return BlockRole.FLOOR_EMBLEM;
            }
            if (dist <= FLOOR_RADIUS - 2.5d) {
                return BlockRole.FLOOR_STONE;
            }
            if (dist <= FLOOR_RADIUS + 0.5d) {
                return BlockRole.FLOOR_RIM;
            }
            if (dist <= WALL_OUTER_RADIUS + 0.5d) {
                return BlockRole.SEATING_TIER;
            }
            return BlockRole.AIR;
        }
        if (dy < 0) {
            return BlockRole.AIR;
        }
        if (isCornerPillar(dx, dz) && dy <= 7) {
            return dy <= 5 ? BlockRole.PILLAR_COLUMN : BlockRole.PILLAR_LIGHT;
        }
        int seatTop = seatingHeightForRadius(dist);
        if (seatTop >= 0 && dy <= seatTop) {
            return dist > WALL_OUTER_RADIUS - 0.5d ? BlockRole.OUTER_WALL : BlockRole.SEATING_TIER;
        }
        if (dy == CONTAINMENT_HEIGHT && dist <= WALL_INNER_RADIUS + 0.5d) {
            return BlockRole.BARRIER_CONTAINMENT;
        }
        if (dy < CONTAINMENT_HEIGHT && dist > FLOOR_RADIUS + 0.5d && dist <= WALL_INNER_RADIUS + 0.5d) {
            return BlockRole.BARRIER_CONTAINMENT;
        }
        return BlockRole.AIR;
    }

    public Optional<Location> ensureArenaLocation() {
        World world = ensureWorld();
        if (world == null) {
            return Optional.empty();
        }
        ensureBuilt(world);
        return Optional.of(new Location(world, CENTER_X + 0.5d, FLOOR_Y, CENTER_Z + 0.5d, 0f, 0f));
    }

    public Optional<Location> playerEntryLocation() {
        World world = ensureWorld();
        if (world == null) {
            return Optional.empty();
        }
        ensureBuilt(world);
        return Optional.of(new Location(world, CENTER_X + 0.5d, FLOOR_Y, CENTER_Z + 14.5d, 180f, 0f));
    }

    public World ensureWorld() {
        if (Bukkit.getServer() == null) {
            return null;
        }
        String name = worldName();
        World existing = Bukkit.getWorld(name);
        if (existing != null) {
            configureWorld(existing);
            return existing;
        }
        WorldCreator creator = new WorldCreator(name);
        creator.environment(World.Environment.NORMAL);
        creator.type(WorldType.FLAT);
        creator.generateStructures(false);
        creator.generator(new VoidChunkGenerator());
        World created = creator.createWorld();
        if (created != null) {
            configureWorld(created);
            created.setSpawnLocation(CENTER_X, FLOOR_Y, CENTER_Z + 14);
        }
        return created;
    }

    private static void configureWorld(World world) {
        world.setGameRule(GameRule.DO_MOB_SPAWNING, false);
        world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false);
        world.setGameRule(GameRule.DO_WEATHER_CYCLE, false);
        world.setGameRule(GameRule.DO_FIRE_TICK, false);
        world.setGameRule(GameRule.MOB_GRIEFING, false);
        world.setTime(6000L);
        world.setStorm(false);
        world.setThundering(false);
    }

    public static final double VOID_RESCUE_Y = FLOOR_Y - 10.0d;

    public static boolean shouldRescueFromVoid(double y) {
        return y < VOID_RESCUE_Y;
    }

    public boolean rescueToCenter(Player player) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        World world = ensureWorld();
        if (world == null) {
            return false;
        }
        Location safe =
                new Location(
                        world,
                        CENTER_X + 0.5d,
                        FLOOR_Y + 1.0d,
                        CENTER_Z + 0.5d,
                        player.getLocation().getYaw(),
                        0f);
        player.setFallDistance(0f);
        player.setVelocity(new org.bukkit.util.Vector(0, 0, 0));
        return player.teleport(safe);
    }

    public Location clampInsideRim(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return loc;
        }
        Location center = new Location(loc.getWorld(), CENTER_X + 0.5d, FLOOR_Y, CENTER_Z + 0.5d);
        return HuntArena.clamp(center, loc, FLOOR_RADIUS, CONTAINMENT_HEIGHT);
    }

    public boolean isInsideRim(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return false;
        }
        Location center = new Location(loc.getWorld(), CENTER_X + 0.5d, FLOOR_Y, CENTER_Z + 0.5d);
        return HuntArena.inside(center, loc, FLOOR_RADIUS, CONTAINMENT_HEIGHT);
    }

    public static BlockPos centerEmblemSentinel() {
        return new BlockPos(CENTER_X, FLOOR_Y - 1, CENTER_Z);
    }

    public static BlockPos containmentRoofSentinel() {
        return new BlockPos(CENTER_X, FLOOR_Y + CONTAINMENT_HEIGHT, CENTER_Z);
    }

    public static List<BlockPos> cornerPillarSentinels() {
        return List.of(
                new BlockPos(CENTER_X - PILLAR_OFFSET, FLOOR_Y + 4, CENTER_Z - PILLAR_OFFSET),
                new BlockPos(CENTER_X - PILLAR_OFFSET, FLOOR_Y + 4, CENTER_Z + PILLAR_OFFSET),
                new BlockPos(CENTER_X + PILLAR_OFFSET, FLOOR_Y + 4, CENTER_Z - PILLAR_OFFSET),
                new BlockPos(CENTER_X + PILLAR_OFFSET, FLOOR_Y + 4, CENTER_Z + PILLAR_OFFSET));
    }

    public static List<BlockPos> outerWallSentinels() {
        return List.of(
                new BlockPos(CENTER_X + WALL_OUTER_RADIUS, FLOOR_Y + 4, CENTER_Z),
                new BlockPos(CENTER_X - WALL_OUTER_RADIUS, FLOOR_Y + 4, CENTER_Z),
                new BlockPos(CENTER_X, FLOOR_Y + 4, CENTER_Z + WALL_OUTER_RADIUS),
                new BlockPos(CENTER_X, FLOOR_Y + 4, CENTER_Z - WALL_OUTER_RADIUS));
    }

    public static boolean coversColosseumChunks(
            int minChunkX, int maxChunkX, int minChunkZ, int maxChunkZ) {
        int neededMinX = Math.floorDiv(CENTER_X - WALL_OUTER_RADIUS, 16);
        int neededMaxX = Math.floorDiv(CENTER_X + WALL_OUTER_RADIUS, 16);
        int neededMinZ = Math.floorDiv(CENTER_Z - WALL_OUTER_RADIUS, 16);
        int neededMaxZ = Math.floorDiv(CENTER_Z + WALL_OUTER_RADIUS, 16);
        return minChunkX <= neededMinX
                && maxChunkX >= neededMaxX
                && minChunkZ <= neededMinZ
                && maxChunkZ >= neededMaxZ;
    }

    private static void preloadColosseumChunks(World world) {
        for (int cx = PRELOAD_CHUNK_MIN; cx <= PRELOAD_CHUNK_MAX; cx++) {
            for (int cz = PRELOAD_CHUNK_MIN; cz <= PRELOAD_CHUNK_MAX; cz++) {
                world.getChunkAt(cx, cz);
            }
        }
    }

    public void ensureBuilt(World world) {
        if (world == null) {
            return;
        }
        preloadColosseumChunks(world);
        if (isStructureIntact(world)) {
            built = true;
            return;
        }
        int maxR = WALL_OUTER_RADIUS;
        for (int dx = -maxR; dx <= maxR; dx++) {
            for (int dz = -maxR; dz <= maxR; dz++) {
                double dist = Math.hypot(dx, dz);
                if (dist > maxR + 0.5d) {
                    continue;
                }
                for (int dy = -2; dy <= CONTAINMENT_HEIGHT; dy++) {
                    BlockRole role = classify(dx, dy, dz);
                    if (role == BlockRole.AIR) {
                        continue;
                    }
                    Material mat = materialFor(role, dx, dy, dz);
                    world.getBlockAt(CENTER_X + dx, FLOOR_Y + dy, CENTER_Z + dz).setType(mat, false);
                }
            }
        }
        placeCornerAccents(world);
        placeLights(world);
        built = true;
    }

    private static Material materialFor(BlockRole role, int dx, int dy, int dz) {
        return switch (role) {
            case FLOOR_EMBLEM -> {
                if (dx == 0 && dz == 0) {
                    yield Material.GILDED_BLACKSTONE;
                }
                if (Math.abs(dx) == 2 && Math.abs(dz) == 2) {
                    yield Material.SEA_LANTERN;
                }
                yield (dx == 0 || dz == 0) ? Material.CHISELED_DEEPSLATE : Material.POLISHED_DEEPSLATE;
            }
            case FLOOR_STONE -> {
                int h = Math.abs(dx * 31 + dz * 17) % 7;
                if (h == 0) {
                    yield Material.CRACKED_STONE_BRICKS;
                }
                if ((dx + dz) % 6 == 0) {
                    yield Material.POLISHED_ANDESITE;
                }
                yield Material.STONE_BRICKS;
            }
            case FLOOR_RIM -> dy == -2 ? Material.BEDROCK : Material.DEEPSLATE_BRICKS;
            case PILLAR_COLUMN -> dy == 0 ? Material.CHISELED_DEEPSLATE : Material.DEEPSLATE_BRICKS;
            case PILLAR_LIGHT -> dy == 6 ? Material.NETHERRACK : Material.FIRE;
            case SEATING_TIER -> (dy % 2 == 0) ? Material.STONE_BRICKS : Material.POLISHED_DEEPSLATE;
            case OUTER_WALL -> (dy >= 7 && ((dx + dz) & 1) == 0) ? Material.CHISELED_STONE_BRICKS : Material.DEEPSLATE_TILES;
            case BARRIER_CONTAINMENT -> Material.BARRIER;
            case AIR -> Material.AIR;
        };
    }

    private static boolean isStructureIntact(World world) {
        BlockPos emblem = centerEmblemSentinel();
        if (world.getBlockAt(emblem.x(), emblem.y(), emblem.z()).getType() != Material.GILDED_BLACKSTONE) {
            return false;
        }
        BlockPos roof = containmentRoofSentinel();
        if (world.getBlockAt(roof.x(), roof.y(), roof.z()).getType() != Material.BARRIER) {
            return false;
        }
        for (BlockPos pillar : cornerPillarSentinels()) {
            if (world.getBlockAt(pillar.x(), pillar.y(), pillar.z()).getType() != Material.SHROOMLIGHT) {
                return false;
            }
        }
        for (BlockPos wall : outerWallSentinels()) {
            Material type = world.getBlockAt(wall.x(), wall.y(), wall.z()).getType();
            if (type.isAir() || type != Material.DEEPSLATE_TILES) {
                return false;
            }
        }
        return true;
    }

    private static void placeCornerAccents(World world) {
        int[] signs = {-1, 1};
        for (int sx : signs) {
            for (int sz : signs) {
                int px = CENTER_X + sx * PILLAR_OFFSET;
                int pz = CENTER_Z + sz * PILLAR_OFFSET;
                placeHangingLantern(world, px - sx, FLOOR_Y + 5, pz);
                placeHangingLantern(world, px, FLOOR_Y + 5, pz - sz);
                world.getBlockAt(px, FLOOR_Y + 4, pz).setType(Material.SHROOMLIGHT, false);
            }
        }
    }

    private static void placeHangingLantern(World world, int x, int y, int z) {
        world.getBlockAt(x, y + 1, z).setType(Material.DEEPSLATE_BRICKS, false);
        Block lantern = world.getBlockAt(x, y, z);
        BlockData data = Material.SOUL_LANTERN.createBlockData();
        if (data instanceof org.bukkit.block.data.type.Lantern l) {
            l.setHanging(true);
            lantern.setBlockData(l, false);
        } else {
            lantern.setType(Material.SOUL_LANTERN, false);
        }
    }

    private static void placeLights(World world) {
        for (int dx = -20; dx <= 20; dx += 8) {
            for (int dz = -20; dz <= 20; dz += 8) {
                if (isInsideBattleFloor(dx, dz)) {
                    putLight(world, CENTER_X + dx, FLOOR_Y + 3, CENTER_Z + dz);
                }
            }
        }
    }

    private static void putLight(World world, int x, int y, int z) {
        Block block = world.getBlockAt(x, y, z);
        if (!block.getType().isAir()) {
            return;
        }
        BlockData data = Material.LIGHT.createBlockData();
        if (data instanceof Levelled levelled) {
            levelled.setLevel(levelled.getMaximumLevel());
            block.setBlockData(levelled, false);
        } else {
            block.setType(Material.LIGHT, false);
        }
    }

    public void rememberReturnLocation(Player player) {
        if (player == null) {
            return;
        }
        rememberReturnLocation(player.getUniqueId(), player.getLocation());
    }

    public void rememberReturnLocation(UUID playerId, Location location) {
        if (playerId == null || location == null) {
            return;
        }
        if (location.getWorld() != null && isColosseumWorld(location.getWorld())) {
            return;
        }
        returnLocations.putIfAbsent(playerId, location.clone());
    }

    public boolean hasReturnLocation(UUID playerId) {
        return playerId != null && returnLocations.containsKey(playerId);
    }

    public Optional<Location> peekReturnLocation(UUID playerId) {
        if (playerId == null) {
            return Optional.empty();
        }
        Location loc = returnLocations.get(playerId);
        return loc == null ? Optional.empty() : Optional.of(loc.clone());
    }

    public void clearReturnLocation(UUID playerId) {
        if (playerId != null) {
            returnLocations.remove(playerId);
        }
    }

    public boolean returnPlayer(Player player) {
        if (player == null || !player.isOnline()) {
            return false;
        }
        Location saved = returnLocations.remove(player.getUniqueId());
        Location target = null;
        if (saved != null && saved.getWorld() != null && Bukkit.getWorld(saved.getWorld().getUID()) != null
                && !isColosseumWorld(saved.getWorld())) {
            target = saved;
        } else {
            target = safeFallbackSpawn();
        }
        if (target == null) {
            return false;
        }
        return player.teleport(target);
    }

    public Location safeFallbackSpawn() {
        if (Bukkit.getServer() == null) {
            return null;
        }
        for (World w : Bukkit.getWorlds()) {
            if (!isColosseumWorld(w)) {
                return w.getSpawnLocation();
            }
        }
        return null;
    }

    private static final class VoidChunkGenerator extends ChunkGenerator {
        @Override
        public boolean shouldGenerateNoise() {
            return false;
        }

        @Override
        public boolean shouldGenerateSurface() {
            return false;
        }

        @Override
        public boolean shouldGenerateCaves() {
            return false;
        }

        @Override
        public boolean shouldGenerateDecorations() {
            return false;
        }

        @Override
        public boolean shouldGenerateMobs() {
            return false;
        }

        @Override
        public boolean shouldGenerateStructures() {
            return false;
        }

        @Override
        public Location getFixedSpawnLocation(World world, Random random) {
            return new Location(world, CENTER_X + 0.5d, FLOOR_Y, CENTER_Z + 14.5d, 180f, 0f);
        }
    }
}
