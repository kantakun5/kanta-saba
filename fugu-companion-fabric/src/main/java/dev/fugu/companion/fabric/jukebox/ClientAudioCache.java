package dev.fugu.companion.fabric.jukebox;

import dev.fugu.jukebox.core.security.JukeboxToken;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Disk-backed LRU cache for Jukebox audio (.ogg) and cover (.png) assets.
 * Enforces strict 64-hex SHA-256 keys, atomic file commits, and a bounded byte quota (default 512 MB).
 */
public final class ClientAudioCache {
    public static final long DEFAULT_MAX_BYTES = 512L * 1024L * 1024L;
    public static final String CACHE_DIR_NAME = "fugu-jukebox-cache";

    private final Path rootDir;
    private final Path audioDir;
    private final Path coverDir;
    private final Path tempDir;
    private final long maxBytes;
    private final Object lock = new Object();
    private final AtomicLong accessClock = new AtomicLong(0L);
    private final Map<Path, Long> accessOrder = new ConcurrentHashMap<>();

    public ClientAudioCache(Path cacheRootDir) {
        this(cacheRootDir, DEFAULT_MAX_BYTES);
    }

    public ClientAudioCache(Path cacheRootDir, long maxBytes) {
        Objects.requireNonNull(cacheRootDir, "cacheRootDir");
        if (maxBytes <= 0L) {
            throw new IllegalArgumentException("maxBytes must be > 0: " + maxBytes);
        }
        this.rootDir = cacheRootDir.toAbsolutePath().normalize();
        this.audioDir = this.rootDir.resolve("audio");
        this.coverDir = this.rootDir.resolve("covers");
        this.tempDir = this.rootDir.resolve("tmp");
        this.maxBytes = maxBytes;
    }

    public static ClientAudioCache forGameDir(Path gameDir) {
        Path base = gameDir == null ? Path.of(".") : gameDir;
        return new ClientAudioCache(base.resolve(CACHE_DIR_NAME), DEFAULT_MAX_BYTES);
    }

    public Path rootDir() {
        return rootDir;
    }

    public long maxBytes() {
        return maxBytes;
    }

    public static String validateHash(String hash) {
        if (!JukeboxToken.isValidSha256Hex(hash)) {
            throw new IllegalArgumentException("Invalid 64-hex cache key");
        }
        return hash;
    }

    public boolean hasAudio(String hash) {
        if (!JukeboxToken.isValidSha256Hex(hash)) {
            return false;
        }
        Path p = audioPath(hash);
        try {
            return Files.isRegularFile(p) && Files.size(p) > 0L;
        } catch (IOException ex) {
            return false;
        }
    }

    public Optional<Path> getAudioPath(String hash) {
        validateHash(hash);
        synchronized (lock) {
            Path p = audioPath(hash);
            try {
                if (Files.isRegularFile(p) && Files.size(p) > 0L) {
                    touchLru(p);
                    return Optional.of(p);
                }
            } catch (IOException ignored) {
                return Optional.empty();
            }
            return Optional.empty();
        }
    }

    public Optional<byte[]> getAudioBytes(String hash) {
        Optional<Path> path = getAudioPath(hash);
        if (path.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readAllBytes(path.get()));
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    public Path putAudio(String hash, byte[] bytes) throws IOException {
        validateHash(hash);
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length == 0) {
            throw new IllegalArgumentException("Cannot cache empty audio payload");
        }
        ensureDirectories();
        Path tmp = createTempFile("audio-" + hash.substring(0, 12));
        try {
            Files.write(tmp, bytes);
            return commitTempAudio(hash, tmp);
        } catch (IOException | RuntimeException ex) {
            Files.deleteIfExists(tmp);
            throw ex;
        }
    }

    public Path commitTempAudio(String hash, Path tempFile) throws IOException {
        validateHash(hash);
        Objects.requireNonNull(tempFile, "tempFile");
        if (!Files.isRegularFile(tempFile) || Files.size(tempFile) <= 0L) {
            throw new IOException("Temp audio file is missing or empty");
        }
        synchronized (lock) {
            ensureDirectories();
            Path target = audioPath(hash);
            atomicMove(tempFile, target);
            touchLru(target);
            evictIfNeeded(target);
            return target;
        }
    }

    public boolean hasCover(String hash) {
        if (!JukeboxToken.isValidSha256Hex(hash)) {
            return false;
        }
        Path p = coverPath(hash);
        try {
            return Files.isRegularFile(p) && Files.size(p) > 0L;
        } catch (IOException ex) {
            return false;
        }
    }

    public Optional<byte[]> getCoverBytes(String hash) {
        validateHash(hash);
        synchronized (lock) {
            Path p = coverPath(hash);
            try {
                if (Files.isRegularFile(p) && Files.size(p) > 0L) {
                    touchLru(p);
                    return Optional.of(Files.readAllBytes(p));
                }
            } catch (IOException ignored) {
                return Optional.empty();
            }
            return Optional.empty();
        }
    }

