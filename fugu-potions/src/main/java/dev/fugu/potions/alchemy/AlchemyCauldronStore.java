package dev.fugu.potions.alchemy;

import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.BlockPos;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.Facing;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Persistent store for placed 2x2 Forbidden Alchemy Furnaces ({@code plugins/FuguPotions/alchemy-cauldrons.yml}).
 * Maintains O(1) indices by furnace id, 2x2 footprint block, protected 2x2x3 block, world, and owner count.
 */
public final class AlchemyCauldronStore {
    public record BlockPosKey(String world, int x, int y, int z) {
        public static BlockPosKey of(String world, BlockPos pos) {
            return new BlockPosKey(world, pos.x(), pos.y(), pos.z());
        }

        public BlockPos toBlockPos() {
            return new BlockPos(x, y, z);
        }
    }

    public record FurnaceRecord(
            String id,
            BlockPosKey origin,
            Facing facing,
            UUID ownerUuid,
            long placedAtMs) {}

    private final Path file;
    private final Logger logger;
    private final Object lock = new Object();
    private final Object ioLock = new Object();
    private final Map<String, FurnaceRecord> byId = new LinkedHashMap<>();
    private final Map<BlockPosKey, String> footprintIndex = new HashMap<>();
    private final Map<BlockPosKey, String> bodyAirIndex = new HashMap<>();
    private final Map<BlockPosKey, String> protectedIndex = new HashMap<>();
    private final Map<String, LinkedHashMap<String, FurnaceRecord>> byWorld = new HashMap<>();
    private final Map<UUID, Integer> ownerCounts = new HashMap<>();
    private final ExecutorService writeExecutor;
    private long pendingSeq;
    private long writtenSeq;
    private boolean closed;
    private volatile boolean loadedSuccessfully;
    private volatile long loadGeneration;

    public AlchemyCauldronStore(JavaPlugin plugin) {
        this(plugin.getDataFolder().toPath().resolve("alchemy-cauldrons.yml"), plugin.getLogger());
    }

