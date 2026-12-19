package dev.fugu.gacha;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * Persists placed slot cabinets (seat + vanilla blocks). Displays respawn on load.
 *
 * <p>B-243a section 1.4 (R3) strict YAML contract: the canonical empty form is
 * {@code machines: {}}; a missing file loads as a successful empty store. A 0-byte or
 * whitespace-only file, duplicate YAML keys, unknown top-level keys, or any schema violation
 * fails the whole load into a staging map without touching the live map, leaving
 * {@code loadedSuccessfully=false, loadGeneration=0} and suppressing {@code save()}/{@code put}/
 * {@code remove}. Integer fields accept only integral {@code Number} values
 * ({@code Byte}/{@code Short}/{@code Integer}/{@code Long}); {@code Double}/{@code Float}/
 * {@code Boolean}/{@code String} are rejected. Successful loads swap the live map atomically
 * (single volatile reference swap to a new {@link ConcurrentHashMap}) and increment the
 * generation. Normal saves write the canonical form to a {@code .tmp} file and atomically
 * replace the target.
 */
public final class SlotMachineStore {
    public record PlacedBlock(int x, int y, int z, String material) {}

    public record Record(
            UUID id,
            UUID worldId,
            String worldName,
            int seatX,
            int seatY,
            int seatZ,
            String facing,
            List<PlacedBlock> blocks) {}

    private static final Set<String> ROW_KEYS =
            Set.of("world-uid", "world", "seat", "facing", "blocks");
    private static final Set<String> BLOCK_KEYS = Set.of("x", "y", "z", "material");

    private final File file;
    private final Logger logger;
    private volatile Map<UUID, Record> machines = new ConcurrentHashMap<>();
    private volatile boolean loadedSuccessfully;
    private volatile long loadGeneration;

