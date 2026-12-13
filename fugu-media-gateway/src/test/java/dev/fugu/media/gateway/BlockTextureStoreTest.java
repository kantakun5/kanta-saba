package dev.fugu.media.gateway;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.codec.Sha256;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Assumptions;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BlockTextureStoreTest {
    private static final String OWNER = "11111111-2222-3333-4444-555555555555";
    private static final String OTHER = "66666666-7777-8888-9999-aaaaaaaaaaaa";
    private static final long NOW = 1_700_000_000L;

    @TempDir Path tmp;

    static byte[] validPng(int height, int seed) throws IOException {
        int width = 6 * height;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int v = (seed * 31 + x * 7 + y * 13) & 0xFF;
                int argb = 0xFF000000 | (v << 16) | ((v * 3) & 0xFF) << 8 | ((v * 7) & 0xFF);
                image.setRGB(x, y, argb);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", out)) {
            throw new IOException("PNG writer unavailable");
        }
        return out.toByteArray();
    }

    static String sha(byte[] bytes) {
        return Sha256.hex(Sha256.digest(bytes));
    }

    private BlockTextureStore newStore(Path root) throws IOException {
        return new BlockTextureStore(root);
    }

    private BlockTextureStore.BlockTextureException expectStoreError(org.junit.jupiter.api.function.Executable ex) {
        BlockTextureStore.BlockTextureException e =
                assertThrows(BlockTextureStore.BlockTextureException.class, ex);
        return e;
    }

    /** Builds a PNG-signature + IHDR-only fake with claimed huge dimensions (decode bomb). */
    private static byte[] fakeIhdrPng(int width, int height) {
        byte[] bytes = new byte[33];
        byte[] sig = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(sig, 0, bytes, 0, 8);
        bytes[11] = 13; // chunk length BE
        bytes[12] = 'I';
        bytes[13] = 'H';
        bytes[14] = 'D';
        bytes[15] = 'R';
        putU32(bytes, 16, width);
        putU32(bytes, 20, height);
        bytes[24] = 8; // bit depth
        bytes[25] = 6; // color type RGBA
        return bytes;
    }

    private static void putU32(byte[] b, int off, int v) {
        b[off] = (byte) (v >>> 24);
        b[off + 1] = (byte) (v >>> 16);
        b[off + 2] = (byte) (v >>> 8);
        b[off + 3] = (byte) v;
    }

    @Test
    void validWorldAndDraftRoundTrip() throws Exception {
        BlockTextureStore store = newStore(tmp.resolve("blocks"));
        byte[] png = validPng(16, 1);
        String hash = sha(png);
        store.putWorld(hash, png);
        assertArrayEquals(png, store.getWorldBytes(hash).orElseThrow());
        // Idempotent world re-PUT.
        store.putWorld(hash, png);
        assertArrayEquals(png, store.getWorldBytes(hash).orElseThrow());

        byte[] draftPng = validPng(32, 2);
        String draftHash = sha(draftPng);
        var put = store.putDraft("draft-001", OWNER, draftHash, draftPng);
        assertTrue(put.expiresEpochSec() > 0);
        var read = store.readDraft(OWNER, "draft-001", draftHash);
        assertEquals(BlockTextureStore.DraftReadStatus.OK, read.status());
        assertArrayEquals(draftPng, read.bytes());
    }

    @Test
    void ihdrBombAndDimensionAndSizeAndHashAreRejectedBeforeDecode() throws Exception {
        BlockTextureStore store = newStore(tmp.resolve("blocks"));

        byte[] bomb = fakeIhdrPng(60_000, 10_000);
        var bombErr =
                expectStoreError(() -> store.putWorld(sha(bomb), bomb));
        assertEquals("PNG_DIMENSION_INVALID", bombErr.code());
        assertEquals(422, bombErr.status());

        // Valid PNG at wrong strip geometry: 16 height but width != 96 (plain 16x16 square).
        BufferedImage square = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(square, "png", out);
        byte[] squarePng = out.toByteArray();
        var dimErr = expectStoreError(() -> store.putWorld(sha(squarePng), squarePng));
        assertEquals("PNG_DIMENSION_INVALID", dimErr.code());

        // > 64 KiB rejected on length before any IHDR/decode work.
        byte[] oversizedBytes =
                Arrays.copyOf(validPng(16, 3), CustomBlockContract.MAX_PNG_BYTES + 1);
        var sizeErr = expectStoreError(() -> store.putWorld(sha(oversizedBytes), oversizedBytes));
        assertEquals("PNG_SIZE_LIMIT_EXCEEDED", sizeErr.code());
        assertEquals(413, sizeErr.status());

        // SHA mismatch: valid PNG stored under a different declared hash.
        byte[] png = validPng(16, 4);
        String wrongHash = sha(validPng(16, 99));
        var hashErr = expectStoreError(() -> store.putWorld(wrongHash, png));
        assertEquals("PNG_HASH_MISMATCH", hashErr.code());

        // Corrupt bytes (not a PNG at all).
        byte[] junk = "definitely not a png........".getBytes(StandardCharsets.UTF_8);
        var corruptErr = expectStoreError(() -> store.putWorld(sha(junk), junk));
        assertEquals(422, corruptErr.status());
    }

    @Test
    void draftReputPreservesOwnerAndAbsoluteExpiryAndRejectsExpired() throws Exception {
        AtomicLong clock = new AtomicLong(NOW);
        BlockTextureStore store =
                new BlockTextureStore(
                        tmp.resolve("blocks"),
                        CustomBlockContract.GATEWAY_MEMORY_LRU_MAX_BYTES,
                        CustomBlockContract.GATEWAY_WORLD_DISK_MAX_BYTES,
                        CustomBlockContract.GATEWAY_DRAFT_DISK_MAX_BYTES,
                        CustomBlockContract.GATEWAY_DRAFT_MAX_REVISIONS,
                        CustomBlockContract.GATEWAY_MAX_TEMP_FILES,
                        CustomBlockContract.DRAFT_TTL_SECONDS,
                        BlockTextureStore.DEFAULT_TMP_STALE_SECONDS,
                        clock::get);
        byte[] png1 = validPng(16, 10);
        byte[] png2 = validPng(16, 11);
        var first = store.putDraft("draft-001", OWNER, sha(png1), png1);
        long originalExpiry = first.expiresEpochSec();
        assertEquals(NOW + CustomBlockContract.DRAFT_TTL_SECONDS, originalExpiry);

        clock.set(NOW + 3600);
        var second = store.putDraft("draft-001", OWNER, sha(png2), png2);
        assertEquals(originalExpiry, second.expiresEpochSec());
        var meta = store.draftMeta("draft-001").orElseThrow();
        assertEquals(OWNER, meta.ownerUuid());
        assertEquals(NOW, meta.createdEpochSec());
        assertEquals(originalExpiry, meta.expiresEpochSec());

        // Same-sha re-PUT is idempotent and does not extend expiry either.
        var third = store.putDraft("draft-001", OWNER, sha(png1), png1);
        assertEquals(originalExpiry, third.expiresEpochSec());

        // Owner mismatch -> 403, expiry untouched.
        var ownerErr =
                expectStoreError(() -> store.putDraft("draft-001", OTHER, sha(png2), png2));
        assertEquals(403, ownerErr.status());
        assertEquals(originalExpiry, store.draftMeta("draft-001").orElseThrow().expiresEpochSec());

        // Ownership precedes expiry: a non-owner PUT on the expired draft is uniform 403,
        // never 410 (the draft's expiry state must not leak to non-owners).
        clock.set(originalExpiry);
        var nonOwnerExpiredErr =
                expectStoreError(() -> store.putDraft("draft-001", OTHER, sha(png2), png2));
        assertEquals(403, nonOwnerExpiredErr.status());
        assertEquals("FORBIDDEN", nonOwnerExpiredErr.code());

        // Expired draft rejects re-PUT with 410 (no resurrection / extension).
        clock.set(originalExpiry);
        var expiredErr =
                expectStoreError(() -> store.putDraft("draft-001", OWNER, sha(png2), png2));
        assertEquals(410, expiredErr.status());
        assertEquals("DRAFT_EXPIRED", expiredErr.code());
    }

    @Test
    void draftReadUniformityForNonOwnerMissingAndExpired() throws Exception {
        AtomicLong clock = new AtomicLong(NOW);
        BlockTextureStore store =
                new BlockTextureStore(
                        tmp.resolve("blocks"),
                        CustomBlockContract.GATEWAY_MEMORY_LRU_MAX_BYTES,
                        CustomBlockContract.GATEWAY_WORLD_DISK_MAX_BYTES,
                        CustomBlockContract.GATEWAY_DRAFT_DISK_MAX_BYTES,
                        CustomBlockContract.GATEWAY_DRAFT_MAX_REVISIONS,
                        CustomBlockContract.GATEWAY_MAX_TEMP_FILES,
                        60L,
                        BlockTextureStore.DEFAULT_TMP_STALE_SECONDS,
                        clock::get);
        byte[] png = validPng(16, 20);
        String hash = sha(png);
        store.putDraft("draft-001", OWNER, hash, png);

        // Non-owner, missing draft, and non-owner of expired draft are indistinguishable.
        assertEquals(
                BlockTextureStore.DraftReadStatus.FORBIDDEN_UNIFORM,
                store.readDraft(OTHER, "draft-001", hash).status());
        assertEquals(
                BlockTextureStore.DraftReadStatus.FORBIDDEN_UNIFORM,
                store.readDraft(OWNER, "draft-999", hash).status());
        clock.set(NOW + 120);
        assertEquals(
                BlockTextureStore.DraftReadStatus.FORBIDDEN_UNIFORM,
                store.readDraft(OTHER, "draft-001", hash).status());
        // Owner after expiry sees EXPIRED_OWN; missing revision for owner (live) is NOT_FOUND.
        assertEquals(
                BlockTextureStore.DraftReadStatus.EXPIRED_OWN,
                store.readDraft(OWNER, "draft-001", hash).status());
        clock.set(NOW + 30);
        assertEquals(
                BlockTextureStore.DraftReadStatus.NOT_FOUND,
                store.readDraft(OWNER, "draft-001", sha(validPng(16, 21))).status());
    }

    @Test
    void quotasRevisionLimitAndTempLimit() throws Exception {
        // World quota: tiny disk cap.
        byte[] pngA = validPng(16, 30);
        BlockTextureStore worldStore =
                new BlockTextureStore(
                        tmp.resolve("w"),
                        CustomBlockContract.GATEWAY_MEMORY_LRU_MAX_BYTES,
                        pngA.length, // exactly one file fits
                        CustomBlockContract.GATEWAY_DRAFT_DISK_MAX_BYTES,
                        32,
                        64,
                        86_400L,
                        3600L,
                        () -> NOW);
        worldStore.putWorld(sha(pngA), pngA);
        byte[] pngB = validPng(16, 31);
        var quotaErr =
                expectStoreError(() -> worldStore.putWorld(sha(pngB), pngB));
        assertEquals(507, quotaErr.status());
        assertEquals("STORAGE_QUOTA_EXCEEDED", quotaErr.code());
        // Existing data unchanged after quota refusal.
        assertArrayEquals(pngA, worldStore.getWorldBytes(sha(pngA)).orElseThrow());
        assertTrue(worldStore.getWorldBytes(sha(pngB)).isEmpty());

        // Draft quota. Capacity fits the first draft including its meta.properties
        // (reservation accounting includes meta bytes); the second revision exceeds it.
        BlockTextureStore draftQuotaStore =
                new BlockTextureStore(
                        tmp.resolve("dq"),
                        CustomBlockContract.GATEWAY_MEMORY_LRU_MAX_BYTES,
                        CustomBlockContract.GATEWAY_WORLD_DISK_MAX_BYTES,
                        pngA.length + 512L,
                        32,
                        64,
                        86_400L,
                        3600L,
                        () -> NOW);
        draftQuotaStore.putDraft("draft-q01", OWNER, sha(pngA), pngA);
        var draftQuotaErr =
                expectStoreError(
                        () -> draftQuotaStore.putDraft("draft-q01", OWNER, sha(pngB), pngB));
        assertEquals(507, draftQuotaErr.status());
        assertEquals("DRAFT_QUOTA_EXCEEDED", draftQuotaErr.code());

        // Revision limit: 32 distinct revisions fit, 33rd distinct is 429; same-sha re-PUT free.
        BlockTextureStore revStore =
                new BlockTextureStore(
                        tmp.resolve("rev"),
                        CustomBlockContract.GATEWAY_MEMORY_LRU_MAX_BYTES,
                        CustomBlockContract.GATEWAY_WORLD_DISK_MAX_BYTES,
                        CustomBlockContract.GATEWAY_DRAFT_DISK_MAX_BYTES,
                        32,
                        64,
                        86_400L,
                        3600L,
                        () -> NOW);
        byte[] firstPng = validPng(16, 1000);
        revStore.putDraft("draft-rev", OWNER, sha(firstPng), firstPng);
        for (int i = 1; i < 32; i++) {
            byte[] p = validPng(16, 1000 + i);
            revStore.putDraft("draft-rev", OWNER, sha(p), p);
        }
        // Idempotent same-sha re-PUT still succeeds at the limit.
        revStore.putDraft("draft-rev", OWNER, sha(firstPng), firstPng);
        byte[] extra = validPng(16, 2000);
        var revErr =
                expectStoreError(() -> revStore.putDraft("draft-rev", OWNER, sha(extra), extra));
        assertEquals(429, revErr.status());
        assertEquals("DRAFT_REVISION_LIMIT", revErr.code());

        // Temp-file limit: exhaust slots via the package test hook.
        BlockTextureStore tmpStore =
                new BlockTextureStore(
                        tmp.resolve("tmp-limit"),
                        CustomBlockContract.GATEWAY_MEMORY_LRU_MAX_BYTES,
                        CustomBlockContract.GATEWAY_WORLD_DISK_MAX_BYTES,
                        CustomBlockContract.GATEWAY_DRAFT_DISK_MAX_BYTES,
                        32,
                        1,
                        86_400L,
                        3600L,
                        () -> NOW);
        tmpStore.acquireTempSlotForTest();
        try {
            byte[] p = validPng(16, 40);
            var tmpErr = expectStoreError(() -> tmpStore.putWorld(sha(p), p));
            assertEquals(503, tmpErr.status());
            assertEquals("TEMP_FILE_LIMIT", tmpErr.code());
        } finally {
            tmpStore.releaseTempSlotForTest();
        }
        // After release, PUT succeeds and the counter returns to zero.
        byte[] p = validPng(16, 40);
        tmpStore.putWorld(sha(p), p);
        assertEquals(0, tmpStore.activeTempFileCount());
    }

    /** Inserts a forged chunk (with in-bounds length + zero CRC) just before the IEND chunk. */
    private static byte[] insertChunkBeforeIend(byte[] png, String type, byte[] data)
            throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(png, 0, png.length - 12);
        byte[] lenBytes = new byte[4];
        putU32(lenBytes, 0, data.length);
        out.write(lenBytes);
        out.write(type.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.write(new byte[4]); // CRC placeholder (rejected by type before any CRC/decode use)
        out.write(png, png.length - 12, 12);
        return out.toByteArray();
    }

    @Test
    void forgedTextChunksAndTruncatedChunkStreamsAreRejectedBeforeDecode() throws Exception {
        BlockTextureStore store = newStore(tmp.resolve("blocks"));
        byte[] valid = validPng(16, 80);

        // zTXt / iCCP decompression-bomb carriers are rejected pre-decode even though the
        // declared SHA-256 matches the forged bytes exactly (so a decode+hash-only pipeline
        // would have accepted them).
        byte[] ztxtData = new byte[64];
        Arrays.fill(ztxtData, (byte) 'A');
        byte[] forgedZtxt = insertChunkBeforeIend(valid, "zTXt", ztxtData);
        var ztxtErr = expectStoreError(() -> store.putWorld(sha(forgedZtxt), forgedZtxt));
        assertEquals("PNG_CORRUPT", ztxtErr.code());
        assertEquals(422, ztxtErr.status());

        byte[] forgedIccp = insertChunkBeforeIend(valid, "iCCP", ztxtData);
        var iccpErr = expectStoreError(() -> store.putWorld(sha(forgedIccp), forgedIccp));
        assertEquals("PNG_CORRUPT", iccpErr.code());

        // Truncated chunk stream (IEND cut short) fails length-bound validation.
        byte[] truncated = Arrays.copyOf(valid, valid.length - 5);
        var truncErr = expectStoreError(() -> store.putWorld(sha(truncated), truncated));
        assertEquals("PNG_CORRUPT", truncErr.code());
    }

    @Test
    void parallelDraftPutsNeverExceedDraftQuota() throws Exception {
        byte[] png = validPng(16, 42);
        assertTrue(png.length > 512, "test png must be large enough for the quota arithmetic");
        // Capacity fits exactly two drafts (png + ~101 byte meta each); a third must fail 507
        // even when all eight PUTs race simultaneously for different draftIds.
        long capacity = 2L * png.length + 512;
        BlockTextureStore store =
                new BlockTextureStore(
                        tmp.resolve("parallel"),
                        CustomBlockContract.GATEWAY_MEMORY_LRU_MAX_BYTES,
                        CustomBlockContract.GATEWAY_WORLD_DISK_MAX_BYTES,
                        capacity,
                        32,
                        64,
                        86_400L,
                        3600L,
                        () -> NOW);
        String hash = sha(png);
        int workers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                String draftId = "draft-p" + i;
                futures.add(
                        pool.submit(
                                () -> {
                                    start.await();
                                    try {
                                        store.putDraft(draftId, OWNER, hash, png);
                                        return true;
                                    } catch (BlockTextureStore.BlockTextureException quota) {
                                        assertEquals(507, quota.status());
                                        assertEquals("DRAFT_QUOTA_EXCEEDED", quota.code());
                                        return false;
                                    }
                                }));
            }
            start.countDown();
            int successes = 0;
            for (Future<Boolean> f : futures) {
                if (f.get()) {
                    successes++;
                }
            }
            assertEquals(2, successes);
        } finally {
            pool.shutdownNow();
        }
        // On-disk draft total (pngs + metas) never exceeded the cap.
        long used = 0;
        try (var stream = Files.walk(tmp.resolve("parallel").resolve("draft"))) {
            for (Path p : stream.filter(Files::isRegularFile).toList()) {
                used += Files.size(p);
            }
        }
        assertTrue(used <= capacity, "draft disk used=" + used + " capacity=" + capacity);
    }

    @Test
    void symlinkAndTraversalAreForbidden() throws Exception {
        BlockTextureStore store = newStore(tmp.resolve("blocks"));
        byte[] png = validPng(16, 50);
        String hash = sha(png);
        Path outside = tmp.resolve("outside");
        Files.createDirectories(outside);
        Path secretFile = outside.resolve("evil.png");
        Files.write(secretFile, png);

        // Symlinked (or junctioned) draft directory must be rejected, never followed.
        // Windows non-admin hosts cannot create symlinks (and we never elevate), so fall
        // back to an NTFS junction (mklink /J, no UAC): putDraft's NOFOLLOW verification
        // rejects either reparse point with the same 403, so this executes everywhere.
        Path draftRoot = tmp.resolve("blocks").resolve("draft");
        Path link = draftRoot.resolve("draft-evil");
        boolean linkCreated = true;
        try {
            Files.createSymbolicLink(link, outside);
        } catch (UnsupportedOperationException | IOException | SecurityException ex) {
            linkCreated = false;
        }
        if (!linkCreated) {
            ProcessBuilder pb =
                    new ProcessBuilder(
                            "cmd", "/c", "mklink", "/J", link.toString(), outside.toString());
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            proc.getInputStream().readAllBytes();
            int rc = proc.waitFor();
            boolean junctioned =
                    rc == 0 && Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            Assumptions.assumeTrue(
                    junctioned, "neither symlink nor NTFS junction available on this host");
        }
        var err = expectStoreError(() -> store.putDraft("draft-evil", OWNER, hash, png));
        assertEquals(403, err.status());
        // Nothing was written through the link/junction.
        assertFalse(Files.exists(outside.resolve(hash + ".png")));
        assertFalse(Files.exists(outside.resolve("meta.properties")));

        // Traversal-shaped identifiers never reach the filesystem layer.
        var travErr =
                expectStoreError(() -> store.putDraft("../escape", OWNER, hash, png));
        assertEquals(400, travErr.status());
        assertFalse(Files.exists(tmp.resolve("escape")));
        var badShaErr = expectStoreError(() -> store.putWorld("../../etc/passwd", png));
        assertEquals(400, badShaErr.status());
    }

    @Test
    void deleteAndSweepReclaimExpiredOrphansAndStaleTmpWithinBatch() throws Exception {
        AtomicLong clock = new AtomicLong(NOW);
        BlockTextureStore store =
                new BlockTextureStore(
                        tmp.resolve("blocks"),
                        CustomBlockContract.GATEWAY_MEMORY_LRU_MAX_BYTES,
                        CustomBlockContract.GATEWAY_WORLD_DISK_MAX_BYTES,
                        CustomBlockContract.GATEWAY_DRAFT_DISK_MAX_BYTES,
                        32,
                        64,
                        60L,
                        3600L,
                        clock::get);
        byte[] pngA = validPng(16, 60);
        byte[] pngB = validPng(16, 61);
        store.putDraft("draft-exp", OWNER, sha(pngA), pngA);
        store.putDraft("draft-live", OWNER, sha(pngB), pngB);

        // Orphan: directory with a png but no meta.properties.
        Path orphan = tmp.resolve("blocks").resolve("draft").resolve("draft-orphan");
        Files.createDirectories(orphan);
        byte[] orphanPng = validPng(16, 62);
        Files.write(orphan.resolve(sha(orphanPng) + ".png"), orphanPng);

        // Stale temp file (mtime aged beyond the stale threshold) + a fresh temp file.
        Path staleTmp = tmp.resolve("blocks").resolve("tmp").resolve("stale.tmp");
        Files.write(staleTmp, new byte[] {1, 2, 3});
        BlockTextureStore.setLastModified(staleTmp, NOW - 7_200);
        Path freshTmp = tmp.resolve("blocks").resolve("tmp").resolve("fresh.tmp");
        Files.write(freshTmp, new byte[] {4, 5});
        BlockTextureStore.setLastModified(freshTmp, NOW);

        clock.set(NOW + 120); // draft-exp expired, draft-live also expired (same TTL) -> age live too
        // Make draft-live long-lived by rewriting its expiry far into the future.
        Path liveMeta = tmp.resolve("blocks").resolve("draft").resolve("draft-live").resolve("meta.properties");
        String liveMetaText = Files.readString(liveMeta);
        Files.writeString(
                liveMeta, liveMetaText.replaceAll("expiresEpochSec=\\d+", "expiresEpochSec=" + (NOW + 999_999)));

        // Batch of 1 reclaims exactly one item (expired draft first, sorted order).
        int first = store.sweepExpired(1);
        assertEquals(1, first);

        int rest = store.sweepExpired(512);
        assertTrue(rest >= 2, "expected orphan + stale tmp reclaimed, got " + rest);
        assertFalse(Files.exists(tmp.resolve("blocks").resolve("draft").resolve("draft-exp")));
        assertFalse(Files.exists(orphan));
        assertFalse(Files.exists(staleTmp));
        assertTrue(Files.exists(freshTmp), "fresh tmp must survive sweep");
        assertTrue(store.draftMeta("draft-live").isPresent(), "live draft must survive sweep");
        assertFalse(store.isCachedDraft("draft-exp", sha(pngA)), "expired draft evicted from LRU");

        // Explicit delete is idempotent-aware: true once, false afterwards.
        assertTrue(store.deleteDraft("draft-live"));
        assertFalse(store.deleteDraft("draft-live"));
        assertTrue(store.draftMeta("draft-live").isEmpty());
    }

    @Test
    void sweepSkipsSymlinkMetaDraftAndContinuesReclaimingOthers() throws Exception {
        AtomicLong clock = new AtomicLong(NOW);
        BlockTextureStore store =
                new BlockTextureStore(
                        tmp.resolve("blocks"),
                        CustomBlockContract.GATEWAY_MEMORY_LRU_MAX_BYTES,
                        CustomBlockContract.GATEWAY_WORLD_DISK_MAX_BYTES,
                        CustomBlockContract.GATEWAY_DRAFT_DISK_MAX_BYTES,
                        32,
                        64,
                        60L,
                        3600L,
                        clock::get);
        byte[] png = validPng(16, 90);
        store.putDraft("draft-exp", OWNER, sha(png), png);

        // A draft (sorts first) whose meta.properties is a symlink to an outside file.
        // Windows non-admin hosts cannot create symlinks (nor may we elevate), so fall back
        // to an NTFS junction (mklink /J needs no UAC): readSafeRegularFile rejects either
        // reparse point with the same BlockTextureException(FORBIDDEN), which is the exact
        // sweep-skip path under test -- so this runs (never skips) on Windows too.
        Path evilDir = tmp.resolve("blocks").resolve("draft").resolve("draft-aaaa");
        Files.createDirectories(evilDir);
        Path metaPath = evilDir.resolve("meta.properties");
        Path outsideFile = tmp.resolve("outside.txt");
        Files.writeString(outsideFile, "outside");
        Path outsideDir = tmp.resolve("outside-dir");
        Files.createDirectories(outsideDir);
        Path outsideKeep = outsideDir.resolve("keep.txt");
        Files.writeString(outsideKeep, "keep");
        boolean linked = true;
        try {
            Files.createSymbolicLink(metaPath, outsideFile);
        } catch (UnsupportedOperationException | IOException | SecurityException ex) {
            linked = false;
        }
        if (!linked) {
            ProcessBuilder pb =
                    new ProcessBuilder(
                            "cmd", "/c", "mklink", "/J",
                            metaPath.toString(), outsideDir.toString());
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            proc.getInputStream().readAllBytes();
            int rc = proc.waitFor();
            boolean junctioned =
                    rc == 0 && Files.exists(metaPath, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            Assumptions.assumeTrue(
                    junctioned, "neither symlink nor NTFS junction available on this host");
        }

        Path staleTmp = tmp.resolve("blocks").resolve("tmp").resolve("stale.tmp");
        Files.write(staleTmp, new byte[] {1});
        BlockTextureStore.setLastModified(staleTmp, NOW - 7_200);

        clock.set(NOW + 120);
        int reclaimed = store.sweepExpired(512);
        assertTrue(reclaimed >= 2, "expired draft + stale tmp expected, got " + reclaimed);
        assertFalse(Files.exists(tmp.resolve("blocks").resolve("draft").resolve("draft-exp")));
        assertFalse(Files.exists(staleTmp));
        // The reparse-point draft was skipped without being followed or deleted, for both
        // the symlink and junction placements (either isSymbolicLink or isOther under
        // NOFOLLOW_LINKS, which is exactly what readSafeRegularFile rejects).
        var metaAttrs =
                Files.readAttributes(
                        metaPath,
                        java.nio.file.attribute.BasicFileAttributes.class,
                        java.nio.file.LinkOption.NOFOLLOW_LINKS);
        assertTrue(metaAttrs.isSymbolicLink() || metaAttrs.isOther());
        assertTrue(Files.exists(outsideFile));
        assertTrue(Files.exists(outsideKeep));
    }

    @Test
    void quotaFailureLockEntryIsReclaimedBySweepRetainAll() throws Exception {
        byte[] png = validPng(16, 91);
        // Capacity below png+meta projection: first PUT fails 507 before creating any directory.
        BlockTextureStore store =
                new BlockTextureStore(
                        tmp.resolve("blocks"),
                        CustomBlockContract.GATEWAY_MEMORY_LRU_MAX_BYTES,
                        CustomBlockContract.GATEWAY_WORLD_DISK_MAX_BYTES,
                        png.length,
                        32,
                        64,
                        86_400L,
                        3600L,
                        () -> NOW);
        var err =
                expectStoreError(() -> store.putDraft("draft-never", OWNER, sha(png), png));
        assertEquals(507, err.status());
        assertFalse(Files.exists(tmp.resolve("blocks").resolve("draft").resolve("draft-never")));
        assertEquals(1, store.draftLockCountForTest());
        store.sweepExpired(512);
        assertEquals(0, store.draftLockCountForTest());
    }

    @Test
    void concurrentManualDeletionDuringReadsAndQuotaScansDoesNotEscape() throws Exception {
        // LRU disabled (0 bytes) so every world read reaches the disk path in
        // readSafeRegularFile, where a racing deletion must surface as "absent" (empty),
        // never as a propagated NoSuchFileException.
        BlockTextureStore store = new BlockTextureStore(tmp.resolve("race"), 0L, () -> NOW);
        byte[] png = validPng(16, 95);
        String hash = sha(png);
        store.putWorld(hash, png);
        Path worldFile = tmp.resolve("race").resolve("world").resolve(hash + ".png");

        Thread deleter =
                new Thread(
                        () -> {
                            try {
                                Thread.sleep(5);
                                Files.deleteIfExists(worldFile);
                            } catch (Exception ignored) {
                                // Best-effort racer; assertions below tolerate either timing.
                            }
                        });
        // Pre-create empty draft dirs that a second racer deletes during quota scans.
        List<Path> doomedDirs = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            Path d = tmp.resolve("race").resolve("draft").resolve("draft-d" + i);
            Files.createDirectories(d);
            doomedDirs.add(d);
        }
        Thread dirDeleter =
                new Thread(
                        () -> {
                            try {
                                Thread.sleep(2);
                                for (Path d : doomedDirs) {
                                    Files.deleteIfExists(d);
                                    Thread.sleep(1);
                                }
                            } catch (Exception ignored) {
                            }
                        });
        deleter.start();
        dirDeleter.start();
        for (int i = 0; i < 200; i++) {
            var got = store.getWorldBytes(hash);
            if (got.isPresent()) {
                assertArrayEquals(png, got.get());
            }
        }
        for (int i = 0; i < 25; i++) {
            store.putDraft("draft-m" + i, OWNER, hash, png);
        }
        deleter.join(TimeUnit.SECONDS.toMillis(10));
        dirDeleter.join(TimeUnit.SECONDS.toMillis(10));
    }

    @Test
    void lruEvictsOldestAndFallsBackToDisk() throws Exception {
        byte[] pngA = validPng(16, 70);
        byte[] pngB = validPng(16, 71);
        byte[] pngC = validPng(16, 72);
        // LRU fits exactly A+C. Touch A so B becomes the eldest, then insert C to evict B.
        long capacity = (long) pngA.length + pngC.length;
        BlockTextureStore store =
                new BlockTextureStore(tmp.resolve("blocks"), capacity, () -> NOW);
        store.putWorld(sha(pngA), pngA);
        store.putWorld(sha(pngB), pngB);
        assertTrue(store.isCachedWorld(sha(pngA)));
        assertArrayEquals(pngA, store.getWorldBytes(sha(pngA)).orElseThrow());
        store.putWorld(sha(pngC), pngC);
        assertFalse(store.isCachedWorld(sha(pngB)), "eldest entry must be evicted");
        assertTrue(store.isCachedWorld(sha(pngC)));
        assertTrue(store.cachedByteCount() <= capacity);
        // Disk fallback: evicted bytes are still served correctly.
        assertArrayEquals(pngB, store.getWorldBytes(sha(pngB)).orElseThrow());

        // Draft and world cache keys are fully separated even for identical bytes.
        BlockTextureStore store2 = newStore(tmp.resolve("blocks2"));
        byte[] png = validPng(16, 73);
        String hash = sha(png);
        store2.putWorld(hash, png);
        store2.putDraft("draft-001", OWNER, hash, png);
        assertTrue(store2.isCachedWorld(hash));
        assertTrue(store2.isCachedDraft("draft-001", hash));
        store2.deleteDraft("draft-001");
        assertFalse(store2.isCachedDraft("draft-001", hash));
        assertTrue(store2.isCachedWorld(hash), "draft delete must not evict world entry");
    }
}
