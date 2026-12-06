package dev.fugu.media.gateway;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** TTL asset store — bytes never leave the gateway process toward Paper. */
public final class AssetStore {
    public record AssetMeta(
            String assetId, String mime, int bytes, String subject, long createdEpochSec, long expiresEpochSec) {}

    public enum GoneReason {
        EXPIRED,
        DELETED
    }

    private final Path root;
    private final long assetTtlSeconds;
    private final long maxTotalBytes;
    private final long maxSubjectBytes;
    static final int DEFAULT_MAX_CONSUMED_JTI = 100_000;

    private final LongSupplier nowEpochSec;
    private final int maxConsumedJti;
    private final Path jtiFile;
    private final Object jtiLock = new Object();
    private final Map<String, AssetMeta> metas = new ConcurrentHashMap<>();
    private final Map<String, Long> consumedJti = new ConcurrentHashMap<>();
    private final Map<String, GoneReason> tombstones = new ConcurrentHashMap<>();

    public static final class QuotaExceededException extends IOException {
        QuotaExceededException(String message) {
            super(message);
        }
    }

    public static final long DEFAULT_MAX_SUBJECT_BYTES = 32L * 1024L * 1024L;

    public AssetStore(Path root) throws IOException {
        this(root, 3600L, () -> System.currentTimeMillis() / 1000L, Long.MAX_VALUE, DEFAULT_MAX_SUBJECT_BYTES);
    }

    public AssetStore(Path root, long assetTtlSeconds) throws IOException {
        this(root, assetTtlSeconds, () -> System.currentTimeMillis() / 1000L, Long.MAX_VALUE, DEFAULT_MAX_SUBJECT_BYTES);
    }

    public AssetStore(Path root, long assetTtlSeconds, LongSupplier nowEpochSec) throws IOException {
        this(root, assetTtlSeconds, nowEpochSec, Long.MAX_VALUE, DEFAULT_MAX_SUBJECT_BYTES);
    }

    public AssetStore(
            Path root, long assetTtlSeconds, LongSupplier nowEpochSec, long maxTotalBytes)
            throws IOException {
        this(root, assetTtlSeconds, nowEpochSec, maxTotalBytes, DEFAULT_MAX_SUBJECT_BYTES);
    }

    public AssetStore(
            Path root,
            long assetTtlSeconds,
            LongSupplier nowEpochSec,
            long maxTotalBytes,
            long maxSubjectBytes)
            throws IOException {
        this(root, assetTtlSeconds, nowEpochSec, maxTotalBytes, maxSubjectBytes, DEFAULT_MAX_CONSUMED_JTI);
    }

    AssetStore(
            Path root,
            long assetTtlSeconds,
            LongSupplier nowEpochSec,
            long maxTotalBytes,
            long maxSubjectBytes,
            int maxConsumedJti)
            throws IOException {
        this.root = root;
        this.assetTtlSeconds = Math.max(1L, assetTtlSeconds);
        this.nowEpochSec = nowEpochSec;
        this.maxTotalBytes = maxTotalBytes <= 0 ? Long.MAX_VALUE : maxTotalBytes;
        this.maxSubjectBytes = maxSubjectBytes <= 0 ? Long.MAX_VALUE : maxSubjectBytes;
        this.maxConsumedJti = Math.max(1, maxConsumedJti);
        this.jtiFile = root.resolve("consumed-jti.tsv");
        Files.createDirectories(root);
        reloadFromDisk();
    }

    public long assetTtlSeconds() {
        return assetTtlSeconds;
    }

    public long maxTotalBytes() {
        return maxTotalBytes;
    }

    public long maxSubjectBytes() {
        return maxSubjectBytes;
    }

    public long liveBytes() {
        return metas.values().stream().mapToLong(AssetMeta::bytes).sum();
    }

    public long liveBytesForSubject(String subject) {
        if (subject == null) {
            return 0L;
        }
        return metas.values().stream()
                .filter(meta -> subject.equals(meta.subject()))
                .mapToLong(AssetMeta::bytes)
                .sum();
    }

    public int liveCount() {
        return metas.size();
    }

