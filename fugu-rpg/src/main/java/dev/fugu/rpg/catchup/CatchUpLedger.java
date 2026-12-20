package dev.fugu.rpg.catchup;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * B-305 strict store for {@code catch-up.yml} (root {@code <uuid>: <long>}).
 *
 * <p>Base mob XP credited at death, so ignoring orbs still closes the gap. See {@code
 * LifetimeXpStore} for the shared strict-load/preservation/atomic-save contract: absent file
 * loads healthy, non-regular/duplicate/non-UUID/non-integer/negative/blank content degrades the
 * store without touching the running map, a non-overwriting {@code .corrupt-<epochMillis>}
 * preservation copy is made for a corrupt regular file, {@code {}} is the canonical empty form,
 * and saves are suppressed while degraded.
 */
public final class CatchUpLedger {
    private final Path file;
    private final Logger logger;
    /** Guarded by {@code synchronized} methods; swapped atomically on successful load. */
    private Map<UUID, Long> killXp = new LinkedHashMap<>();
    private volatile boolean loadedSuccessfully = false;
    private volatile long loadGeneration = 0L;
    private volatile boolean loadAttempted = false;

    public CatchUpLedger(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
    }

    public synchronized boolean isLoadedSuccessfully() {
        return loadedSuccessfully;
    }

    public synchronized long loadGeneration() {
        return loadGeneration;
    }

    public synchronized boolean isLoaded() {
        return loadedSuccessfully;
    }

    public synchronized boolean isDegraded() {
        return loadAttempted && !loadedSuccessfully;
    }

    /**
     * Fail-closed transition to protection mode: subsequent mutations/saves are suppressed until
     * an explicit successful {@code load()}.
     */
    public synchronized void markDegraded(String reason) {
        loadedSuccessfully = false;
        loadGeneration = 0L;
        loadAttempted = true;
        if (logger != null) {
            logger.severe("catch-up.yml marked degraded (protection mode): " + reason);
        }
    }

    static boolean isAbsentNoFollow(Path path) {
        return path != null
                && !Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                && !Files.isSymbolicLink(path);
    }

    static boolean isRegularFileNoFollow(Path path) {
        return path != null && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
    }

    public synchronized boolean known(UUID id) {
        return id != null && killXp.containsKey(id);
    }

    public synchronized long get(UUID id) {
        return id == null ? 0L : killXp.getOrDefault(id, 0L);
    }

    public synchronized boolean ensureHealthy() {
        ensureLoaded();
        return loadedSuccessfully;
    }

    private void ensureLoaded() {
        if (!loadAttempted) {
            load();
        }
    }

