package dev.fugu.media.gateway;

import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.CustomBlockErrorCode;
import dev.fugu.contracts.codec.Sha256;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.LongSupplier;
import javax.imageio.ImageIO;

/**
 * Symlink-safe, quota-bounded store for Block Studio 6-face strip PNGs (B-233 Lane A3).
 *
 * <p>Layout under {@code blocksRoot}: {@code world/<sha256>.png} (immutable),
 * {@code draft/<draftId>/meta.properties} + {@code draft/<draftId>/<sha256>.png}, and
 * {@code tmp/} for atomic-write staging (at most {@link CustomBlockContract#GATEWAY_MAX_TEMP_FILES}
 * concurrent files, default).
 *
 * <p>PNG validation is bomb-safe: byte length, then a raw IHDR pre-parse (before any
 * {@code ImageIO} decode), then a real decode dimension check, then SHA-256 equality.
 * Draft re-PUTs never change the original owner or absolute expiry; expired drafts reject
 * re-PUT with {@code 410}. Delete and sweep are serialized against draft PUTs through a
 * maintenance {@link ReentrantReadWriteLock} (draft PUTs hold the read side, delete/sweep the
 * write side) plus per-draft locks, always acquired in maintenance -&gt; draft order.
 */
public final class BlockTextureStore {
    public static final long DEFAULT_TMP_STALE_SECONDS = 3600L;

    private static final byte[] PNG_SIGNATURE = {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };
    private static final OpenOption OPTIONAL_NOSHARE_DELETE = resolveNoShareDeleteOption();

    /** Store failure carrying HTTP status + unified error code for the handler layer. */
    public static final class BlockTextureException extends IOException {
        private final int status;
        private final String code;

        public BlockTextureException(int status, String code) {
            super(code);
            this.status = status;
            this.code = code;
        }

        public BlockTextureException(CustomBlockErrorCode error) {
            this(error.httpStatus(), error.name());
        }

        public BlockTextureException(CustomBlockErrorCode error, Throwable cause) {
            this(error.httpStatus(), error.name(), cause);
        }

        public BlockTextureException(int status, String code, Throwable cause) {
            super(code, cause);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }
    }

    public record DraftMeta(String ownerUuid, long createdEpochSec, long expiresEpochSec) {}

    public record PutResult(String sha256, int bytes, String draftId, long expiresEpochSec) {}

    public enum DraftReadStatus {
        OK,
        FORBIDDEN_UNIFORM,
        EXPIRED_OWN,
        NOT_FOUND
    }

    public record DraftReadResult(DraftReadStatus status, byte[] bytes) {
        static DraftReadResult ok(byte[] bytes) {
            return new DraftReadResult(DraftReadStatus.OK, bytes);
        }

        static DraftReadResult of(DraftReadStatus status) {
            return new DraftReadResult(status, null);
        }
    }

    private final Path blocksRoot;
    private final long memoryLruMaxBytes;
    private final long worldDiskMaxBytes;
    private final long draftDiskMaxBytes;
    private final int draftMaxRevisions;
    private final int maxTempFiles;
    private final long draftTtlSeconds;
    private final long tmpStaleSeconds;
    private final LongSupplier clockEpochSec;

    private final ReentrantReadWriteLock maintenanceLock = new ReentrantReadWriteLock(true);
    private final ConcurrentHashMap<String, Object> draftLocks = new ConcurrentHashMap<>();
    private final Object worldLock = new Object();
    private final Object quotaLock = new Object();
    // Bytes reserved by in-flight draft PUTs (guarded by quotaLock); prevents parallel
    // putDraft calls for different draftIds from collectively exceeding the draft quota
    // between the quota check and the actual file write.
    private long pendingDraftBytes;
    private final AtomicInteger activeTempFiles = new AtomicInteger();

    // Byte-weighted LRU, access-ordered; guarded by its own monitor.
    private final LinkedHashMap<String, byte[]> memoryLru = new LinkedHashMap<>(16, 0.75f, true);
    private long memoryLruBytes;

    public BlockTextureStore(Path blocksRoot) throws IOException {
        this(
                blocksRoot,
                CustomBlockContract.GATEWAY_MEMORY_LRU_MAX_BYTES,
                CustomBlockContract.GATEWAY_WORLD_DISK_MAX_BYTES,
                CustomBlockContract.GATEWAY_DRAFT_DISK_MAX_BYTES,
                CustomBlockContract.GATEWAY_DRAFT_MAX_REVISIONS,
                CustomBlockContract.GATEWAY_MAX_TEMP_FILES,
                CustomBlockContract.DRAFT_TTL_SECONDS,
                DEFAULT_TMP_STALE_SECONDS,
                () -> System.currentTimeMillis() / 1000L);
    }

    public BlockTextureStore(
            Path blocksRoot, long memoryLruMaxBytes, LongSupplier clockEpochSec) throws IOException {
        this(
                blocksRoot,
                memoryLruMaxBytes,
                CustomBlockContract.GATEWAY_WORLD_DISK_MAX_BYTES,
                CustomBlockContract.GATEWAY_DRAFT_DISK_MAX_BYTES,
                CustomBlockContract.GATEWAY_DRAFT_MAX_REVISIONS,
                CustomBlockContract.GATEWAY_MAX_TEMP_FILES,
                CustomBlockContract.DRAFT_TTL_SECONDS,
                DEFAULT_TMP_STALE_SECONDS,
                clockEpochSec);
    }