    /** Best-effort restore after gateway restart (subject unknown → anonymous). */
    public void reloadFromDisk() throws IOException {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(root)) {
            for (Path file : stream) {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                String name = file.getFileName().toString();
                int dot = name.lastIndexOf('.');
                if (dot <= 0) {
                    continue;
                }
                String id = name.substring(0, dot);
                String ext = name.substring(dot).toLowerCase();
                String mime =
                        switch (ext) {
                            case ".png" -> "image/png";
                            case ".jpg", ".jpeg" -> "image/jpeg";
                            case ".gif" -> "image/gif";
                            case ".webp" -> "image/webp";
                            default -> null;
                        };
                if (mime == null) {
                    continue;
                }
                try {
                    UUID.fromString(id);
                } catch (IllegalArgumentException ex) {
                    continue;
                }
                long bytes = Files.size(file);
                long created = Files.getLastModifiedTime(file).toMillis() / 1000L;
                metas.putIfAbsent(
                        id,
                        new AssetMeta(
                                id,
                                mime,
                                (int) Math.min(bytes, Integer.MAX_VALUE),
                                "restored",
                                created,
                                created + assetTtlSeconds));
            }
        }
        loadConsumedJtis();
        purgeExpired();
    }

    public boolean consumeJti(String jti) {
        return consumeJti(jti, nowEpochSec.getAsLong() + 600L);
    }

    /**
     * Persists and consumes a one-time JTI until its expiry (BUG-125, BUG-126). Never clears live
     * entries on cap; fails closed when full after pruning expired entries.
     */
    public boolean consumeJti(String jti, long expiresEpochSec) {
        if (jti == null || jti.isBlank() || jti.indexOf('\t') >= 0 || jti.indexOf('\n') >= 0 || jti.indexOf('\r') >= 0) {
            return false;
        }
        synchronized (jtiLock) {
            long now = nowEpochSec.getAsLong();
            if (pruneExpiredJtisLocked(now) > 0) {
                compactJtiFileQuietly();
            }
            if (consumedJti.containsKey(jti)) {
                return false;
            }
            if (consumedJti.size() >= maxConsumedJti) {
                return false;
            }
            long effectiveExp = Math.max(now + 1L, expiresEpochSec);
            try {
                Files.writeString(
                        jtiFile,
                        jti + "\t" + effectiveExp + "\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND,
                        StandardOpenOption.WRITE);
            } catch (IOException ex) {
                return false;
            }
            consumedJti.put(jti, effectiveExp);
            return true;
        }
    }

    private void loadConsumedJtis() throws IOException {
        synchronized (jtiLock) {
            if (!Files.isRegularFile(jtiFile)) {
                return;
            }
            long now = nowEpochSec.getAsLong();
            boolean sawExpired = false;
            List<String> lines = Files.readAllLines(jtiFile, StandardCharsets.UTF_8);
            for (String line : lines) {
                int tab = line.indexOf('\t');
                if (tab <= 0 || tab == line.length() - 1) {
                    sawExpired = true;
                    continue;
                }
                String jti = line.substring(0, tab);
                try {
                    long exp = Long.parseLong(line.substring(tab + 1).trim());
                    if (exp > now) {
                        consumedJti.merge(jti, exp, Math::max);
                    } else {
                        sawExpired = true;
                    }
                } catch (NumberFormatException ignored) {
                    sawExpired = true;
                }
            }
            if (sawExpired) {
                compactJtiFileQuietly();
            }
        }
    }

    private int pruneExpiredJtisLocked(long now) {
        int before = consumedJti.size();
        consumedJti.entrySet().removeIf(e -> e.getValue() == null || e.getValue() <= now);
        return before - consumedJti.size();
    }

    private void compactJtiFileQuietly() {
        try {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Long> e : consumedJti.entrySet()) {
                sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
            }
            Path tmp = jtiFile.resolveSibling(jtiFile.getFileName().toString() + ".tmp");
            Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, jtiFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, jtiFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ignored) {
        }
    }

    public synchronized AssetMeta put(byte[] body, String mime, String subject) throws IOException {
        long live = liveBytes();
        if (body.length > maxTotalBytes - live) {
            throw new QuotaExceededException(
                    "asset quota exceeded: live=" + live + " add=" + body.length + " max=" + maxTotalBytes);
        }
        long subjectLive = liveBytesForSubject(subject);
        if (body.length > maxSubjectBytes - subjectLive) {
            throw new QuotaExceededException(
                    "subject quota exceeded: subject="
                            + subject
                            + " live="
                            + subjectLive
                            + " add="
                            + body.length
                            + " max="
                            + maxSubjectBytes);
        }
        String id = UUID.randomUUID().toString();
        Path file = root.resolve(id + extensionFor(mime));
        Files.write(file, body);
        long now = nowEpochSec.getAsLong();
        AssetMeta meta =
                new AssetMeta(id, mime, body.length, subject, now, now + assetTtlSeconds);
        tombstones.remove(id);
        metas.put(id, meta);
        return meta;
    }

    public Optional<AssetMeta> get(String assetId) {
        Optional<GoneReason> gone = goneReason(assetId);
        if (gone.isPresent()) {
            return Optional.empty();
        }
        return Optional.ofNullable(metas.get(assetId));
    }

    public Optional<GoneReason> goneReason(String assetId) {
        GoneReason tomb = tombstones.get(assetId);
        if (tomb != null) {
            return Optional.of(tomb);
        }
        AssetMeta meta = metas.get(assetId);
        if (meta == null) {
            return Optional.empty();
        }
        if (nowEpochSec.getAsLong() >= meta.expiresEpochSec()) {
            try {
                deleteInternal(assetId, GoneReason.EXPIRED);
            } catch (IOException ignored) {
                // best-effort
            }
            return Optional.of(GoneReason.EXPIRED);
        }
        return Optional.empty();
    }

    public Optional<byte[]> readBytes(String assetId) throws IOException {
        Optional<AssetMeta> meta = get(assetId);
        if (meta.isEmpty()) {
            return Optional.empty();
        }
        Path file = root.resolve(assetId + extensionFor(meta.get().mime()));
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        return Optional.of(Files.readAllBytes(file));
    }

    public Optional<String> filename(String assetId) {
        return get(assetId).map(m -> assetId + extensionFor(m.mime()));
    }

    /** Explicit delete: remove bytes and leave a DELETED tombstone. */
    public boolean delete(String assetId) throws IOException {
        String canonical = GatewayActions.canonicalUuid(assetId);
        if (canonical == null) {
            return false;
        }
        assetId = canonical;
        if (tombstones.containsKey(assetId) && !metas.containsKey(assetId)) {
            return false;
        }
        if (!metas.containsKey(assetId) && !fileExistsAnyExt(assetId)) {
            return false;
        }
        deleteInternal(assetId, GoneReason.DELETED);
        return true;
    }

    /** Drop expired live assets. Returns number purged. */
    public int purgeExpired() throws IOException {
        long now = nowEpochSec.getAsLong();
        int n = 0;
        for (AssetMeta meta : metas.values().toArray(AssetMeta[]::new)) {
            if (now >= meta.expiresEpochSec()) {
                deleteInternal(meta.assetId(), GoneReason.EXPIRED);
                n++;
            }
        }
        synchronized (jtiLock) {
            if (pruneExpiredJtisLocked(now) > 0) {
                compactJtiFileQuietly();
            }
        }
        return n;
    }

    private void deleteInternal(String assetId, GoneReason reason) throws IOException {
        AssetMeta meta = metas.get(assetId);
        if (meta != null) {
            Path file = root.resolve(assetId + extensionFor(meta.mime()));
            // Delete bytes first. If Windows refuses (file lock), keep the meta so a retry
            // or a later purge can remove it instead of resurrecting it on reload.
            Files.deleteIfExists(file);
            metas.remove(assetId, meta);
        } else {
            for (String ext : new String[] {".png", ".jpg", ".jpeg", ".gif", ".webp", ".bin"}) {
                Files.deleteIfExists(root.resolve(assetId + ext));
            }
        }
        if (tombstones.size() > 100_000) {
            tombstones.clear();
        }
        tombstones.put(assetId, reason);
    }

    private boolean fileExistsAnyExt(String assetId) {
        for (String ext : new String[] {".png", ".jpg", ".jpeg", ".gif", ".webp", ".bin"}) {
            if (Files.isRegularFile(root.resolve(assetId + ext))) {
                return true;
            }
        }
        return false;
    }

    private static String extensionFor(String mime) {
        return switch (mime) {
            case "image/png" -> ".png";
            case "image/jpeg" -> ".jpg";
            case "image/gif" -> ".gif";
            case "image/webp" -> ".webp";
            default -> ".bin";
        };
    }
}
