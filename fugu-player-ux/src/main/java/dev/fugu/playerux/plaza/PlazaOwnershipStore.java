package dev.fugu.playerux.plaza;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Dedicated plaza-world ownership proof ({@code plaza-ownership.yml}, schema-version 1) —
 * B-304 Dot R1〜R3. Prevents a same-named unknown world from ever being built on or
 * destroyed: creation is allowed only when both the ownership file and the world
 * directory are absent, and a loaded world is trusted only when name+UID match.
 *
 * <p>Persistence discipline (never the legacy GuideStore fallbacks): a corrupt ownership
 * file is preserved byte-for-byte in place, copied to {@code .corrupt-<epochMs>.bak} and
 * latched with a sibling {@code .halted} file so the halt survives restarts. Writes are
 * single-lock, same-directory {@code .tmp} + {@code FileChannel.force(true)} +
 * {@code ATOMIC_MOVE} (no non-atomic fallback) + immediate strict read-back comparing
 * {@code write-seq}; any failure latches {@code .halted} and clears ownership trust.
 */
public final class PlazaOwnershipStore {

    public enum StartupVerdict { CREATE_NEW_ALLOWED, OWNED_CANDIDATE, HALTED_UNOWNED_OR_CORRUPT }

    public static final int SCHEMA_VERSION = 1;

    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private final Path storePath;
    private final Path haltedPath;
    private final int expectedBlueprintGeneration;
    private final int expectedConfigGeneration;
    private final Logger logger;
    private final Object lock = new Object();

    private volatile boolean verifiedOwned;
    private volatile boolean halted;
    private volatile String worldName;
    private volatile UUID worldUid;
    private volatile int blueprintGeneration;
    private volatile int configGeneration;
    private volatile long writeSeq;
    private volatile Map<String, UUID> ranchSlots = Map.of();

    private record Parsed(String worldName, UUID worldUid, int blueprintGeneration,
            int configGeneration, long writeSeq, Map<String, UUID> ranchSlots) {}

    public PlazaOwnershipStore(JavaPlugin plugin, int expectedBlueprintGeneration,
            int expectedConfigGeneration) {
        this(plugin.getDataFolder().toPath().resolve("plaza-ownership.yml"),
                expectedBlueprintGeneration, expectedConfigGeneration, plugin.getLogger());
    }

    public PlazaOwnershipStore(Path storePath, int expectedBlueprintGeneration,
            int expectedConfigGeneration) {
        this(storePath, expectedBlueprintGeneration, expectedConfigGeneration,
                Logger.getLogger(PlazaOwnershipStore.class.getName()));
    }

    public PlazaOwnershipStore(Path storePath, int expectedBlueprintGeneration,
            int expectedConfigGeneration, Logger logger) {
        this.storePath = storePath;
        this.haltedPath = storePath.resolveSibling(storePath.getFileName() + ".halted");
        this.expectedBlueprintGeneration = expectedBlueprintGeneration;
        this.expectedConfigGeneration = expectedConfigGeneration;
        this.logger = logger;
    }

    /** Convenience: blueprint/config generations default to 1. */
    public PlazaOwnershipStore(Path storePath) {
        this(storePath, PlazaBlueprint.BLUEPRINT_GENERATION, 1);
    }

    public Path storePath() {
        return storePath;
    }

    public Path haltedPath() {
        return haltedPath;
    }

    public boolean isVerifiedOwned() {
        return verifiedOwned && !isHalted();
    }

    public boolean isHalted() {
        return halted || Files.exists(haltedPath);
    }

    public String worldName() {
        return worldName;
    }

    public Optional<UUID> worldUid() {
        return Optional.ofNullable(worldUid);
    }

    public long writeSeq() {
        return writeSeq;
    }

