package dev.fugu.villager;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Atomic YAML cache for fixed-trader world coordinates ({@code trader-locations.yml}).
 *
 * <p>Allows {@link TraderMapEventProvider} to expose trader markers even while trader chunks are
 * unloaded, without force-loading any chunk.
 *
 * <p>B-238: this cache is guidance coordinates only. It is never an unlock authority and is
 * never auto-promoted into {@code trader_npc_registry}; writes are gated on the authoritative
 * registry by {@link TraderLocationListener}/{@link TraderSpawnService}.
 */
public final class TraderLocationStore {
    public static final double MIN_MOVE_DISTANCE_BLOCKS = 0.5;
    private static final double MIN_MOVE_DISTANCE_SQ =
            MIN_MOVE_DISTANCE_BLOCKS * MIN_MOVE_DISTANCE_BLOCKS;

    public record TraderLocation(
            String traderId,
            String worldName,
            double x,
            double y,
            double z,
            UUID entityUuid,
            long updatedAtMs) {
        public TraderLocation {
            if (traderId == null || traderId.isBlank()) {
                throw new IllegalArgumentException("traderId must not be blank");
            }
            traderId = traderId.trim().toLowerCase(Locale.ROOT);
            if (worldName == null || worldName.isBlank()) {
                throw new IllegalArgumentException("worldName must not be blank");
            }
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("x/y/z must be finite");
            }
            updatedAtMs = Math.max(0L, updatedAtMs);
        }
    }

    private final Path file;
    private final Logger logger;
    private final Map<String, TraderLocation> locations = new LinkedHashMap<>();
    private boolean dirty;

    public TraderLocationStore(Path file) {
        this(file, null);
    }

    public TraderLocationStore(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    public synchronized void load() {
        locations.clear();
        dirty = false;
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            yaml.loadFromString(raw);
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "Failed to load " + file.getFileName() + "; starting empty", ex);
            }
            locations.clear();
            return;
        }
        ConfigurationSection root = yaml.getConfigurationSection("traders");
        if (root == null) {
            return;
        }
        for (String key : root.getKeys(false)) {
            ConfigurationSection sec = root.getConfigurationSection(key);
            if (sec == null) {
                warn("Skipping non-section trader entry: " + key);
                continue;
            }
            try {
                String worldName = sec.getString("world");
                Double x = readFiniteDouble(sec, "x");
                Double y = readFiniteDouble(sec, "y");
                Double z = readFiniteDouble(sec, "z");
                if (worldName == null || worldName.isBlank() || x == null || y == null || z == null) {
                    warn("Skipping invalid trader location entry: " + key);
                    continue;
                }
                UUID entityUuid = null;
                String uuidRaw = sec.getString("entityUuid", "");
                if (uuidRaw != null && !uuidRaw.isBlank()) {
                    try {
                        entityUuid = UUID.fromString(uuidRaw.trim());
                    } catch (IllegalArgumentException ex) {
                        warn("Skipping trader location with invalid UUID '" + key + "': " + uuidRaw);
                        continue;
                    }
                }
                long updatedAtMs = 0L;
                Object rawUpdated = sec.get("updatedAtMs");
                if (rawUpdated instanceof Number n) {
                    updatedAtMs = Math.max(0L, n.longValue());
                }
                TraderLocation loc =
                        new TraderLocation(key, worldName, x, y, z, entityUuid, updatedAtMs);
                locations.put(loc.traderId(), loc);
            } catch (RuntimeException ex) {
                warn("Skipping corrupt trader location entry '" + key + "': " + ex.getMessage());
            }
        }
    }

    public synchronized boolean upsert(
            String traderId,
            String worldName,
            double x,
            double y,
            double z,
            UUID entityUuid,
            long nowMs) {
        String normId = normalizeId(traderId);
        if (normId.isEmpty()
                || worldName == null
                || worldName.isBlank()
                || !Double.isFinite(x)
                || !Double.isFinite(y)
                || !Double.isFinite(z)) {
            return false;
        }
        TraderLocation existing = locations.get(normId);
        if (existing != null
                && existing.worldName().equals(worldName)
                && Objects.equals(existing.entityUuid(), entityUuid)) {
            double dx = x - existing.x();
            double dy = y - existing.y();
            double dz = z - existing.z();
            if ((dx * dx + dy * dy + dz * dz) < MIN_MOVE_DISTANCE_SQ) {
                return false;
            }
        }
        locations.put(
                normId,
                new TraderLocation(
                        normId, worldName, x, y, z, entityUuid, Math.max(0L, nowMs)));
        dirty = true;
        saveInternal();
        return true;
    }

    public synchronized boolean remove(String traderId) {
        String normId = normalizeId(traderId);
        if (normId.isEmpty() || locations.remove(normId) == null) {
            return false;
        }
        dirty = true;
        saveInternal();
        return true;
    }

    public synchronized int removeByEntityUuid(UUID entityUuid) {
        if (entityUuid == null) {
            return 0;
        }
        int removed = 0;
        Iterator<Map.Entry<String, TraderLocation>> it = locations.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, TraderLocation> entry = it.next();
            if (entityUuid.equals(entry.getValue().entityUuid())) {
                it.remove();
                removed++;
            }
        }
        if (removed > 0) {
            dirty = true;
            saveInternal();
        }
        return removed;
    }

    public synchronized List<TraderLocation> all() {
        if (locations.isEmpty()) {
            return List.of();
        }
        List<TraderLocation> out = new ArrayList<>(locations.values());
        out.sort(Comparator.comparing(TraderLocation::traderId));
        return List.copyOf(out);
    }

    public synchronized Optional<TraderLocation> get(String traderId) {
        String normId = normalizeId(traderId);
        if (normId.isEmpty()) {
            return Optional.empty();
        }
        return Optional.ofNullable(locations.get(normId));
    }

    public synchronized void flush() {
        if (file == null) {
            return;
        }
        if (dirty || (!locations.isEmpty() && !Files.exists(file))) {
            saveInternal();
        }
    }

    private void saveInternal() {
        if (file == null) {
            dirty = false;
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        List<TraderLocation> sorted = new ArrayList<>(locations.values());
        sorted.sort(Comparator.comparing(TraderLocation::traderId));
        for (TraderLocation loc : sorted) {
            String base = "traders." + loc.traderId();
            yaml.set(base + ".world", loc.worldName());
            yaml.set(base + ".x", loc.x());
            yaml.set(base + ".y", loc.y());
            yaml.set(base + ".z", loc.z());
            yaml.set(
                    base + ".entityUuid",
                    loc.entityUuid() == null ? "" : loc.entityUuid().toString());
            yaml.set(base + ".updatedAtMs", loc.updatedAtMs());
        }
        Path abs = file.toAbsolutePath().normalize();
        Path parent = abs.getParent();
        Path tmp =
                (parent != null ? parent : Path.of("."))
                        .resolve(abs.getFileName() + ".tmp." + UUID.randomUUID());
        boolean moved = false;
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            byte[] bytes = yaml.saveToString().getBytes(StandardCharsets.UTF_8);
            try (FileChannel ch =
                    FileChannel.open(
                            tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buf = ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) {
                    ch.write(buf);
                }
                ch.force(true);
            }
            try {
                Files.move(
                        tmp,
                        abs,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
            dirty = false;
        } catch (IOException | RuntimeException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "Failed to save " + abs.getFileName(), ex);
            }
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static Double readFiniteDouble(ConfigurationSection sec, String key) {
        Object raw = sec.get(key);
        if (!(raw instanceof Number n)) {
            return null;
        }
        double val = n.doubleValue();
        return Double.isFinite(val) ? val : null;
    }

    private static String normalizeId(String traderId) {
        return traderId == null ? "" : traderId.trim().toLowerCase(Locale.ROOT);
    }

    private void warn(String msg) {
        if (logger != null) {
            logger.warning(msg);
        }
    }
}
