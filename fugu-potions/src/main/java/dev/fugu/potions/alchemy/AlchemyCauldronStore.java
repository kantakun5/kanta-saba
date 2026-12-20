package dev.fugu.potions.alchemy;

import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.BlockPos;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.Facing;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.plugin.java.JavaPlugin;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * Persistent store for placed 2x2 Forbidden Alchemy Furnaces ({@code plugins/FuguPotions/alchemy-cauldrons.yml}).
 * Maintains O(1) indices by furnace id, 2x2 footprint block, protected 2x2x3 block, world, and owner count.
 *
 * <p>B-308 strict-load contract: a truly absent file or the canonical empty form
 * ({@code cauldrons: {}}) loads successfully with an incremented load generation. A
 * non-regular/symlink path, invalid UTF-8, a 0-byte/blank/comment-only file, duplicate
 * keys, unknown keys, missing/invalid fields, duplicate ids, or overlapping furnace
 * footprints fail the whole load: the running indices are left untouched (fully staged
 * first) and every save/mutation is suppressed while degraded. Existing regular files
 * are preserved via a non-overwriting {@code .corrupt-<epochMillis>} copy (sync + byte
 * verification); the original is never moved or modified. Mutations are
 * single-direction ({@code ioLock -> lock}) generation-fenced atomic replaces; on
 * degradation or save failure every index change is rolled back exactly.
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

    private static final Set<String> ROW_KEYS =
            Set.of("id", "world", "x", "y", "z", "facing", "owner", "placed-at");

    private enum AtomicWriteResult {
        SUCCESS,
        STALE,
        FAILED
    }

    /** The six live indices, or a staged copy of them during load/rollback snapshots. */
    private static final class Indices {
        final Map<String, FurnaceRecord> byId = new LinkedHashMap<>();
        final Map<BlockPosKey, String> footprintIndex = new HashMap<>();
        final Map<BlockPosKey, String> bodyAirIndex = new HashMap<>();
        final Map<BlockPosKey, String> protectedIndex = new HashMap<>();
        final Map<String, LinkedHashMap<String, FurnaceRecord>> byWorld = new HashMap<>();
        final Map<UUID, Integer> ownerCounts = new HashMap<>();

        boolean hasOverlap(String world, BlockPos origin, Facing facing) {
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

        void index(FurnaceRecord record) {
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

        void unindex(FurnaceRecord record) {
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

        Indices copy() {
            Indices snapshot = new Indices();
            snapshot.byId.putAll(byId);
            snapshot.footprintIndex.putAll(footprintIndex);
            snapshot.bodyAirIndex.putAll(bodyAirIndex);
            snapshot.protectedIndex.putAll(protectedIndex);
            for (Map.Entry<String, LinkedHashMap<String, FurnaceRecord>> e : byWorld.entrySet()) {
                snapshot.byWorld.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
            }
            snapshot.ownerCounts.putAll(ownerCounts);
            return snapshot;
        }
    }

    private final Path file;
    private final Logger logger;
    private final Object lock = new Object();
    private final Object ioLock = new Object();
    private final Indices live = new Indices();
    private long pendingSeq;
    private long writtenSeq;
    private boolean closed;
    private volatile boolean loadedSuccessfully = false;
    private volatile long loadGeneration = 0L;
    private long generationCounter = 0L;
    private volatile boolean loadAttempted = false;

    public AlchemyCauldronStore(JavaPlugin plugin) {
        this(plugin.getDataFolder().toPath().resolve("alchemy-cauldrons.yml"), plugin.getLogger());
    }

    public AlchemyCauldronStore(Path file, Logger logger) {
        this.file = Objects.requireNonNull(file, "file");
        this.logger = logger == null ? Logger.getLogger(AlchemyCauldronStore.class.getName()) : logger;
    }

    /** Pure query: never triggers a lazy load. */
    public boolean isLoadedSuccessfully() {
        return loadedSuccessfully;
    }

    /** Pure query: never triggers a lazy load. */
    public long loadGeneration() {
        return loadGeneration;
    }

    /**
     * Pure query (B-304): true only when a load has completed successfully.
     * Unlike {@link #ensureHealthy()} this never triggers a lazy load, so callers
     * can fail closed without touching disk state.
     */
    public boolean isHealthy() {
        synchronized (lock) {
            return loadedSuccessfully && loadGeneration > 0L;
        }
    }

    /** Pure query: true only after an attempted load left the store degraded. */
    public boolean isDegraded() {
        return loadAttempted && !loadedSuccessfully;
    }

    /** Fail-closed transition to protection mode until an explicit successful {@code load()}. */
    public void markDegraded(String reason) {
        synchronized (lock) {
            loadedSuccessfully = false;
            loadGeneration = 0L;
            loadAttempted = true;
        }
        logger.log(Level.SEVERE, "alchemy-cauldrons.yml marked degraded (protection mode): " + reason);
    }

    /** Lazily loads once (ioLock -> lock), then reports whether the store is healthy. */
    public boolean ensureHealthy() {
        synchronized (ioLock) {
            boolean attempted;
            synchronized (lock) {
                attempted = loadAttempted;
            }
            if (!attempted) {
                loadLocked();
            }
            synchronized (lock) {
                return loadedSuccessfully && loadGeneration > 0L;
            }
        }
    }

    public void load() {
        synchronized (ioLock) {
            loadLocked();
        }
    }

    /** Caller must hold {@code ioLock}. Staging is fully validated before any swap. */
    private void loadLocked() {
        synchronized (lock) {
            loadAttempted = true;
        }
        Indices staging = new Indices();
        try {
            if (isAbsentNoFollow(file)) {
                synchronized (lock) {
                    replaceLiveLocked(staging);
                    loadedSuccessfully = true;
                    loadGeneration = ++generationCounter;
                    pendingSeq = 0L;
                    writtenSeq = 0L;
                }
                return;
            }
            if (!isRegularFileNoFollow(file)) {
                throw new IllegalArgumentException(
                        "alchemy-cauldrons.yml is not a regular file (directory/symlink rejected)");
            }
            String raw = readStrictUtf8(file);
            if (raw.isEmpty() || raw.isBlank()) {
                throw new IllegalArgumentException("alchemy-cauldrons.yml is empty or blank");
            }
            Object parsed = strictYamlLoad(raw);
            if (parsed == null) {
                throw new IllegalArgumentException("alchemy-cauldrons.yml root is empty");
            }
            Map<String, Object> root = asStringKeyedMap(parsed, "root");
            for (String key : root.keySet()) {
                if (!"cauldrons".equals(key)) {
                    throw new IllegalArgumentException("unknown top-level key: " + key);
                }
            }
            if (root.isEmpty()) {
                throw new IllegalArgumentException(
                        "alchemy-cauldrons.yml root {} is not the canonical empty form");
            }
            Object cauldronsObj = root.get("cauldrons");
            if (cauldronsObj == null) {
                throw new IllegalArgumentException("cauldrons value is null");
            }
            Map<String, Object> cauldronsMap = asStringKeyedMap(cauldronsObj, "cauldrons");
            for (Map.Entry<String, Object> entry : cauldronsMap.entrySet()) {
                String key = entry.getKey();
                if (key.isBlank()) {
                    throw new IllegalArgumentException("cauldrons entry key must not be blank");
                }
                Map<String, Object> row = asStringKeyedMap(entry.getValue(), "cauldrons." + key);
                if (row.isEmpty()) {
                    throw new IllegalArgumentException("cauldrons." + key + " row must not be empty");
                }
                for (String rowKey : row.keySet()) {
                    if (!ROW_KEYS.contains(rowKey)) {
                        throw new IllegalArgumentException("unknown cauldron row key: " + rowKey);
                    }
                }
                String id = key;
                if (row.containsKey("id")) {
                    Object idObj = row.get("id");
                    if (!(idObj instanceof String idStr) || idStr.isBlank() || !idStr.equals(key)) {
                        throw new IllegalArgumentException("cauldrons." + key + ".id must equal its entry key");
                    }
                    id = idStr;
                }
                if (staging.byId.containsKey(id)) {
                    throw new IllegalArgumentException("duplicate cauldron id: " + id);
                }
                if (!row.containsKey("world")) {
                    throw new IllegalArgumentException("cauldrons." + key + ".world is missing");
                }
                String world = strictNonBlankString(row.get("world"), "world");
                if (!row.containsKey("x") || !row.containsKey("y") || !row.containsKey("z")) {
                    throw new IllegalArgumentException("cauldrons." + key + " x/y/z are required");
                }
                int x = strictInt(row.get("x"), "x");
                int y = strictInt(row.get("y"), "y");
                int z = strictInt(row.get("z"), "z");
                if (!row.containsKey("facing")) {
                    throw new IllegalArgumentException("cauldrons." + key + ".facing is missing");
                }
                String facingRaw = strictNonBlankString(row.get("facing"), "facing");
                Facing facing = Facing.parse(facingRaw);
                if (facing == null) {
                    throw new IllegalArgumentException("cauldrons." + key + ".facing is invalid: " + facingRaw);
                }
                UUID owner = null;
                if (row.containsKey("owner")) {
                    Object ownerObj = row.get("owner");
                    if (!(ownerObj instanceof String ownerRaw)) {
                        throw new IllegalArgumentException("cauldrons." + key + ".owner must be a uuid string");
                    }
                    owner = parseCanonicalUuid(ownerRaw, "owner");
                }
                long placedAt = 0L;
                if (row.containsKey("placed-at")) {
                    placedAt = strictLongAtLeast(row.get("placed-at"), 0L, "placed-at");
                }
                BlockPosKey origin = new BlockPosKey(world, x, y, z);
                if (staging.hasOverlap(world, origin.toBlockPos(), facing)) {
                    throw new IllegalArgumentException(
                            "overlapping alchemy furnace record id=" + id + " at " + world
                                    + " (" + x + "," + y + "," + z + ")");
                }
                staging.index(new FurnaceRecord(id, origin, facing, owner, placedAt));
            }
        } catch (Exception ex) {
            synchronized (lock) {
                loadedSuccessfully = false;
                loadGeneration = 0L;
            }
            logger.log(
                    Level.WARNING,
                    "alchemy-cauldrons.yml strict load failed (store degraded, writes suppressed): "
                            + ex.getMessage());
            preserveCorruptOriginal(file, logger);
            return;
        }
        synchronized (lock) {
            replaceLiveLocked(staging);
            loadedSuccessfully = true;
            loadGeneration = ++generationCounter;
            pendingSeq = 0L;
            writtenSeq = 0L;
        }
    }

    private void replaceLiveLocked(Indices staging) {
        live.byId.clear();
        live.byId.putAll(staging.byId);
        live.footprintIndex.clear();
        live.footprintIndex.putAll(staging.footprintIndex);
        live.bodyAirIndex.clear();
        live.bodyAirIndex.putAll(staging.bodyAirIndex);
        live.protectedIndex.clear();
        live.protectedIndex.putAll(staging.protectedIndex);
        live.byWorld.clear();
        live.byWorld.putAll(staging.byWorld);
        live.ownerCounts.clear();
        live.ownerCounts.putAll(staging.ownerCounts);
    }

    static boolean isAbsentNoFollow(Path path) {
        return path != null && !Files.exists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path);
    }

    static boolean isRegularFileNoFollow(Path path) {
        return path != null && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
    }

    static String readStrictUtf8(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw ex;
        }
    }

    static Object strictYamlLoad(String raw) {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        try {
            return new Yaml(options).load(raw);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("YAML parse failed (duplicate keys rejected): " + ex.getMessage(), ex);
        }
    }

    /**
     * Non-overwriting preservation copy of an existing regular file. The original is never
     * moved or modified, and no copy is made for a directory/symlink/other non-regular path.
     */
    static void preserveCorruptOriginal(Path target, Logger logger) {
        preserveCorruptOriginal(target, logger, System.currentTimeMillis());
    }

    static void preserveCorruptOriginal(Path target, Logger logger, long epochMillis) {
        Logger log = logger == null ? Logger.getLogger(AlchemyCauldronStore.class.getName()) : logger;
        try {
            if (target == null || target.getFileName() == null || !isRegularFileNoFollow(target)) {
                return;
            }
            byte[] original = Files.readAllBytes(target);
            Path parent = target.toAbsolutePath().getParent();
            if (parent == null) {
                return;
            }
            String baseName = target.getFileName().toString() + ".corrupt-" + epochMillis;
            Path candidate = parent.resolve(baseName);
            int suffix = 0;
            while (true) {
                try (FileChannel channel =
                        FileChannel.open(candidate, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    ByteBuffer buffer = ByteBuffer.wrap(original);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    channel.force(true);
                } catch (FileAlreadyExistsException exists) {
                    suffix++;
                    candidate = parent.resolve(baseName + "-" + suffix);
                    continue;
                }
                break;
            }
            if (!Arrays.equals(Files.readAllBytes(candidate), original)) {
                log.warning("alchemy-cauldrons.yml preservation copy verification mismatch: " + candidate);
                try {
                    Files.deleteIfExists(candidate);
                } catch (IOException ignored) {
                    // Best effort removal of the incomplete preservation copy.
                }
            }
        } catch (IOException | RuntimeException ex) {
            log.log(
                    Level.WARNING,
                    "alchemy-cauldrons.yml preservation copy failed (store remains degraded): " + ex.getMessage());
        }
    }

    private static Map<String, Object> asStringKeyedMap(Object value, String field) {
        if (!(value instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException(field + " must be a mapping");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException(field + " key must be a string: " + entry.getKey());
            }
            out.put(key, entry.getValue());
        }
        return out;
    }

    private static String strictNonBlankString(Object value, String field) {
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(field + " must be a non-blank string");
        }
        return text;
    }

    private static int strictInt(Object value, String field) {
        if (!(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(field + " must be an integer number");
        }
        long v = ((Number) value).longValue();
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(field + " out of int range: " + v);
        }
        return (int) v;
    }

    private static long strictLongAtLeast(Object value, long min, String field) {
        if (!(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)) {
            throw new IllegalArgumentException(field + " must be an integer number");
        }
        long v = ((Number) value).longValue();
        if (v < min) {
            throw new IllegalArgumentException(field + " must be >= " + min + ": " + v);
        }
        return v;
    }

    private static UUID parseCanonicalUuid(String key, String field) {
        if (key == null || key.length() != 36) {
            throw new IllegalArgumentException(field + " must be a canonical 36-char uuid: " + key);
        }
        UUID uuid;
        try {
            uuid = UUID.fromString(key);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(field + " must be a canonical 36-char uuid: " + key, ex);
        }
        if (!uuid.toString().equalsIgnoreCase(key)) {
            throw new IllegalArgumentException(field + " must be a canonical 36-char uuid: " + key);
        }
        return uuid;
    }

    public FurnaceRecord findById(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        synchronized (lock) {
            return live.byId.get(id);
        }
    }

    public FurnaceRecord findByFootprint(String world, int x, int y, int z) {
        if (world == null) {
            return null;
        }
        synchronized (lock) {
            String id = live.footprintIndex.get(new BlockPosKey(world, x, y, z));
            return id == null ? null : live.byId.get(id);
        }
    }

    public FurnaceRecord findByProtectedBlock(String world, int x, int y, int z) {
        if (world == null) {
            return null;
        }
        synchronized (lock) {
            String id = live.protectedIndex.get(new BlockPosKey(world, x, y, z));
            return id == null ? null : live.byId.get(id);
        }
    }

    public boolean hasOverlap(String world, BlockPos origin, Facing facing) {
        if (world == null || origin == null || facing == null) {
            return true;
        }
        synchronized (lock) {
            return live.hasOverlap(world, origin, facing);
        }
    }

    public int countByOwner(UUID ownerUuid) {
        if (ownerUuid == null) {
            return 0;
        }
        synchronized (lock) {
            return live.ownerCounts.getOrDefault(ownerUuid, 0);
        }
    }

    public List<FurnaceRecord> allInWorld(String world) {
        if (world == null) {
            return List.of();
        }
        synchronized (lock) {
            LinkedHashMap<String, FurnaceRecord> map = live.byWorld.get(world);
            if (map == null || map.isEmpty()) {
                return List.of();
            }
            return List.copyOf(map.values());
        }
    }

    public List<FurnaceRecord> all() {
        synchronized (lock) {
            return new ArrayList<>(live.byId.values());
        }
    }

    public FurnaceRecord put(String world, int x, int y, int z, Facing facing, UUID ownerUuid) {
        Objects.requireNonNull(world, "world");
        Objects.requireNonNull(facing, "facing");
        String id = UUID.randomUUID().toString();
        FurnaceRecord rec = new FurnaceRecord(
                id,
                new BlockPosKey(world, x, y, z),
                facing,
                ownerUuid,
                System.currentTimeMillis());
        return tryPut(rec) ? rec : null;
    }

    /**
     * Indexes {@code record} and persists synchronously. Returns {@code false} with every
     * index change fully rolled back while degraded or when the save fails.
     */
    public boolean tryPut(FurnaceRecord record) {
        Objects.requireNonNull(record, "record");
        Objects.requireNonNull(record.id(), "record.id");
        Objects.requireNonNull(record.origin(), "origin");
        Objects.requireNonNull(record.facing(), "facing");
        if (record.id().isBlank() || record.origin().world() == null || record.origin().world().isBlank()
                || record.placedAtMs() < 0L) {
            logger.warning("Alchemy cauldron put rejected: invalid furnace record (id/world/placed-at)");
            return false;
        }
        synchronized (ioLock) {
            boolean attempted;
            synchronized (lock) {
                attempted = loadAttempted;
            }
            if (!attempted) {
                loadLocked();
            }
            synchronized (lock) {
                if (!loadedSuccessfully || loadGeneration <= 0L) {
                    logger.warning("Alchemy cauldron put suppressed: store degraded (strict load failed)");
                    return false;
                }
                Indices rollback = live.copy();
                FurnaceRecord prev = live.byId.get(record.id());
                if (prev != null) {
                    live.unindex(prev);
                }
                if (live.hasOverlap(record.origin().world(), record.origin().toBlockPos(), record.facing())) {
                    replaceLiveLocked(rollback);
                    logger.warning(
                            "Alchemy cauldron put rejected: overlapping furnace id=" + record.id()
                                    + " at " + record.origin().world()
                                    + " (" + record.origin().x() + "," + record.origin().y() + "," + record.origin().z()
                                    + ")");
                    return false;
                }
                live.index(record);
                long seq = ++pendingSeq;
                long gen = loadGeneration;
                try {
                    byte[] bytes = serializeLocked().getBytes(StandardCharsets.UTF_8);
                    if (writeAtomically(bytes, gen) == AtomicWriteResult.SUCCESS) {
                        writtenSeq = seq;
                        return true;
                    }
                } catch (RuntimeException ex) {
                    logger.log(Level.WARNING, "Failed to save alchemy-cauldrons.yml (put rollback)", ex);
                }
                replaceLiveLocked(rollback);
                return false;
            }
        }
    }

    public void put(FurnaceRecord record) {
        tryPut(record);
    }

    /**
     * Removes a furnace with a synchronous atomic save. Returns the removed record only on
     * save success; while degraded or on save failure every index is rolled back and
     * {@code null} is returned.
     */
    public FurnaceRecord removeById(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        synchronized (ioLock) {
            boolean attempted;
            synchronized (lock) {
                attempted = loadAttempted;
            }
            if (!attempted) {
                loadLocked();
            }
            synchronized (lock) {
                if (!loadedSuccessfully || loadGeneration <= 0L) {
                    logger.warning("Alchemy cauldron remove suppressed: store degraded (strict load failed)");
                    return null;
                }
                FurnaceRecord removed = live.byId.get(id);
                if (removed == null) {
                    return null;
                }
                Indices rollback = live.copy();
                live.unindex(removed);
                long seq = ++pendingSeq;
                long gen = loadGeneration;
                try {
                    byte[] bytes = serializeLocked().getBytes(StandardCharsets.UTF_8);
                    if (writeAtomically(bytes, gen) == AtomicWriteResult.SUCCESS) {
                        writtenSeq = seq;
                        return removed;
                    }
                } catch (RuntimeException ex) {
                    logger.log(Level.WARNING, "Failed to save alchemy-cauldrons.yml (remove rollback)", ex);
                }
                replaceLiveLocked(rollback);
                return null;
            }
        }
    }

    public boolean trySaveSync() {
        synchronized (ioLock) {
            boolean attempted;
            synchronized (lock) {
                attempted = loadAttempted;
            }
            if (!attempted) {
                loadLocked();
            }
            return trySaveSyncLocked();
        }
    }

    /** Caller must hold {@code ioLock}. */
    private boolean trySaveSyncLocked() {
        synchronized (lock) {
            if (!loadedSuccessfully || loadGeneration <= 0L) {
                logger.warning("Alchemy cauldron save suppressed: store degraded (strict load failed)");
                return false;
            }
            long seq = ++pendingSeq;
            long gen = loadGeneration;
            byte[] bytes = serializeLocked().getBytes(StandardCharsets.UTF_8);
            if (writeAtomically(bytes, gen) == AtomicWriteResult.SUCCESS) {
                writtenSeq = seq;
                return true;
            }
            return false;
        }
    }

    public void saveSync() {
        trySaveSync();
    }

    public void shutdown() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
        }
        synchronized (ioLock) {
            boolean needFinalSave;
            synchronized (lock) {
                needFinalSave = loadAttempted
                        && loadedSuccessfully
                        && loadGeneration > 0L
                        && writtenSeq < pendingSeq;
            }
            if (needFinalSave) {
                trySaveSyncLocked();
            }
        }
    }

    /**
     * Atomic replace via a unique {@code .tmp} file (CREATE_NEW + fsync), generation fence,
     * non-fallback ATOMIC_MOVE with Windows retry, and byte-exact read-back verification.
     * Caller must hold {@code ioLock}.
     */
    private AtomicWriteResult writeAtomically(byte[] bytes, long expectedGen) {
        Path abs = file.toAbsolutePath();
        Path parent = abs.getParent();
        Path tmp = null;
        boolean tmpCreated = false;
        boolean moved = false;
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            while (true) {
                tmp = abs.resolveSibling(abs.getFileName() + "." + UUID.randomUUID().toString().substring(0, 8) + ".tmp");
                tmpCreated = false;
                try (FileChannel channel =
                        FileChannel.open(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    tmpCreated = true;
                    ByteBuffer buffer = ByteBuffer.wrap(bytes);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    channel.force(true);
                } catch (FileAlreadyExistsException collision) {
                    continue;
                }
                break;
            }
            synchronized (lock) {
                if (!loadedSuccessfully || loadGeneration <= 0L || loadGeneration != expectedGen) {
                    return AtomicWriteResult.STALE;
                }
            }
            moveWithWindowsRetry(tmp, abs);
            moved = true;
            if (!Arrays.equals(Files.readAllBytes(abs), bytes)) {
                markDegraded("read-back mismatch");
                return AtomicWriteResult.FAILED;
            }
            return AtomicWriteResult.SUCCESS;
        } catch (IOException ex) {
            if (moved) {
                markDegraded("read-back failed after atomic move: " + ex.getMessage());
                return AtomicWriteResult.FAILED;
            }
            logger.log(Level.WARNING, "Failed to save " + abs.getFileName(), ex);
            return AtomicWriteResult.FAILED;
        } finally {
            if (!moved && tmp != null && tmpCreated) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // Best effort temp cleanup.
                }
            }
        }
    }

    private static void moveWithWindowsRetry(Path tmp, Path target) throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (IOException ex) {
                last = ex;
                try {
                    Thread.sleep(15L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw ex;
                }
            }
        }
        throw last;
    }

    private String serializeLocked() {
        if (live.byId.isEmpty()) {
            return "cauldrons: {}\n";
        }
        Map<String, Object> cauldronsMap = new LinkedHashMap<>();
        for (FurnaceRecord rec : live.byId.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rec.id());
            row.put("world", rec.origin().world());
            row.put("x", rec.origin().x());
            row.put("y", rec.origin().y());
            row.put("z", rec.origin().z());
            row.put("facing", rec.facing().name());
            if (rec.ownerUuid() != null) {
                row.put("owner", rec.ownerUuid().toString());
            }
            row.put("placed-at", rec.placedAtMs());
            cauldronsMap.put(rec.id(), row);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("cauldrons", cauldronsMap);
        DumperOptions dumperOptions = new DumperOptions();
        dumperOptions.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        dumperOptions.setPrettyFlow(false);
        String text = new Yaml(dumperOptions).dump(root);
        return text == null || text.isBlank() ? "cauldrons: {}\n" : text;
    }
}
