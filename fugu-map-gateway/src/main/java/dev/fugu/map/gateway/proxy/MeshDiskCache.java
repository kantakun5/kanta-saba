package dev.fugu.map.gateway.proxy;

import dev.fugu.map.core.mesh.MapMesh3DCodec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bounded (default 2 GiB) atomic LRU disk cache for FM3D section meshes under
 * {@code map-gateway/cache/meshes/}.
 */
public final class MeshDiskCache {
    private static final Logger LOG = LoggerFactory.getLogger(MeshDiskCache.class);
    public static final long DEFAULT_MAX_BYTES = 2L * 1024L * 1024L * 1024L;
    private static final Pattern SAFE_WORLD_NAME = Pattern.compile("^[a-zA-Z0-9_-]{1,64}$");
    private static final Pattern MESH_FILE_NAME = Pattern.compile("^(-?\\d+)_(-?\\d+)_(-?\\d+)\\.fm3d$");

    public record MeshEntry(
            String world,
            int chunkX,
            int sectionY,
            int chunkZ,
            int sectionRev,
            long sizeBytes,
            long lastAccessMs,
            byte[] fm3dBytes) {
        public MeshEntry {
            fm3dBytes = fm3dBytes == null ? null : fm3dBytes.clone();
        }

        public MeshEntry(
                String world, int chunkX, int sectionY, int chunkZ,
                int sectionRev, long sizeBytes, long lastAccessMs) {
            this(world, chunkX, sectionY, chunkZ, sectionRev, sizeBytes, lastAccessMs, null);
        }

        @Override
        public byte[] fm3dBytes() {
            return fm3dBytes == null ? null : fm3dBytes.clone();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof MeshEntry other)) {
                return false;
            }
            return chunkX == other.chunkX && sectionY == other.sectionY && chunkZ == other.chunkZ
                    && sectionRev == other.sectionRev && sizeBytes == other.sizeBytes
                    && lastAccessMs == other.lastAccessMs && Objects.equals(world, other.world)
                    && Arrays.equals(fm3dBytes, other.fm3dBytes);
        }

        @Override
        public int hashCode() {
            int h = Objects.hash(world, chunkX, sectionY, chunkZ, sectionRev, sizeBytes, lastAccessMs);
            return 31 * h + Arrays.hashCode(fm3dBytes);
        }
    }

    private record MeshKey(String world, int chunkX, int sectionY, int chunkZ) {
    }

    private static final class CacheRecord {
        final Path path;
        volatile int sectionRev;
        volatile long sizeBytes;
        volatile long lastAccessMs;
        volatile long accessOrder;

        CacheRecord(Path path, int sectionRev, long sizeBytes, long lastAccessMs, long accessOrder) {
            this.path = path;
            this.sectionRev = sectionRev;
            this.sizeBytes = sizeBytes;
            this.lastAccessMs = lastAccessMs;
            this.accessOrder = accessOrder;
        }
    }

    private final Path rootDir;
    private final long maxBytes;
    private final LongSupplier clockMs;
    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();
    private final AtomicLong accessSeq = new AtomicLong(0L);
    private final Map<MeshKey, CacheRecord> entries = new HashMap<>(64);
    private long totalBytes;

    public MeshDiskCache(Path rootDir) {
        this(rootDir, DEFAULT_MAX_BYTES, System::currentTimeMillis);
    }

    public MeshDiskCache(Path rootDir, long maxBytes) {
        this(rootDir, maxBytes, System::currentTimeMillis);
    }

    public MeshDiskCache(Path rootDir, long maxBytes, LongSupplier clockMs) {
        if (maxBytes < 0L) {
            throw new IllegalArgumentException("maxBytes must be >= 0: " + maxBytes);
        }
        this.rootDir = Objects.requireNonNull(rootDir, "rootDir").toAbsolutePath().normalize();
        this.maxBytes = maxBytes == 0L ? DEFAULT_MAX_BYTES : maxBytes;
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
        try {
            Files.createDirectories(this.rootDir);
            reloadExisting();
        } catch (IOException ex) {
            throw new UncheckedIOException("failed to initialize MeshDiskCache: " + this.rootDir, ex);
        }
    }

    public void put(String world, int cx, int sy, int cz, int rev, byte[] fm3dBytes) {
        String safeWorld = validateWorldName(world);
        Objects.requireNonNull(fm3dBytes, "fm3dBytes");
        if (fm3dBytes.length == 0) {
            throw new IllegalArgumentException("fm3dBytes must not be empty");
        }
        if (rev < 0) {
            throw new IllegalArgumentException("rev must be >= 0: " + rev);
        }
        if (fm3dBytes.length > maxBytes) {
            throw new IllegalArgumentException("single mesh exceeds cache maxBytes: " + fm3dBytes.length);
        }

        Path worldDir = resolveWorldDir(safeWorld);
        Path target = resolveMeshFile(worldDir, cx, sy, cz);
        Path tmp = worldDir.resolve(cx + "_" + sy + "_" + cz + ".fm3d.tmp." + UUID.randomUUID());
        try {
            Files.createDirectories(worldDir);
            Files.write(tmp, fm3dBytes);
        } catch (IOException ex) {
            deleteTmpQuietly(tmp);
            throw new UncheckedIOException("failed to write temp mesh cache entry", ex);
        }

        MeshKey key = new MeshKey(safeWorld, cx, sy, cz);
        rwLock.writeLock().lock();
        try {
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            long now = clockMs.getAsLong();
            long seq = accessSeq.incrementAndGet();
            CacheRecord existing = entries.get(key);
            if (existing != null) {
                totalBytes -= existing.sizeBytes;
                existing.sectionRev = rev;
                existing.sizeBytes = fm3dBytes.length;
                existing.lastAccessMs = now;
                existing.accessOrder = seq;
            } else {
                entries.put(key, new CacheRecord(target, rev, fm3dBytes.length, now, seq));
            }
            totalBytes += fm3dBytes.length;
            evictIfNeededLocked();
        } catch (IOException ex) {
            throw new UncheckedIOException("failed to commit mesh cache entry", ex);
        } finally {
            rwLock.writeLock().unlock();
            deleteTmpQuietly(tmp);
        }
    }

    public Optional<byte[]> get(String world, int cx, int sy, int cz) {
        String safeWorld = validateWorldName(world);
        MeshKey key = new MeshKey(safeWorld, cx, sy, cz);
        boolean missingOnDisk = false;
        rwLock.readLock().lock();
        try {
            CacheRecord record = entries.get(key);
            if (record == null) {
                return Optional.empty();
            }
            if (!Files.isRegularFile(record.path)) {
                missingOnDisk = true;
            } else {
                byte[] bytes = Files.readAllBytes(record.path);
                record.lastAccessMs = clockMs.getAsLong();
                record.accessOrder = accessSeq.incrementAndGet();
                return Optional.of(bytes);
            }
        } catch (IOException ex) {
            return Optional.empty();
        } finally {
            rwLock.readLock().unlock();
        }
        if (missingOnDisk) {
            removeMissingIfAbsent(key);
        }
        return Optional.empty();
    }

    public List<MeshEntry> listInRadius(String world, int centerCx, int centerCz, int radius) {
        String safeWorld = validateWorldName(world);
        if (radius < 0) {
            throw new IllegalArgumentException("radius must be >= 0: " + radius);
        }
        record PendingRead(MeshKey key, int rev, long size, long accessMs, Path path) {
        }
        rwLock.readLock().lock();
        try {
            List<PendingRead> candidates = new ArrayList<>();
            for (Map.Entry<MeshKey, CacheRecord> entry : entries.entrySet()) {
                MeshKey key = entry.getKey();
                if (!safeWorld.equals(key.world())) {
                    continue;
                }
                long dx = Math.abs((long) key.chunkX() - centerCx);
                long dz = Math.abs((long) key.chunkZ() - centerCz);
                if (dx <= radius && dz <= radius) {
                    CacheRecord rec = entry.getValue();
                    candidates.add(new PendingRead(key, rec.sectionRev, rec.sizeBytes, rec.lastAccessMs, rec.path));
                }
            }
            candidates.sort(Comparator
                    .comparingLong((PendingRead p) -> distSq(p.key().chunkX(), p.key().chunkZ(), centerCx, centerCz))
                    .thenComparingInt(p -> p.key().chunkX())
                    .thenComparingInt(p -> p.key().chunkZ())
                    .thenComparingInt(p -> p.key().sectionY()));
            List<MeshEntry> out = new ArrayList<>(candidates.size());
            for (PendingRead c : candidates) {
                byte[] bytes = null;
                try {
                    if (Files.isRegularFile(c.path())) {
                        bytes = Files.readAllBytes(c.path());
                    }
                } catch (IOException ignored) {
                    // Skip unreadable entry bytes.
                }
                if (bytes != null) {
                    out.add(new MeshEntry(c.key().world(), c.key().chunkX(), c.key().sectionY(),
                            c.key().chunkZ(), c.rev(), c.size(), c.accessMs(), bytes));
                }
            }
            return List.copyOf(out);
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public long totalBytes() {
        rwLock.readLock().lock();
        try {
            return totalBytes;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public long maxBytes() {
        return maxBytes;
    }

    public int entryCount() {
        rwLock.readLock().lock();
        try {
            return entries.size();
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public static boolean isValidWorldName(String world) {
        return world != null && SAFE_WORLD_NAME.matcher(world).matches();
    }

    public static String validateWorldName(String world) {
        if (!isValidWorldName(world)) {
            throw new IllegalArgumentException("invalid world name: " + world);
        }
        return world;
    }

    private Path resolveWorldDir(String safeWorld) {
        Path dir = rootDir.resolve(safeWorld).normalize();
        if (!dir.startsWith(rootDir) || dir.equals(rootDir)) {
            throw new IllegalArgumentException("world path escapes cache root: " + safeWorld);
        }
        return dir;
    }

    private Path resolveMeshFile(Path worldDir, int cx, int sy, int cz) {
        Path file = worldDir.resolve(cx + "_" + sy + "_" + cz + ".fm3d").normalize();
        if (!file.startsWith(worldDir)) {
            throw new IllegalArgumentException("mesh path escapes world dir");
        }
        return file;
    }

    private void removeMissingIfAbsent(MeshKey key) {
        rwLock.writeLock().lock();
        try {
            CacheRecord current = entries.get(key);
            if (current != null && !Files.isRegularFile(current.path)) {
                entries.remove(key);
                totalBytes = Math.max(0L, totalBytes - current.sizeBytes);
            }
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    private void evictIfNeededLocked() {
        if (totalBytes <= maxBytes) {
            return;
        }
        List<Map.Entry<MeshKey, CacheRecord>> ordered = new ArrayList<>(entries.entrySet());
        ordered.sort(Comparator
                .comparingLong((Map.Entry<MeshKey, CacheRecord> e) -> e.getValue().lastAccessMs)
                .thenComparingLong(e -> e.getValue().accessOrder));
        for (Map.Entry<MeshKey, CacheRecord> candidate : ordered) {
            if (totalBytes <= maxBytes) {
                break;
            }
            CacheRecord rec = candidate.getValue();
            try {
                Files.deleteIfExists(rec.path);
            } catch (IOException ex) {
                // Keep record in index/totalBytes when deletion fails (e.g. Windows lock) to avoid orphans.
                LOG.warn("failed to evict mesh file {}: {}", rec.path, ex.getMessage());
                continue;
            }
            entries.remove(candidate.getKey(), rec);
            totalBytes = Math.max(0L, totalBytes - rec.sizeBytes);
        }
    }

    private void reloadExisting() throws IOException {
        record Seed(MeshKey key, CacheRecord rec) {
        }
        List<Seed> seeds = new ArrayList<>();
        try (DirectoryStream<Path> worldDirs = Files.newDirectoryStream(rootDir)) {
            for (Path worldDir : worldDirs) {
                if (!Files.isDirectory(worldDir)) {
                    continue;
                }
                String world = worldDir.getFileName().toString();
                if (!isValidWorldName(world)) {
                    continue;
                }
                try (DirectoryStream<Path> files = Files.newDirectoryStream(worldDir)) {
                    for (Path file : files) {
                        String name = file.getFileName().toString();
                        if (name.contains(".tmp.")) {
                            Files.deleteIfExists(file);
                            continue;
                        }
                        if (!Files.isRegularFile(file)) {
                            continue;
                        }
                        var matcher = MESH_FILE_NAME.matcher(name);
                        if (!matcher.matches()) {
                            continue;
                        }
                        int cx = Integer.parseInt(matcher.group(1));
                        int sy = Integer.parseInt(matcher.group(2));
                        int cz = Integer.parseInt(matcher.group(3));
                        long size = Files.size(file);
                        long mtime = Files.getLastModifiedTime(file).toMillis();
                        int rev = readRevFromHeader(file);
                        seeds.add(new Seed(
                                new MeshKey(world, cx, sy, cz),
                                new CacheRecord(file, rev, size, mtime, 0L)));
                    }
                }
            }
        }
        seeds.sort(Comparator.comparingLong(s -> s.rec().lastAccessMs));
        rwLock.writeLock().lock();
        try {
            for (Seed s : seeds) {
                s.rec().accessOrder = accessSeq.incrementAndGet();
                entries.put(s.key(), s.rec());
                totalBytes += s.rec().sizeBytes;
            }
            evictIfNeededLocked();
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    private static int readRevFromHeader(Path file) {
        try {
            byte[] buf = new byte[MapMesh3DCodec.HEADER_BYTES];
            try (var in = Files.newInputStream(file)) {
                int read = in.readNBytes(buf, 0, buf.length);
                if (read < buf.length) {
                    return 0;
                }
            }
            ByteBuffer bb = ByteBuffer.wrap(buf);
            if (bb.getInt() != MapMesh3DCodec.MAGIC_FM3D) {
                return 0;
            }
            bb.get();
            bb.getInt();
            bb.getInt();
            bb.getInt();
            int rev = bb.getInt();
            return Math.max(0, rev);
        } catch (IOException ex) {
            return 0;
        }
    }

    private static void deleteTmpQuietly(Path tmp) {
        try {
            Files.deleteIfExists(tmp);
        } catch (IOException ignored) {
            // Best effort temp file cleanup.
        }
    }

    private static long distSq(int cx, int cz, int centerCx, int centerCz) {
        long dx = (long) cx - centerCx;
        long dz = (long) cz - centerCz;
        return dx * dx + dz * dz;
    }
}