    public Path putCover(String hash, byte[] pngBytes) throws IOException {
        validateHash(hash);
        Objects.requireNonNull(pngBytes, "pngBytes");
        if (pngBytes.length == 0) {
            throw new IllegalArgumentException("Cannot cache empty cover payload");
        }
        ensureDirectories();
        Path tmp = createTempFile("cover-" + hash.substring(0, 12));
        try {
            Files.write(tmp, pngBytes);
            synchronized (lock) {
                Path target = coverPath(hash);
                atomicMove(tmp, target);
                touchLru(target);
                evictIfNeeded(target);
                return target;
            }
        } catch (IOException | RuntimeException ex) {
            Files.deleteIfExists(tmp);
            throw ex;
        }
    }

    public Path createTempFile(String prefix) throws IOException {
        ensureDirectories();
        String safePrefix = prefix == null ? "tmp" : prefix.replaceAll("[^a-zA-Z0-9_-]", "");
        if (safePrefix.isEmpty()) {
            safePrefix = "tmp";
        }
        return tempDir.resolve(safePrefix + "-" + UUID.randomUUID() + ".part");
    }

    public void cleanupStaleTempFiles() {
        synchronized (lock) {
            if (!Files.isDirectory(tempDir)) {
                return;
            }
            try (Stream<Path> stream = Files.list(tempDir)) {
                for (Path p : stream.toList()) {
                    if (Files.isRegularFile(p)) {
                        Files.deleteIfExists(p);
                    }
                }
            } catch (IOException ignored) {
            }
        }
    }

    public long totalBytes() {
        synchronized (lock) {
            long total = 0L;
            for (CacheEntry entry : listEntries()) {
                total += entry.size;
            }
            return total;
        }
    }

    public void clear() {
        synchronized (lock) {
            accessOrder.clear();
            deleteRegularFilesIn(audioDir);
            deleteRegularFilesIn(coverDir);
            deleteRegularFilesIn(tempDir);
        }
    }

    private Path audioPath(String hash) {
        Path p = audioDir.resolve(hash + ".ogg").normalize();
        if (!p.startsWith(audioDir)) {
            throw new IllegalArgumentException("Path escapes audio cache dir");
        }
        return p;
    }

    private Path coverPath(String hash) {
        Path p = coverDir.resolve(hash + ".png").normalize();
        if (!p.startsWith(coverDir)) {
            throw new IllegalArgumentException("Path escapes cover cache dir");
        }
        return p;
    }

    private void ensureDirectories() throws IOException {
        Files.createDirectories(audioDir);
        Files.createDirectories(coverDir);
        Files.createDirectories(tempDir);
    }

    private void touchLru(Path path) {
        accessOrder.put(path, accessClock.incrementAndGet());
        try {
            Files.setLastModifiedTime(path, FileTime.from(Instant.now()));
        } catch (IOException ignored) {
        }
    }

    private void evictIfNeeded(Path protectedPath) {
        List<CacheEntry> entries = listEntries();
        long total = 0L;
        for (CacheEntry e : entries) {
            total += e.size;
        }
        if (total <= maxBytes) {
            return;
        }
        entries.sort(Comparator.comparingLong((CacheEntry e) -> e.orderKey).thenComparingLong(e -> e.mtimeMs));
        for (CacheEntry entry : entries) {
            if (total <= maxBytes) {
                break;
            }
            if (entry.path.equals(protectedPath)) {
                continue;
            }
            try {
                if (Files.deleteIfExists(entry.path)) {
                    accessOrder.remove(entry.path);
                    total -= entry.size;
                }
            } catch (IOException ignored) {
            }
        }
    }

    private List<CacheEntry> listEntries() {
        List<CacheEntry> out = new ArrayList<>();
        collectEntries(audioDir, out);
        collectEntries(coverDir, out);
        return out;
    }

    private void collectEntries(Path dir, List<CacheEntry> out) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : stream.toList()) {
                if (!Files.isRegularFile(p)) {
                    continue;
                }
                try {
                    long size = Files.size(p);
                    long mtime = Files.getLastModifiedTime(p).toMillis();
                    long seq = accessOrder.getOrDefault(p, Long.MIN_VALUE + Math.max(0L, mtime));
                    out.add(new CacheEntry(p, size, mtime, seq));
                } catch (IOException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static void atomicMove(Path src, Path dst) throws IOException {
        try {
            Files.move(src, dst, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteRegularFilesIn(Path dir) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path p : stream.toList()) {
                if (Files.isRegularFile(p)) {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    private record CacheEntry(Path path, long size, long mtimeMs, long orderKey) {}
}