    public Optional<UUID> ranchSlot(String slotId) {
        if (slotId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(ranchSlots.get(slotId));
    }

    public Map<String, UUID> ranchSlots() {
        return ranchSlots;
    }

    /**
     * Pre-load gate. Unknown same-named world directories halt WITHOUT writing
     * {@code .halted} and without touching the world at all; corrupt ownership files are
     * preserved in place, copied aside and latched halted.
     */
    public StartupVerdict inspectBeforeWorldLoad(boolean worldDirectoryExists) {
        synchronized (lock) {
            verifiedOwned = false;
            if (Files.exists(haltedPath)) {
                halted = true;
                return StartupVerdict.HALTED_UNOWNED_OR_CORRUPT;
            }
            if (!Files.exists(storePath)) {
                if (worldDirectoryExists) {
                    // Unknown pre-existing same-named world: never touch it, never latch
                    // over it — this verdict is reproduced on every restart by the same
                    // absent-file/present-directory condition.
                    halted = true;
                    resetParsed();
                    return StartupVerdict.HALTED_UNOWNED_OR_CORRUPT;
                }
                halted = false;
                resetParsed();
                return StartupVerdict.CREATE_NEW_ALLOWED;
            }
            Parsed parsed;
            try {
                parsed = parseStrict(Files.readString(storePath, StandardCharsets.UTF_8));
            } catch (Exception ex) {
                logger.log(Level.WARNING, "Corrupt plaza-ownership.yml; preserving original", ex);
                backupCorruptCopy();
                latchHalted("corrupt plaza-ownership.yml");
                resetParsed();
                return StartupVerdict.HALTED_UNOWNED_OR_CORRUPT;
            }
            halted = false;
            commit(parsed);
            return StartupVerdict.OWNED_CANDIDATE;
        }
    }

    /** UID/name must match the recorded proof exactly; any mismatch latches {@code .halted}. */
    public boolean verifyLoadedWorld(String actualName, UUID actualUid) {
        synchronized (lock) {
            if (halted || Files.exists(haltedPath)) {
                verifiedOwned = false;
                return false;
            }
            if (actualName == null || actualUid == null || worldUid == null
                    || !actualName.equals(worldName) || !actualUid.equals(worldUid)) {
                verifiedOwned = false;
                latchHalted("loaded world identity mismatch");
                return false;
            }
            verifiedOwned = true;
            return true;
        }
    }

    /**
     * Records a just-created plaza world atomically (temp file + fsync + ATOMIC_MOVE +
     * strict read-back write-seq check). Refuses when halted or when a different
     * ownership record already exists.
     */
    public boolean recordNewlyCreatedWorld(String name, UUID uid, int blueprintGen, int configGen) {
        synchronized (lock) {
            if (halted || Files.exists(haltedPath)) {
                return false;
            }
            if (name == null || name.isBlank() || uid == null
                    || blueprintGen != expectedBlueprintGeneration
                    || configGen != expectedConfigGeneration) {
                logger.warning("Refusing to record plaza ownership with invalid identity/generations");
                return false;
            }
            if (worldUid != null) {
                if (name.equals(worldName) && uid.equals(worldUid)) {
                    return true;
                }
                latchHalted("second ownership record for a different world refused");
                return false;
            }
            long nextSeq = writeSeq + 1;
            String content = buildYaml(name, uid, blueprintGen, configGen, nextSeq, ranchSlots);
            try {
                Parsed parsed = writeAtomicallyAndVerify(content, nextSeq);
                commit(parsed);
                verifiedOwned = true;
                return true;
            } catch (Exception ex) {
                logger.log(Level.SEVERE, "Failed to persist plaza ownership proof", ex);
                verifiedOwned = false;
                latchHalted("ownership write failed");
                return false;
            }
        }
    }

    /**
     * Atomically tracks one ranch slot's entity UUID (single lock, ATOMIC_MOVE,
     * read-back verified). A {@code null} UUID clears the slot. Requires a verified
     * owned world; refused (without any write) while halted/unverified.
     */
    public boolean updateRanchSlot(String slotId, UUID entityUuid) {
        synchronized (lock) {
            if (halted || Files.exists(haltedPath) || !verifiedOwned || worldUid == null) {
                return false;
            }
            if (slotId == null || slotId.isBlank()) {
                return false;
            }
            Map<String, UUID> candidate = new LinkedHashMap<>(ranchSlots);
            if (entityUuid == null) {
                candidate.remove(slotId);
            } else {
                candidate.put(slotId, entityUuid);
            }
            if (candidate.equals(ranchSlots)) {
                return true;
            }
            long nextSeq = writeSeq + 1;
            String content = buildYaml(worldName, worldUid, blueprintGeneration,
                    configGeneration, nextSeq, candidate);
            try {
                Parsed parsed = writeAtomicallyAndVerify(content, nextSeq);
                commit(parsed);
                verifiedOwned = true;
                return true;
            } catch (Exception ex) {
                logger.log(Level.SEVERE, "Failed to persist ranch slot " + slotId, ex);
                verifiedOwned = false;
                latchHalted("ranch slot write failed");
                return false;
            }
        }
    }

    // ------------------------------------------------------------------ internals

    private void resetParsed() {
        worldName = null;
        worldUid = null;
        blueprintGeneration = 0;
        configGeneration = 0;
        writeSeq = 0L;
        ranchSlots = Map.of();
    }

    private void commit(Parsed parsed) {
        worldName = parsed.worldName();
        worldUid = parsed.worldUid();
        blueprintGeneration = parsed.blueprintGeneration();
        configGeneration = parsed.configGeneration();
        writeSeq = parsed.writeSeq();
        ranchSlots = Map.copyOf(parsed.ranchSlots());
    }

    private String buildYaml(String name, UUID uid, int blueprintGen, int configGen,
            long seq, Map<String, UUID> slots) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("schema-version", SCHEMA_VERSION);
        yaml.set("world-name", name);
        yaml.set("world-uid", uid.toString());
        yaml.set("blueprint-generation", blueprintGen);
        yaml.set("config-generation", configGen);
        yaml.set("write-seq", seq);
        for (Map.Entry<String, UUID> entry : slots.entrySet()) {
            yaml.set("ranch-slots." + entry.getKey(), entry.getValue().toString());
        }
        return yaml.saveToString();
    }