    public AlchemyCauldronStore(Path file, Logger logger) {
        this.file = Objects.requireNonNull(file, "file");
        this.logger = logger == null ? Logger.getLogger(AlchemyCauldronStore.class.getName()) : logger;
        this.writeExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "fugu-alchemy-cauldrons-io");
            t.setDaemon(true);
            return t;
        });
    }

    public boolean isLoadedSuccessfully() {
        return loadedSuccessfully;
    }

    public long loadGeneration() {
        return loadGeneration;
    }

    public void load() {
        synchronized (lock) {
            clearIndicesLocked();
            boolean success = false;
            if (!Files.exists(file)) {
                success = true;
            } else {
            try {
                String raw = Files.readString(file, StandardCharsets.UTF_8);
                YamlConfiguration yaml = new YamlConfiguration();
                yaml.loadFromString(raw);
                ConfigurationSection root = yaml.getConfigurationSection("cauldrons");
                if (root != null) {
                for (String key : root.getKeys(false)) {
                    ConfigurationSection sec = root.getConfigurationSection(key);
                    if (sec == null) {
                        continue;
                    }
                    String world = sec.getString("world");
                    if (world == null || world.isBlank() || !sec.contains("x") || !sec.contains("y") || !sec.contains("z")) {
                        continue;
                    }
                    int x = sec.getInt("x");
                    int y = sec.getInt("y");
                    int z = sec.getInt("z");
                    Facing facing = Facing.parse(sec.getString("facing"));
                    if (facing == null) {
                        logger.info("Skipping legacy B-187 cauldron record without facing at "
                                + world + " (" + x + "," + y + "," + z + "); existing WATER_CAULDRON preserved.");
                        continue;
                    }
                    String id = sec.getString("id", key);
                    if (id == null || id.isBlank() || byId.containsKey(id)) {
                        id = UUID.randomUUID().toString();
                    }
                    UUID owner = null;
                    String ownerRaw = sec.getString("owner");
                    if (ownerRaw != null && !ownerRaw.isBlank()) {
                        try {
                            owner = UUID.fromString(ownerRaw);
                        } catch (IllegalArgumentException ignored) {
                            owner = null;
                        }
                    }
                    long placedAt = sec.getLong("placed-at", 0L);
                    BlockPosKey origin = new BlockPosKey(world, x, y, z);
                    if (hasOverlapLocked(world, origin.toBlockPos(), facing)) {
                        logger.warning("Skipping overlapping alchemy furnace record id=" + id
                                + " at " + world + " (" + x + "," + y + "," + z + ")");
                        continue;
                    }
                    indexRecordLocked(new FurnaceRecord(id, origin, facing, owner, placedAt));
                }
                }
                success = true;
            } catch (Exception ex) {
                logger.log(Level.WARNING, "Failed to load alchemy-cauldrons.yml; backing up corrupt file", ex);
                AlchemyProgressStore.backupCorruptFile(file, logger);
                success = false;
            }
            }
            if (success) {
                loadedSuccessfully = true;
                loadGeneration++;
            } else {
                loadedSuccessfully = false;
                loadGeneration = 0L;
            }
        }
    }

    public FurnaceRecord findById(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        synchronized (lock) {
            return byId.get(id);
        }
    }

    public FurnaceRecord findByFootprint(String world, int x, int y, int z) {
        if (world == null) {
            return null;
        }
        synchronized (lock) {
            String id = footprintIndex.get(new BlockPosKey(world, x, y, z));
            return id == null ? null : byId.get(id);
        }
    }

    public FurnaceRecord findByProtectedBlock(String world, int x, int y, int z) {
        if (world == null) {
            return null;
        }
        synchronized (lock) {
            String id = protectedIndex.get(new BlockPosKey(world, x, y, z));
            return id == null ? null : byId.get(id);
        }
    }

    public boolean hasOverlap(String world, BlockPos origin, Facing facing) {
        if (world == null || origin == null || facing == null) {
            return true;
        }
        synchronized (lock) {
            return hasOverlapLocked(world, origin, facing);
        }
    }

    public int countByOwner(UUID ownerUuid) {
        if (ownerUuid == null) {
            return 0;
        }
        synchronized (lock) {
            return ownerCounts.getOrDefault(ownerUuid, 0);
        }
    }

    public List<FurnaceRecord> allInWorld(String world) {
        if (world == null) {
            return List.of();
        }
        synchronized (lock) {
            LinkedHashMap<String, FurnaceRecord> map = byWorld.get(world);
            if (map == null || map.isEmpty()) {
                return List.of();
            }
            return List.copyOf(map.values());
        }
    }

    public List<FurnaceRecord> all() {
        synchronized (lock) {
            return new ArrayList<>(byId.values());
        }
    }

    public FurnaceRecord put(String world, int x, int y, int z, Facing facing, UUID ownerUuid) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(facing, "facing");
        if (!loadedSuccessfully) {
            logger.warning("Alchemy cauldron put suppressed: store degraded (strict load failed)");
            return null;
        }
        String id = UUID.randomUUID().toString();
        FurnaceRecord rec = new FurnaceRecord(
                id,
                new BlockPosKey(world, x, y, z),
                facing,
                ownerUuid,
                System.currentTimeMillis());
        put(rec);
        return rec;
    }

    public void put(FurnaceRecord record) {
        Objects.requireNonNull(record, "record");
        Objects.requireNonNull(record.origin(), "origin");
        Objects.requireNonNull(record.facing(), "facing");
        if (!loadedSuccessfully) {
            logger.warning("Alchemy cauldron put suppressed: store degraded (strict load failed)");
            return;
        }
        long seq;
        String yamlText;
        synchronized (lock) {
            FurnaceRecord prev = byId.get(record.id());
            if (prev != null) {
                unindexRecordLocked(prev);
            }
            indexRecordLocked(record);
            seq = ++pendingSeq;
            yamlText = serializeLocked();
        }
        scheduleSave(seq, yamlText);
    }

    public FurnaceRecord removeById(String id) {
        if (id == null || id.isBlank() || !loadedSuccessfully) {
            if (id != null && !id.isBlank() && !loadedSuccessfully) {
                logger.warning("Alchemy cauldron remove suppressed: store degraded (strict load failed)");
            }
            return null;
        }
        FurnaceRecord removed;
        long seq;
        String yamlText;
        synchronized (lock) {
            removed = byId.remove(id);
            if (removed == null) {
                return null;
            }
            unindexRecordLocked(removed);
            seq = ++pendingSeq;
            yamlText = serializeLocked();
        }
        scheduleSave(seq, yamlText);
        return removed;
    }

    public void saveSync() {
        if (!loadedSuccessfully) {
            logger.warning("Alchemy cauldron save suppressed: store degraded (strict load failed)");
            return;
        }
        long seq;
        String yamlText;
        synchronized (lock) {
            seq = ++pendingSeq;
            yamlText = serializeLocked();
        }
        writeIfLatest(seq, yamlText);
    }

    public void shutdown() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
        }
        writeExecutor.shutdown();
        try {
            writeExecutor.awaitTermination(3L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        saveSync();
    }

    private void clearIndicesLocked() {
        byId.clear();
        footprintIndex.clear();
        bodyAirIndex.clear();
        protectedIndex.clear();
        byWorld.clear();
        ownerCounts.clear();
    }

    private boolean hasOverlapLocked(String world, BlockPos origin, Facing facing) {
        for (BlockPos bp : AlchemyFurnaceGeometry.requiredAir(origin, facing)) {
            if (protectedIndex.containsKey(BlockPosKey.of(world, bp))) {
                return true;
            }
        }
        for (BlockPos bp : AlchemyFurnaceGeometry.supportFloor(origin, facing)) {
            if (bodyAirIndex.containsKey(BlockPosKey.of(world, bp))) {
                return true;
            }
        }
        return false;
    }

    private void indexRecordLocked(FurnaceRecord record) {
        byId.put(record.id(), record);
        String world = record.origin().world();
        BlockPos origin = record.origin().toBlockPos();
        Facing facing = record.facing();
        for (BlockPos bp : AlchemyFurnaceGeometry.footprint(origin, facing)) {
            footprintIndex.put(BlockPosKey.of(world, bp), record.id());
        }
        for (BlockPos bp : AlchemyFurnaceGeometry.requiredAir(origin, facing)) {
            BlockPosKey k = BlockPosKey.of(world, bp);
            bodyAirIndex.put(k, record.id());
            protectedIndex.put(k, record.id());
        }
        for (BlockPos bp : AlchemyFurnaceGeometry.supportFloor(origin, facing)) {
            protectedIndex.putIfAbsent(BlockPosKey.of(world, bp), record.id());
        }
        byWorld.computeIfAbsent(world, ignored -> new LinkedHashMap<>()).put(record.id(), record);
        if (record.ownerUuid() != null) {
            ownerCounts.merge(record.ownerUuid(), 1, Integer::sum);
        }
    }

    private void unindexRecordLocked(FurnaceRecord record) {
        byId.remove(record.id());
        String world = record.origin().world();
        BlockPos origin = record.origin().toBlockPos();
        Facing facing = record.facing();
        for (BlockPos bp : AlchemyFurnaceGeometry.footprint(origin, facing)) {
            footprintIndex.remove(BlockPosKey.of(world, bp), record.id());
        }
        for (BlockPos bp : AlchemyFurnaceGeometry.requiredAir(origin, facing)) {
            BlockPosKey k = BlockPosKey.of(world, bp);
            bodyAirIndex.remove(k, record.id());
            protectedIndex.remove(k, record.id());
        }
        for (BlockPos bp : AlchemyFurnaceGeometry.supportFloor(origin, facing)) {
            protectedIndex.remove(BlockPosKey.of(world, bp), record.id());
        }
        LinkedHashMap<String, FurnaceRecord> worldMap = byWorld.get(world);
        if (worldMap != null) {
            worldMap.remove(record.id());
            if (worldMap.isEmpty()) {
                byWorld.remove(world);
            }
        }
        if (record.ownerUuid() != null) {
            ownerCounts.computeIfPresent(record.ownerUuid(), (ignored, c) -> c <= 1 ? null : c - 1);
        }
    }

    private void scheduleSave(long seq, String yamlText) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            writeExecutor.execute(() -> writeIfLatest(seq, yamlText));
        }
    }

    private void writeIfLatest(long seq, String yamlText) {
        synchronized (ioLock) {
            if (seq <= writtenSeq) {
                return;
            }
            AlchemyProgressStore.writeAtomically(file, yamlText, logger);
            writtenSeq = seq;
        }
    }

    private String serializeLocked() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (FurnaceRecord rec : byId.values()) {
            String base = "cauldrons." + rec.id();
            yaml.set(base + ".id", rec.id());
            yaml.set(base + ".world", rec.origin().world());
            yaml.set(base + ".x", rec.origin().x());
            yaml.set(base + ".y", rec.origin().y());
            yaml.set(base + ".z", rec.origin().z());
            yaml.set(base + ".facing", rec.facing().name());
            if (rec.ownerUuid() != null) {
                yaml.set(base + ".owner", rec.ownerUuid().toString());
            }
            yaml.set(base + ".placed-at", rec.placedAtMs());
        }
        return yaml.saveToString();
    }
}