    public synchronized void load() {
        loadAttempted = true;
        Map<UUID, Long> staging = new LinkedHashMap<>();
        try {
            if (isAbsentNoFollow(file)) {
                killXp = staging;
                loadedSuccessfully = true;
                loadGeneration++;
                return;
            }
            if (!isRegularFileNoFollow(file)) {
                throw new IllegalArgumentException(
                        "catch-up.yml is not a regular file (directory/symlink rejected)");
            }
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            if (raw.isEmpty() || raw.isBlank()) {
                throw new IllegalArgumentException("catch-up.yml is empty or blank");
            }
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            Object parsed;
            try {
                parsed = new Yaml(options).load(raw);
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException(
                        "YAML parse failed (duplicate keys rejected): " + ex.getMessage(), ex);
            }
            if (parsed == null) {
                throw new IllegalArgumentException("catch-up.yml root is empty");
            }
            if (!(parsed instanceof Map<?, ?> rawMap)) {
                throw new IllegalArgumentException("catch-up.yml root must be a mapping");
            }
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException(
                            "catch-up.yml key must be a string: " + entry.getKey());
                }
                UUID id;
                try {
                    id = UUID.fromString(key);
                } catch (IllegalArgumentException ex) {
                    throw new IllegalArgumentException("invalid uuid key: " + key, ex);
                }
                if (staging.containsKey(id)) {
                    throw new IllegalArgumentException(
                            "duplicate uuid key (case-insensitive): " + key);
                }
                Object value = entry.getValue();
                if (!(value instanceof Byte
                        || value instanceof Short
                        || value instanceof Integer
                        || value instanceof Long)) {
                    throw new IllegalArgumentException(
                            "catch-up.yml value must be an integer for key: " + key);
                }
                long longValue = ((Number) value).longValue();
                if (longValue < 0L) {
                    throw new IllegalArgumentException(
                            "catch-up.yml value must be >= 0 for key: " + key);
                }
                staging.put(id, longValue);
            }
        } catch (Exception ex) {
            loadedSuccessfully = false;
            loadGeneration = 0L;
            if (logger != null) {
                logger.log(
                        Level.WARNING,
                        "catch-up.yml strict load failed (store degraded, writes suppressed): "
                                + ex.getMessage());
            }
            preserveCorruptCopy();
            return;
        }
        killXp = staging;
        loadedSuccessfully = true;
        loadGeneration++;
    }

    /**
     * Non-overwriting preservation copy of an existing regular file. The original is never moved
     * or modified, and no copy is made for a directory/symlink/other non-regular path.
     */
    private void preserveCorruptCopy() {
        preserveCorruptCopy(System.currentTimeMillis());
    }

    void preserveCorruptCopy(long epochMillis) {
        try {
            if (file == null || !isRegularFileNoFollow(file)) {
                return;
            }
            byte[] original = Files.readAllBytes(file);
            String baseName = file.getFileName().toString() + ".corrupt-" + epochMillis;
            Path candidate = file.resolveSibling(baseName);
            int suffix = 0;
            while (true) {
                try (FileChannel channel =
                        FileChannel.open(
                                candidate,
                                StandardOpenOption.CREATE_NEW,
                                StandardOpenOption.WRITE)) {
                    ByteBuffer buffer = ByteBuffer.wrap(original);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    channel.force(true);
                } catch (FileAlreadyExistsException exists) {
                    suffix++;
                    candidate = file.resolveSibling(baseName + "-" + suffix);
                    continue;
                }
                break;
            }
            byte[] readBack = Files.readAllBytes(candidate);
            if (!Arrays.equals(original, readBack)) {
                if (logger != null) {
                    logger.warning(
                            "catch-up.yml preservation copy verification mismatch: " + candidate);
                }
            }
        } catch (IOException | RuntimeException ex) {
            if (logger != null) {
                logger.log(
                        Level.WARNING,
                        "catch-up.yml preservation copy failed (store remains degraded): "
                                + ex.getMessage());
            }
        }
    }

    public synchronized long add(UUID id, long delta) {
        if (id == null || delta <= 0) {
            return get(id);
        }
        ensureLoaded();
        if (!loadedSuccessfully) {
            return get(id);
        }
        long current = killXp.getOrDefault(id, 0L);
        long next;
        try {
            next = Math.addExact(current, delta);
        } catch (ArithmeticException overflow) {
            next = Long.MAX_VALUE;
        }
        killXp.put(id, next);
        return next;
    }

    public synchronized void set(UUID id, long value) {
        if (id == null) {
            return;
        }
        ensureLoaded();
        if (!loadedSuccessfully) {
            return;
        }
        killXp.put(id, Math.max(0L, value));
    }

    /** Removes an entry (used for complete rollback to a previously-absent state). */
    public synchronized boolean remove(UUID id) {
        if (id == null) {
            return false;
        }
        ensureLoaded();
        if (!loadedSuccessfully) {
            return false;
        }
        return killXp.remove(id) != null;
    }

    public synchronized boolean trySave() {
        ensureLoaded();
        if (!loadedSuccessfully || loadGeneration <= 0L) {
            if (logger != null) {
                logger.warning(
                        "catch-up.yml save suppressed: store degraded (strict load failed)");
            }
            return false;
        }
        long expectedGen = loadGeneration;
        byte[] bytes;
        if (killXp.isEmpty()) {
            bytes = "{}\n".getBytes(StandardCharsets.UTF_8);
        } else {
            YamlConfiguration yaml = new YamlConfiguration();
            for (Map.Entry<UUID, Long> e : killXp.entrySet()) {
                yaml.set(e.getKey().toString(), e.getValue());
            }
            String text = yaml.saveToString();
            if (text == null || text.isBlank()) {
                if (logger != null) {
                    logger.warning("catch-up.yml save failed: serialized output is empty");
                }
                return false;
            }
            bytes = text.getBytes(StandardCharsets.UTF_8);
        }
        if (bytes.length == 0) {
            if (logger != null) {
                logger.warning("catch-up.yml save failed: serialized output is empty");
            }
            return false;
        }
        Path tmp = null;
        boolean tmpCreated = false;
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            String tmpName =
                    file.getFileName().toString()
                            + "."
                            + UUID.randomUUID().toString().substring(0, 8)
                            + ".tmp";
            tmp = file.resolveSibling(tmpName);
            try (FileChannel channel =
                    FileChannel.open(
                            tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                tmpCreated = true;
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            if (!loadedSuccessfully || loadGeneration != expectedGen) {
                if (logger != null) {
                    logger.warning(
                            "catch-up.yml save aborted: load generation changed during save");
                }
                return false;
            }
            Files.move(
                    tmp,
                    file,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            byte[] readBack = Files.readAllBytes(file);
            if (!Arrays.equals(readBack, bytes)) {
                markDegraded("catch-up.yml save failed: read-back verification mismatch");
                return false;
            }
            return true;
        } catch (IOException ex) {
            if (logger != null) {
                logger.log(Level.WARNING, "catch-up.yml save failed", ex);
            }
            return false;
        } finally {
            if (tmpCreated) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // best-effort cleanup
                }
            }
        }
    }

    public synchronized void save() {
        trySave();
    }

    public synchronized boolean tryAddAndSave(UUID id, long delta) {
        if (id == null || delta <= 0) {
            return false;
        }
        if (!ensureHealthy()) {
            return false;
        }
        boolean existed = killXp.containsKey(id);
        long oldValue = killXp.getOrDefault(id, 0L);
        long current = killXp.getOrDefault(id, 0L);
        long next;
        try {
            next = Math.addExact(current, delta);
        } catch (ArithmeticException overflow) {
            next = Long.MAX_VALUE;
        }
        killXp.put(id, next);
        if (!trySave()) {
            if (existed) {
                killXp.put(id, oldValue);
            } else {
                killXp.remove(id);
            }
            return false;
        }
        return true;
    }

    public synchronized boolean trySetAndSave(UUID id, long value) {
        if (id == null) {
            return false;
        }
        if (!ensureHealthy()) {
            return false;
        }
        boolean existed = killXp.containsKey(id);
        long oldValue = killXp.getOrDefault(id, 0L);
        killXp.put(id, Math.max(0L, value));
        if (!trySave()) {
            if (existed) {
                killXp.put(id, oldValue);
            } else {
                killXp.remove(id);
            }
            return false;
        }
        return true;
    }
}