    private Parsed writeAtomicallyAndVerify(String content, long expectedSeq) throws IOException {
        Path parent = storePath.getParent();
        if (parent != null && !Files.exists(parent)) {
            Files.createDirectories(parent);
        }
        Path tmp = storePath.resolveSibling(storePath.getFileName() + ".tmp");
        try {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream fos = new FileOutputStream(tmp.toFile());
                    FileChannel channel = fos.getChannel()) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            Files.move(tmp, storePath,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            deleteQuietly(tmp);
            throw new IOException("ATOMIC_MOVE not supported for plaza-ownership.yml", ex);
        } catch (IOException | RuntimeException ex) {
            deleteQuietly(tmp);
            throw ex;
        }
        Parsed parsed = parseStrict(Files.readString(storePath, StandardCharsets.UTF_8));
        if (parsed.writeSeq() != expectedSeq) {
            throw new IOException("plaza-ownership.yml read-back write-seq mismatch: expected "
                    + expectedSeq + " but read " + parsed.writeSeq());
        }
        return parsed;
    }

    private Parsed parseStrict(String content) {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(content);
        } catch (Exception ex) {
            throw new IllegalArgumentException("unparseable plaza-ownership.yml", ex);
        }
        long schema = requireIntegral(yaml, "schema-version");
        if (schema != SCHEMA_VERSION) {
            throw new IllegalArgumentException("plaza-ownership schema-version != 1: " + schema);
        }
        Object nameValue = yaml.get("world-name");
        if (!(nameValue instanceof String name) || name.isBlank()) {
            throw new IllegalArgumentException("plaza-ownership world-name missing/invalid");
        }
        UUID uid = requireCanonicalUuid(yaml.get("world-uid"), "world-uid");
        long blueprint = requireIntegral(yaml, "blueprint-generation");
        if (blueprint != expectedBlueprintGeneration) {
            throw new IllegalArgumentException(
                    "plaza-ownership blueprint-generation mismatch: " + blueprint);
        }
        long config = requireIntegral(yaml, "config-generation");
        if (config != expectedConfigGeneration) {
            throw new IllegalArgumentException(
                    "plaza-ownership config-generation mismatch: " + config);
        }
        long seq = requireIntegral(yaml, "write-seq");
        if (seq < 1) {
            throw new IllegalArgumentException("plaza-ownership write-seq < 1: " + seq);
        }
        Map<String, UUID> slots = new LinkedHashMap<>();
        if (yaml.isSet("ranch-slots")) {
            ConfigurationSection section = yaml.getConfigurationSection("ranch-slots");
            if (section == null) {
                throw new IllegalArgumentException("plaza-ownership ranch-slots is not a section");
            }
            for (String slotId : section.getKeys(false)) {
                if (slotId.isBlank()) {
                    throw new IllegalArgumentException("ranch slot id is blank");
                }
                slots.put(slotId, requireCanonicalUuid(section.get(slotId), "ranch-slots." + slotId));
            }
        }
        return new Parsed(name, uid, (int) blueprint, (int) config, seq, Map.copyOf(slots));
    }

    private void backupCorruptCopy() {
        if (!Files.exists(storePath)) {
            return;
        }
        Path backup = storePath.resolveSibling(
                storePath.getFileName() + ".corrupt-" + System.currentTimeMillis() + ".bak");
        try {
            Files.copy(storePath, backup, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            logger.log(Level.WARNING, "Failed to back up corrupt plaza-ownership.yml", ex);
        }
    }

    private void latchHalted(String reason) {
        halted = true;
        verifiedOwned = false;
        try {
            Path parent = haltedPath.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            Files.writeString(haltedPath,
                    reason + "\n" + System.currentTimeMillis() + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
        } catch (IOException ex) {
            logger.log(Level.SEVERE, "Failed to write plaza-ownership .halted latch", ex);
        }
    }

    private static void deleteQuietly(Path tmp) {
        try {
            Files.deleteIfExists(tmp);
        } catch (IOException ignored) {
            // Best-effort temp cleanup; the latch/outcome already reflects the failure.
        }
    }

    static long requireIntegral(ConfigurationSection section, String path) {
        Object value = section.get(path);
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException(path + " missing or not a number: " + value);
        }
        return integralValue(number, path);
    }

    static long integralValue(Number number, String path) {
        if (number instanceof Double || number instanceof Float) {
            double d = number.doubleValue();
            if (!Double.isFinite(d) || d != Math.rint(d) || d < Long.MIN_VALUE || d > Long.MAX_VALUE) {
                throw new IllegalArgumentException(path + " is not an integral number: " + d);
            }
            return (long) d;
        }
        return number.longValue();
    }

    static UUID requireCanonicalUuid(Object value, String path) {
        if (!(value instanceof String text) || !CANONICAL_UUID.matcher(text).matches()) {
            throw new IllegalArgumentException(path + " is not a canonical UUID: " + value);
        }
        return UUID.fromString(text);
    }

    static UUID parseCanonicalUuidOrNull(String text) {
        if (text == null || !CANONICAL_UUID.matcher(text).matches()) {
            return null;
        }
        return UUID.fromString(text);
    }
}