    public SlotMachineStore(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "slot-machines.yml");
        this.logger = logger;
        load();
    }

    /** File backing this store (for tests/diagnostics). */
    public File file() {
        return file;
    }

    public synchronized boolean loadedSuccessfully() {
        return loadedSuccessfully;
    }

    public synchronized long loadGeneration() {
        return loadGeneration;
    }

    public boolean isReady() {
        return loadedSuccessfully() && loadGeneration() > 0;
    }

    public Collection<Record> all() {
        return List.copyOf(machines.values());
    }

    public synchronized void put(Record record) {
        if (!loadedSuccessfully) {
            logger.warning(
                    "slot-machines.yml put refused: store is in corrupt read-only degraded state");
            return;
        }
        Record previous = machines.put(record.id(), record);
        try {
            saveOrThrow();
        } catch (IOException | RuntimeException ex) {
            // Patrol P2: never fake success. Roll the in-memory mutation back and surface
            // an explicit error instead of leaving unpersisted state behind.
            if (previous == null) {
                machines.remove(record.id());
            } else {
                machines.put(record.id(), previous);
            }
            logger.log(Level.SEVERE, "slot-machines.yml put rolled back: save failed", ex);
            throw new IllegalStateException(
                    "slot-machines.yml save failed; put rolled back", ex);
        }
    }

    public synchronized Record remove(UUID id) {
        if (!loadedSuccessfully) {
            logger.warning(
                    "slot-machines.yml remove refused: store is in corrupt read-only degraded state");
            return null;
        }
        Record removed = machines.remove(id);
        try {
            saveOrThrow();
        } catch (IOException | RuntimeException ex) {
            if (removed != null) {
                machines.put(id, removed);
            }
            logger.log(Level.SEVERE, "slot-machines.yml remove rolled back: save failed", ex);
            throw new IllegalStateException(
                    "slot-machines.yml save failed; remove rolled back", ex);
        }
        return removed;
    }

    public synchronized void load() {
        Path path = file.toPath();
        Map<UUID, Record> staged = new ConcurrentHashMap<>();
        try {
            if (Files.isRegularFile(path)) {
                String text = Files.readString(path, StandardCharsets.UTF_8);
                if (text.isBlank()) {
                    throw new IllegalArgumentException("empty or whitespace-only file");
                }
                staged = parseStrict(text);
            }
        } catch (Exception ex) {
            logger.log(Level.WARNING, "slot-machines.yml load failed; store degraded", ex);
            loadedSuccessfully = false;
            loadGeneration = 0L;
            return;
        }
        // Single atomic swap only after every row validated.
        machines = staged;
        loadedSuccessfully = true;
        loadGeneration++;
    }

    private static Map<UUID, Record> parseStrict(String text) {
        Object root = newYaml().load(new StringReader(text));
        if (!(root instanceof Map<?, ?> rootMap)) {
            throw new IllegalArgumentException("slot-machines.yml root must be a mapping");
        }
        for (Object key : rootMap.keySet()) {
            if (!"machines".equals(key)) {
                throw new IllegalArgumentException("unknown top-level key: " + key);
            }
        }
        Object machinesRaw = rootMap.get("machines");
        Map<UUID, Record> staged = new ConcurrentHashMap<>();
        if (machinesRaw == null) {
            throw new IllegalArgumentException("machines must be a mapping (canonical empty: machines: {})");
        }
        if (!(machinesRaw instanceof Map<?, ?> machinesMap)) {
            throw new IllegalArgumentException("machines must be a mapping");
        }
        Set<String> seenNormalizedIds = new HashSet<>();
        for (Map.Entry<?, ?> entry : machinesMap.entrySet()) {
            if (!(entry.getKey() instanceof String keyText)) {
                throw new IllegalArgumentException("machine key must be a string uuid");
            }
            UUID id;
            try {
                id = UUID.fromString(keyText.trim());
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("machine key is not a uuid: " + keyText, ex);
            }
            // Patrol P2: UUID textual case variants (e.g. UPPER vs lower) are distinct YAML
            // keys but the same machine. Detect duplicates on the normalized (canonical
            // lower-case) UUID text instead of letting staging.put silently overwrite.
            String normalizedId = id.toString().toLowerCase(Locale.ROOT);
            if (!seenNormalizedIds.add(normalizedId) || staged.containsKey(id)) {
                throw new IllegalArgumentException("duplicate machine uuid (normalized): " + normalizedId);
            }
            if (!(entry.getValue() instanceof Map<?, ?> row)) {
                throw new IllegalArgumentException("machine row must be a mapping: " + keyText);
            }
            staged.put(id, parseRow(id, row));
        }
        return staged;
    }

    private static Yaml newYaml() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        return new Yaml(options);
    }

    private static Record parseRow(UUID id, Map<?, ?> row) {
        for (Object key : row.keySet()) {
            if (!(key instanceof String) || !ROW_KEYS.contains(key)) {
                throw new IllegalArgumentException("unknown machine key: " + key);
            }
        }
        // world-uid (required, UUID)
        Object worldUidRaw = row.get("world-uid");
        if (!(worldUidRaw instanceof String worldUidText) || worldUidText.isBlank()) {
            throw new IllegalArgumentException("world-uid must be a non-empty string uuid");
        }
        UUID worldId;
        try {
            worldId = UUID.fromString(worldUidText.trim());
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("world-uid is not a uuid", ex);
        }
        // world (legacy optional, default "world", non-empty String when present)
        String worldName = "world";
        if (row.containsKey("world")) {
            if (!(row.get("world") instanceof String worldText) || worldText.isBlank()) {
                throw new IllegalArgumentException("world must be a non-empty string");
            }
            worldName = worldText.trim();
        }
        // seat (required raw List of exactly 3 int-frame Numbers)
        if (!(row.get("seat") instanceof List<?> seat) || seat.size() != 3) {
            throw new IllegalArgumentException("seat must be a list of exactly 3 integers");
        }
        int seatX = intFrame(seat.get(0), "seat[0]");
        int seatY = intFrame(seat.get(1), "seat[1]");
        int seatZ = intFrame(seat.get(2), "seat[2]");
        // facing (legacy optional, default "SOUTH", valid BlockFace when present)
        String facing = "SOUTH";
        if (row.containsKey("facing")) {
            if (!(row.get("facing") instanceof String facingText) || facingText.isBlank()) {
                throw new IllegalArgumentException("facing must be a non-empty string");
            }
            String normalized = facingText.trim().toUpperCase(Locale.ROOT);
            try {
                BlockFace.valueOf(normalized);
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("facing is not a valid BlockFace: " + facingText, ex);
            }
            facing = normalized;
        }
        // blocks (required raw List of maps x/y/z int-frame + material non-empty String)
        if (!(row.get("blocks") instanceof List<?> blocksRaw)) {
            throw new IllegalArgumentException("blocks must be a list");
        }
        List<PlacedBlock> blocks = new ArrayList<>(blocksRaw.size());
        for (Object item : blocksRaw) {
            if (!(item instanceof Map<?, ?> blockMap)) {
                throw new IllegalArgumentException("blocks entry must be a mapping");
            }
            for (Object key : blockMap.keySet()) {
                if (!(key instanceof String) || !BLOCK_KEYS.contains(key)) {
                    throw new IllegalArgumentException("unknown block key: " + key);
                }
            }
            int bx = intFrame(blockMap.get("x"), "blocks.x");
            int by = intFrame(blockMap.get("y"), "blocks.y");
            int bz = intFrame(blockMap.get("z"), "blocks.z");
            if (!(blockMap.get("material") instanceof String material) || material.isBlank()) {
                throw new IllegalArgumentException("blocks.material must be a non-empty string");
            }
            blocks.add(
                    new PlacedBlock(
                            bx, by, bz, material.trim().toUpperCase(Locale.ROOT)));
        }
        return new Record(id, worldId, worldName, seatX, seatY, seatZ, facing, List.copyOf(blocks));
    }

    private static int intFrame(Object value, String field) {
        if (!(value instanceof Number number)
                || number instanceof Double
                || number instanceof Float
                || !(number instanceof Byte
                        || number instanceof Short
                        || number instanceof Integer
                        || number instanceof Long)) {
            throw new IllegalArgumentException(field + " must be an integral number");
        }
        long v = number.longValue();
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(field + " out of int range");
        }
        return (int) v;
    }

    /**
     * Persists the live map. Returns {@code true} only when the file was actually replaced;
     * a suppressed (degraded) or failed save returns {@code false} and logs at SEVERE where
     * applicable, so callers never mistake a failed write for success. Mutating entry
     * points ({@link #put}/{@link #remove}) use {@link #saveOrThrow()} internally and roll
     * back + throw on failure.
     */
    public synchronized boolean save() {
        if (!loadedSuccessfully) {
            logger.warning("slot-machines.yml save suppressed: store is not loaded successfully");
            return false;
        }
        try {
            saveOrThrow();
            return true;
        } catch (IOException | RuntimeException ex) {
            logger.log(Level.SEVERE, "slot-machines.yml save failed", ex);
            return false;
        }
    }

    /** YAML double-quoted scalar: escapes quotes, backslashes and control characters. */
    private static String yamlDoubleQuoted(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2);
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20 || c == 0x7F) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private void saveOrThrow() throws IOException {
        StringBuilder out = new StringBuilder();
        if (machines.isEmpty()) {
            out.append("machines: {}\n");
        } else {
            out.append("machines:\n");
            List<Record> records = new ArrayList<>(machines.values());
            records.sort((a, b) -> a.id().toString().compareTo(b.id().toString()));
            for (Record record : records) {
                out.append("  ").append(record.id()).append(":\n");
                out.append("    world-uid: ").append(record.worldId()).append('\n');
                // Patrol P2: world names may contain ": ", '#', quotes or other YAML
                // special characters; always emit a double-quoted scalar so the next
                // strict load round-trips instead of corrupting the file.
                out.append("    world: ")
                        .append(yamlDoubleQuoted(Objects.requireNonNull(record.worldName())))
                        .append('\n');
                out.append("    seat: [")
                        .append(record.seatX())
                        .append(", ")
                        .append(record.seatY())
                        .append(", ")
                        .append(record.seatZ())
                        .append("]\n");
                out.append("    facing: ").append(record.facing()).append('\n');
                if (record.blocks() == null || record.blocks().isEmpty()) {
                    out.append("    blocks: []\n");
                } else {
                    out.append("    blocks:\n");
                    for (PlacedBlock block : record.blocks()) {
                        out.append("      - x: ").append(block.x()).append('\n');
                        out.append("        y: ").append(block.y()).append('\n');
                        out.append("        z: ").append(block.z()).append('\n');
                        out.append("        material: ")
                                .append(
                                        yamlDoubleQuoted(
                                                Objects.requireNonNull(block.material())))
                                .append('\n');
                    }
                }
            }
        }
        Path target = file.toPath();
        Path tmp = target.resolveSibling(file.getName() + ".tmp");
        try {
            Path parent = target.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            // Files.move onto an (empty) directory is platform-dependent: some providers
            // silently delete the directory and succeed. Never let an atomic replace
            // remove a directory; surface it as a save failure instead.
            if (Files.isDirectory(target)) {
                throw new IOException("slot-machines.yml target is a directory: " + target);
            }
            Files.writeString(tmp, out.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicFailure) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            // Surface the failure (callers roll back / return false); clean the tmp file
            // best-effort but never swallow the error itself.
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // best effort
            }
            throw ex;
        }
    }

    static World resolveWorld(Record record) {
        World byId = Bukkit.getWorld(record.worldId());
        if (byId != null) {
            return byId;
        }
        return Bukkit.getWorld(record.worldName());
    }

    static BlockFace facingOf(Record record) {
        try {
            return BlockFace.valueOf(record.facing());
        } catch (IllegalArgumentException ex) {
            return BlockFace.SOUTH;
        }
    }

    static Material materialOf(PlacedBlock block) {
        try {
            return Material.valueOf(block.material());
        } catch (IllegalArgumentException ex) {
            return Material.AIR;
        }
    }
}