    public BlockTextureStore(
            Path blocksRoot,
            long memoryLruMaxBytes,
            long worldDiskMaxBytes,
            long draftDiskMaxBytes,
            int draftMaxRevisions,
            int maxTempFiles,
            long draftTtlSeconds,
            long tmpStaleSeconds,
            LongSupplier clockEpochSec)
            throws IOException {
        this.blocksRoot = Objects.requireNonNull(blocksRoot, "blocksRoot").toAbsolutePath().normalize();
        if (memoryLruMaxBytes < 0 || worldDiskMaxBytes < 0 || draftDiskMaxBytes < 0) {
            throw new IllegalArgumentException("quota limits must be >= 0");
        }
        this.memoryLruMaxBytes = memoryLruMaxBytes;
        this.worldDiskMaxBytes = worldDiskMaxBytes;
        this.draftDiskMaxBytes = draftDiskMaxBytes;
        this.draftMaxRevisions = Math.max(0, draftMaxRevisions);
        this.maxTempFiles = Math.max(0, maxTempFiles);
        this.draftTtlSeconds = draftTtlSeconds;
        this.tmpStaleSeconds = Math.max(0L, tmpStaleSeconds);
        this.clockEpochSec = Objects.requireNonNull(clockEpochSec, "clockEpochSec");
        // Eagerly create/verify world, draft and tmp so misconfiguration fails at startup.
        Path rootReal = verifiedOrCreateRoot();
        ensureSubdir(rootReal, "world");
        ensureSubdir(rootReal, "draft");
        ensureSubdir(rootReal, "tmp");
    }

    public Path blocksRoot() {
        return blocksRoot;
    }

    // ------------------------------------------------------------------ identifiers

    public static boolean isValidSha256(String value) {
        return BlockTextureReadToken.isValidSha256(value);
    }

    public static boolean isValidDraftId(String value) {
        return BlockTextureReadToken.isValidDraftId(value);
    }

    private static void requireSha256(String sha256) throws BlockTextureException {
        if (!isValidSha256(sha256)) {
            throw new BlockTextureException(CustomBlockErrorCode.INVALID_SHA256);
        }
    }

    private static void requireDraftId(String draftId) throws BlockTextureException {
        if (!isValidDraftId(draftId)) {
            throw new BlockTextureException(CustomBlockErrorCode.INVALID_ARGUMENT);
        }
    }

    // ------------------------------------------------------------------ PNG validation

