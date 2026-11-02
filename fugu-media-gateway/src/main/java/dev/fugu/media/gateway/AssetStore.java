package dev.fugu.media.gateway;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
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
    private final LongSupplier nowEpochSec;
    private final Map<String, AssetMeta> metas = new ConcurrentHashMap<>();
    private final Map<String, Boolean> consumedJti = new ConcurrentHashMap<>();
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
        this.root = root;
        this.assetTtlSeconds = Math.max(1L, assetTtlSeconds);
        this.nowEpochSec = nowEpochSec;
        this.maxTotalBytes = maxTotalBytes <= 0 ? Long.MAX_VALUE : maxTotalBytes;
        this.maxSubjectBytes = maxSubjectBytes <= 0 ? Long.MAX_VALUE : maxSubjectBytes;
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
        purgeExpired();
    }

    public boolean consumeJti(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        if (consumedJti.size() > 100_000) {
            // Tokens live at most a few minutes; clearing old jtis cannot make a live token
            // replayable in practice.
            consumedJti.clear();
        }
        return consumedJti.putIfAbsent(jti, Boolean.TRUE) == null;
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
