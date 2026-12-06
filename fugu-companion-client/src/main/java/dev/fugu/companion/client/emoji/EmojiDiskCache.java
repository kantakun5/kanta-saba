package dev.fugu.companion.client.emoji;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Bounded 32 MB disk cache for Discord server emoji assets under
 * {@code config/fugu-companion/emoji-cache/}.
 */
public final class EmojiDiskCache {
    public static final long DEFAULT_MAX_BYTES = 32L * 1024L * 1024L;
    private static final String BIN_SUFFIX = ".bin";
    private static final String META_SUFFIX = ".meta";

    public record CachedEntry(byte[] data, String etag, String contentType) {}

    private final Path cacheDir;
    private final long maxBytes;
    private final Object lock = new Object();

    public EmojiDiskCache(Path cacheDir) {
        this(cacheDir, DEFAULT_MAX_BYTES);
    }

    public EmojiDiskCache(Path cacheDir, long maxBytes) {
        if (cacheDir == null) {
            throw new IllegalArgumentException("cacheDir required");
        }
        if (maxBytes <= 0L) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        this.cacheDir = cacheDir;
        this.maxBytes = maxBytes;
    }

    public static Path defaultDir(Path gameDir) {
        Path base = gameDir == null ? Path.of(".") : gameDir;
        return base.resolve("config").resolve("fugu-companion").resolve("emoji-cache");
    }

    public Path cacheDir() {
        return cacheDir;
    }

    public long maxBytes() {
        return maxBytes;
    }

    public Optional<CachedEntry> get(String id, boolean animated) {
        if (!DiscordEmojiCatalog.isValidId(id)) {
            return Optional.empty();
        }
        synchronized (lock) {
            String stem = stem(id, animated);
            Path binPath = cacheDir.resolve(stem + BIN_SUFFIX);
            Path metaPath = cacheDir.resolve(stem + META_SUFFIX);
            if (!Files.isRegularFile(binPath) || !Files.isRegularFile(metaPath)) {
                return Optional.empty();
            }
            try {
                byte[] data = Files.readAllBytes(binPath);
                if (data.length == 0) {
                    return Optional.empty();
                }
                Properties p = new Properties();
                try (Reader reader = Files.newBufferedReader(metaPath, StandardCharsets.UTF_8)) {
                    p.load(reader);
                }
                String etag = p.getProperty("etag", "").trim();
                String contentType = p.getProperty("contentType", "").trim();
                touchFiles(binPath, metaPath);
                return Optional.of(new CachedEntry(data, etag, contentType));
            } catch (IOException ex) {
                return Optional.empty();
            }
        }
    }

    public void touch(String id, boolean animated) {
        if (!DiscordEmojiCatalog.isValidId(id)) {
            return;
        }
        synchronized (lock) {
            String stem = stem(id, animated);
            touchFiles(cacheDir.resolve(stem + BIN_SUFFIX), cacheDir.resolve(stem + META_SUFFIX));
        }
    }

    public void put(String id, boolean animated, byte[] data, String etag, String contentType) {
        if (!DiscordEmojiCatalog.isValidId(id) || data == null || data.length == 0) {
            return;
        }
        synchronized (lock) {
            try {
                Files.createDirectories(cacheDir);
                String stem = stem(id, animated);
                Path binPath = cacheDir.resolve(stem + BIN_SUFFIX);
                Path metaPath = cacheDir.resolve(stem + META_SUFFIX);
                String metaBody =
                        "etag="
                                + sanitizeProp(etag)
                                + '\n'
                                + "contentType="
                                + sanitizeProp(contentType)
                                + '\n';
                atomicWriteBytes(binPath, data);
                atomicWriteBytes(metaPath, metaBody.getBytes(StandardCharsets.UTF_8));
                touchFiles(binPath, metaPath);
                evictIfNeededLocked();
            } catch (IOException ignored) {
                // Disk cache is best-effort
            }
        }
    }

    public long totalBytes() {
        synchronized (lock) {
            if (!Files.isDirectory(cacheDir)) {
                return 0L;
            }
            long total = 0L;
            try (Stream<Path> stream = Files.list(cacheDir)) {
                for (Path p : stream.toList()) {
                    if (Files.isRegularFile(p) && !isTempFile(p)) {
                        total += Files.size(p);
                    }
                }
            } catch (IOException ignored) {
                // return partial
            }
            return total;
        }
    }

    public void clear() {
        synchronized (lock) {
            if (!Files.isDirectory(cacheDir)) {
                return;
            }
            try (Stream<Path> stream = Files.list(cacheDir)) {
                for (Path p : stream.toList()) {
                    if (Files.isRegularFile(p)) {
                        Files.deleteIfExists(p);
                    }
                }
            } catch (IOException ignored) {
                // best-effort
            }
        }
    }

    private void evictIfNeededLocked() throws IOException {
        if (!Files.isDirectory(cacheDir)) {
            return;
        }
        Map<String, Bucket> buckets = new LinkedHashMap<>();
        long total = 0L;
        try (Stream<Path> stream = Files.list(cacheDir)) {
            for (Path p : stream.toList()) {
                if (!Files.isRegularFile(p) || isTempFile(p)) {
                    continue;
                }
                String name = p.getFileName().toString();
                String stem;
                if (name.endsWith(BIN_SUFFIX)) {
                    stem = name.substring(0, name.length() - BIN_SUFFIX.length());
                } else if (name.endsWith(META_SUFFIX)) {
                    stem = name.substring(0, name.length() - META_SUFFIX.length());
                } else {
                    continue;
                }
                long size = Files.size(p);
                long mtime = Files.getLastModifiedTime(p).toMillis();
                total += size;
                Bucket bucket = buckets.computeIfAbsent(stem, k -> new Bucket(stem));
                bucket.files.add(p);
                bucket.bytes += size;
                if (name.endsWith(BIN_SUFFIX) || bucket.mtime == Long.MIN_VALUE) {
                    bucket.mtime = mtime;
                }
            }
        }
        if (total <= maxBytes) {
            return;
        }
        List<Bucket> ordered = new ArrayList<>(buckets.values());
        ordered.sort(Comparator.comparingLong((Bucket b) -> b.mtime).thenComparing(b -> b.stem));
        for (Bucket bucket : ordered) {
            if (total <= maxBytes) {
                break;
            }
            for (Path file : bucket.files) {
                Files.deleteIfExists(file);
            }
            total -= bucket.bytes;
        }
    }

    private static String stem(String id, boolean animated) {
        return id + (animated ? "_anim" : "_still");
    }

    private static void touchFiles(Path binPath, Path metaPath) {
        FileTime now = FileTime.fromMillis(System.currentTimeMillis());
        try {
            if (Files.isRegularFile(binPath)) {
                Files.setLastModifiedTime(binPath, now);
            }
            if (Files.isRegularFile(metaPath)) {
                Files.setLastModifiedTime(metaPath, now);
            }
        } catch (IOException ignored) {
            // best-effort LRU touch
        }
    }

    private void atomicWriteBytes(Path target, byte[] data) throws IOException {
        Path tmp = cacheDir.resolve("." + target.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            Files.write(tmp, data);
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static boolean isTempFile(Path p) {
        String name = p.getFileName() == null ? "" : p.getFileName().toString();
        return name.startsWith(".") && name.endsWith(".tmp");
    }

    private static String sanitizeProp(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("\r", "").replace("\n", "").trim();
    }

    private static final class Bucket {
        final String stem;
        final List<Path> files = new ArrayList<>(2);
        long bytes;
        long mtime = Long.MIN_VALUE;

        Bucket(String stem) {
            this.stem = stem;
        }
    }
}