    /**
     * Bomb-safe PNG validation: (1) byte length, (2) raw signature + first IHDR parse BEFORE
     * {@code ImageIO} (height in {16,32,64} and width == 6*height), (3) real decode dimensions,
     * (4) SHA-256 equality with the expected hash.
     */
    public static void validatePng(byte[] bytes, String expectedSha256) throws BlockTextureException {
        requireSha256(expectedSha256);
        if (bytes == null || bytes.length == 0) {
            throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
        }
        if (bytes.length > CustomBlockContract.MAX_PNG_BYTES) {
            throw new BlockTextureException(CustomBlockErrorCode.PNG_SIZE_LIMIT_EXCEEDED);
        }
        int[] dims = parseIhdrDimensions(bytes);
        validateChunkStructure(bytes);
        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (IOException | RuntimeException ex) {
            throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT.httpStatus(),
                    CustomBlockErrorCode.PNG_CORRUPT.name(), ex);
        }
        if (image == null) {
            throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
        }
        if (image.getWidth() != dims[0] || image.getHeight() != dims[1]) {
            throw new BlockTextureException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
        }
        String actual = Sha256.hex(Sha256.digest(bytes));
        if (!actual.equals(expectedSha256)) {
            throw new BlockTextureException(CustomBlockErrorCode.PNG_HASH_MISMATCH);
        }
    }

    /** Parses PNG signature + first IHDR chunk from raw bytes without decoding any pixels. */
    static int[] parseIhdrDimensions(byte[] bytes) throws BlockTextureException {
        // 8 signature + 4 length + 4 "IHDR" + 13 data + 4 CRC = 33 minimum.
        if (bytes.length < 33) {
            throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
        }
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (bytes[i] != PNG_SIGNATURE[i]) {
                throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
            }
        }
        long chunkLen = u32be(bytes, 8);
        if (chunkLen != 13L) {
            throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
        }
        if (bytes[12] != 'I' || bytes[13] != 'H' || bytes[14] != 'D' || bytes[15] != 'R') {
            throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
        }
        long width = u32be(bytes, 16);
        long height = u32be(bytes, 20);
        if (height != 16L && height != 32L && height != 64L) {
            throw new BlockTextureException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
        }
        if (width != 6L * height) {
            throw new BlockTextureException(CustomBlockErrorCode.PNG_DIMENSION_INVALID);
        }
        return new int[] {(int) width, (int) height};
    }

    /**
     * Pre-decode PNG chunk walk: verifies chunk length bounds, ASCII-letter chunk types, a
     * single leading IHDR with valid bit-depth/colour-type/compression/filter/interlace fields,
     * a terminating zero-length IEND as the final chunk, and rejects decompression-bomb text /
     * ICC chunks ({@code zTXt}, {@code iTXt}, {@code iCCP}) before {@code ImageIO} sees the bytes.
     */
    static void validateChunkStructure(byte[] bytes) throws BlockTextureException {
        int offset = PNG_SIGNATURE.length;
        boolean first = true;
        boolean seenIhdr = false;
        boolean seenIend = false;
        while (offset < bytes.length) {
            if (bytes.length - offset < 8) {
                throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
            }
            long chunkLen = u32be(bytes, offset);
            int dataStart = offset + 8;
            if (chunkLen > Integer.MAX_VALUE || chunkLen > bytes.length - dataStart - 4L) {
                throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
            }
            String type = chunkType(bytes, offset + 4);
            if (type == null) {
                throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
            }
            if ("zTXt".equals(type) || "iTXt".equals(type) || "iCCP".equals(type)) {
                throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
            }
            if (first && !"IHDR".equals(type)) {
                throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
            }
            if ("IHDR".equals(type)) {
                if (seenIhdr || chunkLen != 13L) {
                    throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
                }
                seenIhdr = true;
                int bitDepth = bytes[dataStart + 8] & 0xFF;
                int colorType = bytes[dataStart + 9] & 0xFF;
                int compression = bytes[dataStart + 10] & 0xFF;
                int filter = bytes[dataStart + 11] & 0xFF;
                int interlace = bytes[dataStart + 12] & 0xFF;
                if (compression != 0 || filter != 0 || (interlace != 0 && interlace != 1)) {
                    throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
                }
                if (!isValidBitDepthForColorType(bitDepth, colorType)) {
                    throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
                }
            }
            if ("IEND".equals(type)) {
                if (chunkLen != 0L) {
                    throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
                }
                if (dataStart + 4L != bytes.length) {
                    // IEND must terminate the stream: trailing bytes are rejected.
                    throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
                }
                seenIend = true;
                break;
            }
            offset = dataStart + (int) chunkLen + 4;
            first = false;
        }
        if (!seenIend || !seenIhdr) {
            throw new BlockTextureException(CustomBlockErrorCode.PNG_CORRUPT);
        }
    }

    private static String chunkType(byte[] bytes, int off) {
        StringBuilder sb = new StringBuilder(4);
        for (int i = 0; i < 4; i++) {
            byte c = bytes[off + i];
            boolean letter = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
            if (!letter) {
                return null;
            }
            sb.append((char) c);
        }
        return sb.toString();
    }

    private static boolean isValidBitDepthForColorType(int bitDepth, int colorType) {
        return switch (colorType) {
            case 0 -> bitDepth == 1 || bitDepth == 2 || bitDepth == 4 || bitDepth == 8 || bitDepth == 16;
            case 2, 4, 6 -> bitDepth == 8 || bitDepth == 16;
            case 3 -> bitDepth == 1 || bitDepth == 2 || bitDepth == 4 || bitDepth == 8;
            default -> false;
        };
    }

    private static long u32be(byte[] b, int off) {
        return ((b[off] & 0xFFL) << 24)
                | ((b[off + 1] & 0xFFL) << 16)
                | ((b[off + 2] & 0xFFL) << 8)
                | (b[off + 3] & 0xFFL);
    }

    // ------------------------------------------------------------------ world PUT/GET

    public PutResult putWorld(String sha256, byte[] bytes) throws IOException {
        requireSha256(sha256);
        validatePng(bytes, sha256);
        synchronized (worldLock) {
            Path rootReal = verifiedOrCreateRoot();
            Path worldDir = ensureSubdir(rootReal, "world");
            String fileName = sha256 + ".png";
            if (safeFileExistsNoFollow(worldDir, fileName)) {
                // Immutable + idempotent re-PUT of identical content (hash already verified).
                cachePut(worldCacheKey(sha256), bytes);
                return new PutResult(sha256, bytes.length, null, 0L);
            }
            long used = sumRegularFileBytes(worldDir, true);
            if (used + bytes.length > worldDiskMaxBytes) {
                throw new BlockTextureException(CustomBlockErrorCode.STORAGE_QUOTA_EXCEEDED);
            }
            writeAtomically(worldDir, fileName, bytes, false);
            cachePut(worldCacheKey(sha256), bytes);
            return new PutResult(sha256, bytes.length, null, 0L);
        }
    }

    public Optional<byte[]> getWorldBytes(String sha256) throws IOException {
        requireSha256(sha256);
        Path rootReal = verifiedOrCreateRoot();
        Path worldDir = ensureSubdir(rootReal, "world");
        String fileName = sha256 + ".png";
        if (!safeFileExistsNoFollow(worldDir, fileName)) {
            cacheEvict(worldCacheKey(sha256));
            return Optional.empty();
        }
        byte[] cached = cacheGet(worldCacheKey(sha256));
        if (cached != null) {
            return Optional.of(cached.clone());
        }
        byte[] data = readSafeRegularFile(worldDir, fileName, CustomBlockContract.MAX_PNG_BYTES);
        if (data == null) {
            cacheEvict(worldCacheKey(sha256));
            return Optional.empty();
        }
        if (!Sha256.hex(Sha256.digest(data)).equals(sha256)) {
            cacheEvict(worldCacheKey(sha256));
            return Optional.empty();
        }
        cachePut(worldCacheKey(sha256), data);
        return Optional.of(data.clone());
    }

    // ------------------------------------------------------------------ draft PUT

    public PutResult putDraft(String draftId, String ownerUuid, String sha256, byte[] bytes)
            throws IOException {
        requireDraftId(draftId);
        requireSha256(sha256);
        String canonicalOwner = BlockTextureReadToken.canonicalUuid(ownerUuid);
        if (canonicalOwner == null) {
            throw new BlockTextureException(CustomBlockErrorCode.INVALID_UUID);
        }
        validatePng(bytes, sha256);
        maintenanceLock.readLock().lock();
        try {
            Object draftLock = draftLocks.computeIfAbsent(draftId, k -> new Object());
            synchronized (draftLock) {
                return putDraftLocked(draftId, canonicalOwner, sha256, bytes);
            }
        } finally {
            maintenanceLock.readLock().unlock();
        }
    }

    private PutResult putDraftLocked(String draftId, String ownerUuid, String sha256, byte[] bytes)
            throws IOException {
        Path rootReal = verifiedOrCreateRoot();
        Path draftRoot = ensureSubdir(rootReal, "draft");
        Path draftDir = draftRoot.resolve(draftId);
        long now = clockEpochSec.getAsLong();

        boolean dirExists = Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS);
        Optional<DraftMeta> existingMeta = Optional.empty();
        if (dirExists) {
            verifySafeDirectory(draftDir, draftRoot);
            // meta.properties may legitimately be absent on a just-created empty dir; treat a
            // non-empty dir without readable meta as an orphan and fail closed (sweep reclaims).
            Optional<DraftMeta> meta = readDraftMetaIfPresent(draftDir);
            if (meta.isPresent()) {
                existingMeta = meta;
            } else if (hasAnyEntry(draftDir)) {
                throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
            }
        }

        DraftMeta meta;
        boolean isNewDraft;
        if (existingMeta.isPresent()) {
            meta = existingMeta.get();
            // Ownership is checked before expiry so a non-owner PUT on an expired draft
            // surfaces as uniform 403 FORBIDDEN and never learns the draft's expiry state.
            if (!meta.ownerUuid().equals(ownerUuid)) {
                throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
            }
            if (meta.expiresEpochSec() <= now) {
                throw new BlockTextureException(CustomBlockErrorCode.DRAFT_EXPIRED);
            }
            isNewDraft = false;
        } else {
            meta = new DraftMeta(ownerUuid, now, now + draftTtlSeconds);
            isNewDraft = true;
        }

        String fileName = sha256 + ".png";
        boolean alreadyPresent = Files.exists(draftDir.resolve(fileName), LinkOption.NOFOLLOW_LINKS);
        if (alreadyPresent) {
            // Idempotent re-PUT of the same revision: no revision/quota consumption, no
            // owner/expiry change (meta is never rewritten for an existing draft).
            verifySafeRegularFile(draftDir.resolve(fileName));
            cachePut(draftCacheKey(draftId, sha256), bytes);
            return new PutResult(sha256, bytes.length, draftId, meta.expiresEpochSec());
        }

        int revisions = countRevisionFiles(draftDir, isNewDraft);
        if (revisions >= draftMaxRevisions) {
            throw new BlockTextureException(CustomBlockErrorCode.DRAFT_REVISION_LIMIT);
        }

        byte[] metaData = isNewDraft ? metaBytes(meta) : null;
        long projectedAdd = bytes.length + (isNewDraft ? metaData.length : 0L);
        synchronized (quotaLock) {
            long used = sumDraftDiskBytesLocked(rootReal, draftRoot);
            if (used + pendingDraftBytes + projectedAdd > draftDiskMaxBytes) {
                throw new BlockTextureException(CustomBlockErrorCode.DRAFT_QUOTA_EXCEEDED);
            }
            // Reserve the projected bytes while releasing quotaLock, so concurrent putDraft
            // calls for other draftIds account for this in-flight write (I/O stays parallel).
            pendingDraftBytes += projectedAdd;
        }
        try {
            Path ensuredDraftDir = ensureSubdir(rootReal, "draft", draftId);
            if (isNewDraft) {
                // Meta is committed first (atomically): a png failure then leaves a clean,
                // removable empty draft instead of a meta-less orphan directory. Existing
                // meta is never rewritten, so re-PUTs can never extend the absolute expiry.
                writeAtomically(ensuredDraftDir, "meta.properties", metaData, false);
                try {
                    writeAtomically(ensuredDraftDir, fileName, bytes, false);
                } catch (IOException | RuntimeException writeFailure) {
                    // Roll back the just-created draft when no revision landed.
                    try {
                        if (!Files.exists(
                                ensuredDraftDir.resolve(fileName), LinkOption.NOFOLLOW_LINKS)) {
                            deleteRecursivelySafe(ensuredDraftDir, rootReal);
                        }
                    } catch (Exception rollbackFailure) {
                        writeFailure.addSuppressed(rollbackFailure);
                    }
                    throw writeFailure;
                }
            } else {
                writeAtomically(ensuredDraftDir, fileName, bytes, false);
            }
            cachePut(draftCacheKey(draftId, sha256), bytes);
            return new PutResult(sha256, bytes.length, draftId, meta.expiresEpochSec());
        } finally {
            synchronized (quotaLock) {
                pendingDraftBytes -= projectedAdd;
            }
        }
    }

    // ------------------------------------------------------------------ draft read

    /**
     * Draft read with the non-leakage invariant: missing draft and non-owner (expired or not)
     * both yield {@link DraftReadStatus#FORBIDDEN_UNIFORM}. Only a verified owner can observe
     * {@code EXPIRED_OWN} (410) or a missing revision (404).
     */
    public DraftReadResult readDraft(String subjectUuid, String draftId, String sha256)
            throws IOException {
        String subject = BlockTextureReadToken.canonicalUuid(subjectUuid);
        if (subject == null || !isValidDraftId(draftId) || !isValidSha256(sha256)) {
            return DraftReadResult.of(DraftReadStatus.FORBIDDEN_UNIFORM);
        }
        maintenanceLock.readLock().lock();
        try {
            Path rootReal = verifiedOrCreateRoot();
            Path draftRoot = ensureSubdir(rootReal, "draft");
            Path draftDir = draftRoot.resolve(draftId);
            if (!Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS)) {
                return DraftReadResult.of(DraftReadStatus.FORBIDDEN_UNIFORM);
            }
            verifySafeDirectory(draftDir, draftRoot);
            Optional<DraftMeta> meta = readDraftMetaIfPresent(draftDir);
            if (meta.isEmpty()) {
                return DraftReadResult.of(DraftReadStatus.FORBIDDEN_UNIFORM);
            }
            DraftMeta m = meta.get();
            if (!m.ownerUuid().equals(subject)) {
                return DraftReadResult.of(DraftReadStatus.FORBIDDEN_UNIFORM);
            }
            if (m.expiresEpochSec() <= clockEpochSec.getAsLong()) {
                return DraftReadResult.of(DraftReadStatus.EXPIRED_OWN);
            }
            String fileName = sha256 + ".png";
            if (!Files.exists(draftDir.resolve(fileName), LinkOption.NOFOLLOW_LINKS)) {
                cacheEvict(draftCacheKey(draftId, sha256));
                return DraftReadResult.of(DraftReadStatus.NOT_FOUND);
            }
            verifySafeRegularFile(draftDir.resolve(fileName));
            byte[] cached = cacheGet(draftCacheKey(draftId, sha256));
            if (cached != null) {
                return DraftReadResult.ok(cached.clone());
            }
            byte[] data = readSafeRegularFile(draftDir, fileName, CustomBlockContract.MAX_PNG_BYTES);
            if (data == null) {
                cacheEvict(draftCacheKey(draftId, sha256));
                return DraftReadResult.of(DraftReadStatus.NOT_FOUND);
            }
            if (!Sha256.hex(Sha256.digest(data)).equals(sha256)) {
                cacheEvict(draftCacheKey(draftId, sha256));
                return DraftReadResult.of(DraftReadStatus.NOT_FOUND);
            }
            cachePut(draftCacheKey(draftId, sha256), data);
            return DraftReadResult.ok(data.clone());
        } finally {
            maintenanceLock.readLock().unlock();
        }
    }

    /** Metadata lookup for tests/diagnostics; empty when missing or corrupt. */
    public Optional<DraftMeta> draftMeta(String draftId) throws IOException {
        if (!isValidDraftId(draftId)) {
            return Optional.empty();
        }
        maintenanceLock.readLock().lock();
        try {
            Path rootReal = verifiedOrCreateRoot();
            Path draftRoot = ensureSubdir(rootReal, "draft");
            Path draftDir = draftRoot.resolve(draftId);
            if (!Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS)) {
                return Optional.empty();
            }
            verifySafeDirectory(draftDir, draftRoot);
            return readDraftMetaIfPresent(draftDir);
        } finally {
            maintenanceLock.readLock().unlock();
        }
    }

    // ------------------------------------------------------------------ delete & sweep

    public boolean deleteDraft(String draftId) throws IOException {
        requireDraftId(draftId);
        maintenanceLock.writeLock().lock();
        try {
            Object draftLock = draftLocks.computeIfAbsent(draftId, k -> new Object());
            synchronized (draftLock) {
                Path rootReal = verifiedOrCreateRoot();
                Path draftRoot = ensureSubdir(rootReal, "draft");
                Path draftDir = draftRoot.resolve(draftId);
                if (!Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS)) {
                    draftLocks.remove(draftId);
                    return false;
                }
                verifySafeDirectory(draftDir, draftRoot);
                deleteRecursivelySafe(draftDir, rootReal);
                cacheEvictDraft(draftId);
                draftLocks.remove(draftId);
                return true;
            }
        } finally {
            maintenanceLock.writeLock().unlock();
        }
    }

    /**
     * Reclaims up to {@code batchLimit} items: (a) expired drafts, (b) orphan draft dirs with
     * missing/corrupt meta, (c) stale temp files. Serialized against draft PUTs and deletes.
     *
     * @return number of reclaimed items (drafts + temp files)
     */
    public int sweepExpired(int batchLimit) throws IOException {
        if (batchLimit <= 0) {
            return 0;
        }
        maintenanceLock.writeLock().lock();
        try {
            int reclaimed = 0;
            Path rootReal = verifiedOrCreateRoot();
            Path draftRoot = ensureSubdir(rootReal, "draft");
            long now = clockEpochSec.getAsLong();

            List<Path> draftDirs = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(draftRoot)) {
                for (Path p : stream) {
                    draftDirs.add(p);
                }
            } catch (NoSuchFileException missing) {
                draftDirs = List.of();
            }
            draftDirs.sort(Comparator.comparing(p -> p.getFileName().toString()));
            // Reclaim lock objects whose draft directories no longer exist on disk (e.g. a
            // quota-rejected or rolled-back PUT that never created its directory). Safe here:
            // the maintenance write lock excludes any in-flight draft PUT.
            Set<String> liveDraftIdsOnDisk = new HashSet<>();
            for (Path p : draftDirs) {
                liveDraftIdsOnDisk.add(p.getFileName().toString());
            }
            draftLocks.keySet().retainAll(liveDraftIdsOnDisk);
            for (Path draftDir : draftDirs) {
                if (reclaimed >= batchLimit) {
                    break;
                }
                String draftId = draftDir.getFileName().toString();
                if (!isValidDraftId(draftId)) {
                    continue;
                }
                Object draftLock = draftLocks.computeIfAbsent(draftId, k -> new Object());
                synchronized (draftLock) {
                    if (!Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    BasicFileAttributes attrs;
                    try {
                        attrs =
                                Files.readAttributes(
                                        draftDir, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    } catch (IOException ex) {
                        continue;
                    }
                    if (attrs.isSymbolicLink() || attrs.isOther() || !attrs.isDirectory()) {
                        // Never follow or delete through a symlink/junction/non-directory.
                        continue;
                    }
                    try {
                        // Meta reading stays inside the try: a symlink/isOther meta.properties
                        // in one draft must not abort reclamation of later drafts or tmp files.
                        Optional<DraftMeta> meta = readDraftMetaIfPresent(draftDir);
                        boolean expired = meta.isPresent() && meta.get().expiresEpochSec() <= now;
                        boolean orphan = meta.isEmpty();
                        if (expired || orphan) {
                            deleteRecursivelySafe(draftDir, rootReal);
                            cacheEvictDraft(draftId);
                            draftLocks.remove(draftId);
                            reclaimed++;
                        }
                    } catch (IOException skip) {
                        // BlockTextureException (unsafe entry) is an IOException, so this one
                        // supertype catch (a multi-catch of subtype|supertype would not
                        // compile) covers unreadable drafts too: leave the draft for manual
                        // inspection and continue with remaining drafts / temp files.
                    }
                }
            }

            if (reclaimed < batchLimit) {
                Path tmpDir = ensureSubdir(rootReal, "tmp");
                long staleBeforeMs = (now - tmpStaleSeconds) * 1000L;
                List<Path> tmpFiles = new ArrayList<>();
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(tmpDir)) {
                    for (Path p : stream) {
                        tmpFiles.add(p);
                    }
                } catch (NoSuchFileException missing) {
                    tmpFiles = List.of();
                }
                tmpFiles.sort(Comparator.comparing(p -> p.getFileName().toString()));
                for (Path tmp : tmpFiles) {
                    if (reclaimed >= batchLimit) {
                        break;
                    }
                    try {
                        BasicFileAttributes attrs =
                                Files.readAttributes(
                                        tmp, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                        if (attrs.isSymbolicLink() || attrs.isOther() || !attrs.isRegularFile()) {
                            continue;
                        }
                        if (attrs.lastModifiedTime().toMillis() < staleBeforeMs) {
                            Files.deleteIfExists(tmp);
                            reclaimed++;
                        }
                    } catch (IOException ignored) {
                        // Vanished mid-sweep or unsafe: skipped, next sweep retries.
                    }
                }
            }
            return reclaimed;
        } finally {
            maintenanceLock.writeLock().unlock();
        }
    }

    // ------------------------------------------------------------------ LRU cache

    private static String worldCacheKey(String sha256) {
        return "world:" + sha256;
    }

    private static String draftCacheKey(String draftId, String sha256) {
        return "draft:" + draftId + ":" + sha256;
    }

    private void cachePut(String key, byte[] bytes) {
        if (bytes == null || bytes.length > memoryLruMaxBytes) {
            return;
        }
        synchronized (memoryLru) {
            byte[] previous = memoryLru.remove(key);
            if (previous != null) {
                memoryLruBytes -= previous.length;
            }
            while (memoryLruBytes + bytes.length > memoryLruMaxBytes) {
                Map.Entry<String, byte[]> eldest = memoryLru.entrySet().iterator().next();
                memoryLru.remove(eldest.getKey());
                memoryLruBytes -= eldest.getValue().length;
            }
            memoryLru.put(key, bytes.clone());
            memoryLruBytes += bytes.length;
        }
    }

    private byte[] cacheGet(String key) {
        synchronized (memoryLru) {
            return memoryLru.get(key);
        }
    }

    private void cacheEvict(String key) {
        synchronized (memoryLru) {
            byte[] removed = memoryLru.remove(key);
            if (removed != null) {
                memoryLruBytes -= removed.length;
            }
        }
    }

    private void cacheEvictDraft(String draftId) {
        String prefix = "draft:" + draftId + ":";
        synchronized (memoryLru) {
            var it = memoryLru.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, byte[]> e = it.next();
                if (e.getKey().startsWith(prefix)) {
                    memoryLruBytes -= e.getValue().length;
                    it.remove();
                }
            }
        }
    }

    int cachedEntryCount() {
        synchronized (memoryLru) {
            return memoryLru.size();
        }
    }

    long cachedByteCount() {
        synchronized (memoryLru) {
            return memoryLruBytes;
        }
    }

    boolean isCachedWorld(String sha256) {
        synchronized (memoryLru) {
            return memoryLru.containsKey(worldCacheKey(sha256));
        }
    }

    boolean isCachedDraft(String draftId, String sha256) {
        synchronized (memoryLru) {
            return memoryLru.containsKey(draftCacheKey(draftId, sha256));
        }
    }

    int activeTempFileCount() {
        return activeTempFiles.get();
    }

    int draftLockCountForTest() {
        return draftLocks.size();
    }

    /** Test hook: reserves temp slots without files so the 503 limit path can be exercised. */
    void acquireTempSlotForTest() throws BlockTextureException {
        reserveTempSlot();
    }

    void releaseTempSlotForTest() {
        releaseTempSlot();
    }

    // ------------------------------------------------------------------ meta.properties

    private Optional<DraftMeta> readDraftMetaIfPresent(Path draftDir) throws IOException {
        // Single-probe absence: readSafeRegularFile's NOFOLLOW readAttributes decides
        // (null = absent/vanished); no redundant exists() pre-check here.
        byte[] data = readSafeRegularFile(draftDir, "meta.properties", 8192);
        if (data == null) {
            return Optional.empty();
        }
        try {
            Properties props = new Properties();
            props.load(new java.io.StringReader(new String(data, java.nio.charset.StandardCharsets.UTF_8)));
            Set<String> keys = props.stringPropertyNames();
            if (!keys.equals(Set.of("ownerUuid", "createdEpochSec", "expiresEpochSec"))) {
                return Optional.empty();
            }
            String owner = props.getProperty("ownerUuid");
            String canonical = BlockTextureReadToken.canonicalUuid(owner);
            if (canonical == null) {
                return Optional.empty();
            }
            long created = Long.parseLong(props.getProperty("createdEpochSec"));
            long expires = Long.parseLong(props.getProperty("expiresEpochSec"));
            return Optional.of(new DraftMeta(canonical, created, expires));
        } catch (RuntimeException | IOException ex) {
            return Optional.empty();
        }
    }

    private static byte[] metaBytes(DraftMeta meta) {
        String text =
                "ownerUuid="
                        + meta.ownerUuid()
                        + "\ncreatedEpochSec="
                        + meta.createdEpochSec()
                        + "\nexpiresEpochSec="
                        + meta.expiresEpochSec()
                        + "\n";
        return text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ quota / counting

    private long sumRegularFileBytes(Path dir, boolean pngOnly) throws IOException {
        long total = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path entry : stream) {
                String name = entry.getFileName().toString();
                if (pngOnly && !name.endsWith(".png")) {
                    continue;
                }
                BasicFileAttributes attrs;
                try {
                    attrs =
                            Files.readAttributes(
                                    entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                } catch (NoSuchFileException vanished) {
                    // Entry removed mid-scan: skip it without discarding the running total.
                    continue;
                } catch (AccessDeniedException denied) {
                    if (isVanishedAfterDeleteRace(entry)) {
                        continue;
                    }
                    throw denied;
                }
                if (attrs.isSymbolicLink() || attrs.isOther()) {
                    throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
                }
                if (attrs.isRegularFile()) {
                    total += attrs.size();
                }
            }
        } catch (NoSuchFileException missing) {
            return 0L;
        } catch (AccessDeniedException denied) {
            if (isVanishedAfterDeleteRace(dir)) {
                return 0L;
            }
            throw denied;
        }
        return total;
    }

    private long sumDraftDiskBytesLocked(Path rootReal, Path draftRoot) throws IOException {
        long total = 0;
        List<Path> dirs = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(draftRoot)) {
            for (Path p : stream) {
                dirs.add(p);
            }
        } catch (NoSuchFileException missing) {
            return 0L;
        }
        for (Path dir : dirs) {
            BasicFileAttributes attrs;
            try {
                attrs =
                        Files.readAttributes(
                                dir, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException vanished) {
                // Directory removed by a concurrent rollback/delete: skip it safely.
                continue;
            } catch (AccessDeniedException denied) {
                if (isVanishedAfterDeleteRace(dir)) {
                    continue;
                }
                throw denied;
            }
            if (attrs.isSymbolicLink() || attrs.isOther()) {
                throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
            }
            if (!attrs.isDirectory()) {
                continue;
            }
            total += sumRegularFileBytes(dir, false);
        }
        return total;
    }

    private int countRevisionFiles(Path draftDir, boolean dirMayNotExist) throws IOException {
        if (dirMayNotExist && !Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS)) {
            return 0;
        }
        int count = 0;
        Set<String> shas = new HashSet<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(draftDir)) {
            for (Path entry : stream) {
                String name = entry.getFileName().toString();
                if (!name.endsWith(".png")) {
                    continue;
                }
                BasicFileAttributes attrs =
                        Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isSymbolicLink() || attrs.isOther()) {
                    throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
                }
                if (attrs.isRegularFile()) {
                    shas.add(name);
                }
            }
        } catch (NoSuchFileException missing) {
            return 0;
        }
        count = shas.size();
        return count;
    }

    private boolean hasAnyEntry(Path dir) throws IOException {
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            return stream.iterator().hasNext();
        } catch (NoSuchFileException missing) {
            return false;
        }
    }

    // ------------------------------------------------------------------ atomic writes

    private void reserveTempSlot() throws BlockTextureException {
        int current = activeTempFiles.incrementAndGet();
        if (current > maxTempFiles) {
            activeTempFiles.decrementAndGet();
            throw new BlockTextureException(CustomBlockErrorCode.TEMP_FILE_LIMIT);
        }
    }

    private void releaseTempSlot() {
        activeTempFiles.decrementAndGet();
    }

    private void writeAtomically(Path targetDir, String fileName, byte[] bytes, boolean replaceExisting)
            throws IOException {
        if (!isSafeLeafName(fileName)) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
        }
        Path rootReal = verifiedOrCreateRoot();
        Path tmpDir = ensureSubdir(rootReal, "tmp");
        reserveTempSlot();
        Path tmpPath = tmpDir.resolve(UUID.randomUUID() + ".tmp");
        try {
            // CREATE_NEW on a fresh UUID name inside the verified tmp directory.
            try (FileChannel channel =
                    FileChannel.open(
                            tmpPath,
                            StandardOpenOption.WRITE,
                            StandardOpenOption.CREATE_NEW,
                            LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buf = ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) {
                    channel.write(buf);
                }
                channel.force(true);
            }
            Path target = targetDir.resolve(fileName);
            try {
                if (replaceExisting) {
                    Files.move(
                            tmpPath, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Files.move(tmpPath, target, StandardCopyOption.ATOMIC_MOVE);
                }
            } catch (AtomicMoveNotSupportedException notSupported) {
                if (replaceExisting) {
                    Files.move(tmpPath, target, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Files.move(tmpPath, target);
                }
            }
        } finally {
            try {
                Files.deleteIfExists(tmpPath);
            } catch (IOException ignored) {
            }
            releaseTempSlot();
        }
    }

    private static boolean isSafeLeafName(String name) {
        if (name == null || name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return false;
        }
        return name.indexOf('/') < 0 && name.indexOf('\\') < 0 && name.indexOf('\0') < 0
                && Path.of(name).getNameCount() == 1;
    }

    // ------------------------------------------------------------------ safe filesystem helpers

    private Path verifiedOrCreateRoot() throws IOException {
        try {
            if (!Files.exists(blocksRoot, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(blocksRoot);
            }
            return verifySafeDirectory(blocksRoot, null);
        } catch (NoSuchFileException missing) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN, null);
        }
    }

    /**
     * Verifies {@code dir} is a real directory (not symlink/junction/other) with NOFOLLOW
     * attributes and a fileKey-consistent real path. Returns the real path.
     */
    private Path verifySafeDirectory(Path dir, Path expectedParentReal) throws IOException {
        if (Files.isSymbolicLink(dir)) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
        }
        BasicFileAttributes linkAttrs;
        try {
            linkAttrs = Files.readAttributes(dir, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN, null);
        }
        if (!linkAttrs.isDirectory() || linkAttrs.isSymbolicLink() || linkAttrs.isOther()) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
        }
        Path real;
        try {
            real = dir.toRealPath();
        } catch (IOException ex) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN, null);
        }
        BasicFileAttributes realAttrs =
                Files.readAttributes(real, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!realAttrs.isDirectory()
                || realAttrs.isSymbolicLink()
                || realAttrs.isOther()
                || !fileKeysCompatible(linkAttrs.fileKey(), realAttrs.fileKey())) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
        }
        if (expectedParentReal != null && !Objects.equals(real.getParent(), expectedParentReal)) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
        }
        // SecureDirectoryStream probe mirrors JukeboxMediaHandler defense-in-depth: when the FS
        // supports it, opening the directory must succeed and report a real directory.
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(real)) {
            if (stream instanceof SecureDirectoryStream<Path> secure) {
                BasicFileAttributes fdAttrs =
                        secure.getFileAttributeView(BasicFileAttributeView.class).readAttributes();
                if (!fdAttrs.isDirectory() || fdAttrs.isSymbolicLink() || fdAttrs.isOther()) {
                    throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
                }
            }
        }
        return real;
    }

    private Path ensureSubdir(Path rootReal, String... segments) throws IOException {
        Path currentReal = rootReal;
        for (String seg : segments) {
            if (!isSafeLeafName(seg)) {
                throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
            }
            Path next = currentReal.resolve(seg);
            if (!Files.exists(next, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    Files.createDirectory(next);
                } catch (IOException ex) {
                    if (!Files.isDirectory(next, LinkOption.NOFOLLOW_LINKS)) {
                        throw new BlockTextureException(
                                CustomBlockErrorCode.FORBIDDEN.httpStatus(),
                                CustomBlockErrorCode.FORBIDDEN.name(),
                                ex);
                    }
                }
            }
            currentReal = verifySafeDirectory(next, currentReal);
        }
        return currentReal;
    }

    private void verifySafeRegularFile(Path file) throws IOException {
        if (Files.isSymbolicLink(file)) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
        }
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN, null);
        }
        if (!attrs.isRegularFile() || attrs.isSymbolicLink() || attrs.isOther()) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
        }
    }

    private boolean safeFileExistsNoFollow(Path dirReal, String fileName) throws IOException {
        Path file = dirReal.resolve(fileName);
        // Single NOFOLLOW probe (no racy exists() pre-check): absent (NoSuch, or a vanished
        // delete-race) is false; a present non-regular/symlink/junction path or a genuine
        // ACL denial fail-closes as FORBIDDEN.
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException vanished) {
            return false;
        } catch (AccessDeniedException denied) {
            if (isVanishedAfterDeleteRace(file)) {
                return false;
            }
            throw new BlockTextureException(
                    CustomBlockErrorCode.FORBIDDEN.httpStatus(),
                    CustomBlockErrorCode.FORBIDDEN.name(),
                    denied);
        }
        if (!attrs.isRegularFile() || attrs.isSymbolicLink() || attrs.isOther()) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
        }
        return true;
    }

    /**
     * Distinguishes a file/directory that vanished in a Windows delete race from a genuine
     * ACL denial. On NTFS a file being deleted reports {@code STATUS_DELETE_PENDING} as {@link
     * AccessDeniedException} for a very short window before it disappears. Re-probing with
     * NOFOLLOW attributes (spinning/yielding across that window) counts as vanished <em>only</em>
     * when the path definitively raises {@link NoSuchFileException}; a path that still exists
     * (or stays access-denied) returns {@code false} so callers keep failing closed.
     */
    private static boolean isVanishedAfterDeleteRace(Path file) {
        for (int attempt = 0; attempt < 16; attempt++) {
            try {
                Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                return false; // Still present: a real ACL denial, never treat as absent.
            } catch (NoSuchFileException vanished) {
                return true;
            } catch (IOException | RuntimeException pending) {
                // Possibly still inside the DELETE_PENDING window: spin/yield and re-probe.
                if (attempt == 15) {
                    return false;
                }
                Thread.onSpinWait();
                Thread.yield();
            }
        }
        return false;
    }

    /**
     * Reads a regular file strictly with NOFOLLOW_LINKS (+ NOSHARE_DELETE where supported),
     * verifying pre/post fileKey and size consistency. Returns null when the file is absent
     * or larger than {@code maxBytes}.
     */
    private byte[] readSafeRegularFile(Path dirReal, String fileName, int maxBytes) throws IOException {
        if (!isSafeLeafName(fileName)) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
        }
        Path file = dirReal.resolve(fileName);
        // Single NOFOLLOW probe: absence is decided solely by this readAttributes call
        // (no racy exists() pre-check). A genuine ACL denial fail-closes as FORBIDDEN.
        BasicFileAttributes pre;
        try {
            pre = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException vanished) {
            return null;
        } catch (AccessDeniedException denied) {
            if (isVanishedAfterDeleteRace(file)) {
                return null;
            }
            throw new BlockTextureException(
                    CustomBlockErrorCode.FORBIDDEN.httpStatus(),
                    CustomBlockErrorCode.FORBIDDEN.name(),
                    denied);
        }
        if (!pre.isRegularFile() || pre.isSymbolicLink() || pre.isOther()) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
        }
        if (pre.size() > maxBytes) {
            return null;
        }
        FileChannel channel;
        try {
            channel = openNoFollowChannel(file);
        } catch (NoSuchFileException missing) {
            return null;
        } catch (AccessDeniedException denied) {
            if (isVanishedAfterDeleteRace(file)) {
                return null;
            }
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN.httpStatus(),
                    CustomBlockErrorCode.FORBIDDEN.name(), denied);
        } catch (FileSystemException | UnsupportedOperationException rejected) {
            throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN.httpStatus(),
                    CustomBlockErrorCode.FORBIDDEN.name(), rejected);
        }
        try {
            BasicFileAttributes post;
            try {
                post =
                        Files.readAttributes(
                                file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException vanished) {
                return null;
            } catch (AccessDeniedException denied) {
                if (isVanishedAfterDeleteRace(file)) {
                    return null;
                }
                throw new BlockTextureException(
                        CustomBlockErrorCode.FORBIDDEN.httpStatus(),
                        CustomBlockErrorCode.FORBIDDEN.name(),
                        denied);
            }
            long openedSize = channel.size();
            if (!post.isRegularFile()
                    || post.isSymbolicLink()
                    || post.isOther()
                    || !fileKeysCompatible(pre.fileKey(), post.fileKey())
                    || pre.size() != openedSize
                    || post.size() != openedSize
                    || !Objects.equals(pre.lastModifiedTime(), post.lastModifiedTime())
                    || !Objects.equals(pre.creationTime(), post.creationTime())) {
                throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
            }
            if (openedSize > maxBytes) {
                return null;
            }
            byte[] data = new byte[(int) openedSize];
            ByteBuffer buf = ByteBuffer.wrap(data);
            long pos = 0;
            while (buf.hasRemaining()) {
                int read = channel.read(buf, pos);
                if (read < 0) {
                    break;
                }
                pos += read;
            }
            if (pos != openedSize) {
                throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
            }
            return data;
        } finally {
            closeQuietly(channel);
        }
    }

    /** Deletes a directory tree without following links; aborts on any symlink/other entry. */
    private void deleteRecursivelySafe(Path dir, Path rootReal) throws IOException {
        List<Path> entries = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path p : stream) {
                entries.add(p);
            }
        }
        for (Path entry : entries) {
            BasicFileAttributes attrs =
                    Files.readAttributes(entry, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attrs.isSymbolicLink() || attrs.isOther()) {
                throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
            }
            if (attrs.isDirectory()) {
                deleteRecursivelySafe(entry, rootReal);
            } else if (attrs.isRegularFile()) {
                if (!entry.toRealPath().startsWith(rootReal)) {
                    throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
                }
                Files.delete(entry);
            } else {
                throw new BlockTextureException(CustomBlockErrorCode.FORBIDDEN);
            }
        }
        Files.delete(dir);
    }

    private static FileChannel openNoFollowChannel(Path file) throws IOException {
        if (OPTIONAL_NOSHARE_DELETE != null) {
            try {
                return FileChannel.open(
                        file,
                        StandardOpenOption.READ,
                        LinkOption.NOFOLLOW_LINKS,
                        OPTIONAL_NOSHARE_DELETE);
            } catch (UnsupportedOperationException noShareUnsupported) {
                // Fall through to standard NOFOLLOW_LINKS without NOSHARE_DELETE.
            }
        }
        return FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    }

    private static OpenOption resolveNoShareDeleteOption() {
        try {
            Class<?> cls = Class.forName("com.sun.nio.file.ExtendedOpenOption");
            Object val = cls.getField("NOSHARE_DELETE").get(null);
            return val instanceof OpenOption opt ? opt : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean fileKeysCompatible(Object preKey, Object postKey) {
        if (preKey == null && postKey == null) {
            return true;
        }
        return preKey != null && preKey.equals(postKey);
    }

    private static void closeQuietly(AutoCloseable resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception ignored) {
        }
    }

    /** Sets a file's last-modified time; used by sweep tests to age temp files. */
    static void setLastModified(Path path, long epochSec) throws IOException {
        Files.setLastModifiedTime(path, FileTime.fromMillis(epochSec * 1000L));
    }
}
